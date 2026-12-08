package com.gamepanel.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import java.util.Locale
import kotlin.math.min

/** Mode tampilan Game Space: NORMAL (biasa/default, gaya AssistiveTouch) atau GAME (panel monitor). */
enum class UiMode { NORMAL, GAME }

/**
 * Tombol mengambang bulat, gaya AssistiveTouch iPhone.
 * Ketuk = buka panel, geser = pindah, lalu otomatis menempel ke pinggir layar.
 *
 * Look.GAME   : bulatan putih, saat merekam lingkaran tengahnya merah (tampilan lama).
 * Look.NORMAL : cincin gelap + abu-abu + pusat putih. Saat merekam seluruhnya merah dan menampilkan waktu mm:ss.
 */
class FloatButton(ctx: Context) : View(ctx) {

    enum class Look { GAME, NORMAL }

    var look = Look.GAME
        set(v) {
            if (v != field) {
                field = v
                contentDescription = if (v == Look.NORMAL) "Buka menu cepat" else "Buka Game Space"
                invalidate()
            }
        }

    var recording = false
        set(v) {
            if (v != field) {
                field = v
                if (!v) seconds = 0
                invalidate()
            }
        }

    /** Lama rekaman (detik), hanya digambar pada Look.NORMAL saat merekam. */
    var seconds = 0
        set(v) {
            val n = v.coerceAtLeast(0)
            if (n != field) {
                field = n
                if (look == Look.NORMAL && recording) invalidate()
            }
        }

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
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER; textSize = 9.5f * density
    }

    init { contentDescription = "Buka Game Space" }

    override fun onDraw(c: Canvas) {
        if (look == Look.NORMAL) { drawNormal(c); return }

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

    private fun disc(c: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        dotPaint.color = color
        c.drawCircle(cx, cy, r, dotPaint)
    }

    private fun drawNormal(c: Canvas) {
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
        val GRAY = Color.parseColor("#8793A6")
        val RED = Color.parseColor("#D93025")
        val N_DARK = Color.argb(215, 36, 36, 40)
        val N_GRAY1 = Color.parseColor("#96969C")
        val N_GRAY2 = Color.parseColor("#CDCDD2")
        val N_RED_OUT = Color.argb(215, 90, 14, 14)
        val N_RED_1 = Color.parseColor("#C5221F")
        val N_RED_2 = Color.parseColor("#F28B82")
    }
}
