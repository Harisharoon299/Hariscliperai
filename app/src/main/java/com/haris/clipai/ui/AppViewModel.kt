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
import com.haris.clipai.data.AppSettings
import com.haris.clipai.data.AspectRatio
import com.haris.clipai.data.ImportUiState
import com.haris.clipai.data.ProjectStore
import com.haris.clipai.data.SubtitleLanguage
import com.haris.clipai.data.VideoImporter
import com.haris.clipai.data.VideoProject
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
                store.save(rest)
            }
        }
    }

    fun deleteAllProjects() {
        viewModelScope.launch {
            val all = _projects.value
            _projects.value = emptyList()
            withContext(Dispatchers.IO) {
                all.forEach { VideoImporter.release(getApplication<Application>(), it) }
                store.save(emptyList())
            }
        }
    }

    override fun onCleared() {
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
