package dev.bytebaker.folio.transport

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Telephony.Sms
import android.telephony.SmsManager
import android.telephony.SmsMessage
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import dev.bytebaker.folio.MessagingActions
import dev.bytebaker.folio.NotificationPrivacy
import dev.bytebaker.folio.phoneKey
import dev.bytebaker.folio.deliveryReportsEnabled
import dev.bytebaker.folio.holdsSmsRole
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

internal val transportIo = Executors.newSingleThreadExecutor()
internal val statusRevision = MutableStateFlow(0L)

internal data class SimChoice(val id: Int, val name: String, val slot: String? = null) {
    val label: String get() = if (slot == null || name == slot) name else "$name | $slot"
}

internal fun Context.canSend() =
    checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

internal fun defaultSmsSim(): Int? = try {
    SubscriptionManager.getDefaultSmsSubscriptionId().takeIf { it >= 0 && it != SubscriptionManager.DEFAULT_SUBSCRIPTION_ID }
} catch (_: UnsupportedOperationException) { null } catch (_: SecurityException) { null }

internal fun Context.activeSims(): List<SimChoice> {
    if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
        val id = defaultSmsSim() ?: return emptyList()
        val name = runCatching { getSystemService(TelephonyManager::class.java)?.createForSubscriptionId(id)
            ?.simOperatorName?.trim()?.takeIf(String::isNotEmpty) }.getOrNull()
        val slot = if (Build.VERSION.SDK_INT >= 29) {
            runCatching { simSlotName(SubscriptionManager.getSlotIndex(id)) }.getOrNull()
        } else null
        return listOf(SimChoice(id, name ?: slot ?: "Default SIM", slot))
    }
    return try {
        getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList.orEmpty().map {
            val slot = simSlotName(it.simSlotIndex)
            val name = it.displayName?.toString()?.trim()?.takeIf(String::isNotEmpty)
                ?.takeUnless { label -> label.equals(slot, ignoreCase = true) }
                ?: it.carrierName?.toString()?.trim()?.takeIf(String::isNotEmpty)
                ?: slot ?: "SIM"
            SimChoice(it.subscriptionId, name, slot)
        }
    } catch (_: SecurityException) { emptyList() } catch (_: UnsupportedOperationException) { emptyList() }
}

private fun simSlotName(index: Int): String? = if (index >= 0) "SIM ${index + 1}" else null

@Suppress("DEPRECATION")
private fun Context.smsManager(sim: Int): SmsManager =
    if (Build.VERSION.SDK_INT >= 31) getSystemService(SmsManager::class.java).createForSubscriptionId(sim)
    else SmsManager.getSmsManagerForSubscriptionId(sim)

private const val SENT = "sent"
private const val DELIVERY = "delivery"

private fun callback(context: Context, id: String, part: Int, kind: String): PendingIntent {
    val uri = Uri.Builder().scheme("folio-sms").authority(kind).appendPath(id).appendPath(part.toString()).build()
    val intent = Intent(context, SmsStatusReceiver::class.java).setData(uri)
    // The telephony service supplies the status-report PDU in a fill-in intent.
    val flags = if (kind == SENT) PendingIntent.FLAG_IMMUTABLE
        else if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
    return PendingIntent.getBroadcast(context, 0, intent, flags)
}

internal interface OutboundRadio {
    fun available(sim: Int): Boolean
    fun ownsProviderWrites(): Boolean
    fun requestsDeliveryReports(): Boolean = false
    fun split(entry: ComposeEntry): List<String>
    fun insertOutbox(entry: ComposeEntry): Long
    fun submit(entry: ComposeEntry, parts: List<String>)
    /** The text did not reach the modem, or Android did not confirm that it accepted the text. */
    fun notSent(entry: ComposeEntry) {}
}

internal class DeviceRadio(private val context: Context) : OutboundRadio {
    override fun ownsProviderWrites() = context.holdsSmsRole()
    override fun requestsDeliveryReports() = context.deliveryReportsEnabled()
    override fun available(sim: Int) = context.canSend() && context.activeSims().any { it.id == sim }
    override fun split(entry: ComposeEntry): List<String> = context.smsManager(entry.sim).divideMessage(entry.body)
    override fun insertOutbox(entry: ComposeEntry): Long {
        check(ownsProviderWrites() && available(entry.sim))
        val uri = context.contentResolver.insert(Sms.Outbox.CONTENT_URI, ContentValues().apply {
            put(Sms.ADDRESS, entry.recipient); put(Sms.BODY, entry.body); put(Sms.DATE, entry.started)
            put(Sms.SUBSCRIPTION_ID, entry.sim); put(Sms.READ, 1); put(Sms.SEEN, 1)
            put(Sms.STATUS, if (entry.reportsRequested) Sms.STATUS_PENDING else Sms.STATUS_NONE)
        }) ?: error("Message store unavailable")
        return ContentUris.parseId(uri)
    }

    override fun submit(entry: ComposeEntry, parts: List<String>) {
        val radio = context.smsManager(entry.sim)
        val sent = ArrayList(parts.indices.map { callback(context, entry.id, it, SENT) })
        val delivered = if (entry.reportsRequested) ArrayList(parts.indices.map { callback(context, entry.id, it, DELIVERY) }) else null
        if (parts.size == 1) radio.sendTextMessage(entry.recipient, null, parts.single(), sent.single(), delivered?.single())
        else radio.sendMultipartTextMessage(entry.recipient, null, ArrayList(parts), sent, delivered)
    }

    override fun notSent(entry: ComposeEntry) = notifyUnsent(context, entry)
}

internal fun smsRecipients(input: String, country: String): List<String>? {
    val numbers = input.split(';', ',').map { raw ->
        if (!MessagingActions.canReply(raw)) return null
        raw.filter { it == '+' || it in '0'..'9' }
    }
    return numbers.distinctBy { phoneKey(it, country) ?: it }
}

/** Returns a UI explanation only when the draft can still be edited. */
internal fun sendOnce(store: SmsOutbox, radio: OutboundRadio, draft: ComposeEntry, due: Long = 0): String? {
    // Flush the last keystroke before preflight. An unavailable SIM leaves the draft editable.
    if (due == 0L) store.save(draft)
    val numbers = smsRecipients(draft.recipient, store.country) ?: return "Check the recipient numbers."
    if (draft.body.isBlank()) return "Enter a message."
    if (!radio.available(draft.sim)) return "Check SMS permission and choose an active SIM."
    val message = draft.copy(recipient = numbers.first(),
        reportsRequested = radio.requestsDeliveryReports())
    val parts = try { radio.split(message) } catch (_: RuntimeException) { return "SMS service is unavailable." }
    if (parts.size !in 1..255) return "This text has too many SMS parts."
    val ownRow = radio.ownsProviderWrites()
    val attempts = store.claimRecipients(message, numbers, parts.size, due)
    // Alert only after every recipient had its turn.
    attempts.filterNot { submitClaimed(store, radio, it, parts, ownRow) }.forEach { store.read(it.id)?.let(radio::notSent) }
    return null
}

private fun submitClaimed(store: SmsOutbox, radio: OutboundRadio, message: ComposeEntry, parts: List<String>, ownRow: Boolean): Boolean {
    try {
        // Android persists non-default sends. Only the role holder may write an outbox row.
        if (ownRow) {
            val claimed = checkNotNull(store.read(message.id))
            store.providerRow(message.id, radio.insertOutbox(claimed))
        }
        if (radio.ownsProviderWrites() != ownRow || !radio.available(message.sim)) {
            store.failedBeforeSubmission(message.id)
            return false
        }
    } catch (_: RuntimeException) {
        store.failedBeforeSubmission(message.id)
        return false
    }
    // A binder failure after crossing the dispatch boundary can have an unknown result.
    return try { radio.submit(message, parts); true } catch (_: RuntimeException) {
        store.lost(message.id)
        false
    }
}

internal fun mirrorSubmission(context: Context, store: SmsOutbox, id: String) {
    val attempts = store.batch(id)
    if (attempts.isEmpty()) mirrorResult(context, store, id)
    else attempts.forEach { mirrorResult(context, store, it.id) }
}

internal fun mirrorResult(context: Context, store: SmsOutbox, id: String) {
    val entry = store.read(id) ?: return
    val row = entry.providerId ?: return
    if (!context.holdsSmsRole()) return
    val type = when (entry.status) {
        SendStatus.FAILED, SendStatus.INCOMPLETE -> Sms.MESSAGE_TYPE_FAILED
        SendStatus.SENT, SendStatus.DELIVERED -> Sms.MESSAGE_TYPE_SENT
        // Without this, the text would stay in the hidden outbox.
        SendStatus.UNCONFIRMED -> if (entry.lost) Sms.MESSAGE_TYPE_FAILED else return
        else -> return
    }
    val values = ContentValues().apply {
        put(Sms.TYPE, type)
        put(Sms.STATUS, when (entry.status) {
            SendStatus.DELIVERED -> Sms.STATUS_COMPLETE
            SendStatus.FAILED, SendStatus.INCOMPLETE -> Sms.STATUS_FAILED
            else -> if (entry.reportsRequested) Sms.STATUS_PENDING else Sms.STATUS_NONE
        })
    }
    // A message deleted from another process must stay deleted.
    context.contentResolver.update(Sms.CONTENT_URI, values,
        "_id=? AND type IN (?,?,?) AND ${Sms.SUBSCRIPTION_ID}=? AND ${Sms.DATE}=? AND ${Sms.CREATOR}=?",
        arrayOf(row.toString(), Sms.MESSAGE_TYPE_OUTBOX.toString(), Sms.MESSAGE_TYPE_SENT.toString(),
            Sms.MESSAGE_TYPE_FAILED.toString(), entry.sim.toString(), entry.started.toString(), context.packageName))
    store.mirrored(id)
}

internal fun reconcileOutbound(context: Context) {
    val app = context.applicationContext
    transportIo.execute {
        try {
            SmsOutbox(app).use { store -> store.pendingMirrors().forEach { mirrorResult(app, store, it) } }
        } catch (_: RuntimeException) {
            // A later foreground entry can retry updating the provider; this never dispatches to the radio.
        }
    }
}

internal fun notifyUnsent(context: Context, entry: ComposeEntry) {
    if (NotificationPrivacy(context).silent) return
    notifyComposer(context, entry.noticeId,
        NotificationChannel("unsent_sms", "Unsent messages", NotificationManager.IMPORTANCE_DEFAULT),
        if (entry.status == SendStatus.DRAFT) "Message not sent" else entry.status.label, "Tap to review the message", Notification.VISIBILITY_PUBLIC)
}

class SmsStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uri = intent.data ?: return
        val path = uri.pathSegments
        if (uri.scheme != "folio-sms" || path.size != 2 || uri.authority !in setOf(SENT, DELIVERY)) return
        val id = path[0]
        val part = path[1].toIntOrNull() ?: return
        val result = resultCode
        val confirmed = uri.authority == DELIVERY && result == Activity.RESULT_OK && delivered(intent)
        if (uri.authority == DELIVERY && !confirmed) return
        val pending = goAsync()
        transportIo.execute {
            try {
                SmsOutbox(context.applicationContext).use { store ->
                    if (uri.authority == DELIVERY) store.recordDelivered(id, part)
                    // Android can repeat a result. Only a new one may change the alert.
                    else if (store.recordSent(id, part, result)) store.read(id)?.let { entry ->
                        when (entry.status) {
                            SendStatus.FAILED, SendStatus.INCOMPLETE -> notifyUnsent(context, entry)
                            SendStatus.SENT, SendStatus.DELIVERED ->
                                if (store.batch(entry.noticeId).all { it.status == SendStatus.SENT || it.status == SendStatus.DELIVERED })
                                    cancelComposerNotice(context, entry.noticeId)
                            else -> Unit
                        }
                    }
                    mirrorResult(context, store, id)
                }
            } catch (_: RuntimeException) {
                // Role loss or missing storage leaves the durable radio result available to the composer.
            } finally {
                statusRevision.update { it + 1 }
                pending.finish()
            }
        }
    }

    private fun delivered(intent: Intent): Boolean {
        val pdu = intent.getByteArrayExtra("pdu") ?: return false
        val format = intent.getStringExtra("format") ?: return false
        val message = runCatching { SmsMessage.createFromPdu(pdu, format) }.getOrNull() ?: return false
        // 3GPP TP-Status 0 is receipt by the destination. Unrecognized reports leave status at Sent.
        return format == "3gpp" && message.isStatusReportMessage && message.status == 0
    }
}
