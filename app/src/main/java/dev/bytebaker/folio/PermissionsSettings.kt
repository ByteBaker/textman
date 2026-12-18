package dev.bytebaker.folio

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect

@Composable
internal fun PermissionsSettings(model: InboxModel) {
    val context = LocalContext.current
    val activity = LocalActivity.current as? MainActivity ?: return
    val items = remember {
        listOf(Manifest.permission.READ_SMS to "Read SMS", Manifest.permission.SEND_SMS to "Send SMS",
            Manifest.permission.READ_CONTACTS to "Contacts", Manifest.permission.READ_PHONE_STATE to "SIM details",
            Manifest.permission.POST_NOTIFICATIONS to "Notifications")
    }
    fun allowed(permission: String): Boolean = if (permission == Manifest.permission.POST_NOTIFICATIONS)
        context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        else context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    var access by remember { mutableStateOf(items.associate { (permission, _) -> permission to allowed(permission) }) }
    var requesting by rememberSaveable { mutableStateOf<String?>(null) }
    val requested = remember { context.getSharedPreferences("permission_requests", 0) }
    LifecycleResumeEffect(context) {
        access = items.associate { (permission, _) -> permission to allowed(permission) }
        onPauseOrDispose { }
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (requesting == Manifest.permission.READ_SMS && it) model.openPhone()
        requesting = null
        access = items.associate { (permission, _) -> permission to allowed(permission) }
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        RequestSmsRoleButton()
        if (context.holdsSmsRole()) {
            SettingsLink("Change default SMS app") {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            }
        }
    }
    for ((permission, label) in items) {
        val granted = access[permission] == true
        ListItem(headlineContent = { Text(label) },
            supportingContent = { Text(if (granted) "Allowed" else "Not allowed") },
            modifier = Modifier.clickable(enabled = requesting == null, role = Role.Button) {
                if (permission == Manifest.permission.READ_CONTACTS) {
                    activity.requestContactNames()
                } else if (granted || (permission == Manifest.permission.POST_NOTIFICATIONS && Build.VERSION.SDK_INT < 33) ||
                    (requested.getBoolean(permission, false) && !activity.shouldShowRequestPermissionRationale(permission))) {
                    val intent = if (permission == Manifest.permission.POST_NOTIFICATIONS)
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                    else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))
                    activity.startActivity(intent)
                } else {
                    requested.edit().putBoolean(permission, true).apply()
                    requesting = permission
                    request.launch(permission)
                }
            })
    }
}
