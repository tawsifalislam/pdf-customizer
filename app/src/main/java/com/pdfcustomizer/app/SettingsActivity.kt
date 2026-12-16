package com.pdfcustomizer.app

import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** AI API settings: provider, base URL, API key (encrypted, on-device only), model. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var spProvider: Spinner
    private lateinit var etBaseUrl: EditText
    private lateinit var etApiKey: EditText
    private lateinit var etModel: EditText
    private lateinit var tvResult: TextView
    private var current: AiSettings.Settings = AiSettings.Settings()
    private var spinnerSetupCallbackPending = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        title = "AI API Settings"
        spProvider = findViewById(R.id.spProvider)
        etBaseUrl = findViewById(R.id.etBaseUrl)
        etApiKey = findViewById(R.id.etApiKey)
        etModel = findViewById(R.id.etModel)
        tvResult = findViewById(R.id.tvTestResult)

        current = AiSettings.load(this)
        val labels = AiSettings.Provider.values().map { it.label }
        spProvider.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        spProvider.setSelection(current.provider.ordinal)
        etBaseUrl.setText(current.baseUrl)
        etApiKey.setText(current.apiKey)
        etModel.setText(current.model)

        spProvider.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, pos: Int, id: Long) {
                // The first callback is the setup selection, not the user;
                // ignoring it keeps a saved custom base URL / model intact.
                if (spinnerSetupCallbackPending) { spinnerSetupCallbackPending = false; return }
                // Fill in that provider's defaults; the user can still edit them.
                val p = AiSettings.Provider.values()[pos]
                etBaseUrl.setText(AiSettings.ProviderDefaults.baseUrl(p))
                etModel.setText(AiSettings.ProviderDefaults.model(p))
            }
            override fun onNothingSelected(parent: AdapterView<*>) {}
        }

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            val s = readSettings()
            AiSettings.save(this, s)
            Toast.makeText(this, "Settings saved on this phone only.", Toast.LENGTH_SHORT).show()
            finish()
        }
        findViewById<Button>(R.id.btnClearKey).setOnClickListener {
            AiSettings.clearKey(this)
            etApiKey.setText("")
            Toast.makeText(this, "API key removed.", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnTest).setOnClickListener {
            val s = readSettings()
            if (!s.hasKey) { tvResult.text = "Enter your API key first."; return@setOnClickListener }
            tvResult.text = "Testing connection…"
            Thread {
                val result = AiClient.testConnection(s)
                runOnUiThread {
                    tvResult.text = when (result) {
                        is AiClient.AiResult.Ok -> "✓ ${result.text}"
                        is AiClient.AiResult.Error -> "✗ ${result.message}"
                    }
                }
            }.start()
        }
    }

    private fun readSettings(): AiSettings.Settings {
        val provider = AiSettings.Provider.values()[spProvider.selectedItemPosition.coerceAtLeast(0)]
        return AiSettings.Settings(
            provider = provider,
            baseUrl = etBaseUrl.text.toString().trim().trimEnd('/'),
            apiKey = etApiKey.text.toString().trim(),
            model = etModel.text.toString().trim().ifBlank { AiSettings.ProviderDefaults.model(provider) }
        )
    }
}
