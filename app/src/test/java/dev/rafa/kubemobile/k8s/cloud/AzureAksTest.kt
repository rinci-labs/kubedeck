package dev.rafa.kubemobile.k8s.cloud

import dev.rafa.kubemobile.config.CloudAuth
import dev.rafa.kubemobile.config.CloudProvider
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.URLDecoder
import java.util.Base64

/** One local server stands in for both Microsoft Entra ID and Azure Resource Manager; the paths tell them apart. */
class AzureAksTest {

    private val server = MockWebServer()
    private val clock = 1_700_000_000_000L
    private lateinit var http: CloudHttp

    private val principal = CloudAuth(
        CloudProvider.AZURE,
        tenantId = TENANT,
        clientId = CLIENT_ID,
        clientSecret = SECRET,
    )

    @Before
    fun setUp() {
        server.start()
        val base = server.url("/").toString().removeSuffix("/")
        http = CloudHttp(endpoints = CloudEndpoints(azureLogin = base, azureManagement = base), now = { clock })
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun enqueue(body: String, code: Int = 200) {
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))
    }

    private fun enqueueToken(value: String, expiresIn: Int = 3599) =
        enqueue("""{"token_type":"Bearer","expires_in":$expiresIn,"access_token":"$value"}""")

    private fun form(request: RecordedRequest): Map<String, String> =
        request.body.readUtf8().split('&').associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }

    private fun clusterJson(
        subscription: String,
        name: String,
        properties: String,
        location: String = "westeurope",
    ) = """{"id":"${clusterId(subscription, name)}","name":"$name","type":"Microsoft.ContainerService/managedClusters","location":"$location","properties":$properties}"""

    private fun entraCluster(subscription: String, name: String) = clusterJson(
        subscription,
        name,
        """{"provisioningState":"Succeeded","kubernetesVersion":"1.33","currentKubernetesVersion":"1.33.2","fqdn":"$name-dns.hcp.westeurope.azmk8s.io","aadProfile":{"managed":true,"enableAzureRBAC":true,"tenantID":"$TENANT"}}""",
    )

    private fun page(vararg items: String, nextLink: String? = null): String {
        val next = nextLink?.let { ""","nextLink":"$it"""" }.orEmpty()
        return """{"value":[${items.joinToString(",")}]$next}"""
    }

    /* ------------------------------------------- token ------------------------------------------- */

    @Test
    fun theTokenIsAskedOfTheTenantWithTheClientCredentialsGrantForTheAksServerApplication() {
        enqueueToken("aks-token", expiresIn = 3599)

        val token = AzureAksBackend.token(principal, http)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/$TENANT/oauth2/v2.0/token", request.path)
        assertTrue(request.getHeader("Content-Type")!!.startsWith("application/x-www-form-urlencoded"))
        assertEquals(
            mapOf(
                "grant_type" to "client_credentials",
                "client_id" to CLIENT_ID,
                "client_secret" to SECRET,
                "scope" to "${CloudAuth.AKS_SERVER_ID}/.default",
            ),
            form(request),
        )
        assertEquals(CloudToken("aks-token", clock + 3_599_000L), token)
    }

    @Test
    fun aTenantThatIsNotAGuidOrADomainIsRefusedBeforeItBecomesPartOfAnAddress() {
        try {
            AzureAksBackend.token(principal.copy(tenantId = "common/../evil"), http)
            fail("a tenant with a path in it must not reach the login endpoint")
        } catch (refused: CloudException) {
            assertTrue(refused.message!!.contains("Tenant ID"))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aNextPageOutsideResourceManagerIsNotFollowedWithTheToken() {
        enqueueToken("arm-token")
        enqueue(page(entraCluster(SUB_A, "prod"), nextLink = "https://elsewhere.example/steal"))

        try {
            AzureAksBackend.clusters(principal.copy(subscriptionId = SUB_A), http)
            fail("the Resource Manager token must stay on Resource Manager")
        } catch (refused: CloudException) {
            assertTrue(refused.message!!.contains("outside Resource Manager"))
        }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aRefusedSecretSurfacesAsA401ThatDoesNotRepeatTheSecret() {
        enqueue(
            """{"error":"invalid_client","error_description":"AADSTS7000215: Invalid client secret provided. Ensure the secret being sent in the request is the client secret value, not the client secret ID.","error_codes":[7000215]}""",
            code = 401,
        )

        try {
            AzureAksBackend.token(principal, http)
            fail("a refused secret must not yield a token")
        } catch (refused: CloudException) {
            assertEquals(401, refused.code)
            assertTrue(refused.message!!.contains("AADSTS7000215"))
            assertFalse(refused.message!!.contains(SECRET))
        }
    }

    @Test
    fun aRefusedSecretStopsTheListingBeforeResourceManagerIsAsked() {
        enqueue("""{"error":"invalid_client","error_description":"AADSTS7000215: Invalid client secret provided."}""", code = 401)

        try {
            AzureAksBackend.clusters(principal.copy(subscriptionId = SUB_A), http)
            fail("there is no token to list with")
        } catch (refused: CloudException) {
            assertEquals(401, refused.code)
            assertFalse(refused.message!!.contains(SECRET))
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aMissingTenantClientIdOrSecretIsNamedAndNothingIsSent() {
        val incomplete = mapOf(
            "Tenant ID" to principal.copy(tenantId = null),
            "Client ID" to principal.copy(clientId = " "),
            "Client secret" to principal.copy(clientSecret = ""),
        )
        for ((name, auth) in incomplete) {
            val calls = listOf<() -> Any>(
                { AzureAksBackend.token(auth, http) },
                { AzureAksBackend.clusters(auth, http) },
            )
            for (call in calls) {
                try {
                    call()
                    fail("$name is missing")
                } catch (missing: CloudException) {
                    assertTrue(missing.message, missing.message!!.contains(name))
                }
            }
        }
        assertEquals(0, server.requestCount)
    }

    /* ------------------------------------------ clusters ----------------------------------------- */

    @Test
    fun theClustersOfTheGivenSubscriptionAreListedPageByPageWithAResourceManagerToken() {
        val auth = principal.copy(subscriptionId = SUB_A)
        val secondPage = "/subscriptions/$SUB_A/providers/Microsoft.ContainerService/managedClusters?api-version=2026-10-01&%24skiptoken=page2"
        enqueueToken("arm-token")
        enqueue(page(entraCluster(SUB_A, "prod"), nextLink = server.url(secondPage).toString()))
        enqueue(page(entraCluster(SUB_A, "staging")))

        val clusters = AzureAksBackend.clusters(auth, http)

        val signIn = server.takeRequest()
        assertEquals("/$TENANT/oauth2/v2.0/token", signIn.path)
        assertEquals("https://management.azure.com/.default", form(signIn)["scope"])

        val first = server.takeRequest()
        assertEquals("GET", first.method)
        assertEquals("/subscriptions/$SUB_A/providers/Microsoft.ContainerService/managedClusters?api-version=2026-10-01", first.path)
        assertEquals("Bearer arm-token", first.getHeader("Authorization"))

        val second = server.takeRequest()
        assertEquals("GET", second.method)
        assertEquals(secondPage, second.path)
        assertEquals("Bearer arm-token", second.getHeader("Authorization"))
        assertEquals(3, server.requestCount)

        assertEquals(
            ManagedCluster(
                provider = CloudProvider.AZURE,
                id = clusterId(SUB_A, "prod"),
                name = "prod",
                region = "westeurope",
                version = "1.33.2",
                status = "Succeeded",
                server = "https://prod-dns.hcp.westeurope.azmk8s.io:443",
                caPem = null,
                auth = auth.copy(clusterId = clusterId(SUB_A, "prod")),
            ),
            clusters[0],
        )
        assertEquals(listOf("prod", "staging"), clusters.map { it.name })
    }

    @Test
    fun withoutASubscriptionTheClustersOfEveryVisibleOneAreListed() {
        enqueueToken("arm-token")
        enqueue(
            page(
                """{"id":"/subscriptions/$SUB_A","subscriptionId":"$SUB_A","displayName":"Production","state":"Enabled"}""",
                """{"id":"/subscriptions/$SUB_B","subscriptionId":"$SUB_B","displayName":"Sandbox","state":"Warned"}""",
            ),
        )
        enqueue(page(entraCluster(SUB_A, "prod")))
        enqueue(page(entraCluster(SUB_B, "sandbox")))

        val clusters = AzureAksBackend.clusters(principal, http)

        server.takeRequest()
        val discovery = server.takeRequest()
        assertEquals("GET", discovery.method)
        assertEquals("/subscriptions?api-version=2022-12-01", discovery.path)
        assertEquals("Bearer arm-token", discovery.getHeader("Authorization"))
        for (subscription in listOf(SUB_A, SUB_B)) {
            val listing = server.takeRequest()
            assertEquals("/subscriptions/$subscription/providers/Microsoft.ContainerService/managedClusters", listing.requestUrl!!.encodedPath)
            assertEquals("2026-10-01", listing.requestUrl!!.queryParameter("api-version"))
            assertEquals("Bearer arm-token", listing.getHeader("Authorization"))
        }
        assertEquals(4, server.requestCount)
        assertEquals(listOf(clusterId(SUB_A, "prod"), clusterId(SUB_B, "sandbox")), clusters.map { it.id })
        assertEquals(clusters.map { it.id }, clusters.map { it.auth.clusterId })
    }

    @Test
    fun theSubscriptionsThemselvesAreReadPageByPageAndADeletedOneIsLeftOut() {
        val secondPage = "/subscriptions?api-version=2022-12-01&%24skiptoken=page2"
        enqueueToken("arm-token")
        enqueue(
            page(
                """{"subscriptionId":"$SUB_A","state":"Enabled"}""",
                """{"subscriptionId":"gone","state":"Deleted"}""",
                nextLink = server.url(secondPage).toString(),
            ),
        )
        enqueue(page("""{"subscriptionId":"$SUB_B","state":"Enabled"}"""))
        enqueue(page())
        enqueue(page(entraCluster(SUB_B, "sandbox")))

        val clusters = AzureAksBackend.clusters(principal, http)

        val paths = (1..server.requestCount).map { server.takeRequest().path }
        assertEquals(
            listOf(
                "/$TENANT/oauth2/v2.0/token",
                "/subscriptions?api-version=2022-12-01",
                secondPage,
                "/subscriptions/$SUB_A/providers/Microsoft.ContainerService/managedClusters?api-version=2026-10-01",
                "/subscriptions/$SUB_B/providers/Microsoft.ContainerService/managedClusters?api-version=2026-10-01",
            ),
            paths,
        )
        assertEquals(listOf("sandbox"), clusters.map { it.name })
    }

    @Test
    fun aPrivateClusterIsReachedByItsPrivateNameWhenItHasNoPublicOne() {
        enqueueToken("arm-token")
        enqueue(
            page(
                clusterJson(
                    SUB_A,
                    "internal",
                    """{"provisioningState":"Updating","kubernetesVersion":"1.32","privateFQDN":"internal-abc.11111111.privatelink.westeurope.azmk8s.io","aadProfile":{"managed":true}}""",
                ),
                clusterJson(
                    SUB_A,
                    "both",
                    """{"provisioningState":"Succeeded","fqdn":"both-dns.hcp.westeurope.azmk8s.io","privateFQDN":"both-abc.22222222.privatelink.westeurope.azmk8s.io","aadProfile":{"managed":true}}""",
                ),
                clusterJson(SUB_A, "creating", """{"provisioningState":"Creating","aadProfile":{"managed":true}}"""),
            ),
        )

        val (internal, both, creating) = AzureAksBackend.clusters(principal.copy(subscriptionId = SUB_A), http)

        assertEquals("https://internal-abc.11111111.privatelink.westeurope.azmk8s.io:443", internal.server)
        assertEquals("1.32", internal.version)
        assertEquals("Updating", internal.status)
        assertEquals("https://both-dns.hcp.westeurope.azmk8s.io:443", both.server)
        assertEquals("", creating.server)
        assertEquals("Creating", creating.status)
    }

    @Test
    fun aClusterWithoutManagedEntraIdSaysSoInPlaceOfItsState() {
        enqueueToken("arm-token")
        enqueue(
            page(
                clusterJson(SUB_A, "local", """{"provisioningState":"Succeeded","fqdn":"local-dns.hcp.westeurope.azmk8s.io"}"""),
                clusterJson(
                    SUB_A,
                    "legacy",
                    """{"provisioningState":"Succeeded","fqdn":"legacy-dns.hcp.westeurope.azmk8s.io","aadProfile":{"serverAppID":"99999999-0000-0000-0000-000000000000","clientAppID":"88888888-0000-0000-0000-000000000000","tenantID":"$TENANT"}}""",
                ),
                entraCluster(SUB_A, "prod"),
            ),
        )

        val clusters = AzureAksBackend.clusters(principal.copy(subscriptionId = SUB_A), http)

        assertEquals(listOf("No Entra ID", "Legacy Entra ID", "Succeeded"), clusters.map { it.status })
    }

    /* ------------------------------------------- resolve ----------------------------------------- */

    private fun listed(server: String = "https://prod-dns.hcp.westeurope.azmk8s.io:443") = ManagedCluster(
        provider = CloudProvider.AZURE,
        id = clusterId(SUB_A, "prod"),
        name = "prod",
        region = "westeurope",
        version = "1.33.2",
        status = "Succeeded",
        server = server,
        caPem = null,
        auth = principal.copy(clusterId = clusterId(SUB_A, "prod")),
    )

    private fun base64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())

    @Test
    fun resolvingReadsTheServerAndTheCaOutOfTheUserKubeconfig() {
        val kubeconfig = """
            apiVersion: v1
            kind: Config
            clusters:
            - name: prod
              cluster:
                certificate-authority-data: ${base64(CA_PEM)}
                server: https://prod-dns-1a2b3c4d.hcp.westeurope.azmk8s.io:443
            contexts:
            - name: prod
              context:
                cluster: prod
                user: clusterUser_rg-apps_prod
            current-context: prod
            users:
            - name: clusterUser_rg-apps_prod
              user:
                exec:
                  apiVersion: client.authentication.k8s.io/v1beta1
                  command: kubelogin
                  args:
                  - get-token
                  - --server-id
                  - ${CloudAuth.AKS_SERVER_ID}
                  - --tenant-id
                  - $TENANT
        """.trimIndent()
        enqueueToken("arm-token")
        enqueue("""{"kubeconfigs":[{"name":"clusterUser","value":"${base64(kubeconfig)}"}]}""")

        val resolved = AzureAksBackend.resolve(listed(), http)

        val signIn = server.takeRequest()
        assertEquals("/$TENANT/oauth2/v2.0/token", signIn.path)
        assertEquals("https://management.azure.com/.default", form(signIn)["scope"])
        val action = server.takeRequest()
        assertEquals("POST", action.method)
        assertEquals("${clusterId(SUB_A, "prod")}/listClusterUserCredential?api-version=2026-10-01", action.path)
        assertEquals("Bearer arm-token", action.getHeader("Authorization"))
        assertEquals("{}", action.body.readUtf8())

        assertEquals("https://prod-dns-1a2b3c4d.hcp.westeurope.azmk8s.io:443", resolved.server)
        assertEquals(CA_PEM, resolved.caPem)
        assertEquals(listed().copy(server = resolved.server, caPem = resolved.caPem), resolved)
    }

    @Test
    fun aKubeconfigThatCannotBeReadIsReportedWithoutQuotingIt() {
        val broken = "clusters: [ {token: local-account-token"
        enqueueToken("arm-token")
        enqueue("""{"kubeconfigs":[{"name":"clusterUser","value":"${base64(broken)}"}]}""")

        try {
            AzureAksBackend.resolve(listed(), http)
            fail("there is no cluster entry to read")
        } catch (unreadable: CloudException) {
            assertTrue(unreadable.message!!.contains("prod"))
            assertFalse(unreadable.message!!.contains("local-account-token"))
            assertNull(unreadable.cause)
        }
    }

    @Test
    fun aRefusalToHandOutTheKubeconfigKeepsAzuresOwnSentence() {
        enqueueToken("arm-token")
        enqueue(
            """{"error":{"code":"AuthorizationFailed","message":"The client does not have authorization to perform action 'Microsoft.ContainerService/managedClusters/listClusterUserCredential/action'."}}""",
            code = 403,
        )

        try {
            AzureAksBackend.resolve(listed(), http)
            fail("the role that reads the kubeconfig is missing")
        } catch (refused: CloudException) {
            assertEquals(403, refused.code)
            assertTrue(refused.message!!.contains("listClusterUserCredential/action"))
        }
    }

    private companion object {
        const val TENANT = "aaaabbbb-0000-cccc-1111-dddd2222eeee"
        const val CLIENT_ID = "00001111-aaaa-2222-bbbb-3333cccc4444"
        const val SECRET = "s3cr~et.Value_With-Symbols+/="
        const val SUB_A = "291bba3f-e0a5-47bc-a099-3bdcb2a50a05"
        const val SUB_B = "72ac930a-f34e-42d8-b06d-dc2a9e12ed71"
        const val CA_PEM = "-----BEGIN CERTIFICATE-----\nMIIE6DCCAtCgAwIBAgIQexample\n-----END CERTIFICATE-----\n"

        fun clusterId(subscription: String, name: String) =
            "/subscriptions/$subscription/resourceGroups/rg-apps/providers/Microsoft.ContainerService/managedClusters/$name"
    }
}
