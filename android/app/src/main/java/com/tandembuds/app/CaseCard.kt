package com.tandembuds.app

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/** Battery card at the bottom of the screen, shown over other apps when the case opens. Main thread only. */
class CaseCard(private val c: Context) {
    private val windows = c.getSystemService(WindowManager::class.java)
    private val timer = Handler(Looper.getMainLooper())
    private var view: View? = null

    fun show(s: PodState) {
        if (view != null || !Settings.canDrawOverlays(c)) return
        val v = LayoutInflater.from(c).inflate(R.layout.case_card, null)
        v.setOnClickListener { hide(); PodService.openApp(c).send() }
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        p.gravity = Gravity.BOTTOM
        p.windowAnimations = android.R.style.Animation_InputMethod
        view = v
        update(s)
        windows.addView(v, p)
        timer.postDelayed(::hide, 6_000)
    }

    fun update(s: PodState) {
        val v = view ?: return
        v.findViewById<TextView>(R.id.name).text = s.name
        v.findViewById<TextView>(R.id.case_label).text = if (s.case?.remembered == true) "Case, last ${Options(c).lastCaseTime(c)}" else "Case"
        for ((id, part) in listOf(R.id.left to s.left, R.id.right to s.right, R.id.case_level to s.case))
            v.findViewById<TextView>(id).text = part?.let { "${it.percent}%" + if (it.charging) "⚡" else "" } ?: "–"
    }

    fun hide() {
        timer.removeCallbacksAndMessages(null)
        view?.let(windows::removeView)
        view = null
    }
}
