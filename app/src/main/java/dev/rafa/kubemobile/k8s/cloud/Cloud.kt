package dev.rafa.kubemobile.k8s.cloud

import dev.rafa.kubemobile.config.CloudAuth
import dev.rafa.kubemobile.config.CloudProvider
import dev.rafa.kubemobile.config.ClusterProfile
import dev.rafa.kubemobile.k8s.KubeJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** A bearer token for a cluster's API server, and the moment it stops being accepted. */
data class CloudToken(val value: String, val expiresAtMs: Long)

/** A cluster as its provider lists it: enough to store it as a profile and sign in to it. */
data class ManagedCluster(
    val provider: CloudProvider,
    /** The provider's own identifier, unique among what one credential can see. */
    val id: String,
    val name: String,
    val region: String,
    /** The Kubernetes version, or empty when the provider does not say. */
    val version: String,
    /** The provider's word for its state (`running`, `ACTIVE`, `RUNNING`, `Succeeded`), as given. */
    val status: String,
    /** `https://…`, or empty while the provider has not given the cluster an endpoint. */
    val server: String,
    /** The cluster CA as PEM text; null where only [CloudBackend.resolve] learns it. */
    val caPem: String?,
    /** The credential it was listed with, bound to this cluster. */
    val auth: CloudAuth,
)

/** A provider refused or could not be reached. [code] is the HTTP status, 0 when there was none. */
class CloudException(message: String, val code: Int = 0, cause: Throwable? = null) : IOException(message, cause)

/**
 * One provider's two jobs: say which clusters a credential can see, and mint the token a cluster
 * accepts. Both block on the network, so they are called off the main thread only.
 */
interface CloudBackend {
    val provider: CloudProvider

    /**
     * The clusters [auth] can see. Where a provider lists per scope, the scope comes from [auth]:
     * the region for Amazon, the subscription for Azure, the project for Google.
     */
    fun clusters(auth: CloudAuth, http: CloudHttp): List<ManagedCluster>

    /** A fresh token for the cluster [auth] is bound to. */
    fun token(auth: CloudAuth, http: CloudHttp): CloudToken

    /** Fills in the endpoint and CA where [clusters] could not. Unchanged by default. */
    fun resolve(cluster: ManagedCluster, http: CloudHttp): ManagedCluster = cluster
}

/** Where each provider's API lives. Only tests point these anywhere else. */
data class CloudEndpoints(
    val digitalOcean: String = "https://api.digitalocean.com",
    val awsEks: (region: String) -> String = { "https://eks.$it.amazonaws.com" },
    val awsStsHost: (region: String) -> String = { "sts.$it.amazonaws.com" },
    val googleToken: String = "https://oauth2.googleapis.com/token",
    val googleContainer: String = "https://container.googleapis.com",
    val azureLogin: String = "https://login.microsoftonline.com",
    val azureManagement: String = "https://management.azure.com",
)

/**
 * The plain HTTPS client the providers are asked through. It trusts the system's certificate
 * authorities and nothing else: a cluster's own CA or its "skip verification" switch never
 * applies to the cloud that hands out its tokens.
 */
class CloudHttp(
    val client: OkHttpClient = defaultClient,
    val endpoints: CloudEndpoints = CloudEndpoints(),
    val now: () -> Long = System::currentTimeMillis,
) {

    fun get(url: String, headers: Map<String, String> = emptyMap()): JsonElement =
        send(Request.Builder().url(url).get(), headers)

    fun postJson(url: String, body: JsonElement, headers: Map<String, String> = emptyMap()): JsonElement {
        val payload = KubeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(JSON)
        return send(Request.Builder().url(url).post(payload), headers)
    }

    fun postForm(url: String, fields: Map<String, String>): JsonElement {
        val form = FormBody.Builder().apply { fields.forEach { (name, value) -> add(name, value) } }.build()
        return send(Request.Builder().url(url).post(form), emptyMap())
    }

    private fun send(request: Request.Builder, headers: Map<String, String>): JsonElement {
        headers.forEach { (name, value) -> request.header(name, value) }
        request.header("Accept", "application/json").header("User-Agent", USER_AGENT)
        val response = try {
            client.newCall(request.build()).execute()
        } catch (failure: IOException) {
            throw CloudException("Could not reach ${request.build().url.host}: ${failure.message}", cause = failure)
        }
        response.use {
            val text = it.body.string()
            if (!it.isSuccessful) throw CloudException(describe(it.code, text), it.code)
            return runCatching { KubeJson.parseToJsonElement(text) }
                .getOrElse { throw CloudException("The answer could not be read", response.code) }
        }
    }

    /** The provider's own sentence where its error body has one, in any of the shapes the four use. */
    private fun describe(code: Int, body: String): String {
        val json = runCatching { KubeJson.parseToJsonElement(body) as? JsonObject }.getOrNull()
        val error = json?.get("error")
        val said = listOfNotNull(
            json?.get("message"),
            json?.get("Message"),
            json?.get("error_description"),
            (error as? JsonObject)?.get("message"),
            error?.takeIf { it !is JsonObject },
        ).firstNotNullOfOrNull { runCatching { it.jsonPrimitive.content }.getOrNull()?.takeIf(String::isNotBlank) }
        val meaning = when (code) {
            401 -> "The credential was not accepted"
            403 -> "The credential is not allowed to do this"
            404 -> "Not found"
            429 -> "Too many requests; try again in a moment"
            else -> "HTTP $code"
        }
        return if (said == null) meaning else "$meaning: ${said.take(300)}"
    }

    companion object {
        private val JSON = "application/json".toMediaType()
        const val USER_AGENT = "kubedeck/1.0 (android)"
        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .callTimeout(45, TimeUnit.SECONDS)
                .build()
        }
    }
}

object Cloud {
    fun backend(provider: CloudProvider): CloudBackend = when (provider) {
        CloudProvider.DIGITALOCEAN -> DigitalOceanBackend
        CloudProvider.AWS -> AwsEksBackend
        CloudProvider.GOOGLE -> GoogleGkeBackend
        CloudProvider.AZURE -> AzureAksBackend
    }

    /** The profile a listed cluster becomes. */
    fun profile(cluster: ManagedCluster, id: String, now: Long): ClusterProfile = ClusterProfile(
        id = id,
        name = cluster.name,
        server = cluster.server,
        contextName = "${cluster.provider.shortLabel.lowercase()}-${cluster.region}-${cluster.name}",
        caCertPem = cluster.caPem,
        cloud = cluster.auth,
        source = ClusterProfile.SOURCE_CLOUD,
        createdAt = now,
    )
}

/**
 * The tokens in use, one per profile, kept in memory only. A token is asked for when a request
 * needs one and the last is missing or about to lapse; nothing here runs on a timer.
 */
object CloudTokens {
    /** A token this close to its end is replaced before use, so a request in flight does not outlive it. */
    private const val MARGIN_MS = 60_000L

    @Volatile
    var http: CloudHttp = CloudHttp()

    /** Who mints the tokens. Only tests put anything else here. */
    @Volatile
    var backends: (CloudProvider) -> CloudBackend = Cloud::backend

    private val tokens = ConcurrentHashMap<String, CloudToken>()
    private val locks = ConcurrentHashMap<String, Any>()

    private fun key(profile: ClusterProfile): String = "${profile.id}|${profile.cloud.hashCode()}"

    /** The token to send for [profile]. Blocks on the provider when a new one is needed. */
    fun bearer(profile: ClusterProfile): String {
        val auth = profile.cloud ?: throw CloudException("This cluster has no cloud sign-in")
        if (!auth.hasSecret) {
            throw CloudException("Add your ${auth.provider.label} credential to connect: ${auth.missing.joinToString()}")
        }
        val key = key(profile)
        fresh(key)?.let { return it.value }
        // One request to the provider however many calls are waiting for the token.
        synchronized(locks.getOrPut(key) { Any() }) {
            fresh(key)?.let { return it.value }
            val token = backends(auth.provider).token(auth, http)
            tokens[key] = token
            return token.value
        }
    }

    private fun fresh(key: String): CloudToken? = tokens[key]?.takeIf { it.expiresAtMs - http.now() > MARGIN_MS }

    /** The API server answered 401 to [sent]. Drops it, unless another call already replaced it. */
    fun rejected(profile: ClusterProfile, sent: String) {
        val key = key(profile)
        val current = tokens[key] ?: return
        if (current.value == sent) tokens.remove(key, current)
    }

    fun forget(profileId: String) {
        tokens.keys.removeAll { it.startsWith("$profileId|") }
    }
}
