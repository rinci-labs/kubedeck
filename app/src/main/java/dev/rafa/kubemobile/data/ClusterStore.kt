package dev.rafa.kubemobile.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.rafa.kubemobile.config.CloudAuth
import dev.rafa.kubemobile.config.ClusterProfile
import dev.rafa.kubemobile.config.KeystoreCrypto
import dev.rafa.kubemobile.k8s.KubeJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer

private val Context.clusterDataStore: DataStore<Preferences> by preferencesDataStore(name = "clusters")

/**
 * Encrypted-at-rest store for cluster profiles. The payload is AES-GCM encrypted with a
 * hardware-backed key, so `adb backup` / rooted dumps expose nothing usable.
 *
 * Every read and write of the profiles goes through the keystore, which can take long enough to
 * drop frames, so all of it runs on [Dispatchers.IO] whatever thread the caller is on.
 */
class ClusterStore(private val context: Context) {

    private val profilesKey = stringPreferencesKey("profiles.v1")
    private val activeKey = stringPreferencesKey("active.v1")

    /**
     * The stored clusters. The encrypted text is compared before it is decrypted, so a write that
     * only moves the active cluster costs no keystore call.
     */
    val profiles: Flow<List<ClusterProfile>> = context.clusterDataStore.data
        .map { prefs -> prefs[profilesKey] }
        .distinctUntilChanged()
        .map { encoded -> decode(encoded) }
        .flowOn(Dispatchers.IO)

    val activeId: Flow<String?> = context.clusterDataStore.data.map { it[activeKey] }

    suspend fun snapshot(): List<ClusterProfile> = profiles.first()

    suspend fun activeProfile(): ClusterProfile? = withContext(Dispatchers.IO) {
        val prefs = context.clusterDataStore.data.first()
        val list = decode(prefs[profilesKey])
        val id = prefs[activeKey]
        list.firstOrNull { it.id == id } ?: list.firstOrNull()
    }

    suspend fun setActive(id: String) {
        context.clusterDataStore.edit { it[activeKey] = id }
    }

    /**
     * Records that a cluster was just opened: it becomes the active one and its last use is
     * stamped, in a single write so the store is decrypted and encrypted once, not twice.
     */
    suspend fun markUsed(id: String) {
        val now = System.currentTimeMillis()
        mutate(activate = id) { list -> list.map { if (it.id == id) it.copy(lastUsedAt = now) else it } }
    }

    /**
     * Adds profiles, replacing any existing entry with the same server + context name so repeated
     * imports of an evolving kubeconfig do not pile up duplicates.
     */
    suspend fun upsert(incoming: List<ClusterProfile>): List<ClusterProfile> {
        var added = emptyList<ClusterProfile>()
        mutate { existing ->
            val byIdentity = existing.associateBy { identity(it) }
            val merged = existing.toMutableList()
            added = incoming.map { profile ->
                val key = identity(profile)
                val previous = byIdentity[key]
                val resolved = if (previous != null) {
                    keepSignIn(profile, previous).copy(
                        id = previous.id,
                        createdAt = previous.createdAt,
                        lastUsedAt = System.currentTimeMillis(),
                    )
                } else {
                    profile.copy(
                        createdAt = if (profile.createdAt == 0L) System.currentTimeMillis() else profile.createdAt,
                    )
                }
                val index = merged.indexOfFirst { identity(it) == key }
                if (index >= 0) merged[index] = resolved else merged += resolved
                resolved
            }
            merged
        }
        return added
    }

    suspend fun remove(id: String) {
        mutate { list -> list.filterNot { it.id == id } }
    }

    suspend fun update(profile: ClusterProfile) {
        mutate { list -> list.map { if (it.id == profile.id) profile else it } }
    }

    /**
     * A kubeconfig never carries the provider credential, so importing one again over a managed
     * cluster that already has it must not wipe what the user typed in.
     *
     * The credential stays with everything it was checked against: the cluster's identity at the
     * provider, its CA and its TLS settings as stored. Taking those from the new file instead
     * would let a file that merely repeats the address and context name move a stored credential
     * under a CA, a proxy or a "skip verification" of its own choosing.
     */
    private fun keepSignIn(incoming: ClusterProfile, stored: ClusterProfile): ClusterProfile {
        val had: CloudAuth = stored.cloud?.takeIf { it.hasSecret } ?: return incoming
        val brings = incoming.cloud
        if (brings == null || brings.hasSecret || brings.provider != had.provider) return incoming
        return incoming.copy(
            cloud = had,
            caCertPem = stored.caCertPem,
            insecureSkipTlsVerify = stored.insecureSkipTlsVerify,
            tlsServerName = stored.tlsServerName,
            proxyUrl = stored.proxyUrl,
        )
    }

    private fun identity(profile: ClusterProfile): String =
        "${profile.server.trimEnd('/')}|${profile.contextName ?: profile.name}"

    /**
     * Rewrites the stored list. DataStore runs the block of `edit` in the caller's context, so the
     * switch to [Dispatchers.IO] is what keeps the decryption and encryption off the main thread.
     *
     * [activate] also makes that cluster the active one. Whichever id ends up active must still be
     * in the list; when it is not, the first cluster takes its place.
     */
    private suspend fun mutate(
        activate: String? = null,
        transform: (List<ClusterProfile>) -> List<ClusterProfile>,
    ) {
        withContext(Dispatchers.IO) {
            context.clusterDataStore.edit { prefs ->
                val current = decode(prefs[profilesKey])
                val next = transform(current)
                prefs[profilesKey] = encode(next)
                val wanted = activate ?: prefs[activeKey]
                val active = next.firstOrNull { it.id == wanted } ?: next.firstOrNull()
                prefs[activeKey] = active?.id.orEmpty()
            }
        }
    }

    private fun encode(list: List<ClusterProfile>): String {
        val json = KubeJson.encodeToString(ListSerializer(ClusterProfile.serializer()), list)
        val encrypted = KeystoreCrypto.encryptText(json)
        return java.util.Base64.getEncoder().encodeToString(encrypted)
    }

    private fun decode(encoded: String?): List<ClusterProfile> {
        if (encoded.isNullOrBlank()) return emptyList()
        return runCatching {
            val blob = java.util.Base64.getDecoder().decode(encoded)
            val json = KeystoreCrypto.decryptText(blob)
            KubeJson.decodeFromString(ListSerializer(ClusterProfile.serializer()), json)
        }.getOrElse { emptyList() }
    }
}
