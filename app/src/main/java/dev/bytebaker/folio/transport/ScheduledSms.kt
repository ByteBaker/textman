package dev.bytebaker.folio.transport

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import java.util.concurrent.Callable
import kotlinx.coroutines.flow.update

// Recovery and alarm delivery apply the same maximum lateness, including after Doze or reboot.
internal const val SCHEDULE_GRACE_MS = 60 * 60 * 1000L

private fun scheduledAlarm(context: Context, id: String, due: Long): PendingIntent {
    val intent = Intent(context, ScheduledSmsReceiver::class.java).setAction("dev.bytebaker.folio.SCHEDULED_SMS")
        .setData(Uri.Builder().scheme("folio-schedule").authority("sms").appendPath(id).appendPath(due.toString()).build())
    return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
}

private fun arm(context: Context, id: String, due: Long) {
    context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, scheduledAlarm(context, id, due))
}

private fun restoreStoredSends(app: Context) {
    if (!app.getDatabasePath(OUTBOX_DATABASE).isFile) return
    SmsOutbox(app).use { store ->
        val now = System.currentTimeMillis()
        val earliest = now - SCHEDULE_GRACE_MS
        val late = store.blockSchedulesBefore(earliest)
        if (late.isNotEmpty()) statusRevision.update { it + 1 }
        store.eachScheduleFrom(earliest) { id, due -> arm(app, id, due) }
        // No result can arrive for a send from before the restart. Without a restart, allow the same hour.
        val lost = store.loseBefore(maxOf(now - SystemClock.elapsedRealtime(), earliest))
        (late + lost).forEach { id -> store.read(id)?.let { notifyUnsent(app, it) } }
        lost.forEach { mirrorResult(app, store, it) }
    }
}

/** Waits for the send queue, so that a second connection never upgrades the database at the same time. */
internal fun <T> readOutbox(context: Context, none: T, read: (SmsOutbox) -> T): T {
    val app = context.applicationContext
    if (!app.getDatabasePath(OUTBOX_DATABASE).isFile) return none
    return transportIo.submit(Callable { try { SmsOutbox(app).use(read) } catch (_: RuntimeException) { none } }).get()
}

/** Called after the first interactive draw. Restores alarm identities without opening an empty outbox or submitting to the modem. */
internal fun restoreScheduledSms(context: Context) {
    val app = context.applicationContext
    transportIo.execute {
        try { restoreStoredSends(app) } catch (_: RuntimeException) {
            // Future authorizations remain stored for the next restore.
        }
    }
}

internal fun scheduleSms(context: Context, store: SmsOutbox, entry: ComposeEntry, due: Long): Boolean {
    if (due <= System.currentTimeMillis() || smsRecipients(entry.recipient, store.country) == null || entry.body.isBlank() ||
        !DeviceRadio(context).available(entry.sim)) return false
    // Before the durable commit, a stray alarm has no authorization. After commit it is already armed.
    arm(context, entry.id, due)
    return store.schedule(entry, due).also { if (it) cancelComposerNotice(context, entry.id) }
}

internal fun cancelScheduledSms(context: Context, store: SmsOutbox, entry: ComposeEntry) {
    cancelComposerNotice(context, entry.id)
    if (store.unschedule(entry.id, entry.due, blocked = false) && entry.due > 0)
        context.getSystemService(AlarmManager::class.java).cancel(scheduledAlarm(context, entry.id, entry.due))
}

internal fun sendScheduled(store: SmsOutbox, radio: OutboundRadio, id: String, due: Long, now: Long) {
    val entry = store.read(id) ?: return
    if (due <= 0 || entry.due != due || due > now || entry.status != SendStatus.SCHEDULED) return
    try {
        if ((due < now - SCHEDULE_GRACE_MS || sendOnce(store, radio, entry, due) != null) && store.unschedule(id, due, blocked = true))
            store.read(id)?.let(radio::notSent)
    } catch (failure: RuntimeException) {
        radio.notSent(entry.copy(status = SendStatus.UNCONFIRMED))
        throw failure
    }
}

class ScheduledSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val boot = intent.action == Intent.ACTION_BOOT_COMPLETED
        val uri = intent.data
        if (!boot && (intent.action != "dev.bytebaker.folio.SCHEDULED_SMS" || uri?.scheme != "folio-schedule" ||
                uri.authority != "sms" || uri.pathSegments.size != 2)) return
        val work = goAsync()
        transportIo.execute {
            try {
                if (boot) restoreStoredSends(app)
                else SmsOutbox(app).use { store ->
                    val id = requireNotNull(uri).pathSegments[0]
                    val due = uri.pathSegments[1].toLongOrNull() ?: return@use
                    val now = System.currentTimeMillis()
                    if (now < due) {
                        if (store.read(id)?.due == due) arm(app, id, due)
                    } else {
                        sendScheduled(store, DeviceRadio(app), id, due, now)
                        mirrorSubmission(app, store, id)
                    }
                }
            } catch (_: RuntimeException) {
                // A claim that crossed the modem boundary is never submitted again.
            } finally {
                statusRevision.update { it + 1 }
                work.finish()
            }
        }
    }
}
