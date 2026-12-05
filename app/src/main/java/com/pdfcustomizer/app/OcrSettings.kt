package com.pdfcustomizer.app

import android.content.Context

/**
 * Which on-device OCR engine to use, chosen by the user on the main
 * screen (section 2) and saved in SharedPreferences. Default is
 * Tesseract, so existing users see no change.
 *
 * A third engine can be added later the same way: add an enum entry,
 * a radio button, and a branch in [MainActivity]'s OCR dispatch.
 */
enum class OcrEngineKind(val label: String, val sourceLabel: String) {
    TESSERACT("Tesseract", "OCR"),
    PADDLE("PaddleOCR", "PaddleOCR")
}

object OcrSettings {

    private const val PREFS = "ocr_settings"
    private const val KEY_ENGINE = "engine"

    /**
     * Languages PaddleOCR's bundled mobile models can actually read.
     * Verified against the real model files (PP-OCRv6_tiny rec
     * inference.yml from HuggingFace, Dec 2026): its character
     * dictionary contains ZERO Bengali and ZERO Arabic-script
     * characters — only CJK + Latin + symbols. Bengali is also absent
     * from PP-OCRv5's official 106-language list. So among the four
     * languages this app offers, PaddleOCR reads English only.
     * Never claim otherwise: [resolve] falls back to Tesseract
     * whenever Bangla, Urdu or Arabic is in the language list.
     */
    val PADDLE_LANGS = setOf("eng")

    fun loadChoice(context: Context): OcrEngineKind {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ENGINE, OcrEngineKind.TESSERACT.name)
        return try {
            OcrEngineKind.valueOf(saved ?: OcrEngineKind.TESSERACT.name)
        } catch (e: Exception) {
            OcrEngineKind.TESSERACT
        }
    }

    fun saveChoice(context: Context, kind: OcrEngineKind) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ENGINE, kind.name).apply()
    }

    /**
     * The engine that will actually run for a page in [langs] (e.g.
     * "ben+eng"). Returns the effective engine plus a note for the
     * page (null when nothing needs explaining).
     */
    fun resolve(requested: OcrEngineKind, langs: String): Pair<OcrEngineKind, String?> {
        if (requested != OcrEngineKind.PADDLE) return requested to null
        val wanted = langs.split("+").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        return if (wanted.all { it in PADDLE_LANGS }) {
            OcrEngineKind.PADDLE to null
        } else {
            val unsupported = wanted.filter { it !in PADDLE_LANGS }
                .joinToString(", ") { langLabel(it) }
            OcrEngineKind.TESSERACT to
                "PaddleOCR cannot read $unsupported — used Tesseract for this page"
        }
    }

    private fun langLabel(code: String): String = when (code) {
        "ben" -> "Bangla"
        "urd" -> "Urdu"
        "ara" -> "Arabic"
        "eng" -> "English"
        else -> code
    }
}
