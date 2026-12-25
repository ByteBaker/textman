package dev.bytebaker.folio

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.CursorWrapper
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.CancellationSignal
import android.os.Looper
import android.provider.Telephony.MmsSms
import android.provider.Telephony.Sms
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import uniffi.organizer.PhoneSms

internal class PausedSmsRead(private val atPosition: Int) {
    private val reached = CountDownLatch(1)
    private val resume = CountDownLatch(1)
    val waiting get() = reached.count == 0L

    fun onRow(position: Int) {
        if (position == atPosition) {
            reached.countDown()
            check(resume.await(20, TimeUnit.SECONDS)) { "Test did not release the SMS cursor" }
        }
    }

    fun release() = resume.countDown()
}

internal class SyntheticSmsProvider(
    private val writable: Boolean = false,
    private val onRow: ((Int) -> Unit)? = null,
) : ContentProvider(), AutoCloseable {
    private val database = SQLiteDatabase.create(null).apply {
        execSQL("CREATE TABLE sms (_id INTEGER PRIMARY KEY, address TEXT, body TEXT, date INTEGER, type INTEGER, read INTEGER, locked INTEGER, date_sent INTEGER, seen INTEGER, thread_id INTEGER)")
    }
    @Volatile lateinit var latestCursor: Cursor
        private set
    var insertsRemaining = Int.MAX_VALUE
    var lastDeleteUri: Uri? = null
        private set

    fun add(id: Long, address: String?, body: String?, date: Long, type: Int, read: Int, locked: Int = 0,
        sent: Long = 0, threadId: Long = 0) {
        database.execSQL("INSERT OR REPLACE INTO sms VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?)",
            arrayOf<Any?>(id, address, body, date, type, read, locked, sent, threadId))
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val where = when (uri) {
            Sms.CONTENT_URI -> selection
            Sms.Inbox.CONTENT_URI -> "type = ${Sms.MESSAGE_TYPE_INBOX}" +
                if (selection.isNullOrBlank()) "" else " AND ($selection)"
            else -> error("Unknown SMS query")
        }
        val cursor = database.query("sms", projection, where, selectionArgs, null, null, sortOrder)
        val visit = onRow
        latestCursor = if (visit == null) cursor else object : CursorWrapper(cursor) {
            override fun moveToNext(): Boolean = super.moveToNext().also { if (it) visit(position) }
        }
        return latestCursor
    }

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri {
        check(writable && uri == Sms.CONTENT_URI)
        check(insertsRemaining-- > 0)
        val id = database.insertOrThrow("sms", null, values)
        return Uri.withAppendedPath(uri, id.toString())
    }
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        check(writable && !selection.isNullOrBlank())
        lastDeleteUri = uri
        if (uri == Sms.CONTENT_URI) return database.delete("sms", selection, selectionArgs)
        val threadId = ContentUris.parseId(uri)
        check(uri == ContentUris.withAppendedId(Sms.Conversations.CONTENT_URI, threadId))
        return database.delete("sms", "thread_id = ? AND ($selection)", arrayOf(threadId.toString(), *selectionArgs.orEmpty()))
    }
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        check(writable && uri == Sms.CONTENT_URI && !selection.isNullOrBlank())
        return database.update("sms", values, selection, selectionArgs)
    }

    override fun close() = database.close()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneSmsStoreTest {
    private val context = RuntimeEnvironment.getApplication()
    private val store = PhoneSmsStore(context)

    @Test
    fun readsUsableInboxAndSentRowsWithTheirProviderIds() {
        SyntheticSmsProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            assertTrue(store.read().isEmpty())
            provider.add(4_500_000_001L, "Bank", "Received", 101, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(4_500_000_002L, "Bank", "Reply", 102, Sms.MESSAGE_TYPE_SENT, 0)
            provider.add(4_500_000_003L, "Home", "Received", 103, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(4, "Bank", "Unsent", 104, Sms.MESSAGE_TYPE_DRAFT, 0)
            provider.add(5, null, "No sender", 105, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(6, "  ", "Blank sender", 106, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(7, "Bank", null, 107, Sms.MESSAGE_TYPE_INBOX, 0)
            val result = store.read()
            assertEquals(listOf(
                PhoneSms(4_500_000_001L, "Bank", "Received", 101, false, true),
                PhoneSms(4_500_000_002L, "Bank", "Reply", 102, true, false),
                PhoneSms(4_500_000_003L, "Home", "Received", 103, false, false),
            ), result)
            assertEquals(setOf("_id", "address", "body", "date", "type", "read"), provider.latestCursor.columnNames.toSet())
            assertTrue(provider.latestCursor.isClosed)
        }
    }

    @Test
    fun reportsOneProviderHeaderBeforeReadingRowsEvenWhenAnOlderBodyChanged() {
        var visits = 0
        val headers = mutableListOf<PhoneSmsStore.Header>()
        SyntheticSmsProvider(onRow = { visits++ }).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            val capture: (PhoneSmsStore.Header) -> Unit = { header ->
                assertEquals(0, visits)
                headers.add(header)
            }
            store.snapshot(null, false, CancellationSignal(), capture)
            assertEquals(listOf(PhoneSmsStore.Header(0, null)), headers)
            provider.add(8, "Family", "Old", 1, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(2, "Family", "New", 2, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(3, "Family", "Draft", 3, Sms.MESSAGE_TYPE_DRAFT, 1)
            val original = store.snapshot(null, false, CancellationSignal(), capture)
            assertEquals(PhoneSmsStore.Header(2, 2L), headers.last())
            assertEquals(2, visits)
            provider.add(8, "Family", "Edited", 1, Sms.MESSAGE_TYPE_INBOX, 0)
            visits = 0
            val changed = store.snapshot(original.signature, false, CancellationSignal(), capture)
            assertEquals(3, headers.size)
            assertEquals(headers[1], headers[2])
            assertEquals("Edited", changed.messages!!.last().body)
        }
    }

    @Test
    fun unchangedReadsDiscardRowsAndANewLeadingIdNeedsOneCursorPass() {
        val visits = mutableListOf<Int>()
        SyntheticSmsProvider(onRow = { visits.add(it) }).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            val empty = store.snapshot(null, false, CancellationSignal())
            assertTrue(empty.messages!!.isEmpty())
            assertNull(store.snapshot(empty.signature, false, CancellationSignal()).messages)

            provider.add(1, "Home", "Before", 1, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(2, "Home", "Latest", 2, Sms.MESSAGE_TYPE_INBOX, 1)
            val added = store.snapshot(empty.signature, false, CancellationSignal())
            assertEquals(listOf(2L, 1L), added.messages!!.map { it.id })
            assertEquals(listOf(0, 1), visits)

            visits.clear()
            val same = store.snapshot(added.signature, false, CancellationSignal())
            assertTrue(same.signature.matches(added.signature))
            assertNull(same.messages)
            assertEquals(listOf(0, 1), visits)

            provider.add(1, "Home", "Edited", 1, Sms.MESSAGE_TYPE_INBOX, 1)
            visits.clear()
            val edited = store.snapshot(added.signature, false, CancellationSignal())
            assertFalse(edited.signature.matches(added.signature))
            assertEquals("Edited", edited.messages!!.last().body)
            assertEquals(listOf(0, 1, 0, 1), visits)
            val requested = store.snapshot(edited.signature, true, CancellationSignal())
            assertTrue(requested.signature.matches(edited.signature))
            assertEquals(edited.messages, requested.messages)
        }
    }

    @Test
    fun signatureCoversFieldBoundariesUnicodeAndAllOrganizerInputs() {
        SyntheticSmsProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            val text = "短信🙂".repeat(2000)
            val initial = PhoneSms(1, "ABC", text, 1, false, true)
            fun read(row: PhoneSms, previous: PhoneSmsStore.Signature? = null): PhoneSmsStore.Snapshot {
                val type = if (row.outgoing) Sms.MESSAGE_TYPE_SENT else Sms.MESSAGE_TYPE_INBOX
                provider.add(row.id, row.address, row.body, row.time, type, if (row.unread) 0 else 1)
                return store.snapshot(previous, false, CancellationSignal())
            }
            val reference = read(initial)
            for (changed in listOf(initial.copy(address = "AB", body = "C$text"), initial.copy(body = text + "x"),
                initial.copy(time = 2), initial.copy(unread = false), initial.copy(outgoing = true, unread = false))) {
                val result = read(changed, reference.signature)
                assertFalse(reference.signature.matches(result.signature))
                assertEquals(changed, result.messages!!.single())
            }
            val restored = read(initial, reference.signature)
            assertTrue(reference.signature.matches(restored.signature))
            assertNull(restored.messages)
        }
    }

    @Test
    fun observesSmsChildrenAndCombinedInboxChangesUntilClosed() {
        var changes = 0
        val stop = store.observe { changes++ }
        val child = Uri.withAppendedPath(Sms.Inbox.CONTENT_URI, "9")
        for (uri in listOf(child, MmsSms.CONTENT_URI)) {
            val before = changes
            context.contentResolver.notifyChange(uri, null)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(before + 1, changes)
        }
        stop()
        context.contentResolver.notifyChange(child, null)
        context.contentResolver.notifyChange(MmsSms.CONTENT_URI, null)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, changes)
    }

    @Test
    fun snapshotIncludesEveryProviderRowInStableNewestFirstOrder() {
        SyntheticSmsProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(300, "Home", "Older", 1, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(200, "Home", "Reply", 2, Sms.MESSAGE_TYPE_SENT, 1)
            provider.add(100, "Home", "Same date", 2, Sms.MESSAGE_TYPE_INBOX, 0)
            val snapshot = store.snapshot(null, false, CancellationSignal())
            assertEquals(listOf(200L, 100L, 300L), snapshot.messages!!.map { it.id })
            assertEquals(200L, snapshot.signature.newestId)
            assertEquals(32, snapshot.signature.digest.size)
            assertTrue(provider.latestCursor.isClosed)
        }
    }

    @Test
    fun duplicateSentRowsRequireTheExactProviderIdAndOriginalBody() {
        val number = "+12025550137"
        val body = "Café tomorrow"
        val digest = smsBodySha256(body)
        val first = PhoneSms(42, "+1 (202) 555-0137", body, 1200, true, false)
        val second = first.copy(id = 43)
        val rows = listOf(first, second, first.copy(id = 44, outgoing = false), first.copy(id = 45, time = 99999))
        assertEquals(null, SentSmsTarget(number, 1000, 2000, digest, null).find(rows))
        assertEquals(second, SentSmsTarget(number, 1000, 2000, digest, 43).find(rows))
        assertEquals(null, SentSmsTarget(number, 1000, 2000, smsBodySha256("Other"), 43).find(rows))
    }

    @Test fun failedTextsAreListedTrackedAndDeletable() {
        val app = RuntimeEnvironment.getApplication()
        SyntheticSmsProvider(writable = true).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "+919000000001", "Late", 1, Sms.MESSAGE_TYPE_FAILED, 1)
            provider.add(2, "+919000000001", "Waiting", 2, Sms.MESSAGE_TYPE_OUTBOX, 1)
            val store = PhoneSmsStore(app)
            val failed = store.snapshot(null, true, CancellationSignal())
            assertEquals(listOf("Late" to true), failed.messages?.map { it.body to it.outgoing })
            assertEquals("Send failed", failed.unsent[1]?.label)
            provider.add(1, "+919000000001", "Late", 1, Sms.MESSAGE_TYPE_SENT, 1)
            val sent = store.snapshot(failed.signature, false, CancellationSignal())
            assertNotNull("A late success has to refresh the inbox", sent.messages)
            assertTrue(sent.unsent.isEmpty())
            provider.add(1, "+919000000001", "Late", 1, Sms.MESSAGE_TYPE_FAILED, 1)
            assertEquals(1, app.contentResolver.deleteUnlockedSms(1, "+919000000001", "Late", 1, outgoing = true))
        }
    }
}
