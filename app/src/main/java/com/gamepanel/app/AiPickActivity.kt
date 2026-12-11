package com.gamepanel.app

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

/**
 * Activity transparan untuk jendela AI: memilih foto/file, memotret dengan kamera, atau meminta izin mikrofon.
 * Jendela chat disembunyikan selama activity ini tampil (overlay akan menutupinya) dan dibuka lagi setelah selesai.
 */
class AiPickActivity : Activity() {

    companion object {
        const val EXTRA_MODE = "ai_mode"
        const val MODE_CAMERA = "camera"
        const val MODE_PHOTO = "photo"
        const val MODE_FILE = "file"
        const val MODE_MIC = "mic"
        private const val REQ_PICK = 21
        private const val REQ_CAM = 22
        private const val REQ_MIC = 23
        private const val MAX = 4
    }

    private var camPath: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        camPath = savedInstanceState?.getString("cam")
        if (savedInstanceState != null) return
        when (intent.getStringExtra(EXTRA_MODE)) {
            MODE_PHOTO -> pick(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"))
            MODE_FILE -> pick(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"))
            MODE_CAMERA -> camera()
            MODE_MIC -> {
                if (Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
                else finish()
            }
            else -> finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("cam", camPath)
    }

    @Suppress("DEPRECATION")
    private fun pick(i: Intent) {
        i.addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try {
            startActivityForResult(i, REQ_PICK)
        } catch (e: ActivityNotFoundException) {
            toast("Tidak ada aplikasi pemilih file")
            finish()
        }
    }

    @Suppress("DEPRECATION")
    private fun camera() {
        try {
            val dir = File(cacheDir, "ai").apply { mkdirs() }
            val f = File(dir, "cam_${System.currentTimeMillis()}.jpg")
            camPath = f.absolutePath
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
            val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                .putExtra(MediaStore.EXTRA_OUTPUT, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            i.clipData = ClipData.newRawUri("", uri)
            startActivityForResult(i, REQ_CAM)
        } catch (e: ActivityNotFoundException) {
            toast("Aplikasi kamera tidak ditemukan")
            finish()
        } catch (e: Exception) {
            toast("Kamera gagal dibuka")
            finish()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            AiBridge.sink?.micPermissionResult(ok)
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) {
            if (requestCode == REQ_CAM) camPath?.let { File(it).delete() }
            finish()
            return
        }
        when (requestCode) {
            REQ_PICK -> {
                val uris = ArrayList<Uri>()
                data?.clipData?.let { c -> for (i in 0 until c.itemCount) c.getItemAt(i).uri?.let { uris.add(it) } }
                if (uris.isEmpty()) data?.data?.let { uris.add(it) }
                process(uris, null)
            }
            REQ_CAM -> {
                val f = camPath?.let { File(it) }
                if (f != null && f.exists() && f.length() > 0) {
                    process(listOf(FileProvider.getUriForFile(this, "$packageName.fileprovider", f)), f)
                } else finish()
            }
            else -> finish()
        }
    }

    // Dibaca selagi activity hidup, supaya izin baca URI dari pemilih file masih berlaku.
    private fun process(uris: List<Uri>, temp: File?) {
        if (uris.isEmpty()) { finish(); return }
        toast("Memproses…")
        val app = applicationContext
        Thread {
            val ok = ArrayList<AiAttachment>()
            var err: String? = null
            for (u in uris.take(MAX)) {
                try { ok.add(AiAttach.load(app, u)) } catch (e: Exception) { err = e.message ?: "Gagal membaca file" }
            }
            temp?.delete()
            runOnUiThread {
                ok.forEach { AiBridge.sink?.addAttachment(it) }
                err?.let { toast(it) }
                finish()
            }
        }.start()
    }

    private fun toast(s: String) = Toast.makeText(applicationContext, s, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) AiBridge.reopen?.invoke()
    }
}
