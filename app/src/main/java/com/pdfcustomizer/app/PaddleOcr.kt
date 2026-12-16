package com.pdfcustomizer.app

import android.content.Context
import android.graphics.Bitmap
import com.paddle.ocr.PaddleOCR
import com.paddle.ocr.util.OpenCVUtils
import kotlinx.coroutines.runBlocking

/**
 * PaddleOCR (PP-OCRv6 tiny, ONNX Runtime) as a second on-device OCR
 * engine, next to Tesseract. Runs fully offline — the models are
 * bundled in the ppocr-sdk module's assets (det ~1.7MB, rec ~4.3MB),
 * so there is nothing to download on first run.
 *
 * LANGUAGE LIMIT — read this before expecting Bangla: the bundled
 * mobile models CANNOT read Bengali (nor Urdu/Arabic). Their
 * recognition character dictionary (verified on the real
 * inference.yml from HuggingFace) contains zero Bengali and zero
 * Arabic-script characters, and Bengali is absent from PP-OCRv5's
 * official 106-language list. Only PaddleOCR-VL (a large server
 * model) lists Bengali. [OcrSettings.resolve] therefore falls back
 * to Tesseract whenever Bangla, Urdu or Arabic is selected — this
 * wrapper is only ever called for English (Latin-script) pages.
 *
 * Input: feed the rendered page straightened but NOT binarised.
 * PaddleOCR's models are trained on normal photos/scans; the
 * Otsu-binarised image that Tesseract gets would throw away faint
 * print. [MainActivity] builds that input with
 * [OcrEngine.deskewBitmap].
 *
 * WORD SPACES (v2.0.1): the mobile rec dictionary has no space
 * character, so the raw model output joins all words. The vendored SDK
 * rebuilds the spaces from the line image (`WordSpacer` in the
 * ppocr-sdk module, fed by per-character CTC positions from
 * `CTCDecoder`) — the text returned here is already spaced.
 */
object PaddleOcr {

    /** A line PaddleOCR was unsure about (confidence below this). */
    private const val UNCERTAIN_THRESHOLD = 0.60f

    @Volatile
    private var ocr: PaddleOCR? = null
    private val lock = Any()

    /**
     * Load OpenCV + the ONNX models once. Throws on failure — the
     * caller (MainActivity) records "OCR failed: ..." on the page.
     * Safe to call repeatedly; later calls are a no-op.
     */
    fun ensureReady(context: Context) {
        synchronized(lock) {
            if (ocr != null) return
            if (!OpenCVUtils.init(context)) {
                throw IllegalStateException(
                    "OpenCV failed to load (opencv_java4) — PaddleOCR cannot run on this phone."
                )
            }
            // Detection input capped at 960 px on the long side (the
            // standard PP-OCR det_limit_side_len). The SDK default ran
            // detection at full page size (~2600 px): a ~57 MB float
            // tensor plus several full-size native Mats and ONNX
            // activations — an OOM/slow path on low-RAM phones.
            // Recognition still crops lines from the full-size page,
            // so recognised text quality is preserved.
            ocr = runBlocking {
                PaddleOCR.create(
                    context.applicationContext,
                    com.paddle.ocr.PaddleOCRConfig(
                        detLimitSideLen = 960,
                        detLimitType = "max",
                        detMaxSideLimit = 1280
                    )
                )
            }
        }
    }

    /** OCR one bitmap. Call from a background thread. Throws on failure. */
    fun ocrBitmap(context: Context, bitmap: Bitmap): OcrEngine.OcrResult {
        ensureReady(context)
        val instance = ocr ?: throw IllegalStateException("PaddleOCR is not ready")
        if (OcrEngine.isBlankBitmap(bitmap)) {
            return OcrEngine.OcrResult(
                "", 0,
                "Page looked blank when rendered — the PDF page did not draw. " +
                    "Try a clearer scan of this page."
            )
        }
        val run = runBlocking { instance.recognize(bitmap) }
        if (run.results.isEmpty()) {
            return OcrEngine.OcrResult("", 0, "PaddleOCR found no text on this page")
        }
        // The SDK already returns lines in reading order.
        val text = run.results.joinToString("\n") { it.text }.trim()
        val conf = run.results.map { it.confidence }.average().times(100).toInt().coerceIn(0, 100)
        val uncertain = run.results
            .filter { it.confidence < UNCERTAIN_THRESHOLD }
            .map { it.text.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        return OcrEngine.OcrResult(text, conf, uncertain = uncertain)
    }

    /** Free the ONNX sessions (called never in practice — the app keeps one instance). */
    fun release() {
        synchronized(lock) {
            val instance = ocr
            ocr = null
            if (instance != null) {
                try {
                    runBlocking { instance.release() }
                } catch (e: Exception) { /* ignore */ }
            }
        }
    }
}
