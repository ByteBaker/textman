package dev.bytebaker.folio

import java.security.MessageDigest
import uniffi.organizer.PhoneSms

internal fun smsBodySha256(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).toHexString()

/** Kept in memory until the provider supplies the one outgoing SMS confirmed by the composer. */
internal class SentSmsTarget(
    private val recipient: String,
    private val started: Long,
    private val confirmed: Long,
    private val digest: String,
    private val providerId: Long?,
) {
    fun find(messages: List<PhoneSms>): PhoneSms? = messages.singleOrNull { sms ->
        sms.outgoing && (providerId == null || sms.id == providerId) &&
            sms.time in (started - 1000L)..(confirmed + 2000L) &&
            MessagingActions.canReply(sms.address) &&
            sms.address.filter { it == '+' || it in '0'..'9' } == recipient &&
            smsBodySha256(sms.body) == digest
    }
}
