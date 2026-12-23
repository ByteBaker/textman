package dev.bytebaker.folio

import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun BackupInfo.messageCount(): String = "$count " + if (count == 1) "message" else "messages"

private fun BackupInfo.label(): String {
    val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(created))
    return "$time · ${messageCount()}"
}

@Composable
internal fun BackupSettings(model: InboxModel, appearance: AppearanceStore, openFile: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val activity = LocalActivity.current
    var settings by remember { mutableStateOf<SettingsBackup?>(null) }
    var settingsMessage by remember { mutableStateOf("") }
    val store = remember(context) { SmsBackup(context) }
    val schedule = remember(context) { BackupSchedule(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var catalog by remember { mutableStateOf(BackupCatalog(null, emptyList())) }
    val revision by backupRevision.collectAsState()
    var cadence by remember(schedule) { mutableStateOf(schedule.cadence) }
    var latestOnly by remember(store) { mutableStateOf(store.keepLatestOnly) }
    var choosingCadence by remember { mutableStateOf(false) }
    var showingHistory by remember { mutableStateOf(false) }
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

    fun runTask(error: String, forSettings: Boolean = false, task: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        settingsMessage = ""
        scope.launch {
            try {
                task()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (forSettings) settingsMessage = error else message = error
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(store, revision) {
        try {
            catalog = store.catalog()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            message = "Couldn’t read the last backup."
        }
    }

    fun review(uri: Uri? = null, older: BackupInfo? = null) {
        runTask("Couldn’t open the backup. Choose an SMS backup XML file.") {
            pending = store.preview(uri, older)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) review(uri)
    }
    val exportSettings = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/xml")) { uri ->
        if (uri != null) runTask("Couldn’t export settings.", forSettings = true) {
            withContext(Dispatchers.IO) { SettingsBackup.capture(app).write(app, uri) }
            settingsMessage = "Settings exported"
        }
    }
    val importSettings = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runTask("Choose a TextMan settings XML file.", forSettings = true) {
            settings = withContext(Dispatchers.IO) { SettingsBackup.read(app, uri) }
        }
    }
    val phone = model.source == InboxSource.PHONE && model.canReadPhone()
    val ready = phone && !model.loadingHistory && !model.loading
    val backup = catalog.latest
    val confirmShare = rememberArchiveOpener(model.archiveLock) {
        val reviewed = reviewedShare
        reviewedShare = null
        if (reviewed != null) runTask("Couldn’t share this backup.") { context.startActivity(store.share(reviewed)) }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Last backup", style = MaterialTheme.typography.titleMedium)
        Text(backup?.label() ?: "No backup yet")
        Text("Backups stay on this device. Uninstalling TextMan removes them.",
            style = MaterialTheme.typography.bodyMedium)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodyMedium)
        if (phone) {
            Button(enabled = !busy && ready, onClick = {
                runTask("Couldn’t save a backup. Check for messages and free storage.") {
                    store.create()
                    catalog = store.catalog()
                    message = "Backup saved"
                }
            }) { Text("Back up now") }
        }
        if (backup != null) {
            OutlinedButton(enabled = !busy, onClick = { share = true }) { Text("Share backup") }
        }
        ListItem(headlineContent = { Text("Automatic backup") }, supportingContent = { Text(cadence.label) },
            modifier = Modifier.clickable(enabled = !busy, role = Role.Button) { choosingCadence = true })
        ListItem(headlineContent = { Text("Keep latest backup only") },
            supportingContent = if (latestOnly && catalog.older.isNotEmpty()) {
                { Text("Older backups are removed after the next successful backup.") }
            } else null,
            trailingContent = { Switch(checked = latestOnly, onCheckedChange = null) },
            modifier = Modifier.toggleable(latestOnly, enabled = !busy, role = Role.Switch) { keepLatest ->
                runTask("Couldn’t change backup retention.") {
                    check(store.setKeepLatestOnly(keepLatest))
                    latestOnly = keepLatest
                }
            })
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("Restore messages", style = MaterialTheme.typography.titleMedium)
        when {
            model.source == InboxSource.BACKUP -> TextButton(enabled = !busy, onClick = {
                model.closeBackup()
                onClose()
            }) { Text("Close backup") }
            !phone -> Text("Allow SMS access from the inbox to back up or restore messages.")
            else -> {
                if (backup != null) OutlinedButton(enabled = ready && !busy, onClick = { review() }) {
                    Text("Restore last backup")
                }
                if (catalog.older.isNotEmpty()) {
                    TextButton(enabled = ready && !busy, onClick = { showingHistory = true }) { Text("Backup history") }
                }
                TextButton(enabled = ready && !busy, onClick = { picker.launch(arrayOf("application/xml", "text/xml")) }) {
                    Text("Restore from file")
                }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        TextButton(enabled = !busy, onClick = openFile) { Text("Open SMS backup (XML)") }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("TextMan settings", style = MaterialTheme.typography.titleMedium)
        if (NotificationPrivacy(app).senders.isNotEmpty()) {
            Text("Settings XML includes numbers with hidden previews.", style = MaterialTheme.typography.bodySmall)
        }
        if (settingsMessage.isNotEmpty()) Text(settingsMessage, style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !busy, onClick = {
                exportSettings.launch("TextMan-settings.xml")
            }) { Text("Export settings") }
            OutlinedButton(enabled = !busy, onClick = {
                importSettings.launch(arrayOf("application/xml", "text/xml"))
            }) { Text("Import settings") }
        }
    }
    settings?.let { incoming ->
        AlertDialog(
            onDismissRequest = { settings = null },
            title = { Text("Replace settings?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${incoming.layout.label} · ${incoming.theme.label} · ${incoming.size.label}")
                    Text("Notification previews · ${incoming.audience.label}")
                    Text("Automatic backup · ${incoming.cadence.label}")
                    if (incoming.latestOnly) Text("The next backup replaces earlier copies.")
                    Text("OTP expiry · ${incoming.expiry.label}" + if (incoming.newOnly) " · New OTPs only" else "")
                    if (incoming.expiry != OtpRetention.OFF && !incoming.newOnly)
                        Text("Older OTP texts will also expire.", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = { Button(onClick = {
                settings = null
                runTask("Couldn’t import settings.", forSettings = true) {
                    incoming.restore(app)
                    activity?.runOnUiThread {
                        appearance.reload()
                        appearance.applyWindow(activity)
                    }
                    cadence = schedule.cadence
                    latestOnly = store.keepLatestOnly
                    settingsMessage = "Settings imported"
                }
            }) { Text("Import") } },
            dismissButton = { TextButton(onClick = { settings = null }) { Text("Cancel") } },
        )
    }
    if (choosingCadence) AlertDialog(onDismissRequest = { choosingCadence = false },
        title = { Text("Automatic backup") },
        text = {
            Column {
                for (choice in BackupCadence.entries) ListItem(
                    headlineContent = { Text(choice.label) },
                    leadingContent = { RadioButton(selected = choice == cadence, onClick = null) },
                    modifier = Modifier.clickable(role = Role.RadioButton) {
                        choosingCadence = false
                        runTask("Couldn’t change the backup schedule.") {
                            check(withContext(Dispatchers.IO) { schedule.setCadence(choice) })
                            cadence = choice
                        }
                    },
                )
            }
        },
        confirmButton = { TextButton(onClick = { choosingCadence = false }) { Text("Cancel") } },
    )
    if (showingHistory) AlertDialog(onDismissRequest = { showingHistory = false },
        title = { Text("Backup history") },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                for (older in catalog.older) {
                    TextButton(onClick = { showingHistory = false; review(older = older) }) { Text(older.label()) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showingHistory = false }) { Text("Close") } },
    )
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
                    Text("${preview.info.messageCount()} from XML")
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
