package dev.bytebaker.folio

import android.app.Activity
import android.widget.Toast
import android.view.WindowManager
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bytebaker.folio.transport.UnsentSms
import dev.bytebaker.folio.transport.composerIntent
import dev.bytebaker.folio.transport.SmsOutbox
import dev.bytebaker.folio.transport.readOutbox
import dev.bytebaker.folio.transport.statusRevision
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import uniffi.organizer.Mailbox
import uniffi.organizer.Category
import uniffi.organizer.Row as InboxRow

private val messageFolders = Category.entries + listOf(null) // Starred spans all categories.
private val settingsPageSaver = Saver<SettingsPage?, String>(
    save = { it?.name.orEmpty() },
    restore = { saved ->
        if (saved == "MESSAGE_RULES" || saved == "Message rules") SettingsPage.INBOX_CLEANUP
        else when (saved) {
            "GENERAL", "LAUNCH_FOLDER" -> SettingsPage.PERMISSIONS
            "SWIPE_ACTIONS" -> SettingsPage.ROOT
            else -> SettingsPage.entries.firstOrNull { it.name == saved || it.title == saved }
        }
    },
)

val Category.label get() = name.lowercase().replaceFirstChar { it.uppercase() }

@Composable
internal fun Folio(model: InboxModel, appearance: AppearanceStore, activity: Activity) {
    var settings by rememberSaveable(stateSaver = settingsPageSaver) { mutableStateOf<SettingsPage?>(null) }
    val setup = remember(activity) { FirstRunSetup(activity) }
    val inboxState = key(model.source) {
        rememberSaveableStateHolder()
    }
    var searchOrigin by remember(model.source) { mutableStateOf<Filters?>(null) }
    LaunchedEffect(model.notificationOpenRevision) {
        if (model.notificationOpenRevision != 0L) {
            settings = null
            searchOrigin = null
        }
    }
    LaunchedEffect(model.filters.mailbox, model.archiveLock.enabled) {
        if (searchOrigin?.mailbox == Mailbox.ARCHIVE && model.archiveLock.enabled && model.filters.mailbox != Mailbox.ARCHIVE) {
            searchOrigin = null
        }
    }
    val openArchive = rememberArchiveOpener(model.archiveLock, model::openArchive)
    val archiveVisible = model.archiveLock.enabled && model.filters.mailbox == Mailbox.ARCHIVE
    DisposableEffect(activity, archiveVisible) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val wasSecure = activity.window.attributes.flags and flag != 0
        if (archiveVisible) activity.window.addFlags(flag)
        onDispose { if (archiveVisible && !wasSecure) activity.window.clearFlags(flag) }
    }
    var permissionDenied by rememberSaveable { mutableStateOf(false) }
    val smsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionDenied = !granted
        model.openPhone()
    }
    fun usePhone() {
        when {
            model.canReadPhone() -> model.openPhone()
            permissionDenied && !activity.shouldShowRequestPermissionRationale(Manifest.permission.READ_SMS) -> {
                activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", activity.packageName, null)))
            }
            else -> smsPermission.launch(Manifest.permission.READ_SMS)
        }
    }
    FolioTheme(appearance) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)).imePadding()) {
                Spacer(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
                    .windowInsetsTopHeight(WindowInsets.safeDrawing))
                val conversation = model.conversation
                val page = settings
                when {
                    page == SettingsPage.THEME -> AppearanceScreen(appearance) { settings = SettingsPage.ROOT }
                    (page == SettingsPage.OTP_REVIEW || page == SettingsPage.BUSINESS_REVIEW) && model.source == InboxSource.PHONE ->
                        SmsCleanupReview(model, otpOnly = page == SettingsPage.OTP_REVIEW) { settings = SettingsPage.INBOX_CLEANUP }
                    page != null -> OrganizerSettings(
                        if (page == SettingsPage.OTP_REVIEW || page == SettingsPage.BUSINESS_REVIEW) SettingsPage.INBOX_CLEANUP else page,
                        appearance, model, onPage = { next ->
                            settings = if (setup.step != null &&
                                (next == SettingsPage.ROOT || page == SettingsPage.PREVIEW_SENDERS && next == SettingsPage.PRIVACY)
                            ) null else next
                        })
                    conversation != null -> ThreadScreen(model, conversation)
                    setup.step != null ->
                        FirstRunSetupScreen(setup, appearance, model, onPage = { settings = it })
                    else -> inboxState.SaveableStateProvider("inbox") { InboxScreen(model, ::usePhone,
                        searchOrigin = searchOrigin, setSearchOrigin = { searchOrigin = it },
                        needsSettings = permissionDenied && !activity.shouldShowRequestPermissionRationale(Manifest.permission.READ_SMS),
                        onSettings = { settings = SettingsPage.ROOT }, openArchive = openArchive) }
                }
            }
        }
        model.smsDeleteRequest?.let { SmsDeleteDialog(model, it) }
    }
}

private val composeButtonSize = 56.dp
private val composeClearance = 102.dp

@Composable
private fun InboxScreen(model: InboxModel,
    usePhone: () -> Unit, needsSettings: Boolean, searchOrigin: Filters?,
    setSearchOrigin: (Filters?) -> Unit, onSettings: () -> Unit, openArchive: () -> Unit) {
    val searching = searchOrigin != null || model.filters.query.isNotEmpty()
    val archiveSearch = searchOrigin?.mailbox == Mailbox.ARCHIVE && model.archiveLock.enabled
    val selectionRevision = model.inboxRevision
    var menu by remember(model.source, model.filters) { mutableStateOf(false) }
    var markAll by remember(model.source, model.filters.mailbox, selectionRevision) { mutableStateOf(false) }
    var selected by remember(model.source, model.filters, selectionRevision) { mutableStateOf(emptySet<Long>()) }
    var moving by remember(model.source, model.filters, selectionRevision) { mutableStateOf<Set<Long>?>(null) }
    var archiving by remember(model.source, model.filters, selectionRevision) { mutableStateOf(false) }
    val filter = model.filters
    fun selectedAddresses() = model.rows.filter { it.matchId in selected }.map { it.address }.toSet()
    val setup = model.source == InboxSource.SETUP
    val global = filter.mailbox != null || (filter.category == null && !filter.starred)
    fun closeSearch() {
        model.filter(searchOrigin ?: Filters())
        setSearchOrigin(null)
    }
    fun closePage() {
        when {
            selected.isNotEmpty() -> selected = emptySet()
            searching -> closeSearch()
            global -> model.filter(Filters())
        }
    }
    BackHandler(selected.isNotEmpty() || searching || global) { closePage() }
    val colors = MaterialTheme.colorScheme
    val modern = LocalInterfaceStyle.current == InterfaceStyle.MODERN
    val context = LocalContext.current
    val host = LocalActivity.current as? MainActivity
    val contactsAllowed = LocalContacts.current?.allowed == true
    val viewportReady = !model.loading && !model.rowsPending
    val completeRows = viewportReady && !model.loadingHistory
    var firstViewportShown by remember(model.source) { mutableStateOf(false) }
    if (viewportReady && !firstViewportShown) SideEffect { firstViewportShown = true }
    val showFolders = !setup && !global && !searching
    val requestedPage = messageFolders.indexOf(filter.category)
    val pager = if (showFolders) rememberPagerState(initialPage = requestedPage) { messageFolders.size } else null
    if (pager != null) {
        LaunchedEffect(pager, requestedPage) {
            if (pager.currentPage != requestedPage || pager.settledPage != requestedPage) pager.scrollToPage(requestedPage)
            // A tap or startup selection can supersede a fling before its final frame is observed.
            val settled = snapshotFlow { pager.settledPage }.first { it != requestedPage }
            val active = model.filters
            if (active.category == messageFolders[requestedPage] && active.mailbox == null && active.query.isEmpty()) {
                model.filter(active.forFolder(messageFolders[settled]))
            }
        }
    }
    fun selectFolder(index: Int) {
        pager?.requestScrollToPage(index)
        model.filter(filter.forFolder(messageFolders[index]))
    }
    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = if (global || searching || selected.isNotEmpty()) 0.dp else 16.dp,
            end = 4.dp).heightIn(min = if (modern) 60.dp else 56.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                selected.isNotEmpty() -> {
                    IconButton(onClick = ::closePage) { Icon(Icons.Default.Close, "Cancel selection") }
                    val unit = if (filter.starred) {
                        if (selected.size == 1) "message" else "messages"
                    } else if (selected.size == 1) "conversation" else "conversations"
                    Text("${selected.size} $unit", Modifier.weight(1f), fontSize = 18.sp)
                    if (model.source == InboxSource.PHONE) {
                        IconButton(enabled = completeRows, onClick = { model.reviewFolderDeletion(selected, selectionRevision) }) {
                            Icon(Icons.Default.Delete, "Delete")
                        }
                    }
                }
                searching -> {
                    IconButton(onClick = ::closeSearch) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close search") }
                    val focus = remember { FocusRequester() }
                    BasicTextField(value = filter.query, onValueChange = {
                        model.filter(when {
                            archiveSearch -> checkNotNull(searchOrigin).copy(query = it)
                            it.isEmpty() -> searchOrigin ?: Filters()
                            else -> Filters(category = null, query = it)
                        })
                    }, singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                        modifier = Modifier.weight(1f).focusRequester(focus), decorationBox = { input ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (filter.query.isEmpty()) Text("Search by name, number, keyword etc.", maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
                                input()
                            }
                        })
                    if (filter.query.isNotEmpty()) IconButton(onClick = { model.filter(searchOrigin ?: Filters()) }) {
                        Icon(Icons.Default.Close, "Clear search")
                    }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                }
                else -> {
                    if (global) IconButton(onClick = ::closePage) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to inbox") }
                    val title = if (global) filter.mailbox?.label ?: "All messages" else "Messages"
                    if (setup) Spacer(Modifier.weight(1f))
                    else Text(title, Modifier.weight(1f), fontSize = if (modern) 32.sp else 28.sp,
                        fontWeight = if (modern) FontWeight.Bold else FontWeight.Medium)
                    if (!setup) IconButton(onClick = { setSearchOrigin(filter) }) { Icon(Icons.Default.Search, "Search Messages") }
                }
            }
            if (!searching) Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More options") }
                DropdownMenu(
                    expanded = menu, onDismissRequest = { menu = false },
                    modifier = Modifier.widthIn(min = 224.dp),
                    shape = RoundedCornerShape(18.dp),
                    containerColor = colors.surfaceContainerHigh,
                    shadowElevation = 5.dp,
                ) {
                    if (selected.isNotEmpty()) {
                        val allSelected = completeRows && selected.size == model.rows.size
                        InboxOption(if (allSelected) "Deselect all" else "Select all", Icons.Default.CheckCircle, completeRows) {
                            menu = false
                            selected = if (allSelected) emptySet() else model.rows.mapTo(mutableSetOf()) { it.matchId }
                        }
                        MenuDivider()
                        if (filter.starred) {
                            InboxOption("Remove star", Icons.Default.Star) {
                                menu = false; model.unstarMessages(selected, selectionRevision); selected = emptySet()
                            }
                        } else {
                            for (read in listOf(true, false)) {
                                InboxOption(if (read) "Mark as read" else "Mark as unread",
                                    if (read) Icons.Default.Done else Icons.Default.MailOutline, completeRows) {
                                    menu = false; model.setRowsRead(selected, read, selectionRevision); selected = emptySet()
                                }
                            }
                            MenuDivider()
                            InboxOption("Move to", Icons.Default.List) { menu = false; moving = selected }
                            if (filter.mailbox != Mailbox.ARCHIVE) InboxOption("Archive", ImageVector.vectorResource(R.drawable.archive)) {
                                menu = false; archiving = true
                            }
                            if (filter.mailbox != null) InboxOption("Move to Inbox", Icons.Default.Home) {
                                menu = false; model.setMailbox(selectedAddresses(), null, selectionRevision); selected = emptySet()
                            }
                        }
                        if (model.source == InboxSource.PHONE) {
                            MenuDivider()
                            InboxOption("Block", ImageVector.vectorResource(R.drawable.block), completeRows, destructive = true) {
                                menu = false
                                model.setMailbox(selectedAddresses(), Mailbox.BLOCKED, selectionRevision)
                                selected = emptySet()
                            }
                        }
                    } else {
                        if (!setup) {
                            InboxOption("Unread only", Icons.Default.MailOutline, checked = filter.unread) {
                                menu = false; model.filter(filter.copy(unread = !filter.unread))
                            }
                            InboxOption("Mark all as read", Icons.Default.Done) { menu = false; markAll = true }
                            InboxOption("Refresh", Icons.Default.Refresh) { menu = false; model.openPhone() }
                            MenuDivider()
                            InboxOption("All messages", Icons.Default.List) { menu = false; model.filter(Filters(category = null)) }
                            if (filter.mailbox != Mailbox.ARCHIVE) InboxOption("Archive", ImageVector.vectorResource(R.drawable.archive)) {
                                menu = false; openArchive()
                            }
                            MenuDivider()
                        }
                        InboxOption("Settings", Icons.Default.Settings) { menu = false; onSettings() }
                    }
                }
            }
        }
        if (pager != null) FolderTabs(pager, model, ::selectFolder)
        if (showFolders && selected.isEmpty() && (viewportReady || firstViewportShown) && model.source == InboxSource.PHONE &&
            !contactsAllowed && host?.offerContactAccess == true) {
            Row(Modifier.fillMaxWidth().background(colors.surfaceContainerLow).padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("Show saved contact names", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = host::requestContactNames) { Text("Allow contacts") }
                IconButton(onClick = host::dismissContactOffer) { Icon(Icons.Default.Close, "Dismiss contacts suggestion") }
            }
        }
        if (showFolders && selected.isEmpty() && model.source == InboxSource.PHONE) HeldSmsBanner()
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when {
                searching && !setup && !archiveSearch -> GlobalSearchResults(model)
                setup -> {
                    if (model.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else {
                        val unavailable = model.phoneIssue == PhoneIssue.UNAVAILABLE
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                            .padding(start = 24.dp, end = 24.dp, top = 32.dp, bottom = composeClearance),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (unavailable) "Couldn’t read messages" else "Read your messages",
                                style = MaterialTheme.typography.headlineSmall)
                            Text(if (unavailable) "Android’s message store is unavailable."
                                else "Allow SMS access to see the conversations on this phone.")
                            Button(onClick = usePhone) { Text(when {
                                unavailable -> "Try again"; needsSettings -> "Open settings"; else -> "Allow SMS access"
                            }) }
                            if (host != null && (contactsAllowed || host.offerContactAccess)) {
                                HorizontalDivider()
                                Text(if (contactsAllowed) "Contacts access allowed" else "Contact names and photos",
                                    style = MaterialTheme.typography.titleMedium)
                                Text("Contacts access is optional. It shows saved names and photos for the numbers in your inbox.",
                                    style = MaterialTheme.typography.bodyMedium)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(onClick = host::requestContactNames) {
                                        Text(if (contactsAllowed) "Manage contacts access" else "Allow contacts")
                                    }
                                    if (!contactsAllowed) TextButton(onClick = host::dismissContactOffer) { Text("Not now") }
                                }
                            }
                        }
                    }
                }
                else -> {
                    val onPick: (InboxRow) -> Unit = { row ->
                        selected = if (row.matchId in selected) selected - row.matchId else selected + row.matchId
                    }
                    BoxWithConstraints(Modifier.fillMaxSize().testTag("Inbox list")) {
                        val stackTime = maxWidth < 270.dp * LocalDensity.current.fontScale
                        if (pager != null) {
                            FolderPager(pager, model, stackTime, selected, onPick,
                                swipeEnabled = selected.isEmpty())
                        } else {
                            FolderPage(model.unsent, filter, model.rows.takeUnless { model.rowsPending || model.loading || (model.loadingHistory && it.isEmpty()) },
                                rememberLazyListState(), stackTime, selected,
                                onPick, model::open, clearFilters = { model.filter(filter.copy(unread = false, query = "")) })
                        }
                    }
                }
            }
            if (!searching && selected.isEmpty()) {
                val dark = colors.isDarkPalette
                FloatingActionButton(onClick = { if (!MessagingActions.compose(context))
                    Toast.makeText(context, "Couldn’t open the message editor", Toast.LENGTH_SHORT).show() },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 16.dp).size(composeButtonSize),
                    shape = if (modern) MaterialTheme.shapes.large else CircleShape,
                    containerColor = if (dark) colors.primaryContainer else colors.primary,
                    contentColor = if (dark) colors.onPrimaryContainer else colors.onPrimary,
                ) { Icon(Icons.Default.Edit, "New message", Modifier.size(24.dp)) }
            }
        }
    }
    if (markAll) AlertDialog(onDismissRequest = { markAll = false }, title = { Text("Mark all as read") },
        confirmButton = { TextButton(onClick = { markAll = false; model.markAllRead() }) { Text("Mark as read") } },
        dismissButton = { TextButton(onClick = { markAll = false }) { Text("Cancel") } })
    moving?.let { ids ->
        MoveDialog(onDismiss = { moving = null }) { category ->
            model.moveRows(ids, category, selectionRevision); selected = emptySet(); moving = null
        }
    }
    if (archiving) {
        AlertDialog(onDismissRequest = { archiving = false }, title = { Text("Archive selected conversations?") },
            confirmButton = { TextButton(onClick = {
                model.setMailbox(selectedAddresses(), Mailbox.ARCHIVE, selectionRevision)
                archiving = false
                selected = emptySet()
            }) { Text("Move") } },
            dismissButton = { TextButton(onClick = { archiving = false }) { Text("Cancel") } })
    }
}

internal val Mailbox.label get() = if (this == Mailbox.ARCHIVE) "Archive" else "Blocked"

@Composable
private fun GlobalSearchResults(model: InboxModel) {
    if (model.filters.query.isBlank()) return
    val results = model.searchResults
    if (model.rowsPending || results == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    if (results.messages.isEmpty() && results.senders.isEmpty()) {
        Text("No matching messages", Modifier.fillMaxWidth().padding(16.dp))
        return
    }
    LazyColumn {
        items(results.senders, key = { "sender:${it.matchId}" }) { row ->
            SearchHit(row, model.unsent[row.matchId]?.label) { model.open(row) }
        }
        if (results.moreSenders) item { TextButton(onClick = model::moreSearchSenders) { Text("More conversations") } }
        items(results.messages, key = { "message:${it.matchId}" }) { row ->
            SearchHit(row, model.unsent[row.matchId]?.label) { model.open(row) }
        }
        if (results.moreMessages) item { TextButton(onClick = model::moreSearchMessages) { Text("More messages") } }
    }
}

/** A held text has no message row and its alert can be off, so the inbox itself has to say so. */
@Composable
private fun HeldSmsBanner() {
    val context = LocalContext.current
    val revision by statusRevision.collectAsState()
    var resumed by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed++ }
    val held by produceState(emptyList<String>(), revision, resumed) { value = withContext(Dispatchers.IO) { readOutbox(context, emptyList(), SmsOutbox::held) } }
    val first = held.firstOrNull() ?: return
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(if (held.size == 1) "A scheduled text was not sent" else "${held.size} scheduled texts were not sent",
            Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { context.startActivity(composerIntent(context, first)) }) { Text("Review") }
    }
}

@Composable
private fun SearchHit(row: InboxRow, unsent: String?, open: () -> Unit) {
    val contact = rememberContact(row.address)
    Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        SenderAvatar(row.address, contact = contact)
        Spacer(Modifier.width(16.dp))
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                InboxSender(row, contact, Modifier.weight(1f).padding(end = 4.dp))
                PreviewTime(row)
            }
            InboxSnippet(row.preview, unsent = unsent)
        }
    }
}

@Composable
private fun FolderPager(pager: PagerState, model: InboxModel, stackTime: Boolean,
    selected: Set<Long>, onPick: (InboxRow) -> Unit, swipeEnabled: Boolean) {
    val filter = model.filters
    val pick by rememberUpdatedState(onPick)
    val listStates = key(model.source, filter.unread) { messageFolders.map { rememberLazyListState() } }
    var preload by remember { mutableIntStateOf(0) }
    val ready = !model.loading && !model.rowsPending
    LaunchedEffect(ready) {
        // A moving one-page window composes a third list on the first frame of every drag.
        // Keep the four lazy viewports, staging their initial layouts after the first draw.
        while (ready && preload < messageFolders.lastIndex) {
            withFrameNanos { }
            preload++
        }
    }
    HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = preload,
        flingBehavior = PagerDefaults.flingBehavior(state = pager,
            snapAnimationSpec = spring(stiffness = Spring.StiffnessMedium, visibilityThreshold = 1f)),
        userScrollEnabled = swipeEnabled, verticalAlignment = Alignment.Top, key = { it }) { index ->
        val folder = messageFolders[index]
        val expected = remember(folder, filter.unread) { filter.forFolder(folder) }
        val active = expected == filter
        val revision = model.inboxRevision
        val actual = if (active && !model.rowsPending && !model.loading) model.rows else null
        var lastPublished by remember(model.source, revision, model.folderRevision, filter.unread) {
            mutableStateOf<List<InboxRow>?>(null, referentialEqualityPolicy())
        }
        SideEffect { if (actual != null) lastPublished = actual }
        val rows = actual ?: lastPublished ?: adjacentRows(model, folder, filter.unread)
        val accessibility = if (active) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
        Box(Modifier.fillMaxSize().testTag("Folder page " + (folder?.label ?: "Starred")).then(accessibility)) {
            FolderPage(model.unsent, expected, rows?.takeUnless { it.isEmpty() && model.loadingHistory }, listStates[index], stackTime,
                selected, onPick = { row ->
                    if (model.filters == expected && !model.rowsPending && !model.loadingHistory && model.inboxRevision == revision) pick(row)
                },
                open = { row ->
                    if (model.filters == expected && model.inboxRevision == revision) {
                        val published = model.rows.firstOrNull { it.matchId == row.matchId }
                        if (published != null) model.open(published)
                        else if (model.rowsPending) model.openMessage(row.address, row.matchId, revision)
                    }
                }, clearFilters = { model.filter(expected.copy(unread = false)) })
        }
    }
}

@Composable
private fun adjacentRows(model: InboxModel, folder: Category?, unread: Boolean): List<InboxRow>? {
    val summary = if (folder != null) model.folderRows(folder) else {
        key(model.inboxRevision, model.loadingHistory, model.loading) {
            produceState<List<InboxRow>?>(null) { value = model.starredFolderRows() }.value
        }
    }
    if (summary == null || !unread) return summary
    return key(summary) {
        produceState<List<InboxRow>?>(null) {
            value = withContext(Dispatchers.Default) { summary.filter { it.unread } }
        }.value
    }
}

@Composable
private fun FolderPage(unsent: Map<Long, UnsentSms>, filter: Filters, rows: List<InboxRow>?, listState: LazyListState, stackTime: Boolean,
    selected: Set<Long>, onPick: (InboxRow) -> Unit,
    open: (InboxRow) -> Unit, clearFilters: () -> Unit) {
    when {
        rows == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        rows.isNotEmpty() -> LazyColumn(state = listState, contentPadding = PaddingValues(bottom = composeClearance)) {
            items(rows, key = { if (filter.starred) it.matchId else it.address }) { row ->
                Preview(row, unsent[row.matchId]?.label, stackTime, row.matchId in selected, onLongClick = { onPick(row) }) {
                    if (selected.isEmpty()) open(row) else onPick(row)
                }
            }
        }
        filter.unread || filter.query.isNotEmpty() -> EmptyFolder(filter.category, clearFilters)
        filter.category != null && filter.mailbox == null -> EmptyFolder(filter.category)
        else -> Text(when {
            filter.starred -> "No starred messages"
            filter.mailbox != null -> "No messages in ${filter.mailbox.label}"
            else -> "No messages"
        }, Modifier.fillMaxWidth().padding(24.dp))
    }
}

@Composable
private fun EmptyFolder(category: Category?, clear: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(top = 48.dp, start = 20.dp, end = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(if (clear == null) "No messages in " + (category?.label ?: "Inbox") else "No matching messages",
            style = MaterialTheme.typography.titleMedium)
        if (clear != null) TextButton(onClick = clear) { Text("Clear filters") }
    }
}

@Composable
private fun Preview(row: InboxRow, unsent: String?, stackTime: Boolean, selected: Boolean, onLongClick: () -> Unit, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val modern = LocalInterfaceStyle.current == InterfaceStyle.MODERN
    val frame = if (modern) Modifier.padding(horizontal = 8.dp, vertical = 1.dp).clip(MaterialTheme.shapes.medium)
        else Modifier
    val background = when {
        selected -> colors.primaryContainer
        modern && row.unread -> colors.surfaceContainerLow
        else -> colors.surface
    }
    Column(Modifier.fillMaxWidth().then(frame).background(background)
        .combinedClickable(onClick = onClick, onLongClickLabel = "Select conversation", onLongClick = onLongClick)
        .padding(horizontal = if (modern) 8.dp else 16.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = if (modern) 72.dp else 79.dp)
                .padding(top = if (modern) 12.dp else 16.dp, bottom = if (modern) 12.dp else 13.dp),
            verticalAlignment = if (modern) Alignment.CenterVertically else Alignment.Top,
        ) {
            val contact = rememberContact(row.address)
            SenderAvatar(row.address, selected, contact, onSelect = onLongClick)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    InboxSender(row, contact, Modifier.weight(1f).padding(end = 4.dp), selected)
                    if (!stackTime) PreviewTime(row, selected)
                }
                Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.Top) {
                    Box(Modifier.weight(1f).padding(end = 10.dp)) {
                        InboxSnippet(row.preview, Modifier.widthIn(max = 215.dp), selected, unsent)
                    }
                    if (row.unreadCount > 0u) Text(row.unreadCount.toString(),
                        Modifier.background(colors.primary, CircleShape).padding(horizontal = 6.dp, vertical = 1.dp)
                            .semantics { contentDescription = "${row.unreadCount} unread messages" },
                        color = colors.onPrimary, fontSize = 12.sp, lineHeight = 18.sp)
                }
                if (stackTime) PreviewTime(row, selected)
            }
        }
        if (!modern || !row.unread) HorizontalDivider(Modifier.padding(start = 48.dp), color = colors.outlineVariant)
    }
}

@Composable
private fun InboxSender(row: InboxRow, contact: ContactBadge?, modifier: Modifier, selected: Boolean = false) {
    val offset = LocalMessageTextSize.current.offset
    ContactTitle(row.address, contact, modifier,
        fontWeight = if (row.unread) FontWeight.Bold else FontWeight.Normal,
        fontSize = (16 + offset).sp, lineHeight = (21 + offset).sp,
        color = MaterialTheme.colorScheme.inboxSenderColor(row.unread, selected))
}

@Composable
private fun InboxSnippet(body: String, modifier: Modifier = Modifier, selected: Boolean = false, unsent: String? = null) {
    val offset = LocalMessageTextSize.current.offset
    Text(if (unsent == null) body else "$unsent · $body", modifier, maxLines = 1, overflow = TextOverflow.Ellipsis,
        fontSize = (13 + offset).sp, lineHeight = (18 + offset).sp,
        color = MaterialTheme.colorScheme.inboxPreviewColor(selected))
}

@Composable
private fun PreviewTime(row: InboxRow, selected: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val today = LocalDate.now()
    val day = Instant.ofEpochMilli(row.time).atZone(ZoneId.systemDefault()).toLocalDate()
    val format = when {
        day == today -> DateUtils.FORMAT_SHOW_TIME
        day.year == today.year -> DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR
        else -> DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_YEAR
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (row.starred) Icon(Icons.Default.Star, "Starred message", Modifier.size(15.dp), tint = colors.primary)
        Text(DateUtils.formatDateTime(LocalContext.current, row.time, format),
            fontSize = 12.sp, color = colors.inboxPreviewColor(selected))
    }
}

private fun Filters.forFolder(folder: Category?) = Filters(category = folder, starred = folder == null, unread = unread)

@Composable
private fun FolderTabs(pager: PagerState, model: InboxModel, select: (Int) -> Unit) {
    val selectedPage = pager.currentPage
    val colors = MaterialTheme.colorScheme
    val dark = colors.isDarkPalette
    val modern = LocalInterfaceStyle.current == InterfaceStyle.MODERN
    val shape = if (modern) MaterialTheme.shapes.medium else CircleShape
    val activeBackground = if (dark || modern) colors.primaryContainer else colors.primary
    val activeInk = if (dark || modern) colors.onPrimaryContainer else colors.onPrimary
    val scroll = rememberScrollState()
    val widths = remember { mutableStateListOf<Int>().apply { repeat(messageFolders.size) { add(0) } } }
    val density = LocalDensity.current
    val startPadding = with(density) { 16.dp.roundToPx() }
    val gap = with(density) { 4.dp.roundToPx() }
    val offsets by remember(startPadding, gap) {
        derivedStateOf {
            val max = scroll.maxValue
            val viewport = scroll.viewportSize
            if (max == Int.MAX_VALUE || viewport == 0 || widths.any { it == 0 }) return@derivedStateOf null
            var left = startPadding
            FloatArray(widths.size) { index ->
                val right = left + widths[index]
                val offset = when (index) {
                    0 -> 0f
                    widths.lastIndex -> max.toFloat()
                    else -> (max * (index.toFloat() / widths.lastIndex)).coerceIn(
                        minOf(right - viewport, left).coerceIn(0, max).toFloat(),
                        left.coerceIn(0, max).toFloat(),
                    )
                }
                left = right + gap
                offset
            }
        }
    }
    // During a gesture move the strip in placement, alongside the pager. Only commit the
    // manual scroll position once the fling has settled, so the final frame cannot jump.
    var tracking by remember { mutableStateOf(false) }
    LaunchedEffect(pager, offsets) {
        val stops = offsets ?: return@LaunchedEffect
        if (scroll.maxValue == 0) return@LaunchedEffect
        snapshotFlow { if (pager.isScrollInProgress) null else pager.currentPage }.collectLatest { page ->
            when {
                page == null -> tracking = true
                tracking -> try {
                    scroll.scrollTo(stops[page].roundToInt())
                } finally {
                    tracking = false
                }
                else -> scroll.animateScrollTo(stops[page].roundToInt())
            }
        }
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll).selectableGroup().testTag("Folder tabs")
        .offset {
            val stops = offsets
            if (stops == null || !tracking) return@offset IntOffset.Zero
            val position = (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, stops.lastIndex.toFloat())
            val first = position.toInt()
            val next = (first + 1).coerceAtMost(stops.lastIndex)
            val target = stops[first] + (stops[next] - stops[first]) * (position - first)
            IntOffset(scroll.value - target.roundToInt(), 0)
        }
        .padding(start = 16.dp, end = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((index, folder) in messageFolders.withIndex()) {
            val chosen = index == selectedPage
            val dot = folder != null && (model.unreadCount(folder) ?: 0L) > 0L
            val ink = if (chosen) activeInk else colors.onSurfaceVariant
            Box(Modifier.onSizeChanged { widths[index] = it.width }.selectable(chosen, role = Role.Tab) {
                select(index)
            }.heightIn(min = if (modern) 50.dp else 53.dp), contentAlignment = Alignment.Center) {
                Row(Modifier.clip(shape).background(if (chosen) activeBackground else colors.surface)
                    .then(if (chosen || modern) Modifier else Modifier.border(1.dp, colors.outlineVariant, shape))
                    .padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(folder?.label ?: "Starred", color = ink, fontSize = 15.sp, lineHeight = 21.sp, letterSpacing = 0.sp)
                    if (dot) Spacer(Modifier.size(6.dp).background(if (chosen) activeInk else colors.primary, CircleShape))
                }
            }
        }
    }
}

@Composable
internal fun MoveDialog(onDismiss: () -> Unit, onMove: (Category?) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Move to") }, text = {
        Column {
            (Category.entries + listOf(null)).forEach { category ->
                TextButton(onClick = { onMove(category) }, modifier = Modifier.fillMaxWidth()) {
                    Text(category?.label ?: "Automatic")
                }
            }
        }
    }, confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun MenuDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun InboxOption(label: String, icon: ImageVector, enabled: Boolean = true, checked: Boolean? = null,
    destructive: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint = if (destructive) colors.error else colors.onSurfaceVariant
    DropdownMenuItem(
        text = { Text(label, style = MaterialTheme.typography.bodyLarge) },
        leadingIcon = { Icon(icon, null, Modifier.size(21.dp)) },
        trailingIcon = if (checked == null) null else ({ Checkbox(checked, onCheckedChange = null) }),
        colors = MenuDefaults.itemColors(textColor = if (destructive) colors.error else colors.onSurface,
            leadingIconColor = tint),
        enabled = enabled, onClick = onClick,
    )
}
