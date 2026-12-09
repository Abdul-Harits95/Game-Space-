package com.gamepanel.app

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Ikon garis putih (kotak 24x24) untuk panel mode biasa, digambar lewat Canvas. */
class ToolIconView(ctx: Context, private val kind: Kind) : View(ctx) {
    enum class Kind { POWER, SHOT, RECORD, ROTATE, HOME, GEAR, VOL_UP, VOL_DOWN, CHIP, TRASH }

    /** Hanya dipakai Kind.RECORD: true = tampil sebagai tombol stop (kotak merah). */
    var recording = false
        set(v) { if (v != field) { field = v; invalidate() } }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.9f; color = Color.WHITE
    }
    private val thick = Paint(line).apply { strokeWidth = 3.2f }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.WHITE }
    private val red = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.parseColor("#FF453A") }
    private val rect = RectF()
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val s = min(width, height) / 24f
        if (s <= 0f) return
        c.save()
        c.translate((width - 24f * s) / 2f, (height - 24f * s) / 2f)
        c.scale(s, s)
        when (kind) {
            Kind.POWER -> {
                rect.set(5.5f, 5.5f, 18.5f, 18.5f)
                c.drawArc(rect, -50f, 280f, false, line)
                c.drawLine(12f, 3.5f, 12f, 11.5f, line)
            }
            Kind.SHOT -> {
                path.reset()
                path.moveTo(4f, 9f); path.lineTo(4f, 4f); path.lineTo(9f, 4f)
                path.moveTo(15f, 4f); path.lineTo(20f, 4f); path.lineTo(20f, 9f)
                path.moveTo(20f, 15f); path.lineTo(20f, 20f); path.lineTo(15f, 20f)
                path.moveTo(9f, 20f); path.lineTo(4f, 20f); path.lineTo(4f, 15f)
                c.drawPath(path, line)
                c.drawCircle(12f, 12f, 2.6f, fill)
            }
            Kind.RECORD -> {
                c.drawCircle(12f, 12f, 8.5f, line)
                if (recording) {
                    rect.set(8.8f, 8.8f, 15.2f, 15.2f)
                    c.drawRoundRect(rect, 1.4f, 1.4f, red)
                } else c.drawCircle(12f, 12f, 4.2f, red)
            }
            Kind.ROTATE -> {
                rect.set(5f, 5f, 19f, 19f)
                c.drawArc(rect, 20f, 290f, false, line)
                // kepala panah di ujung busur (sudut 310 derajat), searah jarum jam
                val a = Math.toRadians(310.0)
                val ex = 12f + 7f * cos(a).toFloat()
                val ey = 12f + 7f * sin(a).toFloat()
                val dx = (-sin(a)).toFloat()
                val dy = cos(a).toFloat()
                val px = -dy
                val py = dx
                path.reset()
                path.moveTo(ex + dx * 3.4f, ey + dy * 3.4f)
                path.lineTo(ex + px * 3f, ey + py * 3f)
                path.lineTo(ex - px * 3f, ey - py * 3f)
                path.close()
                c.drawPath(path, fill)
            }
            Kind.HOME -> {
                path.reset()
                path.moveTo(3.5f, 11f); path.lineTo(12f, 4f); path.lineTo(20.5f, 11f)
                path.moveTo(6f, 9.5f); path.lineTo(6f, 20f); path.lineTo(10f, 20f)
                path.lineTo(10f, 14f); path.lineTo(14f, 14f); path.lineTo(14f, 20f)
                path.lineTo(18f, 20f); path.lineTo(18f, 9.5f)
                c.drawPath(path, line)
            }
            Kind.GEAR -> {
                c.drawCircle(12f, 12f, 3.2f, line)
                c.drawCircle(12f, 12f, 6.6f, line)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val cs = cos(a).toFloat()
                    val sn = sin(a).toFloat()
                    c.drawLine(12f + cs * 6.6f, 12f + sn * 6.6f, 12f + cs * 9.4f, 12f + sn * 9.4f, thick)
                }
            }
            Kind.VOL_UP, Kind.VOL_DOWN -> {
                path.reset()
                path.moveTo(3.5f, 9.5f); path.lineTo(7.5f, 9.5f); path.lineTo(12.5f, 5f)
                path.lineTo(12.5f, 19f); path.lineTo(7.5f, 14.5f); path.lineTo(3.5f, 14.5f)
                path.close()
                c.drawPath(path, line)
                rect.set(9f, 8f, 17f, 16f)
                c.drawArc(rect, -50f, 100f, false, line)
                if (kind == Kind.VOL_UP) {
                    rect.set(5.5f, 4.5f, 20.5f, 19.5f)
                    c.drawArc(rect, -50f, 100f, false, line)
                }
            }
            Kind.TRASH -> {
                // tempat sampah: tutup + pegangan, badan menyempit ke bawah, dua garis isi
                c.drawLine(4.5f, 6.5f, 19.5f, 6.5f, line)
                path.reset()
                path.moveTo(9.5f, 6.5f); path.lineTo(9.5f, 4f); path.lineTo(14.5f, 4f); path.lineTo(14.5f, 6.5f)
                path.moveTo(6.5f, 6.5f); path.lineTo(7.5f, 20f); path.lineTo(16.5f, 20f); path.lineTo(17.5f, 6.5f)
                c.drawPath(path, line)
                c.drawLine(10.3f, 10f, 10.5f, 16.5f, line)
                c.drawLine(13.7f, 10f, 13.5f, 16.5f, line)
            }
            Kind.CHIP -> {
                rect.set(7f, 7f, 17f, 17f)
                c.drawRoundRect(rect, 2f, 2f, line)
                for (p in floatArrayOf(9.5f, 12f, 14.5f)) {
                    c.drawLine(p, 3.8f, p, 7f, line)
                    c.drawLine(p, 17f, p, 20.2f, line)
                    c.drawLine(3.8f, p, 7f, p, line)
                    c.drawLine(17f, p, 20.2f, p, line)
                }
                rect.set(10f, 10f, 14f, 14f)
                c.drawRoundRect(rect, 1f, 1f, fill)
            }
        }
        c.restore()
    }
}

/**
 * Panel mode biasa/default, gaya menu AssistiveTouch iOS (gelap, ikon putih):
 *  - kiri  : daftar semua aplikasi terpasang (otomatis, bisa di-scroll ke bawah)
 *  - kanan : 3 x 3 tombol (Power, Screenshot, Record / Rotate Screen, Home, Pengaturan / Volume Up, Cleaner, Volume Down)
 *  - Power   : membuka 2 pilihan, Matikan Daya dan Mulai Ulang
 *  - Cleaner : membuka 2 pilihan, Ram Cleaner dan Cache Cleaner
 */
class NormalPanel(private val ctx: Context, private val act: Actions) {

    interface Actions {
        fun onOutside()
        fun onShutdown()
        fun onReboot()
        fun onScreenshot()
        fun onRecord()
        fun onRotate()
        fun onHome()
        fun onSettings()
        fun onVolume(up: Boolean)
        fun onRamClean()
        fun onCacheClean()
        fun onOpenApp(launch: Intent, floating: Boolean)
    }

    private companion object {
        val TEXT = Color.parseColor("#F2F2F7")
        val MUTED = Color.parseColor("#8E8E93")
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        /** Tahan tombol volume: jeda sebelum mengulang, lalu selang antar ulangan (ms). */
        const val REPEAT_DELAY = 380L
        const val REPEAT_MS = 85L
    }

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()

    private fun shape(fill: Int, r: Int, stroke: Int = Color.TRANSPARENT, sw: Int = 0) = GradientDrawable().apply {
        setColor(fill); cornerRadius = r.toFloat(); if (sw > 0) setStroke(sw, stroke)
    }

    private fun ripple(content: android.graphics.drawable.Drawable?, r: Int, rippleAlpha: Int = 60) = RippleDrawable(
        ColorStateList.valueOf(Color.argb(rippleAlpha, 255, 255, 255)), content, shape(Color.WHITE, r)
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val appCol = LinearLayout(ctx)
    private val powerMenu: View
    private val cleanerMenu: View
    private lateinit var recIcon: ToolIconView
    private lateinit var recLabel: TextView
    private var repeatTask: Runnable? = null
    @Volatile private var loading = false
    private var shownPkgs: List<String> = emptyList()

    val root = FrameLayout(ctx)

    init {
        root.background = shape(Color.argb(238, 44, 44, 48), dp(28), Color.argb(40, 255, 255, 255), dp(1))
        root.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_OUTSIDE) act.onOutside(); false }

        // kolom aplikasi (kiri)
        appCol.orientation = LinearLayout.VERTICAL
        appCol.gravity = Gravity.CENTER_HORIZONTAL
        appCol.setPadding(dp(4), dp(6), dp(4), dp(6))
        val appScroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            background = shape(Color.argb(46, 255, 255, 255), dp(20))
            addView(appCol)
        }

        // grid tombol 3 x 3 (kanan)
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        fun row(a: View, b: View, c: View) = LinearLayout(ctx).apply {
            isBaselineAligned = false
            addView(a, LinearLayout.LayoutParams(0, MATCH, 1f))
            addView(b, LinearLayout.LayoutParams(0, MATCH, 1f))
            addView(c, LinearLayout.LayoutParams(0, MATCH, 1f))
        }
        fun addRow(r: View) = grid.addView(r, LinearLayout.LayoutParams(MATCH, 0, 1f))

        val recBox = tile(ToolIconView.Kind.RECORD, "Record") { act.onRecord() }
        recIcon = (recBox as ViewGroup).getChildAt(0) as ToolIconView
        recLabel = (recBox as ViewGroup).getChildAt(1) as TextView
        addRow(row(
            tile(ToolIconView.Kind.POWER, "Power") { showPowerMenu() },
            tile(ToolIconView.Kind.SHOT, "Screenshot") { act.onScreenshot() },
            recBox
        ))
        addRow(row(
            tile(ToolIconView.Kind.ROTATE, "Rotate Screen") { act.onRotate() },
            tile(ToolIconView.Kind.HOME, "Home") { act.onHome() },
            tile(ToolIconView.Kind.GEAR, "Pengaturan") { act.onSettings() }
        ))
        addRow(row(
            repeatTile(ToolIconView.Kind.VOL_UP, "Volume Up", true),
            tile(ToolIconView.Kind.CHIP, "Cleaner") { showCleanerMenu() },
            repeatTile(ToolIconView.Kind.VOL_DOWN, "Volume Down", false)
        ))

        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            addView(appScroll, LinearLayout.LayoutParams(dp(64), MATCH))
            addView(grid, LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dp(8) })
        }
        root.addView(content, FrameLayout.LayoutParams(MATCH, MATCH))

        powerMenu = buildOptionMenu(
            ToolIconView.Kind.POWER, "Matikan Daya", { act.onShutdown() },
            ToolIconView.Kind.ROTATE, "Mulai Ulang", { act.onReboot() }
        )
        root.addView(powerMenu, FrameLayout.LayoutParams(MATCH, MATCH))
        cleanerMenu = buildOptionMenu(
            ToolIconView.Kind.CHIP, "Ram Cleaner", { act.onRamClean() },
            ToolIconView.Kind.TRASH, "Cache Cleaner", { act.onCacheClean() }
        )
        root.addView(cleanerMenu, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    /** Ukuran jendela panel (lebar, tinggi) dalam piksel; isi panel menyesuaikan lewat bobot. */
    fun sizeNow(): Pair<Int, Int> {
        val dm = ctx.resources.displayMetrics
        val shortSide = minOf(dm.widthPixels, dm.heightPixels)
        val w = minOf((shortSide * 0.94f).toInt(), dp(340))
        val h = minOf(dp(262), (dm.heightPixels * 0.92f).toInt())
        return Pair(w, h)
    }

    /** Dipanggil setiap panel dibuka: tutup menu power dan segarkan daftar aplikasi. */
    /** Atur transparansi isi panel (dipakai animasi tutup: isi memudar dulu, badan panel menyusut ke tombol). */
    fun setContentAlpha(a: Float) {
        for (i in 0 until root.childCount) root.getChildAt(i).alpha = a
    }

    fun onOpen() {
        setContentAlpha(1f)
        stopRepeat()
        powerMenu.visibility = View.GONE
        cleanerMenu.visibility = View.GONE
        reloadApps()
    }

    // ---------- tombol ----------
    private fun tile(kind: ToolIconView.Kind, label: String, onClick: () -> Unit): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(2), dp(6), dp(2), dp(6))
            isClickable = true; isFocusable = true
            background = ripple(null, dp(14))
            contentDescription = label
            setOnClickListener { onClick() }
        }
        box.addView(ToolIconView(ctx, kind), LinearLayout.LayoutParams(dp(30), dp(30)))
        box.addView(TextView(ctx).apply {
            text = label; setTextColor(TEXT); textSize = 10.5f
            gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(5) })
        return box
    }

    /** Tombol volume: ketuk = sekali, tahan = naik/turun berulang sampai dilepas. */
    private fun repeatTile(kind: ToolIconView.Kind, label: String, up: Boolean): View {
        val box = tile(kind, label) { }
        box.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> startRepeat(up)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stopRepeat()
            }
            false // tetap diteruskan ke tombol supaya efek tekan (ripple) jalan
        }
        return box
    }

    private fun startRepeat(up: Boolean) {
        stopRepeat()
        act.onVolume(up)
        val r = object : Runnable {
            override fun run() {
                act.onVolume(up)
                mainHandler.postDelayed(this, REPEAT_MS)
            }
        }
        repeatTask = r
        mainHandler.postDelayed(r, REPEAT_DELAY)
    }

    fun stopRepeat() {
        repeatTask?.let { mainHandler.removeCallbacks(it) }
        repeatTask = null
    }

    /** Tombol Record berubah jadi Stop + waktu berjalan selama merekam. */
    fun setRecording(rec: Boolean, sec: Int) {
        recIcon.recording = rec
        recLabel.text = if (rec) String.format(java.util.Locale.US, "Stop %02d:%02d", sec / 60, sec % 60) else "Record"
        recLabel.setTextColor(if (rec) Color.parseColor("#FF453A") else TEXT)
    }

    // ---------- menu 2 pilihan: Power (Matikan Daya / Mulai Ulang) dan Cleaner (Ram Cleaner / Cache Cleaner) ----------
    private fun showPowerMenu() { powerMenu.visibility = View.VISIBLE }
    private fun showCleanerMenu() { cleanerMenu.visibility = View.VISIBLE }

    private fun bigOption(kind: ToolIconView.Kind, label: String, onClick: () -> Unit): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true; isFocusable = true
            background = ripple(shape(Color.argb(34, 255, 255, 255), dp(18)), dp(18), 80)
            contentDescription = label
            setOnClickListener { onClick() }
        }
        box.addView(ToolIconView(ctx, kind), LinearLayout.LayoutParams(dp(36), dp(36)))
        box.addView(TextView(ctx).apply {
            text = label; setTextColor(TEXT); textSize = 12.5f; gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(8) })
        return box
    }

    private fun buildOptionMenu(
        k1: ToolIconView.Kind, l1: String, a1: () -> Unit,
        k2: ToolIconView.Kind, l2: String, a2: () -> Unit
    ): View {
        val menu = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = shape(Color.argb(250, 38, 38, 42), dp(28))
            setPadding(dp(16), dp(16), dp(16), dp(10))
            isClickable = true // tangkap sentuhan supaya tidak tembus ke tombol di belakang
            visibility = View.GONE
        }
        val options = LinearLayout(ctx).apply { gravity = Gravity.CENTER }
        options.addView(
            bigOption(k1, l1) { menu.visibility = View.GONE; a1() },
            LinearLayout.LayoutParams(0, dp(100), 1f).apply { rightMargin = dp(6) }
        )
        options.addView(
            bigOption(k2, l2) { menu.visibility = View.GONE; a2() },
            LinearLayout.LayoutParams(0, dp(100), 1f).apply { leftMargin = dp(6) }
        )
        menu.addView(options, LinearLayout.LayoutParams(MATCH, WRAP))
        menu.addView(TextView(ctx).apply {
            text = "Batal"; setTextColor(MUTED); textSize = 13f; gravity = Gravity.CENTER
            setPadding(dp(24), dp(12), dp(24), dp(8))
            isClickable = true; isFocusable = true
            setOnClickListener { menu.visibility = View.GONE }
        }, LinearLayout.LayoutParams(WRAP, WRAP))
        return menu
    }

    // ---------- daftar aplikasi ----------
    private fun appCell(e: AppEntry): View {
        val cell = FrameLayout(ctx).apply {
            isClickable = true; isFocusable = true
            background = ripple(shape(Color.argb(28, 255, 255, 255), dp(14)), dp(14), 70)
            contentDescription = e.label
            // ketuk = jendela mengambang, tekan lama = layar penuh (sama seperti mode Game)
            setOnClickListener { act.onOpenApp(e.launch, true) }
            setOnLongClickListener { act.onOpenApp(e.launch, false); true }
        }
        cell.addView(ImageView(ctx).apply {
            setImageDrawable(e.icon); scaleType = ImageView.ScaleType.FIT_CENTER
        }, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
        return cell
    }

    private fun showApps(list: List<AppEntry>) {
        shownPkgs = list.map { it.pkg }
        appCol.removeAllViews()
        for (e in list) {
            appCol.addView(appCell(e), LinearLayout.LayoutParams(dp(52), dp(52)).apply {
                topMargin = dp(3); bottomMargin = dp(3)
            })
        }
    }

    /** Muat daftar aplikasi di thread terpisah; tampilan hanya diganti kalau daftarnya berubah. */
    fun reloadApps() {
        if (loading) return
        loading = true
        Thread {
            try {
                val list = AppEntries.load(ctx)
                val pkgs = list.map { it.pkg }
                mainHandler.post { if (pkgs != shownPkgs) showApps(list) }
            } finally {
                loading = false
            }
        }.start()
    }
}
