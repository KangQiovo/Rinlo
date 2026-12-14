package io.github.kangqiovo.rinlo.chat

/** A short, in-memory transfer between the two installations on the same device. */
class LocalMigrationActions(
    val source: Boolean,
    val offer: suspend () -> AutoCloseable,
    val isOffering: () -> Boolean,
    val receive: suspend () -> Unit,
)
