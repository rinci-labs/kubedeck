package dev.rafa.kubemobile.ui.helm

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import dev.rafa.kubemobile.R
import dev.rafa.kubemobile.ops.HelmRelease
import dev.rafa.kubemobile.ops.ManifestEntry
import dev.rafa.kubemobile.ops.ResourceHealth
import dev.rafa.kubemobile.ui.AppViewModel
import dev.rafa.kubemobile.ui.KubeShapes
import dev.rafa.kubemobile.ui.ListBottomPadding
import dev.rafa.kubemobile.ui.Radius
import dev.rafa.kubemobile.ui.Routes
import dev.rafa.kubemobile.ui.SessionState
import dev.rafa.kubemobile.ui.Spacing
import dev.rafa.kubemobile.ui.cardGutter
import dev.rafa.kubemobile.ui.components.BottomBarScreen
import dev.rafa.kubemobile.ui.components.ConnectionGate
import dev.rafa.kubemobile.ui.components.EmptyState
import dev.rafa.kubemobile.ui.components.ErrorState
import dev.rafa.kubemobile.ui.components.HealthChip
import dev.rafa.kubemobile.ui.components.IconTile
import dev.rafa.kubemobile.ui.components.KeyValueRow
import dev.rafa.kubemobile.ui.components.ListDivider
import dev.rafa.kubemobile.ui.components.LoadingState
import dev.rafa.kubemobile.ui.components.MenuAction
import dev.rafa.kubemobile.ui.components.MonoText
import dev.rafa.kubemobile.ui.components.OverflowMenu
import dev.rafa.kubemobile.ui.components.RowCard
import dev.rafa.kubemobile.ui.components.SearchField
import dev.rafa.kubemobile.ui.components.SecondaryText
import dev.rafa.kubemobile.ui.components.SectionCard
import dev.rafa.kubemobile.ui.components.SectionHeader
import dev.rafa.kubemobile.ui.components.TabStrip
import dev.rafa.kubemobile.ui.copyToClipboard
import dev.rafa.kubemobile.ui.fullTimestamp
import dev.rafa.kubemobile.ui.humanAge
import dev.rafa.kubemobile.ui.navigateToTop
import dev.rafa.kubemobile.ui.screenViewModel
import dev.rafa.kubemobile.ui.shareText

private enum class HelmTab { OVERVIEW, NOTES, MANIFEST, HISTORY }

/** The two ways the Manifest tab shows a revision: what it contains, or the text itself. */
private enum class ManifestView { RESOURCES, YAML }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelmDetailScreen(
    app: AppViewModel,
    navController: NavController,
    namespace: String,
    name: String,
) {
    val vm = screenViewModel(app) { a, handle -> HelmDetailViewModel(a, handle) }
    val state by vm.state.collectAsStateWithLifecycle()
    val sessionState by app.sessionState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var tab by remember { mutableStateOf(HelmTab.OVERVIEW) }
    var manifestView by remember { mutableStateOf(ManifestView.RESOURCES) }
    var uninstallOpen by remember { mutableStateOf(false) }
    var manifestQuery by remember { mutableStateOf("") }
    var leaving by remember { mutableStateOf(false) }

    // Keyed on the session as well: a screen restored without a connection has nothing to load
    // from, and must load by itself once the connection is back.
    LaunchedEffect(namespace, name, sessionState) {
        if (sessionState is SessionState.Ready) vm.start(namespace, name)
    }

    // Leaves once, however often it is asked to: a second pop would close the list underneath.
    val leaveAfterUninstall: () -> Unit = {
        if (!leaving) {
            leaving = true
            navController.previousBackStackEntry?.savedStateHandle?.set(HELM_LIST_STALE, true)
            navController.popBackStack()
        }
    }

    // A clean uninstall leaves nothing to look at here; the snackbar has already said so.
    LaunchedEffect(state.uninstalled, state.problems) {
        if (state.uninstalled && state.problems.isEmpty()) leaveAfterUninstall()
    }

    val release = state.release
    val content = state.content
    val connected = sessionState is SessionState.Ready

    BottomBarScreen(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            text = listOfNotNull(
                                namespace.takeIf { it.isNotBlank() },
                                release?.let { "${it.chartName}-${it.chartVersion}".trim('-') },
                                release?.let { stringResource(R.string.label_release, it.revision) },
                            ).joinToString(" · "),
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
                    OverflowMenu(
                        actions = buildList {
                            add(
                                MenuAction(
                                    label = stringResource(R.string.detail_copy_yaml),
                                    onClick = { release?.let { context.copyToClipboard("manifest", it.manifest) } },
                                ),
                            )
                            add(
                                MenuAction(
                                    label = stringResource(R.string.action_share),
                                    onClick = {
                                        release?.let { shareText(context, "${it.name}-manifest.yaml", it.manifest) }
                                    },
                                ),
                            )
                            add(
                                MenuAction(
                                    label = stringResource(R.string.action_uninstall),
                                    onClick = { uninstallOpen = true },
                                    destructive = true,
                                    enabled = release != null && connected && !state.uninstalled,
                                ),
                            )
                        },
                    )
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                // First, as on every other screen: without a session nothing below can load, and
                // a spinner would never end.
                !connected -> ConnectionGate(
                    state = sessionState,
                    onRetry = { app.connectInBackground(it) },
                    onGoToClusters = { navController.navigateToTop(Routes.CLUSTERS) },
                )

                state.loading && release == null -> LoadingState(label = stringResource(R.string.state_loading))

                state.error != null && release == null -> ErrorState(
                    error = state.error!!,
                    onRetry = { vm.load() },
                )

                release == null || content == null -> EmptyState(
                    title = stringResource(R.string.helm_not_found),
                    body = stringResource(R.string.helm_empty_body),
                )

                else -> Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.CardPadding, vertical = Spacing.ItemGap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HealthChip(release.health())
                        Spacer(Modifier.size(Spacing.ItemGap))
                        SecondaryText(
                            listOfNotNull(
                                release.appVersion.takeIf { it.isNotBlank() }?.let { "app $it" },
                                fullTimestamp(release.updated),
                                release.description.takeIf { it.isNotBlank() }?.take(60),
                            ).joinToString(" · "),
                            maxLines = 2,
                        )
                    }
                    TabStrip(
                        tabs = listOf(
                            stringResource(R.string.label_overview),
                            stringResource(R.string.label_notes),
                            stringResource(R.string.label_manifest),
                            stringResource(R.string.label_history),
                        ),
                        selectedIndex = tab.ordinal,
                        onSelect = { tab = HelmTab.entries[it] },
                        modifier = Modifier.padding(horizontal = Spacing.ScreenPadding),
                    )
                    when (tab) {
                        HelmTab.OVERVIEW -> OverviewTab(release = release, content = content)

                        HelmTab.NOTES -> NotesBlock(
                            text = release.notes.ifBlank { stringResource(R.string.helm_notes_empty) },
                        )

                        HelmTab.MANIFEST -> ManifestTab(
                            content = content,
                            view = manifestView,
                            onView = { manifestView = it },
                            query = manifestQuery,
                            onQuery = { manifestQuery = it },
                        )

                        HelmTab.HISTORY -> HistoryTab(
                            history = state.history,
                            onPick = { revision ->
                                vm.selectRevision(revision.revision)
                                tab = HelmTab.OVERVIEW
                            },
                        )
                    }
                }
            }
        }
    }

    // Only when something was left behind: there is then a list worth reading before leaving.
    if (state.uninstalled && state.problems.isNotEmpty()) {
        UninstallResultDialog(problems = state.problems, onDismiss = leaveAfterUninstall)
    }

    if (uninstallOpen) {
        UninstallDialog(
            releaseName = name,
            onDismiss = { uninstallOpen = false },
            onConfirm = { deleteResources ->
                uninstallOpen = false
                vm.uninstall(deleteResources)
            },
        )
    }
}

private fun HelmRelease.health(): ResourceHealth {
    val tone = when (status.lowercase()) {
        "deployed" -> ResourceHealth.Tone.OK
        "failed" -> ResourceHealth.Tone.BAD
        "pending-install", "pending-upgrade", "pending-rollback", "uninstalling" ->
            ResourceHealth.Tone.PROGRESS

        else -> ResourceHealth.Tone.NEUTRAL
    }
    return ResourceHealth(status.ifBlank { "unknown" }, null, tone)
}

/* -------------------------------------------------------------------------------------------- */

@Composable
private fun OverviewTab(release: HelmRelease, content: RevisionContent) {
    val context = LocalContext.current
    val overrides = content.overrides
    val userValuesScroll = rememberScrollState()
    val userValuesWidth = rememberCodeWidth(content.userValues)
    val chartValuesScroll = rememberScrollState()
    val chartValuesWidth = rememberCodeWidth(content.chartValues)

    LazyColumn(contentPadding = PaddingValues(bottom = ListBottomPadding)) {
        item {
            SectionCard(
                title = stringResource(R.string.label_chart),
                modifier = Modifier.cardGutter(),
            ) {
                KeyValueRow(stringResource(R.string.label_chart), release.chartName, copyable = true)
                KeyValueRow(stringResource(R.string.label_version), release.chartVersion, copyable = true)
                KeyValueRow(stringResource(R.string.label_app_version), release.appVersion, copyable = true)
                KeyValueRow(stringResource(R.string.label_revision), release.revision.toString())
                KeyValueRow(stringResource(R.string.label_namespace), release.namespace)
                KeyValueRow(
                    stringResource(R.string.label_updated),
                    fullTimestamp(release.updated) ?: release.updated,
                )
                KeyValueRow(
                    stringResource(R.string.label_source),
                    if (release.isV2) "Helm 2 config map" else "Helm 3 secret",
                )
                KeyValueRow(
                    stringResource(R.string.label_name),
                    release.secretName,
                    copyable = true,
                    monospace = true,
                )
            }
        }
        if (overrides.isNotEmpty()) {
            item {
                CopyableSectionHeader(
                    title = stringResource(R.string.helm_overrides),
                    onCopy = {
                        context.copyToClipboard(
                            "values",
                            overrides.joinToString("\n") { "${it.key}: default=${it.default ?: "-"} user=${it.value}" },
                        )
                    },
                )
            }
            itemsIndexed(overrides) { index, entry ->
                if (index > 0) {
                    ListDivider(Modifier.lazyGroupSegment(first = false, last = false))
                }
                Row(
                    Modifier
                        .lazyGroupSegment(first = index == 0, last = index == overrides.lastIndex)
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.CardPadding, vertical = Spacing.ItemGap),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(Modifier.weight(1f)) {
                        MonoText(entry.key, fontSize = 11.sp)
                        SecondaryText("default ${entry.default ?: "—"}", maxLines = 1)
                    }
                    MonoText(
                        text = entry.value,
                        fontSize = 11.sp,
                        color = if (entry.value != entry.default) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
        if (content.userValues.text.isBlank()) {
            item {
                SectionHeader(stringResource(R.string.label_user_values))
                SecondaryText(
                    stringResource(R.string.helm_values_empty),
                    modifier = Modifier.cardGutter(),
                )
            }
        } else {
            item {
                CopyableSectionHeader(
                    title = stringResource(R.string.label_user_values),
                    onCopy = { context.copyToClipboard("values", content.userValues.text) },
                )
            }
            codeLines(content.userValues, userValuesScroll, userValuesWidth)
        }
        if (content.chartValues.text.isNotBlank()) {
            item {
                CopyableSectionHeader(
                    title = stringResource(R.string.label_values),
                    onCopy = { context.copyToClipboard("values", content.chartValues.text) },
                )
            }
            codeLines(content.chartValues, chartValuesScroll, chartValuesWidth)
        }
    }
}

/**
 * A section title with a copy button beside it. The button is what says the section can be
 * copied; a title that copies when tapped gives no sign that it does.
 */
@Composable
private fun CopyableSectionHeader(title: String, onCopy: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionHeader(title, Modifier.weight(1f))
        IconButton(onClick = onCopy, modifier = Modifier.padding(end = Spacing.TightGap)) {
            Icon(
                imageVector = Icons.Filled.ContentCopy,
                contentDescription = stringResource(R.string.action_copy_named, title),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManifestTab(
    content: RevisionContent,
    view: ManifestView,
    onView: (ManifestView) -> Unit,
    query: String,
    onQuery: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        // One view at a time, each with the whole height: two half-height panes left room for a
        // handful of lines in either.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.ScreenPadding),
            horizontalArrangement = Arrangement.spacedBy(Spacing.ItemGap),
        ) {
            FilterChip(
                shape = KubeShapes.Pill,
                selected = view == ManifestView.RESOURCES,
                onClick = { onView(ManifestView.RESOURCES) },
                label = { Text(stringResource(R.string.helm_manifest_resources)) },
            )
            FilterChip(
                shape = KubeShapes.Pill,
                selected = view == ManifestView.YAML,
                onClick = { onView(ManifestView.YAML) },
                label = { Text(stringResource(R.string.label_yaml)) },
            )
        }
        when (view) {
            ManifestView.RESOURCES -> ManifestResources(content.entries, query, onQuery)
            ManifestView.YAML -> ManifestYaml(content.manifest)
        }
    }
}

@Composable
private fun ManifestResources(
    entries: List<ManifestEntry>,
    query: String,
    onQuery: (String) -> Unit,
) {
    if (entries.isEmpty()) {
        EmptyState(
            title = stringResource(R.string.label_manifest),
            body = stringResource(R.string.helm_manifest_empty),
        )
        return
    }
    val filtered = remember(query, entries) {
        if (query.isBlank()) {
            entries
        } else {
            entries.filter {
                it.name.contains(query, true) || it.kind.contains(query, true)
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        SearchField(
            value = query,
            onValueChange = onQuery,
            placeholder = stringResource(R.string.label_search_manifest),
            modifier = Modifier.cardGutter(),
        )
        if (filtered.isEmpty()) {
            EmptyState(
                title = stringResource(R.string.state_no_matches),
                body = stringResource(R.string.helm_manifest_no_matches, query),
                actionLabel = stringResource(R.string.action_clear),
                onAction = { onQuery("") },
            )
        } else {
            // One rounded group, drawn per item so a chart with hundreds of objects stays lazy.
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = Spacing.RowVertical, bottom = ListBottomPadding),
            ) {
                itemsIndexed(filtered) { index, entry ->
                    if (index > 0) {
                        ListDivider(Modifier.lazyGroupSegment(first = false, last = false))
                    }
                    ListItem(
                        headlineContent = { Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            SecondaryText(
                                listOfNotNull(entry.kind, entry.namespace, entry.apiVersion).joinToString(" · "),
                            )
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.lazyGroupSegment(
                            first = index == 0,
                            last = index == filtered.lastIndex,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun ManifestYaml(manifest: CodeDocument) {
    if (manifest.text.isBlank()) {
        EmptyState(
            title = stringResource(R.string.label_manifest),
            body = stringResource(R.string.helm_manifest_empty),
        )
        return
    }
    val scroll = rememberScrollState()
    val width = rememberCodeWidth(manifest)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = Spacing.RowVertical, bottom = ListBottomPadding),
    ) {
        codeLines(manifest, scroll, width)
    }
}

@Composable
private fun HistoryTab(
    history: List<HelmRelease>,
    onPick: (HelmRelease) -> Unit,
) {
    if (history.isEmpty()) {
        EmptyState(
            title = stringResource(R.string.label_history),
            body = stringResource(R.string.helm_empty_body),
        )
        return
    }
    LazyColumn(contentPadding = PaddingValues(bottom = ListBottomPadding)) {
        items(history, key = { it.secretName }) { revision ->
            // Each revision is its own tappable card; the tile carries the revision's status tone
            // so a failed upgrade stands out in the timeline without reading every line.
            RowCard(onClick = { onPick(revision) }) {
                Row(
                    modifier = Modifier.padding(Spacing.CardPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconTile(icon = Icons.Filled.History, tone = revision.health().tone, size = 36.dp)
                    Spacer(Modifier.width(Spacing.ChipPadding))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.label_history_revision, revision.revision),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        SecondaryText(
                            listOfNotNull(
                                revision.status.takeIf { it.isNotBlank() },
                                revision.chartVersion.takeIf { it.isNotBlank() }?.let { "chart $it" },
                                humanAge(revision.updated),
                            ).joinToString(" · "),
                        )
                        if (revision.description.isNotBlank()) {
                            SecondaryText(revision.description, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/** The release notes: selectable text in a rounded pane that scrolls on its own. */
@Composable
private fun NotesBlock(text: String) {
    // A rounded code pane inside the screen gutter, on the raised surface with a hairline, so it
    // reads as boxed content like every other card rather than a slab across the screen.
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = KubeShapes.Field,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .cardGutter(),
    ) {
        SelectionContainer {
            Box(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(Spacing.CardPadding),
            ) {
                MonoText(text, fontSize = 11.sp)
            }
        }
    }
}

/* -------------------------------------------------------------------------------------------- */
/* Long documents, one line per lazy item                                                        */
/* -------------------------------------------------------------------------------------------- */

/** The type of every line of a manifest or values document; the same face `MonoText` draws at 11 sp. */
private val CodeStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 11.sp,
    lineHeight = 11.sp * 1.35f,
)

/**
 * Added to the measured width of the longest line. The longest line is picked by character count,
 * and a shorter line with wider glyphs may need a little more than it.
 */
private val CodeWidthSlack = 24.dp

/**
 * The width every line of [document] is drawn at: that of its longest line. All lines share one
 * horizontal scroll position, which only holds together while they are equally wide.
 */
@Composable
private fun rememberCodeWidth(document: CodeDocument): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(document, density) {
        val longest = measurer.measure(
            text = document.longestLine,
            style = CodeStyle,
            softWrap = false,
            maxLines = 1,
        )
        with(density) { longest.size.width.toDp() } + CodeWidthSlack
    }
}

/**
 * Emits [document] as one lazy item per line, joined into a single rounded pane.
 *
 * A manifest can run to thousands of lines; as one text block all of them are measured before the
 * first is drawn. Here only the lines on screen exist. They scroll sideways together through
 * [scroll], and [width] comes from [rememberCodeWidth]. Text cannot be selected across lines this
 * way, which is why each document also has a copy action.
 */
private fun LazyListScope.codeLines(document: CodeDocument, scroll: ScrollState, width: Dp) {
    val lines = document.lines
    itemsIndexed(lines, contentType = { _, _ -> CODE_LINE_CONTENT }) { index, line ->
        val first = index == 0
        val last = index == lines.lastIndex
        Box(
            Modifier
                .lazyGroupSegment(first = first, last = last)
                .fillMaxWidth()
                .horizontalScroll(scroll)
                .padding(
                    start = Spacing.CardPadding,
                    end = Spacing.CardPadding,
                    top = if (first) Spacing.ChipPadding else 0.dp,
                    bottom = if (last) Spacing.ChipPadding else 0.dp,
                ),
        ) {
            Text(
                text = line,
                modifier = Modifier.width(width),
                style = CodeStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
        }
    }
}

/** Lets the lazy list reuse one line's composition for the next line scrolled in. */
private const val CODE_LINE_CONTENT = "code-line"

/**
 * Draws one item of a lazily rendered `ListGroup`: the rounded raised card with its hairline,
 * sliced so that consecutive items join into a single card.
 *
 * `ListGroup` itself takes one composable lambda, which would force every row of a long list (a
 * chart's flattened values, a release's objects) to compose at once. Here each item paints only
 * its own band of the shared outline: the rounded rect is drawn taller than the item and clipped,
 * so a middle item shows just the two side rules, the [first] the top corners and the [last] the
 * bottom corners. A single item with both flags set is a complete card.
 */
@Composable
private fun Modifier.lazyGroupSegment(first: Boolean, last: Boolean): Modifier {
    val fill = MaterialTheme.colorScheme.surfaceContainerLow
    val line = MaterialTheme.colorScheme.outlineVariant
    return this
        .padding(horizontal = Spacing.ScreenPadding)
        .clipToBounds()
        .drawBehind {
            val radius = Radius.Large.toPx()
            val stroke = 1.dp.toPx()
            val top = if (first) stroke / 2 else -(radius + stroke)
            val bottom = if (last) size.height - stroke / 2 else size.height + radius + stroke
            val corner = CornerRadius(radius, radius)
            drawRoundRect(
                color = fill,
                topLeft = Offset(0f, top),
                size = Size(size.width, bottom - top),
                cornerRadius = corner,
            )
            drawRoundRect(
                color = line,
                topLeft = Offset(stroke / 2, top),
                size = Size(size.width - stroke, bottom - top),
                cornerRadius = corner,
                style = Stroke(width = stroke),
            )
        }
}

/* -------------------------------------------------------------------------------------------- */
/* Dialogs                                                                                       */
/* -------------------------------------------------------------------------------------------- */

@Composable
private fun UninstallDialog(
    releaseName: String,
    onDismiss: () -> Unit,
    onConfirm: (Boolean) -> Unit,
) {
    var deleteResources by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.helm_uninstall_title, releaseName)) },
        text = {
            Column {
                Text(stringResource(R.string.helm_uninstall_warning))
                Spacer(Modifier.size(Spacing.ChipPadding))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.helm_uninstall_delete_resources),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Switch(checked = deleteResources, onCheckedChange = { deleteResources = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(deleteResources) },
            ) {
                Text(
                    text = stringResource(R.string.action_uninstall),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/** What an uninstall could not remove. Closing it by any means leaves the screen with it. */
@Composable
private fun UninstallResultDialog(problems: List<String>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(pluralStringResource(R.plurals.helm_uninstall_problem_count, problems.size, problems.size))
        },
        text = {
            LazyColumn(Modifier.padding(top = Spacing.RowVertical)) {
                items(problems) { problem ->
                    Row(Modifier.padding(vertical = 2.dp)) {
                        Text("• ", color = MaterialTheme.colorScheme.error)
                        Text(problem, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) }
        },
    )
}
