package dev.bytebaker.folio

import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private fun BackupInfo.messageCount(): String = "$count " + if (count == 1) "message" else "messages"

private fun timestamp(time: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))

private fun BackupInfo.timestamp(): String = timestamp(created)

@Composable
private fun BackupSummary(backup: BackupInfo?, phone: Boolean, ready: Boolean, busy: Boolean,
    onBackup: () -> Unit, onShare: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), color = colors.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(16.dp)) {
            if (backup == null) {
                Text("No backup yet", style = MaterialTheme.typography.titleLarge)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.CheckCircle, null, Modifier.size(18.dp), tint = colors.primary)
                    Text("Last backup", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                }
                Text(backup.messageCount(), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.headlineSmall)
                Text(backup.timestamp(), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            if (phone || backup != null) {
                Row(Modifier.padding(top = 12.dp).fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val action = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                    val padding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                    if (phone) Button(onClick = onBackup, enabled = !busy && ready, modifier = action,
                        shape = MaterialTheme.shapes.small, contentPadding = padding) {
                        Text("Back up now", textAlign = TextAlign.Center)
                    }
                    if (backup != null) OutlinedButton(onClick = onShare, enabled = !busy, modifier = action,
                        shape = MaterialTheme.shapes.small, contentPadding = padding) {
                        Text("Share backup", textAlign = TextAlign.Center)
                    }
                }
            }
            Text("Uninstalling TextMan removes local backups.", Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun BackupHeading(title: String) {
    Text(title, Modifier.padding(top = 16.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun BackupAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun BackupOptions(store: SmsBackup, schedule: BackupSchedule, hasHistory: Boolean, enabled: Boolean,
    canRead: Boolean, failedAt: Long) {
    val scope = rememberCoroutineScope()
    var cadence by remember { mutableStateOf(schedule.cadence) }
    var latestOnly by remember { mutableStateOf(store.keepLatestOnly) }
    val writes = remember { Mutex() }
    var pending by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }

    fun save(write: suspend () -> Boolean) {
        // Apply rapid taps in order without disabling the other preference.
        if (pending == 0) failed = false
        pending++
        scope.launch {
            writes.withLock {
                try {
                    if (!withContext(Dispatchers.IO) { write() }) failed = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                }
                pending--
                if (failed && pending == 0) {
                    cadence = schedule.cadence
                    latestOnly = store.keepLatestOnly
                }
            }
        }
    }

    BackupHeading("Automatic backup")
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        BackupCadence.entries.forEachIndexed { index, choice ->
            SegmentedButton(selected = cadence == choice, enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(index, BackupCadence.entries.size, MaterialTheme.shapes.small),
                icon = {}, onClick = {
                    if (choice != cadence) {
                        cadence = choice
                        save { schedule.setCadence(choice) }
                    }
                }) { Text(choice.label, textAlign = TextAlign.Center) }
        }
    }
    val problem = when {
        cadence == BackupCadence.OFF -> null
        !canRead -> "Automatic backup can’t run while SMS access is off. Allow it from the inbox."
        failedAt > 0L -> "Automatic backup failed on ${timestamp(failedAt)}. Low storage can cause this. Try Back up now."
        else -> null
    }
    if (problem != null) Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    SettingsToggle("Keep latest backup only", latestOnly, enabled = enabled, horizontalPadding = 0.dp) { keepLatest ->
        latestOnly = keepLatest
        save { store.setKeepLatestOnly(keepLatest) }
    }
    if (hasHistory) Text("When on, the next successful backup replaces older copies.",
        Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (failed) Text("Couldn’t save backup preferences.", color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun BackupSettings(model: InboxModel, appearance: AppearanceStore) {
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
    var optionsRevision by remember { mutableIntStateOf(0) }
    var showingHistory by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<RestorePreview?>(null) }
    var busy by remember { mutableStateOf(false) }
    var share by remember { mutableStateOf(false) }
    var reviewedShare by remember { mutableStateOf<BackupInfo?>(null) }
    var message by remember { mutableStateOf("") }
    var canWrite by remember { mutableStateOf(context.holdsSmsRole()) }
    var canRead by remember { mutableStateOf(model.canReadPhone()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        canWrite = context.holdsSmsRole()
        canRead = model.canReadPhone()
    }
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
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        BackupSummary(backup, phone, ready, busy, onBackup = {
            runTask("Couldn’t save a backup. Check for messages and free storage.") {
                store.create()
                catalog = store.catalog()
                message = "Backup saved"
            }
        }, onShare = { share = true })
        Box(Modifier.fillMaxWidth().height(4.dp)) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodyMedium)
        key(optionsRevision) {
            BackupOptions(store, schedule, catalog.older.isNotEmpty(), enabled = !busy,
                canRead = canRead, failedAt = remember(revision) { store.automaticFailure })
        }
        HorizontalDivider(Modifier.padding(top = 4.dp))
        BackupHeading("Restore messages")
        if (!phone) {
            Text("Allow SMS access from the inbox to back up or restore messages.",
                Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodyMedium)
        } else {
            if (backup != null) BackupAction("Restore last backup", ready && !busy) { review() }
            if (catalog.older.isNotEmpty()) BackupAction("Backup history", ready && !busy) { showingHistory = true }
            BackupAction("Restore from XML file", ready && !busy) {
                picker.launch(arrayOf("application/xml", "text/xml"))
            }
        }
        HorizontalDivider()
        BackupHeading("TextMan settings")
        if (NotificationPrivacy(app).senders.isNotEmpty()) {
            Text("Settings XML includes numbers with hidden previews.", style = MaterialTheme.typography.bodySmall)
        }
        if (settingsMessage.isNotEmpty()) Text(settingsMessage, style = MaterialTheme.typography.bodyMedium)
        BackupAction("Export settings", !busy) { exportSettings.launch("TextMan-settings.xml") }
        BackupAction("Import settings", !busy) { importSettings.launch(arrayOf("application/xml", "text/xml")) }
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
                    optionsRevision++
                    settingsMessage = "Settings imported"
                }
            }) { Text("Import") } },
            dismissButton = { TextButton(onClick = { settings = null }) { Text("Cancel") } },
        )
    }
    if (showingHistory) AlertDialog(onDismissRequest = { showingHistory = false },
        title = { Text("Backup history") },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                for (older in catalog.older) {
                    TextButton(onClick = { showingHistory = false; review(older = older) }) { Text("${older.timestamp()} · ${older.messageCount()}") }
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
        val complete = preview.missing == 0
        AlertDialog(
            onDismissRequest = { if (!busy) pending = null },
            title = { Text(if (complete) "Already up to date" else "Restore to this phone?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(preview.info.messageCount(), style = MaterialTheme.typography.titleMedium)
                    Text("${preview.info.count - preview.sent} received · ${preview.sent} sent")
                    if (preview.firstDate > 0) {
                        val dates = DateFormat.getDateInstance(DateFormat.MEDIUM)
                        val first = dates.format(Date(preview.firstDate))
                        val last = dates.format(Date(preview.lastDate))
                        Text(if (first == last) first else "$first – $last")
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    Text("${preview.existing} already on this phone")
                    if (!complete) Text("${preview.missing} to restore", color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleMedium)
                    if (!complete && !canWrite) {
                        Text("Choose TextMan as your default SMS app to restore messages.")
                        RequestSmsRoleButton { canWrite = it }
                    }
                }
            },
            confirmButton = { if (complete) {
                TextButton(onClick = { pending = null }) { Text("Done") }
            } else Button(enabled = ready && canWrite && !busy, onClick = {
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
            dismissButton = { if (!complete) TextButton(enabled = !busy, onClick = { pending = null }) { Text("Cancel") } },
        )
    }
}
