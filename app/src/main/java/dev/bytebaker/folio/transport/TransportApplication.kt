package dev.bytebaker.folio.transport

import android.app.Application
import dev.bytebaker.folio.BackupSchedule
import dev.bytebaker.folio.OtpCleanupSchedule
import dev.bytebaker.folio.holdsSmsRole

class TransportApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Looking up the system role can cross a process boundary during cold startup.
        transportIo.execute {
            runCatching { OtpCleanupSchedule(this).ensureScheduled() }
            runCatching { BackupSchedule(this).ensureScheduled() }
            runCatching { PendingNoticeDeletes.finishDue(this) }
            if (holdsSmsRole()) {
                IncomingSmsReceiver.retryPending(this)
                reconcileOutbound(this)
            }
        }
    }
}
