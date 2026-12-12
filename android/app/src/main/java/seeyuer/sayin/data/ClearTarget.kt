package seeyuer.sayin.data

internal const val CLEAR_TARGET_CHECK_TIMEOUT_MS = 5_000L

internal enum class DesktopInputAction(val frame: String) {
    Clear("input.clear"),
    Submit("input.submit"),
}

internal enum class ClearTargetPhase {
    Checking, Ready, Executing, Cleared, ClearRequested, SubmitRequested, Empty, Rejected, Unknown, Uncertain,
}

internal data class ClearTargetState(
    val id: String,
    val phase: ClearTargetPhase,
    val reason: String? = null,
    val application: String? = null,
    val expiresAt: Long = 0L,
    val action: DesktopInputAction = DesktopInputAction.Clear,
)

internal val ClientState.clearTargetBusy: Boolean
    get() = clearTarget?.phase in setOf(ClearTargetPhase.Checking, ClearTargetPhase.Ready, ClearTargetPhase.Executing)

internal fun ClientState.supports(action: DesktopInputAction): Boolean = when (action) {
    DesktopInputAction.Clear -> clearTargetSupported
    DesktopInputAction.Submit -> submitTargetSupported
}

internal fun ClientState.clearTargetCheckBlock(expectedScope: ReceptionScope?, action: DesktopInputAction): String? = when {
    !storageHealthy -> "STORAGE_UNAVAILABLE"
    clearTarget?.phase == ClearTargetPhase.Executing || imageBusy || imagePreparing -> "CLEAR_BUSY"
    !supports(action) || receptionScope == null -> "CLEAR_PAUSED"
    receptionScope != expectedScope -> "CLEAR_CHANGED"
    else -> null
}
