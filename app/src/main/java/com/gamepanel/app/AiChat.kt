package com.gamepanel.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Jendela chat AI dengan tampilan gelap bergaya Asistive touch MOD. Jawaban datang dari ChatGPT atau Claude
 * (lihat [AiClient]). Riwayat percakapan disimpan di memori selama layanan berjalan.
 */
class AiChat(
    ctx: Context,
    private val prefs: SharedPreferences,
    private val onClose: () -> Unit
) : LinearLayout(ctx) {

    private companion object {
        val TEXT = Color.parseColor("#F2F2F7")
        val MUTED = Color.parseColor("#8E8E93")
        val BLUE = Color.parseColor("#0A84FF")
        val GRAY = Color.parseColor("#3A3A3C")
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        const val MAX_HISTORY = 20
    }

    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).roundToInt()

    private val history = ArrayList<Pair<String, String>>()
    private val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false }
    private val input = EditText(ctx)
    private val sub = TextView(ctx)
    private var busy = false

    private fun shape(fill: Int, r: Int, stroke: Int = Color.TRANSPARENT, sw: Int = 0) = GradientDrawable().apply {
        setColor(fill); cornerRadius = r.toFloat(); if (sw > 0) setStroke(sw, stroke)
    }

    init {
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

        // kolom ketik + tombol kirim
        val row = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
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
        row.addView(TextView(ctx).apply {
            text = "↑"; setTextColor(Color.WHITE); textSize = 20f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(BLUE) }
            setOnClickListener { send() }
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(8) })
        addView(row, LinearLayout.LayoutParams(MATCH, WRAP))

        addBubble("Halo! Tanyakan apa saja.", false)
    }

    /** Dipanggil setiap jendela ini ditampilkan. */
    fun onShow() {
        sub.text = AiClient.label(AiClient.config(prefs))
        input.requestFocus()
        postDelayed({
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }, 200)
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_UP) onClose()
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    private fun clearChat() {
        if (busy) return
        history.clear()
        list.removeAllViews()
        addBubble("Percakapan baru. Tanyakan apa saja.", false)
    }

    private fun addBubble(text: String, mine: Boolean): TextView {
        val tv = TextView(context).apply {
            this.text = text
            setTextColor(if (mine) Color.WHITE else TEXT)
            textSize = 14f
            maxWidth = dp(300)
            setTextIsSelectable(true)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = shape(if (mine) BLUE else GRAY, dp(16))
        }
        list.addView(tv, LinearLayout.LayoutParams(WRAP, WRAP).apply {
            gravity = if (mine) Gravity.END else Gravity.START
            topMargin = dp(4); bottomMargin = dp(4)
        })
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return tv
    }

    private fun send() {
        val text = input.text.toString().trim()
        if (text.isEmpty() || busy) return
        input.setText("")
        addBubble(text, true)
        val cfg = AiClient.config(prefs)
        if (cfg.key.isEmpty()) {
            addBubble("API key belum diisi. Buka aplikasi Asistive touch MOD, lalu menu Pengaturan AI.", false)
            return
        }
        history.add("user" to text)
        while (history.size > MAX_HISTORY) history.removeAt(0)
        val pending = addBubble("…", false)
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
                pending.text = reply
                if (ok) {
                    history.add("assistant" to reply)
                } else if (history.isNotEmpty()) {
                    history.removeAt(history.size - 1) // buang pertanyaan yang gagal agar urutan peran tetap benar
                }
                scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            }
        }.start()
    }
}
