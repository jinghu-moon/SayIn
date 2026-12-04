package seeyuer.sayin.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.Collator
import java.util.Locale
import seeyuer.sayin.R
import seeyuer.sayin.designsystem.icon.VoiceLinkIcon
import seeyuer.sayin.translation.TranslationDirection.Companion.AUTOMATIC_SOURCE
import seeyuer.sayin.ui.AppSheetInsideMargin
import seeyuer.sayin.ui.SpeakSession
import seeyuer.sayin.ui.rememberLastNonNull
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class LanguageSide(@param:StringRes val title: Int) {
    Source(R.string.local_model_source_language),
    Target(R.string.local_model_target_language),
}

@Composable
internal fun LocalTranslationDirectionPicker(session: SpeakSession, cloud: Boolean = false) {
    val profile = session.translationProfileFor(cloud)
    val direction = session.translationDirectionFor(cloud)
    val locale = LocalConfiguration.current.locales[0]
    val enabled = session.canChangeModels && cloud == session.cloudTranslationSelected
    val reversed = direction.reversed()
    val canSwap = enabled && reversed != null
    val autoLabel = stringResource(R.string.local_model_auto_language)
    var picker by rememberSaveable { mutableStateOf<LanguageSide?>(null) }
    SettingsCard {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            LanguageButton(LanguageSide.Source.title, profile.language(direction.source)?.displayName(locale) ?: autoLabel,
                enabled, Modifier.weight(1f).testTag("translation-source")) { picker = LanguageSide.Source }
            IconButton(onClick = { reversed?.let(session::selectTranslationDirection) }, enabled = canSwap,
                modifier = Modifier.size(48.dp).testTag("translation-swap").semantics {
                    if (!canSwap) {
                        role = Role.Button
                        disabled()
                    }
                }) {
                val colors = MiuixTheme.colorScheme
                Icon(VoiceLinkIcon.ArrowsLeftRight.vector, stringResource(R.string.local_model_swap_languages), Modifier.size(22.dp),
                    tint = if (canSwap) colors.onSurface else colors.disabledOnSurface)
            }
            LanguageButton(LanguageSide.Target.title, checkNotNull(profile.language(direction.target)).displayName(locale),
                enabled, Modifier.weight(1f).testTag("translation-target")) { picker = LanguageSide.Target }
        }
    }

    val side = picker
    val shownSide = rememberLastNonNull(side)
    OverlayBottomSheet(insideMargin = AppSheetInsideMargin, show = side != null, onDismissRequest = { picker = null }) {
        if (shownSide != null) key(shownSide) {
            val side = shownSide
            val searchState = rememberTextFieldState()
            val current = if (side == LanguageSide.Source) direction.source else direction.target
            val other = if (side == LanguageSide.Source) direction.target else direction.source
            val sorted = remember(profile, other, locale) {
                val collator = Collator.getInstance(locale)
                profile.languages.filter { it.tag != other }.sortedWith { a, b ->
                    collator.compare(a.displayName(locale), b.displayName(locale))
                }
            }
            val search = searchState.text.toString().trim()
            val choices = remember(sorted, locale, search, autoLabel) {
                buildList {
                    if (side == LanguageSide.Source &&
                        (autoLabel.contains(search, ignoreCase = true) || AUTOMATIC_SOURCE.contains(search, ignoreCase = true))
                    ) add(AUTOMATIC_SOURCE to autoLabel)
                    for (language in sorted) {
                        val nativeLocale = Locale.forLanguageTag(language.tag)
                        if (language.english.contains(search, ignoreCase = true) || language.chinese.contains(search) ||
                            language.tag.contains(search, ignoreCase = true) ||
                            nativeLocale.getDisplayLanguage(nativeLocale).contains(search, ignoreCase = true)
                        ) add(language.tag to language.displayName(locale))
                    }
                }
            }
            Column(Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(side.title), style = MiuixTheme.textStyles.title2)
                TextField(state = searchState, modifier = Modifier.fillMaxWidth().testTag("translation-language-search"),
                    label = stringResource(R.string.local_model_search_languages), lineLimits = TextFieldLineLimits.SingleLine)
                if (choices.isEmpty()) {
                    Text(stringResource(R.string.local_model_no_languages), Modifier.padding(16.dp),
                        color = MiuixTheme.colorScheme.onSurfaceSecondary)
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                        items(choices, key = { it.first }) { (tag, label) ->
                            val checked = tag == current
                            BasicComponent(
                                title = label,
                                enabled = enabled,
                                modifier = Modifier.testTag("translation-language-$tag").semantics { selected = checked },
                                endActions = if (checked) {
                                    { Icon(VoiceLinkIcon.Check.vector, null, Modifier.size(20.dp), tint = MiuixTheme.colorScheme.primary) }
                                } else null,
                                onClick = {
                                    val next = if (side == LanguageSide.Source) direction.copy(source = tag)
                                        else direction.copy(target = tag)
                                    if (session.selectTranslationDirection(next)) picker = null
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguageButton(@StringRes title: Int, name: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(modifier.heightIn(min = 56.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val colors = MiuixTheme.colorScheme
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), fontSize = 12.sp, color = colors.onSurfaceSecondary)
            Text(name, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (enabled) colors.onSurface else colors.onSurfaceSecondary)
        }
        Icon(VoiceLinkIcon.ChevronDown.vector, null, Modifier.size(16.dp), tint = colors.onSurfaceSecondary)
    }
}
