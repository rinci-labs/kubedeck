package dev.rafa.kubemobile.ui.events

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.rafa.kubemobile.R
import dev.rafa.kubemobile.data.ClusterSession
import dev.rafa.kubemobile.data.runCatchingCancellable
import dev.rafa.kubemobile.k8s.ApiResource
import dev.rafa.kubemobile.k8s.long
import dev.rafa.kubemobile.k8s.str
import dev.rafa.kubemobile.ui.AppViewModel
import dev.rafa.kubemobile.ui.UiError
import dev.rafa.kubemobile.ui.toUiError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/**
 * One event with the fields the feed renders, resolved once per fetch.
 *
 * Two rows are the same when [uid] and [resourceVersion] are: the server changes the version on
 * every write (a repeated event bumps its count), so that is enough, and it keeps a state update
 * from comparing the full JSON of every event in the feed.
 */
class EventRow(
    val uid: String,
    val resourceVersion: String?,
    val type: String,
    val reason: String,
    val message: String,
    val involvedKind: String,
    val involvedName: String,
    /** The namespace the event itself is stored in, which is what a scoped request selects by. */
    val namespace: String?,
    val count: Long,
    val lastTimestamp: String?,
    val source: String?,
    val object_: JsonObject,
) {
    val isWarning: Boolean get() = type.equals(WARNING_TYPE, true)

    /** The involved object this event was grouped under, matching `kubectl get events` output. */
    val groupLabel: String
        get() = listOfNotNull(involvedKind.ifBlank { null }, involvedName).joinToString("/")
            .ifBlank { "—" }

    override fun equals(other: Any?): Boolean =
        this === other || (other is EventRow && uid == other.uid && resourceVersion == other.resourceVersion)

    override fun hashCode(): Int = 31 * uid.hashCode() + resourceVersion.hashCode()
}

/** The events of one involved object, newest first. */
data class EventGroup(val label: String, val rows: List<EventRow>)

data class EventsUiState(
    /** Newest first. Already limited to [scope] and [warningsOnly] by the server. */
    val rows: List<EventRow> = emptyList(),
    /** [rows] by involved object, most eventful objects first. */
    val groups: List<EventGroup> = emptyList(),
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    /** A failed load. Rows of an earlier successful load of the same question stay beside it. */
    val error: UiError? = null,
    val scope: String? = null,
    val warningsOnly: Boolean = false,
    val grouped: Boolean = true,
    /** The cluster has more events than [EventsViewModel.MAX_EVENTS]; the feed is a part of them. */
    val capped: Boolean = false,
)

class EventsViewModel(
    private val app: AppViewModel,
) : ViewModel() {

    private val _state = MutableStateFlow(EventsUiState())
    val state: StateFlow<EventsUiState> = _state.asStateFlow()

    private var loadJob: Job? = null

    /**
     * The cluster the feed was read from. Navigation keeps this view model while its tab is saved,
     * so it can come back after a cluster switch still holding the other cluster's events.
     */
    private var boundProfileId: String? = null

    /** Namespaces seen in the last cluster-wide feed, for when the namespace list itself is denied. */
    private var feedNamespaces: List<String> = emptyList()

    /** Loads the feed if there is none for the connected cluster yet. */
    fun start() {
        val profileId = app.session?.profile?.id ?: return
        if (boundProfileId != profileId) {
            boundProfileId = profileId
            loadJob?.cancel()
            feedNamespaces = emptyList()
            // The namespace scope belongs to the other cluster; how the feed is viewed does not.
            val previous = _state.value
            _state.value = EventsUiState(warningsOnly = previous.warningsOnly, grouped = previous.grouped)
            load()
        } else if (_state.value.rows.isEmpty()) {
            load()
        }
    }

    fun setScope(namespace: String?) = ask(scope = namespace, warningsOnly = _state.value.warningsOnly)

    fun setWarningsOnly(value: Boolean) = ask(scope = _state.value.scope, warningsOnly = value)

    fun setGrouped(value: Boolean) {
        _state.value = _state.value.copy(grouped = value)
    }

    fun refresh() = load()

    fun retry() = load()

    /**
     * Changes what the server is asked for. Rows already here that also answer a narrower question
     * stay on screen while it is asked, so tapping a filter does not blank the feed; rows of any
     * other question are dropped, because they would be shown under a scope they are not from.
     */
    private fun ask(scope: String?, warningsOnly: Boolean) {
        val previous = _state.value
        if (scope == previous.scope && warningsOnly == previous.warningsOnly) return
        val narrower = (previous.scope == null || previous.scope == scope) &&
            (!previous.warningsOnly || warningsOnly)
        val kept = if (narrower) {
            previous.rows.filter { (scope == null || it.namespace == scope) && (!warningsOnly || it.isWarning) }
        } else {
            emptyList()
        }
        _state.value = previous.copy(
            scope = scope,
            warningsOnly = warningsOnly,
            rows = kept,
            groups = groupsOf(kept),
            capped = false,
        )
        load()
    }

    private fun load() {
        val session = app.session ?: return
        val eventsResource = app.catalog.forResource("events", "")
            ?: app.catalog.forResource("events")
            ?: run {
                _state.value = _state.value.copy(
                    loading = false,
                    refreshing = false,
                    error = UiError(
                        R.string.error_generic_title,
                        "Events are not exposed by this API server",
                        null,
                    ),
                )
                return
            }
        val asked = _state.value
        loadJob?.cancel()
        _state.value = asked.copy(
            loading = asked.rows.isEmpty(),
            refreshing = asked.rows.isNotEmpty(),
            error = null,
        )
        loadJob = viewModelScope.launch {
            // Cancellation must leave this block as cancellation: a load that was replaced would
            // otherwise report "failed" over the result of the load that replaced it.
            runCatchingCancellable { read(session, eventsResource, asked.scope, asked.warningsOnly) }
                .onSuccess { feed ->
                    if (asked.scope == null) {
                        feedNamespaces = feed.rows.mapNotNull { it.namespace }.distinct().sorted()
                    }
                    _state.value = _state.value.copy(
                        rows = feed.rows,
                        groups = feed.groups,
                        capped = feed.capped,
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

    /** What one read of the feed produced, ready to show. */
    private class Feed(val rows: List<EventRow>, val groups: List<EventGroup>, val capped: Boolean)

    /**
     * Reads the events the scope and filter select, both applied by the server, so a namespace or
     * "warnings only" costs a small request instead of the whole cluster's events.
     *
     * A list is returned in storage order, not by time, so one page of a busy cluster is not "the
     * latest 500". Pages are followed until the list ends or [MAX_EVENTS] is reached, and only then
     * sorted; reaching the limit is reported, since the newest event may lie beyond it.
     */
    private suspend fun read(
        session: ClusterSession,
        resource: ApiResource,
        scope: String?,
        warningsOnly: Boolean,
    ): Feed {
        val items = ArrayList<JsonObject>()
        var token: String? = null
        do {
            val page = app.repository.list(
                session,
                resource,
                namespace = scope,
                fieldSelector = if (warningsOnly) WARNING_SELECTOR else null,
                limit = PAGE_LIMIT,
                continueToken = token,
            )
            items += page.items
            token = page.continueToken
        } while (token != null && items.size < MAX_EVENTS)
        val capped = token != null
        return withContext(Dispatchers.Default) {
            val rows = items.map { it.toRow() }.sortedByDescending { it.lastTimestamp.orEmpty() }
            Feed(rows, groupsOf(rows), capped)
        }
    }

    /** Events grouped by involved object, most eventful objects first. */
    private fun groupsOf(rows: List<EventRow>): List<EventGroup> =
        rows.groupBy { it.groupLabel }
            .map { (label, events) -> EventGroup(label, events) }
            .sortedByDescending { it.rows.size }

    private fun JsonObject.toRow(): EventRow {
        val involvedKind = str("involvedObject/kind").orEmpty()
        val involvedName = str("involvedObject/name").orEmpty()
        return EventRow(
            uid = str("metadata/uid")
                ?: listOfNotNull(
                    str("metadata/namespace"),
                    involvedKind,
                    involvedName,
                    str("reason"),
                    str("lastTimestamp"),
                ).joinToString("|"),
            resourceVersion = str("metadata/resourceVersion"),
            type = str("type") ?: "Normal",
            reason = str("reason").orEmpty(),
            message = str("message").orEmpty(),
            involvedKind = involvedKind,
            involvedName = involvedName,
            namespace = str("metadata/namespace"),
            count = long("count") ?: 1L,
            lastTimestamp = str("lastTimestamp")
                ?: str("eventTime")
                ?: str("metadata/creationTimestamp"),
            source = str("source/component") ?: str("reportingComponent"),
            object_ = this,
        )
    }

    fun copyText(): String = _state.value.rows.joinToString("\n") { row ->
        "${row.lastTimestamp.orEmpty()} ${row.type} ${row.involvedKind}/${row.involvedName}: ${row.reason} ${row.message}"
    }

    /** Namespaces seen in the cluster-wide feed, for the scope sheet (no extra API call). */
    fun namespacesInFeed(): List<String> = feedNamespaces

    companion object {
        /** Events read per request. */
        private const val PAGE_LIMIT = 500

        /** Where following pages stops: enough to scan, small enough to sort and hold on a phone. */
        const val MAX_EVENTS = 2_000

        /** Field selector for the "warnings only" filter; `type` is a selectable field of Event. */
        private const val WARNING_SELECTOR = "type=$WARNING_TYPE"
    }
}

/** The `type` of an event that reports a problem; the other value is `Normal`. */
private const val WARNING_TYPE = "Warning"
