package com.gamepanel.app

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.util.Base64
import java.io.File
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.ViewConfiguration
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.math.roundToInt

class OverlayService : Service() {

    companion object {
        const val ACTION_STOP = "com.gamepanel.app.STOP"
        /** Dikirim MainActivity saat mode diganti, supaya overlay yang sedang jalan dibangun ulang. */
        const val ACTION_RELOAD = "com.gamepanel.app.RELOAD"
        /** Tombol "Stop record" di notifikasi (mode biasa). */
        const val ACTION_STOP_REC = "com.gamepanel.app.STOP_REC"
        /** Pilihan mode tampilan: "normal" (default) atau "game". */
        const val PREF_UI_MODE = "ui_mode"
        @Volatile var isRunning = false
        /** Pengaturan lebar panel (persen dari sisi pendek layar), diatur dari MainActivity. */
        const val PREF_PANEL_W = "panel_width_pct"
        const val DEFAULT_PANEL_W = 85
        const val MIN_PANEL_W = 70
        private const val CH = "game_panel"
        private val ACCENT = Color.parseColor("#1677E8")
        private val CYAN = Color.parseColor("#36B7F4")
        private val STROKE = Color.parseColor("#FFB8D9F8")
        private val GRAY = Color.parseColor("#FF54708D")
        /** Ukuran tombol mengambang (dp), transparansi saat diam, dan jeda sebelum memudar. */
        private const val FAB_DP = 48
        /** Tombol mode biasa sedikit lebih besar supaya waktu rekaman (mm:ss) muat di tengahnya. */
        private const val FAB_DP_NORMAL = 54
        /** Jeda menunggu ketukan kedua di mode biasa (ketuk 2x = kunci layar). */
        private const val DOUBLE_TAP_MS = 350L
        /** Pratinjau screenshot: sisi terpanjang thumbnail (dp) dan lama tampil sebelum menghilang. */
        private const val SHOT_THUMB_DP = 150
        private const val SHOT_SHOW_MS = 5000L
        private const val FAB_IDLE_ALPHA = 0.55f
        private const val FAB_FADE_DELAY = 2500L
        /** Batas rekaman: 1 jam. screenrecord sendiri maks 180 detik per file, jadi direkam berpotongan. */
        private const val REC_MAX_SEC = 3600
        private const val REC_MAX_SEG = 22
    }

    private lateinit var wm: WindowManager
    private lateinit var monitor: Monitor
    private lateinit var fab: FloatButton
    private lateinit var fabParams: WindowManager.LayoutParams
    private var fabAnim: ValueAnimator? = null
    private val fabFade = Runnable {
        if (::fab.isInitialized) fab.animate().alpha(FAB_IDLE_ALPHA).setDuration(400).start()
    }
    private lateinit var panel: View
    private var uiMode = UiMode.NORMAL
    private lateinit var normal: NormalPanel
    private var pendingTap: Runnable? = null
    private lateinit var dash: Dashboard
    private lateinit var modeText: TextView
    private lateinit var dataTile: TextView
    private lateinit var wifiTile: TextView
    private lateinit var recTile: TextView
    private var brightnessHoldUntil = 0L
    private var builtWidthPct = -1
    private var lastBrInt = -1
    // Skala brightness Android: 1..255 (terbukti dari settings get system screen_brightness)
    private val brMin = 1
    private val brMax = 255
    private var lastVol = -1
    private val volMax by lazy { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    private val audio by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private val prefs by lazy { getSharedPreferences("game_panel", Context.MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    private var exec: ScheduledExecutorService? = null
    private var freqExec: ScheduledExecutorService? = null
    private val actionExec = Executors.newCachedThreadPool()
    private var session: ShellSession? = null
    private var mode = Mode.NONE
    @Volatile private var panelOpen = false
    private var running = false
    @Volatile private var recording = false
    @Volatile private var saving = false
    private var recStart = 0L
    private var recSide = 1
    private var recPill: RecordPill? = null
    private var recPillParams: WindowManager.LayoutParams? = null
    private var recPillAnim: ValueAnimator? = null
    private val recTick = object : Runnable {
        override fun run() {
            if (!recording) return
            val ms = SystemClock.elapsedRealtime() - recStart
            val sec = (ms / 1000).toInt()
            recPill?.seconds = sec
            if (sec >= REC_MAX_SEC) { stopRecord(auto = true); return }
            // loop perekam di shell sudah selesai sendiri (gagal mulai / batas potongan): akhiri dan simpan
            if (sec >= 3 && recDir()?.let { File("$it/rec.done").exists() } == true) { stopRecord(); return }
            main.postDelayed(this, 1000 - ms % 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action == ACTION_STOP_REC) {
            if (running) main.post { stopRecord() }
            return START_NOT_STICKY
        }
        // Harus selalu dipanggil setelah startForegroundService(), walau service sudah jalan
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
        if (running) {
            if (intent?.action == ACTION_RELOAD) reloadUi()
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        running = true
        isRunning = true
        uiMode = readMode()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        monitor = Monitor(this)
        buildFab()
        buildPanel()
        wm.addView(fab, fabParams)
        scheduleFabFade()
        val ex = Executors.newSingleThreadScheduledExecutor()
        exec = ex
        ex.execute { openSession() }
        ex.scheduleWithFixedDelay({ tick() }, 500, 1000, TimeUnit.MILLISECONDS)
        // Loop frekuensi terpisah (400 ms), hanya bekerja saat panel terbuka
        val fx = Executors.newSingleThreadScheduledExecutor()
        freqExec = fx
        fx.scheduleWithFixedDelay({ freqTick() }, 700, 400, TimeUnit.MILLISECONDS)
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!running || !::fab.isInitialized) return
        // Layar diputar: tempelkan ulang ke pinggir. Diulang sebentar lagi karena ukuran layar bisa telat terbarui.
        repositionFab()
        repositionRecPill()
        main.postDelayed({ repositionFab(); repositionRecPill() }, 300)
    }

    override fun onDestroy() {
        isRunning = false
        fabAnim?.cancel()
        recPillAnim?.cancel()
        main.removeCallbacksAndMessages(null)
        exec?.shutdownNow()
        freqExec?.shutdownNow()
        actionExec.shutdownNow()
        val s = session
        val rec = recording
        val dir = recDir()
        Thread {
            // beri tanda berhenti ke loop perekam; loop-nya sendiri yang menghentikan screenrecord dengan benar
            if (rec && dir != null) s?.run("touch \"$dir/rec.stop\"")
            s?.close()
        }.start()
        hideRecPill()
        runCatching { removeShot() }
        runCatching { if (panelOpen) wm.removeView(panel) }
        runCatching { wm.removeView(fab) }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CH, "Game Space", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val b = Notification.Builder(this, CH).setOngoing(true)
        if (recording && uiMode == UiMode.NORMAL) {
            // Mode biasa: tombol mengambang tetap normal, waktu rekaman berjalan tampil di notifikasi
            val stopRec = PendingIntent.getService(
                this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP_REC), PendingIntent.FLAG_IMMUTABLE
            )
            b.setSmallIcon(android.R.drawable.presence_video_busy)
                .setContentTitle("Merekam layar")
                .setContentText("Tekan lama tombol mengambang untuk berhenti")
                .setColor(Color.parseColor("#D93025"))
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setWhen(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - recStart))
                .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_pause), "Stop record", stopRec).build())
        } else {
            b.setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Game Space aktif")
        }
        return b
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_delete), "Stop", stop).build())
            .build()
    }

    private fun refreshNotification() {
        runCatching { getSystemService(NotificationManager::class.java).notify(1, buildNotification()) }
    }

    // ---------- data ----------
    private fun openSession(tryRoot: Boolean = true) {
        session?.close()
        session = null
        val root = if (tryRoot) ShellProvider.openRoot() else null
        if (root != null) { session = root; mode = Mode.ROOT }
        else if (ShellProvider.shizukuReady()) {
            val s = ShellProvider.openShizuku()
            session = s
            mode = if (s != null) Mode.SHIZUKU else Mode.NONE
        } else mode = Mode.NONE
        main.post { if (uiMode == UiMode.GAME && ::modeText.isInitialized) modeText.text = modeLabel() }
        if (uiMode == UiMode.GAME) session?.let { s -> readGpuName(s) }
    }

    // Nama GPU dari SurfaceFlinger, mis. "GLES: Qualcomm, Adreno (TM) 618, ..." -> "Adreno 618"
    private fun readGpuName(s: ShellSession) {
        val line = s.run("dumpsys SurfaceFlinger | grep -m1 '^GLES'").trim()
        val parts = line.substringAfter("GLES:", "").split(",")
        if (parts.size < 2) return
        val name = parts[1].replace("(TM)", "").replace(Regex("\\s+"), " ").trim()
        if (name.isNotEmpty()) main.post { if (::dash.isInitialized) dash.gpuName = name }
    }

    private fun modeLabel() = when (mode) {
        Mode.ROOT -> "Mode: Root"
        Mode.SHIZUKU -> "Mode: Shizuku"
        Mode.NONE -> "Mode: Terbatas (tanpa root/Shizuku)"
    }

    private fun tick() {
        try {
            val cur = session
            if (cur == null || cur.dead) {
                if (mode != Mode.NONE) openSession()
                // Shizuku baru diberi izin setelah panel jalan: coba lagi tanpa memicu prompt su
                else if (ShellProvider.shizukuReady()) openSession(tryRoot = false)
            }
            // Mode biasa tidak menampilkan monitor, jadi pembacaan CPU/GPU dilewati (hemat baterai)
            if (uiMode == UiMode.GAME) {
                val m = monitor.read(session)
                main.post { updateUi(m) }
            }
        } catch (e: Exception) { }
    }

    private var resizableForced = false

    private fun openApp(launch: Intent, floating: Boolean) {
        closePanel()
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        fun normal() = runCatching { startActivity(launch) }.onFailure { toast("Tidak bisa membuka aplikasi") }
        val comp = launch.component?.flattenToShortString()
        val pkg = launch.component?.packageName
        val sh = session
        if (!floating || comp == null || pkg == null || sh == null || sh.dead) { normal(); return }
        val bounds = floatingBounds()
        // windowingMode 5 = freeform. Kalau perintah gagal, jatuh ke cara biasa.
        actionExec.execute {
            if (!resizableForced) {
                // Opsi pengembang "paksa aktivitas bisa diubah ukuran": supaya semua aplikasi ikut ukuran yang sama
                sh.run("settings put global force_resizable_activities 1; settings put global enable_non_resizable_multi_window 1")
                resizableForced = true
            }
            val out = try { sh.run("am start --user 0 --windowingMode 5 -n $comp 2>&1") } catch (e: Exception) { "Error" }
            if (out.contains("Error", ignoreCase = true) || out.contains("Exception")) {
                main.post { normal() }
                return@execute
            }
            resizeFloating(sh, pkg, bounds)
        }
    }

    // Jendela mengambang selalu muncul di sisi kiri dengan ukuran yang sama untuk semua aplikasi:
    // lebar 324dp, tinggi sampai 341dp (di landscape = dari bawah status bar sampai atas area gestur).
    @Suppress("DEPRECATION")
    private fun floatingBounds(): android.graphics.Rect {
        val dm = android.util.DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(dm)
        val sbId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val top = if (sbId > 0) resources.getDimensionPixelSize(sbId) else dp(28)
        val usable = (dm.heightPixels - top - dp(24)).coerceAtLeast(dp(200))
        val bw = minOf(dp(324), dm.widthPixels)
        val bh = minOf(dp(341), usable)
        return android.graphics.Rect(0, top, bw, top + bh)
    }

    // Id task dicari dari ActivityRecord milik paket (tidak bergantung affinity), cadangan lewat recents.
    private fun findTaskId(sh: ShellSession, pkg: String): String {
        val digits = Regex("\\d+")
        val a = sh.run(
            "dumpsys activity activities | grep -m1 \"ActivityRecord{[^ ]* u0 $pkg/\" | " +
                "sed 's/.* t\\([0-9][0-9]*\\)[ }].*/\\1/'"
        ).trim()
        if (a.matches(digits)) return a
        val b = sh.run(
            "dumpsys activity recents | grep -m1 \"Recent #.*:$pkg \" | " +
                "sed 's/.*Task{[^ ]* #\\([0-9]*\\) .*/\\1/'"
        ).trim()
        return if (b.matches(digits)) b else ""
    }

    // Cari id task aplikasi yang baru dibuka lalu atur ukurannya.
    private fun resizeFloating(sh: ShellSession, pkg: String, r: android.graphics.Rect) {
        var id = ""
        for (i in 0 until 14) {
            Thread.sleep(150)
            id = findTaskId(sh, pkg)
            if (id.isNotEmpty()) break
        }
        if (id.isEmpty()) { toast("Jendela $pkg tidak ditemukan, ukuran tidak diatur"); return }
        // aplikasi yang menandai dirinya tidak bisa diubah ukurannya dipaksa bisa
        sh.run("am task resizeable $id 3 2>&1")
        // ulangi beberapa kali: sebagian aplikasi baru benar-benar masuk mode mengambang setelah jendelanya siap
        var last = ""
        for (i in 0 until 3) {
            last = sh.run("am task resize $id ${r.left},${r.top},${r.right},${r.bottom} 2>&1")
            if (last.contains("rror") || last.contains("xception") || last.contains("sage")) {
                last = sh.run("am task resize $id ${r.left} ${r.top} ${r.right} ${r.bottom} 2>&1")
            }
            if (i < 2) Thread.sleep(900)
        }
        if (last.contains("rror") || last.contains("xception") || last.contains("sage")) {
            toast("Resize gagal: " + last.trim().take(80))
        }
    }

    private fun freqTick() {
        try {
            val s = session
            if (uiMode != UiMode.GAME || !panelOpen || s == null || s.dead) return
            val f = monitor.readFreqs(s)
            main.post { dash.updateFreqs(f) }
        } catch (e: Exception) { }
    }

    private fun updateUi(m: Metrics) {
        if (uiMode != UiMode.GAME || !::dash.isInitialized) return
        if (panelOpen) { syncBrightness(); syncVolume() }
        dash.update(m)
    }

    // ---------- UI ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun bg(fill: Int, r: Int, stroke: Int, sw: Int) = GradientDrawable().apply {
        setColor(fill); cornerRadius = r.toFloat(); if (sw > 0) setStroke(sw, stroke)
    }

    private fun gradient(top: Int, bottom: Int, r: Int, stroke: Int = Color.TRANSPARENT) =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom)).apply {
            cornerRadius = r.toFloat()
            if (stroke != Color.TRANSPARENT) setStroke(dp(1), stroke)
        }

    private fun tileBackground(): Drawable = RippleDrawable(
        ColorStateList.valueOf(Color.parseColor("#553B91E8")),
        gradient(Color.WHITE, Color.parseColor("#DCEEFF"), dp(12), STROKE),
        bg(Color.WHITE, dp(12), Color.TRANSPARENT, 0)
    )

    private fun overlayParams(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or flags, PixelFormat.TRANSLUCENT
    )

    // ---------- tombol mengambang ----------
    @Suppress("DEPRECATION")
    private fun screenSize(): android.graphics.Point =
        android.graphics.Point().also { wm.defaultDisplay.getRealSize(it) }

    private fun fabPx() = dp(if (uiMode == UiMode.NORMAL) FAB_DP_NORMAL else FAB_DP)
    private fun fabMaxY(sz: android.graphics.Point) = (sz.y - fabPx() - dp(8)).coerceAtLeast(dp(8))
    private fun fabSavedY(sz: android.graphics.Point) =
        (prefs.getFloat("fab_y", 0.35f) * sz.y).toInt().coerceIn(dp(8), fabMaxY(sz))
    private fun fabDockX(sz: android.graphics.Point, side: Int) = if (side == 0) 0 else (sz.x - fabPx()).coerceAtLeast(0)

    private fun scheduleFabFade() {
        main.removeCallbacks(fabFade)
        main.postDelayed(fabFade, FAB_FADE_DELAY)
    }

    private fun repositionFab() {
        val sz = screenSize()
        fabParams.x = fabDockX(sz, prefs.getInt("fab_side", 1))
        fabParams.y = fabSavedY(sz)
        runCatching { wm.updateViewLayout(fab, fabParams) }
    }

    // Lepas jari: tombol meluncur menempel ke sisi kiri atau kanan layar yang terdekat
    private fun dockFab() {
        val sz = screenSize()
        val side = if (fabParams.x + fabPx() / 2 < sz.x / 2) 0 else 1
        prefs.edit().putInt("fab_side", side).putFloat("fab_y", fabParams.y / sz.y.toFloat()).apply()
        fabAnim?.cancel()
        fabAnim = ValueAnimator.ofInt(fabParams.x, fabDockX(sz, side)).apply {
            duration = 200
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                fabParams.x = it.animatedValue as Int
                runCatching { wm.updateViewLayout(fab, fabParams) }
            }
            start()
        }
        scheduleFabFade()
    }

    private fun buildFab() {
        fab = FloatButton(this).apply { look = if (uiMode == UiMode.NORMAL) FloatButton.Look.NORMAL else FloatButton.Look.GAME }
        val size = fabPx()
        val sz = screenSize()
        fabParams = overlayParams(size, size, WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS).apply {
            gravity = Gravity.TOP or Gravity.START
            x = fabDockX(sz, prefs.getInt("fab_side", 1))
            y = fabSavedY(sz)
        }

        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f; var moved = false
        var longFired = false
        // Mode biasa: tekan lama tombol saat merekam = stop record
        val longPress = Runnable {
            if (!moved && recording && uiMode == UiMode.NORMAL) {
                longFired = true
                fab.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                stopRecord()
            }
        }
        fab.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    longFired = false
                    main.removeCallbacks(longPress)
                    if (recording && uiMode == UiMode.NORMAL) main.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    fabAnim?.cancel()
                    main.removeCallbacks(fabFade)
                    fab.animate().cancel()
                    fab.alpha = 1f
                    sx = fabParams.x; sy = fabParams.y; tx = e.rawX; ty = e.rawY; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - tx
                    val dy = e.rawY - ty
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) { moved = true; main.removeCallbacks(longPress) }
                    if (moved) {
                        val s2 = screenSize()
                        fabParams.x = (sx + dx.toInt()).coerceIn(0, (s2.x - size).coerceAtLeast(0))
                        fabParams.y = (sy + dy.toInt()).coerceIn(dp(8), fabMaxY(s2))
                        wm.updateViewLayout(fab, fabParams)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longPress)
                    if (moved) dockFab() else { scheduleFabFade(); if (!longFired) onFabTap() }
                }
                MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPress)
                    if (moved) dockFab() else scheduleFabFade()
                }
            }
            true
        }
    }

    // Lebar panel = persen (pengaturan) dari sisi pendek layar, dibatasi 420dp untuk tablet
    private fun panelWidthPct() = prefs.getInt(PREF_PANEL_W, DEFAULT_PANEL_W).coerceIn(MIN_PANEL_W, 100)

    private fun panelWidthPx(): Int {
        val dm = resources.displayMetrics
        val shortSide = minOf(dm.widthPixels, dm.heightPixels)
        return minOf((shortSide * panelWidthPct() / 100f).toInt(), dp(420))
    }

    private fun buildPanel() { if (uiMode == UiMode.NORMAL) buildNormalPanel() else buildGamePanel() }

    private fun buildGamePanel() {
        val panelW = panelWidthPx()
        builtWidthPct = panelWidthPct()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(14))
        }
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val match = ViewGroup.LayoutParams.MATCH_PARENT

        fun label(t: String, c: Int, sp: Float) = TextView(this).apply { text = t; setTextColor(c); textSize = sp }
        fun tile(t: String, compact: Boolean = true, onClick: () -> Unit) = TextView(this).apply {
            text = t; setTextColor(Color.parseColor("#173B61")); textSize = if (compact) 11f else 12f
            gravity = Gravity.CENTER; minLines = 2; minHeight = dp(if (compact) 46 else 58)
            if (compact) setPadding(dp(4), dp(6), dp(4), dp(6)) else setPadding(dp(6), dp(10), dp(6), dp(10))
            isClickable = true; isFocusable = true
            background = tileBackground()
            setOnClickListener { onClick() }
        }

        // header
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; isBaselineAligned = false }
        header.addView(label("GAME SPACE", ACCENT, 17f).apply { typeface = Typeface.DEFAULT_BOLD }, LinearLayout.LayoutParams(0, wrap, 1f))
        header.addView(tile("✕", compact = false) { closePanel() }.apply { minWidth = dp(44); minHeight = dp(42) })
        col.addView(header)
        modeText = label(modeLabel(), GRAY, 11f)
        col.addView(modeText)

        // kartu monitor: Beban CPU, Baterai, Jaringan, Termal, Tampilan, RAM, Penyimpanan
        val prevGpu = if (::dash.isInitialized) dash.gpuName else null
        val panelDp = panelW / resources.displayMetrics.density
        dash = Dashboard(this, Dashboard.scaleFor(panelDp), Dashboard.cardScaleFor(panelDp))
        prevGpu?.let { dash.gpuName = it }
        col.addView(dash.root, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(10) })

        // brightness: slider pil di samping kartu Jaringan/Tampilan/Penyimpanan
        dash.brightness.onChange = { p, final ->
            setBrightness(pctToBr(p), final)
            // tahan sync sebentar supaya slider tidak loncat balik sebelum sistem selesai menerapkan nilai
            if (final) brightnessHoldUntil = SystemClock.elapsedRealtime() + 2000
        }
        syncBrightness()

        // volume media: slider pil persis di sebelah kanan brightness, bentuk sama
        dash.volume.onChange = { p, _ ->
            val v = pctToVol(p)
            if (v != lastVol) {
                lastVol = v
                try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) } catch (e: Exception) {}
            }
        }
        syncVolume()

        // tombol cepat: 2 baris x 3 kolom, tinggi dan lebar sama rata
        dataTile = tile("Data seluler") { toggleData() }
        wifiTile = tile("Wi-Fi") { toggleWifi() }
        recTile = tile("Record") { toggleRecord() }
        fun tileRow(vararg items: TextView) = LinearLayout(this).apply {
            isBaselineAligned = false
            items.forEachIndexed { i, t ->
                addView(t, LinearLayout.LayoutParams(0, match, 1f).apply { if (i > 0) leftMargin = dp(6) })
            }
        }
        col.addView(
            tileRow(dataTile, wifiTile, tile("Screenshot") { takeScreenshot() }),
            LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(10) }
        )
        col.addView(
            tileRow(recTile, tile("RAM\nCleaner") { clearMemory() }, tile("Layar\nkunci") { screenOff() }),
            LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(6) }
        )
        refreshDataTile()
        refreshRecTile()

        // Lemari aplikasi: 4x3 per halaman, geser ke samping, bisa menyematkan aplikasi
        val drawer = AppDrawer(this, panelW - dp(28)) { launch, floating -> openApp(launch, floating) }
        col.addView(drawer.root, LinearLayout.LayoutParams(match, wrap))

        panel = ScrollView(this).apply {
            addView(col)
            isFillViewport = true
            background = gradient(Color.parseColor("#F8FCFF"), Color.parseColor("#D9ECFF"), dp(18), STROKE)
            setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_OUTSIDE) closePanel(); false }
        }
    }

    // Kurva brightness bawaan Android (HLG): nilai setting <-> persen slider 0..100
    private fun brToPct(v: Int): Int {
        val lin = ((v - brMin).toFloat() / (brMax - brMin)).coerceIn(0f, 1f) * 12f
        val g = if (lin <= 1f) sqrt(lin) * 0.5f else 0.17883277f * ln(lin - 0.28466892f) + 0.55991073f
        return (g * 100f).roundToInt().coerceIn(0, 100)
    }

    private fun pctToBr(pct: Int): Int {
        val x = pct / 100f
        val lin = if (x <= 0.5f) (x / 0.5f) * (x / 0.5f) else exp((x - 0.55991073f) / 0.17883277f) + 0.28466892f
        val n = lin.coerceIn(0f, 12f) / 12f
        return (brMin + n * (brMax - brMin)).roundToInt().coerceIn(brMin, brMax)
    }

    private var lastBrShell = 0L

    // Brightness butuh izin "Ubah setelan sistem" ATAU Root/Shizuku (beda dengan volume yang tanpa izin)
    private fun setBrightness(v: Int, final: Boolean) {
        val value = v.coerceIn(brMin, brMax)
        lastBrInt = value
        if (Settings.System.canWrite(this)) { applyBrightness(value); return }
        val s = session
        if (s != null) {
            val now = SystemClock.elapsedRealtime()
            if (final || now - lastBrShell > 120) {
                lastBrShell = now
                actionExec.execute {
                    s.run("settings put system screen_brightness_mode 0; settings put system screen_brightness $value")
                }
            }
            return
        }
        if (final) askWriteSettings()
    }

    private fun askWriteSettings() {
        toast("Izinkan \"Ubah setelan sistem\" untuk Game Space")
        closePanel()
        runCatching {
            startActivity(
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private fun applyBrightness(v: Int) {
        try {
            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, v.coerceIn(brMin, brMax))
        } catch (e: Exception) { toast("Gagal mengubah brightness") }
    }

    // Samakan slider dengan brightness sistem (bisa berubah dari quick settings / mode otomatis)
    private fun syncBrightness() {
        val pill = dash.brightness
        if (pill.dragging || SystemClock.elapsedRealtime() < brightnessHoldUntil) return
        val raw = try { Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) } catch (e: Exception) { return }
        val v = raw.coerceIn(brMin, brMax)
        val auto = try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE) ==
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        } catch (e: Exception) { false }
        if (v == lastBrInt && !auto) return
        pill.progress = brToPct(v)
    }

    private fun pctToVol(p: Int) = (p * volMax / 100f).roundToInt().coerceIn(0, volMax)
    private fun volToPct(v: Int) = (v * 100f / volMax).roundToInt().coerceIn(0, 100)

    // Samakan slider dengan volume media (bisa berubah lewat tombol fisik)
    private fun syncVolume() {
        val pill = dash.volume
        if (pill.dragging) return
        val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        lastVol = cur
        // kalau posisi slider sudah setara dengan volume sistem, biarkan supaya tidak loncat
        if (pctToVol(pill.progress) != cur) pill.progress = volToPct(cur)
    }

    private fun openPanel() {
        if (panelOpen) return
        val w: Int
        val h: Int
        if (uiMode == UiMode.NORMAL) {
            normal.onOpen()
            val sz = normal.sizeNow()
            w = sz.first; h = sz.second
        } else {
            // Lebar diubah dari pengaturan: bangun ulang panel agar kartu & lemari aplikasi mengikuti
            if (panelWidthPct() != builtWidthPct) buildPanel()
            val dm = resources.displayMetrics
            w = panelWidthPx()
            // Panel dibatasi tinggi layar agar daftar semua aplikasi tetap bisa di-scroll.
            h = (dm.heightPixels * 0.86).toInt()
        }
        fab.visibility = View.GONE
        wm.addView(panel, overlayParams(w, h, WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH).apply { gravity = Gravity.CENTER })
        panelOpen = true
        if (uiMode == UiMode.GAME) {
            syncBrightness()
            syncVolume()
            refreshWifiTile()
            refreshDataTile()
            refreshRecTile()
        }
    }

    private fun closePanel() {
        if (!panelOpen) return
        wm.removeView(panel)
        panelOpen = false
        fab.visibility = View.VISIBLE
        fab.alpha = 1f
        scheduleFabFade()
    }

    // ---------- actions ----------
    // Selama merekam, toast ditahan supaya tidak ikut terekam di video.
    private fun toast(t: String) {
        if (recording) return
        main.post { if (!recording) Toast.makeText(this, t, Toast.LENGTH_SHORT).show() }
    }

    private fun runShell(cmd: String) {
        val s = session
        if (s == null) { toast("Butuh akses Root atau Shizuku"); return }
        actionExec.execute { s.run(cmd) }
    }

    private fun stamp(): String =
        java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())

    // Simpan ke galeri lewat MediaStore (album Pictures/GameSpace), dibuat oleh aplikasi sendiri
    private fun saveToGallery(png: ByteArray, name: String): Uri? = try {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/GameSpace")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri == null) null
        else {
            contentResolver.openOutputStream(uri)?.use { it.write(png) }
            if (Build.VERSION.SDK_INT >= 29) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
            }
            uri
        }
    } catch (e: Exception) { null }

    private fun saveVideoToGallery(file: File, name: String): Boolean = try {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/GameSpace")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        if (uri == null) false
        else {
            contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            if (Build.VERSION.SDK_INT >= 29) {
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
            }
            file.delete()
            true
        }
    } catch (e: Exception) { false }

    // Gabungkan potongan rekaman langsung ke galeri (tanpa file sementara 1 jam penuh)
    private fun saveJoinedToGallery(files: List<File>, name: String): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/GameSpace")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = try { contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) } catch (e: Exception) { null }
        if (uri == null) return false
        return try {
            val ok = contentResolver.openFileDescriptor(uri, "rw")?.use { VideoJoin.join(files, it.fileDescriptor) } ?: false
            if (ok) {
                if (Build.VERSION.SDK_INT >= 29) {
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    contentResolver.update(uri, values, null, null)
                }
            } else runCatching { contentResolver.delete(uri, null, null) }
            ok
        } catch (e: Exception) {
            runCatching { contentResolver.delete(uri, null, null) }
            false
        }
    }

    private fun takeScreenshot() {
        val s = session
        if (s == null || s.dead) {
            toast("Screenshot membutuhkan akses Root atau Shizuku")
            return
        }
        val name = "Screenshot_${stamp()}.png"
        // Tutup panel dan sembunyikan tombol supaya hasil tangkapan hanya berisi layar game.
        closePanel()
        removeShot() // thumbnail screenshot sebelumnya jangan ikut tertangkap
        fab.visibility = View.GONE
        recPill?.visibility = View.GONE
        main.postDelayed({
            actionExec.execute {
                // PNG dikirim lewat stdout (base64), lalu disimpan ke galeri oleh aplikasi sendiri
                val out = s.run("screencap -p | base64")
                val bytes = try { Base64.decode(out, Base64.DEFAULT) } catch (e: Exception) { ByteArray(0) }
                val uri = if (bytes.size > 1000) saveToGallery(bytes, name) else null
                val bmp = if (uri != null) {
                    runCatching {
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 2 })
                    }.getOrNull()
                } else null
                main.post {
                    fab.visibility = View.VISIBLE
                    recPill?.visibility = View.VISIBLE
                    when {
                        uri == null -> toast("Screenshot gagal. Periksa izin Root/Shizuku")
                        bmp == null -> toast("Screenshot masuk galeri (album GameSpace)")
                        else -> showShotPreview(bmp, uri)
                    }
                }
            }
        }, 300)
    }

    // ---------- pratinjau screenshot ala iPhone ----------
    // Layar berkedip putih, hasil screenshot menyusut ke pojok kiri bawah menjadi thumbnail.
    // Ketuk thumbnail = buka editor di galeri. Hilang sendiri setelah beberapa detik.
    private var shotWin: View? = null
    private var shotParams: WindowManager.LayoutParams? = null
    private var shotAnim: ValueAnimator? = null
    private val shotDismiss = Runnable { dismissShot() }

    private fun removeShot() {
        val a = shotAnim
        shotAnim = null
        main.removeCallbacks(shotDismiss)
        val w = shotWin
        shotWin = null
        shotParams = null
        a?.cancel() // pendengar animasi melihat shotWin == null, jadi tidak melanjutkan apa pun
        if (w != null) runCatching { wm.removeView(w) }
    }

    private fun roundOutline(radius: () -> Float) = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radius())
        }
    }

    private fun shotWindowParams(w: Int, h: Int, x: Int, y: Int, touchable: Boolean): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        return overlayParams(w, h, flags).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun showShotPreview(bmp: Bitmap, uri: Uri) {
        removeShot()
        val sz = screenSize()
        val sw = sz.x
        val sh = sz.y
        val k = dp(SHOT_THUMB_DP).toFloat() / maxOf(sw, sh)
        val tw = (sw * k).roundToInt()
        val th = (sh * k).roundToInt()
        val marginX = dp(14)
        val marginB = dp(48)
        val cornerPx = dp(12).toFloat()

        // Fase 1: jendela layar penuh berisi hasil screenshot + lapisan putih untuk efek kilat
        var radius = 0f
        val big = FrameLayout(this)
        val img = ImageView(this).apply {
            setImageBitmap(bmp)
            scaleType = ImageView.ScaleType.FIT_XY
            pivotX = 0f
            pivotY = sh.toFloat()
            alpha = 0f
            clipToOutline = true
            outlineProvider = roundOutline { radius }
        }
        val flash = View(this).apply { setBackgroundColor(Color.WHITE); alpha = 0f }
        big.addView(img, FrameLayout.LayoutParams(sw, sh))
        big.addView(flash, FrameLayout.LayoutParams(sw, sh))
        wm.addView(big, shotWindowParams(sw, sh, 0, 0, touchable = false))
        shotWin = big

        // Fase 2: jendela kecil (thumbnail) yang bisa diketuk, menggantikan jendela layar penuh
        fun settle() {
            if (shotWin !== big) return
            val thumb = FrameLayout(this).apply {
                clipToOutline = true
                outlineProvider = roundOutline { cornerPx }
                foreground = GradientDrawable().apply {
                    setColor(Color.TRANSPARENT); setStroke(dp(3), Color.WHITE); cornerRadius = cornerPx
                }
                isClickable = true
                setOnClickListener { removeShot(); openEditor(uri) }
                addView(ImageView(this@OverlayService).apply {
                    setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_XY
                }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            val tp = shotWindowParams(tw, th, marginX, sh - th - marginB, touchable = true)
            wm.addView(thumb, tp)
            shotWin = thumb
            shotParams = tp
            shotAnim = null
            main.postDelayed({ runCatching { wm.removeView(big) } }, 40)
            main.postDelayed(shotDismiss, SHOT_SHOW_MS)
        }

        fun shrink() {
            if (shotWin !== big) return
            val a = ValueAnimator.ofFloat(0f, 1f)
            a.duration = 380
            a.interpolator = DecelerateInterpolator(1.6f)
            a.addUpdateListener {
                val t = it.animatedValue as Float
                val sc = 1f + (k - 1f) * t
                img.scaleX = sc
                img.scaleY = sc
                img.translationX = marginX * t
                img.translationY = -marginB * t
                radius = cornerPx * t / sc
                img.invalidateOutline()
            }
            a.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { settle() }
            })
            shotAnim = a
            a.start()
        }

        flash.animate().alpha(0.9f).setDuration(70).withEndAction {
            img.alpha = 1f
            flash.animate().alpha(0f).setDuration(220).withEndAction {
                main.postDelayed({ shrink() }, 120)
            }.start()
        }.start()
    }

    private fun dismissShot() {
        val v = shotWin ?: return
        val p = shotParams ?: return
        main.removeCallbacks(shotDismiss)
        val a = ValueAnimator.ofInt(p.x, -p.width - dp(8))
        a.duration = 240
        a.interpolator = AccelerateInterpolator()
        a.addUpdateListener {
            p.x = it.animatedValue as Int
            runCatching { wm.updateViewLayout(v, p) }
        }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { if (shotWin === v) removeShot() }
        })
        shotAnim = a
        a.start()
    }

    // Buka hasil screenshot di editor galeri (ACTION_EDIT); kalau tidak ada aplikasi editor, tampilkan biasa.
    private fun openEditor(uri: Uri) {
        fun intentFor(action: String) = Intent(action)
            .setDataAndType(uri, "image/png")
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        runCatching { startActivity(intentFor(Intent.ACTION_EDIT)) }
            .recoverCatching { startActivity(intentFor(Intent.ACTION_VIEW)) }
            .onFailure { toast("Tidak ada aplikasi galeri untuk membuka screenshot") }
    }

    // ---------- record layar ----------
    // screenrecord membatasi satu file maksimal 180 detik. Untuk rekaman sampai 1 jam, sebuah loop shell
    // merekam potongan 180 detik berurutan (rec_0.mp4, rec_1.mp4, ...). Saat berhenti, potongan digabung jadi satu video.
    private fun recDir(): String? = getExternalFilesDir(null)?.absolutePath

    private fun recLoopScript(dir: String): String =
        "i=0; bad=0; while [ \$i -lt $REC_MAX_SEG ] && [ ! -e \"$dir/rec.stop\" ]; do " +
            "f=\"$dir/rec_\$i.mp4\"; t0=\$(date +%s); " +
            "screenrecord --time-limit 180 --bit-rate 8000000 \"\$f\" >/dev/null 2>&1 & p=\$!; " +
            "while kill -0 \$p 2>/dev/null; do " +
            "if [ -e \"$dir/rec.stop\" ]; then kill -2 \$p; break; fi; sleep 1; done; " +
            "wait \$p; chmod 666 \"\$f\"; " +
            // dua potongan berturut-turut yang berakhir < 3 dtk tanpa diminta berhenti = screenrecord gagal jalan
            "if [ \$((\$(date +%s) - t0)) -lt 3 ]; then bad=\$((bad+1)); else bad=0; fi; " +
            "[ \$bad -ge 2 ] && break; " +
            "i=\$((i+1)); done; touch \"$dir/rec.done\""

    private fun toggleRecord() { if (recording) stopRecord() else startRecord() }

    private fun startRecord() {
        val s = session
        if (s == null || s.dead) { toast("Record membutuhkan akses Root atau Shizuku"); return }
        if (saving) { toast("Rekaman sebelumnya masih disimpan, tunggu sebentar"); return }
        val dir = recDir()
        if (dir == null) { toast("Penyimpanan tidak tersedia"); return }
        recStart = SystemClock.elapsedRealtime()
        recording = true // mulai dari sini toast ditahan
        refreshNotification()
        refreshRecTile()
        closePanel()
        // Mode biasa: tombol tetap normal (tidak merah) supaya hasil video bersih; waktu ada di notifikasi
        if (uiMode == UiMode.GAME) showRecPill()
        actionExec.execute {
            s.run(
                "rm -f \"$dir\"/rec_*.mp4 \"$dir/rec.stop\" \"$dir/rec.done\"; " +
                    "(sh -c '${recLoopScript(dir)}' >/dev/null 2>&1 &)"
            )
        }
        main.postDelayed(recTick, 1000)
    }

    private fun stopRecord(auto: Boolean = false) {
        if (!recording) return
        main.removeCallbacks(recTick)
        recording = false
        refreshNotification()
        hideRecPill()
        refreshRecTile()
        val s = session
        val dir = recDir()
        if (s == null || s.dead || dir == null) { toast("Gagal menghentikan record"); return }
        saving = true
        actionExec.execute {
            try {
                // Loop perekam menghentikan screenrecord dengan SIGINT (supaya mp4 ditutup benar) lalu menulis rec.done
                s.run(
                    "touch \"$dir/rec.stop\"; n=0; " +
                        "while [ ! -e \"$dir/rec.done\" ] && [ \$n -lt 30 ]; do sleep 1; n=\$((n+1)); done; " +
                        "chmod 666 \"$dir\"/rec_*.mp4 2>/dev/null"
                )
                toast("Menyimpan rekaman…")
                val saved = saveRecording(dir)
                s.run("rm -f \"$dir\"/rec_*.mp4 \"$dir/rec.stop\" \"$dir/rec.done\"")
                val msg = if (saved > 0) "Rekaman masuk galeri (album GameSpace)" else "Rekaman gagal disimpan"
                toast(if (auto && saved > 0) "Batas 1 jam tercapai. $msg" else msg)
            } finally {
                saving = false
            }
        }
    }

    // Urutkan potongan, kelompokkan menurut ukuran video (ukuran berubah kalau layar diputar), lalu simpan tiap kelompok.
    // Mengembalikan jumlah video yang masuk galeri.
    private fun saveRecording(dir: String): Int {
        val pattern = Regex("rec_(\\d+)\\.mp4")
        val segs = (File(dir).listFiles() ?: emptyArray<File>())
            .filter { pattern.matches(it.name) && it.length() > 0 }
            .sortedBy { pattern.matchEntire(it.name)!!.groupValues[1].toInt() }
        val groups = ArrayList<MutableList<File>>()
        var lastSize: Pair<Int, Int>? = null
        for (f in segs) {
            val size = VideoJoin.size(f) ?: continue
            if (size != lastSize) { groups.add(ArrayList()); lastSize = size }
            groups.last().add(f)
        }
        val base = "Record_${stamp()}"
        var saved = 0
        groups.forEachIndexed { i, g ->
            val name = if (groups.size > 1) "${base}_${i + 1}.mp4" else "$base.mp4"
            val ok = if (g.size == 1) saveVideoToGallery(g[0], name) else saveJoinedToGallery(g, name)
            if (ok) saved++
        }
        return saved
    }

    // ---------- tombol stop record (pil merah + waktu) ----------
    private fun pillW() = dp(RecordPill.W_DP)
    private fun pillH() = dp(RecordPill.H_DP)
    private fun pillDockX(sz: android.graphics.Point, side: Int) = if (side == 0) 0 else (sz.x - pillW()).coerceAtLeast(0)
    private fun pillMaxY(sz: android.graphics.Point) = (sz.y - pillH() - dp(8)).coerceAtLeast(dp(8))

    private fun showRecPill() {
        hideRecPill()
        val pill = RecordPill(this)
        val sz = screenSize()
        recSide = prefs.getInt("fab_side", 1)
        // Awal: tepat di bawah tombol putih, di sisi yang sama (di atasnya kalau tidak muat)
        val below = fabParams.y + fabPx() + dp(8)
        val startY = if (below <= pillMaxY(sz)) below else fabParams.y - pillH() - dp(8)
        val params = overlayParams(pillW(), pillH(), WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS).apply {
            gravity = Gravity.TOP or Gravity.START
            x = pillDockX(sz, recSide)
            y = startY.coerceIn(dp(8), pillMaxY(sz))
        }

        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f; var moved = false
        pill.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    recPillAnim?.cancel()
                    sx = params.x; sy = params.y; tx = e.rawX; ty = e.rawY; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - tx
                    val dy = e.rawY - ty
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        val s2 = screenSize()
                        params.x = (sx + dx.toInt()).coerceIn(0, (s2.x - pillW()).coerceAtLeast(0))
                        params.y = (sy + dy.toInt()).coerceIn(dp(8), pillMaxY(s2))
                        runCatching { wm.updateViewLayout(pill, params) }
                    }
                }
                // ketuk = stop; geser = pindah lalu menempel ke pinggir. Stop ditunda satu putaran agar view tidak dilepas di tengah event sentuh.
                MotionEvent.ACTION_UP -> if (moved) dockRecPill() else main.post { stopRecord() }
                MotionEvent.ACTION_CANCEL -> if (moved) dockRecPill()
            }
            true
        }
        recPill = pill
        recPillParams = params
        pill.seconds = 0
        wm.addView(pill, params)
    }

    private fun hideRecPill() {
        recPillAnim?.cancel()
        recPillAnim = null
        val pill = recPill ?: return
        recPill = null
        recPillParams = null
        runCatching { wm.removeView(pill) }
    }

    private fun dockRecPill() {
        val pill = recPill ?: return
        val p = recPillParams ?: return
        val sz = screenSize()
        recSide = if (p.x + pillW() / 2 < sz.x / 2) 0 else 1
        recPillAnim?.cancel()
        recPillAnim = ValueAnimator.ofInt(p.x, pillDockX(sz, recSide)).apply {
            duration = 200
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                p.x = it.animatedValue as Int
                runCatching { wm.updateViewLayout(pill, p) }
            }
            start()
        }
    }

    private fun repositionRecPill() {
        val pill = recPill ?: return
        val p = recPillParams ?: return
        val sz = screenSize()
        p.x = pillDockX(sz, recSide)
        p.y = p.y.coerceIn(dp(8), pillMaxY(sz))
        runCatching { wm.updateViewLayout(pill, p) }
    }

    private fun refreshRecTile() {
        if (::fab.isInitialized) fab.recording = recording && uiMode == UiMode.GAME
        if (uiMode != UiMode.GAME || !::recTile.isInitialized) return
        recTile.text = if (recording) "Stop\nrecord" else "Record"
        recTile.setTextColor(if (recording) Color.parseColor("#D93025") else Color.parseColor("#173B61"))
        recTile.background = tileBackground()
    }

    private fun memInfo() = ActivityManager.MemoryInfo().also {
        (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it)
    }
    private fun availMb(): Long = memInfo().availMem / 1048576
    private fun totalMb(): Long = memInfo().totalMem / 1048576

    private fun clearMemory() {
        val s = session
        if (s == null) { toast("Butuh root atau Shizuku"); return }
        toast("Membersihkan…")
        actionExec.execute {
            val before = availMb()
            s.run("am kill-all")
            main.postDelayed({ toast("RAM bebas: $before → ${availMb()} MB") }, 1200)
        }
    }

    // Status data seluler yang sebenarnya. Di HP dual SIM, Android menyimpan statusnya di
    // "mobile_data<subId>", sedangkan "mobile_data" bisa tetap 1 walau data sudah dimatikan.
    private fun dataActual(): Boolean {
        val keys = ArrayList<String>()
        try {
            val sub = SubscriptionManager.getDefaultDataSubscriptionId()
            if (SubscriptionManager.isValidSubscriptionId(sub)) keys.add("mobile_data$sub")
        } catch (e: Exception) { }
        keys.add("mobile_data")
        for (k in keys) {
            try { return Settings.Global.getInt(contentResolver, k) == 1 } catch (e: Exception) { }
        }
        return false
    }

    // Setelah ditekan, tampilan langsung mengikuti pilihan (perubahan sistem butuh beberapa detik)
    private var dataOverride: Boolean? = null
    private var dataOverrideAt = 0L

    private fun dataOn(): Boolean {
        val o = dataOverride
        if (o != null && SystemClock.elapsedRealtime() - dataOverrideAt < 6000) return o
        return dataActual()
    }

    private fun toggleData() {
        val s = session
        if (s == null || s.dead) { toast("Butuh akses Root atau Shizuku"); return }
        val target = !dataOn()
        dataOverride = target
        dataOverrideAt = SystemClock.elapsedRealtime()
        refreshDataTile()
        actionExec.execute {
            if (target) s.run("svc data enable; cmd phone data enable")
            else s.run("svc data disable; cmd phone data disable")
        }
        main.postDelayed({ refreshDataTile() }, 2000)
        main.postDelayed({ refreshDataTile() }, 6500)
    }

    private fun refreshDataTile() {
        val on = dataOn()
        dataTile.text = if (on) "Data seluler\nON" else "Data seluler\nOFF"
        dataTile.setTextColor(if (on) ACCENT else Color.parseColor("#173B61"))
        dataTile.background = tileBackground()
    }

    private fun wifiOn() = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).isWifiEnabled

    private fun toggleWifi() {
        runShell(if (wifiOn()) "svc wifi disable" else "svc wifi enable")
        main.postDelayed({ refreshWifiTile() }, 1500)
    }

    private fun refreshWifiTile() {
        val on = wifiOn()
        wifiTile.text = if (on) "Wi-Fi\nON" else "Wi-Fi\nOFF"
        wifiTile.setTextColor(if (on) ACCENT else Color.parseColor("#173B61"))
        wifiTile.background = tileBackground()
    }

    private fun screenOff() { closePanel(); runShell("input keyevent 223") }

    // ---------- mode tampilan ----------
    private fun readMode() = if (prefs.getString(PREF_UI_MODE, "normal") == "game") UiMode.GAME else UiMode.NORMAL

    // Bangun ulang tombol & panel setelah mode diganti dari MainActivity
    private fun reloadUi() {
        if (recording) stopRecord()
        closePanel()
        hideRecPill()
        fabAnim?.cancel()
        main.removeCallbacks(fabFade)
        pendingTap?.let { main.removeCallbacks(it) }
        pendingTap = null
        runCatching { wm.removeView(fab) }
        uiMode = readMode()
        buildFab()
        buildPanel()
        wm.addView(fab, fabParams)
        scheduleFabFade()
        refreshRecTile()
        if (uiMode == UiMode.GAME) session?.let { s -> actionExec.execute { readGpuName(s) } }
    }

    // Mode game: ketuk = buka panel.
    // Mode biasa: ketuk 1x = buka panel, ketuk 2x = kunci layar, tekan lama saat merekam = stop record.
    private fun onFabTap() {
        if (uiMode == UiMode.GAME) { openPanel(); return }
        val waiting = pendingTap
        if (waiting != null) {
            main.removeCallbacks(waiting)
            pendingTap = null
            screenOff()
            return
        }
        val single = Runnable {
            pendingTap = null
            openPanel()
        }
        pendingTap = single
        main.postDelayed(single, DOUBLE_TAP_MS)
    }

    // ---------- aksi panel mode biasa ----------
    private fun buildNormalPanel() {
        normal = NormalPanel(this, object : NormalPanel.Actions {
            override fun onOutside() = closePanel()
            override fun onShutdown() { closePanel(); powerOff(reboot = false) }
            override fun onReboot() { closePanel(); powerOff(reboot = true) }
            override fun onScreenshot() = takeScreenshot()
            override fun onRecord() = toggleRecord()
            override fun onRotate() = rotateScreen()
            override fun onHome() = goHome()
            override fun onSettings() = openSystemSettings()
            override fun onVolume(up: Boolean) = adjustVolume(up)
            override fun onRamClean() = clearMemory()
            override fun onOpenApp(launch: Intent, floating: Boolean) = openApp(launch, floating)
        })
        panel = normal.root
        normal.reloadApps() // muat ikon aplikasi lebih awal supaya panel langsung terisi saat dibuka
    }

    private fun powerOff(reboot: Boolean) {
        val cmd = if (mode == Mode.ROOT) {
            if (reboot) "reboot" else "reboot -p"
        } else {
            if (reboot) "svc power reboot" else "svc power shutdown"
        }
        runShell(cmd)
    }

    private fun goHome() {
        closePanel()
        runCatching {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { runShell("input keyevent 3") }
    }

    private fun openSystemSettings() {
        closePanel()
        runCatching {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { toast("Tidak bisa membuka Pengaturan") }
    }

    private fun adjustVolume(up: Boolean) {
        runCatching {
            audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                AudioManager.FLAG_SHOW_UI
            )
        }
    }

    // Putar layar: potret <-> lanskap. Auto-rotate dimatikan supaya orientasi pilihan ini bertahan.
    @Suppress("DEPRECATION")
    private fun rotateScreen() {
        val rot = wm.defaultDisplay.rotation
        val target = if (rot == Surface.ROTATION_0 || rot == Surface.ROTATION_180) 1 else 0
        closePanel()
        if (Settings.System.canWrite(this)) {
            runCatching {
                Settings.System.putInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0)
                Settings.System.putInt(contentResolver, Settings.System.USER_ROTATION, target)
            }.onFailure { toast("Gagal memutar layar") }
        } else if (session != null) {
            runShell("settings put system accelerometer_rotation 0; settings put system user_rotation $target")
        } else {
            askWriteSettings()
        }
    }
}
