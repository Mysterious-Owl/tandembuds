package com.tandembuds.app

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.FileDescriptor
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A saved recording. */
data class Recording(val uri: Uri, val name: String, val ms: Long)

/** Records the AirPods' better microphone to a file. The sound comes from their control connection, so this needs no extra rights. */
object Recorder {
    /** [since] is when the first sound came, in [SystemClock.elapsedRealtime]. [changes] counts files saved or deleted. */
    data class State(val on: Boolean = false, val since: Long? = null, val problem: String? = null, val changes: Int = 0)

    val state = MutableStateFlow(State())
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var pieces: Channel<ByteArray>? = null
    @Volatile private var lastPiece = 0L

    fun start(c: Context) {
        val app = c.applicationContext
        val queue = Channel<ByteArray>(1_000, BufferOverflow.DROP_OLDEST)
        synchronized(this) {
            if (state.value.on) return
            state.update { State(on = true, changes = it.changes) }
            pieces = queue
        }
        Shortcuts.refresh(app)
        val talkAware = Pods.state.value.conversation == true
        // It lowers and changes the sound while you talk.
        if (talkAware) Pods.send(Aap.setConversation(false))
        lastPiece = 0
        val asking = work.launch {
            MicStream.keepRunning { lastPiece }
            val heard = state.value.since != null
            state.update { it.copy(problem = if (heard) "The AirPods stopped sending sound, so the recording ended." else "The AirPods sent no sound. Put one in your ear, and end any call.") }
            stop()
        }
        work.launch {
            try {
                save(app, queue)
            } catch (e: Exception) {
                Log.w(Pods.TAG, "Cannot record", e)
                state.update { it.copy(problem = "The recording could not be saved.") }
            } finally {
                asking.cancel()
                Pods.send(listOf(MicStream.stop))
                if (talkAware) Pods.send(Aap.setConversation(true))
                pieces = null
                state.update { it.copy(on = false, since = null, changes = it.changes + 1) }
                Shortcuts.refresh(app)
            }
        }
    }

    /** Ends the recording. The file is saved shortly after. */
    fun stop() { pieces?.close() }

    /** A frame from the AirPods, on the connection's thread. */
    fun add(frame: ByteArray) {
        val queue = pieces ?: return
        for (p in MicStream.pieces(frame)) { lastPiece = System.nanoTime(); queue.trySend(p) }
    }

    private suspend fun save(c: Context, queue: Channel<ByteArray>) {
        // No file until there is sound.
        val first = queue.receiveCatching().getOrNull() ?: return
        state.update { it.copy(since = SystemClock.elapsedRealtime()) }
        val files = c.contentResolver
        val uri = files.insert(FILES, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "AirPods ${SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.ROOT).format(Date())}.m4a")
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_RECORDINGS}/TandemBuds")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: throw IllegalStateException("No storage")
        try {
            files.openFileDescriptor(uri, "rw")!!.use { file ->
                M4aWriter(file.fileDescriptor).use { out ->
                    MicDecoder().use { d ->
                        d.decode(first, out::add)
                        for (p in queue) d.decode(p, out::add)
                    }
                    out.finish()
                }
            }
            files.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            files.delete(uri, null, null)
            throw e
        }
    }

    /** Newest first. Android only lists the files this app made. */
    fun list(c: Context): List<Recording> = c.contentResolver.query(
        FILES, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DURATION),
        "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?", arrayOf(c.packageName), "${MediaStore.MediaColumns.DATE_ADDED} DESC",
    )?.use { q ->
        buildList { while (q.moveToNext()) add(Recording(ContentUris.withAppendedId(FILES, q.getLong(0)), q.getString(1).removeSuffix(".m4a"), q.getLong(2))) }
    }.orEmpty()

    fun delete(c: Context, r: Recording) {
        c.contentResolver.delete(r.uri, null, null)
        state.update { it.copy(changes = it.changes + 1) }
    }

    private val FILES = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
}

/** Writes 48 kHz mono samples as AAC in an M4A file, which other apps can play. */
private class M4aWriter(file: FileDescriptor) : AutoCloseable {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val muxer = MediaMuxer(file, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var written = 0L

    init {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        format.setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    fun add(samples: ShortArray) {
        var done = 0
        while (done < samples.size) {
            val i = codec.dequeueInputBuffer(10_000)
            if (i >= 0) {
                val room = codec.getInputBuffer(i)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                val n = minOf(room.remaining(), samples.size - done)
                room.put(samples, done, n)
                codec.queueInputBuffer(i, 0, n * 2, written * 1_000_000 / RATE, 0)
                done += n
                written += n
            }
            drain(0)
        }
    }

    fun finish() {
        var i: Int
        do { i = codec.dequeueInputBuffer(10_000); drain(0) } while (i < 0)
        codec.queueInputBuffer(i, 0, 0, written * 1_000_000 / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        while (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) drain(10_000)
        muxer.stop()
    }

    private fun drain(waitUs: Long) {
        while (true) {
            val o = codec.dequeueOutputBuffer(info, waitUs)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = muxer.addTrack(codec.outputFormat); muxer.start(); continue }
            if (o < 0) return
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) muxer.writeSampleData(track, codec.getOutputBuffer(o)!!, info)
            codec.releaseOutputBuffer(o, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    override fun close() { codec.release(); muxer.release() }

    private companion object { const val RATE = 48_000 }
}
