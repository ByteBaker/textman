package dev.bytebaker.folio

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.os.Bundle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.core.view.doOnPreDraw
import androidx.activity.viewModels
import androidx.lifecycle.ViewModelProvider
import dev.bytebaker.folio.transport.noticeInboxComponent
import dev.bytebaker.folio.transport.restoreScheduledSms

class MainActivity : ComponentActivity() {
    private val contactPreferences by lazy { getSharedPreferences("contact_display", MODE_PRIVATE) }
    internal var offerContactAccess by mutableStateOf(false)
        private set
    private lateinit var contacts: ContactDirectory
    private var started = false
    private lateinit var appearance: AppearanceStore
    private val model by viewModels<InboxModel> { ViewModelProvider.AndroidViewModelFactory(application) }
    private val contactsPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        contacts.start()
    }

    internal fun dismissContactOffer() {
        offerContactAccess = false
        contactPreferences.edit().putBoolean("offer_dismissed", true).apply()
    }

    internal fun requestContactNames() {
        offerContactAccess = false
        if (contacts.allowed || (contactPreferences.getBoolean("requested", false) &&
                !shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS))) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } else {
            contactPreferences.edit().putBoolean("requested", true).apply()
            contactsPermission.launch(Manifest.permission.READ_CONTACTS)
        }
    }

    private val editor = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) MessagingActions.readSentResult(result.data)?.let {
            model.followSentMessage(it.address, it.started, it.bodySha256, it.providerId)
        }
    }

    internal fun openMessageEditor(intent: Intent) = editor.launch(intent)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openNotifiedMessage(intent)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        offerContactAccess = !contactPreferences.getBoolean("requested", false) && !contactPreferences.getBoolean("offer_dismissed", false)
        contacts = ContactDirectory(applicationContext, model::contactSearchAccess)
        appearance = AppearanceStore(this)
        appearance.applyWindow(this)
        setContent {
            ReportDrawnWhen {
                model.source == InboxSource.SETUP || (!model.loading && !model.rowsPending &&
                    (model.rows.isNotEmpty() || !model.loadingHistory))
            }
            CompositionLocalProvider(LocalContacts provides contacts) { Folio(model, appearance, this) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openNotifiedMessage(intent)
    }

    private fun openNotifiedMessage(intent: Intent) {
        // Only the private alias issued as a notification PendingIntent may supply an anchor.
        if (intent.component?.className == noticeInboxComponent(this)) {
            intent.data?.let(model::followNotifiedMessage)
        }
    }

    override fun onStart() {
        super.onStart()
        val view = window.decorView
        if (started) { appearance.reload(); appearance.applyWindow(this) }
        else view.doOnPreDraw { view.post { restoreScheduledSms(applicationContext) } }
        started = true
        model.onStart { afterDraw ->
            view.doOnPreDraw { view.post(afterDraw) }
        }
    }

    override fun onResume() {
        super.onResume()
        contacts.start()
        if (contacts.allowed && offerContactAccess) dismissContactOffer()
    }

    override fun onStop() {
        contacts.stop()
        model.onStop()
        super.onStop()
    }
}
