package dev.bytebaker.folio

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.DateUtils
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected as semanticsSelected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import dev.bytebaker.folio.transport.ThreadReplyEditor
import uniffi.organizer.Mailbox
import uniffi.organizer.Conversation

@Composable
fun ColumnScope.ThreadScreen(model: InboxModel, thread: Conversation) {
    var menu by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    val revision = model.conversationRevision
    var selected by remember(thread.address, revision) { mutableStateOf(emptySet<Long>()) }
    var actionId by remember(thread.address) { mutableStateOf<Long?>(null) }
    var detailsId by remember(thread.address) { mutableStateOf<Long?>(null) }
    var messageLink by remember(thread.address) { mutableStateOf<MessageLink?>(null) }
    var archiving by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val dark = colors.isDarkPalette
    val modern = LocalInterfaceStyle.current == InterfaceStyle.MODERN
    val textOffset = LocalMessageTextSize.current.offset
    fun back() {
        when {
            actionId != null -> actionId = null
            selected.isNotEmpty() -> selected = emptySet()
            else -> model.back()
        }
    }
    BackHandler(onBack = ::back)
    Row(Modifier.fillMaxWidth().heightIn(min = if (modern) 60.dp else 56.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = ::back) {
            if (selected.isEmpty()) Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to inbox")
            else Icon(Icons.Default.Close, "Cancel selection")
        }
        if (selected.isEmpty()) {
            val contact = rememberContact(thread.address)
            SenderAvatar(thread.address, contact = contact)
            ContactTitle(thread.address, contact, Modifier.weight(1f).padding(horizontal = 12.dp), fontSize = 22.sp)
            if (MessagingActions.canReply(thread.address) && model.source == InboxSource.PHONE) {
                IconButton(onClick = {
                    try { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", thread.address, null))) }
                    catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, "No dialer available", Toast.LENGTH_SHORT).show()
                    }
                }) { Icon(Icons.Default.Call, "Call") }
            }
        } else {
            Text(selected.size.toString(), Modifier.weight(1f), fontSize = 20.sp)
            val remove = thread.messages.filter { it.id in selected }.all { it.starred }
            IconButton(onClick = {
                model.setThreadStars(thread, selected, !remove, revision)
                selected = emptySet()
            }) {
                if (remove) Icon(Icons.Filled.Star, "Remove star")
                else Icon(painterResource(R.drawable.star_outline), "Star message")
            }
            if (model.source == InboxSource.PHONE) {
                IconButton(onClick = { model.reviewThreadDeletion(thread, selected, revision) }) {
                    Icon(Icons.Default.Delete, "Delete")
                }
            }
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More options") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (selected.isEmpty()) {
                    DropdownMenuItem(text = { Text("Move to") }, onClick = { menu = false; moving = true })
                    if (model.filters.mailbox != Mailbox.ARCHIVE) DropdownMenuItem(text = { Text("Archive") },
                        onClick = { menu = false; archiving = true })
                    if (model.filters.mailbox != null) DropdownMenuItem(text = { Text("Move to Inbox") }, onClick = {
                        menu = false; model.setThreadMailbox(thread, null, revision); model.back()
                    })
                } else {
                    DropdownMenuItem(text = { Text("Copy SMS") }, onClick = {
                        menu = false
                        val messages = thread.messages.filter { it.id in selected }
                        copyText(context, "SMS", messages.joinToString("\n") { it.body }, messages.any { it.verificationCode != null })
                        selected = emptySet()
                    })
                }
                if (model.source == InboxSource.PHONE) {
                    DropdownMenuItem(text = { Text("Block") }, onClick = {
                        menu = false
                        model.setThreadMailbox(thread, Mailbox.BLOCKED, revision)
                    })
                }
                DropdownMenuItem(text = { Text("Select All") }, onClick = {
                    menu = false; selected = thread.messages.map { it.id }.toSet()
                })
                if (model.source == InboxSource.PHONE) {
                    DropdownMenuItem(
                        text = { Text(if (selected.isEmpty()) "Delete conversation" else "Delete") },
                        onClick = {
                            menu = false
                            val ids = selected.ifEmpty { thread.messages.mapTo(mutableSetOf()) { it.id } }
                            model.reviewThreadDeletion(thread, ids, revision)
                        },
                    )
                }
            }
        }
    }
    if (moving) MoveDialog(onDismiss = { moving = false }) { category ->
        model.move(thread, category, revision)
        moving = false
    }
    messageLink?.let { MessageLinkActions(it, onDismiss = { messageLink = null }) }
    if (archiving) {
        AlertDialog(onDismissRequest = { archiving = false }, title = { Text("Archive this conversation?") },
            confirmButton = { TextButton(onClick = {
                archiving = false; model.setThreadMailbox(thread, Mailbox.ARCHIVE, revision)
            }) { Text("Move") } }, dismissButton = { TextButton(onClick = { archiving = false }) { Text("Cancel") } })
    }
    val focusIndex = remember(thread.messages, model.focusId) { thread.messages.indexOfFirst { it.id == model.focusId } }
    // Keep the newest bubble against the bottom as the draft, reply bar and keyboard change height.
    // An explicit jump to an older message still places that message at the top.
    val openAtEnd = rememberSaveable { focusIndex == -1 || focusIndex == thread.messages.lastIndex }
    val messages = remember(thread.messages, openAtEnd) {
        if (openAtEnd) thread.messages.asReversed() else thread.messages
    }
    val zone = ZoneId.systemDefault()
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 12.dp)) {
        val bubbleWidth = minOf(480.dp, maxOf(1.dp, maxWidth - 48.dp))
        LazyColumn(
            state = rememberLazyListState(initialFirstVisibleItemIndex = if (openAtEnd) 0 else focusIndex.coerceAtLeast(0)),
            reverseLayout = openAtEnd,
            contentPadding = PaddingValues(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.Top),
        ) {
            itemsIndexed(messages, key = { _, sms -> sms.id }) { index, sms ->
                val date = Instant.ofEpochMilli(sms.time).atZone(zone).toLocalDate()
                val previous = messages.getOrNull(if (openAtEnd) index + 1 else index - 1)
                Column {
                    if (previous == null || Instant.ofEpochMilli(previous.time).atZone(zone).toLocalDate() != date) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Text(DateUtils.formatDateTime(context, sms.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR),
                                Modifier.semantics { heading() }, fontSize = 11.sp, color = colors.onSurfaceVariant)
                        }
                    }
                    if (actionId == sms.id) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (sms.outgoing) Arrangement.End else Arrangement.Start) {
                            IconButton(onClick = { copyText(context, "SMS", sms.body, sms.verificationCode != null); actionId = null }) {
                                Icon(painterResource(R.drawable.copy_text), "Copy SMS")
                            }
                            IconButton(onClick = {
                                actionId = null
                                val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, sms.body)
                                try {
                                    context.startActivity(Intent.createChooser(share, null))
                                } catch (_: ActivityNotFoundException) {
                                    Toast.makeText(context, "No app available to share this message", Toast.LENGTH_SHORT).show()
                                }
                            }) { Icon(Icons.Default.Share, "Share SMS") }
                            if (sms.id in model.unsent && MessagingActions.canReply(sms.address)) {
                                IconButton(onClick = {
                                    actionId = null
                                    if (!MessagingActions.compose(context, sms.address, sms.body))
                                        Toast.makeText(context, "Couldn’t open the message editor", Toast.LENGTH_SHORT).show()
                                }) { Icon(Icons.Default.Refresh, "Edit and send again") }
                            }
                            if (model.source == InboxSource.PHONE) {
                                IconButton(onClick = {
                                    actionId = null
                                    if (!MessagingActions.compose(context, body = sms.body))
                                        Toast.makeText(context, "Couldn’t open the message editor", Toast.LENGTH_SHORT).show()
                                }) { Icon(Icons.AutoMirrored.Filled.ArrowForward, "Forward SMS") }
                            }
                            IconButton(onClick = {
                                model.setThreadStars(thread, setOf(sms.id), !sms.starred, revision)
                                actionId = null
                            }) {
                                if (sms.starred) Icon(Icons.Filled.Star, "Remove star")
                                else Icon(painterResource(R.drawable.star_outline), "Star message")
                            }
                            IconButton(onClick = { selected = setOf(sms.id); actionId = null }) { Icon(Icons.Default.Check, "Select SMS") }
                            IconButton(onClick = { detailsId = sms.id; actionId = null }) { Icon(Icons.Default.Info, "View Message Details") }
                        }
                    }
                    if (detailsId == sms.id) {
                        AlertDialog(onDismissRequest = { detailsId = null }, title = { Text("Message details") },
                            text = { Column {
                                Text(if (sms.outgoing) "To ${sms.address}" else "From ${sms.address}")
                                Text(DateUtils.formatDateTime(context, sms.time, DateUtils.FORMAT_SHOW_DATE or
                                    DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME))
                            } }, confirmButton = { TextButton(onClick = { detailsId = null }) { Text("OK") } })
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (sms.outgoing) Arrangement.End else Arrangement.Start,
                        verticalAlignment = Alignment.CenterVertically) {
                        val isSelected = sms.id in selected
                        fun select() {
                            actionId = null
                            selected = if (isSelected) selected - sms.id else selected + sms.id
                        }
                        fun tap() {
                            if (selected.isNotEmpty()) select()
                            else actionId = if (actionId == sms.id) null else sms.id
                        }
                        if (isSelected && sms.outgoing) MessageSelectionCheck()
                        val bubble = colors.messageColors(dark, sms.outgoing, isSelected)
                        Surface(
                            modifier = Modifier.widthIn(max = bubbleWidth).semantics { semanticsSelected = isSelected }
                                .combinedClickable(onClick = ::tap, onLongClickLabel = "Select message", onLongClick = ::select),
                            shape = if (modern) RoundedCornerShape(
                                topStart = 17.dp, topEnd = 17.dp,
                                bottomStart = if (sms.outgoing) 17.dp else 5.dp,
                                bottomEnd = if (sms.outgoing) 5.dp else 17.dp,
                            ) else RoundedCornerShape(12.dp),
                            color = bubble.background,
                            contentColor = bubble.body,
                        ) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                LinkedMessageText(sms.body, sms.verificationCode, textOffset,
                                    linksEnabled = selected.isEmpty(), onTap = ::tap, onSelect = ::select) {
                                    actionId = null
                                    messageLink = it
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (sms.starred) Icon(Icons.Filled.Star, "Starred message", Modifier.size(14.dp))
                                    Text(DateUtils.formatDateTime(context, sms.time, DateUtils.FORMAT_SHOW_TIME),
                                        Modifier.padding(top = 2.dp), fontSize = 12.sp, color = bubble.timestamp)
                                    if (sms.outgoing && model.source == InboxSource.PHONE) model.unsent[sms.id].let {
                                        if (it == null) SmsReceiptLabel(sms.id)
                                        else Text(it.label, Modifier.padding(start = 8.dp), fontWeight = FontWeight.Bold,
                                            style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        if (isSelected && !sms.outgoing) MessageSelectionCheck()
                    }
                }
            }
        }
    }
    if (model.source == InboxSource.PHONE) {
        if (MessagingActions.canReply(thread.address)) {
            ThreadReplyEditor(thread.address)
        } else {
            Text("Can't reply to this sender", Modifier.align(Alignment.CenterHorizontally).padding(8.dp),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun MessageSelectionCheck() {
    Icon(Icons.Default.Check, contentDescription = null,
        modifier = Modifier.padding(horizontal = 8.dp).size(20.dp).testTag("Message selection check"),
        tint = MaterialTheme.colorScheme.primary)
}

internal fun copyText(context: Context, label: String, value: String, sensitive: Boolean) {
    val clip = ClipData.newPlainText(label, value)
    if (sensitive) clip.description.extras = PersistableBundle().apply {
        putBoolean("android.content.extra.IS_SENSITIVE", true)
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
