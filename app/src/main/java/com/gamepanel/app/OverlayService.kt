package com.gamepanel.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.widget.GridLayout
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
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
        private const val CH = "game_panel"
        private val ACCENT = Color.parseColor("#1677E8")
        private val CYAN = Color.parseColor("#36B7F4")
        private val STROKE = Color.parseColor("#FFB8D9F8")
        private val GRAY = Color.parseColor("#FF54708D")
        private val HUDBG = Color.parseColor("#E61D5FA8")
        private const val BATT_LIMIT = 42f
        private const val CPU_LIMIT = 85f
        private const val GPU_LIMIT = 85f
        private const val ALERT_COOLDOWN_MS = 60_000L
    }

    private lateinit var wm: WindowManager
    private lateinit var monitor: Monitor
    private lateinit var hud: TextView
    private lateinit var hudParams: WindowManager.LayoutParams
    private lateinit var panel: View
    private lateinit var dash: Dashboard
    private lateinit var modeText: TextView
    private lateinit var wifiTile: TextView
    private lateinit var timerTile: TextView
    private lateinit var alertTile: TextView
    private lateinit var brightnessBar: SeekBar
    private lateinit var brightnessLabel: TextView
    private var draggingBrightness = false
    private var brightnessHoldUntil = 0L
    private var lastBrInt = -1
    // Skala brightness Android: 1..255 (terbukti dari settings get system screen_brightness)
    private val brMin = 1
    private val brMax = 255
    private lateinit var volumeBar: SeekBar
    private lateinit var volumeLabel: TextView
    private var draggingVolume = false
    private val audio by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private val prefs by lazy { getSharedPreferences("game_panel", Context.MODE_PRIVATE) }
    private var alertOn = true
    private var lastAlert = 0L
    private val main = Handler(Looper.getMainLooper())
    private var exec: ScheduledExecutorService? = null
    private var freqExec: ScheduledExecutorService? = null
    private val actionExec = Executors.newCachedThreadPool()
    private var session: ShellSession? = null
    private var mode = Mode.NONE
    @Volatile private var panelOpen = false
    private var running = false
    private var timerMin = 0
    private var timerTask: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        // Harus selalu dipanggil setelah startForegroundService(), walau service sudah jalan
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
        if (running) return START_NOT_STICKY
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        running = true
        alertOn = prefs.getBoolean("alert_on", true)
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        monitor = Monitor(this)
        buildHud()
        buildPanel()
        wm.addView(hud, hudParams)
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

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        exec?.shutdownNow()
        freqExec?.shutdownNow()
        actionExec.shutdownNow()
        val s = session
        Thread { s?.close() }.start()
        runCatching { if (panelOpen) wm.removeView(panel) }
        runCatching { wm.removeView(hud) }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CH, "Game Space", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Game Space aktif")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_delete), "Stop", stop).build())
            .build()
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
        main.post { modeText.text = modeLabel() }
        session?.let { s -> readGpuName(s) }
    }

    // Nama GPU dari SurfaceFlinger, mis. "GLES: Qualcomm, Adreno (TM) 618, ..." -> "Adreno 618"
    private fun readGpuName(s: ShellSession) {
        val line = s.run("dumpsys SurfaceFlinger | grep -m1 '^GLES'").trim()
        val parts = line.substringAfter("GLES:", "").split(",")
        if (parts.size < 2) return
        val name = parts[1].replace("(TM)", "").replace(Regex("\\s+"), " ").trim()
        if (name.isNotEmpty()) main.post { dash.gpuName = name }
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
            val m = monitor.read(session)
            main.post { updateUi(m) }
        } catch (e: Exception) { }
    }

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
            val out = try { sh.run("am start --user 0 --windowingMode 5 -n $comp 2>&1") } catch (e: Exception) { "Error" }
            if (out.contains("Error", ignoreCase = true) || out.contains("Exception")) {
                main.post { normal() }
                return@execute
            }
            resizeFloating(sh, pkg, bounds)
        }
    }

    // Ukuran jendela mengambang: landscape = tinggi hampir penuh, lebar ~62%;
    // portrait = lebar hampir penuh, tinggi ~62%. Selalu di tengah.
    @Suppress("DEPRECATION")
    private fun floatingBounds(): android.graphics.Rect {
        val dm = android.util.DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(dm)
        val w = dm.widthPixels
        val h = dm.heightPixels
        val bw: Int
        val bh: Int
        if (w > h) { bw = (w * 0.62f).toInt(); bh = (h * 0.92f).toInt() }
        else { bw = (w * 0.94f).toInt(); bh = (h * 0.62f).toInt() }
        val l = (w - bw) / 2
        val t = (h - bh) / 2
        return android.graphics.Rect(l, t, l + bw, t + bh)
    }

    // Cari id task aplikasi yang baru dibuka lalu atur ukurannya.
    private fun resizeFloating(sh: ShellSession, pkg: String, r: android.graphics.Rect) {
        val digits = Regex("\\d+")
        var id = ""
        for (i in 0 until 8) {
            Thread.sleep(250)
            id = sh.run(
                "dumpsys activity recents | grep -m1 \"Recent #.*:$pkg \" | " +
                    "sed 's/.*Task{[^ ]* #\\([0-9]*\\) .*/\\1/'"
            ).trim()
            if (id.matches(digits)) break
        }
        if (!id.matches(digits)) return
        val out = sh.run("am task resize $id ${r.left},${r.top},${r.right},${r.bottom} 2>&1")
        if (out.contains("rror") || out.contains("xception") || out.contains("sage")) {
            sh.run("am task resize $id ${r.left} ${r.top} ${r.right} ${r.bottom} 2>&1")
        }
    }

    private fun freqTick() {
        try {
            val s = session
            if (!panelOpen || s == null || s.dead) return
            val f = monitor.readFreqs(s)
            main.post { dash.updateFreqs(f) }
        } catch (e: Exception) { }
    }

    private fun pct(v: Int) = if (v < 0) "--" else "$v%"
    private fun deg(v: Float) = if (v.isNaN()) "--" else "${v.roundToInt()}°"

    private fun updateUi(m: Metrics) {
        val ram = availMb()
        hud.text = "CPU ${pct(m.cpu)} ${deg(m.cpuTemp)}\nGPU ${pct(m.gpu)} ${deg(m.gpuTemp)}\nBAT ${pct(m.battPct)} ${deg(m.battTemp)}\nRAM ${ram}M"
        checkHeat(m)
        if (panelOpen) { syncBrightness(); syncVolume() }
        dash.update(m)
    }

    private fun checkHeat(m: Metrics) {
        if (!alertOn) return
        val hot = (!m.battTemp.isNaN() && m.battTemp >= BATT_LIMIT) ||
            (!m.cpuTemp.isNaN() && m.cpuTemp >= CPU_LIMIT) ||
            (!m.gpuTemp.isNaN() && m.gpuTemp >= GPU_LIMIT)
        val now = SystemClock.elapsedRealtime()
        if (!hot || now - lastAlert < ALERT_COOLDOWN_MS) return
        lastAlert = now
        toast("⚠ Suhu tinggi! CPU ${deg(m.cpuTemp)} GPU ${deg(m.gpuTemp)} BAT ${deg(m.battTemp)}")
        vibrate(400)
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

    private fun buildHud() {
        hud = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 11f; typeface = Typeface.MONOSPACE
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = bg(HUDBG, dp(8), 0, 0)
            text = "CPU --\nGPU --\nBAT --"
        }
        hudParams = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val dm = resources.displayMetrics
            x = prefs.getInt("hud_x", dp(8)).coerceIn(0, (dm.widthPixels - dp(40)).coerceAtLeast(0))
            y = prefs.getInt("hud_y", dp(80)).coerceIn(0, (dm.heightPixels - dp(40)).coerceAtLeast(0))
        }

        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f; var moved = false
        hud.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = hudParams.x; sy = hudParams.y; tx = e.rawX; ty = e.rawY; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - tx
                    val dy = e.rawY - ty
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        hudParams.x = sx + dx.toInt(); hudParams.y = sy + dy.toInt()
                        wm.updateViewLayout(hud, hudParams)
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) openPanel()
                    else prefs.edit().putInt("hud_x", hudParams.x).putInt("hud_y", hudParams.y).apply()
            }
            true
        }
    }

    private fun buildPanel() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(14))
        }
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val match = ViewGroup.LayoutParams.MATCH_PARENT

        fun label(t: String, c: Int, sp: Float) = TextView(this).apply { text = t; setTextColor(c); textSize = sp }
        fun tile(t: String, onClick: () -> Unit) = TextView(this).apply {
            text = t; setTextColor(Color.parseColor("#173B61")); textSize = 12f
            gravity = Gravity.CENTER; minLines = 2; minHeight = dp(58)
            setPadding(dp(6), dp(10), dp(6), dp(10))
            isClickable = true; isFocusable = true
            background = tileBackground()
            setOnClickListener { onClick() }
        }

        // header
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; isBaselineAligned = false }
        header.addView(label("GAME SPACE", ACCENT, 17f).apply { typeface = Typeface.DEFAULT_BOLD }, LinearLayout.LayoutParams(0, wrap, 1f))
        header.addView(tile("✕") { closePanel() }.apply { minWidth = dp(44); minHeight = dp(42) })
        col.addView(header)
        modeText = label(modeLabel(), GRAY, 11f)
        col.addView(modeText)

        // kartu monitor: Beban CPU, Baterai, Jaringan, Termal, Tampilan, RAM, Penyimpanan
        dash = Dashboard(this)
        col.addView(dash.root, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(10) })

        // Semua aplikasi yang memiliki launcher, bukan daftar package yang ditulis manual.
        col.addView(label("Semua aplikasi", ACCENT, 13f).apply {
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = dp(14) })
        val appGrid = GridLayout(this).apply { columnCount = 4; useDefaultMargins = false }
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val launchables = try {
            packageManager.queryIntentActivities(launcherIntent, 0)
                .distinctBy { it.activityInfo.packageName }
                .filter { it.activityInfo.packageName != packageName }
                .sortedBy { it.loadLabel(packageManager).toString().lowercase() }
        } catch (_: Exception) { emptyList() }
        launchables.forEachIndexed { index, info ->
            val appPkg = info.activityInfo.packageName
            val launch = packageManager.getLaunchIntentForPackage(appPkg) ?: return@forEachIndexed
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                isClickable = true; isFocusable = true
                background = RippleDrawable(
                    ColorStateList.valueOf(Color.parseColor("#443B91E8")),
                    null, bg(Color.WHITE, dp(10), Color.TRANSPARENT, 0)
                )
                setPadding(dp(3), dp(8), dp(3), dp(8))
                // tap = jendela mengambang (freeform), tekan lama = fullscreen biasa
                setOnClickListener { openApp(launch, floating = true) }
                setOnLongClickListener { openApp(launch, floating = false); true }
            }
            val icon = ImageView(this).apply {
                setImageDrawable(info.loadIcon(packageManager))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            item.addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)))
            item.addView(TextView(this).apply {
                text = info.loadLabel(packageManager); setTextColor(Color.parseColor("#24496F"))
                textSize = 10f; gravity = Gravity.CENTER; maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(4) })
            val lp = GridLayout.LayoutParams(
                GridLayout.spec(index / 4), GridLayout.spec(index % 4, 1f)
            ).apply { width = 0; height = wrap; setMargins(dp(2), dp(2), dp(2), dp(2)) }
            appGrid.addView(item, lp)
        }
        if (launchables.isEmpty()) col.addView(label("Tidak ada aplikasi launcher yang ditemukan", GRAY, 11f))
        col.addView(appGrid, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(4) })

        // tiles: 2 baris x 3 kolom, tinggi dan lebar sama rata
        wifiTile = tile("Wi-Fi") { toggleWifi() }
        timerTile = tile("Timer\nOff") { cycleTimer() }
        alertTile = tile("Alert suhu\nON") { toggleAlert() }
        fun tileRow(vararg items: TextView) = LinearLayout(this).apply {
            isBaselineAligned = false
            items.forEachIndexed { i, t ->
                addView(t, LinearLayout.LayoutParams(0, match, 1f).apply { if (i > 0) leftMargin = dp(8) })
            }
        }
        col.addView(
            tileRow(tile("Screenshot") { takeScreenshot() }, tile("Clear\nmemory") { clearMemory() }, wifiTile),
            LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(12) }
        )
        col.addView(
            tileRow(tile("Matikan\nlayar") { screenOff() }, timerTile, alertTile),
            LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(8) }
        )
        refreshAlertTile()

        // brightness: slider 0-100% mengikuti persen slider bawaan Android (seperti volume)
        brightnessLabel = label("Brightness", GRAY, 11f)
        col.addView(brightnessLabel, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = dp(12) })
        brightnessBar = SeekBar(this).apply {
            max = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    updateBrightnessLabel(p, false)
                    setBrightness(pctToBr(p), false)
                }
                override fun onStartTrackingTouch(s: SeekBar?) { draggingBrightness = true }
                override fun onStopTrackingTouch(s: SeekBar?) {
                    draggingBrightness = false
                    // tahan sync sebentar supaya slider tidak loncat balik sebelum sistem selesai menerapkan nilai
                    brightnessHoldUntil = SystemClock.elapsedRealtime() + 2000
                    setBrightness(pctToBr(s?.progress ?: 100), true)
                }
            })
        }
        col.addView(brightnessBar)
        syncBrightness()

        // volume (media)
        volumeLabel = label("Volume media", GRAY, 11f)
        col.addView(volumeLabel, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = dp(12) })
        volumeBar = SeekBar(this).apply {
            max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, p, 0) } catch (e: Exception) {}
                    updateVolumeLabel(p)
                }
                override fun onStartTrackingTouch(s: SeekBar?) { draggingVolume = true }
                override fun onStopTrackingTouch(s: SeekBar?) { draggingVolume = false }
            })
        }
        col.addView(volumeBar)
        syncVolume()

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

    private fun updateBrightnessLabel(pct: Int, auto: Boolean) {
        val tag = if (auto) " (otomatis)" else ""
        brightnessLabel.text = "Brightness$tag $pct%"
    }

    // Samakan slider dengan brightness sistem (bisa berubah dari quick settings / mode otomatis)
    private fun syncBrightness() {
        if (draggingBrightness || SystemClock.elapsedRealtime() < brightnessHoldUntil) return
        val raw = try { Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) } catch (e: Exception) { return }
        val v = raw.coerceIn(brMin, brMax)
        val auto = try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE) ==
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        } catch (e: Exception) { false }
        if (v == lastBrInt && !auto) return
        val pct = brToPct(v)
        brightnessBar.progress = pct
        updateBrightnessLabel(pct, auto)
    }

    private fun updateVolumeLabel(cur: Int) {
        volumeLabel.text = "Volume media ${cur * 100 / volumeBar.max.coerceAtLeast(1)}%"
    }

    // Samakan slider dengan volume media (bisa berubah lewat tombol fisik)
    private fun syncVolume() {
        if (draggingVolume) return
        val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        volumeBar.progress = cur
        updateVolumeLabel(cur)
    }

    private fun openPanel() {
        if (panelOpen) return
        val dm = resources.displayMetrics
        val w = minOf((dm.widthPixels * 0.9).toInt(), dp(420))
        // Panel dibatasi tinggi layar agar daftar semua aplikasi tetap bisa di-scroll.
        val h = (dm.heightPixels * 0.86).toInt()
        hud.visibility = View.GONE
        wm.addView(panel, overlayParams(w, h, WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH).apply { gravity = Gravity.CENTER })
        panelOpen = true
        syncBrightness()
        syncVolume()
        refreshWifiTile()
    }

    private fun closePanel() {
        if (!panelOpen) return
        wm.removeView(panel)
        panelOpen = false
        hud.visibility = View.VISIBLE
    }

    // ---------- actions ----------
    private fun toast(t: String) { main.post { Toast.makeText(this, t, Toast.LENGTH_SHORT).show() } }

    private fun runShell(cmd: String) {
        val s = session
        if (s == null) { toast("Butuh akses Root atau Shizuku"); return }
        actionExec.execute { s.run(cmd) }
    }

    private fun takeScreenshot() {
        val s = session
        if (s == null || s.dead) {
            toast("Screenshot membutuhkan akses Root atau Shizuku")
            return
        }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        // Pakai path /storage/emulated/0 (bukan /sdcard) supaya aman di mode root maupun Shizuku.
        val dir = "/storage/emulated/0/Pictures/GameSpace"
        val file = "$dir/Screenshot_$stamp.png"
        // Tutup panel dan sembunyikan HUD supaya hasil tangkapan hanya berisi layar game.
        closePanel()
        hud.visibility = View.GONE
        main.postDelayed({
            actionExec.execute {
                val result = s.run(
                    "mkdir -p '$dir'; screencap -p '$file' 2>&1; " +
                        "if [ -s '$file' ]; then echo GAME_SPACE_SCREENSHOT_OK; " +
                        "am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d 'file://$file' >/dev/null 2>&1; fi"
                )
                main.post {
                    hud.visibility = View.VISIBLE
                    if (result.contains("GAME_SPACE_SCREENSHOT_OK"))
                        toast("Screenshot tersimpan: Pictures/GameSpace/Screenshot_$stamp.png")
                    else {
                        val err = result.trim().lines().firstOrNull()?.take(70).orEmpty()
                        toast("Screenshot gagal" + if (err.isNotEmpty()) ": $err" else ". Periksa izin Root/Shizuku")
                    }
                }
            }
        }, 300)
    }

    private fun memInfo() = ActivityManager.MemoryInfo().also {
        (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it)
    }
    private fun availMb(): Long = memInfo().availMem / 1048576
    private fun totalMb(): Long = memInfo().totalMem / 1048576

    private fun toggleAlert() {
        alertOn = !alertOn
        prefs.edit().putBoolean("alert_on", alertOn).apply()
        refreshAlertTile()
    }

    private fun refreshAlertTile() {
        alertTile.text = if (alertOn) "Alert suhu\nON" else "Alert suhu\nOFF"
        alertTile.setTextColor(if (alertOn) ACCENT else Color.parseColor("#173B61"))
        alertTile.background = tileBackground()
    }

    private fun vibrate(ms: Long) {
        (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
            .vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
    }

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

    private fun cycleTimer() {
        timerTask?.let { main.removeCallbacks(it) }
        timerTask = null
        timerMin = when (timerMin) { 0 -> 15; 15 -> 30; 30 -> 60; else -> 0 }
        if (timerMin > 0) {
            val t = Runnable { onTimerDone() }
            timerTask = t
            main.postDelayed(t, timerMin * 60_000L)
        }
        timerTile.text = if (timerMin == 0) "Timer\nOff" else "Timer\n$timerMin mnt"
        timerTile.setTextColor(if (timerMin == 0) Color.parseColor("#173B61") else ACCENT)
    }

    private fun onTimerDone() {
        timerMin = 0
        timerTask = null
        timerTile.text = "Timer\nOff"
        timerTile.setTextColor(Color.parseColor("#173B61"))
        toast("Timer selesai")
        vibrate(800)
    }
}
