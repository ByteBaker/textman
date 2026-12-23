package dev.bytebaker.folio

import android.content.Context
import java.security.MessageDigest
import uniffi.organizer.PhoneSms

internal fun phoneKey(address: String, country: String): String? {
    val number = contactNumber(address)?.takeIf { it.count(Char::isDigit) in 7..15 } ?: return null
    return e164(number, country) ?: number
}

internal fun senderAlias(address: String, country: String): String? =
    phoneKey(address, country) ?: businessConversationId(address)

/** Use the same sender identity for inbox rows and existing sender rules. */
internal class PhoneNumberGrouping(private val country: String) {
    // Bump when phone normalization or business aliases change so cached rows are rebuilt.
    val fingerprint: ByteArray = MessageDigest.getInstance("SHA-256")
        .digest("phone-groups-v5:$country".toByteArray())

    fun aliases(messages: List<PhoneSms>, ruleAddresses: List<String> = emptyList()): Map<String, String> = buildMap {
        for (address in (messages.asSequence().map { it.address } + ruleAddresses.asSequence()).distinct()) {
            senderAlias(address, country)?.let { put(address, it) }
        }
    }

    companion object {
        fun read(context: Context) = PhoneNumberGrouping(context.dialCountry())
    }
}
