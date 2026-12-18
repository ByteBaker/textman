package dev.bytebaker.folio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun OtpCleanupSettings(canReview: Boolean, onReview: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val schedule = remember(app) { OtpCleanupSchedule(app) }
    val scope = rememberCoroutineScope()
    var current by remember(schedule) { mutableStateOf(schedule.retention) }
    var choosing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    ListItem(headlineContent = { Text("Clean up OTPs") },
        modifier = Modifier.clickable(enabled = canReview, role = Role.Button, onClick = onReview))
    ListItem(headlineContent = { Text("Auto-delete OTP-only texts") }, supportingContent = { Text(current.label) },
        modifier = Modifier.clickable(role = Role.Button, enabled = !saving) { failed = false; choosing = true })
    if (failed) Text("Couldn’t save the cleanup setting", Modifier.padding(horizontal = 16.dp))
    if (choosing) AlertDialog(onDismissRequest = { choosing = false },
        title = { Text("Auto-delete OTP-only texts") }, text = {
            Column {
                for (value in OtpRetention.entries) {
                    ListItem(headlineContent = { Text(value.label) },
                        leadingContent = { RadioButton(selected = value == current, onClick = null) },
                        modifier = Modifier.clickable(role = Role.RadioButton) {
                            choosing = false
                            saving = true
                            scope.launch {
                                failed = !withContext(Dispatchers.IO) { schedule.setRetention(value) }
                                current = schedule.retention
                                saving = false
                            }
                        })
                }
            }
        }, confirmButton = { TextButton(onClick = { choosing = false }) { Text("Cancel") } })
}
