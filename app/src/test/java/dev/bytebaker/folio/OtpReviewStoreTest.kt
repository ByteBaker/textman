package dev.bytebaker.folio

import android.Manifest
import android.app.Application
import android.app.role.RoleManager
import android.provider.Telephony.Sms
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import uniffi.organizer.CleanupCandidate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OtpReviewStoreTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val roles = shadowOf(app.getSystemService(RoleManager::class.java))
    private val store = OtpReviewStore(app)
    private val body = "Your OTP is 009233."
    private val first = 4_500_000_000L

    @Before fun grantReadAccess() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
    }

    private fun seed(provider: SyntheticSmsProvider, count: Int): List<CleanupCandidate> {
        ShadowContentResolver.registerProviderInternal("sms", provider)
        return (0 until count).map { i ->
            val id = first + i
            provider.add(id, "Office", body, 15L, Sms.MESSAGE_TYPE_INBOX, 0)
            CleanupCandidate(id, "Office", body, 15L)
        }
    }

    private fun remaining() = PhoneSmsStore(app).read().map { it.id }.toSet()

    @Test fun reviewIsReadOnlyWithoutRoleAndGuardsAnAuthorizedWrite() = runBlocking {
        SyntheticSmsProvider(writable = true).use { provider ->
            val candidates = seed(provider, 5)
            provider.add(first + 4, "Office", body, 15L, Sms.MESSAGE_TYPE_INBOX, 1, locked = 1)
            val reviewed = store.review(candidates)
            assertTrue(reviewed.last().locked)
            assertEquals(OtpDeleteResult(emptySet(), 0, 0, 5),
                store.deleteConfirmed(reviewed, stillCurrent = { true }, isProtected = { false }))
            roles.addHeldRole(RoleManager.ROLE_SMS)
            // Reuse an ID and change another row's lock after the preview. An identical
            // newer arrival with an unreviewed ID must also survive the confirmed batch.
            provider.add(first + 1, "Office", "Appointment confirmed.", 15L, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(first + 2, "Office", body, 15L, Sms.MESSAGE_TYPE_INBOX, 0, locked = 1)
            provider.add(first + 5, "Office", body, 15L, Sms.MESSAGE_TYPE_INBOX, 0)
            val outcome = store.deleteConfirmed(reviewed, { true }, { sms -> sms.id == first + 3 })
            assertEquals(OtpDeleteResult(setOf(first), 4, 0, 0), outcome)
            assertEquals((1..5).map { first + it }.toSet(), remaining())
            // The selected ID that was successfully removed cannot remove any neighbour on retry.
            assertEquals(OtpDeleteResult(emptySet(), 1, 0, 0),
                store.deleteConfirmed(reviewed.take(1), { true }, { false }))
        }
    }

    @Test fun stopsOnSourceOrRoleLossAndReportsConfirmedProgress() = runBlocking {
        SyntheticSmsProvider(writable = true).use { provider ->
            val reviewed = store.review(seed(provider, 3))
            roles.addHeldRole(RoleManager.ROLE_SMS)
            assertEquals(OtpDeleteResult(emptySet(), 0, 0, 3),
                store.deleteConfirmed(reviewed, { false }, { false }))
            val result = store.deleteConfirmed(reviewed, { true }) { sms ->
                if (sms.id == first + 1) roles.removeHeldRole(RoleManager.ROLE_SMS)
                false
            }
            assertEquals(OtpDeleteResult(setOf(first), 0, 0, 2), result)
            assertEquals(setOf(first + 1, first + 2), remaining())
        }
    }

    @Test fun providerFailureLeavesTheUnattemptedRemainder() = runBlocking {
        SyntheticSmsProvider().use { provider ->
            roles.addHeldRole(RoleManager.ROLE_SMS)
            val reviewed = store.review(seed(provider, 2))
            val result = store.deleteConfirmed(reviewed, { true }, { false })
            assertEquals(OtpDeleteResult(emptySet(), 0, 1, 1), result)
            assertEquals(setOf(first, first + 1), remaining())
        }
    }
}
