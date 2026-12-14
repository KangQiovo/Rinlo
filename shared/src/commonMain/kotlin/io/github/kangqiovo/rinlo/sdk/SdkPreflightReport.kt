package io.github.kangqiovo.rinlo.sdk

/** Bounded local diagnostics; this does not certify Matrix network E2EE or media storage. */
data class SdkPreflightReport(
    val nativeCryptoVerified: Boolean,
    val repositoryRoundTripVerified: Boolean,
    val wrongKeyRejected: Boolean,
    /** Known synthetic markers and native pickle fields were absent in database files. */
    val plaintextAbsent: Boolean,
    /** A previous committed diagnostic record was restored; process restart is tested externally. */
    val recoveredPreviousRun: Boolean,
    val successfulRuns: Long,
    val scannedDatabaseFiles: Int,
)

/** Contains only a fixed stage name; SDK exceptions and secrets must not enter UI/log output. */
class SdkPreflightFailure(val stage: String, val failureType: String = "Unknown") :
    IllegalStateException("Local SDK check failed: $stage ($failureType)")

class LocalKeyUnavailableException : IllegalStateException("Local database key is unavailable or damaged")
