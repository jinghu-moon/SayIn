package seeyuer.miuix.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun NeutralMiuixTheme(
    brand: Color,
    onBrand: Color = Color.White,
    dark: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = remember(brand, onBrand, dark) { neutralMiuixColors(brand, onBrand, dark) }
    MiuixTheme(colors = colors, content = content)
}

internal fun neutralMiuixColors(brand: Color, onBrand: Color, dark: Boolean): Colors = with(YuePalette) {
    val canvas = if (dark) Neutral950 else Neutral100
    val surface = if (dark) Neutral900 else Neutral0
    val raised = if (dark) Neutral850 else Neutral50
    val control = if (dark) Neutral800 else Neutral200
    val offTrack = if (dark) Neutral700 else Neutral300
    val ink = if (dark) Neutral100 else Neutral900
    val secondaryInk = if (dark) Neutral500 else Neutral600
    val muted = if (dark) Neutral600 else Neutral400
    val line = if (dark) Neutral800 else Neutral300
    Colors(
        primary = brand,
        onPrimary = onBrand,
        primaryVariant = brand,
        onPrimaryVariant = onBrand,
        error = if (dark) ErrorDark else ErrorLight,
        onError = surface,
        errorContainer = if (dark) ErrorContainerDark else ErrorContainerLight,
        onErrorContainer = if (dark) ErrorDark else ErrorLight,
        disabledPrimary = line,
        disabledOnPrimary = muted,
        disabledPrimaryButton = line,
        disabledOnPrimaryButton = secondaryInk,
        disabledPrimarySlider = muted,
        primaryContainer = brand,
        onPrimaryContainer = onBrand,
        // Miuix binds the unchecked switch track and thumb to secondary.
        secondary = offTrack,
        onSecondary = Neutral0,
        // Miuix binds the standard button background and label to secondaryVariant.
        secondaryVariant = control,
        onSecondaryVariant = ink,
        disabledSecondary = line,
        disabledOnSecondary = muted,
        disabledSecondaryVariant = line,
        disabledOnSecondaryVariant = muted,
        secondaryContainer = raised,
        onSecondaryContainer = ink,
        secondaryContainerVariant = raised,
        onSecondaryContainerVariant = secondaryInk,
        tertiaryContainer = canvas,
        onTertiaryContainer = ink,
        tertiaryContainerVariant = raised,
        background = canvas,
        onBackground = ink,
        onBackgroundVariant = secondaryInk,
        surface = surface,
        onSurface = ink,
        surfaceVariant = raised,
        onSurfaceSecondary = secondaryInk,
        onSurfaceVariantSummary = secondaryInk,
        onSurfaceVariantActions = ink,
        disabledOnSurface = muted,
        surfaceContainer = surface,
        onSurfaceContainer = ink,
        onSurfaceContainerVariant = secondaryInk,
        surfaceContainerHigh = raised,
        onSurfaceContainerHigh = ink,
        surfaceContainerHighest = raised,
        onSurfaceContainerHighest = ink,
        outline = line,
        dividerLine = line,
        windowDimming = Neutral1000.copy(alpha = 0.5f),
        sliderKeyPoint = Neutral0,
        sliderKeyPointForeground = brand,
        sliderBackground = line,
    )
}
