package dev.bytebaker.folio

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import java.security.MessageDigest
import uniffi.organizer.Category
import uniffi.organizer.IndexedMessage
import uniffi.organizer.PhoneSms
import uniffi.organizer.Row

// Increment when a classifier update can change a previously cached category.
private const val CATEGORY_RULE_VERSION: Byte = 7

internal const val INBOX_SUMMARY_QUERY = """SELECT c.conversationCategory, m.address, substr(m.text, 1, 160), c.latestTimeStamp,
    c.unreadCount, s.messageId IS NOT NULL, m.messageId
    FROM conversationTable c JOIN messageTable m ON m.messageId = c.latestMessage AND m.conversation = c.id
    LEFT JOIN folioStar s ON s.messageId = m.messageId
    WHERE c.conversationCategory IN ('PERSONAL','TRANSACTIONS','PROMOTIONS')
    ORDER BY c.latestTimeStamp DESC, CAST(m.messageId AS INTEGER) DESC"""

/** App-private mirror of a complete provider snapshot. Only the phone store can supply new SMS. */
internal class InboxIndex(private val app: Context) {
    class Cached(
        val digest: ByteArray, val header: PhoneSmsStore.Header, val labels: ByteArray,
        val rows: Map<Category, List<Row>>?,
    )

    private fun editsDigest(saved: String, grouping: ByteArray) =
        MessageDigest.getInstance("SHA-256").apply { update(grouping) }.digest(saved.toByteArray())

    private fun <T> transaction(block: (SQLiteDatabase) -> T): T? = try {
        OrganizerDatabase(app).use { helper ->
            val db = helper.writableDatabase
            db.beginTransaction()
            try {
                block(db).also { db.setTransactionSuccessful() }
            } finally {
                db.endTransaction()
            }
        }
    } catch (_: SQLiteException) {
        // The live Android provider remains usable if the private index cannot be read or saved.
        null
    }

    fun read(saved: String, grouping: ByteArray = byteArrayOf()): Cached? = transaction { db ->
        val digest: ByteArray
        val labels: ByteArray
        val header: PhoneSmsStore.Header
        val count: Int
        db.rawQuery("SELECT smsDigest, editsDigest, labels, messageCount, newestId, rowCount FROM folioSnapshot", null).use { meta ->
            if (!meta.moveToFirst()) return@transaction null
            digest = meta.getBlob(0)
            val stored = meta.getBlob(2)
            // Earlier databases contain only labels (1–3). The zero marks a versioned payload.
            if (stored.size < 2 || stored[0] != 0.toByte() || stored[1] != CATEGORY_RULE_VERSION) return@transaction null
            labels = stored.copyOfRange(2, stored.size)
            header = PhoneSmsStore.Header(meta.getInt(3), if (meta.isNull(4)) null else meta.getLong(4))
            if (labels.size > header.count || labels.any { it.toInt() !in 1..3 }) return@transaction null
            if (!meta.getBlob(1).contentEquals(editsDigest(saved, grouping))) return@transaction Cached(digest, header, labels, null)
            count = meta.getInt(5)
        }

        val folders = Category.entries.associateWith { mutableListOf<Row>() }
        db.rawQuery(INBOX_SUMMARY_QUERY, null).use { cursor ->
            if (count != cursor.count) return@transaction null
            while (cursor.moveToNext()) {
                val category = Category.valueOf(cursor.getString(0))
                val unread = cursor.getLong(4).toUInt()
                folders.getValue(category).add(Row(cursor.getString(1), category, cursor.getString(2),
                    cursor.getLong(3), unread > 0u, cursor.getInt(5) != 0, cursor.getLong(6), unread))
            }
        }
        Cached(digest, header, labels, folders)
    }

    private data class Key(val sender: String, val folder: String)
    private data class Summary(val id: Long, var latest: Long, var time: Long, var unread: Long = 0)

    /** A null message list applies organizer edits to an already synchronized provider revision. */
    fun sync(signature: PhoneSmsStore.Signature, saved: String, labels: ByteArray,
        facts: List<IndexedMessage>, messages: List<PhoneSms>?, grouping: ByteArray = byteArrayOf()) {
        val digest = signature.digest
        transaction { db ->
            if (messages == null) {
                db.rawQuery("SELECT smsDigest FROM folioSnapshot", null).use {
                    if (!it.moveToFirst() || !it.getBlob(0).contentEquals(digest)) return@transaction
                }
            }
            val previous = mutableMapOf<Key, Summary>()
            db.rawQuery("SELECT senderId, conversationCategory, id, latestMessage, latestTimeStamp, unreadCount FROM conversationTable", null).use {
                while (it.moveToNext()) {
                    previous[Key(it.getString(0), it.getString(1))] = Summary(it.getLong(2), it.getLong(3), it.getLong(4), it.getLong(5))
                }
            }
            var lastId = previous.values.maxOfOrNull { it.id } ?: 0L
            val groups = mutableMapOf<Key, Summary>()
            fun group(fact: IndexedMessage, time: Long): Long {
                val key = Key(fact.conversation, fact.mailbox?.name ?: fact.category.name)
                val group = groups.getOrPut(key) { Summary(previous[key]?.id ?: ++lastId, fact.id, time) }
                if (fact.unread) group.unread++
                if (time > group.time || (time == group.time && fact.id > group.latest)) {
                    group.latest = fact.id
                    group.time = time
                }
                return group.id
            }

            val remaining = facts.associateByTo(HashMap()) { it.id }
            val source = messages?.associateBy { it.id }
            val missing = mutableListOf<Long>()
            val updates = mutableListOf<Pair<IndexedMessage, Long>>()
            val projection = "messageId, address, timestamp, category, isRead, conversation, type" +
                if (source != null) ", text" else ""
            db.rawQuery("SELECT $projection FROM messageTable", null).use { old ->
                while (old.moveToNext()) {
                    val id = old.getLong(0)
                    val fact = remaining[id]
                    if (fact == null) {
                        missing.add(id)
                        continue
                    }
                    val sms = source?.get(id)
                    if (sms != null && (sms.address != old.getString(1) || sms.time != old.getLong(2) ||
                            sms.outgoing != (old.getString(6) == "SENT") || sms.body != old.getString(7))) continue
                    remaining.remove(id)
                    val conversation = group(fact, old.getLong(2))
                    if (fact.category.name != old.getString(3) || fact.unread != (old.getInt(4) == 0) ||
                        conversation != old.getLong(5)) updates.add(fact to conversation)
                }
            }
            if (source == null && (missing.isNotEmpty() || remaining.isNotEmpty())) return@transaction
            db.compileStatement("DELETE FROM messageTable WHERE messageId = ?").use { delete ->
                for (id in missing) {
                    delete.bindString(1, id.toString())
                    delete.executeUpdateDelete()
                }
            }
            db.compileStatement("UPDATE messageTable SET category=?, isRead=?, conversation=? WHERE messageId=?").use { update ->
                for ((fact, conversation) in updates) {
                    update.bindString(1, fact.category.name)
                    update.bindLong(2, if (fact.unread) 0 else 1)
                    update.bindLong(3, conversation)
                    update.bindString(4, fact.id.toString())
                    update.executeUpdateDelete()
                }
            }
            db.compileStatement("""INSERT OR REPLACE INTO messageTable
                (messageId, address, senderId, text, timestamp, type, messageType, category, isRead, conversation)
                VALUES (?1, ?2, ?2, ?3, ?4, ?5, 'SMS', ?6, ?7, ?8)""").use { insert ->
                for ((id, fact) in remaining) {
                    val sms = checkNotNull(source?.get(id))
                    insert.bindString(1, id.toString())
                    insert.bindString(2, sms.address)
                    insert.bindString(3, sms.body)
                    insert.bindLong(4, sms.time)
                    insert.bindString(5, if (sms.outgoing) "SENT" else "INBOX")
                    insert.bindString(6, fact.category.name)
                    insert.bindLong(7, if (fact.unread) 0 else 1)
                    insert.bindLong(8, group(fact, sms.time))
                    insert.executeInsert()
                }
            }
            db.compileStatement("DELETE FROM conversationTable WHERE id = ?").use { delete ->
                for ((key, summary) in previous) if (key !in groups) {
                    delete.bindLong(1, summary.id)
                    delete.executeUpdateDelete()
                }
            }
            db.compileStatement("""INSERT OR REPLACE INTO conversationTable
                (id, senderId, conversationCategory, conversationTag, latestMessage, latestTimeStamp, unreadCount, isMultipleSenderThread)
                VALUES (?1, ?2, ?3, ?2, ?4, ?5, ?6, 0)""").use { insert ->
                for ((key, summary) in groups) {
                    if (summary == previous[key]) continue
                    insert.bindLong(1, summary.id)
                    insert.bindString(2, key.sender)
                    insert.bindString(3, key.folder)
                    insert.bindString(4, summary.latest.toString())
                    insert.bindLong(5, summary.time)
                    insert.bindLong(6, summary.unread)
                    insert.executeInsert()
                }
            }
            val newStars = facts.filter { it.starred }.mapTo(mutableSetOf()) { it.id }
            val removedStars = db.rawQuery("SELECT messageId FROM folioStar", null).use { old ->
                buildList {
                    while (old.moveToNext()) old.getLong(0).let { if (!newStars.remove(it)) add(it) }
                }
            }
            db.compileStatement("DELETE FROM folioStar WHERE messageId = ?").use { delete ->
                for (id in removedStars) {
                    delete.bindString(1, id.toString())
                    delete.executeUpdateDelete()
                }
            }
            db.compileStatement("INSERT INTO folioStar VALUES (?)").use { insert ->
                for (id in newStars) {
                    insert.bindString(1, id.toString())
                    insert.executeInsert()
                }
            }
            val rowCount = groups.keys.count { key -> Category.entries.any { it.name == key.folder } }
            db.execSQL("INSERT OR REPLACE INTO folioSnapshot (smsDigest, editsDigest, labels, messageCount, newestId, rowCount) VALUES (?, ?, ?, ?, ?, ?)",
                arrayOf(digest, editsDigest(saved, grouping), byteArrayOf(0, CATEGORY_RULE_VERSION) + labels,
                    signature.header.count, signature.newestId, rowCount))
        }
    }
}
