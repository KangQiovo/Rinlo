package io.github.kangqiovo.rinlo.ui

import android.icu.text.Collator
import java.util.Locale

internal actual fun contactCollator(): Comparator<String> {
    val collator = Collator.getInstance(Locale.getDefault()).apply { strength = Collator.SECONDARY }
    return Comparator { left, right -> collator.compare(left, right) }
}
