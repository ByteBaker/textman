package dev.bytebaker.folio.transport

import dev.bytebaker.folio.MainActivity
import androidx.compose.ui.test.onNodeWithContentDescription
import android.app.Activity
import android.app.role.RoleManager
import android.Manifest
import android.content.Intent
import android.graphics.drawable.AdaptiveIconDrawable
import android.net.Uri
import android.provider.Telephony.Sms
import android.telephony.TelephonyManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class RoleSetupTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test @Config(sdk = [34])
    fun launcherUsesTheTextManAppIdAndAnAdaptiveIcon() {
        val context = ui.activity
        assertTrue(context.packageName in setOf("dev.bytebaker.textman", "dev.bytebaker.textman.transport"))
        val icon = context.packageManager.getApplicationIcon(context.applicationInfo)
        assertTrue(icon is AdaptiveIconDrawable)
    }

    @Test @Config(sdk = [34])
    fun packageResolvesAllFourDefaultSmsHandlerContracts() {
        val context = ui.activity
        val pm = context.packageManager
        val smsDelivery = Intent(Sms.Intents.SMS_DELIVER_ACTION).setPackage(context.packageName)
        val sms = pm.queryBroadcastReceivers(smsDelivery, 0).single().activityInfo
        assertTrue(sms.exported)
        assertEquals(Manifest.permission.BROADCAST_SMS, sms.permission)
        val mmsDelivery = Intent(Sms.Intents.WAP_PUSH_DELIVER_ACTION).setType("application/vnd.wap.mms-message")
            .setPackage(context.packageName)
        val mms = pm.queryBroadcastReceivers(mmsDelivery, 0).single().activityInfo
        assertTrue(mms.exported)
        assertEquals(Manifest.permission.BROADCAST_WAP_PUSH, mms.permission)
        for (scheme in listOf("sms", "smsto", "mms", "mmsto")) {
            val address = Uri.parse("$scheme:1234")
            val compose = Intent(Intent.ACTION_SENDTO, address).addCategory(Intent.CATEGORY_DEFAULT).setPackage(context.packageName)
            assertTrue(pm.queryIntentActivities(compose, 0).single().activityInfo.exported)
            val reply = Intent(TelephonyManager.ACTION_RESPOND_VIA_MESSAGE, address)
                .addCategory(Intent.CATEGORY_DEFAULT).setPackage(context.packageName)
            val service = pm.queryIntentServices(reply, 0).single().serviceInfo
            assertTrue(service.exported)
            assertEquals(Manifest.permission.SEND_RESPOND_VIA_MESSAGE, service.permission)
        }
    }

    private fun openPermissions() {
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("Permissions").performClick()
    }

    @Test @Config(sdk = [28])
    @Suppress("DEPRECATION")
    fun android9RequestsOnlyThisPackageAndHonorsCancellation() {
        openPermissions()
        ui.onNodeWithText("Choose default SMS app").performClick()
        ui.runOnIdle {
            val activity = shadowOf(ui.activity)
            val request = activity.nextStartedActivityForResult.intent
            assertEquals(Sms.Intents.ACTION_CHANGE_DEFAULT, request.action)
            assertEquals(ui.activity.packageName, request.getStringExtra(Sms.Intents.EXTRA_PACKAGE_NAME))
            activity.receiveResult(request, Activity.RESULT_CANCELED, null)
        }
        ui.onNodeWithText("Your current SMS app still handles incoming messages.").assertIsDisplayed()
        ui.onNodeWithText("Received MMS").assertDoesNotExist()
    }

    @Test @Config(sdk = [34])
    fun modernPickerRechecksRoleAfterReturning() {
        val roles = shadowOf(ui.activity.getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_SMS)
        openPermissions()
        ui.onNodeWithText("Choose default SMS app").performClick()
        ui.runOnIdle {
            val activity = shadowOf(ui.activity)
            val request = activity.nextStartedActivityForResult.intent
            val manager = ui.activity.getSystemService(RoleManager::class.java)
            assertEquals(manager.createRequestRoleIntent(RoleManager.ROLE_SMS).action, request.action)
            assertTrue(request.extras!!.keySet().any { request.getStringExtra(it) == RoleManager.ROLE_SMS })
            activity.receiveResult(request, Activity.RESULT_OK, null)
        }
        ui.onNodeWithText("Your current SMS app still handles incoming messages.").assertIsDisplayed()
    }
}
