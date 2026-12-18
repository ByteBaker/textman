package dev.bytebaker.folio.transport

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Android checks for a WAP Push handler when qualifying default SMS apps. */
class SmsRoleWapPushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Unit
}
