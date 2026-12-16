package com.pdfcustomizer.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * v2.0 — Professional dashboard.
 *
 * Pipeline (per the user's order): 1) straighten + clean each page
 * (deskew, contrast, denoise) so the text is fully visible, 2) OCR,
 * 3) convert the OCR'd text to EPUB (and TXT / DOCX / searchable PDF /
 * Markdown / HTML). Processing runs in a foreground service, so it
 * keeps going when the user leaves the app, with progress in the
 * notification and a Stop action.
 */
class MainActivity : AppCompatActivity() {

    private val selected = mutableListOf<Uri>()
    private val isImage = mutableListOf<Boolean>()
    private val infos = mutableListOf<PdfInfo>()
    private var outputFolderUri: Uri? = null
    private lateinit var outputDir: File
    private var cameraUri: Uri? = null
    private var cameraFile: File? = null

    private lateinit var tvFiles: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvResults: TextView
    private lateinit var tvFolder: TextView
    private lateinit var progress: ProgressBar
    private lateinit var btnProcess: Button
    private lateinit var btnReview: Button
    private lateinit var btnExport: Button
    private lateinit var btnExportAll: Button
    private lateinit var btnShare: Button
    private lateinit var btnOpen: Button

    private val pickPdfs = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        addPicked(uris, false)
    }

    private val pickImages = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        addPicked(uris, true)
    }

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = cameraUri
        val file = cameraFile
        if (ok && uri != null && file != null && file.exists()) {
            selected.add(uri)
            isImage.add(true)
            infos.add(PdfInfo(file.name, file.length(), 1))
            showFiles()
            Toast.makeText(this, "Photo added — process it with the other files.", Toast.LENGTH_LONG).show()
        }
    }

    private val requestNotifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* granted or not — processing continues either way */ }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (e: Exception) { /* ignore */ }
        outputFolderUri = uri
        OcrStore.outputFolderUri = uri
        val name = DocumentFile.fromTreeUri(this, uri)?.name ?: uri.toString()
        tvFolder.text = "Output folder: $name"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        PdfProcessor.init(this)
        outputDir = OutputHelper.defaultDir(this)
        OcrStore.outputDir = outputDir
        // Survive rotation / recreation: the chosen folder lives in OcrStore.
        outputFolderUri = OcrStore.outputFolderUri

        tvFiles = findViewById(R.id.tvFiles)
        tvStatus = findViewById(R.id.tvStatus)
        tvResults = findViewById(R.id.tvResults)
        tvFolder = findViewById(R.id.tvFolder)
        progress = findViewById(R.id.progress)
        btnProcess = findViewById(R.id.btnProcess)
        btnReview = findViewById(R.id.btnReview)
        btnExport = findViewById(R.id.btnExport)
        btnExportAll = findViewById(R.id.btnExportAll)
        btnShare = findViewById(R.id.btnShare)
        btnOpen = findViewById(R.id.btnOpen)
        tvFolder.text = outputFolderUri?.let { uri ->
            val name = try {
                DocumentFile.fromTreeUri(this, uri)?.name
            } catch (e: Exception) { null }
            "Output folder: ${name ?: uri}"
        } ?: "Default: ${outputDir.absolutePath}"

        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.btnModelManager).setOnClickListener {
            startActivity(Intent(this, ModelManagerActivity::class.java))
        }
        // OCR engine choice (Tesseract / PaddleOCR), saved in OcrSettings.
        val rgEngine = findViewById<RadioGroup>(R.id.rgEngine)
        when (OcrSettings.loadChoice(this)) {
            OcrEngineKind.TESSERACT -> rgEngine.check(R.id.rbTesseract)
            OcrEngineKind.PADDLE -> rgEngine.check(R.id.rbPaddle)
        }
        rgEngine.setOnCheckedChangeListener { _, checkedId ->
            OcrSettings.saveChoice(
                this,
                if (checkedId == R.id.rbPaddle) OcrEngineKind.PADDLE else OcrEngineKind.TESSERACT
            )
            updateEngineNote()
        }
        // The engine note also depends on the ticked languages, so refresh
        // it when they change.
        val langChanged = { _: android.widget.CompoundButton, _: Boolean -> updateEngineNote() }
        findViewById<CheckBox>(R.id.cbBen).setOnCheckedChangeListener(langChanged)
        findViewById<CheckBox>(R.id.cbEng).setOnCheckedChangeListener(langChanged)
        findViewById<CheckBox>(R.id.cbUrd).setOnCheckedChangeListener(langChanged)
        findViewById<CheckBox>(R.id.cbAra).setOnCheckedChangeListener(langChanged)
        findViewById<CheckBox>(R.id.cbAutoLang).setOnCheckedChangeListener(langChanged)
        updateEngineNote()
        updateAiStatus()
        findViewById<Button>(R.id.btnPick).setOnClickListener { pickPdfs.launch(arrayOf("application/pdf")) }
        findViewById<Button>(R.id.btnPickImages).setOnClickListener {
            pickImages.launch(arrayOf("image/jpeg", "image/png", "image/webp"))
        }
        findViewById<Button>(R.id.btnCamera).setOnClickListener {
            val file = File(cacheDir, "camera_${System.currentTimeMillis()}.jpg")
            cameraFile = file
            cameraUri = FileProvider.getUriForFile(this, "com.pdfcustomizer.app.fileprovider", file)
            cameraUri?.let { takePicture.launch(it) }
        }
        findViewById<Button>(R.id.btnFolder).setOnClickListener { pickFolder.launch(null) }
        btnProcess.setOnClickListener { processAll() }
        btnReview.setOnClickListener {
            startActivity(Intent(this, ReviewActivity::class.java))
        }
        btnExport.setOnClickListener { exportEpubs() }
        btnExportAll.setOnClickListener { exportAllFormats() }
        btnShare.setOnClickListener {
            val uri = OcrStore.lastOutputs.lastOrNull() ?: return@setOnClickListener
            val name = OcrStore.lastOutputNames.lastOrNull() ?: ""
            OutputHelper.shareUri(this, uri, mimeFor(name))
        }
        btnOpen.setOnClickListener {
            val uri = OcrStore.lastOutputs.lastOrNull() ?: return@setOnClickListener
            val name = OcrStore.lastOutputNames.lastOrNull() ?: ""
            OutputHelper.openUri(this, uri, mimeFor(name))
        }
    }

    private fun mimeFor(name: String): String = when {
        name.endsWith(".epub") -> "application/epub+zip"
        name.endsWith(".docx") -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        name.endsWith(".txt") || name.endsWith(".md") -> "text/plain"
        name.endsWith(".html") -> "text/html"
        else -> "application/pdf"
    }

    private fun addPicked(uris: List<Uri>, image: Boolean) {
        // Keep read access if the activity/process is recreated before
        // processing starts (SAF grants are otherwise temporary).
        for (uri in uris) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) { /* provider may not offer persistable grants */ }
        }
        tvStatus.text = "Reading file info…"
        // Reading a PDF's page count parses the file with PDFBox — that
        // must not run on the main thread (large books froze / ANR'd the UI).
        Thread {
            val picked = uris.map { uri ->
                val name = displayName(uri)
                val size = fileSize(uri)
                val info = try {
                    if (image) PdfInfo(name, size, 1)
                    else PdfProcessor.readInfo(this, uri, name, size)
                } catch (e: OutOfMemoryError) {
                    PdfInfo(name, size, -1)
                } catch (e: Exception) {
                    PdfInfo(name, size, -1)
                }
                Triple(uri, image, info)
            }
            runOnUiThread {
                for ((uri, img, info) in picked) {
                    selected.add(uri)
                    isImage.add(img)
                    infos.add(info)
                }
                showFiles()
            }
        }.start()
    }

    /**
     * Decode a picked/camera image at a bounded size (long side <= 2600 px,
     * the same cap PDF pages are rendered at) and upright per its EXIF
     * orientation. Decoding a full camera photo (e.g. 4000x3000 = ~48 MB
     * as ARGB_8888, before the cleanup/Paddle copies) OOM-crashed
     * low-RAM phones; sideways EXIF photos OCR'd as gibberish.
     */
    private fun decodeImageSampled(uri: Uri): Bitmap {
        val maxSide = 2600
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException("Could not read this image")
        }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: throw IllegalStateException("Could not read this image")
        val rotation = try {
            contentResolver.openInputStream(uri)?.use { input ->
                when (android.media.ExifInterface(input).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL
                )) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (e: Exception) { 0f }
        if (rotation != 0f) {
            val rotated = OcrEngine.rotateBitmap(bmp, rotation)
            if (rotated !== bmp) { bmp.recycle(); bmp = rotated }
        }
        if (maxOf(bmp.width, bmp.height) > maxSide) {
            val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
            val scaled = Bitmap.createScaledBitmap(
                bmp,
                (bmp.width * scale).toInt().coerceAtLeast(1),
                (bmp.height * scale).toInt().coerceAtLeast(1),
                true
            )
            if (scaled !== bmp) { bmp.recycle(); bmp = scaled }
        }
        return bmp
    }

    private fun updateAiStatus() {
        val s = AiSettings.load(this)
        val tv = findViewById<TextView>(R.id.tvAiStatus)
        tv.text = if (s.hasKey) {
            "AI correction ready: ${s.provider.label} • model ${s.model} (key saved on this phone only)"
        } else {
            "AI correction is OFF — no API key set. Offline OCR only. Add a key in AI API Settings to turn it on."
        }
    }

    override fun onResume() {
        super.onResume()
        updateAiStatus()
        // After returning from Review, exports may have been made there.
        if (OcrStore.lastOutputs.isNotEmpty()) {
            btnShare.isEnabled = true; btnOpen.isEnabled = true
            tvResults.text = "Outputs:\n" + OcrStore.lastOutputNames.joinToString("\n")
        }
        // If a background run finished while we were away, show its result.
        if (ProcessState.done && !ProcessState.running) {
            tvStatus.text = ProcessState.statusText
            val hasPages = OcrStore.pages.isNotEmpty()
            btnReview.isEnabled = hasPages
            btnExport.isEnabled = hasPages
            btnExportAll.isEnabled = hasPages
        }
    }

    private fun showFiles() {
        tvFiles.text = infos.joinToString("\n") { info ->
            val pages = if (info.pages < 0) "could not read (encrypted/corrupt?)" else "${info.pages} page(s)"
            "• ${info.name} — ${info.size / 1024} KB — $pages"
        }
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0) return c.getString(i) ?: uri.lastPathSegment ?: "book.pdf"
            }
        }
        return uri.lastPathSegment ?: "book.pdf"
    }

    private fun fileSize(uri: Uri): Long {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.SIZE)
                if (i >= 0) return c.getLong(i)
            }
        }
        return 0L
    }

    private fun num(id: Int): Float =
        findViewById<EditText>(id).text.toString().toFloatOrNull() ?: 0f

    private fun selectedLanguages(): String {
        val langs = mutableListOf<String>()
        if (findViewById<CheckBox>(R.id.cbBen).isChecked) langs.add("ben")
        if (findViewById<CheckBox>(R.id.cbEng).isChecked) langs.add("eng")
        if (findViewById<CheckBox>(R.id.cbUrd).isChecked) langs.add("urd")
        if (findViewById<CheckBox>(R.id.cbAra).isChecked) langs.add("ara")
        return if (langs.isEmpty()) "eng" else langs.joinToString("+")
    }

    /** Short note under the engine choice: what the chosen engine can and cannot read. */
    private fun updateEngineNote() {
        val tv = findViewById<TextView>(R.id.tvEngineNote)
        val paddle = findViewById<RadioButton>(R.id.rbPaddle).isChecked
        tv.text = if (paddle) {
            "PaddleOCR reads English (and other Latin-script text) on-device, " +
                "usually faster than Tesseract. It cannot read Bangla, Urdu or Arabic — " +
                "pages in those languages will use Tesseract instead. " +
                "Models are built into the app (PP-OCRv6 tiny, ~6 MB)."
        } else {
            "Tesseract reads Bangla, English, Urdu and Arabic on-device."
        }
    }

    private fun exportEpubs() {
        if (OcrStore.pages.isEmpty()) {
            Toast.makeText(this, "No OCR text yet — process a file first.", Toast.LENGTH_LONG).show()
            return
        }
        Thread {
            try {
                val outs = OutputHelper.exportEpubs(this, outputFolderUri, outputDir)
                OcrStore.lastOutputs.clear(); OcrStore.lastOutputNames.clear()
                for ((n, u) in outs) { OcrStore.lastOutputs.add(u); OcrStore.lastOutputNames.add(n) }
                runOnUiThread {
                    tvResults.text = "EPUB exported (from corrected text):\n" + outs.joinToString("\n") { it.first }
                    btnShare.isEnabled = true; btnOpen.isEnabled = true
                    Toast.makeText(this, "EPUB exported", Toast.LENGTH_LONG).show()
                }
            } catch (e: OutOfMemoryError) {
                runOnUiThread { tvStatus.text = "EPUB export failed: out of memory — try exporting fewer pages." }
            } catch (e: Exception) {
                runOnUiThread { tvStatus.text = "EPUB export failed: ${e.message}" }
            }
        }.start()
    }

    private fun exportAllFormats() {
        if (OcrStore.pages.isEmpty()) {
            Toast.makeText(this, "No OCR text yet — process a file first.", Toast.LENGTH_LONG).show()
            return
        }
        Thread {
            try {
                val outs = OutputHelper.exportAllFormats(this, outputFolderUri, outputDir)
                OcrStore.lastOutputs.clear(); OcrStore.lastOutputNames.clear()
                for ((n, u) in outs) { OcrStore.lastOutputs.add(u); OcrStore.lastOutputNames.add(n) }
                runOnUiThread {
                    tvResults.text = "All formats exported:\n" + outs.joinToString("\n") { it.first }
                    btnShare.isEnabled = true; btnOpen.isEnabled = true
                    Toast.makeText(this, "Exported ${outs.size} file(s)", Toast.LENGTH_LONG).show()
                }
            } catch (e: OutOfMemoryError) {
                runOnUiThread { tvStatus.text = "Export failed: out of memory — try exporting fewer pages." }
            } catch (e: Exception) {
                runOnUiThread { tvStatus.text = "Export failed: ${e.message}" }
            }
        }.start()
    }

    private fun processAll() {
        if (ProcessState.running) {
            Toast.makeText(this, "Processing is already running — wait for it or tap Stop in the notification.", Toast.LENGTH_LONG).show(); return
        }
        if (selected.isEmpty()) {
            Toast.makeText(this, "Pick PDF files or images first.", Toast.LENGTH_LONG).show(); return
        }
        val crop = Crop(num(R.id.etTop), num(R.id.etBottom), num(R.id.etLeft), num(R.id.etRight))
        val removeWatermark = findViewById<CheckBox>(R.id.cbWatermark).isChecked
        val doOcr = findViewById<CheckBox>(R.id.cbOcr).isChecked
        val doEpub = findViewById<CheckBox>(R.id.cbEpub).isChecked
        val useAi = findViewById<CheckBox>(R.id.cbAi).isChecked
        val autoLang = findViewById<CheckBox>(R.id.cbAutoLang).isChecked
        val doDeskew = findViewById<CheckBox>(R.id.cbDeskew).isChecked
        val aiSettings = AiSettings.load(this)
        val aiEnabled = useAi && aiSettings.hasKey
        if (useAi && !aiSettings.hasKey) {
            tvStatus.text = "AI correction is OFF — no API key set (see AI API Settings). Using offline OCR only."
        }
        val tickedLangs = selectedLanguages()
        val requestedEngine = OcrSettings.loadChoice(this)
        var paddleUsed = false
        var tesseractFallbackUsed = false
        var aiFailures = 0
        var aiCorrectedCount = 0
        var detectedLang: String? = null
        var straightenedPages = 0
        // Snapshot the picks: the background thread must not see the lists
        // change if the user picks more files while a run is in progress.
        val filesSnapshot = selected.toList()
        val imageSnapshot = isImage.toList()
        val infosSnapshot = infos.toList()
        btnProcess.isEnabled = false
        progress.visibility = ProgressBar.VISIBLE
        progress.progress = 0
        OcrStore.clear()

        // Background: ask for the notification permission (Android 13+),
        // then start the foreground service so OCR keeps running when
        // the user leaves the app.
        if (Build.VERSION.SDK_INT >= 33) {
            requestNotifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        ProcessState.reset()
        ProcessState.running = true
        val serviceIntent = Intent(this, OcrForegroundService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)

        val results = StringBuilder()
        Thread {
            try {
                // Copy tessdata once, before OCR starts, so a missing file
                // is reported early instead of mid-book.
                if (doOcr) OcrEngine.ensureTessData(this)
            } catch (e: Exception) {
                runOnUiThread { tvStatus.text = "Could not set up OCR data: ${e.message}" }
            }
            // Previous run's page images are no longer referenced
            // (OcrStore.clear() above) — don't let them fill the cache.
            try { File(cacheDir, "ocr_pages").deleteRecursively() } catch (e: Exception) { /* ignore */ }
            var done = 0
            var cancelled = false
            outer@ for ((idx, uri) in filesSnapshot.withIndex()) {
                if (ProcessState.cancelRequested) { cancelled = true; break }
                val info = infosSnapshot.getOrNull(idx)
                val image = imageSnapshot.getOrNull(idx) == true
                val rawName = info?.name ?: displayName(uri)
                val baseName = rawName
                    .removeSuffix(".pdf").removeSuffix(".PDF")
                    .removeSuffix(".jpg").removeSuffix(".JPG")
                    .removeSuffix(".jpeg").removeSuffix(".JPEG")
                    .removeSuffix(".png").removeSuffix(".PNG")
                    .removeSuffix(".webp").removeSuffix(".WEBP")
                val bookTitle = baseName.ifBlank { "book${idx + 1}" }
                ProcessState.currentBook = bookTitle
                runOnUiThread {
                    tvStatus.text = "Processing ${idx + 1}/${filesSnapshot.size}: $bookTitle …"
                    progress.progress = (idx * 100 / filesSnapshot.size)
                }
                try {
                    // --- Step 0: prepare the source. ---
                    // PDF: crop + watermark removal (PDFBox) to a temp file.
                    // Image: decode the file directly (1 page).
                    // Pages are rendered ONE AT A TIME in the loop below.
                    // Rendering every page up front held ~19 MB per A4 page
                    // in memory, so a book of 10+ pages OOM-crashed
                    // low-RAM phones before OCR even started.
                    val embeddedByPage = mutableMapOf<Int, String>()
                    var totalPages = 1
                    var cleanedPdf: File? = null
                    var imageBitmap: Bitmap? = null
                    if (!image) {
                        val tmpIn = File(cacheDir, "in_$idx.pdf")
                        contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(tmpIn).use { input.copyTo(it) }
                        }
                        val cleaned = File(cacheDir, "clean_$idx.pdf")
                        try {
                            FileInputStream(tmpIn).use {
                                totalPages = PdfProcessor.cleanAndCrop(this, it, crop, removeWatermark, cleaned)
                            }
                            cleanedPdf = cleaned
                        } catch (e: Exception) {
                            results.append("✗ $bookTitle: ${e.message ?: "could not read PDF (encrypted/corrupt?)"}\n")
                            continue
                        }
                        try {
                            PDDocument.load(cleaned).use { doc ->
                                for (p in 1..doc.numberOfPages) {
                                    embeddedByPage[p] = PdfProcessor.embeddedText(doc, p)
                                }
                            }
                        } catch (e: Exception) { /* embedded text optional */ }
                        ParcelFileDescriptor.open(cleaned, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                            PdfRenderer(pfd).use { renderer ->
                                totalPages = renderer.pageCount
                            }
                        }
                    } else {
                        imageBitmap = decodeImageSampled(uri)
                        totalPages = 1
                    }

                    // Render (PDF) or return (image) exactly one page.
                    // The caller owns the bitmap and recycles it.
                    fun loadPageBitmap(p: Int): Bitmap {
                        val img = imageBitmap
                        if (img != null) return img
                        val pdf = cleanedPdf
                            ?: throw IllegalStateException("Cleaned PDF is missing")
                        ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                            PdfRenderer(pfd).use { renderer ->
                                renderer.openPage(p).use { page ->
                                    val scale = OcrEngine.renderScale(page.width, page.height)
                                    val bmp = Bitmap.createBitmap(
                                        (page.width * scale).toInt().coerceAtLeast(1),
                                        (page.height * scale).toInt().coerceAtLeast(1),
                                        Bitmap.Config.ARGB_8888
                                    )
                                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    return bmp
                                }
                            }
                        }
                        throw IllegalStateException("Could not render page ${p + 1}")
                    }

                    // --- Step 1 (per page): straighten + clean, then OCR. ---
                    val ocrDir = File(cacheDir, "ocr_pages").apply { mkdirs() }
                    val cleanImages = mutableListOf<File>()
                    val cleanTexts = mutableListOf<String>()
                    var langs = tickedLangs
                    for (p in 0 until totalPages) {
                        if (ProcessState.cancelRequested) { cancelled = true; break@outer }
                        val pageNum = p + 1
                        val status = "OCR ${idx + 1}/${filesSnapshot.size}: $bookTitle — page $pageNum/$totalPages"
                        ProcessState.statusText = status
                        runOnUiThread {
                            tvStatus.text = status
                            val overall = ((idx + (p + 1).toFloat() / totalPages) / filesSnapshot.size * 100).toInt()
                            progress.progress = overall
                            ProcessState.progress = overall
                        }
                        var bmp = loadPageBitmap(p)
                        // Crop the bitmap too (PdfRenderer may ignore the PDF crop box).
                        if (!crop.isEmpty) {
                            val cropped = OcrEngine.cropBitmap(bmp, crop.top, crop.bottom, crop.left, crop.right)
                            if (cropped !== bmp) { bmp.recycle(); bmp = cropped }
                        }
                        // 1) Straighten + clean (deskew, contrast, denoise).
                        // 2) OCR the cleaned page. 3) EPUB later, from the text.
                        // PaddleOCR gets a different input: the deskewed page
                        // WITHOUT the binarised cleanup (its models are
                        // trained on normal scans). Build it only when the
                        // user chose PaddleOCR.
                        val cleanBmp: Bitmap
                        var cleanNote: String? = null
                        var paddleBmp: Bitmap? = null
                        if (doDeskew) {
                            val cleaned = OcrEngine.cleanPage(bmp)
                            cleanBmp = cleaned.bitmap
                            cleanNote = cleaned.note
                            if (cleaned.skewDegrees != 0f) straightenedPages++
                            if (requestedEngine == OcrEngineKind.PADDLE && cleaned.skewDegrees != 0f) {
                                paddleBmp = OcrEngine.rotateBitmap(bmp, cleaned.skewDegrees)
                                bmp.recycle()
                            } else {
                                // No tilt: PaddleOCR reads the same bitmap
                                // (recycled once, below) instead of a copy.
                                if (requestedEngine == OcrEngineKind.PADDLE) paddleBmp = bmp
                                if (paddleBmp !== bmp) bmp.recycle()
                            }
                        } else {
                            cleanBmp = bmp
                            // Shared with PaddleOCR, recycled once below.
                            if (requestedEngine == OcrEngineKind.PADDLE) paddleBmp = bmp
                        }
                        // Save the cleaned page image (full size, for the
                        // straightened PDF) and a review-size copy.
                        val safeBase = bookTitle.replace(Regex("[\\/:*?\"<>|]"), "_").ifBlank { "book" }
                        val cleanFile = File(ocrDir, "${safeBase}_clean_p$pageNum.jpg")
                        FileOutputStream(cleanFile).use { cleanBmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                        cleanImages.add(cleanFile)
                        val reviewFile = File(ocrDir, "${safeBase}_p$pageNum.jpg")
                        val reviewBmp = if (cleanBmp.width > 1200) {
                            Bitmap.createScaledBitmap(cleanBmp, 1200, (cleanBmp.height * 1200f / cleanBmp.width).toInt(), true)
                        } else cleanBmp
                        FileOutputStream(reviewFile).use { reviewBmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                        if (reviewBmp !== cleanBmp) reviewBmp.recycle()

                        // Automatic language detection: one quick pass with
                        // all four languages on the first page, then use
                        // the detected language for the whole run.
                        if (autoLang && detectedLang == null && doOcr) {
                            try {
                                val probe = if (cleanBmp.width > 1200) {
                                    Bitmap.createScaledBitmap(cleanBmp, 1200, (cleanBmp.height * 1200f / cleanBmp.width).toInt(), true)
                                } else cleanBmp
                                val probeResult = OcrEngine.ocrBitmap(this, probe, "ben+eng+urd+ara", alreadyCleaned = true)
                                if (probe !== cleanBmp) probe.recycle()
                                val found = LanguageDetect.detect(probeResult.text)
                                if (found != null) {
                                    detectedLang = found
                                    langs = found
                                }
                            } catch (e: Exception) {
                                // Detection failed — keep the ticked languages.
                            }
                        }

                        val embedded = embeddedByPage[pageNum] ?: ""
                        var pageNote: String? = cleanNote
                        // Which engine actually runs this page: PaddleOCR only
                        // for English-only pages — it cannot read Bangla,
                        // Urdu or Arabic, so those fall back to Tesseract.
                        val (engine, engineNote) = OcrSettings.resolve(requestedEngine, langs)
                        if (engineNote != null) {
                            pageNote = listOfNotNull(pageNote, engineNote).joinToString(" • ")
                            tesseractFallbackUsed = true
                        }
                        if (engine == OcrEngineKind.PADDLE) paddleUsed = true
                        var pageUncertain: List<String> = emptyList()
                        var (text, conf, source) = if (embedded.length >= 30) {
                            Triple(embedded, -1, OcrSources.EMBEDDED)
                        } else if (doOcr) {
                            try {
                                val r = when (engine) {
                                    OcrEngineKind.TESSERACT ->
                                        OcrEngine.ocrBitmap(this, cleanBmp, langs, alreadyCleaned = doDeskew)
                                    OcrEngineKind.PADDLE ->
                                        PaddleOcr.ocrBitmap(this, paddleBmp ?: cleanBmp)
                                }
                                if (r.note != null) pageNote = listOfNotNull(pageNote, r.note).joinToString(" • ")
                                pageUncertain = r.uncertain
                                Triple(r.text, r.confidence, engine.sourceLabel)
                            } catch (e: OutOfMemoryError) {
                                pageNote = listOfNotNull(pageNote, "OCR ran out of memory on this page — try a smaller scan").joinToString(" • ")
                                Triple("", -2, engine.sourceLabel)
                            } catch (e: Exception) {
                                pageNote = listOfNotNull(pageNote, "OCR failed: ${e.message}").joinToString(" • ")
                                Triple("", -2, engine.sourceLabel)
                            }
                        } else {
                            Triple(embedded, -2, engine.sourceLabel)
                        }
                        cleanTexts.add(text)
                        var aiDone = false
                        if (aiEnabled && (source == OcrSources.TESSERACT || source == OcrSources.PADDLE) && text.isNotBlank()) {
                            runOnUiThread { tvStatus.text = "AI correcting ${idx + 1}/${filesSnapshot.size}: $bookTitle — page $pageNum/$totalPages" }
                            when (val r = AiClient.correctPage(reviewFile, text, aiSettings)) {
                                is AiClient.AiResult.Ok -> {
                                    text = r.text
                                    source = if (engine == OcrEngineKind.PADDLE) OcrSources.AI_PADDLE else OcrSources.AI_TESSERACT
                                    aiDone = true; aiCorrectedCount++
                                    cleanTexts[cleanTexts.lastIndex] = text
                                }
                                is AiClient.AiResult.Error -> { aiFailures++ }
                            }
                        }
                        OcrStore.pages.add(
                            OcrPage(bookTitle, info?.name ?: bookTitle, pageNum, totalPages, text, conf, source, reviewFile, aiCorrected = aiDone, note = pageNote, langs = langs, uncertain = pageUncertain)
                        )
                        cleanBmp.recycle()
                        if (paddleBmp !== cleanBmp) paddleBmp?.recycle()
                    }

                    // --- Step 2: save the straightened + cleaned PDF. ---
                    // It is the cleaned page images with the OCR text as an
                    // invisible (searchable) layer. When OCR is off, fall
                    // back to the vector-cleaned PDF as before.
                    if (doOcr && doDeskew && cleanImages.isNotEmpty()) {
                        try {
                            val tmpPdf = File(cacheDir, "straight_$idx.pdf")
                            Exporters.toSearchablePdf(this, cleanImages, cleanTexts, tmpPdf)
                            val outUri = OutputHelper.writeOutput(this, outputFolderUri, outputDir, "${bookTitle}_straight_clean.pdf", "application/pdf") { os ->
                                FileInputStream(tmpPdf).use { it.copyTo(os) }
                            }
                            OcrStore.lastOutputs.add(outUri); OcrStore.lastOutputNames.add("${bookTitle}_straight_clean.pdf")
                            tmpPdf.delete()
                        } catch (e: Exception) {
                            results.append("  ⚠ $bookTitle: straightened PDF could not be saved (${e.message}).\n")
                        }
                    } else if (cleanedPdf != null) {
                        val pdfSuffix = when {
                            !crop.isEmpty && removeWatermark -> "_cropped_clean.pdf"
                            !crop.isEmpty -> "_cropped.pdf"
                            removeWatermark -> "_clean.pdf"
                            else -> ".pdf"
                        }
                        if (pdfSuffix != ".pdf") {
                            val outUri = OutputHelper.writeOutput(this, outputFolderUri, outputDir, "$bookTitle$pdfSuffix", "application/pdf") { os ->
                                FileInputStream(cleanedPdf!!).use { it.copyTo(os) }
                            }
                            OcrStore.lastOutputs.add(outUri); OcrStore.lastOutputNames.add("$bookTitle$pdfSuffix")
                        }
                    }
                    results.append("✓ $bookTitle: $totalPages page(s) — straightened, cleaned, OCR done.\n")
                    val emptyPages = OcrStore.pagesForBook(bookTitle).filter { it.text.isBlank() }
                    if (emptyPages.isNotEmpty()) {
                        val firstNote = emptyPages.firstNotNullOfOrNull { it.note }
                        results.append("  ⚠ ${emptyPages.size} page(s) had no readable text." +
                            (if (firstNote != null) " Reason: $firstNote" else " Open Review to see why.") + "\n")
                    }
                } catch (e: OutOfMemoryError) {
                    results.append("✗ $bookTitle: out of memory — try fewer pages or a smaller scan.\n")
                } catch (e: Exception) {
                    results.append("✗ $bookTitle: ${e.message}\n")
                }
                done++
                runOnUiThread { progress.progress = (done * 100 / filesSnapshot.size) }
            }
            val cancelledFinal = cancelled || ProcessState.cancelRequested
            runOnUiThread {
                progress.visibility = ProgressBar.GONE
                btnProcess.isEnabled = true
                ProcessState.running = false
                ProcessState.done = true
                val langNote = if (detectedLang != null) " Language auto-detected: $detectedLang." else ""
                val straightNote = if (straightenedPages > 0) " $straightenedPages page(s) were straightened." else ""
                val aiNote = when {
                    aiCorrectedCount > 0 -> " AI corrected $aiCorrectedCount page(s)" + if (aiFailures > 0) " ($aiFailures AI page(s) failed — OCR text kept)." else "."
                    useAi && !aiSettings.hasKey -> " AI correction was OFF (no API key) — offline OCR only."
                    useAi && aiFailures > 0 -> " AI correction failed on $aiFailures page(s) — OCR text kept."
                    else -> ""
                }
                val engineNote = when {
                    requestedEngine == OcrEngineKind.PADDLE && tesseractFallbackUsed ->
                        " Engine: PaddleOCR for English pages; Bangla/Urdu/Arabic pages used Tesseract."
                    requestedEngine == OcrEngineKind.PADDLE && paddleUsed -> " Engine: PaddleOCR."
                    requestedEngine == OcrEngineKind.PADDLE ->
                        " Engine: PaddleOCR was chosen, but no page used it (all pages had embedded text, or OCR was off)."
                    else -> ""
                }
                val doneText = if (cancelledFinal) {
                    "Stopped by you — the pages already done are kept.$langNote$straightNote$engineNote$aiNote Now review the text page by page, fix mistakes, then export."
                } else {
                    "Done.$langNote$straightNote$engineNote$aiNote Now review the text page by page, fix mistakes, then export the EPUB."
                }
                ProcessState.statusText = doneText
                tvStatus.text = doneText
                tvResults.text = results.toString() +
                    if (OcrStore.lastOutputNames.isNotEmpty()) "\nOutputs:\n" + OcrStore.lastOutputNames.joinToString("\n") else ""
                val hasPages = OcrStore.pages.isNotEmpty()
                btnReview.isEnabled = hasPages
                btnExport.isEnabled = hasPages && doEpub
                btnExportAll.isEnabled = hasPages
                btnShare.isEnabled = OcrStore.lastOutputs.isNotEmpty()
                btnOpen.isEnabled = OcrStore.lastOutputs.isNotEmpty()
                if (hasPages && doEpub && !cancelledFinal) {
                    Toast.makeText(this, "OCR done — please review the text before exporting the EPUB.", Toast.LENGTH_LONG).show()
                }
                stopService(Intent(this, OcrForegroundService::class.java))
            }
        }.start()
    }
}
