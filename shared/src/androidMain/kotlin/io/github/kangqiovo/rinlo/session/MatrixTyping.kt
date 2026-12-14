package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.UserId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transformWhile

/** One Matrix typing update. A newer update replaces this flow, including its expiry.
 * Only observe members actually listed as typing. Rejoining cannot revive an old signal. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun typingWhileJoined(
    participants: Iterable<UserId>, owner: UserId, peer: UserId?, timeoutMillis: Long,
    joined: (UserId) -> Flow<Boolean>,
): Flow<Boolean> {
    val visible = if (peer != null) {
        if (peer == owner || peer !in participants) return flowOf(false)
        flowOf(true)
    } else {
        val members = participants.filter { it != owner && it.domain == owner.domain }.distinct()
        if (members.isEmpty()) return flowOf(false)
        combine(members.map { id ->
            joined(id).transformWhile { present ->
                emit(present)
                present
            }
        }) { states -> states.any { it } }
    }
    return flow {
        emit(true)
        delay(timeoutMillis)
        emit(false)
    }.flatMapLatest { active -> if (active) visible else flowOf(false) }.distinctUntilChanged()
}
