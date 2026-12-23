package dev.rafa.kubemobile.ui.clusters

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.rafa.kubemobile.R
import dev.rafa.kubemobile.config.CloudAuth
import dev.rafa.kubemobile.config.CloudProvider
import dev.rafa.kubemobile.config.ClusterProfile
import dev.rafa.kubemobile.k8s.cloud.ManagedCluster
import dev.rafa.kubemobile.ui.KubeShapes
import dev.rafa.kubemobile.ui.Spacing
import dev.rafa.kubemobile.ui.components.InfoChip
import dev.rafa.kubemobile.ui.components.InlineBanner
import dev.rafa.kubemobile.ui.components.SecondaryText
import dev.rafa.kubemobile.ui.components.TextFieldRow
import dev.rafa.kubemobile.ui.components.softFieldColors

/** A cluster its provider listed, and whether it is to be added. */
data class CloudCandidate(
    val cluster: ManagedCluster,
    val selected: Boolean,
    /** Already stored, so it starts unticked; ticking it stores the new credential over the old. */
    val alreadyAdded: Boolean,
)

/**
 * Where "add from a cloud provider" stands. [found] is null while the credential is being typed
 * and a list, possibly empty, once the provider has answered.
 */
data class CloudSearch(
    val busy: Boolean = false,
    val found: List<CloudCandidate>? = null,
    val error: String? = null,
)

/** Saving a credential on a cluster that came from a kubeconfig. */
data class CredentialSave(val busy: Boolean = false, val error: String? = null)

/** What was typed, without the stray spaces and newlines a paste brings along. */
internal fun CloudAuth.trimmed(): CloudAuth {
    fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
    return copy(
        region = region.trim(),
        apiToken = apiToken.clean(),
        accessKeyId = accessKeyId.clean(),
        secretAccessKey = secretAccessKey.clean(),
        sessionToken = sessionToken.clean(),
        serviceAccountJson = serviceAccountJson.clean(),
        projectId = projectId.clean(),
        tenantId = tenantId.clean(),
        clientId = clientId.clean(),
        clientSecret = clientSecret.clean(),
        subscriptionId = subscriptionId.clean(),
    )
}

/* -------------------------------------------------------------------------------------------- */
/* Add from a provider                                                                           */
/* -------------------------------------------------------------------------------------------- */

/**
 * Two steps in one full-screen form: the provider and its credential, then the clusters that
 * credential can see. Full screen because the first step is typing, and a sheet under a keyboard
 * leaves no room for the fields.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CloudClustersDialog(
    state: CloudSearch,
    onFind: (CloudAuth) -> Unit,
    onToggle: (String) -> Unit,
    onChangeCredential: () -> Unit,
    onAdd: () -> Unit,
    onReadFile: (Uri, (String?) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    var provider by rememberSaveable { mutableStateOf(CloudProvider.DIGITALOCEAN) }
    // Not saved across process death on purpose: a secret half typed does not belong in a bundle.
    var draft by remember(provider) { mutableStateOf(CloudAuth(provider)) }
    val found = state.found

    FullScreenForm(title = stringResource(R.string.cloud_add_title), secure = true, onDismiss = onDismiss) {
        if (found == null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Spacing.ItemGap),
                verticalArrangement = Arrangement.spacedBy(Spacing.ItemGap),
            ) {
                CloudProvider.entries.forEach { option ->
                    FilterChip(
                        selected = provider == option,
                        onClick = { provider = option },
                        enabled = !state.busy,
                        label = { Text(option.label) },
                        shape = KubeShapes.Pill,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }
            }
            Spacer(Modifier.size(Spacing.ChipPadding))
            CloudCredentialFields(
                auth = draft,
                onChange = { draft = it },
                findingClusters = true,
                onReadFile = onReadFile,
            )
            state.error?.let { message ->
                Spacer(Modifier.size(Spacing.ChipPadding))
                InlineBanner(title = stringResource(R.string.cloud_find_failed), message = message)
            }
            Spacer(Modifier.size(Spacing.SectionGap))
            BusyButton(
                label = stringResource(R.string.cloud_find),
                busy = state.busy,
                enabled = draft.trimmed().missing.isEmpty(),
                onClick = { onFind(draft.trimmed()) },
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = pluralStringResource(R.plurals.cloud_found, found.size, found.size, provider.label),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onChangeCredential, enabled = !state.busy) {
                    Text(stringResource(R.string.cloud_change_credential))
                }
            }
            if (found.isEmpty()) {
                SecondaryText(
                    text = if (provider == CloudProvider.AWS) {
                        stringResource(R.string.cloud_none_in_region, draft.region.trim())
                    } else {
                        stringResource(R.string.cloud_none)
                    },
                    maxLines = Int.MAX_VALUE,
                )
            }
            found.forEach { candidate ->
                val cluster = candidate.cluster
                ListItem(
                    headlineContent = { Text(cluster.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        SecondaryText(
                            listOf(cluster.region, cluster.version, cluster.status)
                                .filter { it.isNotBlank() }
                                .joinToString(" · "),
                        )
                    },
                    leadingContent = {
                        Checkbox(
                            checked = candidate.selected,
                            onCheckedChange = { onToggle(cluster.id) },
                            enabled = !state.busy,
                        )
                    },
                    trailingContent = if (candidate.alreadyAdded) {
                        { InfoChip(stringResource(R.string.cloud_already_added)) }
                    } else {
                        null
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier
                        .clip(KubeShapes.Field)
                        .clickable(enabled = !state.busy) { onToggle(cluster.id) },
                )
            }
            state.error?.let { message ->
                Spacer(Modifier.size(Spacing.ChipPadding))
                InlineBanner(title = stringResource(R.string.cloud_add_failed), message = message)
            }
            if (found.isNotEmpty()) {
                val chosen = found.count { it.selected }
                Spacer(Modifier.size(Spacing.SectionGap))
                BusyButton(
                    label = pluralStringResource(R.plurals.clusters_add_count, chosen, chosen),
                    busy = state.busy,
                    enabled = chosen > 0,
                    onClick = onAdd,
                )
            }
        }
    }
}

/* -------------------------------------------------------------------------------------------- */
/* Credential for a cluster that came from a kubeconfig                                          */
/* -------------------------------------------------------------------------------------------- */

/**
 * Asks for the provider credential of [profile]. A kubeconfig names the cluster but, by design,
 * holds no secret for it, so this is the one thing an import cannot bring.
 *
 * @param othersWaiting how many other clusters of the same provider have no credential yet.
 */
@Composable
fun CloudCredentialDialog(
    profile: ClusterProfile,
    othersWaiting: Int,
    state: CredentialSave,
    onSave: (CloudAuth, Boolean) -> Unit,
    onReadFile: (Uri, (String?) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    val known = profile.cloud ?: return
    // Starts without the stored secret: updating a credential means typing the new one, and what
    // is already stored has no reason to be put back on a screen.
    var draft by remember(profile.id) { mutableStateOf(known.withSecretOf(CloudAuth(known.provider))) }
    var alsoOthers by rememberSaveable(profile.id) { mutableStateOf(true) }

    FullScreenForm(
        title = stringResource(R.string.cloud_credential_title, known.provider.label),
        secure = true,
        onDismiss = onDismiss,
    ) {
        SecondaryText(stringResource(R.string.cloud_credential_body, profile.name, known.provider.tool), maxLines = Int.MAX_VALUE)
        Spacer(Modifier.size(Spacing.ChipPadding))
        CloudCredentialFields(
            auth = draft,
            onChange = { draft = it },
            findingClusters = false,
            onReadFile = onReadFile,
        )
        if (othersWaiting > 0) {
            Spacer(Modifier.size(Spacing.ItemGap))
            ListItem(
                headlineContent = {
                    Text(pluralStringResource(R.plurals.cloud_credential_others, othersWaiting, othersWaiting, known.provider.label))
                },
                leadingContent = { Checkbox(checked = alsoOthers, onCheckedChange = { alsoOthers = it }) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier
                    .clip(KubeShapes.Field)
                    .clickable { alsoOthers = !alsoOthers },
            )
        }
        state.error?.let { message ->
            Spacer(Modifier.size(Spacing.ChipPadding))
            InlineBanner(title = stringResource(R.string.cloud_credential_failed), message = message)
        }
        Spacer(Modifier.size(Spacing.SectionGap))
        BusyButton(
            label = stringResource(R.string.cloud_credential_save),
            busy = state.busy,
            enabled = draft.trimmed().missing.isEmpty(),
            onClick = { onSave(draft.trimmed(), alsoOthers && othersWaiting > 0) },
        )
    }
}

/* -------------------------------------------------------------------------------------------- */
/* Shared pieces                                                                                 */
/* -------------------------------------------------------------------------------------------- */

/**
 * The fields one provider's credential is made of. [findingClusters] adds the scope a search
 * needs (project, subscription); a cluster that is already known does not need it asked again.
 */
@Composable
private fun CloudCredentialFields(
    auth: CloudAuth,
    onChange: (CloudAuth) -> Unit,
    findingClusters: Boolean,
    onReadFile: (Uri, (String?) -> Unit) -> Unit,
) {
    val gap = @Composable { Spacer(Modifier.size(Spacing.ItemGap)) }
    when (auth.provider) {
        CloudProvider.DIGITALOCEAN -> {
            SecretField(auth.apiToken.orEmpty(), { onChange(auth.copy(apiToken = it)) }, stringResource(R.string.cloud_field_api_token))
            gap()
            Hint(stringResource(R.string.cloud_hint_digitalocean))
        }

        CloudProvider.AWS -> {
            PlainField(auth.accessKeyId.orEmpty(), { onChange(auth.copy(accessKeyId = it)) }, stringResource(R.string.cloud_field_access_key))
            gap()
            SecretField(auth.secretAccessKey.orEmpty(), { onChange(auth.copy(secretAccessKey = it)) }, stringResource(R.string.cloud_field_secret_key))
            gap()
            SecretField(auth.sessionToken.orEmpty(), { onChange(auth.copy(sessionToken = it)) }, stringResource(R.string.cloud_field_session_token))
            gap()
            PlainField(
                value = auth.region,
                onValueChange = { onChange(auth.copy(region = it)) },
                label = stringResource(R.string.cloud_field_region),
                placeholder = "ap-southeast-1",
            )
            gap()
            Hint(stringResource(R.string.cloud_hint_aws))
        }

        CloudProvider.GOOGLE -> {
            var unreadable by remember { mutableStateOf(false) }
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) {
                    onReadFile(uri) { text ->
                        unreadable = text == null
                        if (text != null) onChange(auth.copy(serviceAccountJson = text))
                    }
                }
            }
            FilledTonalButton(
                onClick = { picker.launch(arrayOf("application/json", "text/plain", "*/*")) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.FileOpen, contentDescription = null)
                Spacer(Modifier.size(Spacing.ItemGap))
                Text(stringResource(R.string.cloud_key_file))
            }
            gap()
            OutlinedTextField(
                value = auth.serviceAccountJson.orEmpty(),
                onValueChange = {
                    unreadable = false
                    onChange(auth.copy(serviceAccountJson = it))
                },
                label = { Text(stringResource(R.string.cloud_field_service_account)) },
                isError = unreadable,
                supportingText = if (unreadable) {
                    { Text(stringResource(R.string.clusters_read_failed)) }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                maxLines = 6,
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Password,
                ),
                shape = KubeShapes.Field,
                colors = softFieldColors(),
            )
            if (findingClusters) {
                gap()
                PlainField(auth.projectId.orEmpty(), { onChange(auth.copy(projectId = it)) }, stringResource(R.string.cloud_field_project))
            }
            gap()
            Hint(stringResource(R.string.cloud_hint_google))
        }

        CloudProvider.AZURE -> {
            PlainField(auth.tenantId.orEmpty(), { onChange(auth.copy(tenantId = it)) }, stringResource(R.string.cloud_field_tenant))
            gap()
            PlainField(auth.clientId.orEmpty(), { onChange(auth.copy(clientId = it)) }, stringResource(R.string.cloud_field_client_id))
            gap()
            SecretField(auth.clientSecret.orEmpty(), { onChange(auth.copy(clientSecret = it)) }, stringResource(R.string.cloud_field_client_secret))
            if (findingClusters) {
                gap()
                PlainField(auth.subscriptionId.orEmpty(), { onChange(auth.copy(subscriptionId = it)) }, stringResource(R.string.cloud_field_subscription))
            }
            gap()
            Hint(stringResource(R.string.cloud_hint_azure))
        }
    }
}

@Composable
private fun Hint(text: String) {
    SecondaryText(text, maxLines = Int.MAX_VALUE)
}

/** An identifier: shown as typed, but never corrected or capitalised by the keyboard. */
@Composable
private fun PlainField(value: String, onValueChange: (String) -> Unit, label: String, placeholder: String? = null) {
    TextFieldRow(
        value = value,
        onValueChange = onValueChange,
        label = label,
        placeholder = placeholder,
        keyboardType = KeyboardType.Ascii,
    )
}

/** A secret: dots until the eye is tapped, and kept out of the keyboard's suggestions. */
@Composable
internal fun SecretField(value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    var shown by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
        ),
        trailingIcon = {
            IconButton(onClick = { shown = !shown }) {
                Icon(
                    imageVector = if (shown) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    contentDescription = stringResource(if (shown) R.string.action_hide_secret else R.string.action_show_secret),
                )
            }
        },
        textStyle = MaterialTheme.typography.bodyMedium,
        shape = KubeShapes.Field,
        colors = softFieldColors(),
        modifier = modifier.fillMaxWidth(),
    )
}

/** The form's one action. While it runs it keeps its width and shows that something is happening. */
@Composable
private fun BusyButton(label: String, busy: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled && !busy, modifier = Modifier.fillMaxWidth()) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
            Spacer(Modifier.size(Spacing.ItemGap))
        }
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A full-window form with a close button, scrolling above the keyboard. A [secure] form holds a
 * credential while it is typed, so it is kept out of screenshots, screen recordings and Recents.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FullScreenForm(
    title: String,
    onDismiss: () -> Unit,
    secure: Boolean = false,
    actions: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
        ),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        navigationIcon = {
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_cancel))
                            }
                        },
                        actions = { actions() },
                    )
                },
            ) { padding ->
                Column(
                    Modifier
                        .padding(padding)
                        .fillMaxSize()
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = Spacing.SheetPadding)
                        .padding(top = Spacing.ItemGap, bottom = 48.dp),
                ) {
                    content()
                }
            }
        }
    }
}
