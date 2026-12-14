package io.github.kangqiovo.rinlo

import android.content.Context
import io.github.kangqiovo.rinlo.chat.ArchiveActions
import io.github.kangqiovo.rinlo.chat.ArchiveWindow
import io.github.kangqiovo.rinlo.chat.ChatStorageResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Device-only opt-in. Never import it from another device's settings backup. */
internal class ReceivedChatArchive(
    context: Context,
    private val owner: LoginSessionOwner,
    private val current: () -> Boolean,
) : ArchiveActions {
    private val prefs = context.getSharedPreferences("rinlo-received-retention", Context.MODE_PRIVATE)
    private val id = noticeFingerprint("retention", checkNotNull(owner.identity).userId)
    private val selection = MutableStateFlow<ArchiveWindow?>(null)
    private val result = MutableStateFlow<ChatStorageResult?>(null)
    override val window = selection.asStateFlow()
    override val lastRun = result.asStateFlow()
    private val changes = Mutex()
    private val sweep = Mutex()

    override suspend fun load() = withContext(Dispatchers.IO) {
        changes.withLock {
            check(current())
            val window = ArchiveWindow.entries.firstOrNull { it.name == prefs.getString(id, null) }
                ?: ArchiveWindow.OFF
            if (current()) {
                owner.session.selectArchiveWindow(window)
                selection.value = window
            }
        }
    }

    override suspend fun select(window: ArchiveWindow) = withContext(Dispatchers.IO) {
        changes.withLock {
            check(current())
            selection.value = null
            result.value = null
            check(prefs.edit().putString(id, window.name).remove("$id.last").commit())
            if (current()) {
                owner.session.selectArchiveWindow(window)
                selection.value = window
            }
        }
    }

    override suspend fun checkIfDue() = withContext(Dispatchers.IO) {
        sweep.withLock {
            val range = selection.value?.range ?: return@withLock
            if (!current() || System.currentTimeMillis() - prefs.getLong("$id.last", 0L) in 0L until 86_400_000L)
                return@withLock
            fun enabled() = selection.value?.range == range && current()
            val report = owner.session.archiveReceived(range, ::enabled)
            changes.withLock {
                if (enabled()) {
                    result.value = report
                    prefs.edit().putLong("$id.last", System.currentTimeMillis()).apply()
                }
            }
        }
    }
}
