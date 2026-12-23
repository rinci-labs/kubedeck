package dev.rafa.kubemobile.ui.events

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import dev.rafa.kubemobile.R
import dev.rafa.kubemobile.ops.ResourceHealth
import dev.rafa.kubemobile.ui.AppViewModel
import dev.rafa.kubemobile.ui.KubeShapes
import dev.rafa.kubemobile.ui.ListBottomPadding
import dev.rafa.kubemobile.ui.Routes
import dev.rafa.kubemobile.ui.SessionState
import dev.rafa.kubemobile.ui.Spacing
import dev.rafa.kubemobile.ui.cardGutter
import dev.rafa.kubemobile.ui.components.BottomBarScreen
import dev.rafa.kubemobile.ui.components.ConnectionGate
import dev.rafa.kubemobile.ui.components.DetailTopBar
import dev.rafa.kubemobile.ui.components.EmptyState
import dev.rafa.kubemobile.ui.components.ErrorState
import dev.rafa.kubemobile.ui.components.IconTile
import dev.rafa.kubemobile.ui.components.InlineBanner
import dev.rafa.kubemobile.ui.components.LoadingState
import dev.rafa.kubemobile.ui.components.NamespaceChip
import dev.rafa.kubemobile.ui.components.NamespaceSheet
import dev.rafa.kubemobile.ui.components.SectionHeader
import dev.rafa.kubemobile.ui.copyToClipboard
import dev.rafa.kubemobile.ui.detail.EventCard
import dev.rafa.kubemobile.ui.namespaceLabel
import dev.rafa.kubemobile.ui.navigateToTop
import dev.rafa.kubemobile.ui.screenViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventsScreen(app: AppViewModel, navController: NavController) {
    val vm = screenViewModel(app) { a, _ -> EventsViewModel(a) }
    val state by vm.state.collectAsStateWithLifecycle()
    val sessionState by app.sessionState.collectAsStateWithLifecycle()
    val namespaces by app.namespaces.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var scopeSheet by remember { mutableStateOf(false) }
    val connected = sessionState is SessionState.Ready

    // Keyed on the session: the feed loads once a connection is ready, and `start` reads it again
    // when the cluster behind it is no longer the one the feed came from.
    LaunchedEffect(sessionState) {
        if (connected) vm.start()
    }

    BottomBarScreen(
        topBar = {
            // No back arrow: Events is a bottom-bar destination, not a screen pushed onto another.
            DetailTopBar(
                title = stringResource(R.string.events_title),
                subtitle = if (connected && !state.loading) {
                    pluralStringResource(R.plurals.events_count, state.rows.size, state.rows.size)
                } else {
                    null
                },
                actions = {
                    IconButton(onClick = { context.copyToClipboard("events", vm.copyText()) }) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = stringResource(R.string.action_copy),
                        )
                    }
                    IconButton(onClick = vm::refresh) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.action_refresh),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                !connected -> ConnectionGate(
                    state = sessionState,
                    onRetry = { app.connectInBackground(it) },
                    onGoToClusters = { navController.navigateToTop(Routes.CLUSTERS) },
                )

                else -> Column {
                    // The scope and the filters stay above every state below, including "loading"
                    // and "nothing found": they are how the user gets out of an empty result.
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = Spacing.ScreenPadding,
                                end = Spacing.ScreenPadding,
                                top = Spacing.TopBarToContent,
                            ),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.ItemGap),
                        verticalArrangement = Arrangement.spacedBy(Spacing.TightGap),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        NamespaceChip(
                            label = namespaceLabel(state.scope),
                            onClick = { scopeSheet = true },
                        )
                        // Pill filters, like the site's badges: the selected one sits on the mint
                        // wash. "All" and "Warnings" are one choice; grouping is a switch of its own.
                        FilterChip(
                            shape = KubeShapes.Pill,
                            selected = !state.warningsOnly,
                            onClick = { vm.setWarningsOnly(false) },
                            label = { Text(stringResource(R.string.events_filter_all)) },
                        )
                        FilterChip(
                            shape = KubeShapes.Pill,
                            selected = state.warningsOnly,
                            onClick = { vm.setWarningsOnly(true) },
                            label = { Text(stringResource(R.string.events_filter_warnings)) },
                        )
                        FilterChip(
                            shape = KubeShapes.Pill,
                            selected = state.grouped,
                            onClick = { vm.setGrouped(!state.grouped) },
                            label = { Text(stringResource(R.string.events_group_by_object)) },
                        )
                    }
                    if (state.capped) {
                        InlineBanner(
                            title = stringResource(R.string.events_capped_title, EventsViewModel.MAX_EVENTS),
                            message = stringResource(R.string.events_capped_body),
                            tone = ResourceHealth.Tone.WARN,
                            modifier = Modifier.cardGutter(),
                        )
                    }
                    // A refresh that failed keeps the events of the last good read. Without this
                    // the user would go on reading them as current.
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
                            title = stringResource(R.string.events_empty_title),
                            body = stringResource(R.string.events_empty_body),
                            icon = { IconTile(icon = Icons.Filled.Event, size = 48.dp) },
                        )

                        else -> PullToRefreshBox(
                            isRefreshing = state.refreshing,
                            onRefresh = vm::refresh,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            LazyColumn(
                                contentPadding = PaddingValues(bottom = ListBottomPadding),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                if (state.grouped) {
                                    state.groups.forEach { group ->
                                        item(key = "g-${group.label}") {
                                            SectionHeader("${group.rows.size}× ${group.label}")
                                        }
                                        // EventCard is its own rounded card with the gutter and
                                        // an 8 dp rhythm, so stacked events need no divider.
                                        items(group.rows, key = { it.uid }) { row ->
                                            EventCard(row.object_)
                                        }
                                    }
                                } else {
                                    items(state.rows, key = { it.uid }) { row ->
                                        EventCard(row.object_)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (scopeSheet) {
        NamespaceSheet(
            // When the namespace list itself is denied, the ones seen in the feed still let the
            // user narrow it.
            namespaces = namespaces.ifEmpty { vm.namespacesInFeed() },
            selected = setOfNotNull(state.scope),
            onSelectionChange = { chosen ->
                vm.setScope(chosen.firstOrNull())
                scopeSheet = false
            },
            onDismiss = { scopeSheet = false },
            defaultNamespace = app.activeProfile?.namespace,
        )
    }
}
