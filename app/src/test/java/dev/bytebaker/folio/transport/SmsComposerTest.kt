package dev.bytebaker.folio.transport

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.DialogInterface
import android.content.Intent
import android.content.ComponentName
import android.content.IntentFilter
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.PhoneLookup
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import dev.bytebaker.folio.ContactProvider
import dev.bytebaker.folio.MessagingActions
import dev.bytebaker.folio.Person
import dev.bytebaker.folio.smsBodySha256
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.fakes.BaseCursor
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowSubscriptionManager
import java.util.Calendar
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmsComposerTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test fun namesTheSelectedSimAndListsItsSlotInThePicker() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        val subscriptions = shadowOf(app.getSystemService(SubscriptionManager::class.java))
        fun subscription(id: Int, slot: Int, name: String, carrier: String) =
            ShadowSubscriptionManager.SubscriptionInfoBuilder.newBuilder().setId(id).setSimSlotIndex(slot)
                .setDisplayName(name).setCarrierName(carrier).buildSubscriptionInfo()
        subscriptions.setActiveSubscriptionInfos(subscription(7, 0, "SIM 1", "Jio"), subscription(9, 1, "Work", "Airtel"))
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(7)
        val start = Intent(app, SmsComposeActivity::class.java).setData(Uri.parse("smsto:5550101"))
            .putExtra("sms_body", "SIM label fixture")
        ActivityScenario.launch<SmsComposeActivity>(start).use { scenario ->
            ui.waitUntil(10_000) { ui.onAllNodesWithText("Jio").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Jio").performClick()
            ui.onNodeWithText("Jio | SIM 1").assertIsDisplayed()
            ui.onNodeWithText("Work | SIM 2").performClick()
            ui.onNodeWithText("Work").assertIsDisplayed()
            scenario.moveToState(Lifecycle.State.STARTED)
            transportIo.submit {}.get(5, TimeUnit.SECONDS)
            SmsOutbox(app).use { assertEquals(9, it.drafts().single().sim) }
        }
    }

    @Test fun editorRestoresDraftAndPermissionGrantNeverSubmitsIt() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS)
        val start = Intent(app, SmsComposeActivity::class.java).setData(Uri.parse("smsto:+15550103"))
        ActivityScenario.launch<SmsComposeActivity>(start).use { scenario ->
            ui.waitUntil(10_000) { ui.onAllNodesWithText("+15550103").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("Send SMS").assertDoesNotExist()
            ui.onNodeWithText("Message...").performClick()
            ui.onNodeWithText("Message...").performTextInput("Draft after rotation")
            ui.onNodeWithContentDescription("Send SMS").performClick()
            scenario.onActivity {
                val pending = shadowOf(it).lastRequestedPermission
                assertArrayEquals(arrayOf(Manifest.permission.SEND_SMS), pending.requestedPermissions)
                shadowOf(app).grantPermissions(Manifest.permission.SEND_SMS)
                it.activityResultRegistry.dispatchResult(pending.requestCode, true)
            }
            scenario.recreate()
            ui.waitUntil(10_000) { ui.onAllNodesWithText("Draft after rotation").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("+15550103").assertIsDisplayed()
            SmsOutbox(app).use { assertTrue(it.recent().isEmpty()) }
        }
        ActivityScenario.launch<SmsComposeActivity>(Intent(app, SmsComposeActivity::class.java)).use {
            ui.waitUntil(10_000) { ui.onAllNodesWithText("Message...").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("Send SMS").assertDoesNotExist()
            ui.onNodeWithText("Draft after rotation").assertDoesNotExist()
            ui.onNodeWithContentDescription("Drafts and recent sends").performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithText("+15550103 · Draft after rotation").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("+15550103 · Draft after rotation").assertIsDisplayed()
        }
    }
    @Test fun recipientSuggestionsBelongToTheCurrentQueryAndPermission() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        fun suggestion(query: String, name: String, number: String) {
            val uri = Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, query).buildUpon()
                .appendQueryParameter(ContactsContract.LIMIT_PARAM_KEY, "10").build()
            shadowOf(app.contentResolver).setCursor(uri, object : BaseCursor() {
                var row = -1
                override fun moveToNext() = ++row == 0
                override fun getString(column: Int) = if (column == 0) name else number
                override fun close() = Unit
            })
        }
        suggestion("Al", "Alpha example", "5550101")
        suggestion("Bo", "Bob example", "5550102")
        ActivityScenario.launch<SmsComposeActivity>(Intent(app, SmsComposeActivity::class.java)).use { scenario ->
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Schedule SMS").fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(hasSetTextAction()).performTextReplacement("Al")
            ui.waitUntil(10_000) { ui.onAllNodesWithText("Alpha example").fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(hasSetTextAction()).performTextReplacement("Bo")
            ui.onNodeWithText("Alpha example").assertDoesNotExist()
            ui.waitUntil(10_000) { ui.onAllNodesWithText("Bob example").fetchSemanticsNodes().isNotEmpty() }
            scenario.moveToState(Lifecycle.State.STARTED)
            shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
            scenario.moveToState(Lifecycle.State.RESUMED)
            ui.onNodeWithText("Bob example").assertDoesNotExist()
            ui.onNodeWithText("Search contacts").assertIsDisplayed()
            ui.onNode(hasSetTextAction()).performTextReplacement("9876")
            ui.onNodeWithText("Search contacts").assertIsDisplayed()
        }
    }

    @Test fun typingALocalNumberSuggestsAndShowsTheSavedNameWithoutChangingTheDestination() {
        val number = "9876543210"
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        shadowOf(app.getSystemService(TelephonyManager::class.java)).setSimCountryIso("in")
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, ContactProvider().apply {
            people = listOf(
                Person(1, "Mira Rao", "+91 98765 43210", "+91$number"),
                Person(2, "Different country", "+44 98765 43210", "+44$number"),
            )
            matches = { uri, person ->
                when {
                    uri == Phone.CONTENT_URI -> true
                    uri.pathSegments.first() == PhoneLookup.CONTENT_FILTER_URI.lastPathSegment ->
                        uri.lastPathSegment == number
                    else -> person.normalized?.startsWith(uri.lastPathSegment.orEmpty()) == true
                }
            }
        })
        ActivityScenario.launch<SmsComposeActivity>(Intent(app, SmsComposeActivity::class.java)).use { scenario ->
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Schedule SMS").fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(hasSetTextAction()).performTextReplacement("9876")
            ui.waitUntil(5_000) { ui.onAllNodesWithText("Mira Rao").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Different country").assertDoesNotExist()

            ui.onNode(hasSetTextAction()).performTextReplacement(number)
            ui.onRoot().performTouchInput { click(center) }
            ui.waitUntil(5_000) { ui.onAllNodesWithText("Mira Rao").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("To:").performClick()
            ui.onNodeWithText("Mira Rao").assertIsDisplayed()
            ui.onNode(hasSetTextAction() and isFocused()).performTextReplacement("5550108")
            ui.onRoot().performTouchInput { click(center) }
            ui.onNodeWithText("5550108").assertIsDisplayed()
            ui.onNodeWithText("Mira Rao").assertIsDisplayed()
            ui.onNodeWithContentDescription("Remove 5550108").performClick()
            ui.onNodeWithText("5550108").assertDoesNotExist()
            ui.onNodeWithText("Mira Rao").performClick()
            ui.onNode(hasSetTextAction() and isFocused()).assertTextContains(number)
            ui.onNodeWithText("Message...").performClick()
            ui.onNode(hasSetTextAction() and isFocused()).performTextInput("Draft only")

            scenario.moveToState(Lifecycle.State.STARTED)
            transportIo.submit {}.get(5, TimeUnit.SECONDS)
            SmsOutbox(app).use { assertEquals(number, it.drafts().single().recipient) }
        }
    }

    @Test fun pickingARecipientAndAttachingContactTextOnlyEditTheDraft() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.SEND_SMS)
        ActivityScenario.launch<SmsComposeActivity>(Intent(app, SmsComposeActivity::class.java)).use { scenario ->
            fun pick(action: String, name: String, number: String) {
                val uri = Uri.parse("content://fixture.contacts/phone/$number")
                shadowOf(app.contentResolver).setCursor(uri, object : BaseCursor() {
                    var row = -1
                    override fun moveToNext() = ++row == 0
                    override fun getString(column: Int) = if (column == 0) name else number
                    override fun close() = Unit
                })
                ui.onNodeWithContentDescription(action).performClick()
                scenario.onActivity { editor ->
                    val request = checkNotNull(shadowOf(editor).nextStartedActivityForResult)
                    assertEquals(Intent.ACTION_PICK, request.intent.action)
                    editor.activityResultRegistry.dispatchResult(request.requestCode, android.app.Activity.RESULT_OK, Intent().setData(uri))
                }
            }
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Schedule SMS").fetchSemanticsNodes().isNotEmpty() }
            pick("Choose contact", "Example recipient", "5550101")
            ui.waitUntil(10_000) { ui.onAllNodesWithText("Example recipient").fetchSemanticsNodes().isNotEmpty() }
            pick("Attach contact as text", "Example colleague", "5550102")
            ui.waitUntil(10_000) { ui.onAllNodesWithText("Example colleague\n5550102").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Example recipient").assertIsDisplayed()
            SmsOutbox(app).use { assertTrue(it.recent().isEmpty()) }
        }
    }

    @Test fun multiplePillsSurviveRotationAndSendToSeparateNumbers() {
        shadowOf(app).grantPermissions(Manifest.permission.SEND_SMS)
        shadowOf(app).denyPermissions(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_SMS)
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(7)
        val open = Intent(app, SmsComposeActivity::class.java).setData(Uri.parse("smsto:5550101"))
            .putExtra("sms_body", "Two simulated recipients")
        ActivityScenario.launch<SmsComposeActivity>(open).use { scenario ->
            ui.waitUntil(10_000) { ui.onAllNodesWithText("5550101").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("To:").performClick()
            ui.onNode(hasSetTextAction() and isFocused()).performTextInput("5550102")
            ui.onRoot().performTouchInput { click(center) }
            ui.onNodeWithContentDescription("Remove 5550102").assertIsDisplayed()
            ui.onNodeWithContentDescription("Remove 5550101").assertIsDisplayed()
            scenario.recreate()
            ui.waitUntil(10_000) { ui.onAllNodesWithText("5550102").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("5550101").assertIsDisplayed()
            ui.onNodeWithText("Separate SMS to 2 recipients").assertIsDisplayed()
            ui.onNodeWithContentDescription("Send SMS").performClick()
            SmsOutbox(app).use { store ->
                ui.waitUntil(10_000) { store.recent().size == 2 }
                val sent = store.recent()
                assertEquals(setOf("5550101", "5550102"), sent.map { it.recipient }.toSet())
                assertTrue(sent.all { it.body == "Two simulated recipients" && it.sim == 7 })
                store.recordSent(sent.last().id, 0, android.app.Activity.RESULT_OK)
                store.recordSent(sent.first().id, 0, android.app.Activity.RESULT_CANCELED)
                statusRevision.value++
                ui.waitUntil(10_000) { ui.onAllNodesWithText("5550102 · Send failed").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText("5550101 · Sent").assertIsDisplayed()
                ui.onNodeWithContentDescription("Send SMS").assertDoesNotExist()
            }
        }
    }

    @Test fun nonDefaultExplicitSendReturnsOnlyAfterPlatformConfirmation() {
        shadowOf(app).grantPermissions(Manifest.permission.SEND_SMS)
        shadowOf(app).denyPermissions(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_SMS)
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(7)
        val text = "Message through a simulated radio"
        val open = Intent(app, SmsComposeActivity::class.java).setData(Uri.parse("smsto:5550101")).putExtra("sms_body", text)
        ActivityScenario.launch<SmsComposeActivity>(open).use { scenario ->
            lateinit var editor: SmsComposeActivity
            scenario.onActivity { editor = it; shadowOf(it).setCallingPackage(app.packageName) }
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Send SMS").fetchSemanticsNodes().isNotEmpty() }
            SmsOutbox(app).use { store ->
                assertTrue(store.recent().isEmpty())
                ui.onNodeWithContentDescription("Send SMS").performClick()
                ui.waitUntil(10_000) { ui.onAllNodesWithText(SendStatus.UNCONFIRMED.label).fetchSemanticsNodes().isNotEmpty() }
                val attempt = store.recent().single()
                assertEquals(7, attempt.sim)
                assertNull(attempt.providerId)
                assertFalse(editor.isFinishing)
                val sent = Intent(app, SmsStatusReceiver::class.java).setData(Uri.parse("folio-sms://sent/${attempt.id}/0"))
                val callback = checkNotNull(PendingIntent.getBroadcast(app, 0, sent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE))
                assertFalse(app.packageManager.getReceiverInfo(ComponentName(app, SmsStatusReceiver::class.java), 0).exported)
                // Robolectric dispatches PendingIntents among registered receiver instances. Supply the
                // same receiver Android would instantiate from the explicit, private manifest component.
                val receiver = SmsStatusReceiver()
                app.registerReceiver(receiver, IntentFilter().apply { addDataScheme("folio-sms") }, Context.RECEIVER_NOT_EXPORTED)
                try {
                    callback.send(app, android.app.Activity.RESULT_OK, null)
                    shadowOf(Looper.getMainLooper()).idle()
                    transportIo.submit {}.get(5, TimeUnit.SECONDS)
                    assertEquals("The radio callback must persist RESULT_OK", SendStatus.SENT, store.read(attempt.id)?.status)
                    // The receipt wakes the UI observer, which queues a provider read, then posts the
                    // confirmed attempt to the activity. Drain these two known queues in order.
                    ui.waitForIdle()
                    transportIo.submit {}.get(5, TimeUnit.SECONDS)
                    shadowOf(Looper.getMainLooper()).idle()
                    ui.waitForIdle()
                    assertTrue("The confirmed attempt should finish its own editor", editor.isFinishing)
                } finally { app.unregisterReceiver(receiver) }
                val result = checkNotNull(MessagingActions.readSentResult(shadowOf(editor).resultIntent))
                assertEquals("5550101", result.address)
                assertEquals(smsBodySha256(text), result.bodySha256)
                assertEquals(attempt.started, result.started)
                assertNull(result.providerId)
            }
        }
    }

    @Test fun dateAndTimeConfirmationSchedulesAndCancellationReturnsAnEditableDraft() {
        shadowOf(app).grantPermissions(Manifest.permission.SEND_SMS)
        shadowOf(app).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(7)
        val open = Intent(app, SmsComposeActivity::class.java).setData(Uri.parse("smsto:5550101"))
            .putExtra("sms_body", "Synthetic scheduled text")
        ActivityScenario.launch<SmsComposeActivity>(open).use {
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Schedule SMS").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("Schedule SMS").performClick()
            ui.onNode(hasClickAction() and hasText("Schedule SMS")).assertIsNotEnabled()
            ui.onNodeWithText("Set date and time").performClick()
            ui.runOnIdle {
                val dialog = ShadowDialog.getLatestDialog() as DatePickerDialog
                val day = Calendar.getInstance().apply { add(Calendar.DATE, 1) }
                dialog.datePicker.updateDate(day[Calendar.YEAR], day[Calendar.MONTH], day[Calendar.DAY_OF_MONTH])
                dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            }
            ui.runOnIdle {
                val dialog = ShadowDialog.getLatestDialog() as TimePickerDialog
                dialog.updateTime(12, 0)
                dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            }
            ui.onNode(hasClickAction() and hasText("Schedule SMS")).performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithText("Cancel scheduled SMS").fetchSemanticsNodes().isNotEmpty() }
            SmsOutbox(app).use { store ->
                assertEquals(1, store.scheduled().size)
                assertTrue(store.recent().isEmpty())
            }
            ui.onNodeWithText("Cancel scheduled SMS").performClick()
            // The text is also visible while it is scheduled. Only the editable draft has a Send button.
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Send SMS").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Synthetic scheduled text").assertIsDisplayed()
            SmsOutbox(app).use { store -> assertTrue(store.scheduled().isEmpty()) }
        }
    }


    @Test fun anUnsentAlertOpensTheFailedMessageForReview() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val failed = SmsOutbox(app).use { store ->
            val draft = store.newDraft("5550101", "Running late", 7)
            store.claimRecipients(draft, listOf(draft.recipient), 1, 0L)
            store.recordSent(draft.id, 0, android.telephony.SmsManager.RESULT_ERROR_NO_SERVICE)
            checkNotNull(store.read(draft.id))
        }
        notifyUnsent(app, failed)
        val notice = app.getSystemService(android.app.NotificationManager::class.java).activeNotifications.single().notification
        val open = shadowOf(notice.contentIntent).savedIntent
        ActivityScenario.launch<SmsComposeActivity>(open).use {
            ui.waitUntil(10_000) { ui.onAllNodesWithText(SendStatus.FAILED.label).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Running late").assertIsDisplayed()
            ui.onNodeWithText("Edit draft").performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Send SMS").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Running late").assertIsDisplayed()
            ui.onNodeWithText("5550101").assertIsDisplayed()
        }
    }
}
