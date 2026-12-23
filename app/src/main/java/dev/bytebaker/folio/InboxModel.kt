package dev.bytebaker.folio

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.CancellationSignal
import android.os.Trace
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.bytebaker.folio.transport.PrivateMessageNotifications
import dev.bytebaker.folio.transport.SmsArrival
import dev.bytebaker.folio.transport.notificationKey
import dev.bytebaker.folio.transport.readNotifiedSms
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import uniffi.organizer.Category
import uniffi.organizer.Conversation
import uniffi.organizer.Inbox
import uniffi.organizer.Mailbox
import uniffi.organizer.CleanupCandidate
import uniffi.organizer.savedSenderRuleAddresses
import uniffi.organizer.PhoneSms
import uniffi.organizer.Row
import uniffi.organizer.SearchResults
import uniffi.organizer.openBackup
import uniffi.organizer.openGroupedPhoneInbox

data class Filters(
    val category: Category? = Category.PERSONAL,
    val starred: Boolean = false,
    val unread: Boolean = false,
    val query: String = "",
    val mailbox: Mailbox? = null,
)

enum class InboxSource { SETUP, PHONE, BACKUP }
enum class PhoneIssue { PERMISSION, UNAVAILABLE }
internal class SmsDeleteRequest(val messages: List<PhoneSms>, val revision: Long, val epoch: Long, val folder: Category? = null)
private val indexWorker = Dispatchers.IO.limitedParallelism(1)
private const val SEARCH_SENDERS = 5u
private const val SEARCH_MESSAGES = 25u
private val Filters.globalSearch get() = category == null && mailbox == null && !starred && query.isNotBlank()

private inline fun <T> traced(name: String, block: () -> T): T {
    Trace.beginSection(name)
    try {
        return block()
    } finally {
        Trace.endSection()
    }
}

class InboxModel(private val app: Application) : AndroidViewModel(app) {
    private val phonePrefs by lazy { app.getSharedPreferences("phone", 0) }
    internal val archiveLock = ArchiveLock(app)
    private var archiveSession = false
    private val store = PhoneSmsStore(app)
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private val releaseWorker = worker.asExecutor()
    private val rebuildWorker = Dispatchers.Default.limitedParallelism(1)
    private val folders = FolderResults()
    private var inbox: Inbox? = null
    private var phoneSignature: PhoneSmsStore.Signature? = null
    private var phoneGrouping: ByteArray? = null
    private var lookup: Job? = null
    private var fileJob: Job? = null
    private var watch: Job? = null
    private var pausedReview: Long? = null
    private val updatingAfterWrite get() = loadingHistory && inbox != null && source == InboxSource.PHONE
    @Volatile private var indexGeneration = 0L
    private var active = false
    private var resumeGeneration = 0L
    private var openAddress: String? = null
    private var entireThread = false
    private var pendingSent: SentSmsTarget? = null
    private var pendingNotice: Uri? = null
    private var sentTimeout: Job? = null
    private var senderLimit = SEARCH_SENDERS
    private var messageLimit = SEARCH_MESSAGES
    private var searchContacts = false

    val filters get() = folders.page.filters
    val rows get() = folders.page.rows.orEmpty()
    val rowsPending get() = folders.page.rows == null
    val searchResults get() = folders.page.search
    internal val folderRevision get() = folders.revision
    internal var inboxRevision by mutableLongStateOf(0L)
        private set
    @Volatile internal var phoneReviewEpoch = 0L
        private set
    var conversation by mutableStateOf<Conversation?>(null)
        private set
    internal var conversationRevision by mutableLongStateOf(-1L)
        private set
    internal var notificationOpenRevision by mutableLongStateOf(0L)
        private set
    var focusId = 0L
        private set
    var source by mutableStateOf(if (canReadPhone()) InboxSource.PHONE else InboxSource.SETUP)
        private set
    var loading by mutableStateOf(source == InboxSource.PHONE)
        private set
    var loadingHistory by mutableStateOf(source == InboxSource.PHONE)
        private set
    var invalidFile by mutableStateOf(false)
    var phoneIssue by mutableStateOf(if (source == InboxSource.SETUP) PhoneIssue.PERMISSION else null)
        private set
    internal var smsDeleteRequest by mutableStateOf<SmsDeleteRequest?>(null)
        private set
    internal var deletingSms by mutableStateOf(false)
        private set

    fun canReadPhone() = app.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    private suspend fun <T> fromCompleteInbox(read: (Inbox) -> T): T? {
        if (loading || loadingHistory || !accessAvailable()) return null
        val data = inbox ?: return null
        val revision = inboxRevision
        val result = withContext(worker) { read(data) }
        return result.takeIf { revision == inboxRevision && data === inbox && !loading && accessAvailable() }
    }

    internal suspend fun blockedSenders(): List<String>? = fromCompleteInbox { it.blocklist() }

    internal suspend fun businessCleanupCandidates(): List<CleanupCandidate>? =
        if (source == InboxSource.PHONE) fromCompleteInbox { it.businessCleanupCandidates() } else null

    internal fun folderRows(category: Category): List<Row>? = folders.rows(category)
    internal suspend fun starredFolderRows(): List<Row>? = fromCompleteInbox { it.rows(null, true, false, "") }

    fun unreadCount(category: Category?): Long? = if (source == InboxSource.SETUP || loading) null else folders.unreadCount(category)

    internal suspend fun phoneOtpCandidates(cutoff: Long): List<CleanupCandidate>? =
        if (source == InboxSource.PHONE) fromCompleteInbox { it.otpCandidates(cutoff) } else null

    internal fun phoneCleanupProtected(sms: CleanupCandidate): Boolean? {
        if (source != InboxSource.PHONE || loadingHistory || !canReadPhone()) return null
        return inbox?.cleanupProtected(sms.id, sms.address, sms.time)
    }

    /** The store checks each write. Pause provider reads until the entire confirmed batch ends. */
    internal suspend fun <T> reconcilePhoneWrites(epoch: Long, write: suspend () -> T): T? {
        if (source != InboxSource.PHONE || loading || loadingHistory || !canReadPhone() ||
            phoneReviewEpoch != epoch || pausedReview != null) {
            return null
        }
        pausedReview = epoch
        indexGeneration++
        watch?.cancel()
        try {
            // A confirmed delete or restore must never leave a readable pre-write snapshot.
            withContext(indexWorker) { app.deleteDatabase(OrganizerDatabase.NAME) }
            return write()
        } finally {
            pausedReview = null
            if (source == InboxSource.PHONE && phoneReviewEpoch == epoch) {
                // Keep the visible lists mounted. Force a fresh read and rebuild the disk index
                // even if a provider denied every write and its contents didn't change.
                phoneSignature = null
                loadingHistory = true
                if (active) watchPhone()
            }
        }
    }

    fun onStart(afterFirstDraw: ((() -> Unit) -> Unit)? = null) {
        active = true
        val generation = ++resumeGeneration
        if (source == InboxSource.BACKUP) return
        if (fileJob?.isActive == true) {
            if (source == InboxSource.PHONE && !canReadPhone()) leavePhone(PhoneIssue.PERMISSION)
            return
        }
        if (source == InboxSource.PHONE && inbox != null && afterFirstDraw != null && canReadPhone()) {
            // Cached rows can draw now. The subsequent full read also catches silent edits while stopped.
            afterFirstDraw {
                if (active && generation == resumeGeneration && source == InboxSource.PHONE &&
                    fileJob?.isActive != true && watch?.isActive != true) watchPhone()
            }
        } else {
            openPhone()
        }
    }

    fun onStop() {
        active = false
        if (archiveLock.enabled) closeArchive()
        watch?.cancel()
        watch = null
        if (source == InboxSource.PHONE && inbox == null && loadingHistory) {
            replaceInbox(null)
            openAddress = null
            loading = true
        }
    }

    fun openPhone() {
        fileJob?.cancel()
        if (!canReadPhone()) {
            leavePhone(PhoneIssue.PERMISSION)
            return
        }
        phoneIssue = null
        if (source != InboxSource.PHONE) {
            phoneReviewEpoch++
            replaceInbox(null)
            openAddress = null
            conversation = null
            folders.select(Filters())
            source = InboxSource.PHONE
            loading = true
            loadingHistory = true
        }
        if (active) watchPhone()
    }

    fun closeBackup() = openPhone()

    fun followSentMessage(address: String, started: Long, bodySha256: String, providerId: Long?) {
        if (source == InboxSource.BACKUP || fileJob?.isActive == true || !canReadPhone() ||
            !MessagingActions.canReply(address)) return
        val now = System.currentTimeMillis()
        if (started <= 0L || started > now + 2000L || bodySha256.length != 64) return
        pendingNotice = null
        clearSentTarget()
        val recipient = address.filter { it == '+' || it in '0'..'9' }
        pendingSent = SentSmsTarget(recipient, started, now, bodySha256, providerId)
        sentTimeout = viewModelScope.launch {
            delay(30_000)
            pendingSent = null
        }
        openPhone()
    }

    internal fun followNotifiedMessage(key: Uri) {
        if (!canReadPhone() || key.scheme != "folio-sms-notice" || key.authority != "sms") return
        clearSentTarget()
        pendingNotice = key
        openPhone()
    }

    private fun clearSentTarget() {
        sentTimeout?.cancel()
        pendingSent = null
    }

    private suspend fun readMessages(
        previous: PhoneSmsStore.Signature?, needRows: Boolean, onHeader: ((PhoneSmsStore.Header) -> Unit)? = null,
    ): PhoneSmsStore.Snapshot = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            try {
                continuation.resume(traced("Folio.readSms") { store.snapshot(previous, needRows, signal, onHeader) })
            } catch (failure: RuntimeException) {
                continuation.resumeWithException(failure)
            }
        }
    }

    private fun watchPhone() {
        if (pausedReview == phoneReviewEpoch) return
        watch?.cancel()
        watch = viewModelScope.launch {
            try {
                coroutineScope {
                    val registered = CompletableDeferred<Unit>()
                    val header = CompletableDeferred<PhoneSmsStore.Header>()
                    val numberGrouping = async(Dispatchers.IO) { PhoneNumberGrouping.read(app) }
                    // Registration must precede the first query. Neither needs the main thread.
                    var initial = if (inbox == null) async(Dispatchers.IO) {
                        registered.await()
                        readMessages(null, true) { header.complete(it) }
                    } else null
                    callbackFlow {
                        val stop = store.observe { trySend(Unit) }
                        val notifiedRead = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                            if (key == NOTICE_READS && pendingNoticeReads().isNotEmpty()) trySend(Unit)
                        }
                        phonePrefs.registerOnSharedPreferenceChangeListener(notifiedRead)
                        registered.complete(Unit)
                        trySend(Unit)
                        awaitClose {
                            phonePrefs.unregisterOnSharedPreferenceChangeListener(notifiedRead)
                            stop()
                        }
                    }.flowOn(Dispatchers.IO).conflate().collect {
                        val first = initial
                        initial = null
                        refreshPhone(first, header, numberGrouping.await())
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: RuntimeException) {
                if (isActive) leavePhone(if (failure is SecurityException) PhoneIssue.PERMISSION else PhoneIssue.UNAVAILABLE)
            }
        }
    }

    private fun savedEdits() = phonePrefs.getString("changes", null).orEmpty()

    private fun pendingNoticeReads() = phonePrefs.getStringSet(NOTICE_READS, null).orEmpty()

    private fun noticeReadIds(keys: Set<String>): Set<Long> = keys.mapNotNullTo(mutableSetOf()) {
        Uri.parse(it).pathSegments.firstOrNull()?.toLongOrNull()
    }

    /** Show only entire, last-synced folders. Taps wait for the full provider digest before opening. */
    private suspend fun loadIndex(header: Deferred<PhoneSmsStore.Header>, saved: String, grouping: ByteArray): InboxIndex.Cached? {
        val baseline = folders.baseline()
        val (cached, prepared) = withContext(indexWorker) {
            if (!canReadPhone()) return@withContext null
            val cache = traced("Folio.loadIndex") { InboxIndex(app).read(saved, grouping) } ?: return@withContext null
            cache to cache.rows?.let { baseline.prepare(it::getValue) }
        } ?: return null
        if (prepared != null && pendingSent == null && cached.header == header.await()) {
            if (active && source == InboxSource.PHONE && inbox == null && accessAvailable()) {
                traced("Folio.publishIndex") {
                    if (folders.replace(prepared)) loading = false
                }
            }
        }
        return cached
    }

    private suspend fun refreshPhone(
        first: Deferred<PhoneSmsStore.Snapshot>?, header: Deferred<PhoneSmsStore.Header>, numberGrouping: PhoneNumberGrouping,
    ) {
        val previous = inbox
        val signature = phoneSignature
        val sent = pendingSent
        val notice = pendingNotice
        val afterWrite = updatingAfterWrite
        val shownThread = conversation.takeIf { afterWrite }
        val shownAnchor = focusId
        val saved = if (first != null) withContext(Dispatchers.IO) { savedEdits() } else ""
        val noticeReads = pendingNoticeReads()
        val grouping = numberGrouping.fingerprint
        val local = if (first != null && noticeReads.isEmpty()) loadIndex(header, saved, grouping) else null
        val sameGrouping = grouping.contentEquals(phoneGrouping)
        val initial = first?.await()
        // A cold scan may have started before a notification action finished writing the provider.
        val snapshot = initial?.takeIf { noticeReads.isEmpty() }
            ?: readMessages(signature, sent != null || notice != null || !sameGrouping || noticeReads.isNotEmpty())
        if (previous != null && snapshot.signature.matches(signature) && sameGrouping && noticeReads.isEmpty()) {
            val confirmed = if (sent != null) withContext(rebuildWorker) {
                sent.find(checkNotNull(snapshot.messages))
            } else null
            val notified = notice?.let {
                withContext(rebuildWorker) { findNotice(it, checkNotNull(snapshot.messages)) }
            }
            if (source != InboxSource.PHONE || previous !== inbox || !accessAvailable()) return
            phoneSignature = snapshot.signature
            if (selectNotified(notice, notified) || selectConfirmed(sent, confirmed)) {
                openAddress?.let(::show)
            } else if (rowsPending && conversation == null && lookup?.isActive != true) {
                openAddress?.let(::show) ?: filter(filters)
            }
            return
        }
        val messages = checkNotNull(snapshot.messages)
        val cached = local?.takeIf {
            it.header == snapshot.signature.header && it.digest.contentEquals(snapshot.signature.digest)
        }
        // The provider can replace an older SMS without changing its ID or the leading row.
        if (first != null && cached == null) openAddress = null
        val baseline = if (afterWrite || openAddress == null) folders.baseline() else null
        val filterToRefresh = filters.takeIf { afterWrite && !it.unfiltered }
        val maxSenders = senderLimit
        val maxMessages = messageLimit
        val epoch = phoneReviewEpoch
        // An older, cancelled conversation lookup may still be marking messages read in Rust.
        if (baseline != null) withContext(worker) { }
        val contacts = filterToRefresh?.let { contactMatches(it) }.orEmpty()
        withContext(rebuildWorker) {
            val data = traced("Folio.buildInbox") {
                val rules = savedSenderRuleAddresses(if (first != null) saved else savedEdits())
                val aliases = numberGrouping.aliases(messages, rules)
                previous?.refreshGroupedPhone(messages, aliases)
                    ?: openGroupedPhoneInbox(messages, saved, cached?.labels ?: byteArrayOf(), aliases)
            }
            var installed = false
            try {
                ensureActive()
                if (noticeReads.isNotEmpty()) reconcileNoticeReads(data, messages, noticeReads, epoch)
                val prepared = baseline?.prepare { category ->
                    cached?.rows?.getValue(category) ?: traced("Folio.warmFolder") { data.rows(category, false, false, "") }
                }
                val refreshedPage = filterToRefresh?.let { queryRows(data, it, maxSenders, maxMessages, contacts) }
                val survivor = shownThread?.let { survivingAnchor(it, shownAnchor, messages) }
                val confirmed = sent?.find(messages)
                val notified = notice?.let { findNotice(it, messages) }
                withContext(Dispatchers.Main.immediate) publish@{
                    if (source != InboxSource.PHONE || epoch != phoneReviewEpoch ||
                        previous !== inbox || !accessAvailable()) return@publish
                    if (first != null && cached == null) openAddress = null
                    if (shownThread != null && shownThread === conversation) {
                        openAddress = survivor?.address
                        if (survivor == null) conversation = null else focusId = survivor.id
                    }
                    if (!selectNotified(notice, notified)) selectConfirmed(sent, confirmed)
                    val address = openAddress
                    val page = refreshedPage.takeIf {
                        contacts.isEmpty() || searchContacts && app.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
                    }
                    replaceInbox(data, prepared.takeIf { address == null }, snapshot.signature, page)
                    phoneGrouping = grouping
                    if (cached?.rows == null) syncIndex(data, messages)
                    installed = true
                    loadingHistory = false
                    if (address != null) show(address) else if (rowsPending) filter(filters)
                    loading = false
                }
            } finally {
                if (!installed) data.close()
            }
        }
    }

    private fun reconcileNoticeReads(data: Inbox, messages: List<PhoneSms>, observed: Set<String>, epoch: Long) {
        val ids = noticeReadIds(observed)
        val matching = messages.asSequence().filter { it.id in ids && !it.outgoing && !it.unread }
            .map { it.noticeReadKey() to it }.filter { it.first in observed }.toMap()
        synchronized(phonePrefs) {
            if (epoch != phoneReviewEpoch || !canReadPhone()) return
            val pending = pendingNoticeReads().intersect(observed)
            if (pending.isEmpty()) return
            for (key in pending) matching[key]?.let { sms ->
                data.acknowledgePhoneRead(sms.id, sms.address, sms.body, sms.time)
            }
            writePhoneChanges(data, pending)
        }
    }

    private fun survivingAnchor(thread: Conversation, focus: Long, messages: List<PhoneSms>): PhoneSms? {
        val previous = thread.messages.associateBy { it.id }
        var latest: PhoneSms? = null
        for (sms in messages) {
            val bubble = previous[sms.id] ?: continue
            if (bubble.address != sms.address || bubble.body != sms.body ||
                bubble.time != sms.time || bubble.outgoing != sms.outgoing) continue
            if (sms.id == focus) return sms
            if (latest == null) latest = sms
        }
        return latest
    }

    private fun selectConfirmed(sent: SentSmsTarget?, confirmed: PhoneSms?): Boolean {
        if (confirmed == null || sent !== pendingSent) return false
        clearSentTarget()
        openAddress = confirmed.address
        focusId = confirmed.id
        entireThread = false
        return true
    }

    private fun findNotice(key: Uri, messages: List<PhoneSms>): PhoneSms? {
        val id = key.pathSegments.firstOrNull()?.toLongOrNull() ?: return null
        val sms = messages.firstOrNull { it.id == id && !it.outgoing && it.noticeReadKey() == key.toString() } ?: return null
        return sms.takeUnless { app.isBlockedSender(it.address) || app.isLockedArchiveSender(it.address) }
    }

    private fun selectNotified(key: Uri?, sms: PhoneSms?): Boolean {
        if (key == null || key != pendingNotice) return false
        pendingNotice = null
        if (sms == null) return false
        archiveSession = false
        folders.select(Filters())
        openAddress = sms.address
        focusId = sms.id
        entireThread = false
        notificationOpenRevision++
        return true
    }

    private fun leavePhone(issue: PhoneIssue) {
        if (issue == PhoneIssue.PERMISSION) viewModelScope.launch(indexWorker) {
            if (!canReadPhone()) app.deleteDatabase(OrganizerDatabase.NAME)
        }
        clearSentTarget()
        watch?.cancel()
        if (source != InboxSource.SETUP) phoneReviewEpoch++
        phoneIssue = issue
        replaceInbox(null)
        source = InboxSource.SETUP
        openAddress = null
        conversation = null
        loadingHistory = false
        loading = false
    }

    private fun accessAvailable(): Boolean {
        if (source != InboxSource.PHONE || canReadPhone()) {
            return true
        }
        leavePhone(PhoneIssue.PERMISSION)
        return false
    }

    private fun replaceInbox(next: Inbox?, prepared: FolderResults.Prepared? = null, signature: PhoneSmsStore.Signature? = null,
        refreshedPage: FolderResults.Page? = null) {
        lookup?.cancel()
        if (prepared == null || !folders.replace(prepared, refreshedPage)) folders.invalidate()
        val old = inbox
        inbox = next
        phoneSignature = signature
        inboxRevision++
        // Finish queued native lookups before releasing their snapshot.
        if (old != null) releaseWorker.execute(old::close)
    }

    fun load(uri: Uri, onOpened: () -> Unit = {}) {
        clearSentTarget()
        phoneReviewEpoch++
        watch?.cancel()
        lookup?.cancel()
        folders.invalidate()
        fileJob?.cancel()
        loading = true
        fileJob = viewModelScope.launch(Dispatchers.IO) {
            val next = readFile(uri)
            var installed = false
            try {
                withContext(Dispatchers.Main.immediate) {
                    if (next == null) {
                        invalidFile = true
                        if (source == InboxSource.PHONE && active) watchPhone() else if (inbox != null) filter(filters)
                    } else {
                        replaceInbox(next)
                        installed = true
                        source = InboxSource.BACKUP
                        phoneIssue = null
                        loadingHistory = false
                        openAddress = null
                        conversation = null
                        filter(Filters())
                        onOpened()
                    }
                    loading = false
                }
            } finally {
                if (!installed) next?.close()
            }
        }
    }

    private suspend fun readFile(uri: Uri): Inbox? {
        try {
            val resolver = getApplication<Application>().contentResolver
            val bytes = ByteArrayOutputStream()
            resolver.openInputStream(uri)?.use { stream ->
                val buffer = ByteArray(8192)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (bytes.size() + count > 8 * 1024 * 1024) return null
                    bytes.write(buffer, 0, count)
                }
            } ?: return null
            return openBackup(bytes.toByteArray())
        } catch (_: IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        }
    }

    fun filter(next: Filters) {
        if (next.mailbox == Mailbox.BLOCKED || (next.mailbox == Mailbox.ARCHIVE && archiveLock.enabled && !archiveSession)) return
        if (next.mailbox != Mailbox.ARCHIVE) archiveSession = false
        requestRows(next, false)
    }

    internal fun openArchive() {
        archiveSession = archiveLock.enabled
        filter(Filters(category = null, mailbox = Mailbox.ARCHIVE))
    }

    internal fun closeArchive() {
        archiveSession = false
        if (filters.mailbox != Mailbox.ARCHIVE) return
        lookup?.cancel()
        openAddress = null
        conversation = null
        if (!deletingSms) smsDeleteRequest = null
        if (active) filter(Filters()) else folders.select(Filters())
    }

    internal fun contactSearchAccess(allowed: Boolean?) {
        searchContacts = allowed == true
        if (source != InboxSource.PHONE || openAddress != null || !filters.globalSearch) return
        if (allowed == null) {
            // The activity paused. Hide aliases now and wait for its next permission check.
            lookup?.cancel()
            folders.select(filters)
        } else if (active) {
            requestRows(filters, false)
        }
    }

    fun moreSearchSenders() {
        if (searchResults?.moreSenders != true) return
        senderLimit += SEARCH_SENDERS
        requestRows(filters, true)
    }

    fun moreSearchMessages() {
        if (searchResults?.moreMessages != true) return
        messageLimit += SEARCH_MESSAGES
        requestRows(filters, true)
    }

    private fun requestRows(next: Filters, extendSearch: Boolean) {
        if (!accessAvailable()) return
        if (next != filters) {
            clearSentTarget()
            senderLimit = SEARCH_SENDERS
            messageLimit = SEARCH_MESSAGES
        }
        if (inbox == null) openAddress = null
        val token = traced("Folio.selectRows") { if (extendSearch) folders.extendSearch() else folders.select(next) }
        val data = inbox ?: return
        val maxSenders = senderLimit
        val maxMessages = messageLimit
        lookup?.cancel()
        lookup = viewModelScope.launch {
            if (rowsPending || extendSearch) {
                val contacts = contactMatches(next)
                val result = withContext(worker) { queryRows(data, next, maxSenders, maxMessages, contacts) }
                if (!accessAvailable()) {
                    return@launch
                }
                if (contacts.isNotEmpty() && app.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                    requestRows(next, false)
                    return@launch
                }
                val found = checkNotNull(result.rows)
                folders.publish(token, found, if (next.unfiltered) found.unreadTotal() else 0L, result.search)
            }
            if (next.unfiltered || next.category == null || next.mailbox != null) {
                for (category in Category.entries) {
                    if (folders.missing(category)) {
                        val summary = withContext(worker) {
                            traced("Folio.warmFolder") {
                                val result = data.rows(category, false, false, "")
                                result to result.unreadTotal()
                            }
                        }
                        if (!accessAvailable()) {
                            return@launch
                        }
                        folders.warm(token, category, summary.first, summary.second)
                    }
                }
            }
        }
    }

    private suspend fun contactMatches(filter: Filters): List<String> =
        if (filter.globalSearch && source == InboxSource.PHONE && searchContacts) {
            withContext(Dispatchers.IO) { matchingContactNumbers(app, filter.query) }
        } else emptyList()

    private fun queryRows(data: Inbox, filter: Filters, maxSenders: UInt, maxMessages: UInt,
        contacts: List<String>): FolderResults.Page = traced("Folio.queryRows") {
        val search = if (filter.globalSearch) {
            data.searchMessages(filter.query, filter.unread, maxSenders, maxMessages, contacts, !archiveLock.enabled)
        } else null
        val rows = when {
            search != null -> search.senders + search.messages
            filter.mailbox != null -> data.mailboxRows(filter.mailbox, filter.unread, filter.query)
            else -> data.rows(filter.category, filter.starred, filter.unread, filter.query)
        }
        FolderResults.Page(filter, rows, search)
    }

    fun open(row: Row) {
        if (pausedReview != null || updatingAfterWrite || !accessAvailable() || rows.none { it === row }) return
        clearSentTarget()
        pendingNotice = null
        focusId = row.matchId
        openAddress = row.address
        entireThread = filters.mailbox != null || (filters.category == null && searchResults == null && !filters.starred)
        if (inbox != null) show(row.address)
    }

    fun openMessage(address: String, id: Long, revision: Long = inboxRevision) {
        if (revision != inboxRevision || pausedReview != null || loading || loadingHistory || inbox == null || !accessAvailable()) return
        clearSentTarget()
        pendingNotice = null
        focusId = id
        openAddress = address
        entireThread = false
        show(address)
    }

    // A visible thread can outlive its snapshot while the next lookup is running.
    private fun isCurrentThread(thread: Conversation, revision: Long) =
        thread === conversation && revision == conversationRevision && revision == inboxRevision

    internal fun setThreadStars(thread: Conversation, ids: Set<Long>, starred: Boolean, revision: Long) {
        if (!isCurrentThread(thread, revision) || pausedReview != null ||
            updatingAfterWrite || !accessAvailable()) return
        val selected = thread.messages.filter { it.id in ids }.map { it.id }
        if (selected.isEmpty() || inbox?.setStars(selected, starred) != true) return
        inboxRevision++
        saveChanges()
        show(openAddress ?: thread.address)
    }

    internal fun move(thread: Conversation, category: Category?, revision: Long) {
        if (!isCurrentThread(thread, revision) || pausedReview != null || updatingAfterWrite || !accessAvailable()) return
        val address = thread.address
        inbox?.moveThread(address, category)
        inboxRevision++
        saveChanges()
        show(openAddress ?: address)
    }

    fun setMailbox(address: String, mailbox: Mailbox?) = setMailbox(setOf(address), mailbox)

    internal fun setThreadMailbox(thread: Conversation, mailbox: Mailbox?, revision: Long) {
        if (isCurrentThread(thread, revision)) setMailbox(setOf(thread.address), mailbox, revision)
    }

    fun setMailbox(addresses: Set<String>, mailbox: Mailbox?, revision: Long = inboxRevision) {
        if (revision != inboxRevision) return
        val selected = addresses.toList()
        editInbox(revision, archive = mailbox == Mailbox.ARCHIVE) { data ->
            selected.forEach { data.setMailbox(it, mailbox) }
        }
    }

    internal fun updateBlocklist(address: String, blocked: Boolean) {
        if (source != InboxSource.PHONE) return
        editInbox { data -> data.setSenderBlocked(address.senderKey(app.dialCountry()), blocked) }
    }

    fun markAllRead() {
        val mailbox = filters.mailbox
        editInbox { data ->
            data.markMailboxRead(mailbox)
            dismissNoticesReadBy(data, null, null, mailbox)
        }
    }

    fun setRowsRead(selected: Set<Long>, read: Boolean, revision: Long) {
        val mailbox = filters.mailbox
        editRows(selected, revision, markUnread = !read) { data, addresses, folder ->
            data.setRowsRead(addresses, folder, read)
            if (read) dismissNoticesReadBy(data, addresses, folder, mailbox)
        }
    }

    private fun dismissNoticesReadBy(data: Inbox, addresses: List<String>?, folder: Category?, mailbox: Mailbox?) {
        if (source != InboxSource.PHONE) return
        val notices = PrivateMessageNotifications.activeMessages(app).mapNotNull { key ->
            runCatching { app.readNotifiedSms(Intent().setData(key)) }.getOrNull()
        }
        if (notices.isEmpty()) return
        val candidates = data.phoneMessagesForSelection(
            addresses ?: notices.map { it.address }.distinct(), folder, mailbox, notices.map { it.id },
        ).mapTo(HashSet()) { it.noticeReadKey() }
        notices.filter { it.notificationKey().toString() in candidates }
            .forEach { PrivateMessageNotifications.dismiss(app, it) }
    }

    fun moveRows(selected: Set<Long>, category: Category?, revision: Long) {
        editRows(selected, revision) { data, addresses, folder ->
            data.moveRows(addresses, folder, category)
        }
    }

    private fun editRows(selected: Set<Long>, revision: Long, markUnread: Boolean = false,
        edit: (Inbox, List<String>, Category?) -> Unit) {
        if (revision != inboxRevision || filters.starred || filters.query.isNotEmpty()) return
        val folder = filters.category
        val mailbox = filters.mailbox
        val addresses = rows.filter { it.matchId in selected }.map { it.address }
        if (addresses.isEmpty()) return
        val supersedesReads: ((Inbox, List<Long>) -> List<PhoneSms>)? = if (markUnread) {
            { data, ids -> data.phoneMessagesForSelection(addresses, folder, mailbox, ids) }
        } else null
        editInbox(revision, supersedesReads = supersedesReads) { edit(it, addresses, folder) }
    }

    fun unstarMessages(ids: Collection<Long>, revision: Long = inboxRevision) {
        if (revision != inboxRevision || !filters.starred || ids.isEmpty()) return
        val requested = ids.toHashSet()
        val selected = rows.filter { it.starred && it.matchId in requested }.map { it.matchId }
        if (selected.isNotEmpty()) editInbox(revision) { it.unstarMessages(selected) }
    }

    internal fun reviewFolderDeletion(ids: Set<Long>, revision: Long) {
        if (source != InboxSource.PHONE || revision != inboxRevision || rowsPending || filters.query.isNotEmpty()) return
        val filter = filters
        val selected = rows.filter { it.matchId in ids }
        if (selected.isEmpty()) return
        val addresses = selected.map { it.address }.distinct()
        val messageIds = if (filter.starred) selected.map { it.matchId } else null
        val epoch = phoneReviewEpoch
        viewModelScope.launch {
            val messages = fromCompleteInbox {
                it.phoneMessagesForSelection(addresses, filter.category.takeIf { filter.mailbox == null },
                    filter.mailbox, messageIds)
            } ?: return@launch
            if (messages.isNotEmpty() && filters == filter && conversation == null &&
                epoch == phoneReviewEpoch && revision == inboxRevision) {
                smsDeleteRequest = SmsDeleteRequest(messages, revision, epoch, filter.category.takeIf { filter.mailbox == null })
            }
        }
    }

    internal fun reviewThreadDeletion(thread: Conversation, ids: Set<Long>, revision: Long) {
        if (source != InboxSource.PHONE || !isCurrentThread(thread, revision) ||
            loading || loadingHistory || !accessAvailable()) return
        val messages = thread.messages.filter { it.id in ids }.map {
            PhoneSms(it.id, it.address, it.body, it.time, it.outgoing, unread = false)
        }
        if (messages.isNotEmpty()) smsDeleteRequest = SmsDeleteRequest(messages, revision, phoneReviewEpoch)
    }

    internal fun dismissSmsDeletion() {
        if (!deletingSms) smsDeleteRequest = null
    }

    internal fun confirmSmsDeletion(request: SmsDeleteRequest) {
        if (request !== smsDeleteRequest || deletingSms || !app.holdsSmsRole()) return
        if (request.revision != inboxRevision || request.epoch != phoneReviewEpoch) {
            smsDeleteRequest = null
            Toast.makeText(app, "The inbox changed. Select the messages again.", Toast.LENGTH_LONG).show()
            return
        }
        deletingSms = true
        viewModelScope.launch {
            try {
                val count = reconcilePhoneWrites(request.epoch) {
                    store.deleteSelected(request.messages) { phoneReviewEpoch == request.epoch }
                } ?: 0
                val total = request.messages.size
                val message = when {
                    count == 0 -> "No messages deleted"
                    count < total -> "Deleted $count of $total messages"
                    count == 1 -> "Deleted 1 message"
                    else -> "Deleted $count messages"
                }
                Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
            } finally {
                smsDeleteRequest = null
                deletingSms = false
            }
        }
    }

    private fun editInbox(revision: Long? = null, archive: Boolean = false,
        supersedesReads: ((Inbox, List<Long>) -> List<PhoneSms>)? = null, edit: (Inbox) -> Unit) {
        if (pausedReview != null || loading || loadingHistory || !accessAvailable()) return
        val data = inbox ?: return
        val phone = source == InboxSource.PHONE
        val epoch = phoneReviewEpoch
        lookup?.cancel()
        folders.invalidate()
        viewModelScope.launch {
            val completed = withContext(worker) {
                if (phoneReviewEpoch != epoch || (phone && !canReadPhone()) ||
                    (revision != null && revision != inboxRevision)) return@withContext false
                if (phone && supersedesReads != null) synchronized(phonePrefs) {
                    val pending = pendingNoticeReads()
                    val discarded = if (pending.isEmpty()) emptySet() else supersedesReads(data, noticeReadIds(pending).toList()).asSequence()
                        .filterNot { it.outgoing }.map { it.noticeReadKey() }.filter { it in pending }.toSet()
                    edit(data)
                    savePhoneChanges(data, discarded)
                } else {
                    edit(data)
                    if (phone && archive) PrivateMessageNotifications.updateArchive(app) { savePhoneChanges(data) }
                    else if (phone) savePhoneChanges(data)
                }
                true
            }
            if (!accessAvailable()) return@launch
            if (completed && phoneReviewEpoch == epoch &&
                (data === inbox || (phone && source == InboxSource.PHONE))) {
                inboxRevision++
                folders.invalidate()
                back()
            }
        }
    }

    private fun saveChanges() {
        val data = inbox ?: return
        if (source == InboxSource.PHONE) savePhoneChanges(data)
    }

    private fun savePhoneChanges(data: Inbox, consumedReads: Set<String> = emptySet()) {
        val changed = synchronized(phonePrefs) { writePhoneChanges(data, consumedReads) }
        if (changed) viewModelScope.launch { inbox?.let { syncIndex(it, null) } }
    }

    /** Use the phone preferences monitor so edit and receipt updates cannot overwrite each other. */
    private fun writePhoneChanges(data: Inbox, consumedReads: Set<String>): Boolean {
        val saved = data.phoneChanges() ?: return false
        val changed = saved != savedEdits()
        if (changed || consumedReads.isNotEmpty()) phonePrefs.edit {
            if (changed) putString("changes", saved)
            if (consumedReads.isNotEmpty()) putStringSet(NOTICE_READS, pendingNoticeReads() - consumedReads)
        }
        return changed
    }

    /** Enqueue the native export before this snapshot can be released. Keep SQLite off the UI worker. */
    private fun syncIndex(data: Inbox, messages: List<PhoneSms>?) {
        val signature = phoneSignature ?: return
        val grouping = phoneGrouping ?: return
        if (pausedReview != null) return
        val generation = indexGeneration
        val epoch = phoneReviewEpoch
        viewModelScope.launch(worker) {
            val saved = savedEdits()
            val labels = data.phoneClassifications()
            val facts = data.phoneIndex()
            viewModelScope.launch(indexWorker) {
                if (phoneReviewEpoch == epoch && generation == indexGeneration && canReadPhone()) {
                    traced("Folio.syncIndex") {
                        InboxIndex(app).sync(signature, saved, labels, facts, messages, grouping)
                    }
                }
            }
        }
    }

    private fun show(address: String) {
        val data = inbox ?: return
        if (!accessAvailable()) return
        val revision = inboxRevision
        val anchor = focusId.takeUnless { entireThread }
        val allowArchive = !archiveLock.enabled || (archiveSession && filters.mailbox == Mailbox.ARCHIVE)
        lookup?.cancel()
        folders.invalidate()
        lookup = viewModelScope.launch {
            val result = withContext(worker) {
                val mailbox = data.mailboxForAddress(address)
                if (mailbox == Mailbox.BLOCKED || (mailbox == Mailbox.ARCHIVE && !allowArchive)) null
                else data.openConversation(address, anchor)
            }
            if (data !== inbox || revision != inboxRevision || address != openAddress || !accessAvailable()) return@launch
            conversationRevision = revision
            conversation = result
            if (result == null) back() else {
                saveChanges()
                if (source == InboxSource.PHONE) viewModelScope.launch(Dispatchers.IO) {
                    val activeIds = PrivateMessageNotifications.activeMessages(app)
                        .mapNotNullTo(HashSet()) { it.pathSegments.firstOrNull()?.toLongOrNull() }
                    for (sms in result.messages) {
                        if (sms.outgoing || sms.id !in activeIds) continue
                        PrivateMessageNotifications.dismiss(app, SmsArrival(sms.id, sms.time, sms.address, sms.body))
                    }
                }
            }
        }
    }

    fun back() {
        clearSentTarget()
        pendingNotice = null
        openAddress = null
        conversation = null
        filter(filters)
    }

    override fun onCleared() {
        watch?.cancel()
        inbox?.let { releaseWorker.execute(it::close) }
        inbox = null
        phoneSignature = null
    }
}
