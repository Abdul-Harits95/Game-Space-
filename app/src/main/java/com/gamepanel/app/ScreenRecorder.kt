package com.gamepanel.app

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Sumber suara rekaman. */
enum class RecAudio { DEVICE, MIC, BOTH }

/**
 * Perekam layar: video H.264 dari MediaProjection + audio AAC (suara perangkat, mikrofon, atau campuran),
 * ditulis langsung ke satu file MP4. Video dan audio memakai satu jam yang sama sehingga selalu sinkron.
 */
class ScreenRecorder(
    private val projection: MediaProjection,
    private val out: FileDescriptor,
    private val audio: RecAudio,
    screenW: Int,
    screenH: Int,
    private val dpi: Int,
    private val onProjectionStopped: () -> Unit
) {
    private companion object {
        const val RATE = 44100
        const val FRAMES = 1024
        const val VIDEO_BITRATE = 8_000_000
        const val VIDEO_FPS = 60
    }

    private val reqW = screenW
    private val reqH = screenH

    @Volatile private var stopFlag = false
    @Volatile private var stopped = false

    private val lock = Any()
    private var muxer: MediaMuxer? = null
    private var vTrack = -1
    private var aTrack = -1
    private var muxStarted = false
    private var hasAudio = true
    private var baseUs = -1L
    private var audioShift = 0L
    private var lastV = 0L
    private var lastA = -1L
    private var gotVideo = false
    @Volatile private var audioT0Us = -1L

    private class Chunk(val data: ByteArray, val ptsUs: Long, val flags: Int)
    private val pendingAudio = ArrayList<Chunk>()

    private var venc: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var display: VirtualDisplay? = null
    private var aenc: MediaCodec? = null
    private var devRec: AudioRecord? = null
    private var micRec: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var videoThread: Thread? = null
    private var audioThread: Thread? = null

    // ---------------- mulai ----------------
    fun start() {
        try {
            muxer = MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val size = setupVideo()
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { if (!stopped) onProjectionStopped() }
            }, Handler(Looper.getMainLooper()))
            display = projection.createVirtualDisplay(
                "AsistiveTouchRec", size.first, size.second, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, inputSurface, null, null
            )
            setupAudio()
            videoThread = Thread({ videoLoop() }, "rec-video").also { it.start() }
            audioThread = Thread({ audioLoop() }, "rec-audio").also { it.start() }
        } catch (e: Exception) {
            stopped = true
            stopFlag = true
            cleanup()
            throw e
        }
    }

    // Coba ukuran genap dulu, lalu kelipatan 16 kalau encoder menolak.
    private fun setupVideo(): Pair<Int, Int> {
        val candidates = listOf(
            Pair(reqW and 1.inv(), reqH and 1.inv()),
            Pair(reqW and 15.inv(), reqH and 15.inv())
        )
        var err: Exception? = null
        for ((w, h) in candidates) {
            if (w <= 0 || h <= 0) continue
            var enc: MediaCodec? = null
            try {
                val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE)
                    setInteger(MediaFormat.KEY_FRAME_RATE, VIDEO_FPS)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    // layar diam tetap menghasilkan frame supaya durasi video sama dengan audio
                    setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 500_000L)
                }
                enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                inputSurface = enc.createInputSurface()
                enc.start()
                venc = enc
                return Pair(w, h)
            } catch (e: Exception) {
                err = e
                runCatching { enc?.release() }
                inputSurface = null
            }
        }
        throw err ?: IllegalStateException("Encoder video tidak tersedia")
    }

    private fun setupAudio() {
        val devNeeded = audio != RecAudio.MIC
        val micNeeded = audio != RecAudio.DEVICE
        if (devNeeded && Build.VERSION.SDK_INT < 29) throw UnsupportedOperationException("Audio perangkat butuh Android 10+")

        val stereo = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val mono = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()

        if (devNeeded) devRec = buildDeviceRecord(stereo)
        if (micNeeded) {
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            micRec = AudioRecord.Builder()
                // VOICE_COMMUNICATION + peredam gema: suara speaker perangkat yang bocor ke mikrofon ditekan
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(mono)
                .setBufferSizeInBytes(maxOf(min, FRAMES * 2) * 4)
                .build()
            if (micRec?.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Mikrofon tidak bisa dipakai")
            val sid = micRec!!.audioSessionId
            runCatching { if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(sid)?.also { it.enabled = true } }
            runCatching { if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(sid)?.also { it.enabled = true } }
        }

        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAMES * 4)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()
        aenc = enc
    }

    private fun buildDeviceRecord(fmt: AudioFormat): AudioRecord {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord.Builder()
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(maxOf(min, FRAMES * 4) * 4)
            .setAudioPlaybackCaptureConfig(cfg)
            .build()
        if (rec.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Audio perangkat tidak bisa direkam")
        return rec
    }

    // ---------------- muxer ----------------
    private fun tryStartMuxer() {
        if (muxStarted) return
        val m = muxer ?: return
        if (vTrack >= 0 && (!hasAudio || aTrack >= 0)) {
            m.start()
            muxStarted = true
        }
    }

    private fun onVideoFormat(f: MediaFormat) = synchronized(lock) {
        val m = muxer ?: return@synchronized
        if (vTrack < 0) vTrack = m.addTrack(f)
        tryStartMuxer()
    }

    private fun onAudioFormat(f: MediaFormat) = synchronized(lock) {
        val m = muxer ?: return@synchronized
        if (aTrack < 0) aTrack = m.addTrack(f)
        tryStartMuxer()
    }

    private fun audioFailed() = synchronized(lock) {
        hasAudio = false
        pendingAudio.clear()
        tryStartMuxer()
    }

    private fun writeVideo(buf: ByteBuffer, info: MediaCodec.BufferInfo) = synchronized(lock) {
        val m = muxer ?: return@synchronized
        if (!muxStarted) return@synchronized
        if (baseUs < 0) {
            baseUs = info.presentationTimeUs
            // jam audio dan video biasanya sama (monotonic); kalau jauh berbeda, sejajarkan awalnya
            audioShift = if (audioT0Us >= 0 && abs(baseUs - audioT0Us) > 5_000_000L) baseUs - audioT0Us else 0L
            for (c in pendingAudio) writeAudioNow(m, c)
            pendingAudio.clear()
        }
        var t = info.presentationTimeUs - baseUs
        if (t < lastV) t = lastV
        lastV = t
        info.presentationTimeUs = t
        m.writeSampleData(vTrack, buf, info)
        gotVideo = true
    }

    private fun submitAudio(c: Chunk) = synchronized(lock) {
        val m = muxer ?: return@synchronized
        if (!hasAudio) return@synchronized
        if (!muxStarted || baseUs < 0) pendingAudio.add(c) else writeAudioNow(m, c)
    }

    private fun writeAudioNow(m: MediaMuxer, c: Chunk) {
        var t = c.ptsUs + audioShift - baseUs
        if (t < 0) return // suara sebelum frame video pertama dibuang
        if (t <= lastA) t = lastA + 1
        lastA = t
        val info = MediaCodec.BufferInfo()
        info.set(0, c.data.size, t, c.flags)
        m.writeSampleData(aTrack, ByteBuffer.wrap(c.data), info)
    }

    // ---------------- loop video ----------------
    private fun videoLoop() {
        val enc = venc ?: return
        val info = MediaCodec.BufferInfo()
        var deadline = Long.MAX_VALUE
        while (true) {
            if (stopFlag && deadline == Long.MAX_VALUE) deadline = SystemClock.elapsedRealtime() + 4000
            if (SystemClock.elapsedRealtime() > deadline) break
            val i = try { enc.dequeueOutputBuffer(info, 10_000) } catch (e: Exception) { break }
            when {
                i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onVideoFormat(enc.outputFormat)
                i >= 0 -> {
                    val buf = enc.getOutputBuffer(i)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        try { writeVideo(buf, info) } catch (e: Exception) { }
                    }
                    enc.releaseOutputBuffer(i, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        }
    }

    // ---------------- loop audio ----------------
    private fun readFull(rec: AudioRecord, buf: ShortArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = rec.read(buf, off, buf.size - off, AudioRecord.READ_BLOCKING)
            if (n <= 0) return false
            off += n
        }
        return true
    }

    private fun clip(v: Int): Short = v.coerceIn(-32768, 32767).toShort()

    private fun audioLoop() {
        val enc = aenc ?: return
        val dev = devRec
        val mic = micRec
        val info = MediaCodec.BufferInfo()
        val devBuf = ShortArray(FRAMES * 2)
        val micBuf = ShortArray(FRAMES)
        val mix = ShortArray(FRAMES * 2)
        var total = 0L
        var failed = false
        try {
            dev?.startRecording()
            mic?.startRecording()
            while (!stopFlag) {
                if (dev != null && !readFull(dev, devBuf)) { failed = true; break }
                if (mic != null && !readFull(mic, micBuf)) { failed = true; break }
                when {
                    dev != null && mic != null -> for (i in 0 until FRAMES) {
                        val m = micBuf[i].toInt()
                        mix[2 * i] = clip(devBuf[2 * i] + m)
                        mix[2 * i + 1] = clip(devBuf[2 * i + 1] + m)
                    }
                    dev != null -> System.arraycopy(devBuf, 0, mix, 0, mix.size)
                    else -> for (i in 0 until FRAMES) { mix[2 * i] = micBuf[i]; mix[2 * i + 1] = micBuf[i] }
                }
                if (audioT0Us < 0) audioT0Us = System.nanoTime() / 1000 - FRAMES * 1_000_000L / RATE
                feedAudio(enc, mix, audioT0Us + total * 1_000_000L / RATE, info)
                total += FRAMES
                drainAudio(enc, info)
            }
        } catch (e: Exception) {
            failed = true
        }
        if (failed && !stopFlag) audioFailed()
        runCatching { dev?.stop() }
        runCatching { mic?.stop() }
        // akhiri stream audio dan keluarkan sisa data encoder
        try {
            var idx = enc.dequeueInputBuffer(20_000)
            if (idx >= 0) enc.queueInputBuffer(idx, 0, 0, (if (audioT0Us >= 0) audioT0Us else 0L) + total * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            val end = SystemClock.elapsedRealtime() + 1500
            while (SystemClock.elapsedRealtime() < end) {
                if (drainAudio(enc, info, 10_000)) break
            }
        } catch (e: Exception) { }
    }

    private fun feedAudio(enc: MediaCodec, pcm: ShortArray, ptsUs: Long, info: MediaCodec.BufferInfo) {
        var idx = enc.dequeueInputBuffer(10_000)
        var tries = 0
        while (idx < 0 && tries++ < 20) {
            drainAudio(enc, info)
            idx = enc.dequeueInputBuffer(10_000)
        }
        if (idx < 0) return
        val b = enc.getInputBuffer(idx) ?: return
        b.clear()
        b.order(ByteOrder.nativeOrder())
        b.asShortBuffer().put(pcm)
        enc.queueInputBuffer(idx, 0, pcm.size * 2, ptsUs, 0)
    }

    /** Mengembalikan true kalau akhir stream sudah keluar. */
    private fun drainAudio(enc: MediaCodec, info: MediaCodec.BufferInfo, timeoutUs: Long = 0): Boolean {
        while (true) {
            val i = enc.dequeueOutputBuffer(info, timeoutUs)
            when {
                i == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onAudioFormat(enc.outputFormat)
                i >= 0 -> {
                    val b = enc.getOutputBuffer(i)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (b != null && info.size > 0) {
                        val data = ByteArray(info.size)
                        b.position(info.offset)
                        b.limit(info.offset + info.size)
                        b.get(data)
                        try { submitAudio(Chunk(data, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv())) } catch (e: Exception) { }
                    }
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    enc.releaseOutputBuffer(i, false)
                    if (eos) return true
                }
            }
        }
    }

    // ---------------- berhenti ----------------
    /** Berhenti dan menutup file (blocking, panggil dari thread latar). true kalau videonya valid. */
    fun stop(): Boolean {
        if (stopped) return false
        stopped = true
        stopFlag = true
        runCatching { display?.release() }
        runCatching { venc?.signalEndOfInputStream() }
        runCatching { audioThread?.join(4000) }
        runCatching { videoThread?.join(6000) }
        var ok = false
        synchronized(lock) {
            ok = muxStarted && gotVideo
            try { if (muxStarted) muxer?.stop() } catch (e: Exception) { ok = false }
            runCatching { muxer?.release() }
            muxer = null
        }
        cleanup()
        return ok
    }

    private fun cleanup() {
        runCatching { display?.release() }
        runCatching { venc?.stop() }
        runCatching { venc?.release() }
        runCatching { aenc?.stop() }
        runCatching { aenc?.release() }
        runCatching { devRec?.release() }
        runCatching { aec?.release() }
        runCatching { ns?.release() }
        runCatching { micRec?.release() }
        runCatching { inputSurface?.release() }
        runCatching { projection.stop() }
        synchronized(lock) {
            runCatching { muxer?.release() }
            muxer = null
        }
    }
}
