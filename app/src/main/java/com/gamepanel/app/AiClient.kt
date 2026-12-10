package com.gamepanel.app

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Mesin chat untuk tombol AI: ChatGPT (OpenAI) atau Claude (Anthropic) lewat API resmi.
 * Penyedia, API key, dan model diisi di aplikasi (Pengaturan AI) dan disimpan di penyimpanan pribadi aplikasi.
 */
object AiClient {
    const val OPENAI = "openai"
    const val ANTHROPIC = "anthropic"

    class Config(val provider: String, val key: String, val model: String)

    private const val SYSTEM =
        "Kamu adalah asisten AI di panel cepat HP Android. Jawab singkat, jelas, dan dalam bahasa yang dipakai pengguna."

    fun defaultModel(provider: String) = if (provider == ANTHROPIC) "claude-haiku-5-5" else "gpt-4o-mini"

    fun config(prefs: SharedPreferences): Config {
        val p = if (prefs.getString("ai_provider", OPENAI) == ANTHROPIC) ANTHROPIC else OPENAI
        val m = (prefs.getString("ai_model", "") ?: "").trim().ifEmpty { defaultModel(p) }
        return Config(p, (prefs.getString("ai_key", "") ?: "").trim(), m)
    }

    fun label(cfg: Config) = (if (cfg.provider == ANTHROPIC) "Claude" else "ChatGPT") + " · " + cfg.model

    /** Kirim riwayat percakapan (peran, isi) dan kembalikan jawabannya. Memblokir thread, jangan panggil dari thread utama. */
    fun chat(cfg: Config, history: List<Pair<String, String>>): String {
        if (cfg.key.isEmpty()) throw IOException("API key belum diisi")
        return try {
            if (cfg.provider == ANTHROPIC) claude(cfg, history) else gpt(cfg, history)
        } catch (e: java.net.UnknownHostException) {
            throw IOException("Tidak ada koneksi internet")
        } catch (e: java.net.SocketTimeoutException) {
            throw IOException("Waktu habis, coba lagi")
        }
    }

    private fun gpt(cfg: Config, history: List<Pair<String, String>>): String {
        val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", SYSTEM))
        for ((role, text) in history) msgs.put(JSONObject().put("role", role).put("content", text))
        val body = JSONObject().put("model", cfg.model).put("messages", msgs).toString()
        val res = JSONObject(post("https://api.openai.com/v1/chat/completions", mapOf("Authorization" to "Bearer ${cfg.key}"), body))
        return res.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content").trim()
            .ifEmpty { "(jawaban kosong)" }
    }

    private fun claude(cfg: Config, history: List<Pair<String, String>>): String {
        val msgs = JSONArray()
        for ((role, text) in history) msgs.put(JSONObject().put("role", role).put("content", text))
        val body = JSONObject().put("model", cfg.model).put("max_tokens", 1024).put("system", SYSTEM)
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
