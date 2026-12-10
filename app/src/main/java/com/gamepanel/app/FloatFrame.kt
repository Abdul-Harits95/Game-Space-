package com.gamepanel.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.ImageView
import kotlin.math.abs
import kotlin.math.min

/**
 * Pendamping jendela mengambang, tanpa bingkai:
 *  - ikon aplikasi bulat (gaya bubble) di dekat pojok kanan atas jendela, tidak menerima sentuhan;
 *  - tombol silang (x) merah di samping pojok kiri atas jendela. Ketuk untuk menutup jendela.
 * Keduanya ikut berpindah kalau jendelanya digeser (lihat [moveTo]).
 */
class FloatFrame(
    ctx: Context,
    private val wm: WindowManager,
    val pkg: String,
    bounds: Rect,
    icon: Drawable?,
    private val screen: Point,
    private val cutoutMode: Int?,
    private val onClose: (FloatFrame) -> Unit
) {
    var taskId: String = ""
    var misses = 0

    /** Posisi jendela aplikasi di layar (piksel, koordinat layar penuh). */
    var bounds: Rect = Rect(bounds)
        private set

    private val density = ctx.resources.displayMetrics.density
    private val badgePx = (44 * density).toInt()
    private val closePx = (30 * density).toInt()

    private val badgeView: ImageView? = icon?.let { d ->
        ImageView(ctx).apply {
            setImageDrawable(d)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = (5 * density).toInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setOval(0, 0, v.width, v.height) }
            }
            clipToOutline = true
        }
    }

    private val closeView = CloseView(ctx).apply { setOnClickListener { onClose(this@FloatFrame) } }

    private val badgeParams = WindowManager.LayoutParams(
        badgePx, badgePx, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    // FLAG_LAYOUT_IN_SCREEN: koordinat x/y dihitung dari pojok layar penuh (bukan dari bawah status bar),
    // supaya tombol tepat berada di titik yang dihitung dari posisi jendela.
    private val closeParams = WindowManager.LayoutParams(
        closePx, closePx, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (cutoutMode != null) layoutInDisplayCutoutMode = cutoutMode
    }

    private var attached = false

    init { layoutAll() }

    private fun layoutAll() {
        // Ikon: di kanan atas jendela; kalau tidak muat di kanan, di atas rata kanan; kalau masih tidak muat, di dalam pojok.
        val gap = (14 * density).toInt()
        val pad = (6 * density).toInt()
        var bx = bounds.right + gap
        var by = bounds.top + pad
        if (bx + badgePx > screen.x - pad) {
            bx = bounds.right - badgePx - pad
            by = bounds.top - badgePx - gap
            if (by < pad) {
                bx = bounds.right - badgePx - 2 * pad
                by = bounds.top + 2 * pad
            }
        }
        badgeParams.x = bx
        badgeParams.y = by

        // Tombol silang: di sisi kiri pojok kiri atas jendela. Jaraknya diukur dari contoh di layar 1080x2400
        // (pusat tombol 41 px di kiri tepi jendela dan 97 px di bawah tepinya), dihitung sebagai pecahan
        // sisi terpendek layar supaya tetap sama di layar lain dan saat landscape.
        val s = min(screen.x, screen.y).toFloat()
        val half = closePx / 2f
        val cx = (bounds.left - 0.038f * s).coerceIn(half, screen.x - half)
        val cy = (bounds.top + 0.0898f * s).coerceIn(half, screen.y - half)
        closeParams.x = (cx - half).toInt()
        closeParams.y = (cy - half).toInt()
    }

    fun show() {
        if (attached) return
        attached = true
        badgeView?.let { runCatching { wm.addView(it, badgeParams) } }
        runCatching { wm.addView(closeView, closeParams) }
    }

    /** Jendela aplikasi dipindah/diubah ukurannya: ikut geser ikon dan tombol silang. */
    fun moveTo(r: Rect) {
        if (abs(r.left - bounds.left) < 3 && abs(r.top - bounds.top) < 3 &&
            abs(r.right - bounds.right) < 3 && abs(r.bottom - bounds.bottom) < 3
        ) return
        bounds = Rect(r)
        layoutAll()
        if (attached) {
            badgeView?.let { runCatching { wm.updateViewLayout(it, badgeParams) } }
            runCatching { wm.updateViewLayout(closeView, closeParams) }
        }
    }

    /** Sembunyikan/tampilkan ikon dan tombol silang (aplikasi di bawahnya sedang tidak terlihat). */
    fun setShown(shown: Boolean) {
        badgeView?.alpha = if (shown) 1f else 0f
        closeView.visibility = if (shown) View.VISIBLE else View.INVISIBLE
    }

    fun remove() {
        if (!attached) return
        attached = false
        badgeView?.let { runCatching { wm.removeView(it) } }
        runCatching { wm.removeView(closeView) }
    }

    /** Lingkaran merah dengan tanda silang putih. */
    private class CloseView(ctx: Context) : View(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF453A") }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.2f * d; color = Color.argb(90, 255, 255, 255)
        }
        private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2.2f * d; color = Color.WHITE; strokeCap = Paint.Cap.ROUND
        }

        init {
            isClickable = true
            contentDescription = "Tutup jendela"
        }

        override fun onDraw(c: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = min(width, height) / 2f - 1.5f * d
            c.drawCircle(cx, cy, r, fill)
            c.drawCircle(cx, cy, r, ring)
            val a = r * 0.36f
            c.drawLine(cx - a, cy - a, cx + a, cy + a, cross)
            c.drawLine(cx - a, cy + a, cx + a, cy - a, cross)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> alpha = 0.7f
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> alpha = 1f
            }
            return super.onTouchEvent(e)
        }
    }
}
