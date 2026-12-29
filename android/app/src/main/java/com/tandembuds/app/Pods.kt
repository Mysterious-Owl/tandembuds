package com.tandembuds.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.lsposed.hiddenapibypass.HiddenApiBypass

enum class Move(val label: String) { HERE("Connecting…"), TO_COMPUTER("Moving to laptop…") }

/** Shared between the service, the screen, the tile and the widget. */
object Pods {
    const val TAG = "TandemBuds"
    val state = MutableStateFlow(PodState())

    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Set while the service holds a working connection. */
    @Volatile var sender: ((List<ByteArray>) -> Unit)? = null
    fun send(frames: List<ByteArray>) { sender?.invoke(frames) }

    private var modeCheck: Job? = null

    /** Shows [m] at once, asks again if the AirPods do not confirm it, and gives up after a second try. */
    fun setMode(m: Mode) {
        modeCheck?.cancel()
        state.update { it.copy(pendingMode = m.takeIf { _ -> it.mode != m }, modeRefused = false) }
        modeCheck = background.launch {
            repeat(2) {
                send(Aap.setMode(m))
                delay(2_000)
                if (state.value.mode == m) return@launch
            }
            Log.w(TAG, "$m not confirmed, still ${state.value.mode}")
            state.update { it.copy(pendingMode = null, modeRefused = true) }
        }
    }

    // The AirPods do not confirm these, so the new value is shown as soon as it is sent.
    fun setConversation(on: Boolean) { state.update { it.copy(conversation = on) }; send(Aap.setConversation(on)) }
    fun setAdaptiveNoise(level: Int) { state.update { it.copy(adaptiveNoise = level) }; send(Aap.setAdaptiveNoise(level)) }
    fun setEq(e: Eq) { state.update { it.copy(eq = e) }; send(Aap.setEq(e)) }

    fun set(s: Setting, value: Int) { state.update { it.copy(settings = it.settings + (s to value)) }; send(Aap.set(s, value)) }
    fun rename(name: String) { state.update { it.copy(name = name) }; send(Aap.rename(name)) }

    /** Head rotation from the AirPods: horizontal, vertical and when it arrived. */
    val motion = MutableSharedFlow<Triple<Int, Int, Long>>(extraBufferCapacity = 64)
    private val watching = Mutex()
    private var motionRequests = 0

    /** Watches for a nod or head shake; null if neither came in time. The stream only runs meanwhile. */
    suspend fun awaitGesture(ms: Long): Gesture? = watching.withLock {
        val service = state.value.motionService ?: return null
        val detector = GestureDetector()
        var samples = 0
        try {
            send(listOf(Motion.control(service, ++motionRequests, start = true)))
            withTimeoutOrNull(ms) { motion.mapNotNull { (h, v, at) -> samples++; detector.add(h, v, at) }.first() }
        } finally {
            Log.i(TAG, "Head motion: $samples samples")
            send(listOf(Motion.control(service, ++motionRequests, start = false)))
        }
    }

    /** Whether Bluetooth is on, for the screen. */
    val bluetooth = MutableStateFlow(true)
    fun checkBluetooth(c: Context): Boolean =
        (c.getSystemService(BluetoothManager::class.java).adapter?.isEnabled == true).also { bluetooth.value = it }
    val turnOnBluetooth get() = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)

    fun canAnswerCalls(c: Context) = CALL_PERMISSIONS.all { granted(c, it) }
    val CALL_PERMISSIONS = arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS)
    fun canUseBluetooth(c: Context) = granted(c, Manifest.permission.BLUETOOTH_CONNECT)
    fun canScan(c: Context) = granted(c, Manifest.permission.BLUETOOTH_SCAN)
    private fun granted(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun isAirPods(d: BluetoothDevice) = d.uuids?.any { it.toString().equals(Aap.SERVICE_UUID, true) } == true

    fun start(c: Context, d: BluetoothDevice) {
        try {
            c.startForegroundService(Intent(c, PodService::class.java).putExtra(BluetoothDevice.EXTRA_DEVICE, d))
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Not allowed to start in the background; open the app to connect", e)
        }
    }

    /** Starts the service if AirPods are already playing through this phone. */
    @SuppressLint("MissingPermission")
    fun startIfConnected(c: Context) {
        if (!canUseBluetooth(c) || state.value.link in listOf(Connection.CONNECTING, Connection.READY)) return
        val app = c.applicationContext
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter ?: return
        adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                proxy.connectedDevices.firstOrNull(::isAirPods)?.let { start(app, it) }
                adapter.closeProfileProxy(profile, proxy)
            }
            override fun onServiceDisconnected(profile: Int) {}
        }, BluetoothProfile.A2DP)
    }

    /** Set while the AirPods are on their way. Further requests are ignored until it ends, so taps cannot pile up. */
    val moving = MutableStateFlow<Move?>(null)

    /** Brings paired AirPods to this phone. If a computer has them, it is asked to let go. */
    fun useHere(c: Context) = move(c, Move.HERE) { app ->
        callProfiles(app, "connect")
        val asked = background.async { Link.ask(app, Link.RELEASE) }
        if (!arrives(4_000) && asked.await()) callProfiles(app, "connect")
        arrives(10_000)
    }

    /** Hands the AirPods to a paired computer. They stay here if no computer answers. */
    fun sendToComputer(c: Context) = move(c, Move.TO_COMPUTER) { app ->
        Link.ask(app, Link.TAKE).also { ok ->
            if (ok) {
                release(app)
                withTimeoutOrNull(5_000) { state.first { it.link == Connection.DISCONNECTED } }
            }
        }
    }

    private suspend fun arrives(ms: Long) = withTimeoutOrNull(ms) { state.first { it.link == Connection.READY } } != null

    private fun move(c: Context, to: Move, work: suspend (Context) -> Boolean) {
        val app = c.applicationContext
        if (!moving.compareAndSet(null, to)) return
        moveFailed.value = null
        Shortcuts.refresh(app)
        background.launch {
            val ok = try { work(app) } catch (e: Exception) { Log.w(TAG, "$to failed", e); false }
            Log.i(TAG, "$to: ${if (ok) "done" else "failed"}")
            if (!ok) moveFailed.value = to
            // Also swallows a last impatient tap made just as the move finishes.
            delay(1_000)
            moving.value = null
            Shortcuts.refresh(app)
        }
    }

    val moveFailed = MutableStateFlow<Move?>(null)

    fun release(c: Context) {
        callProfiles(c, "disconnect")
        c.stopService(Intent(c, PodService::class.java))
    }

    /**
     * Android has no public call to connect or disconnect headphones, so this uses the hidden ones.
     * One UI 9 refuses the headset (calls) half; the AirPods open that themselves once music is connected.
     */
    @SuppressLint("MissingPermission")
    private fun callProfiles(app: Context, method: String) {
        if (!canUseBluetooth(app)) return
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter ?: return
        val pods = adapter.bondedDevices?.firstOrNull(::isAirPods) ?: return
        for ((id, type) in listOf(BluetoothProfile.A2DP to BluetoothA2dp::class.java, BluetoothProfile.HEADSET to BluetoothHeadset::class.java))
            adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    try {
                        Log.i(TAG, "${type.simpleName}.$method: ${HiddenApiBypass.invoke(type, proxy, method, pods)}")
                    } catch (e: Exception) { Log.w(TAG, "${type.simpleName}.$method refused: ${e.cause ?: e}") }
                    adapter.closeProfileProxy(profile, proxy)
                }
                override fun onServiceDisconnected(profile: Int) {}
            }, id)
    }
}

/** On/off options kept on the phone. */
class Options(c: Context) {
    private val p = c.getSharedPreferences("options", Context.MODE_PRIVATE)
    var hdMic by Flag("hdMic", false)
    /** The Bluetooth call channel is closed for the HD microphone, and must be opened again. */
    var callsClosed by Flag("callsClosed", false)
    var autoPause by Flag("autoPause")
    var quietWhenTalking by Flag("quietWhenTalking")
    // Off until turned on, because they need extra permissions.
    var casePopup by Flag("casePopup", false)
    var headGestures by Flag("headGestures", false)

    /** The case only reports while a bud is inside, so its level is kept for the next connection. */
    var lastCase: Battery?
        get() = p.getInt("lastCase", -1).takeIf { it >= 0 }?.let { Battery(it, charging = false, remembered = true) }
        set(b) {
            val now = System.currentTimeMillis()
            if (b != null && (b.percent != p.getInt("lastCase", -1) || now - p.getLong("lastCaseAt", 0) > 60_000))
                p.edit().putInt("lastCase", b.percent).putLong("lastCaseAt", now).apply()
        }

    /** When the case last reported: the time if that was today, otherwise the date. */
    fun lastCaseTime(c: Context): String {
        val at = p.getLong("lastCaseAt", 0)
        if (at == 0L) return "known"
        return if (DateUtils.isToday(at)) DateFormat.getTimeFormat(c).format(at) else DateUtils.formatDateTime(c, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
    }

    private inner class Flag(val key: String, val default: Boolean = true) {
        operator fun getValue(o: Any?, k: Any?) = p.getBoolean(key, default)
        operator fun setValue(o: Any?, k: Any?, v: Boolean) = p.edit().putBoolean(key, v).apply()
    }
}
