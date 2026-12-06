package com.gamepanel.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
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
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        col.addView(TextView(this).apply { text = "Game Panel"; textSize = 24f })
        status = TextView(this).apply { textSize = 14f; setPadding(0, pad / 2, 0, pad / 2) }
        col.addView(status)

        fun btn(label: String, onClick: () -> Unit) {
            col.addView(Button(this).apply { text = label; setOnClickListener { onClick() } })
        }
        val pkg = Uri.parse("package:$packageName")
        btn("1. Izin tampil di atas app lain") { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)) }
        btn("2. Izin notifikasi") {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        btn("3. Izin ubah brightness (opsional)") { startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkg)) }
        btn("4. Izin Shizuku") { requestShizuku() }
        btn("5. Cek root") { checkRoot() }
        btn("6. Matikan optimasi baterai") { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg)) }
        btn("START") { start() }
        btn("STOP") { startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_STOP)) }

        setContentView(ScrollView(this).apply { addView(col) })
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
