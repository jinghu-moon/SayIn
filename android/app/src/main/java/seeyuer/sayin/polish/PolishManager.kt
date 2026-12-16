package seeyuer.sayin.polish

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import seeyuer.sayin.config.AppConfig
import seeyuer.sayin.config.AuthScope
import seeyuer.sayin.config.ConfigStoreState
import seeyuer.sayin.config.PolishPreferences
import seeyuer.sayin.config.PolishProfile
import seeyuer.sayin.config.ServiceAccount
import seeyuer.sayin.config.ServiceSecret
import seeyuer.sayin.config.allowsDeepSeekAsr
import seeyuer.sayin.config.canonicalPolishUrl
import seeyuer.sayin.config.updateCore
import seeyuer.sayin.config.userConfiguration

internal sealed interface PolishTestState {
    data object Idle : PolishTestState
    data object Testing : PolishTestState
    data class Success(val durationMillis: Long) : PolishTestState
    data class Failure(val kind: PolishFailure) : PolishTestState
}

internal class PolishManager(context: Context, private val scope: CoroutineScope) {
    private val appContext = context.applicationContext
    private val repository = appContext.userConfiguration
    private val usageStore = PolishUsageStore(appContext)
    private val catalogStore = PolishCatalogStore.shared(appContext)
    val catalogState = catalogStore.state

    var state by mutableStateOf<PolishConfigState>(PolishConfigState.Missing)
        private set
    var configurations by mutableStateOf<List<PolishConfig>>(emptyList())
        private set
    var activeId by mutableStateOf<String?>(null)
        private set
    private var testState by mutableStateOf<PolishTestState>(PolishTestState.Idle)
    private var testedConfig by mutableStateOf<PolishConfig?>(null)
    private var testGeneration = 0
    private val usageChanges = MutableStateFlow(0L)
    val usageVersion = usageChanges.asStateFlow()
    private var writingConfigurations = false
    var saving by mutableStateOf(true)
        private set
    var configWriteFailed by mutableStateOf(false)
        private set
    var catalogChecking by mutableStateOf(false)
        private set
    var catalogError by mutableStateOf<String?>(null)
        private set
    var exchangeRate by mutableStateOf<PolishExchangeRate?>(null)
        private set
    var exchangeRateLoading by mutableStateOf(false)
        private set
    var exchangeRateError by mutableStateOf<String?>(null)
        private set
    var customModels by mutableStateOf<List<String>>(emptyList())
        private set
    var customModelsLoading by mutableStateOf(false)
        private set
    var customModelsError by mutableStateOf<String?>(null)
        private set
    var onConfigurationChanged: (() -> Unit)? = null
    private var selectedPreferences by mutableStateOf(PolishPreferences())
    val targetLanguage get() = selectedPreferences.targetLanguage
    val appRulesEnabled get() = selectedPreferences.appRulesEnabled
    val appRules get() = selectedPreferences.appRules
    val customRewrite get() = selectedPreferences.customRewrite
    var hotwords by mutableStateOf("")
        private set
    val streamingPreview get() = selectedPreferences.streaming
    val autoPolish get() = selectedPreferences.auto
    private var customModelsGeneration = 0
    private var modelListConfig by mutableStateOf<PolishConfig?>(null)

    private fun invalidateCustomModels() {
        customModelsGeneration++
        customModelsLoading = false
        customModels = emptyList()
        customModelsError = null
        modelListConfig = null
    }

    val config: PolishConfig? get() = configurations.firstOrNull { it.id == activeId && it.key.isNotBlank() }
    val ready: Boolean get() = config != null
    val autoPolishBound: Boolean get() = autoPolish && ready

    init {
        scope.launch {
            repository.state.collect { committed ->
                when (committed) {
                    is ConfigStoreState.Ready -> {
                        publish(committed.envelope.config)
                        if (!writingConfigurations) saving = false
                    }
                    is ConfigStoreState.Unavailable -> {
                        publish(AppConfig())
                        state = PolishConfigState.Corrupt
                        saving = false
                    }
                    ConfigStoreState.Loading -> Unit
                }
            }
        }
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { usageStore.recover() } }
            usageChanges.update { it + 1 }
            catalogStore.initialize()
        }
    }

    private fun publish(value: AppConfig) {
        val previous = config
        val oldList = configurations
        selectedPreferences = value.core.polish
        hotwords = value.lexicon.polishHotwords
        configurations = selectedPreferences.profiles.mapNotNull { profile -> value.account(profile.accountId)?.polishConfig(profile) }
        activeId = selectedPreferences.activeId
        state = config?.let { PolishConfigState.Ready(it) } ?: PolishConfigState.Missing
        if (previous != config) onConfigurationChanged?.invoke()
        if (oldList != configurations) {
            resetEditorResults()
            syncCatalogWork()
        }
    }

    private fun syncCatalogWork() {
        PolishCatalogScheduler.sync(appContext, configurations.any { it.officialCatalogProvider != null })
    }

    private fun modelListBinding(config: PolishConfig) = config.copy(name = "", revision = 0L, model = "")
    fun modelsFor(config: PolishConfig): List<String> =
        if (modelListConfig == modelListBinding(config)) customModels else emptyList()
    fun customModelsErrorFor(config: PolishConfig): Boolean =
        modelListConfig == modelListBinding(config) && customModelsError != null

    fun refreshCustomModels(config: PolishConfig) {
        if (!config.provider.usesGateway || config.protocol != PolishProtocol.Chat ||
            requestAccount(config)?.secret == null) return
        invalidateCustomModels()
        val generation = customModelsGeneration
        modelListConfig = modelListBinding(config)
        customModelsLoading = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { PolishModelListClient(config).fetch() }
            if (generation != customModelsGeneration) return@launch
            customModelsLoading = false
            customModels = result.models
            customModelsError = result.error
        }
    }

    fun ensureExchangeRate(force: Boolean = false) {
        val current = exchangeRate
        if (!force && current?.valid == true && System.currentTimeMillis() - current.fetchedAt < 60_000) return
        if (exchangeRateLoading) return
        exchangeRateLoading = true
        exchangeRateError = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { PolishExchangeRateClient.fetch() }
            exchangeRateLoading = false
            result.onSuccess { exchangeRate = it }.onFailure { exchangeRateError = it.message ?: "汇率获取失败" }
        }
    }

    fun refreshCatalog() {
        if (catalogChecking) return
        catalogChecking = true
        catalogError = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { catalogStore.refresh() }
            catalogChecking = false
            catalogError = result.error
        }
    }

    fun reload() {
        val read = repository.retryRead()
        scope.launch {
            configWriteFailed = read.await().isFailure
            resetEditorResults()
        }
    }

    fun selectConfig(id: String) {
        if (activeId == id || configurations.none { it.id == id }) return
        persistConfiguration { current ->
            val preferences = current.core.polish
            if (preferences.profiles.none { it.accountId == id }) current
            else current.copy(core = current.core.copy(polish = preferences.copy(activeId = id, auto = false)))
        }
    }

    fun updateTargetLanguage(value: String) {
        if (PolishPrompts.validateTargetLanguage(value) == null) updatePreferences { it.copy(targetLanguage = value) }
    }

    fun updateAppRules(value: Boolean) { updatePreferences { it.copy(appRulesEnabled = value) } }

    fun updateAppRule(application: String, scene: PolishScene?) {
        val key = application.trim().lowercase(java.util.Locale.ROOT)
        if (key.isBlank()) return
        updatePreferences { old -> old.copy(appRules = if (scene == null) old.appRules - key else old.appRules + (key to scene)) }
    }

    fun sceneFor(application: String?): PolishScene? {
        if (!appRulesEnabled) return null
        val key = application?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
        if (key.isNotBlank()) appRules[key]?.let { return it }
        return PolishScene.forApplication(application)
    }

    fun updateCustomRewrite(value: String) { updatePreferences { it.copy(customRewrite = value.take(2000)) } }

    fun updateHotwords(value: String) {
        repository.update { it.copy(lexicon = it.lexicon.copy(polishHotwords = value.take(1000))) }
    }

    fun updateStreamingPreview(value: Boolean) { updatePreferences { it.copy(streaming = value) } }

    fun updateAutoPolish(value: Boolean) {
        if (!value || ready) updatePreferences { it.copy(auto = value && it.activeId != null) }
    }

    private fun updatePreferences(change: (PolishPreferences) -> PolishPreferences) =
        repository.updateCore { it.copy(polish = change(it.polish)) }

    fun save(config: PolishConfig, activateIfUnselected: Boolean = true, onSaved: (String?) -> Unit = {}) {
        if (saving) return
        val error = config.validate()
        if (error != null) { onSaved(error); return }
        val url = canonicalPolishUrl(config.baseUrl) ?: run { onSaved("url"); return }
        val old = configurations.firstOrNull { it.id == config.id }
        if (old == null && configurations.size >= 32) { onSaved("limit"); return }
        val scope = AuthScope.Polish(config.provider, config.protocol, config.auth, url)
        persistConfiguration(onSaved) { current ->
            val before = current.core.polish
            val previous = current.account(config.id)
            if (previous != null && previous.scope !is AuthScope.Polish) return@persistConfiguration current
            val previousProfile = before.profiles.firstOrNull { it.accountId == config.id }
            val account = ServiceAccount(config.id, config.name.ifBlank { config.model }, scope, ServiceSecret.Key(config.key))
                .forEditedScope(previous)
            val profile = PolishProfile(config.id, config.model.trim(), config.apiVersion, config.maxTokensField, config.thinking,
                (previousProfile?.revision ?: 0L) + 1)
            val profiles = if (previousProfile == null) before.profiles + profile
                else before.profiles.map { if (it.accountId == config.id) profile else it }
            val active = before.activeId ?: config.id.takeIf { activateIfUnselected }
            val preferences = before.copy(profiles = profiles, activeId = active,
                auto = before.auto && before.activeId == active && active != config.id)
            val translation = current.core.translation
            val compatible = translation.accounts.filter { (provider, id) ->
                id != account.id || provider.endpoint(account.polishConfig(profile, eligibilityOnly = true)) != null
            }
            val asr = current.core.asr
            val asrAccounts = if (scope.allowsDeepSeekAsr) asr.accounts else asr.accounts.filterValues { it != account.id }
            current.copy(
                core = current.core.copy(polish = preferences, translation = translation.copy(accounts = compatible),
                    asr = asr.copy(accounts = asrAccounts)),
                accounts = current.accounts.filterNot { it.id == account.id } + account,
            )
        }
    }

    fun deleteConfig(id: String, onSaved: (String?) -> Unit = {}) {
        if (configurations.none { it.id == id }) return
        persistConfiguration(onSaved) { current ->
            val before = current.core.polish
            val active = before.activeId.takeUnless { it == id }
            val preferences = before.copy(profiles = before.profiles.filterNot { it.accountId == id },
                activeId = active, auto = before.auto && active != null)
            val translation = current.core.translation
            val asr = current.core.asr
            current.copy(
                core = current.core.copy(polish = preferences, translation = translation.copy(accounts = translation.accounts.filterValues { it != id }),
                    asr = asr.copy(accounts = asr.accounts.filterValues { it != id })),
                accounts = current.accounts.filterNot { it.id == id },
            )
        }
    }

    private fun persistConfiguration(onSaved: (String?) -> Unit = {}, change: (AppConfig) -> AppConfig) {
        if (saving) return
        saving = true
        writingConfigurations = true
        configWriteFailed = false
        val savingConfig = repository.update(change)
        scope.launch {
            val result = savingConfig.await()
            result.getOrNull()?.let { publish(it.config) }
            configWriteFailed = result.isFailure
            writingConfigurations = false
            saving = false
            onSaved(if (result.isSuccess) null else "write")
        }
    }

    fun testResultFor(config: PolishConfig): PolishTestState =
        if (testedConfig == config) testState else PolishTestState.Idle

    fun resetEditorResults() {
        invalidateCustomModels()
        testedConfig = null
        testState = PolishTestState.Idle
        testGeneration++
    }

    private fun requestAccount(config: PolishConfig): ServiceAccount? {
        val url = canonicalPolishUrl(config.baseUrl) ?: return null
        val committed = repository.committed?.config ?: return null
        val account = ServiceAccount(config.id, config.name, AuthScope.Polish(config.provider, config.protocol, config.auth, url),
            ServiceSecret.Key(config.key))
        return account.forEditedScope(committed.account(config.id))
    }

    fun test(config: PolishConfig) {
        if (testResultFor(config) == PolishTestState.Testing) return
        val generation = ++testGeneration
        testedConfig = config
        testState = if (config.validate() == null && requestAccount(config)?.secret != null) PolishTestState.Testing
            else PolishTestState.Failure(PolishFailure.MissingConfig)
        if (testState != PolishTestState.Testing) return
        scope.launch {
            val call = runCatching { beginCall(config, PolishCallPurpose.Test) }.getOrNull()
            val result = if (call == null) PolishCallResult.Failure(PolishFailure.Unknown, requestSent = false)
                else withContext(Dispatchers.IO) { PolishClient(config).test() }
            if (testGeneration == generation) {
                testState = when (result) {
                    is PolishCallResult.Success -> PolishTestState.Success(result.durationMillis)
                    is PolishCallResult.Failure -> PolishTestState.Failure(result.kind)
                }
            }
            if (call != null) runCatching { finishCall(call, result) }
        }
    }

    internal data class CallAccounting(
        val row: PolishUsageEntity,
        val catalog: PolishCatalog?,
        val catalogProvider: String?,
        val purpose: PolishCallPurpose,
    )

    suspend fun beginCall(config: PolishConfig, purpose: PolishCallPurpose): CallAccounting {
        catalogStore.initialize()
        val catalog = catalogState.value?.first
        val row = withContext(Dispatchers.IO) { usageStore.begin(config, purpose) }
        return CallAccounting(row, catalog, config.officialCatalogProvider, purpose)
    }

    suspend fun finishCall(call: CallAccounting, result: PolishCallResult, cancelled: Boolean = false) {
        val outcome = when (result) {
            is PolishCallResult.Success -> "success"
            is PolishCallResult.Failure -> if (!result.requestSent) "unsent" else result.kind.name.lowercase()
        }
        withContext(Dispatchers.IO) {
            val usage = when (result) {
                is PolishCallResult.Success -> result.usage
                is PolishCallResult.Failure -> result.usage
            }
            val responseModel = when (result) {
                is PolishCallResult.Success -> result.responseModel
                is PolishCallResult.Failure -> result.responseModel
            }
            val price = PolishPricing.estimate(
                call.catalog, usage, call.catalogProvider,
                responseModel ?: call.row.requestModel, call.purpose, atMillis = call.row.startedAt,
            )
            usageStore.finish(call.row.callId, result, if (cancelled && outcome != "unsent") "cancelled" else outcome, price, responseModel)
        }
        usageChanges.update { it + 1 }
    }

    suspend fun usageReport(days: Int, purpose: String? = null, configId: String? = null,
                            model: String? = null, page: Int = 0, includeDetails: Boolean = true): PolishUsageReport {
        val zone = java.time.ZoneId.systemDefault()
        val since = java.time.LocalDate.now(zone).minusDays((days - 1).coerceAtLeast(0).toLong())
            .atStartOfDay(zone).toInstant().toEpochMilli()
        return usageStore.report(since, purpose, configId, model, page, includeDetails)
    }

    fun clearStats() {
        scope.launch {
            withContext(Dispatchers.IO) { usageStore.clear() }
            usageChanges.update { it + 1 }
        }
    }
}

internal fun PolishFailure.userMessage(): String = when (this) {
    PolishFailure.MissingConfig -> "未配置服务"
    PolishFailure.Unauthorized -> "凭据被拒绝"
    PolishFailure.RateLimited -> "请求过于频繁"
    PolishFailure.Timeout -> "请求超时"
    PolishFailure.Network -> "网络不可用"
    PolishFailure.Server -> "服务端错误"
    PolishFailure.InvalidResponse -> "响应格式无效"
    PolishFailure.Truncated -> "响应被截断"
    PolishFailure.Refused -> "模型拒绝了请求"
    PolishFailure.TooLarge -> "响应过长"
    PolishFailure.Unknown -> "未知错误"
}
