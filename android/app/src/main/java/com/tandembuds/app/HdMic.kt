package com.tandembuds.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.IOException
import java.io.OutputStream

/** What the HD microphone needs or is doing, for the screen. */
enum class MicStatus { OFF, NO_SHIZUKU, SHIZUKU_STOPPED, NOT_ALLOWED, WAITING, READY, IN_USE, FAILED }

/**
 * Gives recording and call apps the AirPods' better microphone while a bud is worn.
 * Shizuku runs [MicHelper], which supplies the sound; this class asks the AirPods for it only while an app records.
 * Main thread only, except [add].
 */
class HdMic(private val c: Context, private val pods: BluetoothDevice, private val options: Options) {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audio = c.getSystemService(AudioManager::class.java)
    private val pieces = Channel<ByteArray>(64, BufferOverflow.DROP_OLDEST)
    private var helper: IMicHelper? = null
    private var binding = false
    private var started = false
    private var pipe: OutputStream? = null
    private var decoding: Job? = null
    private var asking: Job? = null
    private var recording = false
    private var givenUp = false
    private var failures = 0
    private var restoreConversation = false
    @Volatile private var lastPiece = 0L

    private val args = Shizuku.UserServiceArgs(ComponentName(c.packageName, MicHelper::class.java.name))
        .daemon(false).processNameSuffix("mic").version(VERSION)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName, b: IBinder?) {
            binding = false
            helper = b?.takeIf { it.pingBinder() }?.let(IMicHelper.Stub::asInterface)
            update()
        }
        override fun onServiceDisconnected(n: ComponentName) { helper = null; closePipe(); update() }
    }
    private val shizukuCame = Shizuku.OnBinderReceivedListener { update() }
    private val shizukuWent = Shizuku.OnBinderDeadListener { helper = null; binding = false; closePipe(); update() }
    private val shizukuAnswered = Shizuku.OnRequestPermissionResultListener { _, _ -> update() }

    private val recordings = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(all: List<AudioRecordingConfiguration>) {
            recording = all.any { it.clientAudioSource in MicHelper.SOURCES }
            if (!recording) givenUp = false
            onUse()
        }
    }
    private val modes = AudioManager.OnModeChangedListener { onUse() }

    init {
        current = this
        Shizuku.addBinderReceivedListenerSticky(shizukuCame)
        Shizuku.addBinderDeadListener(shizukuWent)
        Shizuku.addRequestPermissionResultListener(shizukuAnswered)
        audio.registerAudioRecordingCallback(recordings, Handler(Looper.getMainLooper()))
        audio.addOnModeChangedListener(c.mainExecutor, modes)
    }

    fun close() {
        stopSound()
        stopHelper()
        if (helper != null || binding) try { Shizuku.unbindUserService(args, connection, true) } catch (_: IllegalStateException) {}
        Shizuku.removeBinderReceivedListener(shizukuCame)
        Shizuku.removeBinderDeadListener(shizukuWent)
        Shizuku.removeRequestPermissionResultListener(shizukuAnswered)
        audio.unregisterAudioRecordingCallback(recordings)
        audio.removeOnModeChangedListener(modes)
        main.cancel()
        current = null
        status.value = MicStatus.OFF
    }

    /** Called when the AirPods, the option or Shizuku change. */
    fun update() {
        val s = Pods.state.value
        val setup = setup(c, options)
        val wanted = setup == MicStatus.READY && s.link == Connection.READY && (s.worn ?: 0) > 0 && !givenUp
        val h = helper
        if (!wanted) {
            stopSound()
            stopHelper()
            status.value = if (givenUp) MicStatus.FAILED else if (setup == MicStatus.READY) MicStatus.WAITING else setup
        } else if (h == null) {
            status.value = MicStatus.WAITING
            if (!binding) { binding = true; Shizuku.bindUserService(args, connection) }
        } else if (!started && failures <= 5) startHelper(h)
    }

    private fun startHelper(h: IMicHelper) {
        val (read, write) = ParcelFileDescriptor.createPipe()
        val error = try { h.start(pods, read, options.callsClosed) } catch (e: RemoteException) { e.message ?: "The helper stopped" }
        read.close()
        if (error != null) {
            write.close()
            Log.w(Pods.TAG, "HD microphone: $error")
            status.value = MicStatus.FAILED
            // Right after connecting, music may not be routed to the AirPods yet.
            if (++failures <= 5) main.launch { delay(3_000); update() }
            return
        }
        failures = 0
        options.callsClosed = false
        started = true
        pipe = ParcelFileDescriptor.AutoCloseOutputStream(write)
        status.value = MicStatus.READY
        onUse()
    }

    private fun stopHelper() {
        if (started) try { helper?.stop(); options.callsClosed = false } catch (_: RemoteException) {}
        closePipe()
    }

    private fun closePipe() {
        started = false
        try { pipe?.close() } catch (_: IOException) {}
        pipe = null
    }

    /** Starts the AirPods' sound when an app records, and stops it after. */
    private fun onUse() {
        if (!started) { if (!givenUp) update(); return }
        val inCall = audio.mode == AudioManager.MODE_IN_COMMUNICATION
        val callChannel = audio.communicationDevice?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        // Remembered first, so a crash cannot leave normal calls without the AirPods.
        val close = inCall || recording && callChannel
        if (close) options.callsClosed = true
        try { if (close || !recording) helper?.closeCallChannel(close) } catch (_: RemoteException) { return }
        if (!close && !recording) options.callsClosed = false
        // Calls need a moment for the channel to close, so begin with the call instead of the recording.
        if (recording || inCall) startSound() else stopSound()
    }

    private fun startSound() {
        if (asking != null) return
        Log.i(Pods.TAG, "HD microphone on")
        status.value = MicStatus.IN_USE
        if (Pods.state.value.conversation == true) { restoreConversation = true; Pods.send(Aap.setConversation(false)) }
        val out = pipe ?: return
        while (pieces.tryReceive().isSuccess) { /* Left over from last time. */ }
        decoding = main.launch(Dispatchers.IO) { decode(out) }
        asking = main.launch {
            lastPiece = 0
            // Refused while the call channel is still closing, and it can stall, so ask again whenever it is silent.
            var silent = 0
            while (true) {
                val before = lastPiece
                Pods.send(listOf(MicStream.start))
                do { delay(1_000) } while (lastPiece != before && System.nanoTime() - lastPiece < 1_000_000_000)
                silent = if (lastPiece != before) 0 else silent + 1
                if (silent == 5) break
                Pods.send(listOf(MicStream.stop))
                delay(100)
            }
            Log.w(Pods.TAG, "HD microphone: the AirPods send no sound")
            // Without this the app would record silence. Its own microphone takes over.
            givenUp = true
            update()
        }
    }

    private fun stopSound() {
        asking ?: return
        Log.i(Pods.TAG, "HD microphone off")
        asking?.cancel()
        asking = null
        decoding?.cancel()
        decoding = null
        Pods.send(listOf(MicStream.stop))
        if (restoreConversation) { restoreConversation = false; Pods.send(Aap.setConversation(true)) }
        if (started) status.value = MicStatus.READY
    }

    /** A frame from the AirPods, on the connection's thread. */
    fun add(frame: ByteArray) {
        for (p in MicStream.pieces(frame)) { lastPiece = System.nanoTime(); pieces.trySend(p) }
    }

    private suspend fun decode(out: OutputStream) = withContext(Dispatchers.IO) {
        try {
            MicDecoder().use { d ->
                for (p in pieces) d.decode(p) { samples ->
                    val bytes = ByteArray(samples.size * 2) { i -> (samples[i / 2].toInt() shr (i % 2 * 8)).toByte() }
                    out.write(bytes)
                }
            }
        } catch (e: IOException) {
            Log.i(Pods.TAG, "HD microphone ended: ${e.message}")
        } catch (e: IllegalStateException) {
            Log.w(Pods.TAG, "Cannot decode the AirPods' sound", e)
        }
    }

    companion object {
        const val SHIZUKU = "moe.shizuku.privileged.api"
        /** Raise when [MicHelper] changes, so Shizuku replaces the running one. */
        private const val VERSION = 1

        val status = MutableStateFlow(MicStatus.OFF)

        /** Set while AirPods are connected. */
        var current: HdMic? = null
            private set

        /** What is missing on the phone, or READY. */
        fun setup(c: Context, o: Options): MicStatus = when {
            !o.hdMic -> MicStatus.OFF
            Shizuku.pingBinder() -> if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) MicStatus.READY else MicStatus.NOT_ALLOWED
            else -> try { c.packageManager.getPackageInfo(SHIZUKU, 0); MicStatus.SHIZUKU_STOPPED } catch (_: PackageManager.NameNotFoundException) { MicStatus.NO_SHIZUKU }
        }
    }
}
