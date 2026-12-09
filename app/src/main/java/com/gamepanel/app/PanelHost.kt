package com.gamepanel.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout

/**
 * Satu jendela layar penuh yang menampung seluruh tampilan panel: scrim (penangkap ketukan di luar panel),
 * tombol tiruan ([ghost]) dan panel itu sendiri.
 *
 * Kenapa satu jendela: panel dan tombol mengambang dulu dua jendela terpisah. Android tidak menjamin dua jendela
 * berganti pada frame yang sama, jadi saat panel menutup sering ada satu frame yang "kosong" atau "dobel" (kedip).
 * Sekarang seluruh animasi buka/tutup terjadi di dalam satu jendela ini. Serah-terima ke tombol asli dibuat tak
 * terlihat: tombol tiruan identik dengan yang asli (opak, posisi dan ukuran sama), dan tombol asli baru
 * dimunculkan/disembunyikan ketika tombol tiruan sedang menutupinya.
 *
 * Seluruh animasi digerakkan satu parameter, [openness]: 0 = panel sebesar tombol di posisi tombol,
 * 1 = panel penuh di tengah layar. Buka = 0 -> 1, tutup = kembali ke 0, jadi keduanya selalu simetris.
 */
class PanelHost(
    ctx: Context,
    private val panel: View,
    private val onScrimTap: () -> Unit
) : FrameLayout(ctx) {

    private val ghost = FloatButton(ctx)
    private val scrim = View(ctx)

    private var anim: ValueAnimator? = null
    private var frameGen = 0
    private var holdGhost = false

    /** 0 = menyatu dengan tombol, 1 = panel terbuka penuh. */
    var openness = 0f
        private set

    // geometri (piksel layar) yang dihitung di prepare()
    private var sx0 = 1f
    private var sy0 = 1f
    private var dx = 0f // pusat panel - pusat tombol
    private var dy = 0f

    init {
        // Ketukan di luar panel menutup panel; ketukan tidak diteruskan ke aplikasi di bawahnya.
        scrim.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) onScrimTap()
            true
        }
        addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(ghost, FrameLayout.LayoutParams(1, 1, Gravity.TOP or Gravity.START))
        panel.isClickable = true // ketukan di bagian kosong panel jangan jatuh ke scrim
        addView(panel, FrameLayout.LayoutParams(1, 1, Gravity.CENTER))
    }

    /** Siapkan geometri untuk satu kali buka. Panggil sebelum jendela ditambahkan ke layar. */
    fun prepare(
        screenW: Int, screenH: Int, panelW: Int, panelH: Int,
        fabX: Int, fabY: Int, fabSize: Int, recording: Boolean, seconds: Int
    ) {
        cancel()
        ghost.recording = recording
        ghost.seconds = seconds
        (ghost.layoutParams as FrameLayout.LayoutParams).also {
            it.width = fabSize; it.height = fabSize; it.leftMargin = fabX; it.topMargin = fabY
        }
        ghost.requestLayout()
        (panel.layoutParams as FrameLayout.LayoutParams).also { it.width = panelW; it.height = panelH }
        panel.requestLayout()

        // FrameLayout memusatkan panel dengan pembagian bilangan bulat; samakan supaya pivot tepat
        val left = (screenW - panelW) / 2
        val top = (screenH - panelH) / 2
        val fcx = fabX + fabSize / 2f
        val fcy = fabY + fabSize / 2f
        dx = (left + panelW / 2f) - fcx
        dy = (top + panelH / 2f) - fcy
        sx0 = fabSize.toFloat() / panelW
        sy0 = fabSize.toFloat() / panelH
        panel.pivotX = fcx - left
        panel.pivotY = fcy - top
        panel.setLayerType(View.LAYER_TYPE_HARDWARE, null) // dipertahankan sampai reset(): tanpa pergantian layer di tengah animasi
        holdGhost = false
        render(0f)
    }

    private fun setContentAlpha(a: Float) {
        val g = panel as? ViewGroup ?: return
        for (i in 0 until g.childCount) g.getChildAt(i).alpha = a
    }

    private fun render(v: Float) {
        openness = v
        val sx = sx0 + (1f - sx0) * v
        val sy = sy0 + (1f - sy0) * v
        panel.scaleX = sx
        panel.scaleY = sy
        // skala berporos di pusat tombol; geser agar pusat panel berpindah mulus dari pusat tombol ke pusat layar
        panel.translationX = dx * (v - sx)
        panel.translationY = dy * (v - sy)
        panel.alpha = (v / 0.2f).coerceIn(0f, 1f)
        setContentAlpha(((v - 0.35f) / 0.45f).coerceIn(0f, 1f))
        ghost.alpha = if (holdGhost) 1f else ((0.55f - v) / 0.4f).coerceIn(0f, 1f)
    }

    private fun cancelAnim() {
        val a = anim
        anim = null
        a?.cancel() // pendengar akhir melihat anim !== a, jadi tidak melanjutkan apa pun
    }

    /** Batalkan animasi dan semua callback tertunda. */
    fun cancel() {
        cancelAnim()
        frameGen++
    }

    /**
     * Buka: tombol tiruan menutupi tombol asli selama [HOLD_FRAMES] frame, baru [onCovered] dipanggil
     * (tombol asli boleh disembunyikan), lalu panel tumbuh dari tombol.
     */
    fun animateOpen(onCovered: () -> Unit) {
        cancelAnim()
        val from = openness
        holdGhost = true
        var frames = 0
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = OPEN_MS
        a.interpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
        a.addUpdateListener {
            val e = it.animatedValue as Float
            if (holdGhost && ++frames >= HOLD_FRAMES) {
                holdGhost = false
                onCovered()
            }
            render(from + (1f - from) * e)
        }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (anim !== animation) return
                anim = null
                holdGhost = false
                render(1f)
            }
        })
        anim = a
        a.start()
    }

    /** Tutup: panel menyusut ke tombol. [onClosed] dipanggil saat tombol tiruan sudah menutupi posisi tombol. */
    fun animateClose(onClosed: () -> Unit) {
        cancelAnim()
        val from = openness
        holdGhost = false
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = CLOSE_MS
        a.interpolator = PathInterpolator(0.3f, 0f, 0.2f, 1f)
        a.addUpdateListener { render(from * (1f - (it.animatedValue as Float))) }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (anim !== animation) return
                anim = null
                render(0f)
                onClosed()
            }
        })
        anim = a
        a.start()
    }

    /** Tutup seketika (tanpa animasi), misalnya sebelum layar difoto. */
    fun snapClosed() {
        cancelAnim()
        holdGhost = false
        render(0f)
    }

    /** Jalankan [block] setelah [n] frame layar, kecuali sudah dibatalkan oleh [cancel]/[prepare]. */
    fun afterFrames(n: Int, block: () -> Unit) {
        val gen = ++frameGen
        fun step(left: Int) {
            Choreographer.getInstance().postFrameCallback {
                if (gen != frameGen) return@postFrameCallback
                if (left <= 1) block() else step(left - 1)
            }
        }
        step(n)
    }

    /** Kembalikan ke keadaan tersembunyi dan lepas layer hardware (setelah jendela dilepas). */
    fun reset() {
        cancel()
        holdGhost = false
        panel.setLayerType(View.LAYER_TYPE_NONE, null)
        setContentAlpha(1f)
        panel.alpha = 0f
    }

    companion object {
        const val OPEN_MS = 480L
        const val CLOSE_MS = 330L
        /** Frame yang ditunggu sebelum tombol asli disembunyikan: pastikan jendela ini sudah benar-benar tampil. */
        const val HOLD_FRAMES = 3
        /** Frame yang ditunggu sebelum jendela ini dilepas: pastikan tombol asli sudah tampil di bawahnya. */
        const val HANDOFF_FRAMES = 3
    }
}
