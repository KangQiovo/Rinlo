package io.github.kangqiovo.rinlo

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A failed teardown step must not skip the other resources or the SDK close. */
internal class LoginCleanup {
    private var succeeded = true

    inline fun step(action: () -> Unit) {
        try {
            action()
        } catch (_: Exception) {
            succeeded = false
        } catch (_: LinkageError) {
            succeeded = false
        }
    }

    suspend fun closeSession(
        close: suspend () -> Unit,
        onClosed: () -> Unit,
        detach: suspend LoginCleanup.() -> Unit,
    ): Boolean {
        withContext(NonCancellable) {
            try {
                step { detach() }
            } finally {
                // Only LoginSessionOwner.close may release the store. Leave the owner in
                // place on failure, even when this is the last Activity going away.
                step {
                    close()
                    onClosed()
                }
            }
        }
        // A cancelled switch must never proceed to the next login after teardown.
        currentCoroutineContext().ensureActive()
        return succeeded
    }
}
