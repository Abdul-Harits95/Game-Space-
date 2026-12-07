package com.gamepanel.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import java.util.Locale

/**
 * Tombol stop record berbentuk pil merah: kotak putih (ikon stop) + waktu rekaman berjalan (mm:ss).
 * Ketuk = hentikan record. Hanya tampil selama merekam.
 */
class RecordPill(ctx: Context) : View(ctx) {

    /** Lama rekaman dalam detik. */
    var seconds = 0
        set(v) {
            val n = v.coerceAtLeast(0)
            if (n != field) { field = n; label = fmt(n); invalidate() }
        }

    private var label = fmt(0)
    private val density = ctx.resources.displayMetrics.density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.argb(238, 217, 48, 37)
    }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1f * density; color = Color.argb(90, 255, 255, 255)
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.WHITE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER; textSize = 13f * density
    }
    private val rect = RectF()

    init { contentDescription = "Stop record" }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val e = edgePaint.strokeWidth / 2f
        rect.set(e, e, w - e, h - e)
        c.drawRoundRect(rect, h / 2f, h / 2f, bgPaint)
        c.drawRoundRect(rect, h / 2f, h / 2f, edgePaint)

        // ikon stop: kotak putih bersudut membulat di sisi kiri
        val s = h * 0.34f
        val ix = h * 0.5f
        rect.set(ix - s / 2f, h / 2f - s / 2f, ix + s / 2f, h / 2f + s / 2f)
        c.drawRoundRect(rect, s * 0.22f, s * 0.22f, iconPaint)

        // waktu di tengah sisa ruang
        val left = ix + s / 2f + h * 0.2f
        val right = w - h * 0.4f
        val fm = textPaint.fontMetrics
        c.drawText(label, (left + right) / 2f, h / 2f - (fm.ascent + fm.descent) / 2f, textPaint)
    }

    companion object {
        const val W_DP = 84
        const val H_DP = 34
        private fun fmt(s: Int) = String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
    }
}
