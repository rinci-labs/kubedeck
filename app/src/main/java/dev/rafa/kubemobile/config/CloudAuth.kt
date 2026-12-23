package dev.rafa.kubemobile.config

import kotlinx.serialization.Serializable

/** The clouds whose managed Kubernetes KubeDeck can sign in to without their command-line tool. */
@Serializable
enum class CloudProvider(val label: String, val shortLabel: String, val tool: String) {
    DIGITALOCEAN("DigitalOcean", "DO", "doctl"),
    AWS("Amazon EKS", "EKS", "aws"),
    GOOGLE("Google GKE", "GKE", "gke-gcloud-auth-plugin"),
    AZURE("Azure AKS", "AKS", "kubelogin"),
}

/**
 * How a managed cluster is signed in to. A kubeconfig for one of these clusters carries no
 * credential of its own: it names a program (`doctl`, `aws`, `gke-gcloud-auth-plugin`, `kubelogin`)
 * that prints a short-lived token. A phone cannot run that program, so KubeDeck asks the provider
 * for the token itself, with the secret kept here.
 *
 * One flat record rather than a class per provider, so a stored profile written by a newer build
 * still reads in an older one. Which fields matter depends on [provider]; see [missing].
 */
@Serializable
data class CloudAuth(
    val provider: CloudProvider,
    /** DigitalOcean: the cluster's UUID. Google: `projects/<p>/locations/<l>/clusters/<c>`. Azure: the ARM resource id. */
    val clusterId: String = "",
    /** Amazon: the cluster name, which the token is bound to. */
    val clusterName: String = "",
    /** Amazon: the region the cluster and its STS endpoint are in. */
    val region: String = "",
    /** DigitalOcean: a personal access token with read access to Kubernetes. */
    val apiToken: String? = null,
    /** Amazon: an IAM user's access key, or temporary credentials with [sessionToken]. */
    val accessKeyId: String? = null,
    val secretAccessKey: String? = null,
    val sessionToken: String? = null,
    /** Google: the JSON key file of a service account, whole. */
    val serviceAccountJson: String? = null,
    /** Google: the project to list clusters in, when it is not the key file's own. */
    val projectId: String? = null,
    /** Azure: a service principal (app registration) and its tenant. */
    val tenantId: String? = null,
    val clientId: String? = null,
    val clientSecret: String? = null,
    /** Azure: the subscription to list clusters in. */
    val subscriptionId: String? = null,
) {
    /** What still has to be entered before a token can be asked for, in the words the form uses. */
    val missing: List<String>
        get() = when (provider) {
            CloudProvider.DIGITALOCEAN -> listOfNotNull(
                "API token".takeIf { apiToken.isNullOrBlank() },
            )
            CloudProvider.AWS -> listOfNotNull(
                "Access key ID".takeIf { accessKeyId.isNullOrBlank() },
                "Secret access key".takeIf { secretAccessKey.isNullOrBlank() },
                "Region".takeIf { region.isBlank() },
            )
            CloudProvider.GOOGLE -> listOfNotNull(
                "Service account key".takeIf { serviceAccountJson.isNullOrBlank() },
            )
            CloudProvider.AZURE -> listOfNotNull(
                "Tenant ID".takeIf { tenantId.isNullOrBlank() },
                "Client ID".takeIf { clientId.isNullOrBlank() },
                "Client secret".takeIf { clientSecret.isNullOrBlank() },
            )
        }

    /** Whether [other] names the same cluster at the same provider, whatever secret either holds. */
    fun sameClusterAs(other: CloudAuth): Boolean = provider == other.provider && when {
        clusterId.isNotBlank() -> clusterId == other.clusterId
        clusterName.isNotBlank() -> clusterName == other.clusterName && region == other.region
        else -> false
    }

    /** Whether the secret is there. A profile imported from a kubeconfig starts without it. */
    val hasSecret: Boolean get() = missing.isEmpty()

    /** The secret of [other] on this cluster's identity: one key signs in to every cluster it can see. */
    fun withSecretOf(other: CloudAuth): CloudAuth = copy(
        apiToken = other.apiToken,
        accessKeyId = other.accessKeyId,
        secretAccessKey = other.secretAccessKey,
        sessionToken = other.sessionToken,
        serviceAccountJson = other.serviceAccountJson,
        tenantId = other.tenantId ?: tenantId,
        clientId = other.clientId,
        clientSecret = other.clientSecret,
        region = region.ifBlank { other.region },
    )

    /** Never the secrets: one careless interpolation into a message would put them in a crash log. */
    override fun toString(): String =
        "CloudAuth(${provider.shortLabel}, cluster=${clusterId.ifBlank { clusterName }}, hasSecret=$hasSecret)"

    companion object {
        /**
         * The Entra ID server application every AKS cluster with managed Entra ID trusts. It is
         * the only audience a token is ever asked for: a kubeconfig's own `--server-id` is not
         * used, because whoever wrote the file could name any Azure API there and have a token
         * for it sent to the file's `server`.
         */
        const val AKS_SERVER_ID = "6dae42f8-4368-4678-94ff-3960e28e3630"
    }
}

/**
 * Reads a kubeconfig `exec` block as what it stands for. Returns the cluster's identity at its
 * provider without a secret, or null when the program is not one of the four known ones.
 */
object ExecPlugins {

    fun recognise(command: String?, args: List<String>, server: String): CloudAuth? {
        val program = command.orEmpty().substringAfterLast('/').substringAfterLast('\\').removeSuffix(".exe").lowercase()
        return when (program) {
            "doctl" -> digitalOcean(args)
            "aws" -> if ("get-token" in args) amazon(args, server) else null
            "aws-iam-authenticator" -> amazon(args, server)
            "gke-gcloud-auth-plugin" -> CloudAuth(CloudProvider.GOOGLE)
            "kubelogin" -> azure(args)
            else -> null
        }
    }

    /** `doctl kubernetes cluster kubeconfig exec-credential --version=v1beta1 --context=default <cluster-id>` */
    private fun digitalOcean(args: List<String>): CloudAuth? {
        if ("exec-credential" !in args) return null
        val id = args.lastOrNull { !it.startsWith("-") && it != "exec-credential" } ?: return null
        return CloudAuth(CloudProvider.DIGITALOCEAN, clusterId = id)
    }

    /**
     * `aws [--region R] eks get-token --cluster-name N` and `aws-iam-authenticator token -i N`.
     * A region the arguments do not give is read from the endpoint, `<id>.<x>.<region>.eks.amazonaws.com`.
     */
    private fun amazon(args: List<String>, server: String): CloudAuth? {
        val name = flag(args, "--cluster-name") ?: flag(args, "--cluster-id") ?: flag(args, "-i") ?: return null
        val region = flag(args, "--region") ?: regionOfEndpoint(server).orEmpty()
        return CloudAuth(CloudProvider.AWS, clusterName = name, region = region)
    }

    internal fun regionOfEndpoint(server: String): String? {
        val host = server.substringAfter("://").substringBefore('/').substringBefore(':')
        val labels = host.split('.')
        val at = labels.indexOf("eks")
        return labels.getOrNull(at - 1)?.takeIf { at >= 2 && labels.drop(at + 1).firstOrNull() == "amazonaws" }
    }

    /** `kubelogin get-token --server-id S --tenant-id T --client-id C --login …`; only the tenant is taken. */
    private fun azure(args: List<String>): CloudAuth = CloudAuth(
        CloudProvider.AZURE,
        tenantId = flag(args, "--tenant-id") ?: flag(args, "-t"),
    )

    /** The value of `--name value` or `--name=value`. */
    private fun flag(args: List<String>, name: String): String? {
        args.forEachIndexed { index, arg ->
            if (arg == name) return args.getOrNull(index + 1)?.takeIf { it.isNotBlank() }
            if (arg.startsWith("$name=")) return arg.substringAfter('=').takeIf { it.isNotBlank() }
        }
        return null
    }
}
