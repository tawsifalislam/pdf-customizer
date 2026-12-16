package com.pdfcustomizer.app

import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * Per-page review: scanned page image next to its OCR text.
 * The user fixes wrong words; the corrected text is what goes into the
 * exports. v2.0 adds: search & replace, and a list of the words Tesseract
 * was unsure about on this page, so the user can check exactly those.
 */
class ReviewActivity : AppCompatActivity() {

    private var index = 0
    private lateinit var tvPageInfo: TextView
    private lateinit var tvSource: TextView
    private lateinit var ivPage: ImageView
    private lateinit var etText: EditText
    private lateinit var tvStatus: TextView
    private lateinit var tvUncertain: TextView
    private lateinit var etFind: EditText
    private lateinit var etReplace: EditText

    /** Uncertain words per page index, so the check runs only once per page. */
    private val uncertainCache = mutableMapOf<Int, List<String>>()

    /** Currently displayed page bitmap, recycled when replaced. */
    private var pageBitmap: android.graphics.Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_review)
        title = "Review OCR text"
        tvPageInfo = findViewById(R.id.tvPageInfo)
        tvSource = findViewById(R.id.tvSource)
        ivPage = findViewById(R.id.ivPage)
        etText = findViewById(R.id.etText)
        tvStatus = findViewById(R.id.tvReviewStatus)
        tvUncertain = findViewById(R.id.tvUncertain)
        etFind = findViewById(R.id.etFind)
        etReplace = findViewById(R.id.etReplace)

        if (OcrStore.pages.isEmpty()) {
            Toast.makeText(this, "No pages to review yet — process a file first.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        findViewById<Button>(R.id.btnPrev).setOnClickListener { saveCurrent(); if (index > 0) { index--; showPage() } }
        findViewById<Button>(R.id.btnNext).setOnClickListener {
            saveCurrent()
            if (index < OcrStore.pages.size - 1) { index++; showPage() }
            else Toast.makeText(this, "Last page — tap Finish to export.", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnReplaceAll).setOnClickListener {
            val find = etFind.text.toString()
            if (find.isEmpty()) {
                Toast.makeText(this, "Type the word to find first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val current = etText.text.toString()
            var count = 0
            var start = 0
            while (true) {
                val i = current.indexOf(find, start)
                if (i < 0) break
                count++
                start = i + find.length
            }
            if (count == 0) {
                Toast.makeText(this, "“$find” was not found on this page.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            etText.setText(current.replace(find, etReplace.text.toString()))
            saveCurrent()
            tvStatus.text = "Replaced $count occurrence(s) of “$find” on this page."
        }
        findViewById<Button>(R.id.btnFinish).setOnClickListener {
            saveCurrent()
            Thread {
                try {
                    val dir = OcrStore.outputDir ?: OutputHelper.defaultDir(this)
                    val outs = OutputHelper.exportEpubs(this, OcrStore.outputFolderUri, dir)
                    OcrStore.lastOutputs.clear()
                    OcrStore.lastOutputNames.clear()
                    for ((name, uri) in outs) {
                        OcrStore.lastOutputs.add(uri); OcrStore.lastOutputNames.add(name)
                    }
                    runOnUiThread {
                        tvStatus.text = "EPUB exported:\n" + outs.joinToString("\n") { it.first }
                        Toast.makeText(this, "EPUB exported — ${outs.size} file(s)", Toast.LENGTH_LONG).show()
                    }
                } catch (e: OutOfMemoryError) {
                    runOnUiThread { tvStatus.text = "Export failed: out of memory — try exporting fewer pages." }
                } catch (e: Exception) {
                    runOnUiThread { tvStatus.text = "Export failed: ${e.message}" }
                }
            }.start()
        }
        findViewById<Button>(R.id.btnExportAllFormats).setOnClickListener {
            saveCurrent()
            Thread {
                try {
                    val dir = OcrStore.outputDir ?: OutputHelper.defaultDir(this)
                    val outs = OutputHelper.exportAllFormats(this, OcrStore.outputFolderUri, dir)
                    OcrStore.lastOutputs.clear()
                    OcrStore.lastOutputNames.clear()
                    for ((name, uri) in outs) {
                        OcrStore.lastOutputs.add(uri); OcrStore.lastOutputNames.add(name)
                    }
                    runOnUiThread {
                        tvStatus.text = "All formats exported:\n" + outs.joinToString("\n") { it.first }
                        Toast.makeText(this, "Exported ${outs.size} file(s)", Toast.LENGTH_LONG).show()
                    }
                } catch (e: OutOfMemoryError) {
                    runOnUiThread { tvStatus.text = "Export failed: out of memory — try exporting fewer pages." }
                } catch (e: Exception) {
                    runOnUiThread { tvStatus.text = "Export failed: ${e.message}" }
                }
            }.start()
        }
        showPage()
    }

    override fun onDestroy() {
        ivPage.setImageBitmap(null)
        pageBitmap?.recycle()
        pageBitmap = null
        super.onDestroy()
    }

    private fun saveCurrent() {
        val page = OcrStore.pages.getOrNull(index) ?: return
        page.text = etText.text.toString()
        page.reviewed = true
    }

    private fun showPage() {
        val page = OcrStore.pages[index]
        tvPageInfo.text = "${page.bookTitle} — Page ${page.pageNumber} of ${page.totalPages}  (${index + 1}/${OcrStore.pages.size} overall)"
        val engineLabel = if (page.source.contains("PaddleOCR")) "PaddleOCR" else "OCR"
        val conf = when {
            page.source == OcrSources.EMBEDDED -> "Embedded text — exact (from the PDF, not OCR)"
            page.aiCorrected -> "AI-corrected text — please check (AI output is not guaranteed 100%)  •  $engineLabel confidence ${page.confidence}%"
            page.source == OcrSources.PADDLE -> "PaddleOCR text — please check  •  confidence ${page.confidence}%"
            page.confidence >= 0 -> "OCR text — please check  •  confidence ${page.confidence}%"
            else -> "OCR text — please check  •  no text found on this page"
        }
        tvSource.text = conf
        val bmp = BitmapFactory.decodeFile(page.imageFile.absolutePath)
        ivPage.setImageBitmap(bmp)
        val previous = pageBitmap
        pageBitmap = bmp
        if (previous != null && previous !== bmp) previous.recycle()
        etText.setText(page.text)
        tvStatus.text = when {
            page.text.isBlank() && page.note != null ->
                "${page.note} Type the text yourself if you want it in the EPUB."
            page.text.isBlank() ->
                "This page had no readable text. Type the text yourself if you want it in the EPUB."
            page.note != null -> page.note
            else -> ""
        }
        // Uncertain words: for Tesseract run its word confidences lazily,
        // once. For PaddleOCR the uncertain lines were already recorded
        // during the run (stored on the page).
        tvUncertain.text = ""
        if (page.source == OcrSources.PADDLE || page.source == OcrSources.AI_PADDLE) {
            showUncertain(page.uncertain, "lines")
        } else if ((page.source == OcrSources.TESSERACT || page.source == OcrSources.AI_TESSERACT) && page.text.isNotBlank()) {
            val cached = uncertainCache[index]
            if (cached != null) {
                showUncertain(cached)
            } else {
                val pageIndex = index
                Thread {
                    val words = try {
                        val b = BitmapFactory.decodeFile(page.imageFile.absolutePath)
                        if (b == null) emptyList()
                        else {
                            val w = OcrEngine.lowConfidenceWords(this, b, page.langs)
                            b.recycle()
                            w
                        }
                    } catch (e: Exception) {
                        emptyList()
                    }
                    uncertainCache[pageIndex] = words
                    runOnUiThread { if (index == pageIndex) showUncertain(words) }
                }.start()
            }
        }
    }

    private fun showUncertain(words: List<String>, label: String = "words") {
        tvUncertain.text = if (words.isEmpty()) {
            "No uncertain $label on this page."
        } else {
            "Check these $label — OCR was unsure: ${words.take(20).joinToString(", ")}" +
                if (words.size > 20) " (+${words.size - 20} more)" else ""
        }
    }
}
