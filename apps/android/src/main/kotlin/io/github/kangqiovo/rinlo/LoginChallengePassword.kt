package io.github.kangqiovo.rinlo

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

    @Synchronized
    fun clear() {
        value?.fill('\u0000')
        value = null
    }
}
