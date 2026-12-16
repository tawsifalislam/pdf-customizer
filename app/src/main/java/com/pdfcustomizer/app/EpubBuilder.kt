package com.pdfcustomizer.app

import java.io.OutputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One page of (corrected) text for the EPUB. */
data class EpubPage(val pageNumber: Int, val text: String, val source: String)

object EpubBuilder {

    fun xmlEscape(s: String): String = s
        // OCR text can contain control characters that are illegal in
        // XML and would make the EPUB/DOCX unreadable.
        .filter {
            it == '\t' || it == '\n' || it == '\r' ||
                (it.code >= 0x20 && it.code != 0xFFFE && it.code != 0xFFFF)
        }
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun hasArabicScript(s: String): Boolean =
        s.any { c -> c.code in 0x0600..0x06FF || c.code in 0x0750..0x077F || c.code in 0xFB50..0xFDFF || c.code in 0xFE70..0xFEFF }

    private fun hasUrduChars(s: String): Boolean =
        s.any { it in "ےھٹڈڑںہۓۃ" || it.code in 0x06C0..0x06D5 }

    private fun hasBengali(s: String): Boolean =
        s.any { c -> c.code in 0x0980..0x09FF }

    /** Language + direction for a chunk of text. Urdu shares the Arabic script. */
    fun langDir(text: String): Pair<String, String> = when {
        hasUrduChars(text) -> "ur" to "rtl"
        hasArabicScript(text) -> "ar" to "rtl"
        hasBengali(text) -> "bn" to "ltr"
        else -> "en" to "ltr"
    }

    /**
     * Build a valid EPUB 3 file. Chapters = 10 pages each. Page breaks kept.
     * Text is written exactly as given (UTF-8) — for scanned books this is
     * the user-corrected OCR text.
     */
    fun build(title: String, pages: List<EpubPage>, out: OutputStream) {
        val id = UUID.randomUUID().toString()
        val safeTitle = title.ifBlank { "Book" }
        val chapters = pages.chunked(10)
        val chapterNames = chapters.indices.map { "chapter${it + 1}.xhtml" }
        val bookLang = pages.firstOrNull()?.let { langDir(it.text).first } ?: "en"

        val zip = ZipOutputStream(out)
        // mimetype MUST be first and stored (not compressed).
        val mime = "application/epub+zip".toByteArray(Charsets.UTF_8)
        val mimeCrc = CRC32().apply { update(mime) }
        val mimeEntry = ZipEntry("mimetype")
        mimeEntry.method = ZipEntry.STORED
        mimeEntry.size = mime.size.toLong()
        mimeEntry.crc = mimeCrc.value
        zip.putNextEntry(mimeEntry); zip.write(mime); zip.closeEntry()

        fun add(name: String, content: String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(content.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }

        add("META-INF/container.xml", """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>""")

        val manifest = StringBuilder()
        val spine = StringBuilder()
        manifest.append("""<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""")
        chapterNames.forEachIndexed { i, name ->
            manifest.append("""<item id="ch${i + 1}" href="$name" media-type="application/xhtml+xml"/>""")
            spine.append("""<itemref idref="ch${i + 1}"/>""")
        }
        add("OEBPS/content.opf", """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" unique-identifier="bookid" version="3.0">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="bookid">urn:uuid:$id</dc:identifier>
    <dc:title>${xmlEscape(safeTitle)}</dc:title>
    <dc:language>$bookLang</dc:language>
    <dc:creator>PDF Customizer</dc:creator>
    <meta property="dcterms:modified">${java.time.Instant.now().toString().replace("\\.\\d+Z$".toRegex(), "Z")}</meta>
  </metadata>
  <manifest>$manifest</manifest>
  <spine>$spine</spine>
</package>""")

        val navItems = chapters.indices.joinToString("") { i ->
            val first = chapters[i].first().pageNumber
            val last = chapters[i].last().pageNumber
            """<li><a href="${chapterNames[i]}">Pages $first–$last</a></li>"""
        }
        // Headings found in the text become extra TOC entries, so the
        // reader can jump to a chapter by its title.
        val headingItems = StringBuilder()
        for ((pi, p) in pages.withIndex()) {
            val chapterIdx = pi / 10
            for (line in p.text.lines()) {
                if (LanguageDetect.isHeadingLine(line)) {
                    headingItems.append(
                        """<li><a href="${chapterNames[chapterIdx]}">Page ${p.pageNumber}: ${xmlEscape(line.trim())}</a></li>"""
                    )
                    break
                }
            }
        }
        add("OEBPS/nav.xhtml", """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="$bookLang" lang="$bookLang">
<head><title>Contents</title><meta charset="utf-8"/></head>
<body><nav epub:type="toc"><h1>Contents</h1><ol>$navItems$headingItems</ol></nav></body>
</html>""")

        chapters.forEachIndexed { ci, chunk ->
            val body = StringBuilder()
            for (p in chunk) {
                val (lang, dir) = langDir(p.text)
                body.append("""<section lang="$lang" dir="$dir"><h2>Page ${p.pageNumber}</h2>""")
                val paras = p.text.trim().split(Regex("\n\\s*\n")).filter { it.isNotBlank() }
                if (paras.isEmpty()) {
                    body.append("<p>[No text on this page]</p>")
                } else {
                    for (para in paras) {
                        body.append("<p>")
                        body.append(xmlEscape(para.trim()).replace("\n", "<br/>"))
                        body.append("</p>")
                    }
                }
                body.append("</section>")
            }
            val (clang, cdir) = langDir(chunk.joinToString(" ") { it.text })
            add("OEBPS/${chapterNames[ci]}", """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="$clang" lang="$clang" dir="$cdir">
<head><title>${xmlEscape(safeTitle)} — Pages ${chunk.first().pageNumber}–${chunk.last().pageNumber}</title><meta charset="utf-8"/></head>
<body>$body</body>
</html>""")
        }
        zip.finish()
        zip.flush()
    }
}
