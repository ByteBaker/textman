package dev.bytebaker.folio

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import java.util.Locale
import kotlin.math.roundToInt

internal enum class ThemeMode(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark") }
internal enum class InterfaceStyle(val label: String) { CLASSIC("Classic"), MODERN("Modern") }
internal enum class Accent { BLUE, FOREST, INDIGO }

internal enum class MessageTextSize(val label: String, val offset: Int) {
    SMALL("Small", -2), STANDARD("Standard", 0), LARGE("Large", 2)
}

internal val LocalMessageTextSize = staticCompositionLocalOf { MessageTextSize.STANDARD }
internal val LocalInterfaceStyle = staticCompositionLocalOf { InterfaceStyle.CLASSIC }
internal val LocalSenderLogos = staticCompositionLocalOf { false }

private const val LAST_HUE = 359f
internal fun spectrumColor(hue: Float): Color = Color.hsv(hue, 0.9f, 0.95f)

private val accentSpectrum = Brush.horizontalGradient(
    *listOf(0f, 60f, 120f, 180f, 240f, 300f, LAST_HUE)
        .map { (it / LAST_HUE) to spectrumColor(it) }.toTypedArray()
)

internal fun ColorScheme.inboxPreviewColor(selected: Boolean): Color =
    if (selected) lerp(onPrimaryContainer, primaryContainer, 0.24f) else lerp(onSurface, surface, 0.36f)

internal fun ColorScheme.inboxSenderColor(unread: Boolean, selected: Boolean): Color {
    val ink = if (selected) onPrimaryContainer else onSurface
    return if (unread) ink else lerp(ink, inboxPreviewColor(selected), 0.5f)
}

internal val ColorScheme.isDarkPalette: Boolean
    get() = surface.luminance() < onSurface.luminance()

internal data class MessageColors(val background: Color, val body: Color, val timestamp: Color)

internal fun ColorScheme.messageColors(dark: Boolean, outgoing: Boolean, selected: Boolean): MessageColors {
    val (background, body) = when {
        selected -> primaryContainer to if (dark) onPrimaryContainer else onSurface
        !outgoing -> surfaceContainer to onSurface
        dark -> lerp(surfaceContainer, primaryContainer, 0.7f) to onPrimaryContainer
        else -> primary to onPrimary
    }
    return MessageColors(background, body, if (dark) lerp(body, background, 0.24f) else body)
}

private val paper = lightColorScheme(
    primary = Color(0xFF125D54), onPrimary = Color.White,
    surface = Color(0xFFFAF9F5), onSurface = Color(0xFF1D2724),
    onSurfaceVariant = Color(0xFF515F5A), outline = Color(0xFF708077), outlineVariant = Color(0xFFD7DCD6),
    primaryContainer = Color(0xFFDBEBE0), onPrimaryContainer = Color(0xFF143D30),
    surfaceContainer = Color(0xFFEEEFE9), surfaceContainerHigh = Color(0xFFE4E8E2),
)
private val night = darkColorScheme(
    primary = Color(0xFF9BD3BF), onPrimary = Color(0xFF18342B),
    surface = Color(0xFF191D24), onSurface = Color(0xFFE1E6EF),
    onSurfaceVariant = Color(0xFFB0BBCB), outline = Color(0xFF8390A2), outlineVariant = Color(0xFF364150),
    primaryContainer = Color(0xFF30493F), onPrimaryContainer = Color(0xFFDBEDE5),
    surfaceContainerLowest = Color(0xFF161A20), surfaceContainerLow = Color(0xFF20252D),
    surfaceContainer = Color(0xFF242B35), surfaceContainerHigh = Color(0xFF2A3340),
    surfaceContainerHighest = Color(0xFF333D4B),
    secondary = Color(0xFFBEC9D8), onSecondary = Color(0xFF273241),
    secondaryContainer = Color(0xFF364352), onSecondaryContainer = Color(0xFFDEE7F4),
    inverseSurface = Color(0xFFE1E6EF), inverseOnSurface = Color(0xFF29313D),
    inversePrimary = Color(0xFF315F4E),
)

private val modernPaper = lightColorScheme(
    primary = Color(0xFF285F43), onPrimary = Color.White,
    primaryContainer = Color(0xFFD6EDDC), onPrimaryContainer = Color(0xFF1B402B),
    secondary = Color(0xFF4A6253), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E9DC), onSecondaryContainer = Color(0xFF273D30),
    tertiary = Color(0xFF5D566E), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFEAE1F5), onTertiaryContainer = Color(0xFF393049),
    background = Color(0xFFFAFAF5), onBackground = Color(0xFF1C2520),
    surface = Color(0xFFFAFAF5), onSurface = Color(0xFF1C2520), onSurfaceVariant = Color(0xFF4C5A51),
    surfaceVariant = Color(0xFFE3E9E0), surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF1F4ED), surfaceContainer = Color(0xFFECF0E8),
    surfaceContainerHigh = Color(0xFFE7EBE3), surfaceContainerHighest = Color(0xFFE2E7DF),
    outline = Color(0xFF758176), outlineVariant = Color(0xFFD3DBD0),
    inverseSurface = Color(0xFF28332C), inverseOnSurface = Color(0xFFF1F6EF), inversePrimary = Color(0xFFA1D5B0),
    surfaceTint = Color(0xFF285F43),
)

private val modernNight = darkColorScheme(
    primary = Color(0xFFA1D5B0), onPrimary = Color(0xFF153B25),
    primaryContainer = Color(0xFF2D4C39), onPrimaryContainer = Color(0xFFDEF2E1),
    secondary = Color(0xFFB3CCBB), onSecondary = Color(0xFF23392B),
    secondaryContainer = Color(0xFF35463B), onSecondaryContainer = Color(0xFFD9E9DD),
    tertiary = Color(0xFFD0C2E1), onTertiary = Color(0xFF332C41),
    tertiaryContainer = Color(0xFF493F55), onTertiaryContainer = Color(0xFFF1E9F8),
    background = Color(0xFF1B231F), onBackground = Color(0xFFE4EBE4),
    surface = Color(0xFF1B231F), onSurface = Color(0xFFE4EBE4), onSurfaceVariant = Color(0xFFB9C9BD),
    surfaceVariant = Color(0xFF354039), surfaceContainerLowest = Color(0xFF151C18),
    surfaceContainerLow = Color(0xFF222C26), surfaceContainer = Color(0xFF29352E),
    surfaceContainerHigh = Color(0xFF303D35), surfaceContainerHighest = Color(0xFF39473E),
    outline = Color(0xFF91A095), outlineVariant = Color(0xFF414F46),
    inverseSurface = Color(0xFFE4EBE4), inverseOnSurface = Color(0xFF2D3831), inversePrimary = Color(0xFF285F43),
    surfaceTint = Color(0xFFA1D5B0),
)

private val modernShapes = Shapes(
    extraSmall = RoundedCornerShape(5.dp),
    small = RoundedCornerShape(9.dp),
    medium = RoundedCornerShape(13.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(23.dp),
)

private fun contrast(a: Color, b: Color): Float {
    val first = a.luminance()
    val second = b.luminance()
    return (maxOf(first, second) + 0.05f) / (minOf(first, second) + 0.05f)
}

private fun readableInk(background: Color): Color =
    if (contrast(Color.Black, background) >= contrast(Color.White, background)) Color.Black else Color.White

private fun accentTone(color: Color, background: Color): Color {
    if (contrast(color, background) >= 4.5f) return color
    val target = readableInk(background)
    var low = 0f
    var high = 1f
    repeat(10) {
        val mix = (low + high) / 2
        if (contrast(lerp(color, target, mix), background) >= 4.5f) high = mix else low = mix
    }
    return lerp(color, target, high)
}

internal class AppearanceStore(context: Context) {
    private val prefs = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    var mode by mutableStateOf(ThemeMode.SYSTEM)
        private set
    var interfaceStyle by mutableStateOf(InterfaceStyle.CLASSIC)
        private set
    var accent by mutableStateOf(Accent.BLUE)
        private set
    var customAccent by mutableStateOf<Int?>(null)
        private set
    var textSize by mutableStateOf(MessageTextSize.STANDARD)
        private set
    var hideRecents by mutableStateOf(false)
        private set
    private var senderLogoPreference by mutableStateOf<Boolean?>(null)
    val senderLogos: Boolean
        get() = senderLogoPreference ?: (interfaceStyle == InterfaceStyle.MODERN)

    init { reload() }

    fun reload() {
        mode = ThemeMode.entries.firstOrNull { it.name == prefs.getString("mode", null) } ?: ThemeMode.SYSTEM
        interfaceStyle = InterfaceStyle.entries.firstOrNull { it.name == prefs.getString("interface_style", null) }
            ?: InterfaceStyle.CLASSIC
        accent = Accent.entries.firstOrNull { it.name == prefs.getString("accent", null) } ?: Accent.BLUE
        customAccent = if (prefs.contains("accent_rgb")) prefs.getInt("accent_rgb", 0) or 0xFF000000.toInt() else null
        textSize = MessageTextSize.entries.firstOrNull { it.name == prefs.getString("message_text_size", null) }
            ?: MessageTextSize.STANDARD
        hideRecents = prefs.getBoolean("hide_recents", false)
        senderLogoPreference = if (prefs.contains("sender_logos")) prefs.getBoolean("sender_logos", false) else null
    }

    fun chooseMode(value: ThemeMode) {
        mode = value
        prefs.edit { putString("mode", value.name) }
    }
    fun chooseInterfaceStyle(value: InterfaceStyle) {
        interfaceStyle = value
        prefs.edit { putString("interface_style", value.name) }
    }
    fun chooseSenderLogos(value: Boolean) {
        senderLogoPreference = value
        prefs.edit { putBoolean("sender_logos", value) }
    }
    fun pickerColor(): Color = customAccent?.let(::Color) ?: basePalette(false, accent).primary

    fun previewAccent(color: Color) {
        customAccent = color.toArgb()
    }

    fun saveAccent() {
        val color = customAccent ?: return
        if (color != prefs.getInt("accent_rgb", 0)) prefs.edit { putInt("accent_rgb", color) }
    }
    fun chooseTextSize(value: MessageTextSize) {
        textSize = value
        prefs.edit { putString("message_text_size", value.name) }
    }
    fun hideInRecents(activity: Activity, value: Boolean) {
        hideRecents = value
        prefs.edit { putBoolean("hide_recents", value) }
        applyCapturePolicy(activity)
    }

    fun dark(systemDark: Boolean): Boolean = when (mode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    fun palette(dark: Boolean): ColorScheme {
        val seed = customAccent?.let(::Color) ?: return basePalette(dark, accent)
        val base = basePalette(dark, Accent.BLUE)
        val surfaces = listOf(base.surface, base.surfaceContainerLow, base.surfaceContainer, base.surfaceContainerHigh)
        val background = if (dark) surfaces.maxBy { it.luminance() } else surfaces.minBy { it.luminance() }
        val primary = accentTone(seed, background)
        val container = lerp(base.surface, seed, if (dark) 0.23f else 0.16f)
        val containerInk = if (dark && contrast(base.onPrimaryContainer, container) >= 4.5f) {
            base.onPrimaryContainer
        } else readableInk(container)
        return base.copy(primary = primary, onPrimary = readableInk(primary),
            primaryContainer = container, onPrimaryContainer = containerInk,
            inversePrimary = accentTone(seed, base.inverseSurface), surfaceTint = primary)
    }

    private fun basePalette(dark: Boolean, accent: Accent): ColorScheme =
        if (interfaceStyle == InterfaceStyle.MODERN) {
            if (dark) modernNight else modernPaper
        } else presetPalette(dark, accent)

    private fun presetPalette(dark: Boolean, accent: Accent): ColorScheme {
        val base = if (dark) night else paper
        if (accent == Accent.BLUE) {
            return if (dark) base.copy(primary = Color(0xFFA7BCE4), onPrimary = Color(0xFF1B2A44),
                primaryContainer = Color(0xFF304467), onPrimaryContainer = Color(0xFFE2E9FA),
                inversePrimary = Color(0xFF375783), surfaceTint = Color(0xFFA7BCE4))
            else base.copy(primary = Color(0xFF4466FF), onPrimary = Color.White,
                surface = Color.White, onSurface = Color(0xFF102E4A), onSurfaceVariant = Color(0xFF605E5C),
                surfaceContainerLow = Color(0xFFF4F8FF), secondary = Color(0xFF3B3A39), inversePrimary = Color(0xFF4466FF),
                surfaceContainer = Color(0xFFF3F2F1), surfaceContainerHigh = Color.White,
                primaryContainer = Color(0xFFE4E9FF), onPrimaryContainer = Color(0xFF192451),
                outline = Color(0xFF8A8886), outlineVariant = Color(0xFFEDEBE9))
        }
        if (accent == Accent.FOREST) return base
        return if (dark) base.copy(primary = Color(0xFFBBC4FA), onPrimary = Color(0xFF17275B),
            primaryContainer = Color(0xFF303B63), onPrimaryContainer = Color(0xFFE4E8FF))
        else base.copy(primary = Color(0xFF45598F), onPrimary = Color.White,
            primaryContainer = Color(0xFFE4E9FF), onPrimaryContainer = Color(0xFF232F55))
    }

    fun applyWindow(activity: Activity) {
        applyCapturePolicy(activity)
        val systemDark = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        activity.window.setBackgroundDrawable(ColorDrawable(palette(dark(systemDark)).surface.toArgb()))
    }

    private fun applyCapturePolicy(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 33) {
            activity.setRecentsScreenshotEnabled(!hideRecents)
        } else if (hideRecents) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}

@Composable
internal fun FolioTheme(
    appearance: AppearanceStore,
    styleWindow: Boolean = true,
    content: @Composable () -> Unit,
) {
    val dark = appearance.dark(isSystemInDarkTheme())
    val style = appearance.interfaceStyle
    val palette = remember(dark, style, appearance.accent, appearance.customAccent) { appearance.palette(dark) }
    val view = LocalView.current
    val window = LocalActivity.current?.window?.takeIf { styleWindow }
    DisposableEffect(window, view, palette.surface, dark) {
        if (window != null) {
            window.setBackgroundDrawable(ColorDrawable(palette.surface.toArgb()))
            // Earlier Android versions supply a navigation bar scrim from the system theme.
            if (Build.VERSION.SDK_INT < 29) {
                @Suppress("DEPRECATION")
                window.navigationBarColor = palette.surface.toArgb()
            } else {
                window.isNavigationBarContrastEnforced = false
            }
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
        onDispose { }
    }
    CompositionLocalProvider(
        LocalMessageTextSize provides appearance.textSize,
        LocalInterfaceStyle provides style,
        LocalSenderLogos provides appearance.senderLogos,
    ) {
        MaterialTheme(colorScheme = palette, shapes = if (style == InterfaceStyle.MODERN) modernShapes else MaterialTheme.shapes,
            content = content)
    }
}

@Composable
internal fun AppearanceScreen(store: AppearanceStore, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Text("Theme", style = MaterialTheme.typography.titleLarge)
    }
    HorizontalDivider()
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
        AppearanceControls(store)
    }
}

@Composable
internal fun AppearanceControls(store: AppearanceStore, showPreview: Boolean = true) {
    Text("Layout", style = MaterialTheme.typography.titleMedium)
    FlowRow(Modifier.selectableGroup()) {
        InterfaceStyle.entries.forEach { style ->
            Choice(style.label, store.interfaceStyle == style, { store.chooseInterfaceStyle(style) })
        }
    }
    if (showPreview) AppearancePreview()
    Text("Color mode", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
    FlowRow(Modifier.selectableGroup()) {
        ThemeMode.entries.forEach { mode ->
            Choice(mode.label, store.mode == mode, { store.chooseMode(mode) })
        }
    }
    Text("Accent", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
    AccentSpectrum(store)
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    Text("Message text size", style = MaterialTheme.typography.titleMedium)
    FlowRow(Modifier.selectableGroup()) {
        MessageTextSize.entries.forEach { size ->
            Choice(size.label, store.textSize == size, { store.chooseTextSize(size) })
        }
    }
    Row(
        Modifier.fillMaxWidth().toggleable(store.senderLogos, role = Role.Switch, onValueChange = store::chooseSenderLogos)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Business sender logos", Modifier.weight(1f))
        Switch(checked = store.senderLogos, onCheckedChange = null)
    }
}

@Composable
internal fun AppearancePreview() {
    val colors = MaterialTheme.colorScheme
    val modern = LocalInterfaceStyle.current == InterfaceStyle.MODERN
    val offset = LocalMessageTextSize.current.offset
    val bubble = colors.messageColors(colors.isDarkPalette, outgoing = true, selected = false)
    val senderLogos = LocalSenderLogos.current
    Surface(
        Modifier.fillMaxWidth(),
        shape = if (modern) MaterialTheme.shapes.large else RoundedCornerShape(8.dp),
        color = if (modern) colors.surfaceContainerLow else colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier.size(36.dp).background(colors.primaryContainer, if (modern) RoundedCornerShape(11.dp) else CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(if (senderLogos) "✦" else "CC", color = colors.onPrimaryContainer)
                }
                Column {
                    Text("Cedar Couriers", style = MaterialTheme.typography.titleSmall,
                        fontSize = (16 + offset).sp, color = colors.onSurface)
                    Text("Your parcel is out for delivery", fontSize = (13 + offset).sp,
                        color = colors.inboxPreviewColor(false))
                }
            }
            Surface(Modifier.align(Alignment.End), shape = MaterialTheme.shapes.medium,
                color = bubble.background, contentColor = bubble.body) {
                Text("Thanks, I’ll be home.", Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    fontSize = (15 + offset).sp)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccentSpectrum(store: AppearanceStore) {
    val color = store.pickerColor()
    val argb = color.toArgb()
    val hue = remember(argb) {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(argb, hsv)
        hsv[0].roundToInt().toFloat().coerceAtMost(LAST_HUE)
    }
    val hex = remember(argb) { String.format(Locale.ROOT, "#%06X", argb and 0xFFFFFF) }
    val colors = MaterialTheme.colorScheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Slider(
        value = hue,
        onValueChange = { store.previewAccent(spectrumColor(it.roundToInt().toFloat())) },
        onValueChangeFinished = store::saveAccent,
        valueRange = 0f..LAST_HUE,
        modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = "Accent color"
            stateDescription = hex
        },
        thumb = {
            Box(Modifier.size(24.dp).background(colors.surface, CircleShape)
                .border(1.dp, colors.onSurfaceVariant, CircleShape).padding(3.dp).background(color, CircleShape))
        },
        track = {
            Box(Modifier.fillMaxWidth().height(12.dp).scale(scaleX = if (rtl) -1f else 1f, scaleY = 1f)
                .background(accentSpectrum, CircleShape))
        },
    )
}

@Composable
private fun Choice(label: String, chosen: Boolean, onSelect: () -> Unit) {
    Row(Modifier.selectable(chosen, role = Role.RadioButton, onClick = onSelect)
        .heightIn(min = 48.dp).padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = chosen, onClick = null)
        Text(label, Modifier.padding(start = 6.dp))
    }
}
