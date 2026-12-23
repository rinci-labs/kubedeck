package dev.rafa.kubemobile.ui.argo

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import dev.rafa.kubemobile.R
import dev.rafa.kubemobile.ui.KubeShapes
import dev.rafa.kubemobile.ui.Spacing
import dev.rafa.kubemobile.ui.components.SecondaryText
import dev.rafa.kubemobile.ui.components.softFieldColors

/**
 * The one dialog that starts an Argo CD sync. It is public so that every place offering Sync can
 * open the same dialog, with the same fields, defaults and buttons.
 *
 * [onSync] receives the revision typed (null to sync to the Application's own target), whether to
 * prune, and whether this is a dry run. [defaultRevision] is that target, shown for reference
 * when it is known.
 */
@Composable
fun ArgoSyncDialog(
    name: String,
    onDismiss: () -> Unit,
    onSync: (revision: String?, prune: Boolean, dryRun: Boolean) -> Unit,
    defaultRevision: String = "",
) {
    var revision by remember { mutableStateOf("") }
    var prune by remember { mutableStateOf(false) }
    var dryRun by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.detail_argo_sync_title, name)) },
        text = {
            Column {
                if (defaultRevision.isNotBlank()) {
                    SecondaryText(stringResource(R.string.label_target_revision) + " " + defaultRevision)
                    Spacer(Modifier.size(Spacing.ItemGap))
                }
                OutlinedTextField(
                    value = revision,
                    onValueChange = { revision = it },
                    label = { Text(stringResource(R.string.detail_argo_revision_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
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
            // Sync is the dialog's one forward action, so it gets the filled pill.
            Button(onClick = { onSync(revision.takeIf { it.isNotBlank() }, prune, dryRun) }) {
                Text(stringResource(R.string.action_sync))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/**
 * Asks before the running operation of an Application is terminated. Terminating cannot be taken
 * back, so it is confirmed like the other destructive actions, wherever it is offered.
 */
@Composable
fun ArgoTerminateDialog(
    name: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.argo_terminate_title, name)) },
        text = { Text(stringResource(R.string.argo_terminate_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(R.string.action_terminate),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
