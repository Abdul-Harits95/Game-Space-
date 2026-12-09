package com.gamepanel.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/**
 * Activity transparan tanpa tampilan: meminta izin mikrofon (kalau perlu) dan izin rekam layar,
 * lalu menyerahkan hasilnya ke OverlayService untuk memulai rekaman.
 */
class RecordRequestActivity : Activity() {

    companion object {
        const val EXTRA_AUDIO = "rec_audio"
        private const val REQ_MIC = 11
        private const val REQ_PROJECTION = 12
    }

    private var audio = RecAudio.MIC

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        audio = runCatching { RecAudio.valueOf(intent.getStringExtra(EXTRA_AUDIO) ?: "") }.getOrDefault(RecAudio.MIC)
        if (savedInstanceState != null) return
        // semua pilihan suara butuh izin RECORD_AUDIO (audio perangkat juga memakainya)
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        } else askProjection()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_MIC) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) askProjection()
        else {
            Toast.makeText(this, "Izin mikrofon dibutuhkan untuk merekam suara", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun askProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val i = if (Build.VERSION.SDK_INT >= 34) mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else mpm.createScreenCaptureIntent()
        @Suppress("DEPRECATION")
        startActivityForResult(i, REQ_PROJECTION)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PROJECTION && resultCode == RESULT_OK && data != null) {
            // dikirim saat activity masih tampil supaya service boleh memakai mikrofon di latar belakang
            startForegroundService(
                Intent(this, OverlayService::class.java)
                    .setAction(OverlayService.ACTION_START_REC)
                    .putExtra(EXTRA_AUDIO, audio.name)
                    .putExtra(OverlayService.EXTRA_RES_CODE, resultCode)
                    .putExtra(OverlayService.EXTRA_RES_DATA, data)
            )
        }
        finish()
    }
}
