package com.gamepanel.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream
import kotlin.math.max

/**
 * Lampiran untuk chat AI.
 * - Gambar: JPEG yang sudah dikecilkan ([bytes]) + [thumb] untuk pratinjau.
 * - PDF: [bytes] dikirim apa adanya.
 * - Teks / DOCX: isi dibaca jadi [text] lalu disisipkan ke pesan.
 */
class Attachment(
    val isImage: Boolean,
    val name: String,
    val mime: String,
    val bytes: ByteArray?,
    val text: String?,
    val thumb: Bitmap?
)

/** Satu pesan dalam riwayat percakapan. */
class Msg(val role: String, val text: String, val atts: List<Attachment> = emptyList())

/**
 * Jembatan antara [AttachActivity] (pemilih foto/file/kamera/suara) dan jendela chat di OverlayService.
 * Keduanya berjalan di proses yang sama, jadi cukup callback statis.
 */
object AiAttach {
    @Volatile var onAttachments: ((List<Attachment>) -> Unit)? = null
    @Volatile var onText: ((String) -> Unit)? = null
    @Volatile var onDone: (() -> Unit)? = null

    /** Dipanggil AttachActivity saat sudah ditutup (thread utama). */
    fun finished() {
        val d = onDone
        clear()
        d?.invoke()
    }

    fun clear() {
        onAttachments = null
        onText = null
        onDone = null
    }
}

object AttachReader {
    private const val MAX_IMG_SIDE = 1280
    private const val THUMB_SIDE = 192
    private const val MAX_PDF_BYTES = 10 * 1024 * 1024
    private const val MAX_DOCX_BYTES = 8 * 1024 * 1024
    private const val MAX_TEXT_BYTES = 400 * 1024
    private const val MAX_TEXT_CHARS = 60000

    private val TEXT_EXT = setOf(
        "txt", "md", "csv", "tsv", "json", "xml", "html", "htm", "css", "js", "ts", "kt", "kts", "java",
        "py", "c", "cpp", "h", "cs", "go", "rs", "php", "rb", "sh", "sql", "yml", "yaml", "toml", "ini",
        "log", "gradle", "properties", "srt", "tex"
    )
    private val TEXT_MIME = setOf(
        "application/json", "application/xml", "application/javascript", "application/x-sh",
        "application/x-yaml", "application/sql", "application/csv"
    )

    /** Baca satu file dari [uri]. Melempar [IOException] dengan pesan yang bisa langsung ditampilkan ke pengguna. */
    fun read(ctx: Context, uri: Uri): Attachment {
        val name = displayName(ctx, uri)
        val mime = (ctx.contentResolver.getType(uri) ?: "").lowercase()
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            mime.startsWith("image/") -> image(ctx, uri, name)
            mime == "application/pdf" || ext == "pdf" -> pdf(ctx, uri, name)
            ext == "docx" || mime.endsWith("wordprocessingml.document") -> docx(ctx, uri, name)
            mime.startsWith("text/") || mime in TEXT_MIME || ext in TEXT_EXT -> plain(ctx, uri, name)
            else -> throw IOException("Format \"$name\" belum didukung. Pakai gambar, PDF, DOCX, atau file teks.")
        }
    }

    private fun displayName(ctx: Context, uri: Uri): String {
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (!n.isNullOrBlank()) return n
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    }

    /** Baca isi uri. [strict] = true: lempar error kalau melewati [limit]; false: potong saja di [limit]. */
    private fun readBytes(ctx: Context, uri: Uri, limit: Int, strict: Boolean): ByteArray {
        val s = ctx.contentResolver.openInputStream(uri) ?: throw IOException("File tidak bisa dibuka")
        s.use {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = it.read(buf)
                if (n < 0) break
                if (total + n > limit) {
                    if (strict) throw IOException("File terlalu besar (maks ${limit / (1024 * 1024)} MB)")
                    out.write(buf, 0, limit - total)
                    break
                }
                total += n
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    private fun image(ctx: Context, uri: Uri, name: String): Attachment {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Gambar \"$name\" tidak bisa dibaca")

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_IMG_SIDE) sample *= 2
        var bmp = cr.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw IOException("Gambar \"$name\" tidak bisa dibaca")

        // putar sesuai EXIF (foto kamera sering tersimpan miring)
        val orient = runCatching {
            cr.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
        val m = Matrix()
        when (orient) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
        }
        val scale = MAX_IMG_SIDE.toFloat() / max(bmp.width, bmp.height)
        if (scale < 1f) m.postScale(scale, scale)
        if (!m.isIdentity) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)

        // PNG transparan jadi hitam kalau langsung ke JPEG, jadi alasi dengan putih
        if (bmp.hasAlpha()) {
            val flat = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
            Canvas(flat).apply { drawColor(Color.WHITE); drawBitmap(bmp, 0f, 0f, null) }
            bmp = flat
        }

        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)

        val ts = THUMB_SIDE.toFloat() / max(bmp.width, bmp.height)
        val thumb = if (ts >= 1f) bmp
        else Bitmap.createScaledBitmap(bmp, max(1, (bmp.width * ts).toInt()), max(1, (bmp.height * ts).toInt()), true)
        return Attachment(true, name, "image/jpeg", out.toByteArray(), null, thumb)
    }

    private fun pdf(ctx: Context, uri: Uri, name: String): Attachment =
        Attachment(false, name, "application/pdf", readBytes(ctx, uri, MAX_PDF_BYTES, true), null, null)

    private fun docx(ctx: Context, uri: Uri, name: String): Attachment {
        val bytes = readBytes(ctx, uri, MAX_DOCX_BYTES, true)
        var xml: String? = null
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            var e = z.nextEntry
            while (e != null) {
                if (e.name == "word/document.xml") { xml = z.readBytes().toString(Charsets.UTF_8); break }
                e = z.nextEntry
            }
        }
        val raw = xml ?: throw IOException("DOCX \"$name\" tidak bisa dibaca")
        val text = raw
            .replace("</w:p>", "\n")
            .replace(Regex("<w:tab\\s*/>"), "\t")
            .replace(Regex("<w:br[^>]*/>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
            .trim()
        if (text.isEmpty()) throw IOException("DOCX \"$name\" tidak berisi teks")
        return Attachment(false, name, "text/plain", null, cut(text), null)
    }

    private fun plain(ctx: Context, uri: Uri, name: String): Attachment {
        val text = String(readBytes(ctx, uri, MAX_TEXT_BYTES, false), Charsets.UTF_8).trim()
        if (text.isEmpty()) throw IOException("File \"$name\" kosong")
        return Attachment(false, name, "text/plain", null, cut(text), null)
    }

    private fun cut(s: String) = if (s.length > MAX_TEXT_CHARS) s.take(MAX_TEXT_CHARS) + "\n…(dipotong)" else s
}
