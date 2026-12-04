package seeyuer.sayin.config

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class ConfigIssue { MissingKey, MissingFile, InvalidFile, Storage, Readback, InvalidSettings, Stale, Busy, Unsaved }

internal class ConfigException(val issue: ConfigIssue) : Exception(issue.name)

internal sealed interface ConfigStoreState {
    data object Loading : ConfigStoreState
    data class Ready(val envelope: ConfigEnvelope, val cleanupPending: Boolean) : ConfigStoreState
    data class Unavailable(val issue: ConfigIssue) : ConfigStoreState
}

/** Called by the repository with its lock held, on the storage dispatcher. */
internal interface ConfigPersistence {
    fun loadOrCreate(): ConfigEnvelope
    fun commit(before: ConfigEnvelope, after: ConfigEnvelope)
    fun reset(): ConfigEnvelope
    fun cleanRetiredStorage(current: ConfigEnvelope): Boolean
}

internal class AppConfigRepository(
    private val storage: ConfigPersistence,
    private val applicationScope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val lock = Mutex()
    private val mutableState = MutableStateFlow<ConfigStoreState>(ConfigStoreState.Loading)
    val state = mutableState.asStateFlow()
    val committed get() = (state.value as? ConfigStoreState.Ready)?.envelope

    private val mutableWriteIssue = MutableStateFlow<ConfigIssue?>(null)
    val writeIssue = mutableWriteIssue.asStateFlow()

    init { retryRead() }

    fun retryRead() = submit {
        try {
            readAndPublish()
        } catch (error: ConfigException) {
            mutableState.value = ConfigStoreState.Unavailable(error.issue)
            throw error
        }
    }

    /** Admission happens at the call site. Losing a UI waiter does not cancel an admitted write. */
    fun update(transform: (AppConfig) -> AppConfig) = submit(reportWriteFailure = true) {
        val ready = requireReady()
        write(ready, transform(ready.envelope.config))
    }

    fun readCommittedSnapshot() = submit { requireReady().envelope }

    fun readExportSnapshot(allowLastSaved: Boolean) = submit {
        if (!allowLastSaved && writeIssue.value != null) throw ConfigException(ConfigIssue.Unsaved)
        requireReady().envelope
    }

    fun apply(base: ConfigVersion, config: AppConfig, canApply: () -> Boolean) = submit {
        val ready = requireReady()
        if (ready.envelope.version != base) throw ConfigException(ConfigIssue.Stale)
        if (!canApply()) throw ConfigException(ConfigIssue.Busy)
        write(ready, config)
    }

    fun resetUnavailable(canReset: () -> Boolean) = submit {
        try {
            readAndPublish()
        } catch (error: ConfigException) {
            mutableState.value = ConfigStoreState.Unavailable(error.issue)
            if (!canReset()) throw ConfigException(ConfigIssue.Busy)
            val (envelope, clean) = withContext(io) {
                val fresh = storage.reset()
                fresh to storage.cleanRetiredStorage(fresh)
            }
            publish(envelope, clean)
        }
    }

    fun acknowledgeWriteIssue() { mutableWriteIssue.value = null }

    private fun requireReady(): ConfigStoreState.Ready = when (val cached = state.value) {
        is ConfigStoreState.Ready -> cached
        is ConfigStoreState.Unavailable -> throw ConfigException(cached.issue)
        ConfigStoreState.Loading -> throw ConfigException(ConfigIssue.Storage)
    }

    private suspend fun readAndPublish(): ConfigEnvelope {
        val (loaded, clean) = withContext(io) {
            val envelope = storage.loadOrCreate()
            envelope to storage.cleanRetiredStorage(envelope)
        }
        return publish(loaded, clean)
    }

    private fun publish(envelope: ConfigEnvelope, clean: Boolean): ConfigEnvelope {
        mutableState.value = ConfigStoreState.Ready(envelope, cleanupPending = !clean)
        mutableWriteIssue.value = null
        return envelope
    }

    private suspend fun write(ready: ConfigStoreState.Ready, proposed: AppConfig): ConfigEnvelope {
        val before = ready.envelope
        val config = withContext(io) { proposed.validatedSnapshot() }
        if (config == before.config) return before
        if (before.version.revision == Long.MAX_VALUE) throw ConfigException(ConfigIssue.InvalidSettings)
        val after = before.copy(version = before.version.copy(revision = before.version.revision + 1), config = config)
        try {
            withContext(io) { storage.commit(before, after) }
        } catch (error: ConfigException) {
            if (error.issue == ConfigIssue.Readback) mutableState.value = ConfigStoreState.Unavailable(error.issue)
            throw error
        }
        mutableState.value = ready.copy(envelope = after)
        return after
    }

    private fun <T> submit(reportWriteFailure: Boolean = false, block: suspend () -> T): Deferred<Result<T>> =
        applicationScope.async(start = CoroutineStart.UNDISPATCHED) {
            lock.withLock {
                try {
                    Result.success(block())
                } catch (error: CancellationException) {
                    throw error
                } catch (error: ConfigException) {
                    if (reportWriteFailure) mutableWriteIssue.value = error.issue
                    Result.failure(error)
                } catch (_: IllegalArgumentException) {
                    val error = ConfigException(ConfigIssue.InvalidSettings)
                    if (reportWriteFailure) mutableWriteIssue.value = error.issue
                    Result.failure(error)
                } catch (_: seeyuer.sayin.data.PhraseLibraryOverflow) {
                    val error = ConfigException(ConfigIssue.InvalidSettings)
                    if (reportWriteFailure) mutableWriteIssue.value = error.issue
                    Result.failure(error)
                }
            }
        }
}
