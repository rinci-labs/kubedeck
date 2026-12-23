package dev.rafa.kubemobile.ui

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.rafa.kubemobile.update.GithubRelease
import dev.rafa.kubemobile.update.UpdateManager
import dev.rafa.kubemobile.update.UpdateResult
import kotlinx.coroutines.flow.first
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.rafa.kubemobile.config.ClusterProfile
import dev.rafa.kubemobile.data.ClusterSession
import dev.rafa.kubemobile.data.ClusterStore
import dev.rafa.kubemobile.data.KubeRepository
import dev.rafa.kubemobile.data.connectsLike
import dev.rafa.kubemobile.data.runCatchingCancellable
import dev.rafa.kubemobile.k8s.cloud.CloudTokens
import dev.rafa.kubemobile.k8s.ApiCatalog
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val Context.appDataStore: DataStore<Preferences> by preferencesDataStore(name = "app_preferences")
private val KEY_LAST_UPDATE_CHECK = longPreferencesKey("last_update_check")

/** Lifecycle of the one live connection the app keeps to the active cluster. */
sealed interface SessionState {
    data object Idle : SessionState
    data class Connecting(val profile: ClusterProfile) : SessionState
    data class Ready(val session: ClusterSession, val catalog: ApiCatalog) : SessionState
    data class Failed(val profile: ClusterProfile?, val error: UiError) : SessionState
}

/**
 * Holds the cluster store, the repository and the single live [ClusterSession]. Every screen reads
 * its data through here so a cluster switch is one state change instead of a cache invalidation
 * cascade. Screen-local state (log buffers, editors, forwards) lives in the per-screen view models.
 */
class AppViewModel(application: Application) : AndroidViewModel(application) {

    val store = ClusterStore(application)
    val repository = KubeRepository(application, viewModelScope)

    val updateManager = UpdateManager(application)

    private val _updateAvailable = MutableStateFlow<GithubRelease?>(null)
    val updateAvailable: StateFlow<GithubRelease?> = _updateAvailable.asStateFlow()

    init {
        viewModelScope.launch {
            checkUpdateIfDue()
        }
    }

    private suspend fun checkUpdateIfDue() {
        val now = System.currentTimeMillis()
        val prefs = runCatching { getApplication<Application>().appDataStore.data.first() }.getOrNull()
        val lastCheck = prefs?.get(KEY_LAST_UPDATE_CHECK) ?: 0L
        if (now - lastCheck >= 24 * 60 * 60 * 1000L) {
            val result = updateManager.checkForUpdate()
            runCatching {
                getApplication<Application>().appDataStore.edit { it[KEY_LAST_UPDATE_CHECK] = now }
            }
            if (result is UpdateResult.Available) {
                _updateAvailable.value = result.release
            }
        }
    }

    fun setUpdateAvailable(release: GithubRelease?) {
        _updateAvailable.value = release
    }

    private val _profiles = MutableStateFlow<List<ClusterProfile>>(emptyList())
    val profiles: StateFlow<List<ClusterProfile>> = _profiles.asStateFlow()

    /**
     * False until the stored clusters were read once. Until then an empty [profiles] says nothing:
     * the store is decrypted off the main thread, so the list arrives a moment after launch, and a
     * screen that took "empty" for "none" would flash its no-clusters state at every start.
     */
    private val _profilesLoaded = MutableStateFlow(false)
    val profilesLoaded: StateFlow<Boolean> = _profilesLoaded.asStateFlow()

    val activeId: StateFlow<String?> =
        store.activeId.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _sessionState = MutableStateFlow<SessionState>(SessionState.Idle)
    val sessionState: StateFlow<SessionState> = _sessionState.asStateFlow()

    init {
        viewModelScope.launch {
            store.profiles.collect { stored ->
                // The list first, the flag second: nobody may see "loaded" beside the old list.
                _profiles.value = stored
                _profilesLoaded.value = true
            }
        }
        viewModelScope.launch {
            repository.catalogRefreshed.collect { refreshed ->
                // A session opened from a stored snapshot was found to serve something else. Its
                // catalog is already replaced; publishing it again is what makes the screens look.
                if (refreshed === session) _sessionState.value = SessionState.Ready(refreshed, refreshed.catalog)
            }
        }
    }

    private val _namespaces = MutableStateFlow<List<String>>(emptyList())
    val namespaces: StateFlow<List<String>> = _namespaces.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    /** Namespace choice per cluster and resource, kept in memory for the life of the process. */
    private val namespaceChoice = HashMap<String, String?>()

    /**
     * The namespace chosen on the Browse tab, per cluster. A single value rather than one per
     * resource: Browse picks the namespace *before* a kind is opened, and that choice is the
     * default the resource list inherits.
     */
    private val browseNamespaces = HashMap<String, String?>()

    /** Resource kinds opened on a cluster, most recent first. Drives the Browse "Recent" section. */
    private val recentKinds = HashMap<String, ArrayDeque<String>>()

    /**
     * Bumped every time a kind is opened, so a screen that reads the plain [recentKinds] map can
     * still react: Browse stays mounted on the back stack, and a value it captured on first
     * composition would otherwise never change.
     */
    private val _recentVersion = MutableStateFlow(0L)
    val recentVersion: StateFlow<Long> = _recentVersion.asStateFlow()

    private val connectLock = Mutex()
    private var namespaceJob: Job? = null

    /**
     * The cluster in use: the connected one, else the one last made active, else the first stored.
     * The stored copy is preferred over the one the session was opened with, which keeps the name
     * and default namespace it had at that moment and so misses an edit made while connected.
     */
    val activeProfile: ClusterProfile?
        get() {
            val live = session?.profile
            val stored = profiles.value
            val wanted = live?.id ?: activeId.value
            return stored.firstOrNull { it.id == wanted } ?: live ?: stored.firstOrNull()
        }

    val session: ClusterSession?
        get() = (sessionState.value as? SessionState.Ready)?.session

    val catalog: ApiCatalog
        get() = (sessionState.value as? SessionState.Ready)?.catalog ?: ApiCatalog.EMPTY

    /** True once a session exists and discovery answered. */
    val isConnected: Boolean get() = session != null

    fun profileById(id: String?): ClusterProfile? = profiles.value.firstOrNull { it.id == id }

    fun notify(message: String) {
        _messages.tryEmit(message)
    }

    /** Fire-and-forget connect used by retry buttons; failures land in [sessionState]. */
    fun connectInBackground(profile: ClusterProfile, forceDiscovery: Boolean = false) {
        viewModelScope.launch {
            runCatchingCancellable { connect(profile, forceDiscovery) }.onFailure { notify(it.shortMessage()) }
        }
    }

    /* --------------------------------------------------------------------------------------- */
    /* Connection                                                                               */
    /* --------------------------------------------------------------------------------------- */

    /**
     * Opens (or reuses) the session for [profile] and loads discovery. Concurrent callers share the
     * same attempt. On success the profile is marked active and its namespace list is refreshed.
     *
     * The live session is reused only while it still connects the way [profile] says. After an
     * edit to the address, the TLS settings or a credential it does not, and a new one is opened.
     */
    suspend fun connect(profile: ClusterProfile, forceDiscovery: Boolean = false): ClusterSession {
        if (!forceDiscovery) liveSessionFor(profile)?.let { return it }
        return connectLock.withLock {
            if (!forceDiscovery) liveSessionFor(profile)?.let { return@withLock it }
            _sessionState.value = SessionState.Connecting(profile)
            val loaded = try {
                repository.session(profile, forceDiscovery)
            } catch (error: Throwable) {
                _sessionState.value = SessionState.Failed(profile, error.toUiError(discovery = true))
                throw error
            }
            _sessionState.value = SessionState.Ready(loaded, loaded.catalog)
            // Bookkeeping only: the session is ready without it, so the caller does not wait for
            // the store to be decrypted and encrypted again.
            viewModelScope.launch { runCatchingCancellable { store.markUsed(profile.id) } }
            refreshNamespaces(loaded)
            loaded
        }
    }

    private fun liveSessionFor(profile: ClusterProfile): ClusterSession? =
        session?.takeIf { it.profile.connectsLike(profile) }

    fun refreshNamespaces(target: ClusterSession? = session) {
        val cluster = target ?: return
        namespaceJob?.cancel()
        namespaceJob = viewModelScope.launch {
            val values = runCatchingCancellable { cluster.loadNamespaces() }.getOrNull() ?: cluster.namespaces
            if (cluster === session) _namespaces.value = values
        }
    }

    fun disconnect() {
        _sessionState.value = SessionState.Idle
        _namespaces.value = emptyList()
    }

    /** Drops the active cluster's stored discovery, session and HTTP clients, then connects again. */
    fun reloadDiscovery() {
        val profile = activeProfile ?: return
        repository.invalidate(profile.id)
        viewModelScope.launch {
            runCatching { connect(profile, forceDiscovery = true) }
                .onSuccess { notify(getApplication<Application>().getString(dev.rafa.kubemobile.R.string.settings_discovery_reloaded)) }
                .onFailure { notify(it.shortMessage()) }
        }
    }

    fun invalidateActive() {
        activeProfile?.let { repository.invalidate(it.id) }
    }

    /* --------------------------------------------------------------------------------------- */
    /* Namespace memory                                                                         */
    /* --------------------------------------------------------------------------------------- */

    fun rememberedNamespace(resourceKey: String, clusterId: String?): String? =
        clusterId?.let { namespaceChoice["$it|$resourceKey"] }

    fun rememberNamespace(resourceKey: String, clusterId: String?, namespace: String?) {
        if (clusterId == null) return
        namespaceChoice["$clusterId|$resourceKey"] = namespace
    }

    /** The namespace Browse is scoped to on this cluster, if one was chosen. */
    fun browseNamespace(clusterId: String?): String? = clusterId?.let { browseNamespaces[it] }

    fun rememberBrowseNamespace(clusterId: String?, namespace: String?) {
        if (clusterId == null) return
        browseNamespaces[clusterId] = namespace
    }

    /** Kinds opened on this cluster, newest first, so Browse can lead with what was just used. */
    fun recentResourceKeys(clusterId: String?): List<String> {
        val deque = clusterId?.let { recentKinds[it] } ?: return emptyList()
        return deque.toList()
    }

    fun rememberOpenedKind(clusterId: String?, resourceKey: String) {
        if (clusterId == null || resourceKey.isBlank()) return
        val deque = recentKinds.getOrPut(clusterId) { ArrayDeque() }
        deque.remove(resourceKey)
        deque.addFirst(resourceKey)
        while (deque.size > RECENT_KIND_LIMIT) deque.removeLast()
        _recentVersion.value++
    }

    /* --------------------------------------------------------------------------------------- */
    /* Profile mutations                                                                        */
    /* --------------------------------------------------------------------------------------- */

    suspend fun setActive(id: String) {
        store.setActive(id)
        val profile = profileById(id) ?: return
        runCatchingCancellable { connect(profile) }.onFailure { notify(it.shortMessage()) }
    }

    /**
     * Stores imported or added clusters. One that replaces a stored cluster and connects
     * differently (a new token, another CA) gets the same treatment as an edit, so the old
     * credential is not what a live session keeps using.
     */
    suspend fun upsert(profiles: List<ClusterProfile>): List<ClusterProfile> {
        val before = this.profiles.value.associateBy { it.id }
        val saved = store.upsert(profiles)
        saved.forEach { profile ->
            val replaced = before[profile.id] ?: return@forEach
            if (!replaced.connectsLike(profile)) rebuildConnection(profile)
        }
        return saved
    }

    /** Drops everything built from a profile's old values and, if it is the live one, opens it again. */
    private fun rebuildConnection(profile: ClusterProfile) {
        val live = session?.profile?.id == profile.id
        repository.invalidate(profile.id)
        CloudTokens.forget(profile.id)
        // Not awaited: the change is saved, and a failure to connect is the session's to report.
        if (live) connectInBackground(profile)
    }

    /**
     * Saves an edited profile. When the edit changes how the cluster is reached or signed in to
     * (TLS verification, a certificate, a token, the cloud credential), everything built from the
     * old values is dropped and a live session is opened again, so the change takes effect now
     * and not at the next launch. A new name or default namespace needs none of that.
     */
    suspend fun update(profile: ClusterProfile) {
        val stored = profileById(profile.id)
        val live = session?.profile?.takeIf { it.id == profile.id }
        store.update(profile)
        val connectsAsBefore = stored != null && stored.connectsLike(profile) &&
            (live == null || live.connectsLike(profile))
        if (!connectsAsBefore) rebuildConnection(profile)
    }

    suspend fun updateProfile(profile: ClusterProfile) = update(profile)

    /** Flips TLS verification and rebuilds the connection, since the trust manager changed. */
    fun updateTlsVerification(profile: ClusterProfile, skipVerification: Boolean) {
        viewModelScope.launch {
            runCatching { update(profile.copy(insecureSkipTlsVerify = skipVerification)) }
                .onFailure { notify(it.shortMessage()) }
        }
    }

    /** Deletes a cluster's credentials and cached discovery, then reports the display name. */
    fun forget(profile: ClusterProfile, onDone: (String) -> Unit) {
        viewModelScope.launch {
            runCatching {
                repository.invalidate(profile.id)
                CloudTokens.forget(profile.id)
                store.remove(profile.id)
                if (session?.profile?.id == profile.id) disconnect()
            }.onSuccess { onDone(profile.name) }
                .onFailure { notify(it.shortMessage()) }
        }
    }

    suspend fun removeProfile(id: String) {
        repository.invalidate(id)
        CloudTokens.forget(id)
        store.remove(id)
        if (session?.profile?.id == id) disconnect()
    }

    companion object {
        /** How many recently-opened kinds the Browse tab remembers per cluster. */
        private const val RECENT_KIND_LIMIT = 6
    }
}
