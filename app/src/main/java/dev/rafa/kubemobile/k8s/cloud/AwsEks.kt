package dev.rafa.kubemobile.k8s.cloud

import dev.rafa.kubemobile.config.CloudAuth
import dev.rafa.kubemobile.config.CloudProvider
import dev.rafa.kubemobile.k8s.arrayAt
import dev.rafa.kubemobile.k8s.objAt
import dev.rafa.kubemobile.k8s.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.SortedMap
import java.util.TreeMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Amazon EKS, signed in to with an IAM access key, or with temporary credentials and their
 * session token.
 *
 * Clusters come from the EKS API of one region, `https://eks.<region>.amazonaws.com`:
 * `GET /clusters` (ListClusters) gives names only, so each name is followed by
 * `GET /clusters/{name}` (DescribeCluster) for its endpoint and CA.
 * - https://docs.aws.amazon.com/eks/latest/APIReference/API_ListClusters.html
 * - https://docs.aws.amazon.com/eks/latest/APIReference/API_DescribeCluster.html
 *
 * The token is not handed out by anyone: it is made here, as `aws eks get-token` and
 * `aws-iam-authenticator token` make it. It is a presigned URL for STS `GetCallerIdentity` that
 * the API server calls itself; whoever STS answers signed it is who is signing in.
 * - https://github.com/kubernetes-sigs/aws-iam-authenticator#api-authorization-from-outside-a-cluster
 * - https://docs.aws.amazon.com/STS/latest/APIReference/API_GetCallerIdentity.html
 */
object AwsEksBackend : CloudBackend {
    override val provider = CloudProvider.AWS

    /**
     * The clusters of `auth.region`. One that may be listed but not described is left out, since a
     * key is often allowed on some clusters only; when none may be described the first refusal is
     * the answer. A request AWS never answered is not a refusal and ends the listing, because a
     * shorter list would read as "these are all your clusters".
     */
    override fun clusters(auth: CloudAuth, http: CloudHttp): List<ManagedCluster> {
        val api = EksApi(http, signer(auth, EKS_SERVICE), http.endpoints.awsEks(auth.region))
        var firstRefusal: CloudException? = null
        val clusters = clusterNames(api).mapNotNull { name ->
            try {
                describe(api, name, auth)
            } catch (failure: CloudException) {
                if (failure.code == NO_ANSWER) throw failure
                if (firstRefusal == null) firstRefusal = failure
                null
            }
        }
        firstRefusal?.takeIf { clusters.isEmpty() }?.let { throw it }
        return clusters
    }

    /**
     * `k8s-aws-v1.` and the unpadded base64url of
     * `https://sts.<region>.amazonaws.com/?Action=GetCallerIdentity&Version=2011-06-15&X-Amz-…`,
     * signed together with an `x-k8s-aws-id: <cluster name>` header so that a token made for one
     * cluster is refused by every other. Nothing is sent: the API server is who calls the URL.
     */
    override fun token(auth: CloudAuth, http: CloudHttp): CloudToken {
        val signer = signer(auth, STS_SERVICE)
        val clusterName = auth.clusterName.required("Cluster name")
        val now = http.now()
        val request = AwsRequest(
            method = "GET",
            host = http.endpoints.awsStsHost(auth.region),
            path = "/",
            query = listOf("Action" to STS_ACTION, "Version" to STS_API_VERSION),
            headers = mapOf(CLUSTER_ID_HEADER to clusterName),
        )
        val url = "https://${request.host}/?${signer.presignedQuery(request, now, PRESIGN_EXPIRES_SECONDS)}"
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(url.toByteArray())
        return CloudToken(TOKEN_PREFIX + encoded, now + TOKEN_LIFETIME_MS - TOKEN_SAFETY_MS)
    }

    private fun signer(auth: CloudAuth, service: String): SigV4 {
        val accessKeyId = auth.accessKeyId.required("Access key ID")
        val secretAccessKey = auth.secretAccessKey.required("Secret access key")
        val region = auth.region.required("Region")
        // The region becomes part of a host name, and a kubeconfig's `--region` is not ours to trust.
        if (!REGION.matches(region)) throw CloudException("Region is not valid; it looks like us-east-1")
        return SigV4(accessKeyId, secretAccessKey, auth.sessionToken?.takeIf { it.isNotBlank() }, region, service)
    }

    private fun String?.required(what: String): String =
        this?.takeIf { it.isNotBlank() } ?: throw CloudException("$what is missing")

    /**
     * Every name in the region. A page holds 100 unless asked otherwise, and names the next one;
     * [MAX_PAGES] ends an answer that would keep naming one forever.
     */
    private fun clusterNames(api: EksApi): List<String> {
        val names = ArrayList<String>()
        var nextToken: String? = null
        var pages = 0
        do {
            val page = api.get(CLUSTERS_PATH, listOfNotNull(nextToken?.let { "nextToken" to it }))
            page?.arrayAt("clusters")?.mapNotNullTo(names) { (it as? JsonPrimitive)?.contentOrNull }
            nextToken = page?.str("nextToken")?.takeIf { it.isNotEmpty() }
            pages++
        } while (nextToken != null && pages < MAX_PAGES)
        return names
    }

    /** A cluster still being created has neither endpoint nor CA yet; it is listed all the same. */
    private fun describe(api: EksApi, name: String, auth: CloudAuth): ManagedCluster {
        val cluster = api.get("$CLUSTERS_PATH/${uriEncode(name)}")?.objAt("cluster")
        return ManagedCluster(
            provider = CloudProvider.AWS,
            id = cluster?.str("arn") ?: name,
            name = name,
            region = auth.region,
            version = cluster?.str("version").orEmpty(),
            status = cluster?.str("status").orEmpty(),
            server = cluster?.str("endpoint").orEmpty(),
            // `certificateAuthority.data` is the PEM file in base64, as a kubeconfig carries it.
            caPem = cluster?.str("certificateAuthority/data")?.let { String(Base64.getMimeDecoder().decode(it)) },
            auth = auth.copy(clusterName = name),
        )
    }

    /** The EKS API of one region, asked with one credential. */
    private class EksApi(private val http: CloudHttp, private val signer: SigV4, base: String) {
        private val base = base.trimEnd('/')

        /** What the `Host` header will say: the port too, when the URL names one. */
        private val host = this.base.substringAfter("://")

        fun get(path: String, query: List<Pair<String, String>> = emptyList()): JsonObject? {
            val request = AwsRequest("GET", host, path, query)
            // Sent in the canonical form it is signed in, so no re-encoding can come between the two.
            val url = if (query.isEmpty()) base + path else "$base$path?${canonicalQuery(query)}"
            return http.get(url, signer.authorization(request, http.now())) as? JsonObject
        }
    }

    private const val EKS_SERVICE = "eks"
    private const val STS_SERVICE = "sts"
    private const val CLUSTERS_PATH = "/clusters"

    /** 10,000 names at the default page size, far more than a region holds. */
    private const val MAX_PAGES = 100

    private const val STS_ACTION = "GetCallerIdentity"
    private const val STS_API_VERSION = "2011-06-15"
    private const val TOKEN_PREFIX = "k8s-aws-v1."
    private const val CLUSTER_ID_HEADER = "x-k8s-aws-id"

    /**
     * `X-Amz-Expires`. STS ignores it for this call, but aws-iam-authenticator on the API server
     * wants it present and at most 900 (at most 60 up to its 0.3.0), and both official tools send 60.
     */
    private const val PRESIGN_EXPIRES_SECONDS = 60

    /**
     * How long the API server accepts the token: aws-iam-authenticator refuses it 15 minutes after
     * its `X-Amz-Date` (`presignedURLExpiration`), which is also how long STS honours the URL.
     */
    private const val TOKEN_LIFETIME_MS = 15 * 60_000L

    /** Both official tools report the token as lapsing a minute early, for clocks that disagree. */
    private const val TOKEN_SAFETY_MS = 60_000L

    /** [CloudException.code] when no HTTP answer came back at all. */
    private const val NO_ANSWER = 0

    /** What the AWS SDKs accept as a region name before building an endpoint from it. */
    private val REGION = Regex("[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?")
}

/**
 * A request as Signature Version 4 reads it. Only bodiless requests are described: that is all
 * listing clusters and presigning `GetCallerIdentity` need.
 */
internal class AwsRequest(
    val method: String,
    /** The `Host` header exactly as sent, with the port when it is not the scheme's own. */
    val host: String,
    /** The absolute path as it goes on the wire, already percent-encoded. */
    val path: String,
    /** Names and values before encoding, in any order. */
    val query: List<Pair<String, String>> = emptyList(),
    /** Headers to sign besides `Host` and the ones signing adds. */
    val headers: Map<String, String> = emptyMap(),
)

/**
 * AWS Signature Version 4 for one credential, region and service.
 * https://docs.aws.amazon.com/IAM/latest/UserGuide/reference_sigv-create-signed-request.html
 *
 * Deliberately not a data class: its `toString` must never spell out the secret.
 */
internal class SigV4(
    private val accessKeyId: String,
    private val secretAccessKey: String,
    private val sessionToken: String?,
    private val region: String,
    private val service: String,
) {

    /**
     * The headers that authenticate [request] when sent at [atMs]: `X-Amz-Date`, the session token
     * of temporary credentials, and `Authorization` signing those, `Host` and the request's own.
     */
    fun authorization(request: AwsRequest, atMs: Long): Map<String, String> {
        val time = TIMESTAMP.format(Instant.ofEpochMilli(atMs))
        val added = buildMap {
            put(DATE_NAME, time)
            if (sessionToken != null) put(SECURITY_TOKEN_NAME, sessionToken)
        }
        val signed = signedHeaders(request, added)
        val signature = signature(request, canonicalQuery(request.query), signed, time)
        val authorization = "$ALGORITHM Credential=$accessKeyId/${scope(time)}, " +
            "SignedHeaders=${signed.keys.joinToString(";")}, Signature=$signature"
        return added + ("Authorization" to authorization)
    }

    /**
     * The query string that makes [request] a presigned URL: its own parameters, then the
     * authentication ones in the order the AWS CLI writes them, the signature last. The session
     * token of temporary credentials is a signed parameter, as STS requires.
     * https://docs.aws.amazon.com/IAM/latest/UserGuide/reference_sigv-authentication-methods.html
     */
    fun presignedQuery(request: AwsRequest, atMs: Long, expiresSeconds: Int): String {
        val time = TIMESTAMP.format(Instant.ofEpochMilli(atMs))
        val signed = signedHeaders(request, emptyMap())
        val query = request.query + listOfNotNull(
            "X-Amz-Algorithm" to ALGORITHM,
            "X-Amz-Credential" to "$accessKeyId/${scope(time)}",
            DATE_NAME to time,
            "X-Amz-Expires" to expiresSeconds.toString(),
            "X-Amz-SignedHeaders" to signed.keys.joinToString(";"),
            sessionToken?.let { SECURITY_TOKEN_NAME to it },
        )
        val signature = signature(request, canonicalQuery(query), signed, time)
        return query.joinToString("&") { (name, value) -> "${uriEncode(name)}=${uriEncode(value)}" } +
            "&X-Amz-Signature=$signature"
    }

    /** Lowercase names in order, values trimmed and with runs of spaces made one. */
    private fun signedHeaders(request: AwsRequest, added: Map<String, String>): SortedMap<String, String> =
        (request.headers + added + ("host" to request.host)).entries
            .associateTo(TreeMap<String, String>()) { (name, value) -> name.lowercase() to value.trim().replace(SPACES, " ") }

    private fun scope(time: String): String = "${time.take(DATE_LENGTH)}/$region/$service/$TERMINATOR"

    private fun signature(request: AwsRequest, canonicalQuery: String, signed: Map<String, String>, time: String): String {
        val canonicalRequest = buildString {
            append(request.method).append('\n')
            // Every service but S3 encodes the path once more than the wire does.
            append(request.path.split('/').joinToString("/", transform = ::uriEncode)).append('\n')
            append(canonicalQuery).append('\n')
            signed.forEach { (name, value) -> append(name).append(':').append(value).append('\n') }
            append('\n')
            append(signed.keys.joinToString(";")).append('\n')
            append(EMPTY_PAYLOAD_SHA256)
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(canonicalRequest.toByteArray())
        val stringToSign = "$ALGORITHM\n$time\n${scope(time)}\n${hex(digest)}"
        val signingKey = listOf(time.take(DATE_LENGTH), region, service, TERMINATOR)
            .fold("AWS4$secretAccessKey".toByteArray(), ::hmac)
        return hex(hmac(signingKey, stringToSign))
    }

    private fun hmac(key: ByteArray, data: String): ByteArray =
        Mac.getInstance(HMAC).apply { init(SecretKeySpec(key, HMAC)) }.doFinal(data.toByteArray())

    private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (byte in bytes) append(HEX_LOWER[(byte.toInt() shr 4) and 0xF]).append(HEX_LOWER[byte.toInt() and 0xF])
    }

    private companion object {
        const val ALGORITHM = "AWS4-HMAC-SHA256"
        const val TERMINATOR = "aws4_request"
        const val HMAC = "HmacSHA256"
        const val HEX_LOWER = "0123456789abcdef"

        /** A header when signing headers, a query parameter when presigning; one spelling serves both. */
        const val DATE_NAME = "X-Amz-Date"
        const val SECURITY_TOKEN_NAME = "X-Amz-Security-Token"

        /** `Hex(SHA256Hash(""))`, the payload hash of a request without a body. */
        const val EMPTY_PAYLOAD_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

        /** The `YYYYMMDD` that opens a timestamp and the credential scope. */
        const val DATE_LENGTH = 8
        val TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
        val SPACES = Regex(" {2,}")
    }
}

/** Parameters encoded one by one, then sorted by name and, for a repeated name, by value. */
internal fun canonicalQuery(query: List<Pair<String, String>>): String =
    query.map { (name, value) -> uriEncode(name) to uriEncode(value) }
        .sortedWith(compareBy({ it.first }, { it.second }))
        .joinToString("&") { (name, value) -> "$name=$value" }

/**
 * AWS's `UriEncode`: every byte but `A-Z a-z 0-9 - . _ ~` as `%XX` in uppercase, a space as `%20`.
 * `java.net.URLEncoder` differs on the space, `*` and `~`, which is why this is spelled out.
 */
internal fun uriEncode(value: String): String = buildString(value.length) {
    for (byte in value.toByteArray()) {
        val char = (byte.toInt() and 0xFF).toChar()
        if (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char in UNRESERVED_MARKS) {
            append(char)
        } else {
            append('%').append(HEX_UPPER[char.code shr 4]).append(HEX_UPPER[char.code and 0xF])
        }
    }
}

private const val UNRESERVED_MARKS = "-._~"
private const val HEX_UPPER = "0123456789ABCDEF"
