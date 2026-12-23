package dev.rafa.kubemobile.k8s.cloud

import dev.rafa.kubemobile.config.CloudAuth
import dev.rafa.kubemobile.config.CloudProvider
import dev.rafa.kubemobile.k8s.KubeJson
import dev.rafa.kubemobile.k8s.long
import dev.rafa.kubemobile.k8s.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

/** Google's token endpoint and GKE API stand in as one local server; the key pair is made for the run. */
class GoogleGkeTest {

    private val server = MockWebServer()
    private lateinit var http: CloudHttp

    @Before
    fun setUp() {
        server.start()
        http = CloudHttp(
            endpoints = CloudEndpoints(
                googleToken = server.url("/token").toString(),
                googleContainer = server.url("/").toString().removeSuffix("/"),
            ),
            now = { CLOCK_MS },
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun keyFile(
        type: String? = "service_account",
        email: String? = EMAIL,
        privateKey: String? = PRIVATE_KEY_PEM,
        project: String? = "key-project",
    ): String = buildJsonObject {
        type?.let { put("type", it) }
        project?.let { put("project_id", it) }
        put("private_key_id", KEY_ID)
        privateKey?.let { put("private_key", it) }
        email?.let { put("client_email", it) }
        put("token_uri", "https://token.attacker.invalid/token")
    }.toString()

    private fun auth(json: String = keyFile(), projectId: String? = null) =
        CloudAuth(CloudProvider.GOOGLE, serviceAccountJson = json, projectId = projectId)

    private fun enqueueToken(value: String = "ya29.access", expiresIn: Long = 3_599) {
        server.enqueue(MockResponse().setBody("""{"access_token":"$value","expires_in":$expiresIn,"token_type":"Bearer"}"""))
    }

    /** A form body's fields, percent-decoded the way the server would. */
    private fun RecordedRequest.form() = "http://form.invalid/?${body.readUtf8()}".toHttpUrl()

    private fun decodeJwtPart(part: String): JsonObject =
        KubeJson.parseToJsonElement(String(Base64.getUrlDecoder().decode(part), Charsets.UTF_8)) as JsonObject

    private fun refusal(call: () -> Any): CloudException = try {
        call()
        throw AssertionError("the call must be refused")
    } catch (refused: CloudException) {
        refused
    }

    @Test
    fun theTokenEndpointReceivesAJwtBearerGrantSignedWithTheKey() {
        enqueueToken()

        GoogleGkeBackend.token(auth(), http)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/token", request.path)
        assertTrue(request.getHeader("Content-Type")!!.startsWith("application/x-www-form-urlencoded"))
        val form = request.form()
        assertEquals(setOf("grant_type", "assertion"), form.queryParameterNames)
        assertEquals("urn:ietf:params:oauth:grant-type:jwt-bearer", form.queryParameter("grant_type"))

        val assertion = form.queryParameter("assertion")!!
        assertFalse("a JWT is base64url without padding", assertion.contains('='))
        val parts = assertion.split('.')
        assertEquals(3, parts.size)

        val header = decodeJwtPart(parts[0])
        assertEquals("RS256", header.str("alg"))
        assertEquals("JWT", header.str("typ"))
        assertEquals(KEY_ID, header.str("kid"))

        val claims = decodeJwtPart(parts[1])
        assertEquals(EMAIL, claims.str("iss"))
        assertEquals(
            "https://www.googleapis.com/auth/cloud-platform https://www.googleapis.com/auth/userinfo.email",
            claims.str("scope"),
        )
        assertEquals("https://oauth2.googleapis.com/token", claims.str("aud"))
        assertEquals(CLOCK_MS / 1000, claims.long("iat"))
        assertEquals(CLOCK_MS / 1000 + 3600, claims.long("exp"))

        val verifier = Signature.getInstance("SHA256withRSA").apply {
            initVerify(KEYS.public)
            update("${parts[0]}.${parts[1]}".toByteArray(Charsets.UTF_8))
        }
        assertTrue(verifier.verify(Base64.getUrlDecoder().decode(parts[2])))
    }

    @Test
    fun theAccessTokenComesBackWithAnExpiryCountedFromTheClock() {
        enqueueToken(value = "ya29.one", expiresIn = 3_599)

        val token = GoogleGkeBackend.token(auth(), http)

        assertEquals(CloudToken("ya29.one", CLOCK_MS + 3_599_000), token)
    }

    @Test
    fun anAnswerWithoutAnAccessTokenIsRefusedInPlainWords() {
        server.enqueue(MockResponse().setBody("""{"id_token":"eyJ.not.this"}"""))

        val refused = refusal { GoogleGkeBackend.token(auth(), http) }

        assertEquals("Google answered without an access token", refused.message)
    }

    @Test
    fun clustersAreListedInEveryLocationOfTheKeysProjectWithTheAccessToken() {
        enqueueToken(value = "ya29.list")
        server.enqueue(
            MockResponse().setBody(
                """
                {"clusters":[
                  {"name":"prod","location":"europe-west1","currentMasterVersion":"1.33.5-gke.1080000",
                   "status":"RUNNING","endpoint":"34.140.1.2",
                   "masterAuth":{"clusterCaCertificate":"$CA_BASE64"}},
                  {"name":"scratch","location":"us-central1-a","status":"PROVISIONING","masterAuth":{}}
                ]}
                """.trimIndent(),
            ),
        )
        val auth = auth()

        val clusters = GoogleGkeBackend.clusters(auth, http)

        assertEquals("/token", server.takeRequest().path)
        val listing = server.takeRequest()
        assertEquals("GET", listing.method)
        assertEquals("/v1/projects/key-project/locations/-/clusters", listing.path)
        assertEquals("Bearer ya29.list", listing.getHeader("Authorization"))

        val prodId = "projects/key-project/locations/europe-west1/clusters/prod"
        val scratchId = "projects/key-project/locations/us-central1-a/clusters/scratch"
        assertEquals(
            listOf(
                ManagedCluster(
                    provider = CloudProvider.GOOGLE,
                    id = prodId,
                    name = "prod",
                    region = "europe-west1",
                    version = "1.33.5-gke.1080000",
                    status = "RUNNING",
                    server = "https://34.140.1.2",
                    caPem = CA_PEM,
                    auth = auth.copy(clusterId = prodId),
                ),
                // Still being created: Google has given it neither an endpoint nor a CA yet.
                ManagedCluster(
                    provider = CloudProvider.GOOGLE,
                    id = scratchId,
                    name = "scratch",
                    region = "us-central1-a",
                    version = "",
                    status = "PROVISIONING",
                    server = "",
                    caPem = null,
                    auth = auth.copy(clusterId = scratchId),
                ),
            ),
            clusters,
        )
    }

    @Test
    fun aProjectWithoutClustersListsNothing() {
        enqueueToken()
        server.enqueue(MockResponse().setBody("{}"))

        assertEquals(emptyList<ManagedCluster>(), GoogleGkeBackend.clusters(auth(), http))
    }

    @Test
    fun theProjectOnTheCredentialIsListedInsteadOfTheKeyFiles() {
        enqueueToken()
        server.enqueue(MockResponse().setBody("""{"clusters":[{"name":"shared","location":"asia-east1"}]}"""))

        val clusters = GoogleGkeBackend.clusters(auth(projectId = "other-project"), http)

        server.takeRequest()
        assertEquals("/v1/projects/other-project/locations/-/clusters", server.takeRequest().path)
        assertEquals("projects/other-project/locations/asia-east1/clusters/shared", clusters.single().id)
        assertEquals("other-project", clusters.single().auth.projectId)
    }

    @Test
    fun aCredentialFileOfAnotherKindIsRefusedBeforeAnythingIsSent() {
        val notKeys = listOf(
            keyFile(type = "authorized_user"),
            keyFile(type = null),
            "ya29.a-token-pasted-by-mistake",
            """["service_account"]""",
        )
        for (notAKey in notKeys) {
            val refused = refusal { GoogleGkeBackend.token(auth(notAKey), http) }
            assertTrue(refused.message!!.startsWith("This is not a service account key file"))
            assertNull("the pasted text must not travel with the error", refused.cause)
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aKeyFileWithFieldsMissingNamesThem() {
        val refused = refusal { GoogleGkeBackend.clusters(auth(keyFile(email = null, project = "")), http) }

        assertEquals("The service account key file is incomplete: it has no client_email or project_id", refused.message)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aPrivateKeyThatCannotBeReadSaysSoWithoutQuotingIt() {
        val unreadable = listOf(
            "-----BEGIN PRIVATE KEY-----\n$NOT_A_KEY_BODY\n-----END PRIVATE KEY-----\n",
            NOT_A_KEY_BODY,
            PRIVATE_KEY_PEM.replace("PRIVATE KEY", "ENCRYPTED PRIVATE KEY"),
        )
        for (pem in unreadable) {
            val refused = refusal { GoogleGkeBackend.token(auth(keyFile(privateKey = pem)), http) }
            assertEquals("The private key in the service account key file could not be read", refused.message)
            assertNull("a parser's message could quote the key", refused.cause)
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aCredentialWithoutItsKeyFileAsksForIt() {
        val refused = refusal { GoogleGkeBackend.token(CloudAuth(CloudProvider.GOOGLE), http) }

        assertEquals("Add the service account key file to sign in to Google", refused.message)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aRefusalFromTheContainerApiSurfacesWithItsStatusAndGooglesWords() {
        enqueueToken()
        server.enqueue(
            MockResponse().setResponseCode(403).setBody(
                """{"error":{"code":403,"message":"Required \"container.clusters.list\" permission(s) for \"projects/key-project\".","status":"PERMISSION_DENIED"}}""",
            ),
        )

        val refused = refusal { GoogleGkeBackend.clusters(auth(), http) }

        assertEquals(403, refused.code)
        assertTrue(refused.message!!.contains("container.clusters.list"))
    }

    @Test
    fun aRefusedAssertionSurfacesWithItsStatusAndNeverCarriesTheAssertion() {
        server.enqueue(
            MockResponse().setResponseCode(400)
                .setBody("""{"error":"invalid_grant","error_description":"Invalid JWT Signature."}"""),
        )

        val refused = refusal { GoogleGkeBackend.token(auth(), http) }

        assertEquals(400, refused.code)
        assertTrue(refused.message!!.contains("Invalid JWT Signature."))
        val assertion = server.takeRequest().form().queryParameter("assertion")!!
        assertFalse(refused.message!!.contains(assertion.substringBefore('.')))
    }

    private companion object {
        /** 2025-12-23T00:00:00.789Z: the odd milliseconds show that `iat` is whole seconds. */
        const val CLOCK_MS = 1_766_448_000_789L
        const val EMAIL = "kubedeck@key-project.iam.gserviceaccount.com"
        const val KEY_ID = "370ab79b4513eb9bad7c9bd16a95cb76b5b2a56a"

        /** Valid base64, but of text that is no key. */
        const val NOT_A_KEY_BODY = "dGhpcyBpcyBub3QgYSBwcml2YXRlIGtleQ=="

        const val CA_PEM = "-----BEGIN CERTIFICATE-----\nMIIELDCCApSgAwIBAgIQ\n-----END CERTIFICATE-----\n"
        val CA_BASE64: String = Base64.getEncoder().encodeToString(CA_PEM.toByteArray(Charsets.UTF_8))

        /** Made once for the class: generating an RSA key is the slow part of these tests. */
        val KEYS: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

        /** PKCS#8 in PEM with 64-character lines, as Google writes `private_key`. */
        val PRIVATE_KEY_PEM: String = "-----BEGIN PRIVATE KEY-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(KEYS.private.encoded) +
            "\n-----END PRIVATE KEY-----\n"
    }
}
