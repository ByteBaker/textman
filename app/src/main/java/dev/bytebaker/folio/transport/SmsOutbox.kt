package dev.bytebaker.folio.transport

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import dev.bytebaker.folio.dialCountry
import java.io.Closeable
import java.util.UUID

internal const val OUTBOX_DATABASE = "sms-outbox.db"
internal const val EXTRA_DRAFT_ID = "dev.bytebaker.folio.transport.DRAFT_ID"

internal enum class SendStatus(val label: String) {
    DRAFT("Draft"), SCHEDULED("Scheduled"), SCHEDULE_BLOCKED("Scheduled send needs attention"), UNCONFIRMED("Send status unknown"), FAILED("Send failed"),
    INCOMPLETE("Some parts failed"), SENT("Sent"), DELIVERED("Delivered"),
}

internal data class ComposeEntry(val id: String, val recipient: String, val body: String, val sim: Int,
    val parts: Int, val providerId: Long?, val status: SendStatus, val started: Long = 0, val due: Long = 0,
    val reportsRequested: Boolean = false, val batch: String? = null,
    val lost: Boolean = false) {
    /** A group send shares one alert, which opens the whole group. */
    val noticeId: String get() = batch ?: id
}

/** Why an outgoing row in the message store does not count as sent. */
internal data class UnsentSms(val label: String, val noticeId: String? = null)

/** A tap claims a draft once. Missing modem acknowledgements never arm it for automatic retry. */
internal class SmsOutbox(private val app: Context) : SQLiteOpenHelper(app, OUTBOX_DATABASE, null, 5), Closeable {
    val country by lazy { app.dialCountry() }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE attempt(id TEXT PRIMARY KEY, recipient TEXT NOT NULL, body TEXT NOT NULL,
            sim INTEGER NOT NULL DEFAULT -1, parts INTEGER NOT NULL DEFAULT 0, provider_id INTEGER,
            local_failure INTEGER NOT NULL DEFAULT 0, started INTEGER NOT NULL DEFAULT 0,
            needs_mirror INTEGER NOT NULL DEFAULT 0, scheduled_at INTEGER NOT NULL DEFAULT 0,
            reports_requested INTEGER NOT NULL DEFAULT 0, batch_id TEXT, lost INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX batch_members ON attempt(batch_id) WHERE batch_id IS NOT NULL")
        db.execSQL("""CREATE TABLE segment(attempt TEXT NOT NULL, part INTEGER NOT NULL, sent INTEGER,
            delivered INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(attempt, part))""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE attempt ADD COLUMN scheduled_at INTEGER NOT NULL DEFAULT 0")
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE attempt ADD COLUMN reports_requested INTEGER NOT NULL DEFAULT 0")
            // Versions 1 and 2 requested a carrier report on every submitted part.
            db.execSQL("UPDATE attempt SET reports_requested=1 WHERE parts>0")
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE attempt ADD COLUMN batch_id TEXT")
            db.execSQL("CREATE INDEX batch_members ON attempt(batch_id) WHERE batch_id IS NOT NULL")
        }
        if (oldVersion < 5) {
            db.execSQL("ALTER TABLE attempt ADD COLUMN lost INTEGER NOT NULL DEFAULT 0")
            // Do not alert now for sends that an earlier version left without a result.
            db.execSQL("UPDATE attempt SET lost=1 WHERE parts>0")
        }
    }

    fun draft(recipient: String, body: String, restoreId: String?): ComposeEntry {
        if (restoreId != null) read(restoreId)?.let { return it }
        if (body.isEmpty()) {
            readableDatabase.rawQuery(
                "SELECT id FROM attempt WHERE recipient=? AND parts=0 AND scheduled_at=0 AND local_failure=0 AND (recipient<>'' OR body='') ORDER BY rowid DESC LIMIT 1",
                arrayOf(recipient),
            ).use { if (it.moveToFirst()) read(it.getString(0))?.let { entry -> return entry } }
        }
        return newDraft(recipient, body, -1)
    }

    fun newDraft(recipient: String, body: String, sim: Int): ComposeEntry {
        val id = UUID.randomUUID().toString()
        writableDatabase.insertOrThrow("attempt", null, ContentValues().apply {
            put("id", id); put("recipient", recipient); put("body", body); put("sim", sim)
        })
        return checkNotNull(read(id))
    }

    fun save(entry: ComposeEntry) {
        writableDatabase.update("attempt", ContentValues().apply {
            put("recipient", entry.recipient); put("body", entry.body); put("sim", entry.sim)
        }, "id=? AND parts=0 AND scheduled_at=0 AND local_failure=0", arrayOf(entry.id))
    }

    fun schedule(entry: ComposeEntry, due: Long): Boolean = writableDatabase.update("attempt", ContentValues().apply {
        put("recipient", entry.recipient); put("body", entry.body); put("sim", entry.sim); put("scheduled_at", due)
    }, "id=? AND parts=0 AND scheduled_at=0 AND local_failure=0", arrayOf(entry.id)) == 1

    fun unschedule(id: String, due: Long, blocked: Boolean): Boolean = writableDatabase.update("attempt", ContentValues().apply {
        put("scheduled_at", 0L); put("local_failure", if (blocked) 1 else 0)
    }, "id=? AND parts=0 AND scheduled_at=?", arrayOf(id, due.toString())) == 1

    fun blockSchedulesBefore(earliest: Long): List<String> {
        val late = buildList { eachScheduleFrom(0L) { id, due -> if (due < earliest) add(id to due) } }
        return late.filter { (id, due) -> unschedule(id, due, blocked = true) }.map { it.first }
    }

    fun eachScheduleFrom(earliest: Long, visitor: (String, Long) -> Unit) {
        readableDatabase.rawQuery("SELECT id,scheduled_at FROM attempt WHERE parts=0 AND scheduled_at>0 AND scheduled_at>=?",
            arrayOf(earliest.toString())).use { rows ->
            while (rows.moveToNext()) visitor(rows.getString(0), rows.getLong(1))
        }
    }

    // Reserve the entire recipient list before the first modem call. A second tap
    // or a repeated alarm cannot submit any part of the same draft twice.
    fun claimRecipients(message: ComposeEntry, numbers: List<String>, parts: Int, due: Long): List<ComposeEntry> {
        require(parts in 1..255 && numbers.isNotEmpty())
        return writableDatabase.transaction {
            numbers.mapIndexed { index, number ->
                val id = if (index == 0) message.id else UUID.randomUUID().toString()
                val values = ContentValues().apply {
                    put("id", id); put("recipient", number); put("body", message.body); put("sim", message.sim)
                    put("scheduled_at", 0L); put("started", System.currentTimeMillis()); put("parts", parts)
                    put("reports_requested", if (message.reportsRequested) 1 else 0)
                    if (numbers.size > 1) put("batch_id", message.id)
                }
                if (index == 0) {
                    val changed = update("attempt", values, "id=? AND parts=0 AND local_failure=0 AND scheduled_at=?",
                        arrayOf(id, due.toString()))
                    if (changed != 1) return@transaction emptyList()
                } else insertOrThrow("attempt", null, values)
                repeat(parts) { part ->
                    insertOrThrow("segment", null, ContentValues().apply { put("attempt", id); put("part", part) })
                }
                message.copy(id = id, recipient = number)
            }
        }
    }

    fun batch(id: String): List<ComposeEntry> =
        attemptRows("attempt", "WHERE a.batch_id=? GROUP BY a.id ORDER BY a.rowid", arrayOf(id))
            .use { rows -> buildList { while (rows.moveToNext()) add(rows.entry()) } }

    fun providerRow(id: String, row: Long) {
        writableDatabase.update("attempt", ContentValues().apply { put("provider_id", row); put("recipient", ""); put("body", "") }, "id=?", arrayOf(id))
    }

    fun failedBeforeSubmission(id: String) {
        writableDatabase.update("attempt", ContentValues().apply { put("local_failure", 1); put("needs_mirror", 1) },
            "id=?", arrayOf(id))
    }

    /** Android did not confirm that it accepted this text. A late result can still replace this state. */
    fun lost(id: String) {
        writableDatabase.update("attempt", ContentValues().apply { put("lost", 1); put("needs_mirror", 1) }, "id=?", arrayOf(id))
    }

    /** A restart drops pending results. Returns each send that started earlier and is still without one, only once. */
    fun loseBefore(cutoff: Long): List<String> {
        val ids = readableDatabase.rawQuery("""SELECT id FROM attempt WHERE parts>0 AND lost=0 AND local_failure=0 AND started<?
            AND EXISTS (SELECT 1 FROM segment WHERE attempt=id AND sent IS NULL)""", arrayOf(cutoff.toString()))
            .use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
        ids.forEach(::lost)
        return ids
    }

    /** Matches the row time as well, because the message store can reuse an ID. */
    fun unsentRow(row: Long, time: Long): UnsentSms? =
        attemptRows("attempt", "WHERE a.provider_id=? AND a.started=? GROUP BY a.id", arrayOf(row.toString(), time.toString()))
            .use { if (it.moveToFirst()) it.entry() else null }
            // One person's conversation does not review the alert for a whole group.
            ?.let { entry -> UnsentSms(entry.status.label, entry.id.takeIf { entry.batch == null }) }

    /** Scheduled texts that wait for a review, oldest first. */
    fun held(): List<String> =
        readableDatabase.rawQuery("SELECT id FROM attempt WHERE parts=0 AND local_failure<>0 AND body<>'' ORDER BY rowid", null)
            .use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }

    /** Returns false when this part already had a result. */
    fun recordSent(id: String, part: Int, result: Int): Boolean =
        savePart(id, part, ContentValues().apply { put("sent", result) }, "sent IS NULL")

    fun recordDelivered(id: String, part: Int) {
        savePart(id, part, ContentValues().apply { put("delivered", 1) }, "delivered=0")
    }

    private fun savePart(id: String, part: Int, values: ContentValues, condition: String): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val changed = db.update("segment", values, "attempt=? AND part=? AND $condition", arrayOf(id, part.toString())) > 0
            if (changed) {
                db.execSQL("UPDATE attempt SET needs_mirror=1 WHERE id=? AND provider_id IS NOT NULL", arrayOf(id))
                // The platform owns the sent copy for non-default sends. Keep only the status and recipient
                // once every part succeeded. Failed or unconfirmed attempts still have text for manual review.
                db.execSQL("""UPDATE attempt SET body='' WHERE id=? AND provider_id IS NULL AND
                    NOT EXISTS (SELECT 1 FROM segment WHERE attempt=? AND (sent IS NULL OR sent<>?))""",
                    arrayOf<Any>(id, id, Activity.RESULT_OK))
            }
            db.setTransactionSuccessful()
            return changed
        } finally {
            db.endTransaction()
        }
    }

    fun pendingMirrors(): List<String> =
        readableDatabase.rawQuery("SELECT id FROM attempt WHERE needs_mirror=1 AND provider_id IS NOT NULL", null)
            .use { ids -> buildList { while (ids.moveToNext()) add(ids.getString(0)) } }

    fun mirrored(id: String) {
        writableDatabase.execSQL("UPDATE attempt SET needs_mirror=0 WHERE id=?", arrayOf(id))
    }

    fun read(id: String): ComposeEntry? {
        return attemptRows("attempt", "WHERE a.id=? GROUP BY a.id", arrayOf(id))
            .use { if (it.moveToFirst()) it.entry() else null }
    }

    fun recent(): List<ComposeEntry> =
        attemptRows("(SELECT rowid,* FROM attempt WHERE parts>0 ORDER BY rowid DESC LIMIT 8)",
            "GROUP BY a.id ORDER BY a.rowid DESC").use { rows -> buildList { while (rows.moveToNext()) add(rows.entry()) } }

    private fun attemptRows(table: String, filter: String, args: Array<String>? = null): Cursor =
        readableDatabase.rawQuery("""SELECT a.id,a.recipient,a.body,a.sim,a.parts,a.provider_id,a.local_failure,
                COUNT(s.sent),COALESCE(SUM(s.sent=${Activity.RESULT_OK}),0),COALESCE(SUM(s.delivered),0),a.started,a.scheduled_at,a.reports_requested,a.batch_id,a.lost
            FROM $table a LEFT JOIN segment s ON s.attempt=a.id $filter""", args)

    private fun Cursor.entry(): ComposeEntry {
        val parts = getInt(4)
        val failed = getInt(6) != 0
        val ok = getInt(8)
        val due = getLong(11)
        val reportsRequested = getInt(12) != 0
        val status = when {
            due > 0 -> SendStatus.SCHEDULED
            parts == 0 -> if (failed) SendStatus.SCHEDULE_BLOCKED else SendStatus.DRAFT
            failed -> SendStatus.FAILED
            getInt(7) != parts -> SendStatus.UNCONFIRMED
            ok == 0 -> SendStatus.FAILED
            ok != parts -> SendStatus.INCOMPLETE
            reportsRequested && getInt(9) == parts -> SendStatus.DELIVERED
            else -> SendStatus.SENT
        }
        return ComposeEntry(getString(0), getString(1), getString(2), getInt(3), parts,
            if (isNull(5)) null else getLong(5), status, getLong(10), due, reportsRequested, getString(13), getInt(14) != 0)
    }

    fun drafts(): List<ComposeEntry> = unsent("", null)

    fun schedules(recipient: String): List<ComposeEntry> =
        unsent("AND recipient=? AND (scheduled_at>0 OR local_failure<>0)", arrayOf(recipient))

    private fun unsent(filter: String, args: Array<String>?): List<ComposeEntry> =
        readableDatabase.rawQuery("""SELECT id,recipient,body,sim,parts,provider_id,local_failure,
            0,0,0,started,scheduled_at,reports_requested,batch_id,lost FROM attempt WHERE parts=0 AND body<>'' $filter ORDER BY rowid DESC""", args)
            .use { rows -> buildList { while (rows.moveToNext()) add(rows.entry()) } }
}
