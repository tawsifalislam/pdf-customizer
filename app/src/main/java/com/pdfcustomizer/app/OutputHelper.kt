package com.pdfcustomizer.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

object OutputHelper {

    /**
     * Default output folder inside the app's external files dir
     * (app-specific storage — no storage permission needed on any
     * Android version, including 10/11 scoped storage). Falls back to
     * internal storage when external storage is unavailable;
     * getExternalFilesDir can return null, and File(null, ...) silently
     * produced a relative path that then failed to write/share.
     */
    fun defaultDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "PDFCustomizer").apply { mkdirs() }
    }

    /** Strip path separators / illegal filename characters from a book title. */
    private fun safeDisplayName(name: String): String =
        name.replace(Regex("[\\/:*?\"<>|]"), "_").ifBlank { "output" }

    /**
     * Write [write] to a file called [displayName] in the chosen output
     * folder (SAF tree if set, otherwise the default folder).
     * Returns the Uri to share / open.
     */
    fun writeOutput(
        context: Context,
        folderUri: Uri?,
        dir: File,
        displayName: String,
        mime: String,
        write: (OutputStream) -> Unit
    ): Uri {
        val safeName = safeDisplayName(displayName)
        if (folderUri != null) {
            val tree = DocumentFile.fromTreeUri(context, folderUri)
                ?: throw IllegalStateException("Output folder is no longer available")
            // Replace an existing file with the same name.
            tree.findFile(safeName)?.delete()
            val file = tree.createFile(mime, safeName)
                ?: throw IllegalStateException("Could not create $safeName in the output folder")
            context.contentResolver.openOutputStream(file.uri)?.use { write(it) }
                ?: throw IllegalStateException("Could not open $safeName for writing")
            return file.uri
        }
        dir.mkdirs()
        val f = File(dir, safeName)
        FileOutputStream(f).use { write(it) }
        return FileProvider.getUriForFile(context, "com.pdfcustomizer.app.fileprovider", f)
    }

    /** Export one EPUB per book from the (possibly corrected) OCR text. */
    fun exportEpubs(context: Context, folderUri: Uri?, dir: File): List<Pair<String, Uri>> {
        val out = mutableListOf<Pair<String, Uri>>()
        for (title in OcrStore.bookTitles()) {
            val pages = OcrStore.pagesForBook(title).map {
                EpubPage(it.pageNumber, it.text, it.source)
            }
            val fileName = "${title}_ocr.epub"
            val uri = writeOutput(context, folderUri, dir, fileName, "application/epub+zip") { os ->
                EpubBuilder.build(title, pages, os)
            }
            out.add(fileName to uri)
        }
        return out
    }

    /** Export every book in all six formats: EPUB, TXT, DOCX, searchable PDF, Markdown, HTML. */
    fun exportAllFormats(context: Context, folderUri: Uri?, dir: File): List<Pair<String, Uri>> {
        val out = mutableListOf<Pair<String, Uri>>()
        for (title in OcrStore.bookTitles()) {
            val pages = OcrStore.pagesForBook(title)
            fun writeText(name: String, mime: String, content: String) {
                val uri = writeOutput(context, folderUri, dir, name, mime) { os ->
                    os.write(content.toByteArray(Charsets.UTF_8))
                }
                out.add(name to uri)
            }
            writeText("${title}_ocr.txt", "text/plain", Exporters.toTxt(pages))
            writeText("${title}_ocr.md", "text/markdown", Exporters.toMarkdown(pages))
            writeText("${title}_ocr.html", "text/html", Exporters.toHtml(title, pages))
            val docxUri = writeOutput(
                context, folderUri, dir, "${title}_ocr.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            ) { os -> Exporters.toDocx(title, pages, os) }
            out.add("${title}_ocr.docx" to docxUri)
            // Searchable PDF from the review page images + corrected text.
            val tmpPdf = File.createTempFile("searchable_", ".pdf", context.cacheDir)
            try {
                Exporters.toSearchablePdf(context, pages.map { it.imageFile }, pages.map { it.text }, tmpPdf)
                val pdfUri = writeOutput(context, folderUri, dir, "${title}_ocr_searchable.pdf", "application/pdf") { os ->
                    java.io.FileInputStream(tmpPdf).use { it.copyTo(os) }
                }
                out.add("${title}_ocr_searchable.pdf" to pdfUri)
            } finally {
                tmpPdf.delete()
            }
            val epubUri = writeOutput(context, folderUri, dir, "${title}_ocr.epub", "application/epub+zip") { os ->
                EpubBuilder.build(title, pages.map { EpubPage(it.pageNumber, it.text, it.source) }, os)
            }
            out.add("${title}_ocr.epub" to epubUri)
        }
        return out
    }

    fun shareUri(context: Context, uri: Uri, mime: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share"))
    }

    fun openUri(context: Context, uri: Uri, mime: String) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Open with"))
    }
}
