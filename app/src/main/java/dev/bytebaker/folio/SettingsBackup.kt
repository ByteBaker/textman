package dev.bytebaker.folio

import android.content.Context
import android.net.Uri
import android.util.Xml
import androidx.core.content.edit
import dev.bytebaker.folio.transport.PrivateMessageNotifications
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser

// Only portable preferences belong here. Never serialize the raw preferences,
// Android permissions, archive credentials or inbox-specific state.
internal data class SettingsBackup(
    val layout: InterfaceStyle, val theme: ThemeMode, val size: MessageTextSize,
    val accent: Accent, val rgb: Int?, val hideRecents: Boolean,
    val silent: Boolean, val audience: PreviewAudience, val hidden: Set<String>,
    val reports: Boolean, val cadence: BackupCadence, val latestOnly: Boolean,
    val expiry: OtpRetention, val newOnly: Boolean,
) {
    companion object {
        private const val LIMIT = 256 * 1024
        private const val ROOT = "textman-settings"

        fun capture(app: Context): SettingsBackup {
            val appearance = AppearanceStore(app)
            val privacy = NotificationPrivacy(app)
            val otp = OtpCleanupSchedule(app).expiry
            return SettingsBackup(appearance.interfaceStyle, appearance.mode, appearance.textSize,
                appearance.accent, appearance.customAccent, appearance.hideRecents,
                privacy.silent, privacy.audience, privacy.senders, app.deliveryReportsEnabled(),
                BackupSchedule(app).cadence, SmsBackup(app).keepLatestOnly, otp.retention, otp.newOnly)
        }

        fun read(app: Context, uri: Uri): SettingsBackup {
            require(uri.scheme == "content")
            val bytes = checkNotNull(app.contentResolver.openInputStream(uri)).use { input ->
                val buffer = ByteArray(LIMIT + 1)
                var used = 0
                while (used < buffer.size) {
                    val n = input.read(buffer, used, buffer.size - used)
                    if (n == -1) break
                    require(n > 0)
                    used += n
                }
                require(used in 1..LIMIT)
                buffer.decodeToString(0, used, throwOnInvalidSequence = true)
            }
            val xml = Xml.newPullParser()
            xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            xml.setInput(bytes.reader())
            fun next(): Int {
                while (true) {
                    val token = xml.nextToken()
                    if (token != XmlPullParser.IGNORABLE_WHITESPACE && (token != XmlPullParser.TEXT || !xml.isWhitespace)) return token
                }
            }
            require(next() == XmlPullParser.START_TAG && xml.name == ROOT && xml.attributeCount == 15)
            fun field(name: String) = requireNotNull(xml.getAttributeValue(null, name))
            fun flag(name: String) = field(name).toBooleanStrict()
            require(field("version") == "1")
            val hidden = field("hidden").split(',').filter(String::isNotEmpty).toSet()
            val number = Regex("""\+?[0-9]{7,15}""")
            require(hidden.all { it.matches(number) })
            val settings = SettingsBackup(
                InterfaceStyle.valueOf(field("layout")), ThemeMode.valueOf(field("theme")),
                MessageTextSize.valueOf(field("textSize")), Accent.valueOf(field("accent")),
                field("rgb").takeIf(String::isNotEmpty)?.toInt(), flag("hideRecents"), flag("silent"),
                PreviewAudience.valueOf(field("previews")), hidden, flag("deliveryReports"),
                BackupCadence.valueOf(field("backup")), flag("latestOnly"),
                OtpRetention.valueOf(field("expiry")), flag("newOnly"),
            )
            require(!settings.newOnly || settings.expiry != OtpRetention.OFF)
            require(next() == XmlPullParser.END_TAG && next() == XmlPullParser.END_DOCUMENT)
            return settings
        }
    }

    fun write(app: Context, uri: Uri) {
        require(uri.scheme == "content")
        val bytes = ByteArrayOutputStream()
        with(Xml.newSerializer()) {
            setOutput(bytes, "UTF-8")
            startDocument("UTF-8", true)
            startTag(null, ROOT)
            fun field(key: String, value: Any) { attribute(null, key, value.toString()) }
            field("version", 1)
            field("layout", layout.name)
            field("theme", theme.name)
            field("textSize", size.name)
            field("accent", accent.name)
            field("rgb", rgb ?: "")
            field("hideRecents", hideRecents)
            field("silent", silent)
            field("previews", audience.name)
            field("hidden", hidden.sorted().joinToString(","))
            field("deliveryReports", reports)
            field("backup", cadence.name)
            field("latestOnly", latestOnly)
            field("expiry", expiry.name)
            field("newOnly", newOnly)
            endTag(null, ROOT)
            endDocument()
        }
        require(bytes.size() <= LIMIT)
        checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { bytes.writeTo(it) }
    }

    suspend fun restore(app: Context) = withContext(Dispatchers.IO) {
        val previous = capture(app)
        val backups = SmsBackup(app)
        val schedule = BackupSchedule(app)
        val cleanup = OtpCleanupSchedule(app)
        check(schedule.setCadence(cadence))
        try {
            check(backups.setKeepLatestOnly(latestOnly))
            check(cleanup.setRetention(expiry, newOnly))
        } catch (failure: Exception) {
            schedule.setCadence(previous.cadence)
            backups.setKeepLatestOnly(previous.latestOnly)
            throw failure
        }
        app.getSharedPreferences("appearance", 0).edit {
            putString("mode", theme.name)
            putString("interface_style", layout.name)
            putString("message_text_size", size.name)
            putString("accent", accent.name)
            if (rgb == null) remove("accent_rgb") else putInt("accent_rgb", rgb)
            putBoolean("hide_recents", hideRecents)
        }
        app.setDeliveryReportsEnabled(reports)
        PrivateMessageNotifications.updatePrivacy(app) {
            app.getSharedPreferences("notification_privacy", 0).edit {
                putBoolean("silent", silent)
                putString("audience", audience.name)
                putStringSet("senders", hidden)
                (previous.hidden - hidden).forEach { remove("name:$it") }
            }
        }
    }
}
