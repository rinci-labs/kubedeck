package dev.rafa.kubemobile.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.unit.max
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import dev.rafa.kubemobile.ui.KubeShapes
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.rafa.kubemobile.R
import dev.rafa.kubemobile.ops.ResourceHealth
import dev.rafa.kubemobile.ui.ALL_NAMESPACES
import dev.rafa.kubemobile.ui.Spacing
import dev.rafa.kubemobile.ui.cardGutter
import dev.rafa.kubemobile.ui.UiError
import dev.rafa.kubemobile.ui.BottomBarScreenInsets
import dev.rafa.kubemobile.ui.copyToClipboard
import dev.rafa.kubemobile.ui.toneColors

/* -------------------------------------------------------------------------------------------- */
/* Screen shell                                                                                  */
/* -------------------------------------------------------------------------------------------- */

/**
 * Shell for the four bottom-bar destinations. The root `Scaffold` deliberately contributes no
 * system-bar insets (see `KubeApp`), so this is the single place the status bar and the horizontal
 * cutout are consumed for those screens. Owns no bottom edge: the root already reserved the bar.
 */
@Composable
fun BottomBarScreen(
    topBar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    floatingActionButton: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        topBar = topBar,
        floatingActionButton = floatingActionButton,
        snackbarHost = snackbarHost,
        contentWindowInsets = BottomBarScreenInsets,
        content = content,
    )
}

/**
 * The top bar of a screen that says one more thing about its title: the cluster a catalog belongs
 * to, the scope and size of a feed.
 *
 * A Material top bar is a fixed 64 dp, which a stacked title and subtitle outgrow at about 1.45×
 * font size and are then clipped. This bar asks for the height its two lines need at the current
 * font scale instead, and both lines end in an ellipsis rather than pushing the actions out.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailTopBar(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val subtitleStyle = MaterialTheme.typography.labelMedium
    val twoLines = !subtitle.isNullOrBlank()
    val height = if (twoLines) {
        val linesHeight = with(LocalDensity.current) {
            MaterialTheme.typography.titleLarge.lineHeight.toDp() + subtitleStyle.lineHeight.toDp()
        }
        max(TopBarMinHeight, linesHeight + TopBarLinesPadding * 2)
    } else {
        TopBarMinHeight
    }
    TopAppBar(
        modifier = modifier,
        expandedHeight = height,
        title = {
            Column {
                Text(text = title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (twoLines) {
                    Text(
                        text = subtitle.orEmpty(),
                        style = subtitleStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                    )
                }
            }
        },
        actions = actions,
    )
}

/** Material's own height for a one-line top bar; [DetailTopBar] never goes below it. */
private val TopBarMinHeight = 64.dp

/** Room kept above and below the two text lines of a [DetailTopBar] once it has to grow. */
private val TopBarLinesPadding = 8.dp

/* -------------------------------------------------------------------------------------------- */
/* Health chip                                                                                   */
/* -------------------------------------------------------------------------------------------- */

/**
 * The one status affordance used by every list row and detail header. A determinate ring is shown
 * for `PROGRESS` so a rolling update reads as "in flight" rather than "broken".
 */
@Composable
fun HealthChip(
    health: ResourceHealth,
    modifier: Modifier = Modifier,
    overallProgress: Float? = null,
) {
    val colors = toneColors(health.tone)
    val progress = health.progress ?: overallProgress
    Surface(
        modifier = modifier,
        shape = KubeShapes.Pill,
        color = colors.container,
        contentColor = colors.content,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.TightGap),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
            when {
                // A measurable ratio is the most informative: it shows how much is left to roll.
                progress != null && progress < 1f -> CircularProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 2.dp,
                    color = colors.content,
                    trackColor = colors.content.copy(alpha = 0.25f),
                )

                // In flight but unmeasurable (a Pending pod, a reconciling CR): always animate, so
                // a partially rolled-out workload can never be mistaken for a settled one.
                health.tone == ResourceHealth.Tone.PROGRESS -> CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 2.dp,
                    color = colors.content,
                )

                else -> ToneDot(health.tone)
            }
            Text(
                text = health.label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun ToneDot(tone: ResourceHealth.Tone, size: androidx.compose.ui.unit.Dp = 8.dp) {
    Box(
        modifier = Modifier
            .size(size)
            .background(toneColors(tone).content, CircleShape),
    )
}

/** Inline rollout progress bar, drawn only when there is something to show. */

/* -------------------------------------------------------------------------------------------- */
/* States                                                                                        */
/* -------------------------------------------------------------------------------------------- */

/**
 * "There is nothing to show, and that is not a failure." [content] is for what a plain sentence
 * cannot carry, such as the list of CRDs a dashboard looked for; it sits between the text and the
 * buttons.
 */
@Composable
fun EmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    StatePanel(
        title = title,
        body = body,
        modifier = modifier,
        icon = icon,
        actionLabel = actionLabel,
        onAction = onAction,
        secondaryActionLabel = secondaryActionLabel,
        onSecondaryAction = onSecondaryAction,
        content = content,
    )
}

/**
 * The one centred layout behind [EmptyState] and [ErrorState]. "Nothing here" and "it failed" must
 * differ in icon and wording only, so the title style, the text measure and the buttons live here
 * and neither state can drift from the other.
 */
@Composable
private fun StatePanel(
    title: String,
    body: String,
    modifier: Modifier,
    icon: (@Composable () -> Unit)?,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    secondaryActionLabel: String?,
    onSecondaryAction: (() -> Unit)?,
    content: (@Composable ColumnScope.() -> Unit)?,
) {
    // Deliberately not scrollable: callers place these inside LazyColumn items, where a nested
    // verticalScroll would be measured against an infinite height and throw. Centre and wrap
    // instead, so any parent (list item, Box, weighted column) gets a sane height.
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(Spacing.EmptyStatePadding),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        icon?.invoke()
        if (icon != null) Spacer(Modifier.size(Spacing.ContentInset))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.size(Spacing.ItemGap))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = EmptyStateMaxWidth),
        )
        if (content != null) {
            Spacer(Modifier.size(Spacing.ContentInset))
            content()
        }
        if ((actionLabel != null && onAction != null) ||
            (secondaryActionLabel != null && onSecondaryAction != null)
        ) {
            Spacer(Modifier.size(Spacing.SectionGap))
            // Stacked, full width, primary first: two labels side by side wrap mid-word on a
            // phone, and a stack keeps both targets large and the main path obvious.
            Column(
                modifier = Modifier.widthIn(max = EmptyStateMaxWidth).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(Spacing.ItemGap),
            ) {
                if (actionLabel != null && onAction != null) {
                    Button(
                        onClick = onAction,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text(actionLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                if (secondaryActionLabel != null && onSecondaryAction != null) {
                    OutlinedButton(
                        onClick = onSecondaryAction,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text(secondaryActionLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
}

/** Keeps empty-state copy and buttons at a readable measure on wide screens and tablets. */
private val EmptyStateMaxWidth = 360.dp

/**
 * Error surface that always shows the API server's own message plus a retry affordance. It is the
 * same panel as [EmptyState] with a red icon, so a failure never looks like a different screen.
 */
@Composable
fun ErrorState(
    error: UiError,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    StatePanel(
        title = stringResource(error.titleRes),
        body = error.message,
        modifier = modifier,
        icon = {
            IconTile(
                icon = Icons.Outlined.ErrorOutline,
                tone = ResourceHealth.Tone.BAD,
                size = 48.dp,
            )
        },
        actionLabel = stringResource(R.string.action_retry),
        onAction = onRetry,
        secondaryActionLabel = null,
        onSecondaryAction = null,
        content = content,
    )
}

/**
 * Inline failure for one section of a dashboard: the API server's own message plus a retry, sized
 * for a list row rather than a whole screen. Used where a failure must not be mistaken for "empty".
 */
@Composable
fun SectionErrorCard(
    error: UiError,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    // Like SectionCard it owns no horizontal gutter: callers place it inside their own 16 dp inset
    // so it lines up with the cards around it.
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.RowVertical),
        shape = KubeShapes.Card,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.25f)),
    ) {
        Column(Modifier.padding(Spacing.CardPadding)) {
            Text(
                text = stringResource(error.titleRes),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Spacer(Modifier.size(Spacing.TightGap))
            Text(
                text = error.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            if (onRetry != null) {
                Spacer(Modifier.size(Spacing.TightGap))
                TextButton(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
            }
        }
    }
}

@Composable
fun LoadingState(modifier: Modifier = Modifier, label: String? = null) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(Spacing.EmptyStatePadding),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        if (label != null) {
            Spacer(Modifier.size(Spacing.ContentInset))
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * A non-interactive pill for read-only facts (auth kind, TLS state, protocol). Chips would add a
 * click target that does nothing, which is worse for screen readers than static text.
 */
@Composable
fun InfoChip(
    label: String,
    modifier: Modifier = Modifier,
    tone: ResourceHealth.Tone = ResourceHealth.Tone.NEUTRAL,
) {
    val colors = toneColors(tone)
    Surface(
        modifier = modifier,
        shape = KubeShapes.Pill,
        color = colors.container,
        contentColor = colors.content,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = Spacing.TightGap),
        )
    }
}

/* -------------------------------------------------------------------------------------------- */
/* Structure                                                                                     */
/* -------------------------------------------------------------------------------------------- */

@Composable
fun SectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = KubeShapes.Card,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(vertical = Spacing.ItemGap)) {
            if (title != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.CardPadding, vertical = Spacing.RowVertical),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    trailing?.invoke()
                }
            }
            content()
        }
    }
}

/**
 * One fact of an object: what it is called and what it is.
 *
 * Short labels sit in a fixed column beside the value, so a run of rows reads as a table. A label
 * that does not fit that column on one line (label and annotation keys such as
 * `app.kubernetes.io/managed-by`) would wrap there and leave the value about 140 dp on a phone, so
 * such a row is [stacked]: the key above a full-width value that shows three lines and opens on
 * tap. Leave [stacked] null to let the label's width decide; pass a value to force either layout.
 */
@Composable
fun KeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    copyable: Boolean = false,
    monospace: Boolean = false,
    stacked: Boolean? = null,
) {
    val labelStyle = MaterialTheme.typography.bodySmall
    val valueStyle = if (monospace) labelStyle.copy(fontFamily = FontFamily.Monospace) else labelStyle
    if (stacked ?: !fitsLabelColumn(label, labelStyle)) {
        StackedKeyValueRow(label, value, labelStyle, valueStyle, copyable, modifier)
        return
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.CardPadding, vertical = KeyValueRowVertical),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = labelStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(KeyValueLabelWidth),
        )
        Text(
            text = value,
            style = valueStyle,
            modifier = Modifier.weight(1f),
        )
        if (copyable) CopyValueButton(label, value)
    }
}

/** The key over its value; a value longer than [STACKED_VALUE_LINES] lines opens and closes on tap. */
@Composable
private fun StackedKeyValueRow(
    label: String,
    value: String,
    labelStyle: TextStyle,
    valueStyle: TextStyle,
    copyable: Boolean,
    modifier: Modifier,
) {
    var expanded by remember(value) { mutableStateOf(false) }
    // Only a value that was actually cut is tappable, so short rows do not announce an action
    // that would change nothing.
    var cut by remember(value) { mutableStateOf(false) }
    val toggle = if (expanded || cut) {
        Modifier.clickable(
            onClickLabel = stringResource(if (expanded) R.string.value_show_less else R.string.value_show_all),
        ) { expanded = !expanded }
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(toggle)
            .padding(horizontal = Spacing.CardPadding, vertical = KeyValueRowVertical),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = label,
                style = labelStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(2.dp))
            Text(
                text = value,
                style = valueStyle,
                maxLines = if (expanded) Int.MAX_VALUE else STACKED_VALUE_LINES,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { layout -> if (!expanded) cut = layout.hasVisualOverflow },
            )
        }
        if (copyable) CopyValueButton(label, value)
    }
}

@Composable
private fun CopyValueButton(label: String, value: String) {
    val context = LocalContext.current
    IconButton(
        onClick = { context.copyToClipboard(label, value) },
        modifier = Modifier.size(32.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.ContentCopy,
            contentDescription = stringResource(R.string.action_copy_named, label),
            modifier = Modifier.size(16.dp),
        )
    }
}

/** Whether [label] fits the label column of a [KeyValueRow] on one line at the current font scale. */
@Composable
private fun fitsLabelColumn(label: String, style: TextStyle): Boolean {
    // The answer is remembered here, so the measurer's own cache would only cost memory per row.
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val columnWidth = with(LocalDensity.current) { KeyValueLabelWidth.roundToPx() }
    return remember(label, style, columnWidth, measurer) {
        measurer.measure(text = label, style = style, softWrap = false, maxLines = 1).size.width <= columnWidth
    }
}

/** The label column of a side-by-side [KeyValueRow]. */
private val KeyValueLabelWidth = 124.dp

private val KeyValueRowVertical = 6.dp

/** How much of a stacked value shows before it is tapped open. */
private const val STACKED_VALUE_LINES = 3

/**
 * The one tab strip: every multi-section surface in the app uses it — object detail, Helm release
 * and GitOps all render through here, so their tab rows are identical by construction.
 *
 * Tabs are pills, matching the landing site's segmented nav: the selected tab sits on the soft mint
 * wash, the rest are quiet outlined text. The row scrolls horizontally, so eight object-detail tabs
 * or a large accessibility font never clip a label.
 */
@Composable
fun TabStrip(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (tabs.isEmpty()) return
    val selected = selectedIndex.coerceIn(0, tabs.lastIndex)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = Spacing.ItemGap),
        horizontalArrangement = Arrangement.spacedBy(Spacing.ItemGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEachIndexed { index, text ->
            val isSelected = index == selected
            Surface(
                shape = KubeShapes.Pill,
                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                contentColor = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                border = if (isSelected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .clip(KubeShapes.Pill)
                    .clickable(role = Role.Tab) { onSelect(index) },
            ) {
                Text(
                    text = text,
                    maxLines = 1,
                    softWrap = false,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/* -------------------------------------------------------------------------------------------- */
/* Surfaces                                                                                      */
/* -------------------------------------------------------------------------------------------- */

/**
 * A rounded container for a run of list rows, like the site's `Card` with `divide-y`. Rows inside
 * keep their own 16 dp inset; the group itself sits one screen gutter in from the edges.
 */
@Composable
fun ListGroup(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.ScreenPadding),
        shape = KubeShapes.Card,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column { content() }
    }
}

/**
 * A single tappable rounded card for list rows that stand on their own (clusters, events, releases).
 * Keeps the screen gutter and an 8 dp rhythm between stacked cards.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun RowCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    highlighted: Boolean = false,
    content: @Composable () -> Unit,
) {
    val border = BorderStroke(
        1.dp,
        if (highlighted) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.outlineVariant
        },
    )
    val clickable = if (onClick != null || onLongClick != null) {
        Modifier.combinedClickable(
            enabled = enabled,
            onClick = { onClick?.invoke() },
            onLongClick = onLongClick,
        )
    } else {
        Modifier
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .cardGutter()
            .clip(KubeShapes.Card)
            .then(clickable),
        shape = KubeShapes.Card,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = border,
    ) {
        content()
    }
}

/** A tinted rounded-square icon holder, the site's `size-9 rounded-sm bg-success-soft` tile. */
@Composable
fun IconTile(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    tone: ResourceHealth.Tone = ResourceHealth.Tone.PROGRESS,
    size: androidx.compose.ui.unit.Dp = 40.dp,
) {
    val colors = toneColors(tone)
    Box(
        modifier = modifier
            .size(size)
            .background(colors.container, KubeShapes.Tile),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.content,
            modifier = Modifier.size(size * 0.5f),
        )
    }
}

/**
 * An inline banner for a problem attached to one item: title, the server's own message, and an
 * optional action. Rounded and soft so it reads as part of the row, not a slab across the screen.
 */
@Composable
fun InlineBanner(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    tone: ResourceHealth.Tone = ResourceHealth.Tone.BAD,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colors = toneColors(tone)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = KubeShapes.Field,
        color = colors.container,
        contentColor = colors.content,
    ) {
        Row(
            modifier = Modifier.padding(
                start = Spacing.ChipPadding,
                top = Spacing.ChipPadding,
                bottom = Spacing.ChipPadding,
                end = Spacing.TightGap,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.size(2.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (actionLabel != null && onAction != null) {
                TextButton(onClick = onAction) { Text(actionLabel, color = colors.content) }
            }
        }
    }
}

/* -------------------------------------------------------------------------------------------- */
/* Inputs                                                                                        */
/* -------------------------------------------------------------------------------------------- */

@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = {
            Text(placeholder ?: stringResource(R.string.action_search), maxLines = 1)
        },
        leadingIcon = leadingIcon ?: {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
            )
        },
        trailingIcon = if (value.isNotEmpty()) {
            {
                IconButton(onClick = { onValueChange("") }) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.action_clear),
                    )
                }
            }
        } else {
            null
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        shape = KubeShapes.Pill,
        colors = softFieldColors(),
    )
}

/** Quiet field chrome: a filled raised surface with a hairline, mint only while focused. */
@Composable
fun softFieldColors() = OutlinedTextFieldDefaults.colors(
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
    focusedBorderColor = MaterialTheme.colorScheme.primary,
)

@Composable
fun TextFieldRow(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    placeholder: String? = null,
    minLines: Int = 1,
    isError: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = singleLine,
        isError = isError,
        placeholder = placeholder?.let { { Text(it) } },
        minLines = if (singleLine) 1 else minLines,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        textStyle = MaterialTheme.typography.bodyMedium,
        shape = KubeShapes.Field,
        colors = softFieldColors(),
    )
}


/* -------------------------------------------------------------------------------------------- */
/* Menus and dialogs                                                                             */
/* -------------------------------------------------------------------------------------------- */

data class MenuAction(
    val label: String,
    val onClick: () -> Unit,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    val leadingIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
)

/** The standard three-dot overflow used by app bars and list rows. */
@Composable
fun OverflowMenu(
    actions: List<MenuAction>,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Filled.MoreVert,
) {
    if (actions.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription ?: stringResource(R.string.action_more),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            actions.forEach { action ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = action.label,
                            color = if (action.destructive) {
                                MaterialTheme.colorScheme.error
                            } else {
                                Color.Unspecified
                            },
                        )
                    },
                    enabled = action.enabled,
                    leadingIcon = action.leadingIcon?.let { vector ->
                        {
                            Icon(
                                imageVector = vector,
                                contentDescription = null,
                                tint = if (action.destructive) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        action.onClick()
                    },
                )
            }
        }
    }
}

/**
 * Destructive confirmation. High-risk kinds require the user to type the object's name, matching
 * the `kubectl delete` muscle memory for Secrets, PVCs and Namespaces.
 */
@Composable
fun ConfirmDeleteDialog(
    name: String,
    requireTyping: Boolean,
    title: String,
    body: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    var typed by remember(name) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(body)
                if (requireTyping) {
                    Spacer(Modifier.size(Spacing.ChipPadding))
                    Text(
                        text = stringResource(R.string.list_delete_body_confirm, name),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.size(Spacing.ItemGap))
                    OutlinedTextField(
                        value = typed,
                        onValueChange = { typed = it },
                        singleLine = true,
                        label = { Text(name) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !requireTyping || typed.trim() == name,
            ) {
                Text(
                    text = stringResource(R.string.action_delete),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}


/**
 * The actions of one row, as a sheet: the same list whether the row's three dots were tapped or the
 * row was pressed and held, so the two gestures can never offer different things. Choosing an
 * action closes the sheet first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActionSheet(
    title: String,
    actions: List<MenuAction>,
    onDismiss: () -> Unit,
    subtitle: String? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState()) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = Spacing.SheetPadding),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = Spacing.SheetPadding, vertical = Spacing.ItemGap),
            )
            if (subtitle != null) {
                SecondaryText(subtitle, modifier = Modifier.padding(horizontal = Spacing.SheetPadding))
            }
            Spacer(Modifier.size(Spacing.ItemGap))
            actions.forEach { action ->
                val tint = when {
                    !action.enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA)
                    action.destructive -> MaterialTheme.colorScheme.error
                    else -> null
                }
                ListItem(
                    headlineContent = { Text(text = action.label, color = tint ?: Color.Unspecified) },
                    leadingContent = action.leadingIcon?.let { vector ->
                        {
                            Icon(
                                imageVector = vector,
                                contentDescription = null,
                                tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(enabled = action.enabled, role = Role.Button) {
                        onDismiss()
                        action.onClick()
                    },
                )
            }
        }
    }
}

/** Material's opacity for the content of a disabled control. */
private const val DISABLED_ALPHA = 0.38f

/* -------------------------------------------------------------------------------------------- */
/* Namespace scope                                                                               */
/* -------------------------------------------------------------------------------------------- */

/**
 * The namespace control of a content header: a pill that names the current scope and opens
 * [NamespaceSheet]. It lives in the content, not the top bar, because a namespace name has no upper
 * length and the bar's title must not be squeezed by it. The label ends in an ellipsis once the
 * chip reaches the width its parent allows.
 */
@Composable
fun NamespaceChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AssistChip(
        modifier = modifier,
        shape = KubeShapes.Pill,
        onClick = onClick,
        label = { Text(text = label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = {
            Icon(
                imageVector = Icons.Filled.FolderOpen,
                contentDescription = stringResource(R.string.label_namespace),
                modifier = Modifier.size(16.dp),
            )
        },
        trailingIcon = {
            Icon(
                imageVector = Icons.Filled.ArrowDropDown,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        },
    )
}

/**
 * The one namespace picker. It scrolls, so a cluster with more namespaces than fit the sheet can
 * still reach the last one, and it offers a search once the list is long.
 *
 * [selected] is the set of chosen namespaces; an empty set means the whole cluster, shown as the
 * first option. Every choice is reported through [onSelectionChange]. Without [multiSelect] a tap
 * replaces the choice, and the caller closes the sheet in response. With it a tap adds or removes
 * one namespace and the sheet stays open until its Done button, which calls [onDismiss].
 *
 * [defaultNamespace] is marked as the cluster's own; [description] says what the choice applies to.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NamespaceSheet(
    namespaces: List<String>,
    selected: Set<String>,
    onSelectionChange: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
    multiSelect: Boolean = false,
    defaultNamespace: String? = null,
    description: String? = null,
) {
    var query by remember { mutableStateOf("") }
    val visible = remember(query, namespaces) {
        if (query.isBlank()) namespaces else namespaces.filter { it.contains(query.trim(), ignoreCase = true) }
    }
    val role = if (multiSelect) Role.Checkbox else Role.RadioButton
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.SheetPadding),
        ) {
            Text(
                text = stringResource(R.string.label_namespace),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = Spacing.SheetPadding, vertical = Spacing.ItemGap),
            )
            if (description != null) {
                SecondaryText(
                    text = description,
                    modifier = Modifier.padding(horizontal = Spacing.SheetPadding),
                    maxLines = 3,
                )
            }
            if (namespaces.size > NAMESPACE_SEARCH_THRESHOLD) {
                SearchField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.padding(horizontal = Spacing.SheetPadding, vertical = Spacing.ItemGap),
                )
            }
            // Weighted without fill: the list takes what the sheet has left and scrolls inside it,
            // while a short list keeps the sheet short.
            LazyColumn(Modifier.weight(1f, fill = false)) {
                // The sentinel has an underscore, which no namespace name can, so the key is unique.
                item(key = ALL_NAMESPACES) {
                    NamespaceOption(
                        label = stringResource(R.string.label_all_namespaces),
                        supporting = null,
                        selected = selected.isEmpty(),
                        role = role,
                        onClick = { onSelectionChange(emptySet()) },
                    )
                }
                items(visible, key = { it }) { namespace ->
                    NamespaceOption(
                        label = namespace,
                        supporting = if (namespace == defaultNamespace) {
                            stringResource(R.string.clusters_namespace_title)
                        } else {
                            null
                        },
                        selected = namespace in selected,
                        role = role,
                        onClick = {
                            onSelectionChange(
                                when {
                                    !multiSelect -> setOf(namespace)
                                    namespace in selected -> selected - namespace
                                    else -> selected + namespace
                                },
                            )
                        },
                    )
                }
            }
            if (multiSelect) {
                Spacer(Modifier.size(Spacing.ItemGap))
                // The sheet's one primary action, full width so it is never a small target in a corner.
                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.SheetPadding),
                ) {
                    Text(stringResource(R.string.action_done))
                }
            }
        }
    }
}

/**
 * One row of [NamespaceSheet]. The mark trails the name, so chosen and unchosen names share one
 * left edge instead of the chosen one being pushed in by a leading icon.
 */
@Composable
private fun NamespaceOption(
    label: String,
    supporting: String?,
    selected: Boolean,
    role: Role,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = supporting?.let { text -> { SecondaryText(text, maxLines = 1) } },
        trailingContent = if (selected) {
            {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            null
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.selectable(selected = selected, role = role, onClick = onClick),
    )
}

/** A list this long gets a search field; shorter ones are quicker to scan than to type into. */
private const val NAMESPACE_SEARCH_THRESHOLD = 6

/* -------------------------------------------------------------------------------------------- */
/* Text primitives                                                                               */
/* -------------------------------------------------------------------------------------------- */

@Composable
fun MonoText(
    text: String,
    modifier: Modifier = Modifier,
    fontSize: androidx.compose.ui.unit.TextUnit = 12.sp,
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
) {
    Text(
        text = text,
        modifier = modifier,
        style = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = fontSize,
            lineHeight = fontSize * 1.35f,
        ),
        color = color,
        maxLines = maxLines,
        overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
    )
}

@Composable
fun SecondaryText(text: String, modifier: Modifier = Modifier, maxLines: Int = 2) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        // Clamps line count rather than height, so the row grows with the system font scale
        // instead of slicing glyphs.
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.padding(
            start = Spacing.ScreenPadding,
            end = Spacing.ScreenPadding,
            top = Spacing.ContentInset,
            bottom = Spacing.ItemGap,
        ),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * The one divider between list rows. It keeps the screen gutter on **both** sides, so the rule
 * starts at the row text and stops at the matching inset rather than running to the screen edge.
 * Every list uses this instead of a bare `HorizontalDivider`, which is what previously left the
 * right edge bleeding (a bare divider padded only on the start side).
 */
@Composable
fun ListDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.padding(
            start = Spacing.DividerPadding,
            end = Spacing.DividerPadding,
        ),
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}


/** Monospace, non-selectable-by-accident row used for byte counters and short values. */


/* -------------------------------------------------------------------------------------------- */
/* Connection gate                                                                               */
/* -------------------------------------------------------------------------------------------- */

/**
 * The one place a screen explains why it has no data: connecting, a failed handshake (with retry),
 * or no cluster configured at all. Every dashboard uses it so the wording never drifts.
 */
@Composable
fun ConnectionGate(
    state: dev.rafa.kubemobile.ui.SessionState,
    onRetry: (dev.rafa.kubemobile.config.ClusterProfile) -> Unit,
    onGoToClusters: () -> Unit,
) {
    when (state) {
        is dev.rafa.kubemobile.ui.SessionState.Connecting -> LoadingState(
            label = stringResource(R.string.state_connecting),
        )

        is dev.rafa.kubemobile.ui.SessionState.Failed -> ErrorState(
            error = state.error,
            onRetry = state.profile?.let { profile -> { onRetry(profile) } },
        )

        else -> EmptyState(
            title = stringResource(R.string.state_no_cluster_title),
            body = stringResource(R.string.state_no_cluster_body),
            actionLabel = stringResource(R.string.state_go_to_clusters),
            onAction = onGoToClusters,
        )
    }
}
