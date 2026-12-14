package io.github.kangqiovo.rinlo.session

import java.text.Normalizer

internal actual fun normalizeCompatibilityCharacters(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC)
