package com.gamepanel.app

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer

/**
 * Menggabung beberapa mp4 hasil screenrecord (codec dan ukuran sama) menjadi satu file
 * tanpa re-encode. screenrecord membatasi satu file maksimal 180 detik, jadi rekaman panjang
 * direkam berurutan dalam potongan lalu disambung di sini.
 */
object VideoJoin {
    private const val FRAME_US = 33_333L
    /** Batas aman MP4 dengan offset 32-bit (4 GB); lewat dari ini penulisan dihentikan agar file tidak rusak. */
    private const val MAX_BYTES = 3_900_000_000L
    private const val BUF_BYTES = 8 * 1024 * 1024

    private fun videoTrack(ex: MediaExtractor): Int {
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/")) return i
        }
        return -1
    }

    /** Lebar x tinggi video, atau null kalau file rusak / tidak punya trek video. */
    fun size(f: File): Pair<Int, Int>? {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(f.absolutePath)
            val t = videoTrack(ex)
            if (t < 0) return null
            val fmt = ex.getTrackFormat(t)
            return Pair(fmt.getInteger(MediaFormat.KEY_WIDTH), fmt.getInteger(MediaFormat.KEY_HEIGHT))
        } catch (e: Exception) {
            return null
        } finally {
            ex.release()
        }
    }

    /**
     * Gabungkan [files] (urut) ke [out]. Mengembalikan true kalau ada video yang berhasil ditulis.
     * Tiap file sumber dihapus begitu selesai dibaca supaya penyimpanan tidak terpakai dua kali lipat.
     */
    fun join(files: List<File>, out: FileDescriptor): Boolean {
        val muxer = MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        try {
            var track = -1
            var offsetUs = 0L
            var total = 0L
            val buf = ByteBuffer.allocate(BUF_BYTES)
            val info = MediaCodec.BufferInfo()
            outer@ for (f in files) {
                val ex = MediaExtractor()
                var last = 0L
                try {
                    ex.setDataSource(f.absolutePath)
                    val vt = videoTrack(ex)
                    if (vt < 0) continue@outer
                    ex.selectTrack(vt)
                    if (!started) {
                        val fmt = ex.getTrackFormat(vt)
                        if (fmt.containsKey(MediaFormat.KEY_ROTATION)) {
                            muxer.setOrientationHint(fmt.getInteger(MediaFormat.KEY_ROTATION))
                        }
                        track = muxer.addTrack(fmt)
                        muxer.start()
                        started = true
                    }
                    var first = -1L
                    while (true) {
                        buf.clear()
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) break@outer
                        val t = ex.sampleTime
                        if (first < 0) first = t
                        last = t - first
                        val flags = if ((ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        info.set(0, n, offsetUs + last, flags)
                        muxer.writeSampleData(track, buf, info)
                        ex.advance()
                    }
                } catch (e: Exception) {
                    // potongan rusak: pakai bagian yang sudah terbaca, lanjut ke potongan berikutnya
                } finally {
                    ex.release()
                }
                offsetUs += last + FRAME_US
                f.delete()
            }
            return started
        } finally {
            if (started) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }
}
