package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.ui.RinloAction
import io.github.kangqiovo.rinlo.ui.RinloAction.*

/**
 * Explicit, single-contact requests stay on this device, for both providers. Only the typed
 * instruction field is parsed here, never a model reply, message body or other chat content.
 * A match describes a review, not permission to act.
 */
internal class AgentContactRequest(val action: RinloAction, val target: String, val uidOnly: Boolean)

private val requestPrefix = Regex(
    """^(?:(?:can|could|would)\s+you\s+)?please\s+|^(?:can|could|would)\s+you\s+|^(?:(?:请|請|麻烦|麻煩)你?\s*)?(?:(?:帮我|幫我|帮忙|幫忙|替我)\s*)?""",
    RegexOption.IGNORE_CASE,
)
private val uidForm = Regex("""UID\s*[:：]?\s*([0-9]{8})""", RegexOption.IGNORE_CASE)

// Each expression must match the entire request and contain exactly one contact slot.
// The slot is matched against joined direct chats only. It never becomes a URI or a phone number.
private val contactRequests = buildList<Pair<RinloAction, Regex>> {
    val name = """(.{1,88}?)"""
    val to = """(?:给|給|和|跟|与|與)"""
    val voice = """(?:电[话話]|電話|[语語]音(?:通[话話]|电[话話]|電話|聊(?:天)?)?|通[话話])"""
    val video = """(?:视频|視訊|視頻)(?:通[话話]|电[话話]|電話|聊(?:天)?)?"""
    val start = """(?:[打拨撥](?:一?[个個]|一下|打)?|[发發]起|[开開][启啟]?|[进進]行)?"""
    val open = """(?:打[开開]|[开開][启啟]|查看|[进進]入|[显顯]示|看一下|看看)"""
    val chat = """(?:聊天|[会會][话話]|[对對][话話])"""
    fun match(action: RinloAction, vararg patterns: String) {
        for (pattern in patterns) add(action to Regex(pattern, RegexOption.IGNORE_CASE))
    }
    val share = """(?:分享|[发發](?:送)?|[传傳](?:送)?|[选選][择擇])"""
    fun picker(action: RinloAction, kind: String, english: String) {
        match(action, "(?:给|給)$name$share(?:一?[个個张張份段])?$kind", "$share$kind(?:给|給)$name",
            """(?:share|send|choose)\s+(?:an?\s+)?$english\s+(?:with|to|for)\s+$name""")
    }
    picker(CHOOSE_IMAGE, """(?:照片|相片|[图圖]片|GIF|[动動][图圖])""", """(?:photo|image|gif)""")
    picker(CHOOSE_VIDEO, """(?:视频|視頻|影片)""", "video")
    picker(CHOOSE_FILE, """(?:文件|[档檔]案)""", "file")
    picker(CHOOSE_LOCATION, """(?:(?:我的|当前|目前)?(?:位置|定位|地[点點]))""", """(?:my )?location""")
    match(OPEN_CHAT_TOOLS, "$open(?:和|跟|与|與)?${name}的?(?:聊天工具|附件菜[单單])",
        """open\s+chat\s+tools\s+(?:with|for)\s+$name""")
    match(VIDEO_CALL, "$to$name$start$video", "$start$video(?:给|給|联系|聯絡|呼叫)?$name",
        """(?:start\s+(?:a\s+)?)?video[ -]?call\s+(?:with\s+|to\s+)?$name""",
        """call\s+$name\s+(?:on|by|via|with)\s+video""")
    match(VOICE_CALL, "$to$name$start$voice", "$start$voice(?:给|給|联系|聯絡|呼叫)?$name",
        "(?:呼叫|致[电電]|拨打|撥打|打[给給])$name", """(?:start\s+(?:a\s+)?)?(?:(?:voice|audio)[ -]?)?call\s+(?:with\s+|to\s+)?$name""")
    match(OPEN_CONTACT_PROFILE, "$open${name}的(?:个人|個人)?(?:主[页頁]|[资資]料|[动動][态態])",
        """(?:open|view|show)\s+(?:the\s+)?profile\s+(?:of|for)\s+$name""",
        """(?:open|view|show)\s+$name['’]s\s+profile""")
    match(SEARCH_CHAT, "(?:搜(?:索)?|[查尋]找)(?:和|跟|与|與)?${name}的?$chat(?:[记記][录錄])?",
        """search\s+(?:chat|messages)(?:\s+history)?\s+with\s+$name""")
    match(OPEN_CHAT_OPTIONS, "$open(?:和|跟|与|與)?${name}的?$chat[设設][置定]",
        """open\s+chat\s+settings\s+(?:with|for)\s+$name""")
    match(OPEN_CHAT, "$open(?:和|跟|与|與)?${name}的?$chat(?:[窗框口]+)?", "(?:和|跟)$name(?:聊聊|聊天)",
        """(?:open\s+)?(?:chat|conversation)\s+with\s+$name""")
    for ((verb, action) in listOf("pin" to PIN_CHAT, "unpin" to UNPIN_CHAT, "mute" to MUTE_CHAT, "unmute" to UNMUTE_CHAT)) {
        match(action, """$verb\s+(?:the\s+)?(?:chat\s+with\s+)?$name""")
    }
    match(PIN_CHAT, "置[顶頂](?:和|跟|与|與)?${name}(?:的?$chat)?", "把${name}(?:的?$chat)?置[顶頂]")
    match(UNPIN_CHAT, "取消置[顶頂](?:和|跟|与|與)?${name}(?:的?$chat)?", "取消${name}(?:的?$chat)?置[顶頂]")
    val mute = """(?:消息|訊息)?免打?[扰擾]"""
    match(UNMUTE_CHAT, "(?:取消|[关關][闭閉])${name}的?$mute")
    match(MUTE_CHAT, "(?:[开開][启啟]|打[开開]|[设設]置)?${name}的?$mute")
}

internal fun parseAgentContact(command: String): AgentContactRequest? {
    val instruction = command.trim().replaceFirst(requestPrefix, "").trim()
        .trimEnd('。', '？', '?').trim()
    if (instruction.length > 160 || !safeMessageText(instruction) || instruction.any { it.isISOControl() }) return null
    for ((action, pattern) in contactRequests) {
        val match = pattern.matchEntire(instruction) ?: continue
        val target = match.groupValues[1].trim().removePrefix("@").trim()
        if (target == "我" && action == OPEN_CONTACT_PROFILE) return null
        if (target.isEmpty() || target.contains("发消息") || target.contains("發訊息")) return null
        val uid = uidForm.matchEntire(target)?.groupValues?.get(1)
        return AgentContactRequest(action, uid ?: target, uid != null)
    }
    return null
}

// Bind a model draft to the first addressee, never a contact mentioned later in the message.
// Resolve the typed UID locally even if the model removes its "UID" prefix.
private val messageAddress = Regex(
    """(?:[给給向跟和對对]|告[诉訴]|通知|提醒|回[复覆]|[转轉]告|[联聯][系絡]|[私短]信|收件人)""" +
        """|\b(?:send\s+(?:(?:a|an|the)\s+)?(?:text|message|reply)\s+to|(?:message|text|reply)\s+to|tell|notify|message|text|remind|ask|send|dm|recipient)\s+""",
    RegexOption.IGNORE_CASE,
)
private val messageUid = Regex("""^UID\s*[:：]?\s*([0-9]{8})(?![0-9])""", RegexOption.IGNORE_CASE)
private val followingWords = Regex(
    """^(?:[发發传傳说說写寫捎问問]|留言|打[个個]招呼|通知|提醒|[转轉]告|回[复覆]|我|你|他|她|今天|明天|后天|後天|周|週|星期|晚上|今晚|早上|上午|下午|中午|[让讓]|[请請]|[帮幫]|[别別]|[记記]得)""",
)

internal fun reviewedMessageTarget(
    command: String, proposed: String, knownNames: Sequence<String>,
): AgentContactRequest? {
    val text = command.trim().replaceFirst(requestPrefix, "").trim()
    val address = messageAddress.find(text) ?: return null
    val slot = text.substring(address.range.last + 1).trimStart().removePrefix("一下").trimStart()
        .trimStart(':', '：', ' ', '@', '“', '「', '"', '‘')
    val explicitUid = messageUid.find(slot)?.groupValues?.get(1)
    val name = proposed.trim().removePrefix("@").trim()
    val target = uidForm.matchEntire(name)?.groupValues?.get(1) ?: name
    if (target.isEmpty()) return null
    if (explicitUid != null) {
        return if (explicitUid == target) AgentContactRequest(DRAFT_MESSAGE, target, true) else null
    }
    if (!slot.startsWith(target, ignoreCase = true)) return null
    // Reject a shorter name if a longer known nickname occupies the same slot ("Alex" / "Alex Li").
    if (knownNames.any { it.length > target.length && slot.startsWith(it, ignoreCase = true) }) return null
    val tail = slot.drop(target.length)
    if (tail.isNotEmpty() && tail.first().isLetterOrDigit() && !followingWords.containsMatchIn(tail)) return null
    return AgentContactRequest(DRAFT_MESSAGE, target, false)
}
