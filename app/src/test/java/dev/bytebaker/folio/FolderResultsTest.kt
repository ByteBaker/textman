package dev.bytebaker.folio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.organizer.Category
import uniffi.organizer.Row

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FolderResultsTest {
    private val personal = Filters()
    private val transactions = Filters(category = Category.TRANSACTIONS)
    private val messages = listOf(Row("Sender", Category.PERSONAL, "At the station", 1L, true, false, 1L, 2u))

    @Test
    fun switchingIgnoresLateQueriesAndReusesOnlyUnfilteredSummaries() {
        val folders = FolderResults()
        val earlier = folders.select(personal)
        val current = folders.select(transactions)
        folders.publish(earlier, messages)
        assertNull(folders.page.rows)
        folders.publish(current, emptyList())
        assertTrue(folders.page.rows!!.isEmpty())
        folders.warm(current, Category.PERSONAL, messages)
        folders.select(personal)
        assertSame(messages, folders.page.rows)
        for (filtered in listOf(personal.copy(unread = true), personal.copy(starred = true), personal.copy(query = "station"),
            Filters(category = null), Filters(category = null, starred = true))) {
            val request = folders.select(filtered)
            assertNull(folders.page.rows)
            folders.publish(request, emptyList())
            folders.select(personal)
            assertSame(messages, folders.page.rows)
        }
    }

    @Test
    fun invalidatingTheSnapshotOrEditsDropsVisibleAndPrefetchedPhoneMessages() {
        val folders = FolderResults()
        val revision = folders.revision
        val old = folders.select(personal)
        folders.publish(old, messages)
        folders.warm(old, Category.TRANSACTIONS, emptyList())
        assertFalse(folders.missing(Category.TRANSACTIONS))
        assertEquals(2L, folders.unreadCount(Category.PERSONAL))
        assertNull(folders.unreadCount(null))
        assertEquals(revision, folders.revision)
        folders.invalidate()
        assertEquals(revision + 1, folders.revision)
        folders.publish(old, messages)
        folders.warm(old, Category.TRANSACTIONS, messages)
        assertNull(folders.page.rows)
        assertTrue(folders.missing(Category.TRANSACTIONS))
        assertNull(folders.unreadCount(Category.PERSONAL))
        folders.select(personal)
        assertNull(folders.page.rows)
    }

    @Test
    fun refreshComparesEveryRowAndPublishesTheCurrentlySelectedFolderInOneStep() {
        val folders = FolderResults()
        val initial = folders.baseline().prepare { if (it == Category.PERSONAL) messages else emptyList() }
        assertTrue(folders.replace(initial))
        assertEquals(2L, folders.unreadCount(null))
        val originalRevision = folders.revision
        val unchanged = folders.baseline().prepare {
            if (it == Category.PERSONAL) messages.map { row -> row.copy() } else emptyList()
        }
        assertTrue(folders.replace(unchanged))
        assertEquals(originalRevision, folders.revision)
        assertSame(messages, folders.page.rows)

        val changed = listOf(messages.single().copy(preview = "Updated under the same ID"))
        val next = folders.baseline().prepare { if (it == Category.PERSONAL) changed else emptyList() }
        folders.select(transactions)
        assertTrue(folders.replace(next))
        assertEquals(originalRevision + 1, folders.revision)
        assertTrue(folders.page.rows!!.isEmpty())
        folders.select(personal)
        assertSame(changed, folders.page.rows)
    }

    @Test
    fun refreshCannotReviveFilteredRowsOrOverwriteAnEditDuringPreparation() {
        val folders = FolderResults()
        val prepared = folders.baseline().prepare { messages }
        val query = personal.copy(query = "station")
        folders.publish(folders.select(query), messages)
        assertTrue(folders.replace(prepared))
        assertEquals(query, folders.page.filters)
        assertNull(folders.page.rows)

        val obsolete = folders.baseline().prepare { messages }
        folders.invalidate()
        assertFalse(folders.replace(obsolete))
        folders.select(personal)
        assertNull(folders.page.rows)
    }
}
