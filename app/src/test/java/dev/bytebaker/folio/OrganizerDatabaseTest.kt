package dev.bytebaker.folio

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrganizerDatabaseTest {
    private val app = RuntimeEnvironment.getApplication()

    private fun SQLiteDatabase.strings(sql: String, column: Int = 0): List<String> =
        rawQuery(sql, null).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(column)) } }

    @Test fun freshIndexKeepsOnlyTheTablesAndIndexesFolioUses() {
        OrganizerDatabase(app).use { helper ->
            val db = helper.writableDatabase
            val columns = mapOf(
                "messageTable" to "address conversation deliveryStatus deliveryTime isRead mediaType category messageId messageType mmsExpiryTime mmsFileName mmsFileSize mmsPartIds peerTag senderId simTag subId mmsSubject text timestamp translatedText type",
                "conversationTable" to "conversationCategory senderId conversationTag id isMultipleSenderThread latestMessage latestTimeStamp photoUri unreadCount",
                "folioSnapshot" to "smsDigest editsDigest labels latest messageCount newestId rowCount",
                "folioStar" to "messageId",
            )
            assertEquals(9, db.version)
            assertEquals(columns.keys, db.strings("""SELECT name FROM sqlite_master WHERE type='table'
                AND name NOT IN ('android_metadata','sqlite_sequence')""").toSet())
            for ((table, fields) in columns) {
                assertEquals(table, fields.split(" "), db.strings("PRAGMA table_info($table)", 1))
            }
            assertEquals(listOf("folioSnapshot_singleton"),
                db.strings("SELECT name FROM sqlite_master WHERE type='index' AND sql IS NOT NULL"))
        }
    }

    @Test fun versionEightUpgradePreservesRowsAndPrimaryKeyPlans() {
        val copies = listOf("smsEntitiesTable", "groupMessageTable", "transactionTable")
        val messageColumns = listOf("conversation", "category", "messageType", "senderId")
        val summaryColumns = listOf("conversationCategory", "senderId")
        val baseline = OrganizerDatabase(app).use { helper ->
            val db = helper.writableDatabase
            copies.forEach { db.execSQL("CREATE TABLE $it(id INTEGER PRIMARY KEY)") }
            messageColumns.forEach { db.execSQL("CREATE INDEX messageTable_${it}_idx ON messageTable($it)") }
            summaryColumns.forEach { db.execSQL("CREATE INDEX conversationTable_${it}_idx ON conversationTable($it)") }
            db.execSQL("""WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<50)
                INSERT INTO conversationTable(id, conversationCategory, senderId, conversationTag, latestMessage, latestTimeStamp, unreadCount)
                SELECT n, 'PERSONAL', 'Sender '||n, 'Sender '||n, n+4950, n+4950, 1 FROM seq""")
            db.execSQL("""WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<5000)
                INSERT INTO messageTable(messageId,address,senderId,text,conversation,category,isRead,timestamp)
                SELECT n, 'Sender '||((n-1)%50+1), 'Sender '||((n-1)%50+1), 'Fixture text', (n-1)%50+1, 'PERSONAL', 0, n FROM seq""")
            db.execSQL("INSERT INTO folioSnapshot VALUES (X'01',X'02',X'03','PERSONAL',5000,5000,50)")
            db.execSQL("INSERT INTO folioStar VALUES ('5000')")
            db.execSQL("ANALYZE")
            val plan = db.strings("EXPLAIN QUERY PLAN $INBOX_SUMMARY_QUERY", 3)
            assertTrue(plan.toString(), plan.any { "sqlite_autoindex_messageTable_1" in it })
            assertTrue(plan.toString(), messageColumns.none { column -> plan.any { "messageTable_${column}_idx" in it } })
            db.version = 8
            db.strings(INBOX_SUMMARY_QUERY, 6).also { assertEquals(50, it.size) }
        }
        OrganizerDatabase(app).use { helper ->
            val db = helper.writableDatabase
            assertEquals(9, db.version)
            assertEquals(baseline, db.strings(INBOX_SUMMARY_QUERY, 6))
            assertEquals(listOf("50"), db.strings("SELECT rowCount FROM folioSnapshot"))
            assertEquals(listOf("5000"), db.strings("SELECT COUNT(*) FROM messageTable"))
            assertEquals(listOf("5000"), db.strings("SELECT messageId FROM folioStar"))
            assertTrue(copies.none { it in db.strings("SELECT name FROM sqlite_master WHERE type='table'") })
            val plan = db.strings("EXPLAIN QUERY PLAN $INBOX_SUMMARY_QUERY", 3)
            assertTrue(plan.toString(), plan.any { "sqlite_autoindex_messageTable_1" in it })
            val lookup = db.strings("EXPLAIN QUERY PLAN SELECT text FROM messageTable WHERE messageId='5000'", 3)
            assertTrue(lookup.toString(), lookup.any { "sqlite_autoindex_messageTable_1" in it })
        }
    }

    @Test fun conversationIdentityIncludesTheCategoryAndFolioMetadataStaysUnique() {
        OrganizerDatabase(app).use { helper ->
            val db = helper.writableDatabase
            val thread = """INSERT INTO conversationTable(senderId, conversationCategory, conversationTag, latestTimeStamp, unreadCount)
                VALUES ('Battery', ?, 'Battery', 12, 0)"""
            db.execSQL(thread, arrayOf("PERSONAL"))
            db.execSQL(thread, arrayOf("TRANSACTIONS"))
            assertThrows(SQLiteConstraintException::class.java) { db.execSQL(thread, arrayOf("PERSONAL")) }

            val message = "INSERT INTO messageTable(messageId,senderId,address,text) VALUES ('4500000001','Battery','Battery','Test')"
            db.execSQL(message)
            assertThrows(SQLiteConstraintException::class.java) { db.execSQL(message) }
            assertThrows(SQLiteConstraintException::class.java) { db.execSQL("INSERT INTO messageTable(messageId) VALUES ('2')") }

            val meta = "INSERT INTO folioSnapshot VALUES (X'01',X'02',X'03',NULL,1,4500000001,1)"
            db.execSQL(meta)
            assertThrows(SQLiteConstraintException::class.java) { db.execSQL(meta) }
            db.execSQL("INSERT INTO folioStar VALUES ('4500000001')")
            assertThrows(SQLiteConstraintException::class.java) { db.execSQL("INSERT INTO folioStar VALUES ('4500000001')") }
            assertEquals(listOf("text"), db.strings("SELECT typeof(messageId) FROM folioStar"))
        }
    }

    @Test @Config(sdk = [28])
    fun upgradingVersionOneDropsOnlyItsDerivedTablesAndRequestsARebuild() {
        app.openOrCreateDatabase(OrganizerDatabase.NAME, Context.MODE_PRIVATE, null).use { old ->
            old.execSQL("""CREATE TABLE snapshot(sms_digest BLOB NOT NULL, edits_digest BLOB NOT NULL,
                labels BLOB NOT NULL, latest TEXT, row_count INTEGER NOT NULL)""")
            old.execSQL("""CREATE TABLE summaries(sms_id INTEGER PRIMARY KEY, folder TEXT NOT NULL,
                unread INTEGER NOT NULL, starred INTEGER NOT NULL)""")
            old.execSQL("INSERT INTO snapshot VALUES (X'01',X'02',X'03','PERSONAL',1)")
            old.execSQL("INSERT INTO summaries VALUES (1,'PERSONAL',0,1)")
            old.execSQL("CREATE TABLE migrationControl(value TEXT)")
            old.execSQL("INSERT INTO migrationControl VALUES ('preserved')")
            old.version = 1
        }
        OrganizerDatabase(app).use { helper ->
            val db = helper.writableDatabase
            assertEquals(9, db.version)
            assertEquals(emptyList<String>(), db.strings("SELECT name FROM sqlite_master WHERE name IN ('snapshot','summaries')"))
            assertEquals(listOf("preserved"), db.strings("SELECT value FROM migrationControl"))
            assertEquals(listOf("0"), db.strings("SELECT COUNT(*) FROM folioSnapshot"))
            assertEquals(listOf("0"), db.strings("SELECT COUNT(*) FROM messageTable"))
        }
    }
}
