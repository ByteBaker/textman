package dev.bytebaker.folio.transport

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class SmsContact(val name: String, val number: String)

internal fun ContentResolver.smsContacts(uri: Uri): List<SmsContact> =
    query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use { cursor ->
        buildList {
            var checked = 0
            while (checked++ < 10 && cursor.moveToNext()) {
                val number = cursor.getString(1).orEmpty()
                if (MessagingActions.canReply(number)) add(SmsContact(cursor.getString(0).orEmpty(), number))
            }
        }
    }.orEmpty().distinct()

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

@Composable
internal fun RecipientSuggestions(query: String, onSelect: (SmsContact) -> Unit) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) }
    var denied by remember { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(context, owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> granted = context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
                Lifecycle.Event.ON_PAUSE -> granted = false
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
    if (query.length !in 2..80) return
    if (!granted) {
        if (query.any(Char::isLetter)) {
            if (denied) Text("Use the contact picker or enter a phone number.", Modifier.padding(12.dp))
            else TextButton(onClick = { permission.launch(Manifest.permission.READ_CONTACTS) }) { Text("Search contacts") }
        }
        return
    }
    key(query, granted) {
        val results by produceState(emptyList<SmsContact>()) {
            delay(150)
            val uri = Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(query)).buildUpon()
                .appendQueryParameter(ContactsContract.LIMIT_PARAM_KEY, "10").build()
            value = withContext(Dispatchers.IO) { runCatching { context.contentResolver.smsContacts(uri) }.getOrDefault(emptyList()) }
        }
        results.filter { it.number != query }.forEach { contact ->
            Column(Modifier.fillMaxWidth().clickable { onSelect(contact) }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                if (contact.name.isNotEmpty()) Text(contact.name, style = MaterialTheme.typography.bodyLarge)
                Text(contact.number, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
