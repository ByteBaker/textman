package dev.bytebaker.folio

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.organizer.otpCleanupCandidates
import uniffi.organizer.savedArchivedSenders
import java.util.concurrent.TimeUnit

internal enum class OtpRetention(val hours: Long, val label: String) {
    OFF(0, "Off"), HOUR(1, "After 1 hour"), SIX_HOURS(6, "After 6 hours"), DAY(24, "After 1 day"),
    WEEK(7L * 24, "After 7 days"), MONTH(30L * 24, "After 30 days"), QUARTER(90L * 24, "After 90 days"),
}

internal data class OtpExpiry(val retention: OtpRetention, val startsAt: Long = 0L) {
    val newOnly get() = startsAt > 0
}

internal class OtpCleanupSchedule(private val app: Context) {
    private val prefs = app.getSharedPreferences("otp_cleanup", Context.MODE_PRIVATE)
    private val phonePrefs = app.getSharedPreferences("phone", Context.MODE_PRIVATE)
    private val scheduler = app.getSystemService(JobScheduler::class.java)

    val expiry: OtpExpiry get() = synchronized(prefs) {
        val hours = prefs.getLong("hours", prefs.getLong("days", 0) * 24)
        val retention = OtpRetention.entries.firstOrNull { it.hours == hours } ?: OtpRetention.OFF
        OtpExpiry(retention, prefs.getLong("starts_at", 0))
    }
    val retention get() = expiry.retention

    fun setRetention(value: OtpRetention, newOnly: Boolean = false, now: Long = System.currentTimeMillis()): Boolean = synchronized(prefs) {
        val previous = expiry
        val startsAt = if (value != OtpRetention.OFF && newOnly) previous.startsAt.takeIf { it > 0 } ?: now else 0
        if (value != OtpRetention.OFF && !schedule(value)) return@synchronized false
        val stored = prefs.savePolicy(previous, OtpExpiry(value, startsAt)) {
            putLong("hours", it.retention.hours).putLong("starts_at", it.startsAt).remove("days")
        }
        if (value == OtpRetention.OFF && stored) scheduler.cancel(JOB_ID)
        if (!stored) {
            if (previous.retention == OtpRetention.OFF) scheduler.cancel(JOB_ID) else schedule(previous.retention)
        }
        stored
    }

    fun ensureScheduled() = synchronized(prefs) {
        val current = retention
        if (current != OtpRetention.OFF) schedule(current)
    }

    private fun schedule(retention: OtpRetention): Boolean = try {
        val interval = if (retention.hours < 24) TimeUnit.MINUTES.toMillis(15) else TimeUnit.HOURS.toMillis(6)
        scheduler.getPendingJob(JOB_ID)?.intervalMillis == interval || scheduler.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(app, OtpCleanupJob::class.java))
                .setPeriodic(interval).setPersisted(true).build(),
        ) == JobScheduler.RESULT_SUCCESS
    } catch (_: RuntimeException) {
        false
    }

    suspend fun clean(now: Long = System.currentTimeMillis()): Int = withContext(Dispatchers.IO) {
        val policy = expiry
        if (policy.retention == OtpRetention.OFF || !OtpReviewStore(app).canDelete()) return@withContext 0
        val saved = phonePrefs.getString("changes", null).orEmpty()
        val store = PhoneSmsStore(app)
        val cutoff = now - TimeUnit.HOURS.toMillis(policy.retention.hours)
        val messages = store.readUnlockedIncomingThrough(cutoff, policy.startsAt)
        val aliases = PhoneNumberGrouping.read(app).aliases(messages, savedArchivedSenders(saved))
        val eligible = otpCleanupCandidates(messages, saved, cutoff, aliases)
        store.deleteSelected(eligible) {
            expiry == policy && phonePrefs.getString("changes", null).orEmpty() == saved
        }
    }

    private companion object { const val JOB_ID = 0x4f5450 }
}

class OtpCleanupJob : JobService() {
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = CoroutineScope(Dispatchers.Main).launch {
            val retry = try {
                OtpCleanupSchedule(applicationContext).clean()
                false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                true
            }
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return OtpCleanupSchedule(applicationContext).retention != OtpRetention.OFF
    }

    override fun onDestroy() {
        running?.cancel()
        super.onDestroy()
    }
}
