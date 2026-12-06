package com.gamepanel.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View

/** Grafik area halus untuk beban CPU, gaya kartu "Beban CPU". */
class GraphView(ctx: Context) : View(ctx) {
    private val data = ArrayList<Int>()
    private val maxN = 60
    private val density = ctx.resources.displayMetrics.density

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1677E8"); style = Paint.Style.STROKE
        strokeWidth = 2.2f * density; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val area = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    fun push(c: Int) {
        data.add(if (c < 0) 0 else c.coerceAtMost(100))
        if (data.size > maxN) data.removeAt(0)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        area.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            Color.parseColor("#661677E8"), Color.parseColor("#001677E8"), Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val n = data.size
        if (n < 2) return
        val w = width.toFloat()
        val h = height.toFloat()
        // skala dinamis supaya naik-turun beban tetap terlihat saat CPU rendah
        val top = (data.maxOrNull() ?: 0) * 1.2f
        val maxV = top.coerceIn(40f, 100f)
        val xs = FloatArray(n) { i -> w * (maxN - n + i) / (maxN - 1) }
        val ys = FloatArray(n) { i -> h * 0.08f + h * 0.84f * (1f - data[i] / maxV) }

        val path = Path()
        path.moveTo(xs[0], ys[0])
        for (i in 1 until n) {
            val mx = (xs[i - 1] + xs[i]) / 2f
            val my = (ys[i - 1] + ys[i]) / 2f
            path.quadTo(xs[i - 1], ys[i - 1], mx, my)
        }
        path.lineTo(xs[n - 1], ys[n - 1])

        val fill = Path(path)
        fill.lineTo(xs[n - 1], h)
        fill.lineTo(xs[0], h)
        fill.close()
        canvas.drawPath(fill, area)
        canvas.drawPath(path, line)
    }
}
