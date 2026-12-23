package dev.bytebaker.folio

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import java.io.File
import org.junit.Assert.assertTrue
import org.robolectric.shadows.ShadowDialog

internal fun AndroidComposeTestRule<*, *>.captureFixtureScreen(name: String, dialog: Boolean = false): Bitmap {
    val dir = File("build/reports/folio-screens").apply { mkdirs() }
    val screen = runOnIdle {
        val view = if (dialog) checkNotNull(ShadowDialog.getLatestDialog().window).decorView else activity.window.decorView
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }
    File(dir, "$name.png").outputStream().use { assertTrue(screen.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    return screen
}
