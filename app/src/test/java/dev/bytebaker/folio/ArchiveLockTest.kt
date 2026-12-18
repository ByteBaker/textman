package dev.bytebaker.folio

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.widget.EditText
import android.widget.TextView
import android.app.KeyguardManager
import android.content.Intent
import android.net.Uri
import android.provider.Telephony.Sms
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowContentResolver
import java.time.Instant
import uniffi.organizer.Mailbox

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class ArchiveLockTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun archiveBehavesLikeInboxUntilEnabledThenRequiresFreshCredentials() {
        val app = ui.activity.application
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        val sender = "Garden Club"
        val body = "Meet by the areca palms."
        SyntheticSmsProvider().use { provider ->
            seedArchivedConversation(provider, sender, body)

            option("Archive")
            shown(sender)
            ui.runOnIdle { assertNull(shadowOf(ui.activity).nextStartedActivityForResult) }
            ui.onNodeWithContentDescription("Back to inbox").performClick()
            ui.onNodeWithContentDescription("Search Messages").performClick()
            ui.onNode(hasSetTextAction()).performTextInput("areca")
            shown(sender)
            ui.onNodeWithContentDescription("Close search").performClick()

            option("Archive")
            shown(sender)
            option("Settings")
            ui.onNodeWithText("Privacy").performClick()
            val lock = ui.onNodeWithText("Lock Archive")
            lock.assertIsOff().performClick()
            pressSetupButton(AlertDialog.BUTTON_NEUTRAL)
            lock.assertIsOff()
            ui.runOnIdle { keyguard.setIsDeviceSecure(true) }
            lock.performClick()
            pressSetupButton(AlertDialog.BUTTON_NEUTRAL)
            finishCredential(Activity.RESULT_CANCELED)
            lock.assertIsOff()
            lock.performClick()
            pressSetupButton(AlertDialog.BUTTON_NEUTRAL)
            finishCredential(Activity.RESULT_OK)
            lock.assertIsOn()
            ui.onNodeWithContentDescription("Back").performClick()
            ui.onNodeWithContentDescription("Back").performClick()
            shown("No messages in Personal")
            ui.onNodeWithText(sender).assertDoesNotExist()

            ui.onNodeWithContentDescription("Search Messages").performClick()
            ui.onNode(hasSetTextAction()).performTextInput("areca")
            shown("No matching messages")
            ui.onNodeWithText(sender).assertDoesNotExist()
            ui.onNodeWithContentDescription("Close search").performClick()

            option("Archive")
            finishCredential(Activity.RESULT_CANCELED)
            ui.onNodeWithText(sender).assertDoesNotExist()
            option("Archive")
            finishCredential(Activity.RESULT_OK)
            shown(sender)
            ui.onNodeWithText("Archive").assertIsDisplayed()
            ui.captureFixtureScreen("archive")
            ui.onNodeWithText(sender).performClick()
            shown(body)
            ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            ui.onNodeWithText(body).assertDoesNotExist()
            option("Archive")
            finishCredential(Activity.RESULT_CANCELED)
            ui.onNodeWithText(sender).assertDoesNotExist()

            option("Settings")
            ui.onNodeWithText("Privacy").performClick()
            lock.assertIsOn().performClick()
            finishCredential(Activity.RESULT_CANCELED)
            lock.assertIsOn().performClick()
            finishCredential(Activity.RESULT_OK)
            lock.assertIsOff()
        }
    }

    @Test fun sharingABackupWithArchiveLockRequiresCredentialConfirmation() {
        val app = ui.activity.application
        attachBackupProvider(app)
        SyntheticSmsProvider().use { provider ->
            seedArchivedConversation(provider, "Garden Club", "Meet by the areca palms.")
            ui.runOnIdle { shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true) }
            option("Settings")
            ui.onNodeWithText("Privacy").performClick()
            ui.onNodeWithText("Lock Archive").performClick()
            pressSetupButton(AlertDialog.BUTTON_NEUTRAL)
            finishCredential(Activity.RESULT_OK)
            ui.onNodeWithText("Lock Archive").assertIsOn()
            ui.onNodeWithContentDescription("Back").performClick()
            ui.onNodeWithText("Backup & restore").performClick()
            ui.waitUntil(10_000) {
                ui.onAllNodes(hasText("Back up now") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("Back up now").performClick()
            shown("Backup saved")

            ui.onNodeWithText("Share backup").performClick()
            ui.onNodeWithText("Share").performClick()
            finishCredential(Activity.RESULT_CANCELED)
            ui.onNodeWithText("Share backup").assertIsEnabled()
            ui.runOnIdle { assertNull(shadowOf(ui.activity).nextStartedActivity) }

            ui.onNodeWithText("Share backup").performClick()
            ui.onNodeWithText("Share").performClick()
            finishCredential(Activity.RESULT_OK)
            ui.waitUntil(10_000) {
                ui.onAllNodesWithText("Couldn’t share this backup.").fetchSemanticsNodes().isNotEmpty() ||
                    shadowOf(ui.activity).peekNextStartedActivity() != null
            }
            ui.onNodeWithText("Couldn’t share this backup.").assertDoesNotExist()
            val chooser = shadowOf(ui.activity).nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val send = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            val uri = requireNotNull(send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            assertEquals(1, runBlocking { SmsBackup(app).preview(uri).use { it.info.count } })
        }
    }

    @Test fun customPinWorksWithoutSystemLockAndRejectsTheWrongPinAfterReopening() {
        val app = ui.activity.application
        val sender = "Garden Club"
        SyntheticSmsProvider().use { provider ->
            seedArchivedConversation(provider, sender, "Meet at the gate")
            option("Settings")
            ui.onNodeWithText("Privacy").performClick()
            ui.onNodeWithText("Set Archive PIN").assertDoesNotExist()
            ui.onNodeWithText("Lock Archive").performClick()
            val setup = enterPin("473901")
            ui.waitUntil(10_000) {
                ui.runOnIdle {
                    val shown = ShadowAlertDialog.getLatestAlertDialog()
                    shown != null && shown !== setup && shown.isShowing
                }
            }
            assertNull(app.getSharedPreferences("archive", 0).getString("pin_hash", null))
            val confirmation = enterPin("999999")
            ui.waitUntil(10_000) {
                ui.runOnIdle { confirmation.window!!.decorView.findViewWithTag<TextView>("PIN status").text == "PINs don’t match" }
            }
            assertNull(app.getSharedPreferences("archive", 0).getString("pin_hash", null))
            enterPin("473901")
            ui.waitUntil(10_000) {
                ui.onAllNodes(hasText("Lock Archive") and isOn()).fetchSemanticsNodes().isNotEmpty()
            }
            assertNotEquals("473901", app.getSharedPreferences("archive", 0).getString("pin_hash", null))
            ui.onNodeWithContentDescription("Back").performClick()
            ui.onNodeWithContentDescription("Back").performClick()
            option("Archive")
            enterPin("473901")
            shown(sender)
            ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            option("Archive")
            val dialog = enterPin("123456")
            ui.waitUntil(10_000) {
                ui.runOnIdle { dialog.window!!.decorView.findViewWithTag<TextView>("PIN status").text == "Incorrect PIN" }
            }
            ui.onNodeWithText(sender).assertDoesNotExist()
        }
    }

    private fun pressSetupButton(button: Int) = ui.runOnIdle {
        requireNotNull(ShadowAlertDialog.getLatestAlertDialog()).getButton(button).performClick()
    }

    private fun enterPin(pin: String): AlertDialog = ui.runOnIdle {
        val dialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        val form = dialog.window!!.decorView
        form.findViewWithTag<EditText>("PIN").setText(pin)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        dialog
    }

    private fun seedArchivedConversation(provider: SyntheticSmsProvider, sender: String, body: String) {
        val received = Instant.parse("2026-12-12T05:00:00Z").toEpochMilli()
        provider.add(1L, sender, body, received, Sms.MESSAGE_TYPE_INBOX, 1)
        ShadowContentResolver.registerProviderInternal("sms", provider)
        ui.runOnIdle {
            shadowOf(ui.activity.application).grantPermissions(Manifest.permission.READ_SMS)
            ViewModelProvider(ui.activity)[InboxModel::class.java].openPhone()
        }
        shown(sender)
        ui.runOnIdle { ViewModelProvider(ui.activity)[InboxModel::class.java].setMailbox(sender, Mailbox.ARCHIVE) }
        shown("No messages in Personal")
    }

    private fun option(label: String) {
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText(label).performClick()
    }

    private fun shown(label: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(label).assertIsDisplayed()
    }

    private fun finishCredential(result: Int) = ui.runOnIdle {
        val activity = shadowOf(ui.activity)
        val prompt = requireNotNull(activity.nextStartedActivityForResult).intent
        assertEquals("android.app.action.CONFIRM_DEVICE_CREDENTIAL", prompt.action)
        assertEquals(prompt, activity.nextStartedActivity)
        activity.receiveResult(prompt, result, null)
    }
}
