package dev.rafa.kubemobile.ui.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.rafa.kubemobile.R
import dev.rafa.kubemobile.data.ClusterSession
import dev.rafa.kubemobile.data.runCatchingCancellable
import dev.rafa.kubemobile.k8s.ApiResource
import dev.rafa.kubemobile.k8s.KubeApiException
import dev.rafa.kubemobile.k8s.KubeList
import dev.rafa.kubemobile.k8s.Metrics
import dev.rafa.kubemobile.k8s.ResourceUsage
import dev.rafa.kubemobile.k8s.YamlIo
import dev.rafa.kubemobile.k8s.long
import dev.rafa.kubemobile.k8s.resourceName
import dev.rafa.kubemobile.k8s.resourceNamespace
import dev.rafa.kubemobile.k8s.str
import dev.rafa.kubemobile.ops.ResourceHealth
import dev.rafa.kubemobile.ops.Status
import dev.rafa.kubemobile.ui.ALL_NAMESPACES
import dev.rafa.kubemobile.ui.AppViewModel
import dev.rafa.kubemobile.ui.ResourceRef
import dev.rafa.kubemobile.ui.UiError
import dev.rafa.kubemobile.ui.minimalManifest
import dev.rafa.kubemobile.ui.shortMessage
import dev.rafa.kubemobile.ui.toUiError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/**
 * One row in the resource list, with everything the row draws worked out when the list is read.
 *
 * It deliberately does not keep the object itself. Every state update compares the old rows with
 * the new ones, and a row holding the full JSON tree made that a deep comparison of up to 500
 * objects; these few fields compare in no time, and [resourceVersion] changes with every write, so
 * an object that changed on the server is never mistaken for the row already on screen.
 */
data class ResourceRow(
    val uid: String,
    val name: String,
    val namespace: String?,
    val resourceVersion: String?,
    /** `metadata.creationTimestamp` as sent; the age is derived when the row is drawn. */
    val createdAt: String?,
    val health: ResourceHealth,
    /** `spec.replicas` for the scale dialog; null for a kind that has none. */
    val replicas: Int?,
)

data class ListUiState(
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val resource: ApiResource? = null,
    val rows: List<ResourceRow> = emptyList(),
    val total: Int = 0,
    /** A failed load. Rows of an earlier successful load of the same scope stay beside it. */
    val error: UiError? = null,
    /** The server has more objects than the one page that was read. */
    val truncated: Boolean = false,
    /** Set when a cluster-wide list was refused and the list was assembled namespace by namespace. */
    val partial: Boolean = false,
    /** Metrics API failures are separate from a genuinely absent metrics-server. */
    val metricsError: UiError? = null,
    /** Per-pod usage keyed by `namespace/name`. */
    val metrics: Map<String, ResourceUsage> = emptyMap(),
)

class ResourceListViewModel(
    private val app: AppViewModel,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    private val _state = MutableStateFlow(ListUiState())
    val state: StateFlow<ListUiState> = _state.asStateFlow()

    private val _namespace = MutableStateFlow<String?>(null)
    val namespace: StateFlow<String?> = _namespace.asStateFlow()

    private val _search = MutableStateFlow(savedState.get<String>(KEY_SEARCH).orEmpty())
    val search: StateFlow<String> = _search.asStateFlow()

    private val _selector = MutableStateFlow(savedState.get<String>(KEY_SELECTOR).orEmpty())
    val selector: StateFlow<String> = _selector.asStateFlow()

    private val _createYaml = MutableStateFlow(savedState.get<String>(KEY_CREATE_YAML).orEmpty())
    val createYaml: StateFlow<String> = _createYaml.asStateFlow()

    private var resourceRef: ResourceRef? = null
    private var loadJob: Job? = null
    private var allRows: List<ResourceRow> = emptyList()

    /**
     * The cluster the rows were read from. Navigation keeps this view model while its tab is saved,
     * so it can come back after the user switched cluster; row actions go to the live session, and
     * must never be offered on rows of another cluster.
     */
    private var boundProfileId: String? = null

    /**
     * Binds the screen to a navigation key and to the connected cluster. Idempotent while both stay
     * the same: re-entering the route keeps the state. A different cluster starts from nothing.
     */
    fun start(ref: ResourceRef) {
        val session = app.session ?: return
        val profileId = session.profile.id
        val rebind = resourceRef?.key != ref.key || boundProfileId != profileId
        resourceRef = ref
        if (rebind) {
            boundProfileId = profileId
            loadJob?.cancel()
            allRows = emptyList()
            _state.value = ListUiState()
            _namespace.value = app.rememberedNamespace(ref.key, profileId) ?: defaultNamespace(ref)
        }
        if (rebind || allRows.isEmpty()) load()
    }

    /**
     * Namespaced resources start in the profile's namespace (never an accidental cluster-wide read
     * that RBAC may refuse); cluster-scoped resources ignore the choice entirely.
     */
    private fun defaultNamespace(ref: ResourceRef): String? {
        if (ref.resolve(app.catalog)?.namespaced != true) return null
        return app.session?.profile?.displayNamespace
    }

    fun setNamespace(value: String?) {
        val ref = resourceRef ?: return
        if (value == _namespace.value) return
        _namespace.value = value
        app.rememberNamespace(ref.key, app.session?.profile?.id, value)
        // The rows on screen belong to the previous scope. They go now, so that a load that fails
        // cannot leave them standing under the new namespace's name.
        allRows = emptyList()
        _state.value = _state.value.copy(
            rows = emptyList(),
            total = 0,
            truncated = false,
            metrics = emptyMap(),
            metricsError = null,
        )
        load()
    }

    fun setSearch(value: String) {
        _search.value = value
        savedState[KEY_SEARCH] = value
        publishRows()
    }

    fun setSelector(value: String) {
        _selector.value = value
        savedState[KEY_SELECTOR] = value
    }

    fun setCreateYaml(value: String) {
        _createYaml.value = value
        savedState[KEY_CREATE_YAML] = value
    }

    fun refresh() = load()

    fun retry() = load()

    /** True when the current choice means "every namespace". */
    fun isAllNamespaces(): Boolean {
        val resource = _state.value.resource ?: return true
        return !resource.namespaced || _namespace.value == ALL_NAMESPACES
    }

    /* --------------------------------------------------------------------------------------- */
    /* Loading                                                                                 */
    /* --------------------------------------------------------------------------------------- */

    /** What one read of the list produced, ready to show. */
    private class Loaded(val rows: List<ResourceRow>, val truncated: Boolean, val partial: Boolean)

    private fun load() {
        val ref = resourceRef ?: return
        // Without a session the screen shows the connection gate; `start` loads once there is one.
        val session = app.session ?: return
        val resource = ref.resolve(app.catalog)
        if (resource == null) {
            allRows = emptyList()
            _state.value = ListUiState(
                error = UiError(R.string.error_generic_title, "Unknown resource \"${ref.plural}\"", null),
            )
            return
        }
        val namespaceArg = namespaceArgument(resource)
        loadJob?.cancel()
        _state.value = _state.value.copy(
            loading = allRows.isEmpty(),
            refreshing = allRows.isNotEmpty(),
            resource = resource,
            error = null,
            partial = false,
        )
        loadJob = viewModelScope.launch {
            val selector = _selector.value.takeIf { it.isNotBlank() }
            // Cancellation must leave this block as cancellation: a load that was replaced would
            // otherwise report "failed" over the result of the load that replaced it.
            runCatchingCancellable { read(session, resource, namespaceArg, selector) }
                .onSuccess { loaded ->
                    allRows = loaded.rows
                    _state.value = _state.value.copy(
                        loading = false,
                        refreshing = false,
                        error = null,
                        truncated = loaded.truncated,
                        partial = loaded.partial,
                    )
                    publishRows()
                    // Rows are already on screen; usage arrives separately so a slow or absent
                    // metrics-server never delays them.
                    if (resource.kind == "Pod") loadMetrics(session, namespaceArg)
                }
                .onFailure { error ->
                    // Rows from an earlier load of this same scope stay; the screen shows the
                    // failure above them instead of replacing data the user was reading.
                    _state.value = _state.value.copy(
                        loading = false,
                        refreshing = false,
                        error = error.toUiError(),
                    )
                }
        }
    }

    /**
     * Reads one page and turns it into rows. Health, sorting and the rest of the per-object work
     * run off the main thread: for 500 objects that is hundreds of status interpretations.
     */
    private suspend fun read(
        session: ClusterSession,
        resource: ApiResource,
        namespaceArg: String?,
        selector: String?,
    ): Loaded {
        var partial = false
        val list = try {
            app.repository.list(session, resource, namespaceArg, labelSelector = selector, limit = PAGE_LIMIT)
        } catch (error: KubeApiException) {
            val clusterWide = resource.namespaced && namespaceArg == null
            if (!clusterWide || !(error.isForbidden || error.isUnauthorized)) throw error
            val (assembled, incomplete) = listPerNamespace(session, resource, selector)
            partial = incomplete
            assembled
        }
        val rows = withContext(Dispatchers.Default) {
            list.items.map { it.toRow(resource.kind) }.sortedWith(ROW_ORDER)
        }
        return Loaded(rows, truncated = list.continueToken != null, partial = partial)
    }

    /** Fallback for a user without cluster-wide list rights: read every visible namespace. */
    private suspend fun listPerNamespace(
        session: ClusterSession,
        resource: ApiResource,
        selector: String?,
    ): Pair<KubeList, Boolean> {
        val namespaces = app.namespaces.value.takeIf { it.isNotEmpty() } ?: session.namespaces
        if (namespaces.isEmpty()) throw KubeApiException(403, "Forbidden", "No namespaces are visible")
        val attempts = coroutineScope {
            namespaces.map { ns ->
                async {
                    runCatchingCancellable {
                        app.repository.list(session, resource, ns, labelSelector = selector, limit = PAGE_LIMIT).items
                    }
                }
            }.awaitAll()
        }
        val items = attempts.flatMap { it.getOrDefault(emptyList()) }
        if (items.isEmpty() && attempts.all { it.isFailure }) {
            throw attempts.first().exceptionOrNull()!!
        }
        return KubeList(items, null, null, null) to attempts.any { it.isFailure }
    }

    private fun JsonObject.toRow(kind: String): ResourceRow = ResourceRow(
        uid = str("metadata/uid") ?: (resourceNamespace().orEmpty() + "|" + resourceName()),
        name = resourceName(),
        namespace = resourceNamespace(),
        resourceVersion = str("metadata/resourceVersion"),
        createdAt = str("metadata/creationTimestamp"),
        health = Status.health(this, kind),
        replicas = long("spec/replicas")?.toInt(),
    )

    /**
     * Fills in per-pod CPU/memory for the namespace the list is scoped to. `Metrics.podMetrics`
     * returns an empty map when the metrics.k8s.io group is not served, so a cluster without
     * metrics-server simply leaves [ListUiState.metrics] empty and the rows render without a usage
     * segment.
     */
    private suspend fun loadMetrics(session: ClusterSession, namespaceArg: String?) {
        val attempt = runCatchingCancellable {
            Metrics.podMetrics(session.connection, app.catalog, namespace = namespaceArg)
        }
        if (session !== app.session) return
        if (attempt.isSuccess) {
            _state.value = _state.value.copy(metrics = attempt.getOrThrow(), metricsError = null)
        } else {
            _state.value = _state.value.copy(metricsError = attempt.exceptionOrNull()?.toUiError())
        }
    }

    /** Puts the rows matching the name filter on screen. */
    private fun publishRows() {
        val query = _search.value.trim()
        val filtered = if (query.isEmpty()) allRows else allRows.filter { it.name.contains(query, ignoreCase = true) }
        _state.value = _state.value.copy(rows = filtered, total = allRows.size)
    }

    private fun namespaceArgument(resource: ApiResource): String? {
        if (!resource.namespaced) return null
        val value = _namespace.value ?: return null
        return if (value == ALL_NAMESPACES) null else value
    }

    /* --------------------------------------------------------------------------------------- */
    /* Mutations                                                                               */
    /* --------------------------------------------------------------------------------------- */

    fun delete(row: ResourceRow, gracePeriodSeconds: Long? = null, onDone: (String) -> Unit) {
        val session = app.session ?: return
        val resource = _state.value.resource ?: return
        viewModelScope.launch {
            runCatching { app.repository.delete(session, resource, row.name, row.namespace, gracePeriodSeconds) }
                .onSuccess {
                    onDone(row.name)
                    load()
                }
                .onFailure { app.notify(it.shortMessage()) }
        }
    }

    fun scale(row: ResourceRow, replicas: Int, onDone: (String) -> Unit) {
        val session = app.session ?: return
        val resource = _state.value.resource ?: return
        viewModelScope.launch {
            runCatching { app.repository.scale(session, resource, row.name, row.namespace, replicas) }
                .onSuccess {
                    onDone(row.name)
                    load()
                }
                .onFailure { app.notify(it.shortMessage()) }
        }
    }

    fun rolloutRestart(row: ResourceRow, onDone: (String) -> Unit) {
        val session = app.session ?: return
        val resource = _state.value.resource ?: return
        viewModelScope.launch {
            runCatching { app.repository.rolloutRestart(session, resource, row.name, row.namespace) }
                .onSuccess {
                    onDone(row.name)
                    load()
                }
                .onFailure { app.notify(it.shortMessage()) }
        }
    }

    /** The current create template, generated from the resource identity on first use. */
    fun createTemplate(): String {
        val resource = _state.value.resource ?: return ""
        val existing = _createYaml.value
        if (existing.isNotBlank()) return existing
        val template = minimalManifest(resource, namespaceArgument(resource))
        setCreateYaml(template)
        return template
    }

    fun submitCreate(onCreated: (String) -> Unit, onError: (Throwable) -> Unit) {
        val session = app.session ?: return
        val body = runCatching { YamlIo.parse(createYaml.value) as? JsonObject }.getOrNull()
        if (body == null) {
            onError(IllegalArgumentException("The YAML could not be parsed"))
            return
        }
        viewModelScope.launch {
            runCatching { app.repository.create(session, body) }
                .onSuccess {
                    val name = body.str("metadata/name").orEmpty()
                    setCreateYaml("")
                    onCreated(name)
                    load()
                }
                .onFailure(onError)
        }
    }

    companion object {
        /** Objects read per list request. A longer list is reported as truncated, not paged. */
        const val PAGE_LIMIT = 500

        /** Namespace first, then name: the order `kubectl get -A` prints. */
        private val ROW_ORDER = compareBy<ResourceRow>({ it.namespace.orEmpty() }, { it.name })

        private const val KEY_SEARCH = "list.search"
        private const val KEY_SELECTOR = "list.selector"
        private const val KEY_CREATE_YAML = "list.createYaml"
    }
}
