package io.github.kangqiovo.rinlo.chat

data class FeatureRestriction(val until: Long?, val reason: String)

data class MemberFeatures(
    val userId: String,
    val chat: Boolean = true,
    val moments: Boolean = true,
    val publish: Boolean = true,
    val calls: Boolean = true,
    val revision: Long = 0,
    val restrictions: Map<String, FeatureRestriction> = emptyMap(),
) {
    val canCall: Boolean get() = chat && calls
    val canPublish: Boolean get() = moments && publish
}
