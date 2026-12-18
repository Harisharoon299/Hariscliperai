package com.haris.clipai.studio

import com.haris.clipai.data.Integrations
import com.haris.clipai.net.Http
import com.haris.clipai.net.HttpException
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Writes with whichever AI the user has a key for: ChatGPT (OpenAI), Groq (free, very fast) or Gemini.
 * If one fails (network, busy, quota) the next one is tried.
 */
object AiWriter {
    fun available(cfg: Integrations) =
        cfg.openaiKey.isNotBlank() || cfg.groqKey.isNotBlank() || cfg.geminiKey.isNotBlank()

    fun generateJson(cfg: Integrations, prompt: String): JSONObject {
        var last: Exception? = null
        val order = ArrayList<String>()
        if (cfg.openaiKey.isNotBlank()) order.add("openai")
        if (cfg.groqKey.isNotBlank()) order.add("groq")
        if (cfg.geminiKey.isNotBlank()) order.add("gemini")
        if (order.isEmpty()) throw IOException("Add a free Groq or Gemini key (or an OpenAI key) in Settings.")
        for (provider in order) {
            try {
                return when (provider) {
                    "openai" -> chat("https://api.openai.com/v1/chat/completions", cfg.openaiKey, cfg.openaiModel, prompt)
                    "groq" -> chat("https://api.groq.com/openai/v1/chat/completions", cfg.groqKey, cfg.groqModel, prompt)
                    else -> GeminiClient.generateJson(cfg.geminiKey, cfg.geminiModel, prompt)
                }
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IOException("The AI is not available right now.")
    }

    /** OpenAI-compatible chat call (works for OpenAI and Groq). */
    private fun chat(url: String, key: String, model: String, prompt: String): JSONObject {
        val body = JSONObject()
            .put("model", model)
            .put("temperature", 0.8)
            .put("response_format", JSONObject().put("type", "json_object"))
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
            .toString()
        var lastHttp: HttpException? = null
        for (attempt in 0 until 3) {
            try {
                val resp = Http.post(url, body, "application/json", mapOf("Authorization" to "Bearer $key"), 120_000)
                val text = JSONObject(resp).getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").getString("content")
                val a = text.indexOf('{')
                val b = text.lastIndexOf('}')
                if (a < 0 || b <= a) throw IOException("The AI answer was not in the expected format.")
                return JSONObject(text.substring(a, b + 1))
            } catch (e: HttpException) {
                lastHttp = e
                if (e.code == 429 || e.code >= 500) {
                    Thread.sleep(4000L * (attempt + 1))
                    continue
                }
                throw e
            } catch (e: java.net.SocketTimeoutException) {
                Thread.sleep(2000L)
            }
        }
        throw lastHttp ?: IOException("The AI timed out. Try again.")
    }
}
