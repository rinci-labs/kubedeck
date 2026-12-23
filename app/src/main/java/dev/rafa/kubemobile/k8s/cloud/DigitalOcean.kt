package dev.rafa.kubemobile.k8s.cloud

import dev.rafa.kubemobile.config.CloudAuth
import dev.rafa.kubemobile.config.CloudProvider
import dev.rafa.kubemobile.k8s.Pem
import dev.rafa.kubemobile.k8s.arrayAt
import dev.rafa.kubemobile.k8s.str
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.time.OffsetDateTime
import java.util.Base64

/**
 * DigitalOcean Kubernetes (DOKS), signed in to with a personal access token sent as
 * `Authorization: Bearer`. The token needs the `kubernetes:read` scope to list clusters and
 * `kubernetes:access_cluster` to fetch a cluster's credentials.
 *
 * Reference: https://docs.digitalocean.com/reference/api/digitalocean/#tag/Kubernetes
 * (operations `kubernetes_list_clusters` and `kubernetes_get_credentials`).
 */
object DigitalOceanBackend : CloudBackend {
    override val provider = CloudProvider.DIGITALOCEAN

    private const val CLUSTERS_PATH = "v2/kubernetes/clusters"

    /** The most the API returns in one page; its default is 20. */
    private const val PAGE_SIZE = 200

    /**
     * Where listing gives up: 5,000 clusters, far beyond what an account holds, so that an answer
     * which keeps promising another page cannot keep the caller asking forever.
     */
    internal const val MAX_PAGES = 25

    /**
     * How long a token is asked to live: one hour. Left out, the API documents seven days, and
     * since tokens are kept in memory only, every start of the app would leave another week-long
     * token behind. `doctl` does leave it out; it also caches the answer on disk, which this does not.
     */
    private const val TOKEN_LIFETIME_SECONDS = 3_600L

    /** How long a token is trusted when the answer does not say when it ends: what was asked for. */
    private const val ASSUMED_LIFETIME_MS = TOKEN_LIFETIME_SECONDS * 1000L

    /**
     * `GET /v2/kubernetes/clusters?page=N&per_page=200`, page after page while the answer carries
     * `links.pages.next`.
     *
     * The next page is asked for by number instead of by following that link, so the API token
     * only ever goes to the configured endpoint and never to an address taken from an answer.
     */
    override fun clusters(auth: CloudAuth, http: CloudHttp): List<ManagedCluster> {
        val apiToken = apiToken(auth, forCluster = false)
        val found = ArrayList<ManagedCluster>()
        for (page in 1..MAX_PAGES) {
            val url = clustersUrl(http)
                .addQueryParameter("page", page.toString())
                .addQueryParameter("per_page", PAGE_SIZE.toString())
                .build()
            val answer = ask(http, url, apiToken)
            val listed = answer.arrayAt("kubernetes_clusters").orEmpty()
            listed.mapNotNullTo(found) { (it as? JsonObject)?.let { cluster -> listedCluster(cluster, auth) } }
            if (listed.isEmpty() || answer.str("links/pages/next").isNullOrBlank()) break
        }
        return found
    }

    /**
     * `GET /v2/kubernetes/clusters/{cluster_id}/credentials?expiry_seconds=3600`, the call
     * `doctl kubernetes cluster kubeconfig exec-credential` makes, with a shorter life asked for.
     * The answer's `token` is the bearer and `expires_at` its end.
     */
    override fun token(auth: CloudAuth, http: CloudHttp): CloudToken {
        val credentials = credentials(auth, http)
        // Documented as absent for clusters without token-based authentication, which answer
        // with a client certificate instead.
        val token = credentials.str("token")?.takeIf(String::isNotBlank)
            ?: throw CloudException("DigitalOcean gave no token for this cluster; it only offers a client certificate")
        return CloudToken(token, expiry(credentials.str("expires_at"), http.now()))
    }

    /**
     * The same credentials call: its `server` is the endpoint and its `certificate_authority_data`
     * the cluster CA, PEM text encoded as base64. The listing has the endpoint but never the CA.
     */
    override fun resolve(cluster: ManagedCluster, http: CloudHttp): ManagedCluster {
        val credentials = credentials(cluster.auth, http)
        return cluster.copy(
            server = credentials.str("server")?.takeIf(String::isNotBlank) ?: cluster.server,
            caPem = credentials.str("certificate_authority_data")?.takeIf(String::isNotBlank)?.let(::pemText)
                ?: cluster.caPem,
        )
    }

    private fun listedCluster(cluster: JsonObject, auth: CloudAuth): ManagedCluster? {
        val id = cluster.str("id")?.takeIf(String::isNotBlank) ?: return null
        return ManagedCluster(
            provider = provider,
            id = id,
            name = cluster.str("name") ?: id,
            region = cluster.str("region").orEmpty(),
            version = cluster.str("version").orEmpty(),
            status = cluster.str("status/state").orEmpty(),
            server = cluster.str("endpoint").orEmpty(),
            caPem = null,
            auth = auth.copy(clusterId = id),
        )
    }

    private fun credentials(auth: CloudAuth, http: CloudHttp): JsonObject {
        val apiToken = apiToken(auth, forCluster = true)
        val url = clustersUrl(http)
            .addPathSegment(auth.clusterId.trim())
            .addPathSegment("credentials")
            .addQueryParameter("expiry_seconds", TOKEN_LIFETIME_SECONDS.toString())
            .build()
        return ask(http, url, apiToken)
    }

    /** The API token of [auth], once everything the call needs is there. Refuses before anything is sent. */
    private fun apiToken(auth: CloudAuth, forCluster: Boolean): String {
        val missing = listOfNotNull(
            "API token".takeIf { auth.apiToken.isNullOrBlank() },
            "cluster ID".takeIf { forCluster && auth.clusterId.isBlank() },
        )
        if (missing.isNotEmpty()) throw CloudException("DigitalOcean sign-in is missing: ${missing.joinToString()}")
        return auth.apiToken.orEmpty().trim()
    }

    private fun clustersUrl(http: CloudHttp): HttpUrl.Builder =
        http.endpoints.digitalOcean.toHttpUrl().newBuilder().addPathSegments(CLUSTERS_PATH)

    private fun ask(http: CloudHttp, url: HttpUrl, apiToken: String): JsonObject =
        http.get(url.toString(), mapOf("Authorization" to "Bearer $apiToken")) as? JsonObject
            ?: throw CloudException("DigitalOcean's answer could not be read")

    /**
     * `expires_at` (RFC 3339, down to nanoseconds) as epoch milliseconds. A timestamp that is
     * absent, unreadable or not in the future says nothing usable: kept as given, a token that
     * always looks expired would be replaced before every single request. Such a token is
     * trusted for [ASSUMED_LIFETIME_MS] instead.
     */
    private fun expiry(expiresAt: String?, now: Long): Long {
        val stated = expiresAt?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
        return stated?.takeIf { it > now } ?: (now + ASSUMED_LIFETIME_MS)
    }

    private fun pemText(encoded: String): String = try {
        Pem.normalize(String(Base64.getDecoder().decode(encoded), Charsets.UTF_8))
    } catch (unreadable: IllegalArgumentException) {
        throw CloudException("The cluster's certificate authority could not be read", cause = unreadable)
    }
}
