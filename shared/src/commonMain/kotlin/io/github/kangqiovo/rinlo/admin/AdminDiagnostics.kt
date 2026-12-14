package io.github.kangqiovo.rinlo.admin

enum class AdminDiagnosticKind(val wire: String) {
    CORRECT("correct"), INCORRECT("incorrect"), FEEDBACK("feedback"),
}

/** The review queue never requests the original IP or the proof submitted by the device. */
class AdminDiagnostic(
    val id: String,
    val userId: String,
    val createdAt: Long,
    val kind: AdminDiagnosticKind,
    val region: String?,
    val carrier: String?,
    val vpn: Boolean?,
    val correction: String?,
    val message: String?,
) {
    init {
        require(id.length in 1..19 && id.first() != '0' && id.all { it in '0'..'9' })
        require(createdAt in 1L..8_640_000_000_000_000L)
        require(kind == AdminDiagnosticKind.INCORRECT || correction == null)
        require(kind != AdminDiagnosticKind.FEEDBACK || !message.isNullOrBlank())
        require(kind != AdminDiagnosticKind.CORRECT || !region.isNullOrBlank())
    }
}

class AdminDiagnostics(
    val page: AdminPage<AdminDiagnostic>,
    val correct: Long,
    val incorrect: Long,
    val feedback: Long,
) {
    fun count(kind: AdminDiagnosticKind?) = when (kind) {
        AdminDiagnosticKind.CORRECT -> correct
        AdminDiagnosticKind.INCORRECT -> incorrect
        AdminDiagnosticKind.FEEDBACK -> feedback
        null -> correct + incorrect + feedback
    }
}
