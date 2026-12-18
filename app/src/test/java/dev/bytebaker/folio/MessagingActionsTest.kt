package dev.bytebaker.folio

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MessagingActionsTest {
    @Test fun opensFolioWriterWithOnlyOneValidatedRecipient() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        for ((input, expected) in listOf(null to "", "+91 (900) 123-4567" to "+919001234567",
            "01800" to "01800", "123" to "123")) {
            assertTrue(MessagingActions.compose(activity, input))
            val intent = shadowOf(activity).nextStartedActivity
            assertEquals("dev.bytebaker.folio.transport.SmsComposeActivity", intent.component?.className)
            assertEquals(activity.packageName, intent.component?.packageName)
            assertNull(intent.action)
            assertEquals(expected, intent.data?.schemeSpecificPart)
            assertEquals(expected, java.net.URLDecoder.decode(intent.data!!.encodedSchemeSpecificPart, "UTF-8"))
            assertNull(intent.extras)
        }
        assertTrue(MessagingActions.compose(activity, body = "Forward this message"))
        val forward = shadowOf(activity).nextStartedActivity
        assertEquals("", forward.data?.schemeSpecificPart)
        assertEquals("Forward this message", forward.getStringExtra("sms_body"))
        for (invalid in listOf("", "BANK-X", "555,666", "12?body=x", "*123#", "++123")) {
            assertFalse(MessagingActions.compose(activity, invalid))
        }
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun readsOnlyWellFormedConfirmedSendResults() {
        val expected = SentSmsResult("+15550101", 1234L, smsBodySha256("Test text"), null)
        assertEquals(expected, MessagingActions.readSentResult(MessagingActions.sentIntent(expected)))
        val owned = expected.copy(providerId = 4_500_000_001L)
        assertEquals(owned, MessagingActions.readSentResult(MessagingActions.sentIntent(owned)))
        assertNull(MessagingActions.readSentResult(MessagingActions.sentIntent(expected.copy(address = "BANK"))))
        assertNull(MessagingActions.readSentResult(MessagingActions.sentIntent(expected.copy(bodySha256 = ""))))
    }

    @Test fun unavailableHandlerReturnsFailure() {
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        val context = object : ContextWrapper(activity) {
            override fun startActivity(intent: Intent) { throw ActivityNotFoundException() }
        }
        assertFalse(MessagingActions.compose(context, "123"))
    }
}
