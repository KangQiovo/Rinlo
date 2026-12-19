package io.github.kangqiovo.rinlo

import android.content.Context
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.kangqiovo.rinlo.ui.MomentsLocalMedia
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val DraftGrantLifetime = 7L * 24 * 60 * 60 * 1000

internal fun List<MomentsLocalMedia>.draftUris(): Set<String> = buildSet {
    for (item in this@draftUris) {
        add(item.uri)
        item.pairedVideoUri?.let(::add)
    }
}

/** Android grants belong to the whole package. Own only a grant we acquired
 * ourselves, and only while its OS generation still matches. */
internal class DraftGrantLease(val acquired: Long, val holders: MutableMap<String, Long>) {
    fun retain(holder: String, now: Long) { holders[holder] = now + DraftGrantLifetime }
    fun releaseIfUnused(now: Long, persistedAt: Long?, release: () -> Unit): Boolean {
        if (persistedAt != acquired) return true
        holders.entries.removeAll { it.value <= now }
        if (holders.isNotEmpty()) return false
        release()
        return true
    }
}

internal interface DraftGrantAccess {
    fun reads(): Map<String, Long>
    fun take(uri: Uri)
    fun release(uri: Uri)
    fun token(value: String): String
    fun ledger(): String?
    fun commit(value: String?): Boolean
}

private class AndroidDraftGrantAccess(context: Context) : DraftGrantAccess {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val prefs = app.getSharedPreferences("moment-draft-grants-v1", Context.MODE_PRIVATE)

    private fun signer(): Mac {
        val alias = "${app.packageName}.moment-draft-grants.v1"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = store.getKey(alias, null) ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore"
        ).run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).build())
            generateKey()
        }
        return Mac.getInstance("HmacSHA256").apply { init(key) }
    }

    private val mac by lazy { signer() }
    override fun token(value: String) = mac.doFinal(value.encodeToByteArray()).toHexString()
    override fun reads() = resolver.persistedUriPermissions.filter { it.isReadPermission }
        .associate { it.uri.toString() to it.persistedTime }
    override fun take(uri: Uri) = resolver.takePersistableUriPermission(uri, FLAG_GRANT_READ_URI_PERMISSION)
    override fun release(uri: Uri) = resolver.releasePersistableUriPermission(uri, FLAG_GRANT_READ_URI_PERMISSION)
    override fun ledger(): String? = prefs.getString("leases", null)
    override fun commit(value: String?) = prefs.edit().putString("leases", value).commit()
}

/** Only keyed fingerprints and times are kept in the package-wide reference
 * index. The actual URI and draft content remain in the encrypted account DB. */
internal class MomentDraftGrants(private val system: DraftGrantAccess, private val namespace: String,
    private val userId: String, private val clock: () -> Long = System::currentTimeMillis) {
    constructor(context: Context, namespace: String, userId: String) :
        this(AndroidDraftGrantAccess(context), namespace, userId)

    // acquire contains only fresh picker results. Saving text or starting
    // the app must never acquire a permission again or extend its seven days.
    suspend fun update(key: String? = null, wanted: Set<String> = emptySet(),
        acquire: Set<String> = emptySet(), retire: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        synchronized(lock) {
            try {
                system.reconcile(key, wanted, acquire, retire)
            } catch (_: Exception) { false }
        }
    }

    private fun DraftGrantAccess.reconcile(key: String?, wanted: Set<String>, acquire: Set<String>, retire: Boolean): Boolean {
        val saved = ledger()
        if (saved == null && wanted.isEmpty()) return true
        val ledger = if (saved == null) JSONObject() else JSONObject(saved)
        val owner = token("account\u0000$namespace\u0000$userId") + "."
        val holder = key?.let { owner + token("draft\u0000$it") }
        val now = clock()
        val before = reads()
        val generations = ledger.keys().asSequence().map { ledger.getJSONObject(it).getLong("issued") }.toSet()
        val tokens = (before.filterValues { it in generations }.keys + acquire).associateBy { token("uri\u0000$it") }
        for (raw in acquire - before.keys) {
            val uri = Uri.parse(raw)
            if (uri.scheme != "content" || uri.authority.isNullOrBlank()) continue
            try { take(uri) }
            catch (_: SecurityException) { /* A transient picker grant can still be used this session. */ }
            catch (_: IllegalArgumentException) { /* Provider does not support persistence. */ }
        }
        val actual = if (acquire.isNotEmpty()) reads() else before
        val acquired = (acquire - before.keys).intersect(actual.keys)
        val updated = JSONObject()
        for ((fingerprint, raw) in tokens) {
            val issued = actual[raw] ?: continue
            val existing = ledger.optJSONObject(fingerprint)
            val lease = when {
                raw in acquired -> DraftGrantLease(issued, mutableMapOf())
                existing != null && existing.getLong("issued") == issued -> {
                    val refs = existing.getJSONObject("holders")
                    DraftGrantLease(issued, refs.keys().asSequence().associateWith(refs::getLong).toMutableMap())
                }
                else -> continue // Foreign, pre-existing, or renewed by a different feature.
            }
            if (retire) lease.holders.keys.removeAll { it.startsWith(owner) }
            if (holder != null) {
                if (raw !in wanted) lease.holders.remove(holder)
                else if (raw in acquire) lease.retain(holder, now)
            }
            val released = try {
                lease.releaseIfUnused(now, issued) {
                    if (reads()[raw] == issued) release(Uri.parse(raw))
                }
            } catch (_: SecurityException) { false }
            if (!released) updated.put(fingerprint, JSONObject().put("issued", issued).put("holders", JSONObject(lease.holders)))
        }
        if (updated.toString() != saved) {
            if (!commit(updated.toString().takeIf { updated.length() != 0 })) {
                for (raw in acquired) if (reads()[raw] == actual[raw]) {
                    try { release(Uri.parse(raw)) }
                    catch (_: SecurityException) { }
                }
                return false
            }
        }
        return reads().keys.containsAll(wanted)
    }

    private companion object { val lock = Any() }
}
