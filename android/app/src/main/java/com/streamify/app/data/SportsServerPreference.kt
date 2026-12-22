package com.streamify.app.data

import java.util.Locale

/** Store a server label rather than an event URL that can expire or change. */
internal object SportsServerPreference {
    fun key(label: String) = label.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

    fun source(sources: List<Stream>, preference: String?): Stream? {
        val saved = preference?.let(::key)?.takeIf { it.isNotBlank() } ?: return sources.firstOrNull()
        sources.firstOrNull { key(it.label) == saved }?.let { return it }
        if ('·' in saved) {
            val provider = saved.substringBefore('·').trim()
            sources.firstOrNull { '·' in it.label && key(it.label).substringBefore('·').trim() == provider }?.let { return it }
        }
        return sources.firstOrNull()
    }
}
