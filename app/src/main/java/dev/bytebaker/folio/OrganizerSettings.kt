package dev.bytebaker.folio

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class SettingsPage(val title: String) {
    ROOT("Settings"),
    PERMISSIONS("Permissions"),
    PRIVACY("Privacy"),
    PREVIEW_SENDERS("Hidden senders"),
    BACKUP("Backup & restore"),
    BLOCKLIST("Blocklist"),
    INBOX_CLEANUP("Inbox Cleanup"),
    OTP_REVIEW("Clean up OTPs"),
    BUSINESS_REVIEW("Clean up other texts"),
    THEME("Theme"),
}

@Composable
internal fun OrganizerSettings(page: SettingsPage, store: AppearanceStore, model: InboxModel, openFile: () -> Unit,
    onPage: (SettingsPage?) -> Unit) {
    fun back() = onPage(when (page) {
        SettingsPage.ROOT -> null
        SettingsPage.PREVIEW_SENDERS -> SettingsPage.PRIVACY
        else -> SettingsPage.ROOT
    })
    BackHandler(onBack = ::back)
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Text(page.title, fontSize = 22.sp)
    }
    when (page) {
        SettingsPage.BACKUP -> BackupSettings(model, openFile, onClose = { onPage(null) })
        SettingsPage.BLOCKLIST -> BlocklistScreen(model)
        SettingsPage.PREVIEW_SENDERS -> PreviewSenderSettings()
        else -> Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            when (page) {
                SettingsPage.ROOT -> for (section in listOf(SettingsPage.PERMISSIONS, SettingsPage.PRIVACY, SettingsPage.BACKUP,
                    SettingsPage.BLOCKLIST, SettingsPage.INBOX_CLEANUP, SettingsPage.THEME)) {
                    SettingsLink(section.title) { onPage(section) }
                }
                SettingsPage.INBOX_CLEANUP -> {
                    val available = model.source == InboxSource.PHONE
                    OtpCleanupSettings(canReview = available, onReview = { onPage(SettingsPage.OTP_REVIEW) })
                    SettingsLink(SettingsPage.BUSINESS_REVIEW.title, enabled = available) { onPage(SettingsPage.BUSINESS_REVIEW) }
                }
                SettingsPage.PERMISSIONS -> PermissionsSettings(model)
                SettingsPage.PRIVACY -> {
                    val activity = LocalActivity.current
                    if (activity != null) SettingsToggle("Hide in Recents", store.hideRecents) { store.hideInRecents(activity, it) }
                    NotificationPrivacySettings { onPage(SettingsPage.PREVIEW_SENDERS) }
                    ArchiveLockSetting(model.archiveLock, model::closeArchive)
                }
                else -> Unit
            }
        }
    }
}

@Composable
internal fun SettingsLink(label: String, enabled: Boolean = true, action: () -> Unit) {
    ListItem(headlineContent = { Text(label, color = if (enabled) MaterialTheme.colorScheme.onSurface
        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)) },
        modifier = Modifier.clickable(enabled = enabled, role = Role.Button, onClick = action))
}

@Composable
internal fun SettingsToggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change)
        .padding(horizontal = 16.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}
