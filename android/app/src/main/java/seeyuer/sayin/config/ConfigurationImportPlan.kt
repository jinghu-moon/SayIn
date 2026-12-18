package seeyuer.sayin.config

import seeyuer.sayin.data.PhraseLibraryState
import seeyuer.sayin.ui.SpeakInputSource

internal enum class ImportedAccountAction { Added, Replaced, KeptKey, NeedsKey, ClearedForChangedScope, Removed }

internal data class ImportedAccountChange(
    val name: String,
    val scope: AuthScope,
    val previousScope: AuthScope?,
    val action: ImportedAccountAction,
) {
    override fun toString() = "ImportedAccountChange(action=$action)"
}

internal data class ConfigurationImportPlan(
    val base: ConfigVersion,
    val sourceLanguage: String,
    val targetLanguage: String,
    val previousCore: CoreConfig,
    val config: AppConfig,
    val accounts: List<ImportedAccountChange>,
    val replacesLexicon: Boolean,
    val exportsKeys: Boolean,
    val unavailableModels: Set<String>,
    val availableModels: Set<String>,
    val exportedAt: Long,
    val previousPhraseCount: Int,
) {
    override fun toString() = "ConfigurationImportPlan(revision=${base.revision})"

    val missingKeys get() = config.accounts.count { it.secret == null }

    companion object {
        fun build(
            file: PortableConfiguration,
            current: ConfigEnvelope,
            appLanguage: String,
            models: Set<String>,
            defaultRecognitionId: String,
            defaultTranslationId: String,
        ): ConfigurationImportPlan {
            val imported = file.validatedConfig()
            val changes = ArrayList<ImportedAccountChange>()
            val before = current.config
            val accounts = imported.accounts.map { account ->
                val previous = before.account(account.id)
                val sameScope = previous?.scope == account.scope
                val action = when {
                    account.secret != null && previous == null -> ImportedAccountAction.Added
                    account.secret != null -> ImportedAccountAction.Replaced
                    sameScope && previous?.secret != null -> ImportedAccountAction.KeptKey
                    previous?.secret != null && !sameScope -> ImportedAccountAction.ClearedForChangedScope
                    else -> ImportedAccountAction.NeedsKey
                }
                changes += ImportedAccountChange(account.name, account.scope, previous?.scope?.takeUnless { sameScope }, action)
                account.copy(secret = account.secret ?: previous?.secret?.takeIf { sameScope })
            }
            val incomingIds = accounts.map(ServiceAccount::id).toSet()
            changes += before.accounts.filterNot { it.id in incomingIds }.map {
                ImportedAccountChange(it.name, it.scope, null, ImportedAccountAction.Removed)
            }
            val lexicon = if (file.lexicon == null) before.lexicon else {
                val old = before.lexicon.phrases
                val next = imported.lexicon.phrases.phrases
                imported.lexicon.copy(phrases = if (old.phrases == next) old else PhraseLibraryState(Math.addExact(old.revision, 1), next))
            }
            val core = imported.core.copy(polish = imported.core.polish.copy(auto = false))
            val config = imported.copy(core = core, accounts = accounts, lexicon = lexicon).validatedSnapshot()
            val selected = config.core
            val modelIds = setOfNotNull(
                (selected.asr.modelId ?: defaultRecognitionId)
                    .takeIf { selected.asr.source == SpeakInputSource.Local || selected.asr.lastVoiceSource == SpeakInputSource.Local },
                (selected.translation.modelId ?: defaultTranslationId).takeIf { !selected.translation.cloud },
                selected.polish.localModelId,
            )
            return ConfigurationImportPlan(current.version, appLanguage, file.coreSettings.appLanguage, before.core, config,
                changes, file.lexicon != null, file.credentials != null, modelIds - models, models.toSet(), file.exportedAtEpochMs,
                before.lexicon.phrases.phrases.size)
        }
    }
}
