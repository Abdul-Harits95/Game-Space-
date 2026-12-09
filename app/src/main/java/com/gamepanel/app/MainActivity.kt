package com.gamepanel.app

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import rikka.shizuku.Shizuku

class MainActivity : Activity() {
    private lateinit var status: TextView
    private var rootText = "belum dicek"
    private val shizukuListener = Shizuku.OnRequestPermissionResultListener { _, _ ->
        runOnUiThread { refreshStatus() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (18 * resources.displayMetrics.density).toInt()
        val blue = Color.parseColor("#1677E8")
        val dark = Color.parseColor("#173B61")
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#F8FCFF"), Color.parseColor("#D9ECFF"))
            )
        }
        col.addView(TextView(this).apply {
            text = "GAME SPACE"; textSize = 26f; setTextColor(blue)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(TextView(this).apply {
            text = "Performance panel & floating monitor"
            textSize = 12f; setTextColor(Color.parseColor("#54708D"))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        status = TextView(this).apply {
            textSize = 13f; setTextColor(dark)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EFFFFFFF")); cornerRadius = 18f * resources.displayMetrics.density
                setStroke((1 * resources.displayMetrics.density).toInt(), Color.parseColor("#B8D9F8"))
            }
        }
        col.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = pad
            bottomMargin = pad / 2
        })

        fun btnBackground(): RippleDrawable {
            val shape = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.WHITE, Color.parseColor("#DCEEFF"))).apply {
                cornerRadius = 14f * resources.displayMetrics.density
                setStroke((1 * resources.displayMetrics.density).toInt(), Color.parseColor("#B8D9F8"))
            }
            return RippleDrawable(ColorStateList.valueOf(Color.parseColor("#553B91E8")), shape, null)
        }
        fun btn(label: String, onClick: () -> Unit) {
            val button = Button(this).apply {
                text = label; textSize = 13f; setTextColor(dark)
                isAllCaps = false; minHeight = (54 * resources.displayMetrics.density).toInt()
                background = btnBackground()
                setOnClickListener { onClick() }
            }
            col.addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (5 * resources.displayMetrics.density).toInt()
            })
        }
        // ---- Pilihan mode tampilan: Biasa (default) atau Game ----
        val modePrefs = getSharedPreferences("game_panel", MODE_PRIVATE)
        col.addView(TextView(this).apply {
            text = "Mode tampilan"; textSize = 13f; setTextColor(dark)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = pad / 2
        })
        col.addView(TextView(this).apply {
            text = "Biasa: menu cepat ala AssistiveTouch + daftar aplikasi. Game: panel monitor performa."
            textSize = 11f; setTextColor(Color.parseColor("#54708D"))
        })
        val normalBtn = Button(this)
        val gameBtn = Button(this)
        fun paintModes() {
            val game = modePrefs.getString(OverlayService.PREF_UI_MODE, "normal") == "game"
            fun style(b: Button, label: String, on: Boolean) {
                b.text = label; b.textSize = 13f; b.isAllCaps = false
                b.minHeight = (48 * resources.displayMetrics.density).toInt()
                b.setTextColor(if (on) Color.WHITE else dark)
                b.background = if (on) RippleDrawable(
                    ColorStateList.valueOf(Color.parseColor("#553B91E8")),
                    GradientDrawable().apply { setColor(blue); cornerRadius = 14f * resources.displayMetrics.density },
                    null
                ) else btnBackground()
            }
            style(normalBtn, if (game) "Biasa" else "✓ Biasa", !game)
            style(gameBtn, if (game) "✓ Game" else "Game", game)
        }
        fun chooseMode(game: Boolean) {
            modePrefs.edit().putString(OverlayService.PREF_UI_MODE, if (game) "game" else "normal").apply()
            paintModes()
            // Overlay yang sedang jalan langsung berganti mode
            if (OverlayService.isRunning) {
                startForegroundService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_RELOAD))
            }
        }
        normalBtn.setOnClickListener { chooseMode(false) }
        gameBtn.setOnClickListener { chooseMode(true) }
        paintModes()
        val modeRow = LinearLayout(this)
        modeRow.addView(normalBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = (4 * resources.displayMetrics.density).toInt()
        })
        modeRow.addView(gameBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = (4 * resources.displayMetrics.density).toInt()
        })
        col.addView(modeRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (6 * resources.displayMetrics.density).toInt()
            bottomMargin = (6 * resources.displayMetrics.density).toInt()
        })

        val pkg = Uri.parse("package:$packageName")
        btn("1. Izin tampil di atas aplikasi lain") { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)) }
        btn("2. Izin notifikasi") {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        btn("3. Izin rekam layar") { requestRecordPermission() }
        btn("4. Izin ubah brightness (opsional)") { startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkg)) }
        btn("5. Izin Shizuku") { requestShizuku() }
        btn("6. Cek Root") { checkRoot() }
        btn("7. Matikan optimasi baterai") { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg)) }
        btn("MULAI GAME SPACE") { start() }
        btn("STOP SERVICE") { startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_STOP)) }

        // ---- Lebar panel Game Space (langkah 1%), tepat di bawah STOP SERVICE ----
        val prefs = getSharedPreferences("game_panel", MODE_PRIVATE)
        val minW = OverlayService.MIN_PANEL_W
        val widthLabel = TextView(this).apply {
            textSize = 13f; setTextColor(dark); typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val widthBar = SeekBar(this).apply { max = 100 - minW }
        fun applyWidth(v: Int) {
            val pct = v.coerceIn(minW, 100)
            prefs.edit().putInt(OverlayService.PREF_PANEL_W, pct).apply()
            widthLabel.text = "Lebar panel Game Space: $pct%"
            if (widthBar.progress != pct - minW) widthBar.progress = pct - minW
        }
        widthBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { if (fromUser) applyWidth(p + minW) }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        fun stepBtn(label: String, delta: Int) = Button(this).apply {
            text = label; textSize = 18f; setTextColor(dark); isAllCaps = false
            minWidth = 0; minimumWidth = (48 * resources.displayMetrics.density).toInt()
            minHeight = (44 * resources.displayMetrics.density).toInt()
            background = btnBackground()
            setOnClickListener { applyWidth(widthBar.progress + minW + delta) }
        }
        col.addView(widthLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = pad
        })
        col.addView(TextView(this).apply {
            text = "Makin kecil persennya, makin sempit panel. Berlaku saat panel dibuka lagi."
            textSize = 11f; setTextColor(Color.parseColor("#54708D"))
        })
        val widthRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        widthRow.addView(stepBtn("−", -1), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        widthRow.addView(widthBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        widthRow.addView(stepBtn("+", 1), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(widthRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (6 * resources.displayMetrics.density).toInt()
        })
        applyWidth(prefs.getInt(OverlayService.PREF_PANEL_W, OverlayService.DEFAULT_PANEL_W))

        setContentView(ScrollView(this).apply {
            addView(col)
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#F8FCFF"), Color.parseColor("#D9ECFF")))
        })
        try { Shizuku.addRequestPermissionResultListener(shizukuListener) } catch (e: Throwable) {}
    }

    override fun onResume() { super.onResume(); refreshStatus() }

    override fun onDestroy() {
        try { Shizuku.removeRequestPermissionResultListener(shizukuListener) } catch (e: Throwable) {}
        super.onDestroy()
    }

    private fun start() {
        if (!Settings.canDrawOverlays(this)) { status.append("\n⚠ Beri izin overlay dulu"); return }
        startForegroundService(Intent(this, OverlayService::class.java))
        moveTaskToBack(true)
    }

    private fun requestShizuku() {
        try {
            if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED)
                Shizuku.requestPermission(1001)
        } catch (e: Throwable) {}
        refreshStatus()
    }

    // Izin mikrofon (untuk rekam suara) + lewati dialog "Bagikan layar" lewat appops (butuh Root/Shizuku)
    private fun requestRecordPermission() {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
        Thread {
            val s = ShellProvider.openRoot() ?: if (ShellProvider.shizukuReady()) ShellProvider.openShizuku() else null
            if (s != null) {
                s.run("appops set $packageName PROJECT_MEDIA allow; cmd appops set $packageName PROJECT_MEDIA allow")
                s.close()
            } else runOnUiThread {
                android.widget.Toast.makeText(this, "Tanpa Root/Shizuku, dialog Bagikan layar tetap muncul tiap rekam", android.widget.Toast.LENGTH_LONG).show()
            }
            runOnUiThread { refreshStatus() }
        }.start()
    }

    private fun projectionAllowed(): Boolean = try {
        val ao = getSystemService(APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) ao.unsafeCheckOpNoThrow("android:project_media", android.os.Process.myUid(), packageName)
        else @Suppress("DEPRECATION") ao.checkOpNoThrow("android:project_media", android.os.Process.myUid(), packageName)
        mode == AppOpsManager.MODE_ALLOWED
    } catch (e: Throwable) { false }

    private fun checkRoot() {
        rootText = "mengecek…"
        refreshStatus()
        Thread {
            val s = ShellProvider.openRoot()
            rootText = if (s != null) "OK" else "tidak tersedia / ditolak"
            s?.close()
            runOnUiThread { refreshStatus() }
        }.start()
    }

    private fun refreshStatus() {
        val shizuku = try {
            when {
                !Shizuku.pingBinder() -> "tidak jalan"
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> "jalan, belum diberi izin"
                else -> "siap"
            }
        } catch (e: Throwable) { "tidak jalan" }
        status.text = "Overlay: " + (if (Settings.canDrawOverlays(this)) "OK" else "BELUM") +
            "\nBrightness: " + (if (Settings.System.canWrite(this)) "OK" else "belum (opsional)") +
            "\nRekam layar: " + (if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) "mikrofon OK" else "mikrofon BELUM") +
            ", " + (if (projectionAllowed()) "tanpa dialog OK" else "dialog tetap muncul") +
            "\nShizuku: $shizuku\nRoot: $rootText"
    }
}
