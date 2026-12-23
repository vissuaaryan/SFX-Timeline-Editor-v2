package com.vishal.sfxeditor

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Universal Lightweight AI API Client (Zero-Crash, Zero Extra Dependencies).
 * Supports:
 * - Google Gemini API (generativelanguage.googleapis.com)
 * - OpenAI, OpenRouter, Groq, DeepSeek, or ANY OpenAI-compatible Base URL!
 *
 * Designed strictly for small, fast helper tasks:
 * 1. Test Connection
 * 2. Fix Broken JSON syntax
 * 3. Smart Auto-Tag / Rename messy SFX filenames
 * 4. Quick Hinglish Mix Coach / QC tips
 * 5. Smart Match missing SFX names against top candidate filenames on device
 */
data class AiApiConfig(
    val enabled: Boolean = false,
    val provider: String = "gemini", // gemini | openai_compat
    val apiKey: String = "",
    val baseUrl: String = "https://generativelanguage.googleapis.com/v1beta/models",
    val model: String = "gemini-2.5-flash"
) {
    val isReady: Boolean get() = enabled && apiKey.isNotBlank() && baseUrl.isNotBlank() && model.isNotBlank()
}

sealed class AiApiResult {
    data class Success(val text: String) : AiApiResult()
    data class Error(val message: String) : AiApiResult()
}

object AiApiStore {
    private const val PREFS = "sfx_ai_api_prefs"

    fun load(context: Context): AiApiConfig {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return AiApiConfig(
            enabled = p.getBoolean("enabled", false),
            provider = p.getString("provider", "gemini") ?: "gemini",
            apiKey = p.getString("apiKey", "") ?: "",
            baseUrl = p.getString("baseUrl", "https://generativelanguage.googleapis.com/v1beta/models")
                ?: "https://generativelanguage.googleapis.com/v1beta/models",
            model = p.getString("model", "gemini-2.5-flash") ?: "gemini-2.5-flash"
        )
    }

    fun save(context: Context, config: AiApiConfig) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", config.enabled)
            .putString("provider", config.provider)
            .putString("apiKey", config.apiKey.trim())
            .putString("baseUrl", config.baseUrl.trim())
            .putString("model", config.model.trim())
            .apply()
    }

    fun clearKey(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", false)
            .putString("apiKey", "")
            .apply()
    }
}

object AiApiClient {

    suspend fun testConnection(config: AiApiConfig): AiApiResult {
        return ask(
            config = config.copy(enabled = true),
            prompt = "Reply with exactly: OK_CONNECTED",
            maxTokens = 32
        )
    }

    suspend fun repairBrokenJson(config: AiApiConfig, brokenJson: String): AiApiResult {
        val prompt = """
Fix ONLY the JSON syntax errors (missing quotes, commas, brackets) in the text below.
Do NOT change any timestamps, IDs, or filenames. Return ONLY valid raw JSON with no markdown fences:

${brokenJson.take(28_000)}
        """.trimIndent()
        return ask(config, prompt, maxTokens = 4096)
    }

    suspend fun quickMixCoach(
        config: AiApiConfig,
        project: SfxProject,
        assets: List<AssetSlot>,
        events: List<AudioEvent>,
        qcSummary: String
    ): AiApiResult {
        val linked = assets.count { it.uri != null }
        val musicCount = events.count { ev -> assets.firstOrNull { it.id == ev.assetId }?.type?.contains("music", true) == true }
        val prompt = """
You are a concise Hinglish Reels sound-design assistant. Give 3 short, practical tips (max 1 line each) to make this mix punchier:
- Project: ${project.name}, Duration: ${project.durationMs}ms
- Total cues: ${events.size} (Music cues: $musicCount, Linked assets: $linked/${assets.size})
- Settings: OrigVoice=${project.preserveOriginalAudio}, VoiceDuck=${project.voiceAwareDucking}, LUFS=${project.normalizeLufs} (${project.targetLufs}), Limiter=${project.preventClipping}
- QC Scan: $qcSummary
Keep reply under 70 words in friendly Hinglish.
        """.trimIndent()
        return ask(config, prompt, maxTokens = 260)
    }

    suspend fun matchMissingSfx(
        config: AiApiConfig,
        missingSlotName: String,
        missingDescription: String,
        deviceCandidates: List<String>
    ): AiApiResult {
        val list = deviceCandidates.take(40).joinToString("\n")
        val prompt = """
Pick the SINGLE best matching filename from the Device List below for the needed sound.
Needed sound: $missingSlotName ($missingDescription)
Device List:
$list

Reply with ONLY the exact filename from the Device List and nothing else.
        """.trimIndent()
        return ask(config, prompt, maxTokens = 64)
    }

    suspend fun ask(
        config: AiApiConfig,
        prompt: String,
        maxTokens: Int = 512
    ): AiApiResult = withContext(Dispatchers.IO) {
        if (!config.enabled) return@withContext AiApiResult.Error("AI Helper is disabled (Local-Only mode)")
        if (config.apiKey.isBlank()) return@withContext AiApiResult.Error("API Key is empty. Add it in AI API Settings.")
        if (config.baseUrl.isBlank()) return@withContext AiApiResult.Error("Base URL is empty.")
        if (config.model.isBlank()) return@withContext AiApiResult.Error("Model name is empty.")

        val isGemini = config.provider == "gemini" ||
            config.baseUrl.contains("generativelanguage.googleapis.com", ignoreCase = true)

        var conn: HttpURLConnection? = null
        try {
            val cleanBase = config.baseUrl.trim().trimEnd('/')
            val endpointUrl = if (isGemini) {
                val encodedKey = URLEncoder.encode(config.apiKey.trim(), "UTF-8")
                if (cleanBase.contains(":generateContent")) {
                    if (cleanBase.contains("key=")) cleanBase else "$cleanBase?key=$encodedKey"
                } else {
                    "$cleanBase/${config.model.trim()}:generateContent?key=$encodedKey"
                }
            } else {
                if (cleanBase.endsWith("/chat/completions")) cleanBase
                else "$cleanBase/chat/completions"
            }

            conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 22_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                if (!isGemini) {
                    setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
                }
            }

            val requestBody = if (isGemini) {
                JSONObject().apply {
                    put("contents", JSONArray().put(
                        JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                    ))
                    put("generationConfig", JSONObject().apply {
                        put("temperature", 0.2)
                        put("maxOutputTokens", maxTokens)
                    })
                }.toString()
            } else {
                JSONObject().apply {
                    put("model", config.model.trim())
                    put("temperature", 0.2)
                    put("max_tokens", maxTokens)
                    put("messages", JSONArray().put(
                        JSONObject().put("role", "user").put("content", prompt)
                    ))
                }.toString()
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(requestBody)
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val rawResponse = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() }
            }.orEmpty()

            if (code !in 200..299) {
                val friendly = when (code) {
                    400 -> "Bad request (check Model Name or Base URL)"
                    401, 403 -> "Invalid API Key or permission denied (HTTP $code)"
                    404 -> "Model or Endpoint URL not found (HTTP 404)"
                    429 -> "Rate limit reached — wait a few seconds and retry (HTTP 429)"
                    in 500..599 -> "AI server temporarily busy (HTTP $code)"
                    else -> "API Error (HTTP $code)"
                }
                return@withContext AiApiResult.Error(friendly)
            }

            val json = JSONObject(rawResponse)
            val replyText = if (isGemini) {
                json.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text")
                    ?.trim()
                    .orEmpty()
            } else {
                json.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    ?.trim()
                    .orEmpty()
            }

            if (replyText.isBlank()) {
                AiApiResult.Error("AI returned an empty response")
            } else {
                AiApiResult.Success(replyText)
            }
        } catch (e: java.net.UnknownHostException) {
            AiApiResult.Error("No internet connection or invalid Base URL")
        } catch (e: java.net.SocketTimeoutException) {
            AiApiResult.Error("Request timed out — check network or try again")
        } catch (e: SecurityException) {
            AiApiResult.Error("Network permission unavailable")
        } catch (e: Exception) {
            AiApiResult.Error(e.message?.take(120) ?: "AI request failed")
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}
