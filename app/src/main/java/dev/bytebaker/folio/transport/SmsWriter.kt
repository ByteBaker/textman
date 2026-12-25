package dev.bytebaker.folio.transport

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Telephony.Sms
import androidx.compose.runtime.*

/** UI state is updated on the main thread. The serialized queue orders draft edits, Send and callbacks. */
internal class SmsWriter(private val app: Context, private val replyTo: String? = null) {
    private val store = SmsOutbox(app)
    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    var entry by mutableStateOf<ComposeEntry?>(null)
        private set
    var recipients by mutableStateOf(emptyList<ComposeEntry>())
        private set
    var saved by mutableStateOf(emptyList<ComposeEntry>())
        private set
    var recent by mutableStateOf(emptyList<ComposeEntry>())
        private set
    var historyVisible by mutableStateOf(false)
        private set
    var loadingHistory by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)
    var sendAllowed by mutableStateOf(false)
        private set
    var phoneAllowed by mutableStateOf(false)
        private set
    var sims by mutableStateOf(emptyList<SimChoice>())
        private set
    private var defaultId by mutableStateOf<Int?>(null)
    private val saveDraft = Runnable { entry?.takeIf { it.status == SendStatus.DRAFT }?.let { item ->
        runWork { store.save(item) }
    } }

    fun refreshAccess() {
        sendAllowed = app.canSend()
        phoneAllowed = app.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        defaultId = defaultSmsSim()
        sims = app.activeSims()
    }

    fun selectedSim(item: ComposeEntry): SimChoice? {
        if (item.sim >= 0) return sims.find { it.id == item.sim }
        return sims.find { it.id == defaultId } ?: sims.singleOrNull()
    }

    fun open(address: String, body: String, id: String?) {
        refreshAccess()
        if (address.isNotEmpty() && smsRecipients(address, store.country) == null) problem = "Check the recipient numbers."
        runWork {
            val draft = display(store.draft(address, body, id))
            val group = batch(draft)
            val scheduled = replyTo?.let(store::schedules).orEmpty()
            post { recipients = group; entry = draft; saved = scheduled }
        }
    }

    fun edit(item: ComposeEntry) {
        if (busy || item.status != SendStatus.DRAFT) return
        entry = item
        problem = null
        main.removeCallbacks(saveDraft)
        main.postDelayed(saveDraft, 250)
    }

    fun flush() {
        main.removeCallbacks(saveDraft)
        saveDraft.run()
    }

    fun switch(item: ComposeEntry) {
        historyVisible = false
        flush()
        recipients = emptyList()
        entry = item
        problem = null
        refreshStatus()
    }

    fun newDraft(address: String, body: String, sim: Int) {
        flush()
        // Starting again is the review that the alert asked for.
        entry?.let { cancelComposerNotice(app, it.noticeId) }
        runWork {
            val draft = store.newDraft(address, body, sim)
            post { recipients = emptyList(); entry = draft; problem = null; refreshStatus() }
        }
    }

    fun schedule(item: ComposeEntry, sim: Int, due: Long) {
        if (busy || item.status != SendStatus.DRAFT) return
        main.removeCallbacks(saveDraft)
        busy = true
        runWork {
            store.save(item)
            val ok = scheduleSms(app, store, item.copy(sim = sim), due)
            val result = store.read(item.id)
            post {
                busy = false
                if (result != null) entry = result
                problem = if (ok) null else "Check the time, SMS permission and selected SIM."
                refreshStatus()
            }
        }
    }

    fun editScheduled(item: ComposeEntry) {
        if (busy) return
        runWork {
            cancelScheduledSms(app, store, item)
            val result = store.read(item.id)
            post { if (result != null) entry = result; refreshStatus() }
        }
    }

    fun submit(item: ComposeEntry, sim: Int) {
        if (busy || item.status != SendStatus.DRAFT) return
        refreshAccess()
        if (!sendAllowed || sims.none { it.id == sim }) {
            problem = "Check SMS permission and select an active SIM."
            return
        }
        busy = true
        main.removeCallbacks(saveDraft)
        runWork {
            // The person may have left this screen, so a problem shown here is not enough.
            val message = try { sendOnce(store, DeviceRadio(app), item.copy(sim = sim)) } catch (failure: RuntimeException) {
                notifyUnsent(app, item.copy(status = SendStatus.UNCONFIRMED))
                throw failure
            }
            if (message != null) notifyUnsent(app, item)
            mirrorSubmission(app, store, item.id)
            val result = store.read(item.id)?.let(::display)
            val group = batch(result)
            post {
                recipients = group
                busy = false
                problem = message
                if (result != null) entry = result
                refreshStatus()
            }
        }
    }

    fun toggleHistory() {
        historyVisible = !historyVisible
        if (historyVisible) {
            loadingHistory = true
            refreshStatus()
        }
    }

    fun refreshStatus() {
        val current = entry
        val showHistory = historyVisible
        if (current == null && !showHistory) return
        runWork {
            val result = current?.let { store.read(it.id)?.let(::display) }
            val group = batch(result)
            val drafts = when {
                replyTo != null -> store.schedules(replyTo)
                showHistory -> store.drafts()
                else -> emptyList()
            }
            val attempts = if (showHistory) store.recent().map(::display) else emptyList()
            post {
                if (entry?.id == current?.id && result != null && result.status != SendStatus.DRAFT) {
                    recipients = group
                    entry = result
                }
                if (replyTo != null || (showHistory && historyVisible)) saved = drafts
                if (showHistory && historyVisible) {
                    recent = attempts
                    loadingHistory = false
                }
            }
        }
    }

    private fun batch(entry: ComposeEntry?) = if (entry == null || entry.parts == 0) emptyList()
        else store.batch(entry.id).map(::display)

    private fun display(item: ComposeEntry): ComposeEntry {
        val id = item.providerId ?: return item
        if (app.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return item
        return try {
            app.contentResolver.query(ContentUris.withAppendedId(Sms.CONTENT_URI, id),
                arrayOf(Sms.ADDRESS, Sms.BODY, Sms.DATE, Sms.CREATOR), null, null, null)?.use {
                if (it.moveToFirst() && it.getLong(2) == item.started && it.getString(3) == app.packageName)
                    item.copy(recipient = it.getString(0).orEmpty(), body = it.getString(1).orEmpty())
                else item
            } ?: item
        } catch (_: RuntimeException) { item }
    }

    private fun runWork(block: () -> Unit) {
        transportIo.execute {
            try { block() } catch (_: RuntimeException) {
                post {
                    busy = false
                    loadingHistory = false
                    problem = "Message storage unavailable. Check the message status before trying again."
                }
            }
        }
    }

    private fun post(block: () -> Unit) { main.post { if (!closed) block() } }

    fun close() {
        flush()
        closed = true
        transportIo.execute { store.close() }
    }
}
