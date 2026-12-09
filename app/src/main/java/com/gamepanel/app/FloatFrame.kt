package com.gamepanel.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView

/**
 * Tampilan jendela mengambang: sudut membulat, border tipis, bayangan, dan ikon aplikasi di pojok kanan atas.
 *
 * Jendela aplikasinya sendiri tetap jendela freeform milik sistem (sudutnya persegi). Bingkai ini adalah jendela
 * overlay transparan di atasnya yang tidak menerima sentuhan (semua sentuhan tembus ke aplikasi). Sudut yang
 * tampak transparan dibuat dengan menempelkan potret latar di keempat sudut, yang difoto sebelum jendela muncul,
 * dengan bentuk "persegi dikurangi lingkaran". Bayangan dan border digambar di atasnya.
 */
class FloatFrame(
    ctx: Context,
    private val wm: WindowManager,
    val pkg: String,
    val bounds: Rect,
    private val radius: Int,
    private val corners: Array<Bitmap?>,
    icon: Drawable?,
    screen: Point
) {
    var taskId: String = ""
    var misses = 0

    private val density = ctx.resources.displayMetrics.density
    private val margin = (28 * density).toInt() // ruang untuk bayangan di luar jendela
    private val badgePx = (44 * density).toInt()

    private val frameView = FrameView(ctx)
    private val badgeView: ImageView? = icon?.let { d ->
        ImageView(ctx).apply {
            setImageDrawable(d)
            scaleType = ImageView.ScaleType.FIT_CENTER
            // ikon bubble: bulat, cincin putih tipis, isi ikon aplikasi
            val pad = (5 * density).toInt()
            setPadding(pad, pad, pad, pad)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setOval(0, 0, v.width, v.height) }
            }
            clipToOutline = true
        }
    }

    private val frameParams: WindowManager.LayoutParams
    private val badgeParams: WindowManager.LayoutParams

    private var attached = false

    init {
        frameParams = params(bounds.width() + 2 * margin, bounds.height() + 2 * margin, bounds.left - margin, bounds.top - margin)

        // Ikon di sisi kanan atas jendela; kalau tidak muat di kanan, di atas rata kanan; kalau masih tidak muat, di dalam pojok.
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
        badgeParams = params(badgePx, badgePx, bx, by)
    }

    private fun params(w: Int, h: Int, x: Int, y: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        this.x = x
        this.y = y
        if (android.os.Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    fun show() {
        if (attached) return
        attached = true
        runCatching { wm.addView(frameView, frameParams) }
        badgeView?.let { runCatching { wm.addView(it, badgeParams) } }
    }

    /** Sembunyikan/tampilkan tanpa membuang jendela overlay (aplikasi di bawahnya sedang tidak terlihat). */
    fun setShown(shown: Boolean) {
        val a = if (shown) 1f else 0f
        frameView.alpha = a
        badgeView?.alpha = a
    }

    fun remove() {
        if (!attached) return
        attached = false
        runCatching { wm.removeView(frameView) }
        badgeView?.let { runCatching { wm.removeView(it) } }
        for (b in corners) runCatching { b?.recycle() }
    }

    private inner class FrameView(ctx: Context) : View(ctx) {
        private val w = bounds.width().toFloat()
        private val h = bounds.height().toFloat()
        private val r = radius.toFloat()
        private val m = margin.toFloat()
        private val border = (2 * density)

        private val wedgePaths = arrayOfNulls<Path>(4)
        private val wedgePaints = arrayOfNulls<Paint>(4)

        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.FILL
            setShadowLayer(14 * density, 0f, 4 * density, Color.argb(120, 0, 0, 0))
        }
        private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = border
            color = Color.argb(235, 24, 25, 28)
        }

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null) // setShadowLayer + CLEAR butuh layer perangkat lunak
            val l = m
            val t = m
            val rr = m + w
            val bb = m + h
            // pojok: asal persegi (ox, oy) dan pusat lingkaran (cx, cy); urutan: kiri-atas, kanan-atas, kanan-bawah, kiri-bawah
            val ox = floatArrayOf(l, rr - r, rr - r, l)
            val oy = floatArrayOf(t, t, bb - r, bb - r)
            val cx = floatArrayOf(l + r, rr - r, rr - r, l + r)
            val cy = floatArrayOf(t + r, t + r, bb - r, bb - r)
            for (i in 0 until 4) {
                val square = Path().apply { addRect(ox[i], oy[i], ox[i] + r, oy[i] + r, Path.Direction.CW) }
                val circle = Path().apply { addCircle(cx[i], cy[i], r, Path.Direction.CW) }
                square.op(circle, Path.Op.DIFFERENCE)
                wedgePaths[i] = square
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                val bmp = corners[i]
                if (bmp != null && !bmp.isRecycled) {
                    val shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    shader.setLocalMatrix(Matrix().apply { setTranslate(ox[i], oy[i]) })
                    p.shader = shader
                } else {
                    p.color = Color.rgb(18, 19, 22) // potret gagal: sudut diisi gelap
                }
                wedgePaints[i] = p
            }
        }

        override fun onDraw(c: Canvas) {
            val rect = RectF(m, m, m + w, m + h)
            // 1) sudut "transparan": latar yang difoto menutupi sudut persegi jendela aplikasi
            for (i in 0 until 4) c.drawPath(wedgePaths[i]!!, wedgePaints[i]!!)
            // 2) bayangan di luar jendela, bagian dalamnya dilubangi supaya aplikasi di bawah terlihat
            c.drawRoundRect(rect, r, r, shadowPaint)
            c.drawRoundRect(rect, r, r, clearPaint)
            // 3) border tipis mengikuti lengkung sudut
            val half = border / 2f
            c.drawRoundRect(
                RectF(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half),
                r - half, r - half, borderPaint
            )
        }
    }
}
