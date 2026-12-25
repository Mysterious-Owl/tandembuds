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

/** Starts the service when AirPods connect. */
class BluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != BluetoothDevice.ACTION_ACL_CONNECTED || !Pods.canUseBluetooth(c)) return
        val d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        if (Pods.isAirPods(d)) Pods.start(c, d)
    }
}

/** Mode buttons in the notification and widget. */
class ModeReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Mode.entries.find { it.name == i.action }?.let { Pods.send(Aap.setMode(it)) }
    }

    companion object {
        fun intent(c: Context, m: Mode): PendingIntent =
            PendingIntent.getBroadcast(c, 0, Intent(c, ModeReceiver::class.java).setAction(m.name), PendingIntent.FLAG_IMMUTABLE)
    }
}

/** Quick Settings tile. Each tap moves to the next mode. */
class ModeTile : TileService() {
    override fun onStartListening() {
        val s = Pods.state.value
        val tile = qsTile ?: return
        val ready = s.link == Link.READY
        tile.state = if (ready) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (ready) s.mode?.label ?: "Connected" else "Not connected"
        tile.updateTile()
    }

    override fun onClick() {
        val s = Pods.state.value
        if (s.link != Link.READY || s.mode == null) { startActivityAndCollapse(PodService.openApp(this)); return }
        val modes = PodService.QUICK_MODES
        Pods.send(Aap.setMode(modes[(modes.indexOf(s.mode) + 1) % modes.size]))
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
            val ready = s.link == Link.READY
            val v = RemoteViews(c.packageName, R.layout.widget)
            v.setTextViewText(R.id.battery, if (ready) PodService.batteryLine(s).ifEmpty { s.name } else "AirPods not connected")
            v.setViewVisibility(R.id.modes, if (ready && s.mode != null) View.VISIBLE else View.GONE)
            v.setOnClickPendingIntent(R.id.root, PodService.openApp(c))
            for ((id, mode) in listOf(R.id.nc to Mode.NOISE_CANCELLATION, R.id.adaptive to Mode.ADAPTIVE, R.id.transparency to Mode.TRANSPARENCY)) {
                v.setOnClickPendingIntent(id, ModeReceiver.intent(c, mode))
                v.setInt(id, "setBackgroundResource", if (s.mode == mode) R.drawable.widget_on else 0)
            }
            AppWidgetManager.getInstance(c)?.updateAppWidget(ComponentName(c, PodWidget::class.java), v)
        }
    }
}
