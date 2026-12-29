package com.tandembuds.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.View
import android.widget.RemoteViews

object Shortcuts {
    fun refresh(c: Context) { ModeTile.refresh(c); PodWidget.refresh(c) }
}

/** Starts the service when AirPods connect. */
class BluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != BluetoothDevice.ACTION_ACL_CONNECTED || !Pods.canUseBluetooth(c)) return
        val d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        if (Pods.isAirPods(d)) Pods.start(c, d)
    }
}

/** Buttons in the widget. */
class ModeReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            USE_HERE -> Pods.useHere(c)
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
        Pods.moving.value?.let { tile.subtitle = it.label }
        tile.updateTile()
    }

    override fun onClick() {
        if (Pods.moving.value != null) return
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
            v.setTextViewText(R.id.battery, moving?.label ?: if (ready) PodService.batteryLine(c, s).ifEmpty { s.name } else if (s.link == Connection.CONNECTING) "Connecting…" else "Tap ⇄ to use here")
            for (id in listOf(R.id.nc, R.id.adaptive, R.id.transparency)) v.setViewVisibility(id, if (ready && s.mode != null) View.VISIBLE else View.GONE)
            val move = if (ready) "Switch to laptop" else "Use on this phone"
            v.setContentDescription(R.id.move, move)
            v.setViewVisibility(R.id.busy, if (moving != null) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.move, if (moving != null || ready && Link.computers(c).isEmpty()) View.GONE else View.VISIBLE)
            v.setOnClickPendingIntent(R.id.move, ModeReceiver.intent(c, if (ready) ModeReceiver.TO_COMPUTER else ModeReceiver.USE_HERE))
            v.setOnClickPendingIntent(R.id.root, PodService.openApp(c))
            for ((id, mode) in listOf(R.id.nc to Mode.NOISE_CANCELLATION, R.id.adaptive to Mode.ADAPTIVE, R.id.transparency to Mode.TRANSPARENCY)) {
                v.setOnClickPendingIntent(id, ModeReceiver.intent(c, mode))
                v.setInt(id, "setBackgroundResource", if (s.shownMode == mode) R.drawable.widget_on else 0)
            }
            AppWidgetManager.getInstance(c)?.updateAppWidget(ComponentName(c, PodWidget::class.java), v)
        }
    }
}
