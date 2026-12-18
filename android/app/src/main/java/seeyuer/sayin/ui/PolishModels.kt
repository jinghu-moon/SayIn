package seeyuer.sayin.ui

import seeyuer.sayin.polish.PolishFailure
import seeyuer.sayin.polish.PolishMode
import seeyuer.sayin.translation.GgufProgress

internal data class PolishTicket(
    val draftId: String,
    val version: Long,
    val start: Int,
    val end: Int,
    val sourceText: String,
) {
    fun matches(draftId: String, version: Long) = this.draftId == draftId && this.version == version
}

internal sealed interface PolishOutcome {
    data class Success(val mode: PolishMode, val durationMillis: Long) : PolishOutcome
    data object NoChange : PolishOutcome
    data class Failure(val kind: PolishFailure) : PolishOutcome
    data object Cancelled : PolishOutcome
}

internal data class PolishState(
    val running: Boolean = false,
    val outcome: PolishOutcome? = null,
    val confirmationPending: Boolean = false,
    val originalText: String? = null,
    val resultText: String? = null,
    val preview: String? = null,
    val progress: GgufProgress? = null,
) {
    val hasResult get() = outcome is PolishOutcome.Success
}
