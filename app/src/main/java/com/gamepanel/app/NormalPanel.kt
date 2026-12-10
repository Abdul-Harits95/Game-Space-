package com.gamepanel.app

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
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
    enum class Kind { POWER, SHOT, RECORD, ROTATE, HOME, GEAR, VOL_UP, VOL_DOWN, CHIP, TRASH, AI, TORCH }

    /** Hanya dipakai Kind.RECORD: true = tampil sebagai tombol stop (kotak merah). */
    var recording = false
        set(v) { if (v != field) { field = v; invalidate() } }

    /** Hanya dipakai Kind.TORCH: true = senter menyala (kuning). */
    var lit = false
        set(v) { if (v != field) { field = v; invalidate() } }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.9f; color = Color.WHITE
    }
    private val yellow = Paint(line).apply { color = Color.parseColor("#FFD60A") }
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
            Kind.AI -> {
                // bintang berkilau besar + satu bintang kecil
                path.reset()
                path.moveTo(10.5f, 4f); path.quadTo(11.1f, 11.4f, 18.5f, 12f)
                path.quadTo(11.1f, 12.6f, 10.5f, 20f); path.quadTo(9.9f, 12.6f, 2.5f, 12f)
                path.quadTo(9.9f, 11.4f, 10.5f, 4f); path.close()
                c.drawPath(path, fill)
                path.reset()
                path.moveTo(18.5f, 2.5f); path.quadTo(18.8f, 5.2f, 21.5f, 5.5f)
                path.quadTo(18.8f, 5.8f, 18.5f, 8.5f); path.quadTo(18.2f, 5.8f, 15.5f, 5.5f)
                path.quadTo(18.2f, 5.2f, 18.5f, 2.5f); path.close()
                c.drawPath(path, fill)
            }
            Kind.TORCH -> {
                val p = if (lit) yellow else line
                path.reset()
                path.moveTo(8f, 4.5f); path.lineTo(16f, 4.5f); path.lineTo(14.2f, 9.5f); path.lineTo(9.8f, 9.5f); path.close()
                c.drawPath(path, p)
                rect.set(9.8f, 9.5f, 14.2f, 21f)
                c.drawRoundRect(rect, 1.8f, 1.8f, p)
                c.drawLine(12f, 12.5f, 12f, 15f, p)
                if (lit) {
                    c.drawLine(12f, 0.8f, 12f, 2.4f, yellow)
                    c.drawLine(5.6f, 2.4f, 7f, 3.6f, yellow)
                    c.drawLine(18.4f, 2.4f, 17f, 3.6f, yellow)
                }
            }
        }
        c.restore()
    }
}

/**
 * Panel mode biasa/default (tata letak mengikuti desain):
 *  - atas  : kartu Musik (tampilan seperti kontrol media di notifikasi)
 *  - bawah : slider Volume vertikal di kiri + 3 x 3 tombol
 *            Power, Screenshot, Record / Rotate Screen, Home, Pengaturan / AI, Cleaner, Senter
 *  - layar landscape: kartu Musik di kiri, kotak tombol di kanan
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
        fun onRamClean()
        fun onCacheClean()
        fun onAi()
        fun onMediaAccess()
    }

    private companion object {
        val TEXT = Color.parseColor("#F2F2F7")
        val MUTED = Color.parseColor("#8E8E93")
        val YELLOW = Color.parseColor("#FFD60A")
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        /** Tinggi kartu Musik di mode portrait (dp). */
        const val MEDIA_DP = 120
        /** Tinggi panel di mode portrait (dp): kartu Musik + kotak tombol 3 baris + jarak. */
        const val PANEL_H_DP = 392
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
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val cameraManager = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val content = LinearLayout(ctx)
    private val media = MediaCard(ctx, { act.onMediaAccess() }, { act.onOutside() })
    private val gridBox = LinearLayout(ctx)
    private val volume = PillSlider(ctx, PillSlider.Kind.VOLUME)
    private val powerMenu: View
    private val cleanerMenu: View
    private lateinit var recIcon: ToolIconView
    private lateinit var recLabel: TextView
    private lateinit var torchIcon: ToolIconView
    private lateinit var torchLabel: TextView

    // senter: id kamera belakang yang punya lampu kilat; status dipantau lewat callback sistem
    private var torchOn = false
    private val torchId: String? = runCatching {
        cameraManager.cameraIdList.firstOrNull { id ->
            val c = cameraManager.getCameraCharacteristics(id)
            c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }
    }.getOrNull()
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId != torchId) return
            torchOn = enabled
            updateTorchUi()
        }
    }

    val root = FrameLayout(ctx)

    init {
        root.background = shape(Color.argb(238, 44, 44, 48), dp(28), Color.argb(40, 255, 255, 255), dp(1))
        root.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_OUTSIDE) act.onOutside(); false }

        // grid tombol 3 x 3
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
        val torchBox = tile(ToolIconView.Kind.TORCH, "Senter") { toggleTorch() }
        torchIcon = (torchBox as ViewGroup).getChildAt(0) as ToolIconView
        torchLabel = (torchBox as ViewGroup).getChildAt(1) as TextView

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
            tile(ToolIconView.Kind.AI, "AI") { act.onAi() },
            tile(ToolIconView.Kind.CHIP, "Cleaner") { showCleanerMenu() },
            torchBox
        ))

        // slider volume (kiri) + grid (kanan) di dalam satu kotak
        volume.onChange = { pct, _ ->
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val v = (pct / 100f * max).roundToInt().coerceIn(0, max)
            runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) }
        }
        gridBox.orientation = LinearLayout.HORIZONTAL
        gridBox.background = shape(Color.argb(64, 0, 0, 0), dp(22))
        gridBox.setPadding(dp(8), dp(8), dp(8), dp(8))
        gridBox.addView(volume, LinearLayout.LayoutParams(dp(44), MATCH))
        gridBox.addView(grid, LinearLayout.LayoutParams(0, MATCH, 1f).apply { leftMargin = dp(6) })

        content.setPadding(dp(12), dp(12), dp(12), dp(12))
        content.addView(media)
        content.addView(gridBox)
        applyLayout(false)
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

        runCatching { cameraManager.registerTorchCallback(torchCallback, mainHandler) }
    }

    private fun isLandscape(): Boolean {
        val dm = ctx.resources.displayMetrics
        return dm.widthPixels > dm.heightPixels
    }

    // Portrait: kartu Musik di atas, kotak tombol di bawah. Landscape: kartu Musik di kiri, kotak tombol di kanan.
    private fun applyLayout(landscape: Boolean) {
        content.orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        media.layoutParams = if (landscape) {
            LinearLayout.LayoutParams(0, MATCH, 1f).apply { rightMargin = dp(8) }
        } else {
            LinearLayout.LayoutParams(MATCH, dp(MEDIA_DP)).apply { bottomMargin = dp(8) }
        }
        gridBox.layoutParams = if (landscape) {
            LinearLayout.LayoutParams(0, MATCH, 1.15f)
        } else {
            LinearLayout.LayoutParams(MATCH, 0, 1f)
        }
    }

    /** Ukuran jendela panel (lebar, tinggi) dalam piksel; isi panel menyesuaikan lewat bobot. */
    fun sizeNow(): Pair<Int, Int> {
        val dm = ctx.resources.displayMetrics
        return if (isLandscape()) {
            Pair(minOf((dm.widthPixels * 0.82f).toInt(), dp(620)), minOf(dp(250), (dm.heightPixels * 0.92f).toInt()))
        } else {
            Pair(minOf((dm.widthPixels * 0.94f).toInt(), dp(340)), minOf(dp(PANEL_H_DP), (dm.heightPixels * 0.92f).toInt()))
        }
    }

    /** Atur transparansi isi panel (dipakai animasi tutup: isi memudar dulu, badan panel menyusut ke tombol). */
    fun setContentAlpha(a: Float) {
        for (i in 0 until root.childCount) root.getChildAt(i).alpha = a
    }

    /** Dipanggil setiap panel dibuka: pilih tata letak sesuai orientasi, tutup menu, dan samakan slider volume. */
    fun onOpen() {
        setContentAlpha(1f)
        applyLayout(isLandscape())
        powerMenu.visibility = View.GONE
        cleanerMenu.visibility = View.GONE
        syncVolume()
        updateTorchUi()
    }

    /** Lepas callback sistem saat layanan berhenti. */
    fun release() {
        runCatching { cameraManager.unregisterTorchCallback(torchCallback) }
        mainHandler.removeCallbacksAndMessages(null)
    }

    private fun syncVolume() {
        if (volume.dragging) return
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        volume.progress = if (max > 0) (audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max).roundToInt() else 0
    }

    // ---------- senter ----------
    private fun toggleTorch() {
        val id = torchId ?: return
        runCatching { cameraManager.setTorchMode(id, !torchOn) }
    }

    private fun updateTorchUi() {
        torchIcon.lit = torchOn
        torchLabel.setTextColor(if (torchOn) YELLOW else TEXT)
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
}
