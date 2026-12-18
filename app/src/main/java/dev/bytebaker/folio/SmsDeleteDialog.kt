package dev.bytebaker.folio

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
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
    val busy = model.deletingSms
    AlertDialog(
        onDismissRequest = model::dismissSmsDeletion,
        title = { Text("Delete $messages$folder?") },
        text = when {
            busy -> ({ LinearProgressIndicator() })
            !canWrite -> ({ RequestSmsRoleButton { canWrite = it } })
            else -> null
        },
        confirmButton = {
            TextButton(onClick = { model.confirmSmsDeletion(request) }, enabled = canWrite && !busy) { Text("Delete") }
        },
        dismissButton = {
            TextButton(onClick = model::dismissSmsDeletion, enabled = !busy) { Text("Cancel") }
        },
    )
}
