package com.varun.obsidian.features.player.fluid.parser


object RtlDetector {
    // Hebrew, Arabic, Arabic Supplement/Extended, Syriac, Thaana, and related presentation forms.
    private val RTL_REGEX = Regex(
        "[\\u0591-\\u07FF\\uFB1D-\\uFDFD\\uFE70-\\uFEFC]"
    )

    /** True if [text] contains any strong RTL character. */
    fun isRtl(text: String): Boolean = RTL_REGEX.containsMatchIn(text)
}
