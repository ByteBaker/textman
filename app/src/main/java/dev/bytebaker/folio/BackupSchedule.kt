package dev.bytebaker.folio

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal enum class BackupCadence(val days: Long, val label: String) {
    OFF(0L, "Off"), DAILY(1L, "Daily"), WEEKLY(7L, "Weekly"),
}

// Android changes the in-memory value even if the disk commit fails. A worker
// must never run with a deletion policy that Settings reported as unsaved.
internal fun <T> SharedPreferences.savePolicy(previous: T, next: T,
    write: SharedPreferences.Editor.(T) -> Unit): Boolean {
    if (edit().apply { write(next) }.commit()) return true
    edit().apply { write(previous) }.commit()
    return false
}

internal class BackupSchedule(private val app: Context) {
    private val prefs = app.getSharedPreferences("backups", Context.MODE_PRIVATE)
    private val scheduler = app.getSystemService(JobScheduler::class.java)

    val cadence: BackupCadence get() = synchronized(prefs) {
        val days = prefs.getLong("every_days", 0L)
        BackupCadence.entries.firstOrNull { it.days == days } ?: BackupCadence.OFF
    }

    fun setCadence(value: BackupCadence): Boolean = synchronized(prefs) {
        val previous = cadence
        if (value != BackupCadence.OFF && !schedule(value)) return@synchronized false
        val saved = prefs.savePolicy(previous, value) { putLong("every_days", it.days) }
        if (saved && value == BackupCadence.OFF) {
            scheduler.cancel(JOB_ID)
            // A later schedule starts without the error from this one.
            prefs.edit().remove("failed_at").apply()
            backupRevision.update { it + 1L }
        }
        if (!saved) {
            if (previous == BackupCadence.OFF) scheduler.cancel(JOB_ID) else schedule(previous)
        }
        saved
    }

    fun ensureScheduled() = synchronized(prefs) {
        val current = cadence
        if (current != BackupCadence.OFF) schedule(current)
    }

    private fun schedule(value: BackupCadence): Boolean = try {
        val interval = TimeUnit.DAYS.toMillis(value.days)
        scheduler.getPendingJob(JOB_ID)?.intervalMillis == interval || scheduler.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(app, SmsBackupJob::class.java))
                .setPeriodic(interval)
                .setPersisted(true)
                .build(),
        ) == JobScheduler.RESULT_SUCCESS
    } catch (_: RuntimeException) {
        false
    }

    private companion object { const val JOB_ID = 0x424143 }
}

class SmsBackupJob : JobService() {
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = CoroutineScope(Dispatchers.Main).launch {
            val retry = try {
                SmsBackup(applicationContext).createScheduled()
                false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                BackupSchedule(applicationContext).cadence != BackupCadence.OFF
            }
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return BackupSchedule(applicationContext).cadence != BackupCadence.OFF
    }

    override fun onDestroy() {
        running?.cancel()
        super.onDestroy()
    }
}
