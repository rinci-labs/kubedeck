package dev.rafa.kubemobile.ui.clusters

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import dev.rafa.kubemobile.R
import dev.rafa.kubemobile.config.AuthKind
import dev.rafa.kubemobile.config.ClusterProfile
import dev.rafa.kubemobile.ui.Spacing
import dev.rafa.kubemobile.ui.ListBottomPadding
import dev.rafa.kubemobile.ui.AppViewModel
import dev.rafa.kubemobile.ui.Routes
import dev.rafa.kubemobile.ui.SessionState
import dev.rafa.kubemobile.ui.UiError
import dev.rafa.kubemobile.ui.shortLabel
import dev.rafa.kubemobile.ui.KubeShapes
import dev.rafa.kubemobile.ui.toneColors
import dev.rafa.kubemobile.ops.ResourceHealth
import dev.rafa.kubemobile.ui.components.IconTile
import dev.rafa.kubemobile.ui.components.InlineBanner
import dev.rafa.kubemobile.ui.components.ListGroup
import dev.rafa.kubemobile.ui.components.LoadingState
import dev.rafa.kubemobile.ui.components.ListDivider
import dev.rafa.kubemobile.ui.components.RowCard
import dev.rafa.kubemobile.ui.components.SectionCard
import dev.rafa.kubemobile.ui.components.softFieldColors
import dev.rafa.kubemobile.ui.components.EmptyState
import dev.rafa.kubemobile.ui.components.BottomBarScreen
import dev.rafa.kubemobile.ui.components.InfoChip
import dev.rafa.kubemobile.ui.components.ErrorState
import dev.rafa.kubemobile.ui.components.SecondaryText
import dev.rafa.kubemobile.ui.components.SectionHeader
import dev.rafa.kubemobile.ui.components.TextFieldRow
import dev.rafa.kubemobile.ui.hostPort
import dev.rafa.kubemobile.ui.screenViewModel
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ClustersScreen(app: AppViewModel, navController: NavController) {
    val vm = screenViewModel(app) { a, handle -> ClustersViewModel(a, handle) }
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val profilesLoaded by app.profilesLoaded.collectAsStateWithLifecycle()
    val activeId by vm.activeId.collectAsStateWithLifecycle()
    val connectState by vm.connect.collectAsStateWithLifecycle()
    val importState by vm.import.collectAsStateWithLifecycle()
    val cloudState by vm.cloud.collectAsStateWithLifecycle()
    val credentialState by vm.credential.collectAsStateWithLifecycle()
    val sessionState by app.sessionState.collectAsStateWithLifecycle()
    val resources = androidx.compose.ui.platform.LocalResources.current

    val liveSession = sessionState as? SessionState.Ready
    val connectingSession = sessionState as? SessionState.Connecting
    val failedSession = sessionState as? SessionState.Failed

    var addOpen by remember { mutableStateOf(false) }
    var manualOpen by remember { mutableStateOf(false) }
    var importOpen by remember { mutableStateOf(false) }
    var cloudOpen by remember { mutableStateOf(false) }
    var credentialTarget by remember { mutableStateOf<ClusterProfile?>(null) }
    var pendingDelete by remember { mutableStateOf<ClusterProfile?>(null) }
    var namespaceTarget by remember { mutableStateOf<ClusterProfile?>(null) }
    var actionSheetTarget by remember { mutableStateOf<ClusterProfile?>(null) }

    // A cluster tap lands on its own summary — identity, live counts, usage and what is wrong —
    // not the full catalog, which the bottom-bar Browse destination owns.
    val openSummary = { id: String -> navController.navigate(Routes.clusterSummary(id)) }
    // A cluster that came from a kubeconfig naming `doctl`, `aws` and the like has nothing to
    // sign in with yet. Asking for the credential is more use than a connection that must fail.
    val connect = { profile: ClusterProfile ->
        when {
            profile.needsCloudSecret -> credentialTarget = profile
            liveSession?.session?.profile?.id == profile.id -> openSummary(profile.id)
            else -> vm.connect(
                profile = profile,
                onConnected = {
                    // Belt and braces: never leave this screen unless a session for this profile
                    // actually exists, so a tap can never look like a silent no-op.
                    if (app.session?.profile?.id == profile.id) openSummary(profile.id)
                },
            )
        }
    }
    // Two kubeconfigs for the same cluster routinely share a context name. Where that happens the
    // headline carries `host:port` so the rows are never ambiguous, even for profiles that were
    // stored before import-time disambiguation existed.
    val duplicatedNames = remember(profiles) {
        profiles.groupBy { it.name.lowercase() }
            .filterValues { it.size > 1 }
            .keys
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            vm.rememberPendingImport(uri)
            importOpen = true
            vm.importUri(uri)
        }
    }

    BottomBarScreen(
        topBar = {
            TopAppBar(
                // Single line only: a stacked title would be clamped by the bar's fixed height and
                // stop scaling with the system font setting. The active cluster is already marked
                // by the dot and check on its own row.
                title = {
                    Text(
                        text = stringResource(R.string.clusters_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(),
                actions = {
                    // With no clusters the empty state already offers the same action as a full
                    // button; repeating it as an icon here would only add noise.
                    if (profiles.isEmpty()) return@TopAppBar
                    IconButton(onClick = { addOpen = true }) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = stringResource(R.string.clusters_add_action),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding)) {
            if (!profilesLoaded) {
                // The stored clusters are decrypted off the main thread and arrive a moment after
                // the first frame. Until then "no clusters yet" would be a wrong answer.
                LoadingState()
            } else if (profiles.isEmpty()) {
                EmptyState(
                    title = stringResource(R.string.clusters_empty_title),
                    body = stringResource(R.string.clusters_empty_body),
                    icon = { IconTile(icon = Icons.Outlined.Dns, size = 56.dp) },
                    actionLabel = stringResource(R.string.clusters_add_action),
                    onAction = { addOpen = true },
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(top = Spacing.TopBarToContent, bottom = ListBottomPadding),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(profiles, key = { it.id }) { profile ->
                        val error = (connectState as? ConnectState.Failed)
                            ?.takeIf { it.profileId == profile.id }?.error
                            ?: failedSession?.takeIf { it.profile?.id == profile.id }?.error
                        ClusterRow(
                            profile = profile,
                            nameSuffix = if (profile.name.lowercase() in duplicatedNames) {
                                profile.hostPort
                            } else {
                                null
                            },
                            isActive = liveSession?.session?.profile?.id == profile.id,
                            isConnecting = (connectState as? ConnectState.Connecting)?.profileId == profile.id ||
                                connectingSession?.profile?.id == profile.id,
                            error = error,
                            onConnect = { connect(profile) },
                            onMore = { actionSheetTarget = profile },
                        )
                    }
                }
            }
        }
    }

    if (addOpen) {
        ModalBottomSheet(
            onDismissRequest = { addOpen = false },
            sheetState = rememberModalBottomSheetState(),
        ) {
            Column(Modifier.padding(bottom = Spacing.SheetPadding)) {
                Text(
                    text = stringResource(R.string.clusters_add_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = Spacing.SheetPadding),
                )
                Spacer(Modifier.size(Spacing.ItemGap))
                SheetRow(
                    label = stringResource(R.string.action_import_kubeconfig),
                    icon = Icons.Filled.FileOpen,
                    subtitle = stringResource(R.string.clusters_add_import_hint),
                ) {
                    addOpen = false
                    importOpen = true
                }
                SheetRow(
                    label = stringResource(R.string.clusters_add_cloud),
                    icon = Icons.Filled.Cloud,
                    subtitle = stringResource(R.string.clusters_add_cloud_hint),
                ) {
                    addOpen = false
                    cloudOpen = true
                }
                SheetRow(
                    label = stringResource(R.string.clusters_add_title),
                    icon = Icons.Filled.Edit,
                    subtitle = stringResource(R.string.clusters_add_manual_hint),
                ) {
                    addOpen = false
                    manualOpen = true
                }
            }
        }
    }

    if (cloudOpen) {
        CloudClustersDialog(
            state = cloudState,
            onFind = vm::findCloudClusters,
            onToggle = vm::toggleCloudCluster,
            onChangeCredential = vm::resetCloud,
            onAdd = {
                vm.addCloudClusters { count ->
                    cloudOpen = false
                    app.notify(resources.getQuantityString(R.plurals.clusters_added, count, count))
                }
            },
            onReadFile = vm::readText,
            onDismiss = {
                cloudOpen = false
                vm.resetCloud()
            },
        )
    }

    credentialTarget?.let { profile ->
        CloudCredentialDialog(
            profile = profile,
            othersWaiting = remember(profile.id, profiles) { vm.waitingForSameCredential(profile).size },
            state = credentialState,
            onSave = { entered, alsoOthers ->
                vm.saveCloudCredential(profile, entered, alsoOthers) { count ->
                    credentialTarget = null
                    app.notify(resources.getQuantityString(R.plurals.cloud_credential_saved, count, count))
                }
            },
            onReadFile = vm::readText,
            onDismiss = {
                credentialTarget = null
                vm.resetCredential()
            },
        )
    }

    if (importOpen) {
        ImportSheet(
            state = importState,
            onPaste = { text -> vm.importText(text, null) },
            onPickFile = {
                filePicker.launch(
                    arrayOf(
                        "text/yaml",
                        "application/x-yaml",
                        "application/yaml",
                        "text/plain",
                        "*/*",
                    ),
                )
            },
            onToggle = vm::toggleCandidate,
            onSelectAll = { vm.setAllCandidates(true) },
            onSelectNone = { vm.setAllCandidates(false) },
            onConfirm = {
                vm.confirmImport { count ->
                    app.notify(resources.getQuantityString(R.plurals.clusters_added, count, count))
                    importOpen = false
                }
            },
            onDismiss = {
                importOpen = false
                vm.resetImport()
            },
        )
    }

    if (manualOpen) {
        var saveError by remember { mutableStateOf<String?>(null) }
        ManualClusterDialog(
            error = saveError,
            onDismiss = { manualOpen = false },
            onSave = { profile ->
                saveError = null
                vm.addManual(profile, onFailed = { saveError = it }) {
                    manualOpen = false
                    app.notify(resources.getQuantityString(R.plurals.clusters_added, 1, 1))
                }
            },
        )
    }

    pendingDelete?.let { profile ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.clusters_delete_title, profile.name)) },
            text = { Text(stringResource(R.string.clusters_delete_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.delete(profile)
                        pendingDelete = null
                    },
                ) {
                    Text(
                        text = stringResource(R.string.action_remove_cluster),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }

    namespaceTarget?.let { profile ->
        NamespaceDialog(
            profile = profile,
            onDismiss = { namespaceTarget = null },
            onSave = { namespace ->
                vm.updateNamespace(profile, namespace)
                namespaceTarget = null
            },
        )
    }

    actionSheetTarget?.let { profile ->
        ModalBottomSheet(
            onDismissRequest = { actionSheetTarget = null },
            sheetState = rememberModalBottomSheetState(),
        ) {
            Column(Modifier.padding(bottom = Spacing.SheetPadding)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = Spacing.SheetPadding, vertical = Spacing.ItemGap),
                ) {
                    IconTile(icon = Icons.Outlined.Dns, tone = ResourceHealth.Tone.NEUTRAL)
                    Spacer(Modifier.size(Spacing.ChipPadding))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = profile.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        SecondaryText(profile.endpointLabel(), maxLines = 1)
                    }
                }
                Spacer(Modifier.size(Spacing.ItemGap))
                SheetRow(stringResource(R.string.action_connect), Icons.Filled.Dns) {
                    actionSheetTarget = null
                    connect(profile)
                }
                if (!profile.needsCloudSecret) {
                    SheetRow(stringResource(R.string.action_set_active), Icons.Filled.Star) {
                        actionSheetTarget = null
                        vm.setActive(profile)
                    }
                }
                profile.cloud?.let { cloud ->
                    SheetRow(
                        label = stringResource(
                            if (cloud.hasSecret) R.string.cloud_update_credential else R.string.cloud_add_credential,
                        ),
                        icon = Icons.Filled.Key,
                        subtitle = cloud.provider.label,
                    ) {
                        actionSheetTarget = null
                        credentialTarget = profile
                    }
                }
                SheetRow(
                    label = stringResource(R.string.action_edit_namespace),
                    icon = Icons.Filled.Edit,
                    subtitle = profile.displayNamespace,
                ) {
                    actionSheetTarget = null
                    namespaceTarget = profile
                }
                SheetRow(stringResource(R.string.action_duplicate), Icons.Filled.ContentCopy) {
                    actionSheetTarget = null
                    vm.duplicate(profile)
                }
                SheetRow(
                    label = stringResource(R.string.action_remove_cluster),
                    icon = Icons.Filled.Delete,
                    destructive = true,
                    onClick = {
                        actionSheetTarget = null
                        pendingDelete = profile
                    },
                )
            }
        }
    }
}

@Composable
private fun SheetRow(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    subtitle: String? = null,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = {
            Text(
                text = label,
                color = if (destructive) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified,
            )
        },
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/* -------------------------------------------------------------------------------------------- */
/* Rows                                                                                          */
/* -------------------------------------------------------------------------------------------- */

@Composable
private fun ClusterRow(
    profile: ClusterProfile,
    nameSuffix: String?,
    isActive: Boolean,
    isConnecting: Boolean,
    error: UiError?,
    onConnect: () -> Unit,
    onMore: () -> Unit,
) {
    val tone = when {
        isConnecting -> ResourceHealth.Tone.PROGRESS
        isActive -> ResourceHealth.Tone.OK
        error != null -> ResourceHealth.Tone.BAD
        else -> ResourceHealth.Tone.NEUTRAL
    }
    RowCard(
        onClick = onConnect,
        onLongClick = onMore,
        enabled = !isConnecting,
        highlighted = isActive,
    ) {
        Column(Modifier.padding(start = Spacing.CardPadding, top = Spacing.ChipPadding, bottom = Spacing.CardPadding)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The tile carries the state at a glance; the chip below spells it out, so
                // "did my tap do anything?" never depends on colour alone.
                Box(contentAlignment = Alignment.Center) {
                    IconTile(icon = Icons.Outlined.Dns, tone = tone)
                    if (isConnecting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(40.dp),
                            strokeWidth = 2.dp,
                            color = toneColors(tone).content,
                        )
                    }
                }
                Spacer(Modifier.size(Spacing.ChipPadding))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = profile.name,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (nameSuffix != null) {
                            Spacer(Modifier.size(Spacing.ItemGap))
                            Text(
                                text = nameSuffix,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                    Spacer(Modifier.size(2.dp))
                    Text(
                        text = profile.endpointLabel(),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // The dots and a long press open the same sheet, so there is one list of actions.
                IconButton(onClick = onMore) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.action_more),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.size(Spacing.ChipPadding))
            // Wraps: with a state, a sign-in and two cautions the chips do not fit one line.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Spacing.ItemGap),
                verticalArrangement = Arrangement.spacedBy(Spacing.ItemGap),
                modifier = Modifier.padding(end = Spacing.CardPadding),
            ) {
                InfoChip(
                    label = when {
                        isConnecting -> stringResource(R.string.clusters_state_connecting)
                        isActive -> stringResource(R.string.clusters_state_connected)
                        error != null -> stringResource(R.string.clusters_state_failed)
                        else -> stringResource(R.string.clusters_state_idle)
                    },
                    tone = tone,
                )
                InfoChip(profile.cloud?.provider?.shortLabel ?: profile.authKind.shortLabel)
                if (profile.needsCloudSecret) {
                    InfoChip(
                        label = stringResource(R.string.cloud_needs_credential),
                        tone = ResourceHealth.Tone.WARN,
                    )
                }
                if (profile.insecureSkipTlsVerify) {
                    InfoChip(
                        label = stringResource(R.string.settings_tls_insecure),
                        tone = ResourceHealth.Tone.WARN,
                    )
                }
                // A sign-in program KubeDeck stands in for is not a caution; one it cannot is.
                if (profile.cloud == null && (profile.execCommand != null || profile.authProvider != null)) {
                    InfoChip(
                        label = stringResource(R.string.label_warnings),
                        tone = ResourceHealth.Tone.WARN,
                    )
                }
            }
            if (error != null) {
                Spacer(Modifier.size(Spacing.ChipPadding))
                InlineBanner(
                    title = stringResource(error.titleRes),
                    message = error.message,
                    actionLabel = stringResource(R.string.action_retry_connect),
                    onAction = onConnect,
                    modifier = Modifier.padding(end = Spacing.CardPadding),
                )
            }
        }
    }
}

/**
 * `host:port · namespace` — the two facts that actually distinguish one cluster from another.
 * The scheme is dropped because every kubeconfig endpoint is https in practice, and the port is
 * kept because 6443 vs 443 (or a NodePort) is often the difference between two entries.
 */
private fun ClusterProfile.endpointLabel(): String = "$hostPort · $displayNamespace"


/* -------------------------------------------------------------------------------------------- */
/* Import                                                                                        */
/* -------------------------------------------------------------------------------------------- */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImportSheet(
    state: ImportState,
    onPaste: (String) -> Unit,
    onPickFile: () -> Unit,
    onToggle: (String) -> Unit,
    onSelectAll: () -> Unit,
    onSelectNone: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.SheetPadding)
                .padding(bottom = 32.dp),
        ) {
            Text(
                text = stringResource(R.string.clusters_import_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.size(Spacing.TightGap))
            SecondaryText(stringResource(R.string.clusters_import_body))
            Spacer(Modifier.size(Spacing.ChipPadding))
            FilledTonalButton(onClick = onPickFile, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.FileOpen, contentDescription = null)
                Spacer(Modifier.size(Spacing.ItemGap))
                Text(stringResource(R.string.clusters_import_file))
            }
            Spacer(Modifier.size(Spacing.ChipPadding))
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.clusters_import_hint)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 6,
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                shape = KubeShapes.Field,
                colors = softFieldColors(),
            )
            Spacer(Modifier.size(Spacing.ItemGap))
            Button(
                onClick = { onPaste(text) },
                enabled = text.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.clusters_import_parse))
            }

            when (state) {
                ImportState.Parsing -> {
                    Spacer(Modifier.size(Spacing.ContentInset))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(Spacing.ChipPadding))
                        Text(stringResource(R.string.state_loading))
                    }
                }

                is ImportState.Error -> {
                    Spacer(Modifier.size(Spacing.ContentInset))
                    ErrorState(error = state.error)
                }

                is ImportState.Ready -> {
                    Spacer(Modifier.size(Spacing.ContentInset))
                    if (state.candidates.isEmpty()) {
                        Text(
                            text = stringResource(R.string.clusters_import_failed),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.size(Spacing.ItemGap))
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(R.string.clusters_import_select),
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onSelectAll) { Text(stringResource(R.string.action_select_all)) }
                            TextButton(onClick = onSelectNone) { Text(stringResource(R.string.action_none)) }
                        }
                        SecondaryText(stringResource(R.string.clusters_select_contexts))
                        state.candidates.forEach { candidate ->
                            ListItem(
                                headlineContent = { Text(candidate.profile.name) },
                                supportingContent = {
                                    SecondaryText(
                                        listOf(
                                            candidate.profile.server,
                                            candidate.profile.displayNamespace,
                                            candidate.profile.authKind.label,
                                        ).joinToString(" · "),
                                    )
                                },
                                leadingContent = {
                                    Checkbox(
                                        checked = candidate.selected,
                                        onCheckedChange = { onToggle(candidate.profile.id) },
                                    )
                                },
                                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                                modifier = Modifier
                                    .clip(KubeShapes.Field)
                                    .clickable { onToggle(candidate.profile.id) },
                            )
                        }
                    }

                    if (state.warnings.isNotEmpty()) {
                        Spacer(Modifier.size(Spacing.ChipPadding))
                        Text(
                            text = stringResource(R.string.label_warnings),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        state.warnings.forEach { warning ->
                            // The sheet already insets its content; a second inset here would
                            // leave the notes hanging to the right of everything else.
                            Row(
                                Modifier.padding(vertical = Spacing.RowVertical),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text("• ", color = MaterialTheme.colorScheme.error)
                                Text(
                                    text = warning,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }

                    if (state.candidates.isNotEmpty()) {
                        Spacer(Modifier.size(Spacing.ContentInset))
                        val selectedCount = state.candidates.count { it.selected }
                        Button(
                            onClick = onConfirm,
                            enabled = selectedCount > 0,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(pluralStringResource(R.plurals.clusters_add_count, selectedCount, selectedCount))
                        }
                    }
                }

                ImportState.Idle -> Unit
            }
        }
    }
}

/* -------------------------------------------------------------------------------------------- */
/* Manual entry                                                                                  */
/* -------------------------------------------------------------------------------------------- */

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ManualClusterDialog(
    error: String?,
    onDismiss: () -> Unit,
    onSave: (ClusterProfile) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var server by remember { mutableStateOf("") }
    var namespace by remember { mutableStateOf("default") }
    var authKind by remember { mutableStateOf(AuthKind.TOKEN) }
    var token by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var cert by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var ca by remember { mutableStateOf("") }
    var insecure by remember { mutableStateOf(false) }

    // "Required" is said once a field was visited and left empty, not on a form nobody touched.
    var nameTouched by remember { mutableStateOf(false) }
    var serverTouched by remember { mutableStateOf(false) }

    val valid = name.isNotBlank() && server.isNotBlank()

    fun build(): ClusterProfile = ClusterProfile(
        id = UUID.randomUUID().toString(),
        name = name.trim(),
        server = server.trim(),
        namespace = namespace.trim().takeIf { it.isNotBlank() },
        token = token.trim().takeIf { it.isNotBlank() },
        username = username.trim().takeIf { it.isNotBlank() },
        password = password.takeIf { it.isNotBlank() },
        clientCertPem = cert.trim().takeIf { it.isNotBlank() },
        clientKeyPem = key.trim().takeIf { it.isNotBlank() },
        caCertPem = ca.trim().takeIf { it.isNotBlank() },
        insecureSkipTlsVerify = insecure,
        source = ClusterProfile.SOURCE_MANUAL,
        createdAt = System.currentTimeMillis(),
    )

    FullScreenForm(
        title = stringResource(R.string.clusters_add_title),
        secure = true,
        onDismiss = onDismiss,
        actions = {
            TextButton(onClick = { onSave(build()) }, enabled = valid) {
                Text(stringResource(R.string.action_save))
            }
        },
    ) {
                    if (error != null) {
                        InlineBanner(title = stringResource(R.string.clusters_save_failed), message = error)
                        Spacer(Modifier.size(Spacing.ChipPadding))
                    }
                    TextFieldRow(
                        value = name,
                        onValueChange = {
                            name = it
                            nameTouched = true
                        },
                        label = stringResource(R.string.clusters_field_name),
                        isError = nameTouched && name.isBlank(),
                    )
                    Spacer(Modifier.size(Spacing.ItemGap))
                    TextFieldRow(
                        value = server,
                        onValueChange = {
                            server = it
                            serverTouched = true
                        },
                        label = stringResource(R.string.clusters_field_server),
                        keyboardType = KeyboardType.Uri,
                        placeholder = "https://10.0.0.1:6443",
                        isError = serverTouched && server.isBlank(),
                    )
                    if ((nameTouched && name.isBlank()) || (serverTouched && server.isBlank())) {
                        Spacer(Modifier.size(Spacing.TightGap))
                        Text(
                            text = stringResource(R.string.clusters_invalid),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.size(Spacing.ItemGap))
                    TextFieldRow(
                        value = namespace,
                        onValueChange = { namespace = it },
                        label = stringResource(R.string.clusters_field_namespace),
                    )

                    Spacer(Modifier.size(Spacing.SectionGap))
                    Text(
                        text = stringResource(R.string.clusters_section_auth),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.size(Spacing.ItemGap))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.ItemGap),
                        verticalArrangement = Arrangement.spacedBy(Spacing.ItemGap),
                    ) {
                        // A managed cluster is added through its provider, not typed in here.
                        AuthKind.entries.filter { it != AuthKind.CLOUD }.forEach { kind ->
                            FilterChip(
                                selected = authKind == kind,
                                onClick = { authKind = kind },
                                label = { Text(authKindLabel(kind)) },
                                shape = KubeShapes.Pill,
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.primary,
                                ),
                            )
                        }
                    }

                    Spacer(Modifier.size(Spacing.ItemGap))
                    when (authKind) {
                        AuthKind.TOKEN -> OutlinedTextField(
                            value = token,
                            onValueChange = { token = it },
                            label = { Text(stringResource(R.string.clusters_field_token)) },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                            shape = KubeShapes.Field,
                            colors = softFieldColors(),
                        )

                        AuthKind.BASIC -> {
                            TextFieldRow(username, { username = it }, stringResource(R.string.clusters_field_username))
                            Spacer(Modifier.size(Spacing.ItemGap))
                            SecretField(password, { password = it }, stringResource(R.string.clusters_field_password))
                        }

                        AuthKind.CLIENT_CERT -> {
                            PemField(cert, { cert = it }, stringResource(R.string.clusters_field_cert))
                            Spacer(Modifier.size(Spacing.ItemGap))
                            PemField(key, { key = it }, stringResource(R.string.clusters_field_key))
                        }

                        AuthKind.NONE, AuthKind.CLOUD -> Unit
                    }

                    Spacer(Modifier.size(Spacing.SectionGap))
                    SectionCard {
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.clusters_insecure)) },
                            trailingContent = {
                                Switch(checked = insecure, onCheckedChange = { insecure = it })
                            },
                            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                            modifier = Modifier.clickable { insecure = !insecure },
                        )
                    }

                    Spacer(Modifier.size(Spacing.ItemGap))
                    PemField(ca, { ca = it }, stringResource(R.string.clusters_field_ca))
    }
}

@Composable
private fun authKindLabel(kind: AuthKind): String = when (kind) {
    AuthKind.CLIENT_CERT -> stringResource(R.string.clusters_auth_client_cert)
    AuthKind.TOKEN -> stringResource(R.string.clusters_auth_token)
    AuthKind.BASIC -> stringResource(R.string.clusters_auth_basic)
    AuthKind.NONE, AuthKind.CLOUD -> kind.label
}

@Composable
private fun PemField(value: String, onValueChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        minLines = 3,
        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
        shape = KubeShapes.Field,
        colors = softFieldColors(),
    )
}

/* -------------------------------------------------------------------------------------------- */
/* Namespace edit                                                                                */
/* -------------------------------------------------------------------------------------------- */

@Composable
private fun NamespaceDialog(
    profile: ClusterProfile,
    onDismiss: () -> Unit,
    onSave: (String?) -> Unit,
) {
    var value by remember { mutableStateOf(profile.namespace.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.clusters_namespace_title)) },
        text = {
            Column {
                Text(stringResource(R.string.clusters_namespace_body, profile.name))
                Spacer(Modifier.size(Spacing.ChipPadding))
                TextFieldRow(value, { value = it }, stringResource(R.string.label_namespace))
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(value.trim().takeIf { it.isNotBlank() }) }) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
