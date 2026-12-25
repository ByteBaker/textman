package dev.bytebaker.folio

import android.Manifest
import android.app.Activity
import android.app.job.JobScheduler
import android.app.role.RoleManager
import android.content.Intent
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Telephony.Sms
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import java.io.ByteArrayInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

// Android attaches the provider once per process. Robolectric shares static path caches across tests.
internal fun attachBackupProvider(context: Context) {
    val info = context.packageManager.resolveContentProvider("${context.packageName}.backups", PackageManager.GET_META_DATA)
    BackupFileProvider().attachInfo(context, requireNotNull(info))
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class SmsBackupTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun visible(text: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun assertBackupActionsAligned() {
        val saveButton = ui.onNodeWithText("Back up now").assertIsDisplayed().getUnclippedBoundsInRoot()
        val shareButton = ui.onNodeWithText("Share backup").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertEquals(saveButton.top, shareButton.top)
        assertEquals(saveButton.bottom, shareButton.bottom)
        assertTrue(saveButton.right < shareButton.left)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun settingsSavesAndSharesOnlyTheConfirmedVersionThenRestoresMissingMessages() {
        val app = ui.activity.application
        attachBackupProvider(app)
        SyntheticSmsProvider(writable = true).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Home", "Café ☕\nMeet at 8", 600, Sms.MESSAGE_TYPE_INBOX, 0, locked = 1, sent = 530)
            provider.add(2, "Home", "OK", 700, Sms.MESSAGE_TYPE_SENT, 1)
            provider.add(3, "Home", "Unsent", 800, Sms.MESSAGE_TYPE_OUTBOX, 1)
            visible("Allow SMS access")
            shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
            val roles = shadowOf(app.getSystemService(RoleManager::class.java))
            roles.addAvailableRole(RoleManager.ROLE_SMS)
            ui.onNodeWithText("Allow SMS access").performClick()
            visible("Home")
            ui.onNodeWithContentDescription("More options").performClick()
            ui.onNodeWithText("Settings").performClick()
            ui.onNodeWithText("Backup & restore").performClick()
            visible("No backup yet")
            ui.waitUntil(5_000) { ui.onAllNodes(hasText("Back up now") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Back up now").performClick()
            visible("Backup saved")
            visible("2 messages")
            ui.activityRule.scenario.recreate()
            visible("2 messages")
            ui.onNodeWithText("Last backup").assertIsDisplayed()
            assertBackupActionsAligned()
            ui.captureFixtureScreen("backup")
            ui.runOnIdle { assertFalse(ViewModelProvider(ui.activity)[InboxModel::class.java].archiveLock.enabled) }
            ui.onNodeWithText("Share backup").performClick()
            ui.onNodeWithText("Cancel").performClick()
            assertNull(shadowOf(ui.activity).nextStartedActivity)
            ui.onNodeWithText("Share backup").performClick()
            ui.onNodeWithText("Share").performClick()
            ui.waitUntil(10_000) {
                ui.onAllNodesWithText("Couldn’t share this backup.").fetchSemanticsNodes().isNotEmpty() ||
                    shadowOf(ui.activity).peekNextStartedActivity() != null
            }
            ui.onNodeWithText("Couldn’t share this backup.").assertDoesNotExist()
            val chooser = shadowOf(ui.activity).nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val send = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals(Intent.ACTION_SEND, send.action)
            val uri = requireNotNull(send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            assertTrue(requireNotNull(uri.lastPathSegment).matches(Regex("TextMan-.+\\.xml")))
            assertEquals("TextMan SMS backup", send.clipData?.description?.label)
            assertEquals(uri, send.clipData?.getItemAt(0)?.uri)
            assertEquals("${app.packageName}.backups", uri.authority)
            requireNotNull(app.contentResolver.openInputStream(uri)).use {
                assertEquals("application/xml", send.type)
                val xml = it.bufferedReader().readText()
                assertTrue(xml.startsWith("<?xml"))
                assertTrue(xml.contains("<smses count=\"2\""))
                assertTrue(xml.contains("date_sent=\"530\""))
            }
            assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(0, send.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val store = SmsBackup(app)
            val original = runBlocking { store.preview(uri).use { it.info } }
            assertEquals(2, original.count)
            assertThrows(IllegalArgumentException::class.java) {
                FileProvider.getUriForFile(app, requireNotNull(uri.authority), File(app.noBackupFilesDir, "messages.xml"))
            }
            provider.delete(Sms.CONTENT_URI, "_id = 1", null)
            ui.onNodeWithText("Restore last backup").performClick()
            visible("Restore to this phone?")
            ui.onNodeWithText("1 received · 1 sent").assertIsDisplayed()
            ui.onNodeWithText("1 already on this phone").assertIsDisplayed()
            ui.onNodeWithText("1 to restore").assertIsDisplayed()
            ui.onNodeWithText("Restore").assertIsNotEnabled()
            ui.onNodeWithText("Cancel").performClick()
            assertEquals(1, PhoneSmsStore(app).read().size)
            ui.onNodeWithText("Open SMS backup (XML)").assertDoesNotExist()
            ui.onNodeWithText("Restore from XML file").performClick()
            ui.runOnIdle {
                val activity = shadowOf(ui.activity)
                val picker = activity.nextStartedActivityForResult.intent
                assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.action)
                activity.receiveResult(picker, Activity.RESULT_OK, Intent().setData(uri))
            }
            visible("Restore to this phone?")
            ui.onNodeWithText("Choose default SMS app").performClick()
            ui.runOnIdle {
                val activity = shadowOf(ui.activity)
                val request = activity.nextStartedActivityForResult.intent
                roles.addHeldRole(RoleManager.ROLE_SMS)
                activity.receiveResult(request, Activity.RESULT_OK, null)
            }
            assertEquals(1, PhoneSmsStore(app).read().size)
            ui.onNodeWithText("Restore").performClick()
            visible("1 restored · 1 already present · 0 remaining")
            val restored = PhoneSmsStore(app).read().single { !it.outgoing }
            assertEquals("Café ☕\nMeet at 8", restored.body)
            assertTrue(restored.unread)
            provider.query(Sms.CONTENT_URI, arrayOf(Sms.LOCKED, Sms.DATE_SENT, Sms.SEEN), "_id = ?",
                arrayOf(restored.id.toString()), null).use {
                assertTrue(it.moveToNext())
                assertEquals(listOf(1, 530, 1), (0..2).map(it::getInt))
            }
            provider.add(25, "Later", "Private", 1200, 1, 1)
            runBlocking {
                assertEquals(3, store.create().count)
                store.preview(uri).use { assertEquals(original, it.info) }
            }
        }
    }

    @Test fun settingsXmlIsSeparateAndRequiresConfirmationBeforeRestoringJobs() = runBlocking {
        val app = ui.activity.application
        val uri = Uri.parse("content://files/TextMan-settings.xml")
        val resolver = shadowOf(app.contentResolver)
        val bytes = java.io.ByteArrayOutputStream()
        resolver.registerOutputStream(uri, bytes)
        val expected = SettingsBackup.capture(app).copy(
            layout = InterfaceStyle.MODERN, theme = ThemeMode.DARK, size = MessageTextSize.LARGE,
            hideRecents = true, audience = PreviewAudience.EXCEPT, hidden = setOf("+12025550123"),
            reports = true, latestOnly = false, cadence = BackupCadence.WEEKLY, expiry = OtpRetention.DAY, newOnly = true)
        expected.restore(app)
        app.getSharedPreferences("archive", 0).edit().putString("pin_hash", "never-share").commit()
        visible("Allow SMS access")
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("Backup & restore").performClick()
        fun choose(label: String, action: String) {
            ui.onNodeWithText(label).performScrollTo().performClick()
            ui.runOnIdle {
                val activity = shadowOf(ui.activity)
                val picker = activity.nextStartedActivityForResult.intent
                assertEquals(action, picker.action)
                activity.receiveResult(picker, Activity.RESULT_OK, Intent().setData(uri))
            }
        }
        choose("Export settings", Intent.ACTION_CREATE_DOCUMENT)
        visible("Settings exported")
        val xml = bytes.toString("UTF-8")
        assertTrue(xml.contains("<textman-settings"))
        assertFalse(xml.contains("never-share"))
        assertFalse(xml.contains("<sms"))
        val before = expected.copy(layout = InterfaceStyle.CLASSIC, cadence = BackupCadence.OFF,
            expiry = OtpRetention.OFF, newOnly = false, reports = false)
        before.restore(app)
        fun select() {
            resolver.registerInputStream(uri, ByteArrayInputStream(bytes.toByteArray()))
            choose("Import settings", Intent.ACTION_OPEN_DOCUMENT)
            visible("Replace settings?")
        }
        select()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(before, SettingsBackup.capture(app))
        select()
        ui.onNodeWithText("Import").performClick()
        visible("Settings imported")
        ui.onNodeWithText("Weekly").assertIsSelected()
        ui.onNodeWithText("Keep latest backup only").assertIsOff()
        assertEquals(expected, SettingsBackup.capture(app))
        assertTrue(OtpCleanupSchedule(app).expiry.startsAt > 0)
        assertEquals("never-share", app.getSharedPreferences("archive", 0).getString("pin_hash", null))
        for (bad in listOf("<smses/>", xml.replace("WEEKLY", "UNKNOWN"), "<!DOCTYPE settings>" + xml, xml + "<extra/>")) {
            resolver.registerInputStream(uri, ByteArrayInputStream(bad.toByteArray()))
            assertThrows(Exception::class.java) { SettingsBackup.read(app, uri) }
        }
        assertEquals(expected, SettingsBackup.capture(app))
    }

    @Test fun oldPrivateSnapshotsMigrateOnlyAfterAnXmlRoundTrip() = runBlocking {
        val app = ui.activity.application
        val old = File(app.noBackupFilesDir, "messages.folio")
        val data = java.io.ByteArrayOutputStream()
        DataOutputStream(data).use { out ->
            out.writeUTF("Folio SMS 1")
            out.writeLong(500L)
            out.writeByte(1); out.writeLong(400L); out.writeLong(300L)
            for (field in listOf("Shop", "<&> \"Tea\" 🫖\n\tDone\u000c")) {
                val bytes = field.toByteArray()
                out.writeInt(bytes.size)
                out.write(bytes)
            }
            out.writeByte(2); out.writeByte(0)
        }
        val store = SmsBackup(app)
        val bytes = data.toByteArray()
        old.writeBytes(bytes)
        assertNull(store.latest())
        assertTrue(old.exists())
        old.writeBytes(bytes + java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
        val info = requireNotNull(store.latest())
        assertEquals(500L, info.created)
        assertFalse(old.exists())
        assertTrue(File(app.noBackupFilesDir, "messages.xml").readText().contains("&lt;&amp;"))
        assertTrue(File(app.noBackupFilesDir, "messages.xml").readText().contains("Done\ufffd"))
    }

    @Test fun restorePreservesRepeatedTextsAndExistingFlagsAcrossRetryAndRejectsDamagedFiles() {
        val app = ui.activity.application
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        val store = SmsBackup(app)
        SyntheticSmsProvider(writable = true).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Bank", "Same", 1, 1, 0, locked = 1)
            provider.add(2, "Bank", "Same", 1, 1, 1)
            provider.add(3, "Bank", "Third", 2, 1, 1)
            provider.add(4, "Bank", "Delayed", 300, 1, 1, sent = 100)
            provider.add(5, "Bank", "Delayed", 300, 1, 1, sent = 200)
            val info = runBlocking { store.create() }
            provider.delete(Sms.CONTENT_URI, "_id NOT IN (2, 5)", null)
            val file = File(app.noBackupFilesDir, "messages.xml")
            val original = file.readBytes()
            val uri = Uri.parse("content://files/received.xml")
            val resolver = shadowOf(app.contentResolver)
            resolver.registerInputStream(uri, ByteArrayInputStream(original.copyOf(original.size - 1)))
            assertThrows(Exception::class.java) { runBlocking { store.preview(uri) } }
            resolver.registerInputStream(uri, ByteArrayInputStream(original))
            val preview = runBlocking { store.preview(uri) }
            preview.use {
                assertEquals(2, preview.existing)
                assertEquals(3, preview.missing)
                assertEquals(1L, preview.firstDate)
                assertEquals(300L, preview.lastDate)
                resolver.registerInputStream(uri, ByteArrayInputStream(byteArrayOf()))
                assertThrows(IllegalStateException::class.java) { runBlocking { store.restore(preview) } }
                assertEquals(2, PhoneSmsStore(app).read().size)
                roles.addHeldRole(RoleManager.ROLE_SMS)
                runBlocking {
                    provider.insertsRemaining = 1
                    assertEquals(RestoreResult(1, 1, 3), store.restore(preview))
                    provider.insertsRemaining = Int.MAX_VALUE
                    assertEquals(RestoreResult(2, 3, 0), store.restore(preview))
                    assertEquals(RestoreResult(0, 5, 0), store.restore(preview))
                }
                provider.query(Sms.CONTENT_URI, arrayOf(Sms.DATE_SENT), "body = ?", arrayOf("Delayed"), Sms.DATE_SENT).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(100L, cursor.getLong(0))
                    assertTrue(cursor.moveToNext())
                    assertEquals(200L, cursor.getLong(0))
                }
                provider.query(Sms.CONTENT_URI, arrayOf(Sms.LOCKED, Sms.READ), "body = ?", arrayOf("Same"), "_id").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(0, cursor.getInt(0))
                    assertEquals(1, cursor.getInt(1))
                    assertTrue(cursor.moveToNext())
                    assertEquals(1, cursor.getInt(0))
                }
            }
            provider.delete(Sms.CONTENT_URI, "_id > 0", null)
            assertThrows(IllegalArgumentException::class.java) { runBlocking { store.create() } }
            assertEquals(info, runBlocking { store.latest() })
            assertArrayEquals(original, file.readBytes())
        }
    }

    @Test fun xmlRestoreCountsRepeatedMessagesAndRejectsChangedContents() = runBlocking {
        val app = ui.activity.application
        val store = SmsBackup(app)
        val uri = Uri.parse("content://files/archive.xml")
        val row = """<sms address="Shop" type="1" date="1" read="1" body="Tea"/>"""
        val xml = "<smses>" + row.repeat(10_001) + "</smses>"
        shadowOf(app.contentResolver).registerInputStream(uri, ByteArrayInputStream(xml.toByteArray()))
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        SyntheticSmsProvider(writable = true).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Shop", "Tea", 1, 1, 1)
            store.preview(uri).use {
                assertEquals(10_001, it.info.count)
                assertEquals(10_000, it.missing)
            }
            store.create()
            val file = File(app.noBackupFilesDir, "messages.xml")
            file.writeText(file.readText().replace("Tea", "Pie"))
            assertNull(store.latest())
        }
    }

    @Test fun settingsImportsStandardXmlAfterConfirmationAndCanRepeatWithoutDuplicates() {
        val app = ui.activity.application
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <smses count="4">
                <sms address="Shop" date="600" date_sent="530" type="1" read="0" locked="1" body="Tea &amp; coffee&#10;Thank you"/>
                <sms address="Shop" date="600" date_sent="530" type="1" read="0" locked="1" body="Tea &amp; coffee&#10;Thank you"/>
                <sms address="Shop" date="700" type="2" read="1" body="Thanks"/>
                <mms><parts><part ct="image/jpeg"/></parts></mms>
            </smses>
        """.trimIndent()
        val uri = Uri.parse("content://files/messages.xml")
        val resolver = shadowOf(app.contentResolver)
        SyntheticSmsProvider(writable = true).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Shop", "Tea & coffee\nThank you", 600, Sms.MESSAGE_TYPE_INBOX, 1, sent = 530)
            visible("Allow SMS access")
            shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
            shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
            ui.onNodeWithText("Allow SMS access").performClick()
            visible("Shop")
            ui.onNodeWithContentDescription("More options").performClick()
            ui.onNodeWithText("Settings").performClick()
            ui.onNodeWithText("Backup & restore").performClick()
            visible("No backup yet")

            fun selectFile(contents: String) {
                resolver.registerInputStream(uri, ByteArrayInputStream(contents.toByteArray()))
                // Restoring triggers a provider refresh. The result text can precede the next enabled picker.
                val pickerButton = hasText("Restore from XML file") and isEnabled()
                ui.waitUntil(10_000) { ui.onAllNodes(pickerButton).fetchSemanticsNodes().isNotEmpty() }
                ui.onNode(pickerButton).performClick()
                ui.runOnIdle {
                    val activity = shadowOf(ui.activity)
                    val picker = activity.nextStartedActivityForResult.intent
                    assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.action)
                    activity.receiveResult(picker, Activity.RESULT_OK, Intent().setData(uri))
                }
            }

            selectFile(xml.substringBeforeLast("</smses>"))
            visible("Couldn’t open the backup.")
            assertEquals(1, PhoneSmsStore(app).read().size)
            selectFile(xml)
            visible("3 messages")
            ui.onNodeWithText("2 received · 1 sent").assertIsDisplayed()
            ui.onNodeWithText("1 already on this phone").assertIsDisplayed()
            ui.onNodeWithText("2 to restore").assertIsDisplayed()
            assertEquals(1, PhoneSmsStore(app).read().size)
            ui.onNodeWithText("Restore").performClick()
            visible("2 restored · 1 already present · 0 remaining")
            val rows = PhoneSmsStore(app).read()
            val restored = rows.single { it.unread }
            assertEquals("Tea & coffee\nThank you", restored.body)
            assertEquals(600L, restored.time)
            assertEquals("Thanks", rows.single { it.outgoing }.body)
            provider.query(Sms.CONTENT_URI, arrayOf(Sms.LOCKED, Sms.DATE_SENT, Sms.SEEN), "_id = ?",
                arrayOf(restored.id.toString()), null).use {
                assertTrue(it.moveToNext())
                assertEquals(listOf(1, 530, 1), (0..2).map(it::getInt))
            }
            selectFile(xml)
            visible("Already up to date")
            ui.onNodeWithText("3 already on this phone").assertIsDisplayed()
            ui.onNodeWithText("Restore").assertDoesNotExist()
            ui.onNodeWithText("Done").performClick()
            assertEquals(3, PhoneSmsStore(app).read().size)
        }
    }

    @Test fun controlCharactersNeitherStopABackupNorDuplicateTextsOnRestore() = runBlocking {
        val app = ui.activity.application
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        SyntheticSmsProvider(writable = true).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            val body = "Page one\u000cPage\u0000 two\uffff\n\r\tTea 🫖"
            provider.add(1, "Shop\u0001", body, 100, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(2, "Home", "Plain", 200, Sms.MESSAGE_TYPE_INBOX, 1)
            val store = SmsBackup(app)
            assertEquals(2, store.create().count)
            store.preview().use { preview ->
                assertEquals(2, preview.existing)
                assertEquals(RestoreResult(0, 2, 0), store.restore(preview))
            }
            assertEquals(body, PhoneSmsStore(app).read().single { it.id == 1L }.body)
            provider.delete(Sms.CONTENT_URI, "_id = 1", null)
            store.preview().use { assertEquals(RestoreResult(1, 1, 0), store.restore(it)) }
            val restored = PhoneSmsStore(app).read().single { it.address != "Home" }
            assertEquals("Page one\ufffdPage\ufffd two\ufffd\n\r\tTea 🫖", restored.body)
            store.preview().use { assertEquals(RestoreResult(0, 2, 0), store.restore(it)) }
        }
    }

    @Test fun failedPreferenceWritesCannotTurnOnPruningOrChangeBackgroundJobs() = runBlocking {
        val app = ui.activity.application
        assertTrue(SmsBackup(app).setKeepLatestOnly(false))
        assertTrue(BackupSchedule(app).setCadence(BackupCadence.WEEKLY))
        assertTrue(OtpCleanupSchedule(app).setRetention(OtpRetention.WEEK, newOnly = true, now = 100))
        val failed = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val prefs = super.getSharedPreferences(name, mode)
                return object : SharedPreferences by prefs {
                    override fun edit(): SharedPreferences.Editor {
                        val editor = prefs.edit()
                        return object : SharedPreferences.Editor by editor {
                            override fun commit(): Boolean {
                                editor.apply()
                                return false
                            }
                        }
                    }
                }
            }
        }
        assertFalse(SmsBackup(failed).setKeepLatestOnly(true))
        assertFalse(BackupSchedule(failed).setCadence(BackupCadence.DAILY))
        assertFalse(OtpCleanupSchedule(failed).setRetention(OtpRetention.HOUR))
        assertFalse(SmsBackup(app).keepLatestOnly)
        assertEquals(BackupCadence.WEEKLY, BackupSchedule(app).cadence)
        assertEquals(OtpExpiry(OtpRetention.WEEK, 100), OtpCleanupSchedule(app).expiry)
        val backup = app.getSystemService(JobScheduler::class.java).allPendingJobs.single {
            it.service.className == SmsBackupJob::class.java.name
        }
        assertEquals(TimeUnit.DAYS.toMillis(7), backup.intervalMillis)
    }

    @Test fun automaticCadenceAndRetentionPreserveTheLastGoodBackupOnFailure() = runBlocking {
        val app = ui.activity.application
        val jobs = app.getSystemService(JobScheduler::class.java)
        val store = SmsBackup(app)
        val schedule = BackupSchedule(app)
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        fun backupJobs() = jobs.allPendingJobs.filter { it.service.className == SmsBackupJob::class.java.name }

        var unreadable = false
        SyntheticSmsProvider(writable = true, onRow = { check(!unreadable) }).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Home", "First", 100, Sms.MESSAGE_TYPE_INBOX, 1)
            assertTrue(store.keepLatestOnly)
            assertEquals(BackupCadence.OFF, schedule.cadence)
            assertNull(store.createScheduled())
            assertTrue(backupJobs().isEmpty())

            assertTrue(schedule.setCadence(BackupCadence.DAILY))
            val daily = backupJobs().single()
            assertTrue(daily.isPeriodic && daily.isPersisted)
            assertEquals(TimeUnit.DAYS.toMillis(1), daily.intervalMillis)
            val first = requireNotNull(store.createScheduled())
            assertEquals(1, first.count)

            assertTrue(store.setKeepLatestOnly(false))
            assertTrue(schedule.setCadence(BackupCadence.WEEKLY))
            BackupSchedule(app).ensureScheduled()
            assertEquals(BackupCadence.WEEKLY, BackupSchedule(app).cadence)
            assertEquals(TimeUnit.DAYS.toMillis(7), backupJobs().single().intervalMillis)
            provider.add(2, "Home", "Second", 200, Sms.MESSAGE_TYPE_INBOX, 1)
            val latest = store.create()
            assertEquals(BackupCatalog(latest, listOf(first)), store.catalog())

            // An invalid UTF-8 byte in the newest file must not hide the good historical copy.
            val file = File(app.noBackupFilesDir, "messages.xml")
            val damaged = file.readBytes()
            damaged[damaged.toString(Charsets.ISO_8859_1).indexOf("Second")] = 0xff.toByte()
            file.writeBytes(damaged)
            assertEquals(BackupCatalog(null, listOf(first)), store.catalog())
            val second = store.create()
            assertEquals(BackupCatalog(second, listOf(first)), store.catalog())

            assertTrue(store.setKeepLatestOnly(true))
            assertEquals(BackupCatalog(second, listOf(first)), store.catalog())
            assertEquals(0L, store.automaticFailure)
            unreadable = true
            assertThrows(IllegalStateException::class.java) { runBlocking { store.createScheduled() } }
            assertTrue(store.automaticFailure > 0L)
            assertEquals(BackupCatalog(second, listOf(first)), store.catalog())
            unreadable = false

            // Nothing to back up is not a failure. It must not replace the last good copy either.
            provider.delete(Sms.CONTENT_URI, "_id > 0", null)
            assertNull(store.createScheduled())
            assertEquals(0L, store.automaticFailure)
            assertEquals(BackupCatalog(second, listOf(first)), store.catalog())
            store.preview(older = first).use { preview -> assertEquals(first, preview.info) }

            provider.add(3, "Home", "Third", 300, Sms.MESSAGE_TYPE_SENT, 1)
            val third = requireNotNull(store.createScheduled())
            assertEquals(0L, store.automaticFailure)
            assertEquals(BackupCatalog(third, emptyList()), store.catalog())
            assertTrue(File(app.noBackupFilesDir, "backup-history").listFiles().orEmpty().none { it.extension == "folio" })

            assertTrue(schedule.setCadence(BackupCadence.OFF))
            assertTrue(backupJobs().isEmpty())
            assertNull(store.createScheduled())
            assertEquals(third, store.latest())
        }
    }

    @Test fun oneUnusualTextCannotStopTheBackupOfAllOthers() = runBlocking {
        val app = ui.activity.application
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)
        val long = "Long text ☕ ".repeat(20_000)
        SyntheticSmsProvider(writable = true).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Home", "Normal", 100, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(2, "Home", long, 200, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(3, "Home", "Before 1970", -5, Sms.MESSAGE_TYPE_INBOX, 1, sent = -7)
            provider.add(4, "Home", "Far future", Long.MAX_VALUE, Sms.MESSAGE_TYPE_INBOX, 1)
            provider.add(5, "N".repeat(300), "Long sender", 300, Sms.MESSAGE_TYPE_INBOX, 1)
            val store = SmsBackup(app)
            assertEquals(5, store.create().count)
            store.preview().use { assertEquals("Restore must recognise all of them", 0, it.missing) }
            provider.delete(Sms.CONTENT_URI, "_id = 2", null)
            store.preview().use { assertEquals(RestoreResult(1, 4, 0), store.restore(it)) }
            assertTrue(PhoneSmsStore(app).read().any { it.body == long })
        }
    }

    @Test fun losingAccessDuringAnAutomaticBackupIsNotAStorageFailure() = runBlocking {
        val app = ui.activity.application
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        SyntheticSmsProvider(onRow = { shadowOf(app).denyPermissions(Manifest.permission.READ_SMS) }).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Home", "First", 100, Sms.MESSAGE_TYPE_INBOX, 1)
            assertTrue(BackupSchedule(app).setCadence(BackupCadence.DAILY))
            assertNull(SmsBackup(app).createScheduled())
            assertEquals(0L, SmsBackup(app).automaticFailure)
            assertNull(SmsBackup(app).latest())
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h720dp-night-xhdpi", fontScale = 1.5f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun settingsSavesAndRestoresAnOlderBackupWithAutomaticBackupEnabled() {
        val app = ui.activity.application
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        var unreadable = false
        SyntheticSmsProvider(writable = true, onRow = { check(!unreadable) }).use { provider ->
            ShadowContentResolver.registerProviderInternal("sms", provider)
            provider.add(1, "Home", "Keep this message", 100, Sms.MESSAGE_TYPE_INBOX, 1)
            visible("Allow SMS access")
            shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
            roles.addHeldRole(RoleManager.ROLE_SMS)
            ui.onNodeWithText("Allow SMS access").performClick()
            visible("Home")
            ui.onNodeWithContentDescription("More options").performClick()
            ui.onNodeWithText("Settings").performClick()
            ui.onNodeWithText("Backup & restore").performClick()

            ui.onNodeWithText("Off").assertIsSelected()
            ui.onNodeWithText("Weekly").assertIsDisplayed()
            ui.onNodeWithText("Daily").performClick()
            ui.onNodeWithText("Weekly").performClick()
            ui.onNodeWithText("Keep latest backup only").performScrollTo().assertIsOn().performClick()
            ui.waitUntil(5_000) { BackupSchedule(app).cadence == BackupCadence.WEEKLY && !SmsBackup(app).keepLatestOnly }
            ui.onNodeWithText("Weekly").assertIsSelected()
            ui.onNode(isDialog()).assertDoesNotExist()

            // An open settings screen reports a failed background run until a backup succeeds.
            unreadable = true
            assertThrows(IllegalStateException::class.java) { runBlocking { SmsBackup(app).createScheduled() } }
            visible("Automatic backup failed on")

            // Lost access has its own message, because free storage cannot fix it.
            fun reopen() {
                ui.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
                ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            }
            shadowOf(app).denyPermissions(Manifest.permission.READ_SMS)
            assertNull(runBlocking { SmsBackup(app).createScheduled() })
            reopen()
            visible("Automatic backup can’t run while SMS access is off")
            ui.onNodeWithText("Automatic backup failed on", substring = true).assertDoesNotExist()
            shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
            reopen()
            visible("Automatic backup failed on")
            ui.onNodeWithText("SMS access is off", substring = true).assertDoesNotExist()

            // An error from before the user turned backup off must not return with a new schedule.
            ui.onNodeWithText("Off").performScrollTo().performClick()
            ui.onNodeWithText("Weekly").performClick()
            ui.waitUntil(5_000) { ui.onAllNodesWithText("Off").fetchSemanticsNodes(); BackupSchedule(app).cadence == BackupCadence.WEEKLY &&
                SmsBackup(app).automaticFailure == 0L }
            ui.onNodeWithText("Automatic backup failed on", substring = true).assertDoesNotExist()
            assertThrows(IllegalStateException::class.java) { runBlocking { SmsBackup(app).createScheduled() } }
            visible("Automatic backup failed on")
            unreadable = false

            fun save() {
                val button = hasText("Back up now") and isEnabled()
                ui.waitUntil(5_000) { ui.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
                ui.onNode(button).performScrollTo().performClick()
                visible("Backup saved")
            }
            save()
            visible("1 message")
            ui.onNodeWithText("Automatic backup failed on", substring = true).assertDoesNotExist()
            provider.add(2, "Home", "New message", 200, Sms.MESSAGE_TYPE_INBOX, 1)
            save()
            visible("2 messages")
            assertBackupActionsAligned()

            val retention = ui.onNodeWithText("Keep latest backup only").performScrollTo().assertIsOff()
            val restore = ui.onNodeWithText("Restore messages")
            val position = restore.getUnclippedBoundsInRoot()
            retention.performClick()
            ui.waitUntil(5_000) { SmsBackup(app).keepLatestOnly }
            retention.assertIsOn()
            assertEquals(position, restore.getUnclippedBoundsInRoot())
            ui.onNodeWithText("Backup saved").assertExists()
            ui.onNodeWithText("Back up now").assertIsEnabled()
            provider.delete(Sms.CONTENT_URI, "_id = 1", null)
            ui.onNodeWithText("Backup history").performScrollTo().performClick()
            ui.onNodeWithText("· 1 message", substring = true).performClick()
            visible("Restore to this phone?")
            ui.onNodeWithText("1 to restore").assertIsDisplayed()
            ui.onNodeWithText("0 already on this phone").assertIsDisplayed()
            assertEquals(listOf("New message"), PhoneSmsStore(app).read().map { it.body })
            ui.onNodeWithText("Restore").performClick()
            visible("1 restored · 0 already present · 0 remaining")
            assertEquals(setOf("Keep this message", "New message"), PhoneSmsStore(app).read().map { it.body }.toSet())
        }
    }
}
