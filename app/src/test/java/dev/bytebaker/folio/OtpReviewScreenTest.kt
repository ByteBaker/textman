package dev.bytebaker.folio

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.provider.Telephony.Sms
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.bytebaker.folio.transport.OtpArrival
import dev.bytebaker.folio.transport.PrivateMessageNotifications
import dev.bytebaker.folio.transport.SmsArrival
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import uniffi.organizer.Mailbox
import uniffi.organizer.openPhoneInbox

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class OtpReviewScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun shown(label: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(label).assertIsDisplayed()
    }

    private fun openCleanup() {
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Clean up OTPs").assertDoesNotExist()
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("Inbox Cleanup").performClick()
    }

    private fun openReview() {
        openCleanup()
        ui.onNodeWithText("Clean up OTPs").performClick()
        shown("Clean up OTPs")
    }

    @Test fun cleanupOpenedDuringStartupWaitsForTheEntireSmsHistory() {
        val read = PausedSmsRead(atPosition = 140)
        SyntheticSmsProvider(onRow = read::onRow).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Office", "OTP: 001234", 1, Sms.MESSAGE_TYPE_INBOX, 1)
            for (id in 2..200) {
                provider.add(id.toLong(), "Home", "Day plans", id.toLong(), Sms.MESSAGE_TYPE_INBOX, 1)
            }
            try {
                shown("Allow SMS access")
                shadowOf(ui.activity.application).grantPermissions(Manifest.permission.READ_SMS)
                ui.onNodeWithText("Allow SMS access").performClick()
                ui.waitUntil(10_000) { read.waiting }
                ui.onNodeWithText("Home").assertDoesNotExist()
                openReview()
                ui.onNodeWithText("No OTPs").assertDoesNotExist()
                read.release()
                shown("1 OTP")
                shown("OTP: 001234")
            } finally {
                read.release()
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun publicReviewAndConfirmedActionUseThePhoneSourceOnly() {
        val app = ui.activity.application
        val older = Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()
        val newer = Instant.parse("2026-12-18T16:30:00Z").toEpochMilli()
        SyntheticSmsProvider(writable = true).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(10, "Home", "At the station", 10, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(11, "Office", "OTP: 001234", older, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(12, "Bank", "INR 250 credited. OTP: 098345.", newer, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(14, "AX-NPCI-S", "Never share your OTP with anyone.", 14, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(15, "Starred", "OTP: 015555", 15, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(16, "Archived", "OTP: 016666", 16, Sms.MESSAGE_TYPE_INBOX, 0)
            openPhoneInbox(PhoneSmsStore(app).read(), "").use { seeded ->
                seeded.toggleStar(15)
                seeded.setMailbox("Archived", Mailbox.ARCHIVE)
                app.getSharedPreferences("phone", 0).edit().putString("changes", seeded.phoneChanges()).apply()
            }
            shown("Allow SMS access")
            shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
            ui.onNodeWithText("Allow SMS access").performClick()
            shown("Home")
            openReview()
            shown("2 OTPs")
            val roles = shadowOf(app.getSystemService(RoleManager::class.java))
            roles.addAvailableRole(RoleManager.ROLE_SMS)
            ui.runOnIdle { assertNull(shadowOf(ui.activity).nextStartedActivityForResult) }
            ui.onNodeWithText("Delete (0)").assertDoesNotExist()
            shown("INR 250 credited. OTP: 098345.")
            ui.onNodeWithText("098345").assertDoesNotExist()
            ui.onNodeWithText("Never share your OTP with anyone.").assertDoesNotExist()
            ui.onNodeWithText("OTP: 015555").assertDoesNotExist()
            ui.onNodeWithText("OTP: 016666").assertDoesNotExist()
            ui.onNodeWithText("Choose default SMS app").performClick()
            ui.runOnIdle {
                val activity = shadowOf(ui.activity)
                val request = activity.nextStartedActivityForResult.intent
                activity.receiveResult(request, Activity.RESULT_CANCELED, null)
            }
            shown("Your current SMS app still handles incoming messages.")
            ui.onNodeWithText("Delete (0)").assertDoesNotExist()
            ui.onNodeWithText("Choose default SMS app").performClick()
            ui.runOnIdle {
                val activity = shadowOf(ui.activity)
                val request = activity.nextStartedActivityForResult.intent
                roles.addHeldRole(RoleManager.ROLE_SMS)
                activity.receiveResult(request, Activity.RESULT_OK, null)
            }
            shown("2 OTPs")
            ui.onNodeWithText("Delete (0)").assertIsNotEnabled()
            assertEquals(6, PhoneSmsStore(app).read().size)
            ui.captureFixtureScreen("otp-cleanup")
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            PrivateMessageNotifications.post(app, OtpArrival(SmsArrival(11, older, "Office", "OTP: 001234"), "001234"))
            PrivateMessageNotifications.post(app, sms = SmsArrival(10, 10, "Home", "At the station"))
            assertTrue(11L in PrivateMessageNotifications.activeMessageIds(app))
            ui.onNodeWithText("Select all").performClick()
            shown("2 selected")
            ui.onNodeWithText("Delete (2)").performClick()
            shown("Delete 2 OTP texts?")
            ui.onNodeWithText("Cancel").performClick()
            shown("2 selected")
            ui.runOnIdle {
                val now = System.currentTimeMillis()
                provider.add(12, "Bank", "OTP: 090876", now, Sms.MESSAGE_TYPE_INBOX, 0)
                provider.add(13, "Shop", "OTP: 042135", now, Sms.MESSAGE_TYPE_INBOX, 0)
                app.contentResolver.notifyChange(Sms.CONTENT_URI, null)
            }
            shown("OTP: 042135")
            shown("OTP: 090876")
            shown("1 selected")
            ui.onNodeWithText("Delete (1)").performClick()
            shown("Delete 1 OTP text?")
            ui.captureFixtureScreen("otp-delete-dialog", dialog = true)
            ui.onAllNodes(hasAnyAncestor(isDialog()) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                .assertCountEquals(3)
            ui.onNodeWithText("Cancel").performClick()
            assertEquals(7, PhoneSmsStore(app).read().size)
            ui.onNodeWithText("Delete (1)").performClick()
            ui.onNodeWithText("Delete").performClick()
            shown("1 deleted")
            assertTrue(11L !in PrivateMessageNotifications.activeMessageIds(app))
            assertTrue(10L in PrivateMessageNotifications.activeMessageIds(app))
            assertEquals(listOf(10L, 12L, 13L, 14L, 15L, 16L), PhoneSmsStore(app).read().map { it.id })
            shown("2 OTPs")
            ui.onNodeWithText("OTP: 001234").assertDoesNotExist()
            ui.onNodeWithContentDescription("Back").performClick()
            shown("Inbox Cleanup")
        }
    }

    @Test fun deletingAnOtpKeepsTheListInPlaceWhileTheProviderRefreshes() {
        val app = ui.activity.application
        val read = PausedSmsRead(atPosition = 0)
        val pause = AtomicBoolean(false)
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        SyntheticSmsProvider(writable = true, onRow = { if (pause.get()) read.onRow(it) }).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            for (id in 1L..40L) provider.add(id, "Office", "OTP: ${100000 + id}", id, Sms.MESSAGE_TYPE_INBOX, 0)
            shown("Allow SMS access")
            shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
            ui.onNodeWithText("Allow SMS access").performClick()
            shown("No messages in Personal")
            openReview()
            shown("40 OTPs")
            ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)).performScrollToIndex(15)
            val anchor = ui.onNodeWithText("OTP: 100025").assertIsDisplayed()
            val before = anchor.getUnclippedBoundsInRoot()
            ui.onNodeWithText("OTP: 100024").performClick()
            ui.onNodeWithText("Delete (1)").performClick()
            shown("Delete 1 OTP text?")
            try {
                pause.set(true)
                ui.onNodeWithText("Delete").performClick()
                ui.waitUntil(10_000) {
                    ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() && read.waiting
                }
                shown("1 deleted")
                ui.onNodeWithText("OTP: 100024").assertDoesNotExist()
                assertEquals(before.top.value, anchor.getUnclippedBoundsInRoot().top.value, 1f)
                assertEquals(before.left.value, anchor.getUnclippedBoundsInRoot().left.value, 1f)
            } finally {
                read.release()
            }
            shown("39 OTPs")
            anchor.assertIsDisplayed()
            assertEquals(before.top.value, anchor.getUnclippedBoundsInRoot().top.value, 1f)
            assertEquals(before.left.value, anchor.getUnclippedBoundsInRoot().left.value, 1f)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun cleanupCutoffCanBeEnabledAndTurnedOffFromSettings() {
        val schedule = OtpCleanupSchedule(ui.activity.applicationContext)
        openCleanup()
        ui.onNodeWithText("Clean up OTPs").assertIsNotEnabled()
        shown("Off")
        ui.onNodeWithText("Auto-delete OTP-only texts").performClick()
        ui.onNodeWithText("New OTPs only").assertIsNotEnabled()
        ui.onNodeWithText("Save").assertIsNotEnabled()
        ui.onNodeWithText("After 6 hours").performClick().assertIsSelected()
        ui.onNodeWithText("New OTPs only").performClick().assertIsOn()
        ui.captureFixtureScreen("otp-expiry-dialog", dialog = true)
        assertEquals(OtpRetention.OFF, schedule.retention)
        ui.onNodeWithText("Save").performClick()
        shown("After 6 hours · New OTPs only")
        val policy = schedule.expiry
        assertEquals(OtpRetention.SIX_HOURS, policy.retention)
        assertTrue(policy.newOnly)
        ui.captureFixtureScreen("otp-expiry")
        ui.onNodeWithText("Auto-delete OTP-only texts").performClick()
        ui.onNodeWithText("After 6 hours").assertIsSelected()
        ui.onNodeWithText("New OTPs only").assertIsOn().performClick()
        ui.onNodeWithText("Save").assertIsEnabled()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(policy, schedule.expiry)
        ui.onNodeWithText("Auto-delete OTP-only texts").performClick()
        ui.onNodeWithText("New OTPs only").assertIsOn()
        ui.onNodeWithText("Off").performClick()
        ui.onNodeWithText("Save").performClick()
        shown("Off")
        assertEquals(OtpExpiry(OtpRetention.OFF), schedule.expiry)
    }

    @Test
    @Config(qualifiers = "w720dp-h320dp-land-xhdpi", fontScale = 1.5f)
    fun expiryActionsStayReachableWithLargeTextInLandscape() {
        openCleanup()
        ui.onNodeWithText("Auto-delete OTP-only texts").performScrollTo().performClick()
        ui.onNodeWithText("After 90 days").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("New OTPs only").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("Save").assertIsDisplayed().assertIsEnabled()
        ui.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        shown("Off")
    }
}
