package dev.rafa.kubemobile.ui.flux

import dev.rafa.kubemobile.data.ClusterSession
import dev.rafa.kubemobile.data.runCatchingCancellable
import dev.rafa.kubemobile.k8s.ApiResource
import dev.rafa.kubemobile.k8s.KubeApiException
import dev.rafa.kubemobile.ui.AppViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject

/**
 * List requests one dashboard load keeps in flight at once, across all of its kinds. The Flux and
 * Argo CD dashboards read several kinds together, and each may fan out over every namespace.
 */
internal const val DASHBOARD_PARALLEL_REQUESTS = 8

/** Objects asked for per list request; the dashboards show one page of each kind. */
private const val DASHBOARD_PAGE_LIMIT = 500

/**
 * Every object of [resource] the user may see, and whether some namespaces had to be left out.
 *
 * The cluster-wide list is tried first. Only when the server refuses it (401 or 403) are the
 * visible namespaces read one by one: that is the case of a user with rights in some namespaces
 * only. A timeout or a server error would fail the same way in every namespace, so it is reported
 * as it is instead of being multiplied.
 *
 * [gate] is shared by all the kinds of one dashboard load, so the bound holds for the load as a
 * whole. It is the same fallback the resource list uses, shared here by the two GitOps dashboards.
 */
internal suspend fun listAcrossNamespaces(
    app: AppViewModel,
    session: ClusterSession,
    resource: ApiResource,
    gate: Semaphore,
): Pair<List<JsonObject>, Boolean> {
    val refusal = try {
        val list = gate.withPermit {
            app.repository.list(session, resource, null, limit = DASHBOARD_PAGE_LIMIT)
        }
        return list.items to false
    } catch (error: KubeApiException) {
        if (!resource.namespaced || !(error.isForbidden || error.isUnauthorized)) throw error
        error
    }
    val namespaces = app.namespaces.value.ifEmpty { session.namespaces }
    if (namespaces.isEmpty()) throw refusal
    val attempts = coroutineScope {
        namespaces.map { namespace ->
            async {
                runCatchingCancellable {
                    gate.withPermit {
                        app.repository.list(session, resource, namespace, limit = DASHBOARD_PAGE_LIMIT)
                    }.items
                }
            }
        }.awaitAll()
    }
    if (attempts.all { it.isFailure }) throw attempts.first().exceptionOrNull()!!
    return attempts.flatMap { it.getOrDefault(emptyList()) } to attempts.any { it.isFailure }
}
