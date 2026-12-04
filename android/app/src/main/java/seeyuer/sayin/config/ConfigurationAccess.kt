package seeyuer.sayin.config

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import seeyuer.sayin.SayInApplication

internal val Context.userConfiguration: AppConfigRepository
    get() = (applicationContext as SayInApplication).configuration

internal fun AppConfigRepository.updateCore(transform: (CoreConfig) -> CoreConfig) =
    update { it.copy(core = transform(it.core)) }

internal fun <T> AppConfigRepository.observe(scope: CoroutineScope, initial: T, select: (AppConfig) -> T) = state
    .map { if (it is ConfigStoreState.Ready) select(it.envelope.config) else initial }
    .stateIn(scope, SharingStarted.Eagerly, initial)

@Composable
internal fun AppConfigRepository.configForDisplay(): AppConfig? {
    val current by state.collectAsStateWithLifecycle()
    return (current as? ConfigStoreState.Ready)?.envelope?.config
}
