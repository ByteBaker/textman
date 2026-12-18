package dev.bytebaker.folio.transport

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.organizer.arrivalNotice

/** Resolve the still-current provider row. An old action cannot copy a replaced or deleted code. */
internal fun Context.readOtpToCopy(intent: Intent): String? =
    readNotifiedSms(intent)?.let { arrivalNotice(it.address, it.body).otp }

internal fun copyOtp(context: Context, code: String) {
    val clip = ClipData.newPlainText("Verification code", code)
    clip.description.extras = PersistableBundle().apply {
        putBoolean("android.content.extra.IS_SENSITIVE", true)
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show()
}

class CopyOtpActivity : ComponentActivity() {
    private var copying = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || copying) return
        copying = true
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard.isKeyguardLocked) {
            finish()
            return
        }
        lifecycleScope.launch {
            val code = withContext(Dispatchers.IO) { runCatching { readOtpToCopy(intent) }.getOrNull() }
            if (code != null && hasWindowFocus() && !keyguard.isKeyguardLocked) copyOtp(this@CopyOtpActivity, code)
            finish()
        }
    }
}
