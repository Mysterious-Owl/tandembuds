package com.tandembuds.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.bluetooth.BluetoothSocketSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.IOException

/** Holds the control connection for as long as the AirPods stay connected to the phone. */
@SuppressLint("MissingPermission")
class PodService : Service() {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val writing = Mutex()
    private val ears = EarTracker()
    private val lowBattery = LowBatteryTracker()
    private lateinit var audio: AudioManager
    private lateinit var notifications: NotificationManager
    private lateinit var options: Options
    private var device: BluetoothDevice? = null
    @Volatile private var socket: BluetoothSocket? = null

    private var volumeBefore: Int? = null
    private var volumeLowered = 0
    private var restoreJob: Job? = null

    private val disconnects = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            if (d != null && d.address == device?.address) stopSelf()
        }
    }

    override fun onBind(i: Intent?) = null

    override fun onCreate() {
        audio = getSystemService(AudioManager::class.java)
        notifications = getSystemService(NotificationManager::class.java)
        options = Options(this)
        notifications.createNotificationChannel(NotificationChannel(STATUS, "Battery and controls", NotificationManager.IMPORTANCE_LOW))
        notifications.createNotificationChannel(NotificationChannel(ALERTS, "Low battery", NotificationManager.IMPORTANCE_DEFAULT))
        registerReceiver(disconnects, IntentFilter(BluetoothDevice.ACTION_ACL_DISCONNECTED), RECEIVER_EXPORTED)
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        startForeground(1, statusNotification(Pods.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        val d = i?.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        if (d == null) { if (device == null) stopSelf(); return START_NOT_STICKY }
        if (device == null) {
            device = d
            Pods.state.value = PodState(link = Link.CONNECTING, name = d.alias ?: d.name ?: "AirPods")
            main.launch { Pods.state.collect(::onState) }
            io.launch { stayConnected(d) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Pods.sender = null
        restoreVolume()
        unregisterReceiver(disconnects)
        socket?.closeQuietly()
        io.cancel()
        main.cancel()
        Pods.state.update { it.copy(link = if (it.link == Link.FAILED) Link.FAILED else Link.DISCONNECTED, worn = null) }
        publish()
    }

    // ---- connection ----

    private suspend fun stayConnected(d: BluetoothDevice) {
        var failures = 0
        while (failures < RETRY_SECONDS.size) {
            // The AirPods refuse this channel for a moment after connecting, so later tries wait longer.
            delay(RETRY_SECONDS[failures] * 1000L)
            Pods.state.update { it.copy(link = Link.CONNECTING) }
            val worked = try { runSession(d) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                // Hidden APIs can fail in many ways; none of them should close the app.
                Log.w(Pods.TAG, "Connection attempt ${failures + 1} failed", e)
                false
            }
            if (!io.isActive) return
            Pods.sender = null
            failures = if (worked) 1 else failures + 1
        }
        Pods.state.update { it.copy(link = Link.FAILED) }
        main.launch { stopSelf() }
    }

    private fun openSocket(d: BluetoothDevice): BluetoothSocket {
        if (Build.VERSION.SDK_INT < 37) throw IOException("Needs Android 17")
        return try {
            d.createUsingSocketSettings(
                BluetoothSocketSettings.Builder()
                    .setSocketType(BluetoothSocket.TYPE_L2CAP).setL2capPsm(Aap.PSM)
                    .setAuthenticationRequired(false).setEncryptionRequired(false).build()
            )
        } catch (e: IllegalArgumentException) {
            // One UI 9 lists TYPE_L2CAP but rejects it ("invalid socketType - 3").
            Log.i(Pods.TAG, "Official API refused, using the hidden one: ${e.message}")
            HiddenApiBypass.invoke(BluetoothDevice::class.java, d, "createInsecureL2capSocket", Aap.PSM) as BluetoothSocket
        }
    }

    /** @return whether the AirPods answered before the connection ended. */
    private suspend fun runSession(d: BluetoothDevice): Boolean {
        val s = openSocket(d)
        socket = s
        var answered = false
        // connect() and read() have no timeout of their own; closing the socket ends them.
        val watchdog = io.launch { delay(12_000); if (!answered) s.closeQuietly() }
        try {
            s.connect()
            write(s, listOf(Aap.handshake) + Aap.setup)
            val buffer = ByteArray(2048)
            while (true) {
                val n = s.inputStream.read(buffer)
                if (n < 0) return answered
                if (!answered) {
                    answered = true
                    Pods.sender = { frames ->
                        io.launch {
                            try { write(s, frames) } catch (e: IOException) { Log.w(Pods.TAG, "Send failed: ${e.message}") }
                        }
                    }
                    Pods.state.update { it.copy(link = Link.READY) }
                    Log.i(Pods.TAG, "Connected")
                }
                val frame = buffer.copyOf(n)
                Pods.state.update { Aap.reduce(it, frame) }
                Aap.speech(frame)?.let { main.launch { onSpeech(it) } }
            }
        } catch (e: IOException) {
            if (answered) return true
            throw e
        } finally {
            watchdog.cancel()
            s.closeQuietly()
        }
    }

    private suspend fun write(s: BluetoothSocket, frames: List<ByteArray>) = writing.withLock {
        for (f in frames) { s.outputStream.write(f); s.outputStream.flush() }
    }

    private fun BluetoothSocket.closeQuietly() { try { close() } catch (_: IOException) {} }

    // ---- reactions (main thread) ----

    private fun onState(s: PodState) {
        s.worn?.let { worn ->
            val action = ears.update(worn, audio.isMusicActive, SystemClock.elapsedRealtime())
            if (action != null && options.autoPause) {
                Log.i(Pods.TAG, "Worn: $worn, $action")
                press(if (action == EarTracker.Action.PAUSE) KeyEvent.KEYCODE_MEDIA_PAUSE else KeyEvent.KEYCODE_MEDIA_PLAY)
            }
        }
        val low = listOf("Left" to s.left, "Right" to s.right).filter { (part, b) -> lowBattery.update(part, b) }
        if (low.isNotEmpty() && options.lowBattery) notifications.notify(
            2, Notification.Builder(this, ALERTS).setSmallIcon(R.drawable.ic_buds).setContentTitle("${s.name} battery is low")
                .setContentText(low.joinToString { (part, b) -> "$part ${b?.percent}%" }).setContentIntent(openApp(this)).setAutoCancel(true).build()
        )
        publish()
    }

    private fun press(key: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
    }

    /** Lowers the music while the wearer talks. AirPods only report speech; the phone changes the volume. */
    private fun onSpeech(e: Speech) {
        restoreJob?.cancel()
        when (e) {
            Speech.START -> {
                if (volumeBefore == null && options.quietWhenTalking && audio.isMusicActive) {
                    val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    volumeBefore = now
                    volumeLowered = (now * 0.35f).toInt().coerceAtLeast(1).coerceAtMost(now)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, volumeLowered, 0)
                }
                restoreIn(60_000)
            }
            // With one bud in, the final "stopped" message is often lost, so do not wait for it long.
            Speech.HOLD -> restoreIn(4_000)
            Speech.STOP -> restoreVolume()
        }
    }

    private fun restoreIn(ms: Long) { restoreJob = main.launch { delay(ms); restoreVolume() } }

    private fun restoreVolume() {
        val v = volumeBefore ?: return
        volumeBefore = null
        // Leave it alone if the user changed the volume meanwhile.
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == volumeLowered) audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
    }

    // ---- what the user sees outside the app ----

    private fun publish() {
        val s = Pods.state.value
        if (s.link == Link.CONNECTING || s.link == Link.READY) notifications.notify(1, statusNotification(s))
        ModeTile.refresh(this)
        PodWidget.refresh(this)
    }

    private fun statusNotification(s: PodState): Notification {
        val b = Notification.Builder(this, STATUS).setSmallIcon(R.drawable.ic_buds).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(openApp(this)).setContentTitle(batteryLine(s).ifEmpty { s.name })
            .setContentText(if (s.link == Link.READY) s.mode?.label ?: "Connected" else "Connecting…")
        if (s.mode != null) for (m in QUICK_MODES) if (m != s.mode)
            b.addAction(Notification.Action.Builder(null, m.label, ModeReceiver.intent(this, m)).build())
        return b.build()
    }

    companion object {
        private const val STATUS = "status"
        private const val ALERTS = "alerts"
        private val RETRY_SECONDS = listOf(1, 2, 4, 8, 15, 30)
        val QUICK_MODES = listOf(Mode.NOISE_CANCELLATION, Mode.ADAPTIVE, Mode.TRANSPARENCY)

        fun openApp(c: Context): PendingIntent =
            PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

        fun batteryLine(s: PodState) = listOf("L" to s.left, "R" to s.right, "Case" to s.case)
            .mapNotNull { (n, b) -> b?.let { "$n ${it.percent}%" + if (it.charging) "⚡" else "" } }.joinToString("  ·  ")
    }
}
