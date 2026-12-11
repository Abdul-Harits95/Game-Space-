package com.gamepanel.app

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Mesin chat untuk tombol AI: ChatGPT, Claude, Gemini, Groq, atau OpenRouter lewat API resmi.
 * Penyedia, API key, dan model diisi di aplikasi (Pengaturan AI) dan disimpan di penyimpanan pribadi aplikasi.
 */
object AiClient {
    const val OPENAI = "openai"
    const val ANTHROPIC = "anthropic"
    const val GEMINI = "gemini"
    const val GROQ = "groq"
    const val OPENROUTER = "openrouter"

    /** Urutan sama dengan daftar di dialog Pengaturan AI. */
    val PROVIDERS = listOf(OPENAI, ANTHROPIC, GEMINI, GROQ, OPENROUTER)
    val NAMES = listOf("OpenAI (ChatGPT)", "Anthropic (Claude)", "Google (Gemini)", "Groq", "OpenRouter")
    private val SHORT = mapOf(OPENAI to "ChatGPT", ANTHROPIC to "Claude", GEMINI to "Gemini", GROQ to "Groq", OPENROUTER to "OpenRouter")
    private val DEFAULT_MODEL = mapOf(
        OPENAI to "gpt-4o-mini",
        ANTHROPIC to "claude-haiku-5-5",
        GEMINI to "gemini-2.5-flash",
        GROQ to "llama-3.3-70b-versatile",
        OPENROUTER to "openrouter/auto"
    )
    // Gemini, Groq, dan OpenRouter memakai format OpenAI (chat/completions).
    private val OPENAI_URL = mapOf(
        OPENAI to "https://api.openai.com/v1/chat/completions",
        GEMINI to "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
        GROQ to "https://api.groq.com/openai/v1/chat/completions",
        OPENROUTER to "https://openrouter.ai/api/v1/chat/completions"
    )

    class Config(val provider: String, val key: String, val model: String)

    /** Satu pesan percakapan; [images] berisi gambar JPEG base64 yang dilampirkan. */
    class Msg(val role: String, val text: String, val images: List<String> = emptyList())

    private const val MAX_IMAGES = 5
    private const val GROQ_VISION = "meta-llama/llama-4-scout-17b-16e-instruct"

    /** Batasi jumlah gambar yang ikut terkirim: yang terbaru dipertahankan. */
    private fun imagesPerMessage(history: List<Msg>): List<List<String>> {
        var left = MAX_IMAGES
        val out = ArrayList<List<String>>()
        for (m in history.asReversed()) {
            val keep = m.images.take(left)
            left -= keep.size
            out.add(keep)
        }
        return out.asReversed()
    }

    private const val SYSTEM =
        "Kamu adalah asisten AI di panel cepat HP Android. Jawab singkat, jelas, dan dalam bahasa yang dipakai pengguna. " +
            "Layar kecil: hindari tabel dan judul besar; boleh pakai **tebal** dan daftar dengan tanda -."

    fun defaultModel(provider: String) = DEFAULT_MODEL[provider] ?: DEFAULT_MODEL.getValue(OPENAI)

    fun keyPref(provider: String) = "ai_key_$provider"
    fun modelPref(provider: String) = "ai_model_$provider"

    /** Key & model disimpan per penyedia. Data lama (ai_key / ai_model) dipakai untuk penyedia yang aktif saat itu. */
    fun savedKey(prefs: SharedPreferences, provider: String): String {
        val v = prefs.getString(keyPref(provider), null)
        if (v != null) return v
        return if (currentProvider(prefs) == provider) prefs.getString("ai_key", "") ?: "" else ""
    }

    fun savedModel(prefs: SharedPreferences, provider: String): String {
        val v = prefs.getString(modelPref(provider), null)
        if (v != null) return v
        return if (currentProvider(prefs) == provider) prefs.getString("ai_model", "") ?: "" else ""
    }

    fun currentProvider(prefs: SharedPreferences): String {
        val p = prefs.getString("ai_provider", OPENAI) ?: OPENAI
        return if (p in PROVIDERS) p else OPENAI
    }

    fun config(prefs: SharedPreferences): Config {
        val p = currentProvider(prefs)
        val m = savedModel(prefs, p).trim().ifEmpty { defaultModel(p) }
        return Config(p, savedKey(prefs, p).trim(), m)
    }

    fun label(cfg: Config) = (SHORT[cfg.provider] ?: "AI") + " · " + cfg.model

    /** Kirim riwayat percakapan dan kembalikan jawabannya. Memblokir thread, jangan panggil dari thread utama. */
    fun chat(cfg: Config, history: List<Msg>): String {
        if (cfg.key.isEmpty()) throw IOException("API key belum diisi")
        return try {
            if (cfg.provider == ANTHROPIC) claude(cfg, history) else gpt(cfg, history)
        } catch (e: java.net.UnknownHostException) {
            throw IOException("Tidak ada koneksi internet")
        } catch (e: java.net.SocketTimeoutException) {
            throw IOException("Waktu habis, coba lagi")
        }
    }

    private fun gpt(cfg: Config, history: List<Msg>): String {
        val imgs = imagesPerMessage(history)
        val hasImages = imgs.any { it.isNotEmpty() }
        val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", SYSTEM))
        for ((i, m) in history.withIndex()) {
            val content: Any = if (imgs[i].isEmpty()) m.text else JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", m.text))
                for (b64 in imgs[i]) put(
                    JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64"))
                )
            }
            msgs.put(JSONObject().put("role", m.role).put("content", content))
        }
        // model bawaan Groq tidak bisa membaca gambar
        val model = if (hasImages && cfg.provider == GROQ && cfg.model == DEFAULT_MODEL[GROQ]) GROQ_VISION else cfg.model
        val body = JSONObject().put("model", model).put("messages", msgs).toString()
        val url = OPENAI_URL[cfg.provider] ?: OPENAI_URL.getValue(OPENAI)
        val res = JSONObject(post(url, mapOf("Authorization" to "Bearer ${cfg.key}"), body))
        return res.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content").trim()
            .ifEmpty { "(jawaban kosong)" }
    }

    private fun claude(cfg: Config, history: List<Msg>): String {
        val imgs = imagesPerMessage(history)
        val msgs = JSONArray()
        for ((i, m) in history.withIndex()) {
            val content: Any = if (imgs[i].isEmpty()) m.text else JSONArray().apply {
                for (b64 in imgs[i]) put(
                    JSONObject().put("type", "image").put(
                        "source", JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", b64)
                    )
                )
                put(JSONObject().put("type", "text").put("text", m.text))
            }
            msgs.put(JSONObject().put("role", m.role).put("content", content))
        }
        val body = JSONObject().put("model", cfg.model).put("max_tokens", 2048).put("system", SYSTEM)
            .put("messages", msgs).toString()
        val res = JSONObject(
            post(
                "https://api.anthropic.com/v1/messages",
                mapOf("x-api-key" to cfg.key, "anthropic-version" to "2023-06-01"),
                body
            )
        )
        val parts = res.getJSONArray("content")
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (p.optString("type") == "text") sb.append(p.optString("text"))
        }
        return sb.toString().trim().ifEmpty { "(jawaban kosong)" }
    }

    private fun post(url: String, headers: Map<String, String>, body: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 90000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IOException("HTTP $code: " + errorMessage(text))
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun errorMessage(text: String): String = try {
        val e = JSONObject(text).opt("error")
        when (e) {
            is JSONObject -> e.optString("message", text)
            is String -> e
            else -> text
        }.take(200)
    } catch (ex: Exception) { text.take(200) }
}
