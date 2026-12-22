package com.streamify.app.data

import java.text.Normalizer
import java.util.Locale

/** Stable FNV-1a username colors shared with iOS, independent of JVM hash randomization. */
fun chatNameColorHex(name: String, light: Boolean = false): String {
    val colors = if (light) listOf("#a62743", "#925014", "#796100", "#416817", "#14694e", "#096979", "#315ca8", "#7045a0", "#934394", "#a33e70")
        else listOf("#ff929b", "#f3b278", "#f3d87a", "#b5dc83", "#7ed5b0", "#78d3de", "#9ebcff", "#c2a6ff", "#e5a0ef", "#f2a9cc")
    val normalized = Normalizer.normalize(name.trim(), Normalizer.Form.NFC).lowercase(Locale.ROOT)
    var hash = 2166136261L
    ("color:" + normalized).toByteArray(Charsets.UTF_8).forEach { byte ->
        hash = ((hash xor (byte.toLong() and 255)) * 16777619L) and 0xffffffffL
    }
    return colors[(hash % colors.size).toInt()]
}
