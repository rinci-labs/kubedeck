package dev.rafa.kubemobile.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExecPluginsTest {

    @Test
    fun doctlNamesTheClusterAsItsLastArgument() {
        val args = listOf("kubernetes", "cluster", "kubeconfig", "exec-credential", "--version=v1beta1", "--context=default", "0c6f8a54-7a0e-4f0a-9d1e-2b1c3d4e5f60")
        val auth = ExecPlugins.recognise("doctl", args, "https://0c6f8a54.k8s.ondigitalocean.com")!!
        assertEquals(CloudProvider.DIGITALOCEAN, auth.provider)
        assertEquals("0c6f8a54-7a0e-4f0a-9d1e-2b1c3d4e5f60", auth.clusterId)
        assertEquals(listOf("API token"), auth.missing)
        // The same program run for anything else is not a sign-in.
        assertNull(ExecPlugins.recognise("doctl", listOf("kubernetes", "cluster", "list"), ""))
    }

    @Test
    fun awsGivesTheClusterAndTheRegionInEitherSpelling() {
        val spaced = ExecPlugins.recognise("aws", listOf("--region", "ap-southeast-1", "eks", "get-token", "--cluster-name", "prod", "--output", "json"), "")!!
        assertEquals(CloudProvider.AWS to ("prod" to "ap-southeast-1"), spaced.provider to (spaced.clusterName to spaced.region))
        val joined = ExecPlugins.recognise("C:\\Program Files\\Amazon\\AWSCLIV2\\aws.exe", listOf("eks", "get-token", "--cluster-name=prod", "--region=eu-west-1"), "")!!
        assertEquals("prod" to "eu-west-1", joined.clusterName to joined.region)
        // Without a region argument it is read from the endpoint.
        val fromHost = ExecPlugins.recognise("aws-iam-authenticator", listOf("token", "-i", "staging"), "https://ABCDEF0123.gr7.us-east-2.eks.amazonaws.com")!!
        assertEquals("staging" to "us-east-2", fromHost.clusterName to fromHost.region)
        assertEquals(listOf("Access key ID", "Secret access key"), fromHost.missing)
        // `aws` doing something other than minting a token is left alone.
        assertNull(ExecPlugins.recognise("aws", listOf("s3", "ls"), ""))
    }

    @Test
    fun aRegionIsOnlyReadFromAnEksHost() {
        assertEquals("eu-central-1", ExecPlugins.regionOfEndpoint("https://X.yl4.eu-central-1.eks.amazonaws.com:443/"))
        assertNull(ExecPlugins.regionOfEndpoint("https://eks.example.com"))
        assertNull(ExecPlugins.regionOfEndpoint("https://10.0.0.1:6443"))
    }

    @Test
    fun googleAndAzureAreKnownByTheirPrograms() {
        assertEquals(CloudProvider.GOOGLE, ExecPlugins.recognise("gke-gcloud-auth-plugin", emptyList(), "")!!.provider)
        val azure = ExecPlugins.recognise("kubelogin", listOf("get-token", "--environment", "AzurePublicCloud", "--server-id", "6dae42f8-4368-4678-94ff-3960e28e3630", "--client-id", "80faf920", "--tenant-id", "11111111-2222", "--login", "devicecode"), "")!!
        assertEquals(CloudProvider.AZURE, azure.provider)
        assertEquals("11111111-2222", azure.tenantId)
        assertEquals(CloudAuth.AKS_SERVER_ID, azure.serverId)
        // The client id in the file is the one for interactive sign-in, not the service principal's.
        assertNull(azure.clientId)
        assertEquals(listOf("Client ID", "Client secret"), azure.missing)
    }

    @Test
    fun anUnknownProgramIsNotGuessedAt() {
        assertNull(ExecPlugins.recognise("oidc-login", listOf("get-token"), ""))
        assertNull(ExecPlugins.recognise(null, emptyList(), ""))
    }

    @Test
    fun oneSecretServesEveryClusterItCanSee() {
        val listed = CloudAuth(CloudProvider.AWS, clusterName = "prod", region = "eu-west-1")
        val entered = CloudAuth(CloudProvider.AWS, accessKeyId = "AKIAEXAMPLE", secretAccessKey = "secret", region = "us-east-1")
        val bound = listed.withSecretOf(entered)
        assertEquals("prod" to "eu-west-1", bound.clusterName to bound.region)
        assertEquals(true, bound.hasSecret)
    }
}
