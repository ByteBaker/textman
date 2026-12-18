package dev.bytebaker.folio

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.text.InputFilter
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.util.Base64
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.bytebaker.folio.transport.PrivateMessageNotifications
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ArchivePin private constructor(val salt: ByteArray, val hash: ByteArray) {
    fun matches(pin: String): Boolean = salt.size == 16 && MessageDigest.isEqual(hashPin(pin, salt), hash)

    companion object {
        suspend fun create(pin: String): ArchivePin = withContext(Dispatchers.Default) {
            val salt = ByteArray(16).also(SecureRandom()::nextBytes)
            ArchivePin(salt, hashPin(pin, salt))
        }

        fun decode(salt: String, hash: String): ArchivePin =
            ArchivePin(Base64.decode(salt, Base64.NO_WRAP), Base64.decode(hash, Base64.NO_WRAP))

        private fun hashPin(pin: String, salt: ByteArray): ByteArray {
            val spec = PBEKeySpec(pin.toCharArray(), salt, 210_000, 256)
            return try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }
    }
}

internal class ArchiveLock(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("archive", Context.MODE_PRIVATE)
    var enabled by mutableStateOf(prefs.getBoolean("locked", false))
        private set

    var usesPin by mutableStateOf(prefs.contains("pin_hash"))
        private set

    fun update(value: Boolean, pin: ArchivePin? = null) {
        PrivateMessageNotifications.updateArchive(app) {
            prefs.edit {
                putBoolean("locked", value)
                remove("pin_retry")
                if (pin == null) remove("pin_hash").remove("pin_salt")
                else {
                    putString("pin_hash", Base64.encodeToString(pin.hash, Base64.NO_WRAP))
                    putString("pin_salt", Base64.encodeToString(pin.salt, Base64.NO_WRAP))
                }
            }
        }
        usesPin = pin != null
        enabled = value
    }

    suspend fun verifyPin(pin: String): String? = withContext(Dispatchers.Default) {
        synchronized(prefs) {
            val now = System.currentTimeMillis()
            if (now < prefs.getLong("pin_retry", 0L)) return@synchronized "Try again in a few seconds"
            val matches = try {
                ArchivePin.decode(prefs.getString("pin_salt", "").orEmpty(),
                    prefs.getString("pin_hash", "").orEmpty()).matches(pin)
            } catch (_: IllegalArgumentException) {
                false
            }
            if (matches) {
                prefs.edit { remove("pin_retry") }
                null
            } else {
                prefs.edit { putLong("pin_retry", now + 5_000L) }
                "Incorrect PIN"
            }
        }
    }

}

@Composable
internal fun ArchiveLockSetting(lock: ArchiveLock, onLock: () -> Unit) {
    var settingPin by remember { mutableStateOf(false) }
    var pendingPin by remember { mutableStateOf<ArchivePin?>(null) }
    fun cancelSetup() {
        settingPin = false
        pendingPin = null
    }
    val verifyOff = rememberArchiveOpener(lock) { lock.update(false) }
    val verifySystem = rememberArchiveCredential {
        lock.update(true)
        onLock()
    }
    SettingsToggle("Lock Archive", lock.enabled) { enable ->
        if (enable) settingPin = true else verifyOff()
    }
    if (settingPin) {
        val pending = pendingPin
        if (pending == null) ArchivePinDialog("Set Archive PIN", "Continue", onDismiss = ::cancelSetup,
            useSystem = { cancelSetup(); verifySystem() }, onSubmit = { pin ->
                pendingPin = ArchivePin.create(pin)
                null
            }, onAccepted = {})
        else ArchivePinDialog("Confirm Archive PIN", "Enable", onDismiss = ::cancelSetup,
            onSubmit = { pin ->
                if (withContext(Dispatchers.Default) { pending.matches(pin) }) null else "PINs don’t match"
            }, onAccepted = {
                lock.update(true, pending)
                cancelSetup()
                onLock()
            })
    }
}

@Composable
internal fun rememberArchiveOpener(lock: ArchiveLock, onOpen: () -> Unit): () -> Unit {
    val open by rememberUpdatedState(onOpen)
    val verify = rememberArchiveCredential { open() }
    var enterPin by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { enterPin = false }
    if (enterPin) ArchivePinDialog("Enter Archive PIN", "Unlock", onDismiss = { enterPin = false }, onSubmit = lock::verifyPin,
        onAccepted = {
            if (enterPin) {
                enterPin = false
                open()
            }
        })
    return { when {
        !lock.enabled -> open()
        lock.usesPin -> enterPin = true
        else -> verify()
    } }
}

@Composable
private fun ArchivePinDialog(title: String, action: String, onDismiss: () -> Unit,
    useSystem: (() -> Unit)? = null, onSubmit: suspend (String) -> String?, onAccepted: () -> Unit) {
    val context = LocalContext.current
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val submit by rememberUpdatedState(onSubmit)
    val accepted by rememberUpdatedState(onAccepted)
    val system by rememberUpdatedState(useSystem)
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { dismiss() }
    DisposableEffect(context, title) {
        val theme = if (dark) android.R.style.Theme_Material_Dialog_Alert
            else android.R.style.Theme_Material_Light_Dialog_Alert
        val builder = AlertDialog.Builder(context, theme)
        val viewContext = builder.context
        val margin = (24 * viewContext.resources.displayMetrics.density).toInt()
        val form = LinearLayout(viewContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margin, 0, margin, 0)
        }
        fun field(label: String) = EditText(viewContext).apply {
            tag = label
            hint = label
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(12))
            setSingleLine()
            transformationMethod = PasswordTransformationMethod.getInstance()
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
            form.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        val pin = field("PIN")
        val status = TextView(viewContext).apply {
            tag = "PIN status"
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
            form.addView(this)
        }
        builder.setTitle(title).setView(form).setNegativeButton("Cancel", null).setPositiveButton(action, null)
            .setOnDismissListener { dismiss() }
        if (useSystem != null) builder.setNeutralButton("Use screen lock", null)
        val dialog = builder.create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { system?.invoke() }
        button.setOnClickListener {
            val value = pin.text.toString()
            when {
                value.length < 4 || value.any { it !in '0'..'9' } -> status.text = "Enter 4 to 12 digits"
                else -> {
                    button.isEnabled = false
                    scope.launch(Dispatchers.Main.immediate) {
                        val error = submit(value)
                        if (!dialog.isShowing) return@launch
                        pin.text.clear()
                        if (error == null) accepted()
                        else {
                            status.text = error
                            button.isEnabled = true
                        }
                    }
                }
            }
        }
        onDispose {
            dialog.setOnDismissListener(null)
            dialog.dismiss()
        }
    }
}

@Composable
private fun rememberArchiveCredential(onVerified: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val keyguard = remember(context) { context.getSystemService(KeyguardManager::class.java) }
    val verified by rememberUpdatedState(onVerified)
    var pending by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val accepted = pending && result.resultCode == Activity.RESULT_OK && keyguard?.isDeviceSecure == true
        pending = false
        if (accepted) verified()
    }
    return launch@{
        if (pending) return@launch
        if (keyguard?.isDeviceSecure != true) {
            Toast.makeText(context, "Set a screen lock first", Toast.LENGTH_SHORT).show()
            return@launch
        }
        @Suppress("DEPRECATION") // Device credential confirmation also works on Android 9 and 10.
        val intent = keyguard.createConfirmDeviceCredentialIntent("Archive", null)
        if (intent != null) {
            pending = true
            try {
                launcher.launch(intent)
                return@launch
            } catch (_: ActivityNotFoundException) {
                pending = false
            } catch (_: SecurityException) {
                pending = false
            }
        }
        Toast.makeText(context, "Couldn’t open screen lock", Toast.LENGTH_SHORT).show()
    }
}
