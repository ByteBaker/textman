package dev.bytebaker.folio

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.PhoneLookup
import android.telephony.TelephonyManager
import java.io.FileNotFoundException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import uniffi.organizer.PhoneSms

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rIN")
class ContactDirectoryTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val records = ContactProvider()
    private val national = "9876543210"
    private val international = "+91$national"
    private lateinit var directory: ContactDirectory

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        shadowOf(app.getSystemService(TelephonyManager::class.java)).setSimCountryIso("in")
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, records)
        directory = ContactDirectory(app).apply { start() }
    }

    @Test fun formattedNationalAndInternationalAddressesResolveBeforeReadingThePhoto() = runBlocking {
        records.people = listOf(Person(1, "Example contact", "098765 43210", international,
            "content://com.android.contacts/contacts/1/photo", type = Phone.TYPE_MOBILE))
        for (address in listOf("+91 (98765) 43210", "0 98765.43210", "91-98765-43210", "0091 98765 43210", "९८७६५\u202f४३२१०")) {
            val key = checkNotNull(contactNumber(address))
            val badge = checkNotNull(directory.lookup(key, directory.revision))
            assertEquals("Example contact", badge.name)
            assertEquals("Mobile", badge.numberLabel)
            assertNull(badge.photo)
            assertEquals(0, records.photoReads)
        }
        val saved = checkNotNull(directory.cached(international))
        val withoutPhoto = checkNotNull(directory.loadThumbnail(international, directory.revision, saved))
        assertEquals("Example contact", withoutPhoto.name)
        assertEquals("Mobile", withoutPhoto.numberLabel)
        assertNull(withoutPhoto.photo)
        assertNull(withoutPhoto.thumbnailUri)
        assertNull(contactNumber("AD-BANK-ID"))
        assertNull(contactNumber("555;123"))
        assertNull(contactNumber("890+12"))
    }

    @Test fun rejectedOptionalProjectionFallsBackToTheVerifiedNationalNumber() = runBlocking {
        records.rejectReverse = true
        records.people = listOf(Person(2, "Other country", "+44$national", null),
            Person(3, "Example person", "98765 43210", null, type = Phone.TYPE_CUSTOM, label = "Office"))
        val badge = directory.lookup(international, directory.revision)
        assertEquals("Example person", badge?.name)
        assertEquals("Office", badge?.numberLabel)
        assertEquals(listOf(international, national), records.queries.map { it.lastPathSegment })
        records.people = listOf(Person(2, "Other country", "+44$national", null))
        assertNull(directory.lookup(international, directory.revision)?.name)
        records.people = listOf(Person(3, "Example person", national, international), Person(4, "Shared number", national, international))
        assertNull(directory.lookup(international, directory.revision)?.name)
        records.people = listOf(Person(2, "Other country", "+44$national", null), Person(2, "Other suffix", "1236543210", null))
        assertNull(directory.lookup(national, directory.revision)?.name)
    }

    @Test fun canonicalNameSearchRecognizesDomesticFormsAndRevocationClearsCachedNames() = runBlocking {
        records.people = listOf(Person(3, "Example person", "+91 98765 43210", international))
        val aliases = matchingContactNumbers(app, "Example")
        assertTrue(international in aliases)
        assertTrue(national in aliases)
        assertTrue("0$national" in aliases)
        assertEquals("Example person", directory.lookup(international, directory.revision)?.name)
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        val lookups = records.queries.size
        assertNull(directory.lookup(international, directory.revision))
        assertNull(directory.cached(international))
        assertFalse(directory.allowed)
        assertTrue(matchingContactNumbers(app, "Example").isEmpty())
        assertEquals(lookups, records.queries.size)
    }

    @Test fun groupingUsesNumbersEvenWhenContactsAndTagsMatch() {
        val second = "+919876543219"
        val other = "+919876543218"
        val overseas = "+449876543210"
        records.people = listOf(
            Person(1, "Same name", international, international, type = Phone.TYPE_MOBILE),
            Person(1, "Same name", second, second, type = Phone.TYPE_MOBILE),
            Person(2, "Same name", other, other),
        )
        val senders = listOf(national, "+91 (98765) 43210", second, other, overseas, "AB-BANK-S")
        val messages = senders.mapIndexed { index, sender -> PhoneSms(index.toLong(), sender, "", 0, false, false) }
        val granted = PhoneNumberGrouping.read(app)
        val aliases = granted.aliases(messages)
        assertEquals(aliases[national], aliases[senders[1]])
        assertNotEquals(aliases[national], aliases[second])
        assertNotEquals(aliases[national], aliases[other])
        assertNotEquals(aliases[national], aliases[overseas])
        assertEquals("${HEADER_KEY}BANK", aliases["AB-BANK-S"])
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        val denied = PhoneNumberGrouping.read(app)
        assertArrayEquals(granted.fingerprint, denied.fingerprint)
        assertEquals(aliases, denied.aliases(messages))
        assertTrue(records.queries.isEmpty())
    }
}

internal data class Person(
    val id: Long, val name: String, val number: String, val normalized: String?, val photo: String? = null,
    val type: Int? = null, val label: String? = null,
)

internal class ContactProvider : ContentProvider() {
    @Volatile var people = emptyList<Person>()
    var beforeQuery: () -> Unit = {}
    var matches: (Uri, Person) -> Boolean = { _, _ -> true }
    var rejectReverse = false
    var photoReads = 0
    val queries = java.util.concurrent.CopyOnWriteArrayList<Uri>()
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): MatrixCursor {
        beforeQuery()
        queries.add(uri)
        if (rejectReverse && uri.pathSegments.first() == "phone_lookup") throw IllegalArgumentException("Optional reverse lookup unavailable")
        val columns = checkNotNull(projection)
        return MatrixCursor(columns).apply {
            for (person in people.filter { matches(uri, it) }) addRow(columns.map { column ->
                when (column) {
                    Phone.DISPLAY_NAME -> person.name
                    PhoneLookup.NUMBER, Phone.NUMBER -> person.number
                    PhoneLookup.NORMALIZED_NUMBER, Phone.NORMALIZED_NUMBER -> person.normalized
                    PhoneLookup._ID, Phone.CONTACT_ID -> person.id
                    Phone.PHOTO_THUMBNAIL_URI -> person.photo
                    PhoneLookup.TYPE, Phone.TYPE -> person.type
                    PhoneLookup.LABEL, Phone.LABEL -> person.label
                    else -> error("Unexpected contact column")
                }
            })
        }
    }
    override fun openFile(uri: Uri, mode: String): android.os.ParcelFileDescriptor {
        photoReads++
        throw FileNotFoundException()
    }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri = error("Read-only")
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = error("Read-only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = error("Read-only")
}
