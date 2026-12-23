package dev.bytebaker.folio.transport

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Telephony.Sms
import dev.bytebaker.folio.holdsSmsRole
import dev.bytebaker.folio.isBlockedSender
import dev.bytebaker.folio.isLockedArchiveSender
import dev.bytebaker.folio.recordNoticeRead
import dev.bytebaker.folio.smsBodySha256

private const val BODY_DIGEST = "otp_body_digest"

private fun messageDigest(address: String, body: String) = smsBodySha256("${address.length}:$address$body")

internal fun SmsArrival.notificationKey(): Uri = Uri.Builder().scheme("folio-sms-notice").authority("sms")
    .appendPath(id.toString()).appendPath(received.toString())
    .appendQueryParameter("digest", messageDigest(address, body)).build()

internal fun smsNoticeIntent(context: Context, sms: SmsArrival, component: Class<*>): Intent =
    Intent(context, component).setData(sms.notificationKey())

internal fun noticeInboxComponent(context: Context) = "${context.packageName}.NoticeInbox"

internal fun deleteNoticeIntent(context: Context, sms: SmsArrival): PendingIntent = PendingIntent.getBroadcast(context, 0,
    smsNoticeIntent(context, sms, DeleteNotifiedSmsReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)

/** The row ID and timestamp may be reused. Match the original sender and body as well. */
internal fun Context.readNotifiedSms(intent: Intent, unlockedOnly: Boolean = false): SmsArrival? {
    val uri = intent.data ?: return null
    if (uri.authority != "sms" || (uri.scheme != "folio-sms-notice" && uri.scheme != "folio-otp")) return null
    val path = uri.pathSegments.takeIf { it.size == 2 } ?: return null
    val id = path[0].toLongOrNull() ?: return null
    val received = path[1].toLongOrNull() ?: return null
    val digest = uri.getQueryParameter("digest") ?: intent.getStringExtra(BODY_DIGEST) ?: return null
    val select = "${BaseColumns._ID}=? AND ${Sms.DATE}=?" + if (unlockedOnly) " AND ${Sms.LOCKED}=0" else ""
    return contentResolver.query(Sms.Inbox.CONTENT_URI, arrayOf(Sms.ADDRESS, Sms.BODY),
        select, arrayOf(id.toString(), received.toString()), null)?.use { row ->
        if (!row.moveToFirst()) return@use null
        val address = row.getString(0) ?: return@use null
        val body = row.getString(1) ?: return@use null
        if (messageDigest(address, body) != digest || isBlockedSender(address) || isLockedArchiveSender(address)) return@use null
        SmsArrival(id, received, address, body)
    }
}

internal fun Context.canChangeNotifiedSms(): Boolean = holdsSmsRole() &&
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

class DeleteNotifiedSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        transportIo.execute {
            try {
                runCatching {
                    val stage = intent.action != PendingNoticeDeletes.UNDO_ACTION
                    if (stage) PendingNoticeDeletes.stage(context, intent) else PendingNoticeDeletes.undo(context, intent)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
