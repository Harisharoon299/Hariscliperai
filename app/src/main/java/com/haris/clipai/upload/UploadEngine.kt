package com.haris.clipai.upload

import android.app.Application
import com.haris.clipai.data.Integrations
import com.haris.clipai.net.HttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

sealed interface UploadState {
    object Idle : UploadState
    data class Login(val userCode: String, val url: String) : UploadState
    data class Working(val stage: String, val progress: Float?) : UploadState
    data class Done(val videoId: String, val scheduled: Boolean) : UploadState
    data class Failed(val message: String) : UploadState
}

/** Sign in (once), then upload. The user approves every upload in the UI before this runs. */
class UploadEngine(
    private val app: Application,
    private val scope: CoroutineScope,
    private val integrations: () -> Integrations,
    private val saveRefreshToken: (String) -> Unit
) {
    private val _state = MutableStateFlow<UploadState>(UploadState.Idle)
    val state: StateFlow<UploadState> = _state.asStateFlow()
    private var job: Job? = null

    fun start(draft: UploadDraft, meta: UploadMeta) {
        val s = _state.value
        if (s is UploadState.Login || s is UploadState.Working) return
        job = scope.launch {
            try {
                val cfg = integrations()
                if (cfg.oauthId.isBlank() || cfg.oauthSecret.isBlank()) {
                    _state.value = UploadState.Failed(
                        "Add your Google OAuth client ID and secret in Settings → Integrations first."
                    )
                    return@launch
                }
                _state.value = UploadState.Working("Signing in", null)
                var access: String? = null
                if (cfg.refreshToken.isNotBlank()) {
                    access = try {
                        withContext(Dispatchers.IO) {
                            YouTubeAuth.refresh(cfg.oauthId, cfg.oauthSecret, cfg.refreshToken)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
                val token = access ?: deviceLogin(cfg)

                _state.value = UploadState.Working("Uploading to YouTube", 0f)
                val id = withContext(Dispatchers.IO) {
                    YouTubeUploader.upload(app, token, draft.uri, meta, { p ->
                        _state.value = UploadState.Working("Uploading to YouTube", p)
                    }, { isActive })
                }
                _state.value = UploadState.Done(id, meta.publishAtIso != null)
            } catch (e: CancellationException) {
                _state.value = UploadState.Idle
                throw e
            } catch (e: HttpException) {
                _state.value = UploadState.Failed(explain(e))
            } catch (e: IOException) {
                _state.value = UploadState.Failed("Network problem: ${e.message ?: "connection lost"}")
            } catch (e: Exception) {
                _state.value = UploadState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private suspend fun deviceLogin(cfg: Integrations): String {
        val dc = withContext(Dispatchers.IO) { YouTubeAuth.requestDeviceCode(cfg.oauthId) }
        _state.value = UploadState.Login(dc.userCode, dc.verificationUrl)
        var interval = dc.intervalSec.coerceAtLeast(5)
        val deadline = System.currentTimeMillis() + dc.expiresInSec * 1000L
        while (System.currentTimeMillis() < deadline) {
            delay(interval * 1000L)
            val r = withContext(Dispatchers.IO) {
                YouTubeAuth.pollToken(cfg.oauthId, cfg.oauthSecret, dc.deviceCode)
            }
            when (r) {
                is YouTubeAuth.Poll.Pending -> {}
                is YouTubeAuth.Poll.SlowDown -> interval += 5
                is YouTubeAuth.Poll.Success -> {
                    r.refreshToken?.let { saveRefreshToken(it) }
                    return r.accessToken
                }
                is YouTubeAuth.Poll.Error -> throw IllegalStateException("Sign-in failed: ${r.message}")
            }
        }
        throw IllegalStateException("Sign-in timed out. Please try again.")
    }

    private fun explain(e: HttpException): String = when (e.code) {
        401 -> "YouTube rejected the sign-in. Try again."
        403 -> "YouTube refused the upload: ${e.message}. Common reasons: daily quota used up, " +
            "your Google account is not added as a test user, or the channel cannot upload."
        else -> e.message ?: "HTTP ${e.code}"
    }

    fun cancel() {
        job?.cancel()
        _state.value = UploadState.Idle
    }

    fun dismiss() {
        val s = _state.value
        if (s !is UploadState.Login && s !is UploadState.Working) _state.value = UploadState.Idle
    }
}
