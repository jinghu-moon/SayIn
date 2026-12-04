package seeyuer.sayin.config

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.PersistableBundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import seeyuer.sayin.SayInApplication
import seeyuer.sayin.ui.localization.AppLanguage
import seeyuer.sayin.ui.localization.AppLanguages

internal enum class ConfigurationTransferStep { Home, Export, Import, Preview, Done }
internal enum class ConfigurationTransferError { FileType, Version, TooLarge, Password, Authentication, InvalidPayload, Read, Write, PartialFile, Storage, Busy, UnsupportedLanguage, Stale, Unsaved }

internal class ConfigurationTransferViewModel(
    private val application: Application,
    private val saved: SavedStateHandle,
) : AndroidViewModel(application) {
    private val repository = application.userConfiguration
    private val session get() = (application as SayInApplication).model.speaking
    private val resolver get() = application.contentResolver
    val configuration = repository.state
    val writeIssue = repository.writeIssue
    var step by mutableStateOf(when (val restored = saved.get<String>("step")?.let(ConfigurationTransferStep::valueOf)) {
        ConfigurationTransferStep.Preview -> ConfigurationTransferStep.Import
        null -> ConfigurationTransferStep.Home
        else -> restored
    })
        private set
    var busy by mutableStateOf(false)
        private set
    var choosingFile by mutableStateOf(false)
        private set
    var error by mutableStateOf<ConfigurationTransferError?>(null)
        private set
    var password by mutableStateOf("")
    var confirmPassword by mutableStateOf("")
    var includeKeys by mutableStateOf(true)
    var includeLexicon by mutableStateOf(false)
    var exportSavedVersion by mutableStateOf(false)
    var displayFileName by mutableStateOf<String?>(null)
        private set
    var plan by mutableStateOf<ConfigurationImportPlan?>(null)
        private set
    private var pendingFile by mutableStateOf<ByteArray?>(null)
    private var unlocked: PortableConfiguration? = null
    private var pendingExport: ByteArray? = null
    val fileSelected get() = pendingFile != null
    val missingKeyCount get() = saved.get<Int>("missingKeys") ?: 0
    val missingModelCount get() = saved.get<Int>("missingModels") ?: 0
    val languageFailed get() = saved.get<Boolean>("languageFailed") == true
    val importedResult get() = saved.get<Boolean>("imported") == true
    val validPassword get() = PortableConfigCodec.normalizePassword(password) != null
    val passwordsMatch get() = validPassword &&
        PortableConfigCodec.normalizePassword(password) == PortableConfigCodec.normalizePassword(confirmPassword)
    val secretCount get() = repository.committed?.config?.accounts?.count { it.secret != null } ?: 0

    fun show(step: ConfigurationTransferStep) {
        if (busy || choosingFile) return
        clearInputs()
        if (this.step == ConfigurationTransferStep.Done) {
            saved.remove<Boolean>("imported")
            saved.remove<Int>("missingKeys")
            saved.remove<Int>("missingModels")
            saved.remove<Boolean>("languageFailed")
        }
        displayFileName = null
        error = null
        exportSavedVersion = false
        if (step == ConfigurationTransferStep.Export) {
            includeKeys = true
            includeLexicon = false
        }
        moveTo(step)
    }

    fun returnToImport() {
        if (busy || choosingFile) return
        plan = null
        unlocked = null
        error = null
        moveTo(ConfigurationTransferStep.Import)
    }

    fun generatePassword() {
        if (busy) return
        val value = PortableConfigCodec.generatePassword()
        password = value
        confirmPassword = value
        val clip = ClipData.newPlainText("SayIn", value)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        application.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    }

    fun beginExport(filename: String, chooseLocation: (String) -> Unit) {
        if (busy || choosingFile || !exportSavedVersion && writeIssue.value != null) return
        val pass = PortableConfigCodec.normalizePassword(password) ?: return
        if (pass != PortableConfigCodec.normalizePassword(confirmPassword)) return
        val language = AppLanguages.current() ?: run { error = ConfigurationTransferError.UnsupportedLanguage; return }
        val snapshot = repository.readExportSnapshot(exportSavedVersion)
        val withKeys = includeKeys
        val withLexicon = includeLexicon
        runOperation {
            val current = snapshot.await().getOrThrow()
            pendingExport = withContext(Dispatchers.Default) {
                PortableConfigCodec.encrypt(PortableConfiguration.from(current.config, language.tag, withKeys, withLexicon,
                    System.currentTimeMillis()), pass)
            }
            launchPicker { chooseLocation(filename) }
        }
    }

    fun chooseImport(open: () -> Unit) {
        if (busy || choosingFile) return
        error = null
        launchPicker(open)
    }

    private fun launchPicker(open: () -> Unit) {
        choosingFile = true
        try { open() }
        catch (_: android.content.ActivityNotFoundException) {
            choosingFile = false
            pendingExport?.fill(0)
            pendingExport = null
            error = ConfigurationTransferError.Read
        }
    }

    fun saveExport(uri: Uri?) {
        choosingFile = false
        val bytes = pendingExport
        pendingExport = null
        if (uri == null) { bytes?.fill(0); return }
        if (bytes == null) {
            error = ConfigurationTransferError.Write
            return
        }
        runOperation {
            withContext(Dispatchers.IO) {
                var name: String? = null
                try {
                    name = displayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/')?.take(256)
                    resolver.openOutputStream(uri, "wt")?.use { output -> output.write(bytes) } ?: throw IOException()
                    withContext(Dispatchers.Main.immediate) { displayFileName = name }
                } catch (error: CancellationException) { throw error }
                catch (_: Exception) {
                    val removed = runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)
                    withContext(Dispatchers.Main.immediate) { displayFileName = name.takeUnless { removed } }
                    throw TransferException(if (removed) ConfigurationTransferError.Write else ConfigurationTransferError.PartialFile)
                } finally { bytes.fill(0) }
            }
            clearInputs()
            saved["imported"] = false
            moveTo(ConfigurationTransferStep.Done)
        }
    }

    fun openImport(uri: Uri?) {
        choosingFile = false
        if (uri == null) return
        clearInputs()
        displayFileName = null
        moveTo(ConfigurationTransferStep.Import)
        runOperation {
            val (name, bytes) = withContext(Dispatchers.IO) {
                val name = displayName(uri)
                val bytes = resolver.openInputStream(uri)?.use(PortableConfigCodec::readFile) ?: throw IOException()
                name to bytes
            }
            displayFileName = name
            pendingFile = bytes
        }
    }

    fun unlock() {
        val bytes = pendingFile ?: return
        val pass = PortableConfigCodec.normalizePassword(password) ?: return
        val language = AppLanguages.current() ?: run { error = ConfigurationTransferError.UnsupportedLanguage; return }
        val snapshot = repository.readCommittedSnapshot()
        runOperation {
            val copy = bytes.copyOf()
            val opened = try { withContext(Dispatchers.Default) { PortableConfigCodec.decrypt(copy, pass) } }
            finally { copy.fill(0) }
            unlocked = opened
            password = ""
            val current = snapshot.await().getOrThrow()
            plan = createPlan(opened, current, language)
            moveTo(ConfigurationTransferStep.Preview)
        }
    }

    fun apply() {
        val currentPlan = plan ?: return
        if (busy) return
        if (!session.beginConfigurationApply()) { error = ConfigurationTransferError.Busy; return }
        val result = repository.apply(currentPlan.base, currentPlan.config) {
            // Version mismatch is reported by the repository. Treat changed external facts the same way.
            if (AppLanguages.current()?.tag != currentPlan.sourceLanguage || session.configurationModelIds != currentPlan.availableModels) {
                throw ConfigException(ConfigIssue.Stale)
            }
            true
        }
        session.finishConfigurationOperation(result)
        runOperation {
            val completed = result.await()
            val failure = completed.exceptionOrNull()
            if (failure is ConfigException && failure.issue == ConfigIssue.Stale) {
                val file = unlocked ?: throw failure
                val current = repository.readCommittedSnapshot().await().getOrThrow()
                val language = AppLanguages.current() ?: throw TransferException(ConfigurationTransferError.UnsupportedLanguage)
                plan = createPlan(file, current, language)
                throw failure
            }
            completed.getOrThrow()
            val nextLanguage = AppLanguage.entries.single { it.tag == currentPlan.targetLanguage }
            saved["imported"] = true
            saved["missingKeys"] = currentPlan.missingKeys
            saved["missingModels"] = currentPlan.unavailableModels.size
            saved["languageFailed"] = false
            clearInputs()
            moveTo(ConfigurationTransferStep.Done)
            if (nextLanguage != AppLanguages.current()) {
                saved["languageFailed"] = runCatching {
                    AppLanguages.select(nextLanguage)
                    AppLanguages.current() == nextLanguage
                }.getOrDefault(false).not()
            }
        }
    }

    private suspend fun createPlan(file: PortableConfiguration, current: ConfigEnvelope, language: AppLanguage): ConfigurationImportPlan {
        val models = session.configurationModelIds
        val catalog = session.localModels.catalog
        return withContext(Dispatchers.Default) {
            ConfigurationImportPlan.build(file, current, language.tag, models, catalog.defaultRecognitionId, catalog.defaultTranslationId)
        }
    }

    private fun runOperation(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        viewModelScope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: TransferException) { error = failure.kind }
            catch (failure: PortableConfigException) { error = ConfigurationTransferError.valueOf(failure.issue.name) }
            catch (failure: ConfigException) {
                error = when (failure.issue) {
                    ConfigIssue.Busy -> ConfigurationTransferError.Busy
                    ConfigIssue.Stale -> ConfigurationTransferError.Stale
                    ConfigIssue.Unsaved -> ConfigurationTransferError.Unsaved
                    else -> ConfigurationTransferError.Storage
                }
            }
            catch (_: SecurityException) { error = ConfigurationTransferError.Read }
            catch (_: IOException) { error = ConfigurationTransferError.Read }
            catch (_: java.security.GeneralSecurityException) { error = ConfigurationTransferError.Authentication }
            catch (_: IllegalArgumentException) { error = ConfigurationTransferError.InvalidPayload }
            finally { busy = false }
        }
    }

    private fun displayName(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0)?.take(256) else null
        }
    }.getOrNull()

    private fun moveTo(value: ConfigurationTransferStep) {
        saved["step"] = value.name
        step = value
    }

    private fun clearInputs() {
        password = ""
        confirmPassword = ""
        pendingFile?.fill(0)
        pendingFile = null
        plan = null
        unlocked = null
        pendingExport?.fill(0)
        pendingExport = null
    }

    override fun onCleared() { clearInputs() }

    private class TransferException(val kind: ConfigurationTransferError) : Exception(kind.name)
}
