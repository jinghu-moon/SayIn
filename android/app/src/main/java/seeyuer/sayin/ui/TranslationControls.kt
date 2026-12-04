package seeyuer.sayin.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import seeyuer.sayin.R
import seeyuer.sayin.models.ModelCategory
import seeyuer.sayin.translation.TranslationEnd
import seeyuer.sayin.ui.settings.ModelSelectionSheet
import seeyuer.sayin.ui.settings.ModelImportPreview
import seeyuer.sayin.ui.settings.ModelProgressSheet
import seeyuer.sayin.ui.settings.rememberModelFolderPicker

@Composable
internal fun LocalModelPreparationSheet(session: SpeakSession, category: ModelCategory?, onDismiss: () -> Unit) {
    val models = session.localModels
    val pickFolder = rememberModelFolderPicker(models)
    var importing by rememberSaveable { mutableStateOf(false) }
    val shownCategory = rememberLastNonNull(category)
    if (shownCategory != null) {
        ModelSelectionSheet(session, shownCategory, show = category != null, dismiss = onDismiss) {
            importing = true
            onDismiss()
            pickFolder()
        }
    }
    if (importing) {
        ModelImportPreview(models, pickFolder)
        ModelProgressSheet(session)
    }
}

internal fun translationEndText(end: TranslationEnd?): Int = when (end) {
    TranslationEnd.Complete -> R.string.translation_complete
    TranslationEnd.Cancelled -> R.string.translation_cancelled
    TranslationEnd.Truncated -> R.string.translation_truncated
    TranslationEnd.InputTooLong -> R.string.translation_input_limit
    TranslationEnd.Timeout -> R.string.translation_timeout
    TranslationEnd.ModelMissing, TranslationEnd.Integrity -> R.string.translation_model_unavailable
    TranslationEnd.CloudNotConfigured -> R.string.translation_cloud_not_configured
    TranslationEnd.CloudAuthentication -> R.string.translation_cloud_authentication
    TranslationEnd.CloudRateLimited -> R.string.translation_cloud_rate_limited
    TranslationEnd.CloudQuotaExceeded -> R.string.translation_cloud_quota_exceeded
    TranslationEnd.CloudInputTooLong -> R.string.translation_cloud_input_limit
    TranslationEnd.CloudGoogleConfiguration -> R.string.translation_google_configuration_error
    TranslationEnd.CloudNetwork -> R.string.translation_cloud_network
    TranslationEnd.CloudService -> R.string.translation_cloud_service_error
    else -> R.string.translation_error
}
