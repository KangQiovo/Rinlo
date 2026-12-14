package io.github.kangqiovo.rinlo.session

import androidx.sqlite.SQLiteConnection
import de.connect2x.trixnity.clientserverapi.client.ClassicMatrixClientAuthProviderData
import de.connect2x.trixnity.core.model.keys.DeviceKeys
import java.io.File
import kotlinx.serialization.json.Json

internal enum class BootstrapState { ACTIVE, COMPLETE, TERMINAL }

/** Authentication durability only. The SDK remains the sole owner of Matrix/Olm state. */
internal class BootstrapJournal private constructor(private val connection: SQLiteConnection) : AutoCloseable {
    private var closed = false
    var state: BootstrapState = BootstrapState.TERMINAL
        private set
    var authentication: ClassicMatrixClientAuthProviderData? = null
        private set
    var identity: DeviceKeys? = null
        private set

    fun updateAuthentication(value: ClassicMatrixClientAuthProviderData) {
        check(state == BootstrapState.ACTIVE)
        replace(BootstrapState.ACTIVE, value, identity)
    }

    fun recordIdentity(value: DeviceKeys) {
        check(state != BootstrapState.TERMINAL)
        identity?.let { check(it == value); return }
        check(state == BootstrapState.ACTIVE)
        replace(state, authentication, value)
    }

    fun complete(value: DeviceKeys) {
        check(state == BootstrapState.ACTIVE)
        check(identity == value)
        replace(BootstrapState.COMPLETE, null, value)
    }

    fun terminal() = replace(BootstrapState.TERMINAL, null, identity)

    private fun replace(
        next: BootstrapState,
        auth: ClassicMatrixClientAuthProviderData?,
        keys: DeviceKeys?,
    ) {
        val authJson = auth?.let { json.encodeToString(ClassicMatrixClientAuthProviderData.serializer(), it) }
        val keysJson = keys?.let { json.encodeToString(DeviceKeys.serializer(), it) }
        check(authJson == null || authJson.length in 1..MAX_JSON)
        check(keysJson == null || keysJson.length in 1..MAX_JSON)
        transaction {
            connection.prepare("UPDATE bootstrap SET state=?,auth_json=?,identity_json=? WHERE singleton=1").use {
                it.bindText(1, next.name)
                if (authJson == null) it.bindNull(2) else it.bindText(2, authJson)
                if (keysJson == null) it.bindNull(3) else it.bindText(3, keysJson)
                it.step()
            }
            connection.prepare("SELECT changes()").use { check(it.step() && it.getLong(0) == 1L) }
        }
        state = next
        authentication = auth
        identity = keys
    }

    private fun load() {
        connection.prepare("PRAGMA user_version").use { check(it.step() && it.getLong(0) == 1L) }
        connection.prepare("SELECT singleton,format_version,state,auth_json,identity_json FROM bootstrap").use {
            check(it.step() && it.getLong(0) == 1L && it.getLong(1) == 1L)
            val next = BootstrapState.valueOf(it.getText(2))
            val auth = if (it.isNull(3)) null else it.getText(3).also { value -> check(value.length in 1..MAX_JSON) }
                .let { value -> json.decodeFromString(ClassicMatrixClientAuthProviderData.serializer(), value) }
            val keys = if (it.isNull(4)) null else it.getText(4).also { value -> check(value.length in 1..MAX_JSON) }
                .let { value -> json.decodeFromString(DeviceKeys.serializer(), value) }
            check((next == BootstrapState.ACTIVE) == (auth != null))
            check(next != BootstrapState.COMPLETE || keys != null)
            check(!it.step())
            state = next
            authentication = auth
            identity = keys
        }
    }

    private inline fun transaction(block: () -> Unit) {
        connection.prepare("BEGIN IMMEDIATE").use { it.step() }
        try {
            block()
            connection.prepare("COMMIT").use { it.step() }
        } catch (failure: Throwable) {
            try { connection.prepare("ROLLBACK").use { it.step() } } catch (_: Throwable) { }
            throw failure
        }
    }

    override fun close() {
        if (!closed) { connection.close(); closed = true }
    }

    companion object {
        private const val MAX_JSON = 65_536
        internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

        fun open(file: File, key: ByteArray): BootstrapJournal {
            check(file.isFile && file.length() > 0L && file.canonicalFile == file.absoluteFile)
            val connection = sessionEncryptedDriver(key).open(file.absolutePath)
            return try { configureDurability(connection); BootstrapJournal(connection).apply { load() } }
            catch (failure: Throwable) { connection.close(); throw failure }
        }

        fun create(
            file: File,
            key: ByteArray,
            auth: ClassicMatrixClientAuthProviderData? = null,
            completedIdentity: DeviceKeys? = null,
            terminal: Boolean = false,
        ): BootstrapJournal {
            check(!file.exists() && file.canonicalFile == file.absoluteFile)
            check(if (terminal) auth == null else (auth != null) != (completedIdentity != null))
            val connection = sessionEncryptedDriver(key).open(file.absolutePath)
            return try {
                configureDurability(connection)
                BootstrapJournal(connection).apply {
                    transaction {
                        connection.prepare(
                            "CREATE TABLE bootstrap (singleton INTEGER PRIMARY KEY CHECK(singleton=1)," +
                                "format_version INTEGER NOT NULL CHECK(format_version=1)," +
                                "state TEXT NOT NULL CHECK(state IN ('ACTIVE','COMPLETE','TERMINAL'))," +
                                "auth_json TEXT,identity_json TEXT," +
                                "CHECK((state='ACTIVE' AND auth_json IS NOT NULL) OR " +
                                "(state IN ('COMPLETE','TERMINAL') AND auth_json IS NULL)))"
                        ).use { it.step() }
                        connection.prepare(
                            "INSERT INTO bootstrap(singleton,format_version,state,auth_json,identity_json) VALUES(1,1,?,?,?)"
                        ).use {
                            it.bindText(1, if (terminal) "TERMINAL" else if (auth != null) "ACTIVE" else "COMPLETE")
                            if (auth == null) it.bindNull(2)
                            else it.bindText(2, json.encodeToString(ClassicMatrixClientAuthProviderData.serializer(), auth))
                            if (completedIdentity == null) it.bindNull(3)
                            else it.bindText(3, json.encodeToString(DeviceKeys.serializer(), completedIdentity))
                            it.step()
                        }
                        connection.prepare("PRAGMA user_version=1").use { it.step() }
                    }
                    load()
                }
            } catch (failure: Throwable) { connection.close(); throw failure }
        }

        private fun configureDurability(connection: SQLiteConnection) {
            connection.prepare("PRAGMA journal_mode=DELETE").use { check(it.step() && it.getText(0).equals("delete", true)) }
            connection.prepare("PRAGMA synchronous=FULL").use { it.step() }
            connection.prepare("PRAGMA synchronous").use { check(it.step() && it.getLong(0) == 2L) }
        }
    }
}
