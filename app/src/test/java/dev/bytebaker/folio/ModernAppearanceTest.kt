package dev.bytebaker.folio

import android.Manifest
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import android.provider.ContactsContract
import android.provider.Telephony.Sms
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class ModernAppearanceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun modernPaletteKeepsReadableTextAcrossAccentsAndPreservesClassicChoices() {
        val store = AppearanceStore(ui.activity)
        val classicNight = store.palette(true)
        assertEquals(InterfaceStyle.CLASSIC, store.interfaceStyle)
        assertFalse(store.senderLogos)
        store.chooseInterfaceStyle(InterfaceStyle.MODERN)
        assertTrue(store.senderLogos)
        val modernNight = store.palette(true)
        assertTrue(modernNight.surface != classicNight.surface)
        assertTrue(modernNight.surfaceContainerHigh.luminance() > modernNight.surface.luminance())

        fun readable(ink: Color, background: Color) {
            val low = minOf(ink.luminance(), background.luminance())
            val high = maxOf(ink.luminance(), background.luminance())
            assertTrue("Contrast for $ink on $background", (high + 0.05f) / (low + 0.05f) >= 4.5f)
        }
        for (hue in 0..330 step 30) {
            store.previewAccent(spectrumColor(hue.toFloat()))
            for (dark in listOf(false, true)) {
                val colors = store.palette(dark)
                readable(colors.inboxSenderColor(false, false), colors.surface)
                readable(colors.inboxPreviewColor(false), colors.surfaceContainerLow)
                readable(colors.inboxPreviewColor(true), colors.primaryContainer)
                for (outgoing in listOf(false, true)) {
                    val bubble = colors.messageColors(dark, outgoing, selected = false)
                    readable(bubble.body, bubble.background)
                }
            }
        }

        store.saveAccent()
        store.chooseSenderLogos(false)
        val restored = AppearanceStore(ui.activity)
        assertEquals(InterfaceStyle.MODERN, restored.interfaceStyle)
        assertEquals(store.customAccent, restored.customAccent)
        assertFalse(restored.senderLogos)
        restored.chooseInterfaceStyle(InterfaceStyle.CLASSIC)
        assertEquals(store.customAccent, AppearanceStore(ui.activity).customAccent)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun newInstallationResumesSetupAndShowsVisualSettingsImmediately() {
        configureInstall(isNew = true)
        displayed("Set up TextMan")
        ui.onNodeWithText("Modern").performScrollTo().performClick().assertIsSelected()
        ui.onNodeWithText("Dark").performScrollTo().performClick().assertIsSelected()
        displayed("Your parcel is out for delivery")
        ui.captureFixtureScreen("setup-modern")

        ui.onNodeWithText("Next").performClick()
        displayed("Read SMS")
        ui.onNodeWithText("Next").performClick()
        ui.onNodeWithText("Hide in Recents").performClick().assertIsOn()
        displayed("TextMan preview hidden")
        ui.onNodeWithText("Notification previews").performScrollTo().performClick()
        ui.onNodeWithText("Nobody").performClick()
        ui.onNodeWithText("Cedar Couriers · Open inbox to see").performScrollTo().assertIsDisplayed()

        ui.activityRule.scenario.recreate()
        displayed("Privacy")
        ui.onNodeWithText("Next").performClick()
        displayed("Auto-delete OTP-only texts")
        ui.onNodeWithText("Auto-delete OTP-only texts").performClick()
        ui.onNodeWithText("After 1 day").performClick().assertIsSelected()
        ui.activityRule.scenario.recreate()
        displayed("OTP expiry")
        ui.onNodeWithText("After 1 day").assertIsSelected()
        ui.captureFixtureScreen("otp-expiry-dark", dialog = true)
        ui.onNodeWithText("Cancel").performClick()
        displayed("Off")
        ui.onNodeWithText("Next").performClick()
        ui.onNodeWithText("Delivery reports").assertIsOff().performClick().assertIsOn()
        displayed("See you soon · Delivered")
        ui.onNodeWithText("Next").performClick()
        displayed("Backup & restore")
        ui.onNodeWithText("Done").performClick()
        displayed("Allow SMS access")

        ui.activityRule.scenario.recreate()
        displayed("Allow SMS access")
        ui.onNodeWithText("Set up TextMan").assertDoesNotExist()
        assertEquals(InterfaceStyle.MODERN, AppearanceStore(ui.activity).interfaceStyle)
    }

    @Test
    @Config(qualifiers = "w720dp-h320dp-land-xhdpi", fontScale = 1.5f)
    fun setupControlsRemainReachableInLandscapeWithLargeText() {
        configureInstall(isNew = true)
        ui.onNodeWithText("Modern").performScrollTo().performClick().assertIsSelected()
        ui.onNodeWithText("Business sender logos").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Next").assertIsDisplayed().performClick()
        displayed("Permissions")
    }

    @Test
    fun updatesKeepClassicAndSettingsNeverReopensSetup() {
        configureInstall(isNew = false)
        displayed("Allow SMS access")
        ui.onNodeWithText("Set up TextMan").assertDoesNotExist()
        assertEquals(InterfaceStyle.CLASSIC, AppearanceStore(ui.activity).interfaceStyle)

        settings()
        displayed("Theme")
        ui.onNodeWithText("Set up TextMan").assertDoesNotExist()
    }

    @Test
    fun skippingSetupSticksAfterReopeningTheApp() {
        configureInstall(isNew = true)
        displayed("Appearance")
        ui.onNodeWithText("Skip setup").performClick()
        displayed("Allow SMS access")
        ui.activityRule.scenario.recreate()
        displayed("Allow SMS access")
        settings()
        displayed("Theme")
        ui.onNodeWithText("Set up TextMan").assertDoesNotExist()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun modernAppearanceRendersSenderBadgesAndTheLightInbox() {
        val now = System.currentTimeMillis()
        SyntheticSmsProvider().use { provider ->
            provider.add(1L, "Mira", "See you at the bakery in ten!", now - 280_000, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(2L, "Garden Club", "I've booked Saturday for the seed swap.", now - 310_000, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(3L, "Aarav", "Thanks! That works for me.", now - 460_000, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(4L, "Book Circle", "There are still seats for Thursday.", now - 520_000, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(5L, "AX-HDFCBK-T", "INR 1,200 credited to your account.", now - 61_000, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(6L, "AX-INPOST-S", "Your parcel is out for delivery. Expected today.", now - 122_000, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(7L, "AX-ATMSBI-T", "INR 845 debited from your account.", now - 93_000, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(8L, "AX-JIOSVC-S", "Your data pack renews tomorrow.", now - 156_000, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(9L, "AX-PAYTMC-T", "Your payment of INR 320 is complete.", now - 183_000, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(10L, "Tara", "I saved you a seat by the window.", now - 600_000, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(11L, "Dev", "The keys are on my desk.", now - 660_000, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(12L, "Nisha", "Are you in for Sunday?", now - 720_000, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(13L, "Rohan", "All set for the trip", now - 780_000, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(14L, "AX-ICICIB-T", "INR 760 credited to your account.", now - 260_000, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(15L, "AX-DLHVRY-S", "Your parcel has been picked up.", now - 300_000, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(16L, "AX-IRCTCI-S", "Your ticket has been confirmed.", now - 410_000, Sms.MESSAGE_TYPE_INBOX, 1)
            readInbox(provider)
            displayed("Mira")
            ui.onNodeWithContentDescription("Dismiss contacts suggestion").performClick()
            chooseModern("Light")

            ui.onNodeWithText("Personal").assertIsSelected()
            displayed("Mira")
            assertCentered("Mira")
            ui.captureFixtureScreen("modern-inbox-light")
            ui.onNodeWithText("Transactions").performClick()
            displayed("HDFC Bank")
            displayed("India Post")
            displayed("State Bank of India")
            displayed("Jio")
            displayed("Paytm")
            assertCentered("Jio")
            ui.captureFixtureScreen("modern-transaction-senders")
            ui.onNodeWithContentDescription("Select Jio").performClick()
            assertCentered("Jio", selected = true)
            ui.onNodeWithContentDescription("Deselect Jio").performClick()
            ui.onNodeWithText("Jio").performClick()
            displayed("Your data pack renews tomorrow.")
            displayed("Jio")
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w320dp-h720dp-night-xhdpi", fontScale = 1.5f)
    fun modernInboxPreservesFoldersAndConversationActionsAtLargeText() {
        val number = "+12025550123"
        val contacts = ContactProvider().apply { people = listOf(Person(1, "Mira", number, number)) }
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, contacts)
        SyntheticSmsProvider().use { provider ->
            provider.add(4L, number, "I just got off the train.", 1_797_999_720_000L, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(5L, number, "Great, I have the picnic basket.", 1_797_999_780_000L, Sms.MESSAGE_TYPE_SENT, 1)
            provider.add(6L, number, "Did you get the bread?", 1_797_999_850_000L, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(7L, number, "And some peaches!", 1_797_999_900_000L, Sms.MESSAGE_TYPE_SENT, 1)
            provider.add(1L, number, "Meet at the park?", 1_798_000_000_000L, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(2L, "River Bank", "INR 1,200 credited to your account.", 1_798_000_020_000L, Sms.MESSAGE_TYPE_INBOX, 0)
            provider.add(3L, "Paper Plane", "Exclusive sale this weekend.", 1_798_000_030_000L, Sms.MESSAGE_TYPE_INBOX, 0)
            ShadowContentResolver.registerProviderInternal("sms", provider)
            ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            shadowOf(ui.activity.application).grantPermissions(Manifest.permission.READ_SMS, Manifest.permission.READ_CONTACTS)
            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            displayed("Mira")

            chooseModern("Dark")

            ui.onNodeWithText("Personal").assertIsSelected()
            displayed("Mira")
            assertCentered("Mira")
            ui.captureFixtureScreen("modern-inbox-dark")
            ui.onNodeWithText("Mira").performClick()
            displayed("Meet at the park?")
            displayed("And some peaches!")
            ui.onNodeWithContentDescription("Call").assertIsDisplayed()
            ui.captureFixtureScreen("modern-thread-dark")
            ui.onNodeWithContentDescription("Back to inbox").performClick()
            ui.onNodeWithText("Starred").performScrollTo().assertIsDisplayed()
        }
    }

    private fun assertCentered(name: String, selected: Boolean = false) {
        val label = if (selected) "Deselect $name" else "Select $name"
        val avatar = ui.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot
        val row = ui.onNodeWithText(name).fetchSemanticsNode().boundsInRoot
        assertEquals(label, row.center.y, avatar.center.y, 2f)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun badgesFitACircleAndSelectionReplacesThePhoto() {
        val photo = Bitmap.createBitmap(100, 60, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
        val contact = ContactBadge("Mira", photo)
        val headers = listOf("JIONEW", "JIOMRT", "PAYTMC", "SBIBNK", "INPOST", "DLHVRY", "VFCARE", "AIRTEL",
            "HDFCBK", "ICICIT", "AXISBK", "PHONPE", "SWIGGY", "AMZBMS", "RZRPAY", "IndiGo",
            "AKASAA", "BSNLIN", "CLRTRP", "FLPKRT", "INDBNK", "PHRMSY", "IRCTCi", "JIOPBL",
            "NEUTTN", "SPCOIN", "RSHCLR", "ISATHI",
            "SFXDEL", "EPFOHO", "TVSMOT", "EKARTL", "VAAHAN", "TNCRMA", "EXCITE", "ITDCPC",
            "ASTERL", "NEUXTW", "BLUDRT", "CDSLEV", "BEFOXY", "PAYTMB", "BFLFIN", "EUREKA",
            "LICIND", "TCSPSK", "WELNEX", "HDFCLE", "DTPLUS", "JUSPAY", "PKLABS", "XBALRT",
            "CKYCR", "OLACAB", "AJIOIN", "CIBILA", "MOBKAR", "NCHSMS", "RAPIDO", "IONEMG",
            "TNIHCL", "WAREIQ", "BSCPHL", "BPCLIN", "CALHLT", "DOTGOI", "HIBLLP", "MYNTRA",
            "NIRSMS", "NBHOME", "ONSRTY", "SBIGEN", "TRAIND", "UIICHO", "YESBNK", "AIIMSJ",
            "BHIMAP", "BSELTD", "CLOVED", "CROWNT", "DOMINO", "GOCLRS", "UPGOVT", "GYFTRR",
            "ILOMBD", "LIBGEN", "NSESMS", "NDMAEW", "PBSORT", "PAYUMN", "RCLCOR", "MYCLIQ",
            "GRSDTH", "UIDAI", "EKVACH", "IDELTA", "NSDLDP", "NSDLCD",
        )
        for (header in headers) checkNotNull(senderLogo("AX-$header-S")) { header }
        ui.runOnIdle {
            ui.activity.setContent {
                CompositionLocalProvider(LocalInterfaceStyle provides InterfaceStyle.MODERN, LocalSenderLogos provides true) {
                    Column(Modifier.background(Color.Magenta)) {
                        Row {
                            SenderAvatar("1234567890", contact = contact, onSelect = {})
                            SenderAvatar("1234567890", selected = true, contact = contact, onSelect = {})
                            SenderAvatar("Milo", onSelect = {})
                            CompositionLocalProvider(LocalSenderLogos provides false) {
                                SenderAvatar("AX-JIONEW-S")
                            }
                        }
                        for (line in headers.chunked(8)) Row {
                            for (header in line) SenderAvatar("AX-$header-S", onSelect = {})
                        }
                    }
                }
            }
        }
        val screen = ui.captureFixtureScreen("sender-circles")
        fun pixel(label: String, fraction: Float): Int {
            val bounds = ui.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInWindow
            return screen.getPixel((bounds.left + bounds.width * fraction).toInt(),
                (bounds.top + bounds.height * fraction).toInt())
        }
        for (label in listOf("Select Mira", "Deselect Mira", "Select Milo", "Select Jio", "Select Paytm")) {
            assertEquals(label, android.graphics.Color.MAGENTA, pixel(label, .12f))
        }
        assertEquals(android.graphics.Color.RED, pixel("Select Mira", .5f))
        assertTrue(pixel("Deselect Mira", .5f) != android.graphics.Color.RED)
        val jio = pixel("Select Jio", .25f)
        assertTrue(Color(jio).red > Color(jio).green)
        assertEquals(jio, pixel("Select Jio Payments Bank", .25f))
        ui.onNodeWithText("J", useUnmergedTree = true).assertIsDisplayed()
    }

    private fun displayed(text: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(text).assertIsDisplayed()
    }

    private fun settings() {
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Settings").performClick()
    }

    private fun readInbox(provider: SyntheticSmsProvider) {
        ShadowContentResolver.registerProviderInternal("sms", provider)
        ui.onNodeWithText("Allow SMS access").performClick()
        ui.runOnIdle {
            val request = shadowOf(ui.activity).lastRequestedPermission
            shadowOf(ui.activity.application).grantPermissions(Manifest.permission.READ_SMS)
            assertTrue(ui.activity.activityResultRegistry.dispatchResult(request.requestCode, true))
        }
    }

    private fun chooseModern(theme: String) {
        settings()
        ui.onNodeWithText("Theme").performClick()
        ui.onNodeWithText("Modern").performClick()
        ui.onNodeWithText(theme).performScrollTo().performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
    }

    private fun configureInstall(isNew: Boolean) {
        ui.runOnIdle {
            val activity = ui.activity
            val info = shadowOf(activity.packageManager).getInternalMutablePackageInfo(activity.packageName)
            info.firstInstallTime = 1L
            info.lastUpdateTime = if (isNew) 1L else 2L
            assertTrue(activity.getSharedPreferences("first_run_setup", 0).edit().clear().commit())
        }
        ui.activityRule.scenario.recreate()
    }
}
