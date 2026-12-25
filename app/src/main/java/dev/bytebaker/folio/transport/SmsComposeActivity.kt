package dev.bytebaker.folio.transport

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.telephony.SmsMessage
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.bytebaker.folio.AppearanceStore
import dev.bytebaker.folio.dialCountry
import dev.bytebaker.folio.FolioTheme
import dev.bytebaker.folio.MessagingActions
import dev.bytebaker.folio.SentSmsResult
import dev.bytebaker.folio.smsBodySha256
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

class SmsComposeActivity : ComponentActivity() {
    private lateinit var appearance: AppearanceStore
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        appearance = AppearanceStore(this)
        appearance.applyWindow(this)
        setContent {
            FolioTheme(appearance) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                        if (intent.data?.scheme in setOf("mms", "mmsto")) {
                            TextButton(onClick = ::finish) { Text("Back") }
                            Text("This editor supports plain SMS.")
                        } else {
                            val address = intent.data?.takeIf { it.scheme in setOf("sms", "smsto") }?.schemeSpecificPart.orEmpty().substringBefore('?')
                            SmsEditor(address, intent.getStringExtra("sms_body").orEmpty(), intent.getStringExtra(EXTRA_DRAFT_ID), ::finish) { sent ->
                                if (callingPackage == packageName) setResult(RESULT_OK, MessagingActions.sentIntent(sent))
                                finish()
                            }
                        }
                    }
                }
            }
        }
    }
    override fun onResume() {
        super.onResume()
        appearance.reload()
        appearance.applyWindow(this)
    }
}

/** The conversation owns its insets. Both screens use the same draft, SIM and explicit-send path. */
@Composable
internal fun ThreadReplyEditor(address: String) {
    if (MessagingActions.canReply(address)) key(address) { SmsEditor(address, "", null, null) }
}

@Composable
private fun SmsEditor(address: String, body: String, requestedId: String?, onClose: (() -> Unit)?, onSent: ((SentSmsResult) -> Unit)? = null) {
    val app = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val replyTo = address.takeIf { onClose == null }
    val writer = remember(address, body, requestedId, replyTo) { SmsWriter(app, replyTo) }
    var restore by rememberSaveable(address, body, requestedId) { mutableStateOf(requestedId) }
    var focusMessage by remember { mutableStateOf(false) }
    var waitingId by rememberSaveable { mutableStateOf<String?>(null) }
    var sentAddress by rememberSaveable { mutableStateOf("") }
    var sentHash by rememberSaveable { mutableStateOf("") }
    DisposableEffect(writer) {
        writer.open(address, body, restore)
        onDispose { writer.close() }
    }
    DisposableEffect(owner, writer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> { writer.refreshAccess(); reconcileOutbound(app); writer.refreshStatus() }
                Lifecycle.Event.ON_PAUSE -> writer.flush()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(writer) { statusRevision.collect { writer.refreshStatus() } }
    val item = writer.entry
    LaunchedEffect(item?.id) { item?.let { restore = it.id } }
    val group = writer.recipients
    LaunchedEffect(item?.id, item?.status, group) {
        if (item != null && item.status in setOf(SendStatus.SENT, SendStatus.DELIVERED)) {
            if (onClose == null) writer.newDraft(address, "", item.sim)
            else if (waitingId == item.id) {
                if (group.isEmpty()) {
                    waitingId = null
                    onSent?.invoke(SentSmsResult(sentAddress, item.started, sentHash, item.providerId))
                }
                else if (group.all { it.status == SendStatus.SENT || it.status == SendStatus.DELIVERED }) onClose()
            }
        }
    }
    Column(if (onClose == null) Modifier.fillMaxWidth() else Modifier.fillMaxSize()) {
        if (onClose != null) {
            val access = rememberRecipientContactsAccess()
            val focusManager = LocalFocusManager.current
            val recipients = remember(item?.id, group.isNotEmpty()) {
                val addresses = if (group.isEmpty()) item?.recipient.orEmpty() else group.joinToString(";") { it.recipient }
                RecipientInput(addresses, app.dialCountry())
            }
            RecipientBar(writer, recipients, access, onClose) { focusMessage = true }
            HorizontalDivider()
            Column(Modifier.weight(1f).fillMaxWidth().pointerInput(focusManager) {
                detectTapGestures { focusManager.clearFocus() }
            }.verticalScroll(rememberScrollState())) {
                if (recipients.focused && !writer.historyVisible && item?.status == SendStatus.DRAFT) {
                    RecipientSuggestions(recipients.query, access) {
                        recipients.pick(it, writer)
                        focusMessage = true
                    }
                }
                if (!writer.historyVisible) for (attempt in group) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("${attempt.recipient} · ${attempt.status.label}", Modifier.weight(1f))
                        if (attempt.status == SendStatus.FAILED && attempt.body.isNotEmpty()) {
                            TextButton(onClick = { writer.newDraft(attempt.recipient, attempt.body, attempt.sim) }) {
                                Text("Edit draft")
                            }
                        }
                    }
                }
                if (writer.historyVisible && writer.loadingHistory) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (writer.historyVisible) {
                    val drafts = writer.saved.filter { it.id != item?.id }
                    if (drafts.isEmpty() && writer.recent.isEmpty()) Text("No saved drafts or recent sends.", Modifier.padding(16.dp))
                    if (drafts.isNotEmpty()) Text("Drafts and scheduled messages", Modifier.padding(12.dp), style = MaterialTheme.typography.labelLarge)
                    drafts.forEach { draft ->
                        TextButton(onClick = { writer.switch(draft) }) {
                            Text(listOfNotNull(draft.recipient.ifEmpty { "Unaddressed message" }, draft.status.label.takeIf { draft.status != SendStatus.DRAFT }, draft.body.take(40)).joinToString(" · "))
                        }
                    }
                    if (writer.recent.isNotEmpty()) Text("Recent sends", Modifier.padding(12.dp), style = MaterialTheme.typography.labelLarge)
                    writer.recent.forEach { attempt ->
                        TextButton(onClick = { writer.switch(attempt) }) {
                            Text(attempt.recipient.ifBlank { "SMS" } + " · " + attempt.status.label)
                        }
                    }
                }
            }
        }
        if (onClose == null) {
            writer.saved.filter { it.id != item?.id }.forEach { pending ->
                TextButton(enabled = !writer.busy, onClick = { writer.switch(pending) }) {
                    Text(if (pending.due > 0) "Scheduled · " + DateFormat.getDateTimeInstance().format(Date(pending.due)) else pending.status.label)
                }
            }
        }
        writer.problem?.let { Text(it, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall) }
        if (item == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (group.isEmpty()) MessageBar(writer, item, if (onClose == null) "Reply" else "Message...", focusMessage, { focusMessage = false }) { sim, firstNumber ->
            waitingId = item.id
            sentAddress = firstNumber
            sentHash = smsBodySha256(item.body)
            writer.submit(item, sim)
        }
    }
}

@Composable
private fun MessageBar(writer: SmsWriter, item: ComposeEntry, placeholder: String, focusMessage: Boolean,
    onFocusHandled: () -> Unit, onSend: (Int, String) -> Unit) {
    val context = LocalContext.current
    var options by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    val smsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        writer.refreshAccess()
        if (!granted) {
            writer.problem = "Your draft is saved. Enable SMS in app settings. If Android disables that choice, this installation cannot send SMS."
            settings = true
        }
    }
    val phonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        writer.refreshAccess()
        if (!granted && writer.sims.isEmpty()) {
            writer.problem = "Choose a default SMS SIM in Android settings or allow Phone access to list your SIMs."
            settings = true
        }
    }
    HorizontalDivider()
    if (item.status != SendStatus.DRAFT) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            Text(item.status.label)
            if (item.status !in setOf(SendStatus.SENT, SendStatus.DELIVERED) && item.body.isNotBlank())
                Text(item.body, maxLines = 6, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (item.status == SendStatus.SCHEDULED || item.status == SendStatus.SCHEDULE_BLOCKED) {
                if (item.due > 0) Text(DateFormat.getDateTimeInstance().format(Date(item.due)))
                else Text("Review the time, SMS permission and selected SIM before scheduling again.")
                TextButton(onClick = { writer.editScheduled(item) }) { Text(if (item.due > 0) "Cancel scheduled SMS" else "Edit draft") }
                return@Column
            }
            if (item.status in setOf(SendStatus.UNCONFIRMED, SendStatus.INCOMPLETE))
                Text("The recipient may already have some or all of this text.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { writer.newDraft(item.recipient,
                if (item.status in setOf(SendStatus.SENT, SendStatus.DELIVERED)) "" else item.body, item.sim) }) {
                Text(if (item.status == SendStatus.FAILED) "Edit draft" else "New message")
            }
        }
        return
    }
    val country = remember(context) { context.dialCountry() }
    val recipients = remember(item.recipient, country) { smsRecipients(item.recipient, country) }
    val sim = writer.selectedSim(item)
    var scheduling by rememberSaveable(item.id) { mutableStateOf(false) }
    if (scheduling && sim != null) ScheduleSmsDialog(item, sim, onDismiss = { scheduling = false }) { text, due ->
        scheduling = false
        writer.schedule(item.copy(body = text), sim.id, due)
    }
    val attach = rememberContactPicker(onContact = { contact ->
        writer.entry?.let { current ->
            val card = listOf(contact.name, contact.number).filter(String::isNotBlank).joinToString("\n")
            writer.edit(current.copy(body = listOf(current.body, card).filter(String::isNotBlank).joinToString("\n")))
        }
    }, onError = { writer.problem = it })
    if (settings && (!writer.sendAllowed || sim == null)) TextButton(onClick = {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
    }) { Text("Open app settings") }
    val count = remember(item.body) {
        if (item.body.isEmpty()) null else runCatching { SmsMessage.calculateLength(item.body, false) }.getOrNull()
    }
    var expanded by rememberSaveable(item.id) { mutableStateOf(item.body.isNotEmpty()) }
    var requestFocus by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(focusMessage) {
        if (focusMessage) { expanded = true; requestFocus = true; onFocusHandled() }
    }
    LaunchedEffect(expanded, requestFocus) {
        if (expanded && requestFocus) { focus.requestFocus(); keyboard?.show(); requestFocus = false }
    }
    if (expanded || item.body.isNotEmpty()) {
        BasicTextField(item.body, { writer.edit(item.copy(body = it)) },
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp).focusRequester(focus),
            enabled = !writer.busy, maxLines = 4,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), decorationBox = { input ->
                Box { if (item.body.isEmpty()) Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant); input() }
            })
    }
    if (recipients != null && recipients.size > 1) {
        Text("Separate SMS to ${recipients.size} recipients", Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (count != null && (count[0] > 1 || count[2] <= 10)) {
        Text("${count[2]} / ${count[0]}", Modifier.fillMaxWidth().padding(end = 12.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.End, fontSize = 11.sp)
    }
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = attach, enabled = !writer.busy) { Icon(Icons.Filled.Person, "Attach contact as text") }
        IconButton(enabled = !writer.busy, onClick = {
            when {
                recipients == null -> writer.problem = "Check the recipient numbers."
                !writer.sendAllowed -> smsPermission.launch(Manifest.permission.SEND_SMS)
                sim == null && !writer.phoneAllowed -> phonePermission.launch(Manifest.permission.READ_PHONE_STATE)
                sim == null -> { writer.problem = "Select an active SMS SIM."; options = true }
                else -> scheduling = true
            }
        }) { Icon(Icons.Filled.DateRange, "Schedule SMS") }
        Box {
            TextButton(onClick = { options = true }, enabled = !writer.busy, modifier = Modifier.widthIn(max = 112.dp)) {
                Text(sim?.name ?: "SIM", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
                writer.sims.forEach { choice -> DropdownMenuItem(text = { Text(choice.label) }, onClick = {
                    writer.edit(item.copy(sim = choice.id)); options = false
                }) }
                if (!writer.phoneAllowed) DropdownMenuItem(text = { Text("Choose another SIM") }, onClick = {
                    options = false; phonePermission.launch(Manifest.permission.READ_PHONE_STATE)
                })
                if (writer.phoneAllowed && writer.sims.isEmpty()) DropdownMenuItem(text = { Text("No active SIM available.") },
                    onClick = { options = false }, enabled = false)
            }
        }
        if (!expanded && item.body.isEmpty()) Text(placeholder, Modifier.weight(1f).clickable { expanded = true; requestFocus = true }.padding(8.dp),
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Spacer(Modifier.weight(1f))
        if (item.body.isNotBlank()) FilledIconButton(enabled = !writer.busy && recipients != null, onClick = {
            when {
                !writer.sendAllowed -> smsPermission.launch(Manifest.permission.SEND_SMS)
                sim == null && !writer.phoneAllowed -> phonePermission.launch(Manifest.permission.READ_PHONE_STATE)
                sim == null -> { writer.problem = "Select an active SMS SIM."; options = true }
                else -> onSend(sim.id, checkNotNull(recipients).first())
            }
        }) { Icon(Icons.AutoMirrored.Filled.Send, "Send SMS") }
    }

}

@Composable
private fun ScheduleSmsDialog(item: ComposeEntry, sim: SimChoice, onDismiss: () -> Unit, onSchedule: (String, Long) -> Unit) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf(item.body) }
    var due by rememberSaveable { mutableLongStateOf(0L) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Schedule SMS") }, text = {
        Column {
            Text("Recipients", style = MaterialTheme.typography.labelMedium)
            Text(item.recipient.replace(";", ", ") + " · " + sim.label, Modifier.heightIn(max = 96.dp).verticalScroll(rememberScrollState()))
            OutlinedTextField(text, { text = it }, label = { Text("Message Text") }, maxLines = 4)
            TextButton(onClick = {
                val picked = Calendar.getInstance().apply { if (due > 0) timeInMillis = due }
                DatePickerDialog(context, { _, y, m, d ->
                    TimePickerDialog(context, { _, h, min ->
                        picked.set(y, m, d, h, min, 0)
                        picked.set(Calendar.MILLISECOND, 0)
                        due = picked.timeInMillis
                    }, picked[Calendar.HOUR_OF_DAY], picked[Calendar.MINUTE], android.text.format.DateFormat.is24HourFormat(context)).show()
                }, picked[Calendar.YEAR], picked[Calendar.MONTH], picked[Calendar.DAY_OF_MONTH]).apply {
                    datePicker.minDate = System.currentTimeMillis()
                }.show()
            }) { Text(if (due > 0) DateFormat.getDateTimeInstance().format(Date(due)) else "Set date and time") }
            Text("Android may send up to one hour late. After that, review the message before sending.", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = {
        TextButton(enabled = text.isNotBlank() && due > System.currentTimeMillis(), onClick = { onSchedule(text, due) }) { Text("Schedule SMS") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
