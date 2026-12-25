package dev.bytebaker.folio.transport

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Looper
import android.telephony.SmsManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.telephony.SubscriptionManager
import androidx.test.core.app.ActivityScenario
import dev.bytebaker.folio.MainActivity
import dev.bytebaker.folio.NotificationPrivacy
import dev.bytebaker.folio.SyntheticSmsProvider
import dev.bytebaker.folio.deliveryReportsEnabled
import dev.bytebaker.folio.setDeliveryReportsEnabled
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowTelephony
import org.robolectric.shadows.ShadowSubscriptionManager
import org.robolectric.annotation.Config

internal fun SmsOutbox.scheduled(): List<Pair<String, Long>> =
    buildList { eachScheduleFrom(0L) { id, due -> add(id to due) } }

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmsOutboxTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    private class FakeRadio : OutboundRadio {
        var sims = setOf(7)
        var parts = listOf("One", "Two")
        var inserted = 0
        var owns = true
        var loseRoleAfterInsert = false
        var throwsOnSubmit = false
        var removeSimAfterInsert = false
        val submissions = mutableListOf<Pair<String, Int>>()
        val notSent = mutableListOf<SendStatus>()
        override fun notSent(entry: ComposeEntry) { notSent += entry.status }
        override fun ownsProviderWrites() = owns
        override fun requestsDeliveryReports() = true
        override fun available(sim: Int) = sim in sims
        override fun split(entry: ComposeEntry) = parts
        override fun insertOutbox(entry: ComposeEntry): Long {
            inserted++
            if (loseRoleAfterInsert) owns = false
            if (removeSimAfterInsert) sims = emptySet()
            return 4_500_000_001L
        }
        override fun submit(entry: ComposeEntry, parts: List<String>) {
            submissions += entry.recipient to entry.sim
            if (throwsOnSubmit) throw IllegalStateException("Lost acknowledgement")
        }
    }

    @Test @Config(sdk = [28, 34])
    fun restoredDraftKeepsEditsAndDoesNotSubmitOnItsOwn() {
        val draft = SmsOutbox(app).use {
            val entry = it.draft("+15550101", "", null)
            it.save(entry.copy(body = "See you soon", sim = 7))
            entry
        }
        SmsOutbox(app).use {
            assertEquals("See you soon", it.draft("", "", draft.id).body)
            assertEquals(7, it.draft("+15550101", "", null).sim)
            assertEquals("", it.draft("+15550202", "", null).body)
            assertEquals(SendStatus.DRAFT, it.read(draft.id)?.status)
            assertTrue(it.recent().isEmpty())
            val existing = it.newDraft("", "Unrelated draft", -1)
            val forwarded = it.draft("", "A forward", null)
            assertNotEquals(existing.id, forwarded.id)
            assertEquals("Unrelated draft", it.read(existing.id)?.body)
        }
    }

    @Test
    fun oneTapCreatesOneAttemptAndAggregatesIndependentPartCallbacks() {
        val radio = FakeRadio()
        SmsOutbox(app).use {
            val draft = it.newDraft("+1 (555) 0101", "OneTwo", 7)
            assertNull(sendOnce(it, radio, draft))
            assertNull(sendOnce(it, radio, draft))
            assertEquals(1, radio.inserted)
            assertEquals(listOf("+15550101" to 7), radio.submissions)
            assertEquals(4_500_000_001L, it.read(draft.id)?.providerId)
            assertEquals("", it.read(draft.id)?.body)
            it.recordSent(draft.id, 1, Activity.RESULT_OK)
            it.recordSent(draft.id, 1, 99)
            it.recordSent(draft.id, 9, Activity.RESULT_OK)
            it.recordDelivered(draft.id, 1)
            assertEquals(SendStatus.UNCONFIRMED, it.read(draft.id)?.status)
            it.recordSent(draft.id, 0, Activity.RESULT_OK)
            assertEquals(SendStatus.SENT, it.read(draft.id)?.status)
            it.recordDelivered(draft.id, 0)
            assertEquals(SendStatus.DELIVERED, it.read(draft.id)?.status)
            assertEquals(1, it.recent().size)
        }
    }

    @Test fun multipleRecipientsHaveIndependentCallbacksAcrossRepeatedSendsAndAlarms() {
        val radio = FakeRadio().apply { owns = false }
        SmsOutbox(app).use { store ->
            val draft = store.newDraft("5550101;5550102;5550101", "Test", 7)
            repeat(2) { assertNull(sendOnce(store, radio, draft)) }
            assertEquals(listOf("5550101" to 7, "5550102" to 7), radio.submissions)
            val group = store.batch(draft.id)
            assertEquals(2, group.size)
            for (part in 0..1) {
                store.recordSent(group.first().id, part, Activity.RESULT_OK)
                store.recordSent(group.last().id, part, Activity.RESULT_CANCELED)
            }
            assertEquals(listOf(SendStatus.SENT, SendStatus.FAILED), store.batch(draft.id).map { it.status })
            val scheduled = store.newDraft("5550103;5550104", "Later", 7)
            assertTrue(store.schedule(scheduled, 100L))
            repeat(2) { sendScheduled(store, radio, scheduled.id, 100L, 110L) }
            assertEquals(listOf("5550103" to 7, "5550104" to 7), radio.submissions.drop(2))
            assertEquals(listOf("9876543210"), smsRecipients("9876543210;+91 98765 43210", "IN"))
        }
    }

    @Test fun originalOutboxMigratesWithItsDraftAndSelectedSim() {
        app.openOrCreateDatabase("sms-outbox.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("""CREATE TABLE attempt(id TEXT PRIMARY KEY, recipient TEXT, body TEXT, sim INTEGER, parts INTEGER,
                provider_id INTEGER, local_failure INTEGER DEFAULT 0, started INTEGER DEFAULT 0, needs_mirror INTEGER DEFAULT 0)""")
            db.execSQL("CREATE TABLE segment(attempt TEXT, part INTEGER, sent INTEGER, delivered INTEGER)")
            db.execSQL("INSERT INTO attempt(id,recipient,body,sim,parts) VALUES('old','5550101','Saved draft',7,0)")
            db.execSQL("INSERT INTO attempt(id,recipient,body,sim,parts,started) VALUES('no-result','5550101','Sent long ago',7,1,5)")
            db.execSQL("INSERT INTO segment(attempt,part) VALUES('no-result',0)")
            db.version = 1
        }
        SmsOutbox(app).use { store ->
            assertTrue("An update must not alert for old sends", store.loseBefore(Long.MAX_VALUE).isEmpty())
            val entry = checkNotNull(store.read("old"))
            assertEquals("Saved draft", entry.body)
            assertEquals(7, entry.sim)
            assertEquals(SendStatus.DRAFT, entry.status)
            assertTrue(store.schedule(entry, 1_000L))
        }
    }

    @Test fun reportsAreOptInForBothSingleAndMultipartRadioDispatch() {
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(7)
        val platform = shadowOf(app.getSystemService(SmsManager::class.java).createForSubscriptionId(7))
        val radio = DeviceRadio(app)
        assertFalse(app.deliveryReportsEnabled())
        for (enabled in listOf(false, true)) {
            app.setDeliveryReportsEnabled(enabled)
            assertEquals(enabled, radio.requestsDeliveryReports())
            val entry = ComposeEntry("fixture-$enabled", "+15550101", "OneTwo", 7, 2, null, SendStatus.UNCONFIRMED,
                reportsRequested = radio.requestsDeliveryReports())
            radio.submit(entry, listOf("One"))
            assertEquals(enabled, platform.lastSentTextMessageParams.deliveryIntent != null)
            radio.submit(entry, listOf("One", "Two"))
            val callbacks = platform.lastSentMultipartTextMessageParams.deliveryIntents
            if (enabled) assertEquals(2, callbacks.size) else assertNull(callbacks)
        }
    }

    @Test fun twoActiveSubscriptionsWithoutDefaultRequireAnExplicitChoice() {
        val application = app as Application
        shadowOf(application).grantPermissions(Manifest.permission.SEND_SMS, Manifest.permission.READ_PHONE_STATE)
        val manager = shadowOf(application.getSystemService(SubscriptionManager::class.java))
        fun subscription(id: Int, slot: Int) = ShadowSubscriptionManager.SubscriptionInfoBuilder.newBuilder()
            .setId(id).setSimSlotIndex(slot).setDisplayName("Test SIM").buildSubscriptionInfo()
        manager.setActiveSubscriptionInfos(subscription(7, 0), subscription(9, 1))
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
        val writer = SmsWriter(application)
        try {
            writer.refreshAccess()
            val entry = ComposeEntry("fixture", "5550101", "Hello", -1, 0, null, SendStatus.DRAFT)
            assertNull(writer.selectedSim(entry))
            assertEquals(9, writer.selectedSim(entry.copy(sim = 9))?.id)
            manager.setActiveSubscriptionInfos(subscription(7, 0))
            writer.refreshAccess()
            assertNull(writer.selectedSim(entry.copy(sim = 9)))
        } finally { writer.close() }
    }

    @Test fun coldStartRearmsEachEligibleAuthorizationOnceAndKeepsLongOverdueTextForReview() {
        fun restore() {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.window.decorView.viewTreeObserver.dispatchOnPreDraw() }
                shadowOf(Looper.getMainLooper()).idle()
                transportIo.submit {}.get(5, TimeUnit.SECONDS)
            }
        }
        shadowOf(app as Application).grantPermissions(Manifest.permission.SEND_SMS)
        shadowOf(app as Application).denyPermissions(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_SMS)
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(7)
        val platformRadio = shadowOf(app.getSystemService(SmsManager::class.java).createForSubscriptionId(7))
        assertTrue(DeviceRadio(app).available(7))
        assertFalse(app.getDatabasePath(OUTBOX_DATABASE).exists())
        restore()
        assertFalse(app.getDatabasePath(OUTBOX_DATABASE).exists())
        val now = System.currentTimeMillis()
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        SmsOutbox(app).use { store ->
            val future = store.newDraft("5550101", "Future", 7)
            val delayed = store.newDraft("5550100", "Brief deferral", 7)
            val overdue = store.newDraft("5550102", "Missed time", 9)
            val tooLate = now - SCHEDULE_GRACE_MS - 1000
            val claimed = store.newDraft("5550103", "Already attempted", 7)
            assertTrue(store.schedule(future, now + 60_000))
            assertTrue(store.schedule(delayed, now - 30_000))
            assertTrue(store.schedule(overdue, tooLate))
            assertEquals(listOf(claimed), store.claimRecipients(claimed, listOf(claimed.recipient), 1, 0L))
            assertTrue(alarms.scheduledAlarms.isEmpty())
            restore()
            val operations = alarms.scheduledAlarms.map { it.operation }.toSet()
            assertEquals(2, operations.size)
            // Normal process recreation while Android is deferring the still-armed, recently due SMS.
            restore()
            assertEquals(operations, alarms.scheduledAlarms.map { it.operation }.toSet())
            assertEquals(setOf(future.id to now + 60_000, delayed.id to now - 30_000), store.scheduled().toSet())
            assertNull(platformRadio.lastSentTextMessageParams)
            assertNull(platformRadio.lastSentMultipartTextMessageParams)
            assertEquals(SendStatus.SCHEDULE_BLOCKED, store.read(overdue.id)?.status)
            assertEquals("Missed time", store.read(overdue.id)?.body)
            val radio = FakeRadio().apply { sims = setOf(7, 9) }
            sendScheduled(store, radio, overdue.id, tooLate, now)
            assertEquals(SendStatus.UNCONFIRMED, store.read(claimed.id)?.status)
            assertEquals(1, store.recent().size)
            assertTrue(radio.submissions.isEmpty())
            repeat(2) { sendScheduled(store, radio, delayed.id, now - 30_000, now) }
            assertEquals(1, radio.submissions.size)
            val missedDelivery = store.newDraft("5550104", "Long delayed alarm", 7)
            assertTrue(store.schedule(missedDelivery, tooLate))
            sendScheduled(store, radio, missedDelivery.id, tooLate, now)
            assertEquals(SendStatus.SCHEDULE_BLOCKED, store.read(missedDelivery.id)?.status)
            assertEquals(1, radio.submissions.size)
        }
    }

    @Test fun replyScopeRetainsTheCurrentDraftAndOnlyMatchingScheduleRows() {
        val address = "5550101"
        val now = System.currentTimeMillis()
        lateinit var ordinary: ComposeEntry
        lateinit var scheduled: ComposeEntry
        lateinit var review: ComposeEntry
        lateinit var other: ComposeEntry
        SmsOutbox(app).use { store ->
            ordinary = store.newDraft(address, "Draft for this reply", 7)
            scheduled = store.newDraft(address, "Later", 7).also { assertTrue(store.schedule(it, now + 60_000)) }
            review = store.newDraft(address, "Needs review", 7).also {
                assertTrue(store.schedule(it, now - 60_000))
                assertTrue(store.unschedule(it.id, now - 60_000, blocked = true))
            }
            other = store.newDraft("5550102", "Another schedule", 7).also { assertTrue(store.schedule(it, now + 120_000)) }
            repeat(100) { store.newDraft("5550102", "Other draft $it", 7) }
            repeat(10) { index ->
                val attempt = store.newDraft("5550102", "Send $index", 7)
                assertEquals(listOf(attempt), store.claimRecipients(attempt, listOf(attempt.recipient), 2, 0L))
                store.recordSent(attempt.id, 0, Activity.RESULT_OK)
                store.recordSent(attempt.id, 1, SmsManager.RESULT_ERROR_GENERIC_FAILURE)
            }
            assertEquals((9 downTo 2).map { "Send $it" }, store.recent().map { it.body })
            assertTrue(store.recent().all { it.status == SendStatus.INCOMPLETE })
        }

        fun drainWriter() {
            transportIo.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
        }
        val reply = SmsWriter(app, replyTo = address)
        val composer = SmsWriter(app)
        try {
            reply.open(address, "", null)
            composer.open("", "", null)
            drainWriter()
            assertEquals(ordinary.id, reply.entry?.id)
            assertEquals(listOf(review.id, scheduled.id), reply.saved.map { it.id })
            assertTrue(reply.recent.isEmpty())
            assertTrue(composer.saved.isEmpty())
            assertTrue(composer.recent.isEmpty())
            composer.toggleHistory()
            drainWriter()
            assertFalse(composer.loadingHistory)
            assertTrue(composer.saved.any { it.id == other.id })
            assertEquals(8, composer.recent.size)
            assertEquals(listOf(review.id, scheduled.id), reply.saved.map { it.id })
        } finally {
            reply.close()
            composer.close()
            drainWriter()
        }
    }

    @Test fun defaultSubscriptionSupportsNonDefaultSchedulingWithoutPhoneOrReadSmsAccess() {
        val application = app as Application
        shadowOf(application).grantPermissions(Manifest.permission.SEND_SMS)
        shadowOf(application).denyPermissions(Manifest.permission.READ_SMS, Manifest.permission.READ_PHONE_STATE)
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(7)
        assertEquals(listOf(7), application.activeSims().map { it.id })
        val alarm = shadowOf(application.getSystemService(AlarmManager::class.java))
        SmsOutbox(app).use { store ->
            val draft = store.newDraft("5550101", "At noon", 7)
            val due = System.currentTimeMillis() + 60_000
            assertTrue(scheduleSms(application, store, draft, due))
            val scheduled = checkNotNull(store.read(draft.id))
            assertEquals(due, scheduled.due)
            assertEquals(1, alarm.scheduledAlarms.size)
            cancelScheduledSms(application, store, scheduled)
            assertTrue(alarm.scheduledAlarms.isEmpty())
            assertEquals(SendStatus.DRAFT, store.read(draft.id)?.status)
            shadowOf(application).denyPermissions(Manifest.permission.SEND_SMS)
            assertFalse(scheduleSms(application, store, draft, due))
            assertTrue(alarm.scheduledAlarms.isEmpty())
        }
    }

    @Test fun scheduledAuthorizationSurvivesReopenAndIsConsumedExactlyOnce() {
        val radio = FakeRadio().apply { owns = false }
        val draft = SmsOutbox(app).use { store ->
            store.newDraft("5550101", "Send later", 7).also { assertTrue(store.schedule(it, 500L)) }
        }
        SmsOutbox(app).use { store ->
            assertEquals(listOf(draft.id to 500L), store.scheduled())
            sendScheduled(store, radio, draft.id, 500L, 499L)
            assertTrue(radio.submissions.isEmpty())
            sendOnce(store, radio, draft) // A stale editor must not bypass scheduling.
            assertTrue(radio.submissions.isEmpty())
            repeat(2) { sendScheduled(store, radio, draft.id, 500L, 600L) }
            assertEquals(1, radio.submissions.size)
            assertEquals(SendStatus.UNCONFIRMED, store.read(draft.id)?.status)
            assertTrue(store.scheduled().isEmpty())
        }
    }

    @Test fun cancelledOrBlockedSchedulesNeverSwitchSubscriptionsOrRetry() {
        val radio = FakeRadio()
        SmsOutbox(app).use { store ->
            val draft = store.newDraft("5550101", "Send later", 7)
            assertTrue(store.schedule(draft, 500L))
            assertTrue(store.unschedule(draft.id, 500L, blocked = false))
            assertTrue(store.schedule(draft, 700L))
            sendScheduled(store, radio, draft.id, 500L, 900L)
            assertEquals(SendStatus.SCHEDULED, store.read(draft.id)?.status)
            radio.sims = setOf(8)
            sendScheduled(store, radio, draft.id, 700L, 900L)
            assertEquals(SendStatus.SCHEDULE_BLOCKED, store.read(draft.id)?.status)
            assertEquals("Send later", store.read(draft.id)?.body)
            radio.sims = setOf(7)
            sendScheduled(store, radio, draft.id, 700L, 910L)
            assertTrue(radio.submissions.isEmpty())
        }
    }

    @Test fun nonDefaultSmsHasOneSubmissionAndLeavesProviderPersistenceToAndroid() {
        val radio = FakeRadio().apply { owns = false }
        SmsOutbox(app).use { store ->
            val draft = store.newDraft("5550101", "Two parts", 7)
            repeat(2) { assertNull(sendOnce(store, radio, draft)) }
            assertEquals(0, radio.inserted)
            assertEquals(1, radio.submissions.size)
            assertNull(store.read(draft.id)?.providerId)
            store.recordSent(draft.id, 1, Activity.RESULT_OK)
            assertEquals("Two parts", store.read(draft.id)?.body)
            store.recordSent(draft.id, 0, Activity.RESULT_OK)
            assertEquals(SendStatus.SENT, store.read(draft.id)?.status)
            assertEquals("", store.read(draft.id)?.body)
            assertTrue(store.pendingMirrors().isEmpty())
        }
    }

    @Test fun roleLossBeforeDispatchPreservesOneProviderRowAndStopsSubmission() {
        val radio = FakeRadio().apply { loseRoleAfterInsert = true }
        SmsOutbox(app).use { store ->
            val draft = store.newDraft("5550101", "Hello", 7)
            assertNull(sendOnce(store, radio, draft))
            assertEquals(1, radio.inserted)
            assertTrue(radio.submissions.isEmpty())
            assertEquals(SendStatus.FAILED, store.read(draft.id)?.status)
        }
    }

    @Test
    fun resultWaitsForTheSmsRoleBeforeUpdatingTheProvider() {
        val context = app
        // The real sender and startup reconciliation run on this executor.
        transportIo.submit {
            val roles = shadowOf(context.getSystemService(RoleManager::class.java))
            roles.addHeldRole(RoleManager.ROLE_SMS)
            val resolver = shadowOf(context.contentResolver)
            SmsOutbox(context).use { store ->
                val radio = FakeRadio().apply { parts = listOf("One") }
                val draft = store.newDraft("+15550101", "One", 7)
                assertNull(sendOnce(store, radio, draft))
                roles.removeHeldRole(RoleManager.ROLE_SMS)
                ShadowTelephony.ShadowSms.setDefaultSmsPackage(context.packageName)
                store.recordSent(draft.id, 0, Activity.RESULT_OK)
                mirrorResult(context, store, draft.id)
                assertTrue(resolver.updateStatements.isEmpty())
                assertEquals(listOf(draft.id), store.pendingMirrors())
                roles.addHeldRole(RoleManager.ROLE_SMS)
                mirrorResult(context, store, draft.id)
                assertEquals(1, resolver.updateStatements.size)
                assertTrue(store.pendingMirrors().isEmpty())
                assertEquals(1, radio.submissions.size)
            }
        }.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun ambiguousRadioSubmissionStaysUnknownAfterReopeningAndNeverAutoRetries() {
        val radio = FakeRadio().apply { throwsOnSubmit = true }
        val draft = SmsOutbox(app).use {
            val entry = it.newDraft("5550102", "Hi", 7)
            assertNull(sendOnce(it, radio, entry))
            entry
        }
        SmsOutbox(app).use {
            assertEquals(SendStatus.UNCONFIRMED, it.read(draft.id)?.status)
            assertNull(sendOnce(it, radio, draft))
            assertEquals(1, radio.submissions.size)
            assertEquals(listOf(SendStatus.UNCONFIRMED), radio.notSent)
            it.recordSent(draft.id, 0, Activity.RESULT_OK)
            it.recordSent(draft.id, 1, 1)
            assertEquals(SendStatus.INCOMPLETE, it.read(draft.id)?.status)
        }
    }

    @Test
    fun invalidRecipientAndUnavailableSimPreserveDraftAndSimLossPreventsSending() {
        val radio = FakeRadio()
        SmsOutbox(app).use {
            val draft = it.newDraft("BANK-ID", "Hello", 7)
            assertNotNull(sendOnce(it, radio, draft))
            assertNotNull(sendOnce(it, radio, draft.copy(recipient = "123;BAD")))
            assertNotNull(sendOnce(it, radio, draft.copy(recipient = "123", body = "Edited just before send", sim = 8)))
            assertEquals("Edited just before send", it.read(draft.id)?.body)
            assertEquals(0, radio.inserted)
            assertEquals(SendStatus.DRAFT, it.read(draft.id)?.status)
            radio.removeSimAfterInsert = true
            assertNull(sendOnce(it, radio, draft.copy(recipient = "123")))
            assertEquals(SendStatus.FAILED, it.read(draft.id)?.status)
            assertTrue(radio.submissions.isEmpty())
        }
    }

    private fun unsentTitles(): List<String?> = transportIo.submit<List<String?>> {
        app.getSystemService(NotificationManager::class.java).activeNotifications
            .map { it.notification.extras.getString(Notification.EXTRA_TITLE) }
    }.get(5, TimeUnit.SECONDS)

    // Robolectric doesn't deliver explicit broadcasts to receivers declared in the manifest.
    private fun deliver(receiver: BroadcastReceiver, uri: String, action: String? = null, result: Int = Activity.RESULT_OK) {
        val data = Uri.parse(uri)
        val filter = IntentFilter().apply { addDataScheme(data.scheme); action?.let(::addAction) }
        app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        try {
            PendingIntent.getBroadcast(app, 0, Intent(app, receiver.javaClass).setAction(action).setData(data),
                PendingIntent.FLAG_IMMUTABLE).send(app, result, null)
            shadowOf(Looper.getMainLooper()).idle()
            transportIo.submit {}.get(5, TimeUnit.SECONDS)
        } finally { app.unregisterReceiver(receiver) }
    }

    @Test fun aFailedSendAlertsOnceEveryPartHasReportedAndOpensThatAttempt() {
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val draft = SmsOutbox(app).use { store ->
            store.newDraft("5550101", "Two parts", 7).also { sendOnce(store, FakeRadio(), it) }
        }
        fun report(part: Int, result: Int) = deliver(SmsStatusReceiver(),
            "folio-sms://sent/${draft.id}/$part", result = result)
        report(0, Activity.RESULT_OK)
        assertTrue(unsentTitles().isEmpty())
        report(1, SmsManager.RESULT_ERROR_NO_SERVICE)
        assertEquals(listOf(SendStatus.INCOMPLETE.label), unsentTitles())
        val notice = app.getSystemService(NotificationManager::class.java).activeNotifications.single().notification
        assertEquals(draft.id, shadowOf(notice.contentIntent).savedIntent.getStringExtra(EXTRA_DRAFT_ID))
        assertFalse(notice.extras.toString().contains("5550101"))

        app.getSystemService(NotificationManager::class.java).cancelAll()
        report(1, SmsManager.RESULT_ERROR_NO_SERVICE)
        assertTrue("A repeated result must not bring back a dismissed alert", unsentTitles().isEmpty())
    }

    @Test fun turningOffSmsNotificationsAlsoTurnsOffUnsentAlerts() {
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationPrivacy(app).setSilent(true)
        val draft = SmsOutbox(app).use { store ->
            store.newDraft("5550101", "Hi", 7).also { sendOnce(store, FakeRadio().apply { parts = listOf("Hi") }, it) }
        }
        deliver(SmsStatusReceiver(), "folio-sms://sent/${draft.id}/0", result = SmsManager.RESULT_ERROR_NO_SERVICE)
        assertTrue(unsentTitles().isEmpty())
        SmsOutbox(app).use { assertEquals(SendStatus.FAILED, it.read(draft.id)?.status) }
    }

    /** Taps Send, then leaves the screen before the send starts. */
    private fun sendAndLeave(beforeSend: () -> Unit): String {
        val application = app as Application
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.SEND_SMS)
        shadowOf(application).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(7)
        val writer = SmsWriter(app)
        writer.open("5550101", "Running late", null)
        transportIo.submit {}.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
        val draft = checkNotNull(writer.entry)
        // The tap passes its own checks first. The queue then runs beforeSend and the send.
        val tapped = CountDownLatch(1)
        transportIo.execute { tapped.await(5, TimeUnit.SECONDS); beforeSend() }
        writer.submit(draft, 7)
        writer.close()
        tapped.countDown()
        transportIo.submit {}.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
        return draft.id
    }

    @Test fun aSendThatFailsBeforeTheModemAlertsAfterLeavingTheScreen() {
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        roles.addHeldRole(RoleManager.ROLE_SMS)
        // This provider rejects the outbox row.
        SyntheticSmsProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            val id = sendAndLeave {}
            SmsOutbox(app).use { assertEquals(SendStatus.FAILED, it.read(id)?.status) }
            assertEquals(listOf(SendStatus.FAILED.label), unsentTitles())
        }
    }

    @Test fun aDraftHeldAfterTheTapAlertsAndASuccessfulRetryClearsIt() {
        val id = sendAndLeave { shadowOf(app as Application).denyPermissions(Manifest.permission.SEND_SMS) }
        assertEquals(listOf("Message not sent"), unsentTitles())
        SmsOutbox(app).use { store ->
            val draft = checkNotNull(store.read(id))
            assertEquals(SendStatus.DRAFT, draft.status)
            assertNull(sendOnce(store, FakeRadio().apply { parts = listOf("Running late") }, draft.copy(sim = 7)))
        }
        deliver(SmsStatusReceiver(), "folio-sms://sent/$id/0")
        assertTrue(unsentTitles().isEmpty())
    }

    @Test fun aGroupSendHasOneAlertThatOpensTheWholeGroupUntilEveryoneIsSent() {
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val group = SmsOutbox(app).use { store ->
            val draft = store.newDraft("5550101;5550102;5550103", "Hi", 7)
            sendOnce(store, FakeRadio().apply { parts = listOf("Hi") }, draft)
            store.batch(draft.id)
        }
        fun report(index: Int, result: Int) = deliver(SmsStatusReceiver(), "folio-sms://sent/${group[index].id}/0", result = result)
        report(1, SmsManager.RESULT_ERROR_NO_SERVICE)
        report(2, SmsManager.RESULT_ERROR_NO_SERVICE)
        report(0, Activity.RESULT_OK)
        assertEquals("One person's success must not hide another's failure", listOf(SendStatus.FAILED.label), unsentTitles())
        val notice = app.getSystemService(NotificationManager::class.java).activeNotifications.single().notification
        assertEquals(group.first().id, shadowOf(notice.contentIntent).savedIntent.getStringExtra(EXTRA_DRAFT_ID))
    }

    @Test fun startingAgainFromAFailedMessageClearsItsAlert() {
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val failed = SmsOutbox(app).use { store ->
            store.newDraft("5550101", "Hi", 7).also { sendOnce(store, FakeRadio().apply { parts = listOf("Hi") }, it) }
        }
        deliver(SmsStatusReceiver(), "folio-sms://sent/${failed.id}/0", result = SmsManager.RESULT_ERROR_NO_SERVICE)
        assertEquals(1, unsentTitles().size)
        fun drain() { transportIo.submit {}.get(5, TimeUnit.SECONDS); shadowOf(Looper.getMainLooper()).idle() }
        val writer = SmsWriter(app)
        try {
            writer.open("", "", failed.id)
            drain()
            assertEquals("Looking at the message is not enough", 1, unsentTitles().size)
            writer.newDraft("5550101", "Hi", 7)
            drain()
            assertTrue(unsentTitles().isEmpty())
        } finally { writer.close(); drain() }
    }

    @Test fun schedulingAHeldDraftClearsItsAlert() {
        val id = sendAndLeave { shadowOf(app as Application).denyPermissions(Manifest.permission.SEND_SMS) }
        assertEquals(listOf("Message not sent"), unsentTitles())
        shadowOf(app as Application).grantPermissions(Manifest.permission.SEND_SMS)
        SmsOutbox(app).use { store ->
            assertTrue(scheduleSms(app, store, checkNotNull(store.read(id)).copy(sim = 7), System.currentTimeMillis() + 60_000))
        }
        assertTrue(unsentTitles().isEmpty())
    }

    @Test fun aStorageFailureDuringAScheduledSendAlerts() {
        val radio = FakeRadio()
        SmsOutbox(app).use { store ->
            val draft = store.newDraft("5550101", "Later", 7)
            assertTrue(store.schedule(draft, 500L))
            store.writableDatabase.execSQL("DROP TABLE segment")
            store.writableDatabase.execSQL("CREATE TABLE segment (attempt TEXT, sent INTEGER, delivered INTEGER)")
            assertThrows(RuntimeException::class.java) { sendScheduled(store, radio, draft.id, 500L, 900L) }
        }
        assertEquals(listOf(SendStatus.UNCONFIRMED), radio.notSent)
    }

    @Test fun aSendWithoutAResultAfterARestartAlertsOnceAndALateResultWins() {
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val (old, recent) = SmsOutbox(app).use { store ->
            List(2) { store.newDraft("5550101", "Hi $it", 7).also { draft -> sendOnce(store, FakeRadio().apply { parts = listOf("Hi") }, draft) } }
                .also { store.writableDatabase.execSQL("UPDATE attempt SET started=started-? WHERE id=?",
                    arrayOf<Any>(2 * SCHEDULE_GRACE_MS, it.first().id)) }
        }
        // Robolectric starts with a small uptime, so only the first send is older than the limit.
        android.os.SystemClock.setCurrentTimeMillis(System.currentTimeMillis())
        restoreScheduledSms(app)
        assertEquals(listOf(SendStatus.UNCONFIRMED.label), unsentTitles())
        SmsOutbox(app).use { store ->
            assertTrue(checkNotNull(store.read(old.id)).lost)
            assertEquals(1, listOf(old, recent).count { checkNotNull(store.read(it.id)).lost })
        }
        app.getSystemService(NotificationManager::class.java).cancelAll()
        restoreScheduledSms(app)
        assertTrue("The next start must not alert again", unsentTitles().isEmpty())
        deliver(SmsStatusReceiver(), "folio-sms://sent/${old.id}/0")
        SmsOutbox(app).use { assertEquals(SendStatus.SENT, it.read(old.id)?.status) }
    }

    @Test fun aStorageFailureAfterTheTapAlertsThatTheStatusIsUnknown() {
        sendAndLeave { SmsOutbox(app).use { it.writableDatabase.execSQL("DROP TABLE attempt") } }
        assertEquals(listOf(SendStatus.UNCONFIRMED.label), unsentTitles())
    }

    @Test fun aSuccessfulSendDoesNotAlert() {
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val draft = SmsOutbox(app).use { store ->
            store.newDraft("5550101", "Hi", 7).also { sendOnce(store, FakeRadio().apply { parts = listOf("Hi") }, it) }
        }
        deliver(SmsStatusReceiver(), "folio-sms://sent/${draft.id}/0")
        assertTrue(unsentTitles().isEmpty())
        SmsOutbox(app).use { assertEquals(SendStatus.SENT, it.read(draft.id)?.status) }
    }

    @Test fun missedAndBlockedSchedulesAlertAfterRestartOrAlarm() {
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val now = System.currentTimeMillis()
        val (late, blocked, future) = SmsOutbox(app).use { store ->
            listOf(now - 2 * SCHEDULE_GRACE_MS, now - 1000, now + 600_000).map { due ->
                store.newDraft("5550101", "Later", 7).also { assertTrue(store.schedule(it, due)) } to due
            }
        }
        restoreScheduledSms(app)
        assertEquals(listOf(SendStatus.SCHEDULE_BLOCKED.label), unsentTitles())
        // No SEND_SMS permission, so this alarm cannot use the radio.
        deliver(ScheduledSmsReceiver(), "folio-schedule://sms/${blocked.first.id}/${blocked.second}",
            "dev.bytebaker.folio.SCHEDULED_SMS")
        assertEquals(2, unsentTitles().size)
        app.getSystemService(NotificationManager::class.java).cancel(blocked.first.id, COMPOSER_NOTICE)
        deliver(ScheduledSmsReceiver(), "folio-schedule://sms/${blocked.first.id}/${blocked.second}",
            "dev.bytebaker.folio.SCHEDULED_SMS")
        assertEquals("A repeated alarm must not bring back a dismissed alert", 1, unsentTitles().size)
        SmsOutbox(app).use { store ->
            for (item in listOf(late, blocked)) assertEquals(SendStatus.SCHEDULE_BLOCKED, store.read(item.first.id)?.status)
            assertEquals(listOf(future.first.id to future.second), store.scheduled())
            // Reviewing a held message inside the app also clears its alert.
            cancelScheduledSms(app, store, checkNotNull(store.read(late.first.id)))
        }
        assertTrue(unsentTitles().isEmpty())
    }
}
