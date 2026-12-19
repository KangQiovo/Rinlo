package io.github.kangqiovo.rinlo.session

enum class AndroidReleaseOrigin { GITHUB, MIRROR }

/** The release catalogue and the explicitly selected APK transport are independent. */
enum class AndroidDownloadSource { RINLO, PROXY, GITHUB, DOMESTIC }

/** A configured bucket is checked lazily for the selected APK, not every historical release. */
enum class DomesticMirror { UNCONFIGURED, UNCHECKED, AVAILABLE, UNAVAILABLE }

data class AndroidReleasePage(
    val releases: List<AndroidAppRelease>,
    val next: Int?,
    val origin: AndroidReleaseOrigin = AndroidReleaseOrigin.MIRROR,
    val syncedAt: Long? = null,
    val syncing: Boolean = false,
    val fallback: Boolean = false,
)

data class AndroidReleaseStatus(val syncedAt: Long, val syncing: Boolean)

data class AndroidAppRelease(
    val tag: String,
    val name: String,
    val notes: String,
    val published: String,
    val versionCode: Long?,
    val assets: List<AndroidReleaseAsset>,
) {
    val debug get() = debugMarker.containsMatchIn(tag)
    fun packagesFor(debugBuild: Boolean) = assets.filter { debugBuild == debugMarker.containsMatchIn(it.name) }

    override fun toString() = "AndroidAppRelease(assets=${assets.size})"
}

data class AndroidReleaseAsset(
    val id: Long,
    val name: String,
    val size: Long,
    val sha256: String,
    val githubReleaseId: Long? = null,
    val mirrored: Boolean = githubReleaseId == null,
    val domestic: DomesticMirror = DomesticMirror.UNCONFIGURED,
    val relay: Boolean = mirrored,
    val domesticRegions: Map<String, DomesticMirror> = emptyMap(),
    val preferredDomesticRegion: String? = null,
    // A single published tag may contain successive builds for both channels.
    val publicTag: String? = null,
) {
    val canTryDomestic get() = (mirrored || publicTag != null) && (domestic == DomesticMirror.AVAILABLE || domestic == DomesticMirror.UNCHECKED)

    init {
        require(publicTag == null || (publicTag.matches(Regex("android-v[0-9][A-Za-z0-9._+-]{0,118}")) &&
            name.matches(Regex("Rinlo-[0-9][A-Za-z0-9._+-]*[.]apk"))))
        require(githubReleaseId == null || githubReleaseId > 0)
        require(name.length <= 255 && name.none { it.isISOControl() || it == '/' || it == '\\' })
        require(id > 0 && name.endsWith(".apk", ignoreCase = true))
        require(size in 1L..512L * 1024 * 1024 && validReleaseHash.matches(sha256))
    }
}

private val debugMarker = Regex("""(?:^|[-_.])debug(?:[-_.]|$)""", RegexOption.IGNORE_CASE)
private val validReleaseHash = Regex("[0-9a-f]{64}")
private val releaseVersion = Regex("""(?:^|[^0-9.])(\d{1,9})\.(\d{1,9})\.(\d{1,9})(?![0-9.])""")
private val releaseStage = Regex("""(?:android-v)?\d+\.\d+\.\d+(?:-rc([1-9]\d{0,8})(?:v([1-9]\d{0,8}))?)?(?:-debug)?(?:-archived)?""")

/** Never compare semantic versions lexicographically. Archive identity is checked again before install. */
fun AndroidAppRelease.newerThan(version: String, build: Long): Boolean {
    versionCode?.let { return it > build }
    fun components(text: String) = releaseVersion.find(text)?.groupValues?.drop(1)?.map(String::toInt)
    val here = components(version) ?: return false
    val there = components(tag) ?: components(name) ?: return false
    for (index in here.indices) if (there[index] != here[index]) return there[index] > here[index]
    // Older mirrors can omit versionCode. Within a single version only compare
    // exact Rinlo RC/revision names, with the final release after every RC.
    fun stage(value: String): Pair<Int, Int>? {
        val match = releaseStage.matchEntire(value) ?: return null
        return (match.groups[1]?.value?.toInt() ?: Int.MAX_VALUE) to
            (match.groups[2]?.value?.toInt() ?: 1)
    }
    val installed = stage(version) ?: return false
    val offered = stage(tag) ?: return false
    return offered.first > installed.first || offered.first == installed.first && offered.second > installed.second
}
