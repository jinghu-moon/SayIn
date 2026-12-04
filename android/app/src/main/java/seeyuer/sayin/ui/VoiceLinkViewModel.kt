package seeyuer.sayin.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.snapshotFlow
import seeyuer.sayin.data.AutoSendDestination
import seeyuer.sayin.quick.RecordingService
import seeyuer.sayin.data.VoiceLinkRepository
import seeyuer.sayin.data.ReceptionScope
import seeyuer.sayin.data.receptionScope
import seeyuer.sayin.data.clearTargetBusy

internal class VoiceLinkViewModel(
    application: Application,
    val repository: VoiceLinkRepository,
    val speaking: SpeakSession,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, VoiceLinkRepository(application), SpeakSession(application))
    private val foregroundOwners = mutableSetOf<Any>()
    init {
        speaking.onSendReady = { scope, destination -> send(scope, destination) }
        speaking.requestMicrophoneService = { generation ->
            try { ContextCompat.startForegroundService(application, RecordingService.intent(application, generation)) }
            catch (_: Exception) { speaking.microphoneServiceFailed(generation) }
        }
        viewModelScope.launch { repository.state.collect { speaking.updateReceiver(it) } }
        viewModelScope.launch { speaking.recognition.state.collect { refreshConnection() } }
        speaking.draftRestoring = true
        val initialDraftId = speaking.draftId
        viewModelScope.launch {
            try {
                val saved = repository.loadSpeakingDraft()
                if (saved != null && speaking.draftId == initialDraftId) speaking.restore(saved)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { speaking.draftStorageIssue = true; return@launch }
            finally { speaking.draftRestoring = false }
            snapshotFlow { speaking.savedState }.collectLatest { saved ->
                delay(150)
                if (saved == speaking.savedState) repository.saveSpeakingDraft(saved)
            }
        }
    }
    fun foreground(owner: Any, active: Boolean) {
        if (active) foregroundOwners.add(owner) else foregroundOwners.remove(owner)
        refreshConnection()
    }
    private fun refreshConnection() {
        repository.foreground(foregroundOwners.isNotEmpty() || speaking.recognition.state.value.busy)
    }
    fun send() {
        val scope = speaking.receiver.receptionScope ?: return
        send(scope, null)
    }

    fun sendSelection() {
        val scope = speaking.receiver.receptionScope ?: return
        send(scope, null, selectionOnly = true)
    }

    private fun send(scope: ReceptionScope, destination: AutoSendDestination?, selectionOnly: Boolean = false) {
        if (repository.state.value.clearTargetBusy) return
        if (!speaking.markSubmitted(scope, destination, repository.state.value, selectionOnly)) return
        repository.send(speaking.savedState, scope, destination)
    }
    override fun onCleared() { speaking.close(); repository.close() }
}
