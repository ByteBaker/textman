package dev.bytebaker.folio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun OtpCleanupSettings(canReview: Boolean, onReview: () -> Unit) {
    ListItem(headlineContent = { Text("Clean up OTPs") },
        modifier = Modifier.clickable(enabled = canReview, role = Role.Button, onClick = onReview))
    OtpAutoDeleteSetting()
}

@Composable
internal fun OtpAutoDeleteSetting() {
    val app = LocalContext.current.applicationContext
    val schedule = remember(app) { OtpCleanupSchedule(app) }
    val scope = rememberCoroutineScope()
    var current by remember(schedule) { mutableStateOf(schedule.expiry) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    ListItem(headlineContent = { Text("Auto-delete OTP-only texts") }, supportingContent = {
        Text(current.retention.label + if (current.newOnly) " · New OTPs only" else "")
    }, modifier = Modifier.clickable(role = Role.Button, enabled = !saving) {
        failed = false
        choosing = true
    })
    if (failed) Text("Couldn’t save the cleanup setting", Modifier.padding(horizontal = 16.dp))
    if (choosing) OtpExpiryDialog(current, onDismiss = { choosing = false }) { retention, newOnly ->
        choosing = false
        saving = true
        scope.launch {
            failed = !withContext(Dispatchers.IO) { schedule.setRetention(retention, newOnly) }
            current = schedule.expiry
            saving = false
        }
    }
}

@Composable
private fun OtpExpiryDialog(current: OtpExpiry, onDismiss: () -> Unit, onSave: (OtpRetention, Boolean) -> Unit) {
    var retention by rememberSaveable { mutableStateOf(current.retention) }
    var newOnly by rememberSaveable { mutableStateOf(current.newOnly) }
    val active = retention != OtpRetention.OFF
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("OTP expiry", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Column(Modifier.selectableGroup()) {
                    for (value in OtpRetention.entries) {
                        val selected = value == retention
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected, role = Role.RadioButton, onClick = { retention = value }),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected, onClick = null)
                            Text(value.label, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                ProvideTextStyle(MaterialTheme.typography.bodyLarge) {
                    SettingsToggle("New OTPs only", active && newOnly, enabled = active, horizontalPadding = 0.dp) {
                        newOnly = it
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = {
            Button(onClick = { onSave(retention, active && newOnly) },
                enabled = retention != current.retention || (active && newOnly != current.newOnly)) { Text("Save") }
        },
    )
}
