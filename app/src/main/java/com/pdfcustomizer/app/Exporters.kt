package com.pdfcustomizer.app

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Export the reviewed OCR text to TXT / Markdown / HTML / DOCX / searchable PDF. */
object Exporters {

    fun toTxt(pages: List<OcrPage>): String =
        pages.sortedBy { it.pageNumber }.joinToString("\n\n") { it.text.trim() }

    fun toMarkdown(pages: List<OcrPage>): String {
        val sb = StringBuilder()
        for (p in pages.sortedBy { it.pageNumber }) {
            sb.append("## Page ${p.pageNumber}\n\n")
            sb.append(p.text.trim()).append("\n\n")
        }
        return sb.toString()
    }

    fun toHtml(title: String, pages: List<OcrPage>): String {
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head><meta charset=\"utf-8\"><title>")
        sb.append(EpubBuilder.xmlEscape(title)).append("</title></head>\n<body>\n")
        for (p in pages.sortedBy { it.pageNumber }) {
            val (lang, dir) = EpubBuilder.langDir(p.text)
            sb.append("<section lang=\"$lang\" dir=\"$dir\"><h2>Page ${p.pageNumber}</h2>\n")
            for (para in p.text.trim().split(Regex("\n\\s*\n")).filter { it.isNotBlank() }) {
                sb.append("<p>").append(EpubBuilder.xmlEscape(para.trim()).replace("\n", "<br>")).append("</p>\n")
            }
            sb.append("</section>\n")
        }
        sb.append("</body>\n</html>\n")
        return sb.toString()
    }

    /** Minimal valid DOCX: a zip with the required parts (opens in Word / LibreOffice). */
    fun toDocx(title: String, pages: List<OcrPage>, out: OutputStream) {
        val docXml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
            append("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">")
            append("<w:body>")
            append("<w:p><w:r><w:t>").append(EpubBuilder.xmlEscape(title)).append("</w:t></w:r></w:p>")
            for (p in pages.sortedBy { it.pageNumber }) {
                append("<w:p><w:r><w:t>Page ${p.pageNumber}</w:t></w:r></w:p>")
                for (para in p.text.trim().split(Regex("\n\\s*\n")).filter { it.isNotBlank() }) {
                    append("<w:p><w:r><w:t xml:space=\"preserve\">")
                    append(EpubBuilder.xmlEscape(para.trim()))
                    append("</w:t></w:r></w:p>")
                }
            }
            append("</w:body></w:document>")
        }
        val contentTypes = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>"""
        val rels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>"""
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("[Content_Types].xml"))
            zip.write(contentTypes.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("_rels/.rels"))
            zip.write(rels.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(docXml.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }

    /**
     * Searchable PDF: each cleaned page image with the OCR text as an
     * invisible text layer on top, so the PDF can be searched and copied
     * from. Pages whose script has no usable font on this phone keep
     * the image only (still readable, just not searchable).
     */
    fun toSearchablePdf(
        context: android.content.Context,
        images: List<File>,
        texts: List<String>,
        outFile: File
    ) {
        PdfProcessor.init(context)
        // One embedded font per script for the whole document. Loading a
        // fresh PDType0Font for every page embedded a copy per page
        // (bloated file, repeated font parsing on a low-RAM phone).
        val fontCache = mutableMapOf<String, PDFont?>()
        PDDocument().use { doc ->
            for (i in images.indices) {
                val bytes = images[i].readBytes()
                val img = PDImageXObject.createFromByteArray(doc, bytes, images[i].name)
                val w = img.width.toFloat()
                val h = img.height.toFloat()
                val page = PDPage(PDRectangle(w, h))
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.drawImage(img, 0f, 0f, w, h)
                    val text = texts.getOrNull(i) ?: ""
                    if (text.isNotBlank()) {
                        try {
                            addInvisibleText(doc, cs, text, w, h, fontCache)
                        } catch (e: Exception) {
                            // Image-only page; keep going.
                        }
                    }
                }
            }
            FileOutputStream(outFile).use { doc.save(it) }
        }
    }

    private fun addInvisibleText(
        doc: PDDocument, cs: PDPageContentStream, text: String, w: Float, h: Float,
        fontCache: MutableMap<String, PDFont?>
    ) {
        val font = fontFor(doc, text, fontCache) ?: return
        val fontSize = (h / 60f).coerceIn(10f, 60f)
        val lineHeight = fontSize * 1.3f
        val maxWidth = w - 40f
        val lines = wrapText(font, fontSize, text, maxWidth)
        // pdfbox-android names the invisible rendering mode NEITHER
        // (mode 3 in the PDF spec: neither fill nor stroke the text).
        cs.setRenderingMode(RenderingMode.NEITHER)
        // Draw line by line. Each beginText() resets the text position to
        // the origin, so newLineAtOffset(20, y) is an absolute position.
        var y = h - fontSize - 10f
        for (line in lines) {
            if (y < fontSize) break
            try {
                cs.beginText()
                cs.setFont(font, fontSize)
                cs.newLineAtOffset(20f, y)
                cs.showText(line)
                cs.endText()
            } catch (e: Exception) {
                // A character this font cannot encode — skip this line.
                try {
                    cs.endText()
                } catch (ignored: Exception) {
                }
            }
            y -= lineHeight
        }
    }

    /** Word-wrap the text to the page width using the font's own metrics. */
    private fun wrapText(font: PDFont, fontSize: Float, text: String, maxWidth: Float): List<String> {
        val out = mutableListOf<String>()
        for (para in text.split("\n")) {
            var line = StringBuilder()
            for (word in para.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
                val trial = if (line.isEmpty()) word else "$line $word"
                val width = try {
                    font.getStringWidth(trial) / 1000f * fontSize
                } catch (e: Exception) {
                    trial.length * fontSize * 0.6f
                }
                if (width > maxWidth && line.isNotEmpty()) {
                    out.add(line.toString())
                    line = StringBuilder(word)
                } else {
                    line = StringBuilder(trial)
                }
            }
            if (line.isNotEmpty()) out.add(line.toString())
        }
        return out
    }

    /**
     * Pick a font that can draw this text. Tries the phone's own system
     * fonts (Noto / Roboto) so Bengali and Arabic pages can be searchable
     * too; falls back to Helvetica for Latin-only text.
     */
    private fun fontFor(doc: PDDocument, text: String, cache: MutableMap<String, PDFont?>): PDFont? {
        val hasBen = text.any { it.code in 0x0980..0x09FF }
        val hasAra = text.any { it.code in 0x0600..0x06FF }
        val key = when {
            hasBen -> "ben"
            hasAra -> "ara"
            else -> "latin"
        }
        if (cache.containsKey(key)) return cache[key]
        val font = loadFont(doc, hasBen, hasAra)
        cache[key] = font
        return font
    }

    private fun loadFont(doc: PDDocument, hasBen: Boolean, hasAra: Boolean): PDFont? {
        val candidates = when {
            hasBen -> listOf(
                "/system/fonts/NotoSansBengali-Regular.ttf",
                "/system/fonts/NotoSansBengaliUI-Regular.ttf"
            )
            hasAra -> listOf(
                "/system/fonts/NotoNaskhArabic-Regular.ttf",
                "/system/fonts/NotoSansArabic-Regular.ttf"
            )
            else -> listOf(
                "/system/fonts/Roboto-Regular.ttf",
                "/system/fonts/DroidSans.ttf",
                "/system/fonts/NotoSans-Regular.ttf"
            )
        }
        for (path in candidates) {
            val f = File(path)
            if (f.exists()) {
                try {
                    return PDType0Font.load(doc, f)
                } catch (e: Exception) {
                    // Try the next candidate.
                }
            }
        }
        return if (!hasBen && !hasAra) {
            try {
                PDType1Font.HELVETICA
            } catch (e: Exception) {
                null
            }
        } else null
    }
}
