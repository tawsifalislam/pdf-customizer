package com.pdfcustomizer.app

/**
 * Detect the dominant script / language of OCR text from Unicode ranges.
 * Used by Automatic language mode: one quick OCR pass with all four
 * languages, then the detected language is used for the whole book.
 *
 * Arabic vs Urdu: Urdu uses extra letters (ے ھ ٹ ڈ ڑ ں ہ ۓ ۃ) that
 * Arabic does not. Never reverse RTL strings — detection only reads
 * the characters, it never reorders them.
 */
object LanguageDetect {

    /** Returns "ben", "eng", "ara" or "urd", or null when no script dominates. */
    fun detect(text: String): String? {
        var ben = 0
        var ara = 0
        var lat = 0
        for (c in text) {
            when (c.code) {
                in 0x0980..0x09FF -> ben++
                in 0x0600..0x06FF, in 0x0750..0x077F, in 0xFB50..0xFDFF, in 0xFE70..0xFEFF -> ara++
                in 0x0041..0x005A, in 0x0061..0x007A -> lat++
            }
        }
        val total = ben + ara + lat
        if (total < 20) return null
        return when {
            ben * 100 / total >= 60 -> "ben"
            ara * 100 / total >= 60 -> if (isUrdu(text)) "urd" else "ara"
            lat * 100 / total >= 60 -> "eng"
            else -> null
        }
    }

    /** True when the Arabic-script text is mostly Urdu (Urdu-specific letters). */
    fun isUrdu(text: String): Boolean {
        var urduChars = 0
        var araChars = 0
        for (c in text) {
            if (c in "ےھٹڈڑںہۓۃ" || c.code in 0x06C0..0x06D5) urduChars++
            else if (c.code in 0x0600..0x06FF) araChars++
        }
        return urduChars >= 3 && urduChars * 4 >= araChars
    }

    /** A line that looks like a heading: short, no ending period, stands alone. */
    fun isHeadingLine(line: String): Boolean {
        val t = line.trim()
        if (t.length < 3 || t.length > 70) return false
        if (t.endsWith(".") || t.endsWith(",") || t.endsWith("।") || t.endsWith(";")) return false
        if (t.contains("  ")) return false
        // Headings rarely contain many digits or sentence punctuation.
        val words = t.split(Regex("\\s+"))
        return words.size in 1..10
    }
}
