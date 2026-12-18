package dev.bytebaker.folio

import android.content.Context
import androidx.core.content.edit
import dev.bytebaker.folio.transport.SmsArrival
import dev.bytebaker.folio.transport.notificationKey
import uniffi.organizer.PhoneSms

internal const val NOTICE_READS = "notice_reads"

internal fun PhoneSms.noticeReadKey(): String = SmsArrival(id, time, address, body).notificationKey().toString()

internal fun Context.recordNoticeRead(sms: SmsArrival, updateProvider: () -> Boolean): Boolean {
    val prefs = getSharedPreferences("phone", Context.MODE_PRIVATE)
    return synchronized(prefs) {
        if (!updateProvider()) return@synchronized false
        val pending = prefs.getStringSet(NOTICE_READS, emptySet()).orEmpty()
        prefs.edit { putStringSet(NOTICE_READS, pending + sms.notificationKey().toString()) }
        true
    }
}
