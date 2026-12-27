package dev.vibecoder.lexiskeyboard

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

/**
 * Asynchronous Gemini text intelligence client for:
 * 1. Pause-triggered cloud next-word / short-phrase continuations (`~380 ms` after Space)
 *    via `gemini-3.1-flash-lite` (`thinkingLevel: minimal`).
 * 2. One-tap `✨` full-message proofreading (typos, grammar, commas, Russian `ё`, Estonian diacritics)
 *    via `gemini-3.6-flash` (`thinkingLevel: minimal`).
 *
 * Every in-flight HTTP call is tagged with a monotonically increasing token and cancelled immediately
 * on any key press, cursor move, field switch, or IME dismissal so the suggestion strip never jumps
 * mid-tap.
 */
class GeminiTextAssistant(
    private val postToMain: (() -> Unit) -> Unit = defaultMainPoster(),
    private val httpClient: OkHttpClient = sharedHttpClient,
) {
    private val lock = Any()
    private var continuationToken: Long = 0L
    private var activeContinuationCall: Call? = null

    private var proofreadToken: Long = 0L
    private var activeProofreadCall: Call? = null

    fun cancelContinuations() {
        val toCancel: Call?
        synchronized(lock) {
            continuationToken++
            toCancel = activeContinuationCall
            activeContinuationCall = null
        }
        toCancel?.cancel()
    }

    fun cancelProofread() {
        val toCancel: Call?
        synchronized(lock) {
            proofreadToken++
            toCancel = activeProofreadCall
            activeProofreadCall = null
        }
        toCancel?.cancel()
    }

    fun cancelAll() {
        cancelContinuations()
        cancelProofread()
    }

    /**
     * Requests up to 3 natural 1–2 word continuations following [contextBeforeCursor].
     */
    fun requestContinuations(
        apiKey: String,
        contextBeforeCursor: String,
        language: Language,
        onResult: (List<String>) -> Unit,
    ) {
        val trimmedKey = apiKey.trim()
        val cleanContext = contextBeforeCursor.takeLast(MAX_CONTINUATION_CONTEXT_CHARS).trim()
        if (trimmedKey.isEmpty() || cleanContext.length < 3) return

        val token: Long
        val prevCall: Call?
        synchronized(lock) {
            token = ++continuationToken
            prevCall = activeContinuationCall
            activeContinuationCall = null
        }
        prevCall?.cancel()

        val bodyJson = buildContinuationRequestJson(cleanContext, language)
        val request = Request.Builder()
            .url(buildGenerateContentUrl(CONTINUATION_MODEL, trimmedKey))
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val call = httpClient.newCall(request)
        synchronized(lock) {
            if (token != continuationToken) {
                call.cancel()
                return
            }
            activeContinuationCall = call
        }

        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    runCatching { Log.w(TAG, "Cloud continuation failed: ${e.message}") }
                    synchronized(lock) {
                        if (activeContinuationCall === call) {
                            activeContinuationCall = null
                        }
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val code = response.code
                    val rawBody = response.use { resp ->
                        if (!resp.isSuccessful) {
                            val err = resp.body?.string()?.take(200).orEmpty()
                            runCatching { Log.w(TAG, "Cloud continuation HTTP $code: $err") }
                            null
                        } else {
                            resp.body?.string()
                        }
                    }
                    val stillValid = synchronized(lock) {
                        if (activeContinuationCall === call) {
                            activeContinuationCall = null
                        }
                        token == continuationToken
                    }
                    if (!stillValid || rawBody.isNullOrBlank()) return

                    val parsed = parseContinuationsResponse(rawBody, cleanContext)
                    if (parsed.isEmpty()) return

                    postToMain {
                        val validOnUi = synchronized(lock) { token == continuationToken }
                        if (validOnUi) {
                            onResult(parsed)
                        }
                    }
                }
            },
        )
    }

    /**
     * Proofreads [fullText] in 1 tap while strictly preserving its language (`RU`, `EN`, or `ET`),
     * tone, line breaks, and meaning.
     */
    fun proofreadText(
        apiKey: String,
        fullText: String,
        languageHint: Language,
        onSuccess: (String) -> Unit,
        onError: () -> Unit,
    ) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty() || fullText.isBlank() || fullText.length > MAX_PROOFREAD_CHARS) {
            postToMain(onError)
            return
        }

        val token: Long
        val prevCall: Call?
        synchronized(lock) {
            token = ++proofreadToken
            prevCall = activeProofreadCall
            activeProofreadCall = null
        }
        prevCall?.cancel()

        val bodyJson = buildProofreadRequestJson(fullText, languageHint)
        val request = Request.Builder()
            .url(buildGenerateContentUrl(PROOFREAD_MODEL, trimmedKey))
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val call = httpClient.newCall(request)
        synchronized(lock) {
            if (token != proofreadToken) {
                call.cancel()
                return
            }
            activeProofreadCall = call
        }

        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    runCatching { Log.w(TAG, "AI proofread failed: ${e.message}") }
                    val notify = synchronized(lock) {
                        if (activeProofreadCall === call) {
                            activeProofreadCall = null
                        }
                        token == proofreadToken && !call.isCanceled()
                    }
                    if (notify) {
                        postToMain(onError)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val code = response.code
                    val rawBody = response.use { resp ->
                        if (!resp.isSuccessful) {
                            val err = resp.body?.string()?.take(300).orEmpty()
                            runCatching { Log.w(TAG, "AI proofread HTTP $code: $err") }
                            null
                        } else {
                            resp.body?.string()
                        }
                    }
                    val stillValid = synchronized(lock) {
                        if (activeProofreadCall === call) {
                            activeProofreadCall = null
                        }
                        token == proofreadToken
                    }
                    if (!stillValid) return

                    val corrected = rawBody?.let { parseProofreadResponse(it, fullText) }
                    postToMain {
                        val validOnUi = synchronized(lock) { token == proofreadToken }
                        if (!validOnUi) return@postToMain
                        if (!corrected.isNullOrEmpty()) {
                            onSuccess(corrected)
                        } else {
                            onError()
                        }
                    }
                }
            },
        )
    }

    companion object {
        private const val TAG = "LexisGeminiText"
        const val CONTINUATION_MODEL = "gemini-3.1-flash-lite"
        const val PROOFREAD_MODEL = "gemini-3.6-flash"
        private const val THINKING_LEVEL_MINIMAL = "minimal"
        private const val GENERATE_ENDPOINT_BASE =
            "https://generativelanguage.googleapis.com/v1beta/models/"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        const val CLOUD_PAUSE_DELAY_MS: Long = 380L
        const val MAX_CONTINUATION_CONTEXT_CHARS: Int = 240
        const val MAX_PROOFREAD_CHARS: Int = 4_000

        private val sharedHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.SECONDS)
                .build()
        }

        private fun defaultMainPoster(): (() -> Unit) -> Unit = { block ->
            val looper = Looper.getMainLooper()
            if (looper != null) {
                Handler(looper).post(block)
            } else {
                block()
            }
        }

        internal fun buildGenerateContentUrl(model: String, apiKey: String): String =
            "$GENERATE_ENDPOINT_BASE$model:generateContent?key=" +
                URLEncoder.encode(apiKey.trim(), "UTF-8")

        internal fun buildContinuationRequestJson(context: String, language: Language): String {
            val langHint = if (language == Language.RU) {
                "Russian (use natural Russian with proper 'ё' where appropriate)"
            } else {
                "the exact language of the text (English or Estonian; if Estonian, include proper õ, ä, ö, ü, š, ž diacritics)"
            }
            val systemText = "You are a fast mobile keyboard next-word predictor. " +
                "Given the text before the cursor (which just ended with a space), predict 3 natural " +
                "1-word or short 2-word continuations in $langHint. " +
                "Return ONLY a JSON array of 3 strings, e.g. [\"word1\", \"word2\", \"word3\"]. " +
                "Never repeat the last word already typed, never include leading/trailing spaces, and never return standalone punctuation."

            val root = JSONObject()
                .put(
                    "systemInstruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", systemText)),
                    ),
                )
                .put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", context))),
                    ),
                )
                .put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.35)
                        .put("maxOutputTokens", 64)
                        .put("responseMimeType", "application/json")
                        .put(
                            "thinkingConfig",
                            JSONObject().put("thinkingLevel", THINKING_LEVEL_MINIMAL),
                        ),
                )
            return root.toString()
        }

        internal fun buildProofreadRequestJson(fullText: String, languageHint: Language): String {
            val langNote = if (languageHint == Language.RU) {
                "Primary keyboard layout: Russian (though text may contain English or Estonian)."
            } else {
                "Primary keyboard layout: Latin (text may be English, Estonian written without diacritics, or mixed)."
            }
            val systemText = "You are a precision keyboard proofreader. $langNote " +
                "Fix spelling typos, grammar agreement, missing commas/punctuation, unambiguous Russian 'ё', " +
                "and missing Estonian diacritics (õ, ä, ö, ü, š, ž) and proper noun capitalization (such as Tallinn places). " +
                "Strictly preserve the original language (NEVER translate), tone, line breaks, emojis, URLs, and meaning. " +
                "If the text is already correct, return it unchanged. " +
                "Output ONLY the corrected text itself with no quotes, markdown fences, or explanations."

            val root = JSONObject()
                .put(
                    "systemInstruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", systemText)),
                    ),
                )
                .put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", fullText))),
                    ),
                )
                .put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.1)
                        .put("maxOutputTokens", 2048)
                        .put(
                            "thinkingConfig",
                            JSONObject().put("thinkingLevel", THINKING_LEVEL_MINIMAL),
                        ),
                )
            return root.toString()
        }

        internal fun parseContinuationsResponse(rawJson: String, contextBeforeCursor: String): List<String> =
            runCatching {
                val candText = extractFirstCandidateText(rawJson)?.trim() ?: return emptyList()
                val stripped = stripCodeFences(candText)
                val startIdx = stripped.indexOf('[')
                val endIdx = stripped.lastIndexOf(']')
                if (startIdx < 0 || endIdx <= startIdx) return emptyList()

                val arr = JSONArray(stripped.substring(startIdx, endIdx + 1))
                val lastWord = contextBeforeCursor.trimEnd()
                    .takeLastWhile { it.isLetterOrDigit() || it == '\'' || it == '-' }
                val out = ArrayList<String>(3)
                val seen = HashSet<String>()
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i, "").trim()
                    if (item.isEmpty() || item.length > 28) continue
                    if (item.none { it.isLetter() }) continue
                    if (lastWord.isNotEmpty() && item.equals(lastWord, ignoreCase = true)) continue
                    if (seen.add(item.lowercase())) {
                        out.add(item)
                    }
                    if (out.size >= 3) break
                }
                out
            }.getOrDefault(emptyList())

        internal fun parseProofreadResponse(rawJson: String, originalText: String): String? =
            runCatching {
                var text = extractFirstCandidateText(rawJson) ?: return null
                text = stripCodeFences(text)
                if (!originalText.endsWith("\n") && !originalText.endsWith("\r")) {
                    text = text.trimEnd('\n', '\r')
                }
                if (originalText.endsWith(" ") && !text.endsWith(" ")) {
                    text += " "
                } else if (!originalText.endsWith(" ") && text.endsWith(" ")) {
                    text = text.trimEnd(' ')
                }
                text.takeIf { it.isNotBlank() }
            }.getOrNull()

        private fun extractFirstCandidateText(rawJson: String): String? {
            val root = JSONObject(rawJson)
            val candidates = root.optJSONArray("candidates") ?: return null
            if (candidates.length() == 0) return null
            val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: return null
            val parts = content.optJSONArray("parts") ?: return null
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                if (part.optBoolean("thought", false)) continue
                sb.append(part.optString("text", ""))
            }
            return sb.toString().takeIf { it.isNotEmpty() }
        }

        private fun stripCodeFences(raw: String): String {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("```")) return raw
            val firstNewline = trimmed.indexOf('\n')
            val lastFence = trimmed.lastIndexOf("```")
            return if (firstNewline in 3 until lastFence) {
                trimmed.substring(firstNewline + 1, lastFence).trim()
            } else {
                raw
            }
        }
    }
}
