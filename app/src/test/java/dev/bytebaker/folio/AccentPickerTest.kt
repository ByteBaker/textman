package dev.bytebaker.folio

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class AccentPickerTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun draggingTheVisibleSpectrumPreviewsAndSavesOnRelease() {
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("Theme").performClick()

        val slider = ui.onNodeWithContentDescription("Accent color").assertIsDisplayed()
        val bounds = slider.fetchSemanticsNode().boundsInWindow
        val bitmap = ui.runOnIdle {
            val view = ui.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        fun sample(fraction: Float) = Color(bitmap.getPixel(
            (bounds.left + bounds.width * fraction).roundToInt(), bounds.center.y.roundToInt()))
        val yellow = sample(0.2f)
        val cyan = sample(0.5f)
        val magenta = sample(0.8f)
        assertTrue(yellow.red > yellow.blue && yellow.green > yellow.blue)
        assertTrue(cyan.green > cyan.red && cyan.blue > cyan.red)
        assertTrue(magenta.red > magenta.green && magenta.blue > magenta.green)

        slider.performTouchInput {
            down(percentOffset(0.64f, 0.5f))
            moveTo(percentOffset(0.34f, 0.5f), delayMillis = 160)
        }
        val hue = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        assertTrue(hue in 105f..135f)
        assertEquals(null, AppearanceStore(ui.activity).customAccent)

        slider.performTouchInput { up() }
        assertEquals(spectrumColor(hue).toArgb(), AppearanceStore(ui.activity).customAccent)
    }
}
