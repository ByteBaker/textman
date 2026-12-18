package dev.bytebaker.folio

import android.app.Activity
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import dev.bytebaker.folio.transport.SmsComposeActivity

internal fun Context.holdsSmsRole(): Boolean = if (Build.VERSION.SDK_INT >= 29) {
    getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_SMS) == true
} else Telephony.Sms.getDefaultSmsPackage(this) == packageName

internal data class SentSmsResult(val address: String, val started: Long, val bodySha256: String, val providerId: Long?)

internal object MessagingActions {
    fun sentIntent(result: SentSmsResult): Intent = Intent().apply {
        putExtra("address", result.address)
        putExtra("started", result.started)
        putExtra("bodySha256", result.bodySha256)
        result.providerId?.let { putExtra("providerId", it) }
    }

    fun readSentResult(data: Intent?): SentSmsResult? {
        val address = data?.getStringExtra("address") ?: return null
        val time = data.getLongExtra("started", 0L)
        val hash = data.getStringExtra("bodySha256") ?: return null
        if (!canReply(address) || time <= 0L || !Regex("[0-9a-f]{64}").matches(hash)) return null
        return SentSmsResult(address, time, hash, data.getLongExtra("providerId", -1L).takeIf { it > 0 })
    }

    private val number = Regex("""\+?[0-9() -]+""")

    fun canReply(address: String): Boolean {
        val value = address.trim()
        return number.matches(value) && value.count { it in '0'..'9' } in 1..20
    }

    fun compose(context: Context, address: String? = null, body: String? = null): Boolean {
        if (address != null && !canReply(address)) return false
        val recipient = address?.trim()?.filter { it == '+' || it in '0'..'9' }.orEmpty()
        val intent = Intent(context, SmsComposeActivity::class.java)
            .setData(Uri.parse("smsto:" + Uri.encode(recipient)))
        if (!body.isNullOrEmpty()) intent.putExtra("sms_body", body)
        var host = context
        while (host is ContextWrapper && host !is Activity) host = host.baseContext
        if (host !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            if (host is MainActivity) host.openMessageEditor(intent) else context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
