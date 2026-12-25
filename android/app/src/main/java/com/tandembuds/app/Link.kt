package com.tandembuds.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import java.io.IOException
import java.util.Timer
import java.util.UUID
import kotlin.concurrent.schedule

/**
 * Talks to TandemBuds on a paired computer directly over Bluetooth, so no Wi-Fi or internet is needed.
 * One line each way: "release" (let the AirPods go) or "take" (connect them), answered by "ok".
 * Android only accepts paired devices on this kind of socket.
 */
@SuppressLint("MissingPermission")
object Link {
    const val RELEASE = "release"
    const val TAKE = "take"
    private val ID: UUID = UUID.fromString("b7d3c1f4-5a52-4c0e-9d1b-7a6f2e4c8d10")

    fun computers(c: Context): List<BluetoothDevice> {
        if (!Pods.canUseBluetooth(c)) return emptyList()
        val last = prefs(c).getString("computer", null)
        return c.getSystemService(BluetoothManager::class.java).adapter?.bondedDevices.orEmpty()
            .filter { it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER }
            .sortedByDescending { it.address == last }
    }

    /** Asks each paired computer in turn; blocks for some seconds if one is out of range. */
    fun ask(c: Context, command: String): Boolean = computers(c).any { d ->
        try {
            d.createRfcommSocketToServiceRecord(ID).use { s ->
                val timer = Timer(true)
                timer.schedule(10_000) { s.close() }
                try {
                    s.connect()
                    s.outputStream.write("$command\n".toByteArray())
                    (readLine(s) == "ok").also { if (it) prefs(c).edit().putString("computer", d.address).apply() }
                } finally { timer.cancel() }
            }
        } catch (e: IOException) {
            Log.i(Pods.TAG, "Computer did not answer \"$command\": ${e.message}")
            false
        }
    }

    /** Answers computers until the returned socket is closed. */
    fun serve(adapter: BluetoothAdapter, handle: (String) -> Boolean): BluetoothServerSocket {
        val server = adapter.listenUsingRfcommWithServiceRecord("TandemBuds", ID)
        Thread({
            while (true) {
                val s = try { server.accept() } catch (_: IOException) { break }
                try {
                    s.use {
                        val timer = Timer(true)
                        timer.schedule(5_000) { s.close() }
                        val ok = handle(readLine(s))
                        s.outputStream.write((if (ok) "ok\n" else "no\n").toByteArray())
                        // Closing at once can drop the reply; the computer closes first.
                        s.inputStream.read()
                        timer.cancel()
                    }
                } catch (_: IOException) {}
            }
        }, "TandemBuds link").start()
        return server
    }

    private fun readLine(s: BluetoothSocket): String {
        val line = StringBuilder()
        while (line.length < 32) {
            val b = s.inputStream.read()
            if (b < 0 || b == '\n'.code) break
            line.append(b.toChar())
        }
        return line.toString()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("link", Context.MODE_PRIVATE)
}
