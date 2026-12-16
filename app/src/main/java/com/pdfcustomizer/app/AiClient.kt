package com.pdfcustomizer.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Calls the user's chosen AI provider to correct one OCR page.
 *
 * Sends: a downscaled JPEG of the page + the Tesseract OCR text as a hint.
 * Asks for an EXACT transcription in the page's original language —
 * no summary, no added/removed words, line breaks preserved.
 *
 * Uses plain HttpURLConnection (no extra dependency). The API key is
 * sent only in the Authorization header to the chosen provider, and is
 * never logged.
 *
 * AI output is NOT guaranteed 100% accurate — the review screen exists
 * for the user to check it before the EPUB is made.
 */
object AiClient {

    sealed class AiResult {
        data class Ok(val text: String) : AiResult()
        data class Error(val message: String) : AiResult()
    }

    private const val PROMPT = "Transcribe the attached scanned book page EXACTLY, in its original language " +
        "(it may be Bangla, English, Urdu or Arabic — keep the original language and script, " +
        "including right-to-left text where the page uses it). " +
        "Fix any errors in the OCR text below using the page image as the truth. " +
        "Preserve line breaks and paragraph breaks as on the page. " +
        "Do not summarise, do not explain, do not add words and do not remove words. " +
        "Return only the transcription, nothing else.\n\n" +
        "OCR text (may contain errors, use it only as a hint):\n"

    /** Downscale to max 1024 px wide, JPEG quality 70, Base64. */
    private fun imageBase64(imageFile: File): String {
        val bmp = BitmapFactory.decodeFile(imageFile.absolutePath) ?: throw IllegalStateException("Could not read page image")
        val scaled = if (bmp.width > 1024) {
            Bitmap.createScaledBitmap(bmp, 1024, (bmp.height * 1024f / bmp.width).toInt(), true)
        } else bmp
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
        if (scaled !== bmp) scaled.recycle()
        bmp.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    fun correctPage(imageFile: File, ocrText: String, settings: AiSettings.Settings): AiResult {
        if (!settings.hasKey) return AiResult.Error("No API key set — open AI API Settings and add your key.")
        return try {
            val imageB64 = imageBase64(imageFile)
            val prompt = PROMPT + ocrText
            when (settings.provider) {
                AiSettings.Provider.OPENAI, AiSettings.Provider.CUSTOM ->
                    openAiCompatible(settings, prompt, imageB64)
                AiSettings.Provider.GEMINI -> gemini(settings, prompt, imageB64)
                AiSettings.Provider.CLAUDE -> claude(settings, prompt, imageB64)
            }
        } catch (e: java.net.UnknownHostException) {
            AiResult.Error("No internet connection.")
        } catch (e: java.net.SocketTimeoutException) {
            AiResult.Error("The AI provider timed out — try again.")
        } catch (e: java.io.IOException) {
            AiResult.Error("Connection failed: ${e.message ?: "network error"}")
        } catch (e: Exception) {
            AiResult.Error("AI correction failed: ${e.message ?: "unknown error"}")
        }
    }

    /** Minimal connectivity check: list models / send a 1-token request. */
    fun testConnection(settings: AiSettings.Settings): AiResult {
        if (!settings.hasKey) return AiResult.Error("Enter your API key first.")
        return try {
            when (settings.provider) {
                AiSettings.Provider.OPENAI, AiSettings.Provider.CUSTOM -> {
                    val (code, body) = httpGet("${settings.baseUrl}/models", "Bearer ${settings.apiKey}", null)
                    if (code == 200) AiResult.Ok("Connected — your API key works.")
                    else AiResult.Error(friendlyError(code, body))
                }
                AiSettings.Provider.GEMINI -> {
                    val (code, body) = httpGet("${settings.baseUrl}/models?key=${settings.apiKey}", null, null)
                    if (code == 200) AiResult.Ok("Connected — your API key works.")
                    else AiResult.Error(friendlyError(code, body))
                }
                AiSettings.Provider.CLAUDE -> {
                    // Claude has no list-models GET for most keys; send a tiny message.
                    val body = JSONObject().apply {
                        put("model", settings.model)
                        put("max_tokens", 1)
                        put("messages", JSONArray().put(JSONObject().apply {
                            put("role", "user"); put("content", "Hi")
                        }))
                    }
                    val (code, resp) = httpPost("${settings.baseUrl}/messages", body.toString(),
                        mapOf("x-api-key" to settings.apiKey, "anthropic-version" to "2023-06-01"))
                    if (code == 200) AiResult.Ok("Connected — your API key works.")
                    else AiResult.Error(friendlyError(code, resp))
                }
            }
        } catch (e: java.net.UnknownHostException) {
            AiResult.Error("No internet connection.")
        } catch (e: Exception) {
            AiResult.Error("Connection failed: ${e.message ?: "unknown error"}")
        }
    }

    private fun friendlyError(code: Int, body: String): String {
        val short = try {
            val msg = JSONObject(body).optJSONObject("error")?.optString("message")
                ?: JSONObject(body).optString("error")
            if (msg.isNotBlank()) msg.take(200) else body.take(200)
        } catch (e: Exception) { body.take(200) }
        return when (code) {
            401, 403 -> "Invalid API key (error $code). Check the key in Settings."
            404 -> "Not found (error 404) — check the base URL or model name. $short"
            429 -> "Rate limited by the provider (error 429) — wait a little and try again."
            400 -> "Bad request (error 400) — the model may not support images, or the model name is wrong. $short"
            else -> "Provider error $code. $short"
        }
    }

    private fun openAiCompatible(settings: AiSettings.Settings, prompt: String, imageB64: String): AiResult {
        val body = JSONObject().apply {
            put("model", settings.model)
            put("temperature", 0)
            put("max_tokens", 4000)
            val content = JSONArray()
            content.put(JSONObject().apply { put("type", "text"); put("text", prompt) })
            content.put(JSONObject().apply {
                put("type", "image_url")
                put("image_url", JSONObject().apply { put("url", "data:image/jpeg;base64,$imageB64") })
            })
            val messages = JSONArray().put(JSONObject().apply {
                put("role", "user"); put("content", content)
            })
            put("messages", messages)
        }
        val (code, resp) = httpPost("${settings.baseUrl}/chat/completions", body.toString(),
            mapOf("Authorization" to "Bearer ${settings.apiKey}"))
        if (code != 200) return AiResult.Error(friendlyError(code, resp))
        val text = JSONObject(resp).optJSONArray("choices")
            ?.optJSONObject(0)?.optJSONObject("message")?.optString("content") ?: ""
        return if (text.isBlank()) AiResult.Error("The AI returned no text for this page.")
        else AiResult.Ok(text.trim())
    }

    private fun gemini(settings: AiSettings.Settings, prompt: String, imageB64: String): AiResult {
        val body = JSONObject().apply {
            val parts = JSONArray()
            parts.put(JSONObject().apply { put("text", prompt) })
            parts.put(JSONObject().apply {
                put("inline_data", JSONObject().apply {
                    put("mime_type", "image/jpeg"); put("data", imageB64)
                })
            })
            put("contents", JSONArray().put(JSONObject().apply { put("parts", parts) }))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0); put("maxOutputTokens", 4000)
            })
        }
        val url = "${settings.baseUrl}/models/${settings.model}:generateContent?key=${settings.apiKey}"
        val (code, resp) = httpPost(url, body.toString(), emptyMap())
        if (code != 200) return AiResult.Error(friendlyError(code, resp))
        val parts = JSONObject(resp).optJSONArray("candidates")
            ?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
        val text = StringBuilder()
        if (parts != null) for (i in 0 until parts.length()) text.append(parts.optJSONObject(i)?.optString("text") ?: "")
        return if (text.isBlank()) AiResult.Error("The AI returned no text for this page.")
        else AiResult.Ok(text.toString().trim())
    }

    private fun claude(settings: AiSettings.Settings, prompt: String, imageB64: String): AiResult {
        val body = JSONObject().apply {
            put("model", settings.model)
            put("max_tokens", 4000)
            put("temperature", 0)
            val content = JSONArray()
            content.put(JSONObject().apply {
                put("type", "image")
                put("source", JSONObject().apply {
                    put("type", "base64"); put("media_type", "image/jpeg"); put("data", imageB64)
                })
            })
            content.put(JSONObject().apply { put("type", "text"); put("text", prompt) })
            put("messages", JSONArray().put(JSONObject().apply {
                put("role", "user"); put("content", content)
            }))
        }
        val (code, resp) = httpPost("${settings.baseUrl}/messages", body.toString(),
            mapOf("x-api-key" to settings.apiKey, "anthropic-version" to "2023-06-01"))
        if (code != 200) return AiResult.Error(friendlyError(code, resp))
        val content = JSONObject(resp).optJSONArray("content")
        val text = StringBuilder()
        if (content != null) for (i in 0 until content.length()) {
            if (content.optJSONObject(i)?.optString("type") == "text") {
                text.append(content.optJSONObject(i)?.optString("text") ?: "")
            }
        }
        return if (text.isBlank()) AiResult.Error("The AI returned no text for this page.")
        else AiResult.Ok(text.toString().trim())
    }

    private fun httpPost(urlStr: String, json: String, headers: Map<String, String>): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 30000
            readTimeout = 120000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            for ((k, v) in headers) setRequestProperty(k, v)
        }
        try {
            conn.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return code to body
        } finally {
            conn.disconnect()
        }
    }

    private fun httpGet(urlStr: String, auth: String?, extra: Map<String, String>?): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20000
            readTimeout = 30000
            if (auth != null) setRequestProperty("Authorization", auth)
            extra?.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return code to body
        } finally {
            conn.disconnect()
        }
    }
}
