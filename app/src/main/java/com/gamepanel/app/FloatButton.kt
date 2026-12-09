package com.gamepanel.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import java.util.Locale
import kotlin.math.min

/**
 * Tombol mengambang bulat, gaya AssistiveTouch iPhone (cincin gelap + abu-abu + pusat putih).
 * Ketuk = buka panel, geser = pindah, lalu otomatis menempel ke pinggir layar.
 * Kalau [recording] = true, seluruhnya merah dan menampilkan waktu mm:ss.
 */
class FloatButton(ctx: Context) : View(ctx) {

    var recording = false
        set(v) {
            if (v != field) {
                field = v
                if (!v) seconds = 0
                invalidate()
            }
        }

    /** Lama rekaman (detik), digambar saat [recording]. */
    var seconds = 0
        set(v) {
            val n = v.coerceAtLeast(0)
            if (n != field) {
                field = n
                if (recording) invalidate()
            }
        }

    private val density = ctx.resources.displayMetrics.density

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER; textSize = 9.5f * density
    }

    init { contentDescription = "Buka menu cepat" }

    private fun disc(c: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        dotPaint.color = color
        c.drawCircle(cx, cy, r, dotPaint)
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f - density
        if (r <= 0f) return

        disc(c, cx, cy, r, if (recording) N_RED_OUT else N_DARK)
        disc(c, cx, cy, r * 0.80f, if (recording) N_RED_1 else N_GRAY1)
        disc(c, cx, cy, r * 0.68f, if (recording) N_RED_2 else N_GRAY2)
        disc(c, cx, cy, r * 0.58f, if (recording) RED else Color.WHITE)

        if (recording) {
            val label = String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60)
            val fm = textPaint.fontMetrics
            c.drawText(label, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint)
        }
    }

    private companion object {
        val RED = Color.parseColor("#D93025")
        // Opak (bukan transparan): tombol tiruan di PanelHost harus identik dengan tombol asli saat menumpuk
        val N_DARK = Color.rgb(36, 36, 40)
        val N_GRAY1 = Color.parseColor("#96969C")
        val N_GRAY2 = Color.parseColor("#CDCDD2")
        val N_RED_OUT = Color.rgb(90, 14, 14)
        val N_RED_1 = Color.parseColor("#C5221F")
        val N_RED_2 = Color.parseColor("#F28B82")
    }
}
