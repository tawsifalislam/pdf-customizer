package com.pdfcustomizer.app

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * OCR Model Manager: download the accurate tessdata_best models (or the
 * fast ones) separately from GitHub, see what is installed, use a model,
 * or delete one. Downloads need internet; the app itself works offline
 * with the bundled fast models.
 */
class ModelManagerActivity : AppCompatActivity() {

    private lateinit var container: LinearLayout
    private lateinit var tvStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_model_manager)
        title = "OCR Model Manager"
        container = findViewById(R.id.modelContainer)
        tvStatus = findViewById(R.id.tvModelStatus)
        findViewById<Button>(R.id.btnRefreshModels).setOnClickListener { refresh() }
        refresh()
    }

    private fun refresh() {
        container.removeAllViews()
        val models = ModelManager.listModels(this)
        for (m in models) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 12, 0, 12)
            }
            val size = if (m.installed) "${m.sizeBytes / 1024} KB" else "not downloaded"
            val active = if (m.active) " • IN USE" else ""
            row.addView(TextView(this).apply {
                text = "${m.label} — ${m.variant} model ($size)$active"
                textSize = 16f
            })
            row.addView(TextView(this).apply {
                text = "tessdata_${m.variant} from tesseract-ocr on GitHub. " +
                    "Best = most accurate (larger file). Fast = smaller, quicker."
                textSize = 13f
            })
            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val btnDownload = Button(this).apply {
                text = if (m.installed) "Re-download" else "Download"
                isEnabled = true
            }
            val btnUse = Button(this).apply {
                text = "Use this model"
                isEnabled = m.installed
            }
            val btnDelete = Button(this).apply {
                text = "Delete"
                isEnabled = m.installed
            }
            btnDownload.setOnClickListener {
                btnDownload.isEnabled = false
                tvStatus.text = "Downloading ${m.label} (${m.variant})… 0%"
                Thread {
                    try {
                        ModelManager.download(this, m.lang, m.variant) { pct ->
                            runOnUiThread { tvStatus.text = "Downloading ${m.label} (${m.variant})… $pct%" }
                        }
                        runOnUiThread {
                            tvStatus.text = "${m.label} (${m.variant}) downloaded. Tap 'Use this model' to activate it."
                            Toast.makeText(this, "Downloaded ${m.label} (${m.variant})", Toast.LENGTH_LONG).show()
                            refresh()
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            tvStatus.text = "Download failed: ${e.message}. Check internet and try again."
                            btnDownload.isEnabled = true
                        }
                    }
                }.start()
            }
            btnUse.setOnClickListener {
                // Copying a best model is tens of MB — not on the main thread.
                btnUse.isEnabled = false
                tvStatus.text = "Activating ${m.label} (${m.variant})…"
                Thread {
                    try {
                        ModelManager.activate(this, m.lang, m.variant)
                        runOnUiThread {
                            tvStatus.text = "${m.label} (${m.variant}) is now the active model."
                            Toast.makeText(this, "Now using ${m.label} (${m.variant})", Toast.LENGTH_LONG).show()
                            refresh()
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            tvStatus.text = "Could not activate: ${e.message}"
                            btnUse.isEnabled = true
                        }
                    }
                }.start()
            }
            btnDelete.setOnClickListener {
                if (ModelManager.delete(this, m.lang, m.variant)) {
                    tvStatus.text = "${m.label} (${m.variant}) deleted. The bundled model is still there."
                    refresh()
                } else {
                    tvStatus.text = "Could not delete ${m.label} (${m.variant})."
                }
            }
            btnRow.addView(btnDownload)
            btnRow.addView(btnUse)
            btnRow.addView(btnDelete)
            row.addView(btnRow)
            row.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 1
                )
                setBackgroundColor(0xFFCCCCCC.toInt())
            })
            container.addView(row)
        }
        if (tvStatus.text.isBlank()) {
            tvStatus.text = "Models are downloaded from the official tesseract-ocr GitHub (tessdata_best / tessdata_fast). " +
                "They are stored on this phone only."
        }
    }
}
