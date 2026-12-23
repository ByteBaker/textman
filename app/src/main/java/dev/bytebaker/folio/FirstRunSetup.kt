package dev.bytebaker.folio

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.core.content.edit

internal enum class SetupStep(val title: String) {
    APPEARANCE("Appearance"),
    PERMISSIONS("Permissions"),
    PRIVACY("Privacy"),
    CLEANUP("OTP cleanup"),
    SENDING("Sending"),
    TOOLS("Backup and inbox tools"),
}

internal class FirstRunSetup(context: Context) {
    private val prefs = context.getSharedPreferences("first_run_setup", Context.MODE_PRIVATE)
    private val saved = prefs.getString("step", null)
    var step by mutableStateOf(
        if (saved == null && context.firstPackageInstall()) SetupStep.APPEARANCE
        else SetupStep.entries.firstOrNull { it.name == saved },
    )
        private set

    init {
        if (saved == null) saveStep(step)
    }

    fun begin() = saveStep(SetupStep.APPEARANCE)

    fun back() {
        step?.ordinal?.takeIf { it > 0 }?.let { saveStep(SetupStep.entries[it - 1]) }
    }

    fun next() {
        step?.ordinal?.let { saveStep(SetupStep.entries.getOrNull(it + 1)) }
    }

    fun finish() = saveStep(null)

    private fun saveStep(value: SetupStep?) {
        step = value
        prefs.edit { putString("step", value?.name ?: "COMPLETE") }
    }
}

@Suppress("DEPRECATION")
private fun Context.firstPackageInstall(): Boolean {
    val info = packageManager.getPackageInfo(packageName, 0)
    return info.firstInstallTime > 0 && info.firstInstallTime == info.lastUpdateTime
}

@Composable
internal fun FirstRunSetupScreen(setup: FirstRunSetup, store: AppearanceStore, model: InboxModel,
    onPage: (SettingsPage) -> Unit) {
    val step = setup.step ?: return
    val pinPreview = LocalWindowInfo.current.containerSize.height >= with(LocalDensity.current) { 600.dp.roundToPx() }
    BackHandler(step != SetupStep.APPEARANCE, onBack = setup::back)
    Column(Modifier.fillMaxSize()) {
        Text("Set up TextMan", Modifier.padding(start = 20.dp, top = 16.dp, end = 20.dp),
            style = MaterialTheme.typography.headlineSmall)
        LinearProgressIndicator(
            progress = { (step.ordinal + 1f) / SetupStep.entries.size },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
        )
        Text(step.title, Modifier.padding(start = 20.dp, end = 20.dp, bottom = 6.dp),
            style = MaterialTheme.typography.titleLarge)
        if (step == SetupStep.APPEARANCE && pinPreview) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) { AppearancePreview() }
        }
        key(step) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                when (step) {
                    SetupStep.APPEARANCE -> Column(Modifier.padding(horizontal = 20.dp)) {
                        AppearanceControls(store, showPreview = !pinPreview)
                    }
                    SetupStep.PERMISSIONS -> PermissionsSettings(model)
                    SetupStep.PRIVACY -> PrivacyControls(store, model, showPreview = true) {
                        onPage(SettingsPage.PREVIEW_SENDERS)
                    }
                    SetupStep.CLEANUP -> OtpAutoDeleteSetting()
                    SetupStep.SENDING -> DeliveryReportsSetting(showPreview = true)
                    SetupStep.TOOLS -> {
                        for (page in listOf(SettingsPage.BACKUP, SettingsPage.BLOCKLIST, SettingsPage.INBOX_CLEANUP)) {
                            SettingsLink(page.title) { onPage(page) }
                        }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (step != SetupStep.APPEARANCE) TextButton(onClick = setup::back) { Text("Back") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = setup::finish) { Text("Skip setup") }
            Button(onClick = setup::next) { Text(if (step == SetupStep.TOOLS) "Done" else "Next") }
        }
    }
}
