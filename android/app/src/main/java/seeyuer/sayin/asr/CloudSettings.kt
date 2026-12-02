package seeyuer.sayin.asr

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import seeyuer.sayin.SayInApplication

internal enum class CloudSettingsStatus { Loading, Ready, Saved, Testing, Tested, Saving, Clearing }
internal data class CloudSettingsState(
    val profiles: CloudProfiles = CloudProfiles(),
    val status: CloudSettingsStatus = CloudSettingsStatus.Loading,
    val issue: CloudIssue? = null,
    val actionProvider: CloudProvider? = null,
) {
    val config: CloudConfiguration? = configFor(profiles.selected)
    val busy get() = status in setOf(CloudSettingsStatus.Loading, CloudSettingsStatus.Saving, CloudSettingsStatus.Testing, CloudSettingsStatus.Clearing)
    fun configFor(provider: CloudProvider): CloudConfiguration? = profiles.credentialsFor(provider)
        ?.let { CloudConfiguration(it, profiles.hotwords, provider) }
}

internal class CloudSettings(application: Application) : AndroidViewModel(application) {
    private val store = CloudConfigurationStore(application)
    val costs = (application as SayInApplication).cloudCosts
    private val scope get() = viewModelScope
    private val mutableState = MutableStateFlow(CloudSettingsState())
    val state = mutableState.asStateFlow()
    init {
        scope.launch {
            try {
                val profiles = withContext(Dispatchers.IO) { store.load() } ?: CloudProfiles()
                mutableState.value = CloudSettingsState(profiles, CloudSettingsStatus.Ready)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutableState.value = CloudSettingsState(status = CloudSettingsStatus.Ready, issue = CloudIssue.Storage) }
        }
    }
    fun saveCredentials(provider: CloudProvider, build: () -> CloudCredentials) {
        val snapshot = mutableState.value
        if (snapshot.busy || snapshot.issue == CloudIssue.Storage) return
        val next = try {
            when (val credentials = build()) {
                is DoubaoCredentials -> snapshot.profiles.copy(doubao = credentials)
                is QwenCredentials -> snapshot.profiles.copy(qwen = credentials)
                is TencentCredentials -> snapshot.profiles.copy(tencent = credentials)
            }
        } catch (_: IllegalArgumentException) {
            mutableState.value = snapshot.copy(issue = CloudIssue.Configuration, actionProvider = provider)
            return
        }
        persist(next, provider = provider)
    }
    fun select(provider: CloudProvider) {
        val profiles = mutableState.value.profiles
        if (provider != profiles.selected) persist(profiles.copy(selected = provider))
    }
    fun saveHotwords(text: String) {
        val words = try { parseHotwords(text) } catch (_: IllegalArgumentException) {
            mutableState.value = mutableState.value.copy(issue = CloudIssue.Configuration, actionProvider = null)
            return
        }
        persist(mutableState.value.profiles.copy(hotwords = words))
    }
    private fun persist(profiles: CloudProfiles, status: CloudSettingsStatus = CloudSettingsStatus.Saving, provider: CloudProvider? = null) {
        val snapshot = mutableState.value
        if (snapshot.busy || snapshot.issue == CloudIssue.Storage) return
        mutableState.value = snapshot.copy(status = status, issue = null, actionProvider = provider)
        scope.launch {
            try {
                withContext(Dispatchers.IO) { store.save(profiles) }
                mutableState.value = CloudSettingsState(profiles, if (status == CloudSettingsStatus.Clearing) CloudSettingsStatus.Ready
                    else CloudSettingsStatus.Saved, actionProvider = provider)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutableState.value = snapshot.copy(status = CloudSettingsStatus.Ready, issue = CloudIssue.Storage) }
        }
    }
    fun clear(provider: CloudProvider) {
        val snapshot = mutableState.value
        if (snapshot.busy) return
        if (snapshot.issue != CloudIssue.Storage) {
            val profiles = snapshot.profiles
            val next = when (provider) {
                CloudProvider.Doubao -> profiles.copy(doubao = null)
                CloudProvider.Qwen -> profiles.copy(qwen = null)
                CloudProvider.Tencent, CloudProvider.TencentGeneral -> profiles.copy(tencent = null)
            }
            persist(next, CloudSettingsStatus.Clearing, provider)
            return
        }
        mutableState.value = mutableState.value.copy(status = CloudSettingsStatus.Clearing, issue = null)
        scope.launch {
            try {
                withContext(Dispatchers.IO) { store.clear() }
                mutableState.value = CloudSettingsState(status = CloudSettingsStatus.Ready)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutableState.value = mutableState.value.copy(status = CloudSettingsStatus.Ready, issue = CloudIssue.Storage) }
        }
    }
    /** No permission or microphone: tests a one-second silent stream, never sends to the desktop. */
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
