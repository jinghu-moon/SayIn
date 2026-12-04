package seeyuer.sayin.data

internal const val CLEAR_TARGET_CHECK_TIMEOUT_MS = 5_000L

internal enum class ClearTargetPhase {
    Checking, Ready, Executing, Cleared, Empty, Rejected, Unknown, Uncertain,
}

internal data class ClearTargetState(
    val id: String,
    val phase: ClearTargetPhase,
    val reason: String? = null,
    val application: String? = null,
    val expiresAt: Long = 0L,
)

internal val ClientState.clearTargetBusy: Boolean
    get() = clearTarget?.phase in setOf(ClearTargetPhase.Checking, ClearTargetPhase.Ready, ClearTargetPhase.Executing)

internal fun ClientState.clearTargetCheckBlock(expectedScope: ReceptionScope?): String? = when {
    !storageHealthy -> "STORAGE_UNAVAILABLE"
    clearTarget?.phase == ClearTargetPhase.Executing || imageBusy || imagePreparing -> "CLEAR_BUSY"
    !clearTargetSupported || receptionScope == null -> "CLEAR_PAUSED"
    receptionScope != expectedScope -> "CLEAR_CHANGED"
    else -> null
}
