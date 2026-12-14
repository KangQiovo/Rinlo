package io.github.kangqiovo.rinlo.session

/** The Matrix device's encryption identity. Login-device policy is managed separately. */
enum class CurrentDeviceTrust { VERIFIED, RECOVERY_REQUIRED, SETUP_REQUIRED, UNAVAILABLE }
