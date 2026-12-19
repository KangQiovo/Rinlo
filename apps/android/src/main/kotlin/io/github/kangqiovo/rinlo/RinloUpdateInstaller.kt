package io.github.kangqiovo.rinlo

import android.Manifest
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import com.android.apksig.ApkVerifier
import com.android.apksig.apk.ApkUtils
import com.android.apksig.util.DataSources
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.FileProvider
import io.github.kangqiovo.rinlo.chat.RinloDownloadStorage
import io.github.kangqiovo.rinlo.session.AndroidAppRelease
import io.github.kangqiovo.rinlo.session.AndroidReleaseAsset
import io.github.kangqiovo.rinlo.ui.UpdateCandidate
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class RinloUpdateProvider : FileProvider()

/** Only verified APKs enter the handoff directory. Never derive file paths from release names. */
internal class RinloUpdateFiles(private val cache: File, private val manager: PackageManager) {
    private val signed = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
    private val controlled = Regex("""asset-[1-9][0-9]*-[0-9a-f]{64}\.apk""")
    private val incoming = Regex("""rinlo-update-[0-9]+\.apk""")

    private fun directory(name: String) = File(cache.canonicalFile, name).also {
        check(it.canonicalFile == it && (it.isDirectory || it.mkdirs()))
    }

    fun stage(size: Long): File {
        val updates = directory(RinloDownloadStorage.Updates)
        if (updates.usableSpace < size + 16L * 1024 * 1024) throw UpdateSpaceFailure()
        return File.createTempFile("rinlo-update-", ".apk", updates)
    }

    private fun file(asset: AndroidReleaseAsset) =
        File(directory(RinloDownloadStorage.Installer), "asset-${asset.id}-${asset.sha256}.apk").also {
            check(it.canonicalFile == it && controlled.matches(it.name))
        }

    fun prune(keep: AndroidReleaseAsset?) {
        val current = keep?.let(::file)
        val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        for ((folder, pattern) in listOf(RinloDownloadStorage.Updates to incoming, RinloDownloadStorage.Installer to controlled)) {
            directory(folder).listFiles()?.filter { it != current && pattern.matches(it.name) &&
                it.isFile && it.canonicalFile == it && it.lastModified() < cutoff }?.forEach { it.delete() }
        }
    }

    fun publish(source: File, asset: AndroidReleaseAsset): File {
        val target = file(asset)
        check(source.parentFile == directory(RinloDownloadStorage.Updates) && source.canonicalFile == source && incoming.matches(source.name))
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return target
    }

    suspend fun retained(release: AndroidAppRelease, asset: AndroidReleaseAsset): File? {
        val apk = file(asset)
        if (!apk.isFile) return null
        if (matches(apk, release, asset)) return apk
        currentCoroutineContext().ensureActive()
        apk.delete()
        return null
    }

    private data class Archive(val packageName: String, val versionCode: Long, val signers: Set<Signature>)

    private suspend fun verifiedArchive(
        file: File, release: AndroidAppRelease, asset: AndroidReleaseAsset, exportOnly: Boolean = false,
    ): Archive? {
        if (!file.isFile || file.length() != asset.size || file.canonicalFile != file) return null
        if (!file.inputStream().use { verifiedBytes(it, asset) }) return null
        val candidate = manager.getPackageArchiveInfo(file.absolutePath, signed)?.let {
            Archive(it.packageName, it.longVersionCode, it.currentSigners())
        } ?: (if (exportOnly) newerPlatformArchive(file) else null) ?: return null
        return candidate.takeIf { release.versionCode == null || it.versionCode == release.versionCode }
    }

    private suspend fun verifiedBytes(input: InputStream, asset: AndroidReleaseAsset): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(128 * 1024)
        var remaining = asset.size
        while (remaining > 0L) {
            currentCoroutineContext().ensureActive()
            val count = input.read(bytes, 0, minOf(remaining, bytes.size.toLong()).toInt())
            if (count <= 0) return false
            digest.update(bytes, 0, count)
            remaining -= count
        }
        currentCoroutineContext().ensureActive()
        return input.read() == -1 && digest.digest().toHexString() == asset.sha256
    }

    // PackageManager rejects an otherwise valid APK whose minSdk exceeds this phone's API.
    // Only manual exports may use this path, after the authenticated catalogue digest matches.
    private fun newerPlatformArchive(file: File): Archive? = try {
        file.inputStream().use { input ->
            val source = DataSources.asDataSource(input.channel)
            val xml = ApkUtils.getAndroidManifest(source)
            val minimum = ApkUtils.getMinSdkVersionFromBinaryAndroidManifest(xml.duplicate())
            if (minimum <= Build.VERSION.SDK_INT) return null
            val result = ApkVerifier.Builder(source).setMinCheckedPlatformVersion(minimum)
                .setMaxCheckedPlatformVersion(minimum).build().verify()
            if (!result.isVerified || !(result.isVerifiedUsingV2Scheme || result.isVerifiedUsingV3Scheme ||
                    result.isVerifiedUsingV31Scheme)) return null
            Archive(
                ApkUtils.getPackageNameFromBinaryAndroidManifest(xml.duplicate()),
                ApkUtils.getLongVersionCodeFromBinaryAndroidManifest(xml.duplicate()),
                result.signerCertificates.mapTo(mutableSetOf()) { Signature(it.encoded) },
            )
        }
    } catch (_: Exception) {
        null
    } catch (_: LinkageError) {
        null
    }

    suspend fun matches(file: File, release: AndroidAppRelease, asset: AndroidReleaseAsset): Boolean {
        val candidate = verifiedArchive(file, release, asset) ?: return false
        val installed = manager.getPackageInfo(BuildConfig.APPLICATION_ID, signed)
        val signers = installed.currentSigners()
        return candidate.packageName == installed.packageName && candidate.versionCode > installed.longVersionCode &&
            signers.isNotEmpty() && candidate.signers == signers
    }

    suspend fun matchesForExport(file: File, target: UpdateCandidate): Boolean {
        val candidate = verifiedArchive(file, target.release, target.asset, exportOnly = true) ?: return false
        return candidate.packageName == BuildConfig.APPLICATION_ID && candidate.signers.isNotEmpty() &&
            candidate.signers == manager.getPackageInfo(BuildConfig.APPLICATION_ID, signed).currentSigners()
    }

    class SavedApk(val uri: Uri, val name: String)

    /** Publish one new Downloads item atomically. Never replace files the user already owns. */
    suspend fun export(resolver: ContentResolver, source: File, target: UpdateCandidate): SavedApk? {
        if (!matchesForExport(source, target)) return null
        if (cache.usableSpace < source.length() + 16L * 1024 * 1024) {
            throw UpdateSpaceFailure()
        }
        val name = target.asset.name.dropLast(4).replace(Regex("[^A-Za-z0-9._+-]"), "_")
            .take(180).trim('.').ifEmpty { "Rinlo" } + ".apk"
        val downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Rinlo")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        currentCoroutineContext().ensureActive()
        val item = checkNotNull(resolver.insert(downloads, values))
        var published = false
        try {
            source.inputStream().use { input ->
                checkNotNull(resolver.openOutputStream(item, "w")).use { out ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        out.write(buffer, 0, count)
                    }
                }
            }
            // Check the completed, still-private Downloads item, not just the source bytes.
            if (!checkNotNull(resolver.openInputStream(item)).use { verifiedBytes(it, target.asset) }) return null
            val filename = resolver.query(item, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name
            currentCoroutineContext().ensureActive()
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            check(resolver.update(item, values, null, null) == 1)
            published = true
            return SavedApk(item, filename)
        } finally {
            if (!published) runCatching { resolver.delete(item, null, null) }
        }
    }

    /** Import only a user-selected local regular file. Ignore caller-supplied filename, version and digest.
     * The installed app's signing certificates are authoritative. A digest binds the verified bytes to
     * retries after the system installer permission screen, not to an untrusted manifest. */
    suspend fun importDebugApk(descriptor: ParcelFileDescriptor): UpdateCandidate {
        check(BuildConfig.DEBUG)
        val stat = Os.fstat(descriptor.fileDescriptor)
        check(OsConstants.S_ISREG(stat.st_mode) && stat.st_size in 1L..512L * 1024 * 1024)
        val incoming = stage(stat.st_size)
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { source ->
                incoming.outputStream().buffered().use { out ->
                    val buffer = ByteArray(128 * 1024)
                    var remaining = stat.st_size
                    while (remaining > 0L) {
                        currentCoroutineContext().ensureActive()
                        val count = source.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                        check(count > 0)
                        sha.update(buffer, 0, count)
                        out.write(buffer, 0, count)
                        remaining -= count
                    }
                    check(source.read() == -1)
                }
            }
            currentCoroutineContext().ensureActive()
            val digest = sha.digest().toHexString()
            val archive = checkNotNull(manager.getPackageArchiveInfo(incoming.absolutePath, signed))
            val build = archive.longVersionCode
            val asset = AndroidReleaseAsset(build, "Rinlo-debug.apk", stat.st_size, digest)
            val target = AndroidAppRelease("local-debug-$build", archive.versionName.orEmpty().take(80), "", "", build, listOf(asset))
            check(matches(incoming, target, asset))
            currentCoroutineContext().ensureActive()
            publish(incoming, asset)
            return UpdateCandidate(target, asset, local = true)
        } finally {
            incoming.delete()
        }
    }

    private fun PackageInfo.currentSigners() = signingInfo?.apkContentsSigners.orEmpty().toSet()
}

internal class UpdateSpaceFailure : Exception()

/** Resolve a trusted handler first. Never send a private package URI to a generic chooser. */
internal fun Context.updatePermissionIntent(): Intent = checkNotNull(
    trustedUpdateIntent(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", packageName, null)),
        installer = false),
)

@Suppress("DEPRECATION")
internal fun Context.updateInstallerIntent(apk: File): Intent {
    val uri = FileProvider.getUriForFile(this, "$packageName.update-files", apk)
    check(uri.path == "/installer-handoff/${apk.name}")
    // Some vendor installers only advertise VIEW for a content URI and APK MIME type.
    for (action in listOf(Intent.ACTION_INSTALL_PACKAGE, Intent.ACTION_VIEW)) {
        val intent = Intent(action)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("Rinlo", uri) }
        trustedUpdateIntent(intent, installer = true)?.let { return it }
    }
    error("System installer unavailable")
}

private fun Context.trustedUpdateIntent(intent: Intent, installer: Boolean): Intent? {
    val flags = PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
    val trusted = packageManager.queryIntentActivities(intent, flags)
        .mapNotNull { it.activityInfo }
        .filter {
            it.exported && it.enabled && it.applicationInfo.enabled &&
                it.applicationInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0 &&
                (!installer || packageManager.checkPermission(Manifest.permission.INSTALL_PACKAGES, it.packageName) ==
                    PackageManager.PERMISSION_GRANTED)
        }.map { ComponentName(it.packageName, it.name) }.distinct()
    val default = packageManager.resolveActivity(intent, flags)?.activityInfo?.let { ComponentName(it.packageName, it.name) }
    intent.component = trusted.singleOrNull() ?: default?.takeIf { it in trusted } ?: return null
    return intent
}
