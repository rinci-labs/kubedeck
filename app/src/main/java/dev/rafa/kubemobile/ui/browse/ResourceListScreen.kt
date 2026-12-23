package dev.rafa.kubemobile.ui.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import dev.rafa.kubemobile.R
import dev.rafa.kubemobile.k8s.ApiResource
import dev.rafa.kubemobile.k8s.ResourceUsage
import dev.rafa.kubemobile.ops.ResourceHealth
import dev.rafa.kubemobile.ui.ALL_NAMESPACES
import dev.rafa.kubemobile.ui.AppViewModel
import dev.rafa.kubemobile.ui.KubeShapes
import dev.rafa.kubemobile.ui.ListBottomPadding
import dev.rafa.kubemobile.ui.ListBottomPaddingWithFab
import dev.rafa.kubemobile.ui.NO_NAMESPACE
import dev.rafa.kubemobile.ui.Routes
import dev.rafa.kubemobile.ui.SessionState
import dev.rafa.kubemobile.ui.Spacing
import dev.rafa.kubemobile.ui.UiError
import dev.rafa.kubemobile.ui.cardGutter
import dev.rafa.kubemobile.ui.components.ActionSheet
import dev.rafa.kubemobile.ui.components.BottomBarScreen
import dev.rafa.kubemobile.ui.components.ConfirmDeleteDialog
import dev.rafa.kubemobile.ui.components.ConnectionGate
import dev.rafa.kubemobile.ui.components.DetailTopBar
import dev.rafa.kubemobile.ui.components.EmptyState
import dev.rafa.kubemobile.ui.components.ErrorState
import dev.rafa.kubemobile.ui.components.HealthChip
import dev.rafa.kubemobile.ui.components.InlineBanner
import dev.rafa.kubemobile.ui.components.LoadingState
import dev.rafa.kubemobile.ui.components.MenuAction
import dev.rafa.kubemobile.ui.components.NamespaceChip
import dev.rafa.kubemobile.ui.components.NamespaceSheet
import dev.rafa.kubemobile.ui.components.RowCard
import dev.rafa.kubemobile.ui.components.SearchField
import dev.rafa.kubemobile.ui.components.SecondaryText
import dev.rafa.kubemobile.ui.components.softFieldColors
import dev.rafa.kubemobile.ui.humanAge
import dev.rafa.kubemobile.ui.namespaceLabel
import dev.rafa.kubemobile.ui.navigateToTop
import dev.rafa.kubemobile.ui.parseResourceKey
import dev.rafa.kubemobile.ui.screenViewModel
import dev.rafa.kubemobile.ui.shortMessage
import dev.rafa.kubemobile.ui.toneColors
import dev.rafa.kubemobile.ui.usageLabel

/** Kinds whose rows offer a scale action, and the confirm dialog that goes with it. */
private val SCALABLE = setOf("Deployment", "StatefulSet", "ReplicaSet", "ReplicationController")

/** Kinds that support an in-place rollout restart. */
private val RESTARTABLE = setOf("Deployment", "StatefulSet", "DaemonSet")

/** Deleting these requires typing the object name. */
private val TYPED_CONFIRM = setOf("Secret", "PersistentVolumeClaim", "Namespace", "PersistentVolume")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResourceListScreen(
    app: AppViewModel,
    navController: NavController,
    resourceKey: String,
) {
    val ref = remember(resourceKey) { parseResourceKey(resourceKey) }
    if (ref == null) {
        ErrorState(
            error = UiError(
                R.string.error_generic_title,
                "Unrecognised resource key \"$resourceKey\"",
                null,
            ),
        )
        return
    }

    val vm = screenViewModel(app) { a, handle -> ResourceListViewModel(a, handle) }
    val state by vm.state.collectAsStateWithLifecycle()
    val namespace by vm.namespace.collectAsStateWithLifecycle()
    val search by vm.search.collectAsStateWithLifecycle()
    val selector by vm.selector.collectAsStateWithLifecycle()
    val createYaml by vm.createYaml.collectAsStateWithLifecycle()
    val namespaces by app.namespaces.collectAsStateWithLifecycle()
    val sessionState by app.sessionState.collectAsStateWithLifecycle()
    val connected = sessionState is SessionState.Ready

    var namespaceSheet by remember { mutableStateOf(false) }
    var selectorOpen by remember { mutableStateOf(false) }
    var createOpen by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<ResourceRow?>(null) }
    var pendingScale by remember { mutableStateOf<ResourceRow?>(null) }
    var restartTarget by remember { mutableStateOf<ResourceRow?>(null) }
    var overflowTarget by remember { mutableStateOf<ResourceRow?>(null) }

    val resource = state.resource ?: ref.resolve(app.catalog)
    val resourceLabel = resource?.kind ?: ref.kind
    val namespaced = resource?.namespaced == true
    val canCreate = connected && resource?.supports("create") == true

    // Keyed on the session as well as the route: the list loads when a connection arrives after
    // the screen (a restored app), and `start` starts over when the cluster behind it changed.
    LaunchedEffect(ref.key, sessionState) {
        if (connected) vm.start(ref)
    }

    BottomBarScreen(
        topBar = {
            DetailTopBar(
                title = resourceLabel,
                onBack = { navController.popBackStack() },
                actions = {
                    IconButton(onClick = { selectorOpen = !selectorOpen }) {
                        Icon(
                            imageVector = Icons.Filled.FilterList,
                            contentDescription = stringResource(R.string.label_selector),
                            tint = if (selector.isNotBlank()) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    IconButton(onClick = { vm.refresh() }) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.action_refresh),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            if (canCreate) {
                ExtendedFloatingActionButton(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    onClick = {
                        vm.createTemplate()
                        createError = null
                        createOpen = true
                    },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text(stringResource(R.string.action_create)) },
                )
            }
        },
    ) { padding ->
        // Why there is no data comes before any claim about the data: without a session an empty
        // row list means "not connected", never "no objects".
        if (!connected) {
            Box(Modifier.padding(padding).fillMaxSize()) {
                ConnectionGate(
                    state = sessionState,
                    onRetry = { app.connectInBackground(it) },
                    onGoToClusters = { navController.navigateToTop(Routes.CLUSTERS) },
                )
            }
        } else Column(Modifier.padding(padding).fillMaxSize()) {
            // Scope and count, spelled out where they can breathe: the reader always knows which
            // namespace the rows belong to and how many there are.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = Spacing.ScreenPadding,
                        end = Spacing.ScreenPadding,
                        top = Spacing.TopBarToContent,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (namespaced) {
                    // Bounded by what the count leaves, so a long namespace ends in an ellipsis
                    // instead of pushing the count off the row.
                    NamespaceChip(
                        label = namespaceLabel(namespace),
                        onClick = { namespaceSheet = true },
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.size(Spacing.ItemGap))
                }
                SecondaryText(
                    text = listOfNotNull(
                        if (namespaced) null else stringResource(R.string.label_cluster_scoped),
                        // When a name filter is active the header reports the visible subset, so
                        // the count always describes what is actually on screen.
                        when {
                            search.isNotBlank() && state.rows.size != state.total ->
                                stringResource(R.string.list_scope_count, state.rows.size, state.total)

                            state.total > 0 ->
                                pluralStringResource(R.plurals.list_object_count, state.total, state.total)

                            else -> null
                        },
                        // Nothing more is on its way: one page is read, and this says so.
                        if (state.truncated) {
                            stringResource(R.string.list_truncated, ResourceListViewModel.PAGE_LIMIT)
                        } else {
                            null
                        },
                    ).joinToString(" · "),
                    maxLines = 1,
                )
            }
            SearchField(
                value = search,
                onValueChange = vm::setSearch,
                placeholder = stringResource(R.string.list_search_hint),
                modifier = Modifier.padding(
                    horizontal = Spacing.ScreenPadding,
                    vertical = Spacing.ItemGap,
                ),
            )

            if (selectorOpen) {
                OutlinedTextField(
                    value = selector,
                    onValueChange = vm::setSelector,
                    label = { Text(stringResource(R.string.label_selector)) },
                    placeholder = { Text(stringResource(R.string.list_selector_hint)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.ScreenPadding),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    shape = KubeShapes.Field,
                    colors = softFieldColors(),
                    trailingIcon = {
                        IconButton(onClick = vm::refresh) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.action_apply),
                            )
                        }
                    },
                )
            }

            if (state.partial) {
                ListNotice(
                    text = stringResource(R.string.list_partial),
                    tone = ResourceHealth.Tone.PROGRESS,
                )
            }
            val metricsError = state.metricsError
            if (resource?.kind == "Pod" && metricsError != null) {
                ListNotice(
                    text = stringResource(R.string.metrics_request_failed, metricsError.message),
                    tone = ResourceHealth.Tone.BAD,
                )
            }
            // A refresh that failed keeps the rows of the last good read. Without this the user
            // would go on reading them as current.
            val error = state.error
            if (error != null && state.rows.isNotEmpty()) {
                InlineBanner(
                    title = stringResource(R.string.state_refresh_failed),
                    message = error.message,
                    actionLabel = stringResource(R.string.action_retry),
                    onAction = vm::retry,
                    modifier = Modifier.cardGutter(),
                )
            }

            when {
                state.loading -> LoadingState(label = stringResource(R.string.state_loading))

                error != null && state.rows.isEmpty() -> ErrorState(
                    error = error,
                    onRetry = vm::retry,
                )

                state.rows.isEmpty() -> EmptyState(
                    // Says which of the two reasons applies, and offers the matching escape hatch.
                    title = if (search.isNotBlank()) {
                        stringResource(R.string.state_no_matches)
                    } else {
                        stringResource(R.string.list_empty_title)
                    },
                    body = if (search.isNotBlank()) {
                        stringResource(R.string.list_no_matches_body, search)
                    } else {
                        stringResource(R.string.list_empty_body)
                    },
                    actionLabel = if (search.isNotBlank()) {
                        stringResource(R.string.action_clear)
                    } else if (namespaced && !vm.isAllNamespaces()) {
                        stringResource(R.string.list_scope_all)
                    } else {
                        null
                    },
                    onAction = if (search.isNotBlank()) {
                        { vm.setSearch("") }
                    } else if (namespaced && !vm.isAllNamespaces()) {
                        { vm.setNamespace(ALL_NAMESPACES) }
                    } else {
                        null
                    },
                )

                else -> PullToRefreshBox(
                    isRefreshing = state.refreshing,
                    onRefresh = vm::refresh,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    LazyColumn(
                        contentPadding = PaddingValues(
                            top = Spacing.TightGap,
                            bottom = if (canCreate) ListBottomPaddingWithFab else ListBottomPadding,
                        ),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(state.rows, key = { it.uid }) { row ->
                            ResourceListRow(
                                row = row,
                                showNamespace = vm.isAllNamespaces() || !namespaced,
                                usage = state.metrics["${row.namespace}/${row.name}"],
                                onClick = {
                                    navController.navigate(
                                        Routes.objectDetail(ref.key, row.namespace ?: NO_NAMESPACE, row.name),
                                    )
                                },
                                onMore = { overflowTarget = row },
                            )
                        }
                    }
                }
            }
        }
    }

    if (namespaceSheet) {
        NamespaceSheet(
            namespaces = namespaces,
            selected = setOfNotNull(namespace?.takeUnless { it == ALL_NAMESPACES }),
            onSelectionChange = { chosen ->
                vm.setNamespace(chosen.firstOrNull() ?: ALL_NAMESPACES)
                namespaceSheet = false
            },
            onDismiss = { namespaceSheet = false },
            defaultNamespace = app.activeProfile?.namespace,
        )
    }

    pendingDelete?.let { row ->
        ConfirmDeleteDialog(
            name = row.name,
            requireTyping = resourceLabel in TYPED_CONFIRM,
            title = stringResource(R.string.list_delete_title, row.name),
            body = stringResource(R.string.list_delete_body),
            onConfirm = {
                pendingDelete = null
                vm.delete(row) { name ->
                    app.notify(app.getApplication<android.app.Application>().getString(R.string.list_deleted, name))
                }
            },
            onDismiss = { pendingDelete = null },
        )
    }

    pendingScale?.let { row ->
        ScaleDialog(
            name = row.name,
            current = row.replicas ?: 1,
            onDismiss = { pendingScale = null },
            onConfirm = { replicas ->
                pendingScale = null
                vm.scale(row, replicas) {
                    app.notify(
                        app.getApplication<android.app.Application>()
                            .getString(R.string.list_scaled, row.name, replicas),
                    )
                }
            },
        )
    }

    restartTarget?.let { row ->
        AlertDialog(
            onDismissRequest = { restartTarget = null },
            title = { Text(stringResource(R.string.action_restart_rollout)) },
            text = { Text(stringResource(R.string.list_restart_body, row.name)) },
            confirmButton = {
                TextButton(onClick = {
                    val target = row
                    restartTarget = null
                    vm.rolloutRestart(target) { name ->
                        app.notify(
                            app.getApplication<android.app.Application>()
                                .getString(R.string.list_restart_done, name),
                        )
                    }
                }) { Text(stringResource(R.string.action_restart_rollout)) }
            },
            dismissButton = {
                TextButton(onClick = { restartTarget = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }

    overflowTarget?.let { row ->
        ActionSheet(
            title = row.name,
            subtitle = listOfNotNull(resourceLabel, row.namespace).joinToString(" · "),
            actions = rowActions(
                kind = resourceLabel,
                resource = resource,
                onOpen = {
                    navController.navigate(
                        Routes.objectDetail(ref.key, row.namespace ?: NO_NAMESPACE, row.name),
                    )
                },
                onScale = { pendingScale = row },
                onRestart = { restartTarget = row },
                onDelete = { pendingDelete = row },
            ),
            onDismiss = { overflowTarget = null },
        )
    }

    if (createOpen) {
        CreateDialog(
            kind = resourceLabel,
            yaml = createYaml,
            error = createError,
            onYamlChange = vm::setCreateYaml,
            onDismiss = {
                createOpen = false
                createError = null
                vm.setCreateYaml("")
            },
            onSubmit = {
                createError = null
                vm.submitCreate(
                    onCreated = { name ->
                        createOpen = false
                        app.notify(
                            app.getApplication<android.app.Application>()
                                .getString(R.string.list_created, name),
                        )
                    },
                    // Shown inside the dialog: the app's snackbar is behind this full-screen
                    // window, where a refusal from the API server would go unseen.
                    onError = { failure -> createError = failure.shortMessage() },
                )
            },
        )
    }
}

/* -------------------------------------------------------------------------------------------- */
/* Rows                                                                                          */
/* -------------------------------------------------------------------------------------------- */

/**
 * The workload row, as one rounded card. The name has the whole width beside the menu button and
 * may take two lines, because the end of a pod name is the part that tells two pods apart. Below it
 * the health pill leads `scope · readiness · age [· usage]`; when the two do not fit side by side
 * the text moves to its own line instead of being cut. The pill is the only place rollout progress
 * is drawn. Tap opens the object; the three dots and a long press open the same action sheet.
 */
@Composable
private fun ResourceListRow(
    row: ResourceRow,
    showNamespace: Boolean,
    usage: ResourceUsage?,
    onClick: () -> Unit,
    onMore: () -> Unit,
) {
    val usageText = remember(usage) { usage?.let { usageLabel(it.cpuMillis, it.memoryBytes) } }
    val facts = buildList {
        if (showNamespace) row.namespace?.let { add(it) }
        // `Status.health` already folds readiness and restarts into its detail line.
        row.health.detail?.let { add(it) }
        humanAge(row.createdAt)?.let { add(it) }
        // Usage last, so a narrow screen truncates the metric rather than readiness.
        usageText?.let { add(it) }
    }.joinToString(" · ")
    RowCard(onClick = onClick, onLongClick = onMore) {
        ListItem(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = Spacing.TightGap),
            // Transparent so the card's raised surface shows through.
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = {
                Text(
                    text = row.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                FlowRow(
                    modifier = Modifier.padding(top = Spacing.TightGap),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.ItemGap),
                    verticalArrangement = Arrangement.spacedBy(Spacing.TightGap),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    HealthChip(row.health)
                    if (facts.isNotEmpty()) {
                        // Two lines only when there is a usage segment to fit, so plain rows stay
                        // compact and the metric is never the part that gets ellipsised away.
                        SecondaryText(text = facts, maxLines = if (usageText != null) 2 else 1)
                    }
                }
            },
            trailingContent = {
                IconButton(onClick = onMore) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.action_more),
                    )
                }
            },
        )
    }
}

/** A soft rounded notice above the list (partial results, metrics failure), tinted by tone. */
@Composable
private fun ListNotice(text: String, tone: ResourceHealth.Tone) {
    val colors = toneColors(tone)
    Surface(
        shape = KubeShapes.Field,
        color = colors.container,
        contentColor = colors.content,
        modifier = Modifier
            .fillMaxWidth()
            .cardGutter(),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = Spacing.ChipPadding, vertical = Spacing.ItemGap),
        )
    }
}

/** What can be done to one row, limited to what its kind supports and the API allows. */
@Composable
private fun rowActions(
    kind: String,
    resource: ApiResource?,
    onOpen: () -> Unit,
    onScale: () -> Unit,
    onRestart: () -> Unit,
    onDelete: () -> Unit,
): List<MenuAction> = buildList {
    if (resource?.supports("get") == true) {
        add(MenuAction(stringResource(R.string.label_summary), onOpen, leadingIcon = Icons.Outlined.Info))
    }
    if (kind in SCALABLE && resource?.supports("update") == true) {
        add(MenuAction(stringResource(R.string.action_scale), onScale, leadingIcon = Icons.Filled.Tune))
    }
    if (kind in RESTARTABLE && resource?.supports("patch") == true) {
        add(
            MenuAction(
                stringResource(R.string.action_restart_rollout),
                onRestart,
                leadingIcon = Icons.Filled.Refresh,
            ),
        )
    }
    if (resource?.supports("delete") == true) {
        add(
            MenuAction(
                stringResource(R.string.action_delete),
                onDelete,
                destructive = true,
                leadingIcon = Icons.Filled.Delete,
            ),
        )
    }
}

/* -------------------------------------------------------------------------------------------- */
/* Dialogs                                                                                       */
/* -------------------------------------------------------------------------------------------- */

@Composable
private fun ScaleDialog(
    name: String,
    current: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var value by remember { mutableStateOf(current.coerceAtLeast(1).toString()) }
    val parsed = value.toIntOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.list_scale_title, name)) },
        text = {
            Column {
                Text(stringResource(R.string.detail_scale_current, current))
                Spacer(Modifier.size(Spacing.ChipPadding))
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it.filter(Char::isDigit).take(5) },
                    label = { Text(stringResource(R.string.list_scale_body)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = KubeShapes.Field,
                    colors = softFieldColors(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { parsed?.let(onConfirm) }, enabled = parsed != null && parsed >= 0) {
                Text(stringResource(R.string.action_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/**
 * The full-screen YAML editor for a new object. A refusal ([error]) is shown above the editor: this
 * dialog is its own window over the app, so nothing the app shows behind it can be seen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateDialog(
    kind: String,
    yaml: String,
    error: String?,
    onYamlChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSubmit: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(stringResource(R.string.list_create_title, kind)) },
                        navigationIcon = {
                            IconButton(onClick = onDismiss) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.action_cancel),
                                )
                            }
                        },
                        actions = {
                            TextButton(onClick = onSubmit, enabled = yaml.isNotBlank()) {
                                Text(stringResource(R.string.action_create))
                            }
                        },
                    )
                },
            ) { padding ->
                Column(
                    Modifier
                        .padding(padding)
                        .fillMaxSize()
                        .padding(Spacing.CardPadding),
                ) {
                    if (error != null) {
                        InlineBanner(
                            title = stringResource(R.string.list_create_failed),
                            message = error,
                        )
                        Spacer(Modifier.size(Spacing.ItemGap))
                    }
                    OutlinedTextField(
                        value = yaml,
                        onValueChange = onYamlChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                        label = { Text(stringResource(R.string.label_yaml)) },
                        shape = KubeShapes.Field,
                        colors = softFieldColors(),
                    )
                }
            }
        }
    }
}
