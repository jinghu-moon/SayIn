package seeyuer.sayin.asr

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import seeyuer.sayin.SayInApplication
import seeyuer.sayin.config.AppConfig
import seeyuer.sayin.config.AuthScope
import seeyuer.sayin.config.ConfigStoreState
import seeyuer.sayin.config.ServiceAccount
import seeyuer.sayin.config.userConfiguration

internal enum class CloudSettingsStatus { Loading, Ready, Saved, Testing, Tested, Saving, Clearing }
internal data class CloudSettingsState(
    val profiles: CloudProfiles = CloudProfiles(),
    val status: CloudSettingsStatus = CloudSettingsStatus.Loading,
    val issue: CloudIssue? = null,
    val actionProvider: CloudProvider? = null,
    val deepSeekPolishAccount: DeepSeekPolishAccount? = null,
) {
    val config: CloudConfiguration? = configFor(profiles.selected)
    val busy get() = status in setOf(CloudSettingsStatus.Loading, CloudSettingsStatus.Saving, CloudSettingsStatus.Testing, CloudSettingsStatus.Clearing)
    fun configFor(provider: CloudProvider): CloudConfiguration? = profiles.credentialsFor(provider)
        ?.let { CloudConfiguration(it, profiles.hotwords) }
}

internal data class DeepSeekPolishAccount(val id: String, val label: String)

internal fun AppConfig.deepSeekPolishAccount(): DeepSeekPolishAccount? {
    val polish = core.polish
    return polish.profiles.sortedBy { it.accountId != polish.activeId }.firstNotNullOfOrNull { profile ->
        val account = account(profile.accountId)
        if (account?.scope is AuthScope.Polish && account.asrCredentials() is DeepSeekCredentials) {
            DeepSeekPolishAccount(account.id, account.name.ifBlank { profile.model })
        } else null
    }
}

internal class CloudSettings(application: Application) : AndroidViewModel(application) {
    private val repository = application.userConfiguration
    val costs = (application as SayInApplication).cloudCosts
    private val scope get() = viewModelScope
    private val mutableState = MutableStateFlow(CloudSettingsState())
    val state = mutableState.asStateFlow()
    private var projectedAccounts: Map<CloudProvider, ServiceAccount?> = emptyMap()

    init {
        scope.launch {
            repository.state.collect { committed ->
                val current = mutableState.value
                when (committed) {
                    is ConfigStoreState.Ready -> {
                        val config = committed.envelope.config
                        val asr = config.core.asr
                        val accounts = asr.accounts.mapValues { (_, id) -> config.account(id) }
                        val profiles = if (accounts == projectedAccounts) {
                            current.profiles.copy(selected = asr.provider, hotwords = config.lexicon.asrHotwords)
                        } else config.cloudProfiles()
                        projectedAccounts = accounts
                        val loading = current.status == CloudSettingsStatus.Loading || current.issue == CloudIssue.Storage
                        mutableState.value = current.copy(profiles = profiles,
                            deepSeekPolishAccount = config.deepSeekPolishAccount(),
                            status = if (loading) CloudSettingsStatus.Ready else current.status,
                            issue = if (loading) null else current.issue)
                    }
                    is ConfigStoreState.Unavailable -> {
                        projectedAccounts = emptyMap()
                        mutableState.value = CloudSettingsState(status = CloudSettingsStatus.Ready, issue = CloudIssue.Storage)
                    }
                    ConfigStoreState.Loading -> Unit
                }
            }
        }
    }

    fun saveCredentials(provider: CloudProvider, build: () -> CloudCredentials) {
        val snapshot = mutableState.value
        if (snapshot.busy || snapshot.issue == CloudIssue.Storage) return
        val credentials = try { build() } catch (_: IllegalArgumentException) {
            mutableState.value = snapshot.copy(issue = CloudIssue.Configuration, actionProvider = provider)
            return
        }
        require(provider == credentials.provider)
        persist(provider = provider) { config ->
            val asr = config.core.asr
            val existingId = asr.accounts[provider]
            val previous = config.account(existingId)
            val added = if (previous == null || previous.scope is AuthScope.Polish) ServiceAccount.from(credentials) else
                ServiceAccount.from(credentials, previous.id).copy(name = previous.name).forEditedScope(previous)
            config.copy(
                core = config.core.copy(asr = asr.copy(accounts = asr.accounts + (provider to added.id))),
                accounts = config.accounts.filterNot { it.id == added.id } + added,
            )
        }
    }

    fun select(provider: CloudProvider) {
        if (provider == mutableState.value.profiles.selected) return
        persist(provider = provider) { config -> config.copy(core = config.core.copy(asr = config.core.asr.copy(provider = provider))) }
    }

    fun useDeepSeekPolishAccount(id: String) = persist(provider = CloudProvider.DeepSeek) { config ->
        val account = config.account(id)
        if (account?.scope !is AuthScope.Polish || account.asrCredentials() !is DeepSeekCredentials ||
            config.core.polish.profiles.none { it.accountId == id }
        ) return@persist config
        val asr = config.core.asr
        val previousId = asr.accounts[CloudProvider.DeepSeek]
        config.copy(
            core = config.core.copy(asr = asr.copy(accounts = asr.accounts + (CloudProvider.DeepSeek to id))),
            accounts = config.accounts.filterNot { it.id == previousId && it.scope == AuthScope.DeepSeekAsr },
        )
    }

    fun saveHotwords(text: String) {
        val words = try { parseHotwords(text) } catch (_: IllegalArgumentException) {
            mutableState.value = mutableState.value.copy(issue = CloudIssue.Configuration, actionProvider = null)
            return
        }
        persist { config -> config.copy(lexicon = config.lexicon.copy(asrHotwords = words)) }
    }

    fun clear(provider: CloudProvider) = persist(CloudSettingsStatus.Clearing, provider) { config ->
        val asr = config.core.asr
        config.copy(core = config.core.copy(asr = asr.copy(accounts = asr.accounts - provider)),
            accounts = config.accounts.filterNot { it.id == asr.accounts[provider] && it.scope !is AuthScope.Polish })
    }

    private fun persist(status: CloudSettingsStatus = CloudSettingsStatus.Saving, provider: CloudProvider? = null,
        change: (AppConfig) -> AppConfig,
    ) {
        val snapshot = mutableState.value
        if (snapshot.busy || snapshot.issue == CloudIssue.Storage) return
        mutableState.value = snapshot.copy(status = status, issue = null, actionProvider = provider)
        val save = repository.update(change)
        scope.launch {
            val committed = save.await().getOrNull()
            if (committed == null) {
                mutableState.value = mutableState.value.copy(status = CloudSettingsStatus.Ready, issue = CloudIssue.Storage)
            } else {
                val config = committed.config
                projectedAccounts = config.core.asr.accounts.mapValues { (_, id) -> config.account(id) }
                mutableState.value = CloudSettingsState(config.cloudProfiles(),
                    if (status == CloudSettingsStatus.Clearing) CloudSettingsStatus.Ready else CloudSettingsStatus.Saved,
                    actionProvider = provider, deepSeekPolishAccount = config.deepSeekPolishAccount())
            }
        }
    }

    /** Tests with one second of generated silence and never accesses the microphone. */
    fun test(provider: CloudProvider) {
        val snapshot = mutableState.value
        val config = snapshot.configFor(provider) ?: return
        if (snapshot.busy || snapshot.issue == CloudIssue.Storage) return
        mutableState.value = snapshot.copy(status = CloudSettingsStatus.Testing, issue = null, actionProvider = provider)
        scope.launch {
            try {
                recognizeCloud(config, ::cloudProbeSource, {}, {}, costs = costs, probe = true)
                mutableState.value = mutableState.value.copy(status = CloudSettingsStatus.Tested)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                mutableState.value = mutableState.value.copy(status = CloudSettingsStatus.Ready,
                    issue = (error as? CloudRecognitionException)?.issue ?: CloudIssue.Network)
            }
        }
    }
}

internal fun AppConfig.cloudProfiles(): CloudProfiles {
    val asr = core.asr
    fun credentials(provider: CloudProvider) = account(asr.accounts[provider])?.asrCredentials()
    return CloudProfiles(asr.provider,
        credentials(CloudProvider.Doubao) as? DoubaoCredentials,
        credentials(CloudProvider.Qwen) as? QwenCredentials,
        credentials(CloudProvider.Tencent) as? TencentCredentials,
        lexicon.asrHotwords,
        credentials(CloudProvider.DeepSeek) as? DeepSeekCredentials,
        account(asr.accounts[CloudProvider.DeepSeek])?.scope is AuthScope.Polish)
}

/** Exactly the source used by the service-check action; never accesses the microphone. */
internal fun cloudProbeSource(): PcmSource = object : PcmSource {
    private var remaining = 10
    override suspend fun read(): FloatArray? {
        if (remaining-- <= 0) return null
        Thread.sleep(100)
        return FloatArray(1600)
    }
    override fun requestStop() = Unit
    override fun close() = Unit
}
