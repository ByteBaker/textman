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
import android.text.format.DateFormat
import android.view.View
import android.widget.RemoteViews
import dev.bytebaker.folio.MainActivity
import dev.bytebaker.folio.NotificationPrivacy
import dev.bytebaker.folio.R
import dev.bytebaker.folio.businessSenderName
import dev.bytebaker.folio.dialCountry
import dev.bytebaker.folio.isBlockedSender
import dev.bytebaker.folio.isLockedArchiveSender
import dev.bytebaker.folio.knownBusinessSenderName
import dev.bytebaker.folio.senderKey
import dev.bytebaker.folio.smsBodySha256
import dev.bytebaker.folio.smsSenderName
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.MonthDay
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import uniffi.organizer.CallEvent
import uniffi.organizer.CallPreview
import uniffi.organizer.DeliveryPreview
import uniffi.organizer.TicketKind
import uniffi.organizer.TicketPreview
import uniffi.organizer.TransactionKind
import uniffi.organizer.TransactionPreview

internal data class OtpArrival(val sms: SmsArrival, val code: String, val delivery: DeliveryPreview? = null)

internal fun textManNotification(context: Context, channel: String): Notification.Builder =
    Notification.Builder(context, channel)
        .setSmallIcon(R.drawable.textman_notification)
        .setColor(context.getColor(R.color.textman_icon_foreground))

internal object PrivateMessageNotifications {
    internal const val CHANNEL = "received_messages"
    internal const val OTP_CHANNEL = "verification_codes"
    internal const val ID = 610
    internal const val OTP_ID = 611
    private const val MESSAGE_KEY = "message_key"
    private const val TAG_PREFIX = "sms:"
    private data class Slot(val tag: String?, val id: Int)
    private val recentPosts = LinkedHashMap<Slot, String?>()

    // A forwarded ticket must not replace the railway's own alert for the same PNR.
    internal fun senderTag(context: Context, address: String, pnr: String? = null): String {
        val sender = address.senderKey(context.dialCountry())
        return TAG_PREFIX + smsBodySha256(if (pnr == null) sender else "pnr:$pnr:$sender")
    }

    private data class Summary(
        val title: String,
        val text: String,
        val publicTitle: String = "New message",
        val dialNumber: String? = null,
        val dialLabel: String = "Call",
    )

    fun post(context: Context, otp: OtpArrival? = null, sms: SmsArrival? = otp?.sms,
        transaction: TransactionPreview? = null, ticket: TicketPreview? = null, delivery: DeliveryPreview? = otp?.delivery,
        call: CallPreview? = null) {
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
        fun hideCaller(caller: String) = privacy.hidePreview(caller) || context.isBlockedSender(caller) ||
            context.isLockedArchiveSender(caller)
        val callerName = call?.takeIf { it.direct }?.caller?.takeUnless(::hideCaller)?.let { caller ->
            if (caller == sms?.address) sender else context.smsSenderName(caller)
        }
        synchronized(this) {
            if (privacy.silent || (sms != null && context.isBlockedSender(sms.address))) return
            val visibleSms = sms?.takeUnless { context.isLockedArchiveSender(it.address) }
            val hidePreview = visibleSms != null && (privacy.hidePreview(visibleSms.address) ||
                call?.caller?.let(::hideCaller) == true)
            val visibleOtp = otp?.takeIf { visibleSms != null && !hidePreview }
            val pnr = ticket?.pnr?.takeIf { visibleSms != null && !hidePreview }
            val slot = Slot(sms?.let { senderTag(context, it.address, pnr) }, if (visibleOtp == null) ID else OTP_ID)
            val key = visibleSms?.notificationKey()?.toString()
            val summary = if (visibleSms != null && !hidePreview) {
                delivery?.summary(visibleSms.address, sender.takeIf { visibleOtp != null }) ?: ticket?.summary() ?: transaction?.let {
                    Summary(it.compactTitle(), it.compactDetails(businessSenderName(visibleSms.address) ?: sender))
                } ?: call?.summary(context, visibleSms.received, callerName ?: call.caller)
            } else null
            manager.notify(slot.tag, slot.id, buildNotice(context, manager, sms, visibleSms, visibleOtp, sender, key, hidePreview, summary))
            rememberPost(slot, key)
        }
    }

    private fun buildNotice(context: Context, manager: NotificationManager, sms: SmsArrival?, visibleSms: SmsArrival?,
        visibleOtp: OtpArrival?, sender: String?, key: String?, hidePreview: Boolean, summary: Summary?): Notification {
        val channel = notificationChannel(manager, otp = visibleOtp != null)
        val openIntent = if (visibleSms == null) Intent(context, MainActivity::class.java)
            else Intent().setClassName(context, noticeInboxComponent(context)).setData(visibleSms.notificationKey())
        val openInbox = PendingIntent.getActivity(context, ID,
            openIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val lockScreenNotice = textManNotification(context, channel)
            .setContentTitle(summary?.publicTitle ?: "New message")
            .build()
        val notice = textManNotification(context, channel)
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
                val delete = deleteNoticeIntent(context, visibleSms)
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
            val delete = deleteNoticeIntent(context, visibleOtp.sms)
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
        summary?.dialNumber?.let { phone ->
            val dial = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null))
            val call = PendingIntent.getActivity(context, ID, dial, PendingIntent.FLAG_IMMUTABLE)
            notice.addAction(action(summary.dialLabel, call))
        }
        return notice.build()
    }

    private fun CallPreview.summary(context: Context, received: Long, name: String): Summary? =
        when (val status = event) {
            CallEvent.Available -> Summary(name, "Available to take calls now", "Call alert", caller.takeIf { direct })
            is CallEvent.Missed -> status.notificationTime(context, received)?.let { time ->
                Summary("$name tried to call you", time, "Missed call")
            }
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
        return Summary(title, details, publicTitle, phone, "Call courier")
    }

    private fun TransactionPreview.compactTitle() = when (val event = kind) {
        TransactionKind.Debit -> "$amount debited"
        TransactionKind.Credit -> "$amount credited"
        is TransactionKind.Transfer -> "$amount · ${event.method ?: "Transfer"} successful"
        TransactionKind.Refund -> "$amount refunded"
        TransactionKind.Payment -> "$amount · Payment confirmed"
        TransactionKind.Failed -> "$amount · Payment failed"
        TransactionKind.BillDue -> dueDate?.let { "$amount due · $it" } ?: "$amount due"
    }

    private fun TransactionPreview.compactDetails(sender: String?) = listOfNotNull(
        sender, balance?.let { "Bal $it" }, accountEnding?.let { "••$it" }, minimumDue?.let { "Min $it" },
    ).joinToString(" · ")

    private fun TicketPreview.summary(): Summary {
        val label = when (kind) {
            TicketKind.BOOKED -> "Ticket booked"
            TicketKind.WAITLISTED -> "Ticket waitlisted"
            TicketKind.WAITLIST_REFUND -> "Ticket not confirmed"
            TicketKind.RAC -> "RAC ticket"
            TicketKind.CHART_PREPARED -> "Chart ready"
            TicketKind.STATUS_UPDATE -> "Ticket status update"
            TicketKind.CANCELLED -> "Ticket cancelled"
            TicketKind.PARTLY_CANCELLED -> "Ticket partly cancelled"
            TicketKind.TRAIN_CANCELLED -> "Train cancelled"
        }
        val seats = passengers.takeIf { it.isNotEmpty() }?.let {
            it.take(2).joinToString(", ") + if (it.size > 2) " +${it.size - 2}" else ""
        }
        val refundLabel = if (noRefund) "No refund" else refund?.let { "Refund $it" }
        val trainLabel = train?.let { "Train $it" }
        val pnrLabel = "PNR $pnr"
        val board = boarding?.let { "Board $it" }
        val schedule = listOfNotNull(date, departure).takeIf { it.isNotEmpty() }
        val (highlight, details) = when (kind) {
            TicketKind.CANCELLED, TicketKind.PARTLY_CANCELLED, TicketKind.TRAIN_CANCELLED ->
                (refundLabel ?: route) to listOfNotNull(pnrLabel, trainLabel)
            TicketKind.BOOKED -> route to listOfNotNull(schedule?.joinToString(" "), board, trainLabel, seats, pnrLabel)
            TicketKind.CHART_PREPARED -> route to listOfNotNull(schedule?.joinToString(", "), trainLabel)
            TicketKind.WAITLIST_REFUND -> "Refund processed" to listOfNotNull(route, trainLabel, date, pnrLabel)
            else -> (refundLabel ?: seats) to listOfNotNull(departure, board, route, trainLabel, date, pnrLabel)
        }
        val heading = listOfNotNull(label, highlight).joinToString(" · ")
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
        for ((slot, shown) in messageSlots(manager)) {
            if (shown != key) continue
            manager.cancel(slot.tag, slot.id)
            rememberPost(slot, null)
        }
    }

    @Synchronized
    fun activeMessages(context: Context): List<Uri> {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return emptyList()
        return messageSlots(manager).values.mapNotNull { it?.let(Uri::parse) }.distinct()
    }

    fun activeMessageIds(context: Context): Set<Long> = runCatching {
        activeMessages(context).mapNotNullTo(HashSet()) { it.pathSegments.firstOrNull()?.toLongOrNull() }
    }.getOrDefault(emptySet())

    private fun messageSlots(manager: NotificationManager): Map<Slot, String?> = buildMap {
        for (shown in manager.activeNotifications) {
            if (shown.id !in listOf(ID, OTP_ID) || (shown.tag != null && !shown.tag.startsWith(TAG_PREFIX))) continue
            put(Slot(shown.tag, shown.id), shown.notification.extras.getString(MESSAGE_KEY))
        }
        // The latest local command wins while Android is still processing a notify or cancel.
        putAll(recentPosts)
    }

    private fun rememberPost(slot: Slot, key: String?) {
        recentPosts.remove(slot)
        recentPosts[slot] = key
        if (recentPosts.size > 64) recentPosts.remove(recentPosts.keys.first())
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
        for (slot in messageSlots(manager).keys) {
            manager.cancel(slot.tag, slot.id)
            rememberPost(slot, null)
        }
    }
}

internal fun CallEvent.Missed.notificationTime(context: Context, received: Long, today: LocalDate = LocalDate.now()): String? {
    val event = MonthDay.of(month, day)
    // A yearless Dec 31 alert delivered on Jan 1 belongs to the preceding year.
    val eventYear = year ?: run {
        val receipt = Instant.ofEpochMilli(received).atZone(ZoneId.systemDefault()).toLocalDate()
        if (event > MonthDay.from(receipt)) receipt.year - 1 else receipt.year
    }
    if (!event.isValidYear(eventYear)) return null
    val date = event.atYear(eventYear)
    val locale = context.resources.configuration.locales[0]
    val dayLabel = when (date) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
    }
    val pattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a"
    val clock = LocalTime.of(hour, minute).format(DateTimeFormatter.ofPattern(pattern, locale))
    return "$dayLabel at $clock"
}
