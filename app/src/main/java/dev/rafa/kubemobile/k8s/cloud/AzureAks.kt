package dev.rafa.kubemobile.k8s.cloud

import dev.rafa.kubemobile.config.CloudAuth
import dev.rafa.kubemobile.config.CloudProvider
import dev.rafa.kubemobile.k8s.YamlIo
import dev.rafa.kubemobile.k8s.arrayAt
import dev.rafa.kubemobile.k8s.bool
import dev.rafa.kubemobile.k8s.long
import dev.rafa.kubemobile.k8s.objAt
import dev.rafa.kubemobile.k8s.str
import kotlinx.serialization.json.JsonObject
import java.util.Base64

/**
 * Azure Kubernetes Service, signed in to as a service principal: an app registration, its tenant
 * and a client secret.
 *
 * A cluster with Microsoft Entra ID integration accepts an Entra ID access token issued for the
 * "Azure Kubernetes Service AAD Server" application ([CloudAuth.AKS_SERVER_ID]).
 * `kubelogin get-token --login spn` gets one with the OAuth 2.0 client-credentials grant and the
 * scope `<server-id>/.default`; [token] sends that same request, so nothing has to run kubelogin.
 * The same grant with the Azure Resource Manager scope gives the token [clusters] and [resolve]
 * read the subscription with.
 *
 * Documented endpoints:
 * - `POST https://login.microsoftonline.com/{tenant}/oauth2/v2.0/token`
 *   (learn.microsoft.com/entra/identity-platform/v2-oauth2-client-creds-grant-flow)
 * - `GET https://management.azure.com/subscriptions?api-version=2022-12-01`
 *   (learn.microsoft.com/rest/api/resources/subscriptions/list)
 * - `GET https://management.azure.com/subscriptions/{subscriptionId}/providers/Microsoft.ContainerService/managedClusters?api-version=2026-10-01`
 *   (learn.microsoft.com/rest/api/aks/managed-clusters/list)
 * - `POST https://management.azure.com/subscriptions/{subscriptionId}/resourceGroups/{resourceGroupName}/providers/Microsoft.ContainerService/managedClusters/{resourceName}/listClusterUserCredential?api-version=2026-10-01`
 *   (learn.microsoft.com/rest/api/aks/managed-clusters/list-cluster-user-credentials)
 */
object AzureAksBackend : CloudBackend {
    override val provider = CloudProvider.AZURE

    /**
     * Shown as a cluster's status in place of its provisioning state when the list response has no
     * `properties.aadProfile`: the cluster only knows local accounts and accepts no Entra ID token.
     */
    const val STATUS_NO_ENTRA_ID = "No Entra ID"

    /**
     * Shown when `properties.aadProfile` is there without `managed: true`: the deprecated integration
     * with a server application per cluster, which kubelogin's service principal sign-in does not work with.
     */
    const val STATUS_LEGACY_ENTRA_ID = "Legacy Entra ID"

    /** The newest version of `Microsoft.ContainerService/managedClusters` that is not a preview. */
    private const val AKS_API_VERSION = "2026-10-01"

    /** The newest version of `Microsoft.Resources/subscriptions`. */
    private const val SUBSCRIPTIONS_API_VERSION = "2022-12-01"

    private const val TOKEN_PATH = "oauth2/v2.0/token"
    private const val MANAGED_CLUSTERS_PATH = "providers/Microsoft.ContainerService/managedClusters"
    private const val USER_CREDENTIAL_ACTION = "listClusterUserCredential"

    /** With client credentials there is nobody to consent to single permissions: the scope is always the resource and this. */
    private const val DEFAULT_SCOPE_SUFFIX = "/.default"
    private const val ARM_SCOPE = "https://management.azure.com$DEFAULT_SCOPE_SUFFIX"

    /** A subscription in this state is still listed, but "no operations are available" in it. */
    private const val SUBSCRIPTION_DELETED = "Deleted"

    /** The port every AKS API server listens on; the list response gives only the host name. */
    private const val API_SERVER_PORT = 443

    private const val MILLIS_PER_SECOND = 1000L

    /** Where a list gives up, so an answer that keeps naming a next page cannot keep the caller asking forever. */
    private const val MAX_PAGES = 50

    /** A tenant is a GUID or a verified domain. It becomes part of a URL, so nothing else is let through. */
    private val TENANT = Regex("^[A-Za-z0-9][A-Za-z0-9.-]{0,252}$")

    /** A managed cluster's resource id, which becomes the path of a request carrying a Resource Manager token. */
    private const val RESOURCE_ID_PREFIX = "/subscriptions/"

    override fun token(auth: CloudAuth, http: CloudHttp): CloudToken =
        signIn(auth, http, CloudAuth.AKS_SERVER_ID + DEFAULT_SCOPE_SUFFIX)

    /**
     * The clusters in [CloudAuth.subscriptionId], or in every subscription the principal has a role
     * in when none is given. Listing is per subscription because Azure has no tenant-wide list.
     */
    override fun clusters(auth: CloudAuth, http: CloudHttp): List<ManagedCluster> {
        val headers = armHeaders(auth, http)
        val management = http.endpoints.azureManagement
        val given = auth.subscriptionId?.takeIf { it.isNotBlank() }
        val subscriptions = if (given != null) listOf(given) else subscriptions(http, headers)
        return subscriptions.flatMap { subscription ->
            val first = "$management/subscriptions/$subscription/$MANAGED_CLUSTERS_PATH?api-version=$AKS_API_VERSION"
            everyPage(http, headers, first).mapNotNull { cluster(it, auth) }
        }
    }

    /**
     * Reads the endpoint and the CA from the kubeconfig Azure hands a cluster's users, which is the
     * only place the CA is published. Only its `clusters` entry is used: the `users` entry names
     * kubelogin, or holds a local account's credential on a cluster without Entra ID.
     */
    override fun resolve(cluster: ManagedCluster, http: CloudHttp): ManagedCluster {
        // Appended to the host as it is: an id that is not a path would turn the host into something else.
        if (!cluster.id.startsWith(RESOURCE_ID_PREFIX)) throw CloudException("${cluster.name} has no Azure resource id")
        val url = "${http.endpoints.azureManagement}${cluster.id}/$USER_CREDENTIAL_ACTION?api-version=$AKS_API_VERSION"
        // The action takes no parameters; an empty object is the body the shared client can send.
        val answer = http.postJson(url, JsonObject(emptyMap()), armHeaders(cluster.auth, http)) as? JsonObject
        val encoded = answer?.arrayAt("kubeconfigs")?.firstNotNullOfOrNull { (it as? JsonObject)?.str("value") }
        // The parser's own error quotes the text it failed on, and that text can hold a credential.
        val entry = encoded?.let { runCatching { kubeconfigCluster(it) }.getOrNull() }
            ?: throw CloudException("Azure returned no readable kubeconfig for ${cluster.name}")
        return cluster.copy(
            server = entry.str("server")?.takeIf { it.isNotBlank() } ?: cluster.server,
            caPem = entry.str("certificate-authority-data")?.let(::decode) ?: cluster.caPem,
        )
    }

    /** The `cluster` block of the first cluster in a base64 kubeconfig. AKS puts exactly one in. */
    private fun kubeconfigCluster(encoded: String): JsonObject? =
        (YamlIo.parse(decode(encoded)) as? JsonObject)?.objAt("clusters/0/cluster")

    private fun decode(base64: String): String = String(Base64.getMimeDecoder().decode(base64), Charsets.UTF_8)

    /**
     * The client-credentials grant for [scope]. The expiry counts from before the request went out,
     * so the token is never believed to last longer than Entra ID meant.
     */
    private fun signIn(auth: CloudAuth, http: CloudHttp, scope: String): CloudToken {
        val missing = auth.missing
        if (missing.isNotEmpty()) throw CloudException("The Azure service principal is incomplete: ${missing.joinToString()}")
        if (!TENANT.matches(auth.tenantId.orEmpty())) throw CloudException("Tenant ID is not valid; it is a GUID or a domain")
        val asked = http.now()
        val answer = http.postForm(
            "${http.endpoints.azureLogin}/${auth.tenantId}/$TOKEN_PATH",
            mapOf(
                "grant_type" to "client_credentials",
                "client_id" to auth.clientId.orEmpty(),
                "client_secret" to auth.clientSecret.orEmpty(),
                "scope" to scope,
            ),
        ) as? JsonObject
        val value = answer?.str("access_token")
        val lifetimeSeconds = answer?.long("expires_in")
        if (value.isNullOrBlank() || lifetimeSeconds == null) throw CloudException("Microsoft Entra ID answered without a token")
        return CloudToken(value, asked + lifetimeSeconds * MILLIS_PER_SECOND)
    }

    private fun armHeaders(auth: CloudAuth, http: CloudHttp): Map<String, String> =
        mapOf("Authorization" to "Bearer ${signIn(auth, http, ARM_SCOPE).value}")

    private fun subscriptions(http: CloudHttp, headers: Map<String, String>): List<String> =
        everyPage(http, headers, "${http.endpoints.azureManagement}/subscriptions?api-version=$SUBSCRIPTIONS_API_VERSION")
            .filter { it.str("state") != SUBSCRIPTION_DELETED }
            .mapNotNull { it.str("subscriptionId") }

    /**
     * Every item of a Resource Manager list. A long list comes in pages, each naming the next in
     * `nextLink`, a whole URL that already carries the `api-version` and the continuation token.
     * The link is followed only while it stays on Resource Manager: the request carries a token
     * for the whole subscription, and an answer does not get to say where that is sent.
     */
    private fun everyPage(http: CloudHttp, headers: Map<String, String>, first: String): List<JsonObject> {
        val items = ArrayList<JsonObject>()
        val origin = "${http.endpoints.azureManagement.trimEnd('/')}/"
        var url: String? = first
        var pages = 0
        while (url != null && pages < MAX_PAGES) {
            val page = http.get(url, headers) as? JsonObject ?: throw CloudException("Azure answered with something that is not a list")
            page.arrayAt("value")?.forEach { if (it is JsonObject) items += it }
            url = page.str("nextLink")?.takeIf { it.isNotBlank() }
            if (url != null && !url.startsWith(origin)) throw CloudException("Azure named a next page outside Resource Manager")
            pages++
        }
        return items
    }

    private fun cluster(item: JsonObject, auth: CloudAuth): ManagedCluster? {
        val id = item.str("id") ?: return null
        val properties = item.objAt("properties")
        // A private cluster can be without a public name; then the private one is all there is.
        val host = properties?.str("fqdn")?.takeIf { it.isNotBlank() } ?: properties?.str("privateFQDN")?.takeIf { it.isNotBlank() }
        return ManagedCluster(
            provider = CloudProvider.AZURE,
            id = id,
            name = item.str("name") ?: id.substringAfterLast('/'),
            region = item.str("location").orEmpty(),
            // What is running, with its patch number; `kubernetesVersion` is what was asked for and may be `1.33`.
            version = properties?.str("currentKubernetesVersion") ?: properties?.str("kubernetesVersion").orEmpty(),
            status = signInObstacle(properties) ?: properties?.str("provisioningState").orEmpty(),
            server = host?.let { "https://$it:$API_SERVER_PORT" }.orEmpty(),
            caPem = null,
            auth = auth.copy(clusterId = id),
        )
    }

    /** Why a service principal's token would be refused by this cluster, or null when it is accepted. */
    private fun signInObstacle(properties: JsonObject?): String? {
        val entra = properties?.objAt("aadProfile") ?: return STATUS_NO_ENTRA_ID
        return if (entra.bool("managed") == true) null else STATUS_LEGACY_ENTRA_ID
    }
}
