package seeyuer.sayin.data

/** The repository's mailbox owns retries across target switches. */
internal class PairReconnectPolicy {
    private val attempts = mutableMapOf<Pair<String, String>, Int>()
    private val rejected = mutableSetOf<Pair<String, String>>()

    fun nextDelay(hostId: String, pairId: String): Long? {
        val key = hostId to pairId
        if (!canConnect(hostId, pairId)) return null
        val rounds = (attempts[key] ?: 0) + 1
        attempts[key] = rounds
        return when (rounds) {
            1 -> 1_000L
            2 -> 2_000L
            else -> null
        }
    }

    fun canConnect(hostId: String, pairId: String): Boolean =
        !isRejected(hostId, pairId) && (attempts[hostId to pairId] ?: 0) < 3

    fun isRejected(hostId: String, pairId: String): Boolean = (hostId to pairId) in rejected

    fun reject(hostId: String, pairId: String) {
        rejected.add(hostId to pairId)
    }

    fun reset(hostId: String, pairId: String) {
        attempts.remove(hostId to pairId)
    }

    fun forget(hostId: String, pairId: String) {
        reset(hostId, pairId)
        rejected.remove(hostId to pairId)
    }
}

internal fun <T : Any> hotPairIds(current: T, previous: T?, previousUnresolved: Boolean): List<T> =
    if (previousUnresolved && previous != null && previous != current) listOf(current, previous)
    else listOf(current)
