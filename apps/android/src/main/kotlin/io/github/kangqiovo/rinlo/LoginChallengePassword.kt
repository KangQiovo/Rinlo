package io.github.kangqiovo.rinlo

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Keeps one secret in memory and erases its private copy on replacement or clear. */
internal class LoginChallengePassword {
    private var value: CharArray? = null

    @Synchronized
    fun replace(password: CharArray) {
        value?.fill('\u0000')
        value = password.copyOf()
    }

    @Synchronized
    fun copy(): CharArray? = value?.copyOf()

    @Synchronized
    fun replace(text: String) {
        value?.fill('\u0000')
        value = text.toCharArray()
    }

    @Synchronized
    fun editableText(): String = value?.concatToString().orEmpty()

    @Synchronized
    fun isAvailable(): Boolean = value != null

    /** The gateway consumes its argument. A new password must not become reusable
     * when the user switches methods before the gateway confirms it. */
    suspend fun <T> requestApproval(
        password: CharArray, replacing: Boolean, request: suspend (CharArray) -> T,
    ): T {
        val submitted = if (replacing) password.copyOf() else password
        return try {
            val result = request(submitted)
            currentCoroutineContext().ensureActive()
            if (replacing) replace(password)
            result
        } finally {
            submitted.fill('\u0000')
            password.fill('\u0000')
        }
    }

    @Synchronized
    fun clear() {
        value?.fill('\u0000')
        value = null
    }
}
