package dev.rafa.kubemobile.k8s.cloud

import dev.rafa.kubemobile.config.CloudAuth
import dev.rafa.kubemobile.config.CloudProvider
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.Base64

/** DigitalOcean's API stands in as a local server answering in the shapes its reference documents. */
class DigitalOceanTest {

    private val server = MockWebServer()

    /** 2019-11-01T00:00:00Z, a week and a bit before the documented example expiry used below. */
    private val clock = 1_572_566_400_000L
    private lateinit var http: CloudHttp

    private val apiToken = "dop_v1_0123456789abcdef"
    private val clusterId = "bd5f5959-5e1e-4205-a714-a914373942af"
    private val auth = CloudAuth(CloudProvider.DIGITALOCEAN, apiToken = apiToken)
    private val bound = auth.copy(clusterId = clusterId)

    private val caPem = "-----BEGIN CERTIFICATE-----\nMIIDJzCCAg+gAwIBAgICBnUwDQYJKoZIhvcNAQELBQAw\n-----END CERTIFICATE-----"

    @Before
    fun setUp() {
        server.start()
        http = CloudHttp(endpoints = CloudEndpoints(digitalOcean = server.url("/").toString()), now = { clock })
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun cluster(id: String, name: String) = """
        {"id":"$id","name":"$name","region":"nyc1","version":"1.33.1-do.0",
         "endpoint":"https://$id.k8s.ondigitalocean.com","status":{"state":"running"}}
    """.trimIndent()

    /** A page of the list; [next] is the link the real API would give, which must not be followed as it stands. */
    private fun page(clusters: List<String>, next: Int? = null): MockResponse {
        val links = if (next == null) "{}" else
            """{"pages":{"next":"https://api.digitalocean.com/v2/kubernetes/clusters?page=$next&per_page=200"}}"""
        return MockResponse().setBody("""{"kubernetes_clusters":[${clusters.joinToString(",")}],"links":$links,"meta":{"total":3}}""")
    }

    private fun credentials(
        token: String? = "doks-cluster-token",
        expiresAt: String? = "2019-11-09T11:50:28.889080521Z",
    ): MockResponse {
        val fields = listOfNotNull(
            """"server":"https://$clusterId.k8s.ondigitalocean.com"""",
            """"certificate_authority_data":"${Base64.getEncoder().encodeToString("$caPem\n".toByteArray())}"""",
            """"client_certificate_data":null""",
            """"client_key_data":null""",
            token?.let { """"token":"$it"""" },
            expiresAt?.let { """"expires_at":"$it"""" },
        )
        return MockResponse().setBody("{${fields.joinToString(",")}}")
    }

    @Test
    fun listingAsksForPageAfterPageUntilTheProviderOffersNoNext() {
        server.enqueue(page(listOf(cluster("a1", "alpha"), cluster("b2", "beta")), next = 2))
        server.enqueue(page(listOf(cluster("c3", "gamma"))))

        val listed = DigitalOceanBackend.clusters(auth, http)

        assertEquals(listOf("alpha", "beta", "gamma"), listed.map { it.name })
        val first = server.takeRequest()
        assertEquals("GET", first.method)
        assertEquals("/v2/kubernetes/clusters?page=1&per_page=200", first.path)
        assertEquals("/v2/kubernetes/clusters?page=2&per_page=200", server.takeRequest().path)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aProviderThatAlwaysOffersAnotherPageIsNotAskedForever() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val number = request.requestUrl!!.queryParameter("page")!!.toInt()
                return page(listOf(cluster("id-$number", "cluster-$number")), next = number + 1)
            }
        }

        val listed = DigitalOceanBackend.clusters(auth, http)

        assertEquals(DigitalOceanBackend.MAX_PAGES, server.requestCount)
        assertEquals(DigitalOceanBackend.MAX_PAGES, listed.size)
    }

    @Test
    fun aListedClusterCarriesWhatTheProviderSaysAndTheCredentialBoundToIt() {
        server.enqueue(page(listOf(cluster(clusterId, "prod-cluster-01"))))

        val listed = DigitalOceanBackend.clusters(auth, http).single()

        assertEquals(
            ManagedCluster(
                provider = CloudProvider.DIGITALOCEAN,
                id = clusterId,
                name = "prod-cluster-01",
                region = "nyc1",
                version = "1.33.1-do.0",
                status = "running",
                server = "https://$clusterId.k8s.ondigitalocean.com",
                caPem = null,
                auth = CloudAuth(CloudProvider.DIGITALOCEAN, clusterId = clusterId, apiToken = apiToken),
            ),
            listed,
        )
    }

    @Test
    fun aClusterStillBeingProvisionedIsListedWithoutAnEndpoint() {
        server.enqueue(page(listOf("""{"id":"new-1","name":"fresh","region":"fra1","version":"1.33.1-do.0","status":{"state":"provisioning"}}""")))

        val listed = DigitalOceanBackend.clusters(auth, http).single()

        assertEquals("provisioning", listed.status)
        assertEquals("", listed.server)
    }

    @Test
    fun everyRequestCarriesTheApiTokenAsABearer() {
        server.enqueue(page(emptyList()))
        server.enqueue(credentials())
        server.enqueue(credentials())

        DigitalOceanBackend.clusters(auth, http)
        DigitalOceanBackend.token(bound, http)
        DigitalOceanBackend.resolve(ManagedCluster(CloudProvider.DIGITALOCEAN, clusterId, "prod", "nyc1", "", "running", "", null, bound), http)

        repeat(3) { assertEquals("Bearer $apiToken", server.takeRequest().getHeader("Authorization")) }
    }

    @Test
    fun aTokenIsTheOneInTheCredentialsAnswerAndEndsWhenTheProviderSays() {
        server.enqueue(credentials())

        val token = DigitalOceanBackend.token(bound, http)

        assertEquals("doks-cluster-token", token.value)
        assertEquals(1_573_300_228_889L, token.expiresAtMs)   // 2019-11-09T11:50:28.889Z
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        // An hour is asked for; left out, the provider would hand out a week-long token every time.
        assertEquals("/v2/kubernetes/clusters/$clusterId/credentials?expiry_seconds=3600", request.path)
    }

    @Test
    fun aTokenWhoseEndIsNotStatedIsTrustedForAnHour() {
        server.enqueue(credentials(expiresAt = null))
        server.enqueue(credentials(expiresAt = "0001-01-01T00:00:00Z"))
        server.enqueue(credentials(expiresAt = "soon"))

        repeat(3) { assertEquals(clock + 3_600_000L, DigitalOceanBackend.token(bound, http).expiresAtMs) }
    }

    @Test
    fun aClusterThatAnswersWithoutATokenIsRefusedWithAReason() {
        server.enqueue(credentials(token = null))
        try {
            DigitalOceanBackend.token(bound, http)
            fail("there is no token to return")
        } catch (refused: CloudException) {
            assertTrue(refused.message!!.contains("no token"))
        }
    }

    @Test
    fun resolveFillsInTheEndpointAndTheAuthorityAsPemText() {
        server.enqueue(credentials())
        val listed = ManagedCluster(CloudProvider.DIGITALOCEAN, clusterId, "prod", "nyc1", "1.33.1-do.0", "provisioning", "", null, bound)

        val resolved = DigitalOceanBackend.resolve(listed, http)

        assertEquals(listed.copy(server = "https://$clusterId.k8s.ondigitalocean.com", caPem = caPem), resolved)
        assertEquals("/v2/kubernetes/clusters/$clusterId/credentials?expiry_seconds=3600", server.takeRequest().path)
    }

    @Test
    fun aRefusedApiTokenSurfacesAs401WithoutTheTokenInItsMessage() {
        val calls = listOf<() -> Any>(
            { DigitalOceanBackend.clusters(auth, http) },
            { DigitalOceanBackend.token(bound, http) },
        )
        for (call in calls) {
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"id":"unauthorized","message":"Unable to authenticate you."}"""))
            try {
                call()
                fail("a 401 from the provider must surface")
            } catch (refused: CloudException) {
                assertEquals(401, refused.code)
                assertTrue(refused.message!!.contains("Unable to authenticate you."))
                assertFalse(refused.message!!.contains(apiToken))
            }
        }
    }

    @Test
    fun aMissingApiTokenOrClusterIdIsNamedAndNothingIsSent() {
        val withoutSecret = CloudAuth(CloudProvider.DIGITALOCEAN, clusterId = clusterId)
        val calls = listOf<Pair<String, () -> Any>>(
            "API token" to { DigitalOceanBackend.clusters(withoutSecret, http) },
            "API token" to { DigitalOceanBackend.clusters(withoutSecret.copy(apiToken = "  "), http) },
            "API token" to { DigitalOceanBackend.token(withoutSecret, http) },
            "cluster ID" to { DigitalOceanBackend.token(auth, http) },
            "cluster ID" to { DigitalOceanBackend.resolve(ManagedCluster(CloudProvider.DIGITALOCEAN, "", "prod", "nyc1", "", "", "", null, auth), http) },
        )
        for ((missing, call) in calls) {
            try {
                call()
                fail("a call without its $missing must be refused")
            } catch (refused: CloudException) {
                assertTrue(refused.message!!.contains(missing))
            }
        }
        assertEquals(0, server.requestCount)
    }
}
