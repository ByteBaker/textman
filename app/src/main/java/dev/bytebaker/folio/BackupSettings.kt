package dev.bytebaker.folio

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun BackupInfo.messageCount(): String = "$count " + if (count == 1) "message" else "messages"

private fun BackupInfo.label(): String {
    val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(created))
    return "$time · ${messageCount()}"
}

@Composable
internal fun BackupSettings(model: InboxModel, openFile: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { SmsBackup(context) }
    val scope = rememberCoroutineScope()
    var latest by remember { mutableStateOf<BackupInfo?>(null) }
    var pending by remember { mutableStateOf<RestorePreview?>(null) }
    var busy by remember { mutableStateOf(false) }
    var share by remember { mutableStateOf(false) }
    var reviewedShare by remember { mutableStateOf<BackupInfo?>(null) }
    var message by remember { mutableStateOf("") }
    var canWrite by remember { mutableStateOf(context.holdsSmsRole()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { canWrite = context.holdsSmsRole() }
    DisposableEffect(pending) {
        val snapshot = pending
        onDispose { snapshot?.close() }
    }

    fun runTask(error: String, task: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                task()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = error
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(store) {
        runTask("Couldn’t read the last backup.") { latest = store.latest() }
    }

    fun review(uri: Uri?) {
        runTask("Couldn’t open the backup. Choose a TextMan or SMS Backup & Restore file.") {
            pending = store.preview(uri)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) review(uri)
    }
    val phone = model.source == InboxSource.PHONE && model.canReadPhone()
    val ready = phone && !model.loadingHistory && !model.loading
    val backup = latest
    val confirmShare = rememberArchiveOpener(model.archiveLock) {
        val reviewed = reviewedShare
        reviewedShare = null
        if (reviewed != null) runTask("Couldn’t share this backup.") { context.startActivity(store.share(reviewed)) }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Last backup", style = MaterialTheme.typography.titleMedium)
        Text(backup?.label() ?: "No backup yet")
        Text("TextMan keeps one backup of sent and received SMS on this device. Uninstalling TextMan removes it.",
            style = MaterialTheme.typography.bodyMedium)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodyMedium)
        if (phone) {
            Button(enabled = !busy && ready, onClick = {
                runTask("Couldn’t save a backup. Check for messages and free storage.") {
                    latest = store.create()
                    message = "Backup saved"
                }
            }) { Text("Back up now") }
        }
        if (backup != null) {
            OutlinedButton(enabled = !busy, onClick = { share = true }) { Text("Share backup") }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("Restore messages", style = MaterialTheme.typography.titleMedium)
        when {
            model.source == InboxSource.BACKUP -> TextButton(enabled = !busy, onClick = {
                model.closeBackup()
                onClose()
            }) { Text("Close backup") }
            !phone -> Text("Allow SMS access from the inbox to back up or restore messages.")
            else -> {
                if (backup != null) OutlinedButton(enabled = ready && !busy, onClick = { review(null) }) {
                    Text("Restore last backup")
                }
                TextButton(enabled = ready && !busy, onClick = { picker.launch(arrayOf("*/*")) }) {
                    Text("Restore from file")
                }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        TextButton(enabled = !busy, onClick = openFile) { Text("Open SMS backup (XML)") }
    }
    if (share && backup != null) AlertDialog(
        onDismissRequest = { share = false },
        title = { Text("Share SMS backup?") },
        text = { Text("This unencrypted file contains phone numbers and full messages, including any verification codes. Anyone with the file can read them.") },
        confirmButton = { TextButton(onClick = {
            share = false
            reviewedShare = backup
            confirmShare()
        }) { Text("Share") } },
        dismissButton = { TextButton(onClick = { share = false }) { Text("Cancel") } },
    )
    pending?.let { preview ->
        AlertDialog(
            onDismissRequest = { if (!busy) pending = null },
            title = { Text("Restore to this phone?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (preview.xml) "${preview.info.messageCount()} from XML" else preview.info.label())
                    Text("TextMan will add missing SMS to the phone inbox. Existing messages will stay in place.")
                    if (!canWrite) {
                        Text("To restore messages, choose TextMan as your default SMS app. It will receive new SMS.")
                        RequestSmsRoleButton { canWrite = it }
                    }
                }
            },
            confirmButton = { TextButton(enabled = ready && canWrite && !busy, onClick = {
                runTask("Restore interrupted. Retry to add any remaining messages.") {
                    try {
                        val result = model.reconcilePhoneWrites(model.phoneReviewEpoch) { store.restore(preview) }
                        message = if (result == null) "The inbox changed. Try again." else
                            "${result.added} restored · ${result.existing} already present · ${result.pending} remaining"
                    } finally {
                        pending = null
                    }
                }
            }) { Text(if (busy) "Restoring…" else "Restore") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { pending = null }) { Text("Cancel") } },
        )
    }
}
