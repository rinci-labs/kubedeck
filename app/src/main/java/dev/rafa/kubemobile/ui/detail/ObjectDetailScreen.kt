package dev.rafa.kubemobile.ui.detail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import dev.rafa.kubemobile.R
import dev.rafa.kubemobile.k8s.long
import dev.rafa.kubemobile.k8s.resourceName
import dev.rafa.kubemobile.k8s.ResourceUsage
import dev.rafa.kubemobile.k8s.str
import dev.rafa.kubemobile.ops.Status
import dev.rafa.kubemobile.ui.KubeShapes
import dev.rafa.kubemobile.ui.Spacing
import dev.rafa.kubemobile.ui.cardGutter
import dev.rafa.kubemobile.ui.ListBottomPadding
import dev.rafa.kubemobile.ui.AppViewModel
import dev.rafa.kubemobile.ui.NO_NAMESPACE
import dev.rafa.kubemobile.ui.Routes
import dev.rafa.kubemobile.ui.SessionState
import dev.rafa.kubemobile.ui.components.ConfirmActionDialog
import dev.rafa.kubemobile.ui.components.ConfirmDeleteDialog
import dev.rafa.kubemobile.ui.components.ConnectionGate
import dev.rafa.kubemobile.ui.components.EmptyState
import dev.rafa.kubemobile.ui.components.ErrorState
import dev.rafa.kubemobile.ui.components.HealthChip
import dev.rafa.kubemobile.ui.components.IconTile
import dev.rafa.kubemobile.ui.components.InfoChip
import dev.rafa.kubemobile.ui.components.KeyValueRow
import dev.rafa.kubemobile.ui.components.ListDivider
import dev.rafa.kubemobile.ui.components.ListGroup
import dev.rafa.kubemobile.ui.components.LoadingState
import dev.rafa.kubemobile.ui.components.MenuAction
import dev.rafa.kubemobile.ui.components.MonoText
import dev.rafa.kubemobile.ui.components.OverflowMenu
import dev.rafa.kubemobile.ui.components.RowCard
import dev.rafa.kubemobile.ui.components.ScaleDialog
import dev.rafa.kubemobile.ui.components.TabStrip
import dev.rafa.kubemobile.ui.components.SecondaryText
import dev.rafa.kubemobile.ui.components.SectionCard
import dev.rafa.kubemobile.ui.components.SectionHeader
import dev.rafa.kubemobile.ui.components.softFieldColors
import dev.rafa.kubemobile.ui.copyToClipboard
import dev.rafa.kubemobile.ui.fullTimestamp
import dev.rafa.kubemobile.ui.formatCpu
import dev.rafa.kubemobile.ui.humanAge
import dev.rafa.kubemobile.ui.humanBytes
import dev.rafa.kubemobile.ui.navigateToTop
import dev.rafa.kubemobile.ui.parseResourceKey
import dev.rafa.kubemobile.ui.routeKey
import dev.rafa.kubemobile.ui.screenViewModel

private val SCALABLE = setOf("Deployment", "StatefulSet", "ReplicaSet", "ReplicationController")
private val RESTARTABLE = setOf("Deployment", "StatefulSet", "DaemonSet")
private val TYPED_CONFIRM = setOf("Secret", "PersistentVolumeClaim", "PersistentVolume", "Namespace")

/** How many lines of a label or annotation value show before the row is tapped. */
private const val COLLAPSED_VALUE_LINES = 3

private val YAML_FONT_SIZE = 11.sp

/** Measured once to learn the width of one monospace column of the YAML pane. */
private const val YAML_COLUMN_SAMPLE = "0000000000"

/**
 * Lines up to this long give the YAML pane one fixed width, so it does not change as lines scroll
 * in and out. A longer line, such as an embedded certificate, widens the pane only while visible.
 */
private const val YAML_STABLE_COLUMNS = 1_000

/** SectionCard is full-width by design; detail cards sit one screen gutter in with an 8 dp rhythm. */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObjectDetailScreen(
    app: AppViewModel,
    navController: NavController,
    resourceKey: String,
    namespace: String,
    name: String,
) {
    val ref = remember(resourceKey) { parseResourceKey(resourceKey) }
    if (ref == null) {
        ErrorState(
            error = dev.rafa.kubemobile.ui.UiError(
                R.string.error_generic_title,
                "Unrecognised resource key \"$resourceKey\"",
                null,
            ),
        )
        return
    }

    val vm = screenViewModel(app) { a, _ -> ObjectDetailViewModel(a) }
    val body by vm.objectBody.collectAsStateWithLifecycle()
    val yaml by vm.yaml.collectAsStateWithLifecycle()
    val yamlEditing by vm.yamlEditing.collectAsStateWithLifecycle()
    val yamlDirty by vm.yamlDirty.collectAsStateWithLifecycle()
    val yamlLoading by vm.yamlLoading.collectAsStateWithLifecycle()
    val sessionState by app.sessionState.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val events by vm.events.collectAsStateWithLifecycle()
    val eventsLoading by vm.eventsLoading.collectAsStateWithLifecycle()
    val eventsError by vm.eventsError.collectAsStateWithLifecycle()
    val containers by vm.containers.collectAsStateWithLifecycle()
    val revisions by vm.revisions.collectAsStateWithLifecycle()
    val replicaSets by vm.replicaSets.collectAsStateWithLifecycle()
    val replicaSetsLoading by vm.replicaSetsLoading.collectAsStateWithLifecycle()
    val replicaSetsError by vm.replicaSetsError.collectAsStateWithLifecycle()
    val pods by vm.pods.collectAsStateWithLifecycle()
    val podsLoading by vm.podsLoading.collectAsStateWithLifecycle()
    val podsError by vm.podsError.collectAsStateWithLifecycle()
    val jobs by vm.jobs.collectAsStateWithLifecycle()
    val jobsLoading by vm.jobsLoading.collectAsStateWithLifecycle()
    val jobsError by vm.jobsError.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val resources = LocalResources.current

    var confirmDelete by remember { mutableStateOf(false) }
    var scaleOpen by remember { mutableStateOf(false) }
    var restartOpen by remember { mutableStateOf(false) }
    var undoOpen by remember { mutableStateOf(false) }
    var syncOpen by remember { mutableStateOf(false) }
    var terminateOpen by remember { mutableStateOf(false) }
    var applyPlan by remember { mutableStateOf<kotlinx.serialization.json.JsonObject?>(null) }
    var applyError by remember { mutableStateOf<String?>(null) }
    var drainOpen by remember { mutableStateOf(false) }
    val usage by vm.usage.collectAsStateWithLifecycle()
    val usageError by vm.usageError.collectAsStateWithLifecycle()

    val objectNamespace = namespace.takeUnless { it == NO_NAMESPACE }
    // Null until a session is ready. Android can restore this screen with no connection at all.
    val clusterId = (sessionState as? SessionState.Ready)?.session?.profile?.id
    val resource = vm.resource

    // Keyed by the object's own route so each object keeps its own selection, and remembered
    // across configuration changes and process death: a rebuild resumes the tab that was open.
    var tab by rememberSaveable(ref.key, namespace, name) { mutableStateOf(DetailTab.SUMMARY) }

    // Keyed on the cluster too: the object is loaded once a session is ready, and loaded again
    // when the session that comes back belongs to another cluster.
    LaunchedEffect(ref.key, name, namespace, clusterId) {
        vm.start(ref, objectNamespace, name)
    }
    // A restored screen can open on any tab before the session or the object exists; some tabs
    // need both, so the tab is asked again when either arrives.
    LaunchedEffect(tab, vm.kind, clusterId, body != null) {
        vm.loadTab(tab)
    }

    val health = remember(body) {
        body?.let { Status.health(it, resource?.kind ?: ref.kind) }
    }
    val kindLabel = resource?.kind ?: ref.kind

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            text = listOfNotNull(kindLabel, objectNamespace).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                },
                scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(),
                navigationIcon = {
                    IconButton(onClick = { navController.popBackStack() }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
                actions = {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(end = Spacing.ItemGap)
                                .size(20.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                    IconButton(onClick = { vm.load(reloadTab = tab) }) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.action_refresh),
                        )
                    }
                    val actions = detailActions(
                        vm = vm,
                        kind = kindLabel,
                        resource = resource,
                        objectNamespace = objectNamespace,
                        name = name,
                        onOpenLogs = {
                            navController.navigate(
                                Routes.logs(
                                    objectNamespace.orEmpty(),
                                    name,
                                    kind = kindLabel.takeIf { it in WORKLOAD_LOG_KINDS },
                                ),
                            )
                        },
                        onOpenTerminal = {
                            navController.navigate(Routes.terminal(objectNamespace.orEmpty(), name))
                        },
                        onOpenForward = {
                            navController.navigate(Routes.portForward(objectNamespace.orEmpty(), name))
                        },
                        onDelete = { confirmDelete = true },
                        onScale = { scaleOpen = true },
                        onRestart = { restartOpen = true },
                        onUndo = {
                            undoOpen = true
                            // Revisions move with every rollout, so the picker never reuses a list.
                            vm.loadReplicaSets(force = true)
                        },
                        onSync = { syncOpen = true },
                        onTerminate = { terminateOpen = true },
                        onCordon = {
                            vm.setNodeSchedulable(false) {
                                app.notify(
                                    resources.getString(
                                        R.string.cordon_done,
                                        name,
                                        resources.getString(R.string.string_unschedulable),
                                    ),
                                )
                            }
                        },
                        onUncordon = {
                            vm.setNodeSchedulable(true) {
                                app.notify(
                                    resources.getString(
                                        R.string.cordon_done,
                                        name,
                                        resources.getString(R.string.string_schedulable),
                                    ),
                                )
                            }
                        },
                        onDrain = { drainOpen = true },
                    )
                    OverflowMenu(actions = actions)
                },
            )
        },
    ) { padding ->
        // Scaffold hands its insets over as padding without consuming them. Consuming them here
        // keeps imePadding() further down from adding the navigation bar a second time.
        Box(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            when {
                // Without a session nothing here can load or act, so the way back to one comes
                // before every other state.
                clusterId == null -> ConnectionGate(
                    state = sessionState,
                    onRetry = { app.connectInBackground(it) },
                    onGoToClusters = { navController.navigateToTop(Routes.CLUSTERS) },
                )

                loading && body == null -> LoadingState(label = stringResource(R.string.state_loading))

                error != null && body == null -> {
                    val api = error
                    ErrorState(error = api!!, onRetry = { vm.load() })
                }

                body == null -> EmptyState(
                    title = stringResource(R.string.error_generic_title),
                    body = stringResource(R.string.detail_no_object),
                )

                else -> {
                    val document = body!!
                    val tabs = remember(vm.kind, document) { vm.tabs() }
                    // A tab can vanish if the object is re-kinded under us; fall back to Summary
                    // rather than rendering an index that no longer exists.
                    val selected = if (tab in tabs) tab else DetailTab.SUMMARY
                    Column(Modifier.fillMaxSize()) {
                        HeaderStrip(
                            health = health,
                            generation = document.long("metadata/generation"),
                            stale = Status.isStale(document),
                            created = document.str("metadata/creationTimestamp"),
                            namespace = objectNamespace,
                        )
                        TabStrip(
                            tabs = tabs.map { stringResource(it.labelRes()) },
                            selectedIndex = tabs.indexOf(selected),
                            onSelect = { index -> tab = tabs.getOrElse(index) { DetailTab.SUMMARY } },
                            modifier = Modifier.padding(horizontal = Spacing.ScreenPadding),
                        )
                        when (selected) {
                            DetailTab.SUMMARY -> SummaryTab(
                                vm = vm,
                                document = document,
                                kind = kindLabel,
                                usage = usage,
                                usageError = usageError,
                            )

                            DetailTab.YAML -> {
                                // The YAML is produced only while this tab is open, and again
                                // whenever the object under it changes.
                                LaunchedEffect(document) { vm.ensureYaml() }
                                YamlTab(
                                    yaml = yaml,
                                    loading = yamlLoading,
                                    editing = yamlEditing,
                                    dirty = yamlDirty,
                                    onEdit = { vm.setEditing(true) },
                                    onChange = vm::editYaml,
                                    onCancel = { vm.discardYamlChanges() },
                                    onRefresh = { vm.refreshYaml() },
                                    onApply = {
                                        vm.planApply { plan ->
                                            plan
                                                .onSuccess { applyPlan = it }
                                                .onFailure { failure ->
                                                    applyError = if (failure is ApplyMismatch) {
                                                        resources.getString(
                                                            R.string.detail_apply_mismatch,
                                                            failure.actualKind,
                                                            failure.actualName,
                                                            failure.expectedKind,
                                                            failure.expectedName,
                                                        )
                                                    } else {
                                                        failure.message ?: "YAML error"
                                                    }
                                                }
                                        }
                                    },
                                )
                            }

                            DetailTab.EVENTS -> EventsTab(
                                events = events?.items.orEmpty(),
                                loading = eventsLoading,
                                error = eventsError,
                                onRetry = { vm.loadEvents(force = true) },
                            )

                            DetailTab.PODS -> PodsTab(
                                pods = pods,
                                loading = podsLoading,
                                error = podsError,
                                onRetry = { vm.loadPods(force = true) },
                                onOpen = { pod ->
                                    // The route key is derived from the catalog rather than
                                    // hand-written, so it can never disagree with discovery.
                                    vm.routeFor("pods")?.let { key ->
                                        navController.navigate(
                                            Routes.objectDetail(key, pod.namespace ?: NO_NAMESPACE, pod.name),
                                        )
                                    }
                                },
                                onLogs = { pod ->
                                    navController.navigate(
                                        Routes.logs(pod.namespace.orEmpty(), pod.name),
                                    )
                                },
                                onShell = { pod ->
                                    navController.navigate(
                                        Routes.terminal(pod.namespace.orEmpty(), pod.name),
                                    )
                                },
                            )

                            DetailTab.CONTAINERS -> ContainersTab(
                                containers = containers,
                                onLogs = { container ->
                                    navController.navigate(
                                        Routes.logs(objectNamespace.orEmpty(), name, container),
                                    )
                                },
                                onShell = { container ->
                                    navController.navigate(
                                        Routes.terminal(objectNamespace.orEmpty(), name, container),
                                    )
                                },
                            )

                            DetailTab.CONTROLLER -> ControllerTab(vm = vm, navController = navController)

                            DetailTab.REPLICASETS -> ReplicaSetsTab(
                                replicaSets = replicaSets,
                                loading = replicaSetsLoading,
                                error = replicaSetsError,
                                onRetry = { vm.loadReplicaSets(force = true) },
                                onOpen = { rs ->
                                    vm.routeFor("replicasets", "apps")?.let { key ->
                                        navController.navigate(
                                            Routes.objectDetail(key, objectNamespace ?: NO_NAMESPACE, rs.name),
                                        )
                                    }
                                },
                            )

                            DetailTab.JOBS -> JobsTab(
                                jobs = jobs,
                                loading = jobsLoading,
                                error = jobsError,
                                onRetry = { vm.loadJobs(force = true) },
                                onOpen = { job ->
                                    vm.routeFor("jobs", "batch")?.let { key ->
                                        navController.navigate(
                                            Routes.objectDetail(key, objectNamespace ?: NO_NAMESPACE, job.name),
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        ConfirmDeleteDialog(
            name = name,
            requireTyping = kindLabel in TYPED_CONFIRM,
            title = stringResource(R.string.list_delete_title, name),
            body = stringResource(R.string.list_delete_body),
            onConfirm = {
                confirmDelete = false
                vm.delete {
                    app.notify(resources.getString(R.string.list_deleted, name))
                    navController.popBackStack()
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }

    if (scaleOpen) {
        val current = body?.long("spec/replicas")?.toInt() ?: 1
        ScaleDialog(
            name = name,
            current = current,
            onDismiss = { scaleOpen = false },
            onConfirm = { replicas ->
                scaleOpen = false
                vm.scale(replicas) {
                    app.notify(
                        app.getApplication<android.app.Application>()
                            .getString(R.string.list_scaled, name, replicas),
                    )
                }
            },
        )
    }

    if (restartOpen) {
        ConfirmActionDialog(
            title = stringResource(R.string.action_restart_rollout),
            body = stringResource(R.string.list_restart_body, name),
            confirmLabel = stringResource(R.string.action_restart_rollout),
            onConfirm = {
                restartOpen = false
                vm.rolloutRestart()
            },
            onDismiss = { restartOpen = false },
        )
    }

    if (terminateOpen) {
        ConfirmActionDialog(
            title = stringResource(R.string.detail_terminate_title),
            body = stringResource(R.string.detail_terminate_body, name),
            confirmLabel = stringResource(R.string.action_terminate),
            onConfirm = {
                terminateOpen = false
                vm.argoTerminate()
            },
            onDismiss = { terminateOpen = false },
            destructive = true,
        )
    }

    if (undoOpen) {
        RevisionPickerDialog(
            revisions = revisions,
            loading = replicaSetsLoading,
            error = replicaSetsError,
            onDismiss = { undoOpen = false },
            onPick = { revision ->
                undoOpen = false
                vm.rolloutUndo(revision) { target ->
                    app.notify(
                        app.getApplication<android.app.Application>()
                            .getString(R.string.detail_undo_done, target),
                    )
                }
            },
        )
    }

    if (syncOpen) {
        ArgoSyncDialog(
            name = name,
            onDismiss = { syncOpen = false },
            onSync = { revision, prune, dryRun ->
                syncOpen = false
                vm.argoSync(revision, prune, dryRun)
            },
        )
    }

    applyPlan?.let { plan ->
        AlertDialog(
            onDismissRequest = { applyPlan = null },
            title = { Text(stringResource(R.string.detail_apply_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.detail_apply_check,
                        plan.str("kind").orEmpty(),
                        plan.str("metadata/name").orEmpty(),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = plan
                    applyPlan = null
                    vm.apply(target)
                }) { Text(stringResource(R.string.action_apply)) }
            },
            dismissButton = {
                TextButton(onClick = { applyPlan = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }

    if (drainOpen) {
        DrainDialog(
            nodeName = name,
            onDismiss = { drainOpen = false },
            onConfirm = { includeDaemonSets ->
                drainOpen = false
                vm.drainNode(includeDaemonSets) { count ->
                    app.notify(
                        app.getApplication<android.app.Application>()
                            .getString(R.string.drain_done, count, name),
                    )
                }
            },
        )
    }

    applyError?.let { message ->
        AlertDialog(
            onDismissRequest = { applyError = null },
            title = { Text(stringResource(R.string.state_apply_failed)) },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { applyError = null }) { Text(stringResource(R.string.action_ok)) }
            },
        )
    }
}

/** The label a tab shows. Every tab in [ObjectDetailViewModel.tabs] has one. */
private fun DetailTab.labelRes(): Int = when (this) {
    DetailTab.SUMMARY -> R.string.label_summary
    DetailTab.YAML -> R.string.label_yaml
    DetailTab.EVENTS -> R.string.label_events
    DetailTab.PODS -> R.string.label_pods
    DetailTab.CONTAINERS -> R.string.detail_containers_tab
    DetailTab.CONTROLLER -> R.string.label_ownership_controller
    DetailTab.REPLICASETS -> R.string.label_replicasets
    DetailTab.JOBS -> R.string.label_jobs
}

/* -------------------------------------------------------------------------------------------- */
/* Actions                                                                                       */
/* -------------------------------------------------------------------------------------------- */

@Composable
private fun detailActions(
    vm: ObjectDetailViewModel,
    kind: String,
    resource: dev.rafa.kubemobile.k8s.ApiResource?,
    objectNamespace: String?,
    name: String,
    onOpenLogs: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenForward: () -> Unit,
    onDelete: () -> Unit,
    onScale: () -> Unit,
    onRestart: () -> Unit,
    onUndo: () -> Unit,
    onSync: () -> Unit,
    onTerminate: () -> Unit,
    onCordon: () -> Unit,
    onUncordon: () -> Unit,
    onDrain: () -> Unit,
): List<MenuAction> = with(vm) {
    val logsLabel = stringResource(R.string.action_logs)
    val shellLabel = stringResource(R.string.action_shell)
    val forwardLabel = stringResource(R.string.action_port_forward)
    val scaleLabel = stringResource(R.string.action_scale)
    val restartLabel = stringResource(R.string.action_restart_rollout)
    val undoLabel = stringResource(R.string.action_rollout_undo)
    val reconcileLabel = stringResource(R.string.action_reconcile)
    val suspendLabel = stringResource(R.string.action_suspend)
    val resumeLabel = stringResource(R.string.action_resume)
    val refreshLabel = stringResource(R.string.detail_argo_refresh)
    val hardRefreshLabel = stringResource(R.string.detail_argo_hard_refresh)
    val syncLabel = stringResource(R.string.action_sync)
    val terminateLabel = stringResource(R.string.action_terminate)
    val deleteLabel = stringResource(R.string.action_delete)
    val cordonLabel = stringResource(R.string.action_cordon)
    val uncordonLabel = stringResource(R.string.action_uncordon)
    val drainLabel = stringResource(R.string.action_drain)
    buildList {
        if (isPod && resource?.supports("get") == true) {
            add(MenuAction(logsLabel, onOpenLogs))
            add(MenuAction(shellLabel, onOpenTerminal))
            add(MenuAction(forwardLabel, onOpenForward))
        } else if (hasMergedLogs && resource?.supports("get") == true) {
            // A workload's logs are the union of its pods'; shell and port-forward stay pod-only.
            add(MenuAction(logsLabel, onOpenLogs))
        }
        if (kind in SCALABLE && resource?.supports("update") == true) {
            add(MenuAction(scaleLabel, onScale))
        }
        if (kind in RESTARTABLE && resource?.supports("patch") == true) {
            add(MenuAction(restartLabel, onRestart))
        }
        if (kind == "Deployment") {
            add(MenuAction(undoLabel, onUndo))
        }
        if (isFlux && resource?.supports("patch") == true) {
            add(MenuAction(reconcileLabel, { vm.reconcile(withSource = false) }))
            if (suspendState()) {
                add(MenuAction(resumeLabel, { vm.setSuspended(false) }))
            } else {
                add(MenuAction(suspendLabel, { vm.setSuspended(true) }))
            }
        }
        if (isArgoApplication && resource?.supports("patch") == true) {
            add(MenuAction(refreshLabel, { vm.argoRefresh(hard = false) }))
            add(MenuAction(hardRefreshLabel, { vm.argoRefresh(hard = true) }))
            add(MenuAction(syncLabel, onSync))
            add(MenuAction(terminateLabel, onTerminate, destructive = true))
        }
        if (supportsNodeActions() && (resource?.supports("patch") == true || resource?.supports("update") == true)) {
            // Cordon/Uncordon reads the live spec so the label states what the tap will do.
            if (isNodeUnschedulable()) {
                add(MenuAction(uncordonLabel, onUncordon))
            } else {
                add(MenuAction(cordonLabel, onCordon))
            }
            add(MenuAction(drainLabel, onDrain, destructive = true))
        }
        if (resource?.supports("delete") == true) {
            add(MenuAction(deleteLabel, onDelete, destructive = true))
        }
    }
}

/* -------------------------------------------------------------------------------------------- */
/* Header                                                                                        */
/* -------------------------------------------------------------------------------------------- */

@Composable
private fun HeaderStrip(
    health: dev.rafa.kubemobile.ops.ResourceHealth?,
    generation: Long?,
    stale: Boolean,
    created: String?,
    namespace: String?,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.ScreenPadding, vertical = Spacing.TopBarToContent),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            health?.let { HealthChip(it) }
            Spacer(Modifier.size(Spacing.ItemGap))
            SecondaryText(
                listOfNotNull(
                    created?.let { humanAge(it) },
                    generation?.let { "gen $it" },
                    stale.takeIf { it }?.let { stringResource(R.string.detail_generation_stale) },
                ).joinToString(" · "),
            )
        }
        health?.detail?.let { detail ->
            Spacer(Modifier.size(Spacing.TightGap))
            SecondaryText(detail, maxLines = 3)
        }
        health?.progress?.let { progress ->
            if (progress < 1f) {
                Spacer(Modifier.size(6.dp))
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/* -------------------------------------------------------------------------------------------- */
/* Tabs                                                                                          */
/* -------------------------------------------------------------------------------------------- */

@Composable
private fun SummaryTab(
    vm: ObjectDetailViewModel,
    document: kotlinx.serialization.json.JsonObject,
    kind: String,
    usage: ResourceUsage?,
    usageError: dev.rafa.kubemobile.ui.UiError?,
) {
    val context = LocalContext.current
    val rows = remember(document, kind) { vm.detailRows() }
    val conditions = remember(document) { vm.conditions() }
    val labels = remember(document) { vm.labels() }
    val annotations = remember(document) { vm.annotations() }
    val allocatable = remember(document) { vm.nodeAllocatable() }
    val capacity = remember(document) { vm.nodeCapacity() }
    val metricsMissing = remember(document, usage) {
        vm.isPod && usage == null
    }

    LazyColumn(contentPadding = PaddingValues(bottom = ListBottomPadding)) {
        if (rows.isNotEmpty()) {
            item {
                SectionCard(title = stringResource(R.string.label_status), modifier = Modifier.cardGutter()) {
                    rows.forEach { row -> KeyValueRow(row.label, row.value, copyable = true) }
                }
            }
        }
        if (vm.isPod) {
            item {
                SectionCard(title = stringResource(R.string.label_usage), modifier = Modifier.cardGutter()) {
                    val cpu = usage?.cpuMillis
                    val memory = usage?.memoryBytes
                    if (cpu != null || memory != null) {
                        cpu?.let { KeyValueRow(stringResource(R.string.label_cpu), formatCpu(it), copyable = true) }
                        memory?.let {
                            KeyValueRow(stringResource(R.string.label_memory), humanBytes(it), copyable = true)
                        }
                    } else {
                        // Absence is stated plainly rather than rendered as zeroes, so a cluster
                        // without metrics-server never looks like a broken pod.
                        SecondaryText(
                            text = if (usageError == null) {
                                stringResource(R.string.metrics_unavailable)
                            } else {
                                stringResource(R.string.metrics_request_failed, usageError.message)
                            },
                            modifier = Modifier.padding(horizontal = Spacing.CardPadding, vertical = 6.dp),
                        )
                    }
                }
            }
        }
        if (kind == "Node") {
            if (allocatable.isNotEmpty() || capacity.isNotEmpty()) {
                item {
                    SectionCard(title = stringResource(R.string.node_allocatable), modifier = Modifier.cardGutter()) {
                        allocatable.forEach { (k, v) -> KeyValueRow(k, v, copyable = true) }
                    }
                }
                item {
                    SectionCard(title = stringResource(R.string.node_capacity), modifier = Modifier.cardGutter()) {
                        capacity.forEach { (k, v) -> KeyValueRow(k, v, copyable = true) }
                        SecondaryText(
                            text = stringResource(R.string.node_usage_unavailable),
                            modifier = Modifier.padding(horizontal = Spacing.CardPadding, vertical = 6.dp),
                        )
                    }
                }
            }
        }
        item {
            SectionCard(title = stringResource(R.string.label_metadata), modifier = Modifier.cardGutter()) {
                KeyValueRow(stringResource(R.string.label_name), document.resourceName(), copyable = true)
                document.str("metadata/namespace")?.let {
                    KeyValueRow(stringResource(R.string.label_namespace), it, copyable = true)
                }
                KeyValueRow(
                    stringResource(R.string.label_api_version),
                    document.str("apiVersion").orEmpty(),
                    copyable = true,
                )
                document.str("metadata/uid")?.let {
                    KeyValueRow(stringResource(R.string.label_uid), it, copyable = true, monospace = true)
                }
                document.str("metadata/resourceVersion")?.let {
                    KeyValueRow(
                        stringResource(R.string.label_resource_version),
                        it,
                        copyable = true,
                        monospace = true,
                    )
                }
                document.str("metadata/creationTimestamp")?.let {
                    KeyValueRow(stringResource(R.string.label_created), fullTimestamp(it) ?: it)
                }
                document.long("metadata/generation")?.let {
                    KeyValueRow(stringResource(R.string.label_generation), it.toString())
                }
            }
        }
        item { SectionHeader(stringResource(R.string.label_conditions)) }
        if (conditions.isNotEmpty()) {
            // One rounded group with inset dividers; the status pill carries the tone, so a False
            // condition stands out without turning the whole block red.
            item {
                ListGroup(Modifier.padding(vertical = Spacing.RowVertical)) {
                    conditions.forEachIndexed { index, condition ->
                        if (index > 0) ListDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.CardPadding, vertical = Spacing.ChipPadding),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = condition.type,
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                if (condition.reason.isNotBlank()) {
                                    Spacer(Modifier.size(2.dp))
                                    SecondaryText(condition.reason)
                                }
                                if (condition.message.isNotBlank()) {
                                    Spacer(Modifier.size(Spacing.TightGap))
                                    Text(condition.message, style = MaterialTheme.typography.bodySmall)
                                }
                                if (condition.lastTransitionTime.isNotBlank()) {
                                    Spacer(Modifier.size(Spacing.TightGap))
                                    SecondaryText(
                                        listOfNotNull(
                                            humanAge(condition.lastTransitionTime),
                                            condition.observedGeneration?.let { "observed gen $it" },
                                        ).joinToString(" · "),
                                    )
                                }
                            }
                            Spacer(Modifier.size(Spacing.ItemGap))
                            InfoChip(
                                label = condition.status,
                                tone = if (condition.isFalse) {
                                    dev.rafa.kubemobile.ops.ResourceHealth.Tone.BAD
                                } else {
                                    dev.rafa.kubemobile.ops.ResourceHealth.Tone.OK
                                },
                            )
                        }
                    }
                }
            }
        } else {
            item {
                SecondaryText(
                    text = stringResource(R.string.detail_conditions_empty),
                    modifier = Modifier.padding(horizontal = Spacing.ScreenPadding),
                )
            }
        }
        if (labels.isNotEmpty()) {
            item {
                SectionCard(
                    title = stringResource(R.string.label_labels),
                    modifier = Modifier.cardGutter().padding(top = Spacing.ItemGap),
                ) {
                    labels.forEach { (name, value) ->
                        key(name) { MetadataEntryRow(name, value) }
                    }
                }
            }
        }
        if (annotations.isNotEmpty()) {
            item {
                val annotationsLabel = stringResource(R.string.label_annotations)
                SectionCard(
                    title = annotationsLabel,
                    modifier = Modifier.cardGutter().padding(top = Spacing.ItemGap),
                    trailing = {
                        // Copies every annotation at once, as `key: value` lines.
                        IconButton(
                            onClick = {
                                context.copyToClipboard(
                                    "annotations",
                                    annotations.joinToString("\n") { (k, v) -> "$k: $v" },
                                )
                            },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = stringResource(R.string.action_copy_named, annotationsLabel),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    },
                ) {
                    annotations.forEach { (name, value) ->
                        key(name) { MetadataEntryRow(name, value) }
                    }
                }
            }
        }
    }
}

/**
 * One label or annotation. Keys such as `app.kubernetes.io/managed-by` and values such as the
 * last-applied configuration are both long, so the key sits above a value that has the full width
 * instead of sharing a row with it. The value is clamped, and a tap shows or hides the rest.
 */
@Composable
private fun MetadataEntryRow(key: String, value: String) {
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var clamped by remember(value) { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                enabled = clamped || expanded,
                onClickLabel = stringResource(
                    if (expanded) R.string.detail_value_collapse else R.string.detail_value_expand,
                ),
            ) { expanded = !expanded }
            .padding(horizontal = Spacing.CardPadding, vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = key,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                maxLines = if (expanded) Int.MAX_VALUE else COLLAPSED_VALUE_LINES,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { clamped = it.hasVisualOverflow },
            )
        }
        IconButton(
            onClick = { context.copyToClipboard(key, value) },
            modifier = Modifier.size(32.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.ContentCopy,
                contentDescription = stringResource(R.string.action_copy_named, key),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun YamlTab(
    yaml: String,
    loading: Boolean,
    editing: Boolean,
    dirty: Boolean,
    onEdit: () -> Unit,
    onChange: (String) -> Unit,
    onCancel: () -> Unit,
    onRefresh: () -> Unit,
    onApply: () -> Unit,
) {
    val context = LocalContext.current
    // Nothing to edit, copy or share until the first conversion has produced the text.
    val preparing = loading && yaml.isEmpty()
    Column(
        Modifier
            .fillMaxSize()
            // The activity is edge-to-edge, so the keyboard covers the window instead of resizing
            // it. The pane gives up that space itself, which keeps the editor's last lines and
            // the cursor above the keyboard.
            .imePadding()
            .padding(start = Spacing.ScreenPadding, end = Spacing.ScreenPadding, bottom = Spacing.ScreenPadding),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.ItemGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!editing) {
                // Edit is the primary move on this tab; copy and share stay secondary.
                FilledTonalButton(onClick = onEdit, enabled = !preparing) {
                    Icon(Icons.Filled.Edit, contentDescription = null, Modifier.size(16.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.detail_edit))
                }
                OutlinedButton(
                    onClick = { context.copyToClipboard("yaml", yaml) },
                    enabled = !preparing,
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, Modifier.size(16.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.action_copy))
                }
                IconButton(
                    onClick = { dev.rafa.kubemobile.ui.shareText(context, "yaml", yaml) },
                    enabled = !preparing,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Share,
                        contentDescription = stringResource(R.string.action_share),
                    )
                }
            } else {
                Button(onClick = onApply, enabled = dirty) {
                    Text(stringResource(R.string.action_apply))
                }
                OutlinedButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.action_refresh),
                    )
                }
            }
        }
        Spacer(Modifier.size(Spacing.ItemGap))
        when {
            editing -> OutlinedTextField(
                value = yaml,
                onValueChange = onChange,
                modifier = Modifier.fillMaxSize(),
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                label = { Text(stringResource(R.string.label_yaml)) },
                shape = KubeShapes.Field,
                colors = softFieldColors(),
            )

            preparing -> LoadingState(label = stringResource(R.string.state_loading))

            else -> {
                SecondaryText(stringResource(R.string.detail_yaml_readonly))
                Spacer(Modifier.size(Spacing.ItemGap))
                YamlViewer(yaml = yaml, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

/**
 * The read-only YAML, one lazily composed row per line. A single text block has to measure the
 * whole document before showing any of it, which stalls on a manifest of thousands of lines; here
 * only the lines on screen are laid out. Selection therefore reaches the visible lines only, and
 * Copy covers the whole document.
 */
@Composable
private fun YamlViewer(yaml: String, modifier: Modifier = Modifier) {
    val lines = remember(yaml) { yaml.trimEnd('\n').lines() }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = LocalTextStyle.current.merge(
        TextStyle(fontFamily = FontFamily.Monospace, fontSize = YAML_FONT_SIZE),
    )
    // The list is as wide as its widest composed row. Rows get the width of the longest line up
    // front, or the sideways scroll range would jump whenever that line scrolled off screen.
    val lineWidth = remember(lines, style, density) {
        val sample = measurer.measure(YAML_COLUMN_SAMPLE, style, softWrap = false, maxLines = 1).size.width
        val columns = lines.maxOf { it.length }.coerceAtMost(YAML_STABLE_COLUMNS)
        with(density) { (sample.toFloat() * columns / YAML_COLUMN_SAMPLE.length).toDp() }
    }
    Surface(
        shape = KubeShapes.Field,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier,
    ) {
        SelectionContainer {
            // Long lines scroll sideways instead of wrapping, so YAML indentation stays legible.
            // One scroll state moves every line together.
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .horizontalScroll(rememberScrollState()),
                contentPadding = PaddingValues(Spacing.ChipPadding),
            ) {
                items(lines) { line ->
                    MonoText(line, modifier = Modifier.widthIn(min = lineWidth), fontSize = YAML_FONT_SIZE)
                }
            }
        }
    }
}

@Composable
private fun EventsTab(
    events: List<kotlinx.serialization.json.JsonObject>,
    loading: Boolean,
    error: dev.rafa.kubemobile.ui.UiError?,
    onRetry: () -> Unit,
) {
    when {
        loading && events.isEmpty() -> LoadingState(label = stringResource(R.string.state_loading))

        error != null && events.isEmpty() -> ErrorState(error = error, onRetry = onRetry)

        events.isEmpty() -> EmptyState(
            title = stringResource(R.string.events_empty_title),
            body = stringResource(R.string.detail_no_events),
        )

        else -> LazyColumn(contentPadding = PaddingValues(bottom = ListBottomPadding)) {
            // Every event here is about the object in the title, so the card does not repeat it.
            items(events) { event -> EventCard(event, showObject = false) }
        }
    }
}

@Composable
fun EventCard(event: kotlinx.serialization.json.JsonObject, showObject: Boolean = true) {
    val type = event.str("type") ?: "Normal"
    val warning = type.equals("Warning", true)
    val health = Status.health(event, "Event")
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .cardGutter(),
        shape = KubeShapes.Card,
        colors = CardDefaults.cardColors(
            containerColor = if (warning) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (warning) {
                MaterialTheme.colorScheme.error.copy(alpha = 0.25f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
    ) {
        Column(Modifier.padding(Spacing.CardPadding)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = event.str("reason").orEmpty().ifBlank { type },
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                HealthChip(health)
            }
            if (showObject) {
                Spacer(Modifier.size(2.dp))
                SecondaryText(
                    listOfNotNull(
                        event.str("involvedObject/kind"),
                        event.str("involvedObject/namespace"),
                        event.str("involvedObject/name"),
                    ).joinToString(" · "),
                    maxLines = 1,
                )
            }
            if (!event.str("message").isNullOrBlank()) {
                Spacer(Modifier.size(Spacing.TightGap))
                Text(event.str("message").orEmpty(), style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.size(Spacing.TightGap))
            SecondaryText(
                listOfNotNull(
                    event.long("count")?.takeIf { it > 1 }?.let { "×$it" },
                    event.str("lastTimestamp")?.let { humanAge(it) },
                    event.str("source/component") ?: event.str("reportingComponent"),
                ).joinToString(" · "),
            )
        }
    }
}

@Composable
private fun ContainersTab(
    containers: List<ContainerInfo>,
    onLogs: (String) -> Unit,
    onShell: (String) -> Unit,
) {
    if (containers.isEmpty()) {
        EmptyState(
            title = stringResource(R.string.label_containers),
            body = stringResource(R.string.detail_no_containers),
        )
        return
    }
    LazyColumn(contentPadding = PaddingValues(bottom = ListBottomPadding)) {
        items(containers, key = { it.name }) { container ->
            val running = container.state == "Running"
            RowCard {
                Column(Modifier.padding(Spacing.CardPadding)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconTile(
                            icon = Icons.Filled.Terminal,
                            tone = if (running) {
                                dev.rafa.kubemobile.ops.ResourceHealth.Tone.OK
                            } else {
                                dev.rafa.kubemobile.ops.ResourceHealth.Tone.BAD
                            },
                            size = 36.dp,
                        )
                        Spacer(Modifier.size(Spacing.ChipPadding))
                        Text(
                            text = container.name,
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.size(Spacing.ItemGap))
                        InfoChip(
                            label = container.state,
                            tone = if (running) {
                                dev.rafa.kubemobile.ops.ResourceHealth.Tone.OK
                            } else {
                                dev.rafa.kubemobile.ops.ResourceHealth.Tone.BAD
                            },
                        )
                    }
                    Spacer(Modifier.size(Spacing.TightGap))
                    MonoText(container.image, fontSize = 11.sp)
                    Spacer(Modifier.size(Spacing.TightGap))
                    SecondaryText(
                        listOfNotNull(
                            if (container.ready) "ready" else "not ready",
                            stringResource(R.string.label_restarts) + " ${container.restarts}",
                            container.startedAt?.let { "since ${humanAge(it)}" },
                        ).joinToString(" · "),
                    )
                    container.stateDetail?.let {
                        Spacer(Modifier.size(Spacing.TightGap))
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.size(Spacing.ItemGap))
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.ItemGap)) {
                        OutlinedButton(onClick = { onLogs(container.name) }) {
                            Icon(Icons.AutoMirrored.Filled.Article, contentDescription = null, Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.action_logs))
                        }
                        OutlinedButton(onClick = { onShell(container.name) }) {
                            Icon(Icons.Filled.Terminal, contentDescription = null, Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.action_shell))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PodsTab(
    pods: List<PodInfo>,
    loading: Boolean,
    error: dev.rafa.kubemobile.ui.UiError?,
    onRetry: () -> Unit,
    onOpen: (PodInfo) -> Unit,
    onLogs: (PodInfo) -> Unit,
    onShell: (PodInfo) -> Unit,
) {
    when {
        loading && pods.isEmpty() -> LoadingState(label = stringResource(R.string.state_loading))

        error != null && pods.isEmpty() -> ErrorState(error = error, onRetry = onRetry)

        pods.isEmpty() -> EmptyState(
            title = stringResource(R.string.label_pods),
            body = stringResource(R.string.detail_no_pods),
            actionLabel = stringResource(R.string.action_retry),
            onAction = onRetry,
        )

        else -> LazyColumn(contentPadding = PaddingValues(bottom = ListBottomPadding)) {
            items(pods, key = { it.name }) { pod ->
                PodRow(pod = pod, onOpen = { onOpen(pod) }, onLogs = { onLogs(pod) }, onShell = { onShell(pod) })
            }
        }
    }
}

@Composable
private fun PodRow(
    pod: PodInfo,
    onOpen: () -> Unit,
    onLogs: () -> Unit,
    onShell: () -> Unit,
) {
    val statuses = pod.hasStatuses
    val healthy = statuses && pod.ready == pod.total
    RowCard(onClick = onOpen) {
        Column(Modifier.padding(Spacing.CardPadding)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = pod.name,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                InfoChip(
                    label = if (statuses) {
                        stringResource(R.string.detail_pod_ready, pod.ready, pod.total)
                    } else {
                        pod.phase.ifBlank { stringResource(R.string.state_unknown) }
                    },
                    tone = when {
                        !statuses -> dev.rafa.kubemobile.ops.ResourceHealth.Tone.NEUTRAL
                        healthy -> dev.rafa.kubemobile.ops.ResourceHealth.Tone.OK
                        else -> dev.rafa.kubemobile.ops.ResourceHealth.Tone.BAD
                    },
                )
            }
            Spacer(Modifier.size(Spacing.TightGap))
            if (statuses) {
                SecondaryText(
                    listOfNotNull(
                        pod.phase.takeIf { it.isNotBlank() },
                        stringResource(R.string.detail_pod_restarts, pod.restarts),
                        pod.node,
                        pod.age?.let { humanAge(it) },
                    ).joinToString(" · "),
                    maxLines = 2,
                )
            } else {
                // A pod with no container statuses yet is not "0/0 ready"; say what is missing.
                SecondaryText(
                    listOfNotNull(
                        stringResource(R.string.detail_pod_not_ready),
                        pod.node,
                        pod.age?.let { humanAge(it) },
                    ).joinToString(" · "),
                    maxLines = 2,
                )
            }
            Spacer(Modifier.size(Spacing.ItemGap))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.ItemGap)) {
                OutlinedButton(onClick = onLogs, contentPadding = PaddingValues(horizontal = Spacing.ChipPadding)) {
                    Icon(Icons.AutoMirrored.Filled.Article, contentDescription = null, Modifier.size(16.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.action_logs))
                }
                OutlinedButton(onClick = onShell, contentPadding = PaddingValues(horizontal = Spacing.ChipPadding)) {
                    Icon(Icons.Filled.Terminal, contentDescription = null, Modifier.size(16.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.action_shell))
                }
            }
        }
    }
}

@Composable
private fun ReplicaSetsTab(
    replicaSets: List<ReplicaSetRow>,
    loading: Boolean,
    error: dev.rafa.kubemobile.ui.UiError?,
    onRetry: () -> Unit,
    onOpen: (ReplicaSetRow) -> Unit,
) {
    when {
        loading && replicaSets.isEmpty() -> LoadingState(label = stringResource(R.string.state_loading))

        error != null && replicaSets.isEmpty() -> ErrorState(error = error, onRetry = onRetry)

        replicaSets.isEmpty() -> EmptyState(
            title = stringResource(R.string.label_replicasets),
            body = stringResource(R.string.detail_no_replicasets),
            actionLabel = stringResource(R.string.action_retry),
            onAction = onRetry,
        )

        else -> LazyColumn(contentPadding = PaddingValues(bottom = ListBottomPadding)) {
            items(replicaSets, key = { it.name }) { rs ->
                ReplicaSetRowCard(row = rs, onOpen = { onOpen(rs) })
            }
        }
    }
}

@Composable
private fun ReplicaSetRowCard(row: ReplicaSetRow, onOpen: () -> Unit) {
    // The current revision is marked with a mint outline and a chip; older ones stay quiet so the
    // eye lands on what is live now.
    RowCard(onClick = onOpen, highlighted = row.currentRevision) {
        Column(Modifier.padding(Spacing.CardPadding)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.label_revision) + " " + row.revision,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                if (row.currentRevision) {
                    InfoChip(
                        label = stringResource(R.string.label_current_revision),
                        tone = dev.rafa.kubemobile.ops.ResourceHealth.Tone.OK,
                    )
                }
            }
            Spacer(Modifier.size(Spacing.TightGap))
            Text(
                text = row.name,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (row.currentRevision) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Spacer(Modifier.size(Spacing.TightGap))
            SecondaryText(
                listOfNotNull(
                    stringResource(R.string.detail_replicaset_replicas, row.desired, row.current, row.ready),
                    row.age,
                ).joinToString(" · "),
                maxLines = 2,
            )
            row.image?.let {
                Spacer(Modifier.size(Spacing.TightGap))
                MonoText(it, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun JobsTab(
    jobs: List<JobRow>,
    loading: Boolean,
    error: dev.rafa.kubemobile.ui.UiError?,
    onRetry: () -> Unit,
    onOpen: (JobRow) -> Unit,
) {
    when {
        loading && jobs.isEmpty() -> LoadingState(label = stringResource(R.string.state_loading))

        error != null && jobs.isEmpty() -> ErrorState(error = error, onRetry = onRetry)

        jobs.isEmpty() -> EmptyState(
            title = stringResource(R.string.label_jobs),
            body = stringResource(R.string.detail_no_jobs),
            actionLabel = stringResource(R.string.action_retry),
            onAction = onRetry,
        )

        else -> LazyColumn(contentPadding = PaddingValues(bottom = ListBottomPadding)) {
            items(jobs, key = { it.name }) { job ->
                RowCard(onClick = { onOpen(job) }) {
                    Column(Modifier.padding(Spacing.CardPadding)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = job.name,
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            InfoChip(
                                label = if (job.complete) {
                                    stringResource(R.string.status_complete)
                                } else if (job.active > 0) {
                                    stringResource(R.string.status_running)
                                } else {
                                    job.age.orEmpty()
                                },
                                tone = when {
                                    job.complete -> dev.rafa.kubemobile.ops.ResourceHealth.Tone.OK
                                    job.failed > 0 -> dev.rafa.kubemobile.ops.ResourceHealth.Tone.BAD
                                    job.active > 0 -> dev.rafa.kubemobile.ops.ResourceHealth.Tone.WARN
                                    else -> dev.rafa.kubemobile.ops.ResourceHealth.Tone.NEUTRAL
                                },
                            )
                        }
                        Spacer(Modifier.size(Spacing.TightGap))
                        SecondaryText(
                            listOfNotNull(
                                stringResource(R.string.label_active) + " ${job.active}",
                                stringResource(R.string.label_succeeded) + " ${job.succeeded}",
                                job.failed.takeIf { it > 0 }?.let { stringResource(R.string.label_failed) + " $it" },
                                job.age,
                            ).joinToString(" · "),
                            maxLines = 2,
                        )
                    }
                }
            }
        }
    }
}

/**
 * The ownership chain plus the controlling spec: what owns this object, and the fields that decide
 * how it behaves. Same labelled-row language as Summary — no dense tables.
 */
@Composable
private fun ControllerTab(vm: ObjectDetailViewModel, navController: NavController) {
    val document = vm.objectBody.value
    val owners = remember(document) { vm.owners() }
    val controllerRows = remember(document) { vm.controllerRows() }
    val createdBy = remember(document) { vm.createdBy() }

    if (owners.isEmpty() && controllerRows.isEmpty() && createdBy == null) {
        EmptyState(
            title = stringResource(R.string.label_controller),
            body = stringResource(R.string.detail_no_controller),
        )
        return
    }

    LazyColumn(contentPadding = PaddingValues(bottom = ListBottomPadding)) {
        if (controllerRows.isNotEmpty()) {
            item {
                SectionCard(title = stringResource(R.string.label_controller_spec), modifier = Modifier.cardGutter()) {
                    controllerRows.forEach { (labelText, value) ->
                        KeyValueRow(labelText, value, copyable = true)
                    }
                }
            }
        }
        if (owners.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.label_owner)) }
            item {
                // Owners share one rounded group; a row is tappable (and shows a chevron) only when
                // the owner's kind is served by this cluster.
                ListGroup(Modifier.padding(vertical = Spacing.RowVertical)) {
                    owners.forEachIndexed { index, (ownerKind, ownerName, controller) ->
                        if (index > 0) ListDivider()
                        val ownerResource = vm.ownerResource(ownerKind)
                        ListItem(
                            headlineContent = {
                                Text(ownerName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = {
                                SecondaryText(
                                    listOfNotNull(
                                        ownerKind,
                                        if (controller) stringResource(R.string.detail_owner_controller) else null,
                                    ).joinToString(" · "),
                                )
                            },
                            leadingContent = {
                                IconTile(icon = Icons.Filled.AccountTree, size = 36.dp)
                            },
                            trailingContent = if (ownerResource != null) {
                                {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else {
                                null
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = if (ownerResource != null) {
                                Modifier.clickable {
                                    navController.navigate(
                                        Routes.objectDetail(
                                            ownerResource.routeKey(),
                                            vm.ownerNamespace() ?: NO_NAMESPACE,
                                            ownerName,
                                        ),
                                    )
                                }
                            } else {
                                Modifier
                            },
                        )
                    }
                }
            }
        }
        createdBy?.let { annotation ->
            item {
                SectionCard(
                    title = stringResource(R.string.label_created_by),
                    modifier = Modifier.cardGutter().padding(top = Spacing.ItemGap),
                ) {
                    KeyValueRow(
                        stringResource(R.string.label_created_by),
                        annotation,
                        copyable = true,
                        monospace = true,
                    )
                }
            }
        }
    }
}

/* -------------------------------------------------------------------------------------------- */
/* Dialogs                                                                                       */
/* -------------------------------------------------------------------------------------------- */

@Composable
private fun DrainDialog(
    nodeName: String,
    onDismiss: () -> Unit,
    onConfirm: (Boolean) -> Unit,
) {
    var includeDaemonSets by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.drain_title, nodeName)) },
        text = {
            Column {
                Text(stringResource(R.string.drain_body))
                Spacer(Modifier.size(Spacing.ChipPadding))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.drain_include_daemonsets),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Switch(checked = includeDaemonSets, onCheckedChange = { includeDaemonSets = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(includeDaemonSets) }) {
                Text(
                    text = stringResource(R.string.action_drain),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun RevisionPickerDialog(
    revisions: List<RevisionOption>,
    loading: Boolean,
    error: dev.rafa.kubemobile.ui.UiError?,
    onDismiss: () -> Unit,
    onPick: (Long?) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.detail_undo_revision)) },
        text = {
            // The list is fetched when the dialog opens. An older one is never offered meanwhile:
            // an undo renumbers revisions, so a stale entry could name one that no longer exists.
            if (loading) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.size(Spacing.ChipPadding))
                    Text(stringResource(R.string.state_loading))
                }
            } else {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    item {
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.action_rollout_undo)) },
                            supportingContent = { SecondaryText(stringResource(R.string.detail_previous_revision)) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier
                                .clip(KubeShapes.Field)
                                .clickable { onPick(null) },
                        )
                    }
                    if (error != null && revisions.isEmpty()) {
                        // Going back one revision needs no list, so it stays on offer above.
                        item {
                            SecondaryText(
                                text = error.message,
                                modifier = Modifier.padding(
                                    horizontal = Spacing.CardPadding,
                                    vertical = Spacing.ItemGap,
                                ),
                                maxLines = 3,
                            )
                        }
                    }
                    items(revisions) { option ->
                        ListItem(
                            headlineContent = {
                                Text(stringResource(R.string.label_history_revision, option.revision.toInt()))
                            },
                            supportingContent = {
                                SecondaryText(
                                    listOfNotNull(option.replicaSet, option.age).joinToString(" · "),
                                )
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier
                                .clip(KubeShapes.Field)
                                .clickable { onPick(option.revision) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun ArgoSyncDialog(
    name: String,
    onDismiss: () -> Unit,
    onSync: (String?, Boolean, Boolean) -> Unit,
) {
    var revision by remember { mutableStateOf("") }
    var prune by remember { mutableStateOf(false) }
    var dryRun by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.detail_argo_sync_title, name)) },
        text = {
            Column {
                OutlinedTextField(
                    value = revision,
                    onValueChange = { revision = it },
                    label = { Text(stringResource(R.string.detail_argo_revision_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = KubeShapes.Field,
                    colors = softFieldColors(),
                )
                Spacer(Modifier.size(Spacing.ItemGap))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.detail_argo_prune), Modifier.weight(1f))
                    Switch(checked = prune, onCheckedChange = { prune = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.detail_argo_dry_run), Modifier.weight(1f))
                    Switch(checked = dryRun, onCheckedChange = { dryRun = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSync(revision.takeIf { it.isNotBlank() }, prune, dryRun) }) {
                Text(stringResource(R.string.action_sync))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
