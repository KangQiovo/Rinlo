package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.clientserverapi.model.key.GetRoomKeysBackupVersionResponse
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.ErrorResponse
import de.connect2x.trixnity.core.MatrixServerException
import io.github.kangqiovo.rinlo.chat.*
import io.ktor.client.call.body
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.serialization.json.*

private fun changed(code: String?): Nothing = throw ChatBackupFailure(
    if (code == "M_BACKUP_NEEDED") ChatBackupIssue.CONFLICT else ChatBackupIssue.REFRESH_REQUIRED,
)

internal suspend fun MatrixClient.cloudBackup(command: BackupCommand, before: BackupStatus?): BackupStatus {
    try {
        return backupRequest(command, before)
    } catch (failure: ChatBackupFailure) {
        // A concurrent automatic upload can bump the etag while the user reads the confirmation.
        // Reconcile once, only for a merge of the very same snapshot into the same backup.
        if (command != BackupCommand.RESTORE || before == null ||
            failure.issue != ChatBackupIssue.REFRESH_REQUIRED) throw failure
        val fresh = backupRequest(BackupCommand.STATUS, null)
        if (!before.canResumeRestore(fresh)) throw failure
        return backupRequest(command, fresh)
    }
}

internal fun BackupStatus.canResumeRestore(fresh: BackupStatus) =
    available && compatible && manual > 0 && revision.isNotBlank() &&
        owner == fresh.owner && version == fresh.version && revision == fresh.revision &&
        fresh.compatible && fresh.manual == manual && fresh.etag != etag

private suspend fun MatrixClient.backupRequest(command: BackupCommand, before: BackupStatus?): BackupStatus {
    if (command != BackupCommand.STATUS) {
        check(before != null && before.owner == userId.full && before.available)
        val remote = api.key.getRoomKeysVersion().getOrThrow()
        if (remote !is GetRoomKeysBackupVersionResponse.V1 || remote.version != before.version) changed(null)
        if (!matchesHistoryBackup(remote, resumeBackup = command == BackupCommand.RESTORE)) {
            throw ChatBackupFailure(ChatBackupIssue.VERIFY_DEVICE)
        }
    }
    val payload = buildJsonObject {
        put("op", command.name.lowercase())
        if (command != BackupCommand.STATUS) {
            put("version", checkNotNull(before).version)
            put("etag", before.etag)
            put("revision", before.revision)
        }
    }
    val request = api.baseClient.baseClient.preparePost("/_rinlo/client/v1/chat-storage") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        contentType(ContentType.Application.Json)
        accept(ContentType.Application.Json)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 20_000L }
        setBody(payload.toString())
    }
    val data = try {
        request.execute { response ->
            if (response.status == HttpStatusCode.Conflict) {
                changed(response.body<JsonObject>()["errcode"]?.jsonPrimitive?.content)
            }
            response.requireGatewayJson()
            response.body<JsonObject>()
        }
    } catch (error: MatrixServerException) {
        if (error.statusCode != HttpStatusCode.Conflict) throw error
        changed((error.errorResponse as? ErrorResponse.CustomErrorResponse)?.errorCode)
    }
    val copy = data.getValue("copy").takeIf { it != JsonNull }?.jsonObject
    val revision = copy?.getValue("revision")?.jsonPrimitive?.content.orEmpty()
    val status = BackupStatus(
        userId.full, data.getValue("version").jsonPrimitive.content, data.getValue("etag").jsonPrimitive.content,
        revision, data.getValue("count").jsonPrimitive.int, copy?.getValue("count")?.jsonPrimitive?.int ?: 0,
        copy?.getValue("savedAt")?.jsonPrimitive?.long, copy?.getValue("bytes")?.jsonPrimitive?.long ?: 0,
        copy?.getValue("compatible")?.jsonPrimitive?.boolean ?: true, data["remaining"]?.jsonPrimitive?.int ?: 0,
    )
    check(status.automatic >= 0 && status.remaining in 0..status.manual)
    if (copy != null) check(revision.matches(Regex("[a-f0-9]{32}")) && status.manual > 0 && status.bytes > 0)
    when (command) {
        BackupCommand.STATUS -> Unit
        BackupCommand.SAVE -> check(copy != null && status.manual == status.automatic && revision != before?.revision)
        BackupCommand.RESTORE -> check(copy != null && status.compatible && revision == before?.revision &&
            data.containsKey("remaining"))
        BackupCommand.DELETE -> check(copy == null)
    }
    return status
}

// Only the allowlisted, non-secret preferences prepared by the Android adapter.
internal suspend fun MatrixClient.settingsBackupRequest(encoded: String?, layout: Boolean = false): String? {
    val kind = if (layout) "settings.layout.v1" else "settings.v1"
    val path = "/_matrix/client/v3/user/${userId.full.encodeURLPathPart()}/account_data/io.github.kangqiovo.rinlo.$kind"
    require(encoded == null || encoded.length <= 8192)
    return try {
        api.baseClient.baseClient.prepareRequest(path) {
            method = if (encoded == null) HttpMethod.Get else HttpMethod.Put
            attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
            accept(ContentType.Application.Json)
            retry { maxRetries = 0 }
            timeout { requestTimeoutMillis = 9_000 }
            if (encoded != null) {
                contentType(ContentType.Application.Json)
                setBody(encoded)
            }
        }.execute { response ->
            if (encoded == null && response.status == HttpStatusCode.NotFound) return@execute null
            check(response.status == HttpStatusCode.OK)
            response.requireGatewayJson()
            if (encoded != null) null else response.body<JsonObject>().toString().also { check(it.length <= 8192) }
        }
    } catch (e: MatrixServerException) {
        if (encoded == null && e.statusCode == HttpStatusCode.NotFound) null else throw e
    }
}
