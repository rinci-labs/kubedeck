package dev.rafa.kubemobile.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KubeconfigCloudTest {

    private fun config(user: String) = """
        apiVersion: v1
        kind: Config
        clusters:
        - name: c
          cluster:
            server: https://abc.gr7.us-east-1.eks.amazonaws.com
        contexts:
        - name: ctx
          context: {cluster: c, user: u}
        users:
        - name: u
          user:
    """.trimIndent() + "\n" + user.trimIndent().prependIndent("    ")

    @Test
    fun anExecBlockForAKnownCloudBecomesACloudSignInWithoutItsSecret() {
        val result = KubeconfigParser.parse(
            config(
                """
                exec:
                  apiVersion: client.authentication.k8s.io/v1beta1
                  command: aws
                  args: [eks, get-token, --cluster-name, prod]
                """,
            ),
        )
        val profile = result.profiles.single()
        assertEquals(AuthKind.CLOUD, profile.authKind)
        assertEquals("Amazon EKS", profile.authLabel)
        assertEquals("prod" to "us-east-1", profile.cloud!!.clusterName to profile.cloud!!.region)
        assertTrue(profile.needsCloudSecret)
        // The program is still recorded, and the warning says what to do instead of "cannot run".
        assertEquals("aws", profile.execCommand)
        assertTrue(result.warnings.single().contains("add your Amazon EKS credential"))
    }

    @Test
    fun aTokenInTheSameEntryIsUsedInsteadOfTheCloud() {
        val profile = KubeconfigParser.parse(
            config(
                """
                token: static-token
                exec:
                  command: doctl
                  args: [kubernetes, cluster, kubeconfig, exec-credential, 0c6f8a54-7a0e-4f0a-9d1e-2b1c3d4e5f60]
                """,
            ),
        ).profiles.single()
        assertNull(profile.cloud)
        assertEquals(AuthKind.TOKEN, profile.authKind)
    }

    @Test
    fun anUnknownExecProgramStillSaysItCannotRun() {
        val result = KubeconfigParser.parse(config("exec: {command: oidc-login, args: [get-token]}"))
        assertNull(result.profiles.single().cloud)
        assertTrue(result.warnings.single().contains("cannot run on Android"))
    }
}
