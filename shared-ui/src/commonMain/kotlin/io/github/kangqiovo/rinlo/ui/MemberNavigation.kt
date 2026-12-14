package io.github.kangqiovo.rinlo.ui

import io.github.kangqiovo.rinlo.chat.MemberFeatures

// Keep the tab identity stable when a preceding tab disappears, including a saved
// selection from before the restriction. Contacts and account controls stay reachable.
internal fun MemberFeatures.homeTabs(): List<HomeTab> = HomeTab.entries.filter {
    when (it) {
        HomeTab.MESSAGES -> chat
        HomeTab.MOMENTS -> moments
        HomeTab.PROFILE, HomeTab.CONTACTS -> true
    }
}

internal fun MemberFeatures.allows(route: MomentsRoute): Boolean = when (route) {
    is MomentsRoute.Profile -> true
    is MomentsRoute.Compose -> canPublish
    is MomentsRoute.Share -> moments && chat
    is MomentsRoute.Photo -> moments || !route.shareable && !route.mayRequestExternalShare
    else -> moments
}

internal fun MemberFeatures.allows(page: HomeRoute, detail: MomentsRoute?): Boolean = when (page) {
    HomeRoute.MOMENTS -> detail != null && allows(detail)
    HomeRoute.CHAT_CAMERA, HomeRoute.CHAT_LOCATION, HomeRoute.CHAT_VOICE, HomeRoute.SHARE_TARGETS,
    HomeRoute.GROUP_MEMBERS, HomeRoute.CHAT_SETTINGS, HomeRoute.CHAT_STORAGE_LOCAL,
    HomeRoute.CHAT_STORAGE_CLOUD, HomeRoute.CHAT_MIGRATION -> chat
    else -> true
}

internal fun MemberFeatures.allows(action: RinloAction): Boolean = when (action) {
    RinloAction.OPEN_CONTACT_PROFILE -> true
    RinloAction.VOICE_CALL, RinloAction.VIDEO_CALL -> canCall
    RinloAction.OPEN_MESSAGES -> chat
    RinloAction.OPEN_MOMENTS, RinloAction.OPEN_INTERACTIONS -> moments
    RinloAction.OPEN_COMPOSE_POST -> canPublish
    else -> !action.requiresContact || chat
}
