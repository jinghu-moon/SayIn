package seeyuer.sayin.designsystem

import kotlinx.serialization.Serializable

import android.content.Context
import androidx.annotation.StringRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import seeyuer.sayin.R
import seeyuer.sayin.config.observe
import seeyuer.sayin.config.updateCore
import seeyuer.sayin.config.userConfiguration

@Serializable
enum class AppearanceMode(@StringRes val labelRes: Int) {
    LIGHT(R.string.appearance_light),
    DARK(R.string.appearance_dark),
    SYSTEM(R.string.appearance_system),
}

/** Process-wide appearance selection from the committed configuration. */
object Appearance {
    lateinit var mode: StateFlow<AppearanceMode>
        private set

    internal fun bind(context: Context, scope: CoroutineScope) {
        mode = context.userConfiguration.observe(scope, AppearanceMode.SYSTEM) { it.core.ui.appearance }
    }

    fun set(context: Context, mode: AppearanceMode) {
        context.userConfiguration.updateCore { it.copy(ui = it.ui.copy(appearance = mode)) }
    }
}
