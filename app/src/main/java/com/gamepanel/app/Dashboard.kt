package com.gamepanel.app

import android.app.ActivityManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Environment
import android.os.StatFs
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val BLUE = Color.parseColor("#1677E8")
private val NAVY = Color.parseColor("#12305A")
private val SUB = Color.parseColor("#54708D")
private val AMBER = Color.parseColor("#E08A00")
private val RED = Color.parseColor("#D93025")
private val ID = Locale("id", "ID")

/** Ikon vektor sederhana yang digambar lewat Canvas (kotak 24x24). */
class IconView(ctx: Context, private val kind: Kind) : View(ctx) {
    enum class Kind { PULSE, BATTERY, SIGNAL, THERMO, PHONE, CHIP, DRIVE, BOLT, CLOCK, ALERT }

    var level = 1f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var tint = BLUE
        set(v) { field = v; invalidate() }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 2f
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rr = RectF()
    private val path = Path()

    private fun soft(c: Int) = Color.argb(70, Color.red(c), Color.green(c), Color.blue(c))

    override fun onDraw(c: Canvas) {
        val s = min(width, height) / 24f
        c.save()
        c.translate((width - 24f * s) / 2f, (height - 24f * s) / 2f)
        c.scale(s, s)
        stroke.color = tint; stroke.strokeWidth = 2f
        fill.color = tint
        when (kind) {
            Kind.PULSE -> {
                stroke.strokeWidth = 2.2f
                path.reset()
                path.moveTo(2f, 12f); path.lineTo(6f, 12f); path.lineTo(8.5f, 5f)
                path.lineTo(12f, 19f); path.lineTo(15f, 8f); path.lineTo(17f, 12f); path.lineTo(22f, 12f)
                c.drawPath(path, stroke)
            }
            Kind.BATTERY -> {
                rr.set(6f, 4f, 18f, 22f); c.drawRoundRect(rr, 2.5f, 2.5f, stroke)
                rr.set(9.5f, 1.5f, 14.5f, 4f); c.drawRoundRect(rr, 1f, 1f, fill)
                if (level > 0f) {
                    fill.color = Color.argb(210, Color.red(tint), Color.green(tint), Color.blue(tint))
                    rr.set(8f, 20f - 14f * level, 16f, 20f); c.drawRoundRect(rr, 1f, 1f, fill)
                }
            }
            Kind.SIGNAL -> {
                for (i in 0..3) {
                    val h = 6f + i * 4.5f
                    fill.color = if (level > i * 0.25f) tint else soft(tint)
                    rr.set(2f + i * 5.5f, 22f - h, 6f + i * 5.5f, 22f)
                    c.drawRoundRect(rr, 1f, 1f, fill)
                }
            }
            Kind.THERMO -> {
                rr.set(9.5f, 2f, 14.5f, 15.5f); c.drawRoundRect(rr, 2.5f, 2.5f, stroke)
                c.drawCircle(12f, 18.5f, 4f, fill)
                rr.set(11f, 14f - 10f * level, 13f, 17f); c.drawRect(rr, fill)
                stroke.strokeWidth = 1.5f
                c.drawLine(17f, 5f, 20f, 5f, stroke)
                c.drawLine(17f, 8.5f, 20f, 8.5f, stroke)
                c.drawLine(17f, 12f, 20f, 12f, stroke)
            }
            Kind.PHONE -> {
                rr.set(6.5f, 2f, 17.5f, 22f); c.drawRoundRect(rr, 2.5f, 2.5f, stroke)
                c.drawLine(9.5f, 16.5f, 14.5f, 8.5f, stroke)
                c.drawCircle(9.5f, 16.5f, 1.2f, fill)
                c.drawCircle(14.5f, 8.5f, 1.2f, fill)
            }
            Kind.CHIP -> {
                rr.set(6f, 6f, 18f, 18f); c.drawRoundRect(rr, 2f, 2f, stroke)
                rr.set(9.5f, 9.5f, 14.5f, 14.5f); c.drawRoundRect(rr, 1f, 1f, fill)
                stroke.strokeWidth = 1.8f
                for (p in floatArrayOf(9.5f, 12f, 14.5f)) {
                    c.drawLine(p, 3f, p, 6f, stroke); c.drawLine(p, 18f, p, 21f, stroke)
                    c.drawLine(3f, p, 6f, p, stroke); c.drawLine(18f, p, 21f, p, stroke)
                }
            }
            Kind.DRIVE -> {
                path.reset()
                path.moveTo(3f, 10f); path.lineTo(6.5f, 4f); path.lineTo(17.5f, 4f); path.lineTo(21f, 10f)
                c.drawPath(path, stroke)
                rr.set(2.5f, 10f, 21.5f, 20f); c.drawRoundRect(rr, 3f, 3f, stroke)
                c.drawCircle(17.5f, 15f, 1.3f, fill)
                rr.set(5f, 14f, 10f, 16f); c.drawRoundRect(rr, 1f, 1f, fill)
            }
            Kind.BOLT -> {
                path.reset()
                path.moveTo(13f, 2f); path.lineTo(5f, 13.5f); path.lineTo(11f, 13.5f)
                path.lineTo(10f, 22f); path.lineTo(19f, 10f); path.lineTo(13f, 10f); path.close()
                c.drawPath(path, fill)
            }
            Kind.CLOCK -> {
                c.drawCircle(12f, 12f, 9f, stroke)
                path.reset(); path.moveTo(12f, 7f); path.lineTo(12f, 12f); path.lineTo(15.5f, 14f)
                c.drawPath(path, stroke)
            }
            Kind.ALERT -> {
                c.drawCircle(12f, 12f, 9f, stroke)
                c.drawLine(12f, 7f, 12f, 13f, stroke)
                c.drawCircle(12f, 16.5f, 1.2f, fill)
            }
        }
        c.restore()
    }
}

/** Cincin persentase dengan angka di tengah (RAM, penyimpanan). */
class DonutView(ctx: Context) : View(ctx) {
    var pct = 0
        set(v) { field = v.coerceIn(0, 100); invalidate() }

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.parseColor("#BBD8FA") }
    private val prog = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = BLUE; strokeCap = Paint.Cap.ROUND
    }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = NAVY; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat()
        val sw = s * 0.15f
        track.strokeWidth = sw; prog.strokeWidth = sw
        val cx = width / 2f
        val cy = height / 2f
        rect.set(cx - s / 2f + sw / 2f, cy - s / 2f + sw / 2f, cx + s / 2f - sw / 2f, cy + s / 2f - sw / 2f)
        c.drawArc(rect, 0f, 360f, false, track)
        if (pct > 0) c.drawArc(rect, -90f, 360f * pct / 100f, false, prog)
        txt.textSize = s * 0.26f
        val fm = txt.fontMetrics
        c.drawText("$pct%", cx, cy - (fm.ascent + fm.descent) / 2f, txt)
    }
}

/** Kumpulan kartu monitor: Beban CPU, Baterai, Jaringan, Termal, Tampilan, RAM, Penyimpanan. */
class Dashboard(
    private val ctx: Context,
    /** Skala kartu Beban CPU. */
    private val scale: Float = 1f,
    /** Skala enam kartu kecil (Baterai s/d Penyimpanan). */
    private val cardScale: Float = scale
) {
    companion object {
        /** Lebar slider brightness dan volume (dp), di sisi kanan kartu. */
        const val PILL_DP = 34

        /** Skala kartu Beban CPU agar tetap muat saat panel dipersempit. 1.0 = lebar kartu 158dp. */
        fun scaleFor(panelDp: Float): Float {
            val card = (panelDp - 28f - PILL_DP - 8f - 8f) / 2f
            return (card / 158f).coerceIn(0.6f, 1f)
        }

        /**
         * Skala enam kartu kecil. Lebar kartu sudah dikurangi dua slider (brightness + volume),
         * dan ukuran dasar kartu dibuat lebih ringkas, jadi acuannya 140dp.
         */
        fun cardScaleFor(panelDp: Float): Float {
            val card = (panelDp - 28f - PILL_DP * 2 - 8f - 8f - 8f) / 2f
            return (card / 140f).coerceIn(0.62f, 1f)
        }
    }

    val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    /** Slider brightness vertikal (di samping kolom Jaringan, Tampilan, Penyimpanan). */
    val brightness = PillSlider(ctx)

    /** Slider volume media, bentuk sama dengan brightness, persis di sebelah kanannya. */
    val volume = PillSlider(ctx, PillSlider.Kind.VOLUME)

    /** Nama GPU, diisi service setelah sesi root/Shizuku terbuka. */
    var gpuName: String = "GPU"

    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private val match = ViewGroup.LayoutParams.MATCH_PARENT

    // CPU
    private lateinit var cpuTitle: TextView
    private lateinit var freqGrid: GridLayout
    private val freqViews = ArrayList<TextView>()
    private var shownCores = -1
    private val graph = GraphView(ctx)
    // baterai
    private lateinit var battIcon: IconView
    private lateinit var battPct: TextView
    private lateinit var battTemp: TextView
    private lateinit var battState: TextView
    private lateinit var battEta: TextView
    private lateinit var etaRow: LinearLayout
    // jaringan
    private lateinit var netIcon: IconView
    private lateinit var netValue: TextView
    private lateinit var netSub: TextView
    // termal
    private lateinit var thIcon: IconView
    private lateinit var thCpu: TextView
    private lateinit var thGpu: TextView
    private lateinit var thStatus: TextView
    private lateinit var thStatusIcon: IconView
    // tampilan
    private lateinit var dispGpu: TextView
    private lateinit var dispRes: TextView
    private lateinit var dispLoad: TextView
    // ram & penyimpanan
    private lateinit var ramDonut: DonutView
    private lateinit var ramUsed: TextView
    private lateinit var ramTotal: TextView
    private lateinit var stoDonut: DonutView
    private lateinit var stoUsed: TextView
    private lateinit var stoTotal: TextView

    init { build() }

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).roundToInt()

    /** dp yang ikut diskalakan mengikuti lebar panel (default: skala kartu kecil). */
    private fun sdp(v: Int, s: Float = cardScale) = dp((v * s).roundToInt())

    private fun tv(t: String, c: Int, sp: Float, bold: Boolean = false, s: Float = cardScale) = TextView(ctx).apply {
        text = t; setTextColor(c); textSize = max(sp * s, 8f)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun card(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor("#FFFFFF"), Color.parseColor("#E4F0FF"))
        ).apply {
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Color.parseColor("#FFD3E6FA"))
        }
        clipToOutline = true
    }

    /** Kartu dengan padding yang ikut diskalakan. */
    private fun cardP(): LinearLayout = card().apply { setPadding(sdp(9), sdp(7), sdp(9), sdp(7)) }

    private fun titleRow(kind: IconView.Kind, text: String) = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(IconView(ctx, kind), LinearLayout.LayoutParams(sdp(15), sdp(15)))
        addView(tv(text, BLUE, 11.5f, true), LinearLayout.LayoutParams(0, wrap, 1f).apply { leftMargin = sdp(5) })
    }

    private fun iconRow(kind: IconView.Kind, label: TextView): Pair<LinearLayout, IconView> {
        val icon = IconView(ctx, kind)
        val row = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(icon, LinearLayout.LayoutParams(sdp(11), sdp(11)))
            addView(label, LinearLayout.LayoutParams(0, wrap, 1f).apply { leftMargin = sdp(3) })
        }
        return Pair(row, icon)
    }

    /** Dua kartu sejajar, tinggi sama. */
    private fun pair(a: View, b: View) = LinearLayout(ctx).apply {
        isBaselineAligned = false
        addView(a, LinearLayout.LayoutParams(0, match, 1f))
        addView(b, LinearLayout.LayoutParams(0, match, 1f).apply { leftMargin = dp(6) })
    }

    private fun body(card: LinearLayout, icon: View, iconDp: Int, text: View) {
        val row = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(icon, LinearLayout.LayoutParams(sdp(iconDp), sdp(iconDp)))
        row.addView(text, LinearLayout.LayoutParams(0, wrap, 1f).apply { leftMargin = sdp(6) })
        card.addView(row, LinearLayout.LayoutParams(match, 0, 1f).apply { topMargin = sdp(5) })
    }

    private fun column(vararg v: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        v.forEach { addView(it) }
    }

    private fun build() {
        // ---- Beban CPU ----
        val cpuCard = card()
        val head = LinearLayout(ctx).apply { setPadding(dp(14), dp(12), dp(14), 0) }
        cpuTitle = tv("Beban CPU: --", BLUE, 13f, true, scale)
        head.addView(IconView(ctx, IconView.Kind.PULSE), LinearLayout.LayoutParams(sdp(18, scale), sdp(18, scale)))
        head.addView(cpuTitle, LinearLayout.LayoutParams(wrap, wrap).apply { leftMargin = sdp(6, scale) })
        head.gravity = Gravity.CENTER_VERTICAL
        cpuCard.addView(head)
        freqGrid = GridLayout(ctx).apply { columnCount = 2; setPadding(dp(8), dp(6), dp(8), dp(2)) }
        cpuCard.addView(freqGrid, LinearLayout.LayoutParams(match, wrap))
        cpuCard.addView(graph, LinearLayout.LayoutParams(match, dp(64)))
        root.addView(cpuCard, LinearLayout.LayoutParams(match, wrap))

        // Tiga baris kartu (Baterai|Jaringan, Termal|Tampilan, RAM|Penyimpanan)
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        // ---- Baterai & Jaringan ----
        val battCard = cardP()
        battCard.addView(titleRow(IconView.Kind.BATTERY, "Baterai"))
        battIcon = IconView(ctx, IconView.Kind.BATTERY)
        battPct = tv("--", NAVY, 17f, true)
        battTemp = tv("--", BLUE, 12f, true).apply { setPadding(sdp(5), 0, 0, 0) }
        val pctRow = LinearLayout(ctx).apply {
            gravity = Gravity.BOTTOM
            addView(battPct); addView(battTemp)
        }
        battState = tv("", NAVY, 9.5f)
        battEta = tv("", NAVY, 9.5f)
        val (stateRow, _) = iconRow(IconView.Kind.BOLT, battState)
        val (eRow, _) = iconRow(IconView.Kind.CLOCK, battEta)
        etaRow = eRow
        body(battCard, battIcon, 32, column(pctRow, stateRow, etaRow))

        val netCard = cardP()
        netCard.addView(titleRow(IconView.Kind.SIGNAL, "Jaringan"))
        netIcon = IconView(ctx, IconView.Kind.SIGNAL)
        netValue = tv("--", NAVY, 17f, true)
        netSub = tv("", BLUE, 9.5f, true)
        body(netCard, netIcon, 32, column(netValue, netSub))
        grid.addView(pair(battCard, netCard), LinearLayout.LayoutParams(match, wrap))

        // ---- Termal & Tampilan ----
        val thCard = cardP()
        thCard.addView(titleRow(IconView.Kind.THERMO, "Termal"))
        thIcon = IconView(ctx, IconView.Kind.THERMO)
        thCpu = tv("CPU: --", NAVY, 11.5f)
        thGpu = tv("GPU: --", NAVY, 11.5f)
        thStatus = tv("", NAVY, 9.5f)
        val (sRow, sIcon) = iconRow(IconView.Kind.ALERT, thStatus)
        thStatusIcon = sIcon
        body(thCard, thIcon, 32, column(thCpu, thGpu, sRow))

        val dispCard = cardP()
        dispCard.addView(titleRow(IconView.Kind.PHONE, "Tampilan"))
        dispGpu = tv("GPU", NAVY, 11f, true)
        dispRes = tv("--", NAVY, 10f)
        dispLoad = tv("", SUB, 9.5f)
        body(dispCard, IconView(ctx, IconView.Kind.PHONE), 32, column(dispGpu, dispRes, dispLoad))
        grid.addView(pair(thCard, dispCard), LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(6) })

        // ---- RAM & Penyimpanan ----
        val ramCard = cardP()
        ramCard.addView(titleRow(IconView.Kind.CHIP, "RAM"))
        ramDonut = DonutView(ctx)
        ramUsed = tv("--", NAVY, 12.5f, true)
        ramTotal = tv("", SUB, 9f)
        body(ramCard, ramDonut, 46, column(ramUsed, ramTotal))

        val stoCard = cardP()
        stoCard.addView(titleRow(IconView.Kind.DRIVE, "Penyimpanan"))
        stoDonut = DonutView(ctx)
        stoUsed = tv("--", NAVY, 12.5f, true)
        stoTotal = tv("", SUB, 9f)
        body(stoCard, stoDonut, 46, column(stoUsed, stoTotal))
        grid.addView(pair(ramCard, stoCard), LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(6) })

        // Slider brightness lalu volume (bentuk sama) persis di sisi kanan kolom Jaringan, Tampilan, dan Penyimpanan
        val side = LinearLayout(ctx).apply { isBaselineAligned = false }
        side.addView(grid, LinearLayout.LayoutParams(0, wrap, 1f))
        side.addView(brightness, LinearLayout.LayoutParams(dp(PILL_DP), match).apply { leftMargin = dp(8) })
        side.addView(volume, LinearLayout.LayoutParams(dp(PILL_DP), match).apply { leftMargin = dp(8) })
        root.addView(side, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(8) })
    }

    // ---------- update ----------
    private fun gb(bytes: Long) = String.format(ID, "%.2f", bytes / 1e9)

    private fun rebuildFreqCells(n: Int) {
        freqGrid.removeAllViews()
        freqViews.clear()
        for (i in 0 until n) {
            val t = tv("-- MHz", NAVY, 18f, true, scale).apply { gravity = Gravity.CENTER }
            freqViews.add(t)
            freqGrid.addView(t, GridLayout.LayoutParams(GridLayout.spec(i / 2), GridLayout.spec(i % 2, 1f)).apply {
                width = 0; height = wrap; setMargins(dp(2), dp(3), dp(2), dp(3))
            })
        }
        shownCores = n
    }

    /** Frekuensi per core, di-update dari loop cepat terpisah. */
    fun updateFreqs(freqs: Map<Int, Int>) {
        for (i in freqViews.indices) freqViews[i].text = freqs[i]?.let { "$it MHz" } ?: "-- MHz"
    }

    fun update(m: Metrics) {
        // CPU
        cpuTitle.text = "Beban CPU: " + (if (m.cpu < 0) "--" else "${m.cpu}%")
        val n = if (m.cores > 0) m.cores else Runtime.getRuntime().availableProcessors()
        if (n != shownCores) rebuildFreqCells(n)
        graph.push(m.cpu)

        // baterai
        battIcon.level = if (m.battPct < 0) 0f else m.battPct / 100f
        battPct.text = if (m.battPct < 0) "--" else "${m.battPct}%"
        battTemp.text = if (m.battTemp.isNaN()) "--" else "${m.battTemp.roundToInt()}°C"
        battState.text = when {
            m.full -> "Terisi penuh"
            m.plugged and 1 != 0 -> "Mengisi AC"
            m.plugged and 2 != 0 -> "Mengisi USB"
            m.plugged and 4 != 0 -> "Mengisi nirkabel"
            else -> "Tidak mengisi"
        }
        if (m.plugged > 0 && !m.full && m.etaMin >= 0) {
            val h = m.etaMin / 60
            val mm = m.etaMin % 60
            battEta.text = "Penuh dalam " + (if (h > 0) "${h}j ${mm}m" else "${mm}m")
            etaRow.visibility = View.VISIBLE
        } else etaRow.visibility = View.GONE

        // jaringan
        netIcon.level = if (m.sigPct < 0) 0f else m.sigPct / 100f
        if (m.netMbps < 0f) netValue.text = "--"
        else {
            val num = String.format(ID, "%.1f", m.netMbps)
            val sp = SpannableString("$num Mbps")
            sp.setSpan(RelativeSizeSpan(0.55f), num.length, sp.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            netValue.text = sp
        }
        netSub.text = if (m.sigPct >= 0) "${m.sigPct}% · ${m.rssi} dBm" else "Tanpa sinyal Wi-Fi"

        // termal
        thCpu.text = "CPU: " + if (m.cpuTemp.isNaN()) "--" else "${m.cpuTemp.roundToInt()}°C"
        thGpu.text = "GPU: " + if (m.gpuTemp.isNaN()) "--" else "${m.gpuTemp.roundToInt()}°C"
        val hot = listOf(m.cpuTemp, m.gpuTemp).filter { !it.isNaN() }.maxOrNull()
        val (status, color) = when {
            hot == null -> Pair("Suhu tidak tersedia", SUB)
            hot >= 75f -> Pair("Perangkat panas", RED)
            hot >= 50f -> Pair("Perangkat hangat", AMBER)
            else -> Pair("Suhu normal", BLUE)
        }
        thStatus.text = status
        thStatus.setTextColor(color)
        thStatusIcon.tint = color
        thIcon.tint = if (hot != null && hot >= 75f) RED else BLUE
        thIcon.level = ((hot ?: 0f) / 100f).coerceIn(0.1f, 1f)

        // tampilan
        dispGpu.text = gpuName
        dispRes.text = displayInfo()
        dispLoad.text = "Beban GPU: " + if (m.gpu < 0) "--" else "${m.gpu}%"

        // RAM
        val mi = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        val used = mi.totalMem - mi.availMem
        ramDonut.pct = if (mi.totalMem > 0) (used * 100 / mi.totalMem).toInt() else 0
        ramUsed.text = "${gb(used)} GB"
        ramTotal.text = "digunakan dari ${gb(mi.totalMem)} GB"

        // penyimpanan
        try {
            val st = StatFs(Environment.getDataDirectory().path)
            val total = st.blockCountLong * st.blockSizeLong
            val usedS = total - st.availableBlocksLong * st.blockSizeLong
            stoDonut.pct = if (total > 0) (usedS * 100 / total).toInt() else 0
            stoUsed.text = "${gb(usedS)} GB"
            stoTotal.text = "digunakan dari ${gb(total)} GB"
        } catch (e: Exception) { stoUsed.text = "--" }
    }

    @Suppress("DEPRECATION")
    private fun displayInfo(): String = try {
        val d = (ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)
        val dm = DisplayMetrics()
        d.getRealMetrics(dm)
        "${min(dm.widthPixels, dm.heightPixels)} x ${maxOf(dm.widthPixels, dm.heightPixels)}  ${d.refreshRate.roundToInt()}Hz"
    } catch (e: Exception) { "--" }
}
