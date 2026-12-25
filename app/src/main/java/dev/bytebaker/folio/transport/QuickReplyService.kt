package dev.bytebaker.folio.transport

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.telephony.TelephonyManager
import dev.bytebaker.folio.MessagingActions
import dev.bytebaker.folio.R
import dev.bytebaker.folio.holdsSmsRole
import kotlinx.coroutines.flow.update

private const val DRAFT_CHANNEL = "review_sms_draft"
internal const val COMPOSER_NOTICE = 1

internal fun Context.saveCallReply(intent: Intent, store: SmsOutbox): ComposeEntry? {
    if (intent.action != TelephonyManager.ACTION_RESPOND_VIA_MESSAGE || !holdsSmsRole()) return null
    val uri = intent.data ?: return null
    val recipient = uri.schemeSpecificPart.orEmpty()
    val body = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
    if (uri.scheme !in setOf("sms", "smsto", "mms", "mmsto") || !MessagingActions.canReply(recipient) ||
        body.isBlank() || !intent.getStringExtra(Intent.EXTRA_SUBJECT).isNullOrBlank()) return null
    return store.newDraft(recipient, body, -1)
}

internal fun notifyCallDraft(context: Context, id: String) = notifyComposer(context, id,
    NotificationChannel(DRAFT_CHANNEL, "SMS drafts", NotificationManager.IMPORTANCE_DEFAULT)
        .apply { lockscreenVisibility = Notification.VISIBILITY_SECRET },
    "SMS draft saved", context.getString(R.string.draft_saved_action, context.getString(R.string.app_name)),
    Notification.VISIBILITY_SECRET)

internal fun composerIntent(context: Context, id: String): Intent = Intent(context, SmsComposeActivity::class.java)
    .setData(Uri.Builder().scheme("folio-draft").authority(id).build()).putExtra(EXTRA_DRAFT_ID, id)

/** Opens one stored attempt in the composer. Keep message text and recipients out of the notice. */
internal fun notifyComposer(context: Context, id: String, channel: NotificationChannel, title: String, text: String, visibility: Int) {
    if (Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    val manager = context.getSystemService(NotificationManager::class.java)
    if (!manager.areNotificationsEnabled()) return
    manager.createNotificationChannel(channel)
    val notification = textManNotification(context, channel.id)
        .setContentTitle(title)
        .setContentText(text)
        .setVisibility(visibility).setAutoCancel(true).setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(context, 0, composerIntent(context, id), PendingIntent.FLAG_IMMUTABLE)).build()
    manager.notify(id, COMPOSER_NOTICE, notification)
}

internal fun cancelComposerNotice(context: Context, id: String) =
    context.getSystemService(NotificationManager::class.java).cancel(id, COMPOSER_NOTICE)

/** Android protects this service with the signature-level quick reply permission. */
class QuickReplyService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        transportIo.execute {
            try {
                if (intent != null) {
                    SmsOutbox(this).use { store ->
                        saveCallReply(intent, store)?.let {
                            statusRevision.update { revision -> revision + 1 }
                            notifyCallDraft(this, it.id)
                        }
                    }
                }
            } finally {
                stopSelfResult(startId)
            }
        }
        return START_NOT_STICKY
    }
}
