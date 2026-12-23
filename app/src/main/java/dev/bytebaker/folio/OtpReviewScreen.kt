package dev.bytebaker.folio

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SmsCleanupReview(model: InboxModel, otpOnly: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { OtpReviewStore(context.applicationContext) }
    val epoch = remember { model.phoneReviewEpoch }
    val title = if (otpOnly) "Clean up OTPs" else "Clean up other texts"
    val owner = LocalLifecycleOwner.current
    val foreground = remember { AtomicBoolean(true) }
    val stop = remember { AtomicBoolean(false) }
    val scope = rememberCoroutineScope()
    var canDelete by remember { mutableStateOf(store.canDelete()) }
    var reviewedRevision by remember { mutableLongStateOf(-1L) }
    var rows by remember { mutableStateOf<List<ReviewedOtp>?>(null) }
    val listState = rememberLazyListState()
    var chosenSenders by remember { mutableStateOf(emptySet<String>()) }
    var choosingSenders by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    val selected = remember { mutableStateMapOf<Long, Unit>() }
    var confirm by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<OtpDeleteResult?>(null) }

    fun accessCurrent(): Boolean = model.phoneReviewEpoch == epoch && model.canReadPhone()
    fun current(): Boolean = foreground.get() && accessCurrent()

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> {
                    foreground.set(true)
                    canDelete = store.canDelete()
                }
                Lifecycle.Event.ON_STOP -> {
                    foreground.set(false)
                    stop.set(true)
                    confirm = false
                }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            foreground.set(false)
            stop.set(true)
            owner.lifecycle.removeObserver(observer)
        }
    }
    LaunchedEffect(model.inboxRevision, deleting) {
        if (deleting) return@LaunchedEffect
        try {
            snapshotFlow { model.loadingHistory || model.loading }.first { !it }
            val revision = model.inboxRevision
            val candidates = if (otpOnly) model.phoneOtpCandidates(Long.MAX_VALUE)
                else model.businessCleanupCandidates()
            if (candidates == null || !accessCurrent()) {
                unavailable = true
                return@LaunchedEffect
            }
            val entries = withContext(Dispatchers.IO) { store.review(candidates, businessNames = !otpOnly) }
            if (accessCurrent() && revision == model.inboxRevision) {
                if (selected.isNotEmpty()) {
                    val next = entries.associateBy { it.sms.id }
                    selected.keys.retainAll(rows.orEmpty().mapNotNull { previous ->
                        previous.sms.id.takeIf { !previous.locked && previous == next[it] }
                    }.toSet())
                    if (selected.isEmpty()) confirm = false
                }
                rows = entries
                reviewedRevision = revision
                unavailable = false
            } else unavailable = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            unavailable = true
        }
    }

    fun leave() {
        when {
            deleting -> stop.set(true)
            choosingSenders -> choosingSenders = false
            else -> onBack()
        }
    }
    BackHandler { leave() }
    val reviewed = rows.orEmpty()
    val senders = remember(reviewed, otpOnly) {
        if (otpOnly) emptyMap() else buildMap<String, MutableSet<String>> {
            for (entry in reviewed) getOrPut(entry.senderGroup) { mutableSetOf() }.add(entry.sms.address)
        }
    }
    if (choosingSenders && accessCurrent()) {
        CleanupSenderPicker(senders, chosenSenders, onDismiss = ::leave) {
            if (chosenSenders != it) {
                chosenSenders = it
                selected.clear()
            }
            choosingSenders = false
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = ::leave) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(title, style = MaterialTheme.typography.titleLarge)
        }
        if ((unavailable && rows == null) || !accessCurrent()) {
            Text(if (otpOnly) "Couldn’t load OTPs" else "Couldn’t load messages", Modifier.padding(16.dp))
        } else if (rows == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            val selectionCurrent = !unavailable && !model.loadingHistory && reviewedRevision == model.inboxRevision
            val entries = remember(reviewed, chosenSenders) {
                if (chosenSenders.isEmpty()) reviewed else reviewed.filter { it.senderGroup in chosenSenders }
            }
            if (chosenSenders.isNotEmpty()) {
                LazyRow(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(chosenSenders.sortedWith(String.CASE_INSENSITIVE_ORDER), key = { it }) { sender ->
                        FilterChip(selected = true, enabled = !deleting, onClick = { choosingSenders = true },
                            label = { Text(sender) })
                    }
                }
            } else if (senders.isNotEmpty()) {
                OutlinedButton(enabled = !deleting, onClick = { choosingSenders = true },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { Text("All senders") }
            }
            val selectable = remember(entries) { entries.filterNot { it.locked } }
            val selectedCount = selected.size
            if (entries.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val countLabel = if (otpOnly) {
                        if (entries.size == 1) "1 OTP" else "${entries.size} OTPs"
                    } else {
                        if (entries.size == 1) "1 message" else "${entries.size} messages"
                    }
                    Text(if (selectedCount == 0) countLabel else "$selectedCount selected",
                        Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (canDelete && selectable.isNotEmpty()) {
                        val allSelected = selectable.size == selectedCount
                        TextButton(enabled = !deleting && selectionCurrent, onClick = {
                            if (allSelected) selected.clear() else selectable.forEach { selected[it.sms.id] = Unit }
                        }) { Text(if (allSelected) "Deselect all" else "Select all") }
                    }
                }
            }
            LazyColumn(Modifier.weight(1f), state = listState, contentPadding = PaddingValues(horizontal = 16.dp)) {
                if (entries.isEmpty()) item {
                    Text(if (otpOnly) "No OTPs" else "No messages", Modifier.padding(vertical = 16.dp))
                }
                items(entries, key = { it.sms.id }) { entry ->
                    CleanupEntry(
                        entry, selected.containsKey(entry.sms.id),
                        selectable = canDelete && !entry.locked,
                        enabled = !deleting && selectionCurrent,
                        modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                    ) {
                        if (selected.remove(entry.sms.id) == null) selected[entry.sms.id] = Unit
                    }
                }
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    result?.let { outcome ->
                        val summary = buildList {
                            add("${outcome.deleted} deleted")
                            if (outcome.skipped > 0) add("${outcome.skipped} skipped")
                            if (outcome.failed > 0) add("${outcome.failed} failed")
                            if (outcome.pending > 0) add("${outcome.pending} left")
                        }.joinToString(" · ")
                        Text(summary, style = MaterialTheme.typography.labelLarge)
                    }
                }
                when {
                    deleting -> TextButton(onClick = { stop.set(true) }) { Text("Stop") }
                    entries.isNotEmpty() && canDelete ->
                        Button(enabled = selectedCount > 0 && selectionCurrent, onClick = { confirm = true }) {
                            Text("Delete ($selectedCount)")
                        }
                    entries.isNotEmpty() -> RequestSmsRoleButton { canDelete = store.canDelete() }
                }
            }
            if (confirm) ConfirmSmsDeletion(
                title = when {
                    otpOnly -> if (selectedCount == 1) "Delete 1 OTP text?" else "Delete $selectedCount OTP texts?"
                    selectedCount == 1 -> "Delete 1 message?"
                    else -> "Delete $selectedCount messages?"
                },
                busy = deleting,
                canWrite = canDelete && selectionCurrent && selectedCount > 0,
                onDismiss = { confirm = false },
                onConfirm = {
                    if (!deleting && current() && confirm && reviewedRevision == model.inboxRevision) {
                        confirm = false
                        val confirmed = selectable.filter { selected.containsKey(it.sms.id) }
                        deleting = true
                        stop.set(false)
                        scope.launch {
                            val outcome = model.reconcilePhoneWrites(epoch) {
                                store.deleteConfirmed(confirmed,
                                    stillCurrent = { current() && !stop.get() }, isProtected = model::phoneCleanupProtected)
                            } ?: OtpDeleteResult(emptySet(), 0, 0, confirmed.size)
                            rows = rows?.filterNot { it.sms.id in outcome.deletedIds }
                            result = outcome
                            selected.clear()
                            deleting = false
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun CleanupEntry(entry: ReviewedOtp, checked: Boolean, selectable: Boolean, enabled: Boolean,
    modifier: Modifier, toggle: () -> Unit) {
    val sms = entry.sms
    val context = LocalContext.current
    val metadata = DateUtils.formatDateTime(context, sms.time,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME)
    Column(modifier) {
        Row(Modifier.fillMaxWidth()
            .then(if (selectable) Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox) { toggle() } else Modifier)
            .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (enabled) Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
            Column(Modifier.weight(1f)) {
                Text(sms.address, style = MaterialTheme.typography.titleSmall)
                Text(sms.body, style = MaterialTheme.typography.bodyMedium)
                Text(if (entry.locked) "$metadata · Locked" else metadata, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun CleanupSenderPicker(
    senders: Map<String, Set<String>>,
    current: Set<String>,
    onDismiss: () -> Unit,
    onApply: (Set<String>) -> Unit,
) {
    var selected by remember { mutableStateOf(current) }
    var search by remember { mutableStateOf("") }
    val query = search.trim()
    val matching = (senders.keys + current).filter { sender ->
        sender.contains(query, ignoreCase = true) ||
            senders[sender].orEmpty().any { it.contains(query, ignoreCase = true) }
    }.sortedWith(String.CASE_INSENSITIVE_ORDER)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text("Filter senders", style = MaterialTheme.typography.titleLarge)
        }
        OutlinedTextField(search, { search = it }, label = { Text("Find sender") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp)) {
            items(matching, key = { it }) { sender ->
                val checked = sender in selected
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox) {
                    selected = if (it) selected + sender else selected - sender
                }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, onCheckedChange = null)
                    Text(sender, Modifier.padding(start = 12.dp))
                }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { onApply(emptySet()) }) { Text("All senders") }
            Button(onClick = { onApply(selected) }) { Text("Apply") }
        }
    }
}
