package com.tandembuds.app

import android.app.Application
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.View
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

object Shortcuts {
    fun refresh(c: Context) { ModeTile.refresh(c); PodWidget.refresh(c) }
}

/** Shows when Bluetooth is turned on or off. Android only tells apps that are already running. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { Pods.checkBluetooth(c); Shortcuts.refresh(c) }
        }, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), RECEIVER_EXPORTED)
    }
}

/** Asks to turn Bluetooth on, for the widget and the tile, then shows the result there. */
class TurnOnActivity : ComponentActivity() {
    private val ask = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { Shortcuts.refresh(applicationContext); finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The button may be out of date.
        if (Pods.checkBluetooth(this)) { Shortcuts.refresh(applicationContext); finish() }
        else if (savedInstanceState == null) ask.launch(Pods.turnOnBluetooth)
    }

    companion object {
        fun intent(c: Context): PendingIntent = PendingIntent.getActivity(c, 1, Intent(c, TurnOnActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    }
}

/** Starts the service when AirPods connect. Any device coming or going also shows whether Bluetooth is on. */
class BluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Shortcuts.refresh(c)
        if (i.action != BluetoothDevice.ACTION_ACL_CONNECTED || !Pods.canUseBluetooth(c)) return
        val d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        if (Pods.isAirPods(d)) Pods.start(c, d)
    }
}

/** Buttons in the widget. */
class ModeReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            USE_HERE -> if (Pods.checkBluetooth(c)) Pods.useHere(c) else Shortcuts.refresh(c)
            // No goAsync here: Android would hold back further taps and deliver them after the move.
            TO_COMPUTER -> Pods.sendToComputer(c)
            else -> Mode.entries.find { it.name == i.action }?.let(Pods::setMode)
        }
    }

    companion object {
        const val USE_HERE = "use_here"
        const val TO_COMPUTER = "to_computer"

        fun intent(c: Context, m: Mode) = intent(c, m.name)
        fun intent(c: Context, action: String): PendingIntent =
            PendingIntent.getBroadcast(c, 0, Intent(c, ModeReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)
    }
}

/** Quick Settings tile. Each tap moves to the next mode, or brings the AirPods here if they are elsewhere. */
class ModeTile : TileService() {
    override fun onStartListening() {
        val s = Pods.state.value
        val tile = qsTile ?: return
        val ready = s.link == Connection.READY
        tile.state = if (ready) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (ready) s.shownMode?.label ?: "Connected" else if (s.link == Connection.CONNECTING) "Connecting…" else "Tap to connect"
        if (!Pods.checkBluetooth(this)) { tile.state = Tile.STATE_INACTIVE; tile.subtitle = "Bluetooth is off" }
        Pods.moving.value?.let { tile.subtitle = it.label }
        tile.updateTile()
    }

    override fun onClick() {
        if (Pods.moving.value != null) return
        if (!Pods.checkBluetooth(this) && Pods.canUseBluetooth(this)) {
            startActivityAndCollapse(TurnOnActivity.intent(this))
            return
        }
        val s = Pods.state.value
        if (s.link == Connection.DISCONNECTED && Pods.canUseBluetooth(this)) {
            Pods.useHere(this)
            return
        }
        if (s.link != Connection.READY || s.mode == null) { startActivityAndCollapse(PodService.openApp(this)); return }
        val modes = PodService.QUICK_MODES
        Pods.setMode(modes[(modes.indexOf(s.shownMode) + 1) % modes.size])
    }

    companion object {
        fun refresh(c: Context) = requestListeningState(c, ComponentName(c, ModeTile::class.java))
    }
}

class PodWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = refresh(c)

    companion object {
        fun refresh(c: Context) {
            val s = Pods.state.value
            val ready = s.link == Connection.READY
            val moving = Pods.moving.value
            val v = RemoteViews(c.packageName, R.layout.widget)
            val bluetooth = Pods.checkBluetooth(c)
            v.setTextViewText(R.id.battery, when {
                !bluetooth -> "Bluetooth is off"
                moving != null -> moving.label
                Recorder.state.value.on -> "● Recording"
                ready -> PodService.batteryLine(c, s).ifEmpty { s.name }
                s.link == Connection.CONNECTING -> "Connecting…"
                else -> "AirPods not connected"
            })
            // One button with words when something has to happen first; icons once connected.
            val away = !bluetooth || !ready && s.link != Connection.CONNECTING
            v.setViewVisibility(R.id.connect, if (away && (moving == null || !bluetooth)) View.VISIBLE else View.GONE)
            v.setTextViewText(R.id.connect, if (bluetooth) "Connect" else "Turn on")
            v.setOnClickPendingIntent(R.id.connect,
                if (!Pods.canUseBluetooth(c)) PodService.openApp(c)
                else if (bluetooth) ModeReceiver.intent(c, ModeReceiver.USE_HERE)
                else TurnOnActivity.intent(c))
            for (id in listOf(R.id.nc, R.id.adaptive, R.id.transparency)) v.setViewVisibility(id, if (bluetooth && ready && s.mode != null) View.VISIBLE else View.GONE)
            v.setContentDescription(R.id.move, "Switch to laptop")
            v.setViewVisibility(R.id.busy, if (bluetooth && moving != null) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.move, if (bluetooth && ready && moving == null && Link.computers(c).isNotEmpty()) View.VISIBLE else View.GONE)
            v.setOnClickPendingIntent(R.id.move, ModeReceiver.intent(c, ModeReceiver.TO_COMPUTER))
            v.setOnClickPendingIntent(R.id.root, PodService.openApp(c))
            for ((id, mode) in listOf(R.id.nc to Mode.NOISE_CANCELLATION, R.id.adaptive to Mode.ADAPTIVE, R.id.transparency to Mode.TRANSPARENCY)) {
                v.setOnClickPendingIntent(id, ModeReceiver.intent(c, mode))
                v.setInt(id, "setBackgroundResource", if (s.shownMode == mode) R.drawable.widget_on else 0)
            }
            AppWidgetManager.getInstance(c)?.updateAppWidget(ComponentName(c, PodWidget::class.java), v)
        }
    }
}
