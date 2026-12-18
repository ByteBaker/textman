package dev.bytebaker.folio

import android.app.Activity
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppearanceTest {
    private fun contrast(first: Color, second: Color): Float {
        val a = first.luminance()
        val b = second.luminance()
        return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    }

    private fun assertDarkMessageColors(colors: ColorScheme) {
        assertTrue(colors.isDarkPalette)
        assertTrue(colors.surface != Color.Black && colors.onSurface != Color.White)
        assertTrue(colors.surface.luminance() < colors.surfaceContainer.luminance())
        val received = colors.messageColors(dark = true, outgoing = false, selected = false)
        val sent = colors.messageColors(dark = true, outgoing = true, selected = false)
        val selected = colors.messageColors(dark = true, outgoing = true, selected = true)
        assertTrue(sent.background != received.background && sent.background != selected.background)
        for (bubble in listOf(received, sent, selected)) {
            val body = contrast(bubble.body, bubble.background)
            val timestamp = contrast(bubble.timestamp, bubble.background)
            assertTrue("Message contrast for $bubble: $timestamp / $body", timestamp >= 4.5f && timestamp < body)
        }
    }

    @Test
    fun savedPresetsKeepTheirContrastAcrossBothThemes() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("appearance", 0)
        for (accent in Accent.entries) {
            prefs.edit().putString("accent", accent.name).apply()
            val store = AppearanceStore(app)
            assertEquals(accent, store.accent)
            assertEquals(null, store.customAccent)
            for (dark in listOf(false, true)) {
                val colors = store.palette(dark)
                if (dark) assertDarkMessageColors(colors)
                for ((fg, bg) in listOf(colors.onSurface to colors.surface, colors.onSurfaceVariant to colors.surface,
                    colors.primary to colors.surface, colors.onPrimary to colors.primary,
                    colors.onPrimaryContainer to colors.primaryContainer, colors.onSurface to colors.surfaceContainer)) {
                    assertTrue("Contrast for $accent, dark=$dark, $fg on $bg", contrast(fg, bg) >= 4.5f)
                }
                for (selected in listOf(false, true)) {
                    val background = if (selected) colors.primaryContainer else colors.surface
                    val preview = contrast(colors.inboxPreviewColor(selected), background)
                    val read = contrast(colors.inboxSenderColor(false, selected), background)
                    val unread = contrast(colors.inboxSenderColor(true, selected), background)
                    assertTrue("Inbox contrast for $accent, dark=$dark, selected=$selected: $preview / $read / $unread",
                        preview >= 4.5f && preview < read && read < unread)
                }
            }
        }
    }

    @Test
    fun customRgbPersistsAndAdaptsToBothThemes() {
        val app = RuntimeEnvironment.getApplication()
        val store = AppearanceStore(app)
        val colors = listOf(0x000000, 0xFFFFFF, 0x00FF00, 0xFF0000, 0x0000FF, 0xFFBF00, 0x777777)
        for (color in colors.map { Color(it or 0xFF000000.toInt()) } + (0..359 step 15).map { spectrumColor(it.toFloat()) }) {
            store.previewAccent(color)
            store.saveAccent()
            val restored = AppearanceStore(app)
            assertEquals(color.toArgb(), restored.customAccent)
            for (dark in listOf(false, true)) {
                val palette = restored.palette(dark)
                if (dark) assertDarkMessageColors(palette)
                for ((foreground, background) in listOf(palette.primary to palette.surface,
                    palette.primary to palette.surfaceContainer, palette.primary to palette.surfaceContainerHigh,
                    palette.onPrimary to palette.primary,
                    palette.onPrimaryContainer to palette.primaryContainer,
                    palette.inboxPreviewColor(true) to palette.primaryContainer)) {
                    assertTrue("Color=$color, dark=$dark, $foreground on $background",
                        contrast(foreground, background) >= 4.5f)
                }
            }
        }
    }

    class RecordingActivity : Activity() {
        var allowTaskSnapshot: Boolean? = null
        override fun setRecentsScreenshotEnabled(enabled: Boolean) { allowTaskSnapshot = enabled }
    }

    @Test
    fun hideInRecentsReappliesBeforeRenderingAndCanBeTurnedOff() {
        val activity = Robolectric.buildActivity(RecordingActivity::class.java).setup().get()
        val store = AppearanceStore(activity)
        store.hideInRecents(activity, true)
        assertEquals(false, activity.allowTaskSnapshot)
        activity.allowTaskSnapshot = null
        val reopened = AppearanceStore(activity)
        reopened.applyWindow(activity)
        assertEquals(false, activity.allowTaskSnapshot)
        reopened.hideInRecents(activity, false)
        assertEquals(true, activity.allowTaskSnapshot)
    }
}
