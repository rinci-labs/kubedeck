package dev.rafa.kubemobile.ops

import dev.rafa.kubemobile.data.ClusterSession
import dev.rafa.kubemobile.data.KubeRepository
import dev.rafa.kubemobile.data.runCatchingCancellable
import dev.rafa.kubemobile.k8s.KubeApiException
import dev.rafa.kubemobile.k8s.KubeConnection
import dev.rafa.kubemobile.k8s.KubeJson
import dev.rafa.kubemobile.k8s.KubeList
import dev.rafa.kubemobile.k8s.arrayAt
import dev.rafa.kubemobile.k8s.bool
import dev.rafa.kubemobile.k8s.long
import dev.rafa.kubemobile.k8s.objAt
import dev.rafa.kubemobile.k8s.str
import dev.rafa.kubemobile.k8s.stringMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One Helm release revision, decoded from its release secret. */
data class HelmRelease(
    val name: String,
    val namespace: String,
    val revision: Int,
    val status: String,
    val chartName: String,
    val chartVersion: String,
    val appVersion: String,
    val description: String,
    val updated: String,
    val notes: String,
    val manifest: String,
    val values: String,
    val userValues: String,
    val secretName: String,
    val isV2: Boolean,
) {
    val id: String get() = "$namespace/$name"
}

/**
 * A release as the list shows it: the facts of its newest revision, without the manifest, values
 * and notes that make a decoded [HelmRelease] large and slow to build.
 */
data class HelmReleaseSummary(
    val name: String,
    val namespace: String,
    val revision: Int,
    val status: String,
    val chartName: String,
    val chartVersion: String,
    val appVersion: String,
    val description: String,
) {
    val id: String get() = "$namespace/$name"
}

/**
 * Helm 3 releases are secrets labelled `owner=helm`; Helm 2 (Tiller) releases are configmaps
 * labelled `OWNER=TILLER` (upper-case keys, as the v2 storage driver writes them).
 *
 * The two drivers do **not** share a payload format. Helm 3 stores `base64(gzip(json))`; Helm 2
 * stores `base64(gzip(protobuf))` of the `hapi.release.Release` message. This client has no
 * protobuf decoder, so Helm 2 payloads are recognised and skipped rather than being misread as
 * JSON — see [decodeConfigMap].
 */
object HelmOps {

    const val HELM3_SECRET_LABEL = "owner=helm"

    /** Helm 2's storage driver writes `OWNER`, `NAME`, `STATUS` and `VERSION` in upper case. */
    const val HELM2_CONFIGMAP_LABEL = "OWNER=TILLER"

    /**
     * Asks for a list with only each object's `metadata`, so finding the newest revision of every
     * release does not download any release payload. Documented under "Metadata-only fetches" in
     * the Kubernetes API concepts.
     */
    private const val METADATA_LIST_ACCEPT = "application/json;as=PartialObjectMetadataList;g=meta.k8s.io;v=v1"

    /** The `kind` of the answer to [METADATA_LIST_ACCEPT]; anything else was not understood. */
    private const val METADATA_LIST_KIND = "PartialObjectMetadataList"

    /**
     * Labels Helm 3's secret driver puts on every release secret, next to `owner=helm` and
     * `status` (`newSecretsObject` in Helm's `pkg/storage/driver/secrets.go`).
     */
    private const val RELEASE_NAME_LABEL = "name"
    private const val RELEASE_VERSION_LABEL = "version"

    /** Objects per page when only metadata comes back: small entries, so few round trips. */
    private const val METADATA_PAGE_SIZE = "500"

    /**
     * Objects per page when whole release payloads come back. One payload can approach the 1 MiB
     * secret limit, and a page is decoded and dropped before the next is requested.
     */
    private const val PAYLOAD_PAGE_SIZE = "50"

    /**
     * Requests a listing keeps in flight at once. The repository's blocking calls are not held
     * back by OkHttp's per-host limit, so the bound has to live here.
     */
    private const val MAX_PARALLEL_REQUESTS = 8

    /**
     * The newest revision of every release in [namespaces]; a blank entry (or an empty list) means
     * the whole cluster. All decoding runs off the main thread.
     *
     * A namespace that cannot be read is skipped while another one answers. When none answers the
     * first failure is thrown, so a refused request is never shown as "no releases".
     */
    suspend fun listAll(connection: KubeConnection, namespaces: List<String>): List<HelmReleaseSummary> =
        withContext(Dispatchers.Default) {
            val scope = namespaces.ifEmpty { listOf("") }
            val gate = Semaphore(MAX_PARALLEL_REQUESTS)
            val attempts = coroutineScope {
                scope.map { namespace ->
                    async { runCatchingCancellable { listFor(connection, namespace, gate) } }
                }.awaitAll()
            }
            if (attempts.all { it.isFailure }) throw attempts.first().exceptionOrNull()!!
            val releases = LinkedHashMap<String, HelmReleaseSummary>()
            attempts.forEach { attempt ->
                attempt.getOrNull()?.forEach { release -> releases[release.id] = release }
            }
            releases.values.sortedWith(compareBy({ it.namespace }, { it.name }))
        }

    /** Latest revision per release within one namespace (empty string = all namespaces). */
    private suspend fun listFor(
        connection: KubeConnection,
        namespace: String,
        gate: Semaphore,
    ): List<HelmReleaseSummary> = coroutineScope {
        // Tiller config maps are a second, independent source: being refused them must not hide
        // the Helm 3 releases the same user may read.
        val tiller = async {
            runCatchingCancellable { gate.withPermit { configMapReleases(connection, namespace) } }
                .getOrDefault(emptyList())
        }
        val newest = LinkedHashMap<String, HelmReleaseSummary>()
        (latestSecretReleases(connection, namespace, gate) + tiller.await().map { it.summary() })
            .forEach { release ->
                val existing = newest[release.id]
                if (existing == null || release.revision > existing.revision) newest[release.id] = release
            }
        newest.values.toList()
    }

    /**
     * Every stored revision of one release, newest first and fully decoded, off the main thread.
     * Helm 3 secrets are asked first; Tiller config maps only when there are none.
     */
    suspend fun history(connection: KubeConnection, namespace: String, name: String): List<HelmRelease> =
        withContext(Dispatchers.Default) {
            secretReleases(connection, namespace, name)
                .ifEmpty { configMapReleases(connection, namespace, name) }
                .sortedByDescending { it.revision }
        }

    suspend fun history(connection: KubeConnection, release: HelmRelease): List<HelmRelease> =
        withContext(Dispatchers.Default) {
            val all = if (release.isV2) {
                configMapReleases(connection, release.namespace, release.name)
            } else {
                secretReleases(connection, release.namespace, release.name)
            }
            all.sortedByDescending { it.revision }
        }

    /** Where one stored revision lives, as told by its labels alone. */
    private class StoredRevision(
        val namespace: String,
        val release: String,
        val version: Int,
        val storageName: String,
    )

    /**
     * The newest revision of every Helm 3 release under [namespace].
     *
     * The cheap way is tried first: a metadata-only list names the highest `version` per release,
     * and only those secrets are downloaded and decoded. When the server does not answer that way
     * (no metadata-only lists behind this proxy, labels missing, `list` granted without `get`),
     * the whole list is read instead, which needs nothing but `list`.
     */
    private suspend fun latestSecretReleases(
        connection: KubeConnection,
        namespace: String,
        gate: Semaphore,
    ): List<HelmReleaseSummary> {
        val path = "/api/v1" + namespaceSegment(namespace) + "/secrets"
        val viaMetadata = try {
            newestRevisions(connection, path, gate)?.let { fetchSummaries(connection, it, gate) }
        } catch (refused: KubeApiException) {
            null
        }
        if (viaMetadata != null) return viaMetadata

        val newest = LinkedHashMap<String, HelmReleaseSummary>()
        gate.withPermit {
            pagedMap(connection, path, HELM3_SECRET_LABEL) { decodeSecretSummary(it) }
        }.forEach { release ->
            val existing = newest[release.id]
            if (existing == null || release.revision > existing.revision) newest[release.id] = release
        }
        return newest.values.toList()
    }

    /**
     * The storage object holding the highest revision of each release, read from labels alone.
     * Null when the answer is not a metadata-only list or an object lacks the labels Helm writes,
     * in which case nothing can be concluded without the payloads.
     */
    private suspend fun newestRevisions(
        connection: KubeConnection,
        path: String,
        gate: Semaphore,
    ): List<StoredRevision>? {
        val newest = LinkedHashMap<String, StoredRevision>()
        var token: String? = null
        do {
            val page = gate.withPermit { metadataPage(connection, path, HELM3_SECRET_LABEL, token) }
            if (page.str("kind") != METADATA_LIST_KIND) return null
            val list = KubeList.from(page)
            for (item in list.items) {
                val labels = item.stringMap("metadata/labels")
                val revision = StoredRevision(
                    namespace = item.str("metadata/namespace") ?: return null,
                    release = labels[RELEASE_NAME_LABEL]?.takeIf { it.isNotBlank() } ?: return null,
                    version = labels[RELEASE_VERSION_LABEL]?.toIntOrNull() ?: return null,
                    storageName = item.str("metadata/name") ?: return null,
                )
                val key = revision.namespace + "/" + revision.release
                val existing = newest[key]
                if (existing == null || revision.version > existing.version) newest[key] = revision
            }
            token = list.continueToken
        } while (token != null)
        return newest.values.toList()
    }

    /**
     * One page of a metadata-only list. `KubeConnection.get` always asks for plain JSON, so the
     * request is built here; it is cancelled together with the coroutine waiting for it.
     */
    private suspend fun metadataPage(
        connection: KubeConnection,
        path: String,
        selector: String,
        continueToken: String?,
    ): JsonObject {
        val query = buildMap<String, String> {
            put("labelSelector", selector)
            put("limit", METADATA_PAGE_SIZE)
            if (continueToken != null) put("continue", continueToken)
        }
        val call = connection.newCall(
            method = "GET",
            path = path,
            query = query,
            streaming = false,
            extraHeaders = mapOf("Accept" to METADATA_LIST_ACCEPT),
        )
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        continuation.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val outcome = runCatching {
                            response.use {
                                val text = it.body.string()
                                if (!it.isSuccessful) throw connection.toException(it.code, it.message, text)
                                runCatching { KubeJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
                                    ?: throw KubeApiException(it.code, "Unparsable response", text)
                            }
                        }
                        outcome.fold(
                            onSuccess = { continuation.resume(it) },
                            onFailure = { continuation.resumeWithException(it) },
                        )
                    }
                },
            )
        }
    }

    /**
     * Downloads and decodes the given revisions, a bounded number at a time. A secret that is gone
     * by now belongs to a release being upgraded or removed and is left out; any other refusal is
     * thrown, which stops the remaining downloads.
     */
    private suspend fun fetchSummaries(
        connection: KubeConnection,
        revisions: List<StoredRevision>,
        gate: Semaphore,
    ): List<HelmReleaseSummary> = coroutineScope {
        revisions.map { revision ->
            async {
                gate.withPermit {
                    val secret = try {
                        connection.get(
                            "/api/v1/namespaces/${revision.namespace}/secrets/${revision.storageName}",
                        ) as? JsonObject
                    } catch (gone: KubeApiException) {
                        if (!gone.isNotFound) throw gone
                        null
                    }
                    secret?.let { decodeSecretSummary(it) }
                }
            }
        }.awaitAll().filterNotNull()
    }

    /**
     * Reads every page of a list by following `continue`, so releases past the first page are not
     * dropped. Each page is transformed before the next is requested: only what [transform] keeps
     * stays in memory.
     */
    private suspend fun <T : Any> pagedMap(
        connection: KubeConnection,
        path: String,
        selector: String,
        transform: (JsonObject) -> T?,
    ): List<T> {
        val out = ArrayList<T>()
        var token: String? = null
        do {
            val query = buildMap<String, String> {
                put("labelSelector", selector)
                put("limit", PAYLOAD_PAGE_SIZE)
                token?.let { put("continue", it) }
            }
            val page = KubeList.from(connection.get(path, query))
            page.items.mapNotNullTo(out, transform)
            token = page.continueToken
        } while (token != null)
        return out
    }

    private suspend fun secretReleases(
        connection: KubeConnection,
        namespace: String,
        name: String? = null,
    ): List<HelmRelease> {
        val selector = if (name != null) "$HELM3_SECRET_LABEL,name=$name" else HELM3_SECRET_LABEL
        return pagedMap(connection, "/api/v1" + namespaceSegment(namespace) + "/secrets", selector) {
            decodeSecret(it)
        }
    }

    private suspend fun configMapReleases(
        connection: KubeConnection,
        namespace: String,
        name: String? = null,
    ): List<HelmRelease> {
        // Tiller labels the release name as `NAME`, not `name`; mixing Helm 3's lower-case key
        // here made every Helm 2 history lookup match zero configmaps.
        val selector = if (name != null) "$HELM2_CONFIGMAP_LABEL,NAME=$name" else HELM2_CONFIGMAP_LABEL
        return pagedMap(connection, "/api/v1" + namespaceSegment(namespace) + "/configmaps", selector) {
            decodeConfigMap(it)
        }
    }

    private fun namespaceSegment(namespace: String): String =
        if (namespace.isBlank()) "" else "/namespaces/$namespace"

    /**
     * Decodes a Helm 3 release secret. Helm 3 stores `base64(gzip(json))`.
     */
    private fun decodeSecret(item: JsonObject): HelmRelease? {
        val json = decodeReleaseField(item) ?: return null
        return parse(json, item, isV2 = false)
    }

    /** The list's view of a Helm 3 release secret: decoded, but with no YAML rendered from it. */
    private fun decodeSecretSummary(item: JsonObject): HelmReleaseSummary? {
        val root = decodeReleaseField(item)?.let { parseRoot(it) } ?: return null
        return summaryOf(root, item)
    }

    /**
     * Helm 2 stores `base64(gzip(protobuf))` of `hapi.release.Release` — a binary wire format this
     * client has no decoder for. The payload is rejected here rather than handed to the JSON parser,
     * so a Tiller configmap can never be mislabelled as a decoded release. Consequence: on a
     * cluster with only Helm 2 releases the list is empty; the plumbing above (`isV2`, `history`,
     * `uninstall`) stays in place for the day a protobuf decoder lands.
     */
    private fun decodeConfigMap(item: JsonObject): HelmRelease? {
        val json = decodeReleaseField(item)?.takeIf { it.trimStart().startsWith("{") } ?: return null
        return parse(json, item, isV2 = true)
    }

    /** Base64 text pattern Helm emits; used only to decide whether to peel another layer. */
    private val BASE64_TEXT = Regex("^[A-Za-z0-9+/=\\s]+$")

    /**
     * Decodes the `data.release` field of a Helm storage object into the release JSON.
     *
     * Helm does not always store the release as `base64(gzip(json))`: once the payload crosses
     * Helm's internal base64 length threshold (roughly 1 MiB of encoded text) the already-base64
     * text is base64-encoded *again*, giving `base64(base64(gzip(json)))`. That is why small
     * releases (e.g. a one-file chart) decode fine while a large one yields the literal string
     * `H4sIAAAA...` instead of JSON. Both shapes occur in the same cluster, so peel until we reach
     * something gzipped or JSON-looking, and degrade to null on anything malformed.
     */
    private fun decodeReleaseField(item: JsonObject): String? {
        val text = item.str("data/release")?.takeIf { it.isNotBlank() } ?: return null
        return decodeReleasePayload(text)
    }

    /** Peels Helm's base64 layers, then gunzips, then falls back to raw UTF-8. */
    fun decodeReleasePayload(encoded: String): String? {
        var current = encoded.trim()
        // At most a couple of layers: base64-of-base64-of-gzip is the deepest Helm produces.
        repeat(3) {
            val bytes = runCatching { Base64.getDecoder().decode(current) }.getOrNull() ?: return null
            if (isGzip(bytes)) return gunzip(bytes)
            val nested = runCatching { String(bytes, Charsets.UTF_8) }.getOrNull() ?: return null
            when {
                nested.startsWith("{") -> return nested
                nested.matches(BASE64_TEXT) -> current = nested
                else -> return nested
            }
        }
        return null
    }

    private fun isGzip(bytes: ByteArray): Boolean =
        bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()

    private fun gunzip(bytes: ByteArray): String? = runCatching {
        GZIPInputStream(ByteArrayInputStream(bytes)).use { stream ->
            String(stream.readBytes(), Charsets.UTF_8)
        }
    }.getOrNull()

    /** Kept for callers/tests: decodes a gzip blob, tolerating an already-decompressed payload. */
    fun decodeGzip(bytes: ByteArray): String? =
        if (isGzip(bytes)) gunzip(bytes) else runCatching { String(bytes, Charsets.UTF_8) }.getOrNull()

    fun gzip(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return out.toByteArray()
    }

    private fun parseRoot(json: String): JsonObject? =
        runCatching { KubeJson.parseToJsonElement(json) as? JsonObject }.getOrNull()

    /**
     * The facts the list shows, read from a decoded release payload stored in [item].
     *
     * Older charts store a release payload with no `namespace` field at all (e.g. a bare
     * `helm create` chart), which would otherwise leave the release un-scoped and break the list
     * and history lookups. The storage object's own namespace fills that gap.
     */
    private fun summaryOf(root: JsonObject, item: JsonObject): HelmReleaseSummary? {
        val info = root.objAt("info")
        val chart = root.objAt("chart")
        val metadata = chart?.objAt("metadata")
        return HelmReleaseSummary(
            name = root.str("name") ?: return null,
            namespace = root.str("namespace")?.takeIf { it.isNotBlank() }
                ?: item.str("metadata/namespace").orEmpty(),
            revision = root.long("version")?.toInt() ?: 1,
            status = info?.str("status").orEmpty(),
            chartName = metadata?.str("name") ?: chart?.str("name").orEmpty(),
            chartVersion = metadata?.str("version").orEmpty(),
            appVersion = metadata?.str("appVersion").orEmpty(),
            description = info?.str("description").orEmpty(),
        )
    }

    private fun HelmRelease.summary(): HelmReleaseSummary = HelmReleaseSummary(
        name = name,
        namespace = namespace,
        revision = revision,
        status = status,
        chartName = chartName,
        chartVersion = chartVersion,
        appVersion = appVersion,
        description = description,
    )

    /** A whole revision. Rendering the two value documents as YAML is the slow part of this. */
    private fun parse(json: String, item: JsonObject, isV2: Boolean): HelmRelease? {
        val root = parseRoot(json) ?: return null
        val summary = summaryOf(root, item) ?: return null
        val info = root.objAt("info")
        val chart = root.objAt("chart")
        return HelmRelease(
            name = summary.name,
            namespace = summary.namespace,
            revision = summary.revision,
            status = summary.status,
            chartName = summary.chartName,
            chartVersion = summary.chartVersion,
            appVersion = summary.appVersion,
            description = summary.description,
            updated = info?.str("last_deployed").orEmpty(),
            notes = info?.str("notes").orEmpty(),
            manifest = root.str("manifest").orEmpty(),
            values = chart?.let { chartValues(it) }.orEmpty(),
            userValues = root.objAt("config")?.let { encodePretty(it) }.orEmpty(),
            secretName = item.str("metadata/name").orEmpty(),
            isV2 = isV2,
        )
    }

    /** `chart.values` holds the chart defaults; `config` holds whatever the user supplied. */
    private fun chartValues(chart: JsonObject): String = encodePretty(chart.objAt("values") ?: JsonObject(emptyMap()))

    private fun encodePretty(obj: JsonObject): String =
        dev.rafa.kubemobile.k8s.YamlIo.toYaml(obj)

    /* --------------------------------------------------------------------------------------- */
    /* Mutating operations                                                                      */
    /* --------------------------------------------------------------------------------------- */

    /**
     * Deletes the release exactly like `helm uninstall`: first every object from the newest
     * revision's manifest, then every stored revision secret. Resource kinds are resolved through
     * API discovery, so CRDs shipped by the chart are removed too. Hooks are not re-run, which the
     * confirmation dialog states explicitly.
     */
    suspend fun uninstall(
        repository: KubeRepository,
        session: ClusterSession,
        release: HelmRelease,
        deleteResources: Boolean,
    ): List<String> {
        val problems = mutableListOf<String>()
        val revisions = history(session.connection, release)

        if (deleteResources) {
            val manifest = revisions.firstOrNull()?.manifest.orEmpty()
            val documents = withContext(Dispatchers.Default) {
                dev.rafa.kubemobile.k8s.YamlIo.parseAll(manifest)
            }
            documents.forEach { document ->
                val obj = document as? JsonObject ?: return@forEach
                val kind = obj.str("kind").orEmpty()
                val name = obj.str("metadata/name").orEmpty()
                if (kind.isBlank() || name.isBlank()) return@forEach
                val group = obj.str("apiVersion").orEmpty().substringBefore('/', "")
                    .takeIf { obj.str("apiVersion").orEmpty().contains('/') }
                    ?: ""
                val resource = session.catalog.forKind(kind, group) ?: session.catalog.forKind(kind)
                if (resource == null) {
                    problems += "$kind/$name: unknown resource type, delete it manually"
                    return@forEach
                }
                if (!resource.supports("delete")) {
                    problems += "$kind/$name: not deletable with these permissions"
                    return@forEach
                }
                val namespace = obj.str("metadata/namespace")
                runCatching { repository.delete(session, resource, name, namespace) }
                    .onFailure { error ->
                        if (!error.message.orEmpty().contains("not found", ignoreCase = true)) {
                            problems += "$kind/$name: ${error.message}"
                        }
                    }
            }
        }

        revisions.forEach { revision ->
            val path = if (revision.isV2) {
                "/api/v1/namespaces/${revision.namespace}/configmaps/${revision.secretName}"
            } else {
                "/api/v1/namespaces/${revision.namespace}/secrets/${revision.secretName}"
            }
            runCatching { session.connection.delete(path) }
                .onFailure { problems += "release storage ${revision.secretName}: ${it.message}" }
        }
        return problems
    }
}

/** Structured render of the resources contained in a release manifest. */
data class ManifestEntry(val kind: String, val name: String, val namespace: String?, val apiVersion: String)

fun HelmOps.manifestEntries(release: HelmRelease): List<ManifestEntry> =
    dev.rafa.kubemobile.k8s.YamlIo.parseAll(release.manifest).mapNotNull { document ->
        val obj = document as? JsonObject ?: return@mapNotNull null
        ManifestEntry(
            kind = obj.str("kind").orEmpty(),
            name = obj.str("metadata/name").orEmpty(),
            namespace = obj.str("metadata/namespace"),
            apiVersion = obj.str("apiVersion").orEmpty(),
        )
    }
