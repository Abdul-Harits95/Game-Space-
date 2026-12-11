package com.gamepanel.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Jendela chat AI dengan tampilan gelap bergaya Asistive touch MOD. Jawaban datang dari ChatGPT, Claude, Gemini,
 * Groq, atau OpenRouter (lihat [AiClient]). Mendukung lampiran foto/kamera/dokumen dan input suara.
 * Riwayat percakapan disimpan di memori selama layanan berjalan.
 *
 * Pemilih foto/file, kamera, dan izin mikrofon dijalankan lewat [onPick] (jendela ini disembunyikan sementara
 * dan dibuka lagi oleh layanan setelah [AiPickActivity] selesai).
 */
class AiChat(
    ctx: Context,
    private val prefs: SharedPreferences,
    private val onPick: (String) -> Unit,
    private val onClose: () -> Unit
) : LinearLayout(ctx) {

    private companion object {
        val TEXT = Color.parseColor("#F2F2F7")
        val MUTED = Color.parseColor("#8E8E93")
        val BLUE = Color.parseColor("#0A84FF")
        val GRAY = Color.parseColor("#3A3A3C")
        val RED = Color.parseColor("#FF453A")
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        const val MAX_HISTORY = 20
        const val MAX_ATT = 4
    }

    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).roundToInt()

    private val history = ArrayList<AiClient.Msg>()
    private val pending = ArrayList<AiAttachment>()
    private val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false }
    private val input = EditText(ctx)
    private val sub = TextView(ctx)
    private val strip = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    private val stripScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; visibility = View.GONE }
    private val menu = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
    private val plus = TextView(ctx)
    private val mic = TextView(ctx)
    private var busy = false

    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var micBase = ""
    private var micAfterShow = false

    private fun shape(fill: Int, r: Int, stroke: Int = Color.TRANSPARENT, sw: Int = 0) = GradientDrawable().apply {
        setColor(fill); cornerRadius = r.toFloat(); if (sw > 0) setStroke(sw, stroke)
    }

    private fun circle(fill: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }

    private fun round(v: View, r: Int) {
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, o: Outline) { o.setRoundRect(0, 0, view.width, view.height, r.toFloat()) }
        }
        v.clipToOutline = true
    }

    private fun toast(s: String) = Toast.makeText(context.applicationContext, s, Toast.LENGTH_SHORT).show()

    init {
        AiBridge.sink = this
        orientation = LinearLayout.VERTICAL
        background = shape(Color.argb(244, 30, 30, 34), dp(26), Color.argb(40, 255, 255, 255), dp(1))
        setPadding(dp(12), dp(10), dp(12), dp(10))

        // kepala: judul + model, tombol Baru dan tutup
        val head = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        val titles = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply {
                text = "AI"; setTextColor(TEXT); textSize = 17f; typeface = Typeface.DEFAULT_BOLD
            })
            sub.apply { setTextColor(MUTED); textSize = 11f; maxLines = 1 }
            addView(sub)
        }
        head.addView(titles, LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(TextView(ctx).apply {
            text = "Baru"; setTextColor(BLUE); textSize = 14f
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { clearChat() }
        })
        head.addView(TextView(ctx).apply {
            text = "✕"; setTextColor(MUTED); textSize = 18f
            setPadding(dp(10), dp(4), dp(4), dp(4))
            setOnClickListener { onClose() }
        })
        addView(head, LinearLayout.LayoutParams(MATCH, WRAP))

        scroll.addView(list, ViewGroup.LayoutParams(MATCH, WRAP))
        addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dp(6); bottomMargin = dp(8) })

        // lampiran yang menunggu dikirim
        stripScroll.addView(strip, ViewGroup.LayoutParams(WRAP, WRAP))
        addView(stripScroll, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(6) })

        // menu lampiran: Kamera, Foto, File
        fun item(label: String, mode: String) = TextView(ctx).apply {
            text = label; setTextColor(TEXT); textSize = 13f
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = shape(Color.argb(60, 255, 255, 255), dp(16))
            setOnClickListener { pickWith(mode) }
        }
        val gap = LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(8) }
        menu.addView(item("📷  Kamera", AiPickActivity.MODE_CAMERA), gap)
        menu.addView(item("🖼  Foto", AiPickActivity.MODE_PHOTO), gap)
        menu.addView(item("📄  File", AiPickActivity.MODE_FILE), gap)
        addView(menu, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(6) })

        // baris ketik: + [kolom ketik] mikrofon kirim
        val row = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        plus.apply {
            text = "+"; setTextColor(TEXT); textSize = 22f; gravity = Gravity.CENTER
            background = circle(Color.argb(60, 255, 255, 255))
            setOnClickListener { toggleMenu() }
        }
        row.addView(plus, LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(6) })

        input.apply {
            hint = "Tanya sesuatu…"
            setHintTextColor(MUTED); setTextColor(TEXT); textSize = 14.5f
            background = shape(Color.argb(60, 255, 255, 255), dp(20))
            setPadding(dp(14), dp(9), dp(14), dp(9))
            maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_SEND) { send(); true } else false
            }
        }
        row.addView(input, LinearLayout.LayoutParams(0, WRAP, 1f))

        mic.apply {
            text = "🎙"; textSize = 17f; gravity = Gravity.CENTER
            background = circle(Color.argb(60, 255, 255, 255))
            setOnClickListener { toggleMic() }
        }
        row.addView(mic, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(6) })

        row.addView(TextView(ctx).apply {
            text = "↑"; setTextColor(Color.WHITE); textSize = 20f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = circle(BLUE)
            setOnClickListener { send() }
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(6) })
        addView(row, LinearLayout.LayoutParams(MATCH, WRAP))

        addBubble("Halo! Tanyakan apa saja. Kamu juga bisa melampirkan foto atau dokumen lewat tombol +.", false)
    }

    /** Dipanggil setiap jendela ini ditampilkan. */
    fun onShow() {
        sub.text = AiClient.label(AiClient.config(prefs))
        if (micAfterShow) {
            micAfterShow = false
            postDelayed({ startMic() }, 300)
            return
        }
        input.requestFocus()
        postDelayed({
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }, 200)
    }

    /** Dipanggil setiap jendela ini disembunyikan. */
    fun onHide() {
        releaseMic()
        menu.visibility = View.GONE
        plus.text = "+"
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_UP) onClose()
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    // ---------- lampiran ----------
    private fun toggleMenu() {
        val show = menu.visibility != View.VISIBLE
        menu.visibility = if (show) View.VISIBLE else View.GONE
        plus.text = if (show) "×" else "+"
    }

    private fun pickWith(mode: String) {
        menu.visibility = View.GONE
        plus.text = "+"
        if (pending.size >= MAX_ATT) { toast("Maksimal $MAX_ATT lampiran"); return }
        releaseMic()
        onPick(mode)
    }

    /** Dipanggil [AiPickActivity] setelah foto/file selesai dibaca. */
    fun addAttachment(a: AiAttachment) {
        if (pending.size >= MAX_ATT) return
        pending.add(a)
        refreshStrip()
    }

    private fun refreshStrip() {
        strip.removeAllViews()
        stripScroll.visibility = if (pending.isEmpty()) View.GONE else View.VISIBLE
        for (a in pending) {
            val chip = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = shape(Color.argb(60, 255, 255, 255), dp(14))
                setPadding(dp(5), dp(4), dp(4), dp(4))
            }
            if (a.thumb != null) {
                val iv = ImageView(context).apply { setImageBitmap(a.thumb); scaleType = ImageView.ScaleType.CENTER_CROP }
                round(iv, dp(9))
                chip.addView(iv, LinearLayout.LayoutParams(dp(36), dp(36)))
            } else {
                chip.addView(TextView(context).apply { text = "📄"; textSize = 18f; setPadding(dp(4), 0, 0, 0) })
            }
            chip.addView(TextView(context).apply {
                text = a.name; setTextColor(TEXT); textSize = 12f
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = dp(110)
                setPadding(dp(6), 0, dp(6), 0)
            })
            chip.addView(TextView(context).apply {
                text = "✕"; setTextColor(MUTED); textSize = 14f
                setPadding(dp(6), dp(4), dp(6), dp(4))
                setOnClickListener { pending.remove(a); refreshStrip() }
            })
            strip.addView(chip, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(6) })
        }
    }

    // ---------- suara ----------
    /** Hasil permintaan izin mikrofon dari [AiPickActivity]. */
    fun micPermissionResult(granted: Boolean) {
        if (granted) micAfterShow = true else toast("Izin mikrofon ditolak")
    }

    private fun setListening(on: Boolean) {
        listening = on
        mic.text = if (on) "■" else "🎙"
        mic.setTextColor(Color.WHITE)
        mic.background = circle(if (on) RED else Color.argb(60, 255, 255, 255))
    }

    private fun toggleMic() {
        if (listening) recognizer?.stopListening() else startMic()
    }

    private fun showSpeech(t: String) {
        val base = if (micBase.isEmpty()) "" else "$micBase "
        input.setText(base + t)
        input.setSelection(input.text.length)
    }

    private fun startMic() {
        if (listening || busy) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onPick(AiPickActivity.MODE_MIC)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            toast("Pengenalan suara tidak tersedia di HP ini")
            return
        }
        val r = try { SpeechRecognizer.createSpeechRecognizer(context) } catch (e: Exception) {
            toast("Pengenalan suara gagal dibuka"); return
        }
        recognizer = r
        micBase = input.text.toString().trimEnd()
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { showSpeech(it) }
            }
            override fun onResults(results: Bundle?) {
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { showSpeech(it) }
                releaseMic()
            }
            override fun onError(error: Int) {
                releaseMic()
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> toast("Suara tidak terdengar")
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> toast("Pengenal suara sedang sibuk, coba lagi")
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> onPick(AiPickActivity.MODE_MIC)
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> toast("Pengenalan suara butuh internet")
                    else -> toast("Pengenalan suara gagal (kode $error)")
                }
            }
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        setListening(true)
        r.startListening(i)
    }

    private fun releaseMic() {
        val r = recognizer
        recognizer = null
        if (r != null) runCatching { r.cancel(); r.destroy() }
        if (listening) setListening(false)
    }

    // ---------- chat ----------
    private fun clearChat() {
        if (busy) return
        releaseMic()
        history.clear()
        pending.clear()
        refreshStrip()
        list.removeAllViews()
        addBubble("Percakapan baru. Tanyakan apa saja.", false)
    }

    private fun bubbleParams(mine: Boolean) = LinearLayout.LayoutParams(WRAP, WRAP).apply {
        gravity = if (mine) Gravity.END else Gravity.START
        topMargin = dp(4); bottomMargin = dp(4)
    }

    private fun addBubble(text: CharSequence, mine: Boolean): TextView {
        val tv = TextView(context).apply {
            this.text = text
            setTextColor(if (mine) Color.WHITE else TEXT)
            textSize = 14f
            maxWidth = dp(300)
            setTextIsSelectable(true)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = shape(if (mine) BLUE else GRAY, dp(16))
        }
        list.addView(tv, bubbleParams(mine))
        scrollDown()
        return tv
    }

    /** Gelembung pengguna: foto/PDF sebagai gambar kecil, dokumen sebagai nama file, lalu teksnya. */
    private fun addUserBubble(text: String, atts: List<AiAttachment>) {
        if (atts.isEmpty()) { addBubble(text, true); return }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(BLUE, dp(16))
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        for (a in atts) {
            if (a.thumb != null) {
                val iv = ImageView(context).apply { setImageBitmap(a.thumb); scaleType = ImageView.ScaleType.CENTER_CROP }
                round(iv, dp(10))
                box.addView(iv, LinearLayout.LayoutParams(dp(160), dp(110)).apply { bottomMargin = dp(4) })
            } else {
                box.addView(TextView(context).apply {
                    this.text = "📄 ${a.name}"; setTextColor(Color.WHITE); textSize = 13f
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = dp(220)
                    setPadding(dp(4), dp(2), dp(4), dp(4))
                })
            }
        }
        if (text.isNotEmpty()) {
            box.addView(TextView(context).apply {
                this.text = text; setTextColor(Color.WHITE); textSize = 14f; maxWidth = dp(280)
                setTextIsSelectable(true)
                setPadding(dp(4), dp(2), dp(4), dp(2))
            })
        }
        list.addView(box, bubbleParams(true))
        scrollDown()
    }

    private fun scrollDown() { scroll.post { scroll.fullScroll(View.FOCUS_DOWN) } }

    private fun send() {
        val text = input.text.toString().trim()
        if ((text.isEmpty() && pending.isEmpty()) || busy) return
        val cfg = AiClient.config(prefs)
        if (cfg.key.isEmpty()) {
            addBubble("API key belum diisi. Buka aplikasi Asistive touch MOD, lalu menu Pengaturan AI.", false)
            return
        }
        releaseMic()
        menu.visibility = View.GONE
        plus.text = "+"
        val atts = pending.toList()
        pending.clear()
        refreshStrip()
        input.setText("")
        addUserBubble(text, atts)

        // isi dokumen disisipkan sebagai teks; gambar dan halaman PDF dikirim sebagai gambar
        val sb = StringBuilder()
        for (a in atts) {
            a.note?.let { sb.append(it).append("\n\n") }
            a.text?.let { sb.append("[File: ${a.name}]\n").append(it).append("\n[Akhir file]\n\n") }
        }
        val ask = text.ifEmpty { "Jelaskan atau rangkum lampiran ini." }
        val prompt = sb.append(ask).toString()
        val images = atts.flatMap { it.images }

        history.add(AiClient.Msg("user", prompt, images))
        while (history.size > MAX_HISTORY) history.removeAt(0)
        val pendingBubble = addBubble("…", false)
        busy = true
        val snapshot = history.toList()
        Thread {
            var ok = true
            val reply = try {
                AiClient.chat(cfg, snapshot)
            } catch (e: Exception) {
                ok = false
                e.message ?: e.javaClass.simpleName
            }
            post {
                busy = false
                pendingBubble.text = if (ok) Md.render(reply, d) else reply
                if (ok) {
                    history.add(AiClient.Msg("assistant", reply))
                } else if (history.isNotEmpty()) {
                    history.removeAt(history.size - 1) // buang pertanyaan yang gagal agar urutan peran tetap benar
                }
                scrollDown()
            }
        }.start()
    }
}
