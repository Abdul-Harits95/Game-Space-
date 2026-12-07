package com.gamepanel.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Slider vertikal berbentuk pil, gaya kontrol brightness iOS/HyperOS:
 * trek abu gelap, isi putih naik dari bawah, ikon matahari oranye di dalam isi.
 * Geser jari ke atas = lebih terang. Angka persen muncul hanya saat digeser.
 * Dipakai juga untuk volume (Kind.VOLUME): bentuk sama, ikonnya speaker.
 */
class PillSlider(ctx: Context, private val kind: Kind = Kind.SUN) : View(ctx) {

    enum class Kind { SUN, VOLUME }

    /** 0..100 */
    var progress = 0
        set(v) {
            val n = v.coerceIn(0, 100)
            if (n != field) { field = n; invalidate() }
        }

    /** true selama jari menyentuh slider */
    var dragging = false
        private set

    /** (persen 0..100, final). final = true saat jari diangkat. */
    var onChange: ((Int, Boolean) -> Unit)? = null

    private val density = ctx.resources.displayMetrics.density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.2f * density
        color = Color.parseColor("#66FFFFFF")
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.parseColor("#F2F2F2")
    }
    private val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F5A33B"); strokeCap = Paint.Cap.ROUND
    }
    private val speakerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2E8BF0"); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val speakerPath = Path()
    private val waveRect = RectF()
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.parseColor("#D9202022")
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }

    private val pillRect = RectF()
    private val badgeRect = RectF()
    private val pillPath = Path()
    private val fillRect = Path()
    private val fillPath = Path()

    init { minimumHeight = (120 * density).roundToInt() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        trackPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            Color.parseColor("#66666A"), Color.parseColor("#38383C"), Shader.TileMode.CLAMP
        )
        val e = edgePaint.strokeWidth / 2f
        pillRect.set(e, e, w - e, h - e)
        val r = pillRect.width() / 2f
        pillPath.reset()
        pillPath.addRoundRect(pillRect, r, r, Path.Direction.CW)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        c.drawPath(pillPath, trackPaint)

        // isi putih: irisan pil dengan persegi dari bawah, jadi ujung bawahnya ikut melengkung
        val fillTop = h * (1f - progress / 100f)
        if (progress > 0) {
            fillRect.reset()
            fillRect.addRect(0f, fillTop, w, h, Path.Direction.CW)
            fillPath.reset()
            fillPath.op(pillPath, fillRect, Path.Op.INTERSECT)
            c.drawPath(fillPath, fillPaint)
        }
        c.drawPath(pillPath, edgePaint)

        // ikon matahari menempel di dekat tepi atas isi (tetap terlihat saat 0%)
        val off = w * 0.62f
        val cy = (fillTop + off).coerceAtMost(h - off)
        if (kind == Kind.VOLUME) drawSpeaker(c, w / 2f, cy, w * 0.30f)
        else drawSun(c, w / 2f, cy, w * 0.15f)

        if (dragging) drawBadge(c, w, h)
    }

    private fun drawSun(c: Canvas, cx: Float, cy: Float, r: Float) {
        sunPaint.style = Paint.Style.FILL
        c.drawCircle(cx, cy, r, sunPaint)
        sunPaint.style = Paint.Style.STROKE
        sunPaint.strokeWidth = r * 0.36f
        for (i in 0 until 8) {
            val a = Math.toRadians(i * 45.0)
            val cs = cos(a).toFloat()
            val sn = sin(a).toFloat()
            c.drawLine(cx + cs * r * 1.55f, cy + sn * r * 1.55f, cx + cs * r * 2.05f, cy + sn * r * 2.05f, sunPaint)
        }
    }

    // Ikon speaker: badan + corong, lalu 0 gelombang (senyap = tanda silang), 1, atau 2 gelombang sesuai level
    private fun drawSpeaker(c: Canvas, cx: Float, cy: Float, half: Float) {
        val u = half / 10f
        c.save()
        c.translate(cx, cy)
        c.scale(u, u)
        speakerPaint.style = Paint.Style.FILL
        speakerPath.reset()
        speakerPath.moveTo(-9f, -3.5f); speakerPath.lineTo(-5f, -3.5f); speakerPath.lineTo(0f, -8f)
        speakerPath.lineTo(0f, 8f); speakerPath.lineTo(-5f, 3.5f); speakerPath.lineTo(-9f, 3.5f)
        speakerPath.close()
        c.drawPath(speakerPath, speakerPaint)

        speakerPaint.style = Paint.Style.STROKE
        speakerPaint.strokeWidth = 1.9f
        if (progress == 0) {
            c.drawLine(3f, -3.5f, 9f, 3.5f, speakerPaint)
            c.drawLine(9f, -3.5f, 3f, 3.5f, speakerPaint)
        } else {
            waveRect.set(-4.5f, -4.5f, 4.5f, 4.5f)
            c.drawArc(waveRect, -50f, 100f, false, speakerPaint)
            if (progress >= 50) {
                waveRect.set(-8.5f, -8.5f, 8.5f, 8.5f)
                c.drawArc(waveRect, -50f, 100f, false, speakerPaint)
            }
        }
        c.restore()
    }

    private fun drawBadge(c: Canvas, w: Float, h: Float) {
        textPaint.textSize = w * 0.30f
        val txt = "$progress%"
        val tw = textPaint.measureText(txt)
        val padX = w * 0.10f
        val padY = w * 0.10f
        val fm = textPaint.fontMetrics
        val th = fm.descent - fm.ascent
        val cx = w / 2f
        val cy = h / 2f
        badgeRect.set(cx - tw / 2f - padX, cy - th / 2f - padY, cx + tw / 2f + padX, cy + th / 2f + padY)
        c.drawRoundRect(badgeRect, th / 2f, th / 2f, badgePaint)
        c.drawText(txt, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint)
    }

    private fun fromY(y: Float, final: Boolean) {
        val h = height.toFloat()
        if (h <= 0f) return
        progress = ((1f - y / h) * 100f).roundToInt().coerceIn(0, 100)
        onChange?.invoke(progress, final)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                fromY(e.y, false)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> fromY(e.y, false)
            MotionEvent.ACTION_UP -> {
                dragging = false
                fromY(e.y, true)
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                onChange?.invoke(progress, true)
                invalidate()
            }
        }
        return true
    }
}
