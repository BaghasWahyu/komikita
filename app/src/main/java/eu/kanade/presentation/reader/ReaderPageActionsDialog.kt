package eu.kanade.presentation.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import eu.kanade.presentation.components.AdaptiveSheet
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.ContentCopy
import mihon.icons.materialsymbols.rounded.Photo
import mihon.icons.materialsymbols.rounded.Save
import mihon.icons.materialsymbols.rounded.Share
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_copy_to_clipboard
import tachiyomi.i18n.action_ok
import tachiyomi.i18n.action_save
import tachiyomi.i18n.action_share
import tachiyomi.i18n.confirm_set_image_as_cover
import tachiyomi.i18n.set_as_cover
import tachiyomi.presentation.core.components.material.AlertDialog
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun ReaderPageActionsDialog(
    onDismissRequest: () -> Unit,
    onSetAsCover: () -> Unit,
    onShare: (Boolean) -> Unit,
    onSave: () -> Unit,
) {
    var showSetCoverDialog by remember { mutableStateOf(false) }

    AdaptiveSheet(onDismissRequest = onDismissRequest) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(vertical = MaterialTheme.padding.small),
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(MR.strings.set_as_cover)) },
                leadingIcon = { Icon(MaterialSymbols.Rounded.Photo, contentDescription = null) },
                onClick = { showSetCoverDialog = true },
            )
            DropdownMenuItem(
                text = { Text(stringResource(MR.strings.action_copy_to_clipboard)) },
                leadingIcon = { Icon(MaterialSymbols.Rounded.ContentCopy, contentDescription = null) },
                onClick = {
                    onShare(true)
                    onDismissRequest()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(MR.strings.action_share)) },
                leadingIcon = { Icon(MaterialSymbols.Rounded.Share, contentDescription = null) },
                onClick = {
                    onShare(false)
                    onDismissRequest()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(MR.strings.action_save)) },
                leadingIcon = { Icon(MaterialSymbols.Rounded.Save, contentDescription = null) },
                onClick = {
                    onSave()
                    onDismissRequest()
                },
            )
        }
    }

    if (showSetCoverDialog) {
        SetCoverDialog(
            onConfirm = {
                onSetAsCover()
                showSetCoverDialog = false
            },
            onDismiss = { showSetCoverDialog = false },
        )
    }
}

@Composable
private fun SetCoverDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        text = {
            Text(stringResource(MR.strings.confirm_set_image_as_cover))
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
        onDismissRequest = onDismiss,
    )
}
