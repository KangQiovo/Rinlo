package io.github.kangqiovo.rinlo

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.math.BigDecimal
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.time.LocalDate
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class AiModelUsage(
    val date: String,
    val protocol: AiProtocol,
    val model: String,
    val requests: Long,
    val inputTokens: Long,
    val outputTokens: Long,
    val webSearchCalls: Long,
    val tokenReportedRequests: Long,
    val pricedRequests: Long,
    val estimatedCost: String?,
    // Older records counted complete token pairs only. Preserve any known nonzero partial totals.
    val hasInput: Boolean = tokenReportedRequests > 0L || inputTokens > 0L,
    val hasOutput: Boolean = tokenReportedRequests > 0L || outputTokens > 0L,
)

internal data class AiUsageSummary(
    val totalRequests: Long = 0,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val webSearchCalls: Long = 0,
    val tokenReportedRequests: Long = 0,
    val pricedRequests: Long = 0,
    val estimatedCost: String? = null,
    val byModel: List<AiModelUsage> = emptyList(),
)

/** Separate no-backup files contain encrypted connection settings and numeric usage only. */
internal class AiStorage(context: Context, namespace: String = "rinlo-ai") {
    private val directory = context.applicationContext.noBackupFilesDir
    private val keyAlias = "${context.packageName}.$namespace.v1"
    private val configuration = AtomicFile(File(directory, "$namespace-configuration"))
    private val ledger = AtomicFile(File(directory, "$namespace-usage"))

    init { require(namespace.matches(Regex("[a-z0-9-]{1,64}"))) }

    suspend fun readConfig(): AiConfig? = storage {
        val value = read(configuration, CONFIG_RECORD) ?: return@storage null
        val extra = value.getJSONObject("headers")
        val config = AiConfig(
            protocol = AiProtocol.valueOf(value.getString("protocol")),
            baseUrl = value.getString("baseUrl"),
            apiKey = value.getString("apiKey"),
            model = value.getString("model"),
            headers = extra.keys().asSequence().associateWith(extra::getString),
            balancePath = value.optionalString("balancePath"),
            inputPricePerMillion = value.optionalString("inputPrice"),
            outputPricePerMillion = value.optionalString("outputPrice"),
        )
        validateAiConfig(config, requireModel = false)
        config
    }

    suspend fun writeConfig(config: AiConfig?) {
        if (config != null) validateAiConfig(config, requireModel = false)
        storage {
            if (config == null) {
                configuration.delete()
                check(!configuration.baseFile.exists())
                return@storage
            }
            val value = JSONObject()
                .put("protocol", config.protocol.name).put("baseUrl", config.baseUrl)
                .put("apiKey", config.apiKey).put("model", config.model)
                .put("headers", JSONObject(config.headers))
                .put("balancePath", config.balancePath ?: JSONObject.NULL)
                .put("inputPrice", config.inputPricePerMillion ?: JSONObject.NULL)
                .put("outputPrice", config.outputPricePerMillion ?: JSONObject.NULL)
            write(configuration, CONFIG_RECORD, value)
        }
    }

    suspend fun record(config: AiConfig, usage: AiUsage) {
        validateAiConfig(config)
        val inputPrice = aiPrice(config.inputPricePerMillion)
        val outputPrice = aiPrice(config.outputPricePerMillion)
        val input = usage.inputTokens
        val output = usage.outputTokens
        val web = usage.webSearchCalls
        if (listOfNotNull(input, output, web).any { it !in 0..1_000_000_000L }) {
            throw AiFailure(AiFailureReason.BAD_RESPONSE)
        }
        val estimated = if (inputPrice != null && outputPrice != null && input != null && output != null) {
            inputPrice.multiply(BigDecimal.valueOf(input)).add(outputPrice.multiply(BigDecimal.valueOf(output)))
                .movePointLeft(6)
        } else null
        storage {
            val date = LocalDate.now().toString()
            val entries = readEntries().toMutableList()
            val at = entries.indexOfFirst { it.date == date && it.protocol == config.protocol && it.model == config.model }
            val before = entries.getOrNull(at) ?: AiModelUsage(
                date = date, protocol = config.protocol, model = config.model, requests = 0,
                inputTokens = 0, outputTokens = 0, webSearchCalls = 0,
                tokenReportedRequests = 0, pricedRequests = 0, estimatedCost = null,
            )
            val entry = before.copy(
                requests = Math.addExact(before.requests, 1L),
                inputTokens = Math.addExact(before.inputTokens, input ?: 0L),
                outputTokens = Math.addExact(before.outputTokens, output ?: 0L),
                webSearchCalls = Math.addExact(before.webSearchCalls, web ?: 0L),
                tokenReportedRequests = Math.addExact(before.tokenReportedRequests, if (input != null && output != null) 1L else 0L),
                pricedRequests = Math.addExact(before.pricedRequests, if (estimated != null) 1L else 0L),
                estimatedCost = addCost(before.estimatedCost, estimated),
                hasInput = before.hasInput || input != null,
                hasOutput = before.hasOutput || output != null,
            )
            if (at < 0) entries.add(entry) else entries[at] = entry
            write(ledger, USAGE_RECORD, JSONObject().put("entries", JSONArray(entries.map { it.json() })))
        }
    }

    suspend fun summary(): AiUsageSummary = storage {
        val entries = readEntries().sortedWith(
            compareByDescending<AiModelUsage> { it.date }.thenBy { it.protocol.name }.thenBy { it.model },
        )
        val costs = entries.mapNotNull { it.estimatedCost?.toBigDecimal() }
        AiUsageSummary(
            totalRequests = entries.sumOf(AiModelUsage::requests),
            inputTokens = entries.sumOf(AiModelUsage::inputTokens),
            outputTokens = entries.sumOf(AiModelUsage::outputTokens),
            webSearchCalls = entries.sumOf(AiModelUsage::webSearchCalls),
            tokenReportedRequests = entries.sumOf(AiModelUsage::tokenReportedRequests),
            pricedRequests = entries.sumOf(AiModelUsage::pricedRequests),
            estimatedCost = costs.takeIf { it.isNotEmpty() }?.fold(BigDecimal.ZERO, BigDecimal::add)?.decimalText(),
            byModel = entries,
        )
    }

    suspend fun clearUsage() = storage {
        ledger.delete()
        check(!ledger.baseFile.exists())
    }

    private fun readEntries(): List<AiModelUsage> {
        val entries = read(ledger, USAGE_RECORD)?.getJSONArray("entries") ?: return emptyList()
        return List(entries.length()) { index ->
            val row = entries.getJSONObject(index)
            val entry = AiModelUsage(
                date = row.getString("date"), protocol = AiProtocol.valueOf(row.getString("protocol")),
                model = row.getString("model"), requests = row.getLong("requests"),
                inputTokens = row.getLong("input"), outputTokens = row.getLong("output"),
                webSearchCalls = row.getLong("web"), tokenReportedRequests = row.getLong("reported"),
                pricedRequests = row.getLong("priced"), estimatedCost = row.optionalString("estimate"),
            )
            entry.copy(
                hasInput = entry.hasInput || row.optBoolean("inputZero"),
                hasOutput = entry.hasOutput || row.optBoolean("outputZero"),
            )
        }
    }

    private fun read(atomic: AtomicFile, record: String): JSONObject? {
        val source = try {
            atomic.openRead()
        } catch (missing: FileNotFoundException) {
            if (!atomic.baseFile.exists()) return null
            throw missing
        }
        val bytes = source.use { it.readNBytes(MAX_FILE_BYTES + 1) }
        try {
            check(bytes.size in HEADER_BYTES + 1..MAX_FILE_BYTES && bytes[0] == FORMAT_VERSION)
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(
                Cipher.DECRYPT_MODE, key(create = false),
                GCMParameterSpec(128, bytes.copyOfRange(1, HEADER_BYTES)),
            )
            cipher.updateAAD(record.encodeToByteArray())
            val plaintext = cipher.doFinal(bytes, HEADER_BYTES, bytes.size - HEADER_BYTES)
            return try {
                JSONObject(plaintext.decodeToString(throwOnInvalidSequence = true))
            } finally {
                plaintext.fill(0)
            }
        } finally {
            bytes.fill(0)
        }
    }

    private fun write(atomic: AtomicFile, record: String, value: JSONObject) {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        check(cipher.iv.size == HEADER_BYTES - 1)
        cipher.updateAAD(record.encodeToByteArray())
        val plaintext = value.toString().encodeToByteArray()
        val encrypted = try {
            check(plaintext.size <= MAX_FILE_BYTES - HEADER_BYTES - 16)
            cipher.doFinal(plaintext)
        } finally {
            plaintext.fill(0)
        }
        try {
            val output = atomic.startWrite()
            try {
                output.write(FORMAT_VERSION.toInt())
                output.write(cipher.iv)
                output.write(encrypted)
                atomic.finishWrite(output)
            } catch (error: IOException) {
                atomic.failWrite(output)
                throw error
            }
        } finally {
            encrypted.fill(0)
        }
    }

    private fun key(create: Boolean): SecretKey {
        val keystore = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (keystore.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        check(create)
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        keyGenerator.init(
            KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return keyGenerator.generateKey()
    }

    private suspend fun <T> storage(action: () -> T): T = withContext(Dispatchers.IO) {
        synchronized(storageLock) {
            try {
                action()
            } catch (_: IOException) {
                throw AiFailure(AiFailureReason.UNAVAILABLE)
            } catch (_: GeneralSecurityException) {
                throw AiFailure(AiFailureReason.UNAVAILABLE)
            } catch (_: JSONException) {
                throw AiFailure(AiFailureReason.UNAVAILABLE)
            } catch (_: RuntimeException) {
                throw AiFailure(AiFailureReason.UNAVAILABLE)
            }
        }
    }

    private companion object {
        val storageLock = Any()
        const val PROVIDER = "AndroidKeyStore"
        const val CIPHER = "AES/GCM/NoPadding"
        const val FORMAT_VERSION: Byte = 1
        const val HEADER_BYTES = 13
        const val MAX_FILE_BYTES = 512 * 1024
        const val CONFIG_RECORD = "rinlo.ai.config.v1"
        const val USAGE_RECORD = "rinlo.ai.usage.v1"
    }
}

private fun JSONObject.optionalString(name: String) = opt(name) as? String
private fun BigDecimal.decimalText() = stripTrailingZeros().toPlainString()

private fun addCost(before: String?, amount: BigDecimal?): String? = when {
    amount == null -> before
    before == null -> amount.decimalText()
    else -> before.toBigDecimal().add(amount).decimalText()
}

private fun AiModelUsage.json(): JSONObject = JSONObject()
    .put("date", date).put("protocol", protocol.name).put("model", model)
    .put("requests", requests).put("input", inputTokens).put("output", outputTokens).put("web", webSearchCalls)
    .put("reported", tokenReportedRequests).put("priced", pricedRequests)
    .put("estimate", estimatedCost ?: JSONObject.NULL)
    .apply {
        // Only a one-sided, explicit zero cannot be inferred from the v1 totals.
        if (tokenReportedRequests == 0L && inputTokens == 0L && hasInput) put("inputZero", true)
        if (tokenReportedRequests == 0L && outputTokens == 0L && hasOutput) put("outputZero", true)
    }
