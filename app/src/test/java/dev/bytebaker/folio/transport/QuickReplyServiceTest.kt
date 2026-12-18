package dev.bytebaker.folio.transport

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Intent
import android.net.Uri
import android.telephony.TelephonyManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class QuickReplyServiceTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private fun request(uri: String) = Intent(TelephonyManager.ACTION_RESPOND_VIA_MESSAGE, Uri.parse(uri))
        .putExtra(Intent.EXTRA_TEXT, "Can I call later?")

    @Test
    fun draftNotificationNamesTheInstalledVariant() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notifyCallDraft(app, "draft-1")

        val notification = app.getSystemService(NotificationManager::class.java).activeNotifications.single()
        val label = app.packageManager.getApplicationLabel(app.applicationInfo)
        assertEquals("Open $label to review and send.", notification.notification.extras.getString(Notification.EXTRA_TEXT))
    }

    @Test
    fun deniedNotificationLeavesTheUnsentReplyInSavedDrafts() {
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        roles.addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val id = SmsOutbox(app).use { store ->
            val draft = checkNotNull(app.saveCallReply(request("smsto:+15550103"), store))
            notifyCallDraft(app, draft.id)
            assertEquals(0, app.getSystemService(NotificationManager::class.java).activeNotifications.size)
            assertTrue(store.recent().isEmpty())
            draft.id
        }
        roles.removeHeldRole(RoleManager.ROLE_SMS)
        SmsOutbox(app).use { store ->
            assertNull(app.saveCallReply(request("smsto:+15550104"), store))
            val draft = store.drafts().single()
            assertEquals(id, draft.id)
            assertEquals(SendStatus.DRAFT, draft.status)
            assertEquals(-1, draft.sim)
            assertEquals("+15550103", draft.recipient)
            assertEquals("Can I call later?", draft.body)
        }
    }

    @Test
    fun malformedMultiRecipientAndUnrelatedIntentsCannotProduceAReply() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        SmsOutbox(app).use { store ->
            assertNull(app.saveCallReply(request("smsto:12,34"), store))
            assertNull(app.saveCallReply(request("tel:1234"), store))
            assertNull(app.saveCallReply(request("smsto:1234").setAction(Intent.ACTION_VIEW), store))
            assertTrue(store.drafts().isEmpty())
        }
    }
}
