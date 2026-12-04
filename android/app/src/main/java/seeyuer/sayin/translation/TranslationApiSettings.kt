package seeyuer.sayin.translation

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import seeyuer.sayin.config.ConfigStoreState
import seeyuer.sayin.config.ServiceAccount
import seeyuer.sayin.config.userConfiguration

internal class TranslationApiCredentials private constructor(
    val provider: CloudTranslationProvider,
    val key: String,
    val region: String,
    val revision: String,
) {

    companion object {
        private val regionPattern = Regex("[a-z][a-z0-9]{0,63}")

        fun create(
            provider: CloudTranslationProvider,
            key: String,
            region: String = "",
            revision: String = UUID.randomUUID().toString(),
        ): TranslationApiCredentials? {
            require(provider.usesDedicatedKey)
            val apiKey = key.trim()
            val location = region.trim().lowercase()
            if (apiKey.length !in 1..256 || apiKey.any { it !in '!'..'~' }) return null
            if (location.isNotEmpty() && (provider != CloudTranslationProvider.Azure || !regionPattern.matches(location))) return null
            return TranslationApiCredentials(provider, apiKey, location, revision)
        }
    }
}

internal class TranslationApiSettings(
    context: Context,
    private val scope: CoroutineScope,
    private val provider: CloudTranslationProvider,
) {
    private val repository = context.userConfiguration
    private var writing by mutableStateOf(false)
    private var current by mutableStateOf<ConfigStoreState>(repository.state.value)
    private var selectedAccount by mutableStateOf<ServiceAccount?>(null)
    var credentials by mutableStateOf<TranslationApiCredentials?>(null)
        private set
    val busy get() = writing || current == ConfigStoreState.Loading
    val readFailed get() = current is ConfigStoreState.Unavailable

    init {
        scope.launch {
            repository.state.collect { state ->
                current = state
                val config = (state as? ConfigStoreState.Ready)?.envelope?.config
                val account = config?.account(config.core.translation.accounts[provider])
                if (account != selectedAccount) {
                    selectedAccount = account
                    credentials = account?.translationCredentials()
                }
            }
        }
    }

    fun save(value: TranslationApiCredentials?, onSaved: (Boolean) -> Unit) {
        require(value == null || value.provider == provider)
        if (busy || readFailed) return
        writing = true
        val save = repository.update { config ->
            val translation = config.core.translation
            val existingId = translation.accounts[provider]
            val previous = config.account(existingId)
            val account = value?.let {
                if (previous == null) ServiceAccount.from(it) else
                    ServiceAccount.from(it, previous.id).copy(name = previous.name).forEditedScope(previous)
            }
            val bindings = translation.accounts - provider + (account?.let { mapOf(provider to it.id) } ?: emptyMap())
            config.copy(
                core = config.core.copy(translation = translation.copy(accounts = bindings)),
                accounts = config.accounts.filterNot { it.id == existingId } + listOfNotNull(account),
            )
        }
        scope.launch {
            val result = save.await()
            writing = false
            onSaved(result.isSuccess)
        }
    }
}
