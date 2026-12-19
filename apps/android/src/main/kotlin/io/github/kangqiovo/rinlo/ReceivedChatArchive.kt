package io.github.kangqiovo.rinlo

import android.content.Context
import io.github.kangqiovo.rinlo.chat.ArchiveActions
import io.github.kangqiovo.rinlo.chat.ArchiveWindow
import io.github.kangqiovo.rinlo.chat.ChatStorageResult
import io.github.kangqiovo.rinlo.session.ReceivedArchivePass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
    @Volatile private var revision = 0L

    private fun savedPass() = ReceivedArchivePass.decode(prefs.getString("$id.pass", null))

    override suspend fun load() = withContext(Dispatchers.IO) {
        changes.withLock {
            check(current())
            val window = ArchiveWindow.entries.firstOrNull { it.name == prefs.getString(id, null) }
                ?: ArchiveWindow.OFF
            if (current()) {
                owner.session.selectArchiveWindow(window)
                result.value = if (window.range != null) savedPass()?.result else null
                selection.value = window
            }
        }
    }

    override suspend fun select(window: ArchiveWindow) = withContext(Dispatchers.IO) {
        changes.withLock {
            check(current())
            revision++
            selection.value = null
            result.value = null
            check(prefs.edit().putString(id, window.name).remove("$id.last").remove("$id.pass").commit())
            if (current()) {
                owner.session.selectArchiveWindow(window)
                selection.value = window
            }
        }
    }

    override suspend fun checkIfDue(): Long = withContext(Dispatchers.IO) {
        sweep.withLock scan@{
            val (range, generation, pass) = changes.withLock {
                val range = selection.value?.range ?: return@scan 3_600_000L
                if (!current()) return@scan 3_600_000L
                val previous = savedPass()
                val interval = previous?.nextCheckMillis ?: 86_400_000L
                val elapsed = System.currentTimeMillis() - prefs.getLong("$id.last", 0L)
                if (elapsed in 0L until interval) return@scan minOf(interval - elapsed, 3_600_000L)
                Triple(range, revision, previous?.takeUnless { it.complete } ?: ReceivedArchivePass())
            }
            // Changing the window away and back during one HEAD must also invalidate that pass.
            fun enabled() = revision == generation && selection.value?.range == range && current()
            try {
                owner.session.archiveReceived(range, pass, ::enabled)
            } finally {
                // The time budget or foreground may end after individual deletions. Only persist
                // the completed work here. No network or cache changes run outside cancellation.
                if (pass.hasProgress) withContext(NonCancellable) {
                    changes.withLock {
                        if (enabled()) {
                            result.value = pass.result
                            prefs.edit().putString("$id.pass", pass.encode())
                                .putLong("$id.last", System.currentTimeMillis()).apply()
                        }
                    }
                }
            }
            minOf(pass.nextCheckMillis, 3_600_000L)
        }
    }
}
