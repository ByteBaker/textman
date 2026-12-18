package dev.bytebaker.folio.transport

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.BaseColumns
import android.provider.Telephony.Sms
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import dev.bytebaker.folio.AppearanceStore
import dev.bytebaker.folio.ConfirmSmsDeletion
import dev.bytebaker.folio.FolioTheme
import dev.bytebaker.folio.deleteUnlockedSms
import dev.bytebaker.folio.holdsSmsRole
import dev.bytebaker.folio.isBlockedSender
import dev.bytebaker.folio.isLockedArchiveSender
import dev.bytebaker.folio.recordNoticeRead
import dev.bytebaker.folio.smsBodySha256
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val BODY_DIGEST = "otp_body_digest"

private fun messageDigest(address: String, body: String) = smsBodySha256("${address.length}:$address$body")

internal fun SmsArrival.notificationKey(): Uri = Uri.Builder().scheme("folio-sms-notice").authority("sms")
    .appendPath(id.toString()).appendPath(received.toString())
    .appendQueryParameter("digest", messageDigest(address, body)).build()

internal fun smsNoticeIntent(context: Context, sms: SmsArrival, component: Class<*>): Intent =
    Intent(context, component).setData(sms.notificationKey())

/** The row ID and timestamp may be reused. Match the original sender and body as well. */
internal fun Context.readNotifiedSms(intent: Intent): SmsArrival? {
    val uri = intent.data ?: return null
    if (uri.authority != "sms" || (uri.scheme != "folio-sms-notice" && uri.scheme != "folio-otp")) return null
    val path = uri.pathSegments.takeIf { it.size == 2 } ?: return null
    val id = path[0].toLongOrNull() ?: return null
    val received = path[1].toLongOrNull() ?: return null
    val digest = uri.getQueryParameter("digest") ?: intent.getStringExtra(BODY_DIGEST) ?: return null
    return contentResolver.query(Sms.Inbox.CONTENT_URI, arrayOf(Sms.ADDRESS, Sms.BODY),
        "${BaseColumns._ID}=? AND ${Sms.DATE}=?", arrayOf(id.toString(), received.toString()), null)?.use { row ->
        if (!row.moveToFirst()) return@use null
        val address = row.getString(0) ?: return@use null
        val body = row.getString(1) ?: return@use null
        if (messageDigest(address, body) != digest || isBlockedSender(address) || isLockedArchiveSender(address)) return@use null
        SmsArrival(id, received, address, body)
    }
}

private fun Context.canChangeNotifiedSms(): Boolean = holdsSmsRole() &&
    getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

internal fun Context.markNotifiedSmsRead(intent: Intent): Boolean {
    if (!canChangeNotifiedSms()) return false
    val sms = readNotifiedSms(intent) ?: return false
    val updated = recordNoticeRead(sms) {
        if (!canChangeNotifiedSms() || isBlockedSender(sms.address) || isLockedArchiveSender(sms.address)) {
            return@recordNoticeRead false
        }
        contentResolver.update(Sms.CONTENT_URI, ContentValues().apply { put(Sms.READ, 1); put(Sms.SEEN, 1) },
            "${BaseColumns._ID}=? AND ${Sms.TYPE}=? AND ${Sms.DATE}=? AND ${Sms.ADDRESS}=? AND ${Sms.BODY}=?",
            arrayOf(sms.id.toString(), Sms.MESSAGE_TYPE_INBOX.toString(), sms.received.toString(), sms.address, sms.body)) == 1
    }
    if (updated) PrivateMessageNotifications.dismiss(this, sms)
    return updated
}

internal fun Context.deleteNotifiedSms(intent: Intent): Boolean {
    if (!canChangeNotifiedSms()) return false
    val sms = readNotifiedSms(intent) ?: return false
    if (!canChangeNotifiedSms()) return false
    val deleted = contentResolver.deleteUnlockedSms(sms.id, sms.address, sms.body, sms.received, outgoing = false)
    if (deleted == 1) PrivateMessageNotifications.dismiss(this, sms)
    return deleted == 1
}

class MarkNotifiedSmsReadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        transportIo.execute {
            try {
                runCatching { context.markNotifiedSmsRead(intent) }
            } finally {
                pending.finish()
            }
        }
    }
}

class DeleteNotifiedOtpReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        transportIo.execute {
            try {
                runCatching { context.deleteNotifiedSms(intent) }
            } finally {
                pending.finish()
            }
        }
    }
}

class DeleteNotifiedSmsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (!canChangeNotifiedSms()) {
            finish()
            return
        }
        val appearance = AppearanceStore(this)
        setContent {
            FolioTheme(appearance, styleWindow = false) {
                var deleting by remember { mutableStateOf(false) }
                ConfirmSmsDeletion(
                    title = "Delete 1 message?",
                    busy = deleting,
                    onDismiss = ::finish,
                    onConfirm = {
                        if (!deleting) {
                            deleting = true
                            deleteMessage()
                        }
                    },
                )
            }
        }
    }

    private fun deleteMessage() {
        lifecycleScope.launch {
            val deleted = withContext(Dispatchers.IO) { runCatching { deleteNotifiedSms(intent) }.getOrDefault(false) }
            if (!deleted) Toast.makeText(this@DeleteNotifiedSmsActivity, "No messages deleted", Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
