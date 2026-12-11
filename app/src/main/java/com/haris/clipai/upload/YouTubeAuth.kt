package com.haris.clipai.upload

import com.haris.clipai.net.Http
import com.haris.clipai.net.HttpException
import org.json.JSONObject

/**
 * Google's "limited-input device" sign-in: the app shows a short code, you enter it at
 * google.com/device on any browser. No Play Services and no app signing keys involved.
 */
object YouTubeAuth {
    const val SCOPE = "https://www.googleapis.com/auth/youtube"

    data class DeviceCode(
        val deviceCode: String,
        val userCode: String,
        val verificationUrl: String,
        val intervalSec: Int,
        val expiresInSec: Int
    )

    sealed interface Poll {
        object Pending : Poll
        object SlowDown : Poll
        data class Success(val accessToken: String, val refreshToken: String?) : Poll
        data class Error(val message: String) : Poll
    }

    fun requestDeviceCode(clientId: String): DeviceCode {
        val (code, body) = Http.postForm(
            "https://oauth2.googleapis.com/device/code",
            mapOf("client_id" to clientId, "scope" to SCOPE)
        )
        if (code != 200) throw HttpException(code, Http.errorMessage(body, code))
        val o = JSONObject(body)
        return DeviceCode(
            deviceCode = o.getString("device_code"),
            userCode = o.getString("user_code"),
            verificationUrl = o.optString("verification_url", "https://www.google.com/device"),
            intervalSec = o.optInt("interval", 5),
            expiresInSec = o.optInt("expires_in", 600)
        )
    }

    fun pollToken(clientId: String, clientSecret: String, deviceCode: String): Poll {
        val (code, body) = Http.postForm(
            "https://oauth2.googleapis.com/token",
            mapOf(
                "client_id" to clientId,
                "client_secret" to clientSecret,
                "device_code" to deviceCode,
                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"
            )
        )
        val o = try {
            JSONObject(body)
        } catch (e: Exception) {
            JSONObject()
        }
        if (code == 200 && o.has("access_token")) {
            val refresh = o.optString("refresh_token")
            return Poll.Success(o.getString("access_token"), if (refresh.isBlank()) null else refresh)
        }
        return when (o.optString("error")) {
            "authorization_pending" -> Poll.Pending
            "slow_down" -> Poll.SlowDown
            "" -> Poll.Error("HTTP $code")
            else -> Poll.Error(Http.errorMessage(body, code))
        }
    }

    fun refresh(clientId: String, clientSecret: String, refreshToken: String): String {
        val (code, body) = Http.postForm(
            "https://oauth2.googleapis.com/token",
            mapOf(
                "client_id" to clientId,
                "client_secret" to clientSecret,
                "refresh_token" to refreshToken,
                "grant_type" to "refresh_token"
            )
        )
        if (code != 200) throw HttpException(code, Http.errorMessage(body, code))
        return JSONObject(body).getString("access_token")
    }
}
