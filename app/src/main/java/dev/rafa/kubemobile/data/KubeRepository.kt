package dev.rafa.kubemobile.data

import dev.rafa.kubemobile.config.ClusterProfile
import dev.rafa.kubemobile.k8s.ApiCatalog
import dev.rafa.kubemobile.k8s.ApiResource
import dev.rafa.kubemobile.k8s.ClientFactory
import dev.rafa.kubemobile.k8s.Discovery
import dev.rafa.kubemobile.k8s.KubeConnection
import dev.rafa.kubemobile.k8s.KubeJson
import dev.rafa.kubemobile.k8s.KubeList
import dev.rafa.kubemobile.k8s.arrayAt
import dev.rafa.kubemobile.k8s.objAt
import dev.rafa.kubemobile.k8s.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/**
 * Whether two versions of a cluster's profile reach the API server and sign in to it the same way.
 * A name, a default namespace or a timestamp can change under a session without it noticing. Any
 * other difference means the client, and what was discovered through it, belong to the old values.
 */
internal fun ClusterProfile.connectsLike(other: ClusterProfile): Boolean =
    this == other.copy(
        name = name,
        contextName = contextName,
        namespace = namespace,
        source = source,
        createdAt = createdAt,
        lastUsedAt = lastUsedAt,
    )

/** A live connection plus its discovery snapshot and the namespaces it can see. */
class ClusterSession(
    val profile: ClusterProfile,
    val connection: KubeConnection,
    /** Written by discovery on a background thread, read by every screen. */
    @Volatile var catalog: ApiCatalog = ApiCatalog.EMPTY,
) {
    var namespaces: List<String> = emptyList()
        private set

    suspend fun loadNamespaces(): List<String> {
        val list = NamespacedRepository(connection).list("namespaces", null)
        namespaces = list.items.mapNotNull { it.str("metadata/name") }.sorted()
        return namespaces
    }

    fun rememberNamespaces(values: List<String>) {
        namespaces = values
    }
}

/** Thin wrapper so the session can prefetch namespaces before the repository is constructed. */
internal class NamespacedRepository(private val connection: KubeConnection) {
    suspend fun list(resource: String, namespace: String?): KubeList =
        KubeList.from(connection.get("/api/v1" + (namespace?.let { "/namespaces/$it" } ?: "") + "/$resource"))
}

/**
 * Central access point for every cluster operation the app performs. Owns the sessions and their
 * discovery snapshots, so switching back to a cluster costs no new handshake or discovery.
 *
 * [refreshScope] runs the discovery refreshes that outlive the call which started them.
 */
class KubeRepository(
    private val context: android.content.Context,
    private val refreshScope: CoroutineScope,
    private val clientFactory: ClientFactory = ClientFactory.shared,
) {

    /** Guarded by itself: it is read and changed from the main thread and from IO threads. */
    private val sessions = HashMap<String, ClusterSession>()
    private val catalogFiles = File(context.filesDir, "discovery").apply { mkdirs() }

    private val _catalogRefreshed = MutableSharedFlow<ClusterSession>(extraBufferCapacity = REFRESH_BUFFER)

    /**
     * Sessions whose [ClusterSession.catalog] was replaced after they were handed out, because a
     * background refresh found the cluster serving something else than the stored snapshot said.
     */
    val catalogRefreshed: SharedFlow<ClusterSession> = _catalogRefreshed.asSharedFlow()

    private fun catalogFile(clusterId: String): File = File(catalogFiles, "$clusterId.json")

    /** Returns (or creates) the session for a profile, loading discovery on first use. */
    suspend fun session(profile: ClusterProfile, forceDiscovery: Boolean = false): ClusterSession =
        withContext(Dispatchers.IO) {
            // Same cluster, but a new address, TLS setting or credential: a session built for the
            // old values must not answer for the new ones.
            val outdated = synchronized(sessions) { sessions[profile.id] }
                ?.takeIf { !it.profile.connectsLike(profile) }
            if (outdated != null) invalidate(profile.id)

            val session = synchronized(sessions) {
                sessions.getOrPut(profile.id) { ClusterSession(profile, KubeConnection(profile, clientFactory)) }
            }
            if (forceDiscovery || session.catalog === ApiCatalog.EMPTY) loadCatalog(session, forceDiscovery)
            session
        }

    /**
     * Gives a session its catalog. A stored snapshot is used whatever its age, so a cluster that
     * was opened before is usable at once; past [CATALOG_TTL_MS] it is also checked against the
     * cluster in the background. Only a first visit, or a forced reload, waits for discovery.
     */
    private suspend fun loadCatalog(session: ClusterSession, force: Boolean) {
        val file = catalogFile(session.profile.id)
        val stored = if (force) null else readCatalog(file)
        if (stored != null) {
            session.catalog = stored
            // Started only now that the snapshot is in place, so the refresh can only replace it.
            if (System.currentTimeMillis() - file.lastModified() >= CATALOG_TTL_MS) refreshInBackground(session)
            return
        }
        val catalog = try {
            Discovery.load(session.connection)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            // Offline or forbidden discovery: fall back to a cached snapshot if one exists.
            session.catalog = readCatalog(file) ?: throw e
            return
        }
        runCatching { file.writeText(encodeCatalog(catalog)) }
        session.catalog = catalog
    }

    private fun readCatalog(file: File): ApiCatalog? =
        if (file.isFile) runCatching { decodeCatalog(file.readText()) }.getOrNull() else null

    /**
     * Runs discovery for a session that was started from an expired snapshot. A failure changes
     * nothing: the snapshot stays in use, as it would have if discovery had failed up front.
     */
    private fun refreshInBackground(session: ClusterSession) {
        refreshScope.launch(Dispatchers.IO) {
            val fresh = runCatchingCancellable { Discovery.load(session.connection) }.getOrNull() ?: return@launch
            val clusterId = session.profile.id
            synchronized(sessions) {
                // The cluster was removed or its settings changed while the answer was on its way:
                // what came back describes a session nobody holds, and must not be stored.
                if (sessions[clusterId] !== session) return@launch
                runCatching { catalogFile(clusterId).writeText(encodeCatalog(fresh)) }
            }
            if (fresh != session.catalog) {
                session.catalog = fresh
                _catalogRefreshed.tryEmit(session)
            }
        }
    }

    private fun encodeCatalog(catalog: ApiCatalog): String = buildJsonObject {
        put("coreVersions", JsonArray(catalog.coreVersions.map { JsonPrimitive(it) }))
        put(
            "groups",
            JsonArray(
                catalog.groups.map { group ->
                    buildJsonObject {
                        put("name", JsonPrimitive(group.name))
                        put("preferredVersion", JsonPrimitive(group.preferredVersion))
                        put("versions", JsonArray(group.versions.map { JsonPrimitive(it) }))
                    }
                },
            ),
        )
        put(
            "resources",
            JsonArray(
                catalog.resources.map { resource ->
                    buildJsonObject {
                        put("group", JsonPrimitive(resource.group))
                        put("version", JsonPrimitive(resource.version))
                        put("name", JsonPrimitive(resource.name))
                        put("kind", JsonPrimitive(resource.kind))
                        put("namespaced", JsonPrimitive(resource.namespaced))
                        resource.singularName?.let { put("singularName", JsonPrimitive(it)) }
                        put("verbs", JsonArray(resource.verbs.map { JsonPrimitive(it) }))
                        put("shortNames", JsonArray(resource.shortNames.map { JsonPrimitive(it) }))
                        put("categories", JsonArray(resource.categories.map { JsonPrimitive(it) }))
                    }
                },
            ),
        )
    }.toString()

    private fun decodeCatalog(text: String): ApiCatalog {
        val root = KubeJson.parseToJsonElement(text) as JsonObject
        val coreVersions = root.arrayAt("coreVersions")?.mapNotNull { it.toString().trim('"') }.orEmpty()
        val groups = root.arrayAt("groups")?.mapNotNull { it as? JsonObject }?.mapNotNull { group ->
            val name = group.str("name") ?: return@mapNotNull null
            dev.rafa.kubemobile.k8s.ApiGroup(
                name = name,
                preferredVersion = group.str("preferredVersion") ?: return@mapNotNull null,
                versions = group.arrayAt("versions")?.mapNotNull { it.toString().trim('"') }.orEmpty(),
            )
        }.orEmpty()
        val resources = root.arrayAt("resources")?.mapNotNull { it as? JsonObject }?.mapNotNull { r ->
            val name = r.str("name") ?: return@mapNotNull null
            val kind = r.str("kind") ?: return@mapNotNull null
            ApiResource(
                group = r.str("group").orEmpty(),
                version = r.str("version").orEmpty(),
                name = name,
                singularName = r.str("singularName"),
                kind = kind,
                namespaced = r["namespaced"].toString() == "true",
                verbs = r.arrayAt("verbs")?.mapNotNull { it.toString().trim('"') }?.toSet().orEmpty(),
                shortNames = r.arrayAt("shortNames")?.mapNotNull { it.toString().trim('"') }.orEmpty(),
                categories = r.arrayAt("categories")?.mapNotNull { it.toString().trim('"') }.orEmpty(),
            )
        }.orEmpty()
        return ApiCatalog(coreVersions, groups, resources)
    }

    /**
     * Forgets what was built for a cluster: its session, its HTTP clients and its stored discovery.
     * For when the credentials or TLS settings changed, the cluster was removed, or the user asked
     * for discovery to be reloaded. Changing an object in the cluster is no reason to call this.
     *
     * Without an id, the sessions and clients of every cluster go; stored discovery is kept.
     */
    fun invalidate(clusterId: String? = null) {
        clientFactory.invalidate(clusterId)
        synchronized(sessions) {
            if (clusterId == null) {
                sessions.clear()
            } else {
                sessions.remove(clusterId)
                catalogFile(clusterId).delete()
            }
        }
    }

    /**
     * Called after a successful change to an object of [resource]. Only a CustomResourceDefinition
     * or an APIService adds or removes API resources; after one changed, the stored snapshot no
     * longer describes the cluster, so the next session discovers it again. Any other object leaves
     * discovery, the session and the clients as they are.
     */
    private fun discoveryMayHaveChanged(session: ClusterSession, resource: ApiResource) {
        val definesApis = when (resource.group) {
            "apiextensions.k8s.io" -> resource.name == "customresourcedefinitions"
            "apiregistration.k8s.io" -> resource.name == "apiservices"
            else -> false
        }
        if (!definesApis) return
        val clusterId = session.profile.id
        synchronized(sessions) {
            sessions.remove(clusterId)
            catalogFile(clusterId).delete()
        }
    }

    /* --------------------------------------------------------------------------------------- */
    /* Resource operations                                                                      */
    /* --------------------------------------------------------------------------------------- */

    suspend fun list(
        session: ClusterSession,
        resource: ApiResource,
        namespace: String? = null,
        labelSelector: String? = null,
        fieldSelector: String? = null,
        limit: Int = 500,
        continueToken: String? = null,
    ): KubeList = withContext(Dispatchers.IO) {
        val query = buildMap {
            limit.takeIf { it > 0 }?.let { put("limit", it.toString()) }
            labelSelector?.takeIf { it.isNotBlank() }?.let { put("labelSelector", it) }
            fieldSelector?.takeIf { it.isNotBlank() }?.let { put("fieldSelector", it) }
            continueToken?.let { put("continue", it) }
        }
        KubeList.from(session.connection.get(resource.basePath(namespace), query))
    }

    suspend fun get(session: ClusterSession, resource: ApiResource, name: String, namespace: String? = null): JsonObject =
        session.connection.get("${resource.basePath(namespace)}/$name") as? JsonObject
            ?: error("Empty response for ${resource.kind}/$name")

    suspend fun rawYaml(session: ClusterSession, resource: ApiResource, name: String, namespace: String? = null): String {
        val obj = get(session, resource, name, namespace)
        return dev.rafa.kubemobile.k8s.YamlIo.toYaml(obj)
    }

    suspend fun create(session: ClusterSession, obj: JsonObject, namespace: String? = null): JsonObject {
        val kind = obj.str("kind").orEmpty()
        val resource = session.catalog.forKind(kind) ?: error("Unknown kind $kind")
        val effectiveNamespace = namespace ?: obj.str("metadata/namespace")
        val created = session.connection.post(resource.collectionPath(effectiveNamespace), obj) as? JsonObject
            ?: JsonObject(emptyMap())
        discoveryMayHaveChanged(session, resource)
        return created
    }

    suspend fun apply(session: ClusterSession, obj: JsonObject): ApplyOutcome {
        val apiVersion = obj.str("apiVersion").orEmpty()
        val kind = obj.str("kind").orEmpty()
        val name = obj.str("metadata/name") ?: error("metadata.name is required")
        val resource = session.catalog.forKind(kind) ?: error("Unknown kind $kind")
        val namespace = obj.str("metadata/namespace")
        val outcome = try {
            val created = session.connection.post(
                resource.collectionPath(namespace),
                obj,
            )
            ApplyOutcome.Created(created as? JsonObject ?: obj)
        } catch (e: dev.rafa.kubemobile.k8s.KubeApiException) {
            if (!e.isConflict) throw e
            val updated = session.connection.put("${resource.basePath(namespace)}/$name", obj)
            ApplyOutcome.Updated(updated as? JsonObject ?: obj)
        }
        discoveryMayHaveChanged(session, resource)
        return outcome
    }

    suspend fun replace(session: ClusterSession, obj: JsonObject): JsonObject {
        val kind = obj.str("kind").orEmpty()
        val name = obj.str("metadata/name") ?: error("metadata.name is required")
        val namespace = obj.str("metadata/namespace")
        val resource = session.catalog.forKind(kind) ?: error("Unknown kind $kind")
        val replaced = session.connection.put("${resource.basePath(namespace)}/$name", obj) as? JsonObject ?: obj
        discoveryMayHaveChanged(session, resource)
        return replaced
    }

    suspend fun delete(
        session: ClusterSession,
        resource: ApiResource,
        name: String,
        namespace: String? = null,
        gracePeriodSeconds: Long? = null,
    ) {
        val body = gracePeriodSeconds?.let {
            buildJsonObject {
                put("apiVersion", JsonPrimitive("v1"))
                put("kind", JsonPrimitive("DeleteOptions"))
                put("gracePeriodSeconds", JsonPrimitive(it))
            }
        }
        session.connection.delete("${resource.basePath(namespace)}/$name", body)
        discoveryMayHaveChanged(session, resource)
    }

    /** Merge-patches a single field path on an object. */
    suspend fun patchField(
        session: ClusterSession,
        resource: ApiResource,
        name: String,
        namespace: String?,
        field: String,
        value: JsonElement,
    ): JsonObject {
        val body = buildJsonObject { put(field, value) }
        val patched = session.connection.patch(
            "${resource.basePath(namespace)}/$name",
            body,
            KubeConnection.MERGE_PATCH,
        ) as? JsonObject ?: JsonObject(emptyMap())
        discoveryMayHaveChanged(session, resource)
        return patched
    }

    /** Sets `spec.replicas` through the `scale` subresource so HPA-managed workloads stay sane. */
    suspend fun scale(session: ClusterSession, resource: ApiResource, name: String, namespace: String?, replicas: Int) {
        val body = buildJsonObject {
            put("apiVersion", JsonPrimitive("autoscaling/v1"))
            put("kind", JsonPrimitive("Scale"))
            put("metadata", buildJsonObject {
                put("name", JsonPrimitive(name))
                namespace?.let { put("namespace", JsonPrimitive(it)) }
            })
            put("spec", buildJsonObject { put("replicas", JsonPrimitive(replicas)) })
        }
        session.connection.put("${resource.basePath(namespace)}/$name/scale", body)
    }

    /** `kubectl rollout restart` — stamps the pod template so a new ReplicaSet is created. */
    suspend fun rolloutRestart(session: ClusterSession, resource: ApiResource, name: String, namespace: String?) {
        val stamp = java.time.Instant.now().toString()
        val body = buildJsonObject {
            put("spec", buildJsonObject {
                put("template", buildJsonObject {
                    put("metadata", buildJsonObject {
                        put("annotations", buildJsonObject {
                            put(
                                "kubectl.kubernetes.io/restartedAt",
                                JsonPrimitive(stamp),
                            )
                        })
                    })
                })
            })
        }
        session.connection.patch(
            "${resource.basePath(namespace)}/$name",
            body,
            KubeConnection.STRATEGIC_MERGE_PATCH,
        )
    }

    suspend fun eventsFor(
        session: ClusterSession,
        namespace: String?,
        kind: String?,
        name: String?,
        limit: Int = 200,
    ): KubeList {
        val events = session.catalog.forResource("events", "") ?: session.catalog.forResource("events")
            ?: return KubeList.EMPTY
        val selectors = buildList {
            if (!kind.isNullOrBlank()) add("involvedObject.kind=$kind")
            if (!name.isNullOrBlank()) add("involvedObject.name=$name")
        }.joinToString(",")
        return list(session, events, namespace, fieldSelector = selectors.ifBlank { null }, limit = limit)
    }

    companion object {
        /** How long a stored discovery snapshot is trusted without asking the cluster again. */
        private const val CATALOG_TTL_MS = 10 * 60 * 1000L

        /** Refreshes that may wait for their collector; one per cluster opened in quick succession. */
        private const val REFRESH_BUFFER = 8
    }
}

sealed interface ApplyOutcome {
    data class Created(val objectBody: JsonObject) : ApplyOutcome
    data class Updated(val objectBody: JsonObject) : ApplyOutcome
}
