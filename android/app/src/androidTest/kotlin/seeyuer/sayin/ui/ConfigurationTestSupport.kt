package seeyuer.sayin.ui

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import seeyuer.sayin.config.AppConfig
import seeyuer.sayin.config.userConfiguration

internal fun awaitConfigurationWrites() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    runBlocking { instrumentation.targetContext.userConfiguration.readCommittedSnapshot().await().getOrThrow() }
    instrumentation.waitForIdleSync()
}

internal fun resetIsolatedConfiguration() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    check(context.packageName == "seeyuer.sayin.imagetest")
    runBlocking { context.userConfiguration.update { AppConfig() }.await().getOrThrow() }
    instrumentation.waitForIdleSync()
}
