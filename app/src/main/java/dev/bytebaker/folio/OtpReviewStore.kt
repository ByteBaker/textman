package dev.bytebaker.folio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.BaseColumns
import android.provider.Telephony.Sms
import dev.bytebaker.folio.transport.PrivateMessageNotifications
import dev.bytebaker.folio.transport.SmsArrival
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.organizer.CleanupCandidate

internal data class ReviewedOtp(val sms: CleanupCandidate, val locked: Boolean, val senderGroup: String = sms.address)

internal data class OtpDeleteResult(val deletedIds: Set<Long>, val skipped: Int, val failed: Int, val pending: Int) {
    val deleted get() = deletedIds.size
}

internal class OtpReviewStore(private val context: Context) {
    private val resolver = context.contentResolver

    fun canDelete(): Boolean {
        if (context.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return false
        return context.holdsSmsRole()
    }

    fun review(candidates: List<CleanupCandidate>, businessNames: Boolean = false): List<ReviewedOtp> {
        if (candidates.isEmpty()) return emptyList()
        val cursor = checkNotNull(resolver.query(Sms.CONTENT_URI, arrayOf(BaseColumns._ID),
            "${Sms.TYPE} = ? AND (${Sms.LOCKED} IS NULL OR ${Sms.LOCKED} <> 0)",
            arrayOf(Sms.MESSAGE_TYPE_INBOX.toString()), null))
        val locked = cursor.use { buildSet { while (it.moveToNext()) add(it.getLong(0)) } }
        val names = mutableMapOf<String, String>()
        return candidates.map { sms ->
            val senderGroup = if (businessNames) names.getOrPut(sms.address) {
                businessSenderName(sms.address) ?: sms.address
            } else sms.address
            ReviewedOtp(sms, sms.id in locked, senderGroup)
        }
    }

    /** The caller owns the foreground preview and performs protection checks on the UI thread. */
    suspend fun deleteConfirmed(
        confirmed: List<ReviewedOtp>,
        stillCurrent: () -> Boolean,
        isProtected: (CleanupCandidate) -> Boolean?,
    ): OtpDeleteResult {
        val deleted = mutableSetOf<Long>()
        val activeIds = withContext(Dispatchers.IO) { PrivateMessageNotifications.activeMessageIds(context) }
        var skipped = 0
        var failed = 0
        for (entry in confirmed) {
            try {
                if (!stillCurrent() || !canDelete()) break
                val sms = entry.sms
                val keep = isProtected(sms) ?: break
                if (entry.locked || keep) {
                    skipped++
                    continue
                }
                val count = withContext(Dispatchers.IO) {
                    if (!stillCurrent() || !canDelete()) return@withContext null
                    val count = resolver.deleteUnlockedSms(sms.id, sms.address, sms.body, sms.time, outgoing = false)
                    if (count == 1 && sms.id in activeIds) runCatching {
                        PrivateMessageNotifications.dismiss(context, SmsArrival(sms.id, sms.time, sms.address, sms.body))
                    }
                    count
                } ?: break
                when (count) {
                    1 -> deleted.add(sms.id)
                    0 -> skipped++
                    else -> {
                        failed++
                        break
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                break
            } catch (_: RuntimeException) {
                failed++
                break
            }
        }
        return OtpDeleteResult(deleted, skipped, failed, confirmed.size - deleted.size - skipped - failed)
    }
}
