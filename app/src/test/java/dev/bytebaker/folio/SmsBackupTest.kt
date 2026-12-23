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
import androidx.lifecycle.ViewModelProvider
import java.io.ByteArrayInputStream
import java.io.DataInputStream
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
            visible("· 2 messages")
            ui.activityRule.scenario.recreate()
            visible("· 2 messages")
            ui.onNodeWithText("Last backup").assertIsDisplayed()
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
            assertTrue(requireNotNull(uri.lastPathSegment).matches(Regex("TextMan-.+\\.folio")))
            assertEquals("TextMan SMS backup", send.clipData?.description?.label)
            assertEquals(uri, send.clipData?.getItemAt(0)?.uri)
            assertEquals("${app.packageName}.backups", uri.authority)
            requireNotNull(app.contentResolver.openInputStream(uri)).use {
                assertEquals("Folio SMS 1", DataInputStream(it).readUTF())
            }
            assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(0, send.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val store = SmsBackup(app)
            val original = runBlocking { store.preview(uri).use { it.info } }
            assertEquals(2, original.count)
            assertThrows(IllegalArgumentException::class.java) {
                FileProvider.getUriForFile(app, requireNotNull(uri.authority), File(app.noBackupFilesDir, "messages.folio"))
            }
            provider.delete(Sms.CONTENT_URI, "_id = 1", null)
            ui.onNodeWithText("Restore last backup").performClick()
            visible("Restore to this phone?")
            ui.onNodeWithText("Restore").assertIsNotEnabled()
            ui.onNodeWithText("Cancel").performClick()
            assertEquals(1, PhoneSmsStore(app).read().size)
            ui.onNodeWithText("Restore from file").performClick()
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
            val file = File(app.noBackupFilesDir, "messages.folio")
            val original = file.readBytes()
            val uri = Uri.parse("content://files/received.folio")
            val resolver = shadowOf(app.contentResolver)
            resolver.registerInputStream(uri, ByteArrayInputStream(original.copyOf(original.size - 1)))
            assertThrows(Exception::class.java) { runBlocking { store.preview(uri) } }
            resolver.registerInputStream(uri, ByteArrayInputStream(original))
            val preview = runBlocking { store.preview(uri) }
            preview.use {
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
                val pickerButton = hasText("Restore from file") and isEnabled()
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
            visible("3 messages from XML")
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
            visible("3 messages from XML")
            ui.onNodeWithText("Restore").performClick()
            visible("0 restored · 3 already present · 0 remaining")
            assertEquals(3, PhoneSmsStore(app).read().size)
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

        SyntheticSmsProvider(writable = true).use { provider ->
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
            val file = File(app.noBackupFilesDir, "messages.folio")
            val damaged = file.readBytes()
            damaged[damaged.toString(Charsets.ISO_8859_1).indexOf("Second")] = 0xff.toByte()
            file.writeBytes(damaged)
            assertEquals(BackupCatalog(null, listOf(first)), store.catalog())
            val second = store.create()
            assertEquals(BackupCatalog(second, listOf(first)), store.catalog())

            assertTrue(store.setKeepLatestOnly(true))
            assertEquals(BackupCatalog(second, listOf(first)), store.catalog())
            provider.delete(Sms.CONTENT_URI, "_id > 0", null)
            assertThrows(IllegalArgumentException::class.java) { runBlocking { store.createScheduled() } }
            assertEquals(BackupCatalog(second, listOf(first)), store.catalog())
            store.preview(older = first).use { preview -> assertEquals(first, preview.info) }

            provider.add(3, "Home", "Third", 300, Sms.MESSAGE_TYPE_SENT, 1)
            val third = requireNotNull(store.createScheduled())
            assertEquals(BackupCatalog(third, emptyList()), store.catalog())
            assertTrue(File(app.noBackupFilesDir, "backup-history").listFiles().orEmpty().none { it.extension == "folio" })

            assertTrue(schedule.setCadence(BackupCadence.OFF))
            assertTrue(backupJobs().isEmpty())
            assertNull(store.createScheduled())
            assertEquals(third, store.latest())
        }
    }

    @Test fun settingsSavesAndRestoresAnOlderBackupWithAutomaticBackupEnabled() {
        val app = ui.activity.application
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        SyntheticSmsProvider(writable = true).use { provider ->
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

            ui.onNodeWithText("Automatic backup").performScrollTo().performClick()
            ui.onNodeWithText("Daily").performClick()
            visible("Daily")
            assertEquals(BackupCadence.DAILY, BackupSchedule(app).cadence)
            ui.onNodeWithText("Keep latest backup only").performScrollTo().assertIsOn().performClick()
            ui.waitUntil(5_000) { !SmsBackup(app).keepLatestOnly }

            fun save() {
                val button = hasText("Back up now") and isEnabled()
                ui.waitUntil(5_000) { ui.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
                ui.onNode(button).performScrollTo().performClick()
                visible("Backup saved")
            }
            save()
            visible("· 1 message")
            provider.add(2, "Home", "New message", 200, Sms.MESSAGE_TYPE_INBOX, 1)
            save()
            visible("· 2 messages")

            provider.delete(Sms.CONTENT_URI, "_id = 1", null)
            ui.onNodeWithText("Backup history").performScrollTo().performClick()
            ui.onNodeWithText("· 1 message", substring = true).performClick()
            visible("Restore to this phone?")
            assertEquals(listOf("New message"), PhoneSmsStore(app).read().map { it.body })
            ui.onNodeWithText("Restore").performClick()
            visible("1 restored · 0 already present · 0 remaining")
            assertEquals(setOf("Keep this message", "New message"), PhoneSmsStore(app).read().map { it.body }.toSet())
        }
    }
}
