package com.sayuki.dangolabs.ide.ui

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
data class IdeColors(
    val background: Color,
    val foreground: Color,
    val sidebar: Color,
    val panel: Color,
    val activity: Color,
    val border: Color,
    val selection: Color,
    val accent: Color,
    val muted: Color,
    val error: Color,
    val warning: Color,
    val success: Color,
    val syntax: Map<String, Color>,
)

val LocalIdeColors = staticCompositionLocalOf { palette("Dark+") }
val LocalDensityScale = staticCompositionLocalOf { 1f }
val LocalReduceMotion = staticCompositionLocalOf { false }

@Composable
fun DangoTheme(
    theme: String,
    dynamicDark: ColorScheme,
    dynamicLight: ColorScheme,
    systemDark: Boolean,
    densityScale: Float = 1f,
    reduceMotion: Boolean = false,
    importedColors: Map<String, String> = emptyMap(),
    importedSyntax: Map<String, String> = emptyMap(),
    accentOverride: String? = null,
    content: @Composable () -> Unit,
) {
    val dynamic = if (systemDark) dynamicDark else dynamicLight
    val colors = if (theme == "Material You") {
        palette(theme, importedColors, accentOverride, importedSyntax).copy(
            background = dynamic.background,
            foreground = dynamic.onBackground,
            sidebar = dynamic.surface,
            panel = dynamic.surfaceVariant,
            activity = dynamic.surface,
            border = dynamic.outline,
            selection = dynamic.primary.copy(alpha = 0.3f),
            accent = accentOverride?.let(::parseColor) ?: dynamic.primary,
            muted = dynamic.onSurfaceVariant,
            error = dynamic.error,
        )
    } else palette(theme, importedColors, accentOverride, importedSyntax)
    val material = when (theme) {
        "Material You" -> dynamic
        "Light+", "Solarized" -> lightColorScheme(
            primary = colors.accent,
            background = colors.background,
            surface = colors.sidebar,
            onBackground = colors.foreground,
            onSurface = colors.foreground,
            error = colors.error,
        )
        else -> darkColorScheme(
            primary = colors.accent,
            background = colors.background,
            surface = colors.sidebar,
            onBackground = colors.foreground,
            onSurface = colors.foreground,
            error = colors.error,
        )
    }
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(density.density * densityScale, density.fontScale),
        LocalIdeColors provides colors,
        LocalDensityScale provides densityScale,
        LocalReduceMotion provides reduceMotion,
    ) {
        MaterialTheme(colorScheme = material, content = content)
    }
}

fun palette(name: String, imported: Map<String, String> = emptyMap(), accentOverride: String? = null, importedSyntax: Map<String, String> = emptyMap()): IdeColors {
    val base = when (name) {
        "Light+" -> IdeColors(Color(0xFFFFFFFF), Color(0xFF1F2328), Color(0xFFF3F3F3), Color(0xFFF8F8F8), Color(0xFF2C2C2C), Color(0xFFD0D7DE), Color(0x330960DA), Color(0xFF0969DA), Color(0xFF57606A), Color(0xFFCF222E), Color(0xFF9A6700), Color(0xFF1A7F37), lightSyntax)
        "Monokai" -> IdeColors(Color(0xFF272822), Color(0xFFF8F8F2), Color(0xFF1E1F1C), Color(0xFF1E1F1C), Color(0xFF171814), Color(0xFF49483E), Color(0x66757541), Color(0xFFE6DB74), Color(0xFF90918A), Color(0xFFF92672), Color(0xFFFD971F), Color(0xFFA6E22E), monokaiSyntax)
        "Solarized" -> IdeColors(Color(0xFFFDF6E3), Color(0xFF586E75), Color(0xFFEEE8D5), Color(0xFFEEE8D5), Color(0xFF002B36), Color(0xFFD8D0BB), Color(0x33268BD2), Color(0xFF268BD2), Color(0xFF93A1A1), Color(0xFFDC322F), Color(0xFFB58900), Color(0xFF859900), solarizedSyntax)
        "One Dark" -> IdeColors(Color(0xFF282C34), Color(0xFFABB2BF), Color(0xFF21252B), Color(0xFF21252B), Color(0xFF181A1F), Color(0xFF3E4451), Color(0x4461AFEF), Color(0xFF61AFEF), Color(0xFF7F848E), Color(0xFFE06C75), Color(0xFFE5C07B), Color(0xFF98C379), oneDarkSyntax)
        "High Contrast" -> IdeColors(Color(0xFF000000), Color(0xFFFFFFFF), Color(0xFF000000), Color(0xFF000000), Color(0xFF000000), Color(0xFFFFFFFF), Color(0x6600FFFF), Color(0xFF00FFFF), Color(0xFFFFFFFF), Color(0xFFFF5F5F), Color(0xFFFFFF00), Color(0xFF5FFF5F), highContrastSyntax)
        "Material You" -> IdeColors(Color(0xFF141218), Color(0xFFE6E0E9), Color(0xFF1D1B20), Color(0xFF211F26), Color(0xFF141218), Color(0xFF49454F), Color(0x55D0BCFF), Color(0xFFD0BCFF), Color(0xFFCAC4D0), Color(0xFFF2B8B5), Color(0xFFE8C26E), Color(0xFFB5CCB9), darkSyntax)
        else -> IdeColors(Color(0xFF1E1E1E), Color(0xFFD4D4D4), Color(0xFF252526), Color(0xFF181818), Color(0xFF181818), Color(0xFF3C3C3C), Color(0x440097FF), Color(0xFF0098FF), Color(0xFF9D9D9D), Color(0xFFF14C4C), Color(0xFFCCA700), Color(0xFF4EC9B0), darkSyntax)
    }
    if (imported.isEmpty() && importedSyntax.isEmpty() && accentOverride == null) return base
    fun parse(value: String?): Color? = value?.let(::parseColor)
    return base.copy(
        background = parse(imported["editor.background"]) ?: base.background,
        foreground = parse(imported["editor.foreground"]) ?: base.foreground,
        sidebar = parse(imported["sideBar.background"]) ?: base.sidebar,
        panel = parse(imported["panel.background"]) ?: base.panel,
        activity = parse(imported["activityBar.background"]) ?: base.activity,
        border = parse(imported["sideBar.border"]) ?: base.border,
        selection = parse(imported["editor.selectionBackground"]) ?: base.selection,
        accent = accentOverride?.let(::parseColor) ?: parse(imported["focusBorder"]) ?: base.accent,
        syntax = base.syntax + importedSyntax.mapNotNull { (kind, color) -> parse(color)?.let { kind to it } },
    )
}

fun parseColor(value: String): Color {
    val raw = value.removePrefix("#")
    require(raw.length == 6 || raw.length == 8) { "Colors must be #RRGGBB or #RRGGBBAA" }
    val color = raw.toLong(16)
    return if (raw.length == 6) Color(0xFF000000L or color) else {
        val rgb = color shr 8
        val alpha = color and 0xFF
        Color((alpha shl 24) or rgb)
    }
}

private val darkSyntax = mapOf(
    "keyword" to Color(0xFF569CD6), "string" to Color(0xFFCE9178), "comment" to Color(0xFF6A9955),
    "number" to Color(0xFFB5CEA8), "type" to Color(0xFF4EC9B0), "function" to Color(0xFFDCDCAA),
    "property" to Color(0xFF9CDCFE), "operator" to Color(0xFFD4D4D4), "punctuation" to Color(0xFFD4D4D4),
    "variable" to Color(0xFF9CDCFE), "tag" to Color(0xFF569CD6), "attribute" to Color(0xFF9CDCFE),
)
private val lightSyntax = darkSyntax.mapValues { Color(0xFF075985) }
private val monokaiSyntax = darkSyntax + mapOf("keyword" to Color(0xFFF92672), "string" to Color(0xFFE6DB74), "comment" to Color(0xFF75715E), "type" to Color(0xFF66D9EF), "function" to Color(0xFFA6E22E))
private val solarizedSyntax = darkSyntax + mapOf("keyword" to Color(0xFF859900), "string" to Color(0xFF2AA198), "comment" to Color(0xFF93A1A1), "type" to Color(0xFFB58900), "function" to Color(0xFF268BD2))
private val oneDarkSyntax = darkSyntax + mapOf("keyword" to Color(0xFFC678DD), "string" to Color(0xFF98C379), "comment" to Color(0xFF5C6370), "type" to Color(0xFFE5C07B), "function" to Color(0xFF61AFEF))
private val highContrastSyntax = darkSyntax.mapValues { Color.White } + mapOf("keyword" to Color(0xFF00FFFF), "string" to Color(0xFFFFFF00), "comment" to Color(0xFF5FFF5F))

@Composable
fun Dp.scaled(): Dp = this * LocalDensityScale.current

@Composable
fun <T> motionSpec(reduceMotion: Boolean = LocalReduceMotion.current): FiniteAnimationSpec<T> =
    if (reduceMotion) tween(0) else spring(dampingRatio = 0.82f, stiffness = 420f)
