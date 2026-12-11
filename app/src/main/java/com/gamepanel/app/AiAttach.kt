package com.gamepanel.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

/** Lampiran untuk chat AI: gambar (base64 JPEG) dan/atau teks hasil baca dokumen. */
class AiAttachment(
    val name: String,
    val images: List<String>,
    val text: String?,
    val note: String?,
    val thumb: Bitmap?
)

/** Jembatan antara AiPickActivity (pemilih/kamera/izin) dan jendela AiChat; keduanya satu proses. */
object AiBridge {
    var sink: AiChat? = null
    var reopen: (() -> Unit)? = null
}

object AiAttach {
    private const val MAX_IMG_DIM = 1280
    private const val MAX_FILE_BYTES = 25L * 1024 * 1024
    private const val MAX_TEXT_CHARS = 60_000
    private const val MAX_PDF_PAGES = 5

    private val TEXT_EXT = setOf(
        "txt", "md", "csv", "tsv", "json", "xml", "html", "htm", "log", "kt", "kts", "java", "py", "js", "ts",
        "c", "cpp", "h", "hpp", "sh", "yml", "yaml", "ini", "conf", "sql", "gradle", "properties", "rc", "prop",
        "toml", "css", "php", "rb", "go", "rs", "swift", "cfg", "smali", "bat", "srt", "tex"
    )

    fun load(ctx: Context, uri: Uri): AiAttachment {
        val name = displayName(ctx, uri)
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = (ctx.contentResolver.getType(uri)
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "").lowercase()
        return when {
            mime.startsWith("image/") -> image(ctx, uri, name)
            mime == "application/pdf" || ext == "pdf" -> pdf(ctx, uri, name)
            ext == "docx" -> office(ctx, uri, name, "docx")
            ext == "pptx" -> office(ctx, uri, name, "pptx")
            ext == "xlsx" -> office(ctx, uri, name, "xlsx")
            mime.startsWith("text/") || ext in TEXT_EXT || mime == "application/json" || mime == "application/xml" ->
                plain(ctx, uri, name)
            else -> try {
                plain(ctx, uri, name)
            } catch (e: IOException) {
                throw IOException("Format file belum didukung: $name")
            }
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

    // ---------- gambar ----------
    private fun image(ctx: Context, uri: Uri, name: String): AiAttachment {
        val bmp = decodeImage(ctx, uri) ?: throw IOException("Gambar tidak bisa dibaca: $name")
        return AiAttachment(name, listOf(toB64(bmp)), null, null, thumb(bmp))
    }

    private fun decodeImage(ctx: Context, uri: Uri): Bitmap? {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_IMG_DIM) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val orient = runCatching {
            cr.openInputStream(uri)?.use {
                android.media.ExifInterface(it).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL
                )
            }
        }.getOrNull() ?: android.media.ExifInterface.ORIENTATION_NORMAL
        val m = Matrix()
        when (orient) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
        }
        val big = maxOf(bmp.width, bmp.height)
        if (big > MAX_IMG_DIM) {
            val k = MAX_IMG_DIM.toFloat() / big
            m.postScale(k, k)
        }
        if (!m.isIdentity) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        return bmp
    }

    private fun toB64(bmp: Bitmap): String {
        // PNG transparan jadi hitam saat dijadikan JPEG, jadi alas putih dulu
        val flat = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
        Canvas(flat).apply { drawColor(Color.WHITE); drawBitmap(bmp, 0f, 0f, null) }
        val bos = ByteArrayOutputStream()
        flat.compress(Bitmap.CompressFormat.JPEG, 85, bos)
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    private fun thumb(bmp: Bitmap): Bitmap {
        val k = 360f / maxOf(bmp.width, bmp.height)
        return if (k >= 1f) bmp else Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true)
    }

    // ---------- PDF: halaman awal dirender jadi gambar ----------
    private fun pdf(ctx: Context, uri: Uri, name: String): AiAttachment {
        val tmp = copyToCache(ctx, uri, "pdf")
        return try {
            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { r ->
                    val total = r.pageCount
                    if (total == 0) throw IOException("PDF kosong: $name")
                    val n = minOf(total, MAX_PDF_PAGES)
                    val imgs = ArrayList<String>()
                    var first: Bitmap? = null
                    for (i in 0 until n) {
                        r.openPage(i).use { pg ->
                            val k = 1000f / pg.width
                            val bmp = Bitmap.createBitmap(1000, (pg.height * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(Color.WHITE)
                            pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            imgs.add(toB64(bmp))
                            if (first == null) first = thumb(bmp)
                        }
                    }
                    val note = "[PDF \"$name\": $n halaman pertama dari $total dikirim sebagai gambar]"
                    AiAttachment(name, imgs, null, note, first)
                }
            }
        } catch (e: SecurityException) {
            throw IOException("PDF terkunci/tidak bisa dibuka: $name")
        } finally {
            tmp.delete()
        }
    }

    // ---------- teks biasa ----------
    private fun plain(ctx: Context, uri: Uri, name: String): AiAttachment {
        val bytes = readLimited(ctx, uri)
        val head = bytes.take(2000)
        if (head.count { it.toInt() == 0 } > 0) throw IOException("Format file belum didukung: $name")
        return AiAttachment(name, emptyList(), clip(String(bytes, Charsets.UTF_8)), null, null)
    }

    // ---------- docx / pptx / xlsx ----------
    private fun office(ctx: Context, uri: Uri, name: String, kind: String): AiAttachment {
        val tmp = copyToCache(ctx, uri, kind)
        try {
            val parts = HashMap<String, String>()
            ZipInputStream(tmp.inputStream().buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val n = e.name
                    val want = when (kind) {
                        "docx" -> n == "word/document.xml"
                        "pptx" -> n.startsWith("ppt/slides/slide") && n.endsWith(".xml")
                        else -> n == "xl/sharedStrings.xml" || (n.startsWith("xl/worksheets/sheet") && n.endsWith(".xml"))
                    }
                    if (want) parts[n] = String(z.readBytes(), Charsets.UTF_8)
                }
            }
            val text = when (kind) {
                "docx" -> docxText(parts["word/document.xml"] ?: "")
                "pptx" -> pptxText(parts)
                else -> xlsxText(parts)
            }.trim()
            if (text.isEmpty()) throw IOException("Tidak ada teks yang terbaca di $name")
            return AiAttachment(name, emptyList(), clip(text), null, null)
        } finally {
            tmp.delete()
        }
    }

    private fun unxml(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&amp;", "&")

    private fun docxText(xml: String): String {
        val s = xml.replace("</w:p>", "\n").replace(Regex("<w:tab\\s*/>"), "\t").replace(Regex("<w:br[^>]*/>"), "\n")
        return unxml(s.replace(Regex("<[^>]+>"), "")).replace(Regex("\n{3,}"), "\n\n")
    }

    private fun pptxText(parts: Map<String, String>): String {
        val sb = StringBuilder()
        val slides = parts.keys.sortedBy { Regex("(\\d+)\\.xml$").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0 }
        for ((i, k) in slides.withIndex()) {
            sb.append("--- Slide ${i + 1} ---\n")
            val xml = parts.getValue(k).replace("</a:p>", "\n")
            sb.append(unxml(Regex("<a:t>(.*?)</a:t>|\n", RegexOption.DOT_MATCHES_ALL).findAll(xml)
                .joinToString("") { if (it.value == "\n") "\n" else it.groupValues[1] })).append('\n')
        }
        return sb.toString()
    }

    private fun xlsxText(parts: Map<String, String>): String {
        val shared = ArrayList<String>()
        parts["xl/sharedStrings.xml"]?.let { xml ->
            for (si in Regex("<si>(.*?)</si>", RegexOption.DOT_MATCHES_ALL).findAll(xml)) {
                shared.add(unxml(Regex("<t[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL).findAll(si.groupValues[1])
                    .joinToString("") { it.groupValues[1] }))
            }
        }
        val sb = StringBuilder()
        val sheets = parts.keys.filter { it.startsWith("xl/worksheets/") }
            .sortedBy { Regex("(\\d+)\\.xml$").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0 }
        for ((i, k) in sheets.withIndex()) {
            sb.append("--- Sheet ${i + 1} ---\n")
            for (row in Regex("<row\\b[^>]*>(.*?)</row>", RegexOption.DOT_MATCHES_ALL).findAll(parts.getValue(k))) {
                val cells = ArrayList<String>()
                for (c in Regex("<c\\b([^>]*?)(?:/>|>(.*?)</c>)", RegexOption.DOT_MATCHES_ALL).findAll(row.groupValues[1])) {
                    val attrs = c.groupValues[1]
                    val body = c.groupValues[2]
                    val v = Regex("<v>(.*?)</v>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1) ?: ""
                    cells.add(
                        when {
                            attrs.contains("t=\"s\"") -> shared.getOrElse(v.toIntOrNull() ?: -1) { "" }
                            attrs.contains("t=\"inlineStr\"") ->
                                unxml(Regex("<t[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1) ?: "")
                            else -> unxml(v)
                        }
                    )
                }
                if (cells.any { it.isNotEmpty() }) sb.append(cells.joinToString("\t")).append('\n')
            }
            if (sb.length > MAX_TEXT_CHARS) break
        }
        return sb.toString()
    }

    // ---------- util ----------
    private fun clip(s: String): String =
        if (s.length > MAX_TEXT_CHARS) s.take(MAX_TEXT_CHARS) + "\n…(dipotong, file terlalu panjang)" else s

    private fun readLimited(ctx: Context, uri: Uri): ByteArray {
        val ins = ctx.contentResolver.openInputStream(uri) ?: throw IOException("File tidak bisa dibuka")
        ins.use {
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = it.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_FILE_BYTES) throw IOException("File terlalu besar (maks 25 MB)")
                bos.write(buf, 0, n)
            }
            return bos.toByteArray()
        }
    }

    private fun copyToCache(ctx: Context, uri: Uri, ext: String): File {
        val dir = File(ctx.cacheDir, "ai").apply { mkdirs() }
        val f = File(dir, "tmp_${System.nanoTime()}.$ext")
        f.writeBytes(readLimited(ctx, uri))
        return f
    }
}
