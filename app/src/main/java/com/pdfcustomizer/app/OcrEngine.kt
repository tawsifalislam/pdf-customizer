package com.pdfcustomizer.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Tesseract OCR + image preprocessing.
 *
 * Pipeline before OCR (v2.0): render at ~300 dpi, crop margins, then
 * [cleanPage]: straighten (deskew, ±8°) + contrast stretch so faint
 * text becomes fully dark + Otsu binarisation (also turns light
 * watermarks white) + remove isolated black specks (denoise).
 * A page tilted more than ~8° or fully sideways (90°) is not fixed
 * here — re-scan it straight.
 */
object OcrEngine {

    private const val TESS_DIR = "tesseract"

    /** Copy bundled tessdata (ben/eng/urd/ara) to files dir on first run. */
    fun ensureTessData(context: Context): File {
        val dir = File(context.filesDir, TESS_DIR)
        val tess = File(dir, "tessdata")
        if (!tess.exists()) tess.mkdirs()
        val langs = listOf("ben", "eng", "urd", "ara")
        for (lang in langs) {
            val dest = File(tess, "$lang.traineddata")
            if (!dest.exists() || dest.length() == 0L) {
                val tmp = File(tess, "$lang.traineddata.tmp")
                context.assets.open("tessdata/$lang.traineddata").use { input ->
                    FileOutputStream(tmp).use { out -> input.copyTo(out) }
                }
                if (!tmp.renameTo(dest)) {
                    tmp.delete()
                    throw IllegalStateException("Could not save OCR data for $lang")
                }
            }
        }
        return dir
    }

    data class OcrResult(
        val text: String,
        val confidence: Int,
        val note: String? = null,
        /** Lines/words the engine was unsure about (for Review). Tesseract leaves this empty — see [lowConfidenceWords]. */
        val uncertain: List<String> = emptyList()
    )

    /** True when a rendered page is (almost) all white — OCR would find nothing. */
    fun isBlankBitmap(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        // Sample every 16th pixel: a page of text always has many dark pixels.
        var dark = 0
        var total = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                bitmap.getPixel(x, y).let { p ->
                    val g = (0.299 * Color.red(p) + 0.587 * Color.green(p) + 0.114 * Color.blue(p)).toInt()
                    if (g < 160) dark++
                    total++
                }
                x += 16
            }
            y += 16
        }
        return total > 0 && dark * 1000 < total // fewer than 0.1% dark pixels
    }

    /** OCR one pre-processed bitmap. [languages] e.g. "ben+eng". */
    fun ocrBitmap(context: Context, bitmap: Bitmap, languages: String, alreadyCleaned: Boolean = false): OcrResult {
        if (isBlankBitmap(bitmap)) {
            return OcrResult(
                "", 0,
                "Page looked blank when rendered — the PDF page did not draw. " +
                    "Try a clearer scan of this page."
            )
        }
        val dir = ensureTessData(context)
        val api = TessBaseAPI()
        try {
            if (!api.init(dir.absolutePath, languages)) {
                throw IllegalStateException(
                    "Tesseract did not start for '$languages'. " +
                        "Language data may be missing on this phone — try reinstalling the app."
                )
            }
            api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
            val clean = if (alreadyCleaned) bitmap else preprocess(bitmap)
            api.setImage(clean)
            if (clean !== bitmap) clean.recycle()
            val text = api.getUTF8Text() ?: ""
            val conf = try { api.meanConfidence() } catch (e: Exception) { 0 }
            if (text.isNotBlank()) return OcrResult(text.trim(), conf)
            if (alreadyCleaned) {
                return OcrResult("", 0, "OCR ran but found no text on this page")
            }
            // v1.1 fallback: the cleanup (Otsu threshold) can erase faint or
            // low-contrast print. Retry once on the raw rendered page.
            api.setImage(bitmap)
            val text2 = api.getUTF8Text() ?: ""
            val conf2 = try { api.meanConfidence() } catch (e: Exception) { 0 }
            if (text2.isNotBlank()) {
                return OcrResult(text2.trim(), conf2, "Read without cleanup (faint print)")
            }
            return OcrResult("", 0, "OCR ran but found no text on this page")
        } finally {
            try { api.end() } catch (e: Exception) { /* ignore */ }
        }
    }

    data class CleanResult(val bitmap: Bitmap, val skewDegrees: Float, val note: String?)

    /**
     * Rotate a bitmap straight by its detected tilt, WITHOUT any other
     * cleanup (no contrast stretch, no Otsu, no denoise). This is the
     * PaddleOCR input: its models are trained on normal photos/scans,
     * not binarised images. Returns src unchanged when no tilt is
     * found. The caller owns the returned bitmap and must recycle it;
     * the input bitmap is NOT recycled.
     */
    fun deskewBitmap(src: Bitmap): Bitmap {
        val angle = detectSkewAngle(src)
        if (kotlin.math.abs(angle) < 0.5f) return src
        return rotateBitmap(src, angle)
    }

    /**
     * Straighten + clean one page before OCR: detect the tilt, rotate it
     * straight, then run the full cleanup (contrast stretch + Otsu +
     * denoise). Returns the cleaned bitmap — the caller owns it and must
     * recycle it. The input bitmap is NOT recycled.
     */
    fun cleanPage(src: Bitmap): CleanResult {
        val angle = detectSkewAngle(src)
        var bmp = src
        var note: String? = null
        if (kotlin.math.abs(angle) >= 0.5f) {
            val rotated = rotateBitmap(src, angle)
            if (rotated !== src) {
                bmp = rotated
                note = "Straightened by ${"%.1f".format(angle)}°"
            }
        }
        val cleaned = preprocess(bmp)
        if (bmp !== src) bmp.recycle()
        return CleanResult(cleaned, angle, note)
    }

    /**
     * Detect a page's tilt by the projection-profile method: on a downscaled
     * copy, try rotating the dark pixels by each angle from -8° to +8° and
     * pick the angle whose horizontal projection has the highest variance
     * (text lines line up horizontally). Returns the rotation (degrees,
     * clockwise) that straightens the page, or 0 when no tilt is found.
     */
    fun detectSkewAngle(src: Bitmap): Float {
        val scale = if (src.width > 800) 800f / src.width else 1f
        val w = (src.width * scale).toInt().coerceAtLeast(1)
        val h = (src.height * scale).toInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        val gray = IntArray(pixels.size)
        val hist = IntArray(256)
        for (i in pixels.indices) {
            val p = pixels[i]
            val g = (0.299 * Color.red(p) + 0.587 * Color.green(p) + 0.114 * Color.blue(p)).toInt()
            gray[i] = g
            hist[g]++
        }
        val thresh = otsu(hist, pixels.size)
        var darkCount = 0
        for (v in gray) if (v <= thresh) darkCount++
        val xs = IntArray(darkCount)
        val ys = IntArray(darkCount)
        var idx = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (gray[y * w + x] <= thresh) {
                    xs[idx] = x
                    ys[idx] = y
                    idx++
                }
            }
        }
        // createScaledBitmap returns the source itself when the size is
        // unchanged (page width <= 800) — recycling it would recycle the
        // caller's page and crash on its next use.
        if (small !== src) small.recycle()
        if (xs.size < 200) return 0f
        val maxShift = (w * Math.sin(Math.toRadians(8.0))).toInt() + 2
        val rowSize = h + 2 * maxShift
        var bestAngle = 0f
        var bestScore = -1.0
        var a = -8f
        while (a <= 8.0001f) {
            val rad = Math.toRadians(a.toDouble())
            val sin = Math.sin(rad)
            val cos = Math.cos(rad)
            val rows = IntArray(rowSize)
            for (i in xs.indices) {
                val yRot = (xs[i] * sin + ys[i] * cos).toInt() + maxShift
                if (yRot in 0 until rowSize) rows[yRot]++
            }
            var score = 0.0
            for (c in rows) score += c.toDouble() * c
            if (score > bestScore) {
                bestScore = score
                bestAngle = a
            }
            a += 0.5f
        }
        return bestAngle
    }

    fun rotateBitmap(src: Bitmap, degrees: Float): Bitmap {
        if (degrees == 0f) return src
        val m = android.graphics.Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    /**
     * Words Tesseract was unsure about (confidence below [threshold]).
     * Shown in Review so the user can check exactly those words.
     * Runs a fresh OCR pass — call it lazily, on a background thread.
     * (tess-two has no Word list; the ResultIterator gives each word's
     * text and confidence. Tesseract levels: BLOCK=0, PARA=1, LINE=2,
     * WORD=3, SYMBOL=4.)
     */
    fun lowConfidenceWords(context: Context, bitmap: Bitmap, languages: String, threshold: Int = 60): List<String> {
        val dir = ensureTessData(context)
        val api = TessBaseAPI()
        try {
            if (!api.init(dir.absolutePath, languages)) return emptyList()
            api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
            val clean = preprocess(bitmap)
            api.setImage(clean)
            if (clean !== bitmap) clean.recycle()
            api.getUTF8Text() // run recognition first, then read the iterator
            val it = try {
                api.getResultIterator()
            } catch (e: Exception) {
                null
            } ?: return emptyList()
            val wordLevel = 3
            val out = mutableListOf<String>()
            try {
                it.begin()
                do {
                    val word = try { it.getUTF8Text(wordLevel) } catch (e: Exception) { null }
                    val conf = try { it.confidence(wordLevel) } catch (e: Exception) { 100f }
                    if (!word.isNullOrBlank() && conf < threshold) out.add(word.trim())
                } while (it.next(wordLevel))
            } finally {
                try {
                    it.delete()
                } catch (e: Exception) {
                    /* ignore */
                }
            }
            return out.distinct()
        } finally {
            try {
                api.end()
            } catch (e: Exception) {
                /* ignore */
            }
        }
    }

    /** Crop a bitmap by percentages (same values as the PDF crop). */
    fun cropBitmap(src: Bitmap, topPct: Float, bottomPct: Float, leftPct: Float, rightPct: Float): Bitmap {
        val l = (src.width * leftPct / 100f).toInt().coerceIn(0, src.width / 3)
        val r = (src.width * rightPct / 100f).toInt().coerceIn(0, src.width / 3)
        val t = (src.height * topPct / 100f).toInt().coerceIn(0, src.height / 3)
        val b = (src.height * bottomPct / 100f).toInt().coerceIn(0, src.height / 3)
        val w = src.width - l - r
        val h = src.height - t - b
        if (w <= 0 || h <= 0) return src
        return Bitmap.createBitmap(src, l, t, w, h)
    }

    /**
     * Grayscale + contrast stretch + Otsu threshold + speck removal.
     * Light watermarks (light grey) become white after thresholding.
     * The contrast stretch maps the 5th–95th percentile to 0–255, so
     * faint print becomes fully dark and the paper becomes white.
     */
    fun preprocess(src: Bitmap): Bitmap {
        var bmp = src
        // Upscale small scans — Tesseract needs ~300 dpi. Cap the long
        // side too, so a tall narrow scan cannot explode in memory.
        if (bmp.width < 1600) {
            val scale = min(1600f / bmp.width, 2600f / bmp.height)
            if (scale > 1f) {
                bmp = Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width * scale).toInt().coerceAtLeast(1),
                    (bmp.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            }
        }
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        // Grayscale + histogram.
        val gray = IntArray(pixels.size)
        val hist = IntArray(256)
        for (i in pixels.indices) {
            val p = pixels[i]
            val g = (0.299 * Color.red(p) + 0.587 * Color.green(p) + 0.114 * Color.blue(p)).toInt()
            gray[i] = g
            hist[g]++
        }
        // In place, and binarise back into the pixels array: this used to
        // hold four full-page IntArrays at once (~76 MB for an A4 page),
        // which OOM-crashed low-RAM phones next to the page bitmaps.
        contrastStretchInPlace(gray, hist)
        val hist2 = IntArray(256)
        for (g in gray) hist2[g]++
        val thresh = otsu(hist2, pixels.size)
        // Binarise + remove isolated black specks (single black pixel with
        // no black neighbours is almost always dust / print noise).
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                if (gray[i] > thresh) { pixels[i] = Color.WHITE; continue }
                var neighbours = 0
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx; val ny = y + dy
                    if (nx in 0 until w && ny in 0 until h && gray[ny * w + nx] <= thresh) neighbours++
                }
                pixels[i] = if (neighbours == 0) Color.WHITE else Color.BLACK
            }
        }
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.setPixels(pixels, 0, w, 0, 0, w, h)
        if (bmp !== src) bmp.recycle()
        return result
    }

    /** Map the 5th–95th percentile of grey values to 0–255, in place. */
    private fun contrastStretchInPlace(gray: IntArray, hist: IntArray) {
        val total = gray.size
        var cum = 0
        var p5 = 0
        var p5Set = false
        var p95 = 255
        for (i in hist.indices) {
            cum += hist[i]
            if (!p5Set && cum * 100 >= total * 5) {
                p5 = i
                p5Set = true
            }
            if (cum * 100 >= total * 95) {
                p95 = i
                break
            }
        }
        if (p95 - p5 < 30) return // already high contrast — nothing to stretch
        val range = (p95 - p5).toFloat()
        for (i in gray.indices) {
            gray[i] = ((gray[i] - p5) * 255f / range).toInt().coerceIn(0, 255)
        }
    }

    private fun otsu(hist: IntArray, total: Int): Int {
        var sum = 0.0
        for (i in hist.indices) sum += i * hist[i]
        var sumB = 0.0; var wB = 0; var maxVar = 0.0; var thresh = 127
        for (i in hist.indices) {
            wB += hist[i]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += i * hist[i]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > maxVar) { maxVar = between; thresh = i }
        }
        return thresh
    }

    /** Render scale for ~300 dpi from a PDF page size in points (72 dpi). */
    fun renderScale(pageWidthPt: Int, pageHeightPt: Int): Float {
        val scale = 300f / 72f
        val w = pageWidthPt * scale
        val h = pageHeightPt * scale
        val maxSide = max(w, h)
        return if (maxSide > 2600f) scale * (2600f / maxSide) else scale
    }
}
