package dev.bytebaker.folio

import android.Manifest
import android.app.job.JobScheduler
import android.app.role.RoleManager
import android.provider.Telephony.Sms
import android.telephony.TelephonyManager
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OtpCleanupJobTest {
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
