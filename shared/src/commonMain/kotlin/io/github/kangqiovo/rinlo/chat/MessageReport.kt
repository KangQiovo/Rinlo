package io.github.kangqiovo.rinlo.chat

/** Closed vocabulary. This action never accepts a message body, attachment or free-form note. */
enum class ReportCategory(val wire: String) {
    SPAM("spam"), SCAM("scam"), ABUSE("abuse"), SEXUAL("sexual"),
    VIOLENCE("violence"), PRIVACY("privacy"), OTHER("other"),
}

enum class ReportOutcome { ACCEPTED, DUPLICATE, UNAVAILABLE, RATE_LIMITED, FAILED }
