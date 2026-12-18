package dev.bytebaker.folio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import uniffi.organizer.Category
import uniffi.organizer.Row
import uniffi.organizer.SearchResults

/** Only the UI thread publishes pages. A null list means the requested result is pending. */
internal class FolderResults {
    data class Page(val filters: Filters, val rows: List<Row>?, val search: SearchResults? = null)
    class Baseline(val revision: Long, private val previous: Map<Category, List<Row>>) {
        /** Compare complete rows on the rebuild worker, including the matched SMS identity. */
        fun prepare(read: (Category) -> List<Row>): Prepared {
            val rows = Category.entries.associateWith { category ->
                val fresh = read(category)
                previous[category]?.takeIf { it == fresh } ?: fresh
            }
            return Prepared(revision, rows, rows.all { (category, list) -> list === previous[category] })
        }
    }

    class Prepared(val revision: Long, val rows: Map<Category, List<Row>>, val allUnchanged: Boolean) {
        val unread = rows.mapValues { (_, items) -> items.unreadTotal() }
    }

    private val summaries = mutableStateMapOf<Category, List<Row>>()
    private var counts by mutableStateOf(emptyMap<Category, Long>())
    private var request = 0L
    var revision by mutableLongStateOf(0L)
        private set
    var page by mutableStateOf(Page(Filters(), null), referentialEqualityPolicy())
        private set

    fun select(filters: Filters): Long {
        request++
        page = Page(filters, filters.summaryCategory?.let(summaries::get))
        return request
    }

    fun extendSearch(): Long = ++request

    fun publish(token: Long, rows: List<Row>, unread: Long = rows.unreadTotal(), search: SearchResults? = null) {
        if (token != request) return
        val filters = page.filters
        filters.summaryCategory?.let { warm(token, it, rows, unread) }
        page = Page(filters, rows, search)
    }

    fun missing(category: Category) = category !in summaries
    fun rows(category: Category): List<Row>? = summaries[category]

    fun warm(token: Long, category: Category, rows: List<Row>, unread: Long = rows.unreadTotal()) {
        if (token != request) return
        summaries[category] = rows
        counts = counts + (category to unread)
    }

    fun unreadCount(category: Category?): Long? {
        if (category != null) return counts[category]
        return if (counts.size == Category.entries.size) counts.values.sum() else null
    }

    fun baseline() = Baseline(revision, summaries.toMap())

    fun replace(prepared: Prepared, refreshedPage: Page? = null): Boolean {
        if (revision != prepared.revision) return false
        request++
        if (!prepared.allUnchanged) revision++
        summaries.clear()
        summaries.putAll(prepared.rows)
        counts = prepared.unread
        val filters = page.filters
        val next = refreshedPage?.takeIf { it.filters == filters }
            ?: Page(filters, filters.summaryCategory?.let(summaries::get))
        if (page.rows !== next.rows || page.search !== next.search) page = next
        return true
    }

    fun invalidate() {
        request++
        revision++
        summaries.clear()
        counts = emptyMap()
        page = Page(page.filters, null)
    }
}

internal fun List<Row>.unreadTotal(): Long = sumOf { it.unreadCount.toLong() }
private val Filters.summaryCategory get() = category?.takeIf { mailbox == null && query.isEmpty() && !unread && !starred }
internal val Filters.unfiltered get() = summaryCategory != null
