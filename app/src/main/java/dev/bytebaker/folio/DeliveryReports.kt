package dev.bytebaker.folio

import android.content.Context
import android.provider.Telephony.Sms
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import dev.bytebaker.folio.transport.statusRevision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun Context.sendingPreferences() = getSharedPreferences("sending", Context.MODE_PRIVATE)

internal fun Context.deliveryReportsEnabled(): Boolean = sendingPreferences().getBoolean("delivery_reports", false)

internal fun Context.setDeliveryReportsEnabled(enabled: Boolean) {
    sendingPreferences().edit { putBoolean("delivery_reports", enabled) }
}

@Composable
internal fun DeliveryReportsSetting(showPreview: Boolean = false) {
    val context = LocalContext.current
    var enabled by remember(context) { mutableStateOf(context.deliveryReportsEnabled()) }
    Column {
        SettingsToggle("Delivery reports", enabled) {
            context.setDeliveryReportsEnabled(it)
            enabled = it
        }
        Text("Show carrier delivery confirmations", Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (showPreview) Text(if (enabled) "See you soon · Delivered" else "See you soon",
            Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

internal fun Context.smsReceipt(messageId: Long): String? = try {
    contentResolver.query(Sms.CONTENT_URI, arrayOf(Sms.STATUS), "${Sms._ID}=? AND ${Sms.TYPE}=?",
        arrayOf(messageId.toString(), Sms.MESSAGE_TYPE_SENT.toString()), null)?.use { cursor ->
        if (!cursor.moveToFirst() || cursor.isNull(0)) null else when (cursor.getInt(0)) {
            Sms.STATUS_COMPLETE -> "Delivered"
            Sms.STATUS_NONE, Sms.STATUS_PENDING -> "Sent"
            else -> null
        }
    }
} catch (_: RuntimeException) {
    null
}

@Composable
internal fun SmsReceiptLabel(messageId: Long) {
    val context = LocalContext.current
    if (!remember(context) { context.deliveryReportsEnabled() }) return
    val revision by statusRevision.collectAsState()
    val label by produceState<String?>(null, context, messageId, revision) {
        value = withContext(Dispatchers.IO) { context.smsReceipt(messageId) }
    }
    label?.let { Text(it, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelSmall) }
}
