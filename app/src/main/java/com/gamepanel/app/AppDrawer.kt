package com.gamepanel.app

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Lemari aplikasi: grid 4 kolom x 3 baris per halaman, pindah halaman dengan geser ke samping.
 * Aplikasi yang disematkan tampil paling depan (halaman 1) dengan lencana pin.
 *
 * Tap = jendela mengambang, tekan lama = layar penuh (seperti sebelumnya).
 * Tombol "Sematkan" mengaktifkan mode sematan: tap aplikasi untuk menyematkan / melepas.
 */
class AppDrawer(
    private val ctx: Context,
    private val pageWidthPx: Int,
    private val onOpen: (launch: Intent, floating: Boolean) -> Unit
) {
    companion object {
        const val COLS = 4
        const val ROWS = 3
        const val PER_PAGE = COLS * ROWS
        private const val PREF_PINNED = "pinned_apps"
        private val ACCENT = Color.parseColor("#1677E8")
        private val GRAY = Color.parseColor("#54708D")
        private val DOT_OFF = Color.parseColor("#BBD8FA")
    }

    private class Entry(val pkg: String, val label: String, val icon: Drawable, val launch: Intent)

    /** Gulir horizontal yang selalu berhenti tepat di satu halaman. */
    private class PagerScroll(
        ctx: Context,
        private val pageW: Int,
        private val onPage: (Int) -> Unit
    ) : HorizontalScrollView(ctx) {
        private var startPage = 0
        private var flingV = 0

        init {
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
        }

        fun currentPage(): Int = if (pageW > 0) (scrollX + pageW / 2) / pageW else 0

        // Tanpa inersia bawaan; perpindahan halaman diatur oleh snap()
        override fun fling(velocityX: Int) { flingV = velocityX }

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            onPage(currentPage())
        }

        private fun begin() { startPage = currentPage(); flingV = 0 }

        // Sentuhan awal biasanya ditangkap ikon aplikasi, jadi dicatat di sini juga
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) begin()
            return super.onInterceptTouchEvent(ev)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) begin()
            val handled = super.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) snap()
            return handled
        }

        private fun snap() {
            val count = (getChildAt(0) as? ViewGroup)?.childCount ?: return
            if (count == 0 || pageW <= 0) return
            var target = currentPage()
            // sentakan cepat = pindah satu halaman dari posisi awal
            if (abs(flingV) > 500) target = if (flingV > 0) startPage + 1 else startPage - 1
            target = target.coerceIn(0, count - 1)
            smoothScrollTo(target * pageW, 0)
        }
    }

    val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private val prefs = ctx.getSharedPreferences("game_panel", Context.MODE_PRIVATE)
    private val pinned = HashSet<String>(prefs.getStringSet(PREF_PINNED, emptySet<String>()) ?: emptySet<String>())
    // Urutan tampilan memakai salinan ini, supaya ikon tidak loncat saat sedang menyematkan beberapa aplikasi
    private var sortPinned: Set<String> = HashSet(pinned)
    private var pinMode = false
    private val entries: List<Entry> = loadEntries()
    private val dotShapes = ArrayList<GradientDrawable>()
    private var lastDot = -1

    private lateinit var pager: PagerScroll
    private lateinit var pages: LinearLayout
    private lateinit var dots: LinearLayout
    private lateinit var pinChip: TextView
    private lateinit var pinHint: TextView

    init { build() }

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).roundToInt()

    private fun shape(fill: Int, r: Int, stroke: Int = Color.TRANSPARENT, sw: Int = 0) = GradientDrawable().apply {
        setColor(fill); cornerRadius = r.toFloat(); if (sw > 0) setStroke(sw, stroke)
    }

    @Suppress("DEPRECATION")
    private fun loadEntries(): List<Entry> = try {
        val pm = ctx.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(launcherIntent, 0)
            .distinctBy { it.activityInfo.packageName }
            .filter { it.activityInfo.packageName != ctx.packageName }
            .mapNotNull { info ->
                val pkg = info.activityInfo.packageName
                val launch = pm.getLaunchIntentForPackage(pkg) ?: return@mapNotNull null
                Entry(pkg, info.loadLabel(pm).toString(), info.loadIcon(pm), launch)
            }
    } catch (_: Exception) { emptyList() }

    private fun build() {
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val match = ViewGroup.LayoutParams.MATCH_PARENT

        val head = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(ctx).apply {
            text = "Semua aplikasi"; setTextColor(ACCENT); textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, wrap, 1f))
        pinChip = TextView(ctx).apply {
            textSize = 11f; gravity = Gravity.CENTER
            setPadding(dp(10), dp(5), dp(10), dp(5))
            isClickable = true; isFocusable = true
            setOnClickListener { setPinMode(!pinMode) }
        }
        head.addView(pinChip, LinearLayout.LayoutParams(wrap, wrap))
        root.addView(head, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(14) })

        pinHint = TextView(ctx).apply {
            text = "Ketuk aplikasi untuk menyematkan atau melepas. Aplikasi yang disematkan tampil paling depan."
            setTextColor(GRAY); textSize = 10.5f
        }
        root.addView(pinHint, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(4) })
        refreshChip()

        if (entries.isEmpty()) {
            root.addView(TextView(ctx).apply {
                text = "Tidak ada aplikasi launcher yang ditemukan"; setTextColor(GRAY); textSize = 11f
            })
            pinChip.visibility = View.GONE
            return
        }

        pages = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        pager = PagerScroll(ctx, pageWidthPx) { updateDots(it) }
        pager.addView(pages, FrameLayout.LayoutParams(wrap, wrap))
        root.addView(pager, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(4) })

        dots = LinearLayout(ctx).apply { gravity = Gravity.CENTER }
        root.addView(dots, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(6) })

        fillPages(0)
    }

    private fun refreshChip() {
        pinChip.text = if (pinMode) "✓ Selesai" else "📌 Sematkan"
        pinChip.setTextColor(if (pinMode) Color.WHITE else ACCENT)
        pinChip.background = shape(
            if (pinMode) ACCENT else Color.parseColor("#EAF3FF"), dp(14), Color.parseColor("#B8D9F8"), dp(1)
        )
        pinHint.visibility = if (pinMode) View.VISIBLE else View.GONE
    }

    private fun setPinMode(on: Boolean) {
        if (entries.isEmpty() || on == pinMode) return
        pinMode = on
        refreshChip()
        if (on) {
            fillPages(pager.currentPage())
        } else {
            // selesai menyematkan: urutkan ulang dan tampilkan halaman 1 (yang disematkan ada di depan)
            sortPinned = HashSet(pinned)
            fillPages(0)
        }
    }

    private fun togglePin(e: Entry) {
        val nowPinned = pinned.add(e.pkg)
        if (!nowPinned) pinned.remove(e.pkg)
        prefs.edit().putStringSet(PREF_PINNED, HashSet(pinned)).apply()
        Toast.makeText(
            ctx, if (nowPinned) "Disematkan: ${e.label}" else "Sematan dilepas: ${e.label}", Toast.LENGTH_SHORT
        ).show()
        fillPages(pager.currentPage())
    }

    private fun fillPages(keepPage: Int) {
        val sorted = entries.sortedWith(
            compareByDescending<Entry> { it.pkg in sortPinned }.thenBy { it.label.lowercase() }
        )
        pages.removeAllViews()
        val count = (sorted.size + PER_PAGE - 1) / PER_PAGE
        for (p in 0 until count) {
            val grid = GridLayout(ctx).apply { columnCount = COLS; rowCount = ROWS }
            val from = p * PER_PAGE
            sorted.subList(from, minOf(from + PER_PAGE, sorted.size)).forEachIndexed { i, e ->
                val lp = GridLayout.LayoutParams(
                    GridLayout.spec(i / COLS), GridLayout.spec(i % COLS, 1f)
                ).apply {
                    width = 0; height = ViewGroup.LayoutParams.WRAP_CONTENT
                    setMargins(dp(2), dp(2), dp(2), dp(2))
                }
                grid.addView(cell(e), lp)
            }
            pages.addView(grid, LinearLayout.LayoutParams(pageWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        buildDots(count)
        val page = keepPage.coerceIn(0, (count - 1).coerceAtLeast(0))
        pager.post { pager.scrollTo(page * pageWidthPx, 0); updateDots(page) }
    }

    private fun cell(e: Entry): View {
        val item = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(3), dp(8), dp(3), dp(8))
        }
        item.addView(ImageView(ctx).apply {
            setImageDrawable(e.icon); scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        item.addView(TextView(ctx).apply {
            text = e.label; setTextColor(Color.parseColor("#24496F"))
            textSize = 10f; gravity = Gravity.CENTER; maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })

        val frame = FrameLayout(ctx).apply {
            isClickable = true; isFocusable = true
            background = RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#443B91E8")),
                // di mode sematan semua ikon diberi bingkai tipis sebagai tanda bisa diketuk
                if (pinMode) shape(Color.parseColor("#EEF6FF"), dp(10), Color.parseColor("#B8D9F8"), dp(1)) else null,
                shape(Color.WHITE, dp(10))
            )
            // tap = jendela mengambang (freeform), tekan lama = layar penuh biasa
            setOnClickListener { if (pinMode) togglePin(e) else onOpen(e.launch, true) }
            setOnLongClickListener { if (!pinMode) onOpen(e.launch, false); true }
        }
        frame.addView(item, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (e.pkg in pinned) {
            frame.addView(TextView(ctx).apply { text = "📌"; textSize = 10f },
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                ).apply { topMargin = dp(2); rightMargin = dp(4) })
        }
        return frame
    }

    private fun buildDots(count: Int) {
        dots.removeAllViews()
        dotShapes.clear()
        lastDot = -1
        if (count <= 1) { dots.visibility = View.GONE; return }
        dots.visibility = View.VISIBLE
        repeat(count) {
            val dot = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(DOT_OFF) }
            dotShapes.add(dot)
            dots.addView(View(ctx).apply { background = dot },
                LinearLayout.LayoutParams(dp(6), dp(6)).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
    }

    private fun updateDots(page: Int) {
        if (page == lastDot || dotShapes.isEmpty()) return
        lastDot = page
        dotShapes.forEachIndexed { i, d -> d.setColor(if (i == page) ACCENT else DOT_OFF) }
    }
}
