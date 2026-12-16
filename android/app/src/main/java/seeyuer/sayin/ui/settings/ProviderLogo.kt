package seeyuer.sayin.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.iconkit.core.KitIcons
import com.iconkit.lobe.ClaudeColor
import com.iconkit.lobe.DeepseekColor
import com.iconkit.lobe.DoubaoColor
import com.iconkit.lobe.GeminiColor
import com.iconkit.lobe.Hunyuan
import com.iconkit.lobe.HunyuanColor
import com.iconkit.lobe.KimiColor
import com.iconkit.lobe.Lobe
import com.iconkit.lobe.MetaColor
import com.iconkit.lobe.MistralColor
import com.iconkit.lobe.NewapiColor
import com.iconkit.lobe.Openai
import com.iconkit.lobe.QwenColor
import com.iconkit.lobe.Sub2apiColor
import com.iconkit.lobe.Zai
import seeyuer.sayin.asr.CloudProvider
import seeyuer.sayin.designsystem.icon.SayInIcon
import seeyuer.sayin.polish.PolishProvider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Brand marks are fixed-color assets on a light tile so the monochrome OpenAI mark stays visible. */
@Composable
internal fun ProviderLogo(
    provider: PolishProvider,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 7.dp,
    inset: Dp = 3.dp,
) {
    ProviderLogo(provider.logo, modifier, cornerRadius, inset)
}

private val PolishProvider.logo: ImageVector?
    get() = when (this) {
        PolishProvider.DeepSeek -> KitIcons.Lobe.DeepseekColor
        PolishProvider.Qwen -> KitIcons.Lobe.QwenColor
        PolishProvider.Anthropic -> KitIcons.Lobe.ClaudeColor
        PolishProvider.OpenAi -> KitIcons.Lobe.Openai
        PolishProvider.Meta -> KitIcons.Lobe.MetaColor
        PolishProvider.Sub2Api -> KitIcons.Lobe.Sub2apiColor
        PolishProvider.NewApi -> KitIcons.Lobe.NewapiColor
        PolishProvider.Mistral -> KitIcons.Lobe.MistralColor
        PolishProvider.Gemini -> KitIcons.Lobe.GeminiColor
        PolishProvider.Kimi -> KitIcons.Lobe.KimiColor
        PolishProvider.Hunyuan -> KitIcons.Lobe.HunyuanColor
        PolishProvider.Doubao -> KitIcons.Lobe.DoubaoColor
        PolishProvider.Zai -> KitIcons.Lobe.Zai
        PolishProvider.Custom -> null
    }
@Composable
internal fun BoxScope.ProviderWatermark(provider: PolishProvider) {
    provider.logo?.let { ProviderWatermark(it) }
}

internal const val DefaultProviderWatermarkAlpha = .08f

@Composable
internal fun BoxScope.ProviderWatermark(logo: ImageVector, alpha: Float = DefaultProviderWatermarkAlpha) {
    Box(Modifier.matchParentSize()) {
        Image(
            imageVector = logo,
            contentDescription = null,
            modifier = Modifier.align(Alignment.BottomEnd).offset(x = 15.dp, y = 23.dp).requiredSize(188.dp),
            alpha = alpha,
            colorFilter = ColorFilter.tint(Color.White),
        )
    }
}

@Composable
internal fun ProviderLogo(provider: CloudProvider, modifier: Modifier = Modifier) {
    ProviderLogo(provider.logo, modifier)
}

internal val CloudProvider.watermark: ImageVector
    get() = if (this == CloudProvider.Tencent) KitIcons.Lobe.Hunyuan else logo

private val CloudProvider.logo: ImageVector
    get() = when (this) {
        CloudProvider.Doubao -> KitIcons.Lobe.DoubaoColor
        CloudProvider.Qwen -> KitIcons.Lobe.QwenColor
        CloudProvider.Tencent -> KitIcons.Lobe.HunyuanColor
        CloudProvider.DeepSeek -> KitIcons.Lobe.DeepseekColor
    }

@Composable
internal fun ProviderLogo(
    logo: ImageVector?,
    modifier: Modifier,
    cornerRadius: Dp = 7.dp,
    inset: Dp = 3.dp,
    tint: Color? = null,
) {
    Box(
        modifier = modifier.clip(RoundedCornerShape(cornerRadius)).background(Color.White),
        contentAlignment = Alignment.Center,
    ) {
        if (logo != null) {
            Image(imageVector = logo, contentDescription = null,
                modifier = Modifier.fillMaxSize().padding(inset),
                colorFilter = tint?.let { ColorFilter.tint(it) })
        } else {
            Icon(SayInIcon.Ai.vector, null, Modifier.fillMaxSize().padding(4.dp),
                tint = MiuixTheme.colorScheme.onSurfaceSecondary)
        }
    }
}
