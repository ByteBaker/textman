package dev.bytebaker.folio

import android.os.CancellationSignal
import android.provider.Telephony.Sms
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import uniffi.organizer.Category
import uniffi.organizer.Inbox
import uniffi.organizer.Mailbox
import uniffi.organizer.openGroupedPhoneInbox
import uniffi.organizer.openPhoneInbox

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InboxIndexTest {
    private val app = RuntimeEnvironment.getApplication()
    private val index = InboxIndex(app)

    private fun syncAndCompare(snapshot: PhoneSmsStore.Snapshot, inbox: Inbox,
        localEdit: Boolean = false, grouping: ByteArray = byteArrayOf()) {
        val saved = checkNotNull(inbox.phoneChanges())
        index.sync(snapshot.signature, saved, inbox.phoneClassifications(),
            inbox.phoneIndex(), if (localEdit) null else snapshot.messages, grouping)
        val cached = checkNotNull(index.read(saved, grouping))
        assertEquals(snapshot.signature.header, cached.header)
        assertArrayEquals(snapshot.signature.digest, cached.digest)
        assertArrayEquals(inbox.phoneClassifications(), cached.labels)
        assertEquals(Category.entries.associateWith { inbox.rows(it, false, false, "") }, cached.rows)
        // A crash between saving the edit and indexing it must suppress obsolete folders.
        assertNull(index.read("different edits", grouping)!!.rows)
    }

    @Test
    fun businessHeadersShareOneConversationPerFolderAndKeepOriginalAddresses() {
        SyntheticSmsProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            val addresses = listOf("AX-ICICIB-T", "JD-ICICIT-S", "VM-SBIUPI-T", "AD-CBSSBI-T",
                "AX-SFXDEL-S", "VM-SFXEXP-S", "VM-SFXREV-S", "AD-ICICIB-P", "VM-SBIGEN-T")
            addresses.forEachIndexed { i, address ->
                provider.add(i + 1L, address, "Message $i", i + 1L, Sms.MESSAGE_TYPE_INBOX, 0)
            }
            val snapshot = PhoneSmsStore(app).snapshot(null, true, CancellationSignal())
            val messages = checkNotNull(snapshot.messages)
            val grouping = PhoneNumberGrouping("IN")
            val previous = java.security.MessageDigest.getInstance("SHA-256")
                .digest("phone-groups-v4:IN".toByteArray())
            openPhoneInbox(messages, "").use { separate ->
                syncAndCompare(snapshot, separate, grouping = previous)
                assertNull(index.read(separate.phoneChanges()!!, grouping.fingerprint)!!.rows)
            }
            openGroupedPhoneInbox(messages, "", byteArrayOf(), grouping.aliases(messages)).use { data ->
                val rows = data.rows(Category.TRANSACTIONS, false, false, "")
                assertEquals(listOf(9L, 7L, 4L, 2L), rows.map { it.matchId })
                assertEquals(listOf(1u, 3u, 2u, 2u), rows.map { it.unreadCount })
                assertEquals(8L, data.rows(Category.PROMOTIONS, false, false, "").single().matchId)
                syncAndCompare(snapshot, data, grouping = grouping.fingerprint)
                val delivery = checkNotNull(data.open("AX-SFXDEL-S"))
                assertEquals(addresses.subList(4, 7), delivery.messages.map { it.address })
                val bank = checkNotNull(data.openConversation(addresses[0], 1L))
                assertEquals(listOf(1L, 2L), bank.messages.map { it.id })
                assertEquals(1u, data.rows(Category.PROMOTIONS, false, false, "").single().unreadCount)
                val targets = data.phoneMessagesForSelection(listOf(addresses[1]), Category.TRANSACTIONS, null, null)
                assertEquals(addresses.take(2), targets.map { it.address })
                syncAndCompare(snapshot, data, localEdit = true, grouping = grouping.fingerprint)
            }
        }
    }

    @Test
    fun oldContactGroupsAreRebuiltAsOneThreadPerNumber() {
        SyntheticSmsProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            val first = "+12025550123"
            val local = "2025550123"
            val second = "+12025550143"
            provider.add(1, first, "INR 10 credited", 1, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(2, local, "See you soon", 2, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(3, second, "Bring your notes", 3, Sms.MESSAGE_TYPE_INBOX, 0)
            val snapshot = PhoneSmsStore(app).snapshot(null, true, CancellationSignal())
            val messages = snapshot.messages!!
            val oldFingerprint = java.security.MessageDigest.getInstance("SHA-256")
                .digest("phone-groups-v1:US\n$first:1\n$second:1\n".toByteArray())
            val grouping = PhoneNumberGrouping("US")
            val oldAliases = mapOf(first to first, local to first, second to first)
            openGroupedPhoneInbox(messages, "", byteArrayOf(), oldAliases).use { merged ->
                syncAndCompare(snapshot, merged, grouping = oldFingerprint)
                val saved = merged.phoneChanges()!!
                assertNull(index.read(saved, grouping.fingerprint)!!.rows)
                merged.refreshGroupedPhone(messages, grouping.aliases(messages))!!.use { separate ->
                    syncAndCompare(snapshot, separate, grouping = grouping.fingerprint)
                    val rows = index.read(saved, grouping.fingerprint)!!.rows!![Category.PERSONAL]!!
                    assertEquals(listOf(second, local), rows.map { it.address })
                    assertEquals(listOf(1u, 2u), rows.map { it.unreadCount })
                }
            }
        }
    }

    @Test
    fun joinedRowsMatchRustAcrossMixedSendersUnicodeTiesAndOrganizerOnlyEdits() {
        SyntheticSmsProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Shop", "Exclusive offer: save 20%", 1, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(2, "Shop", "INR 100 credited", 2, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(3, "Shop", "Thank you", 3, Sms.MESSAGE_TYPE_SENT, 1)
            provider.add(9, "Home", "Call tomorrow", 4, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(10, "Family", "नमस्ते🌻".repeat(40), 4, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(11, "  ", "Missing address", 5, Sms.MESSAGE_TYPE_INBOX, 0)
            val snapshot = PhoneSmsStore(app).snapshot(null, true, CancellationSignal())
            assertEquals(PhoneSmsStore.Header(6, 11), snapshot.signature.header)
            openPhoneInbox(snapshot.messages!!, "").use { data ->
                syncAndCompare(snapshot, data)
                data.toggleStar(10)
                data.moveRows(listOf("Shop"), Category.TRANSACTIONS, Category.PERSONAL)
                data.setMailbox("Home", Mailbox.ARCHIVE)
                data.setRowsRead(listOf("Family"), Category.PERSONAL, true)
                syncAndCompare(snapshot, data, localEdit = true)
            }
        }
    }

    @Test
    fun incrementalRefreshRemovesMissingRowsAndReplacesReusedIds() {
        SyntheticSmsProvider(writable = true).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            val store = PhoneSmsStore(app)
            provider.add(1, "A", "One", 1, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(2, "B", "Two", 2, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(3, "C", "Three", 3, Sms.MESSAGE_TYPE_INBOX, 0)
            val first = store.snapshot(null, true, CancellationSignal())
            openPhoneInbox(first.messages!!, "").use { data ->
                data.toggleStar(2)
                syncAndCompare(first, data)
                provider.delete(Sms.CONTENT_URI, "_id = 1", null)
                provider.add(2, "D", "Replacement", 2, Sms.MESSAGE_TYPE_INBOX, 0)
                provider.add(4, "C", "Reply", 4, Sms.MESSAGE_TYPE_SENT, 1)
                val next = store.snapshot(first.signature, true, CancellationSignal())
                data.refreshPhone(next.messages!!)!!.use { refreshed ->
                    syncAndCompare(next, refreshed)
                    // A late local edit for the old revision cannot roll back the new mirror.
                    index.sync(first.signature, "", data.phoneClassifications(), data.phoneIndex(), null)
                    assertArrayEquals(next.signature.digest, index.read("")!!.digest)
                }
            }
            OrganizerDatabase(app).use { helper ->
                val db = helper.readableDatabase
                db.rawQuery("SELECT text FROM messageTable ORDER BY timestamp", null).use { rows ->
                    assertEquals(listOf("Replacement", "Three", "Reply"), buildList {
                        while (rows.moveToNext()) add(rows.getString(0))
                    })
                }
            }
        }
    }

    @Test
    fun localEditsLeaveUnchangedSummariesAndStarsAlone() {
        SyntheticSmsProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Mira", "Hello", 1, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(2, "Omar", "Morning", 2, Sms.MESSAGE_TYPE_INBOX, 0)
            val snapshot = PhoneSmsStore(app).snapshot(null, true, CancellationSignal())
            openPhoneInbox(snapshot.messages!!, "").use { data ->
                data.toggleStar(1)
                syncAndCompare(snapshot, data)
                OrganizerDatabase(app).use { helper ->
                    val db = helper.writableDatabase
                    db.execSQL("CREATE TABLE observedWrite(change TEXT)")
                    db.execSQL("""CREATE TRIGGER watchSummary AFTER INSERT ON conversationTable
                        BEGIN INSERT INTO observedWrite VALUES ('summary '||NEW.senderId); END""")
                    db.execSQL("""CREATE TRIGGER watchStar AFTER INSERT ON folioStar
                        BEGIN INSERT INTO observedWrite VALUES ('star '||NEW.messageId); END""")
                    db.execSQL("""CREATE TRIGGER watchStarRemoval AFTER DELETE ON folioStar
                        BEGIN INSERT INTO observedWrite VALUES ('unstar '||OLD.messageId); END""")
                }
                data.toggleStar(2)
                data.setRowsRead(listOf("Omar"), Category.PERSONAL, true)
                syncAndCompare(snapshot, data, localEdit = true)
                OrganizerDatabase(app).use { helper ->
                    helper.readableDatabase.rawQuery("SELECT change FROM observedWrite ORDER BY change", null).use { rows ->
                        assertEquals(listOf("star 2", "summary Omar"), buildList {
                            while (rows.moveToNext()) add(rows.getString(0))
                        })
                    }
                }
            }
        }
    }
}
