package dev.bytebaker.folio.transport

import android.app.Activity
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.provider.BaseColumns
import android.provider.Telephony.Sms
import android.telephony.SubscriptionManager
import android.util.Base64
import dev.bytebaker.folio.holdsSmsRole
import dev.bytebaker.folio.isBlockedSender
import java.io.Closeable
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.Executors
import uniffi.organizer.ArrivalNotice
import uniffi.organizer.Category
import uniffi.organizer.arrivalNotice

private val receiveIo = Executors.newSingleThreadExecutor()
private const val RETRY_JOB = 17601

internal data class ReceivedSms(
    val key: String, val address: String, val body: String, val sent: Long,
    val subscription: Int, val protocol: Int, val serviceCenter: String?,
)

internal data class SmsArrival(val id: Long, val received: Long, val address: String, val body: String)

@Suppress("DEPRECATION")
internal fun deliverySubscription(intent: Intent): Int {
    val extras = intent.extras
    val value = extras?.get(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX) as? Number
        ?: extras?.get("subscription") as? Number
    return value?.toInt() ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
}

internal fun decodeDelivery(intent: Intent): ReceivedSms? {
    if (intent.action != Sms.Intents.SMS_DELIVER_ACTION) return null
    val parts = Sms.Intents.getMessagesFromIntent(intent) ?: return null
    val first = parts.firstOrNull() ?: return null
    if (parts.any { it == null || it.originatingAddress != first.originatingAddress || it.messageBody == null }) return null
    val sim = deliverySubscription(intent)
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(ByteBuffer.allocate(12).putInt(sim).putLong(intent.getLongExtra("messageId", 0L)).array())
    for (part in parts) {
        val pdu = part.pdu ?: return null
        digest.update(ByteBuffer.allocate(4).putInt(pdu.size).array())
        digest.update(pdu)
    }
    return ReceivedSms(
        Base64.encodeToString(digest.digest(), Base64.NO_WRAP),
        first.originatingAddress?.takeUnless { it.isBlank() } ?: "Unknown sender",
        parts.joinToString("") { it.messageBody }, first.timestampMillis, sim, first.protocolIdentifier,
        first.serviceCenterAddress,
    )
}

/** A pending payload lives in private storage until the provider acknowledges it. Completed
 * entries retain only their replay key and receipt time, so deleting an OTP stays effective. */
internal class IncomingSmsJournal(private val app: Context) : SQLiteOpenHelper(app, "received-sms.db", null, 2), Closeable {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE delivery(token TEXT PRIMARY KEY, received INTEGER UNIQUE NOT NULL,
            address TEXT, body TEXT, sent INTEGER, sim INTEGER, protocol INTEGER, center TEXT)""")
        indexPending(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion == 1 && newVersion == 2) { "Unknown receipt journal version" }
        indexPending(db)
    }

    private fun indexPending(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX delivery_pending ON delivery(received) WHERE body IS NOT NULL")
    }

    fun enqueue(message: ReceivedSms, now: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (!has("token=?", message.key)) {
                // Reserve a stable local receive timestamp so a crash between the provider
                // insert and local acknowledgement can be reconciled without another insert.
                var received = now
                while (has("received=?", received.toString())) received++
                db.insertOrThrow("delivery", null, ContentValues().apply {
                    put("token", message.key); put("received", received); put("body", message.body)
                    put("address", message.address); put("sent", message.sent); put("sim", message.subscription)
                    put("protocol", message.protocol); put("center", message.serviceCenter)
                })
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun has(predicate: String, value: String) =
        readableDatabase.rawQuery("SELECT 1 FROM delivery WHERE $predicate LIMIT 1", arrayOf(value)).use { it.moveToFirst() }

    fun pending(): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM delivery WHERE body IS NOT NULL LIMIT 1", null).use { it.moveToFirst() }

    /** Called only on receiveIo. Report messages after the provider write is acknowledged. */
    fun flush(onDelivered: (SmsArrival) -> Unit = {}, keepRunning: () -> Boolean = { true }): Int {
        var count = 0
        val resolver = app.contentResolver
        val tokens = readableDatabase.rawQuery("SELECT token FROM delivery WHERE body IS NOT NULL ORDER BY received LIMIT 32",
            null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        for (token in tokens) {
            if (!keepRunning() || !app.holdsSmsRole()) break
            readableDatabase.rawQuery("SELECT received,address,body,sent,sim,protocol,center FROM delivery WHERE token=? AND body IS NOT NULL",
                arrayOf(token)).use { c ->
                if (c.moveToFirst()) {
                    val args = arrayOf(c.getLong(0).toString(), c.getString(1), c.getString(2),
                        c.getLong(3).toString(), c.getInt(4).toString())
                    val existing = checkNotNull(resolver.query(Sms.Inbox.CONTENT_URI, arrayOf(BaseColumns._ID),
                        "${Sms.DATE}=? AND ${Sms.ADDRESS}=? AND ${Sms.BODY}=? AND ${Sms.DATE_SENT}=? AND ${Sms.SUBSCRIPTION_ID}=?",
                        args, null)).use { if (it.moveToFirst()) it.getLong(0) else null }
                    val id = existing ?: run {
                        val values = ContentValues().apply {
                            put(Sms.DATE, c.getLong(0)); put(Sms.ADDRESS, c.getString(1)); put(Sms.BODY, c.getString(2))
                            put(Sms.DATE_SENT, c.getLong(3)); put(Sms.SUBSCRIPTION_ID, c.getInt(4))
                            put(Sms.PROTOCOL, c.getInt(5)); put(Sms.SERVICE_CENTER, c.getString(6))
                            put(Sms.READ, 0); put(Sms.SEEN, 0)
                        }
                        ContentUris.parseId(checkNotNull(resolver.insert(Sms.Inbox.CONTENT_URI, values)))
                    }
                    writableDatabase.execSQL("UPDATE delivery SET body=NULL,address=NULL,sent=NULL,sim=NULL,protocol=NULL,center=NULL WHERE token=?", arrayOf(token))
                    count++
                    onDelivered(SmsArrival(id, c.getLong(0), c.getString(1), c.getString(2)))
                }
            }
        }
        return count
    }
}

internal fun IncomingSmsJournal.flushAndNotify(context: Context, keepRunning: () -> Boolean = { true }) {
    val arrivals = LinkedHashMap<Pair<String, Boolean>, Pair<SmsArrival, ArrivalNotice>>()
    flush(onDelivered = { sms ->
        runCatching {
            if (!context.isBlockedSender(sms.address)) {
                val notice = arrivalNotice(sms.address, sms.body)
                if (notice.category != Category.PROMOTIONS) {
                    val sender = PrivateMessageNotifications.senderTag(context, sms.address, notice.ticket?.pnr)
                    // Private previews share one slot, so publish the newest arrival last.
                    val slot = sender to (notice.otp != null)
                    arrivals.remove(slot)
                    arrivals[slot] = sms to notice
                }
            }
        }
    }, keepRunning = keepRunning)
    if (!keepRunning() || !context.holdsSmsRole()) return
    for ((sms, notice) in arrivals.values) {
        runCatching {
            val otp = notice.otp?.let { OtpArrival(sms, it, notice.delivery) }
            PrivateMessageNotifications.post(context, otp = otp, sms = sms, transaction = notice.transaction,
                ticket = notice.ticket, delivery = notice.delivery, call = notice.call)
        }
    }
}

private fun scheduleRecovery(context: Context) {
    val scheduler = context.getSystemService(JobScheduler::class.java)
    if (scheduler.getPendingJob(RETRY_JOB) == null) {
        val job = JobInfo.Builder(RETRY_JOB, ComponentName(context, IncomingSmsRetryService::class.java))
            .setPersisted(true).setMinimumLatency(15_000L).setOverrideDeadline(300_000L).build()
        check(scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS)
    }
}

class IncomingSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Sms.Intents.SMS_DELIVER_ACTION || !context.holdsSmsRole()) return
        val app = context.applicationContext
        val pending = goAsync()
        receiveIo.execute {
            try {
                pending.resultCode = storeDelivery(app, intent)
            } catch (_: RuntimeException) {
                pending.resultCode = Sms.Intents.RESULT_SMS_GENERIC_ERROR
            } finally { pending.finish() }
        }
    }

    companion object {
        internal fun storeDelivery(app: Context, intent: Intent): Int {
            val delivery = decodeDelivery(intent) ?: return Sms.Intents.RESULT_SMS_GENERIC_ERROR
            if (!app.holdsSmsRole()) return Sms.Intents.RESULT_SMS_GENERIC_ERROR
            IncomingSmsJournal(app).use { journal ->
                // Register recovery before committing a new receipt. An unavailable
                // scheduler must still allow immediate delivery into the shared inbox.
                runCatching { scheduleRecovery(app) }
                journal.enqueue(delivery, System.currentTimeMillis())
                journal.flushAndNotify(app)
            }
            return Activity.RESULT_OK
        }

        fun retryPending(context: Context) {
            val app = context.applicationContext
            receiveIo.execute {
                if (app.holdsSmsRole()) runCatching {
                    IncomingSmsJournal(app).use { if (it.pending()) scheduleRecovery(app) }
                }
            }
        }
    }
}

class IncomingSmsRetryService : JobService() {
    @Volatile private var active: JobParameters? = null

    override fun onStartJob(params: JobParameters): Boolean {
        active = params
        receiveIo.execute {
            val more = try {
                if (!holdsSmsRole()) false else IncomingSmsJournal(this).use { journal ->
                    journal.flushAndNotify(this) { active === params }
                    journal.pending()
                }
            } catch (_: RuntimeException) { holdsSmsRole() }
            mainExecutor.execute {
                if (active === params) {
                    active = null
                    jobFinished(params, more)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        if (active?.jobId == params.jobId) active = null
        return true
    }
}
