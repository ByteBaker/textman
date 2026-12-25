package dev.bytebaker.folio.transport

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.app.role.RoleManager
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Settings
import android.provider.Telephony.Sms
import android.telephony.SubscriptionManager
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import dev.bytebaker.folio.ContactProvider
import dev.bytebaker.folio.NotificationPrivacy
import dev.bytebaker.folio.PreviewAudience
import dev.bytebaker.folio.Person
import dev.bytebaker.folio.R
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowNotificationManager
import uniffi.organizer.CallEvent
import uniffi.organizer.Mailbox
import uniffi.organizer.PhoneSms
import uniffi.organizer.arrivalNotice
import uniffi.organizer.openPhoneInbox

@RunWith(RobolectricTestRunner::class)
// Delivery is invoked directly, with no startup worker competing for the test provider or role.
@Config(sdk = [34], application = Application::class)
class IncomingSmsTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    private fun ShadowNotificationManager.message(id: Int, sender: String = "+1234"): Notification? =
        getNotification(PrivateMessageNotifications.senderTag(app, sender), id)

    private fun IncomingSmsJournal.receive(key: String, sender: String, body: String,
        id: Int = PrivateMessageNotifications.ID, pnr: String? = null): Notification {
        enqueue(ReceivedSms(key, sender, body, 1, 9, 0, null), 2)
        flushAndNotify(app)
        val notices = shadowOf(app.getSystemService(NotificationManager::class.java))
        return requireNotNull(notices.getNotification(PrivateMessageNotifications.senderTag(app, sender, pnr), id))
    }

    // 3GPP SMS-DELIVER, international sender +1234, UCS-2, concatenation reference 0x32.
    private fun pdu(part: Int, text: String): ByteArray {
        val payload = byteArrayOf(5, 0, 3, 0x32, 2, part.toByte()) + text.toByteArray(Charsets.UTF_16BE)
        return byteArrayOf(0, 0x40, 4, 0x91.toByte(), 0x21, 0x43, 0, 8,
            0x62, 0x21, 0x51, 0x21, 0, 0, 0, payload.size.toByte()) + payload
    }

    private fun delivery(sim: Long, first: String = "Meet ", second: String = "at 6"): Intent = Intent(Sms.Intents.SMS_DELIVER_ACTION)
        .putExtra("pdus", arrayOf<Any>(pdu(1, first), pdu(2, second)))
        .putExtra("format", "3gpp").putExtra("subscription", sim)

    @Test fun decodesMultipartPdusAndKeepsSeparateSimAndDeliveryIdentities() {
        val intent = delivery(9)
        val first = requireNotNull(decodeDelivery(intent))
        assertEquals("+1234", first.address)
        assertEquals("Meet at 6", first.body)
        assertEquals(9, first.subscription)
        assertTrue(first.sent > 0)
        assertEquals(first.key, decodeDelivery(delivery(9))?.key)
        assertNotEquals(first.key, decodeDelivery(delivery(10))?.key)
        assertNotEquals(first.key, decodeDelivery(delivery(9).putExtra("messageId", 551L))?.key)
        assertEquals(11, decodeDelivery(delivery(9).putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 11))?.subscription)
        assertNull(decodeDelivery(intent.setAction(Sms.Intents.SMS_RECEIVED_ACTION)))
    }

    @Test @Config(sdk = [28])
    fun pendingDeliveryCanBeReopenedOnAndroidNine() {
        val sms = ReceivedSms("test-key", "+15550000000", "Transport fixture", 10, 8, 0, "+123")
        IncomingSmsJournal(app).use { it.enqueue(sms, 15) }
        IncomingSmsJournal(app).use { assertTrue(it.pending()) }
    }

    @Test fun recoversAfterAnUnacknowledgedProviderInsertAndKeepsExplicitDeletion() {
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        val sms = ReceivedSms("test-key", "+15550000000", "Transport fixture", 10, 8, 0, "+123")
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            IncomingSmsJournal(app).use { journal ->
                journal.enqueue(sms, 15)
                assertEquals(0, journal.flush())
                assertTrue(journal.pending())
                roles.addHeldRole(RoleManager.ROLE_SMS)
                provider.loseAcknowledgement = true
                assertThrows(IllegalStateException::class.java) { journal.flush() }
            }
            IncomingSmsJournal(app).use { reopened ->
                reopened.enqueue(sms, 20)
                assertEquals(1, reopened.flush())
                assertFalse(reopened.pending())
                provider.db.rawQuery("SELECT address,body,date_sent,date,sub_id,read,seen FROM sms", null).use {
                    assertEquals(1, it.count); assertTrue(it.moveToFirst())
                    assertEquals(sms.address, it.getString(0)); assertEquals(sms.body, it.getString(1))
                    assertEquals(10L, it.getLong(2)); assertEquals(15L, it.getLong(3))
                    assertEquals(8, it.getInt(4)); assertEquals(0, it.getInt(5)); assertEquals(0, it.getInt(6))
                }
                // Deleting an already delivered text must survive transport redelivery.
                provider.db.delete("sms", null, null)
                reopened.enqueue(sms, 21)
                assertEquals(0, reopened.flush())
                assertFalse(reopened.pending())
            }
        }
    }

    @Test fun notificationPermissionKeepsDeliveryAndAllowsARedactedPreview() {
        val manager = app.getSystemService(NotificationManager::class.java)
        val notices = shadowOf(manager)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            val intent = delivery(9)
            assertEquals(Sms.Intents.RESULT_SMS_GENERIC_ERROR, IncomingSmsReceiver.storeDelivery(app, intent))
            shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, intent))
            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, intent))
            provider.db.rawQuery("SELECT body FROM sms", null).use {
                assertEquals(1, it.count)
                assertTrue(it.moveToFirst())
                assertEquals("Meet at 6", it.getString(0))
            }
            assertNull(notices.message(PrivateMessageNotifications.ID))
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, delivery(9, "Meet ", "at 7")))
        }
        val notice = requireNotNull(notices.message(PrivateMessageNotifications.ID))
        assertEquals(Notification.VISIBILITY_PRIVATE, notice.visibility)
        assertEquals("+1234", notice.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals("Meet at 7", notice.extras.getCharSequence(Notification.EXTRA_TEXT))
        val redacted = requireNotNull(notice.publicVersion)
        assertEquals("New message", redacted.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertNull(redacted.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertTrue(redacted.actions.isNullOrEmpty())
        assertNotNull(notice.contentIntent)
    }

    @Test fun smsAndOtpAlertsShowTheSavedContactName() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CONTACTS)
        val contacts = ContactProvider().apply { people = listOf(Person(5, "Mira", "+1 234", null)) }
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, contacts)
        val manager = app.getSystemService(NotificationManager::class.java)
        val notices = shadowOf(manager)
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, delivery(9)))
            val regular = requireNotNull(notices.message(PrivateMessageNotifications.ID))
            assertEquals("Mira", regular.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertEquals("New message", regular.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE))

            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, delivery(9, "OTP: ", "004281")))
            val otp = requireNotNull(notices.message(PrivateMessageNotifications.OTP_ID))
            val card = requireNotNull(otp.contentView).apply(app, FrameLayout(app))
            for (alert in listOf(regular, regular.publicVersion, otp, otp.publicVersion)) {
                assertEquals(R.drawable.textman_notification, alert.smallIcon.resId)
                assertEquals(app.getColor(R.color.textman_icon_foreground), alert.color)
            }
            assertEquals(PrivateMessageNotifications.CHANNEL, regular.channelId)
            assertEquals(NotificationManager.IMPORTANCE_DEFAULT, manager.getNotificationChannel(regular.channelId).importance)
            assertEquals(PrivateMessageNotifications.OTP_CHANNEL, otp.channelId)
            assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(otp.channelId).importance)
            assertEquals("Mira", otp.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertEquals("Mira", card.findViewById<TextView>(R.id.otp_notification_sender).text.toString())
        }

        contacts.queries.clear()
        PrivateMessageNotifications.post(app, sms = SmsArrival(3, 2, "VK-EXAMPLEBANK-T", "Service update"))
        val business = requireNotNull(notices.message(PrivateMessageNotifications.ID, "VK-EXAMPLEBANK-T"))
        assertEquals("VK-EXAMPLEBANK-T", business.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertTrue(contacts.queries.isEmpty())
    }

    @Test fun missedCallAlertsUseTheCallerAndCarrierTimeAndHidePrivateDetails() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CONTACTS)
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        val contacts = ContactProvider().apply { people = listOf(Person(8, "Mira", "+919000000123", null)) }
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, contacts)
        val sender = "BT-MCALRT-S"
        val today = LocalDate.now()
        val older = today.minusDays(3)
        val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(app.resources.configuration.locales[0])
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            IncomingSmsJournal(app).use { journal ->
                fun receive(day: LocalDate, key: String = day.toString()): Pair<String, Notification> {
                    val body = "You have 1 missed call from +919000000123 latest by $day 20:25:53."
                    return body to journal.receive(key, sender, body)
                }

                val (body, saved) = receive(today)
                assertEquals("Mira tried to call you", saved.extras.getCharSequence(Notification.EXTRA_TITLE))
                assertEquals("Today at 20:25", saved.extras.getCharSequence(Notification.EXTRA_TEXT))
                assertEquals(body, saved.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
                assertEquals("Missed call", saved.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE))
                assertNull(saved.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT))
                assertEquals(listOf("Mark as read", "Delete"), saved.actions.map { it.title.toString() })

                shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
                val (_, unsaved) = receive(today.minusDays(1))
                assertEquals("+919000000123 tried to call you", unsaved.extras.getCharSequence(Notification.EXTRA_TITLE))
                assertEquals("Yesterday at 20:25", unsaved.extras.getCharSequence(Notification.EXTRA_TEXT))
                assertEquals("${older.format(dateFormat)} at 20:25",
                    receive(older).second.extras.getCharSequence(Notification.EXTRA_TEXT))

                val privacy = NotificationPrivacy(app)
                assertTrue(privacy.addNumber("+919000000123"))
                privacy.setAudience(PreviewAudience.EXCEPT)
                val (_, hidden) = receive(today, "hidden-missed-call")
                assertEquals("Open inbox to see", hidden.extras.getCharSequence(Notification.EXTRA_TEXT))
                assertEquals("New message", hidden.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE))
            }
        }
    }

    @Test fun availabilityAlertsShowWhoCanBeCalledAndRespectCallerPrivacy() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CONTACTS)
        val caller = "+919000000123"
        val body = "Dear Customer, $caller is now available to take calls."
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, ContactProvider().apply {
            people = listOf(Person(8, "Mira", caller, null))
        })
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            IncomingSmsJournal(app).use { journal ->
                val saved = journal.receive("saved", "919000000123", body)
                assertEquals("Mira", saved.extras.getCharSequence(Notification.EXTRA_TITLE))
                assertEquals("Available to take calls now", saved.extras.getCharSequence(Notification.EXTRA_TEXT))
                assertEquals(body, saved.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
                assertEquals("Call alert", saved.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE))
                assertEquals(listOf("Mark as read", "Delete", "Call"), saved.actions.map { it.title.toString() })
                val dial = shadowOf(saved.actions.last().actionIntent).savedIntent
                assertEquals(Intent.ACTION_DIAL, dial.action)
                assertEquals(caller, dial.data?.schemeSpecificPart)

                val forwarded = journal.receive("forwarded", "+919000000456", body)
                assertEquals(caller, forwarded.extras.getCharSequence(Notification.EXTRA_TITLE))
                assertEquals("Available to take calls now", forwarded.extras.getCharSequence(Notification.EXTRA_TEXT))
                assertTrue(forwarded.actions.none { it.title == "Call" })

                shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
                assertEquals(caller, journal.receive("unknown", "JD-JIOINF-S", body).extras.getCharSequence(Notification.EXTRA_TITLE))
                val privacy = NotificationPrivacy(app)
                assertTrue(privacy.addNumber(caller))
                privacy.setAudience(PreviewAudience.EXCEPT)
                val hidden = journal.receive("hidden", "AD-AIRALT-S", body)
                assertEquals("Open inbox to see", hidden.extras.getCharSequence(Notification.EXTRA_TEXT))
                assertEquals("Open inbox to see", hidden.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
                assertTrue(hidden.actions.none { it.title == "Call" })
            }
        }
    }

    @Test fun yearlessVodafoneAlertUsesCallerAddressAndReceiptDateEvenOnReplay() {
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        val caller = "+919000000123"
        val body = "You missed a call from me at 11.43 pm on 31st December"
        val call = requireNotNull(arrivalNotice(caller, body).call)
        val missed = call.event as CallEvent.Missed
        val january = LocalDate.of(2026, 1, 1)
        val receipt = january.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals("Yesterday at 23:43", missed.notificationTime(app, receipt, january))
        val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(app.resources.configuration.locales[0])
        assertEquals("${january.minusDays(1).format(format)} at 23:43",
            missed.notificationTime(app, receipt, january.plusYears(1)))
        assertNull(missed.copy(month = 2, day = 29).notificationTime(app, receipt, january))
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CONTACTS)
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, ContactProvider().apply {
            people = listOf(Person(8, "Mira", caller, null))
        })
        PrivateMessageNotifications.post(app, sms = SmsArrival(1, receipt, caller, body), call = call)
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        val card = requireNotNull(notifications.message(PrivateMessageNotifications.ID, caller))
        assertEquals("Mira tried to call you", card.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(body, card.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        assertEquals("Delete", card.actions.last().title.toString())
    }

    @Test fun transactionAlertsShowTheAmountThenExpandToTheOriginalSms() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notices = shadowOf(app.getSystemService(NotificationManager::class.java))
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            val first = "A/c XX4218 debited by INR 1,250.00 via UPI. "
            val second = "Avl Bal: Rs. 8,450.75. Ref 423652."
            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, delivery(9, first, second)))
            val notice = requireNotNull(notices.message(PrivateMessageNotifications.ID))
            assertEquals("₹1,250.00 debited", notice.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertEquals("+1234 · Bal ₹8,450.75 · ••4218", notice.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertEquals("+1234", notice.extras.getCharSequence(Notification.EXTRA_TITLE_BIG))
            assertEquals(first + second, notice.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
            assertEquals(listOf("Mark as read", "Delete"), notice.actions.map { it.title.toString() })
            assertEquals(Notification.VISIBILITY_PRIVATE, notice.visibility)
            assertEquals("New message", notice.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertNull(notice.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertNull(notice.publicVersion.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))

            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, delivery(9, "Rs. 500 ", "will be debited tomorrow.")))
            val scheduled = requireNotNull(notices.message(PrivateMessageNotifications.ID))
            assertEquals("Rs. 500 will be debited tomorrow.", scheduled.extras.getCharSequence(Notification.EXTRA_TEXT))

            NotificationPrivacy(app).setAudience(PreviewAudience.NOBODY)
            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, delivery(9, first, "$second Thank you.")))
            val hidden = requireNotNull(notices.message(PrivateMessageNotifications.ID))
            assertEquals("Message from +1234", hidden.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertEquals("Open inbox to see", hidden.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertEquals("Open inbox to see", hidden.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        }
    }

    @Test fun sbiDistinguishesBeneficiaryConfirmationFromMoneyReceived() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val sender = "JD-SBIPSG-S"
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            IncomingSmsJournal(app).use { journal ->
                val body = "Dear Customer, Your NEFT of Rs 12,345.00 with UTR SBIN123456789 DTD 24/12/2026 " +
                    "credited to Beneficiary AC NO. XX4321 at EXAM0000123 on 24/12/2026 at 02:10 PM.-SBI"
                val sent = journal.receive("sent", sender, body)
                assertEquals("₹12,345.00 · NEFT successful", sent.extras.getCharSequence(Notification.EXTRA_TITLE))
                assertEquals("State Bank of India", sent.extras.getCharSequence(Notification.EXTRA_TEXT))
                assertEquals(body, sent.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
                val incoming = journal.receive("incoming", sender, "NEFT of Rs 500 credited to your A/c XX4218.-SBI")
                assertEquals("₹500 credited", incoming.extras.getCharSequence(Notification.EXTRA_TITLE))
                assertEquals("State Bank of India · ••4218", incoming.extras.getCharSequence(Notification.EXTRA_TEXT))
            }
        }
    }

    @Test fun expandedMessageKeepsTextBeyondTheCompactPreview() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val body = "First line.\n" + "A line in a long message.\n".repeat(24) + "Last line."
        PrivateMessageNotifications.post(app, sms = SmsArrival(1, 2, "+1234", body))

        val notices = shadowOf(app.getSystemService(NotificationManager::class.java))
        val notice = requireNotNull(notices.message(PrivateMessageNotifications.ID))
        assertEquals(body.take(512), notice.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertEquals(body, notice.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
    }

    @Test fun cardStatementUsesTheTotalAndDeadlineInTheCompactAlert() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val sender = "JK-ICICIT-S"
        val body = "ICICI Bank Credit Card XX4812 Statement is sent to m***@example.com. " +
            "Total of Rs 12,500.00 or minimum of Rs 580.00 is due by 28-DEC-26."
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            IncomingSmsJournal(app).use { journal ->
                journal.enqueue(ReceivedSms("bill-fixture", sender, body, 1, 9, 0, null), 2)
                journal.flushAndNotify(app)
            }
            val notices = shadowOf(app.getSystemService(NotificationManager::class.java))
            val alert = requireNotNull(notices.message(PrivateMessageNotifications.ID, sender))
            assertEquals("₹12,500.00 due · 28-DEC-26", alert.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertEquals("ICICI Bank · ••4812 · Min ₹580.00", alert.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertEquals(sender, alert.extras.getCharSequence(Notification.EXTRA_TITLE_BIG))
            assertEquals(body, alert.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
            assertEquals("New message", alert.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertNull(alert.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT))
        }
    }

    @Test fun railAlertsSummarizeTicketsAndRedactTravelDetailsOnTheLockScreen() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val booking = "PNR-0123456789\nTrn:12345 Dt:28-12-26 Dep.Time-07:05 Hrs. " +
            "Frm ABC to XYZ Cls:3A P1-B2,21"
        val cancellation = "PNR 0123456789 ticket cancelled. Amt 1,250.50 will be refunded within 3-7 days."
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            IncomingSmsJournal(app).use { journal ->
                val booked = journal.receive("rail-booked", "AX-IRSMSA-S", booking, pnr = "0123456789")
                assertEquals("Ticket booked · ABC → XYZ", booked.extras.getCharSequence(Notification.EXTRA_TITLE))
                assertEquals("28-12-26 07:05 · Train 12345 · B2/21 · PNR 0123456789",
                    booked.extras.getCharSequence(Notification.EXTRA_TEXT))
                assertEquals("AX-IRSMSA-S", booked.extras.getCharSequence(Notification.EXTRA_TITLE_BIG))
                assertEquals(booking, booked.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))

                val cancelled = journal.receive("rail-cancelled", "AX-IRCTCI-S", cancellation, pnr = "0123456789")
                assertEquals(1, app.getSystemService(NotificationManager::class.java).activeNotifications.size)
                assertEquals("Ticket cancelled · Refund 1,250.50", cancelled.extras.getCharSequence(Notification.EXTRA_TITLE))
                assertEquals("PNR 0123456789", cancelled.extras.getCharSequence(Notification.EXTRA_TEXT))
                assertEquals(cancellation, cancelled.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
                for ((alert, label) in listOf(booked to "Ticket booked", cancelled to "Ticket cancelled")) {
                    assertEquals(Notification.VISIBILITY_PRIVATE, alert.visibility)
                    val redacted = requireNotNull(alert.publicVersion)
                    assertEquals(label, redacted.extras.getCharSequence(Notification.EXTRA_TITLE))
                    assertNull(redacted.extras.getCharSequence(Notification.EXTRA_TEXT))
                    assertNull(redacted.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
                    assertTrue(redacted.actions.isNullOrEmpty())
                }

                NotificationPrivacy(app).setAudience(PreviewAudience.NOBODY)
                val hidden = journal.receive("rail-hidden", "AX-IRSMSA-S", booking)
                assertEquals("Open inbox to see", hidden.extras.getCharSequence(Notification.EXTRA_TEXT))
                assertEquals("Open inbox to see", hidden.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
                assertEquals("New message", hidden.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE))
            }
        }
    }

    @Test fun chartSurvivesTheNextRailwaySmsAndUpdatesOnlyItsOwnBooking() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        val sender = "JD-IRSMSA-S"
        val header = "PNR-0123456789\nTrn:12345\nDt:28-12-26 Dep.Time-07:05 Hrs.\nFrm ABC to XYZ\nCls:3A\n"
        val chart = header + "P1-B2,21\nBoarding allowed from ABC only\nChart Prepared\n" +
            "Url for coach position: https://example.org/coach\nFor Enquiry, please dial 139 IR-CRIS"
        val menu = "Dear Passenger, You can check on-board food menu options at: https://example.org/menu IR-CRIS"
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            IncomingSmsJournal(app).use { journal ->
                journal.enqueue(ReceivedSms("chart", sender, chart, 1, 9, 0, null), 2)
                journal.enqueue(ReceivedSms("menu", "JK-IRSMSA-S", menu, 2, 9, 0, null), 3)
                journal.flushAndNotify(app)
                val alerts = manager.activeNotifications.map { it.notification }
                assertEquals(setOf(chart, menu), alerts.map { it.extras.getString(Notification.EXTRA_BIG_TEXT) }.toSet())
                val ready = alerts.single { it.extras.getString(Notification.EXTRA_BIG_TEXT) == chart }
                assertEquals("Chart ready · ABC → XYZ", ready.extras.getString(Notification.EXTRA_TITLE))
                assertEquals("28-12-26, 07:05 · Train 12345", ready.extras.getString(Notification.EXTRA_TEXT))
                assertEquals(sender, ready.extras.getString(Notification.EXTRA_TITLE_BIG))
                assertEquals("Chart ready", ready.publicVersion.extras.getString(Notification.EXTRA_TITLE))
                assertNull(ready.publicVersion.extras.getString(Notification.EXTRA_TEXT))
                assertEquals(listOf("Mark as read", "Delete"), ready.actions.map { it.title.toString() })

                val forwarded = journal.receive("forward", "+15550101011", chart, pnr = "0123456789")
                assertEquals("Chart ready · ABC → XYZ", forwarded.extras.getString(Notification.EXTRA_TITLE))
                assertEquals("28-12-26, 07:05 · Train 12345", forwarded.extras.getString(Notification.EXTRA_TEXT))
                assertEquals("+15550101011", forwarded.extras.getString(Notification.EXTRA_TITLE_BIG))
                assertEquals(chart, forwarded.extras.getString(Notification.EXTRA_BIG_TEXT))

                val second = header.replace("0123456789", "9876543210").replace(" Dep.Time-07:05 Hrs.", "") +
                    "P1-B1,5 P2-B1,6 P3-B1,7 Chart Prepared"
                val group = journal.receive("group", sender, second, pnr = "9876543210")
                assertEquals("Chart ready · ABC → XYZ", group.extras.getString(Notification.EXTRA_TITLE))
                assertEquals("28-12-26 · Train 12345", group.extras.getString(Notification.EXTRA_TEXT))
                val failed = header + "P1-WL,2 Chart Prepared. Your tickets are not confirmed, automatic refund processed."
                val refund = journal.receive("refund", sender, failed, pnr = "0123456789")
                assertEquals("Ticket not confirmed · Refund processed", refund.extras.getString(Notification.EXTRA_TITLE))
                assertEquals(setOf(failed, second, menu, chart), manager.activeNotifications.map {
                    it.notification.extras.getString(Notification.EXTRA_BIG_TEXT)
                }.toSet())
                NotificationPrivacy(app).setAudience(PreviewAudience.NOBODY)
                assertTrue(manager.activeNotifications.isEmpty())
            }
        }
    }

    @Test fun deliveryAlertsUseCompactDetailsAndKeepTheExpandedBody() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notices = shadowOf(app.getSystemService(NotificationManager::class.java))
        val flipkart = "Out for Delivery: Cotton bath mat with tracking ID FMPP1010203040 from flipkart.com, " +
            "will be delivered today by an EKART Wish Master (call 07500001234, PIN 135)."
        val delhivery = "Vitamin tablets from PharmEasy (AWB 9140000000001) is out for delivery by agent 07500001234. " +
            "Share OTP 0417 for delivery - Delhivery"
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            IncomingSmsJournal(app).use { journal ->
                val packageAlert = journal.receive("courier-flipkart", "AX-FLPKRT-S", flipkart)
                assertEquals("Out for delivery · Flipkart", packageAlert.extras.getCharSequence(Notification.EXTRA_TITLE))
                assertEquals("Cotton bath mat · via Ekart · Courier 07500001234",
                    packageAlert.extras.getCharSequence(Notification.EXTRA_TEXT))
                assertEquals("AX-FLPKRT-S", packageAlert.extras.getCharSequence(Notification.EXTRA_TITLE_BIG))
                assertEquals(flipkart, packageAlert.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
                val call = packageAlert.actions.last()
                assertEquals("Call courier", call.title.toString())
                assertTrue(call.isAuthenticationRequired && call.actionIntent.isImmutable)
                val dial = shadowOf(call.actionIntent).savedIntent
                assertEquals(Intent.ACTION_DIAL, dial.action)
                assertEquals("tel:07500001234", dial.data.toString())

                val codeAlert = journal.receive("courier-code", "AX-DLHVRY-S", delhivery, PrivateMessageNotifications.OTP_ID)
                val compact = codeAlert.contentView.apply(app, FrameLayout(app))
                assertEquals("Out for delivery · PharmEasy",
                    compact.findViewById<TextView>(R.id.otp_notification_sender).text.toString())
                assertEquals("Vitamin tablets",
                    compact.findViewById<TextView>(R.id.otp_notification_delivery_detail).text.toString())
                assertEquals("0417", compact.findViewById<TextView>(R.id.otp_notification_code).text.toString())
                assertTrue(compact.findViewById<Button>(R.id.otp_notification_copy).hasOnClickListeners())
                assertTrue(compact.findViewById<Button>(R.id.otp_notification_delete).hasOnClickListeners())
                assertEquals("Call courier", codeAlert.actions.single().title.toString())

                val expanded = codeAlert.bigContentView.apply(app, FrameLayout(app))
                assertEquals(View.GONE, expanded.findViewById<TextView>(R.id.otp_notification_code).visibility)
                assertEquals(View.GONE, expanded.findViewById<TextView>(R.id.otp_notification_delivery_detail).visibility)
                assertEquals(delhivery, expanded.findViewById<TextView>(R.id.otp_notification_message).text.toString())

                for (alert in listOf(packageAlert, codeAlert)) {
                    assertEquals(Notification.VISIBILITY_PRIVATE, alert.visibility)
                    assertEquals("Out for delivery", alert.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE))
                    assertNull(alert.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT))
                    assertNull(alert.publicVersion.contentView)
                    assertTrue(alert.publicVersion.actions.isNullOrEmpty())
                }

                NotificationPrivacy(app).setAudience(PreviewAudience.NOBODY)
                val hidden = journal.receive("courier-hidden", "AX-DLHVRY-S", delhivery)
                assertEquals("Open inbox to see", hidden.extras.getCharSequence(Notification.EXTRA_TEXT))
                assertEquals("Open inbox to see", hidden.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
                assertEquals(listOf("Mark as read", "Delete"), hidden.actions.map { it.title.toString() })
                assertNull(notices.message(PrivateMessageNotifications.OTP_ID, "AX-DLHVRY-S"))
            }
        }
    }

    @Test
    @Config(sdk = [28, 34])
    fun newOtpChannelInheritsAQuietSharedSmsChannel() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            PrivateMessageNotifications.CHANNEL, "Incoming messages", NotificationManager.IMPORTANCE_LOW
        ).apply { setSound(null, null) })

        PrivateMessageNotifications.post(app, OtpArrival(SmsArrival(1, 2, "+1234", "OTP: 004281"), "004281"))

        val otp = requireNotNull(shadowOf(manager).message(PrivateMessageNotifications.OTP_ID))
        assertEquals(PrivateMessageNotifications.OTP_CHANNEL, otp.channelId)
        val channel = manager.getNotificationChannel(otp.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertNull(channel.sound)
    }

    @Test fun selectedSendersKeepAnAlertWithoutTheBodyOrOtp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CONTACTS)
        val number = "+15550100111"
        val contacts = ContactProvider().apply { people = listOf(Person(5, "Mira", number, null)) }
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, contacts)
        val notices = shadowOf(app.getSystemService(NotificationManager::class.java))
        val privacy = NotificationPrivacy(app)
        val text = SmsArrival(1, 2, number, "OTP: 012345")
        val otp = OtpArrival(text, "012345")
        PrivateMessageNotifications.post(app, otp)
        assertNotNull(notices.message(PrivateMessageNotifications.OTP_ID, number))

        assertTrue(privacy.addNumber("+1 (555) 010-0111"))
        privacy.setAudience(PreviewAudience.EXCEPT)
        assertNull(notices.message(PrivateMessageNotifications.OTP_ID, number))
        PrivateMessageNotifications.post(app, otp)
        val redacted = requireNotNull(notices.message(PrivateMessageNotifications.ID, number))
        assertEquals(PrivateMessageNotifications.CHANNEL, redacted.channelId)
        assertEquals("Message from Mira", redacted.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals("Open inbox to see", redacted.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertEquals("Open inbox to see", redacted.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        assertNull(notices.message(PrivateMessageNotifications.OTP_ID, number))

        val other = SmsArrival(3, 4, "+15550100222", "Other sender preview")
        PrivateMessageNotifications.post(app, sms = other)
        assertEquals(other.body, notices.message(PrivateMessageNotifications.ID, other.address)?.extras?.getCharSequence(Notification.EXTRA_TEXT))
        privacy.setAudience(PreviewAudience.NOBODY)
        PrivateMessageNotifications.post(app, sms = other)
        assertEquals("Open inbox to see", notices.message(PrivateMessageNotifications.ID, other.address)?.extras?.getCharSequence(Notification.EXTRA_TEXT))
        val business = SmsArrival(5, 6, "AX-SHOP-S", "Business update")
        assertFalse(privacy.addNumber(business.address))
        privacy.setAudience(PreviewAudience.EXCEPT)
        PrivateMessageNotifications.post(app, sms = business)
        assertEquals(business.body, notices.message(PrivateMessageNotifications.ID, business.address)?.extras?.getCharSequence(Notification.EXTRA_TEXT))
        privacy.setAudience(PreviewAudience.EVERYONE)
        PrivateMessageNotifications.post(app, otp)
        assertNotNull(notices.message(PrivateMessageNotifications.OTP_ID, number))
        privacy.setSilent(true)
        PrivateMessageNotifications.post(app, sms = other)
        assertNull(notices.message(PrivateMessageNotifications.ID, other.address))
    }

    @Test fun oldPreviewSettingsMigrateToAudienceAndKeepOnlyPhoneExceptions() {
        val prefs = app.getSharedPreferences("notification_privacy", Context.MODE_PRIVATE)
        prefs.edit().putStringSet("senders", setOf("+15550100111", "id:Paytm")).commit()
        val privacy = NotificationPrivacy(app)
        assertEquals(PreviewAudience.EXCEPT, privacy.audience)
        assertEquals(setOf("+15550100111"), privacy.senders)
        assertTrue(privacy.hidePreview("+1 (555) 010-0111"))
        assertFalse(privacy.hidePreview("AX-PAYTMB-S"))
        prefs.edit().putBoolean("hide_previews", true).commit()
        assertEquals(PreviewAudience.NOBODY, privacy.audience)
        assertTrue(privacy.hidePreview("AX-PAYTMB-S"))
        privacy.setAudience(PreviewAudience.EVERYONE)
        assertFalse(privacy.hidePreview("+15550100111"))
    }

    @Test fun archiveSavedDuringContactLookupRedactsTheInFlightAlert() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CONTACTS)
        app.getSharedPreferences("archive", Context.MODE_PRIVATE).edit().putBoolean("locked", true).apply()
        val sms = SmsArrival(1, 10, "+1234", "OTP: 004281")
        val lookupStarted = CountDownLatch(1)
        val publish = CountDownLatch(1)
        val contacts = ContactProvider().apply {
            people = listOf(Person(5, "Mira", sms.address, null))
            beforeQuery = {
                lookupStarted.countDown()
                check(publish.await(5, TimeUnit.SECONDS))
            }
        }
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, contacts)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val alert = worker.submit { PrivateMessageNotifications.post(app, OtpArrival(sms, "004281")) }
            assertTrue(lookupStarted.await(5, TimeUnit.SECONDS))
            openPhoneInbox(listOf(PhoneSms(sms.id, sms.address, sms.body, sms.received, false, true)), "").use { inbox ->
                inbox.setMailbox(sms.address, Mailbox.ARCHIVE)
                PrivateMessageNotifications.updateArchive(app) {
                    app.getSharedPreferences("phone", Context.MODE_PRIVATE).edit().putString("changes", inbox.phoneChanges()).apply()
                }
            }
            publish.countDown()
            alert.get(5, TimeUnit.SECONDS)
            val notices = shadowOf(app.getSystemService(NotificationManager::class.java))
            assertNull(notices.message(PrivateMessageNotifications.OTP_ID))
            val hidden = requireNotNull(notices.message(PrivateMessageNotifications.ID))
            assertEquals("New message", hidden.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertNull(hidden.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertTrue(hidden.actions.isNullOrEmpty())
        } finally {
            publish.countDown()
            worker.shutdownNow()
        }
    }

    @Test fun promotionalDeliveryIsStoredSilentlyAndRegularDeliveryCanNotify() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, delivery(9, "Flash sale! ", "Save 30% off.")))
            assertTrue(manager.activeNotifications.isEmpty())
            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, delivery(9)))
            assertNotNull(shadowOf(manager).message(PrivateMessageNotifications.ID))
            provider.db.rawQuery("SELECT body FROM sms ORDER BY _id", null).use {
                assertTrue(it.moveToFirst())
                assertEquals("Flash sale! Save 30% off.", it.getString(0))
                assertTrue(it.moveToNext())
                assertEquals("Meet at 6", it.getString(0))
            }
        }
    }

    @Test fun otpNoticeRequiresUnlockAndCopiesOnlyTheMatchingProviderCode() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_SMS)
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            val body = "OTP: 004281. Use it to verify your account."
            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app,
                delivery(9, "OTP: 004281. ", "Use it to verify your account.")))
            val manager = app.getSystemService(NotificationManager::class.java)
            val otp = requireNotNull(shadowOf(manager).message(PrivateMessageNotifications.OTP_ID))
            assertEquals(Notification.VISIBILITY_PRIVATE, otp.visibility)
            val redacted = requireNotNull(otp.publicVersion)
            assertEquals(otp.channelId, redacted.channelId)
            assertEquals("New message", redacted.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertNull(redacted.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertNull(redacted.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
            assertNull(redacted.contentView)
            assertNull(redacted.bigContentView)
            assertNull(redacted.headsUpContentView)
            assertTrue(redacted.actions.isNullOrEmpty())
            assertEquals("+1234", otp.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertNull(otp.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertTrue(otp.actions.isNullOrEmpty())
            val parent = FrameLayout(app)
            val collapsed = requireNotNull(otp.contentView).apply(app, parent)
            val expanded = requireNotNull(otp.bigContentView).apply(app, parent)
            val headsUp = requireNotNull(otp.headsUpContentView).apply(app, parent)
            for (view in listOf(collapsed, expanded, headsUp)) {
                val sender = view.findViewById<TextView>(R.id.otp_notification_sender)
                assertEquals(View.VISIBLE, sender.visibility)
                assertEquals("+1234", sender.text.toString())
                assertTrue(view.findViewById<Button>(R.id.otp_notification_copy).hasOnClickListeners())
                assertTrue(view.findViewById<Button>(R.id.otp_notification_delete).hasOnClickListeners())
            }
            for (view in listOf(collapsed, headsUp)) {
                val code = view.findViewById<TextView>(R.id.otp_notification_code)
                assertEquals(View.VISIBLE, code.visibility)
                assertEquals("004281", code.text.toString())
                assertEquals(View.GONE, view.findViewById<TextView>(R.id.otp_notification_message).visibility)
            }
            val number = collapsed.findViewById<TextView>(R.id.otp_notification_code)
            assertTrue(number.textSize > expanded.findViewById<TextView>(R.id.otp_notification_message).textSize)
            val expandedCode = expanded.findViewById<TextView>(R.id.otp_notification_code)
            assertEquals(View.GONE, expandedCode.visibility)
            assertTrue(expandedCode.text.isNullOrEmpty())
            val message = expanded.findViewById<TextView>(R.id.otp_notification_message)
            assertEquals(View.VISIBLE, message.visibility)
            assertEquals(body, message.text.toString())

            val copyButton = collapsed.findViewById<Button>(R.id.otp_notification_copy)
            val deleteButton = collapsed.findViewById<Button>(R.id.otp_notification_delete)
            assertEquals("Copy", copyButton.text.toString())
            assertEquals("Delete", deleteButton.text.toString())
            assertNotNull(copyButton.compoundDrawables[1])
            assertNotNull(deleteButton.compoundDrawables[1])
            assertTrue(copyButton.textSize < number.textSize && deleteButton.textSize < number.textSize)
            assertEquals("Copy OTP", copyButton.contentDescription)
            assertEquals("Delete message", deleteButton.contentDescription)
            assertTrue(headsUp.findViewById<Button>(R.id.otp_notification_copy).performClick())
            val click = requireNotNull(shadowOf(app).nextStartedActivity)
            assertEquals(ComponentName(app, CopyOtpActivity::class.java), click.component)
            assertFalse(app.packageManager.getActivityInfo(requireNotNull(click.component), 0).exported)
            val code = requireNotNull(app.readOtpToCopy(click))
            copyOtp(app, code)
            val clip = requireNotNull(app.getSystemService(ClipboardManager::class.java).primaryClip)
            assertEquals("004281", clip.getItemAt(0).text)
            assertTrue(clip.description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))

            openPhoneInbox(listOf(PhoneSms(1, "+1234", body, 1, false, true)), "").use { inbox ->
                inbox.setMailbox("+1234", Mailbox.ARCHIVE)
                app.getSharedPreferences("phone", Context.MODE_PRIVATE).edit().putString("changes", inbox.phoneChanges()).apply()
            }
            val archive = app.getSharedPreferences("archive", Context.MODE_PRIVATE)
            archive.edit().putBoolean("locked", true).apply()
            assertNull(app.readOtpToCopy(click))
            app.getSystemService(NotificationManager::class.java).cancelAll()
            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, delivery(9, "OTP: ", "212345")))
            assertNull(shadowOf(manager).message(PrivateMessageNotifications.OTP_ID))
            val lockedArchiveNotice = requireNotNull(shadowOf(manager).message(PrivateMessageNotifications.ID))
            assertEquals("New message", lockedArchiveNotice.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertNull(lockedArchiveNotice.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertTrue(lockedArchiveNotice.actions.isNullOrEmpty())
            archive.edit().putBoolean("locked", false).apply()

            provider.db.execSQL("UPDATE sms SET body='OTP: 987654'")
            assertNull(app.readOtpToCopy(click))
            provider.db.delete("sms", null, null)
            assertNull(app.readOtpToCopy(click))
        }
    }

    @Test fun journalNotifiesSeveralSendersAndEachCardHasAnExactPrivateTarget() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_SMS)
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        val friend = "+15550100111"
        val store = "AX-DLHVRY-S"
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            IncomingSmsJournal(app).use { journal ->
                journal.enqueue(ReceivedSms("one", friend, "See you later", 10, 9, 0, null), 11)
                journal.enqueue(ReceivedSms("two", store, "Your delivery update", 12, 9, 0, null), 13)
                journal.enqueue(ReceivedSms("three", friend, "OTP: 004281", 14, 9, 0, null), 15)
                journal.flushAndNotify(app)
            }
            val personal = requireNotNull(manager.message(PrivateMessageNotifications.ID, friend))
            assertEquals("See you later", personal.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertNotNull(manager.message(PrivateMessageNotifications.ID, store))
            assertNotNull(manager.message(PrivateMessageNotifications.OTP_ID, friend))
            assertEquals(3, manager.size())

            val launch = shadowOf(personal.contentIntent).savedIntent
            val target = requireNotNull(launch.component)
            assertTrue(personal.contentIntent.isImmutable)
            assertEquals(noticeInboxComponent(app), target.className)
            assertFalse(app.packageManager.getActivityInfo(target, 0).exported)
            assertEquals(SmsArrival(1, 11, friend, "See you later"), app.readNotifiedSms(launch))
            provider.db.execSQL("UPDATE sms SET body='Changed' WHERE _id=1")
            assertNull(app.readNotifiedSms(launch))
        }
    }

    @Test fun hiddenPreviewsOpenTheNewestMessageWhenAnOtpSharesItsSlot() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_SMS)
        NotificationPrivacy(app).setAudience(PreviewAudience.NOBODY)
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            IncomingSmsJournal(app).use { journal ->
                journal.enqueue(ReceivedSms("one", "+1234", "First", 10, 9, 0, null), 11)
                journal.enqueue(ReceivedSms("two", "+1234", "OTP: 004281", 12, 9, 0, null), 13)
                journal.enqueue(ReceivedSms("three", "+1234", "Latest", 14, 9, 0, null), 15)
                journal.flushAndNotify(app)
            }
            val card = requireNotNull(manager.message(PrivateMessageNotifications.ID))
            assertNull(manager.message(PrivateMessageNotifications.OTP_ID))
            assertEquals("Latest", app.readNotifiedSms(shadowOf(card.contentIntent).savedIntent)?.body)
            assertEquals(3, provider.readFlags().size)
        }
    }

    @Test fun blockedUndoChannelLeavesTheOriginalSmsAndAlertIntact() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_SMS)
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("message_actions", "Message actions", NotificationManager.IMPORTANCE_NONE))
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, delivery(9)))
            val card = requireNotNull(shadowOf(manager).message(PrivateMessageNotifications.ID))
            val delete = shadowOf(card.actions.last().actionIntent).savedIntent
            assertFalse(PendingNoticeDeletes.stage(app, delete, 100L))
            PendingNoticeDeletes.finishDue(app, 100L + PendingNoticeDeletes.WINDOW_MS)
            assertEquals("Meet at 6", app.readNotifiedSms(delete)?.body)
            assertNotNull(shadowOf(manager).message(PrivateMessageNotifications.ID))
            assertTrue(manager.activeNotifications.none { it.id == PendingNoticeDeletes.UNDO_ID })
        }
    }

    @Test fun otpNotificationDeleteStagesWithoutAnActivityAndExpiresOnlyItsProviderRow() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_SMS)
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, delivery(9)))
            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, delivery(9, "OTP: ", "004281")))
            val notice = requireNotNull(manager.message(PrivateMessageNotifications.OTP_ID))
            val view = requireNotNull(notice.contentView).apply(app, FrameLayout(app))
            val component = ComponentName(app, DeleteNotifiedSmsReceiver::class.java)
            assertFalse(app.packageManager.getReceiverInfo(component, 0).exported)
            // Robolectric does not register manifest receivers without intent filters.
            val receiver = DeleteNotifiedSmsReceiver()
            app.registerReceiver(receiver, IntentFilter(), Context.RECEIVER_NOT_EXPORTED)
            try {
                assertTrue(view.findViewById<Button>(R.id.otp_notification_delete).performClick())
                assertNull(shadowOf(app).nextStartedActivity)
                assertTrue(shadowOf(app).broadcastIntents.any { it.component == component })
                shadowOf(Looper.getMainLooper()).idle()
                transportIo.submit {}.get(5, TimeUnit.SECONDS)
            } finally {
                app.unregisterReceiver(receiver)
            }

            assertNull(manager.message(PrivateMessageNotifications.OTP_ID))
            assertNotNull(manager.message(PrivateMessageNotifications.ID))
            val status = manager.activeNotifications.single { it.id == PendingNoticeDeletes.UNDO_ID }.notification
            assertEquals("Deleted", status.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertNull(status.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertEquals("Undo", status.actions.single().title.toString())
            assertEquals(2, provider.readFlags().size)
            val job = app.getSystemService(JobScheduler::class.java).allPendingJobs.single {
                it.service.className == FinishNoticeDeletesJob::class.java.name
            }
            assertTrue(job.isPersisted)

            val deadline = requireNotNull(shadowOf(status.actions.single().actionIntent)
                .savedIntent.data?.getQueryParameter("deadline")).toLong()
            // The recovery worker reads the durable queue. Its result does not depend on the original notification.
            app.getSystemService(NotificationManager::class.java).cancelAll()
            PendingNoticeDeletes.finishDue(app, deadline)
            provider.db.rawQuery("SELECT body FROM sms", null).use {
                assertTrue(it.moveToFirst())
                assertEquals("Meet at 6", it.getString(0))
                assertFalse(it.moveToNext())
            }
            PendingNoticeDeletes.finishDue(app, deadline + 1)
            assertEquals(1, provider.readFlags().size)
        }
    }

    @Test fun notificationUndoPreservesMessageIdentityAndStaleActionsLeaveNewerAlertsAlone() {
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        roles.addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_SMS)
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        ReceivingProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, delivery(9)))
            val first = requireNotNull(manager.message(PrivateMessageNotifications.ID))
            assertEquals(listOf("Mark as read", "Delete"), first.actions.map { it.title.toString() })
            assertTrue(first.actions.all { it.isAuthenticationRequired && it.actionIntent.isImmutable })

            assertEquals(Activity.RESULT_OK, IncomingSmsReceiver.storeDelivery(app, delivery(9, "Meet ", "at 7")))
            val mark = shadowOf(first.actions.first().actionIntent).savedIntent
            assertEquals(ComponentName(app, MarkNotifiedSmsReadReceiver::class.java), mark.component)
            assertFalse(app.packageManager.getReceiverInfo(requireNotNull(mark.component), 0).exported)
            assertTrue(app.markNotifiedSmsRead(mark))
            assertEquals(listOf(1, 0), provider.readFlags())
            val current = requireNotNull(manager.message(PrivateMessageNotifications.ID))
            assertEquals("Meet at 7", current.extras.getCharSequence(Notification.EXTRA_TEXT))

            val delete = shadowOf(current.actions.last().actionIntent).savedIntent
            val target = app.readNotifiedSms(delete)
            assertEquals(ComponentName(app, DeleteNotifiedSmsReceiver::class.java), delete.component)
            val now = 100_000L
            provider.db.execSQL("UPDATE sms SET locked=1 WHERE _id=2")
            assertFalse(PendingNoticeDeletes.stage(app, delete, now))
            provider.db.execSQL("UPDATE sms SET locked=0, body='Replacement' WHERE _id=2")
            assertFalse(PendingNoticeDeletes.stage(app, delete, now))
            provider.db.execSQL("UPDATE sms SET body='Meet at 7' WHERE _id=2")
            roles.removeHeldRole(RoleManager.ROLE_SMS)
            assertFalse(PendingNoticeDeletes.stage(app, delete, now))
            roles.addHeldRole(RoleManager.ROLE_SMS)

            assertTrue(PendingNoticeDeletes.stage(app, delete, now))
            assertFalse(PendingNoticeDeletes.stage(app, delete, now))
            assertNull(manager.message(PrivateMessageNotifications.ID))
            val status = manager.activeNotifications.single { it.id == PendingNoticeDeletes.UNDO_ID }.notification
            val undo = shadowOf(status.actions.single().actionIntent).savedIntent
            assertTrue(PendingNoticeDeletes.undo(app, undo, now + 1))
            PendingNoticeDeletes.finishDue(app, now + PendingNoticeDeletes.WINDOW_MS)
            assertEquals(target, app.readNotifiedSms(delete))
            assertEquals(listOf(1, 0), provider.readFlags())

            val later = now + PendingNoticeDeletes.WINDOW_MS + 1
            assertTrue(PendingNoticeDeletes.stage(app, delete, later))
            assertFalse(PendingNoticeDeletes.undo(app, undo, later + 1))
            roles.removeHeldRole(RoleManager.ROLE_SMS)
            PendingNoticeDeletes.finishDue(app, later + PendingNoticeDeletes.WINDOW_MS)
            roles.addHeldRole(RoleManager.ROLE_SMS)
            PendingNoticeDeletes.finishDue(app, later + PendingNoticeDeletes.WINDOW_MS + 1)
            assertEquals(listOf(1, 0), provider.readFlags())
        }
    }

    private class ReceivingProvider : ContentProvider(), AutoCloseable {
        val db = SQLiteDatabase.create(null).apply {
            execSQL("""CREATE TABLE sms(_id INTEGER PRIMARY KEY, address TEXT, body TEXT, date INTEGER,
                date_sent INTEGER, sub_id INTEGER, protocol INTEGER, service_center TEXT, read INTEGER, seen INTEGER,
                type INTEGER DEFAULT 1, thread_id INTEGER DEFAULT 0, locked INTEGER DEFAULT 0)""")
        }
        fun readFlags(): List<Int> = db.rawQuery("SELECT read FROM sms ORDER BY _id", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) }
        }
        var loseAcknowledgement = false
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            check(uri == Sms.Inbox.CONTENT_URI || uri == Sms.CONTENT_URI)
            return db.query("sms", projection, selection, selectionArgs, null, null, sortOrder)
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            check(uri == Sms.Inbox.CONTENT_URI)
            val id = db.insertOrThrow("sms", null, values)
            if (loseAcknowledgement) { loseAcknowledgement = false; error("Simulated crash after provider write") }
            return ContentUris.withAppendedId(uri, id)
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            check(uri == Sms.CONTENT_URI)
            return db.update("sms", values, selection, selectionArgs)
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            check(uri == Sms.CONTENT_URI && !selection.isNullOrBlank())
            return db.delete("sms", selection, selectionArgs)
        }
        override fun close() = db.close()
    }
}
