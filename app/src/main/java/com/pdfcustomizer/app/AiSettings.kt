package com.pdfcustomizer.app

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * The user's own AI API settings.
 *
 * The API key is stored ONLY on this phone, in EncryptedSharedPreferences
 * (AndroidKeyStore-backed). It is never logged, never uploaded anywhere
 * except to the provider the user chose, and only when they turn on
 * AI correction for a book.
 */
object AiSettings {

    enum class Provider(val label: String) {
        OPENAI("OpenAI"),
        GEMINI("Google Gemini"),
        CLAUDE("Anthropic Claude"),
        CUSTOM("Custom / OpenAI-compatible")
    }

    data class Settings(
        val provider: Provider = Provider.OPENAI,
        val baseUrl: String = ProviderDefaults.baseUrl(Provider.OPENAI),
        val apiKey: String = "",
        val model: String = ProviderDefaults.model(Provider.OPENAI)
    ) {
        val hasKey: Boolean get() = apiKey.isNotBlank()
    }

    object ProviderDefaults {
        fun baseUrl(p: Provider): String = when (p) {
            Provider.OPENAI -> "https://api.openai.com/v1"
            Provider.GEMINI -> "https://generativelanguage.googleapis.com/v1beta"
            Provider.CLAUDE -> "https://api.anthropic.com/v1"
            Provider.CUSTOM -> "https://api.openai.com/v1"
        }
        fun model(p: Provider): String = when (p) {
            Provider.OPENAI -> "gpt-4o"
            Provider.GEMINI -> "gemini-2.0-flash"
            Provider.CLAUDE -> "claude-sonnet-4"
            Provider.CUSTOM -> "gpt-4o"
        }
    }

    private const val PREFS = "ai_settings_encrypted"

    private fun prefs(context: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context, PREFS, masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun load(context: Context): Settings {
        return try {
            val p = prefs(context)
            val provider = try {
                Provider.valueOf(p.getString("provider", Provider.OPENAI.name) ?: Provider.OPENAI.name)
            } catch (e: Exception) { Provider.OPENAI }
            Settings(
                provider = provider,
                baseUrl = p.getString("base_url", ProviderDefaults.baseUrl(provider)) ?: ProviderDefaults.baseUrl(provider),
                apiKey = p.getString("api_key", "") ?: "",
                model = p.getString("model", ProviderDefaults.model(provider)) ?: ProviderDefaults.model(provider)
            )
        } catch (e: Exception) {
            // If encrypted prefs are ever unreadable, fall back to empty
            // settings rather than crashing — AI simply stays off.
            Settings()
        }
    }

    fun save(context: Context, s: Settings) {
        val p = prefs(context)
        p.edit()
            .putString("provider", s.provider.name)
            .putString("base_url", s.baseUrl.trim().trimEnd('/'))
            .putString("api_key", s.apiKey.trim())
            .putString("model", s.model.trim())
            .apply()
    }

    fun clearKey(context: Context) {
        try { prefs(context).edit().remove("api_key").apply() } catch (e: Exception) { /* ignore */ }
    }
}
