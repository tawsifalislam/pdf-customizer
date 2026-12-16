package com.pdfcustomizer.app

import android.net.Uri
import java.io.File

/** Source labels stored in [OcrPage.source] — which engine produced the text. */
object OcrSources {
    const val TESSERACT = "OCR"
    const val PADDLE = "PaddleOCR"
    const val AI_TESSERACT = "AI-corrected OCR"
    const val AI_PADDLE = "AI-corrected PaddleOCR"
    const val EMBEDDED = "Embedded text"
}

/** One scanned page: its image (for review) + OCR / embedded text (editable). */
data class OcrPage(
    val bookTitle: String,
    val fileName: String,
    val pageNumber: Int,
    val totalPages: Int,
    var text: String,
    var confidence: Int, // 0-100, -1 = embedded text (exact), -2 = no text found
    var source: String, // "OCR", "PaddleOCR", "AI-corrected …" or "Embedded text"
    val imageFile: File,
    var reviewed: Boolean = false,
    var aiCorrected: Boolean = false,
    var note: String? = null, // why OCR found nothing, or why it failed — shown on Review
    var langs: String = "ben+eng", // languages this page was OCR'd with (for the uncertain-words check)
    /** Lines the engine was unsure about (PaddleOCR only — Tesseract's uncertain words are computed lazily in Review). */
    var uncertain: List<String> = emptyList()
)

/** In-memory store shared between MainActivity and ReviewActivity. */
object OcrStore {
    val pages = mutableListOf<OcrPage>()
    var outputFolderUri: Uri? = null
    var outputDir: File? = null
    var lastOutputs = mutableListOf<Uri>()
    var lastOutputNames = mutableListOf<String>()

    fun pagesForBook(title: String): List<OcrPage> =
        pages.filter { it.bookTitle == title }.sortedBy { it.pageNumber }

    fun bookTitles(): List<String> = pages.map { it.bookTitle }.distinct()

    fun clear() {
        pages.clear()
        // Stale outputs from a previous run must not stay shareable.
        lastOutputs.clear()
        lastOutputNames.clear()
    }
}
