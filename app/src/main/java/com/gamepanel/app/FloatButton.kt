package com.gamepanel.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.min

/**
 * Tombol mengambang bulat berwarna putih, gaya AssistiveTouch iPhone.
 * Ketuk = buka panel, geser = pindah, lalu otomatis menempel ke pinggir layar.
 * Saat merekam layar, lingkaran tengahnya berubah merah sebagai penanda.
 */
class FloatButton(ctx: Context) : View(ctx) {

    var recording = false
        set(v) { if (v != field) { field = v; invalidate() } }

    private val density = ctx.resources.displayMetrics.density

    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.argb(240, 255, 255, 255)
    }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1f * density; color = Color.argb(56, 0, 0, 0)
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.2f * density
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    init { contentDescription = "Buka Game Space" }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f - edgePaint.strokeWidth / 2f
        if (r <= 0f) return

        c.drawCircle(cx, cy, r, discPaint)
        c.drawCircle(cx, cy, r, edgePaint)

        val tone = if (recording) RED else GRAY
        ringPaint.color = Color.argb(170, Color.red(tone), Color.green(tone), Color.blue(tone))
        dotPaint.color = tone
        c.drawCircle(cx, cy, r * 0.62f, ringPaint)
        c.drawCircle(cx, cy, r * 0.36f, dotPaint)
    }

    private companion object {
        val GRAY = Color.parseColor("#8793A6")
        val RED = Color.parseColor("#D93025")
    }
}
