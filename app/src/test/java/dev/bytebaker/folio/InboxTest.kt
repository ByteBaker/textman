package dev.bytebaker.folio

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.pm.PackageManager
import android.provider.Settings
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.MatrixCursor
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.os.Looper
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import androidx.compose.ui.graphics.toArgb
import android.net.Uri
import android.os.CancellationSignal
import android.provider.Telephony.Sms
import android.telephony.TelephonyManager
import android.text.format.DateUtils
import android.view.WindowManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import uniffi.organizer.Category
import uniffi.organizer.Mailbox
import uniffi.organizer.PhoneSms
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory
import uniffi.organizer.openGroupedPhoneInbox
import uniffi.organizer.openPhoneInbox
import dev.bytebaker.folio.transport.MarkNotifiedSmsReadReceiver
import dev.bytebaker.folio.transport.OtpArrival
import dev.bytebaker.folio.transport.PrivateMessageNotifications
import dev.bytebaker.folio.transport.SmsArrival
import dev.bytebaker.folio.transport.markNotifiedSmsRead
import dev.bytebaker.folio.transport.smsNoticeIntent

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class InboxTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private var fixture: SyntheticSmsProvider? = null

    @After fun closeProvider() { fixture?.close() }

    private fun openFixture(name: String = "inbox.xml") =
        openMessages(requireNotNull(javaClass.getResourceAsStream("/$name")))

    private fun openMessages(input: java.io.InputStream) {
        val store = SyntheticSmsProvider()
        fixture = store
        ShadowContentResolver.registerProviderInternal("sms", store)
        val elements = input.use {
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).getElementsByTagName("sms")
        }
        for (index in 0 until elements.length) {
            val sms = elements.item(index) as Element
            store.add(index.toLong() + 1, sms.getAttribute("address"), sms.getAttribute("body"),
                sms.getAttribute("date").toLong(), sms.getAttribute("type").toInt(), sms.getAttribute("read").toInt())
        }
        grantPhoneAccess()
    }

    private fun dismissContactSuggestion() {
        shown("Show saved contact names")
        ui.onNodeWithContentDescription("Dismiss contacts suggestion").performClick()
    }

    private fun grantPhoneAccess() {
        shown("Allow SMS access")
        ui.onNodeWithText("Allow SMS access").performClick()
        ui.runOnIdle {
            val request = shadowOf(ui.activity).lastRequestedPermission
            shadowOf(ui.activity.application).grantPermissions(Manifest.permission.READ_SMS)
            assertTrue(ui.activity.activityResultRegistry.dispatchResult(request.requestCode, true))
        }
    }

    private fun shown(label: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(label).assertIsDisplayed()
    }

    private fun scrollToSender(index: Int) {
        val vertical = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        ui.onNode(vertical and SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)).performScrollToIndex(index)
    }

    private fun option(label: String) {
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText(label).performClick()
    }

    private fun deleteConfirmed(vararg remaining: Long) {
        ui.onNodeWithText("Delete").assertIsEnabled().performClick()
        ui.waitUntil(10_000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        assertEquals(ShadowToast.getTextOfLatestToast(), remaining.toList(),
            PhoneSmsStore(ui.activity.application).read().map { it.id })
    }

    @Test
    fun selectedTextsShowChecksAndCanBeDeletedFromTheToolbar() {
        val app = ui.activity.application
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_SMS)
        val provider = SyntheticSmsProvider(writable = true)
        fixture = provider
        ShadowContentResolver.registerProviderInternal("sms", provider)
        provider.add(1, "Mira", "Keep this text", 1, Sms.MESSAGE_TYPE_INBOX, 0, threadId = 8)
        provider.add(2, "Mira", "Delete this reply", 2, Sms.MESSAGE_TYPE_SENT, 1, threadId = 8)
        provider.add(3, "Mira", "Delete this received text", 3, Sms.MESSAGE_TYPE_INBOX, 0, threadId = 8)
        provider.add(4, "Mira", "Keep this locked text", 2, Sms.MESSAGE_TYPE_INBOX, 0, locked = 1, threadId = 8)
        grantPhoneAccess()
        dismissContactSuggestion()
        shown("Mira")
        ui.onNodeWithText("Mira").performClick()
        shown("Delete this reply")
        val sent = ui.onNodeWithText("Delete this reply")
        val received = ui.onNodeWithText("Delete this received text")
        sent.performTouchInput { longClick() }
        sent.assertIsSelected()
        val tick = ui.onNodeWithTag("Message selection check").getUnclippedBoundsInRoot()
        assertTrue(tick.right <= sent.getUnclippedBoundsInRoot().left)
        received.performClick().assertIsSelected()
        val bubble = received.getUnclippedBoundsInRoot()
        val ticks = ui.onAllNodesWithTag("Message selection check").assertCountEquals(2)
        assertTrue((0..1).any { index ->
            val bounds = ticks[index].getUnclippedBoundsInRoot()
            bounds.left >= bubble.right && bounds.top >= bubble.top && bounds.bottom <= bubble.bottom
        })
        ui.onNodeWithText("Keep this locked text").performClick()
        option("Delete")
        shown("Delete 3 messages?")
        ui.onNodeWithText("Delete").assertIsNotEnabled()
        ui.onNodeWithText("Choose default SMS app").performClick()
        ui.runOnIdle {
            val activity = shadowOf(ui.activity)
            activity.receiveResult(activity.nextStartedActivityForResult.intent, Activity.RESULT_CANCELED, null)
        }
        ui.onNodeWithText("Delete").assertIsNotEnabled()
        ui.onNodeWithText("Choose default SMS app").performClick()
        ui.runOnIdle {
            val activity = shadowOf(ui.activity)
            roles.addHeldRole(RoleManager.ROLE_SMS)
            activity.receiveResult(activity.nextStartedActivityForResult.intent, Activity.RESULT_OK, null)
        }
        ui.onNodeWithText("Delete").assertIsEnabled()
        ui.onAllNodes(hasAnyAncestor(isDialog()) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
            .assertCountEquals(3)
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(listOf(1L, 2L, 3L, 4L), PhoneSmsStore(app).read().map { it.id })

        ui.onNodeWithContentDescription("Delete").performClick()
        deleteConfirmed(1, 4)
        assertEquals(ContentUris.withAppendedId(Sms.Conversations.CONTENT_URI, 8), provider.lastDeleteUri)
        assertEquals("Deleted 2 of 3 messages", ShadowToast.getTextOfLatestToast())
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Delete this received text").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithContentDescription("Back to inbox").assertIsDisplayed()
        ui.onNodeWithTag("Inbox list").assertDoesNotExist()
        shown("Keep this text")
        ui.onNodeWithText("Keep this locked text").assertIsDisplayed()
        ui.onNodeWithText("Delete this reply").assertDoesNotExist()
        ui.onNodeWithText("Delete this received text").assertDoesNotExist()
    }

    @Test
    fun conversationMenuDeletesOnlyTheMessagesInTheOpenFolder() {
        val app = ui.activity.application
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        val provider = SyntheticSmsProvider(writable = true)
        fixture = provider
        ShadowContentResolver.registerProviderInternal("sms", provider)
        provider.add(1, "Shop", "Exclusive offer: save 20%", 1, Sms.MESSAGE_TYPE_INBOX, 0, threadId = 8)
        provider.add(2, "Shop", "INR 100 credited", 2, Sms.MESSAGE_TYPE_INBOX, 0, threadId = 8)
        provider.add(3, "Bank", "INR 300 credited", 3, Sms.MESSAGE_TYPE_INBOX, 0, threadId = 9)
        provider.add(4, "Shop", "INR 200 credited", 4, Sms.MESSAGE_TYPE_INBOX, 0, threadId = 8)
        grantPhoneAccess()
        dismissContactSuggestion()
        ui.onNodeWithText("Transactions").performClick()
        shown("Shop")
        ui.onNodeWithText("Shop").performClick()
        shown("INR 100 credited")
        option("Delete conversation")
        shown("Delete 2 messages?")
        deleteConfirmed(1, 3)
        shown("INR 300 credited")
        ui.onNodeWithText("Promotions").performClick()
        shown("Exclusive offer: save 20%")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun businessCleanupReviewsSenderAliasesAndNeverOffersMobileTexts() {
        val app = ui.activity.application
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        val provider = SyntheticSmsProvider(writable = true).also { fixture = it }
        ShadowContentResolver.registerProviderInternal("sms", provider)
        val morning = Instant.parse("2026-12-15T04:00:00Z").toEpochMilli()
        provider.add(1, "AX-JIOMRT-P", "A shopping offer", morning, Sms.MESSAGE_TYPE_INBOX, 0)
        provider.add(2, "bx-jiopbs-s", "A bank receipt", morning + 600_000, Sms.MESSAGE_TYPE_INBOX, 0)
        provider.add(3, "+15550100111", "Keep the mobile text", morning + 1_200_000, Sms.MESSAGE_TYPE_INBOX, 0)
        provider.add(4, "CX-FAMIZI-P", "A Famizi update", morning + 1_800_000, Sms.MESSAGE_TYPE_INBOX, 0)
        provider.add(5, "CX-JIOVOC-S", "Starred business message", morning + 2_400_000, Sms.MESSAGE_TYPE_INBOX, 0)
        provider.add(6, "CX-JIONEW-S", "Archived business message", morning + 3_000_000, Sms.MESSAGE_TYPE_INBOX, 0)
        openPhoneInbox(PhoneSmsStore(app).read(), "").use { seeded ->
            seeded.toggleStar(5)
            seeded.setMailbox("CX-JIONEW-S", Mailbox.ARCHIVE)
            app.getSharedPreferences("phone", 0).edit().putString("changes", seeded.phoneChanges()).apply()
        }
        grantPhoneAccess()
        dismissContactSuggestion()
        shown("+15550100111")
        option("Settings")
        ui.onNodeWithText("Inbox Cleanup").performClick()
        ui.onNodeWithText("Clean up other texts").performClick()
        shown("3 messages")
        ui.onNodeWithText("Keep the mobile text").assertDoesNotExist()
        ui.onNodeWithText("Starred business message").assertDoesNotExist()
        ui.onNodeWithText("Archived business message").assertDoesNotExist()
        ui.onNodeWithText("All senders").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("jiopbs")
        ui.onNodeWithText("Jio").performClick()
        ui.onNode(hasSetTextAction()).performTextClearance()
        ui.onNodeWithText("Famizi").performClick()
        ui.onNodeWithText("Apply").performClick()
        shown("Jio")
        shown("Famizi")
        ui.onNodeWithText("Jio").performClick()
        ui.onNodeWithText("Famizi").performClick()
        ui.onNodeWithText("Apply").performClick()
        shown("2 messages")
        shown("AX-JIOMRT-P")
        shown("bx-jiopbs-s")
        ui.onAllNodesWithText("Jio").assertCountEquals(1)
        ui.onNodeWithText("A Famizi update").assertDoesNotExist()
        ui.onNodeWithText("A bank receipt").performClick()
        shown("1 selected")
        ui.onNodeWithText("Select all").performClick()
        shown("2 selected")
        ui.captureFixtureScreen("cleanup")
        ui.onNodeWithText("Delete (2)").performClick()
        shown("Delete 2 messages?")
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), PhoneSmsStore(app).read().map { it.id })
        ui.onNodeWithText("Delete (2)").performClick()
        shown("Delete 2 messages?")
        ui.onNodeWithText("Delete").performClick()
        shown("2 deleted")
        assertEquals(listOf(3L, 4L, 5L, 6L), PhoneSmsStore(app).read().map { it.id })
    }

    @Test
    fun aNonReplySenderCanShareOrForwardThroughSeparateActions() {
        openFixture()
        val body = "Yes! Meet me there at six?"
        shown("Mira")
        ui.onNodeWithText("Mira").performClick()
        shown("Can't reply to this sender")
        ui.onNodeWithText("Reply").assertDoesNotExist()
        ui.onNodeWithText(body).performClick()
        ui.onNodeWithContentDescription("Add Reminder").assertDoesNotExist()
        ui.onNodeWithContentDescription("Share SMS").performClick()
        ui.runOnIdle {
            val chooser = shadowOf(ui.activity).nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val share = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals(Intent.ACTION_SEND, share.action)
            assertEquals("text/plain", share.type)
            assertEquals(body, share.getStringExtra(Intent.EXTRA_TEXT))
        }
        ui.onNodeWithText(body).performClick()
        ui.onNodeWithContentDescription("Forward SMS").performClick()
        ui.runOnIdle {
            val forward = requireNotNull(shadowOf(ui.activity).nextStartedActivityForResult).intent
            assertEquals("dev.bytebaker.folio.transport.SmsComposeActivity", forward.component?.className)
            assertEquals("smsto:", forward.dataString)
            assertEquals(body, forward.getStringExtra("sms_body"))
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tappingLinksAndNumbersOffersActionsForTheTappedText() {
        val link = "https://example.com/help"
        val number = "+1 (202) 555-0144"
        val body = "Visit $link,\nor call $number."
        val provider = SyntheticSmsProvider()
        fixture = provider
        ShadowContentResolver.registerProviderInternal("sms", provider)
        provider.add(1, "Mira", body, 1, Sms.MESSAGE_TYPE_INBOX, 0)
        grantPhoneAccess()
        shown("Mira")
        ui.onNodeWithText("Mira").performClick()
        shown(body)
        val message = ui.onNodeWithText(body, useUnmergedTree = true)
        fun touch(text: String, hold: Boolean = false) {
            val result = mutableListOf<TextLayoutResult>()
            message.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(result)) }
            val point = result.single().getBoundingBox(body.indexOf(text) + 2).center
            message.performTouchInput { if (hold) longClick(point) else click(point) }
        }
        val clipboard = ui.activity.getSystemService(ClipboardManager::class.java)
        shadowOf(ui.activity).clearNextStartedActivities()

        touch(link)
        shown(link)
        assertEquals(null, shadowOf(ui.activity).nextStartedActivity)
        ui.onNodeWithText("Copy").performClick()
        assertEquals(link, clipboard.primaryClip?.getItemAt(0)?.text.toString())
        touch(link)
        ui.onNodeWithText("Open link").performClick()
        val open = requireNotNull(shadowOf(ui.activity).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, open.action)
        assertEquals(link, open.dataString)

        touch(number)
        shown(number)
        ui.onNodeWithText("Copy").performClick()
        assertEquals(number, clipboard.primaryClip?.getItemAt(0)?.text.toString())
        touch(number)
        ui.onNodeWithText("Call").performClick()
        val dial = requireNotNull(shadowOf(ui.activity).nextStartedActivity)
        assertEquals(Intent.ACTION_DIAL, dial.action)
        assertEquals("tel:+12025550144", dial.dataString)

        touch(link, hold = true)
        ui.onNodeWithContentDescription("Cancel selection").assertIsDisplayed()
        ui.onNodeWithText("Open link").assertDoesNotExist()
        touch(number)
        ui.onNodeWithContentDescription("Cancel selection").assertDoesNotExist()
        ui.onNodeWithText("Call").assertDoesNotExist()
        touch("Visit")
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.onNodeWithContentDescription("Copy SMS").assertIsDisplayed()
    }

    @Test
    fun aLongLinkedTextHasOneAccessibilityActionAndCanOpenTheLastLink() {
        val links = (1..36).map { "https://example.com/item/$it" }
        val body = links.joinToString("\n")
        shown("Allow SMS access")
        openMessages("""<smses><sms address="Mira" date="1" read="1" type="1" body="${links.joinToString("&#10;")}"/></smses>""".byteInputStream())
        dismissContactSuggestion()
        shown("Mira")
        ui.onNodeWithText("Mira").performClick()
        shown(body)
        val action = ui.onNodeWithText(body, useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        assertEquals("Links", action.label)
        ui.runOnIdle { assertTrue(action.action()) }
        val list = ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and hasAnyAncestor(isDialog()))
        list.performScrollToIndex(links.lastIndex)
        ui.onNodeWithText(links.last()).performClick()
        ui.onNodeWithText(links.last()).assertIsDisplayed()
        ui.onNodeWithText("Open link").assertIsDisplayed()
    }

    @Test
    fun unreadSendersStandOutAndMessageSizeAppliesToPreviewsAndThreads() {
        val store = SyntheticSmsProvider().also { fixture = it }
        ShadowContentResolver.registerProviderInternal("sms", store)
        store.add(1, "Read sender", "Read preview", 1, Sms.MESSAGE_TYPE_INBOX, 1)
        store.add(2, "Unread sender", "Unread preview", 2, Sms.MESSAGE_TYPE_INBOX, 0)
        grantPhoneAccess()
        shown("Unread sender")
        fun style(label: String): androidx.compose.ui.text.TextStyle {
            val result = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(result)) }
            return result.single().layoutInput.style
        }
        val read = style("Read sender")
        val unread = style("Unread sender")
        val preview = style("Unread preview")
        assertEquals(FontWeight.Normal, read.fontWeight)
        assertEquals(FontWeight.Bold, unread.fontWeight)
        assertTrue(read.color != unread.color)
        assertEquals(style("Read preview").color, preview.color)
        assertEquals(16.sp, unread.fontSize)
        assertEquals(13.sp, preview.fontSize)

        openTheme()
        ui.onNodeWithText("Large").performScrollTo().performClick().assertIsSelected()
        leaveTheme()
        assertEquals(18.sp, style("Unread sender").fontSize)
        assertEquals(15.sp, style("Unread preview").fontSize)
        ui.onNodeWithText("Unread sender").performClick()
        shown("Unread preview")
        assertEquals(19.sp, style("Unread preview").fontSize)
        ui.runOnIdle { assertEquals(MessageTextSize.LARGE, AppearanceStore(ui.activity).textSize) }
    }

    @Test
    fun deletingSelectedConversationsStaysInTheirFolderAndSkipsReusedIds() {
        val app = ui.activity.application
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        val provider = SyntheticSmsProvider(writable = true)
        fixture = provider
        ShadowContentResolver.registerProviderInternal("sms", provider)
        provider.add(1, "Shop", "Exclusive offer: save 20%", 1, Sms.MESSAGE_TYPE_INBOX, 0)
        provider.add(2, "Shop", "INR 100 credited", 2, Sms.MESSAGE_TYPE_INBOX, 0)
        provider.add(3, "Bank", "INR 300 credited", 3, Sms.MESSAGE_TYPE_INBOX, 0)
        provider.add(4, "Shop", "INR 200 credited", 4, Sms.MESSAGE_TYPE_INBOX, 0)
        grantPhoneAccess()
        dismissContactSuggestion()
        ui.onNodeWithText("Transactions").performClick()
        shown("Shop")
        ui.onNodeWithText("Shop").performTouchInput { longClick() }
        option("Select all")
        ui.onNodeWithContentDescription("Delete").performClick()
        shown("Delete 3 messages from Transactions?")
        // A provider can modify an older SMS without notifying the app or changing the leading row.
        provider.add(3, "Bank", "INR 400 credited", 3, Sms.MESSAGE_TYPE_INBOX, 0)
        deleteConfirmed(1, 3)
        shown("INR 400 credited")
        ui.onNodeWithText("Transactions").assertIsSelected()
        ui.onNodeWithText("Promotions").performClick()
        shown("Exclusive offer: save 20%")
    }

    @Test
    fun deletionKeepsTheScrolledUnreadFolderVisibleDuringTheProviderRead() {
        val app = ui.activity.application
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        val read = PausedSmsRead(atPosition = 0)
        val pause = AtomicBoolean(false)
        val provider = SyntheticSmsProvider(writable = true, onRow = { if (pause.get()) read.onRow(it) })
        fixture = provider
        ShadowContentResolver.registerProviderInternal("sms", provider)
        for (id in 1L..60L) provider.add(id, "Sender $id", "Meet at the park.", id, Sms.MESSAGE_TYPE_INBOX, 0)
        grantPhoneAccess()
        dismissContactSuggestion()
        shown("Sender 60")
        option("Unread only")
        shown("Sender 60")
        scrollToSender(20)
        shown("Sender 40")
        val anchor = ui.onNodeWithText("Sender 40")
        val before = anchor.getUnclippedBoundsInRoot().top.value
        ui.onNodeWithContentDescription("Select Sender 39").performClick()
        ui.onNodeWithContentDescription("Delete").performClick()
        shown("Delete 1 message from Personal?")

        try {
            pause.set(true)
            ui.onNodeWithText("Delete").performClick()
            ui.waitUntil(10_000) {
                ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() && read.waiting
            }
            anchor.assertIsDisplayed()
            assertEquals(before, anchor.getUnclippedBoundsInRoot().top.value, 1f)
        } finally {
            read.release()
        }
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Sender 39").fetchSemanticsNodes().isEmpty() }
        anchor.assertIsDisplayed()
        assertEquals(before, anchor.getUnclippedBoundsInRoot().top.value, 1f)
        ui.onNodeWithText("Personal").assertIsSelected()
    }

    private fun openTheme() {
        option("Settings")
        ui.onNodeWithText("Theme").performClick()
    }

    private fun leaveTheme() {
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun navigationShowsOnlyMessageFoldersAndUnreadFiltering() {
        openFixture()
        dismissContactSuggestion()
        shown("Mira")
        val tabs = ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        tabs.assertCountEquals(4)
        tabs[0].assertTextEquals("Personal").assertIsSelected()
        tabs[1].assertTextEquals("Transactions")
        tabs[2].assertTextEquals("Promotions")
        tabs[3].assertTextEquals("Starred")
        ui.onNodeWithText("All").assertDoesNotExist()
        ui.onNodeWithText("Offers").assertDoesNotExist()
        ui.onNodeWithText("River Bank").assertDoesNotExist()
        ui.captureFixtureScreen("inbox")
        ui.onNodeWithText("Mira").performClick()
        shown("Yes! Meet me there at six?")
        ui.captureFixtureScreen("thread")
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        openTheme()
        ui.onNodeWithText("Dark").performClick()
        ui.captureFixtureScreen("theme")
        leaveTheme()
        shown("Mira")
        ui.captureFixtureScreen("inbox-dark")
        ui.onNodeWithText("Mira").performClick()
        shown("Yes! Meet me there at six?")
        ui.captureFixtureScreen("conversation-dark")
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        ui.onNodeWithText("Transactions").performClick()
        shown("River Bank")
        option("Unread only")
        ui.onNodeWithText("City Power").assertDoesNotExist()
        shown("River Bank")
    }

    @Test
    fun threadShowsEachLocalDateOnceAcrossMidnight() {
        shown("Allow SMS access")
        val midnight = LocalDate.of(2026, 5, 12).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        openMessages("""<smses>
            <sms address="Mira" date="${midnight - 60_000}" read="1" type="1" body="At the station"/>
            <sms address="Mira" date="$midnight" read="1" type="2" body="On my way"/>
            <sms address="Mira" date="${midnight + 60_000}" read="1" type="1" body="See you soon"/>
        </smses>""".byteInputStream())
        dismissContactSuggestion()
        shown("See you soon")
        ui.onNodeWithText("Mira").performClick()
        shown("At the station")
        fun assertDatesAboveMessages() {
            for ((time, body) in listOf(midnight - 60_000 to "At the station", midnight to "On my way")) {
                val date = DateUtils.formatDateTime(ui.activity, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR)
                val heading = hasText(date) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
                ui.onAllNodes(heading).assertCountEquals(1)
                assertTrue(ui.onNode(heading).getUnclippedBoundsInRoot().bottom <=
                    ui.onNodeWithText(body).getUnclippedBoundsInRoot().top)
            }
        }
        assertDatesAboveMessages()
        ui.onNodeWithText("On my way").performTouchInput { longClick() }
        ui.onNodeWithContentDescription("Star message").assertIsDisplayed()
        ui.onNodeWithContentDescription("Cancel selection").performClick()
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        ui.onNodeWithContentDescription("Search Messages").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("At the station")
        val hit = hasText("At the station") and !hasSetTextAction()
        ui.waitUntil(10_000) { ui.onAllNodes(hit).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hit).assertIsDisplayed().performClick()
        shown("On my way")
        assertDatesAboveMessages()
    }

    @Test
    @Config(qualifiers = "w320dp-h720dp-xhdpi")
    fun openingLongThreadKeepsLastSentBubbleAboveReplyBarWhenItExpands() {
        val number = "+12025550123"
        val last = "Last sent text\nPlease bring the keys.\nSee you at the station."
        val older = "Earlier rendezvous at the library"
        val sms = SyntheticSmsProvider().also { fixture = it }
        ShadowContentResolver.registerProviderInternal("sms", sms)
        for (id in 1L..80L) {
            sms.add(id, number, if (id == 12L) older else "Conversation history $id",
                id * 60_000, Sms.MESSAGE_TYPE_INBOX, 1)
        }
        sms.add(81L, number, last, 81 * 60_000L, Sms.MESSAGE_TYPE_SENT, 1)
        grantPhoneAccess()
        dismissContactSuggestion()
        shown(number)
        ui.onNodeWithText(number).performClick()
        shown(last)
        shown("Reply")

        val history = ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        val bubble = ui.onNode(hasText(last) and hasClickAction())
        fun assertLastBubbleFits() {
            val viewport = history.getUnclippedBoundsInRoot()
            val bounds = bubble.getUnclippedBoundsInRoot()
            assertTrue("The sent bubble must fit above the reply bar (bubble $bounds, history $viewport)",
                bounds.top >= viewport.top && bounds.bottom <= viewport.bottom)
        }
        assertLastBubbleFits()
        val collapsedBottom = history.getUnclippedBoundsInRoot().bottom
        ui.onNodeWithText("Reply").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Draft\nLine two\nLine three\nLine four")
        val send = ui.onNodeWithContentDescription("Send SMS").assertIsDisplayed().assertIsEnabled()
        val button = send.getUnclippedBoundsInRoot()
        assertTrue((button.right - button.left).value >= 40f && button.right <= ui.onRoot().getUnclippedBoundsInRoot().right)
        ui.onNodeWithText("Send").assertDoesNotExist()
        assertTrue(history.getUnclippedBoundsInRoot().bottom < collapsedBottom)
        assertLastBubbleFits()

        ui.onNodeWithContentDescription("Back to inbox").performClick()
        shown(number)
        ui.onNodeWithContentDescription("Search Messages").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("library rendezvouz")
        shown(older)
        ui.onNodeWithText(older).performClick()
        shown(older)
        ui.onNodeWithText(last).assertDoesNotExist()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w320dp-h720dp-night-xhdpi")
    fun foldersRemainReachableWithLargeTextOnANarrowPhone() {
        openFixture()
        dismissContactSuggestion()
        RuntimeEnvironment.setFontScale(1.5f)
        ui.activityRule.scenario.recreate()
        assertEquals(1.5f, ui.activity.resources.configuration.fontScale, 0.01f)
        shown("Mira")
        ui.onNodeWithText("Promotions").performScrollTo().performClick()
        shown("Paper Plane")
        option("Unread only")
        ui.onNodeWithText("Paper Plane").assertDoesNotExist()
        shown("River Bank")
        ui.onNodeWithText("Starred").performScrollTo().assertIsDisplayed()
        ui.onNode(hasText("River Bank") and hasAnyAncestor(hasTestTag("Folder page Promotions")), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { layout ->
                val result = mutableListOf<TextLayoutResult>()
                assertTrue(layout(result))
                assertFalse(result.single().isLineEllipsized(0))
            }
        ui.captureFixtureScreen("narrow-dark")
        ui.onNodeWithText("River Bank").performClick()
        shown("Exclusive offer: get 20% off concert tickets.")
        ui.captureFixtureScreen("thread-dark")
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        val tab = ui.onNodeWithText("Promotions").assertIsSelected().assertIsDisplayed().fetchSemanticsNode()
        assertEquals(tab.size.width.toFloat(), tab.boundsInRoot.width, 1f)
    }

    @Test
    fun searchStarAndMoveThroughTheActivity() {
        openFixture()
        shown("Mira")
        ui.onNodeWithText("Transactions").performClick()
        shown("River Bank")
        ui.onNodeWithContentDescription("Search Messages").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("credited")
        shown("INR 1,200 credited to your account.")
        ui.onNodeWithText("River Bank").performClick()
        val credit = "INR 1,200 credited to your account."
        shown(credit)
        ui.onNodeWithText(credit).performTouchInput { longClick() }
        ui.onNodeWithContentDescription("Star message").performClick()
        ui.onNodeWithContentDescription("Starred message").assertIsDisplayed()
        option("Move to")
        ui.onNodeWithText("Personal").performClick()
        shown(credit)
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        shown(credit)
        ui.onNodeWithContentDescription("Close search").performClick()
        ui.onNodeWithText("Transactions").assertIsSelected()
        shown("City Power")
        ui.onNodeWithText("Personal").performClick()
        ui.onNodeWithText("Starred").performScrollTo().performClick()
        shown("INR 1,200 credited to your account.")
        ui.onNodeWithText("Mira").assertDoesNotExist()
        ui.runOnIdle {
            val saved = ui.activity.application.getSharedPreferences("phone", 0).getString("changes", null)
            openPhoneInbox(PhoneSmsStore(ui.activity).read(), requireNotNull(saved)).use {
                val rows = it.rows(Category.PERSONAL, true, false, "")
                assertEquals("River Bank", rows.single().address)
            }
        }
        ui.onNodeWithText("River Bank").performClick()
        shown(credit)
        ui.onNodeWithText(credit).performTouchInput { longClick() }
        ui.onNodeWithContentDescription("Remove star").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        shown("No starred messages")
    }

    @Test
    fun globalSearchShowsConversationAndMessageMatchesFromTheSameSender() {
        shown("Allow SMS access")
        openMessages("""<smses>
            <sms address="Mira" date="3" read="1" type="1" body="Mira here, at the park"/>
            <sms address="Mira" date="2" read="1" type="1" body="Mira at the station"/>
            <sms address="City" date="1" read="1" type="1" body="INR 800 credited for Mira"/>
        </smses>""".byteInputStream())
        dismissContactSuggestion()
        shown("Mira")
        ui.onNodeWithContentDescription("Search Messages").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Mira")
        shown("City")
        ui.onAllNodesWithText("Mira").assertCountEquals(4) // field, conversation, and two distinct matching SMS
        ui.onNodeWithText("Mira at the station").performClick()
        shown("Mira at the station")
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        shown("City")
        ui.onNodeWithContentDescription("Clear search").performClick()
        ui.onNodeWithText("City").assertDoesNotExist()
        ui.onNodeWithContentDescription("Close search").performClick()
        ui.onNodeWithText("Personal").assertIsSelected()
    }

    private fun finishContactRequest(granted: Boolean) {
        ui.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        ui.runOnIdle {
            val request = shadowOf(ui.activity).lastRequestedPermission
            assertEquals(listOf(Manifest.permission.READ_CONTACTS), request.requestedPermissions.toList())
            if (granted) shadowOf(ui.activity.application).grantPermissions(Manifest.permission.READ_CONTACTS)
            assertTrue(ui.activity.activityResultRegistry.dispatchResult(request.requestCode, granted))
        }
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    @Test
    fun grantingContactsDuringSetupKeepsSmsAccessSeparate() {
        shown("Allow contacts")
        ui.onNodeWithText("Allow contacts").performClick()
        finishContactRequest(granted = true)
        shown("Contacts access allowed")
        shown("Allow SMS access")
        assertEquals(PackageManager.PERMISSION_DENIED, ui.activity.checkSelfPermission(Manifest.permission.READ_SMS))
        ui.onNodeWithText("Manage contacts access").performClick()
        val intent = requireNotNull(shadowOf(ui.activity).nextStartedActivity)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
        assertEquals("package:${ui.activity.packageName}", intent.dataString)
    }

    @Test
    fun contactsDenialKeepsTheSmsInboxAndSettingsAvailable() {
        val number = "+15550100122"
        shown("Allow contacts")
        ui.onNodeWithText("Allow contacts").performClick()
        finishContactRequest(granted = false)
        shown("Allow SMS access")
        SyntheticSmsProvider().use { sms ->
            ShadowContentResolver.registerProviderInternal("sms", sms)
            sms.add(1, number, "Are you at the station?", 1, Sms.MESSAGE_TYPE_INBOX, 1)
            ui.onNodeWithText("Allow SMS access").performClick()
            val request = shadowOf(ui.activity).lastRequestedPermission
            assertEquals(listOf(Manifest.permission.READ_SMS), request.requestedPermissions.toList())
            val app = ui.activity.application
            ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
            assertTrue(ui.activity.activityResultRegistry.dispatchResult(request.requestCode, true))
            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            shown(number)
            assertEquals(PackageManager.PERMISSION_DENIED, app.checkSelfPermission(Manifest.permission.READ_CONTACTS))
            ui.onNodeWithText("Allow contacts").assertDoesNotExist()
            option("Settings")
            ui.onNodeWithText("Permissions").performClick()
            ui.onNode(hasText("Contacts") and hasText("Not allowed")).assertIsDisplayed()
            ui.onNodeWithText("Contacts").performClick()
            val settings = requireNotNull(shadowOf(ui.activity).nextStartedActivity)
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, settings.action)
            assertEquals("package:${ui.activity.packageName}", settings.dataString)
        }
    }

    @Test
    fun contactNamesFollowThePermissionAndStillOpenTheOriginalNumber() {
        val number = "+15550101011"
        val lookups = java.util.concurrent.CopyOnWriteArrayList<String>()
        val contactName = java.util.concurrent.atomic.AtomicReference("Emi West")
        val contacts = object : ContentProvider() {
            override fun onCreate() = true
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
                check(Looper.myLooper() != Looper.getMainLooper())
                val term = requireNotNull(uri.lastPathSegment)
                if (uri != ContactsContract.CommonDataKinds.Phone.CONTENT_URI) lookups.add(term)
                return MatrixCursor(requireNotNull(projection)).apply {
                    if ((uri.pathSegments.first() == "phone_lookup" && term == number) || term == "Emi") {
                        addRow(projection.map { column ->
                            when (column) {
                                ContactsContract.PhoneLookup.DISPLAY_NAME -> contactName.get()
                                ContactsContract.PhoneLookup.NUMBER, ContactsContract.CommonDataKinds.Phone.NUMBER,
                                ContactsContract.PhoneLookup.NORMALIZED_NUMBER, ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER -> number
                                ContactsContract.PhoneLookup._ID -> 1L
                                else -> null
                            }
                        })
                    }
                }
            }
            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri = error("Read-only")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = error("Read-only")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = error("Read-only")
        }
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, contacts)
        SyntheticSmsProvider().use { sms ->
            ShadowContentResolver.registerProviderInternal("sms", sms)
            sms.add(1, number, "Meet at the library", 2, Sms.MESSAGE_TYPE_INBOX, 1)
            sms.add(2, "TOWN-INFO", "Library hours have changed", 1, Sms.MESSAGE_TYPE_INBOX, 1)
            grantPhoneAccess()
            shown(number)
            assertTrue(lookups.isEmpty())
            option("Settings")
            ui.onNodeWithText("Permissions").performClick()
            ui.onNode(hasText("Contacts") and hasText("Not allowed")).assertIsDisplayed()
            ui.onNodeWithText("Contacts").performClick()
            finishContactRequest(granted = true)
            ui.onNode(hasText("Contacts") and hasText("Allowed")).assertIsDisplayed()
            ui.onNodeWithContentDescription("Back").performClick()
            ui.onNodeWithContentDescription("Back").performClick()
            shown("Emi West")
            ui.onNode(hasText("EW") and hasAnyAncestor(hasContentDescription("Select Emi West")),
                useUnmergedTree = true).assertIsDisplayed()
            shown("TOWN-INFO")
            assertEquals(listOf(number), lookups.toList())
            ui.runOnIdle {
                contactName.set("Emi Lane")
                ui.activity.contentResolver.notifyChange(Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, "1"), null)
            }
            shown("Emi Lane")
            ui.onNodeWithText("Emi West").assertDoesNotExist()
            ui.onNodeWithText("Emi Lane").performClick()
            shown("Meet at the library")
            ui.runOnIdle { assertEquals(number, ViewModelProvider(ui.activity)[InboxModel::class.java].conversation?.address) }
            ui.onNodeWithContentDescription("Back to inbox").performClick()
            ui.onNodeWithContentDescription("Search Messages").performClick()
            ui.onNode(hasSetTextAction()).performTextInput("Emi")
            shown("Emi Lane")
            val app = ui.activity.application
            ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            shown("No matching messages")
            ui.onNodeWithText(number).assertDoesNotExist()
            ui.onNodeWithContentDescription("Close search").performClick()
            shown(number)
            ui.onNodeWithText("Emi Lane").assertDoesNotExist()
            assertFalse("TOWN-INFO" in lookups)
        }
    }

    @Test
    fun openingComposerKeepsContactNamesInTheVisibleInbox() {
        val number = "+15550101011"
        val contacts = ContactProvider().apply { people = listOf(Person(1, "Emi West", number, number)) }
        val sms = SyntheticSmsProvider().also { fixture = it }
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, contacts)
        ShadowContentResolver.registerProviderInternal("sms", sms)
        sms.add(1, number, "At the library", 1, Sms.MESSAGE_TYPE_INBOX, 1)
        val app = ui.activity.application
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS, Manifest.permission.READ_CONTACTS)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        shown("Emi West")

        ui.onNodeWithContentDescription("New message").performClick()
        ui.runOnIdle {
            val request = requireNotNull(shadowOf(ui.activity).nextStartedActivityForResult)
            assertEquals("dev.bytebaker.folio.transport.SmsComposeActivity", request.intent.component?.className)
            // Compose tests filter out paused roots. Run the callback while the inbox is still inspectable.
            ReflectionHelpers.callInstanceMethod<Unit>(ui.activity, "onPause")
        }
        ui.onNodeWithText("Emi West").assertIsDisplayed()
        ui.onNodeWithText(number).assertDoesNotExist()
    }

    @Test
    fun numbersOnOneContactHaveSeparateLabeledThreadsAndReplies() {
        val app = ui.activity.application
        val first = "+12025550123"
        val firstWithoutPlus = "12025550123"
        val local = "(202) 555-0123"
        val second = "+12025550143"
        shadowOf(app.getSystemService(TelephonyManager::class.java)).setSimCountryIso("us")
        val contacts = ContactProvider().apply {
            people = listOf(
                Person(4, "Mira West", first, first, type = Phone.TYPE_MOBILE),
                Person(4, "Mira West", second, second, type = Phone.TYPE_CUSTOM, label = "Office"),
            )
        }
        val provider = SyntheticSmsProvider().also { fixture = it }
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, contacts)
        ShadowContentResolver.registerProviderInternal("sms", provider)
        provider.add(1, local, "At the library", 1, Sms.MESSAGE_TYPE_INBOX, 0)
        provider.add(2, firstWithoutPlus, "See you tonight", 2, Sms.MESSAGE_TYPE_SENT, 1)
        provider.add(3, second, "Bring the keys", 3, Sms.MESSAGE_TYPE_INBOX, 0)
        grantPhoneAccess()
        shown(second)
        ui.onNodeWithText("Allow contacts").performClick()
        finishContactRequest(granted = true)
        val model = ViewModelProvider(ui.activity)[InboxModel::class.java]
        shown("| Mobile")
        shown("| Office")
        ui.onAllNodesWithText("Mira West").assertCountEquals(2)
        ui.onNodeWithText("| Office").performClick()
        shown("| Office")
        ui.onNodeWithText("| Mobile").assertDoesNotExist()
        shown("Bring the keys")
        shown("Reply")
        ui.onNodeWithText("Reply to", substring = true).assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(second, model.conversation!!.address)
            assertEquals(listOf(3L), model.conversation!!.messages.map { it.id })
        }
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        shown("| Mobile")
        ui.onNodeWithText("| Mobile").performClick()
        shown("| Mobile")
        shown("At the library")
        ui.onNodeWithText("Bring the keys").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(firstWithoutPlus, model.conversation!!.address)
            assertEquals(listOf(local, firstWithoutPlus), model.conversation!!.messages.map { it.address })
        }
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        shown("| Mobile")
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        shown(second)
        shown(firstWithoutPlus)
        ui.onNodeWithText("| Mobile").assertDoesNotExist()
        ui.onNodeWithText("| Office").assertDoesNotExist()
        ui.onNodeWithText(firstWithoutPlus).performClick()
        shown("At the library")
        ui.runOnIdle { assertEquals(listOf(1L, 2L), model.conversation!!.messages.map { it.id }) }
    }

    @Test
    fun folderPagesFollowTheFingerBeforeReleaseAndSettleOnATappableConversation() {
        ui.runOnIdle { ui.activity.dismissContactOffer() }
        openFixture()
        shown("Mira")
        val list = ui.onNodeWithTag("Inbox list")
        val personal = ui.onNodeWithTag("Folder page Personal", useUnmergedTree = true)
        val transactions = ui.onNodeWithTag("Folder page Transactions", useUnmergedTree = true)
        val start = personal.getUnclippedBoundsInRoot()
        list.performTouchInput {
            down(percentOffset(0.85f, 0.5f))
            moveTo(percentOffset(0.5f, 0.5f), delayMillis = 160)
        }
        val displaced = personal.getUnclippedBoundsInRoot()
        val neighbor = transactions.getUnclippedBoundsInRoot()
        val fraction = (start.left.value - displaced.left.value) / (start.right.value - start.left.value)
        assertTrue("The page moved with the finger: $fraction", fraction in 0.18f..0.43f)
        assertEquals(displaced.right.value, neighbor.left.value, 1f)
        ui.onNodeWithText("River Bank").assertDoesNotExist()
        ui.mainClock.autoAdvance = false
        try {
            list.performTouchInput {
                moveTo(percentOffset(0.06f, 0.5f), delayMillis = 80)
                up()
            }
            ui.mainClock.advanceTimeBy(240)
            assertEquals(start.left.value, transactions.getUnclippedBoundsInRoot().left.value, 1f)
        } finally {
            ui.mainClock.autoAdvance = true
        }
        shown("River Bank")
        ui.onNodeWithText("Transactions").assertIsSelected()
        ui.onNodeWithText("Mira").assertDoesNotExist()
        ui.onNodeWithText("River Bank").performClick()
        shown("INR 1,200 credited to your account.")
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun horizontalSwipesReachEmptyFoldersAndVerticalScrollKeepsTheCurrentTab() {
        shown("Allow SMS access")
        openFixture("busy-inbox.xml")
        dismissContactSuggestion()
        shown("No messages in Personal")
        val list = ui.onNodeWithTag("Inbox list")
        list.performTouchInput { swipeLeft() }
        shown("VK-EXAMPLEBANK-T")
        list.performTouchInput { swipeUp() }
        ui.onNodeWithText("Transactions").assertIsSelected()
        list.performTouchInput { swipeLeft() }
        shown("No messages in Promotions")
        val starred = ui.onNodeWithText("Starred")
        val beforeStarred = starred.getUnclippedBoundsInRoot().right
        list.performTouchInput {
            down(percentOffset(0.9f, 0.5f))
            moveTo(percentOffset(0.74f, 0.5f), delayMillis = 80)
            moveTo(percentOffset(0.5f, 0.5f), delayMillis = 100)
        }
        ui.mainClock.advanceTimeByFrame()
        val duringStarred = starred.getUnclippedBoundsInRoot().right
        assertTrue("Starred should move left during the drag: $beforeStarred to $duringStarred", duringStarred < beforeStarred)
        list.performTouchInput { moveTo(percentOffset(0.76f, 0.5f), delayMillis = 100) }
        ui.mainClock.advanceTimeByFrame()
        val reversed = starred.getUnclippedBoundsInRoot().right
        assertTrue("Tabs should reverse with the finger before release", reversed > duringStarred && reversed <= beforeStarred)
        list.performTouchInput {
            moveTo(percentOffset(0.5f, 0.5f), delayMillis = 80)
            moveTo(percentOffset(0.08f, 0.5f), delayMillis = 110)
            up()
        }
        shown("No starred messages")
        starred.assertIsSelected().assertIsDisplayed()
        val strip = ui.onNodeWithTag("Folder tabs").getUnclippedBoundsInRoot()
        assertTrue(ui.onNodeWithText("Starred").getUnclippedBoundsInRoot().right < strip.right - 4.dp)
        list.performTouchInput { swipeRight() }
        shown("No messages in Promotions")
        list.performTouchInput { swipeRight() }
        ui.onNodeWithText("Transactions").assertIsSelected()
        val personal = ui.onNodeWithText("Personal")
        val beforePersonal = personal.getUnclippedBoundsInRoot().left
        list.performTouchInput {
            down(percentOffset(0.1f, 0.5f))
            moveTo(percentOffset(0.26f, 0.5f), delayMillis = 80)
            moveTo(percentOffset(0.5f, 0.5f), delayMillis = 100)
        }
        ui.mainClock.advanceTimeByFrame()
        val duringPersonal = personal.getUnclippedBoundsInRoot().left
        assertTrue("Personal should move right during the drag: $beforePersonal to $duringPersonal", duringPersonal > beforePersonal)
        list.performTouchInput {
            moveTo(percentOffset(0.92f, 0.5f), delayMillis = 110)
            up()
        }
        shown("No messages in Personal")
        assertTrue(personal.getUnclippedBoundsInRoot().left > strip.left + 4.dp)
        ui.onNodeWithContentDescription("Search Messages").performClick()
        ui.onNodeWithTag("Inbox list").assertDoesNotExist()
    }

    @Test
    fun selectingEveryConversationIncludesOffscreenRowsAndCanBeCancelled() {
        openFixture("busy-inbox.xml")
        ui.onNodeWithText("Transactions").performClick()
        val sender = ui.onNodeWithText("VK-EXAMPLEBANK-T")
        shown("VK-EXAMPLEBANK-T")
        ui.onNodeWithContentDescription("Select VK-EXAMPLEBANK-T").performTouchInput { click() }
        shown("1 conversation")
        ui.onNodeWithContentDescription("Delete").assertIsDisplayed()
        ui.onNodeWithText("Select all").assertDoesNotExist()
        ui.onNodeWithContentDescription("Deselect VK-EXAMPLEBANK-T").performTouchInput { click() }
        ui.onNodeWithContentDescription("Cancel selection").assertDoesNotExist()
        ui.onNodeWithContentDescription("Select VK-EXAMPLEBANK-T").performTouchInput { click() }
        ui.onNodeWithTag("Inbox list").performTouchInput { swipeLeft() }
        ui.onNodeWithText("Transactions").assertIsSelected()
        option("Select all")
        shown("18 conversations")
        option("Deselect all")
        ui.onNodeWithContentDescription("Cancel selection").assertDoesNotExist()
        sender.performTouchInput { longClick() }
        ui.onNodeWithText("Personal").performClick()
        ui.onNodeWithContentDescription("Cancel selection").assertDoesNotExist()
        ui.onNodeWithText("Transactions").performClick()
        shown("VK-EXAMPLEBANK-T")
        sender.performTouchInput { longClick() }
        option("Select all")
        option("Mark as unread")
        option("Unread only")
        shown("VK-EXAMPLEBANK-T")
        scrollToSender(17)
        shown("QX-TESTBANK-T")
        ui.onNodeWithText("QX-TESTBANK-T").performTouchInput { longClick() }
        option("Select all")
        shown("18 conversations")
        option("Mark as read")
        shown("No matching messages")
        ui.onNodeWithContentDescription("Cancel selection").assertDoesNotExist()
    }

    @Test
    fun existingPhoneInboxCanDismissContactSuggestionAndEnableAccessFromPermissions() {
        SyntheticSmsProvider().use { sms ->
            ShadowContentResolver.registerProviderInternal("sms", sms)
            sms.add(1, "+15550100111", "Meet at the park", 1, Sms.MESSAGE_TYPE_INBOX, 1)
            shown("Allow SMS access")
            ui.onAllNodesWithText("Allow contacts").assertCountEquals(1)
            ui.onNodeWithContentDescription("Dismiss contacts suggestion").assertDoesNotExist()
            grantPhoneAccess()
            dismissContactSuggestion()
            ui.activityRule.scenario.recreate()
            shown("+15550100111")
            ui.onNodeWithText("Show saved contact names").assertDoesNotExist()
            option("Settings")
            ui.onNodeWithText("Permissions").performClick()
            ui.onNodeWithText("Contacts").performClick()
            finishContactRequest(granted = true)
            ui.onNodeWithText("Contacts").assertIsDisplayed()
        }
    }

    @Test
    fun immediateBackKeepsTheCorrectionBeforeTheScreenRefreshes() {
        openFixture()
        shown("Mira")
        ui.onNodeWithText("Mira").performClick()
        shown("Yes! Meet me there at six?")
        ui.runOnIdle {
            val model = ViewModelProvider(ui.activity)[InboxModel::class.java]
            assertEquals("Mira", model.conversation?.address)
            model.move(checkNotNull(model.conversation), Category.PROMOTIONS, model.conversationRevision)
            model.back()
        }
        ui.runOnIdle {
            val saved = ui.activity.application.getSharedPreferences("phone", 0).getString("changes", null)
            openPhoneInbox(PhoneSmsStore(ui.activity).read(), requireNotNull(saved)).use {
                assertEquals(Category.PROMOTIONS, it.open("Mira")?.correction)
            }
        }
    }

    @Test
    fun knownSenderHeadersOpenTogetherWithoutMixingOffers() {
        ui.activity.getSharedPreferences("appearance", 0).edit().putString("interface_style", "MODERN").apply()
        ui.activityRule.scenario.recreate()
        val store = SyntheticSmsProvider().also { fixture = it }
        ShadowContentResolver.registerProviderInternal("sms", store)
        store.add(1, "AX-ICICIB-T", "Earlier payment", 1, Sms.MESSAGE_TYPE_INBOX, 0)
        store.add(2, "VM-ICICIT-T", "Later payment", 2, Sms.MESSAGE_TYPE_INBOX, 0)
        store.add(3, "AD-ICICIB-P", "An offer", 3, Sms.MESSAGE_TYPE_INBOX, 0)
        grantPhoneAccess()
        ui.onNodeWithText("Transactions").performClick()
        shown("Later payment")
        shown("ICICI Bank")
        ui.onNodeWithText("Earlier payment").assertDoesNotExist()
        ui.onNodeWithText("ICICI Bank").performClick()
        shown("Earlier payment")
        shown("Later payment")
        ui.onNodeWithText("An offer").assertDoesNotExist()
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        ui.onNodeWithText("Promotions").performClick()
        shown("ICICI Bank")
        shown("An offer")
    }

    @Test
    fun bankReceiptsAndOffersOpenInTheirOwnFolders() {
        openFixture()
        shown("Mira")
        ui.onNodeWithText("Transactions").performClick()
        option("Unread only")
        shown("River Bank")
        ui.onNodeWithText("River Bank").performClick()
        shown("A/c XX4218 debited by ₹840 via UPI. Save 10% off your next order.")
        val offer = "Exclusive offer: get 20% off concert tickets."
        ui.onNodeWithText(offer).assertDoesNotExist()
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        shown("No matching messages")
        ui.onNodeWithText("Promotions").performClick()
        shown(offer)
        ui.onNodeWithText("River Bank").performClick()
        shown(offer)
        ui.onNodeWithText("INR 1,200 credited to your account.").assertDoesNotExist()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun copiesOnlyTheRequestedCodeFromAnIncomingText() {
        shown("Allow SMS access")
        val clipboard = ui.activity.getSystemService(ClipboardManager::class.java)
        ui.runOnIdle { clipboard.setPrimaryClip(ClipData.newPlainText("Test", "unchanged")) }
        openMessages("""<smses>
            <sms address="City Power" date="1" read="1" type="1" body="OTP: 004281. Ref 987654. Amount ₹2,500."/>
            <sms address="City Power" date="2" read="1" type="2" body="OTP: 123456"/>
            <sms address="City Power" date="3" read="1" type="1" body="Payment received. Ref 543210."/>
        </smses>""".byteInputStream())
        dismissContactSuggestion()
        shown("No messages in Personal")
        ui.onNodeWithText("Transactions").performClick()
        shown("City Power")
        ui.onNodeWithText("City Power").performClick()
        val body = "OTP: 004281. Ref 987654. Amount ₹2,500."
        shown(body)
        ui.onNodeWithText("Copy OTP").assertDoesNotExist()
        val message = ui.onNodeWithText(body, useUnmergedTree = true)
        val layouts = mutableListOf<TextLayoutResult>()
        message.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        val result = layouts.single()
        assertTrue(result.layoutInput.text.spanStyles.any { it.start == 5 && it.end == 11 &&
            it.item.textDecoration == androidx.compose.ui.text.style.TextDecoration.Underline })
        message.performTouchInput { click(result.getBoundingBox(7).center) }
        shown("004281")
        ui.onNodeWithText("Call").assertIsDisplayed()
        ui.runOnIdle { assertEquals("unchanged", clipboard.primaryClip!!.getItemAt(0).text) }
        ui.onNodeWithText("Copy").performClick()
        ui.runOnIdle {
            val copied = requireNotNull(clipboard.primaryClip)
            assertEquals("004281", copied.getItemAt(0).text)
            assertTrue(copied.description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
        }
    }

    @Test
    fun anIncomingOtpStaysSeparateFromTheNumbersPersonalMessages() {
        val number = "+12025550123"
        val sms = SyntheticSmsProvider().also { fixture = it }
        ShadowContentResolver.registerProviderInternal("sms", sms)
        sms.add(1, number, "Meet at six", 1L, Sms.MESSAGE_TYPE_INBOX, 0)
        grantPhoneAccess()
        dismissContactSuggestion()
        shown("Meet at six")
        ui.runOnIdle {
            sms.add(2, number, "OTP: 004281", 2L, Sms.MESSAGE_TYPE_INBOX, 0)
            ui.activity.contentResolver.notifyChange(Sms.CONTENT_URI, null)
        }
        ui.onNodeWithText("Transactions").performClick()
        shown("OTP: 004281")
        ui.onNodeWithText(number).performClick()
        shown("OTP: 004281")
        ui.onNodeWithText("Copy OTP").assertDoesNotExist()
        ui.onNodeWithText("Meet at six").assertDoesNotExist()
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        ui.onNodeWithText("Personal").performClick()
        shown("Meet at six")
        ui.onNodeWithText(number).performClick()
        shown("Meet at six")
        ui.onNodeWithText("OTP: 004281").assertDoesNotExist()
    }

    @Test
    fun oldShortCodesAndOlaOtpLeavePersonalButOnlyTheOtpAppearsInCleanup() {
        val app = ui.activity.application
        val store = SyntheticSmsProvider().also { fixture = it }
        ShadowContentResolver.registerProviderInternal("sms", store)
        val sender = "VK-OLACAB"
        val body = "<#> DO NOT SHARE: 0428 is the ACCOUNT PASSWORD for your OlaCabs account. " +
            "Keep this OTP to yourself for account safety.AbcDefGh123"
        store.add(1, sender, body, 1_697_000_000_000L, Sms.MESSAGE_TYPE_INBOX, 1)
        store.add(2, "5676766", "Your card is ready", 2L, Sms.MESSAGE_TYPE_INBOX, 1)
        store.add(3, "5676766", "OK", 3L, Sms.MESSAGE_TYPE_SENT, 1)
        store.add(4, "50350555", "Your food is on its way", 4L, Sms.MESSAGE_TYPE_INBOX, 1)
        val snapshot = PhoneSmsStore(app).snapshot(null, true, CancellationSignal())
        val messages = checkNotNull(snapshot.messages)
        val grouping = PhoneNumberGrouping.read(app)
        val personal = ByteArray(messages.size) { 1 }
        openGroupedPhoneInbox(messages, "", personal, grouping.aliases(messages)).use { old ->
            assertEquals(Category.PERSONAL, old.lastReceivedFolder())
            InboxIndex(app).sync(snapshot.signature, "", personal, old.phoneIndex(),
                messages, grouping.fingerprint)
        }
        OrganizerDatabase(app).use { helper ->
            helper.writableDatabase.execSQL("UPDATE folioSnapshot SET labels = ?", arrayOf(byteArrayOf(0, 6) + personal))
        }

        grantPhoneAccess()
        ui.onNodeWithText("Transactions").performClick()
        shown(sender)
        shown("5676766")
        shown("OK")
        shown("50350555")
        ui.onNodeWithText("Transactions").assertIsSelected()
        ui.onNodeWithText("Personal").performClick()
        shown("No messages in Personal")
        option("Settings")
        ui.onNodeWithText("Inbox Cleanup").performClick()
        ui.onNodeWithText("Clean up OTPs").performClick()
        shown("1 OTP")
        shown(body)
        ui.onNodeWithText("0428").assertDoesNotExist()
    }

    @Test
    fun permissionDenialKeepsNewMessageAvailableWithoutABackupViewer() {
        shown("Allow SMS access")
        ui.onNodeWithText("Allow SMS access").performClick()
        ui.runOnIdle {
            val request = shadowOf(ui.activity).lastRequestedPermission
            assertEquals(listOf(Manifest.permission.READ_SMS), request.requestedPermissions.toList())
            assertTrue(ui.activity.activityResultRegistry.dispatchResult(request.requestCode, false))
        }
        shown("Read your messages")
        ui.onNodeWithText("Open SMS backup").assertDoesNotExist()
        ui.onNodeWithContentDescription("New message").assertIsDisplayed()
        ui.onNodeWithText("Mira").assertDoesNotExist()
    }

    @Test
    fun phoneInboxRefreshesAnOpenThreadAndRechecksAccessOnReturn() {
        SyntheticSmsProvider().use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            val first = 4_500_000_000L
            provider.add(first, "Test sender", "At the station", 1L, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(first + 1, "Test bank", "INR 500 credited", 2L, Sms.MESSAGE_TYPE_INBOX, 0)
            grantPhoneAccess()
            ui.onNodeWithText("Transactions").performClick()
            shown("Test bank")
            ui.onNodeWithText("Transactions").assertIsSelected()
            ui.onNodeWithText("Personal").performClick()
            shown("Test sender")
            ui.onNodeWithText("Mira").assertDoesNotExist()
            ui.runOnIdle {
                val model = ViewModelProvider(ui.activity)[InboxModel::class.java]
                ui.activity.contentResolver.notifyChange(Sms.CONTENT_URI, null)
                model.open(model.rows.single())
            }
            shown("At the station")
            ui.onNodeWithText("At the station").performTouchInput { longClick() }
            ui.onNodeWithContentDescription("Star message").performClick()
            ui.waitUntil(5_000) {
                ui.onAllNodesWithContentDescription("Starred message").fetchSemanticsNodes().size == 1
            }
            ui.runOnIdle {
                provider.add(first + 2, "Test sender", "See you outside", 3L, Sms.MESSAGE_TYPE_INBOX, 0)
                ui.activity.contentResolver.notifyChange(Sms.CONTENT_URI, null)
            }
            shown("See you outside")
            ui.onAllNodesWithContentDescription("Starred message").assertCountEquals(1)
            ui.onNodeWithContentDescription("Back to inbox").performClick()
            ui.onNodeWithText("Transactions").performClick()
            shown("Test bank")
            ui.onNodeWithText("Personal").performClick()
            shown("See you outside")
            val app = ui.activity.application
            ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            provider.add(first + 1, "Second bank", "INR 600 credited", 4L, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(first + 3, "Test sender", "On the platform", 5L, Sms.MESSAGE_TYPE_INBOX, 1)
            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            shown("On the platform")
            ui.onNodeWithText("Transactions").performClick()
            shown("Second bank")
            ui.onNodeWithText("Test bank").assertDoesNotExist()
            ui.runOnIdle {
                provider.add(first + 1, "Second bank", "INR 900 credited", 4L, Sms.MESSAGE_TYPE_INBOX, 1)
                ui.activity.contentResolver.notifyChange(Sms.CONTENT_URI, null)
            }
            shown("INR 900 credited")
            ui.onNodeWithText("INR 600 credited").assertDoesNotExist()
            ui.onNodeWithText("Personal").performClick()
            shown("Test sender")
            ui.onNodeWithText("Second bank").assertDoesNotExist()
            ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            shadowOf(app).denyPermissions(Manifest.permission.READ_SMS)
            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            shown("Read your messages")
            ui.onNodeWithText("Mira").assertDoesNotExist()
            ui.onNodeWithText("Second bank").assertDoesNotExist()
            ui.onNodeWithText("Test sender").assertDoesNotExist()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun busySmsFolderUsesShortPreviewsAndMarksUnsavedNumbers() {
        ui.activity.getSharedPreferences("appearance", 0).edit().putString("inbox_preview", "SENDER_ONLY").apply()
        ui.activityRule.scenario.recreate()
        openFixture("busy-inbox.xml")
        dismissContactSuggestion()
        ui.onNodeWithText("Transactions").performClick()
        shown("VK-EXAMPLEBANK-T")
        ui.onNodeWithText("Transactions").assertIsSelected()
        ui.captureFixtureScreen("busy-inbox")
        val title = ui.onNodeWithText("VK-EXAMPLEBANK-T", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val row = ui.onNodeWithText("VK-EXAMPLEBANK-T").getUnclippedBoundsInRoot()
        val second = ui.onNodeWithText("JD-CITYCOOP-T").getUnclippedBoundsInRoot()
        val fab = ui.onNodeWithContentDescription("New message").getUnclippedBoundsInRoot()
        val viewport = ui.onRoot().getUnclippedBoundsInRoot()
        ui.onNodeWithText("Reminders").assertDoesNotExist()
        ui.onNodeWithText("Finance").assertDoesNotExist()
        assertEquals(64f, title.left.value, 1f)
        assertEquals(80f, (second.top - row.top).value, 1f)
        assertEquals(56f, (fab.right - fab.left).value, 1f)
        assertEquals(20f, (viewport.right - fab.right).value, 1f)
        assertEquals(16f, (viewport.bottom - fab.bottom).value, 1f)
        ui.onNode(hasText("#") and hasAnyAncestor(hasContentDescription("Select +91 00000 00001")),
            useUnmergedTree = true).assertIsDisplayed()
        val body = "INR 1,240.50 debited from A/c XX0019. Ref 654321. See https://example.invalid/statement for the entry."
        val snippet = ui.onAllNodesWithText(body, useUnmergedTree = true)[0]
        val result = mutableListOf<TextLayoutResult>()
        snippet.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { layout ->
            assertTrue(layout(result))
        }
        val short = result.single()
        assertEquals(1, short.lineCount)
        // This fixture fit 28 characters before the width increase.
        assertEquals(31, short.getLineEnd(0, visibleEnd = true))
        val shortBounds = snippet.getUnclippedBoundsInRoot()
        assertTrue(short.isLineEllipsized(0))
        assertTrue((row.bottom - shortBounds.bottom).value >= 20f)
        ui.onNodeWithText("VK-EXAMPLEBANK-T").performClick()
        shown(body)
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-280dpi")
    fun senderRowsMatchTheOriginalPitchAtPhoneDensity() {
        openFixture("busy-inbox.xml")
        ui.onNodeWithText("Transactions").performClick()
        shown("VK-EXAMPLEBANK-T")
        val first = ui.onNodeWithText("VK-EXAMPLEBANK-T").fetchSemanticsNode().boundsInRoot
        val second = ui.onNodeWithText("JD-CITYCOOP-T").fetchSemanticsNode().boundsInRoot
        assertEquals(140f, first.height, 1f)
        assertEquals(140f, second.top - first.top, 1f)
    }

    @Test
    fun starredMessagesFromOneSenderCanBeRemovedIndividually() {
        openFixture()
        shown("Mira")
        ui.onNodeWithText("Mira").performClick()
        val first = "There’s a new bookshop near the park."
        val second = "Yes! Meet me there at six?"
        for (message in listOf(first, second)) {
            shown(message)
            ui.onNodeWithText(message).performTouchInput { longClick() }
            ui.onNodeWithContentDescription("Star message").performClick()
        }
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        ui.onNodeWithText("Starred").performScrollTo().performClick()
        shown(first)
        shown(second)
        ui.onAllNodesWithText("Mira").assertCountEquals(2)
        ui.onNodeWithText(first).performTouchInput { longClick() }
        option("Remove star")
        ui.waitUntil(5_000) { ui.onAllNodesWithText(first).fetchSemanticsNodes().isEmpty() }
        shown(second)
        ui.onAllNodesWithText("Mira").assertCountEquals(1)
    }

    @Test
    fun selectingAnEntireLongThreadPersistsOneStarChangePerAction() {
        val store = SyntheticSmsProvider()
        fixture = store
        ShadowContentResolver.registerProviderInternal("sms", store)
        for (id in 1L..100L) store.add(id, "Mira", "Test text $id", id, Sms.MESSAGE_TYPE_INBOX, 1)
        store.add(101, "Other", "Keep this favorite", 101, Sms.MESSAGE_TYPE_INBOX, 1)
        val prefs = ui.activity.getSharedPreferences("phone", 0)
        openPhoneInbox(listOf(
            PhoneSms(100, "Mira", "Test text 100", 100, false, false),
            PhoneSms(101, "Other", "Keep this favorite", 101, false, false),
        ), "").use { seeded ->
            assertTrue(seeded.setStars(listOf(100L, 101L), true))
            prefs.edit().putString("changes", seeded.phoneChanges()).apply()
        }
        grantPhoneAccess()
        dismissContactSuggestion()
        shown("Mira")
        ui.onNodeWithText("Mira").performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodesWithContentDescription("Back to inbox").fetchSemanticsNodes().isNotEmpty()
        }
        shown("Test text 100")

        val model = ViewModelProvider(ui.activity)[InboxModel::class.java]
        ui.runOnIdle {
            assertEquals(100, checkNotNull(model.conversation).messages.size)
            assertEquals(listOf(100L), checkNotNull(model.conversation).messages.filter { it.starred }.map { it.id })
        }
        var writes = 0
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "changes") writes++
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            for ((action, starred) in listOf("Star message" to true, "Remove star" to false)) {
                val revision = ui.runOnIdle { model.inboxRevision }
                val before = ui.runOnIdle { writes }
                option("Select All")
                shown("100")
                ui.onNodeWithContentDescription(action).performClick()
                ui.runOnIdle { assertEquals(action, revision + 1, model.inboxRevision) }
                ui.waitUntil("all 100 messages have starred=$starred", 10_000) {
                    model.conversation?.messages?.all { it.starred == starred } == true
                }
                ui.runOnIdle {
                    assertEquals(100, checkNotNull(model.conversation).messages.size)
                    assertEquals(before + 1, writes)
                }
            }
        } finally {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        ui.onNodeWithText("Starred").performScrollTo().performClick()
        shown("Keep this favorite")
        ui.onNodeWithText("Mira").assertDoesNotExist()
    }

    @Test
    fun aDisplayedThreadCannotEditWithANewerUnpublishedRevision() {
        openFixture()
        shown("Mira")
        ui.onNodeWithText("Mira").performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodesWithContentDescription("Back to inbox").fetchSemanticsNodes().isNotEmpty()
        }
        val model = ViewModelProvider(ui.activity)[InboxModel::class.java]
        ui.runOnIdle {
            val thread = checkNotNull(model.conversation)
            val oldRevision = model.conversationRevision
            val first = thread.messages.first().id
            val last = thread.messages.last().id
            check(first != last)
            // The successful edit advances the native snapshot revision before its asynchronous
            // conversation lookup can publish a new payload on the main thread.
            model.setThreadStars(thread, setOf(first), true, oldRevision)
            assertEquals(oldRevision + 1, model.inboxRevision)
            assertTrue(model.conversation === thread)
            assertEquals(oldRevision, model.conversationRevision)

            model.setThreadStars(thread, setOf(last), true, model.inboxRevision)
            model.move(thread, Category.PROMOTIONS, model.inboxRevision)
            model.reviewThreadDeletion(thread, setOf(last), model.inboxRevision)
            assertEquals(oldRevision + 1, model.inboxRevision)
            assertEquals(null, model.smsDeleteRequest)
        }
        ui.waitUntil(10_000) {
            ui.onAllNodesWithContentDescription("Starred message").fetchSemanticsNodes().size == 1
        }
        ui.runOnIdle {
            assertEquals(model.inboxRevision, model.conversationRevision)
            val messages = checkNotNull(model.conversation).messages
            assertTrue(messages.first().starred)
            assertFalse(messages.last().starred)
        }
    }

    @Test
    fun markAllReadInArchiveKeepsActiveInboxUnread() {
        val store = SyntheticSmsProvider()
        fixture = store
        ShadowContentResolver.registerProviderInternal("sms", store)
        store.add(1, "Archive sender", "Unread archived text", 1, Sms.MESSAGE_TYPE_INBOX, 0)
        store.add(2, "Active sender", "Unread active text", 2, Sms.MESSAGE_TYPE_INBOX, 0)
        grantPhoneAccess()
        dismissContactSuggestion()
        shown("Archive sender")
        ui.onNodeWithText("Archive sender").performTouchInput { longClick() }
        option("Archive")
        ui.onNodeWithText("Move").performClick()
        shown("Active sender")
        option("Archive")
        shown("Archive sender")
        option("Unread only")
        shown("Archive sender")
        option("Mark all as read")
        ui.onNodeWithText("Mark as read").performClick()
        shown("No matching messages")
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        option("Unread only")
        shown("Active sender")
    }

    @Test
    fun notificationReadReconcilesOnlyItsExactLocallyUnreadText() {
        val app = ui.activity.application
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        val store = SyntheticSmsProvider(writable = true)
        fixture = store
        ShadowContentResolver.registerProviderInternal("sms", store)
        // The provider already considers both texts read. Only Folio has an unread override.
        store.add(8, "Mira", "Read from the alert", 8, Sms.MESSAGE_TYPE_INBOX, 1)
        store.add(9, "Dev", "Keep this unread", 9, Sms.MESSAGE_TYPE_INBOX, 1)
        grantPhoneAccess()
        dismissContactSuggestion()
        shown("Mira")
        ui.onNodeWithText("Mira").performTouchInput { longClick() }
        option("Select all")
        option("Mark as unread")
        option("Unread only")
        shown("Mira")
        shown("Dev")

        val notice = smsNoticeIntent(app, SmsArrival(8, 8, "Mira", "Read from the alert"), MarkNotifiedSmsReadReceiver::class.java)
        assertTrue(app.markNotifiedSmsRead(notice))
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Mira").fetchSemanticsNodes().isEmpty() }
        shown("Dev")
        assertTrue(PhoneSmsStore(app).read().none { it.unread })
        assertTrue(app.getSharedPreferences("phone", 0).getStringSet(NOTICE_READS, null).orEmpty().isEmpty())

        store.add(8, "Mira", "Replacement sharing the timestamp", 8, Sms.MESSAGE_TYPE_INBOX, 0)
        app.contentResolver.notifyChange(Sms.CONTENT_URI, null)
        shown("Mira")
        assertFalse(app.markNotifiedSmsRead(notice))
        assertTrue(PhoneSmsStore(app).read().single { it.id == 8L }.unread)
        shown("Mira")
        shown("Dev")
    }

    @Test
    fun tappingOtpFromSettingsOpensItsMessageAndClearsOnlyThatAlert() {
        val app = ui.activity.application
        val store = SyntheticSmsProvider()
        fixture = store
        ShadowContentResolver.registerProviderInternal("sms", store)
        val chat = SmsArrival(1, 1, "Mira", "Reply after dinner")
        val code = SmsArrival(2, 2, "Mira", "OTP: 004281")
        val other = SmsArrival(3, 3, "Dev", "Leave me unread")
        for (sms in listOf(chat, code, other)) {
            store.add(sms.id, sms.address, sms.body, sms.received, Sms.MESSAGE_TYPE_INBOX, 0)
        }
        grantPhoneAccess()
        dismissContactSuggestion()
        shown("Dev")
        option("Settings")
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        PrivateMessageNotifications.post(app, OtpArrival(code, "004281"))
        PrivateMessageNotifications.post(app, sms = other)

        val manager = app.getSystemService(NotificationManager::class.java)
        val otp = manager.activeNotifications.single { it.id == PrivateMessageNotifications.OTP_ID }.notification
        val launch = shadowOf(otp.contentIntent).savedIntent
        ui.runOnIdle {
            ReflectionHelpers.callInstanceMethod<Unit>(ui.activity, "onNewIntent",
                ReflectionHelpers.ClassParameter.from(Intent::class.java, launch))
        }
        shown("OTP: 004281")
        ui.onNodeWithText("Reply after dinner").assertDoesNotExist()
        ui.waitUntil(5_000) { manager.activeNotifications.none { it.id == PrivateMessageNotifications.OTP_ID } }
        assertEquals(PrivateMessageNotifications.senderTag(app, other.address), manager.activeNotifications.single().tag)
    }

    @Test
    fun localComposerClearsTheLastSenderAndArchiveCanRestoreIt() {
        openFixture("busy-inbox.xml")
        ui.onNodeWithText("Transactions").performClick()
        shown("VK-EXAMPLEBANK-T")
        scrollToSender(17)
        val row = ui.onNodeWithText("QX-TESTBANK-T")
        shown("QX-TESTBANK-T")
        val fab = ui.onNodeWithContentDescription("New message")
        assertTrue(row.getUnclippedBoundsInRoot().bottom <= fab.getUnclippedBoundsInRoot().top)
        fab.performClick()
        ui.runOnIdle {
            val intent = requireNotNull(shadowOf(ui.activity).nextStartedActivityForResult).intent
            assertEquals(ui.activity.packageName, intent.component?.packageName)
            assertEquals("dev.bytebaker.folio.transport.SmsComposeActivity", intent.component?.className)
        }
        row.performTouchInput { longClick() }
        option("Archive")
        ui.onNodeWithText("Move").performClick()
        option("Archive")
        shown("QX-TESTBANK-T")
        row.performTouchInput { longClick() }
        option("Move to Inbox")
        shown("No messages in Archive")
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        ui.onNodeWithText("Transactions").performClick()
        scrollToSender(17)
        shown("QX-TESTBANK-T")
    }

    @Test
    fun revisitingUnfilteredFoldersPreservesScrollAndHidesOtherRows() {
        shown("Allow SMS access")
        openFixture("busy-inbox.xml")
        dismissContactSuggestion()
        shown("No messages in Personal")
        ui.onNodeWithText("Transactions").performClick()
        shown("VK-EXAMPLEBANK-T")
        scrollToSender(17)
        shown("QX-TESTBANK-T")
        ui.onNodeWithText("Promotions").performClick()
        shown("No messages in Promotions")
        ui.onNodeWithText("QX-TESTBANK-T").assertDoesNotExist()
        ui.onNodeWithText("Transactions").performClick()
        shown("QX-TESTBANK-T")
        ui.onNodeWithText("VK-EXAMPLEBANK-T").assertDoesNotExist()
        option("Unread only")
        shown("VK-EXAMPLEBANK-T")
        ui.onNodeWithText("QX-TESTBANK-T").assertDoesNotExist()
        option("Unread only")
        shown("VK-EXAMPLEBANK-T")
    }

    @Test
    fun bodySearchOpensTheCompleteMessageWhenTheMatchIsLate() {
        shown("Allow SMS access")
        val body = "आपका विवरण देखें। ".repeat(20) + "ref SHIFT91 for this appointment."
        openMessages("""<smses>
            <sms address="Service" date="1" read="1" type="1" body="$body"/>
            <sms address="Service" date="2" read="1" type="1" body="Next appointment is Monday."/>
        </smses>""".byteInputStream())
        dismissContactSuggestion()
        shown("Service")
        ui.onNodeWithContentDescription("Search Messages").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("shift91")
        ui.waitUntil(5_000) { ui.onAllNodesWithText("SHIFT91", substring = true).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(body).assertDoesNotExist()
        ui.onNodeWithText("Service").performClick()
        shown(body)
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-night-xhdpi")
    fun themeOverrideAccentAndDensitySurviveRecreation() {
        shown("Allow SMS access")
        option("Settings")
        ui.onNodeWithText("Default message folder on app launch").assertDoesNotExist()
        ui.onNodeWithText("Swipe actions").assertDoesNotExist()
        ui.onNodeWithText("Permissions").performClick()
        ui.activityRule.scenario.recreate()
        shown("Contacts")
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("Theme").performClick()
        ui.onNodeWithText("System").assertIsSelected()
        ui.onNodeWithText("Light").performClick()
        ui.onNodeWithContentDescription("Accent color").performSemanticsAction(SemanticsActions.SetProgress) {
            assertTrue(it(255f))
        }
        ui.onNodeWithText("Inbox previews").assertDoesNotExist()
        ui.onNodeWithText("Large").performClick()
        ui.onNodeWithText("Hide in Recents").assertDoesNotExist()
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText("Light").assertIsSelected()
        assertEquals(255f, ui.onNodeWithContentDescription("Accent color").fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current)
        ui.onNodeWithText("Large").assertIsSelected()
        leaveTheme()
        shown("Allow SMS access")
        ui.runOnIdle {
            val restored = AppearanceStore(ui.activity)
            assertFalse(restored.dark(true))
            assertEquals(restored.palette(false).surface.toArgb(),
                (ui.activity.window.decorView.background as ColorDrawable).color)
        }
        openTheme()
        ui.onNodeWithText("System").performClick()
        ui.runOnIdle { assertTrue(AppearanceStore(ui.activity).dark(true)) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun previewExceptionsComeFromTheContactPickerOrManualNumbers() {
        val contacts = ContactProvider().apply { people = listOf(Person(5, "Chosen contact", "+15550100444", null)) }
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, contacts)
        fixture = SyntheticSmsProvider()
        ShadowContentResolver.registerProviderInternal("sms", requireNotNull(fixture))
        fixture?.add(1, "+15550100222", "An existing conversation", 1, Sms.MESSAGE_TYPE_INBOX, 0)
        fixture?.add(2, "AX-MAILER-P", "A business message", 2, Sms.MESSAGE_TYPE_INBOX, 0)
        grantPhoneAccess()
        dismissContactSuggestion()
        shown("+15550100222")
        option("Settings")
        ui.onNodeWithText("Privacy").assertIsDisplayed()
        ui.captureFixtureScreen("settings")
        ui.onNodeWithText("Privacy").performClick()
        ui.onNodeWithText("Notification previews").performClick()
        ui.onNodeWithText("Except selected people").performClick()
        shown("No hidden senders")
        ui.onNodeWithText("+15550100222").assertDoesNotExist()
        ui.onNodeWithText("AX-MAILER-P").assertDoesNotExist()

        ui.onNodeWithText("Choose contact").performClick()
        ui.runOnIdle {
            val activity = shadowOf(ui.activity)
            val request = activity.nextStartedActivityForResult.intent
            assertEquals(Intent.ACTION_PICK, request.action)
            assertEquals(Phone.CONTENT_TYPE, request.type)
            val selected = ContentUris.withAppendedId(Phone.CONTENT_URI, 5)
            activity.receiveResult(request, Activity.RESULT_OK, Intent().setData(selected))
        }
        shown("Chosen contact")
        assertEquals(PackageManager.PERMISSION_DENIED, ui.activity.checkSelfPermission(Manifest.permission.READ_CONTACTS))

        ui.onNodeWithText("Enter number").performClick()
        val field = ui.onNode(hasSetTextAction())
        field.performTextInput("AX-MAILER-P")
        ui.onNodeWithText("Add").performClick()
        shown("Enter a valid phone number")
        field.performTextReplacement("+1 (555) 010-0555")
        ui.onNodeWithText("Add").performClick()
        shown("+15550100555")
        assertEquals(setOf("+15550100444", "+15550100555"), NotificationPrivacy(ui.activity).senders)
        ui.onNodeWithContentDescription("Back").performClick()
        shown("Except selected people")
        ui.onNodeWithText("Hide in Recents").performClick()
        ui.onNodeWithText("Hide in Recents").assertIsOn()
        ui.captureFixtureScreen("privacy")
    }

    @Test
    @Config(sdk = [28])
    fun privacySettingRestoresScreenshotBlockingOnOlderAndroid() {
        shown("Allow SMS access")
        openTheme()
        ui.onNodeWithText("Dark").performClick()
        ui.runOnIdle {
            @Suppress("DEPRECATION")
            assertEquals(AppearanceStore(ui.activity).palette(true).surface.toArgb(), ui.activity.window.navigationBarColor)
        }
        leaveTheme()
        option("Settings")
        ui.onNodeWithText("Privacy").performClick()
        fun secureWindow() = ui.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        ui.runOnIdle { assertFalse(secureWindow()) }
        ui.onNodeWithText("Hide in Recents").performClick()
        ui.runOnIdle { assertTrue(secureWindow()) }
        ui.activityRule.scenario.recreate()
        ui.runOnIdle { assertTrue(secureWindow()) }
        ui.onNodeWithText("Hide in Recents").assertIsOn().performClick()
        ui.runOnIdle { assertFalse(secureWindow()) }
    }

    @Test
    fun blocksFromSelectionAndUnblocksFromSettings() {
        openFixture()
        dismissContactSuggestion()
        shown("Mira")
        ui.onNodeWithContentDescription("Select Mira").performClick()
        option("Block")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Mira").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Blocked").assertDoesNotExist()
        ui.onNodeWithText("Blocklist").assertDoesNotExist()
        ui.onNodeWithText("Clean up OTPs").assertDoesNotExist()
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("Blocklist").performClick()
        shown("Mira")
        ui.onNodeWithText("Unblock").performClick()
        shown("No blocked senders")
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        shown("Mira")
    }

    @Test
    fun blockingABusinessKeepsItsOtpsUnlessEverythingIsChosen() {
        val app = ui.activity.application
        val store = SyntheticSmsProvider().also { fixture = it }
        ShadowContentResolver.registerProviderInternal("sms", store)
        store.add(1, "AX-HDFCBK-P", "Loan offer", 1, Sms.MESSAGE_TYPE_INBOX, 1)
        store.add(2, "VM-HDFCBK-S", "OTP: 004281", 2, Sms.MESSAGE_TYPE_INBOX, 1)
        store.add(3, "AX-HDFCBK-P", "OTP: 771245", 0, Sms.MESSAGE_TYPE_INBOX, 1)
        grantPhoneAccess()
        dismissContactSuggestion()
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[InboxModel::class.java] }
        fun block(folder: String, body: String, choice: String) {
            ui.onNodeWithText(folder).performClick()
            shown(body)
            ui.onNodeWithText(body).performTouchInput { longClick() }
            option("Block")
            ui.onNodeWithText("including OTPs and payment alerts", substring = true).assertIsDisplayed()
            ui.onNodeWithText(choice).performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithText(body).fetchSemanticsNodes().isEmpty() }
        }
        block("Promotions", "Loan offer", "Block promotions")
        // An OTP from the same promotional ID stays in its folder and still opens.
        shown("OTP: 771245")
        ui.onNodeWithText("OTP: 771245").performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Back to inbox").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("OTP: 771245"), model.conversation?.messages?.map { it.body })
        ui.onNodeWithContentDescription("Back to inbox").performClick()
        ui.onNodeWithText("Transactions").performClick()
        shown("OTP: 004281")
        for (address in listOf("AX-HDFCBK-P", "VM-HDFCBK-S", "HDFCBK")) assertFalse(address, app.isBlockedSender(address))

        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("Blocklist").performClick()
        shown("Promotions only")
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()

        block("Transactions", "OTP: 004281", "Block everything")
        ui.waitUntil(5_000) { app.isBlockedSender("VM-HDFCBK-S") }
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("Blocklist").performClick()
        shown("Unblock")
        ui.onNodeWithText("Promotions only").assertDoesNotExist()
        ui.onNodeWithText("Unblock").performClick()
        shown("No blocked senders")
        ui.waitUntil(5_000) { !app.isBlockedSender("AX-HDFCBK-P") && !app.isBlockedSender("VM-HDFCBK-S") }
    }

    @Test
    fun blockingPromotionsNeverBlocksAPersonInTheSameSelection() {
        val app = ui.activity.application
        val store = SyntheticSmsProvider().also { fixture = it }
        ShadowContentResolver.registerProviderInternal("sms", store)
        store.add(1, "AX-HDFCBK-P", "Loan offer", 1, Sms.MESSAGE_TYPE_INBOX, 1)
        store.add(2, "+919000000001", "Flat 20% off, shall we go?", 2, Sms.MESSAGE_TYPE_INBOX, 1)
        grantPhoneAccess()
        dismissContactSuggestion()
        ui.onNodeWithText("Promotions").performClick()
        shown("Loan offer")
        fun selectBothAndBlock() {
            ui.onNodeWithText("Flat 20% off, shall we go?").performTouchInput { longClick() }
            if (ui.onAllNodesWithText("Loan offer").fetchSemanticsNodes().isNotEmpty()) ui.onNodeWithText("Loan offer").performClick()
            option("Block")
        }
        selectBothAndBlock()
        ui.onNodeWithText("Only Block everything blocks them", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Block promotions").performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Loan offer").fetchSemanticsNodes().isEmpty() }
        shown("Flat 20% off, shall we go?")
        assertFalse(app.isBlockedSender("+919000000001"))
    }

    @Test
    fun aTypedBusinessIdCanBlockOnlyPromotions() {
        val app = ui.activity.application
        val store = SyntheticSmsProvider().also { fixture = it }
        ShadowContentResolver.registerProviderInternal("sms", store)
        store.add(1, "AX-HDFCBK-P", "Loan offer", 1, Sms.MESSAGE_TYPE_INBOX, 1)
        grantPhoneAccess()
        dismissContactSuggestion()
        ui.onNodeWithText("Promotions").performClick()
        shown("Loan offer")
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[InboxModel::class.java] }
        ui.runOnIdle { model.updateBlocklist("VM-HDFCBK-S", blocked = true, promotionsOnly = true) }
        shown("No messages in Promotions")
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("Blocklist").performClick()
        shown("HDFC Bank")
        shown("Promotions only")
        assertFalse(app.isBlockedSender("VM-HDFCBK-S"))
    }
}
