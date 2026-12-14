package io.github.kangqiovo.rinlo.session

/** Owned by a single host call. Rotate before suspension: superseding a slow broadcast must
 * not keep serving the same prefix. Only a complete Olm acknowledgement spends a retry. */
class GroupInvitationRounds {
    private val queue = linkedSetOf<String>()
    private val confirmed = mutableSetOf<String>()
    private val repeated = mutableSetOf<String>()

    fun order(users: Set<String>, ringing: Set<String>): List<String> {
        queue.retainAll(users)
        queue.addAll(users)
        return queue.sortedBy {
            when {
                it !in ringing -> 2
                it in confirmed -> 1
                else -> 0
            }
        }
    }

    fun begin(page: List<String>, seconds: Int): Set<String> {
        for (user in page) if (queue.remove(user)) queue.add(user)
        if (seconds <= 0) return emptySet()
        return page.filterTo(linkedSetOf()) { it !in confirmed || seconds <= 23 && it !in repeated }
    }

    fun acknowledged(wake: Set<String>) {
        for (user in wake) if (!confirmed.add(user)) repeated.add(user)
    }
}

/** A successful subset must still be woken, but cannot confirm the whole signal. */
internal class GroupSignalReceipts(private val requested: Set<String>) {
    private val reached = mutableSetOf<String>()
    private var partial = false

    fun record(expected: Collection<Pair<String, String>>, actual: Map<String, Set<String>>) {
        for ((user, device) in expected) {
            if (device in actual[user].orEmpty()) reached.add(user) else partial = true
        }
    }

    fun complete() = !partial && requested.isNotEmpty() && reached.containsAll(requested)
}
