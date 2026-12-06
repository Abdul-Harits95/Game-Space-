package com.gamepanel.app

import android.Manifest
import android.app.Activity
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

        fun btn(label: String, onClick: () -> Unit) {
            val shape = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.WHITE, Color.parseColor("#DCEEFF"))).apply {
                cornerRadius = 14f * resources.displayMetrics.density
                setStroke((1 * resources.displayMetrics.density).toInt(), Color.parseColor("#B8D9F8"))
            }
            val button = Button(this).apply {
                text = label; textSize = 13f; setTextColor(dark)
                isAllCaps = false; minHeight = (54 * resources.displayMetrics.density).toInt()
                background = RippleDrawable(ColorStateList.valueOf(Color.parseColor("#553B91E8")), shape, null)
                setOnClickListener { onClick() }
            }
            col.addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (5 * resources.displayMetrics.density).toInt()
            })
        }
        val pkg = Uri.parse("package:$packageName")
        btn("1. Izin tampil di atas aplikasi lain") { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)) }
        btn("2. Izin notifikasi") {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        btn("3. Izin ubah brightness (opsional)") { startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkg)) }
        btn("4. Izin Shizuku") { requestShizuku() }
        btn("5. Cek Root") { checkRoot() }
        btn("6. Matikan optimasi baterai") { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg)) }
        btn("MULAI GAME SPACE") { start() }
        btn("STOP SERVICE") { startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_STOP)) }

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
            "\nShizuku: $shizuku\nRoot: $rootText"
    }
}
