package seeyuer.sayin.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import seeyuer.miuix.theme.NeutralMiuixTheme

@Composable
fun SayInTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    NeutralMiuixTheme(brand = Color(0xFF1F75DB), dark = dark, content = content)
}
