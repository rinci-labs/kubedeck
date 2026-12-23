package dev.rafa.kubemobile.ui.helm

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.rafa.kubemobile.R
import dev.rafa.kubemobile.data.runCatchingCancellable
import dev.rafa.kubemobile.k8s.YamlIo
import dev.rafa.kubemobile.ops.HelmOps
import dev.rafa.kubemobile.ops.HelmRelease
import dev.rafa.kubemobile.ops.HelmReleaseSummary
import dev.rafa.kubemobile.ops.ManifestEntry
import dev.rafa.kubemobile.ops.manifestEntries
import dev.rafa.kubemobile.ui.AppViewModel
import dev.rafa.kubemobile.ui.UiError
import dev.rafa.kubemobile.ui.shortMessage
import dev.rafa.kubemobile.ui.toUiError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

data class HelmListState(
    val releases: List<HelmReleaseSummary> = emptyList(),
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val error: UiError? = null,
)

class HelmViewModel(
    private val app: AppViewModel,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    private val _state = MutableStateFlow(HelmListState())
    val state: StateFlow<HelmListState> = _state.asStateFlow()

    private val _scope = MutableStateFlow<List<String>>(emptyList())
    /** Namespaces searched; an empty selection means "every namespace" (`listOf("")`). */
    val scope: StateFlow<List<String>> = _scope.asStateFlow()

    private val _search = MutableStateFlow(savedState.get<String>(KEY_SEARCH).orEmpty())
    val search: StateFlow<String> = _search.asStateFlow()

    private var loadJob: Job? = null

    /**
     * The cluster the rows and the namespace choice belong to. This view model is kept while its
     * tab is in the background, so it can outlive a switch to another cluster.
     */
    private var clusterId: String? = null

    /**
     * Called whenever the screen appears with a live session. The namespace choice is set up once
     * per cluster: an empty choice is also what "all namespaces" looks like, so it cannot be the
     * sign that nothing was chosen yet.
     */
    fun start() {
        val session = app.session ?: return
        if (clusterId != session.profile.id) {
            clusterId = session.profile.id
            loadJob?.cancel()
            _scope.value = listOfNotNull(session.profile.namespace?.takeIf { it.isNotBlank() })
            _state.value = HelmListState()
            load(initial = true)
        } else if (_state.value.releases.isEmpty()) {
            load(initial = true)
        }
    }

    fun setSearch(value: String) {
        _search.value = value
        savedState[KEY_SEARCH] = value
    }

    fun setScope(namespaces: List<String>) {
        _scope.value = namespaces
        load(initial = true)
    }

    fun toggleNamespace(namespace: String) {
        val current = _scope.value.toMutableList()
        if (!current.remove(namespace)) current += namespace
        setScope(current)
    }

    fun refresh() = load(initial = false)

    fun retry() = load(initial = true)

    fun visible(): List<HelmReleaseSummary> {
        val query = _search.value.trim().lowercase()
        val releases = _state.value.releases
        if (query.isEmpty()) return releases
        return releases.filter {
            it.name.lowercase().contains(query) ||
                it.chartName.lowercase().contains(query) ||
                it.namespace.lowercase().contains(query) ||
                it.appVersion.lowercase().contains(query)
        }
    }

    private fun load(initial: Boolean) {
        val session = app.session ?: run {
            _state.value = HelmListState(
                error = UiError(
                    R.string.error_missing_cluster,
                    app.getApplication<Application>().getString(R.string.error_missing_cluster),
                    null,
                ),
            )
            return
        }
        loadJob?.cancel()
        _state.value = _state.value.copy(
            loading = initial && _state.value.releases.isEmpty(),
            refreshing = !initial || _state.value.releases.isNotEmpty(),
            error = null,
        )
        loadJob = viewModelScope.launch {
            val scope = _scope.value.ifEmpty { listOf("") }
            runCatchingCancellable { HelmOps.listAll(session.connection, scope) }
                .onSuccess {
                    _state.value = _state.value.copy(
                        releases = it,
                        loading = false,
                        refreshing = false,
                        error = null,
                    )
                }
                .onFailure {
                    _state.value = _state.value.copy(
                        loading = false,
                        refreshing = false,
                        error = it.toUiError(),
                    )
                }
        }
    }

    companion object {
        private const val KEY_SEARCH = "helm.search"
    }
}

/* -------------------------------------------------------------------------------------------- */
/* Detail                                                                                        */
/* -------------------------------------------------------------------------------------------- */

/** A value the user supplied, beside what the chart would have used without it. */
data class ValueOverride(val key: String, val default: String?, val value: String)

/**
 * A text document split into lines once, for a view that draws it line by line instead of laying
 * the whole text out at once.
 */
class CodeDocument(val text: String) {
    /** The lines as drawn; [text] keeps the document whole for copying and sharing. */
    val lines: List<String> = text.trimEnd('\n', '\r').lines().map { line ->
        if (line.length > MAX_LINE_LENGTH) line.take(MAX_LINE_LENGTH) + "…" else line
    }

    /** The line with the most characters, which decides how wide the view has to be. */
    val longestLine: String = lines.maxByOrNull { it.length }.orEmpty()

    private companion object {
        /**
         * Characters drawn per line. A manifest can carry an embedded file as one line of several
         * hundred thousand characters, which is slow to measure and wider than a layout may be.
         */
        const val MAX_LINE_LENGTH = 2_000
    }
}

/**
 * Everything the tabs draw for one revision. Building it parses YAML, so it is worked out off the
 * main thread when the revision is selected rather than while the tab composes.
 */
class RevisionContent(
    val overrides: List<ValueOverride>,
    val entries: List<ManifestEntry>,
    val manifest: CodeDocument,
    val userValues: CodeDocument,
    val chartValues: CodeDocument,
)

data class HelmDetailState(
    val release: HelmRelease? = null,
    /** Derived from [release]; the two are always published together. */
    val content: RevisionContent? = null,
    val history: List<HelmRelease> = emptyList(),
    val loading: Boolean = true,
    val error: UiError? = null,
    val problems: List<String> = emptyList(),
    val uninstalled: Boolean = false,
)

class HelmDetailViewModel(
    private val app: AppViewModel,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    private val _state = MutableStateFlow(HelmDetailState())
    val state: StateFlow<HelmDetailState> = _state.asStateFlow()

    private var loadJob: Job? = null
    private var selectJob: Job? = null
    private var uninstallJob: Job? = null
    private var namespace: String = ""
    private var releaseName: String = ""

    /**
     * The cluster the shown release was read from. A screen restored with its tab can outlive a
     * switch to another cluster, and must then neither show nor uninstall the old cluster's release.
     */
    private var clusterId: String? = null

    /** Called whenever the screen appears with a live session; loads only what is not shown yet. */
    fun start(namespace: String, name: String) {
        val session = app.session ?: return
        val sameRelease = clusterId == session.profile.id &&
            this.namespace == namespace &&
            releaseName == name
        if (sameRelease && _state.value.release != null) return
        if (!sameRelease) _state.value = HelmDetailState()
        clusterId = session.profile.id
        this.namespace = namespace
        releaseName = name
        load()
    }

    /** Reads every stored revision of this release and shows the newest. */
    fun load() {
        val session = app.session ?: return
        loadJob?.cancel()
        selectJob?.cancel()
        _state.value = _state.value.copy(loading = _state.value.release == null, error = null)
        loadJob = viewModelScope.launch {
            runCatchingCancellable {
                val history = HelmOps.history(session.connection, namespace, releaseName)
                val newest = history.firstOrNull()
                Triple(history, newest, newest?.let { contentOf(it) })
            }
                .onSuccess { (history, release, content) ->
                    _state.value = _state.value.copy(
                        release = release,
                        content = content,
                        history = history,
                        loading = false,
                        error = null,
                    )
                }
                .onFailure {
                    _state.value = _state.value.copy(loading = false, error = it.toUiError())
                }
        }
    }

    /** Shows another stored revision. The history is already decoded, so nothing is downloaded. */
    fun selectRevision(revision: Int) {
        val target = _state.value.history.firstOrNull { it.revision == revision } ?: return
        if (target === _state.value.release) return
        selectJob?.cancel()
        selectJob = viewModelScope.launch {
            val content = contentOf(target)
            _state.value = _state.value.copy(release = target, content = content)
        }
    }

    private suspend fun contentOf(release: HelmRelease): RevisionContent = withContext(Dispatchers.Default) {
        RevisionContent(
            overrides = overridesOf(release),
            // A manifest that is not valid YAML still has to be readable as text.
            entries = runCatching { HelmOps.manifestEntries(release) }.getOrDefault(emptyList()),
            manifest = CodeDocument(release.manifest),
            userValues = CodeDocument(release.userValues),
            chartValues = CodeDocument(release.values),
        )
    }

    /** The values the user set, each beside the chart default it replaces, ordered by key. */
    private fun overridesOf(release: HelmRelease): List<ValueOverride> {
        val user = parseFlat(release.userValues)
        if (user.isEmpty()) return emptyList()
        val defaults = parseFlat(release.values)
        return user.keys.sorted().map { key -> ValueOverride(key, defaults[key], user.getValue(key)) }
    }

    private fun parseFlat(text: String): Map<String, String> {
        if (text.isBlank()) return emptyMap()
        val element = runCatching { YamlIo.parse(text) as? JsonObject }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        fun walk(prefix: String, obj: JsonObject) {
            obj.forEach { (key, value) ->
                val path = if (prefix.isEmpty()) key else "$prefix.$key"
                when (value) {
                    is JsonObject -> walk(path, value)
                    else -> out[path] = value.toString().trim('"')
                }
            }
        }
        walk("", element)
        return out
    }

    /**
     * Removes the shown release. The outcome lands in [state]: `uninstalled`, with whatever could
     * not be deleted in `problems`. A clean removal is also announced, since the screen then closes.
     */
    fun uninstall(deleteResources: Boolean) {
        val session = app.session ?: return
        val release = _state.value.release ?: return
        if (session.profile.id != clusterId || uninstallJob?.isActive == true) return
        uninstallJob = viewModelScope.launch {
            val problems = runCatching {
                HelmOps.uninstall(app.repository, session, release, deleteResources)
            }.getOrElse { error ->
                app.notify(error.shortMessage())
                return@launch
            }
            if (problems.isEmpty()) {
                app.notify(
                    app.getApplication<Application>().getString(R.string.helm_uninstalled, release.name),
                )
            }
            _state.value = _state.value.copy(problems = problems, uninstalled = true)
        }
    }
}
