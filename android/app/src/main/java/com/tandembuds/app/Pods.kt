package com.tandembuds.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import org.lsposed.hiddenapibypass.HiddenApiBypass

/** Shared between the service, the screen, the tile and the widget. */
object Pods {
    const val TAG = "TandemBuds"
    val state = MutableStateFlow(PodState())

    /** Set while the service holds a working connection. */
    @Volatile var sender: ((List<ByteArray>) -> Unit)? = null
    fun send(frames: List<ByteArray>) { sender?.invoke(frames) }

    fun canUseBluetooth(c: Context) =
        c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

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
        if (!canUseBluetooth(c) || state.value.link in listOf(Link.CONNECTING, Link.READY)) return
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

    /**
     * Brings paired AirPods to this phone, also when another device is using them. Android has no public call for this.
     * [done] gets false if the phone refused both the music and the call connection.
     */
    @SuppressLint("MissingPermission")
    fun useHere(c: Context, done: (Boolean) -> Unit) {
        val app = c.applicationContext
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        val pods = if (canUseBluetooth(c)) adapter?.bondedDevices?.firstOrNull(::isAirPods) else null
        if (pods == null) { done(false); return }
        val profiles = listOf(BluetoothProfile.A2DP to BluetoothA2dp::class.java, BluetoothProfile.HEADSET to BluetoothHeadset::class.java)
        var waiting = profiles.size
        var accepted = false
        for ((id, type) in profiles) adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                val ok = try { HiddenApiBypass.invoke(type, proxy, "connect", pods) == true } catch (e: Exception) {
                    Log.w(TAG, "${type.simpleName}.connect failed", e)
                    false
                }
                Log.i(TAG, "${type.simpleName}.connect accepted: $ok")
                accepted = accepted || ok
                adapter.closeProfileProxy(profile, proxy)
                if (--waiting == 0) done(accepted)
            }
            override fun onServiceDisconnected(profile: Int) {}
        }, id)
    }
}

/** On/off options kept on the phone. */
class Options(c: Context) {
    private val p = c.getSharedPreferences("options", Context.MODE_PRIVATE)
    var autoPause by Flag("autoPause")
    var quietWhenTalking by Flag("quietWhenTalking")
    var lowBattery by Flag("lowBattery")

    private inner class Flag(val key: String) {
        operator fun getValue(o: Any?, k: Any?) = p.getBoolean(key, true)
        operator fun setValue(o: Any?, k: Any?, v: Boolean) = p.edit().putBoolean(key, v).apply()
    }
}
