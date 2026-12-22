package com.streamify.app.data

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale
import kotlin.math.pow

class ChatAppearanceTest {
    @Test fun usernameColorsMatchTheIosVectorsAndDoNotDependOnLocaleOrUnicodeComposition() {
        assertEquals("#7ed5b0", chatNameColorHex("Maya"))
        assertEquals("#f3d87a", chatNameColorHex("Jordan"))
        assertEquals("#b5dc83", chatNameColorHex("Élise"))
        assertEquals(chatNameColorHex("Élise"), chatNameColorHex("  E\u0301LISE\n"))
        val old = Locale.getDefault()
        try {
            val value = chatNameColorHex("ILIAS")
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(value, chatNameColorHex("ILIAS"))
        } finally { Locale.setDefault(old) }
        assertEquals("#14694e", chatNameColorHex("Maya", light = true))
    }
    @Test fun allUsernameColorsAreReadableInTheirMatchingTheme() {
        fun luminance(hex: String): Double {
            val channels = hex.drop(1).chunked(2).map { it.toInt(16) / 255.0 }.map { if (it <= .04045) it / 12.92 else ((it + .055) / 1.055).pow(2.4) }
            return channels[0] * .2126 + channels[1] * .7152 + channels[2] * .0722
        }
        val dark = (0..1000).map { chatNameColorHex("Viewer$it") }.toSet()
        val light = (0..1000).map { chatNameColorHex("Viewer$it", true) }.toSet()
        assertEquals(10, dark.size); assertEquals(10, light.size)
        dark.forEach { assertTrue("Dark $it", (luminance(it) + .05) / (.01 + .05) >= 4.5) }
        light.forEach { assertTrue("Light $it", 1.05 / (luminance(it) + .05) >= 4.5) }
    }
}
