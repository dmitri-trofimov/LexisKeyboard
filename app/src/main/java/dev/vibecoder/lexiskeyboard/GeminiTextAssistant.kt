package dev.vibecoder.lexiskeyboard

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.IOException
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
    private class CallSlot {
        val lock = Any()
        var token: Long = 0L
        var activeCall: Call? = null

        fun cancel() {
            val toCancel: Call?
            synchronized(lock) {
                token++
                toCancel = activeCall
                activeCall = null
            }
            toCancel?.cancel()
        }
    }

    private val continuationSlot = CallSlot()
    private val proofreadSlot = CallSlot()

    fun cancelContinuations() = continuationSlot.cancel()

    fun cancelProofread() = proofreadSlot.cancel()

    fun cancelAll() {
        cancelContinuations()
        cancelProofread()
    }

    private fun enqueueGenerateContent(
        slot: CallSlot,
        model: String,
        apiKey: String,
        bodyJson: String,
        logLabel: String,
        onResponseBody: (String?) -> Unit,
        onFailureOnUi: (() -> Unit)? = null,
    ) {
        val token: Long
        val prevCall: Call?
        synchronized(slot.lock) {
            token = ++slot.token
            prevCall = slot.activeCall
            slot.activeCall = null
        }
        prevCall?.cancel()

        val request = Request.Builder()
            .url(buildGenerateContentUrl(model))
            .header("x-goog-api-key", apiKey)
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val call = httpClient.newCall(request)
        synchronized(slot.lock) {
            if (token != slot.token) {
                call.cancel()
                return
            }
            slot.activeCall = call
        }

        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    runCatching { Log.w(TAG, "$logLabel failed: ${e.message}") }
                    val notify = synchronized(slot.lock) {
                        if (slot.activeCall === call) {
                            slot.activeCall = null
                        }
                        token == slot.token && !call.isCanceled()
                    }
                    if (notify && onFailureOnUi != null) {
                        postToMain {
                            if (synchronized(slot.lock) { token == slot.token }) {
                                onFailureOnUi()
                            }
                        }
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val code = response.code
                    val rawBody = response.use { resp ->
                        if (!resp.isSuccessful) {
                            val err = resp.body?.string()?.take(300).orEmpty()
                            runCatching { Log.w(TAG, "$logLabel HTTP $code: $err") }
                            null
                        } else {
                            resp.body?.string()
                        }
                    }
                    val stillValid = synchronized(slot.lock) {
                        if (slot.activeCall === call) {
                            slot.activeCall = null
                        }
                        token == slot.token
                    }
                    if (!stillValid) return

                    postToMain {
                        if (synchronized(slot.lock) { token == slot.token }) {
                            onResponseBody(rawBody)
                        }
                    }
                }
            },
        )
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

        enqueueGenerateContent(
            slot = continuationSlot,
            model = CONTINUATION_MODEL,
            apiKey = trimmedKey,
            bodyJson = buildContinuationRequestJson(cleanContext, language),
            logLabel = "Cloud continuation",
            onResponseBody = { rawBody ->
                if (!rawBody.isNullOrBlank()) {
                    val parsed = parseContinuationsResponse(rawBody, cleanContext)
                    if (parsed.isNotEmpty()) onResult(parsed)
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

        enqueueGenerateContent(
            slot = proofreadSlot,
            model = PROOFREAD_MODEL,
            apiKey = trimmedKey,
            bodyJson = buildProofreadRequestJson(fullText, languageHint),
            logLabel = "AI proofread",
            onResponseBody = { rawBody ->
                val corrected = rawBody?.let { parseProofreadResponse(it, fullText) }
                if (!corrected.isNullOrEmpty()) onSuccess(corrected) else onError()
            },
            onFailureOnUi = onError,
        )
    }

    /**
     * Translates [text] into [target] (`Eesti`, `English`, or `Русский`) using the shared
     * `proofreadSlot` so proofread and translate calls are mutually exclusive and cancel cleanly.
     */
    fun translateText(
        apiKey: String,
        text: String,
        target: AiTranslateTarget,
        onSuccess: (String) -> Unit,
        onError: () -> Unit,
    ) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty() || text.isBlank() || text.length > MAX_PROOFREAD_CHARS) {
            postToMain(onError)
            return
        }

        enqueueGenerateContent(
            slot = proofreadSlot,
            model = PROOFREAD_MODEL,
            apiKey = trimmedKey,
            bodyJson = buildTranslateRequestJson(text, target),
            logLabel = "AI translate (${target.name})",
            onResponseBody = { rawBody ->
                val translated = rawBody?.let { parseProofreadResponse(it, text) }
                if (!translated.isNullOrEmpty()) onSuccess(translated) else onError()
            },
            onFailureOnUi = onError,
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

        internal val sharedHttpClient: OkHttpClient by lazy {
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

        internal fun buildGenerateContentUrl(model: String): String =
            "$GENERATE_ENDPOINT_BASE$model:generateContent"

        private fun buildGenerateRequestJson(
            systemText: String,
            userText: String,
            temperature: Double,
            maxOutputTokens: Int,
            responseMimeType: String? = null,
        ): String {
            val genConfig = JSONObject()
                .put("temperature", temperature)
                .put("maxOutputTokens", maxOutputTokens)
                .put("thinkingConfig", JSONObject().put("thinkingLevel", THINKING_LEVEL_MINIMAL))
            if (responseMimeType != null) {
                genConfig.put("responseMimeType", responseMimeType)
            }
            return JSONObject()
                .put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemText))),
                )
                .put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", userText))),
                    ),
                )
                .put("generationConfig", genConfig)
                .toString()
        }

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
            return buildGenerateRequestJson(
                systemText = systemText,
                userText = context,
                temperature = 0.35,
                maxOutputTokens = 64,
                responseMimeType = "application/json",
            )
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
            return buildGenerateRequestJson(
                systemText = systemText,
                userText = fullText,
                temperature = 0.1,
                maxOutputTokens = 4096,
            )
        }

        internal fun buildTranslateRequestJson(text: String, target: AiTranslateTarget): String {
            val targetRules = when (target) {
                AiTranslateTarget.ET ->
                    "natural, idiomatic Estonian with proper diacritics (õ, ä, ö, ü, š, ž), natural case inflection, and proper noun capitalization"
                AiTranslateTarget.EN ->
                    "natural, idiomatic English"
                AiTranslateTarget.RU ->
                    "natural, idiomatic Russian with proper 'ё' where unambiguous"
            }
            val systemText = "You are a precision keyboard translator. " +
                "Translate the user's text into $targetRules. " +
                "Strictly preserve tone and formality/register (e.g. casual vs polite), line breaks, emojis, numbers, URLs, @mentions, and formatting. " +
                "If the text is already partially or fully in ${target.promptLanguageName}, polish typos and diacritics and translate any remaining foreign parts so the entire output is clean natural ${target.promptLanguageName}. " +
                "Output ONLY the translated text itself with no quotes, markdown fences, or explanations."
            return buildGenerateRequestJson(
                systemText = systemText,
                userText = text,
                temperature = 0.15,
                maxOutputTokens = 4096,
            )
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
                if (originalText.isBlank()) return null
                var text = extractFirstCandidateText(rawJson, requireStopFinish = true) ?: return null
                text = stripCodeFences(text)
                val leadingWs = originalText.takeWhile { it == ' ' || it == '\t' || it == '\n' || it == '\r' }
                val trailingWs = originalText.takeLastWhile { it == ' ' || it == '\t' || it == '\n' || it == '\r' }
                val core = text.trim { it == ' ' || it == '\t' || it == '\n' || it == '\r' }
                if (core.isBlank()) return null
                leadingWs + core + trailingWs
            }.getOrNull()

        private fun extractFirstCandidateText(
            rawJson: String,
            requireStopFinish: Boolean = false,
        ): String? {
            val root = JSONObject(rawJson)
            val candidates = root.optJSONArray("candidates") ?: return null
            if (candidates.length() == 0) return null
            val first = candidates.optJSONObject(0) ?: return null
            if (requireStopFinish) {
                val finishReason = first.optString("finishReason", "")
                if (finishReason.isNotEmpty() && finishReason != "STOP") return null
            }
            val content = first.optJSONObject("content") ?: return null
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
