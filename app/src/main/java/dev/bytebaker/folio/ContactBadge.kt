package dev.bytebaker.folio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.PhoneLookup
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import android.util.LruCache
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class ContactBadge(
    val name: String?, val photo: Bitmap?, val thumbnailUri: String? = null, val numberLabel: String? = null,
)
internal val LocalContacts = staticCompositionLocalOf<ContactDirectory?> { null }

internal fun Context.canReadContacts() =
    checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

/** Display matching accepts phone typography without turning a sender ID into a dialable number. */
internal fun contactNumber(value: String): String? {
    val digits = StringBuilder()
    for (c in value.trim()) {
        when {
            c.isDigit() -> digits.append(c.digitToInt())
            c == '+' && digits.isEmpty() -> digits.append(c)
            c.isWhitespace() || c in "().-\u2010\u2011\u200e\u200f" -> Unit
            else -> return null
        }
    }
    return digits.toString().takeIf { it.count(Char::isDigit) in 1..20 }
}

internal fun Context.dialCountry(): String {
    val telephony = getSystemService(TelephonyManager::class.java)
    val country = try {
        telephony?.simCountryIso?.takeIf { it.length == 2 } ?: telephony?.networkCountryIso?.takeIf { it.length == 2 }
    } catch (_: SecurityException) { null } catch (_: UnsupportedOperationException) { null }
    return (country ?: resources.configuration.locales[0].country).uppercase(Locale.ROOT)
}

internal fun e164(number: String, country: String): String? = PhoneNumberUtils.formatNumberToE164(number, country)

// A national form is a candidate only if Android maps it back to the same full E.164 number.
internal fun nationalForm(international: String, country: String): String? = (1..3).asSequence()
    .map { international.drop(1 + it) }
    .firstOrNull { it.length >= 7 && e164(it, country) == international }

/** Matches contact names only while the user is actively searching their inbox. Run on the inbox worker. */
internal fun matchingContactNumbers(context: Context, query: String): List<String> {
    if (query.isBlank() || !context.canReadContacts()) return emptyList()
    val uri = Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(query))
    return try {
        val numbers = linkedSetOf<String>()
        val country = context.dialCountry()
        context.contentResolver.query(uri, arrayOf(Phone.NUMBER), null, null, null)?.use { cursor ->
            var rows = 0
            while (rows++ < 256 && cursor.moveToNext()) {
                val number = contactNumber(cursor.getString(0).orEmpty()) ?: continue
                numbers.add(number)
                e164(number, country)?.let { international ->
                    numbers.add(international)
                    nationalForm(international, country)?.let { national ->
                        numbers.add(national)
                        for (alias in listOf("0$national", international.drop(1), "00" + international.drop(1))) {
                            if (e164(alias, country) == international) numbers.add(alias)
                        }
                    }
                }
            }
        }
        if (context.canReadContacts()) numbers.toList() else emptyList()
    } catch (_: SecurityException) { emptyList() }
    catch (_: SQLiteException) { emptyList() }
    catch (_: IllegalArgumentException) { emptyList() }
}

/** Cache belongs to the visible activity and is discarded on contact changes or leaving the app. */
internal class ContactDirectory(
    private val context: Context,
    private val searchAccess: (Boolean?) -> Unit = {},
) {
    private val cache = LruCache<String, ContactBadge>(128)
    private var observing = false
    private var country = lazy { context.dialCountry() }
    var allowed by mutableStateOf(false)
        private set
    var revision by mutableLongStateOf(0L)
        private set
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (!observing) return
            invalidate()
            searchAccess(allowed)
        }
    }

    fun start() {
        val permission = context.canReadContacts()
        if (allowed && !permission) stop()
        allowed = permission
        if (!permission || observing) {
            searchAccess(allowed)
            return
        }
        try {
            context.contentResolver.registerContentObserver(ContactsContract.AUTHORITY_URI, true, observer)
            observing = true
        } catch (_: SecurityException) {
            // Some contacts providers permit number lookups but decline authority-wide observation.
            invalidate()
            allowed = context.canReadContacts()
        }
        searchAccess(allowed)
    }

    fun stop() {
        if (observing) context.contentResolver.unregisterContentObserver(observer)
        observing = false
        allowed = false
        invalidate()
        searchAccess(null)
    }

    private fun invalidate() { cache.evictAll(); country = lazy { context.dialCountry() }; revision++ }

    fun cached(number: String): ContactBadge? = cache.get(number)

    suspend fun lookup(number: String, requestedRevision: Long): ContactBadge? {
        val region = country
        val result = withContext(Dispatchers.IO) {
            if (!context.canReadContacts()) null else context.findPhoneContact(number, region.value)
        }
        if (!context.canReadContacts()) { stop(); return null }
        if (!allowed || requestedRevision != revision) return null
        if (observing && result != null) cache.put(number, result)
        return result
    }

    suspend fun loadThumbnail(number: String, requestedRevision: Long, badge: ContactBadge): ContactBadge? {
        val uri = badge.thumbnailUri ?: return badge
        val bitmap = withContext(Dispatchers.IO) { if (context.canReadContacts()) thumbnail(uri) else null }
        if (!allowed || revision != requestedRevision || !context.canReadContacts()) return null
        val loaded = badge.copy(photo = bitmap, thumbnailUri = null)
        if (observing) cache.put(number, loaded)
        return loaded
    }

    private fun thumbnail(value: String): Bitmap? {
        val uri = Uri.parse(value)
        if (uri.scheme != "content" || uri.authority != ContactsContract.AUTHORITY) return null
        return try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val scale = 128f / maxOf(128, info.size.width, info.size.height)
                decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (_: IOException) { null }
        catch (_: SecurityException) { null }
        catch (_: IllegalArgumentException) { null }
        catch (_: UnsupportedOperationException) { null }
    }
}

/** Called on the SMS delivery worker. The lookup does not need a visible inbox. */
internal fun Context.smsSenderName(address: String): String {
    if (!canReadContacts()) return address
    val number = contactNumber(address) ?: return address
    val name = findPhoneContact(number, dialCountry())?.name
    return if (canReadContacts()) name ?: address else address
}

private fun Context.findPhoneContact(number: String, country: String): ContactBadge? {
    val international = e164(number, country)
    val primaryUri = PhoneLookup.CONTENT_FILTER_URI.buildUpon().appendPath(number).build()
    val direct = contactQuery(primaryUri, arrayOf(PhoneLookup.DISPLAY_NAME, PhoneLookup.NUMBER, PhoneLookup._ID,
        PhoneLookup.NORMALIZED_NUMBER, PhoneLookup.TYPE, PhoneLookup.LABEL, PhoneLookup.PHOTO_THUMBNAIL_URI)) {
        matchPhoneContact(it, number, international, country)
    }
    if (direct != null) return direct

    // Some providers reject the optional photo column or miss a locally saved variant in PhoneLookup.
    val query = international?.let { nationalForm(it, country) } ?: number
    val uri = Phone.CONTENT_FILTER_URI.buildUpon().appendPath(query).build()
    return contactQuery(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.CONTACT_ID, Phone.NORMALIZED_NUMBER,
        Phone.TYPE, Phone.LABEL)) {
        matchPhoneContact(it, number, international, country) ?: ContactBadge(null, null)
    }
}

private fun Context.contactQuery(uri: Uri, projection: Array<String>, read: (Cursor) -> ContactBadge?): ContactBadge? = try {
    contentResolver.query(uri, projection, null, null, null)?.use(read)
} catch (_: SecurityException) { null }
catch (_: SQLiteException) { null }
catch (_: IllegalArgumentException) { null }
catch (_: UnsupportedOperationException) { null }

private fun Context.matchPhoneContact(cursor: Cursor, number: String, international: String?, country: String): ContactBadge? {
    var found: ContactBadge? = null
    var matchedId: Long? = null
    var label: String? = null
    var conflictingLabel = false
    var examined = 0
    while (cursor.moveToNext()) {
        if (++examined > 64) return ContactBadge(null, null)
        val raw = contactNumber(cursor.getString(1).orEmpty()) ?: continue
        val normalized = if (raw.startsWith('+')) raw else
            cursor.getString(3)?.let(::contactNumber)?.takeIf { it.startsWith('+') } ?: e164(raw, country)
        val same = if (international != null && normalized != null) normalized == international else raw == number
        if (!same) continue
        if (cursor.isNull(2)) return ContactBadge(null, null)
        val id = cursor.getLong(2)
        if (matchedId != null && matchedId != id) return ContactBadge(null, null)
        matchedId = id
        val name = cursor.getString(0)?.takeIf(String::isNotBlank) ?: continue
        if (!cursor.isNull(4)) {
            val type = cursor.getInt(4)
            val custom = cursor.getString(5)?.trim()?.takeIf(String::isNotBlank)
            if (type != Phone.TYPE_CUSTOM || custom != null) {
                val next = Phone.getTypeLabel(resources, type, custom).toString()
                conflictingLabel = conflictingLabel || (label != null && label != next)
                label = next
            }
        }
        found = ContactBadge(name, null, if (cursor.columnCount > 6) cursor.getString(6) else null)
    }
    return found?.copy(numberLabel = label.takeUnless { conflictingLabel })
}

@Composable
internal fun senderTitle(address: String, contact: ContactBadge?): String {
    contact?.name?.let { return it }
    if (LocalInterfaceStyle.current == InterfaceStyle.CLASSIC) return address
    return remember(address) { knownBusinessSenderName(address) ?: address }
}

@Composable
internal fun ContactTitle(address: String, contact: ContactBadge?, modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null, fontSize: TextUnit = TextUnit.Unspecified, lineHeight: TextUnit = TextUnit.Unspecified,
    color: Color = Color.Unspecified,
) {
    val name = senderTitle(address, contact)
    val label = contact?.numberLabel
    if (label == null) {
        Text(name, modifier, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = fontWeight, fontSize = fontSize, lineHeight = lineHeight, color = color)
    } else {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = fontWeight, fontSize = fontSize, lineHeight = lineHeight, color = color)
            Text("| $label", Modifier.padding(start = 4.dp).widthIn(max = 96.dp),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun rememberContact(address: String): ContactBadge? {
    val directory = LocalContacts.current ?: return null
    if (!directory.allowed) return null
    val number = remember(address) { contactNumber(address) } ?: return null
    val revision = directory.revision
    return key(directory, number, revision) {
        val cached = directory.cached(number)
        produceState(cached) {
            val badge = cached ?: directory.lookup(number, revision)
            value = badge
            if (badge?.thumbnailUri != null) value = directory.loadThumbnail(number, revision, badge)
        }.value
    }
}
