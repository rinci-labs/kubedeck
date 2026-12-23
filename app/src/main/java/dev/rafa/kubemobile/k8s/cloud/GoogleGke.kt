package dev.rafa.kubemobile.k8s.cloud

import dev.rafa.kubemobile.config.CloudAuth
import dev.rafa.kubemobile.config.CloudProvider
import dev.rafa.kubemobile.k8s.KubeJson
import dev.rafa.kubemobile.k8s.arrayAt
import dev.rafa.kubemobile.k8s.long
import dev.rafa.kubemobile.k8s.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/**
 * Google Kubernetes Engine, signed in to with the JSON key file of a service account.
 *
 * What `gke-gcloud-auth-plugin` prints is a Google OAuth 2.0 access token, which a GKE API server
 * accepts as a bearer. A service account gets one without a browser: it signs a short JWT with its
 * private key and trades it at the token endpoint (the "JWT bearer" grant).
 *
 * - Token: `POST https://oauth2.googleapis.com/token` with the form fields `grant_type` and
 *   `assertion`; the answer carries `access_token` and `expires_in`.
 *   https://developers.google.com/identity/protocols/oauth2/service-account#httprest
 * - Clusters: `GET https://container.googleapis.com/v1/projects/{project}/locations/-/clusters`,
 *   where the location `-` stands for every zone and region.
 *   https://cloud.google.com/kubernetes-engine/docs/reference/rest/v1/projects.locations.clusters/list
 * - Key file: `type`, `project_id`, `private_key_id`, `private_key`, `client_email`.
 *   https://cloud.google.com/iam/docs/keys-create-delete
 *
 * The token belongs to the service account, not to a cluster: the same one signs in to every
 * cluster the account can reach, so [token] never looks at [CloudAuth.clusterId].
 */
object GoogleGkeBackend : CloudBackend {
    override val provider = CloudProvider.GOOGLE

    /** The `type` Google writes into a service account's key file; other credential files have another. */
    private const val KEY_TYPE = "service_account"

    private const val GRANT_TYPE = "urn:ietf:params:oauth:grant-type:jwt-bearer"

    /**
     * The `aud` claim, which Google documents as always this value for an access token request.
     * It is fixed here and not read from the key file's `token_uri`: a pasted file must not be
     * able to say who the signed assertion is for, or where it is sent.
     */
    private const val TOKEN_AUDIENCE = "https://oauth2.googleapis.com/token"

    /**
     * `cloud-platform` covers the GKE API. `userinfo.email` is what lets the cluster's API server
     * look up whose token it was handed; GKE documents it as required to authenticate.
     * https://cloud.google.com/kubernetes-engine/docs/how-to/api-server-authentication
     */
    private const val SCOPES =
        "https://www.googleapis.com/auth/cloud-platform https://www.googleapis.com/auth/userinfo.email"

    /** How long the signed assertion stays valid: the documented maximum, one hour after `iat`. */
    private const val ASSERTION_LIFETIME_S = 3_600L

    private const val JWT_ALGORITHM = "RS256"
    private const val SIGNATURE_ALGORITHM = "SHA256withRSA"

    private const val PEM_BEGIN = "-----BEGIN PRIVATE KEY-----"
    private const val PEM_END = "-----END PRIVATE KEY-----"

    private const val NO_KEY = "Add the service account key file to sign in to Google"
    private const val NOT_A_KEY =
        "This is not a service account key file. Create a JSON key for a service account in the " +
            "Google Cloud console and use that file, whole."
    private const val UNREADABLE_KEY = "The private key in the service account key file could not be read"
    private const val NO_TOKEN = "Google answered without an access token"

    private const val MILLIS_PER_SECOND = 1_000L

    /** JWTs are base64url without padding (RFC 7515). */
    private val jwtEncoder = Base64.getUrlEncoder().withoutPadding()

    /** The parts of a key file a sign-in needs. [keyId] is absent from files written by old tools. */
    private class ServiceAccountKey(
        val email: String,
        val privateKey: PrivateKey,
        val projectId: String,
        val keyId: String?,
    )

    override fun clusters(auth: CloudAuth, http: CloudHttp): List<ManagedCluster> {
        val key = readKey(auth)
        val project = auth.projectId?.takeIf { it.isNotBlank() } ?: key.projectId
        val bearer = accessToken(key, http).value
        val url = http.endpoints.googleContainer.toHttpUrl().newBuilder()
            .addPathSegments("v1/projects")
            .addPathSegment(project)
            .addPathSegments("locations/-/clusters")
            .build()
        val listed = http.get(url.toString(), mapOf("Authorization" to "Bearer $bearer")) as? JsonObject
        return listed?.arrayAt("clusters").orEmpty()
            .mapNotNull { entry -> (entry as? JsonObject)?.let { cluster(it, project, auth) } }
    }

    override fun token(auth: CloudAuth, http: CloudHttp): CloudToken = accessToken(readKey(auth), http)

    private fun cluster(listed: JsonObject, project: String, auth: CloudAuth): ManagedCluster? {
        val name = listed.str("name") ?: return null
        val location = listed.str("location") ?: return null
        val id = "projects/$project/locations/$location/clusters/$name"
        return ManagedCluster(
            provider = provider,
            id = id,
            name = name,
            region = location,
            version = listed.str("currentMasterVersion").orEmpty(),
            status = listed.str("status").orEmpty(),
            server = listed.str("endpoint")?.takeIf { it.isNotBlank() }?.let { "https://$it" }.orEmpty(),
            caPem = listed.str("masterAuth/clusterCaCertificate")?.let(::decodeCa),
            auth = auth.copy(clusterId = id),
        )
    }

    /** `clusterCaCertificate` is the PEM text in base64, the same value a kubeconfig carries. */
    private fun decodeCa(base64: String): String? =
        runCatching { String(Base64.getMimeDecoder().decode(base64), Charsets.UTF_8) }.getOrNull()

    private fun accessToken(key: ServiceAccountKey, http: CloudHttp): CloudToken {
        // Read before the request, so the expiry errs on the early side by the time the answer took.
        val now = http.now()
        val form = mapOf("grant_type" to GRANT_TYPE, "assertion" to assertion(key, now / MILLIS_PER_SECOND))
        val answer = http.postForm(http.endpoints.googleToken, form) as? JsonObject
        val token = answer?.str("access_token")
        val lifetimeS = answer?.long("expires_in")
        if (token.isNullOrEmpty() || lifetimeS == null) throw CloudException(NO_TOKEN)
        return CloudToken(token, now + lifetimeS * MILLIS_PER_SECOND)
    }

    /** The signed JWT that stands for "this service account asks for a token with [SCOPES]". */
    private fun assertion(key: ServiceAccountKey, issuedAtS: Long): String {
        val header = buildJsonObject {
            put("alg", JWT_ALGORITHM)
            put("typ", "JWT")
            // Names the key that signed, so Google does not have to try each of the account's keys.
            key.keyId?.let { put("kid", it) }
        }
        val claims = buildJsonObject {
            put("iss", key.email)
            put("scope", SCOPES)
            put("aud", TOKEN_AUDIENCE)
            put("iat", issuedAtS)
            put("exp", issuedAtS + ASSERTION_LIFETIME_S)
        }
        val signed = "${encode(header)}.${encode(claims)}"
        val signature = Signature.getInstance(SIGNATURE_ALGORITHM).run {
            initSign(key.privateKey)
            update(signed.toByteArray(Charsets.UTF_8))
            sign()
        }
        return "$signed.${jwtEncoder.encodeToString(signature)}"
    }

    private fun encode(part: JsonObject): String =
        jwtEncoder.encodeToString(KubeJson.encodeToString(JsonObject.serializer(), part).toByteArray(Charsets.UTF_8))

    /**
     * The key file as pasted. None of the failures carries a cause: a parser's message quotes the
     * text it choked on, and here that text is the private key.
     */
    private fun readKey(auth: CloudAuth): ServiceAccountKey {
        val text = auth.serviceAccountJson?.takeIf { it.isNotBlank() } ?: throw CloudException(NO_KEY)
        val file = runCatching { KubeJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?.takeIf { it.str("type") == KEY_TYPE }
            ?: throw CloudException(NOT_A_KEY)
        val fields = listOf("client_email", "private_key", "project_id").associateWith { file.str(it).orEmpty() }
        val absent = fields.filterValues { it.isBlank() }.keys
        if (absent.isNotEmpty()) {
            throw CloudException("The service account key file is incomplete: it has no ${absent.joinToString(" or ")}")
        }
        return ServiceAccountKey(
            email = fields.getValue("client_email"),
            privateKey = privateKey(fields.getValue("private_key")),
            projectId = fields.getValue("project_id"),
            keyId = file.str("private_key_id")?.takeIf { it.isNotBlank() },
        )
    }

    /** Google writes the key as unencrypted PKCS#8 in PEM, which the platform reads as it is. */
    private fun privateKey(pem: String): PrivateKey = runCatching {
        val body = pem.substringAfter(PEM_BEGIN, "").substringBefore(PEM_END, "")
        KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(body)))
    }.getOrElse { throw CloudException(UNREADABLE_KEY) }
}
