package seeyuer.miuix.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class NeutralMiuixColorsTest {
    @Test
    fun defaultButtonUsesNeutralBackgroundAndReadableText() {
        val light = neutralMiuixColors(Color.Blue, Color.White, dark = false)
        val dark = neutralMiuixColors(Color.Blue, Color.White, dark = true)

        assertEquals(Color(0xFFEEEEEE), light.secondaryVariant)
        assertEquals(Color(0xFF1F1F1F), light.onSecondaryVariant)
        assertEquals(Color(0xFF333333), dark.secondaryVariant)
        assertEquals(Color(0xFFF5F5F5), dark.onSecondaryVariant)
    }

    @Test
    fun uncheckedSwitchUsesGrayAndCheckedSwitchUsesConsumerBrand() {
        val brand = Color(0xFF684295)
        val onBrand = Color(0xFFFFF9FF)
        val light = neutralMiuixColors(brand, onBrand, dark = false)
        val dark = neutralMiuixColors(brand, onBrand, dark = true)

        assertEquals(Color(0xFFE0E0E0), light.secondary)
        assertEquals(Color(0xFF525252), dark.secondary)
        for (colors in listOf(light, dark)) {
            assertEquals(Color.White, colors.onSecondary)
            assertEquals(brand, colors.primary)
            assertEquals(onBrand, colors.onPrimary)
        }
    }
}
