package com.tandembuds.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.BluetoothSocketSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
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
import kotlinx.coroutines.withTimeoutOrNull
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.IOException

/** Holds the control connection for as long as the AirPods stay connected to the phone. */
@SuppressLint("MissingPermission")
class PodService : Service() {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val writing = Mutex()
    private val ears = EarTracker()
    private lateinit var audio: AudioManager
    private lateinit var options: Options
    private var device: BluetoothDevice? = null
    @Volatile private var socket: BluetoothSocket? = null

    private var server: BluetoothServerSocket? = null
    private var mic: HdMic? = null

    private var volumeBefore: Int? = null
    private var volumeLowered = 0
    private var restoreJob: Job? = null

    private lateinit var card: CaseCard
    private var caseChecked = false
    private var gestureJob: Job? = null
    private var sleepPausedAt: Long? = null

    /** Covers every SIM. Only delivered once the phone permission is given. */
    private val calls = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            gestureJob?.cancel()
            if (i.getStringExtra(TelephonyManager.EXTRA_STATE) == TelephonyManager.EXTRA_STATE_RINGING && options.headGestures)
                gestureJob = main.launch { answerWithHead() }
        }
    }

    private val disconnects = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            if (d != null && d.address == device?.address) stopSelf()
        }
    }

    override fun onBind(i: Intent?) = null

    override fun onCreate() {
        audio = getSystemService(AudioManager::class.java)
        options = Options(this)
        card = CaseCard(this)
        registerReceiver(calls, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED), RECEIVER_EXPORTED)
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Connection", NotificationManager.IMPORTANCE_LOW))
        registerReceiver(disconnects, IntentFilter(BluetoothDevice.ACTION_ACL_DISCONNECTED), RECEIVER_EXPORTED)
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        startForeground(1, requiredNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        val d = i?.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        if (d == null) { if (device == null) stopSelf(); return START_NOT_STICKY }
        if (device == null) {
            device = d
            Pods.state.value = PodState(link = Connection.CONNECTING, name = d.alias ?: d.name ?: "AirPods", case = options.lastCase)
            mic = HdMic(applicationContext, d, options)
            main.launch { Pods.state.collect(::onState) }
            io.launch { stayConnected(d) }
            startCaseScan()
            server = try {
                Link.serve(getSystemService(BluetoothManager::class.java).adapter) { command ->
                    (command == Link.RELEASE).also { if (it) Pods.release(applicationContext) }
                }
            } catch (e: IOException) { Log.w(Pods.TAG, "Computers cannot reach this phone", e); null }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Recorder.stop()
        mic?.close()
        Pods.sender = null
        restoreVolume()
        unregisterReceiver(disconnects)
        unregisterReceiver(calls)
        card.hide()
        try { if (Pods.canScan(this)) scanner()?.stopScan(caseScan) } catch (_: IllegalStateException) {}
        socket?.closeQuietly()
        try { server?.close() } catch (_: IOException) {}
        io.cancel()
        main.cancel()
        Pods.state.update { it.copy(link = if (it.link == Connection.FAILED) Connection.FAILED else Connection.DISCONNECTED, worn = null, inCase = null) }
        publish()
    }

    // ---- case battery ----

    private val caseScan = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            if (r.rssi < -75) return
            val data = r.scanRecord?.getManufacturerSpecificData(APPLE) ?: return
            Pods.state.update { s -> Aap.caseFromBroadcast(data, s)?.let { s.copy(case = it) } ?: s }
        }
    }

    private fun scanner() = getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner

    private fun startCaseScan() {
        if (!Pods.canScan(this)) return
        val filter = ScanFilter.Builder().setManufacturerData(APPLE, byteArrayOf(7, 25, 1)).build()
        try {
            scanner()?.startScan(listOf(filter), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(), caseScan)
        } catch (e: IllegalStateException) { Log.w(Pods.TAG, "Cannot listen for the case", e) }
    }

    // ---- connection ----

    private suspend fun stayConnected(d: BluetoothDevice) {
        var failures = 0
        while (failures < RETRY_SECONDS.size) {
            // The AirPods refuse this channel for a moment after connecting, so later tries wait longer.
            delay(RETRY_SECONDS[failures] * 1000L)
            Pods.state.update { it.copy(link = Connection.CONNECTING) }
            val worked = try { runSession(d) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                // Hidden APIs can fail in many ways; none of them should close the app.
                Log.w(Pods.TAG, "Connection attempt ${failures + 1} failed", e)
                false
            }
            if (!io.isActive) return
            Pods.sender = null
            failures = if (worked) 1 else failures + 1
        }
        Pods.state.update { it.copy(link = Connection.FAILED) }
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
        var setup: Job? = null
        Pods.state.update { it.copy(motionService = null) }
        // connect() and read() have no timeout of their own; closing the socket ends them.
        val watchdog = io.launch { delay(12_000); if (!answered) s.closeQuietly() }
        try {
            s.connect()
            write(s, listOf(Aap.handshake))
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
                    Pods.state.update { it.copy(link = Connection.READY) }
                    Log.i(Pods.TAG, "Connected")
                    setup = io.launch { setUp(s) }
                }
                val frame = buffer.copyOf(n)
                Aap.describe(frame)?.let { Log.i(Pods.TAG, it) }
                if (MicStream.isFrame(frame)) { mic?.add(frame); Recorder.add(frame); continue }
                val turn = Motion.sample(frame, Pods.state.value.motionService)
                if (turn != null) { Pods.motion.tryEmit(Triple(turn.first, turn.second, SystemClock.elapsedRealtime())); continue }
                Motion.service(frame)?.let { id ->
                    Log.i(Pods.TAG, "Head motion is service $id")
                    Pods.state.update { it.copy(motionService = id) }
                }
                Pods.state.update { Aap.reduce(it, frame) }
                if (Aap.fellAsleep(frame)) main.launch { onAsleep() }
                Aap.speech(frame)?.let { main.launch { onSpeech(it) } }
            }
        } catch (e: IOException) {
            if (answered) return true
            throw e
        } finally {
            watchdog.cancel()
            setup?.cancel()
            s.closeQuietly()
        }
    }

    /** AirPods 5 answer the first of these with battery only and send their settings after a later one, so repeat until they do. */
    private suspend fun setUp(s: BluetoothSocket) {
        try {
            repeat(10) { attempt ->
                for (f in Aap.setup) { write(s, listOf(f)); delay(100) }
                delay(500)
                val now = Pods.state.value
                if (now.mode != null && now.left ?: now.right != null) { write(s, listOf(Motion.askServices)); return }
                Log.i(Pods.TAG, "No settings yet after try ${attempt + 1}")
            }
        } catch (e: IOException) { Log.w(Pods.TAG, "Setup failed: ${e.message}") }
    }

    private suspend fun write(s: BluetoothSocket, frames: List<ByteArray>) = writing.withLock {
        for (f in frames) { s.outputStream.write(f); s.outputStream.flush() }
    }

    private fun BluetoothSocket.closeQuietly() { try { close() } catch (_: IOException) {} }

    // ---- reactions (main thread) ----

    private fun onState(s: PodState) {
        if (s.case?.remembered == false) options.lastCase = s.case
        s.worn?.let { worn ->
            val action = ears.update(worn, audio.isMusicActive, SystemClock.elapsedRealtime())
            if (action != null && options.autoPause) {
                Log.i(Pods.TAG, "Worn: $worn, $action")
                press(if (action == EarTracker.Action.PAUSE) KeyEvent.KEYCODE_MEDIA_PAUSE else KeyEvent.KEYCODE_MEDIA_PLAY)
            }
        }
        card.update(s)
        mic?.update()
        // With both buds out of the ears and one in the case, the AirPods can only have connected because the case was opened.
        if (!caseChecked && s.link == Connection.READY && s.inCase != null && (s.left ?: s.right) != null) {
            caseChecked = true
            if (s.worn == 0 && s.inCase > 0 && options.casePopup) card.show(s)
        }
        publish()
    }

    private fun onAsleep() {
        val now = SystemClock.elapsedRealtime()
        // The AirPods may repeat this; do not stop music that was started again on purpose.
        if (sleepPausedAt.let { it != null && now - it < 5 * 60_000 } || !audio.isMusicActive) return
        sleepPausedAt = now
        Log.i(Pods.TAG, "Asleep, pausing")
        press(KeyEvent.KEYCODE_MEDIA_PAUSE)
    }

    /** Nod answers, shake declines. Cancelled as soon as the call stops ringing. */
    @Suppress("DEPRECATION") // The replacement is only for the phone's own calling app.
    private suspend fun answerWithHead() {
        if (!Pods.canAnswerCalls(this) || (Pods.state.value.worn ?: 0) == 0) return
        // Another call may be active: answering or declining would then act on the wrong one.
        fun onlyRinging() = audio.mode == AudioManager.MODE_RINGTONE
        withTimeoutOrNull(1_500) { while (!onlyRinging()) delay(100) } ?: return
        val gesture = Pods.awaitGesture(30_000)
        Log.i(Pods.TAG, "Call: $gesture")
        if (gesture == null || !onlyRinging()) return
        val telecom = getSystemService(TelecomManager::class.java)
        try {
            if (gesture == Gesture.NOD) telecom.acceptRingingCall() else telecom.endCall()
        } catch (e: SecurityException) { Log.w(Pods.TAG, "Not allowed to control the call", e) }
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
        Shortcuts.refresh(this)
    }

    /** Android demands a notification for this service, but never shows it: the app does not ask to send any. */
    private fun requiredNotification() = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_buds).build()

    companion object {
        private const val APPLE = 0x004C
        private const val CHANNEL = "connection"
        private val RETRY_SECONDS = listOf(1, 2, 4, 8, 15, 30)
        val QUICK_MODES = listOf(Mode.NOISE_CANCELLATION, Mode.ADAPTIVE, Mode.TRANSPARENCY)

        fun openApp(c: Context): PendingIntent =
            PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

        fun batteryLine(c: Context, s: PodState) = listOf("L" to s.left, "R" to s.right, "Case" to s.case)
            .mapNotNull { (n, b) ->
                b?.let { "$n ${it.percent}%" + if (it.charging) "⚡" else if (it.remembered) " (last ${Options(c).lastCaseTime(c)})" else "" }
            }.joinToString("  ·  ")
    }
}
