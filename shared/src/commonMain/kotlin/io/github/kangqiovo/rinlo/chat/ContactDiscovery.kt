package io.github.kangqiovo.rinlo.chat

/** Null reads the current account setting. Never infer this privacy setting from connectivity. */
fun interface ContactDiscovery {
    suspend fun emailSearch(enabled: Boolean?): Boolean
}
