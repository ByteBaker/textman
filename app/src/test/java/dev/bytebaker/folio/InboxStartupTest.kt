package dev.bytebaker.folio

import android.Manifest
import android.net.Uri
import android.os.CancellationSignal
import android.os.Looper
import android.provider.Telephony.Sms
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import uniffi.organizer.Category
import uniffi.organizer.Mailbox
import uniffi.organizer.openPhoneInbox

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InboxStartupTest {
    private val app = RuntimeEnvironment.getApplication()

    private fun await(check: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (!check() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("Expected inbox state before timeout", check())
    }

    private fun withIndexedPhone(
        beforeStart: (SyntheticSmsProvider) -> Unit = {},
        test: (InboxModel, PausedSmsRead) -> Unit,
    ) {
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        val read = PausedSmsRead(atPosition = 0)
        val seeded = AtomicBoolean(false)
        SyntheticSmsProvider(onRow = { if (seeded.get()) read.onRow(it) }).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Neighbour", "Spare keys", 1, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(2, "Neighbour", "At the gate", 2, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(3, "Family", "Walking home", 3, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(4, "Bank", "INR 100 credited", 4, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(5, "Shop", "Exclusive offer: save 20%", 5, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(6, "Family", "See you soon", 6, Sms.MESSAGE_TYPE_INBOX, 0)
            val snapshot = PhoneSmsStore(app).snapshot(null, true, CancellationSignal())
            val messages = checkNotNull(snapshot.messages)
            val saved = app.getSharedPreferences("phone", 0).getString("changes", null).orEmpty()
            val grouping = PhoneNumberGrouping.read(app).fingerprint
            openPhoneInbox(messages, saved).use { data ->
                InboxIndex(app).sync(snapshot.signature, saved, data.phoneClassifications(),
                    data.phoneIndex(), messages, grouping)
            }
            assertNotNull(InboxIndex(app).read(saved, grouping)?.rows)
            seeded.set(true)
            beforeStart(provider)
            val model = InboxModel(app)
            try {
                model.onStart()
                test(model, read)
            } finally {
                read.release()
                model.onStop()
            }
        }
    }

    @Test
    fun completeIndexedFoldersAndCountsAppearBeforeTheFirstBodyAndAQueuedTapOpensVerifiedHistory() {
        withIndexedPhone { model, read ->
            await { read.waiting && model.rows.isNotEmpty() }
            assertTrue(model.loadingHistory)
            assertFalse(model.loading)
            assertEquals(listOf("Family", "Neighbour"), model.rows.map { it.address })
            assertEquals(listOf(2u, 2u), model.rows.map { it.unreadCount })
            assertEquals(4L, model.unreadCount(Category.PERSONAL))
            assertEquals(1L, model.unreadCount(Category.TRANSACTIONS))
            assertEquals(0L, model.unreadCount(Category.PROMOTIONS))
            assertEquals(5L, model.unreadCount(null))
            model.filter(Filters(category = Category.TRANSACTIONS))
            assertEquals("Bank", model.rows.single().address)
            model.filter(Filters(category = Category.PERSONAL))
            model.open(model.rows.first { it.address == "Neighbour" })
            assertNull(model.conversation)
            read.release()
            await { !model.loadingHistory && model.conversation != null }
            assertEquals(2L, model.focusId)
            assertEquals("Neighbour", model.conversation!!.address)
            assertEquals(listOf("Spare keys", "At the gate"), model.conversation!!.messages.map { it.body })
        }
    }

    @Test
    fun addingABackdatedSmsRejectsIndexWithTheSameNewestId() {
        withIndexedPhone(beforeStart = { it.add(7, "Cousin", "Lunch tomorrow", 0, Sms.MESSAGE_TYPE_INBOX, 0) }) { model, read ->
            await { read.waiting }
            assertTrue(model.rowsPending && model.rows.isEmpty())
            assertNull(model.unreadCount(null))
            read.release()
            await { !model.rowsPending }
            assertEquals(listOf("Family", "Neighbour", "Cousin"), model.rows.map { it.address })
            assertEquals(6L, model.unreadCount(null))
        }
    }

    @Test
    fun changedNewestIdRejectsIndexWithTheSameCount() {
        withIndexedPhone(beforeStart = { it.add(3, "Family", "Arrived home", 30, Sms.MESSAGE_TYPE_INBOX, 0) }) { model, read ->
            await { read.waiting }
            assertTrue(model.rowsPending && model.rows.isEmpty())
            assertNull(model.unreadCount(null))
            read.release()
            await { !model.rowsPending }
            assertEquals("Arrived home", model.rows.first().preview)
            assertEquals(3L, model.rows.first().matchId)
        }
    }

    @Test
    fun aQueuedTapOnAnEditedBodyCannotOpenOrMarkTheReplacementRead() = checkReplacedTap("Neighbour")

    @Test
    fun aQueuedTapOnAReassignedIdLeavesBothSendersUnread() = checkReplacedTap("Courier")

    private fun checkReplacedTap(replacement: String) {
        withIndexedPhone(beforeStart = { it.add(2, replacement, "New delivery", 2, Sms.MESSAGE_TYPE_INBOX, 0) }) { model, read ->
            await { read.waiting && model.rows.any { it.preview == "At the gate" } }
            model.open(model.rows.first { it.matchId == 2L })
            assertNull(model.conversation)
            read.release()
            await { !model.loadingHistory && model.rows.any { it.preview == "New delivery" } }
            assertNull(model.conversation)
            assertEquals(5L, model.unreadCount(null))
            val changed = model.rows.single { it.matchId == 2L }
            assertEquals(replacement, changed.address)
            assertEquals(if (replacement == "Neighbour") 2u else 1u, changed.unreadCount)
            if (replacement == "Courier") {
                assertEquals(1u, model.rows.single { it.address == "Neighbour" }.unreadCount)
            }
        }
    }

    @Test
    fun indexedPersonalStaysSelectedWhenTheLatestTextIsReclassified() = checkReclassifiedLaunch(false)

    @Test
    fun anExplicitFolderTapWinsOverTheReclassifiedLatestIncomingSms() = checkReclassifiedLaunch(true)

    private fun checkReclassifiedLaunch(choosePromotions: Boolean) {
        withIndexedPhone(beforeStart = { it.add(6, "Family", "INR 500 credited", 6, Sms.MESSAGE_TYPE_INBOX, 0) }) { model, read ->
            await { read.waiting && model.rows.any { it.preview == "See you soon" } }
            assertEquals(Category.PERSONAL, model.filters.category)
            if (choosePromotions) model.filter(Filters(category = Category.PROMOTIONS))
            read.release()
            await { !model.loadingHistory && !model.rowsPending }
            if (choosePromotions) {
                assertEquals(Category.PROMOTIONS, model.filters.category)
                assertEquals("Shop", model.rows.single().address)
            } else {
                assertEquals(Category.PERSONAL, model.filters.category)
                model.filter(Filters(category = Category.TRANSACTIONS))
                await { model.rows.any { it.preview == "INR 500 credited" } }
                assertEquals(listOf("Family", "Bank"), model.rows.map { it.address })
            }
        }
    }

    @Test
    fun deniedSmsAccessRemovesTheOnDiskIndexBeforeAnyConversationCanBeUsed() {
        val database = app.getDatabasePath(OrganizerDatabase.NAME)
        withIndexedPhone(beforeStart = {
            assertTrue(database.isFile)
            shadowOf(app).denyPermissions(Manifest.permission.READ_SMS)
        }) { model, read ->
            await { !database.exists() }
            assertEquals(InboxSource.SETUP, model.source)
            assertEquals(PhoneIssue.PERMISSION, model.phoneIssue)
            assertTrue(model.rows.isEmpty())
            assertNull(model.unreadCount(null))
            assertFalse(read.waiting)
        }
    }

    @Test
    fun deniedAccessStartsInSetupAndAnExplicitBackupClosesBackToSetup() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_SMS)
        val model = InboxModel(app)
        model.onStart()
        assertEquals(InboxSource.SETUP, model.source)
        assertEquals(PhoneIssue.PERMISSION, model.phoneIssue)
        assertFalse(model.loading)
        assertTrue(model.rows.isEmpty())
        val file = File(app.cacheDir, "selected-inbox.xml")
        file.writeText("""<smses><sms address="Backup sender" date="10" read="1" type="1" body="From a chosen file"/></smses>""")
        model.load(Uri.fromFile(file))
        await { model.source == InboxSource.BACKUP && model.rows.isNotEmpty() }
        assertEquals("Backup sender", model.rows.single().address)
        model.closeBackup()
        assertEquals(InboxSource.SETUP, model.source)
        assertTrue(model.rows.isEmpty())
        model.onStop()
    }

    @Test
    fun firstLiveFolderIncludesOlderSendersCompleteUnreadCountsAndFullConversations() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        app.getSharedPreferences("phone", 0).edit().putBoolean("use_phone", false).commit()
        val read = PausedSmsRead(atPosition = 140)
        SyntheticSmsProvider(onRow = read::onRow).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Family", "First hello", 1, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(2, "Neighbour", "Here are your keys", 2, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(3, "Bank", "INR 100 credited", 3, Sms.MESSAGE_TYPE_INBOX, 0)
            for (id in 4..200) {
                provider.add(id.toLong(), "Other", "A day at home", id.toLong(), Sms.MESSAGE_TYPE_INBOX, 1)
            }
            provider.add(1000, "Family", "Last hello", 1000, Sms.MESSAGE_TYPE_INBOX, 0)
            val model = InboxModel(app)
            try {
                model.onStart()
                await { read.waiting }
                assertEquals(InboxSource.PHONE, model.source)
                assertTrue(model.loading && model.loadingHistory)
                assertTrue(model.rowsPending)
                assertTrue(model.rows.isEmpty())
                assertNull(model.unreadCount(Category.PERSONAL))
                assertNull(model.unreadCount(null))
                assertNull(runBlocking { model.blockedSenders() })
                read.release()
                await { !model.rowsPending && !model.loading }
                assertEquals(Category.PERSONAL, model.filters.category)
                assertEquals(listOf("Family", "Other", "Neighbour"), model.rows.map { it.address })
                assertEquals(3L, model.unreadCount(Category.PERSONAL))
                assertEquals(4L, model.unreadCount(null))
                model.open(model.rows.first())
                await { model.conversation != null }
                assertEquals(listOf("First hello", "Last hello"), model.conversation!!.messages.map { it.body })
                assertEquals(1000L, model.focusId)
            } finally {
                read.release()
                model.onStop()
            }
        }
    }

    @Test
    fun providerFailureClearsPhoneDataAndRetryRestoresTheRealInbox() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        val unavailable = AtomicBoolean(false)
        SyntheticSmsProvider(onRow = { check(!unavailable.get()) }).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Phone sender", "Meet at the station", 10, Sms.MESSAGE_TYPE_INBOX, 0)
            val model = InboxModel(app)
            try {
                model.onStart()
                await { model.rows.isNotEmpty() }
                unavailable.set(true)
                app.contentResolver.notifyChange(Sms.CONTENT_URI, null)
                await { model.phoneIssue == PhoneIssue.UNAVAILABLE }
                assertEquals(InboxSource.SETUP, model.source)
                assertTrue(model.rows.isEmpty())
                unavailable.set(false)
                model.openPhone()
                await { model.source == InboxSource.PHONE && model.rows.isNotEmpty() }
                assertEquals("Phone sender", model.rows.single().address)
            } finally {
                model.onStop()
            }
        }
    }

    @Test
    fun anAcknowledgementBeforeTheProviderWriteOpensOnlyTheMatchingSentSms() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        val now = System.currentTimeMillis()
        val number = "+12025550137"
        SyntheticSmsProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, number, "Incoming reply", now, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(2, number, "Earlier send", now, Sms.MESSAGE_TYPE_SENT, 1)
            val model = InboxModel(app)
            try {
                model.onStart()
                await { model.rows.isNotEmpty() }
                val revision = model.inboxRevision
                val lastCursor = provider.latestCursor
                model.followSentMessage(number, now, smsBodySha256("My reply"), null)
                await { provider.latestCursor !== lastCursor && provider.latestCursor.isClosed }
                assertEquals(revision, model.inboxRevision)
                assertNull(model.conversation)
                provider.add(4, number, "My reply", now, Sms.MESSAGE_TYPE_SENT, 1)
                app.contentResolver.notifyChange(Sms.CONTENT_URI, null)
                await { model.conversation != null }
                assertEquals(4L, model.focusId)
                assertEquals(number, model.conversation!!.address)
                model.back()
                await { !model.rowsPending }
                val settled = model.inboxRevision
                model.followSentMessage(number, now, smsBodySha256("Earlier send"), 2)
                await { model.conversation != null && model.focusId == 2L }
                assertEquals(settled, model.inboxRevision)
            } finally {
                model.onStop()
            }
        }
    }

    @Test
    fun duplicateNotificationsKeepSearchRowsAndASilentOlderEditUpdatesThem() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        SyntheticSmsProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Home", "Walk north", 1, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(2, "Home", "See you soon", 2, Sms.MESSAGE_TYPE_INBOX, 1)
            val model = InboxModel(app)
            try {
                model.onStart()
                await { model.rows.isNotEmpty() }
                model.filter(Filters(category = null, query = "north"))
                await { model.searchResults?.messages?.size == 1 }
                val results = model.searchResults
                val rows = model.rows
                val revision = model.inboxRevision
                val folders = model.folderRevision
                repeat(2) {
                    val last = provider.latestCursor
                    app.contentResolver.notifyChange(Sms.CONTENT_URI, null)
                    await { provider.latestCursor !== last && provider.latestCursor.isClosed }
                }
                assertEquals(revision, model.inboxRevision)
                assertEquals(folders, model.folderRevision)
                assertSame(results, model.searchResults)
                assertSame(rows, model.rows)

                model.onStop()
                provider.add(1, "Home", "Walk south", 1, Sms.MESSAGE_TYPE_INBOX, 1)
                model.onStart()
                await { model.inboxRevision > revision && model.searchResults?.messages?.isEmpty() == true }
                model.filter(Filters(category = null, query = "south"))
                await { model.searchResults?.messages?.singleOrNull()?.matchId == 1L }
            } finally {
                model.onStop()
            }
        }
    }

    @Test
    fun openingABackupWhileThePhoneCursorIsRunningDiscardsTheLatePhoneResult() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        val read = PausedSmsRead(atPosition = 140)
        SyntheticSmsProvider(onRow = read::onRow).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            for (id in 1..200) {
                provider.add(id.toLong(), "Phone sender", "On the phone", id.toLong(), Sms.MESSAGE_TYPE_INBOX, 1)
            }
            val model = InboxModel(app)
            try {
                model.onStart()
                await { read.waiting }
                assertTrue(model.rowsPending && model.rows.isEmpty())
                val file = File(app.cacheDir, "interrupt-reading.xml")
                file.writeText("""<smses><sms address="Backup sender" date="1" read="1" type="1" body="In the file"/></smses>""")
                model.load(Uri.fromFile(file))
                await { model.source == InboxSource.BACKUP && model.rows.isNotEmpty() }
                read.release()
                await { provider.latestCursor.isClosed }
                assertEquals(listOf("Backup sender"), model.rows.map { it.address })
            } finally {
                read.release()
                model.onStop()
            }
        }
    }

    @Test
    fun launchIgnoresTheOldPreferenceAndResumeKeepsTheSelectedFolder() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        SyntheticSmsProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Family", "Hello", 1, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(2, "Bank", "INR 100 credited", 2, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(3, "Shop", "Exclusive offer: save 20%", 3, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(4, "Family", "On my way", 4, Sms.MESSAGE_TYPE_SENT, 1)
            app.getSharedPreferences("launch", 0).edit().putString("folder", "TRANSACTIONS").commit()
            val model = InboxModel(app)
            model.onStart()
            await { model.rows.isNotEmpty() }
            assertEquals(Category.PERSONAL, model.filters.category)
            model.filter(Filters(category = Category.TRANSACTIONS))
            await { model.rows.singleOrNull()?.preview == "INR 100 credited" }
            model.onStop()
            val revision = model.inboxRevision
            provider.add(2, "Bank", "INR 200 credited", 2, Sms.MESSAGE_TYPE_INBOX, 1)
            var afterDraw: (() -> Unit)? = null
            model.onStart { afterDraw = it }
            assertEquals(revision, model.inboxRevision)
            assertEquals("INR 100 credited", model.rows.single().preview)
            requireNotNull(afterDraw).invoke()
            await { model.rows.singleOrNull()?.preview == "INR 200 credited" }
            assertEquals(Category.TRANSACTIONS, model.filters.category)
            model.onStop()
            val reopened = InboxModel(app)
            try {
                reopened.onStart()
                await { reopened.rows.isNotEmpty() }
                assertEquals(Category.PERSONAL, reopened.filters.category)
            } finally {
                reopened.onStop()
            }
        }
    }

    @Test
    fun globalSearchKeepsSenderAndIndividualMessagePagesIndependent() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        SyntheticSmsProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            for (id in 1L..30L) provider.add(id, "Station ${id % 7}", "Meet at the station", id, Sms.MESSAGE_TYPE_INBOX, 1)
            val model = InboxModel(app)
            try {
                model.onStart()
                await { model.rows.isNotEmpty() }
                model.filter(Filters(category = null, query = "station"))
                await { model.searchResults != null }
                assertEquals(5, model.searchResults!!.senders.size)
                assertEquals(25, model.searchResults!!.messages.size)
                model.moreSearchMessages()
                await { model.searchResults?.messages?.size == 30 }
                assertEquals(5, model.searchResults!!.senders.size)
                model.moreSearchSenders()
                await { model.searchResults?.senders?.size == 7 }
                model.contactSearchAccess(null)
                assertTrue(model.rowsPending)
                assertNull(model.searchResults)
                model.contactSearchAccess(false)
                await { model.searchResults?.messages?.size == 30 && model.searchResults?.senders?.size == 7 }
                val earliest = model.searchResults!!.messages.last()
                model.open(earliest)
                model.contactSearchAccess(true)
                await { model.conversation != null }
                assertEquals(1L, model.focusId)
                assertEquals(earliest.address, model.conversation!!.address)
            } finally {
                model.onStop()
            }
        }
    }

    @Test
    fun aTapDuringIndexingWinsOverTheDefaultFolderResolvedFromOlderMessages() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        val read = PausedSmsRead(atPosition = 140)
        SyntheticSmsProvider(onRow = read::onRow).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Home", "At the station", 1, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(2, "Bank", "INR 100 credited", 2, Sms.MESSAGE_TYPE_INBOX, 1)
            for (id in 3..200) {
                provider.add(id.toLong(), "Shop", "Exclusive offer: save 20%", id.toLong(), Sms.MESSAGE_TYPE_INBOX, 1)
            }
            val model = InboxModel(app)
            try {
                model.onStart()
                await { read.waiting }
                model.filter(Filters(category = Category.PERSONAL))
                assertTrue(model.rowsPending && model.rows.isEmpty())
                assertNull(model.unreadCount(Category.PERSONAL))
                read.release()
                await { !model.loadingHistory && !model.rowsPending }
                assertEquals(Category.PERSONAL, model.filters.category)
                assertEquals("Home", model.rows.single().address)
            } finally {
                read.release()
                model.onStop()
            }
        }
    }

    @Test
    fun bulkEditsUseSelectedMessageIdsAndLeaveFiledUnreadMessagesIntact() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        app.getSharedPreferences("phone", 0).edit().putString("changes",
            """{"categories":{},"stars":[1,2],"opened":[],"read_messages":[]}""").commit()
        SyntheticSmsProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Home", "First hello", 1, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(2, "Home", "Second hello", 2, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(3, "Work", "Meeting", 3, Sms.MESSAGE_TYPE_INBOX, 0)
            val model = InboxModel(app)
            try {
                model.onStart()
                await { model.rows.size == 2 }
                model.filter(Filters(category = null, starred = true))
                await { !model.rowsPending && model.rows.size == 2 }
                val beforeEdit = model.inboxRevision
                model.unstarMessages(listOf(1L, 1L), beforeEdit)
                await { model.rows.singleOrNull()?.matchId == 2L }
                model.unstarMessages(listOf(2L), beforeEdit)
                assertEquals(2L, model.rows.single().matchId)
                model.setMailbox(setOf("Home"), Mailbox.ARCHIVE)
                await { !model.rowsPending && model.rows.isEmpty() }
                model.markAllRead()
                await { model.unreadCount(null) == 0L }
                model.filter(Filters(mailbox = Mailbox.ARCHIVE, unread = true))
                await { model.rows.singleOrNull()?.address == "Home" }
                assertEquals(2u, model.rows.single().unreadCount)
            } finally {
                model.onStop()
            }
        }
    }
}
