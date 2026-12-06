package com.gamepanel.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View

class GraphView(ctx: Context) : View(ctx) {
    private val cpu = ArrayList<Int>()
    private val gpu = ArrayList<Int>()
    private val maxN = 60

    private fun line(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c; style = Paint.Style.STROKE; strokeWidth = 4f
    }
    private val pCpu = line(Color.parseColor("#B4E33D"))
    private val pGpu = line(Color.parseColor("#00E5FF"))
    private val grid = Paint().apply { color = Color.parseColor("#33FFFFFF"); strokeWidth = 1f }

    fun push(c: Int, g: Int) {
        cpu.add(if (c < 0) -1 else c.coerceAtMost(100)); gpu.add(if (g < 0) -1 else g.coerceAtMost(100))
        if (cpu.size > maxN) cpu.removeAt(0)
        if (gpu.size > maxN) gpu.removeAt(0)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        for (i in 0..2) canvas.drawLine(0f, h * i / 2f, w, h * i / 2f, grid)
        draw(canvas, cpu, pCpu, w, h)
        draw(canvas, gpu, pGpu, w, h)
    }

    private fun draw(canvas: Canvas, list: List<Int>, p: Paint, w: Float, h: Float) {
        if (list.size < 2) return
        val path = Path()
        var pen = false // putus garis saat data tidak tersedia (-1)
        list.forEachIndexed { i, v ->
            if (v < 0) { pen = false; return@forEachIndexed }
            val x = w * i / (maxN - 1)
            val y = h - h * v / 100f
            if (!pen) { path.moveTo(x, y); pen = true } else path.lineTo(x, y)
        }
        canvas.drawPath(path, p)
    }
}
