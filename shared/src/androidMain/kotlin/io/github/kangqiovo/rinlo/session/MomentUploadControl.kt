package io.github.kangqiovo.rinlo.session

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** One publication, including its independent session transfer and Ktor body writer. */
class MomentUploadControl : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<MomentUploadControl>

    private enum class State { RUNNING, PAUSED, STOPPED }
    private val state = MutableStateFlow(State.RUNNING)
    val running: Boolean get() = state.value == State.RUNNING

    fun pause() = state.compareAndSet(State.RUNNING, State.PAUSED)
    fun resume() = state.compareAndSet(State.PAUSED, State.RUNNING)
    fun stop() { state.value = State.STOPPED }

    suspend fun checkpoint() {
        currentCoroutineContext().ensureActive()
        if (running) return
        if (state.first { it != State.PAUSED } == State.STOPPED) throw CancellationException()
        currentCoroutineContext().ensureActive()
    }
}
