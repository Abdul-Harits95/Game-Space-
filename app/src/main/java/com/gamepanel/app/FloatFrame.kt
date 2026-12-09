package com.gamepanel.app

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.ImageView

/**
 * Pendamping jendela mengambang: hanya ikon aplikasi bulat (gaya bubble) di dekat pojok kanan atas jendela.
 * Tidak ada lagi bingkai melengkung, border, bayangan, atau potret sudut; jendela aplikasi tampil apa adanya.
 * Ikon tidak menerima sentuhan (semua sentuhan tembus).
 */
class FloatFrame(
    ctx: Context,
    private val wm: WindowManager,
    val pkg: String,
    val bounds: Rect,
    icon: Drawable?,
    screen: Point
) {
    var taskId: String = ""
    var misses = 0

    private val density = ctx.resources.displayMetrics.density
    private val badgePx = (44 * density).toInt()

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

    private val badgeParams: WindowManager.LayoutParams
    private var attached = false

    init {
        // Di kanan atas jendela; kalau tidak muat di kanan, di atas rata kanan; kalau masih tidak muat, di dalam pojok.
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
        badgeParams = WindowManager.LayoutParams(
            badgePx, badgePx, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = bx
            y = by
        }
    }

    fun show() {
        if (attached) return
        attached = true
        badgeView?.let { runCatching { wm.addView(it, badgeParams) } }
    }

    /** Sembunyikan/tampilkan ikon (aplikasi di bawahnya sedang tidak terlihat). */
    fun setShown(shown: Boolean) {
        badgeView?.alpha = if (shown) 1f else 0f
    }

    fun remove() {
        if (!attached) return
        attached = false
        badgeView?.let { runCatching { wm.removeView(it) } }
    }
}
