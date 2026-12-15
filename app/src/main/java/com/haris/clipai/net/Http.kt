package com.haris.clipai.net

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A failed HTTP answer. [message] is already readable. */
class HttpException(val code: Int, message: String) : IOException(message)

data class HttpResp(val code: Int, val body: String)

object Http {
    val FORM_HEADER: Map<String, String> = mapOf("Content-Type" to "application/x-www-form-urlencoded")

    private fun open(method: String, url: String, headers: Map<String, String>, timeoutMs: Int): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.setRequestProperty("User-Agent", "HarisClipAI/1.0")
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        return c
    }

    /** Reads the body of an already-answered connection (error body for non-2xx). */
    fun readBody(c: HttpURLConnection, code: Int): String {
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
    }

    /** Never throws for HTTP errors: returns the status and body. */
    fun call(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        timeoutMs: Int = 30_000
    ): HttpResp {
        val c = open(method, url, headers, timeoutMs)
        try {
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            return HttpResp(code, readBody(c, code))
        } finally {
            c.disconnect()
        }
    }

    /** GET and parse JSON. Throws [HttpException] with a readable message on HTTP errors. */
    fun getJson(url: String, headers: Map<String, String> = emptyMap()): JSONObject {
        val r = call("GET", url, headers)
        if (r.code !in 200..299) throw HttpException(r.code, errorMessage(r))
        return JSONObject(r.body)
    }

    fun get(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 20_000): String {
        val r = call("GET", url, headers, null, timeoutMs)
        if (r.code !in 200..299) throw HttpException(r.code, errorMessage(r))
        return r.body
    }

    fun post(
        url: String,
        body: String,
        contentType: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 60_000
    ): String {
        val r = call("POST", url, headers + mapOf("Content-Type" to contentType), body, timeoutMs)
        if (r.code !in 200..299) throw HttpException(r.code, errorMessage(r))
        return r.body
    }

    /** POST JSON and return the raw bytes of the answer (for audio). Throws [HttpException] on errors. */
    fun postBytes(url: String, body: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 120_000): ByteArray {
        val c = open("POST", url, headers + mapOf("Content-Type" to "application/json"), timeoutMs)
        try {
            c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code in 200..299) return c.inputStream.use { it.readBytes() }
            throw HttpException(code, errorMessage(readBody(c, code), code))
        } finally {
            c.disconnect()
        }
    }

    fun form(fields: Map<String, String>): String =
        fields.entries.joinToString("&") {
            URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
        }

    /** POST a form; returns (status, body) without throwing on HTTP errors. */
    fun postForm(url: String, fields: Map<String, String>): Pair<Int, String> {
        val r = call("POST", url, FORM_HEADER, form(fields))
        return Pair(r.code, r.body)
    }

    fun errorMessage(r: HttpResp): String = errorMessage(r.body, r.code)

    /** Best readable text from a Google / Twitch style JSON error body. */
    fun errorMessage(body: String, code: Int): String {
        val parsed = try {
            val o = JSONObject(body)
            val err = o.opt("error")
            val detail = o.opt("detail")
            when {
                detail is JSONObject -> detail.optString("message").takeIf { it.isNotBlank() }
                detail is String && detail.isNotBlank() -> detail
                err is JSONObject -> err.optString("message").takeIf { it.isNotBlank() }
                err is String && err.isNotBlank() ->
                    err + (o.optString("error_description").takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")
                else -> o.optString("message").takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            null
        }
        return parsed ?: "The service answered HTTP $code."
    }
}
