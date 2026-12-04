package seeyuer.sayin.ui.settings

import androidx.annotation.DrawableRes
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import seeyuer.sayin.R
import seeyuer.sayin.asr.CloudProvider
import seeyuer.sayin.designsystem.icon.VoiceLinkIcon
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
    ProviderLogo(provider.logoAsset, modifier, cornerRadius, inset)
}

private val PolishProvider.logoAsset: Int?
    get() = when (this) {
        PolishProvider.DeepSeek -> R.drawable.ic_provider_deepseek
        PolishProvider.Qwen -> R.drawable.ic_provider_qwen
        PolishProvider.Anthropic -> R.drawable.ic_provider_claude
        PolishProvider.OpenAi -> R.drawable.ic_provider_openai
        PolishProvider.Meta -> R.drawable.ic_provider_meta
        PolishProvider.Sub2Api -> R.drawable.ic_provider_sub2api
        PolishProvider.NewApi -> R.drawable.ic_provider_newapi
        PolishProvider.Mistral -> R.drawable.ic_provider_mistral
        PolishProvider.Gemini -> R.drawable.ic_provider_gemini
        PolishProvider.Kimi -> R.drawable.ic_provider_kimi
        PolishProvider.Hunyuan -> R.drawable.ic_provider_hunyuan
        PolishProvider.Doubao -> R.drawable.ic_provider_doubao
        PolishProvider.Zai -> R.drawable.ic_provider_zai
        PolishProvider.Custom -> null
    }
@Composable
internal fun BoxScope.ProviderWatermark(provider: PolishProvider) {
    provider.logoAsset?.let { ProviderWatermark(it) }
}

@Composable
internal fun BoxScope.ProviderWatermark(@DrawableRes asset: Int) {
    Box(Modifier.matchParentSize()) {
        Image(
            painterResource(asset),
            contentDescription = null,
            modifier = Modifier.align(Alignment.BottomEnd).offset(x = 15.dp, y = 23.dp).requiredSize(188.dp),
            alpha = .08f,
            colorFilter = ColorFilter.tint(Color.White),
        )
    }
}

@Composable
internal fun ProviderLogo(provider: CloudProvider, modifier: Modifier = Modifier) {
    val asset = when (provider) {
        CloudProvider.Doubao -> R.drawable.ic_provider_doubao
        CloudProvider.Qwen -> R.drawable.ic_provider_qwen
        CloudProvider.Tencent -> R.drawable.ic_provider_hunyuan
        CloudProvider.TencentGeneral -> R.drawable.ic_provider_tencentcloud
    }
    ProviderLogo(asset, modifier)
}

@Composable
internal fun ProviderLogo(
    @DrawableRes asset: Int?,
    modifier: Modifier,
    cornerRadius: Dp = 7.dp,
    inset: Dp = 3.dp,
    tint: Color? = null,
) {
    Box(
        modifier = modifier.clip(RoundedCornerShape(cornerRadius)).background(Color.White),
        contentAlignment = Alignment.Center,
    ) {
        if (asset != null) {
            Image(painterResource(asset), contentDescription = null,
                modifier = Modifier.fillMaxSize().padding(inset),
                colorFilter = tint?.let { ColorFilter.tint(it) })
        } else {
            Icon(VoiceLinkIcon.Ai.vector, null, Modifier.fillMaxSize().padding(4.dp),
                tint = MiuixTheme.colorScheme.onSurfaceSecondary)
        }
    }
}
