package dev.bytebaker.folio

import android.Manifest
import android.app.job.JobScheduler
import android.app.role.RoleManager
import android.provider.Telephony.Sms
import android.telephony.TelephonyManager
import dev.bytebaker.folio.transport.OtpArrival
import dev.bytebaker.folio.transport.PrivateMessageNotifications
import dev.bytebaker.folio.transport.SmsArrival
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.util.concurrent.TimeUnit
import uniffi.organizer.openPhoneInbox

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OtpCleanupJobTest {
    @Test fun hourlyExpiryCanKeepOlderOtpsAndStarredMessages() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS, Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        app.getSharedPreferences("otp_cleanup", 0).edit().putLong("days", 7).commit()
        val schedule = OtpCleanupSchedule(app)
        assertEquals(OtpExpiry(OtpRetention.WEEK), schedule.expiry)
        val enabledAt = 100_000L
        val hour = TimeUnit.HOURS.toMillis(1)
        assertTrue(schedule.setRetention(OtpRetention.HOUR, newOnly = true, now = enabledAt))
        assertTrue(schedule.setRetention(OtpRetention.SIX_HOURS, newOnly = true, now = enabledAt + 10))
        assertTrue(schedule.setRetention(OtpRetention.HOUR, newOnly = true, now = enabledAt + 20))
        assertEquals(OtpExpiry(OtpRetention.HOUR, enabledAt), OtpCleanupSchedule(app).expiry)

        SyntheticSmsProvider(writable = true).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "EXSHOP", "OTP: 041728", enabledAt - 1, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(2, "EXSHOP", "OTP: 048298", enabledAt, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(3, "EXSHOP", "OTP: 041725", enabledAt, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(4, "EXSHOP", "OTP: 079021", enabledAt + 1, Sms.MESSAGE_TYPE_INBOX, 0)
            val phone = PhoneSmsStore(app)
            openPhoneInbox(phone.read(), "").use { inbox ->
                assertTrue(inbox.setStars(listOf(3L), true))
                assertEquals(setOf(1L, 2L, 4L), inbox.otpCandidates(Long.MAX_VALUE).map { it.id }.toSet())
                assertEquals(setOf(1L, 2L, 4L), inbox.businessCleanupCandidates().map { it.id }.toSet())
                app.getSharedPreferences("phone", 0).edit().putString("changes", inbox.phoneChanges()).commit()
            }
            PrivateMessageNotifications.clear(app)
            PrivateMessageNotifications.post(app, OtpArrival(SmsArrival(2, enabledAt, "EXSHOP", "OTP: 048298"), "048298"))
            assertEquals(0, schedule.clean(enabledAt + hour - 1))
            assertEquals(setOf(2L), PrivateMessageNotifications.activeMessageIds(app))
            assertEquals(1, schedule.clean(enabledAt + hour))
            assertTrue(PrivateMessageNotifications.activeMessageIds(app).isEmpty())
            assertEquals(setOf(1L, 3L, 4L), phone.read().map { it.id }.toSet())
        }
    }

    @Test fun cleanupProtectsAnArchivedAliasEvenIfTheOldSpellingIsAbsent() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        shadowOf(app.getSystemService(TelephonyManager::class.java)).setSimCountryIso("us")
        val saved = """{"categories":{},"stars":[],"opened":[],"mailboxes":{"2025550123":"Archive"}}"""
        app.getSharedPreferences("phone", android.content.Context.MODE_PRIVATE).edit().putString("changes", saved).apply()
        val cleaner = OtpCleanupSchedule(app)
        assertTrue(cleaner.setRetention(OtpRetention.WEEK))
        SyntheticSmsProvider(writable = true).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "+12025550123", "OTP: 009233", 1, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(2, "+12025550143", "OTP: 009233", 2, Sms.MESSAGE_TYPE_INBOX, 0)
            assertEquals(1, cleaner.clean(TimeUnit.DAYS.toMillis(7) + 10))
            assertEquals(listOf(1L), PhoneSmsStore(app).read().map { it.id })
        }
    }

    @Test fun automaticCleanupRequiresOptInAndDeletesOnlyExpiredUnlockedOtpNotices() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        val jobs = app.getSystemService(JobScheduler::class.java)
        val cleaner = OtpCleanupSchedule(app)
        val cutoff = 100_000L
        val now = cutoff + TimeUnit.DAYS.toMillis(7)
        val body = "Your OTP is 009233."
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        roles.addHeldRole(RoleManager.ROLE_SMS)
        SyntheticSmsProvider(writable = true).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Office", body, cutoff, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(2, "Office", body, cutoff + 1, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(3, "Office", body, cutoff - 1, Sms.MESSAGE_TYPE_INBOX, 1, locked = 1)
            provider.add(4, "Office", "Ride scheduled. OTP: 009233.", cutoff, Sms.MESSAGE_TYPE_INBOX, 0)

            assertEquals(OtpRetention.OFF, cleaner.retention)
            assertEquals(0, cleaner.clean(now))
            assertEquals(4, PhoneSmsStore(app).read().size)
            assertTrue(cleaner.setRetention(OtpRetention.WEEK))
            val scheduled = jobs.allPendingJobs.single { it.service.className == OtpCleanupJob::class.java.name }
            assertTrue(scheduled.isPeriodic && scheduled.isPersisted)
            assertEquals(OtpRetention.WEEK, OtpCleanupSchedule(app).retention)

            roles.removeHeldRole(RoleManager.ROLE_SMS)
            assertEquals(0, cleaner.clean(now))
            roles.addHeldRole(RoleManager.ROLE_SMS)
            assertEquals(1, cleaner.clean(now))
            assertEquals(setOf(2L, 3L, 4L), PhoneSmsStore(app).read().map { it.id }.toSet())

            assertTrue(cleaner.setRetention(OtpRetention.OFF))
            assertTrue(jobs.allPendingJobs.none { it.service.className == OtpCleanupJob::class.java.name })
            assertEquals(0, cleaner.clean(now + TimeUnit.DAYS.toMillis(1)))
            assertEquals(3, PhoneSmsStore(app).read().size)
        }
    }
}
