package com.haris.clipai.ui

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.haris.clipai.ai.ModelManager
import com.haris.clipai.auto.AutoClipEngine
import com.haris.clipai.auto.AutoOptions
import com.haris.clipai.ai.SubtitleEngine
import com.haris.clipai.ai.WhisperModel
import com.haris.clipai.captions.CaptionDoc
import com.haris.clipai.captions.CaptionStore
import com.haris.clipai.captions.CaptionStyle
import com.haris.clipai.data.AppSettings
import com.haris.clipai.data.AspectRatio
import com.haris.clipai.data.ImportUiState
import com.haris.clipai.data.Integrations
import com.haris.clipai.shorts.ShortProject
import com.haris.clipai.shorts.ShortsEngine
import com.haris.clipai.shorts.ShortsStore
import com.haris.clipai.shorts.SuggestedTime
import com.haris.clipai.studio.PostingTime
import com.haris.clipai.upload.YouTubeAuth
import com.haris.clipai.studio.StudioEngine
import com.haris.clipai.studio.StudioShort
import com.haris.clipai.studio.StudioStore
import com.haris.clipai.net.LinkImporter
import com.haris.clipai.trending.TrendingManager
import com.haris.clipai.upload.UploadDraft
import com.haris.clipai.upload.UploadEngine
import com.haris.clipai.data.ProjectStore
import com.haris.clipai.data.SubtitleLanguage
import com.haris.clipai.data.VideoImporter
import com.haris.clipai.data.VideoProject
import com.haris.clipai.vision.FaceAnalyzer
import com.haris.clipai.vision.FaceTrack
import com.haris.clipai.export.ExportManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val store = ProjectStore(app)
    val exporter = ExportManager(app)
    private val prefs: SharedPreferences = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _projects = MutableStateFlow<List<VideoProject>>(emptyList())
    val projects: StateFlow<List<VideoProject>> = _projects.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    private val _settings = MutableStateFlow(readSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _importState = MutableStateFlow(ImportUiState())
    val importState: StateFlow<ImportUiState> = _importState.asStateFlow()

    /** Set when a video is shared into the app, so the UI can jump to the import tab. */
    var openImportScreen by mutableStateOf(false)

    /** Set to a project id to make the Auto shorts screen start by itself with smart defaults. */
    var autoStartId by mutableStateOf<String?>(null)

    init {
        viewModelScope.launch {
            _projects.value = withContext(Dispatchers.IO) {
                store.load().sortedByDescending { it.importedAt }
            }
            _loaded.value = true
        }
    }

    // ---------- Import ----------

    fun importVideos(uris: List<Uri>) {
        if (uris.isEmpty() || _importState.value.running) return
        viewModelScope.launch {
            _loaded.first { it }
            val messages = mutableListOf<String>()
            _importState.value = ImportUiState(running = true, total = uris.size)
            uris.forEachIndexed { index, uri ->
                _importState.update { it.copy(done = index, stage = "Preparing…") }
                if (_projects.value.any { it.uri == uri.toString() }) {
                    messages += "Already imported: ${uri.lastPathSegment ?: uri}"
                    return@forEachIndexed
                }
                try {
                    val project = withContext(Dispatchers.IO) {
                        VideoImporter.importVideo(getApplication<Application>(), uri) { stage ->
                            _importState.update { it.copy(stage = stage) }
                        }
                    }
                    val updated = listOf(project) + _projects.value
                    _projects.value = updated
                    withContext(Dispatchers.IO) { store.save(updated) }
                    messages += "Imported: ${project.name}"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: VideoImporter.ImportException) {
                    messages += "Failed: ${e.message}"
                } catch (e: Exception) {
                    messages += "Failed: unexpected error (${e.javaClass.simpleName})"
                }
            }
            _importState.value = ImportUiState(
                running = false, done = uris.size, total = uris.size, messages = messages
            )
        }
    }

    fun clearImportMessages() {
        _importState.value = ImportUiState()
    }

    // ---------- Projects ----------

    fun deleteProject(id: String) {
        viewModelScope.launch {
            val target = _projects.value.firstOrNull { it.id == id } ?: return@launch
            val rest = _projects.value - target
            _projects.value = rest
            withContext(Dispatchers.IO) {
                VideoImporter.release(getApplication<Application>(), target)
                captionStore.delete(target.id)
                store.save(rest)
            }
        }
    }

    fun deleteAllProjects() {
        viewModelScope.launch {
            val all = _projects.value
            _projects.value = emptyList()
            withContext(Dispatchers.IO) {
                all.forEach {
                    VideoImporter.release(getApplication<Application>(), it)
                    captionStore.delete(it.id)
                }
                store.save(emptyList())
            }
        }
    }

    // ---------- Subtitles ----------

    private val captionStore = CaptionStore(app)
    val models = ModelManager(app)
    val subtitles = SubtitleEngine(app, viewModelScope, models)

    private val _captionDocs = MutableStateFlow<Map<String, CaptionDoc>>(emptyMap())
    val captionDocs: StateFlow<Map<String, CaptionDoc>> = _captionDocs.asStateFlow()

    private val _captionStyle = MutableStateFlow(readStyle())
    val captionStyle: StateFlow<CaptionStyle> = _captionStyle.asStateFlow()

    fun loadCaptions(projectId: String) {
        viewModelScope.launch {
            val d = withContext(Dispatchers.IO) { captionStore.load(projectId) }
            if (d != null) _captionDocs.update { it + (projectId to d) }
        }
    }

    fun saveCaptions(doc: CaptionDoc) {
        _captionDocs.update { it + (doc.projectId to doc) }
        viewModelScope.launch(Dispatchers.IO) { captionStore.save(doc) }
    }

    fun deleteCaptions(projectId: String) {
        _captionDocs.update { it - projectId }
        viewModelScope.launch(Dispatchers.IO) { captionStore.delete(projectId) }
    }

    fun generateSubtitles(
        project: VideoProject,
        startMs: Long,
        endMs: Long,
        language: SubtitleLanguage,
        model: WhisperModel
    ) {
        subtitles.start(project, startMs, endMs, language, model) { doc -> saveCaptions(doc) }
    }

    fun updateStyle(s: CaptionStyle) {
        prefs.edit()
            .putFloat("cs_size", s.sizePct)
            .putInt("cs_text", s.textColor)
            .putInt("cs_hl", s.highlightColor)
            .putFloat("cs_posy", s.positionY)
            .putInt("cs_wpl", s.wordsPerLine)
            .putInt("cs_font", s.font)
            .putBoolean("cs_anim", s.animated)
            .apply()
        _captionStyle.value = s
    }

    private fun readStyle(): CaptionStyle {
        val d = CaptionStyle()
        return CaptionStyle(
            sizePct = prefs.getFloat("cs_size", d.sizePct),
            textColor = prefs.getInt("cs_text", d.textColor),
            highlightColor = prefs.getInt("cs_hl", d.highlightColor),
            positionY = prefs.getFloat("cs_posy", d.positionY),
            wordsPerLine = prefs.getInt("cs_wpl", d.wordsPerLine),
            font = prefs.getInt("cs_font", d.font),
            animated = prefs.getBoolean("cs_anim", d.animated)
        )
    }

    // ---------- Faces ----------

    val faces = FaceAnalyzer(app, viewModelScope)
    private val _faceTracks = MutableStateFlow<Map<String, FaceTrack>>(emptyMap())
    val faceTracks: StateFlow<Map<String, FaceTrack>> = _faceTracks.asStateFlow()

    fun analyzeFaces(project: VideoProject, startMs: Long, endMs: Long) {
        faces.start(project, startMs, endMs) { t -> _faceTracks.update { it + (t.projectId to t) } }
    }

    // ---------- One-tap auto clips ----------

    val auto = AutoClipEngine(app, viewModelScope, faces, subtitles, exporter) { _captionStyle.value }

    fun startAuto(project: VideoProject, options: AutoOptions) {
        auto.start(project, options)
    }

    // ---------- Integrations, trending, YouTube upload, link import ----------

    private val _integrations = MutableStateFlow(readIntegrations())
    val integrations: StateFlow<Integrations> = _integrations.asStateFlow()

    private fun readIntegrations() = Integrations(
        ytApiKey = prefs.getString("ig_yt", "") ?: "",
        region = prefs.getString("ig_region", "US") ?: "US",
        twitchId = prefs.getString("ig_tid", "") ?: "",
        twitchSecret = prefs.getString("ig_tsec", "") ?: "",
        oauthId = prefs.getString("ig_oid", "") ?: "",
        oauthSecret = prefs.getString("ig_osec", "") ?: "",
        refreshToken = prefs.getString("ig_refresh", "") ?: "",
        geminiKey = prefs.getString("ig_gem", "") ?: "",
        geminiModel = prefs.getString("ig_gmodel", "gemini-2.0-flash") ?: "gemini-2.0-flash",
        pexelsKey = prefs.getString("ig_pex", "") ?: "",
        pixabayKey = prefs.getString("ig_pix", "") ?: "",
        elevenKey = prefs.getString("ig_el", "") ?: "",
        elevenVoice = prefs.getString("ig_elv", "") ?: "",
        groqKey = prefs.getString("ig_groq", "") ?: "",
        groqModel = prefs.getString("ig_groqm", "llama-3.3-70b-versatile") ?: "llama-3.3-70b-versatile",
        openaiKey = prefs.getString("ig_oai", "") ?: "",
        openaiModel = prefs.getString("ig_oaim", "gpt-4o-mini") ?: "gpt-4o-mini",
        pollinationsKey = prefs.getString("ig_poll", "") ?: ""
    )

    fun setIntegrations(i: Integrations) {
        prefs.edit()
            .putString("ig_yt", i.ytApiKey)
            .putString("ig_region", i.region)
            .putString("ig_tid", i.twitchId)
            .putString("ig_tsec", i.twitchSecret)
            .putString("ig_oid", i.oauthId)
            .putString("ig_osec", i.oauthSecret)
            .putString("ig_refresh", i.refreshToken)
            .putString("ig_gem", i.geminiKey)
            .putString("ig_gmodel", i.geminiModel)
            .putString("ig_pex", i.pexelsKey)
            .putString("ig_pix", i.pixabayKey)
            .putString("ig_el", i.elevenKey)
            .putString("ig_elv", i.elevenVoice)
            .putString("ig_groq", i.groqKey)
            .putString("ig_groqm", i.groqModel)
            .putString("ig_oai", i.openaiKey)
            .putString("ig_oaim", i.openaiModel)
            .putString("ig_poll", i.pollinationsKey)
            .apply()
        _integrations.value = i
    }

    val trending = TrendingManager(viewModelScope)

    val upload = UploadEngine(
        app, viewModelScope,
        { _integrations.value },
        { token -> setIntegrations(_integrations.value.copy(refreshToken = token)) }
    )

    // ---------- AI Studio (brand-new shorts waiting for approval) ----------

    private val studioStore = StudioStore(app)
    private val _studioShorts = MutableStateFlow<List<StudioShort>>(emptyList())
    val studioShorts: StateFlow<List<StudioShort>> = _studioShorts.asStateFlow()

    val studio = StudioEngine(
        app, viewModelScope,
        { _integrations.value },
        { _projects.value },
        trending,
        { _captionStyle.value },
        studioStore
    ) { s ->
        val list = listOf(s) + _studioShorts.value
        _studioShorts.value = list
        viewModelScope.launch(Dispatchers.IO) { studioStore.save(list) }
    }

    fun loadStudio() {
        viewModelScope.launch {
            _studioShorts.value = withContext(Dispatchers.IO) { studioStore.load() }
        }
    }

    fun updateStudioShort(s: StudioShort) {
        val list = _studioShorts.value.map { if (it.id == s.id) s else it }
        _studioShorts.value = list
        viewModelScope.launch(Dispatchers.IO) { studioStore.save(list) }
    }

    fun deleteStudioShort(s: StudioShort) {
        val list = _studioShorts.value.filter { it.id != s.id }
        _studioShorts.value = list
        viewModelScope.launch(Dispatchers.IO) {
            java.io.File(s.filePath).delete()
            studioStore.save(list)
        }
    }

    // ---------- Shorts AI Studio: five-stage pipeline ----------

    private val shortsStore = ShortsStore(app)
    private val _shorts = MutableStateFlow<List<ShortProject>>(emptyList())
    val shorts: StateFlow<List<ShortProject>> = _shorts.asStateFlow()
    var currentShortId by mutableStateOf<String?>(null)
    var dailyTarget by mutableStateOf(prefs.getInt("daily_target", 3))
        private set

    fun saveDailyTarget(n: Int) {
        dailyTarget = n
        prefs.edit().putInt("daily_target", n).apply()
    }

    val shortsEngine = ShortsEngine(
        app, viewModelScope,
        { _integrations.value },
        { _projects.value },
        { _captionStyle.value },
        shortsStore
    ) { p -> upsertShort(p) }

    fun upsertShort(p: ShortProject) {
        val list = _shorts.value
        val idx = list.indexOfFirst { it.id == p.id }
        _shorts.value = if (idx >= 0) list.toMutableList().also { it[idx] = p } else listOf(p) + list
        viewModelScope.launch(Dispatchers.IO) { shortsStore.save(_shorts.value) }
    }

    fun deleteShort(p: ShortProject) {
        _shorts.value = _shorts.value.filter { it.id != p.id }
        viewModelScope.launch(Dispatchers.IO) {
            shortsStore.dirFor(p.id).deleteRecursively()
            shortsStore.save(_shorts.value)
        }
    }

    fun loadShorts() {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { shortsStore.load() }
            if (_shorts.value.isEmpty()) _shorts.value = saved
        }
    }

    private val _suggested = MutableStateFlow(SuggestedTime(19, 30, false))
    val suggested: StateFlow<SuggestedTime> = _suggested.asStateFlow()

    fun loadSuggestedTime() {
        viewModelScope.launch {
            val cfg = _integrations.value
            if (cfg.connected && cfg.uploadReady) {
                try {
                    val hour = withContext(Dispatchers.IO) {
                        PostingTime.bestHourPkt(YouTubeAuth.refresh(cfg.oauthId, cfg.oauthSecret, cfg.refreshToken))
                    }
                    if (hour != null) _suggested.value = SuggestedTime(hour, 0, true)
                } catch (e: Exception) {
                    // keep the general suggestion
                }
            }
        }
    }

    /** The clip the Upload screen starts with (null = the user picks one there). */
    var uploadDraft by mutableStateOf<UploadDraft?>(null)

    val link = LinkImporter(app, viewModelScope) { p -> addProject(p) }

    fun importLink(url: String) {
        link.start(url)
    }

    private suspend fun addProject(p: VideoProject) {
        val updated = listOf(p) + _projects.value
        _projects.value = updated
        withContext(Dispatchers.IO) { store.save(updated) }
    }

    override fun onCleared() {
        shortsEngine.cancel()
        studio.cancel()
        link.cancel()
        upload.cancel()
        auto.cancel()
        faces.cancel()
        subtitles.cancel()
        exporter.cancel()
        super.onCleared()
    }

    // ---------- Settings ----------

    private fun readSettings(): AppSettings {
        val ratio = AspectRatio.values().firstOrNull { it.name == prefs.getString("ratio", null) }
            ?: AspectRatio.VERTICAL
        val lang = SubtitleLanguage.values().firstOrNull { it.name == prefs.getString("language", null) }
            ?: SubtitleLanguage.AUTO
        return AppSettings(
            onboardingDone = prefs.getBoolean("onboardingDone", false),
            ratio = ratio,
            maxClipSeconds = prefs.getInt("maxClipSeconds", 60),
            language = lang
        )
    }

    fun completeOnboarding() {
        prefs.edit().putBoolean("onboardingDone", true).apply()
        _settings.update { it.copy(onboardingDone = true) }
    }

    fun setRatio(r: AspectRatio) {
        prefs.edit().putString("ratio", r.name).apply()
        _settings.update { it.copy(ratio = r) }
    }

    fun setMaxClipSeconds(s: Int) {
        prefs.edit().putInt("maxClipSeconds", s).apply()
        _settings.update { it.copy(maxClipSeconds = s) }
    }

    fun setLanguage(l: SubtitleLanguage) {
        prefs.edit().putString("language", l.name).apply()
        _settings.update { it.copy(language = l) }
    }
}
