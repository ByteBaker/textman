package dev.bytebaker.folio.transport

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import dev.bytebaker.folio.MainActivity
import dev.bytebaker.folio.NotificationPrivacy
import dev.bytebaker.folio.R
import dev.bytebaker.folio.businessSenderName
import dev.bytebaker.folio.isBlockedSender
import dev.bytebaker.folio.isLockedArchiveSender
import dev.bytebaker.folio.knownBusinessSenderName
import dev.bytebaker.folio.smsSenderName
import uniffi.organizer.DeliveryPreview
import uniffi.organizer.TicketKind
import uniffi.organizer.TicketPreview
import uniffi.organizer.TransactionKind
import uniffi.organizer.TransactionPreview

internal data class OtpArrival(val sms: SmsArrival, val code: String, val delivery: DeliveryPreview? = null)

internal object PrivateMessageNotifications {
    internal const val CHANNEL = "received_messages"
    internal const val OTP_CHANNEL = "verification_codes"
    internal const val ID = 610
    internal const val OTP_ID = 611
    private const val MESSAGE_KEY = "message_key"
    private val postedKeys = mutableMapOf<Int, String?>()

    private data class Summary(
        val title: String,
        val text: String,
        val publicTitle: String = "New message",
        val courierPhone: String? = null,
    )

    fun post(context: Context, otp: OtpArrival? = null, sms: SmsArrival? = otp?.sms,
        transaction: TransactionPreview? = null, ticket: TicketPreview? = null, delivery: DeliveryPreview? = otp?.delivery) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val privacy = NotificationPrivacy(context)
        if (!manager.areNotificationsEnabled() || privacy.silent) return
        // Contacts lookups can block. Recheck filing under the publication lock afterward.
        val sender = sms?.address?.let { address ->
            if (context.isBlockedSender(address) || context.isLockedArchiveSender(address)) address
            else context.smsSenderName(address)
        }
        synchronized(this) {
            if (privacy.silent || (sms != null && context.isBlockedSender(sms.address))) return
            val visibleSms = sms?.takeUnless { context.isLockedArchiveSender(it.address) }
            val hidePreview = visibleSms != null && privacy.hidePreview(visibleSms.address)
            val visibleOtp = otp?.takeIf { visibleSms != null && !hidePreview }
            val id = if (visibleOtp == null) ID else OTP_ID
            val key = visibleSms?.notificationKey()?.toString()
            val summary = if (visibleSms != null && !hidePreview) {
                delivery?.summary(visibleSms.address, sender.takeIf { visibleOtp != null }) ?: ticket?.summary() ?: transaction?.let {
                    Summary(it.compactTitle(), it.compactDetails(businessSenderName(visibleSms.address) ?: sender))
                }
            } else null
            manager.notify(id, buildNotice(context, manager, sms, visibleSms, visibleOtp, sender, key, hidePreview, summary))
            postedKeys[id] = key
        }
    }

    private fun buildNotice(context: Context, manager: NotificationManager, sms: SmsArrival?, visibleSms: SmsArrival?,
        visibleOtp: OtpArrival?, sender: String?, key: String?, hidePreview: Boolean, summary: Summary?): Notification {
        val channel = notificationChannel(manager, otp = visibleOtp != null)
        val openInbox = PendingIntent.getActivity(context, ID, Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val lockScreenNotice = Notification.Builder(context, channel)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(summary?.publicTitle ?: "New message")
            .build()
        val notice = Notification.Builder(context, channel)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("New message")
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(openInbox)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(lockScreenNotice)
        if (key != null) notice.addExtras(Bundle().apply { putString(MESSAGE_KEY, key) })
        sms?.let { notice.setWhen(it.received) }
        if (visibleOtp == null) {
            if (visibleSms != null) {
                val body = if (hidePreview) "Open inbox to see" else visibleSms.body
                val read = PendingIntent.getBroadcast(context, ID,
                    smsNoticeIntent(context, visibleSms, MarkNotifiedSmsReadReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
                val delete = PendingIntent.getActivity(context, ID,
                    smsNoticeIntent(context, visibleSms, DeleteNotifiedSmsActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                val title = if (hidePreview) "Message from $sender" else sender
                val style = Notification.BigTextStyle().bigText(body)
                if (summary != null) style.setBigContentTitle(title)
                notice.setContentTitle(summary?.title ?: title)
                    .setContentText(summary?.text ?: body.take(512))
                    .setStyle(style)
                    .addAction(action("Mark as read", read))
                    .addAction(action("Delete", delete))
            }
        } else {
            val copy = PendingIntent.getActivity(context, OTP_ID,
                smsNoticeIntent(context, visibleOtp.sms, CopyOtpActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val delete = PendingIntent.getBroadcast(context, OTP_ID,
                smsNoticeIntent(context, visibleOtp.sms, DeleteNotifiedOtpReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
            val card = RemoteViews(context.packageName, R.layout.notification_otp).apply {
                setTextViewText(R.id.otp_notification_sender, sender)
                setOnClickPendingIntent(R.id.otp_notification_copy, copy)
                setOnClickPendingIntent(R.id.otp_notification_delete, delete)
            }
            val compact = RemoteViews(card).apply {
                if (summary != null) setTextViewText(R.id.otp_notification_sender, summary.title)
                setTextViewText(R.id.otp_notification_code, visibleOtp.code)
                visibleOtp.delivery?.let { delivery ->
                    (delivery.item ?: delivery.phone)?.let { detail ->
                        setTextViewText(R.id.otp_notification_delivery_detail, detail)
                        setViewVisibility(R.id.otp_notification_delivery_detail, View.VISIBLE)
                    }
                }
            }
            val expanded = RemoteViews(card).apply {
                setViewVisibility(R.id.otp_notification_code, View.GONE)
                setTextViewText(R.id.otp_notification_message, visibleOtp.sms.body)
                setViewVisibility(R.id.otp_notification_message, View.VISIBLE)
            }
            notice.setContentTitle(summary?.title ?: sender)
                .setCustomContentView(compact)
                .setCustomBigContentView(expanded)
                .setCustomHeadsUpContentView(compact)
                .setStyle(Notification.DecoratedCustomViewStyle())
                .setTimeoutAfter(5 * 60_000L)
        }
        summary?.courierPhone?.let { phone ->
            val dial = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null))
            val call = PendingIntent.getActivity(context, ID, dial, PendingIntent.FLAG_IMMUTABLE)
            notice.addAction(action("Call courier", call))
        }
        return notice.build()
    }

    private fun DeliveryPreview.summary(address: String, fallbackSender: String?): Summary {
        val status = if (outForDelivery) "Out for delivery" else "Delivery code"
        val provider = merchant ?: knownBusinessSenderName(address) ?: courier ?: fallbackSender
        val title = listOfNotNull(status, provider).joinToString(" · ")
        val details = listOfNotNull(
            item ?: "Expected today".takeIf { outForDelivery },
            courier?.takeUnless { it.equals(provider, ignoreCase = true) }?.let { "via $it" },
            phone?.let { "Courier $it" },
        ).joinToString(" · ")
        val publicTitle = if (outForDelivery) status else "Delivery update"
        return Summary(title, details, publicTitle, phone)
    }

    private fun TransactionPreview.compactTitle() = when (kind) {
        TransactionKind.DEBIT -> "$amount debited"
        TransactionKind.CREDIT -> "$amount credited"
        TransactionKind.REFUND -> "$amount refunded"
        TransactionKind.PAYMENT -> "$amount · Payment confirmed"
        TransactionKind.FAILED -> "$amount · Payment failed"
        TransactionKind.BILL_DUE -> dueDate?.let { "$amount due · $it" } ?: "$amount due"
    }

    private fun TransactionPreview.compactDetails(sender: String?) = listOfNotNull(
        sender, balance?.let { "Bal $it" }, accountEnding?.let { "••$it" }, minimumDue?.let { "Min $it" },
    ).joinToString(" · ")

    private fun TicketPreview.summary(): Summary {
        val label = when (kind) {
            TicketKind.BOOKED -> "Ticket booked"
            TicketKind.WAITLISTED -> "Ticket waitlisted"
            TicketKind.RAC -> "RAC ticket"
            TicketKind.CHART_PREPARED -> "Train chart prepared"
            TicketKind.STATUS_UPDATE -> "Ticket status update"
            TicketKind.CANCELLED -> "Ticket cancelled"
            TicketKind.PARTLY_CANCELLED -> "Ticket partly cancelled"
            TicketKind.TRAIN_CANCELLED -> "Train cancelled"
        }
        val refundLabel = if (noRefund) "No refund" else refund?.let { "Refund $it" }
        val heading = listOfNotNull(label, refundLabel ?: route).joinToString(" · ")
        val trainLabel = train?.let { "Train $it" }
        val pnrLabel = "PNR $pnr"
        val details = when (kind) {
            TicketKind.CANCELLED, TicketKind.PARTLY_CANCELLED, TicketKind.TRAIN_CANCELLED ->
                listOfNotNull(pnrLabel, trainLabel)
            else -> {
                val schedule = listOfNotNull(date, departure).joinToString(" ").takeIf(String::isNotEmpty)
                listOfNotNull(schedule, boarding?.let { "Board $it" }, trainLabel, seat, pnrLabel)
            }
        }
        return Summary(heading, details.joinToString(" · "), label)
    }

    private fun notificationChannel(manager: NotificationManager, otp: Boolean): String {
        val id = if (otp) OTP_CHANNEL else CHANNEL
        if (manager.getNotificationChannel(id) != null) return id
        val previous = if (otp) manager.getNotificationChannel(CHANNEL) else null
        // OTPs used the shared SMS channel before they had a category of their own.
        val importance = when {
            !otp -> NotificationManager.IMPORTANCE_DEFAULT
            previous != null && (previous.importance < NotificationManager.IMPORTANCE_DEFAULT ||
                (Build.VERSION.SDK_INT >= 29 && previous.hasUserSetImportance())) -> previous.importance
            else -> NotificationManager.IMPORTANCE_HIGH
        }
        manager.createNotificationChannel(NotificationChannel(id, if (otp) "OTP alerts" else "Incoming messages", importance).apply {
            if (previous != null) {
                setSound(previous.sound, previous.audioAttributes)
                vibrationPattern = previous.vibrationPattern
                enableVibration(previous.shouldVibrate())
            }
        })
        return id
    }

    private fun action(label: String, intent: PendingIntent): Notification.Action =
        Notification.Action.Builder(null, label, intent).apply {
            if (Build.VERSION.SDK_INT >= 31) setAuthenticationRequired(true)
        }.build()

    @Synchronized
    fun dismiss(context: Context, sms: SmsArrival) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val key = sms.notificationKey().toString()
        // Android may still be publishing a notify() call. Consult the latest local key first.
        if (ID !in postedKeys || OTP_ID !in postedKeys) {
            for (shown in manager.activeNotifications) {
                if ((shown.id == ID || shown.id == OTP_ID) && shown.id !in postedKeys) {
                    postedKeys[shown.id] = shown.notification.extras.getString(MESSAGE_KEY)
                }
            }
        }
        for (id in listOf(ID, OTP_ID)) {
            if (postedKeys[id] != key) continue
            manager.cancel(id)
            postedKeys[id] = null
        }
    }

    @Synchronized
    fun updateArchive(context: Context, save: () -> Unit) {
        save()
        if (context.getSharedPreferences("archive", Context.MODE_PRIVATE).getBoolean("locked", false)) clear(context)
    }

    @Synchronized
    fun updatePrivacy(context: Context, save: () -> Unit) {
        save()
        clear(context)
    }

    @Synchronized
    fun clear(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(ID)
        manager.cancel(OTP_ID)
        postedKeys[ID] = null
        postedKeys[OTP_ID] = null
    }
}
