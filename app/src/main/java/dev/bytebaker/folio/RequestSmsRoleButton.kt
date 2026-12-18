package dev.bytebaker.folio

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony.Sms
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.bytebaker.folio.transport.IncomingSmsReceiver
import dev.bytebaker.folio.transport.reconcileOutbound

@Suppress("DEPRECATION")
private fun Context.smsRoleRequest(): Intent? {
    if (Build.VERSION.SDK_INT < 29) {
        return Intent(Sms.Intents.ACTION_CHANGE_DEFAULT).putExtra(Sms.Intents.EXTRA_PACKAGE_NAME, packageName)
    }
    val roles = getSystemService(RoleManager::class.java) ?: return null
    return if (roles.isRoleAvailable(RoleManager.ROLE_SMS)) roles.createRequestRoleIntent(RoleManager.ROLE_SMS) else null
}

@Composable
internal fun RequestSmsRoleButton(onRoleChanged: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val app = context.applicationContext
    val appName = stringResource(R.string.app_name)
    var held by remember { mutableStateOf(app.holdsSmsRole()) }
    var pending by rememberSaveable { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf("") }
    val reportRole by rememberUpdatedState(onRoleChanged)
    LifecycleResumeEffect(app) {
        held = app.holdsSmsRole()
        reportRole(held)
        onPauseOrDispose { }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        pending = false
        held = app.holdsSmsRole()
        if (held) {
            IncomingSmsReceiver.retryPending(app)
            reconcileOutbound(app)
        }
        message = if (held) "" else "Your current SMS app still handles incoming messages."
        reportRole(held)
    }
    Column {
        if (held) {
            Text("$appName is the default SMS app.", style = MaterialTheme.typography.bodySmall)
        } else {
            Button(enabled = !pending, onClick = {
                if (pending) return@Button
                message = ""
                try {
                    val intent = app.smsRoleRequest()
                    if (intent == null) message = "The SMS app picker is unavailable on this device."
                    else {
                        pending = true
                        launcher.launch(intent)
                    }
                } catch (_: ActivityNotFoundException) {
                    pending = false
                    message = "Android could not open the default SMS app picker."
                } catch (_: SecurityException) {
                    pending = false
                    message = "Android blocked the default SMS app picker."
                }
            }) { Text("Choose default SMS app") }
            if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
        }
    }
}
