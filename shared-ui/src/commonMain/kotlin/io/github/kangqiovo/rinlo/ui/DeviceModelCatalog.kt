package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import io.github.kangqiovo.rinlo.ui.resources.Res
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.ExperimentalResourceApi

// A single static table shared by device rows and posts. Never cache UAs or account data here.
private val catalogLock = Mutex()
private var bundledCatalog: DeviceModelCatalog? = null

@OptIn(ExperimentalResourceApi::class)
private suspend fun readBundledCatalog() = catalogLock.withLock {
    bundledCatalog ?: try {
        withContext(Dispatchers.Default) {
            DeviceModelCatalog.read(Res.readBytes("files/mobile-models.tsv").decodeToString())
        }.also { bundledCatalog = it }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        DeviceModelCatalog.Empty
    }
}

@Composable
internal fun displayDeviceModel(serverName: String?, agent: String?): String? {
    val name = serverName?.trim()?.takeUnless { it.isEmpty() || it.equals("unknown", ignoreCase = true) }
    if (name != null || agent.isNullOrBlank()) return name
    val catalog by produceState(DeviceModelCatalog.Empty) { value = readBundledCatalog() }
    return remember(catalog, agent) { catalog.nameFromUserAgent(agent) ?: hardwareLabel(agent) }
}

// Keep application and OS tokens out of the model row. A UA hint never proves identity.
private val hardwarePart = Regex("""[\p{L}\p{N}_+.() '’&-]{1,64}""")
private val addressOrSerial = Regex("""(?:\d{1,3}\.){3}\d{1,3}|\d{12,}""")
private val appHardware = Regex("""Rinlo Android; Android [^;]+; ([^/;]+)/([^/;]+)""")
private val webHardware = Regex("""(?:^|; )Model/([^/;]+)$""")
private val browserHardware = Regex("""Android [^;)]+;\s*(?:[a-z]{2}(?:[-_][A-Z]{2})?;\s*)?([^;()]+?)(?:\s+Build/[^;)]*)?[;)]""")

private fun hardwareLabel(ua: String): String? {
    fun part(raw: String?) = raw?.trim()?.takeIf {
        hardwarePart.matches(it) && !addressOrSerial.containsMatchIn(it) &&
            it.lowercase() !in setOf("k", "unknown", "null", "wv", "mobile", "android", "build")
    }
    val parts = appHardware.matchEntire(ua)?.groupValues
    if (parts != null) {
        val model = part(parts[2]) ?: return null
        val maker = part(parts[1])
        return if (maker == null || maker.equals(model, ignoreCase = true)) model else "$maker/$model"
    }
    if (ua.startsWith("Rinlo Admin Web") && "; Model/" in ua)
        return part(webHardware.find(ua)?.groupValues?.get(1))
    return part(browserHardware.find(ua)?.groupValues?.get(1))
}

/** The catalog only supplies a marketing name when the model is unambiguous. */
internal class DeviceModelCatalog private constructor(private val models: Map<String, Map<String, String>>) {
    fun nameFromUserAgent(agent: String?): String? {
        if (agent.isNullOrBlank()) return null
        if (agent.startsWith("Rinlo Admin Web") && "; Model/" in agent) {
            val hint = webHardware.find(agent)?.groupValues?.get(1)?.trim() ?: return null
            return models[hint.uppercase()]?.values?.distinct()?.singleOrNull()
        }
        val rinlo = rinloAndroid.matchEntire(agent)
        val maker = rinlo?.groupValues?.get(1)?.trim()?.lowercase()
        val model = (rinlo?.groupValues?.get(2) ?: browserAndroid.find(agent)?.groupValues?.get(1))?.trim()
        if (model.isNullOrEmpty() || model.equals("K", ignoreCase = true) || model.equals("unknown", ignoreCase = true)) return null
        val entries = models[model.uppercase()] ?: return null
        return maker?.let(entries::get) ?: entries.values.distinct().singleOrNull()
    }

    companion object {
        val Empty = DeviceModelCatalog(emptyMap())
        private val rinloAndroid = Regex("""Rinlo Android; Android [^;]+; ([^/;]+)/([^;]+)""")
        private val browserAndroid = browserHardware

        fun read(resource: String): DeviceModelCatalog {
            val models = mutableMapOf<String, MutableMap<String, String>>()
            resource.lineSequence().filter { it.isNotEmpty() && !it.startsWith('#') }.forEach { line ->
                val fields = line.split('\t', limit = 3)
                if (fields.size == 3) models.getOrPut(fields[0], ::mutableMapOf)[fields[1]] = fields[2]
            }
            return DeviceModelCatalog(models)
        }
    }
}
