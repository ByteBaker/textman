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

internal enum class OtpRetention(val days: Long, val label: String) {
    OFF(0, "Off"), DAY(1, "After 1 day"), WEEK(7, "After 7 days"),
    MONTH(30, "After 30 days"), QUARTER(90, "After 90 days"),
}

internal class OtpCleanupSchedule(private val app: Context) {
    private val prefs = app.getSharedPreferences("otp_cleanup", Context.MODE_PRIVATE)
    private val phonePrefs = app.getSharedPreferences("phone", Context.MODE_PRIVATE)
    private val scheduler = app.getSystemService(JobScheduler::class.java)

    val retention: OtpRetention get() = OtpRetention.entries.firstOrNull { it.days == prefs.getLong("days", 0) }
        ?: OtpRetention.OFF

    fun setRetention(value: OtpRetention): Boolean = synchronized(prefs) {
        if (value != OtpRetention.OFF && !schedule()) return@synchronized false
        val stored = prefs.edit().putLong("days", value.days).commit()
        if (value == OtpRetention.OFF && stored) scheduler.cancel(JOB_ID)
        stored
    }

    fun ensureScheduled() = synchronized(prefs) {
        if (retention != OtpRetention.OFF) schedule()
    }

    private fun schedule(): Boolean = try {
        scheduler.getPendingJob(JOB_ID) != null || scheduler.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(app, OtpCleanupJob::class.java))
                .setPeriodic(TimeUnit.HOURS.toMillis(6)).setPersisted(true).build(),
        ) == JobScheduler.RESULT_SUCCESS
    } catch (_: RuntimeException) {
        false
    }

    suspend fun clean(now: Long = System.currentTimeMillis()): Int = withContext(Dispatchers.IO) {
        val policy = retention
        if (policy == OtpRetention.OFF || !OtpReviewStore(app).canDelete()) return@withContext 0
        val saved = phonePrefs.getString("changes", null).orEmpty()
        val store = PhoneSmsStore(app)
        val cutoff = now - TimeUnit.DAYS.toMillis(policy.days)
        val messages = store.readUnlockedIncomingThrough(cutoff)
        val aliases = PhoneNumberGrouping.read(app).aliases(messages, savedArchivedSenders(saved))
        val eligible = otpCleanupCandidates(messages, saved, cutoff, aliases)
        store.deleteSelected(eligible) {
            retention == policy && phonePrefs.getString("changes", null).orEmpty() == saved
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
