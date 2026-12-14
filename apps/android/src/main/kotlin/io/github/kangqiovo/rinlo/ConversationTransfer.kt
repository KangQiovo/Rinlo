package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.ui.ChatBackdrop
import io.github.kangqiovo.rinlo.ui.ContactOrder
import io.github.kangqiovo.rinlo.ui.ConversationStyle
import org.json.JSONArray
import org.json.JSONObject

/** In-memory payload inside the authenticated local transfer. Never log or persist the JSON. */
internal class ConversationTransfer(
    val aliases: Map<String, String>,
    val styles: Map<String, ConversationStyle>,
    val pins: List<String>,
    val order: ContactOrder?,
) {
    fun encode(owner: String): JSONObject {
        val rooms = JSONObject()
        for ((key, value) in styles) {
            rooms.put(key, JSONObject()
                .put("backdrop", value.backdrop.name)
                .put("hidden", value.hidden)
                .put("favorite", value.favorite)
                .put("privatePreview", value.privatePreview)
                .put("autoCacheFiles", value.autoCacheFiles))
        }
        return JSONObject()
            .put("schema", 1)
            .put("owner", owner)
            .put("aliases", JSONObject(aliases))
            .put("styles", rooms)
            .put("pins", JSONArray(pins))
            .put("contacts", order?.name ?: JSONObject.NULL)
    }

    companion object {
        private val digest = Regex("[0-9a-f]{64}")

        private fun JSONObject.flag(key: String) = checkNotNull(opt(key) as? Boolean)

        fun decode(data: JSONObject, owner: String): ConversationTransfer {
            // optString/getBoolean would silently coerce unrelated JSON types.
            check(data.length() == 6 && data.opt("schema") == 1 && data.opt("owner") == owner)
            val names = checkNotNull(data.optJSONObject("aliases"))
            val aliases = names.keys().asSequence().associateWith { key ->
                checkNotNull(names.opt(key) as? String).also { check(GroupAliasStore.validEntry(key, it)) }
            }
            val rooms = checkNotNull(data.optJSONObject("styles"))
            val styles = rooms.keys().asSequence().associateWith { key ->
                check(digest.matches(key))
                val style = checkNotNull(rooms.optJSONObject(key))
                check(style.length() == 5)
                ConversationStyle(
                    backdrop = ChatBackdrop.entries.single { it.name == style.opt("backdrop") },
                    hidden = style.flag("hidden"), favorite = style.flag("favorite"),
                    privatePreview = style.flag("privatePreview"), autoCacheFiles = style.flag("autoCacheFiles"),
                )
            }
            val order = checkNotNull(data.optJSONArray("pins"))
            val pins = List(order.length()) { index ->
                checkNotNull(order.opt(index) as? String).also { check(digest.matches(it)) }
            }
            check(pins.distinct().size == pins.size)
            val contacts = data.opt("contacts")
            val sort = if (contacts === JSONObject.NULL) null else ContactOrder.entries.single { it.name == contacts }
            return ConversationTransfer(aliases, styles, pins, sort)
        }
    }
}
