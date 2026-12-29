package com.tandembuds.app

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Runs outside the app, as Android's debug user, which may supply sound as other apps' microphone. An ordinary app may not.
 * It uses the audio policy interface Android has for this; hidden calls are allowed in this process.
 */
@SuppressLint("PrivateApi", "SoonBlockedPrivateApi", "DiscouragedPrivateApi", "MissingPermission", "BlockedPrivateApi")
class MicHelper : IMicHelper.Stub() {
    private val context: Context by lazy(::becomeShell)
    private var policy: Any? = null
    private var pods: BluetoothDevice? = null
    private var sound: ParcelFileDescriptor? = null
    private var callsClosed = false
    private val headset: BluetoothProfile by lazy(::openHeadset)

    override fun destroy() { stop(); exitProcess(0) }

    override fun start(pods: BluetoothDevice, sound: ParcelFileDescriptor, repairCalls: Boolean): String? = synchronized(this) {
        stop()
        try {
            context
            this.pods = pods
            this.sound = sound
            if (repairCalls) setCalls(true)
            val track = register()
            Thread({ feed(track, sound) }, "TandemBuds mic").start()
            null
        } catch (e: Throwable) {
            val cause = if (e is InvocationTargetException) e.cause ?: e else e
            Log.w(TAG, "Cannot supply the microphone", cause)
            stop()
            cause.message ?: cause.javaClass.simpleName
        }
    }

    override fun closeCallChannel(closed: Boolean) = synchronized(this) {
        if (closed != callsClosed && pods != null) { callsClosed = closed; setCalls(!closed) }
    }

    override fun stop() = synchronized(this) {
        closeCallChannel(false)
        policy?.let { p -> AudioManager::class.java.getDeclaredMethod("unregisterAudioPolicyAsyncStatic", POLICY).apply { isAccessible = true }.invoke(null, p) }
        policy = null
        try { sound?.close() } catch (_: IOException) {}
        sound = null
        pods = null
    }

    /** Two routes: our sound to recording apps, and call sound to the AirPods' music channel. */
    private fun register(): AudioTrack {
        val inject = newRule().apply {
            call("setTargetMixRole", Int::class.java to 1) // Injector
            for (source in SOURCES) {
                val wanted = AudioAttributes.Builder().apply { call("setCapturePreset", Int::class.java to source) }.build()
                call("addMixRule", Int::class.java to 2, Any::class.java to wanted) // Match by recording type
            }
        }
        val mic = mix(inject, AudioFormat.CHANNEL_OUT_MONO, flags = 2, device = null) // Loop back
        val builder = Class.forName("$PACKAGE.AudioPolicy\$Builder").getConstructor(Context::class.java).newInstance(context)
        builder.call("addMix", MIX to mic)
        val music = context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } ?: throw IllegalStateException("The AirPods are not playing through this phone")
        val calls = newRule().apply {
            val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build()
            call("addRule", AudioAttributes::class.java to attributes, Int::class.java to 1) // Match by usage
        }
        builder.call("addMix", MIX to mix(calls, AudioFormat.CHANNEL_OUT_STEREO, flags = 1, device = music)) // Play on the device
        val p = builder.call("build")!!
        val result = AudioManager::class.java.getDeclaredMethod("registerAudioPolicyStatic", POLICY).apply { isAccessible = true }.invoke(null, p)
        check(result == 0) { "Android refused ($result)" }
        policy = p
        return (p.call("createAudioTrackSource", MIX to mic) as AudioTrack).apply { play() }
    }

    private fun newRule() = Class.forName("$PACKAGE.AudioMixingRule\$Builder").getConstructor().newInstance()

    private fun mix(rule: Any, channels: Int, flags: Int, device: AudioDeviceInfo?): Any {
        val built = rule.call("build")!!
        val b = Class.forName("$PACKAGE.AudioMix\$Builder").getConstructor(built.javaClass).newInstance(built)
        b.call("setFormat", AudioFormat::class.java to
            AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(channels).build())
        b.call("setRouteFlags", Int::class.java to flags)
        if (device != null) b.call("setDevice", AudioDeviceInfo::class.java to device)
        return b.call("build")!!
    }

    /** Copies the pipe to the track until the app closes it or dies, then puts everything back. */
    private fun feed(track: AudioTrack, pipe: ParcelFileDescriptor) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
                val buffer = ByteArray(BYTES_PER_MS * 10)
                while (true) {
                    // The AirPods' clock differs from the phone's, so sound can slowly pile up. Skip some rather than lag behind.
                    if (input.available() > BYTES_PER_MS * 150) input.skip(input.available() - BYTES_PER_MS * 50L)
                    var n = 0
                    while (n < buffer.size) { val r = input.read(buffer, n, buffer.size - n); if (r < 0) return; n += r }
                    if (track.write(buffer, 0, n) < 0) return
                }
            }
        } catch (e: IOException) {
            Log.i(TAG, "Sound ended: ${e.message}")
        } finally {
            track.release()
            synchronized(this) { if (sound === pipe) stop() }
        }
    }

    private fun setCalls(on: Boolean) {
        try {
            val m = BluetoothHeadset::class.java.getMethod("setConnectionPolicy", BluetoothDevice::class.java, Int::class.java)
            Log.i(TAG, "Call channel ${if (on) "open" else "closed"}: ${m.invoke(headset, pods, if (on) 100 else 0)}")
        } catch (e: Exception) { Log.w(TAG, "Cannot change the call channel", e) }
    }

    private fun openHeadset(): BluetoothProfile {
        var proxy: BluetoothProfile? = null
        val ready = CountDownLatch(1)
        context.getSystemService(BluetoothManager::class.java).adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, p: BluetoothProfile) { proxy = p; ready.countDown() }
            override fun onServiceDisconnected(profile: Int) {}
        }, BluetoothProfile.HEADSET)
        ready.await(5, TimeUnit.SECONDS)
        return proxy ?: throw IllegalStateException("Bluetooth did not answer")
    }

    /** Android checks that the calling package belongs to the calling user, so this process presents itself as the debug shell. */
    private fun becomeShell(): Context {
        val threads = Class.forName("android.app.ActivityThread")
        // On a plain start, as in tests, Shizuku has not prepared these.
        val thread = threads.getMethod("currentActivityThread").invoke(null) ?: onMain { threads.getMethod("systemMain").invoke(null) }!!
        val shell = ShellContext(threads.getMethod("getSystemContext").invoke(thread) as Context)
        val app = object : Application() {
            override fun getAttributionSource() = shell.attributionSource
            override fun getOpPackageName() = SHELL
            override fun getPackageName() = SHELL
        }
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, shell)
        threads.getDeclaredField("mInitialApplication").apply { isAccessible = true }.set(thread, app)
        val bind = Class.forName("android.app.ActivityThread\$AppBindData")
        val data = bind.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        bind.getDeclaredField("appInfo").apply { isAccessible = true }.set(data, ApplicationInfo().apply { packageName = SHELL })
        threads.getDeclaredField("mBoundApplication").apply { isAccessible = true }.set(thread, data)
        // Bluetooth is only usable after this. It fails harmlessly if it already ran.
        try { threads.getDeclaredMethod("initializeMainlineModules").apply { isAccessible = true }.invoke(null) } catch (_: InvocationTargetException) {}
        return shell
    }

    private fun onMain(work: () -> Any?): Any? {
        if (Looper.myLooper() == Looper.getMainLooper()) return work()
        var result: Any? = null
        val done = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post { result = work(); done.countDown() }
        done.await()
        return result
    }

    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName() = SHELL
        override fun getOpPackageName() = SHELL
        override fun getAttributionSource() = AttributionSource.Builder(Process.myUid()).setPackageName(SHELL).build()
        override fun getApplicationContext() = this
    }

    companion object {
        const val RATE = 48_000
        const val BYTES_PER_MS = RATE * 2 / 1000
        private const val TAG = "TandemBudsMic"
        private const val SHELL = "com.android.shell"
        private const val PACKAGE = "android.media.audiopolicy"
        private val POLICY by lazy { Class.forName("$PACKAGE.AudioPolicy") }
        private val MIX by lazy { Class.forName("$PACKAGE.AudioMix") }
        /** Not camera video or raw recording: those apps ask for the phone's own microphones on purpose. */
        val SOURCES = listOf(MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.VOICE_COMMUNICATION)

        private fun Any.call(name: String, vararg args: Pair<Class<*>, Any>): Any? =
            javaClass.getMethod(name, *args.map { it.first }.toTypedArray()).invoke(this, *args.map { it.second }.toTypedArray())
    }
}
