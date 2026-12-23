package dev.bytebaker.folio

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

@Composable
internal fun SmsDeleteDialog(model: InboxModel, request: SmsDeleteRequest) {
    val context = LocalContext.current
    var canWrite by remember { mutableStateOf(context.holdsSmsRole()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { canWrite = context.holdsSmsRole() }
    val count = request.messages.size
    val messages = if (count == 1) "1 message" else "$count messages"
    val folder = request.folder?.let { " from ${it.label}" }.orEmpty()
    ConfirmSmsDeletion(
        title = "Delete $messages$folder?",
        busy = model.deletingSms,
        onDismiss = model::dismissSmsDeletion,
        onConfirm = { model.confirmSmsDeletion(request) },
        canWrite = canWrite,
        roleAction = if (!canWrite) ({ RequestSmsRoleButton { canWrite = it } }) else null,
    )
}

@Composable
internal fun ConfirmSmsDeletion(
    title: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    canWrite: Boolean = true,
    roleAction: (@Composable () -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = if (busy) ({ LinearProgressIndicator() }) else roleAction,
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = canWrite && !busy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) { Text("Delete") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
        },
    )
}
