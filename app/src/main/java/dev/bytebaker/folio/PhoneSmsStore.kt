package dev.bytebaker.folio

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.CharArrayBuffer
import android.database.ContentObserver
import android.database.Cursor
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.provider.BaseColumns
import android.provider.Telephony.MmsSms
import android.provider.Telephony.Sms
import dev.bytebaker.folio.transport.PrivateMessageNotifications
import dev.bytebaker.folio.transport.OUTBOX_DATABASE
import dev.bytebaker.folio.transport.SmsArrival
import dev.bytebaker.folio.transport.SmsOutbox
import dev.bytebaker.folio.transport.SendStatus
import dev.bytebaker.folio.transport.UnsentSms
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import uniffi.organizer.PhoneSms

internal class PhoneSmsStore(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver

    class Signature(val header: Header, val digest: ByteArray) {
        val newestId get() = header.newestId
        fun matches(other: Signature?) = header == other?.header && digest.contentEquals(other.digest)
    }

    class Snapshot(val signature: Signature, val messages: List<PhoneSms>?, val unsent: Map<Long, UnsentSms> = emptyMap())
    data class Header(val count: Int, val newestId: Long?)

    fun read(): List<PhoneSms> =
        query(BaseColumns._ID, null).use { cursor ->
            checkNotNull(scan(cursor, true, null, null))
        }

    fun readUnlockedIncomingThrough(cutoff: Long, since: Long): List<PhoneSms> =
        query(BaseColumns._ID, null, cutoff, since).use { cursor ->
            checkNotNull(scan(cursor, true, null, null))
        }

    suspend fun deleteSelected(messages: List<PhoneSms>, stillCurrent: () -> Boolean): Int =
        withContext(Dispatchers.IO) {
            var deleted = 0
            // A bulk cleanup should not fetch Android's notification list for every SMS.
            val activeIds = PrivateMessageNotifications.activeMessageIds(app)
            for (sms in messages) {
                currentCoroutineContext().ensureActive()
                if (!stillCurrent() || app.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED ||
                    !app.holdsSmsRole()) break
                val count = try {
                    resolver.deleteUnlockedSms(sms.id, sms.address, sms.body, sms.time, sms.outgoing)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: RuntimeException) {
                    break
                }
                if (count == 1) {
                    deleted++
                    if (!sms.outgoing && sms.id in activeIds) runCatching {
                        PrivateMessageNotifications.dismiss(app, SmsArrival(sms.id, sms.time, sms.address, sms.body))
                    }
                }
                if (count !in 0..1) break
            }
            deleted
        }

    /** An unchanged scan retains only the current cursor window and fixed-size hashing buffers. */
    fun snapshot(
        previous: Signature?,
        needRows: Boolean,
        cancellation: CancellationSignal,
        onHeader: ((Header) -> Unit)? = null,
    ): Snapshot = query(NEWEST_FIRST, cancellation).use { cursor ->
        // A new leading ID is a hint to collect immediately; a full digest still decides equality.
        val id = if (cursor.moveToFirst()) cursor.getLong(cursor.getColumnIndexOrThrow(BaseColumns._ID)) else null
        cancellation.throwIfCanceled()
        val header = Header(cursor.count, id)
        onHeader?.invoke(header)
        cursor.moveToPosition(-1)
        val retain = previous == null || needRows || id != previous.newestId
        val digest = PhoneDigest()
        val failed = HashMap<Long, Long>()
        val rows = scan(cursor, retain, cancellation, digest, failed)
        val signature = Signature(header, digest.finish())
        if (retain || signature.matches(previous)) return@use Snapshot(signature, rows, unsent(failed))

        // On a change, hash the rows actually sent to Rust. A provider may refill its cursor
        // window from newer data after a rewind.
        cancellation.throwIfCanceled()
        cursor.moveToPosition(-1)
        val changed = PhoneDigest()
        failed.clear()
        val messages = scan(cursor, true, cancellation, changed, failed)
        Snapshot(Signature(header, changed.finish()), messages, unsent(failed))
    }

    /** Another SMS app or Android itself can also store a failed text. */
    private fun unsent(failed: Map<Long, Long>): Map<Long, UnsentSms> {
        val unknown = UnsentSms(SendStatus.FAILED.label)
        if (failed.isEmpty() || !app.getDatabasePath(OUTBOX_DATABASE).isFile) return failed.mapValues { unknown }
        return SmsOutbox(app).use { store -> failed.mapValues { (id, time) -> store.unsentRow(id, time) ?: unknown } }
    }

    private fun query(order: String, cancellation: CancellationSignal?, cutoff: Long? = null, since: Long = 0): Cursor {
        val columns = arrayOf(BaseColumns._ID, Sms.ADDRESS, Sms.BODY, Sms.DATE, Sms.TYPE, Sms.READ)
        val inbox = Sms.MESSAGE_TYPE_INBOX.toString()
        val (selection, args) = if (cutoff == null) {
            "${Sms.TYPE} IN (?, ?, ?)" to
                arrayOf(inbox, Sms.MESSAGE_TYPE_SENT.toString(), Sms.MESSAGE_TYPE_FAILED.toString())
        } else {
            "${Sms.TYPE} = ? AND ${Sms.DATE} <= ? AND ${Sms.DATE} >= ? AND ${Sms.LOCKED} = 0" to
                arrayOf(inbox, cutoff.toString(), since.toString())
        }
        return checkNotNull(resolver.query(Sms.CONTENT_URI, columns, selection, args, order, cancellation)) {
            "SMS storage is unavailable"
        }
    }

    private fun scan(cursor: Cursor, retain: Boolean, cancellation: CancellationSignal?, digest: PhoneDigest?,
        failed: MutableMap<Long, Long>? = null): List<PhoneSms>? {
        val idColumn = cursor.getColumnIndexOrThrow(BaseColumns._ID)
        val addressColumn = cursor.getColumnIndexOrThrow(Sms.ADDRESS)
        val bodyColumn = cursor.getColumnIndexOrThrow(Sms.BODY)
        val dateColumn = cursor.getColumnIndexOrThrow(Sms.DATE)
        val typeColumn = cursor.getColumnIndexOrThrow(Sms.TYPE)
        val readColumn = cursor.getColumnIndexOrThrow(Sms.READ)
        val address = CharArrayBuffer(32)
        val body = CharArrayBuffer(192)
        val rows = if (retain) ArrayList<PhoneSms>() else null
        while (cursor.moveToNext()) {
            if (cursor.position % CANCELLATION_INTERVAL == 0) cancellation?.throwIfCanceled()
            if (cursor.isNull(addressColumn) || cursor.isNull(bodyColumn)) continue
            cursor.copyStringToBuffer(addressColumn, address)
            if ((0 until address.sizeCopied).all { address.data[it].isWhitespace() }) continue
            cursor.copyStringToBuffer(bodyColumn, body)
            val id = cursor.getLong(idColumn)
            val date = cursor.getLong(dateColumn)
            val type = cursor.getInt(typeColumn)
            val outgoing = type != Sms.MESSAGE_TYPE_INBOX
            if (type == Sms.MESSAGE_TYPE_FAILED) failed?.put(id, date)
            val unread = !outgoing && cursor.getInt(readColumn) == 0
            digest?.add(id, date, type, unread, address, body)
            if (rows == null) continue
            rows.add(PhoneSms(id, String(address.data, 0, address.sizeCopied), String(body.data, 0, body.sizeCopied),
                date, outgoing, unread))
        }
        return rows
    }

    companion object {
        private const val CANCELLATION_INTERVAL = 128
        private const val NEWEST_FIRST = "${Sms.DATE} DESC, ${BaseColumns._ID} DESC"
    }

    fun observe(onChange: () -> Unit): () -> Unit {
        val active = AtomicBoolean(true)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                if (active.get()) onChange()
            }
        }
        resolver.registerContentObserver(Sms.CONTENT_URI, true, observer)
        try {
            // Android also publishes shared inbox changes at the combined SMS/MMS root.
            resolver.registerContentObserver(MmsSms.CONTENT_URI, false, observer)
        } catch (failure: RuntimeException) {
            active.set(false)
            resolver.unregisterContentObserver(observer)
            throw failure
        }
        return {
            active.set(false)
            resolver.unregisterContentObserver(observer)
        }
    }
}

/** Keep the identity and lock checks in the write, and ask Android to update the thread summary. */
internal fun ContentResolver.deleteUnlockedSms(id: Long, address: String, body: String, time: Long, outgoing: Boolean): Int {
    val types = if (outgoing) "${Sms.MESSAGE_TYPE_SENT}, ${Sms.MESSAGE_TYPE_FAILED}" else "${Sms.MESSAGE_TYPE_INBOX}"
    val selection = "${BaseColumns._ID} = ? AND ${Sms.TYPE} IN ($types) AND ${Sms.DATE} = ? AND " +
        "${Sms.ADDRESS} = ? AND ${Sms.BODY} = ? AND ${Sms.LOCKED} = 0"
    val args = arrayOf(id.toString(), time.toString(), address, body)
    val thread = checkNotNull(query(Sms.CONTENT_URI, arrayOf(Sms.THREAD_ID), selection, args, null)) {
        "SMS storage is unavailable"
    }.use { if (it.moveToFirst()) it.getLong(0) else return 0 }
    val target = if (thread > 0) ContentUris.withAppendedId(Sms.Conversations.CONTENT_URI, thread) else Sms.CONTENT_URI
    return delete(target, selection, args)
}

/** Fixed-width numbers and length-prefixed UTF-16 preserve every field boundary and code unit. */
private class PhoneDigest {
    private val sha = MessageDigest.getInstance("SHA-256")
    private val bytes = ByteBuffer.allocate(8192)

    fun add(id: Long, time: Long, type: Int, unread: Boolean, address: CharArrayBuffer, body: CharArrayBuffer) {
        if (bytes.remaining() < 18) flush()
        bytes.putLong(id).putLong(time).put(if (type == Sms.MESSAGE_TYPE_INBOX) 0 else if (type == Sms.MESSAGE_TYPE_SENT) 1 else 2).put(if (unread) 1 else 0)
        text(address)
        text(body)
    }

    private fun text(chars: CharArrayBuffer) {
        if (bytes.remaining() < 4) flush()
        bytes.putInt(chars.sizeCopied)
        var start = 0
        while (start < chars.sizeCopied) {
            if (bytes.remaining() < 2) flush()
            val end = minOf(chars.sizeCopied, start + bytes.remaining() / 2)
            while (start < end) bytes.putChar(chars.data[start++])
        }
    }

    private fun flush() {
        sha.update(bytes.array(), 0, bytes.position())
        bytes.clear()
    }

    fun finish(): ByteArray {
        flush()
        return sha.digest()
    }
}
