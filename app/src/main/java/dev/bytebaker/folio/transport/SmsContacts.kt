package dev.bytebaker.folio.transport

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.bytebaker.folio.MessagingActions
import dev.bytebaker.folio.canReadContacts
import dev.bytebaker.folio.contactNumber
import dev.bytebaker.folio.dialCountry
import dev.bytebaker.folio.e164
import dev.bytebaker.folio.nationalForm
import dev.bytebaker.folio.smsSenderName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class SmsContact(val name: String, val number: String)

private const val SUGGESTION_LIMIT = 10

private fun ContentResolver.smsContacts(
    uri: Uri,
    selection: String? = null,
    args: Array<String>? = null,
    matches: (String) -> Boolean = { true },
): List<SmsContact> =
    query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), selection, args, null)?.use { cursor ->
        buildSet {
            while (size < SUGGESTION_LIMIT && cursor.moveToNext()) {
                val number = cursor.getString(1).orEmpty()
                if (MessagingActions.canReply(number) && matches(number)) add(SmsContact(cursor.getString(0).orEmpty(), number))
            }
        }.toList()
    }.orEmpty()

private fun Context.searchRecipients(query: String): List<SmsContact> {
    if (!canReadContacts()) return emptyList()
    val number = contactNumber(query)
    val uri = Phone.CONTENT_FILTER_URI.buildUpon().appendPath(number ?: query)
        .appendQueryParameter(ContactsContract.LIMIT_PARAM_KEY, SUGGESTION_LIMIT.toString()).build()
    val matches = runCatching { contentResolver.smsContacts(uri) }.getOrDefault(emptyList())
    if (number == null || number.startsWith('+') || matches.size >= SUGGESTION_LIMIT) return matches

    // Android matches the stored prefix, which may start with a country code.
    val country = dialCountry()
    val prefixes = (1..3).map { "+${"_".repeat(it)}$number%" }
    val selection = prefixes.joinToString(" OR ") { "${Phone.NORMALIZED_NUMBER} LIKE ?" }
    val nationalMatches = runCatching {
        contentResolver.smsContacts(Phone.CONTENT_URI, selection, prefixes.toTypedArray()) { saved ->
            val international = contactNumber(saved)?.let { e164(it, country) }
            international?.let { nationalForm(it, country) }?.startsWith(number) == true
        }
    }.getOrDefault(emptyList())
    return (matches + nationalMatches).distinct().take(SUGGESTION_LIMIT)
}

@Composable
internal fun rememberContactPicker(onContact: (SmsContact) -> Unit, onError: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestContact by rememberUpdatedState(onContact)
    val latestError by rememberUpdatedState(onError)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == android.app.Activity.RESULT_OK && uri?.scheme == ContentResolver.SCHEME_CONTENT) {
            scope.launch {
                val contact = withContext(Dispatchers.IO) { runCatching { context.contentResolver.smsContacts(uri).firstOrNull() }.getOrNull() }
                if (contact == null) latestError("Choose a contact with an SMS phone number.") else latestContact(contact)
            }
        }
    }
    return {
        try { launcher.launch(Intent(Intent.ACTION_PICK, Phone.CONTENT_URI)) }
        catch (_: ActivityNotFoundException) { latestError("No contacts picker is available. Enter a phone number.") }
        catch (_: SecurityException) { latestError("Android could not open the contacts picker.") }
    }
}

internal data class RecipientContactsAccess(val granted: Boolean, val denied: Boolean, val request: () -> Unit)

@Composable
internal fun rememberRecipientContactsAccess(): RecipientContactsAccess {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.canReadContacts()) }
    var denied by remember { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(context, owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> granted = context.canReadContacts()
                Lifecycle.Event.ON_STOP -> granted = false
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        denied = !it
    }
    return RecipientContactsAccess(granted, denied) { permission.launch(Manifest.permission.READ_CONTACTS) }
}

@Composable
internal fun rememberRecipientName(number: String, granted: Boolean): String? {
    if (!granted || !MessagingActions.canReply(number)) return null
    val context = LocalContext.current
    return key(number) {
        produceState<String?>(null) {
            delay(150)
            val name = withContext(Dispatchers.IO) { context.smsSenderName(number) }
            value = name.takeUnless { it == number }
        }.value
    }
}

@Composable
internal fun RecipientSuggestions(query: String, access: RecipientContactsAccess, onSelect: (SmsContact) -> Unit) {
    val text = query.trim()
    if (text.length !in 2..80) return
    if (!access.granted) {
        if (!access.denied) TextButton(onClick = access.request) { Text("Search contacts") }
        else if (text.any(Char::isLetter)) Text("Use the contact picker or enter a phone number.", Modifier.padding(12.dp))
        return
    }
    val context = LocalContext.current
    key(text) {
        val results by produceState(emptyList<SmsContact>()) {
            delay(150)
            value = withContext(Dispatchers.IO) { context.searchRecipients(text) }
        }
        results.forEach { contact ->
            Column(Modifier.fillMaxWidth().clickable { onSelect(contact) }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                if (contact.name.isNotEmpty()) Text(contact.name, style = MaterialTheme.typography.bodyLarge)
                Text(contact.number, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
