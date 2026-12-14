package io.github.kangqiovo.rinlo.session

enum class HistoryVerificationPhase {
    WAITING, REQUEST, COMPARE, SYNCING, FINISHED, CONFIRMED, FAILED, MISMATCH, NO_DEVICE, NO_BACKUP,
    NOT_READY, TIMED_OUT, SYNC_PENDING, PEER_STOPPED,
}

/** Ephemeral presentation only. Equality is deliberately by reference so an old sheet cannot accept a new request. */
class HistoryVerificationStep internal constructor(
    val phase: HistoryVerificationPhase,
    val device: String? = null,
    val numbers: List<Int> = emptyList(),
    val minimized: Boolean = false,
    val incoming: Boolean = false,
) {
    val isProgress get() = phase == HistoryVerificationPhase.WAITING || phase == HistoryVerificationPhase.SYNCING
    val canRetry get() = !incoming && when (phase) {
        HistoryVerificationPhase.FAILED, HistoryVerificationPhase.MISMATCH, HistoryVerificationPhase.NO_DEVICE,
        HistoryVerificationPhase.NOT_READY, HistoryVerificationPhase.TIMED_OUT, HistoryVerificationPhase.SYNC_PENDING,
        HistoryVerificationPhase.PEER_STOPPED -> true
        else -> false
    }

    internal val blocksInvitation get() = isProgress || phase == HistoryVerificationPhase.REQUEST ||
        phase == HistoryVerificationPhase.COMPARE

    internal fun progress(minimize: Boolean): HistoryVerificationStep {
        check(isProgress)
        return HistoryVerificationStep(phase, minimized = minimize, incoming = incoming)
    }

    companion object {
        fun waiting() = HistoryVerificationStep(HistoryVerificationPhase.WAITING)
    }

    override fun toString() = "HistoryVerificationStep($phase)"
}
