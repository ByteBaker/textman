package dev.bytebaker.folio.transport

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.net.toUri
import dev.bytebaker.folio.deleteUnlockedSms
import dev.bytebaker.folio.holdsSmsRole

/** Keep the Android row intact during Undo, including its message ID and TextMan metadata. */
internal object PendingNoticeDeletes {
    internal const val UNDO_ACTION = "dev.bytebaker.textman.UNDO_NOTICE_DELETE"
    internal const val UNDO_ID = 612
    internal const val WINDOW_MS = 8_000L
    private const val CHANNEL = "message_actions"
    private const val JOB_ID = 0x554e44
    private const val ENTRIES = "pending"
    private const val DEADLINE = "deadline"
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private var wakeup: Runnable? = null

    private data class Pending(val key: Uri, val deadline: Long) {
        val stored get() = "$deadline $key"
    }

    private fun Context.queue() = getSharedPreferences("notice_deletions", Context.MODE_PRIVATE)

    private fun pending(context: Context) = context.queue().getStringSet(ENTRIES, emptySet()).orEmpty().mapNotNull {
        val deadline = it.substringBefore(' ').toLongOrNull() ?: return@mapNotNull null
        Pending(it.substringAfter(' ').toUri(), deadline)
    }

    private fun save(context: Context, values: List<Pending>) = context.queue().edit()
        .putStringSet(ENTRIES, values.mapTo(mutableSetOf()) { it.stored }).commit()

    private fun replace(context: Context, previous: List<Pending>, values: List<Pending>): Boolean {
        if (save(context, values)) return true
        // SharedPreferences applies changes in memory even when the disk write fails.
        save(context, previous)
        return false
    }

    @Synchronized
    fun stage(context: Context, intent: Intent, now: Long = System.currentTimeMillis()): Boolean {
        if (!context.canChangeNotifiedSms()) return false
        val sms = context.readNotifiedSms(intent, unlockedOnly = true) ?: return false
        if (!context.canChangeNotifiedSms()) return false
        val item = Pending(sms.notificationKey(), now + WINDOW_MS)
        val queued = pending(context)
        if (queued.any { it.key == item.key }) return false
        val updated = queued + item
        if (!schedule(context, updated.minOf { it.deadline }, now)) return false
        // The actions channel can be muted independently of incoming messages.
        if (!showUndo(context, item)) return false
        if (!replace(context, queued, updated)) {
            context.getSystemService(NotificationManager::class.java)?.cancel(item.stored, UNDO_ID)
            return false
        }
        PrivateMessageNotifications.dismiss(context, sms)
        return true
    }

    @Synchronized
    fun undo(context: Context, intent: Intent, now: Long = System.currentTimeMillis()): Boolean {
        val uri = intent.data ?: return false
        val deadline = uri.getQueryParameter(DEADLINE)?.toLongOrNull() ?: return false
        val queued = pending(context)
        // The generation prevents an old Undo from touching a later request for the same SMS.
        val item = queued.firstOrNull { it.deadline == deadline && undoKey(it) == uri } ?: return false
        if (now >= deadline || !replace(context, queued, queued - item)) return false
        context.getSystemService(NotificationManager::class.java)?.cancel(item.stored, UNDO_ID)
        return true
    }

    @Synchronized
    fun finishDue(context: Context, now: Long = System.currentTimeMillis()) {
        val queued = pending(context)
        val due = queued.filter { it.deadline <= now }
        // Commit before dropping the entry so a restart can replay an interrupted provider write.
        val manager = context.getSystemService(NotificationManager::class.java)
        for (item in due) {
            val outcome = runCatching {
                synchronized(PrivateMessageNotifications) {
                    val sms = context.takeIf { it.holdsSmsRole() }
                        ?.readNotifiedSms(Intent().setData(item.key), unlockedOnly = true)
                    val deleted = sms != null && context.holdsSmsRole() && context.contentResolver.deleteUnlockedSms(
                            sms.id, sms.address, sms.body, sms.received, outgoing = false,
                        ) == 1
                    if (deleted) PrivateMessageNotifications.dismiss(context, sms)
                    deleted
                }
            }
            manager?.cancel(item.stored, UNDO_ID)
            if (!outcome.getOrDefault(false)) showStatus(context, item, "Couldn't confirm deletion", 5_000L)
        }
        val remaining = queued - due.toSet()
        if (due.isNotEmpty()) save(context, remaining)
        val next = remaining.minOfOrNull { it.deadline }
        if (next != null) schedule(context, next, now) else {
            wakeup?.let(handler::removeCallbacks)
            wakeup = null
        }
    }

    private fun schedule(context: Context, deadline: Long, now: Long): Boolean {
        val app = context.applicationContext
        val delay = (deadline - now).coerceAtLeast(0)
        val job = JobInfo.Builder(JOB_ID, ComponentName(app, FinishNoticeDeletesJob::class.java))
            .setMinimumLatency(delay).setOverrideDeadline(delay + 30_000L).setPersisted(true).build()
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return false
        if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) return false
        wakeup?.let(handler::removeCallbacks)
        val callback = Runnable { transportIo.execute { finishDue(app) } }
        wakeup = callback
        handler.postDelayed(callback, delay)
        return true
    }

    private fun undoKey(item: Pending) = item.key.buildUpon().appendQueryParameter(DEADLINE, item.deadline.toString()).build()

    private fun showUndo(context: Context, item: Pending): Boolean {
        val undo = PendingIntent.getBroadcast(context, 0,
            Intent(context, DeleteNotifiedSmsReceiver::class.java).setAction(UNDO_ACTION).setData(undoKey(item)),
            PendingIntent.FLAG_IMMUTABLE)
        val action = Notification.Action.Builder(null, "Undo", undo).apply {
            if (Build.VERSION.SDK_INT >= 31) setAuthenticationRequired(true)
        }.build()
        return showStatus(context, item, "Deleted", WINDOW_MS, action)
    }

    private fun showStatus(context: Context, item: Pending, title: String, duration: Long, action: Notification.Action? = null): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!manager.areNotificationsEnabled()) return false
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Message actions", NotificationManager.IMPORTANCE_LOW))
        val channel = manager.getNotificationChannel(CHANNEL) ?: return false
        if (channel.importance == NotificationManager.IMPORTANCE_NONE) return false
        val notice = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setTimeoutAfter(duration)
        if (action != null) notice.addAction(action)
        return runCatching { manager.notify(item.stored, UNDO_ID, notice.build()) }.isSuccess
    }
}

class FinishNoticeDeletesJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        transportIo.execute {
            try {
                runCatching { PendingNoticeDeletes.finishDue(applicationContext) }
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}
