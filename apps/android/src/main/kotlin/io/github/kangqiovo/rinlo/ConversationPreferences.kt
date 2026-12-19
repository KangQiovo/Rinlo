package io.github.kangqiovo.rinlo

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.kangqiovo.rinlo.ui.ChatBackdrop
import io.github.kangqiovo.rinlo.ui.ContactOrder
import io.github.kangqiovo.rinlo.ui.ConversationStyle
import io.github.kangqiovo.rinlo.ui.ConversationStyles
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val ConversationStore = "rinlo-conversation-style"
private fun privacyKey(namespace: String) = "private." + noticeFingerprint(ConversationStore, namespace)

/** Only opaque, account-specific room keys are stored. Older installs used the login namespace. */
internal fun Context.isPrivateChatTarget(namespace: String?, target: String?): Boolean {
    if (namespace == null) return false
    val targets = getSharedPreferences(ConversationStore, Context.MODE_PRIVATE)
        .getStringSet(privacyKey(namespace), null) ?: return false
    // Never expose a mixed legacy summary that could contain a protected preview.
    return if (target == null) targets.isNotEmpty() else target in targets
}

/** Delivery identities rotate on a fresh login. The user's privacy preference must not rotate. */
internal fun Context.hideChatDetails(namespace: String, ownId: String, roomId: String): Boolean =
    AppearancePreferences(this).hideNoticePreviews() ||
        isPrivateChatTarget(ownId, noticeRoomKey(ownId, roomId)) ||
        (ownId != namespace && isPrivateChatTarget(namespace, noticeRoomKey(namespace, roomId)))

/** One instance per signed-in account. No room IDs, user IDs or message content on disk. */
internal class ConversationPreferences(
    private val preferences: SharedPreferences,
    private val ownId: String,
    private val namespace: String = ownId,
    private val aliases: GroupAliasStore? = null,
    private val onHidePreview: (String) -> Unit = {},
) : ConversationStyles {
    constructor(context: Context, ownId: String, namespace: String, onHidePreview: (String) -> Unit) : this(
        context.getSharedPreferences(ConversationStore, Context.MODE_PRIVATE), ownId, namespace,
        if (ownId.isBlank() || namespace.isBlank()) null else GroupAliasStore(context, ownId), onHidePreview,
    )

    companion object {
        suspend fun clearGroupAliases(context: Context, ownId: String): Boolean =
            ownId.isNotBlank() && GroupAliasStore(context, ownId).erase()
    }
    private val defaults = ConversationStyle()
    private val initial = preferences.all
    private val privateKey = privacyKey(ownId)
    private val legacyKey = privacyKey(namespace).takeIf { it != privateKey }
    private val legacyTargets = legacyKey?.let { preferences.getStringSet(it, null) }.orEmpty().toSet()
    private val privateTargets = preferences.getStringSet(privateKey, null).orEmpty().toSet()
    private val decoded = mutableMapOf<String, ConversationStyle>()
    private val known = mutableMapOf<String, String>()
    private var changes by mutableStateOf(emptyMap<String, ConversationStyle>())

    private fun roomKey(roomId: String) = MessageDigest.getInstance("SHA-256")
        .digest("${ownId.length}:$ownId$roomId".encodeToByteArray()).toHexString()

    private fun key(roomId: String): String = known.getOrPut(roomId) { roomKey(roomId) }

    override fun get(roomId: String): ConversationStyle {
        val style = getStyle(roomId)
        val names = aliases?.snapshot?.takeIf { it.isNotEmpty() } ?: return style
        val alias = names[key(roomId)] ?: return style
        return style.copy(groupAlias = alias)
    }

    suspend fun loadGroupAliases(): Boolean = aliases?.load() == true

    override suspend fun saveGroupAlias(roomId: String, alias: String): Boolean {
        if (roomId.isBlank() || aliases == null) return false
        return aliases.save(roomKey(roomId), alias)
    }

    private val pinsKey = "pins." + roomKey("messages")
    private var pinRanks by mutableStateOf(
        (initial[pinsKey] as? String).orEmpty().split(',').filter { it.length == 64 }
            .distinct().withIndex().associate { it.value to it.index },
    )

    override fun pinnedPosition(roomId: String): Int = pinRanks[key(roomId)] ?: Int.MAX_VALUE

    override fun setPinnedOrder(roomIds: List<String>) {
        if (ownId.isBlank() || roomIds.any(String::isBlank) || roomIds.size != roomIds.toSet().size) return
        val keys = roomIds.map(::key)
        val ranks = keys.withIndex().associate { it.value to it.index }
        if (ranks == pinRanks) return
        pinRanks = ranks
        preferences.edit().putString(pinsKey, keys.joinToString(",")).apply()
    }

    private val orderKey = "order." + roomKey("contacts")
    private var currentOrder by mutableStateOf(
        ContactOrder.entries.firstOrNull { it.name == initial[orderKey] } ?: ContactOrder.RECENT,
    )
    override val contactOrder: ContactOrder get() = currentOrder

    override fun setContactOrder(order: ContactOrder) {
        currentOrder = order
        preferences.edit().putString(orderKey, order.name).apply()
    }

    // A contact can have multiple rooms. Separate peer IDs from the older room-key namespace.
    private fun contactKey(peerId: String) = key("friend\u0000$peerId")

    override fun friendAlias(peerId: String): String {
        if (ownId.isBlank() || peerId == ownId || !peerId.startsWith('@')) return ""
        val names = aliases?.snapshot?.takeIf { it.isNotEmpty() } ?: return ""
        return names[contactKey(peerId)].orEmpty()
    }

    override suspend fun saveFriendAlias(peerId: String, alias: String): Boolean {
        if (ownId.isBlank() || peerId == ownId || !peerId.startsWith('@') || aliases == null) return false
        return aliases.save(roomKey("friend\u0000$peerId"), alias)
    }

    private fun getStyle(roomId: String): ConversationStyle {
        changes[roomId]?.let { return it }
        if (initial.isEmpty() || ownId.isBlank() || roomId.isBlank()) return defaults
        return decoded.getOrPut(roomId) {
            val stored = initial[key(roomId)] as? String
            val protectedRoom = privateTargets.isNotEmpty() && noticeRoomKey(ownId, roomId) in privateTargets ||
                legacyTargets.isNotEmpty() && noticeRoomKey(namespace, roomId) in legacyTargets
            decodeStyle(stored, protectedRoom)
        }
    }

    private fun decodeStyle(stored: String?, protectedRoom: Boolean): ConversationStyle {
        if (stored == null && !protectedRoom) return defaults
        val flags = stored.orEmpty().split(':')
        return ConversationStyle(
            backdrop = ChatBackdrop.entries.firstOrNull { it.name == flags.first() } ?: ChatBackdrop.DEFAULT,
            hidden = "hidden" in flags,
            favorite = "favorite" in flags,
            autoCacheFiles = "cacheFiles" in flags,
            privatePreview = protectedRoom,
        )
    }

    private class TransferRoom(val id: String, val target: String, val legacy: String?)

    private fun transferRooms(roomIds: List<String>): Map<String, TransferRoom> {
        check(ownId.isNotBlank() && namespace.isNotBlank())
        return roomIds.distinct().associate { id ->
            check(id.length in 2..255 && id.startsWith('!') && id.all { it in '!'..'~' })
            val hash = roomKey(id)
            hash to TransferRoom(id, noticeRoomKey(ownId, id), legacyKey?.let { noticeRoomKey(namespace, id) })
        }
    }

    private fun Map<String, *>.privacyTargets(key: String?): Set<String> = if (key == null || !containsKey(key)) emptySet() else
        checkNotNull(this[key] as? Set<*>).mapTo(mutableSetOf()) { checkNotNull(it as? String) }

    private fun Map<String, *>.pinOrder(): List<String> =
        (get(pinsKey) as? String).orEmpty().split(',').filter { it.length == 64 }.distinct()

    /** Never place raw Matrix identifiers, login namespaces or message data in the transfer. */
    suspend fun exportLocalData(roomIds: List<String>): JSONObject = withContext(Dispatchers.IO) {
        val rooms = transferRooms(roomIds)
        val names = aliases?.exportNames(ownId).orEmpty()
        val saved = preferences.all
        val targets = saved.privacyTargets(privateKey)
        val old = saved.privacyTargets(legacyKey)
        val styles = buildMap {
            for ((hash, room) in rooms) {
                val style = decodeStyle(saved[hash] as? String, room.target in targets || room.legacy in old)
                if (style != defaults) put(hash, style)
            }
        }
        val order = ContactOrder.entries.firstOrNull { it.name == saved[orderKey] }
        ConversationTransfer(names, styles, saved.pinOrder().filter(rooms::containsKey), order)
            .encode(roomKey("local-transfer-v1"))
    }

    suspend fun importLocalData(data: JSONObject, roomIds: List<String>, current: () -> Boolean) {
        check(withContext(Dispatchers.Main.immediate) { current() })
        val (rooms, value) = withContext(Dispatchers.Default) {
            transferRooms(roomIds) to ConversationTransfer.decode(data, roomKey("local-transfer-v1"))
        }
        // All input has been checked before either store is touched. The encrypted
        // notebook is account-bound. Never create plaintext preferences for names.
        if (value.aliases.isNotEmpty()) checkNotNull(aliases).mergeMissing(ownId, value.aliases, current)
        withContext(Dispatchers.Main.immediate) {
            check(current())
            // Read afresh after the encrypted IO. A user may have just changed an
            // option. Only locally recomputed keys may address the shared file.
            val saved = preferences.all
            val targets = saved.privacyTargets(privateKey).toMutableSet()
            val old = saved.privacyTargets(legacyKey)
            val updates = mutableMapOf<String, ConversationStyle>()
            val conceal = mutableListOf<String>()
            val editor = preferences.edit()
            for ((hash, incoming) in value.styles) {
                val room = rooms[hash] ?: continue
                val existing = decodeStyle(saved[hash] as? String, room.target in targets || room.legacy in old)
                // Preview privacy is stored separately. It says nothing about a local
                // choice of favorites, file caching or other conversation settings.
                val base = if (hash in saved) existing else incoming
                val merged = base.copy(hidden = incoming.hidden || existing.hidden,
                    privatePreview = incoming.privatePreview || existing.privatePreview)
                if (merged.privatePreview && targets.add(room.target)) {
                    conceal += room.legacy ?: room.target
                }
                if (merged != existing) {
                    editor.putStyle(room.id, merged)
                    updates[room.id] = merged
                }
            }
            if (conceal.isNotEmpty()) editor.putStringSet(privateKey, targets)
            val pins = saved.pinOrder()
            val combined = (pins + value.pins.filter(rooms::containsKey)).distinct()
            if (combined != pins) editor.putString(pinsKey, combined.joinToString(","))
            val order = value.order?.takeIf { orderKey !in saved }
            if (order != null) editor.putString(orderKey, order.name)
            editor.apply()
            if (updates.isNotEmpty()) changes = changes + updates
            if (combined != pins) pinRanks = combined.withIndex().associate { it.value to it.index }
            if (order != null) currentOrder = order
            conceal.forEach(onHidePreview)
        }
    }

    private fun SharedPreferences.Editor.putStyle(roomId: String, style: ConversationStyle) {
        // Preserve the original DEFAULT:hidden encoding, including on upgrades.
        if (style.copy(privatePreview = false) == defaults) remove(key(roomId))
        else putString(key(roomId), buildString {
            append(style.backdrop.name)
            if (style.hidden) append(":hidden")
            if (style.favorite) append(":favorite")
            if (style.autoCacheFiles) append(":cacheFiles")
        })
    }

    override fun setFavorites(ownerId: String, roomIds: Set<String>, favorite: Boolean) {
        if (ownerId != ownId || ownId.isBlank() || namespace.isBlank()) return
        // One snapshot change and one asynchronous write, even for peers with multiple direct rooms.
        val updates = buildMap {
            for (id in roomIds) {
                if (id.isBlank()) continue
                val stored = getStyle(id)
                if (stored.favorite != favorite) put(id, stored.copy(favorite = favorite))
            }
        }
        if (updates.isEmpty()) return
        val editor = preferences.edit()
        for ((id, style) in updates) editor.putStyle(id, style)
        editor.apply()
        changes = changes + updates
    }

    override fun set(roomId: String, value: ConversationStyle) {
        if (ownId.isBlank() || namespace.isBlank() || roomId.isBlank()) return
        // A UI event can carry a style captured before an asynchronous alias load or change.
        // Only saveGroupAlias can change the protected part of this setting.
        val previous = getStyle(roomId)
        val style = value.copy(groupAlias = "")
        if (previous == style) return
        val editor = preferences.edit()
        editor.putStyle(roomId, style)
        val privacyChanged = previous.privatePreview != value.privatePreview
        if (privacyChanged) {
            val targets = preferences.getStringSet(privateKey, null).orEmpty().toMutableSet()
            val target = noticeRoomKey(ownId, roomId)
            if (value.privatePreview) targets.add(target) else targets.remove(target)
            if (targets.isEmpty()) editor.remove(privateKey) else editor.putStringSet(privateKey, targets)
            if (legacyKey != null && legacyTargets.isNotEmpty()) {
                val old = preferences.getStringSet(legacyKey, null).orEmpty().toMutableSet()
                if (old.remove(noticeRoomKey(namespace, roomId))) {
                    if (old.isEmpty()) editor.remove(legacyKey) else editor.putStringSet(legacyKey, old)
                }
            }
        }
        editor.apply()
        changes = changes + (roomId to style)
        if (privacyChanged && value.privatePreview) onHidePreview(noticeRoomKey(namespace, roomId))
    }
}
