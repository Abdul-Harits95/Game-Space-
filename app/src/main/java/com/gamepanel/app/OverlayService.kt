package com.gamepanel.app

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.ActivityManager
import android.content.ContentValues
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Rect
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
import android.os.Environment
import android.os.StatFs
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.ViewConfiguration
import android.view.VelocityTracker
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
        /** Dikirim RecordRequestActivity setelah izin rekam layar didapat. */
        const val ACTION_START_REC = "com.gamepanel.app.START_REC"
        const val EXTRA_RES_CODE = "rec_res_code"
        const val EXTRA_RES_DATA = "rec_res_data"
        @Volatile var isRunning = false
        private const val CH = "game_panel"
        private val ACCENT = Color.parseColor("#1677E8")
        private val CYAN = Color.parseColor("#36B7F4")
        private val STROKE = Color.parseColor("#FFB8D9F8")
        private val GRAY = Color.parseColor("#FF54708D")
        /** Ukuran tombol mengambang (dp), transparansi saat diam, dan jeda sebelum memudar. */
        private const val FAB_DP = 54
        /** Jeda menunggu ketukan kedua (ketuk 2x = kunci layar). */
        private const val DOUBLE_TAP_MS = 350L
        /** Pratinjau screenshot: sisi terpanjang thumbnail (dp) dan lama tampil sebelum menghilang. */
        private const val SHOT_THUMB_DP = 150
        private const val SHOT_SHOW_MS = 5000L
        private const val FAB_IDLE_ALPHA = 0.55f
        private const val FAB_FADE_DELAY = 2500L
        /** Selang pemeriksaan jendela mengambang (boros baterai, tapi bingkai langsung hilang saat aplikasinya ditutup). */
        private const val FLOAT_POLL_MS = 600L
        /** Batas rekaman: 1 jam. */
        private const val REC_MAX_SEC = 3600
    }

    private lateinit var wm: WindowManager
    private lateinit var fab: FloatButton
    private lateinit var fabParams: WindowManager.LayoutParams
    private var fabAnim: ValueAnimator? = null
    private val fabFade = Runnable {
        if (::fab.isInitialized) fab.animate().alpha(FAB_IDLE_ALPHA).setDuration(400).start()
    }
    private lateinit var host: PanelHost
    private lateinit var normal: NormalPanel
    private var pendingTap: Runnable? = null
    private val audio by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private val prefs by lazy { getSharedPreferences("game_panel", Context.MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    private var exec: ScheduledExecutorService? = null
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
        if (running) return START_NOT_STICKY
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        running = true
        isRunning = true
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        buildFab()
        buildNormalPanel()
        wm.addView(fab, fabParams)
        scheduleFabFade()
        runCatching { (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(displayListener, main) }
        val ex = Executors.newSingleThreadScheduledExecutor()
        exec = ex
        ex.execute { openSession() }
        ex.scheduleWithFixedDelay({ tick() }, 500, 1000, TimeUnit.MILLISECONDS)
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!running || !::fab.isInitialized) return
        // Jendela panel dibuat untuk satu orientasi: kalau layar berputar saat terbuka, tutup saja
        if (panelOpen) closePanel()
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
        floatFrames.values.toList().forEach { runCatching { it.remove() } }
        floatFrames.clear()
        runCatching { (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener) }
        main.removeCallbacksAndMessages(null)
        exec?.shutdownNow()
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
        runCatching { if (::host.isInitialized) detachHost() }
        runCatching { wm.removeView(fab) }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CH, "Asistive touch MOD", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val b = Notification.Builder(this, CH).setOngoing(true)
        if (recording) {
            // Tombol mengambang tetap normal (video bersih), waktu rekaman berjalan tampil di notifikasi
            b.setSmallIcon(android.R.drawable.presence_video_busy)
                .setContentTitle("Merekam layar")
                .setContentText("Buka menu lalu ketuk Record untuk berhenti")
                .setColor(Color.parseColor("#D93025"))
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setWhen(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - recStart))
        } else {
            b.setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Asistive touch MOD aktif")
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
    }

    // Menjaga sesi Root/Shizuku tetap hidup (tersambung ulang kalau putus)
    private fun tick() {
        try {
            val cur = session
            if (cur == null || cur.dead) {
                if (mode != Mode.NONE) openSession()
                // Shizuku baru diberi izin setelah panel jalan: coba lagi tanpa memicu prompt su
                else if (ShellProvider.shizukuReady()) openSession(tryRoot = false)
            }
        } catch (e: Exception) { }
    }

    private var resizableForced = false

    // Bingkai jendela mengambang yang sedang tampil (kunci = nama paket)
    private val floatFrames = LinkedHashMap<String, FloatFrame>()
    private var floatPolling = false
    private val floatPollTick = object : Runnable {
        override fun run() {
            if (!running || floatFrames.isEmpty()) { floatPolling = false; return }
            val sh = session
            if (sh != null && !sh.dead) {
                val list = floatFrames.values.filter { it.taskId.isNotEmpty() }
                actionExec.execute { for (f in list) checkFloat(sh, f) }
            }
            main.postDelayed(this, FLOAT_POLL_MS)
        }
    }

    private fun removeFloat(pkg: String) { floatFrames.remove(pkg)?.remove() }

    // Memantau tugas jendela mengambang: hilang -> bingkai dibuang; tidak terlihat -> bingkai disembunyikan
    private fun checkFloat(sh: ShellSession, f: FloatFrame) {
        // Baris judul task + beberapa baris sesudahnya (di situ ada posisi jendela)
        val out = try {
            sh.run("dumpsys activity activities | grep -m1 -A30 \"Task{[^ ]* #${f.taskId} \"").trim()
        } catch (e: Exception) { return }
        val line = out.lineSequence().firstOrNull() ?: ""
        val moved = if (line.isNotEmpty()) parseTaskBounds(out) else null
        main.post {
            if (floatFrames[f.pkg] !== f) return@post
            if (line.isEmpty()) {
                f.misses++
                if (f.misses >= 2) removeFloat(f.pkg)
            } else {
                f.misses = 0
                val mode = Regex("mode=(\\w+)").find(line)?.groupValues?.get(1)
                if (mode != null && !mode.equals("freeform", ignoreCase = true)) removeFloat(f.pkg) // sudah layar penuh/bukan mengambang
                else {
                    f.setShown(!line.contains("visible=false"))
                    if (moved != null) f.moveTo(moved) // jendela digeser: ikon dan tombol silang ikut
                }
            }
        }
    }

    // Ambil posisi jendela dari keluaran dumpsys: "mBounds=Rect(80, 447 - 960, 1765)" atau "bounds=[80,447][960,1765]".
    // Hasil yang tidak masuk akal (kosong, atau seukuran layar penuh) diabaikan.
    private fun parseTaskBounds(text: String): Rect? {
        // hanya field "mBounds=" / "bounds=" milik task itu sendiri (bukan mis. mLastNonFullscreenBounds)
        val m = Regex("(?:^|\\s)(?:mBounds|bounds)=Rect\\((-?\\d+), (-?\\d+) - (-?\\d+), (-?\\d+)\\)").find(text)
            ?: Regex("(?:^|\\s)(?:mBounds|bounds)=\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]").find(text)
            ?: return null
        val v = m.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
        val r = Rect(v[0], v[1], v[2], v[3])
        val scr = screenSize()
        if (r.width() < dp(100) || r.height() < dp(100)) return null
        if (r.width() >= scr.x - 4 && r.height() >= scr.y - 4) return null
        return r
    }

    private fun openApp(launch: Intent, floating: Boolean) {
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val comp = launch.component?.flattenToShortString()
        val pkg = launch.component?.packageName
        val sh = session
        if (!floating || comp == null || pkg == null || sh == null || sh.dead) {
            closePanel(animate = true)
            runCatching { startActivity(launch) }.onFailure { toast("Tidak bisa membuka aplikasi") }
            return
        }
        floatApp(launch, comp, pkg, sh)
    }

    // Jendela mengambang tanpa bingkai melengkung. Ukuran mengikuti orientasi layar (lihat floatingBounds).
    private fun floatApp(launch: Intent, comp: String, pkg: String, sh: ShellSession) {
        removeFloat(pkg)
        val bounds = floatingBounds(floatFrames.size)
        val scr = screenSize()
        closePanel()
        main.postDelayed({
            actionExec.execute { startFloating(sh, launch, comp, pkg, bounds, scr) }
        }, 140)
    }

    private fun startFloating(
        sh: ShellSession, launch: Intent, comp: String, pkg: String, bounds: Rect, scr: android.graphics.Point
    ) {
        if (!resizableForced) {
            // Opsi pengembang "paksa aktivitas bisa diubah ukuran": supaya semua aplikasi ikut ukuran yang sama
            sh.run("settings put global force_resizable_activities 1; settings put global enable_non_resizable_multi_window 1")
            resizableForced = true
        }
        // Animasi jendela dimatikan sebentar: tanpa itu jendela terlihat membuka di posisi bawaan sistem lalu
        // meluncur ke posisi yang kita tentukan. Dipulihkan lagi setelah jendela terpasang di tempatnya.
        pauseWindowAnims(sh)
        try {
            // windowingMode 5 = freeform. Kalau perintah gagal, jatuh ke cara biasa.
            val out = try { sh.run("am start --user 0 --windowingMode 5 -n $comp 2>&1") } catch (e: Exception) { "Error" }
            if (out.contains("Error", ignoreCase = true) || out.contains("Exception")) {
                main.post { runCatching { startActivity(launch) }.onFailure { toast("Tidak bisa membuka aplikasi") } }
                return
            }
            resizeFloating(sh, pkg, bounds) { id ->
                main.post { showFloat(pkg, id, bounds, scr) }
            }
        } finally {
            resumeWindowAnims(sh)
        }
    }

    private val animLock = Any()
    private var animUsers = 0

    private fun animRestoreCmd(key: String, value: String) =
        if (Regex("[0-9]+(\\.[0-9]+)?").matches(value)) "settings put global $key $value" else "settings delete global $key"

    private fun pauseWindowAnims(sh: ShellSession) {
        synchronized(animLock) {
            if (animUsers++ == 0) {
                // kalau proses sebelumnya mati sebelum sempat memulihkan, pakai nilai asli yang tersimpan
                val stale = prefs.getBoolean("anim_paused", false)
                val w = if (stale) prefs.getString("anim_w", "1.0") ?: "1.0" else sh.run("settings get global window_animation_scale").trim()
                val t = if (stale) prefs.getString("anim_t", "1.0") ?: "1.0" else sh.run("settings get global transition_animation_scale").trim()
                prefs.edit().putString("anim_w", w).putString("anim_t", t).putBoolean("anim_paused", true).apply()
                sh.run("settings put global window_animation_scale 0; settings put global transition_animation_scale 0")
            }
        }
    }

    private fun resumeWindowAnims(sh: ShellSession) {
        synchronized(animLock) {
            if (animUsers > 0 && --animUsers == 0) {
                val w = prefs.getString("anim_w", "1.0") ?: "1.0"
                val t = prefs.getString("anim_t", "1.0") ?: "1.0"
                sh.run(animRestoreCmd("window_animation_scale", w) + "; " + animRestoreCmd("transition_animation_scale", t))
                prefs.edit().putBoolean("anim_paused", false).apply()
            }
        }
    }

    private fun showFloat(pkg: String, id: String, bounds: Rect, scr: android.graphics.Point) {
        if (!running) return
        removeFloat(pkg)
        val icon = runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull()
        val f = FloatFrame(this, wm, pkg, Rect(bounds), icon, scr, cutoutMode()) { closeFloat(it) }
        f.taskId = id
        floatFrames[pkg] = f
        f.show()
        if (!floatPolling) {
            floatPolling = true
            main.postDelayed(floatPollTick, FLOAT_POLL_MS)
        }
    }

    // Aplikasi yang mengunci dirinya ke landscape dianggap game/video: jendelanya dibuat lebar.
    private fun isLandscapeApp(c: ComponentName): Boolean = try {
        when (packageManager.getActivityInfo(c, 0).screenOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE -> true
            else -> false
        }
    } catch (e: Exception) { false }

    // Ukuran jendela mengikuti orientasi layar, diambil persis dari contoh di layar 1080x2400:
    //  - portrait : kiri 80, atas 447, lebar 880, tinggi 1318
    //  - landscape: kiri 55, atas 85,  lebar 828, tinggi 920 (layar 2400x1080)
    // Dihitung sebagai pecahan layar supaya tetap sama di layar lain. Jendela berikutnya bergeser sedikit.
    @Suppress("DEPRECATION")
    private fun floatingBounds(index: Int): Rect {
        val dm = android.util.DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(dm)
        val sw = dm.widthPixels
        val shh = dm.heightPixels
        val l: Float; val t: Float; val w: Float; val h: Float
        if (sw > shh) { // landscape
            l = 55f / 2400f; t = 85f / 1080f; w = 828f / 2400f; h = 920f / 1080f
        } else {        // portrait
            l = 80f / 1080f; t = 447f / 2400f; w = 880f / 1080f; h = 1318f / 2400f
        }
        val bw = (sw * w).toInt() and 1.inv()
        val bh = (shh * h).toInt() and 1.inv()
        val step = dp(20) * (index % 4)
        val left = (sw * l).toInt().plus(step).coerceIn(0, (sw - bw).coerceAtLeast(0))
        val top = (shh * t).toInt().plus(step).coerceIn(0, (shh - bh).coerceAtLeast(0))
        return Rect(left, top, left + bw, top + bh)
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

    // Cari id task aplikasi yang baru dibuka lalu langsung pindahkan ke posisinya, secepat mungkin supaya jendela
    // belum sempat tampil di posisi bawaan. Setelah ukuran pertama terpasang, onResized(id) dipanggil.
    private fun resizeFloating(sh: ShellSession, pkg: String, r: Rect, onResized: (String) -> Unit) {
        val digits = Regex("\\d+")
        var id = ""
        val t0 = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - t0 < 3000) {
            val a = sh.run(
                "dumpsys activity activities | grep -m1 \"ActivityRecord{[^ ]* u0 $pkg/\" | " +
                    "sed 's/.* t\\([0-9][0-9]*\\)[ }].*/\\1/'"
            ).trim()
            if (a.matches(digits)) { id = a; break }
            Thread.sleep(30)
        }
        if (id.isEmpty()) id = findTaskId(sh, pkg) // cadangan lewat recents
        if (id.isEmpty()) { toast("Jendela $pkg tidak ditemukan, ukuran tidak diatur"); return }
        // aplikasi yang menandai dirinya tidak bisa diubah ukurannya dipaksa bisa
        sh.run("am task resizeable $id 3 2>&1")
        // Ulangi sebentar dengan jeda pendek: sebagian aplikasi baru benar-benar masuk mode mengambang
        // setelah jendelanya siap. Ukuran yang sama tidak menggeser apa pun.
        var last = ""
        for (i in 0 until 9) {
            last = sh.run("am task resize $id ${r.left},${r.top},${r.right},${r.bottom} 2>&1")
            if (last.contains("rror") || last.contains("xception") || last.contains("sage")) {
                last = sh.run("am task resize $id ${r.left} ${r.top} ${r.right} ${r.bottom} 2>&1")
            }
            if (i == 0) onResized(id)
            if (i < 8) Thread.sleep(if (i < 4) 90L else 220L)
        }
        if (last.contains("rror") || last.contains("xception") || last.contains("sage")) {
            toast("Resize gagal: " + last.trim().take(80))
        }
    }

    // Tombol silang di samping pojok kiri atas jendela. Bar atas jendela digambar sistem Android (bukan aplikasi ini)
    // sehingga tidak bisa dihapus; tombol silang bawaannya ditekan lewat perintah input, jadi aplikasinya
    // ditutup dengan cara yang sama seperti memakai tombol itu langsung (aplikasi tidak dipaksa berhenti).
    private fun closeFloat(f: FloatFrame) {
        val sh = session
        if (sh == null || sh.dead) { toast("Menutup jendela butuh akses Root atau Shizuku"); return }
        val id = f.taskId
        val b = Rect(f.bounds)
        actionExec.execute {
            val x = b.right - dp(23)
            val y = b.top + dp(23)
            sh.run("input tap $x $y")
            if (id.isNotEmpty()) {
                Thread.sleep(900)
                val alive = sh.run("dumpsys activity activities | grep -m1 \"Task{[^ ]* #$id \"").trim().isNotEmpty()
                if (alive) toast("Jendela belum tertutup. Tutup lewat tombol x di bar jendela")
            }
        }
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

    private fun fabPx() = dp(FAB_DP)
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
        fab = FloatButton(this)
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
            if (panelOpen) return@setOnTouchListener true // jendela panel menutupi tombol: abaikan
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

    private fun askWriteSettings() {
        toast("Izinkan \"Ubah setelan sistem\" untuk Asistive touch MOD")
        closePanel()
        runCatching {
            startActivity(
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    // ---------- panel: satu jendela layar penuh (lihat PanelHost) ----------
    private var hostAttached = false

    private fun hostParams(scr: android.graphics.Point) =
        overlayParams(scr.x, scr.y, WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            cutoutMode()?.let { layoutInDisplayCutoutMode = it }
        }

    // Lepas jendela panel sekarang juga (membatalkan animasi/serah-terima yang tertunda)
    private fun detachHost() {
        host.cancel()
        if (hostAttached) {
            hostAttached = false
            runCatching { wm.removeView(host) }
        }
        host.reset()
    }

    // Panel tumbuh dari tombol mengambang di dalam satu jendela. Tombol asli baru disembunyikan setelah
    // tombol tiruan di jendela itu menutupinya, jadi tidak ada frame kosong di antaranya.
    private fun openPanel() {
        if (panelOpen) return
        if (hostAttached) detachHost() // sisa penutupan sebelumnya (jarang): mulai bersih
        normal.onOpen()
        val size = normal.sizeNow()
        val scr = screenSize()
        main.removeCallbacks(fabFade)
        fab.animate().cancel()
        fab.alpha = 1f
        host.prepare(scr.x, scr.y, size.first, size.second, fabParams.x, fabParams.y, fabPx(), fab.recording, fab.seconds)
        wm.addView(host, hostParams(scr))
        hostAttached = true
        panelOpen = true
        refreshRecTile()
        host.animateOpen { fab.alpha = 0f }
    }

    // animate = true: panel menyusut kembali ke tombol. Pakai false kalau layar akan langsung difoto/direkam.
    private fun closePanel(animate: Boolean = false) {
        if (!panelOpen) return
        panelOpen = false
        if (::normal.isInitialized) normal.stopRepeat()
        main.removeCallbacks(fabFade)
        fab.animate().cancel()
        if (animate) {
            host.animateClose { handoffToFab() }
        } else {
            host.snapClosed()
            handoffToFab()
        }
    }

    // Tombol tiruan sudah menutupi tombol asli. Munculkan tombol asli di bawahnya (identik, opak),
    // tunggu beberapa frame sampai benar-benar tampil, baru lepas jendela panel.
    private fun handoffToFab() {
        fab.alpha = 1f
        host.afterFrames(PanelHost.HANDOFF_FRAMES) {
            if (!panelOpen) {
                detachHost()
                scheduleFabFade()
            }
        }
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

    // Simpan ke galeri lewat MediaStore (album Pictures/AsistiveTouchMOD), dibuat oleh aplikasi sendiri
    private fun saveToGallery(png: ByteArray, name: String): Uri? = try {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AsistiveTouchMOD")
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

    @Volatile private var shotUri: Uri? = null

    // Tangkapan mentah (tanpa kompresi PNG) ke file, lalu dibaca langsung menjadi Bitmap: jauh lebih cepat dari "screencap -p".
    // Mengembalikan null kalau format keluarannya tidak dikenali, supaya pemanggil memakai cara lama.
    private fun captureRaw(s: ShellSession, path: String): Bitmap? {
        val f = File(path)
        return try {
            s.run("screencap \"$path\"; chmod 666 \"$path\"")
            val len = f.length()
            if (len < 1000) return null
            val data = f.readBytes()
            val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val w = bb.getInt(0)
            val h = bb.getInt(4)
            val fmt = bb.getInt(8)
            if (w <= 0 || h <= 0 || fmt != 1) return null // 1 = RGBA_8888
            val hdr = (len - w.toLong() * h * 4).toInt()
            if (hdr != 12 && hdr != 16) return null
            val p3 = hdr == 16 && bb.getInt(12) == 143261696 // dataspace Display P3
            val bmp = if (p3) Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.DISPLAY_P3))
            else Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bb.position(hdr)
            bmp.copyPixelsFromBuffer(bb)
            bmp
        } catch (e: Throwable) {
            null
        } finally {
            runCatching { f.delete() }
        }
    }

    private fun takeScreenshot() {
        val s = session
        if (s == null || s.dead) {
            toast("Screenshot membutuhkan akses Root atau Shizuku")
            return
        }
        val name = "Screenshot_${stamp()}.png"
        val rawPath = externalCacheDir?.let { File(it, "shot.raw").absolutePath }
        // Tutup panel dan sembunyikan tombol supaya hasil tangkapan hanya berisi layar yang dipakai.
        closePanel()
        removeShot() // thumbnail screenshot sebelumnya jangan ikut tertangkap
        shotUri = null
        fab.alpha = 0f // alpha 0 = tidak tergambar di tangkapan, tanpa membuat ulang jendela tombol
        main.postDelayed({
            actionExec.execute {
                var png: ByteArray? = null
                var bmp: Bitmap? = if (rawPath != null) captureRaw(s, rawPath) else null
                if (bmp == null) {
                    // cara lama: PNG lewat stdout (base64)
                    val out = s.run("screencap -p | base64")
                    val bytes = try { Base64.decode(out, Base64.DEFAULT) } catch (e: Exception) { ByteArray(0) }
                    if (bytes.size > 1000) {
                        png = bytes
                        bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                    }
                }
                val shot = bmp
                main.post {
                    fab.alpha = 1f
                    scheduleFabFade()
                    if (shot == null && png == null) toast("Screenshot gagal. Periksa izin Root/Shizuku")
                    else if (shot != null) showShotPreview(shot)
                }
                // pratinjau sudah tampil; menyimpan ke galeri (kompres PNG) berjalan di latar belakang
                if (shot != null || png != null) {
                    val bytes = png ?: ByteArrayOutputStream().also { shot!!.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                    val uri = saveToGallery(bytes, name)
                    shotUri = uri
                    if (uri == null) main.post { toast("Screenshot gagal disimpan ke galeri") }
                }
            }
        }, 100)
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

    private fun showShotPreview(bmp: Bitmap) {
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
                addView(ImageView(this@OverlayService).apply {
                    setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_XY
                }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            val tp = shotWindowParams(tw, th, marginX, sh - th - marginB, touchable = true)
            wm.addView(thumb, tp)
            shotWin = thumb
            shotParams = tp
            attachShotSwipe(thumb, tw)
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
        main.post { if (shotAnim === a) a.start() }
    }

    // Thumbnail screenshot: geser ke kiri = tutup, ketuk = buka editor di galeri
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun attachShotSwipe(v: View, width: Int) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var dragging = false
        var vt: VelocityTracker? = null
        v.setOnTouchListener { view, e ->
            val p = shotParams ?: return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    main.removeCallbacks(shotDismiss) // selama disentuh, jangan hilang sendiri
                    shotAnim?.let { shotAnim = null; it.cancel() }
                    downX = e.rawX; downY = e.rawY; startX = p.x; dragging = false
                    vt?.recycle()
                    vt = VelocityTracker.obtain().also { it.addMovement(e) }
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    val dx = e.rawX - downX
                    if (!dragging && abs(dx) > slop && abs(dx) > abs(e.rawY - downY)) dragging = true
                    if (dragging) {
                        p.x = startX + minOf(dx, dp(10).toFloat()).toInt() // ke kanan hanya sedikit
                        val moved = (startX - p.x).coerceAtLeast(0)
                        view.alpha = (1f - moved / width.toFloat() * 0.7f).coerceIn(0.3f, 1f)
                        runCatching { wm.updateViewLayout(view, p) }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    vt?.recycle()
                    vt = null
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    if (dragging) {
                        val moved = startX - p.x
                        if (up && (moved > width * 0.3f || vx < -dp(600))) dismissShot()
                        else snapBackShot(view, p, startX)
                    } else if (up) {
                        val u = shotUri
                        if (u == null) {
                            toast("Screenshot masih disimpan, coba sebentar lagi")
                            main.postDelayed(shotDismiss, SHOT_SHOW_MS)
                        } else { removeShot(); openEditor(u) }
                    } else main.postDelayed(shotDismiss, SHOT_SHOW_MS)
                }
            }
            true
        }
    }

    // Geseran kurang jauh: thumbnail kembali ke tempat semula dengan halus
    private fun snapBackShot(v: View, p: WindowManager.LayoutParams, toX: Int) {
        val fromX = p.x
        val a0 = v.alpha
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = 220
        a.interpolator = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)
        a.addUpdateListener {
            val f = it.animatedValue as Float
            p.x = fromX + ((toX - fromX) * f).toInt()
            v.alpha = a0 + (1f - a0) * f
            runCatching { wm.updateViewLayout(v, p) }
        }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (shotAnim === animation) {
                    shotAnim = null
                    main.postDelayed(shotDismiss, SHOT_SHOW_MS)
                }
            }
        })
        shotAnim = a
        a.start()
    }

    private fun dismissShot() {
        val v = shotWin ?: return
        val p = shotParams ?: return
        main.removeCallbacks(shotDismiss)
        shotAnim?.let { shotAnim = null; it.cancel() }
        val a0 = v.alpha
        val startX = p.x
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = 260
        a.interpolator = AccelerateInterpolator(1.3f)
        a.addUpdateListener {
            val f = it.animatedValue as Float
            p.x = startX + ((-p.width - dp(8) - startX) * f).toInt()
            v.alpha = a0 * (1f - f * 0.7f)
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
        val dark = true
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
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/AsistiveTouchMOD")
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
                val msg = if (ok) "Rekaman masuk galeri (album AsistiveTouchMOD)" else "Rekaman gagal disimpan"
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
        val sec = if (recording) ((SystemClock.elapsedRealtime() - recStart) / 1000).toInt() else 0
        if (::normal.isInitialized) normal.setRecording(recording, sec)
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

    private fun freeBytes(): Long = try { StatFs(Environment.getDataDirectory().path).availableBytes } catch (e: Exception) { 0L }

    // Cache Cleaner: minta sistem membuang cache semua aplikasi; dengan Root, folder cache tiap aplikasi ikut dikosongkan
    private fun clearCache() {
        val s = session
        if (s == null || s.dead) { toast("Butuh root atau Shizuku"); return }
        toast("Membersihkan cache…")
        actionExec.execute {
            val before = freeBytes()
            s.run("pm trim-caches 999G; cmd package trim-caches 999G")
            if (mode == Mode.ROOT) {
                s.run("rm -rf /data/data/*/cache/* /data/user/0/*/cache/* /sdcard/Android/data/*/cache/* 2>/dev/null")
            }
            val freed = ((freeBytes() - before) / 1048576).coerceAtLeast(0)
            main.post { toast("Cache dibersihkan, ruang bebas bertambah ±$freed MB") }
        }
    }

    private fun screenOff() { closePanel(); runShell("input keyevent 223") }

    // Ketuk 1x = buka panel, ketuk 2x = kunci layar.
    private fun onFabTap() {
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

    // ---------- aksi panel ----------
    private fun buildNormalPanel() {
        normal = NormalPanel(this, object : NormalPanel.Actions {
            override fun onOutside() = closePanel(animate = true)
            override fun onShutdown() { closePanel(); powerOff(reboot = false) }
            override fun onReboot() { closePanel(); powerOff(reboot = true) }
            override fun onScreenshot() = takeScreenshot()
            override fun onRecord() = onRecordTap()
            override fun onRotate() = rotateScreen()
            override fun onHome() = goHome()
            override fun onSettings() = openSystemSettings()
            override fun onVolume(up: Boolean) = adjustVolume(up)
            override fun onRamClean() = clearMemory()
            override fun onCacheClean() = clearCache()
            override fun onOpenApp(launch: Intent, floating: Boolean) = openApp(launch, floating)
        })
        host = PanelHost(this, normal.root) { closePanel(animate = true) }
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
        closePanel(animate = true)
        runCatching {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { runShell("input keyevent 3") }
    }

    private fun openSystemSettings() {
        closePanel(animate = true)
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
