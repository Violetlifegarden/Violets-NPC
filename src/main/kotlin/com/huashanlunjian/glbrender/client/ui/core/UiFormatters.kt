package com.huashanlunjian.glbrender.client.ui.core

import java.util.Locale
import kotlin.math.floor

/**
 * Pure-JVM formatting and parsing utilities shared across editor tabs and sub-screens.
 *
 * Centralizes fixed-decimal float formatting, world-coordinate rendering, and hex color parsing/formatting so
 * individual screens do not re-implement slightly divergent helpers.
 */
object UiFormatters {
    const val OPAQUE_ALPHA: Int = 0xFF000000.toInt()
    const val DEFAULT_NO_TINT: Int = 0xFFFFFFFF.toInt()

    fun fixed(value: Float, decimals: Int): String {
        val places = decimals.coerceAtLeast(0)
        return String.format(Locale.ROOT, "%.${places}f", value)
    }

    fun coord(value: Double): String {
        if (!value.isFinite()) return "0"
        return if (value == floor(value)) value.toLong().toString()
        else String.format(Locale.ROOT, "%.2f", value)
    }

    /** Formats a 24-bit RGB color as 6 uppercase hex digits (e.g. `FFAA00`). */
    fun rgbToHex(color: Int): String = String.format(Locale.ROOT, "%06X", color and 0xFFFFFF)

    /**
     * Parses a 1..6 digit RGB hex string (optional leading `#`, surrounding whitespace ignored).
     * Rejects signs (`+`/`-`) and non-hex characters, returning null on invalid input.
     */
    fun parseRgbHex(text: String): Int? {
        val hex = text.trim().removePrefix("#")
        if (hex.isEmpty() || hex.length > 6 || !isHexDigits(hex)) return null
        return hex.toIntOrNull(16)?.and(0xFFFFFF)
    }

    /**
     * Formats an ARGB tint for display: [noTint] becomes blank, opaque colors format as 6-digit `RRGGBB`, and
     * translucent tints preserve their alpha channel as 8-digit `AARRGGBB`.
     */
    fun tintToHex(tint: Int, noTint: Int = DEFAULT_NO_TINT): String {
        if (tint == noTint) return ""
        return if ((tint ushr 24) == 0xFF) {
            String.format(Locale.ROOT, "%06X", tint and 0xFFFFFF)
        } else {
            String.format(Locale.ROOT, "%08X", tint)
        }
    }

    /**
     * Parses a 6-digit (`RRGGBB`, opaque) or 8-digit (`AARRGGBB`) tint hex string, tolerating an optional leading `#`.
     * Blank or invalid input resolves to [noTint].
     */
    fun hexToTint(text: String, noTint: Int = DEFAULT_NO_TINT): Int {
        val hex = text.trim().removePrefix("#")
        if (hex.isEmpty() || !isHexDigits(hex)) return noTint
        val value = hex.toLongOrNull(16) ?: return noTint
        return when (hex.length) {
            6 -> (0xFF000000L or value).toInt()
            8 -> value.toInt()
            else -> noTint
        }
    }

    fun opaqueColor(rgb: Int): Int = OPAQUE_ALPHA or (rgb and 0xFFFFFF)

    private fun isHexDigits(text: String): Boolean {
        for (i in text.indices) {
            val c = text[i]
            val valid = (c in '0'..'9') || (c in 'a'..'f') || (c in 'A'..'F')
            if (!valid) return false
        }
        return true
    }
}
