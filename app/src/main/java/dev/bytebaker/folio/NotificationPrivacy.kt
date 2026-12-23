package dev.bytebaker.folio

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import dev.bytebaker.folio.transport.PrivateMessageNotifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class PreviewAudience(val label: String) {
    EVERYONE("Everyone"),
    EXCEPT("Except selected people"),
    NOBODY("Nobody"),
}

internal class NotificationPrivacy(private val context: Context) {
    private val prefs = context.getSharedPreferences("notification_privacy", Context.MODE_PRIVATE)
    val silent get() = prefs.getBoolean("silent", false)
    val senders get() = prefs.getStringSet("senders", emptySet()).orEmpty()
        .filterTo(mutableSetOf()) { (contactNumber(it)?.count(Char::isDigit) ?: 0) in 7..15 }

    val audience: PreviewAudience
        get() = PreviewAudience.entries.firstOrNull { it.name == prefs.getString("audience", null) }
            ?: when {
                prefs.getBoolean("hide_previews", false) -> PreviewAudience.NOBODY
                senders.isNotEmpty() -> PreviewAudience.EXCEPT
                else -> PreviewAudience.EVERYONE
            }

    fun hidePreview(address: String): Boolean = when (audience) {
        PreviewAudience.EVERYONE -> false
        PreviewAudience.NOBODY -> true
        PreviewAudience.EXCEPT -> phoneKey(address, context.dialCountry()) in senders
    }

    fun setSilent(value: Boolean) = change { putBoolean("silent", value) }
    fun setAudience(value: PreviewAudience) = change { putString("audience", value.name) }

    fun label(number: String): String? = prefs.getString("name:$number", null)

    fun addNumber(number: String, name: String? = null): Boolean {
        val key = phoneKey(number, context.dialCountry()) ?: return false
        change {
            putStringSet("senders", senders + key)
            if (!name.isNullOrBlank()) putString("name:$key", name)
        }
        return true
    }

    fun removeNumber(number: String) = change {
        putStringSet("senders", senders - number)
        remove("name:$number")
    }

    private fun change(edit: android.content.SharedPreferences.Editor.() -> Unit) {
        PrivateMessageNotifications.updatePrivacy(context) { prefs.edit(action = edit) }
    }
}

@Composable
internal fun NotificationPrivacySettings(showPreview: Boolean, openSenders: () -> Unit) {
    val context = LocalContext.current
    val privacy = remember(context) { NotificationPrivacy(context.applicationContext) }
    var silent by remember { mutableStateOf(privacy.silent) }
    var audience by remember { mutableStateOf(privacy.audience) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    SettingsToggle("SMS notifications", !silent) {
        privacy.setSilent(!it)
        silent = !it
    }
    ListItem(headlineContent = { Text("Notification previews") }, supportingContent = { Text(audience.label) },
        modifier = Modifier.clickable(role = Role.Button) { choosing = true })
    if (showPreview) {
        Surface(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(Modifier.padding(12.dp)) {
                Text("Notification preview", style = MaterialTheme.typography.labelLarge)
                Text(when {
                    silent -> "Notifications off"
                    audience == PreviewAudience.NOBODY -> "Cedar Couriers · Open inbox to see"
                    audience == PreviewAudience.EXCEPT -> "Selected contacts · Open inbox to see"
                    else -> "Cedar Couriers · Your parcel is out for delivery"
                }, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (audience == PreviewAudience.EXCEPT) SettingsLink("Hidden senders", action = openSenders)
    if (choosing) AlertDialog(onDismissRequest = { choosing = false },
        title = { Text("Show previews for") }, text = {
            Column(Modifier.selectableGroup()) {
                for (mode in PreviewAudience.entries) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(mode == audience, role = Role.RadioButton, onClick = {
                            privacy.setAudience(mode)
                            audience = mode
                            choosing = false
                            if (mode == PreviewAudience.EXCEPT) openSenders()
                        }), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(mode == audience, onClick = null)
                        Text(mode.label, Modifier.padding(start = 12.dp))
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { choosing = false }) { Text("Cancel") } })
}

@Composable
internal fun PreviewSenderSettings() {
    val context = LocalContext.current
    val privacy = remember(context) { NotificationPrivacy(context.applicationContext) }
    var hidden by remember { mutableStateOf(privacy.senders.sorted()) }
    var entering by rememberSaveable { mutableStateOf(false) }
    var number by rememberSaveable { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) scope.launch {
            val contact = withContext(Dispatchers.IO) { context.pickedPhone(uri) }
            if (contact != null && privacy.addNumber(contact.first, contact.second)) {
                hidden = privacy.senders.sorted()
            } else Toast.makeText(context, "Couldn’t read that phone number", Toast.LENGTH_SHORT).show()
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            try {
                picker.launch(Intent(Intent.ACTION_PICK).setType(Phone.CONTENT_TYPE))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "Contact picker unavailable", Toast.LENGTH_SHORT).show()
            }
        }) { Text("Choose contact") }
        OutlinedButton(onClick = { entering = true }) { Text("Enter number") }
    }
    if (entering) {
        OutlinedTextField(number, { number = it.take(40); invalid = false }, label = { Text("Phone number") },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            isError = invalid, supportingText = if (invalid) ({ Text("Enter a valid phone number") }) else null,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { entering = false; number = ""; invalid = false }) { Text("Cancel") }
            TextButton(enabled = number.isNotBlank(), onClick = {
                if (privacy.addNumber(number)) {
                    hidden = privacy.senders.sorted()
                    entering = false
                    number = ""
                } else invalid = true
            }) { Text("Add") }
        }
    }
    if (hidden.isEmpty() && !entering) Text("No hidden senders", Modifier.padding(16.dp))
    LazyColumn {
        items(hidden, key = { it }) { key ->
            val name = privacy.label(key)
            ListItem(headlineContent = { Text(name ?: key) },
                supportingContent = if (name == null) null else ({ Text(key) }),
                trailingContent = {
                    TextButton(onClick = {
                        privacy.removeNumber(key)
                        hidden = privacy.senders.sorted()
                    }) { Text("Remove") }
                })
        }
    }
}

private fun Context.pickedPhone(uri: Uri): Pair<String, String?>? {
    if (uri.scheme != "content" || uri.authority != ContactsContract.AUTHORITY) return null
    return try {
        contentResolver.query(uri, arrayOf(Phone.NUMBER, Phone.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.let { it to cursor.getString(1) } else null
        }
    } catch (_: RuntimeException) {
        null
    }
}
