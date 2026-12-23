package com.htmlbear.textflip

import android.text.InputType.*

/** Never apply a stale command after a selection change, reformatting, or window switch. */
data class Editor(val text: String, val cursor: Int) {
    fun replace(from: Int, replacement: String, max: Int): Editor? {
        if (from !in 0 until cursor || cursor > text.length) return null
        val updated = text.replaceRange(from, cursor, replacement)
        if (max > 0 && updated.length > max) return null
        return Editor(updated, from + replacement.length)
    }
}

fun passwordType(type: Int): Boolean {
    val variant = type and TYPE_MASK_VARIATION
    return when (type and TYPE_MASK_CLASS) {
        TYPE_CLASS_TEXT -> variant == TYPE_TEXT_VARIATION_PASSWORD ||
            variant == TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || variant == TYPE_TEXT_VARIATION_WEB_PASSWORD
        TYPE_CLASS_NUMBER -> variant == TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}
