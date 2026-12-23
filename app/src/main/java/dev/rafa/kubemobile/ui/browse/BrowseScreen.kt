package dev.rafa.kubemobile.ui.browse

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import dev.rafa.kubemobile.R
import dev.rafa.kubemobile.k8s.ApiCatalog
import dev.rafa.kubemobile.k8s.ApiResource
import dev.rafa.kubemobile.ui.KubeShapes
import dev.rafa.kubemobile.ui.Spacing
import dev.rafa.kubemobile.ui.cardGutter
import dev.rafa.kubemobile.ui.ListBottomPadding
import dev.rafa.kubemobile.ui.ALL_NAMESPACES
import dev.rafa.kubemobile.ui.AppViewModel
import dev.rafa.kubemobile.ui.GitOpsTab
import dev.rafa.kubemobile.ui.Routes
import dev.rafa.kubemobile.ui.SessionState
import dev.rafa.kubemobile.ui.components.BottomBarScreen
import dev.rafa.kubemobile.ui.components.EmptyState
import dev.rafa.kubemobile.ui.components.ConnectionGate
import dev.rafa.kubemobile.ui.components.DetailTopBar
import dev.rafa.kubemobile.ui.components.IconTile
import dev.rafa.kubemobile.ui.components.InfoChip
import dev.rafa.kubemobile.ui.components.ListDivider
import dev.rafa.kubemobile.ui.components.ListGroup
import dev.rafa.kubemobile.ui.components.NamespaceChip
import dev.rafa.kubemobile.ui.components.NamespaceSheet
import dev.rafa.kubemobile.ui.components.SearchField
import dev.rafa.kubemobile.ui.components.SecondaryText
import dev.rafa.kubemobile.ui.namespaceLabel
import dev.rafa.kubemobile.ui.navigateToTop
import dev.rafa.kubemobile.ui.routeKey

/** The kinds a Kubernetes engineer reaches for first, resolved against the live catalog. */
private val COMMON_PLURALS = listOf(
    "pods",
    "deployments",
    "statefulsets",
    "daemonsets",
    "replicasets",
    "jobs",
    "cronjobs",
    "services",
    "endpoints",
    "ingresses",
    "configmaps",
    "secrets",
    "persistentvolumeclaims",
    "persistentvolumes",
    "storageclasses",
    "serviceaccounts",
    "roles",
    "rolebindings",
    "clusterroles",
    "clusterrolebindings",
    "nodes",
    "namespaces",
    "events",
)

/** Which half of a resource's scope the user wants to see. */
private enum class ScopeFilter { ALL, NAMESPACED, CLUSTER }

/** One API group as rendered by the collapsed section list. */
private data class GroupSection(
    val name: String,
    val label: String,
    val resources: List<ApiResource>,
)

/**
 * The discovery catalog arranged the way Browse shows it. Built once per catalog: grouping and
 * sorting a cluster's kinds (hundreds, with many CRDs installed) is too much to repeat for every
 * letter typed into the filter.
 */
private class CatalogSections(
    val catalog: ApiCatalog,
    val common: List<ApiResource>,
    val groups: List<GroupSection>,
    val loose: List<ApiResource>,
    val core: List<ApiResource>,
)

private fun sectionsOf(catalog: ApiCatalog): CatalogSections {
    val byGroup = catalog.resources
        .filter { !it.isCore }
        .groupBy { it.group }
    val groups = catalog.groups
        .sortedBy { it.name }
        .mapNotNull { group ->
            val resources = byGroup[group.name]
                .orEmpty()
                .filter { it.version == group.preferredVersion }
                .sortedBy { it.kind }
            if (resources.isEmpty()) null else GroupSection(group.name, group.name, resources)
        }
    // A grouped kind whose group document was missing still has to be reachable. What is already
    // in a section is looked up by identity in a set, not by scanning every section per kind.
    val sectioned = HashSet<Pair<String, String>>()
    groups.forEach { section -> section.resources.forEach { sectioned += it.group to it.name } }
    return CatalogSections(
        catalog = catalog,
        common = COMMON_PLURALS.mapNotNull { catalog.forResource(it) },
        groups = groups,
        loose = catalog.resources
            .filter { !it.isCore && (it.group to it.name) !in sectioned }
            .sortedBy { it.kind },
        core = catalog.resources.filter { it.isCore }.sortedBy { it.kind },
    )
}

/** The sections after the search, scope and group filters; what the list actually draws. */
private class VisibleCatalog(
    val recent: List<ApiResource>,
    val common: List<ApiResource>,
    val groups: List<Pair<GroupSection, List<ApiResource>>>,
    val loose: List<ApiResource>,
    val core: List<ApiResource>,
) {
    val isEmpty: Boolean
        get() = recent.isEmpty() && common.isEmpty() && groups.isEmpty() && loose.isEmpty() && core.isEmpty()
}

private fun CatalogSections.visible(
    query: String,
    scope: ScopeFilter,
    groupFilter: Set<String>,
    recentKeys: List<String>,
): VisibleCatalog {
    fun keep(resource: ApiResource): Boolean {
        if (!matchesScope(resource, scope)) return false
        if (groupFilter.isNotEmpty() && resource.group !in groupFilter) return false
        return matches(resource, query)
    }
    return VisibleCatalog(
        recent = recentKeys.mapNotNull { catalog.forResource(keyPlural(it), keyGroup(it)) }.filter { keep(it) },
        common = common.filter { keep(it) },
        groups = groups
            .map { section -> section to section.resources.filter { keep(it) } }
            .filter { it.second.isNotEmpty() },
        loose = loose.filter { keep(it) },
        core = core.filter { keep(it) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseScreen(app: AppViewModel, navController: NavController) {
    val sessionState by app.sessionState.collectAsStateWithLifecycle()
    val session = (sessionState as? SessionState.Ready)?.session
    val catalog = (sessionState as? SessionState.Ready)?.catalog

    // Filters are remembered across configuration changes; the recent list is derived from the
    // app-scoped memory so it reflects what was actually opened.
    var filter by rememberSaveable { mutableStateOf("") }
    var scope by rememberSaveable { mutableStateOf(ScopeFilter.ALL) }
    var groupFilter by rememberSaveable { mutableStateOf(emptySet<String>()) }
    var expandedGroups by rememberSaveable { mutableStateOf(emptySet<String>()) }
    var filterSheet by remember { mutableStateOf(false) }

    // A reload of the catalog (discovery refresh) must recompute the sections, so key on it; the
    // recent list also changes when another screen records an opened kind, which is why Browse
    // observes recentVersion rather than reading the map once.
    val catalogVersion = catalog?.resources?.size ?: 0
    val recentVersion by app.recentVersion.collectAsStateWithLifecycle()
    val recentKeys = remember(catalogVersion, recentVersion, session?.profile?.id) {
        app.recentResourceKeys(session?.profile?.id)
    }

    val namespaces by app.namespaces.collectAsStateWithLifecycle()
    var namespaceSheet by remember { mutableStateOf(false) }
    val clusterId = session?.profile?.id
    // What the user chose here, if anything. Until then Browse names the profile's own namespace,
    // because that is where a resource list opens when nothing was chosen; saying "All namespaces"
    // above a list that then opens in `default` was simply wrong.
    var chosenNamespace by remember(clusterId) { mutableStateOf(app.browseNamespace(clusterId)) }
    val namespace = chosenNamespace ?: session?.profile?.displayNamespace

    BottomBarScreen(
        topBar = {
            // The cluster is what the catalog below belongs to, so it is the bar's second line,
            // not a label in the slot where a bar's buttons go.
            DetailTopBar(
                title = stringResource(R.string.browse_title),
                subtitle = session?.profile?.name,
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding)) {
            when {
                session == null || catalog == null -> ConnectionGate(
                    state = sessionState,
                    onRetry = { app.connectInBackground(it) },
                    onGoToClusters = { navController.navigateToTop(Routes.CLUSTERS) },
                )

                else -> {
                    val query = filter.trim().lowercase()

                    // The arrangement depends on the catalog alone and the filtered lists on the
                    // filters alone, so typing re-runs only the cheap second step.
                    val sections = remember(catalog) { sectionsOf(catalog) }
                    val visible = remember(sections, query, scope, groupFilter, recentKeys) {
                        sections.visible(query, scope, groupFilter, recentKeys)
                    }
                    val recent = visible.recent
                    val visibleCommon = visible.common
                    val visibleLoose = visible.loose
                    val visibleCore = visible.core
                    val visibleGroups = visible.groups

                    val anyMatch = !visible.isEmpty
                    val filtering = query.isNotEmpty() || scope != ScopeFilter.ALL || groupFilter.isNotEmpty()

                    Column {
                        BrowseNamespaceRow(
                            namespace = namespace,
                            namespaceCount = namespaces.size,
                            onOpen = { namespaceSheet = true },
                        )
                        SearchField(
                            value = filter,
                            onValueChange = { filter = it },
                            placeholder = stringResource(R.string.browse_filter_hint),
                            modifier = Modifier.padding(
                                horizontal = Spacing.ScreenPadding,
                                vertical = Spacing.ItemGap,
                            ),
                        )
                        BrowseFilterRow(
                            scope = scope,
                            onScope = { scope = it },
                            groupCount = groupFilter.size,
                            onOpenGroups = { filterSheet = true },
                        )

                        if (!anyMatch) {
                            EmptyState(
                                title = stringResource(R.string.state_no_matches),
                                body = stringResource(R.string.browse_no_matches_body),
                                actionLabel = stringResource(R.string.action_clear_filters),
                                onAction = {
                                    filter = ""
                                    scope = ScopeFilter.ALL
                                    groupFilter = emptySet()
                                },
                            )
                        } else {
                            LazyColumn(contentPadding = PaddingValues(bottom = ListBottomPadding)) {
                                // Only shown when nothing is filtered: the dashboard tiles are the
                                // landing content of this tab.
                                if (!filtering) {
                                    item(key = "dash") { DashboardGrid(app, navController) }
                                }

                                // Each section is one rounded group of rows. The lists are bounded by
                                // the discovery catalog (tens of kinds), so a group per item keeps
                                // the card intact without giving up meaningful laziness.
                                if (recent.isNotEmpty() && query.isEmpty()) {
                                    item(key = "hdr-recent") {
                                        CatalogHeader(stringResource(R.string.label_recent))
                                    }
                                    item(key = "sec-recent") {
                                        CatalogGroup(recent) { open(app, navController, it) }
                                    }
                                }

                                if (visibleCommon.isNotEmpty()) {
                                    item(key = "hdr-common") {
                                        CatalogHeader(stringResource(R.string.label_common))
                                    }
                                    item(key = "sec-common") {
                                        CatalogGroup(visibleCommon) { open(app, navController, it) }
                                    }
                                }

                                if (visibleGroups.isNotEmpty()) {
                                    item(key = "hdr-groups") {
                                        CatalogHeader(stringResource(R.string.label_api_groups))
                                    }
                                    // One card per API group: the header row toggles, and the kinds
                                    // unfold inside the same card so the grouping stays visible.
                                    items(
                                        visibleGroups,
                                        key = { (section, _) -> "group-${section.name}" },
                                    ) { (section, resources) ->
                                        GroupCard(
                                            section = section,
                                            resources = resources,
                                            expanded = section.name in expandedGroups,
                                            onToggle = {
                                                expandedGroups = if (section.name in expandedGroups) {
                                                    expandedGroups - section.name
                                                } else {
                                                    expandedGroups + section.name
                                                }
                                            },
                                            onOpen = { open(app, navController, it) },
                                        )
                                    }
                                }

                                if (visibleLoose.isNotEmpty()) {
                                    item(key = "hdr-crd") {
                                        CatalogHeader(stringResource(R.string.label_custom_resources))
                                    }
                                    item(key = "sec-crd") {
                                        CatalogGroup(visibleLoose) { open(app, navController, it) }
                                    }
                                }

                                if (visibleCore.isNotEmpty()) {
                                    item(key = "hdr-core") {
                                        CatalogHeader(stringResource(R.string.label_core))
                                    }
                                    item(key = "sec-core") {
                                        CatalogGroup(visibleCore) { open(app, navController, it) }
                                    }
                                }
                            }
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
                val value = chosen.firstOrNull() ?: ALL_NAMESPACES
                chosenNamespace = value
                app.rememberBrowseNamespace(clusterId, value)
                namespaceSheet = false
            },
            onDismiss = { namespaceSheet = false },
            defaultNamespace = app.activeProfile?.namespace,
            description = stringResource(R.string.browse_namespace_body),
        )
    }

    if (filterSheet && catalog != null) {
        val groups = remember(catalog) { catalog.groups.map { it.name }.sorted() }
        GroupFilterSheet(
            groups = groups,
            selected = groupFilter,
            onToggle = { name ->
                groupFilter = if (name in groupFilter) groupFilter - name else groupFilter + name
            },
            onClear = { groupFilter = emptySet() },
            onDismiss = { filterSheet = false },
        )
    }
}

private fun open(app: AppViewModel, navController: NavController, resource: ApiResource) {
    val clusterId = app.session?.profile?.id
    // A namespace chosen on Browse rides along, so the list opens on it without the user having to
    // reselect it. With no choice made here there is nothing to hand over, and the list keeps the
    // namespace it remembers for this kind instead of having it wiped.
    val chosen = app.browseNamespace(clusterId)
    if (resource.namespaced && chosen != null) {
        app.rememberNamespace(resource.routeKey(), clusterId, chosen)
    }
    app.rememberOpenedKind(clusterId, resource.routeKey())
    navController.navigate(Routes.resourceList(resource.routeKey()))
}

/** `resourceKey` is `group|version|plural|kind`; Recent stores it, the catalog is keyed by parts. */
private fun keyPlural(key: String): String = key.split("|").getOrNull(2).orEmpty()

private fun keyGroup(key: String): String = key.split("|").getOrNull(0).orEmpty()

private fun matches(resource: ApiResource, query: String): Boolean {
    if (query.isEmpty()) return true
    return resource.kind.lowercase().contains(query) ||
        resource.name.lowercase().contains(query) ||
        resource.group.lowercase().contains(query) ||
        resource.shortNames.any { it.lowercase().contains(query) } ||
        resource.categories.any { it.lowercase().contains(query) }
}

private fun matchesScope(resource: ApiResource, scope: ScopeFilter): Boolean = when (scope) {
    ScopeFilter.ALL -> true
    ScopeFilter.NAMESPACED -> resource.namespaced
    ScopeFilter.CLUSTER -> !resource.namespaced
}

/* -------------------------------------------------------------------------------------------- */
/* Header blocks                                                                                 */
/* -------------------------------------------------------------------------------------------- */

@Composable
private fun BrowseNamespaceRow(
    namespace: String?,
    namespaceCount: Int,
    onOpen: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(
                start = Spacing.ScreenPadding,
                end = Spacing.ScreenPadding,
                top = Spacing.TopBarToContent,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Bounded by what the count leaves, so a long namespace ends in an ellipsis.
        NamespaceChip(
            label = namespaceLabel(namespace),
            onClick = onOpen,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.size(Spacing.ItemGap))
        SecondaryText(
            text = pluralStringResource(R.plurals.browse_namespace_count, namespaceCount, namespaceCount),
            maxLines = 1,
        )
    }
}

@Composable
private fun BrowseFilterRow(
    scope: ScopeFilter,
    onScope: (ScopeFilter) -> Unit,
    groupCount: Int,
    onOpenGroups: () -> Unit,
) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .cardGutter(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.ItemGap),
        verticalArrangement = Arrangement.spacedBy(Spacing.TightGap),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        ScopeFilter.entries.forEach { entry ->
            FilterChip(
                shape = KubeShapes.Pill,
                selected = scope == entry,
                onClick = { onScope(entry) },
                label = {
                    Text(
                        text = stringResource(
                            when (entry) {
                                ScopeFilter.ALL -> R.string.browse_scope_all
                                ScopeFilter.NAMESPACED -> R.string.browse_namespaced
                                ScopeFilter.CLUSTER -> R.string.browse_cluster_scoped
                            },
                        ),
                        maxLines = 1,
                    )
                },
            )
        }
        FilterChip(
            shape = KubeShapes.Pill,
            selected = groupCount > 0,
            onClick = onOpenGroups,
            label = {
                Text(
                    text = if (groupCount > 0) {
                        stringResource(R.string.browse_groups_count, groupCount)
                    } else {
                        stringResource(R.string.browse_groups)
                    },
                    maxLines = 1,
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.FilterList,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            },
        )
    }
}

/** Sentence-case section label in muted text, sitting above its rounded group. */
@Composable
private fun CatalogHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(
            start = Spacing.ScreenPadding,
            end = Spacing.ScreenPadding,
            top = Spacing.ContentInset,
            bottom = Spacing.ItemGap,
        ),
    )
}

/** A run of kinds in one rounded card, inset dividers between rows. */
@Composable
private fun CatalogGroup(resources: List<ApiResource>, onOpen: (ApiResource) -> Unit) {
    ListGroup {
        resources.forEachIndexed { index, resource ->
            if (index > 0) ListDivider()
            CatalogRow(resource) { onOpen(resource) }
        }
    }
}

/**
 * One API group as its own card: the header row toggles, and when expanded the group's kinds unfold
 * below it inside the same card.
 */
@Composable
private fun GroupCard(
    section: GroupSection,
    resources: List<ApiResource>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpen: (ApiResource) -> Unit,
) {
    ListGroup(Modifier.padding(vertical = Spacing.RowVertical)) {
        ListItem(
            headlineContent = {
                Text(
                    text = section.label,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                SecondaryText(
                    text = pluralStringResource(
                        R.plurals.browse_group_kind_count,
                        section.resources.size,
                        section.resources.size,
                    ),
                    maxLines = 1,
                )
            },
            trailingContent = {
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.clickable(onClick = onToggle),
        )
        if (expanded) {
            resources.forEach { resource ->
                ListDivider()
                CatalogRow(resource) { onOpen(resource) }
            }
        }
    }
}

@Composable
private fun CatalogRow(resource: ApiResource, onClick: () -> Unit) {
    ListItem(
        headlineContent = {
            Text(
                text = resource.kind,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            SecondaryText(resource.qualified, maxLines = 1)
        },
        trailingContent = {
            if (!resource.namespaced) {
                // A small pill, not a word: cluster-scoped is the exception, so it is marked and
                // everything else stays quiet.
                InfoChip(label = stringResource(R.string.browse_cluster_scoped))
            }
        },
        // Transparent so the row sits on its group's raised surface instead of painting over it.
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun DashboardGrid(app: AppViewModel, navController: NavController) {
    val entries = listOf(
        gitOpsEntry(GitOpsTab.HELM, R.string.browse_helm, R.string.browse_helm_body, Icons.Filled.Hub),
        gitOpsEntry(GitOpsTab.FLUX, R.string.flux_title, R.string.browse_gitops_flux_body, Icons.Filled.AccountTree),
        gitOpsEntry(GitOpsTab.ARGO, R.string.argo_title, R.string.browse_gitops_argo_body, Icons.Filled.Apps),
        DashEntry(Routes.EVENTS, R.string.browse_events, R.string.browse_events_body, Icons.Filled.Event),
        DashEntry(Routes.SETTINGS, R.string.browse_settings, R.string.browse_settings_body, Icons.Filled.Settings),
    )
    Column(
        Modifier.padding(
            start = Spacing.ScreenPadding,
            end = Spacing.ScreenPadding,
            top = Spacing.ContentInset,
        ),
    ) {
        Text(
            text = stringResource(R.string.label_dashboards),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = Spacing.ItemGap),
        )
        entries.chunked(2).forEach { row ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(Spacing.ItemGap),
            ) {
                row.forEach { entry ->
                    // Card's own onClick clips the ripple to the rounded corners; equal height per
                    // row keeps a one-line body from leaving a ragged pair.
                    Card(
                        onClick = { navController.navigateToTop(entry.route, restore = entry.restore) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        shape = KubeShapes.Card,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(Modifier.padding(Spacing.CardPadding)) {
                            IconTile(icon = entry.icon, size = 36.dp)
                            Spacer(Modifier.size(Spacing.ChipPadding))
                            Text(
                                text = stringResource(entry.titleRes),
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.size(2.dp))
                            SecondaryText(stringResource(entry.bodyRes), maxLines = 2)
                        }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.size(Spacing.ItemGap))
        }
    }
}

private data class DashEntry(
    val route: String,
    val titleRes: Int,
    val bodyRes: Int,
    val icon: ImageVector,
    /** Whether the destination tab comes back as it was left; see [navigateToTop]. */
    val restore: Boolean = true,
)

/**
 * A tile for one GitOps dashboard. It never restores the tab's saved state: that state remembers
 * whichever dashboard was open last, and the tile has to open the one it names.
 */
private fun gitOpsEntry(tab: GitOpsTab, titleRes: Int, bodyRes: Int, icon: ImageVector): DashEntry =
    DashEntry(Routes.gitops(tab), titleRes, bodyRes, icon, restore = false)

/* -------------------------------------------------------------------------------------------- */
/* Sheets                                                                                        */
/* -------------------------------------------------------------------------------------------- */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GroupFilterSheet(
    groups: List<String>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val visible = remember(query, groups) {
        if (query.isBlank()) groups else groups.filter { it.contains(query, true) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.SheetPadding),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = Spacing.SheetPadding,
                        vertical = Spacing.ItemGap,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.browse_groups),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onClear, enabled = selected.isNotEmpty()) {
                    Text(stringResource(R.string.action_clear))
                }
            }
            SearchField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.padding(
                    horizontal = Spacing.SheetPadding,
                    vertical = Spacing.ItemGap,
                ),
            )
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(visible, key = { it }) { group ->
                    ListItem(
                        headlineContent = { Text(group, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingContent = {
                            Checkbox(
                                checked = group in selected,
                                onCheckedChange = { onToggle(group) },
                            )
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable { onToggle(group) },
                    )
                }
            }
        }
    }
}
