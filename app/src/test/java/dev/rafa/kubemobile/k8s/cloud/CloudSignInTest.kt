package dev.rafa.kubemobile.k8s.cloud

import dev.rafa.kubemobile.config.CloudAuth
import dev.rafa.kubemobile.config.CloudProvider
import dev.rafa.kubemobile.config.ClusterProfile
import dev.rafa.kubemobile.k8s.ClientFactory
import dev.rafa.kubemobile.k8s.KubeApiException
import dev.rafa.kubemobile.k8s.KubeConnection
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** The API server stands in as a local server; the provider is a counter that hands out numbered tokens. */
class CloudSignInTest {

    private val server = MockWebServer()
    private var clock = 1_000_000L
    private var minted = 0
    private var lifetimeMs = 3_600_000L

    private val provider = object : CloudBackend {
        override val provider = CloudProvider.DIGITALOCEAN
        override fun clusters(auth: CloudAuth, http: CloudHttp) = emptyList<ManagedCluster>()
        override fun token(auth: CloudAuth, http: CloudHttp) = CloudToken("token-${++minted}", clock + lifetimeMs)
    }

    private fun profile(auth: CloudAuth = CloudAuth(CloudProvider.DIGITALOCEAN, clusterId = "c1", apiToken = "dop_v1_x")) =
        ClusterProfile(id = "p-${System.nanoTime()}", name = "do", server = server.url("/").toString(), cloud = auth)

    private fun get(profile: ClusterProfile) = runBlocking { KubeConnection(profile, ClientFactory()).get("/version") }

    @Before
    fun setUp() {
        server.start()
        CloudTokens.http = CloudHttp(now = { clock })
        CloudTokens.backends = { provider }
    }

    @After
    fun tearDown() {
        server.shutdown()
        CloudTokens.http = CloudHttp()
        CloudTokens.backends = Cloud::backend
    }

    @Test
    fun everyRequestCarriesTheProvidersTokenAndOneTokenServesMany() {
        val profile = profile()
        val connection = KubeConnection(profile, ClientFactory())
        repeat(3) { server.enqueue(MockResponse().setBody("{}")) }
        runBlocking { repeat(3) { connection.get("/version") } }
        repeat(3) { assertEquals("Bearer token-1", server.takeRequest().getHeader("Authorization")) }
        assertEquals(1, minted)
    }

    @Test
    fun aTokenAboutToLapseIsReplacedBeforeItIsSent() {
        val profile = profile()
        val connection = KubeConnection(profile, ClientFactory())
        repeat(2) { server.enqueue(MockResponse().setBody("{}")) }
        runBlocking { connection.get("/version") }
        clock += lifetimeMs - 30_000   // half a minute left: inside the margin
        runBlocking { connection.get("/version") }
        server.takeRequest()
        assertEquals("Bearer token-2", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun aRejectedTokenIsReplacedAndTheRequestSentOnceMore() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Unauthorized"}"""))
        server.enqueue(MockResponse().setBody("""{"gitVersion":"v1.33.1"}"""))
        val answer = get(profile())
        assertTrue(answer.toString().contains("v1.33.1"))
        assertEquals("Bearer token-1", server.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer token-2", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun aSecondRejectionIsReportedAndNotRetriedForever() {
        repeat(2) { server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Unauthorized"}""")) }
        try {
            get(profile())
            fail("a 401 after a fresh token must surface")
        } catch (refused: KubeApiException) {
            assertEquals(401, refused.code)
        }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun anEditedCredentialNeverReusesTheTokenOfTheOldOne() {
        val first = profile()
        val edited = first.copy(cloud = first.cloud!!.copy(apiToken = "dop_v1_rotated"))
        repeat(2) { server.enqueue(MockResponse().setBody("{}")) }
        get(first)
        get(edited)
        server.takeRequest()
        assertEquals("Bearer token-2", server.takeRequest().getHeader("Authorization"))
    }

    /* --------------------------- a kubeconfig's cluster, checked at the provider --------------------------- */

    private val listed = ManagedCluster(
        provider = CloudProvider.DIGITALOCEAN,
        id = "c1",
        name = "prod",
        region = "sgp1",
        version = "1.33.1",
        status = "running",
        server = "https://C1.k8s.ondigitalocean.com",
        caPem = null,
        auth = CloudAuth(CloudProvider.DIGITALOCEAN, clusterId = "c1", apiToken = "dop_v1_x"),
    )

    private val completing = object : CloudBackend {
        override val provider = CloudProvider.DIGITALOCEAN
        override fun clusters(auth: CloudAuth, http: CloudHttp) = listOf(listed)
        override fun token(auth: CloudAuth, http: CloudHttp) = CloudToken("unused", 0)
        override fun resolve(cluster: ManagedCluster, http: CloudHttp) = cluster.copy(caPem = "PROVIDER-CA")
    }

    private fun imported(server: String) = ClusterProfile(
        id = "p1",
        name = "from-a-file",
        server = server,
        caCertPem = "FILE-CA",
        insecureSkipTlsVerify = true,
        // What the file says the cluster is; the provider's own answer replaces it.
        cloud = CloudAuth(CloudProvider.DIGITALOCEAN, clusterId = "some-other-cluster"),
    )

    @Test
    fun aKubeconfigsClusterIsBoundToTheOneItsProviderListsAtThatAddress() {
        val adopted = Cloud.adopt(imported("https://c1.k8s.ondigitalocean.com:443/"), listOf(listed), CloudHttp(), completing)
        assertEquals("c1", adopted.cloud!!.clusterId)
        assertTrue(adopted.cloud!!.hasSecret)
        // The provider's CA is trusted from then on, and the file's "skip verification" is undone.
        assertEquals("PROVIDER-CA", adopted.caCertPem)
        assertEquals(false, adopted.insecureSkipTlsVerify)
    }

    @Test
    fun anAddressTheProviderDoesNotListNeverGetsTheCredential() {
        try {
            Cloud.adopt(imported("https://c1.k8s.ondigitalocean.com.evil.example"), listOf(listed), CloudHttp(), completing)
            fail("a token must not be sent to an address the provider does not know")
        } catch (refused: CloudException) {
            assertTrue(refused.message!!.contains("c1.k8s.ondigitalocean.com.evil.example"))
        }
    }

    @Test
    fun aCredentialNeverShowsInItsOwnDescription() {
        val auth = CloudAuth(CloudProvider.AWS, clusterName = "prod", region = "us-east-1", accessKeyId = "AKIAEXAMPLE", secretAccessKey = "wJalrXUtnFEMI")
        assertEquals(false, "$auth ${CloudToken("secret-token", 1)}".let { "wJalrXUtnFEMI" in it || "AKIAEXAMPLE" in it || "secret-token" in it })
    }

    @Test
    fun aProfileWithoutItsSecretSaysWhatToAddAndSendsNothing() {
        try {
            get(profile(CloudAuth(CloudProvider.AWS, clusterName = "prod", region = "us-east-1")))
            fail("there is nothing to sign with")
        } catch (missing: CloudException) {
            assertTrue(missing.message!!.contains("Access key ID"))
        }
        assertEquals(0, server.requestCount)
        assertEquals(0, minted)
    }
}
