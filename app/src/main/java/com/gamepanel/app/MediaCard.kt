package com.gamepanel.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Ikon kontrol media (kotak 24x24) yang digambar lewat Canvas. */
class MediaIconView(ctx: Context, kind: Kind) : View(ctx) {
    enum class Kind { PREV, NEXT, PLAY, PAUSE, PHONE }

    var kind: Kind = kind
        set(v) { if (v != field) { field = v; invalidate() } }

    var tint: Int = Color.WHITE
        set(v) { field = v; invalidate() }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 2.1f
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val rect = RectF()

    override fun onDraw(c: Canvas) {
        val s = min(width, height) / 24f
        if (s <= 0f) return
        line.color = tint
        fill.color = tint
        c.save()
        c.translate((width - 24f * s) / 2f, (height - 24f * s) / 2f)
        c.scale(s, s)
        when (kind) {
            Kind.PREV -> {
                c.drawLine(6f, 5.5f, 6f, 18.5f, line)
                path.reset()
                path.moveTo(18f, 5.5f); path.lineTo(18f, 18.5f); path.lineTo(9.5f, 12f); path.close()
                c.drawPath(path, line)
            }
            Kind.NEXT -> {
                c.drawLine(18f, 5.5f, 18f, 18.5f, line)
                path.reset()
                path.moveTo(6f, 5.5f); path.lineTo(6f, 18.5f); path.lineTo(14.5f, 12f); path.close()
                c.drawPath(path, line)
            }
            Kind.PLAY -> {
                path.reset()
                path.moveTo(8f, 5f); path.lineTo(8f, 19f); path.lineTo(19f, 12f); path.close()
                c.drawPath(path, fill)
                c.drawPath(path, line)
            }
            Kind.PAUSE -> {
                rect.set(6.5f, 5f, 10.5f, 19f)
                c.drawRoundRect(rect, 1.3f, 1.3f, fill)
                rect.set(13.5f, 5f, 17.5f, 19f)
                c.drawRoundRect(rect, 1.3f, 1.3f, fill)
            }
            Kind.PHONE -> {
                rect.set(7.5f, 3f, 16.5f, 21f)
                c.drawRoundRect(rect, 2.2f, 2.2f, line)
                c.drawLine(10.5f, 17.8f, 13.5f, 17.8f, line)
            }
        }
        c.restore()
    }
}

/** Bilah progres lagu: bagian yang sudah diputar bergelombang, sisanya lurus, dengan pegangan. Bisa digeser untuk seek. */
class WaveProgressView(ctx: Context) : View(ctx) {
    /** 0..1 */
    var progress = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }

    var onSeek: ((Float) -> Unit)? = null

    var dragging = false
        private set

    private val d = ctx.resources.displayMetrics.density
    private val played = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        strokeWidth = 3f * d; color = Color.WHITE
    }
    private val rest = Paint(played).apply { color = Color.argb(95, 255, 255, 255) }
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.WHITE }
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val x0 = 4f * d
        val x1 = w - 4f * d
        val px = x0 + (x1 - x0) * progress
        val cy = h / 2f
        c.drawLine(min(px + 3f * d, x1), cy, x1, cy, rest)
        path.reset()
        path.moveTo(x0, cy)
        val amp = 2.6f * d
        val wave = 14f * d
        var x = x0
        while (x < px) {
            x = min(x + 1.5f * d, px)
            path.lineTo(x, cy + amp * sin(((x - x0) / wave * 2.0 * PI)).toFloat())
        }
        c.drawPath(path, played)
        c.drawRoundRect(px - 2f * d, cy - 9f * d, px + 2f * d, cy + 9f * d, 2f * d, 2f * d, thumb)
    }

    private fun fraction(x: Float): Float {
        val span = width - 8f * d
        return if (span <= 0f) 0f else ((x - 4f * d) / span).coerceIn(0f, 1f)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                progress = fraction(e.x)
            }
            MotionEvent.ACTION_MOVE -> progress = fraction(e.x)
            MotionEvent.ACTION_UP -> {
                progress = fraction(e.x)
                dragging = false
                onSeek?.invoke(progress)
            }
            MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }
}

/**
 * Kartu Musik di atas panel, tampilannya meniru kontrol media di notifikasi: sampul album sebagai latar,
 * ikon aplikasi, judul + artis, tombol putar/jeda, sebelumnya, berikutnya, dan bilah progres.
 *
 * Data diambil dari sesi media aktif lewat akses notifikasi ([MediaListener]). Kartu hanya aktif selama
 * terpasang di layar (panel terbuka), jadi tidak memakai baterai saat panel tertutup.
 */
class MediaCard(
    ctx: Context,
    private val onNeedAccess: () -> Unit,
    private val onDismiss: () -> Unit
) : FrameLayout(ctx) {

    private companion object {
        val DEFAULT_BASE = Color.parseColor("#4A4A55")
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }

    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).roundToInt()
    private val handler = Handler(Looper.getMainLooper())

    private val cardBg = GradientDrawable().apply { setColor(DEFAULT_BASE); cornerRadius = 22f * d }
    private val art = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val shade = View(ctx)
    private val appIcon = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val chipIcon = MediaIconView(ctx, MediaIconView.Kind.PHONE)
    private val chipText = TextView(ctx).apply {
        text = "Ponsel ini"; textSize = 11f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1
    }
    private val chip = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), 0, dp(10), 0)
        addView(chipIcon, LinearLayout.LayoutParams(dp(14), dp(14)))
        addView(chipText, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(4) })
    }
    private val title = TextView(ctx).apply {
        setTextColor(Color.WHITE); textSize = 16f; typeface = Typeface.DEFAULT_BOLD
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
    }
    private val artist = TextView(ctx).apply {
        setTextColor(Color.argb(190, 255, 255, 255)); textSize = 12.5f
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
    }
    private val playIcon = MediaIconView(ctx, MediaIconView.Kind.PLAY)
    private val playBtn = FrameLayout(ctx)
    private val prev = MediaIconView(ctx, MediaIconView.Kind.PREV)
    private val next = MediaIconView(ctx, MediaIconView.Kind.NEXT)
    private val wave = WaveProgressView(ctx)

    private var controller: MediaController? = null
    private var sessionsListener: MediaSessionManager.OnActiveSessionsChangedListener? = null
    private var hasAccess = true
    private var playing = false
    private var duration = 0L
    private var artRef: Bitmap? = null

    private val ctrlCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) { refresh() }
        override fun onPlaybackStateChanged(state: PlaybackState?) { refresh() }
        override fun onSessionDestroyed() { handler.post { pickFrom(sessions()) } }
    }

    private val tick = object : Runnable {
        override fun run() {
            updateProgress()
            if (isAttachedToWindow && controller != null) handler.postDelayed(this, 500)
        }
    }

    init {
        background = cardBg
        clipToOutline = true

        addView(art, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(shade, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(appIcon, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(14); topMargin = dp(13)
        })
        addView(chip, FrameLayout.LayoutParams(WRAP, dp(26), Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(10); topMargin = dp(9)
        })

        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(title, LinearLayout.LayoutParams(WRAP, WRAP))
            addView(artist, LinearLayout.LayoutParams(WRAP, WRAP))
        }
        addView(texts, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.START or Gravity.CENTER_VERTICAL).apply {
            leftMargin = dp(14); rightMargin = dp(66); topMargin = dp(2)
        })

        playBtn.addView(playIcon, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        addView(playBtn, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.END or Gravity.CENTER_VERTICAL).apply {
            rightMargin = dp(12); bottomMargin = dp(8)
        })

        val bottom = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(prev, LinearLayout.LayoutParams(dp(26), dp(26)))
            addView(wave, LinearLayout.LayoutParams(0, dp(26), 1f).apply { leftMargin = dp(6); rightMargin = dp(6) })
            addView(next, LinearLayout.LayoutParams(dp(26), dp(26)))
        }
        addView(bottom, FrameLayout.LayoutParams(MATCH, dp(30), Gravity.BOTTOM).apply {
            leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(8)
        })

        playBtn.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            if (playing) c.transportControls.pause() else c.transportControls.play()
        }
        prev.setOnClickListener { controller?.transportControls?.skipToPrevious() }
        next.setOnClickListener { controller?.transportControls?.skipToNext() }
        wave.onSeek = { f ->
            if (duration > 0) controller?.transportControls?.seekTo((f * duration).toLong())
        }
        setOnClickListener {
            val c = controller
            if (!hasAccess) {
                onNeedAccess()
            } else if (c != null) {
                val li = context.packageManager.getLaunchIntentForPackage(c.packageName)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (li != null) runCatching { context.startActivity(li) }
                onDismiss()
            }
        }
        applyBase(DEFAULT_BASE)
        showEmpty()
    }

    // ---------- siklus hidup ----------
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        start()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    private fun msm() = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private fun listener() = ComponentName(context, MediaListener::class.java)

    private fun sessions(): List<MediaController>? = try {
        msm().getActiveSessions(listener())
    } catch (e: Exception) { null }

    private fun start() {
        stop()
        try {
            val l = MediaSessionManager.OnActiveSessionsChangedListener { list -> pickFrom(list) }
            msm().addOnActiveSessionsChangedListener(l, listener(), handler)
            sessionsListener = l
            hasAccess = true
            pickFrom(msm().getActiveSessions(listener()))
        } catch (e: SecurityException) {
            hasAccess = false
            controller = null
            showEmpty()
        } catch (e: Exception) {
            hasAccess = true
            controller = null
            showEmpty()
        }
    }

    private fun stop() {
        handler.removeCallbacks(tick)
        sessionsListener?.let { l -> runCatching { msm().removeOnActiveSessionsChangedListener(l) } }
        sessionsListener = null
        controller?.let { c -> runCatching { c.unregisterCallback(ctrlCallback) } }
        controller = null
    }

    // ---------- sesi media ----------
    private fun pickFrom(list: List<MediaController>?) {
        val best = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list?.firstOrNull()
        if (best?.sessionToken != controller?.sessionToken) {
            controller?.let { c -> runCatching { c.unregisterCallback(ctrlCallback) } }
            controller = best
            best?.registerCallback(ctrlCallback, handler)
        }
        refresh()
    }

    private fun refresh() {
        val c = controller
        if (c == null) { showEmpty(); return }
        val md = c.metadata
        val ps = c.playbackState
        title.text = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: "Tanpa judul"
        artist.text = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: ""
        duration = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        playing = ps?.state == PlaybackState.STATE_PLAYING || ps?.state == PlaybackState.STATE_BUFFERING
        playIcon.kind = if (playing) MediaIconView.Kind.PAUSE else MediaIconView.Kind.PLAY
        appIcon.setImageDrawable(runCatching { context.packageManager.getApplicationIcon(c.packageName) }.getOrNull())

        val bmp = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        setArt(bmp)
        setControlsEnabled(true)
        updateProgress()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    private fun showEmpty() {
        playing = false
        duration = 0L
        title.text = if (hasAccess) "Tidak ada musik" else "Musik"
        artist.text = if (hasAccess) "Putar lagu untuk menampilkan kontrol" else "Ketuk untuk memberi akses notifikasi"
        art.setImageDrawable(null)
        artRef = null
        appIcon.setImageDrawable(null)
        playIcon.kind = MediaIconView.Kind.PLAY
        wave.progress = 0f
        applyBase(DEFAULT_BASE)
        setControlsEnabled(false)
    }

    private fun setControlsEnabled(on: Boolean) {
        val a = if (on) 1f else 0.35f
        playBtn.alpha = a; prev.alpha = a; next.alpha = a; wave.alpha = a
    }

    private fun setArt(bmp: Bitmap?) {
        if (bmp === artRef) return
        artRef = bmp
        if (bmp == null) {
            art.setImageDrawable(null)
            applyBase(DEFAULT_BASE)
            return
        }
        art.setImageBitmap(bmp)
        val avg = runCatching { Bitmap.createScaledBitmap(bmp, 1, 1, true).getPixel(0, 0) }.getOrDefault(DEFAULT_BASE)
        applyBase(avg)
    }

    // Warna kartu mengikuti sampul: lapisan gelap setengah transparan di atas sampul, tombol berwarna terang.
    private fun applyBase(base: Int) {
        val r = Color.red(base)
        val g = Color.green(base)
        val b = Color.blue(base)
        cardBg.setColor(Color.rgb((r * 0.5f).toInt(), (g * 0.5f).toInt(), (b * 0.5f).toInt()))
        shade.setBackgroundColor(Color.argb(150, (r * 0.55f).toInt(), (g * 0.55f).toInt(), (b * 0.55f).toInt()))
        val light = Color.rgb(
            (r + (255 - r) * 0.82f).toInt(), (g + (255 - g) * 0.82f).toInt(), (b + (255 - b) * 0.82f).toInt()
        )
        val dark = Color.rgb((r * 0.3f).toInt(), (g * 0.3f).toInt(), (b * 0.3f).toInt())
        playBtn.background = GradientDrawable().apply { setColor(light); cornerRadius = 15f * d }
        playIcon.tint = dark
        chip.background = GradientDrawable().apply { setColor(light); cornerRadius = 13f * d }
        chipText.setTextColor(dark)
        chipIcon.tint = dark
    }

    // ---------- progres ----------
    private fun currentPos(): Long {
        val ps = controller?.playbackState ?: return 0L
        var p = ps.position
        if (p < 0) return 0L
        if (ps.state == PlaybackState.STATE_PLAYING) {
            p += ((SystemClock.elapsedRealtime() - ps.lastPositionUpdateTime) * ps.playbackSpeed).toLong()
        }
        return if (duration > 0) p.coerceIn(0L, duration) else p
    }

    private fun updateProgress() {
        if (wave.dragging) return
        wave.progress = if (duration > 0) currentPos().toFloat() / duration else 0f
    }
}
