package com.pdfcustomizer.app

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * OCR Model Manager: download Tesseract language models separately instead
 * of bundling every large model in the APK.
 *
 * Sources (official tesseract-ocr GitHub repositories):
 *  - tessdata_fast — small, fast models (bundled in the app already)
 *  - tessdata_best — larger, most accurate models (download on demand)
 *
 * A downloaded model is stored as e.g. `ben_best.traineddata`; tapping
 * "Use this model" copies it over the active `ben.traineddata` that
 * Tesseract reads. Deleting a downloaded model never touches the bundled
 * one (the app re-copies it from assets when needed).
 */
object ModelManager {

    data class ModelInfo(
        val lang: String,
        val label: String,
        val variant: String, // "fast" or "best"
        val installed: Boolean,
        val sizeBytes: Long,
        val active: Boolean
    )

    private val LANGS = listOf(
        "ben" to "Bangla",
        "eng" to "English",
        "urd" to "Urdu",
        "ara" to "Arabic"
    )

    fun tessDir(context: Context): File =
        File(File(context.filesDir, "tesseract"), "tessdata").apply { mkdirs() }

    /** Downloaded model file, e.g. ben_best.traineddata */
    fun modelFile(context: Context, lang: String, variant: String): File =
        File(tessDir(context), "${lang}_$variant.traineddata")

    /** The file Tesseract actually reads, e.g. ben.traineddata */
    fun activeFile(context: Context, lang: String): File =
        File(tessDir(context), "$lang.traineddata")

    fun downloadUrl(lang: String, variant: String): String {
        val repo = if (variant == "best") "tessdata_best" else "tessdata_fast"
        return "https://github.com/tesseract-ocr/$repo/raw/main/$lang.traineddata"
    }

    fun listModels(context: Context): List<ModelInfo> {
        val out = mutableListOf<ModelInfo>()
        for ((lang, label) in LANGS) {
            val active = activeFile(context, lang)
            val activeLen = if (active.exists()) active.length() else -1L
            for (variant in listOf("fast", "best")) {
                val f = modelFile(context, lang, variant)
                val installed = f.exists() && f.length() > 0
                out.add(
                    ModelInfo(
                        lang, label, variant, installed,
                        if (installed) f.length() else 0L,
                        installed && f.length() == activeLen
                    )
                )
            }
        }
        return out
    }

    /** Download a model with progress 0–100. Throws on failure; a partial file is deleted. */
    fun download(context: Context, lang: String, variant: String, onProgress: (Int) -> Unit) {
        val dest = modelFile(context, lang, variant)
        val tmp = File(dest.parent, dest.name + ".tmp")
        val conn = (URL(downloadUrl(lang, variant)).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "PDF-Customizer/2.0")
            instanceFollowRedirects = true
        }
        try {
            val total = conn.contentLengthLong
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Download failed (HTTP ${conn.responseCode})")
            }
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(32 * 1024)
                    var read: Int
                    var done = 0L
                    var lastPct = -1
                    while (input.read(buf).also { read = it } != -1) {
                        out.write(buf, 0, read)
                        done += read
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
            if (tmp.length() == 0L) throw IllegalStateException("Downloaded file is empty")
            if (total > 0 && tmp.length() != total) {
                throw IllegalStateException("Download incomplete (${tmp.length()} of $total bytes) — try again")
            }
            if (!tmp.renameTo(dest)) throw IllegalStateException("Could not save ${dest.name}")
            onProgress(100)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    /** Make a downloaded model the active one Tesseract uses. */
    fun activate(context: Context, lang: String, variant: String) {
        val src = modelFile(context, lang, variant)
        require(src.exists() && src.length() > 0) { "Model not downloaded yet" }
        // Copy via a temp file + rename, so an interrupted copy cannot
        // leave a truncated model as the active one.
        val dest = activeFile(context, lang)
        val tmp = File(dest.parent, dest.name + ".tmp")
        src.copyTo(tmp, overwrite = true)
        if (!tmp.renameTo(dest)) {
            tmp.delete()
            throw IllegalStateException("Could not activate the $lang model")
        }
    }

    fun delete(context: Context, lang: String, variant: String): Boolean =
        modelFile(context, lang, variant).delete()
}
