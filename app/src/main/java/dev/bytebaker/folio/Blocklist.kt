package dev.bytebaker.folio

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import uniffi.organizer.savedArchivedSenders
import uniffi.organizer.savedBlockedSenders

internal fun String.senderKey(country: String): String = senderAlias(this, country) ?: trim()

private fun Context.senderMatches(address: String, senders: List<String>): Boolean {
    if (senders.isEmpty()) return false
    val country = dialCountry()
    val key = address.senderKey(country)
    return senders.any { it.senderKey(country) == key }
}

private fun Context.savedPhoneChanges() = getSharedPreferences("phone", Context.MODE_PRIVATE)
    .getString("changes", null).orEmpty()

// Texts from a promotional ID never alert, so notifications only need to check full blocks.
internal fun Context.isBlockedSender(address: String): Boolean =
    senderMatches(address, savedBlockedSenders(savedPhoneChanges()))

internal fun Context.isLockedArchiveSender(address: String): Boolean =
    getSharedPreferences("archive", Context.MODE_PRIVATE).getBoolean("locked", false) &&
        senderMatches(address, savedArchivedSenders(savedPhoneChanges()))

internal data class BlockedSender(val address: String, val promotionsOnly: Boolean)

/** A listed business uses separate IDs for promotions and for service texts such as OTPs. */
@Composable
internal fun BlockBusinessDialog(otherSenders: Boolean = false, onDismiss: () -> Unit, onBlock: (promotionsOnly: Boolean) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (otherSenders) "Block selected senders?" else "Block sender?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Block promotions hides texts from sender IDs that end in -P, unless TextMan finds an OTP in them. " +
                    "Texts from the business’s other IDs still arrive: payment alerts, but also some adverts.")
                if (otherSenders) Text("You also selected phone numbers or other senders. Only Block everything blocks them.",
                    Modifier.padding(top = 8.dp))
                Text("Block everything also hides OTPs and payment alerts.",
                    Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = { onBlock(false) }) { Text("Block everything", color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = { onBlock(true) }) { Text("Block promotions") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
internal fun BlocklistScreen(model: InboxModel) {
    var adding by rememberSaveable { mutableStateOf(false) }
    var business by rememberSaveable { mutableStateOf<String?>(null) }
    if (model.source != InboxSource.PHONE) {
        Text("Allow SMS access", Modifier.padding(16.dp))
        return
    }
    val senders by produceState<List<BlockedSender>?>(null, model.inboxRevision, model.loading, model.loadingHistory) {
        value = model.blockedSenders()
    }
    val rows = senders
    if (rows == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    LazyColumn {
        item { TextButton(onClick = { adding = true }, Modifier.padding(horizontal = 8.dp)) { Text("Block sender") } }
        if (rows.isEmpty()) item { Text("No blocked senders", Modifier.padding(16.dp)) }
        items(rows, key = { it.address }) { (address, promotionsOnly) ->
            val contact = rememberContact(address)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                SenderAvatar(address, contact = contact)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    ContactTitle(knownBusinessSenderName(address) ?: address, contact,
                        fontSize = MaterialTheme.typography.bodyLarge.fontSize)
                    if (promotionsOnly) Text("Promotions only", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { model.updateBlocklist(address, false) }) { Text("Unblock") }
            }
        }
    }
    business?.let { sender ->
        BlockBusinessDialog(onDismiss = { business = null }) { promotionsOnly ->
            model.updateBlocklist(sender, true, promotionsOnly)
            business = null
        }
    }
    if (adding) {
        var sender by rememberSaveable { mutableStateOf("") }
        AlertDialog(onDismissRequest = { adding = false }, title = { Text("Block sender") },
            text = { OutlinedTextField(sender, { sender = it }, label = { Text("Number or sender ID") }, singleLine = true) },
            confirmButton = { TextButton(enabled = sender.isNotBlank() && sender.length <= 64 && sender.none(Char::isISOControl),
                onClick = {
                    if (isBusinessSender(sender)) business = sender else model.updateBlocklist(sender, true)
                    adding = false
                }) { Text("Block") } },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } })
    }
}
