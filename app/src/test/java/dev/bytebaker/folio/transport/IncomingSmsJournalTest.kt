package dev.bytebaker.folio.transport

import android.app.role.RoleManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony.Sms
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IncomingSmsJournalTest {
    @Test fun legacyReceiptsKeepReplayIdentityAndFlushOnlyPendingRowsInOrder() {
        val app = RuntimeEnvironment.getApplication()
        app.openOrCreateDatabase("received-sms.db", Context.MODE_PRIVATE, null).use { legacy ->
            legacy.execSQL("""CREATE TABLE delivery(token TEXT PRIMARY KEY, received INTEGER UNIQUE NOT NULL,
                address TEXT, body TEXT, sent INTEGER, sim INTEGER, protocol INTEGER, center TEXT)""")
            legacy.execSQL("""WITH RECURSIVE history(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM history WHERE n<100000)
                INSERT INTO delivery(token,received) SELECT 'done-'||n,n FROM history""")
            legacy.execSQL("INSERT INTO delivery(token,received,address,body,sent,sim,protocol) VALUES ('late',100002,'Mira','Late',1,7,0)")
            legacy.execSQL("INSERT INTO delivery(token,received,address,body,sent,sim,protocol) VALUES ('early',100001,'Mira','Early',1,7,0)")
            legacy.version = 1
        }

        val delivered = mutableListOf<String>()
        ShadowContentResolver.registerProviderInternal("sms", object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri): String? = null
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?) = MatrixCursor(checkNotNull(projection))
            override fun insert(uri: Uri, values: ContentValues?): Uri {
                check(uri == Sms.Inbox.CONTENT_URI)
                delivered += checkNotNull(values?.getAsString(Sms.BODY))
                return ContentUris.withAppendedId(uri, delivered.size.toLong())
            }
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = error("Synthetic inbox")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = error("Synthetic inbox")
        })
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)

        IncomingSmsJournal(app).use { journal ->
            for (query in listOf("SELECT 1 FROM delivery WHERE body IS NOT NULL LIMIT 1",
                "SELECT token FROM delivery WHERE body IS NOT NULL ORDER BY received LIMIT 32")) {
                journal.readableDatabase.rawQuery("EXPLAIN QUERY PLAN $query", null).use {
                    assertTrue(it.moveToFirst())
                    assertTrue(it.getString(3), it.getString(3).contains("delivery_pending"))
                }
            }
            journal.enqueue(ReceivedSms("done-1", "Mira", "Replay", 1, 7, 0, null), 100003)
            assertTrue(journal.pending())
            assertEquals(2, journal.flush())
            assertEquals(listOf("Early", "Late"), delivered)
            assertFalse(journal.pending())
            journal.readableDatabase.rawQuery("SELECT COUNT(*) FROM delivery", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(100002, it.getInt(0))
            }
        }
    }
}
