package dev.rafa.kubemobile.k8s.cloud

import dev.rafa.kubemobile.config.CloudAuth
import dev.rafa.kubemobile.config.CloudProvider
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Amazon stands in as a local server for the EKS API. The token needs no server at all, and the
 * test says so by counting the requests.
 *
 * The signatures are checked against two outside references:
 * - AWS's published Signature Version 4 test suite, as kept in
 *   https://github.com/awslabs/aws-c-auth/tree/main/tests/aws-signing-test-suite/v4
 *   (`get-vanilla`, `get-vanilla-with-session-token`, `get-vanilla-query-order-key-case`);
 * - the URL botocore 1.45.5 presigns when wired as `aws eks get-token` wires it
 *   (awscli/customizations/eks/get_token.py), run offline with the clock held at [CLOCK].
 */
class AwsEksTest {

    private val server = MockWebServer()
    private lateinit var http: CloudHttp

    private val auth = CloudAuth(
        CloudProvider.AWS,
        clusterName = "prod",
        region = REGION,
        accessKeyId = EXAMPLE_KEY_ID,
        secretAccessKey = EXAMPLE_SECRET,
    )

    @Before
    fun setUp() {
        server.start()
        http = CloudHttp(endpoints = CloudEndpoints(awsEks = { server.url("/").toString().trimEnd('/') }), now = { CLOCK })
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    /* ------------------------------ Signature Version 4 itself ------------------------------ */

    private fun suiteSigner(sessionToken: String? = null) =
        SigV4(EXAMPLE_KEY_ID, EXAMPLE_SECRET, sessionToken, "us-east-1", "service")

    @Test
    fun aSignedHeaderMatchesAwsTestSuiteVectorGetVanilla() {
        val headers = suiteSigner().authorization(AwsRequest("GET", SUITE_HOST, "/"), SUITE_TIME)
        assertEquals("20150830T123600Z", headers["X-Amz-Date"])
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, " +
                "SignedHeaders=host;x-amz-date, " +
                "Signature=5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31",
            headers["Authorization"],
        )
        assertEquals(setOf("X-Amz-Date", "Authorization"), headers.keys)
    }

    @Test
    fun aSessionTokenIsSentAndSignedAsInAwsTestSuiteVectorGetVanillaWithSessionToken() {
        val headers = suiteSigner(SUITE_SESSION_TOKEN).authorization(AwsRequest("GET", SUITE_HOST, "/"), SUITE_TIME)
        assertEquals(SUITE_SESSION_TOKEN, headers["X-Amz-Security-Token"])
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, " +
                "SignedHeaders=host;x-amz-date;x-amz-security-token, " +
                "Signature=07ec1639c89043aa0e3e2de82b96708f198cceab042d4a97044c66dd9f74e7f8",
            headers["Authorization"],
        )
    }

    @Test
    fun queryParametersAreSignedSortedAsInAwsTestSuiteVectorGetVanillaQueryOrderKeyCase() {
        val request = AwsRequest("GET", SUITE_HOST, "/", query = listOf("Param2" to "value2", "Param1" to "value1"))
        val authorization = suiteSigner().authorization(request, SUITE_TIME).getValue("Authorization")
        assertTrue(authorization.endsWith("Signature=b97d918cfa904a5beff61c982a1b6f458b799221646efd99d3219ec94cdf2500"))
    }

    @Test
    fun aPresignedQueryMatchesAwsTestSuiteVectorGetVanilla() {
        val query = suiteSigner().presignedQuery(AwsRequest("GET", SUITE_HOST, "/"), SUITE_TIME, expiresSeconds = 3600)
        assertEquals(
            "X-Amz-Algorithm=AWS4-HMAC-SHA256" +
                "&X-Amz-Credential=AKIDEXAMPLE%2F20150830%2Fus-east-1%2Fservice%2Faws4_request" +
                "&X-Amz-Date=20150830T123600Z&X-Amz-Expires=3600&X-Amz-SignedHeaders=host" +
                "&X-Amz-Signature=e93c787ed7f371d5c6b165c1b38ede9550f4dce4144713e844b25b7192d3865d",
            query,
        )
    }

    @Test
    fun aPresignedQueryCarriesTheSessionTokenAsInAwsTestSuiteVectorGetVanillaWithSessionToken() {
        val query = suiteSigner(SUITE_SESSION_TOKEN)
            .presignedQuery(AwsRequest("GET", SUITE_HOST, "/"), SUITE_TIME, expiresSeconds = 3600)
        assertTrue(query.contains("&X-Amz-Security-Token=$SUITE_SESSION_TOKEN&"))
        assertTrue(query.endsWith("&X-Amz-Signature=7ff2b50b376cb4d151970630573d6291dc128cc5c2a12ffb237f73cc53f67b6c"))
    }

    @Test
    fun onlyUnreservedCharactersAreLeftUnencoded() {
        assertEquals("AZaz09-._~", uriEncode("AZaz09-._~"))
        assertEquals("a%20b%2Bc%2Fd%3De%2Af%E1%88%B4", uriEncode("a b+c/d=e*fሴ"))
    }

    /* -------------------------------------- the token --------------------------------------- */

    private fun urlIn(token: CloudToken): HttpUrl {
        val encoded = token.value.removePrefix("k8s-aws-v1.")
        return String(Base64.getUrlDecoder().decode(encoded)).toHttpUrl()
    }

    @Test
    fun theTokenIsAPresignedGetCallerIdentityUrlInUnpaddedBase64Url() {
        val token = AwsEksBackend.token(auth, http)

        assertTrue(token.value.startsWith("k8s-aws-v1."))
        assertTrue(token.value.removePrefix("k8s-aws-v1.").matches(Regex("[A-Za-z0-9_-]+")))
        val url = urlIn(token)
        assertEquals("https", url.scheme)
        assertEquals("sts.eu-west-1.amazonaws.com", url.host)
        assertEquals("/", url.encodedPath)
        assertEquals("GetCallerIdentity", url.queryParameter("Action"))
        assertEquals("2011-06-15", url.queryParameter("Version"))
        assertEquals("AWS4-HMAC-SHA256", url.queryParameter("X-Amz-Algorithm"))
        assertEquals("AKIDEXAMPLE/20261223/eu-west-1/sts/aws4_request", url.queryParameter("X-Amz-Credential"))
        assertEquals("20261223T100000Z", url.queryParameter("X-Amz-Date"))
        assertEquals("60", url.queryParameter("X-Amz-Expires"))
        assertEquals("host;x-k8s-aws-id", url.queryParameter("X-Amz-SignedHeaders"))
        assertTrue(url.queryParameter("X-Amz-Signature")!!.matches(Regex("[0-9a-f]{64}")))
        assertNull(url.queryParameter("X-Amz-Security-Token"))
        // aws-iam-authenticator refuses a URL with any parameter beyond these.
        assertEquals(
            setOf(
                "Action", "Version", "X-Amz-Algorithm", "X-Amz-Credential", "X-Amz-Date",
                "X-Amz-Expires", "X-Amz-SignedHeaders", "X-Amz-Signature",
            ),
            url.queryParameterNames,
        )
    }

    @Test
    fun theTokenIsTheOneTheAwsCliMakesFromTheSameKeyAtTheSameInstant() {
        val url = String(Base64.getUrlDecoder().decode(AwsEksBackend.token(auth, http).value.removePrefix("k8s-aws-v1.")))
        assertEquals(
            "https://sts.eu-west-1.amazonaws.com/?Action=GetCallerIdentity&Version=2011-06-15" +
                "&X-Amz-Algorithm=AWS4-HMAC-SHA256" +
                "&X-Amz-Credential=AKIDEXAMPLE%2F20261223%2Feu-west-1%2Fsts%2Faws4_request" +
                "&X-Amz-Date=20261223T100000Z&X-Amz-Expires=60&X-Amz-SignedHeaders=host%3Bx-k8s-aws-id" +
                "&X-Amz-Signature=f387e4cabce54f3294cca742cd65ede5e728fd8b5b045f9becc46233c0c78f0a",
            url,
        )
    }

    @Test
    fun temporaryCredentialsPutTheirSessionTokenInTheUrlAsTheAwsCliDoes() {
        val token = AwsEksBackend.token(auth.copy(sessionToken = SESSION_TOKEN), http)
        val url = String(Base64.getUrlDecoder().decode(token.value.removePrefix("k8s-aws-v1.")))
        assertEquals(SESSION_TOKEN, urlIn(token).queryParameter("X-Amz-Security-Token"))
        assertEquals(
            "https://sts.eu-west-1.amazonaws.com/?Action=GetCallerIdentity&Version=2011-06-15" +
                "&X-Amz-Algorithm=AWS4-HMAC-SHA256" +
                "&X-Amz-Credential=AKIDEXAMPLE%2F20261223%2Feu-west-1%2Fsts%2Faws4_request" +
                "&X-Amz-Date=20261223T100000Z&X-Amz-Expires=60&X-Amz-SignedHeaders=host%3Bx-k8s-aws-id" +
                "&X-Amz-Security-Token=IQoJb3JpZ2luX2Vj%2F%2FEXAMPLE%2Bsession%2Ftoken%3D%3D" +
                "&X-Amz-Signature=5016982ab382de9eb3c65556cf1577ec03f43748e76318715aec79a76422f4c9",
            url,
        )
    }

    @Test
    fun theSameInputsAtTheSameInstantGiveTheSameTokenAndNothingIsSent() {
        assertEquals(AwsEksBackend.token(auth, http), AwsEksBackend.token(auth, http))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aTokenForOneClusterIsNotTheTokenForAnother() {
        val prod = urlIn(AwsEksBackend.token(auth, http))
        val staging = urlIn(AwsEksBackend.token(auth.copy(clusterName = "staging"), http))
        assertNotEquals(prod.queryParameter("X-Amz-Signature"), staging.queryParameter("X-Amz-Signature"))
    }

    @Test
    fun theTokenLapsesAMinuteBeforeTheFifteenTheApiServerHonours() {
        assertEquals(CLOCK + 14 * 60_000L, AwsEksBackend.token(auth, http).expiresAtMs)
    }

    @Test
    fun theStsHostIsTheOneTheEndpointsNameForTheRegion() {
        val china = CloudHttp(endpoints = CloudEndpoints(awsStsHost = { "sts.$it.amazonaws.com.cn" }), now = { CLOCK })
        val url = urlIn(AwsEksBackend.token(auth.copy(region = "cn-north-1"), china))
        assertEquals("sts.cn-north-1.amazonaws.com.cn", url.host)
        assertEquals("AKIDEXAMPLE/20261223/cn-north-1/sts/aws4_request", url.queryParameter("X-Amz-Credential"))
    }

    /* ------------------------------------- the clusters ------------------------------------- */

    private fun listed(vararg names: String, nextToken: String? = null) = MockResponse().setBody(
        """{"clusters":[${names.joinToString(",") { "\"$it\"" }}],"nextToken":${nextToken?.let { "\"$it\"" }}}""",
    )

    private fun described(name: String) = MockResponse().setBody(
        """
        {"cluster":{"name":"$name","arn":"arn:aws:eks:eu-west-1:012345678910:cluster/$name","version":"1.33",
        "status":"ACTIVE","endpoint":"https://$name.gr7.eu-west-1.eks.amazonaws.com",
        "certificateAuthority":{"data":"$CA_BASE64"},"platformVersion":"eks.9"}}
        """.trimIndent(),
    )

    private fun refused(code: Int, message: String) =
        MockResponse().setResponseCode(code).setBody("""{"message":"$message"}""")

    @Test
    fun clustersAreListedPageByPageAndEachIsDescribed() {
        server.enqueue(listed("prod", "staging", nextToken = NEXT_PAGE))
        server.enqueue(listed("dev"))
        listOf("prod", "staging", "dev").forEach { server.enqueue(described(it)) }

        val clusters = AwsEksBackend.clusters(auth.copy(clusterName = ""), http)

        assertEquals(listOf("prod", "staging", "dev"), clusters.map { it.name })
        val prod = clusters.first()
        assertEquals(CloudProvider.AWS, prod.provider)
        assertEquals("arn:aws:eks:eu-west-1:012345678910:cluster/prod", prod.id)
        assertEquals(REGION, prod.region)
        assertEquals("1.33", prod.version)
        assertEquals("ACTIVE", prod.status)
        assertEquals("https://prod.gr7.eu-west-1.eks.amazonaws.com", prod.server)
        assertEquals(CA_PEM, prod.caPem)
        assertEquals(auth.copy(clusterName = "prod", region = REGION), prod.auth)
        assertEquals("staging", clusters[1].auth.clusterName)

        val requests = List(5) { server.takeRequest() }
        assertEquals(List(5) { "GET" }, requests.map { it.method })
        assertEquals(
            listOf(
                "/clusters",
                "/clusters?nextToken=page%2B2%2Fof%3D%3D",
                "/clusters/prod",
                "/clusters/staging",
                "/clusters/dev",
            ),
            requests.map { it.path },
        )
        assertEquals(NEXT_PAGE, requests[1].requestUrl!!.queryParameter("nextToken"))
    }

    @Test
    fun everyRequestIsSignedForEksInTheRegionAtTheClocksTime() {
        server.enqueue(listed("prod"))
        server.enqueue(described("prod"))

        AwsEksBackend.clusters(auth, http)

        repeat(2) {
            val request = server.takeRequest()
            assertEquals("20261223T100000Z", request.getHeader("X-Amz-Date"))
            val authorization = request.getHeader("Authorization")!!
            assertTrue(authorization.startsWith("AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20261223/eu-west-1/eks/aws4_request, "))
            assertTrue(authorization.contains("SignedHeaders=host;x-amz-date, "))
            assertTrue(authorization.substringAfter("Signature=").matches(Regex("[0-9a-f]{64}")))
            assertNull(request.getHeader("X-Amz-Security-Token"))
        }
    }

    /** What the receiving end would compute from the request it got, with the vector-checked signer. */
    private fun signatureOver(received: RecordedRequest, sessionToken: String? = null): String {
        val url = received.requestUrl!!
        val query = List(url.querySize) { url.queryParameterName(it) to url.queryParameterValue(it).orEmpty() }
        val request = AwsRequest(received.method!!, received.getHeader("Host")!!, url.encodedPath, query)
        return SigV4(EXAMPLE_KEY_ID, EXAMPLE_SECRET, sessionToken, REGION, "eks")
            .authorization(request, CLOCK).getValue("Authorization")
    }

    @Test
    fun theSignatureIsOverTheHostPathAndQueryTheServerReceives() {
        server.enqueue(listed("prod", nextToken = NEXT_PAGE))
        server.enqueue(listed())
        server.enqueue(described("prod"))

        AwsEksBackend.clusters(auth, http)

        repeat(3) {
            val received = server.takeRequest()
            assertEquals(signatureOver(received), received.getHeader("Authorization"))
        }
    }

    @Test
    fun temporaryCredentialsSendTheirSessionTokenAndSignIt() {
        server.enqueue(listed("prod"))
        server.enqueue(described("prod"))

        val clusters = AwsEksBackend.clusters(auth.copy(sessionToken = SESSION_TOKEN), http)

        assertEquals(SESSION_TOKEN, clusters.single().auth.sessionToken)
        repeat(2) {
            val received = server.takeRequest()
            assertEquals(SESSION_TOKEN, received.getHeader("X-Amz-Security-Token"))
            assertTrue(received.getHeader("Authorization")!!.contains("SignedHeaders=host;x-amz-date;x-amz-security-token, "))
            assertEquals(signatureOver(received, SESSION_TOKEN), received.getHeader("Authorization"))
        }
    }

    @Test
    fun aClusterStillBeingCreatedIsListedWithoutEndpointOrCa() {
        server.enqueue(listed("new"))
        server.enqueue(
            MockResponse().setBody(
                """{"cluster":{"name":"new","arn":"arn:aws:eks:eu-west-1:012345678910:cluster/new","version":"1.33",
                "status":"CREATING","endpoint":null,"certificateAuthority":{"data":null}}}""",
            ),
        )

        val cluster = AwsEksBackend.clusters(auth, http).single()

        assertEquals("CREATING", cluster.status)
        assertEquals("", cluster.server)
        assertNull(cluster.caPem)
    }

    @Test
    fun aClusterThatMayNotBeDescribedIsLeftOutOfTheList() {
        server.enqueue(listed("prod", "secret", "dev"))
        server.enqueue(described("prod"))
        server.enqueue(refused(403, "User is not authorized to perform: eks:DescribeCluster"))
        server.enqueue(described("dev"))

        assertEquals(listOf("prod", "dev"), AwsEksBackend.clusters(auth, http).map { it.name })
        assertEquals(4, server.requestCount)
    }

    @Test
    fun whenNoClusterMayBeDescribedTheFirstRefusalIsReported() {
        server.enqueue(listed("one", "two"))
        server.enqueue(refused(403, "User is not authorized to perform: eks:DescribeCluster on one"))
        server.enqueue(refused(404, "No cluster found for name: two."))

        val refusal = assertThrows(CloudException::class.java) { AwsEksBackend.clusters(auth, http) }

        assertEquals(403, refusal.code)
        assertTrue(refusal.message!!.contains("eks:DescribeCluster on one"))
    }

    @Test
    fun aRefusedListingIsReportedInAmazonsWords() {
        server.enqueue(refused(403, "The security token included in the request is invalid."))

        val refusal = assertThrows(CloudException::class.java) { AwsEksBackend.clusters(auth, http) }

        assertEquals(403, refusal.code)
        assertTrue(refusal.message!!.contains("The security token included in the request is invalid."))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aRegionWithoutClustersIsAnEmptyList() {
        server.enqueue(listed())
        assertEquals(emptyList<ManagedCluster>(), AwsEksBackend.clusters(auth, http))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun anAnswerThatNeverComesEndsTheListingInsteadOfShorteningIt() {
        val impatient = CloudHttp(
            client = OkHttpClient.Builder().readTimeout(300, TimeUnit.MILLISECONDS).build(),
            endpoints = http.endpoints,
            now = { CLOCK },
        )
        server.enqueue(listed("prod", "dev"))
        server.enqueue(described("prod"))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))

        val failure = assertThrows(CloudException::class.java) { AwsEksBackend.clusters(auth, impatient) }

        assertEquals(0, failure.code)
    }

    /* ---------------------------------- what is missing ------------------------------------- */

    private fun refusalOf(incomplete: CloudAuth): List<String?> = listOf(
        assertThrows(CloudException::class.java) { AwsEksBackend.token(incomplete, http) }.message,
        assertThrows(CloudException::class.java) { AwsEksBackend.clusters(incomplete, http) }.message,
    )

    @Test
    fun aMissingKeySecretOrRegionIsNamedAndNothingIsSent() {
        refusalOf(auth.copy(accessKeyId = null)).forEach { assertEquals("Access key ID is missing", it) }
        refusalOf(auth.copy(secretAccessKey = " ")).forEach { assertEquals("Secret access key is missing", it) }
        refusalOf(auth.copy(region = "")).forEach { assertEquals("Region is missing", it) }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun aTokenWithoutAClusterNameIsRefusedByName() {
        val refusal = assertThrows(CloudException::class.java) { AwsEksBackend.token(auth.copy(clusterName = ""), http) }
        assertEquals("Cluster name is missing", refusal.message)
    }

    @Test
    fun aRegionThatCouldNotBeAHostLabelIsRefusedBeforeAnythingIsSignedOrSent() {
        for (region in listOf("eu west 1", "evil.example/", "eu-west-1-")) {
            refusalOf(auth.copy(region = region)).forEach { assertTrue(it!!.startsWith("Region is not valid")) }
        }
        assertEquals(0, server.requestCount)
    }

    private companion object {
        /** The credentials AWS's documentation and test suite use; they open nothing. */
        const val EXAMPLE_KEY_ID = "AKIDEXAMPLE"
        const val EXAMPLE_SECRET = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY"

        const val SUITE_HOST = "example.amazonaws.com"
        const val SUITE_SESSION_TOKEN = "6e86291e8372ff2a2260956d9b8aae1d763fbf315fa00fa31553b73ebf194267"
        val SUITE_TIME: Long = Instant.parse("2015-08-30T12:36:00Z").toEpochMilli()

        const val REGION = "eu-west-1"
        val CLOCK: Long = Instant.parse("2026-12-23T10:00:00Z").toEpochMilli()

        /** Made up, with every character a real one has that a URL must escape. */
        const val SESSION_TOKEN = "IQoJb3JpZ2luX2Vj//EXAMPLE+session/token=="
        const val NEXT_PAGE = "page+2/of=="

        const val CA_PEM = "-----BEGIN CERTIFICATE-----\nMIIDBTCCAe2gAwIBAgIIEXAMPLE\n-----END CERTIFICATE-----\n"
        val CA_BASE64: String = Base64.getEncoder().encodeToString(CA_PEM.toByteArray())
    }
}
