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
