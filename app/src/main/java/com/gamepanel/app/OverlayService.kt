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
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.ParcelFileDescriptor
import android.view.Display
import android.view.animation.PathInterpolator
import android.app.Activity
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
        /** Dikirim RecordRequestActivity setelah izin rekam layar didapat. */
        const val ACTION_START_REC = "com.gamepanel.app.START_REC"
        const val EXTRA_RES_CODE = "rec_res_code"
        const val EXTRA_RES_DATA = "rec_res_data"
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
        /** Batas rekaman: 1 jam. */
        private const val REC_MAX_SEC = 3600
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
    private var recorder: ScreenRecorder? = null
    private var recUri: Uri? = null
    private var recPfd: ParcelFileDescriptor? = null
    private var choiceWin: View? = null
    private val fabSettle = Runnable { repositionFab() }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) { if (displayId == Display.DEFAULT_DISPLAY) settleFab() }
    }
    private val recTick = object : Runnable {
        override fun run() {
            if (!recording) return
            val ms = SystemClock.elapsedRealtime() - recStart
            val sec = (ms / 1000).toInt()
            if (panelOpen) refreshRecTile()
            if (sec >= REC_MAX_SEC) { stopRecord(auto = true); return }
            main.postDelayed(this, 1000 - ms % 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action == ACTION_START_REC) { handleStartRec(intent); return START_NOT_STICKY }
        // Harus selalu dipanggil setelah startForegroundService(), walau service sudah jalan
        startFg()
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
        runCatching { (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(displayListener, main) }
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
        settleFab()
    }

    // Posisi tombol dihitung ulang beberapa kali setelah layar berputar, karena ukuran layar bisa telat terbarui.
    private fun settleFab() {
        if (!running || !::fab.isInitialized) return
        main.removeCallbacks(fabSettle)
        for (d in longArrayOf(0, 120, 350, 700)) main.postDelayed(fabSettle, d)
    }

    override fun onDestroy() {
        isRunning = false
        fabAnim?.cancel()
        runCatching { (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener) }
        main.removeCallbacksAndMessages(null)
        exec?.shutdownNow()
        freqExec?.shutdownNow()
        actionExec.shutdownNow()
        val s = session
        val rec = recorder
        val uri = recUri
        val pfd = recPfd
        recorder = null; recUri = null; recPfd = null
        recording = false
        Thread {
            // rekaman yang sedang jalan ditutup dan disimpan supaya file tidak rusak
            if (rec != null && uri != null) {
                val ok = try { rec.stop() } catch (e: Exception) { false }
                finishRecordingFile(ok, uri, pfd)
            }
            s?.close()
        }.start()
        dismissChoice()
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
            b.setSmallIcon(android.R.drawable.presence_video_busy)
                .setContentTitle("Merekam layar")
                .setContentText("Buka menu lalu ketuk Record untuk berhenti")
                .setColor(Color.parseColor("#D93025"))
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setWhen(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - recStart))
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

    // Jendela boleh menggambar sampai ke area poni/lubang kamera, supaya posisi tombol di pinggir tidak bergeser saat landscape.
    private fun cutoutMode(): Int? = when {
        Build.VERSION.SDK_INT >= 30 -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        Build.VERSION.SDK_INT >= 28 -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        else -> null
    }

    private fun scheduleFabFade() {
        main.removeCallbacks(fabFade)
        main.postDelayed(fabFade, FAB_FADE_DELAY)
    }

    private fun repositionFab() {
        if (!::fab.isInitialized) return
        fabAnim?.cancel() // animasi menempel yang masih jalan tidak boleh menimpa posisi baru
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
            cutoutMode()?.let { layoutInDisplayCutoutMode = it }
        }

        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f; var moved = false
        fab.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    fabAnim?.cancel()
                    main.removeCallbacks(fabFade)
                    fab.animate().cancel()
                    fab.alpha = 1f
                    sx = fabParams.x; sy = fabParams.y; tx = e.rawX; ty = e.rawY; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - tx
                    val dy = e.rawY - ty
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        val s2 = screenSize()
                        fabParams.x = (sx + dx.toInt()).coerceIn(0, (s2.x - size).coerceAtLeast(0))
                        fabParams.y = (sy + dy.toInt()).coerceIn(dp(8), fabMaxY(s2))
                        wm.updateViewLayout(fab, fabParams)
                    }
                }
                MotionEvent.ACTION_UP -> if (moved) dockFab() else { scheduleFabFade(); onFabTap() }
                MotionEvent.ACTION_CANCEL -> if (moved) dockFab() else scheduleFabFade()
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
        recTile = tile("Record") { onRecordTap() }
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
        }
        refreshRecTile()
    }

    private fun closePanel() {
        if (!panelOpen) return
        wm.removeView(panel)
        panelOpen = false
        if (::normal.isInitialized) normal.stopRepeat()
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
        main.postDelayed({
            actionExec.execute {
                // PNG dikirim lewat stdout (base64), lalu disimpan ke galeri oleh aplikasi sendiri
                val out = s.run("screencap -p | base64")
                val bytes = try { Base64.decode(out, Base64.DEFAULT) } catch (e: Exception) { ByteArray(0) }
                val uri = if (bytes.size > 1000) saveToGallery(bytes, name) else null
                val bmp = if (uri != null) runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() else null
                main.post {
                    fab.visibility = View.VISIBLE
                    when {
                        uri == null -> toast("Screenshot gagal. Periksa izin Root/Shizuku")
                        bmp == null -> toast("Screenshot masuk galeri (album GameSpace)")
                        else -> showShotPreview(bmp, uri)
                    }
                }
            }
        }, 160)
    }

    // ---------- pratinjau screenshot ala iPhone ----------
    // Hasil screenshot langsung menyusut mulus ke pojok kiri bawah menjadi thumbnail (tanpa kilat putih).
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
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        return overlayParams(w, h, flags).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            cutoutMode()?.let { layoutInDisplayCutoutMode = it }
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
        val ringPx = dp(3)

        // Fase 1: kartu layar penuh berisi screenshot, menyusut lewat transformasi (scale + geser + sudut membulat).
        // Bingkai putih tipis ikut memudar masuk, sehingga hasil akhirnya identik dengan thumbnail fase 2 (tanpa lompatan).
        var radius = 0f
        val ring = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setStroke(maxOf(1, (ringPx / k).roundToInt()), Color.WHITE)
            cornerRadius = 0f
        }
        val ringView = View(this).apply { background = ring; alpha = 0f }
        val card = FrameLayout(this).apply {
            pivotX = 0f
            pivotY = sh.toFloat()
            clipToOutline = true
            outlineProvider = roundOutline { radius }
            addView(ImageView(this@OverlayService).apply {
                setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_XY
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(ringView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val big = FrameLayout(this)
        big.addView(card, FrameLayout.LayoutParams(sw, sh))
        wm.addView(big, shotWindowParams(sw, sh, 0, 0, touchable = false))
        shotWin = big

        // Fase 2: jendela kecil yang bisa diketuk, dipasang di bawah kartu lalu kartu dilepas
        fun settle() {
            if (shotWin !== big) return
            val thumb = FrameLayout(this).apply {
                clipToOutline = true
                outlineProvider = roundOutline { cornerPx }
                foreground = GradientDrawable().apply {
                    setColor(Color.TRANSPARENT); setStroke(ringPx, Color.WHITE); cornerRadius = cornerPx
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
            main.postDelayed({ runCatching { wm.removeView(big) } }, 90)
            main.postDelayed(shotDismiss, SHOT_SHOW_MS)
        }

        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = 460
        a.interpolator = PathInterpolator(0.16f, 1f, 0.3f, 1f)
        a.addUpdateListener {
            val t = it.animatedValue as Float
            val sc = 1f + (k - 1f) * t
            card.scaleX = sc
            card.scaleY = sc
            card.translationX = marginX * t
            card.translationY = -marginB * t
            radius = cornerPx * t / sc
            ring.cornerRadius = radius
            ringView.alpha = t
            card.invalidateOutline()
        }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { settle() }
        })
        shotAnim = a
        main.postDelayed({ if (shotAnim === a) a.start() }, 60)
    }

    private fun dismissShot() {
        val v = shotWin ?: return
        val p = shotParams ?: return
        main.removeCallbacks(shotDismiss)
        val startX = p.x
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = 260
        a.interpolator = AccelerateInterpolator(1.3f)
        a.addUpdateListener {
            val f = it.animatedValue as Float
            p.x = startX + ((-p.width - dp(8) - startX) * f).toInt()
            v.alpha = 1f - f * 0.6f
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
    // Video dari MediaProjection (H.264) + audio AAC langsung ke satu MP4. Berhenti hanya lewat tombol Record.
    private fun fmtTime(sec: Int) = String.format(java.util.Locale.US, "%02d:%02d", sec / 60, sec % 60)

    private fun startFg(extraType: Int = 0) {
        val n = buildNotification()
        when {
            Build.VERSION.SDK_INT >= 34 -> startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or extraType)
            Build.VERSION.SDK_INT >= 29 -> startForeground(1, n, extraType)
            else -> startForeground(1, n)
        }
    }

    // Ketuk Record: kalau sedang merekam = berhenti; kalau belum = pilih sumber suara dulu.
    private fun onRecordTap() {
        if (recording) { stopRecord(); return }
        if (saving) { toast("Rekaman sebelumnya masih disimpan, tunggu sebentar"); return }
        closePanel()
        showRecordChoice()
    }

    private fun dismissChoice() {
        val w = choiceWin ?: return
        choiceWin = null
        runCatching { wm.removeView(w) }
    }

    private fun showRecordChoice() {
        dismissChoice()
        val dark = uiMode == UiMode.NORMAL
        val textC = if (dark) Color.parseColor("#F2F2F7") else Color.parseColor("#173B61")
        val mutedC = if (dark) Color.parseColor("#8E8E93") else GRAY
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(8))
            background = if (dark) bg(Color.argb(246, 44, 44, 48), dp(24), Color.argb(40, 255, 255, 255), dp(1))
            else gradient(Color.parseColor("#F8FCFF"), Color.parseColor("#D9ECFF"), dp(20), STROKE)
            setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_OUTSIDE) dismissChoice(); false }
        }
        card.addView(TextView(this).apply {
            text = "Rekam dengan suara"; setTextColor(mutedC); textSize = 12f
            setPadding(dp(4), 0, dp(4), dp(4))
        })
        fun option(label: String, a: RecAudio) {
            val t = TextView(this).apply {
                text = label; setTextColor(textC); textSize = 14f
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(48); setPadding(dp(14), 0, dp(14), 0)
                isClickable = true; isFocusable = true
                background = if (dark) RippleDrawable(
                    ColorStateList.valueOf(Color.argb(60, 255, 255, 255)),
                    bg(Color.argb(34, 255, 255, 255), dp(14), 0, 0), bg(Color.WHITE, dp(14), 0, 0)
                ) else tileBackground()
                setOnClickListener { dismissChoice(); launchRecordRequest(a) }
            }
            card.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        }
        option("Audio Perangkat", RecAudio.DEVICE)
        option("Mikrofon", RecAudio.MIC)
        option("Audio Perangkat dan Mikrofon", RecAudio.BOTH)
        card.addView(TextView(this).apply {
            text = "Batal"; setTextColor(mutedC); textSize = 13f; gravity = Gravity.CENTER
            setPadding(dp(24), dp(12), dp(24), dp(8))
            isClickable = true; isFocusable = true
            setOnClickListener { dismissChoice() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })

        val dm = resources.displayMetrics
        val w = minOf((minOf(dm.widthPixels, dm.heightPixels) * 0.82f).toInt(), dp(320))
        wm.addView(card, overlayParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH).apply {
            gravity = Gravity.CENTER
        })
        choiceWin = card
    }

    private fun launchRecordRequest(a: RecAudio) {
        if (a != RecAudio.MIC && Build.VERSION.SDK_INT < 29) { toast("Audio perangkat butuh Android 10 ke atas"); return }
        // Dengan Root/Shizuku, izin rekam layar diberikan dulu lewat appops supaya dialog "Bagikan layar" dilewati
        val sh = session
        actionExec.execute {
            if (sh != null && !sh.dead) sh.run("appops set $packageName PROJECT_MEDIA allow; cmd appops set $packageName PROJECT_MEDIA allow")
            main.post {
                runCatching {
                    startActivity(
                        Intent(this, RecordRequestActivity::class.java)
                            .putExtra(RecordRequestActivity.EXTRA_AUDIO, a.name)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }.onFailure { toast("Tidak bisa memulai record") }
            }
        }
    }

    // Izin rekam layar sudah didapat (dari RecordRequestActivity): naikkan tipe foreground service lalu mulai merekam.
    private fun handleStartRec(intent: Intent) {
        val audio = runCatching { RecAudio.valueOf(intent.getStringExtra(RecordRequestActivity.EXTRA_AUDIO) ?: "") }.getOrDefault(RecAudio.MIC)
        val code = intent.getIntExtra(EXTRA_RES_CODE, 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_RES_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_RES_DATA)
        var extra = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (audio != RecAudio.DEVICE && Build.VERSION.SDK_INT >= 30) extra = extra or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        try {
            startFg(extra)
        } catch (e: Exception) {
            runCatching { startFg() }
            toast("Record gagal dimulai: " + (e.message ?: "").take(60))
            return
        }
        if (!running || data == null || code != Activity.RESULT_OK) { runCatching { startFg() }; return }
        actionExec.execute { beginRecording(code, data, audio) }
    }

    private fun beginRecording(code: Int, data: Intent, audio: RecAudio) {
        val sz = screenSize()
        var proj: MediaProjection? = null
        var uri: Uri? = null
        var pfd: ParcelFileDescriptor? = null
        try {
            proj = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
                ?: throw IllegalStateException("izin rekam layar tidak valid")
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "Record_${stamp()}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/GameSpace")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("tidak bisa membuat file video")
            pfd = contentResolver.openFileDescriptor(uri, "rw") ?: throw IllegalStateException("tidak bisa membuka file video")
            val rec = ScreenRecorder(proj, pfd.fileDescriptor, audio, sz.x, sz.y, resources.displayMetrics.densityDpi) {
                main.post { stopRecord() } // dihentikan dari sistem (mis. chip "stop sharing")
            }
            rec.start()
            recorder = rec; recUri = uri; recPfd = pfd
            main.post {
                recStart = SystemClock.elapsedRealtime()
                recording = true // mulai dari sini toast ditahan
                refreshNotification()
                refreshRecTile()
                main.postDelayed(recTick, 1000)
            }
        } catch (e: Exception) {
            runCatching { proj?.stop() }
            runCatching { pfd?.close() }
            uri?.let { u -> runCatching { contentResolver.delete(u, null, null) } }
            main.post {
                runCatching { startFg() }
                toast("Record gagal: " + (e.message ?: e.javaClass.simpleName).take(70))
            }
        }
    }

    private fun stopRecord(auto: Boolean = false) {
        if (!recording) return
        main.removeCallbacks(recTick)
        recording = false
        refreshNotification()
        refreshRecTile()
        val rec = recorder
        val uri = recUri
        val pfd = recPfd
        recorder = null; recUri = null; recPfd = null
        if (rec == null || uri == null) { toast("Gagal menghentikan record"); return }
        saving = true
        toast("Menyimpan rekaman…")
        actionExec.execute {
            try {
                val ok = try { rec.stop() } catch (e: Exception) { false }
                finishRecordingFile(ok, uri, pfd)
                val msg = if (ok) "Rekaman masuk galeri (album GameSpace)" else "Rekaman gagal disimpan"
                toast(if (auto && ok) "Batas 1 jam tercapai. $msg" else msg)
            } finally {
                saving = false
                // turunkan tipe foreground service ke semula (tanpa mediaProjection/mikrofon)
                main.post { runCatching { startFg() } }
            }
        }
    }

    private fun finishRecordingFile(ok: Boolean, uri: Uri, pfd: ParcelFileDescriptor?) {
        runCatching { pfd?.close() }
        if (ok) {
            if (Build.VERSION.SDK_INT >= 29) {
                runCatching {
                    val v = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                    contentResolver.update(uri, v, null, null)
                }
            }
        } else runCatching { contentResolver.delete(uri, null, null) }
    }

    // Tombol Record berubah jadi "Stop 00:12" (merah) selama merekam; berhenti hanya dari tombol ini.
    private fun refreshRecTile() {
        if (::fab.isInitialized) fab.recording = recording && uiMode == UiMode.GAME
        val sec = if (recording) ((SystemClock.elapsedRealtime() - recStart) / 1000).toInt() else 0
        if (uiMode == UiMode.NORMAL) {
            if (::normal.isInitialized) normal.setRecording(recording, sec)
            return
        }
        if (!::recTile.isInitialized) return
        recTile.text = if (recording) "Stop\n${fmtTime(sec)}" else "Record"
        recTile.setTextColor(if (recording) Color.parseColor("#D93025") else Color.parseColor("#173B61"))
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
        dismissChoice()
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
            override fun onRecord() = onRecordTap()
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
