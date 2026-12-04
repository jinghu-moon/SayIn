package seeyuer.sayin

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import seeyuer.sayin.ui.DraftTextAppearance
import seeyuer.sayin.ui.DraftTools
import seeyuer.sayin.ui.VoiceLinkViewModel
import seeyuer.sayin.asr.CloudCostStore
import seeyuer.sayin.asr.CloudSettings
import seeyuer.sayin.config.AppConfigRepository
import seeyuer.sayin.config.EncryptedConfigFile
import seeyuer.sayin.data.PhraseLibrary
import seeyuer.sayin.designsystem.Appearance

/** Main and quick Activities share exactly one repository, draft and microphone owner. */
class SayInApplication : Application(), ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
    private val models by lazy { ViewModelProvider(this, ViewModelProvider.AndroidViewModelFactory.getInstance(this)) }
    private var initializedModel: VoiceLinkViewModel? = null
    internal val model get() = models[VoiceLinkViewModel::class.java].also { initializedModel = it }
    internal val cloudCosts by lazy { CloudCostStore(this) }
    internal val cloudSettings get() = models[CloudSettings::class.java]

    private val configurationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val configuration by lazy { AppConfigRepository(EncryptedConfigFile(this), configurationScope) }

    /** One encrypted quick-phrase library for the full page and the quick card. */
    internal lateinit var phrases: PhraseLibrary
        private set

    override fun onCreate() {
        super.onCreate()
        Appearance.bind(this, configurationScope)
        DraftTools.bind(this, configurationScope)
        DraftTextAppearance.bind(this, configurationScope)
        phrases = PhraseLibrary(configuration, configurationScope).apply { start() }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL) initializedModel?.speaking?.releaseTranslation()
    }
}
