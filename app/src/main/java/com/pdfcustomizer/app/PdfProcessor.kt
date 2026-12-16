package com.pdfcustomizer.app

import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

data class Crop(val top: Float, val bottom: Float, val left: Float, val right: Float) {
    val isEmpty: Boolean get() = top <= 0 && bottom <= 0 && left <= 0 && right <= 0
}

data class PdfInfo(val name: String, val size: Long, val pages: Int)

object PdfProcessor {

    fun init(context: Context) {
        if (!PDFBoxResourceLoader.isReady()) PDFBoxResourceLoader.init(context)
    }

    /** Read name / size / page count without keeping the document open. */
    fun readInfo(context: Context, uri: Uri, name: String, size: Long): PdfInfo {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Could not open this PDF")
        stream.use { input ->
            PDDocument.load(input).use { doc ->
                return PdfInfo(name, size, doc.numberOfPages)
            }
        }
    }

    /** Extract embedded text for one page (empty for scanned pages). */
    fun embeddedText(doc: PDDocument, pageIndex1Based: Int): String {
        return try {
            val s = PDFTextStripper()
            s.startPage = pageIndex1Based
            s.endPage = pageIndex1Based
            s.getText(doc).trim()
        } catch (e: Exception) { "" }
    }

    /**
     * Apply crop + watermark removal to a PDF and save the result.
     * Returns the saved file. Throws on corrupt / encrypted PDFs.
     * Watermark removal is best-effort and never aborts the file:
     * a failure on one page leaves that page unchanged.
     */
    fun cleanAndCrop(
        context: Context,
        input: InputStream,
        crop: Crop,
        removeWatermark: Boolean,
        outFile: File
    ): Int {
        init(context)
        PDDocument.load(input).use { doc ->
            val total = doc.numberOfPages
            // Collect candidate watermark text: lines that appear identically
            // on most pages (headers/footers are excluded by length/position
            // only in the sense that short repeated lines are the target).
            val watermarkLines = if (removeWatermark) findRepeatedLines(doc) else emptySet()
            for (page in doc.pages) {
                if (!crop.isEmpty) applyCrop(page, crop)
                if (removeWatermark) {
                    try { removeWatermarkFromPage(doc, page, watermarkLines) } catch (e: Exception) { /* keep page */ }
                }
            }
            FileOutputStream(outFile).use { doc.save(it) }
            return total
        }
    }

    private fun applyCrop(page: PDPage, crop: Crop) {
        val box = page.cropBox ?: page.mediaBox ?: return
        val w = box.width
        val h = box.height
        val x0 = box.lowerLeftX + w * (crop.left / 100f).coerceIn(0f, 0.4f)
        val x1 = box.upperRightX - w * (crop.right / 100f).coerceIn(0f, 0.4f)
        val y0 = box.lowerLeftY + h * (crop.bottom / 100f).coerceIn(0f, 0.4f)
        val y1 = box.upperRightY - h * (crop.top / 100f).coerceIn(0f, 0.4f)
        if (x1 - x0 < w * 0.2f || y1 - y0 < h * 0.2f) return
        page.cropBox = PDRectangle(x0, y0, x1 - x0, y1 - y0)
    }

    private fun findRepeatedLines(doc: PDDocument): Set<String> {
        val counts = mutableMapOf<String, Int>()
        val total = doc.numberOfPages
        val check = minOf(total, 12)
        for (i in 1..check) {
            val text = embeddedText(doc, i)
            for (line in text.lines()) {
                val t = line.trim()
                if (t.length in 3..80) counts[t] = (counts[t] ?: 0) + 1
            }
        }
        // Appears on >= 80% of sampled pages and on at least 3 pages.
        return counts.filter { (_, c) -> c >= 3 && c * 5 >= check * 4 }.keys
    }

    private fun removeWatermarkFromPage(doc: PDDocument, page: PDPage, watermarkLines: Set<String>) {
        // 1) Annotations (many watermark / stamp tools add these).
        try {
            val anns = page.annotations
            if (anns.isNotEmpty()) {
                val keep = anns.filter { a ->
                    val contents = try { a.contents } catch (e: Exception) { null } ?: ""
                    val sub = try { a.subtype } catch (e: Exception) { "" } ?: ""
                    !(contents.contains("watermark", true) || sub.contains("watermark", true))
                }
                if (keep.size != anns.size) page.annotations = keep
            }
        } catch (e: Exception) { /* ignore */ }

        // 2) XObjects whose resource name says watermark.
        try {
            val res = page.resources ?: return
            val xobjs = res.cosObject.getDictionaryObject(COSName.XOBJECT)
                as? com.tom_roush.pdfbox.cos.COSDictionary ?: return
            val toRemove = mutableListOf<COSName>()
            for (name in res.xObjectNames) {
                val n = name.name.lowercase()
                if (n.contains("watermark") || n == "wm" || n.contains("water")) toRemove.add(name)
            }
            for (n in toRemove) xobjs.removeItem(n)
        } catch (e: Exception) { /* ignore */ }

        // 3) Repeated watermark text in the content stream.
        if (watermarkLines.isEmpty()) return
        try {
            val parser = PDFStreamParser(page)
            parser.parse()
            val tokens = parser.tokens
            val kept = ArrayList<Any>(tokens.size)
            var i = 0
            var changed = false
            while (i < tokens.size) {
                val tok = tokens[i]
                if (tok is Operator && (tok.name == "Tj" || tok.name == "TJ")) {
                    // Operands are the tokens since the previous operator.
                    // Find the start of this operator's operands by scanning
                    // back in `kept` until the previous Operator.
                    val start = kept.indexOfLast { it is Operator } + 1
                    val operands = kept.subList(start, kept.size)
                    val text = operands.joinToString("") { operandText(it) }
                    val isWatermark = watermarkLines.any { wl -> text.contains(wl) }
                    if (isWatermark) {
                        // Drop operands + operator.
                        repeat(kept.size - start) { kept.removeAt(kept.size - 1) }
                        changed = true
                        i++
                        continue
                    }
                }
                if (tok is Operator && tok.name == "Do") {
                    val start = kept.indexOfLast { it is Operator } + 1
                    val operands = kept.subList(start, kept.size)
                    val name = operands.firstOrNull()?.let {
                        if (it is COSName) it.name.lowercase() else ""
                    } ?: ""
                    if (name.contains("watermark") || name == "wm") {
                        repeat(kept.size - start) { kept.removeAt(kept.size - 1) }
                        changed = true
                        i++
                        continue
                    }
                }
                kept.add(tok)
                i++
            }
            if (changed) {
                val bytes = ByteArrayOutputStream()
                ContentStreamWriter(bytes).writeTokens(kept)
                val stream = PDStream(doc, bytes.toByteArray().inputStream())
                page.setContents(stream)
            }
        } catch (e: Exception) { /* leave page unchanged */ }
    }

    private fun operandText(o: Any): String = when (o) {
        is COSString -> o.string
        is COSArray -> o.toList().joinToString("") { operandText(it) }
        else -> ""
    }
}
