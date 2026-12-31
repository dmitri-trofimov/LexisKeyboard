package dev.vibecoder.lexiskeyboard

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

enum class VoicePhase {
    IDLE,
    CONNECTING,
    LISTENING,
    FINISHING,
    ERROR,
}

enum class VoiceErrorKind {
    MIC_BUSY,
    MIC_UNAVAILABLE,
    AUTH,
    RATE_LIMIT,
    NETWORK,
}

data class VoiceUiState(
    val visible: Boolean = false,
    val phase: VoicePhase = VoicePhase.IDLE,
    val amplitude: Float = 0f,
    val errorKind: VoiceErrorKind? = null,
)

/**
 * Adaptive 40 ms frame speech-activity tracker (ported from Sky's LocalSpeechActivityDetector)
 * used for local silence auto-stop and smooth RMS amplitude visualization.
 */
internal class LocalVoiceActivityTracker {
    private var noiseFloor: Float = INITIAL_NOISE_FLOOR
    private var frameCount: Int = 0
    private var recentActiveMask: Int = 0
    var speechConfirmed: Boolean = false
        private set

    fun onFrame(rms: Float): Boolean {
        val clamped = rms.coerceIn(0f, 1f)
        frameCount++

        if (frameCount <= WARMUP_FRAMES) {
            val capped = clamped.coerceAtMost(MAX_WARMUP_NOISE_FLOOR)
            noiseFloor = if (frameCount == 1) {
                capped.coerceAtLeast(MIN_NOISE_FLOOR)
            } else {
                (noiseFloor + (capped - noiseFloor) * WARMUP_ALPHA)
                    .coerceIn(MIN_NOISE_FLOOR, MAX_NOISE_FLOOR)
            }
        }

        val threshold = maxOf(
            MIN_SPEECH_RMS,
            noiseFloor * NOISE_FLOOR_MULTIPLIER,
            noiseFloor + NOISE_FLOOR_MARGIN,
        )
        val isActive = clamped >= threshold

        if (!isActive) {
            val alpha = if (clamped < noiseFloor) NOISE_DOWN_ALPHA else NOISE_UP_ALPHA
            noiseFloor = (noiseFloor + (clamped - noiseFloor) * alpha)
                .coerceIn(MIN_NOISE_FLOOR, MAX_NOISE_FLOOR)
        }

        recentActiveMask = ((recentActiveMask shl 1) or (if (isActive) 1 else 0)) and ONSET_WINDOW_MASK
        val activeInWindow = Integer.bitCount(recentActiveMask)

        if (!speechConfirmed && activeInWindow >= ONSET_MIN_ACTIVE_FRAMES) {
            speechConfirmed = true
        }
        return isActive
    }

    companion object {
        private const val MIN_SPEECH_RMS = 0.06f
        private const val INITIAL_NOISE_FLOOR = 0.02f
        private const val MIN_NOISE_FLOOR = 0.005f
        private const val MAX_NOISE_FLOOR = 0.35f
        private const val MAX_WARMUP_NOISE_FLOOR = 0.055f
        private const val WARMUP_FRAMES = 3
        private const val WARMUP_ALPHA = 0.35f
        private const val NOISE_DOWN_ALPHA = 0.15f
        private const val NOISE_UP_ALPHA = 0.06f
        private const val NOISE_FLOOR_MULTIPLIER = 2.4f
        private const val NOISE_FLOOR_MARGIN = 0.035f

        // 6 x 40 ms = 240 ms window; >= 4 active frames (~160 ms) confirms speech
        private const val ONSET_WINDOW_FRAMES = 6
        private const val ONSET_WINDOW_MASK = (1 shl ONSET_WINDOW_FRAMES) - 1
        private const val ONSET_MIN_ACTIVE_FRAMES = 4
    }
}

/**
 * Streams 16 kHz mono PCM16 audio directly to Google's `gemini-transcribe-live-1` model over the
 * `v1beta` `BidiGenerateContent` WebSocket endpoint, buffering early audio during handshake so
 * opening words spoken immediately after the spacebar long-press are never clipped.
 */
class GeminiLiveTranscriber(
    context: Context,
    private val callbacks: Callbacks,
) {

    interface Callbacks {
        fun onPhaseChanged(phase: VoicePhase, errorKind: VoiceErrorKind? = null)
        fun onAmplitudeChanged(amplitude: Float)
        fun onInterimTranscript(text: String)
        fun onFinalTranscript(text: String)
        fun onSessionFinished()
    }

    sealed class ServerEvent {
        data object SetupComplete : ServerEvent()
        data class InterimTranscript(val text: String) : ServerEvent()
        data class FinalTranscript(val text: String) : ServerEvent()
        data object TurnComplete : ServerEvent()
        data class ErrorMessage(val message: String, val code: Int?) : ServerEvent()
    }

    private val appContext: Context = context.applicationContext
    private val audioManager: AudioManager? = appContext.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val httpClient: OkHttpClient = sharedHttpClient

    private val lock = Any()
    private var sessionToken: Long = 0L
    private var activeWebSocket: WebSocket? = null
    private var activeAudioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private var activeFocusRequest: AudioFocusRequest? = null

    private var setupComplete: Boolean = false
    private var capturingMic: Boolean = false
    private var drainingStop: Boolean = false
    private var hasUnfinalizedAudio: Boolean = false
    private val earlyAudioChunks = ArrayDeque<String>()

    private var startedAtElapsedMs: Long = 0L
    private var readyAtElapsedMs: Long = 0L
    private var lastActivityElapsedMs: Long = 0L
    private var hadAnySpeechOrTranscript: Boolean = false

    private var drainTimeoutRunnable: Runnable? = null
    private var watchdogRunnable: Runnable? = null

    fun start(
        apiKey: String,
        mode: VoiceTranscriptionMode,
        primaryLanguage: Language,
    ) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            callbacks.onPhaseChanged(VoicePhase.ERROR, VoiceErrorKind.AUTH)
            return
        }

        val token: Long
        synchronized(lock) {
            token = ++sessionToken
            teardownLocked()
            capturingMic = true
            setupComplete = false
            drainingStop = false
            hasUnfinalizedAudio = false
            earlyAudioChunks.clear()
            val now = SystemClock.elapsedRealtime()
            startedAtElapsedMs = now
            readyAtElapsedMs = 0L
            lastActivityElapsedMs = now
            hadAnySpeechOrTranscript = false
        }

        callbacks.onPhaseChanged(VoicePhase.CONNECTING)
        callbacks.onAmplitudeChanged(0f)

        val request = Request.Builder()
            .url(WS_ENDPOINT)
            .header("x-goog-api-key", trimmedKey)
            .build()

        val ws = httpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val sendSetup = synchronized(lock) { token == sessionToken }
                    if (sendSetup) {
                        webSocket.send(buildSetupJson(mode, primaryLanguage))
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleServerPayload(token, webSocket, text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    handleServerPayload(token, webSocket, bytes.utf8())
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    val errorKind = synchronized(lock) {
                        if (token != sessionToken) return@synchronized null
                        if (drainingStop) {
                            null
                        } else if (code != 1000) {
                            classifyError(httpCode = null, wsCode = code, message = reason)
                        } else {
                            null
                        }
                    }
                    runCatching { webSocket.close(code, null) }
                    if (errorKind != null) {
                        failSession(token, errorKind)
                    } else if (code == 1000) {
                        // Post on mainHandler so any queued FinalTranscript runs first in FIFO order
                        mainHandler.post { completeDrainOrStop(token) }
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    val wasDraining = synchronized(lock) {
                        if (token != sessionToken) return
                        drainingStop
                    }
                    if (wasDraining || code == 1000) {
                        mainHandler.post { completeDrainOrStop(token) }
                    } else {
                        failSession(token, classifyError(httpCode = null, wsCode = code, message = reason))
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val wasDraining = synchronized(lock) {
                        if (token != sessionToken) return
                        drainingStop
                    }
                    if (wasDraining) {
                        completeDrainOrStop(token)
                    } else {
                        failSession(
                            token,
                            classifyError(
                                httpCode = response?.code,
                                wsCode = null,
                                message = t.message,
                            ),
                        )
                    }
                }
            },
        )

        synchronized(lock) {
            if (token != sessionToken) {
                runCatching { ws.close(1000, "Superseded") }
                return
            }
            activeWebSocket = ws
        }

        startMicCaptureThread(token)
        scheduleWatchdog(token)
    }

    /**
     * Stops microphone capture immediately. When [flush] is true and unfinalized speech was streamed,
     * sends `audioStreamEnd: true` and briefly awaits the trailing `inputTranscription` before
     * invoking [Callbacks.onSessionFinished].
     */
    fun stop(flush: Boolean) {
        var wsToDrain: WebSocket? = null
        var tokenToDrain = 0L
        var immediateEndToken = -1L

        synchronized(lock) {
            if (activeWebSocket == null && activeAudioRecord == null && !drainingStop) {
                return
            }
            if (!flush) {
                sessionToken++
                teardownLocked()
                return
            }
            if (drainingStop) {
                return
            }

            capturingMic = false
            stopMicLocked()
            abandonAudioFocusLocked()
            cancelWatchdogLocked()

            val ws = activeWebSocket
            if (ws != null && setupComplete && hasUnfinalizedAudio) {
                drainingStop = true
                wsToDrain = ws
                tokenToDrain = sessionToken
            } else {
                immediateEndToken = ++sessionToken
                teardownLocked()
            }
        }

        if (immediateEndToken >= 0L) {
            mainHandler.post {
                if (isTokenCurrent(immediateEndToken)) {
                    callbacks.onAmplitudeChanged(0f)
                    callbacks.onSessionFinished()
                }
            }
            return
        }

        val ws = wsToDrain ?: return
        mainHandler.post {
            if (isTokenCurrent(tokenToDrain)) {
                callbacks.onAmplitudeChanged(0f)
                callbacks.onPhaseChanged(VoicePhase.FINISHING)
            }
        }
        val sent = runCatching { ws.send(buildAudioStreamEndJson()) }.getOrDefault(false)
        if (!sent) {
            completeDrainOrStop(tokenToDrain)
            return
        }

        val timeoutTask = Runnable { completeDrainOrStop(tokenToDrain) }
        synchronized(lock) {
            if (tokenToDrain == sessionToken && drainingStop) {
                drainTimeoutRunnable = timeoutTask
                mainHandler.postDelayed(timeoutTask, DRAIN_TIMEOUT_MS)
            }
        }
    }

    fun shutdown() {
        synchronized(lock) {
            sessionToken++
            teardownLocked()
        }
    }

    private fun handleServerPayload(token: Long, ws: WebSocket, rawJson: String) {
        val events = parseServerEvents(rawJson)
        if (events.isEmpty()) return

        for (event in events) {
            when (event) {
                ServerEvent.SetupComplete -> {
                    // Drain early chunks strictly before exposing setupComplete=true so live chunks cannot overtake them
                    var stillActive = false
                    while (true) {
                        val nextFrame = synchronized(lock) {
                            if (token != sessionToken) return
                            val frame = earlyAudioChunks.removeFirstOrNull()
                            if (frame == null) {
                                setupComplete = true
                                val now = SystemClock.elapsedRealtime()
                                readyAtElapsedMs = now
                                lastActivityElapsedMs = now
                                stillActive = !drainingStop
                            }
                            frame
                        } ?: break
                        if (!ws.send(nextFrame)) break
                    }
                    if (stillActive) {
                        mainHandler.post {
                            if (isTokenCurrent(token)) {
                                callbacks.onPhaseChanged(VoicePhase.LISTENING)
                            }
                        }
                    }
                }

                is ServerEvent.InterimTranscript -> {
                    synchronized(lock) {
                        if (token != sessionToken) return
                        hasUnfinalizedAudio = true
                        hadAnySpeechOrTranscript = true
                        lastActivityElapsedMs = SystemClock.elapsedRealtime()
                    }
                    mainHandler.post {
                        if (isTokenCurrent(token)) {
                            callbacks.onInterimTranscript(event.text)
                        }
                    }
                }

                is ServerEvent.FinalTranscript -> {
                    val finishDrainNow = synchronized(lock) {
                        if (token != sessionToken) return
                        hasUnfinalizedAudio = false
                        hadAnySpeechOrTranscript = true
                        lastActivityElapsedMs = SystemClock.elapsedRealtime()
                        drainingStop
                    }
                    mainHandler.post {
                        if (isTokenCurrent(token)) {
                            callbacks.onFinalTranscript(event.text)
                            if (finishDrainNow) {
                                completeDrainOrStop(token)
                            }
                        }
                    }
                }

                ServerEvent.TurnComplete -> {
                    val finishDrainNow = synchronized(lock) {
                        if (token != sessionToken) return
                        hasUnfinalizedAudio = false
                        drainingStop
                    }
                    if (finishDrainNow) {
                        mainHandler.post { completeDrainOrStop(token) }
                    }
                }

                is ServerEvent.ErrorMessage -> {
                    failSession(
                        token,
                        classifyError(
                            httpCode = event.code,
                            wsCode = null,
                            message = event.message,
                        ),
                    )
                }
            }
        }
    }

    private fun startMicCaptureThread(token: Long) {
        val worker = Thread(
            { runMicCaptureLoop(token) },
            "lexis-voice-mic",
        ).apply {
            isDaemon = true
            start()
        }
        synchronized(lock) {
            if (token == sessionToken && capturingMic) {
                captureThread = worker
            } else {
                worker.interrupt()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun runMicCaptureLoop(token: Long) {
        val minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufBytes <= 0) {
            failSession(token, VoiceErrorKind.MIC_UNAVAILABLE)
            return
        }

        val recordBufferBytes = maxOf(minBufBytes * 2, CHUNK_BYTES * 16)
        val audioRecord = try {
            createAudioRecordWithFallback(recordBufferBytes)
        } catch (_: SecurityException) {
            failSession(token, VoiceErrorKind.MIC_UNAVAILABLE)
            return
        }

        if (audioRecord == null) {
            failSession(token, VoiceErrorKind.MIC_UNAVAILABLE)
            return
        }

        synchronized(lock) {
            if (token != sessionToken || !capturingMic) {
                runCatching { audioRecord.release() }
                return
            }
            activeAudioRecord = audioRecord
            requestAudioFocusLocked(token)
        }

        try {
            if (!isCapturing(token)) return
            audioRecord.startRecording()
            val pcmBuffer = ByteArray(CHUNK_BYTES)
            val vad = LocalVoiceActivityTracker()
            var readChunks = 0
            var silencedSinceMs: Long? = null

            while (!Thread.currentThread().isInterrupted && isCapturing(token)) {
                val read = audioRecord.read(pcmBuffer, 0, pcmBuffer.size)
                if (read > 0) {
                    readChunks++
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                        readChunks % SILENCE_CHECK_EVERY_CHUNKS == 0
                    ) {
                        val isSilenced = runCatching {
                            audioRecord.activeRecordingConfiguration?.isClientSilenced == true
                        }.getOrDefault(false)
                        if (isSilenced) {
                            val now = SystemClock.elapsedRealtime()
                            val startSilenced = silencedSinceMs ?: now.also { silencedSinceMs = it }
                            if (now - startSilenced >= SILENCED_THRESHOLD_MS) {
                                failSession(token, VoiceErrorKind.MIC_BUSY)
                                return
                            }
                        } else {
                            silencedSinceMs = null
                        }
                    }

                    val nowElapsed = SystemClock.elapsedRealtime()
                    val rms = computeNormalizedMicRms(pcmBuffer, read)
                    val frameActive = vad.onFrame(rms)

                    mainHandler.post {
                        if (isCapturing(token)) {
                            callbacks.onAmplitudeChanged(rms)
                        }
                    }

                    val frameJson = buildAudioChunkJson(pcmBuffer, read)
                    var wsToSend: WebSocket? = null
                    synchronized(lock) {
                        if (token != sessionToken || !capturingMic) break
                        if (frameActive || vad.speechConfirmed) {
                            hasUnfinalizedAudio = true
                        }
                        if (frameActive && vad.speechConfirmed) {
                            hadAnySpeechOrTranscript = true
                            lastActivityElapsedMs = nowElapsed
                        }
                        if (setupComplete) {
                            wsToSend = activeWebSocket
                        } else {
                            while (earlyAudioChunks.size >= MAX_BUFFERED_CHUNKS) {
                                earlyAudioChunks.removeFirst()
                            }
                            earlyAudioChunks.addLast(frameJson)
                        }
                    }

                    if (wsToSend != null && !wsToSend!!.send(frameJson)) {
                        break
                    }
                } else if (read < 0) {
                    if (isCapturing(token)) {
                        failSession(token, VoiceErrorKind.MIC_UNAVAILABLE)
                    }
                    break
                }
            }
        } catch (_: InterruptedException) {
            // Stopped cleanly
        } catch (_: Exception) {
            if (isCapturing(token)) {
                failSession(token, VoiceErrorKind.MIC_UNAVAILABLE)
            }
        } finally {
            synchronized(lock) {
                if (activeAudioRecord === audioRecord) {
                    activeAudioRecord = null
                }
            }
            runCatching {
                if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
            }
            runCatching { audioRecord.release() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecordWithFallback(recordBufferBytes: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        for (source in sources) {
            val candidate = try {
                AudioRecord(
                    source,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    recordBufferBytes,
                )
            } catch (e: SecurityException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (candidate != null) {
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    return candidate
                }
                runCatching { candidate.release() }
            }
        }
        return null
    }

    private fun requestAudioFocusLocked(token: Long) {
        abandonAudioFocusLocked()
        val manager = audioManager ?: return
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { focusChange ->
                if (focusChange == AudioManager.AUDIOFOCUS_LOSS ||
                    focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                ) {
                    mainHandler.post {
                        if (isTokenCurrent(token)) {
                            stop(flush = true)
                        }
                    }
                }
            }
            .build()
        val res = runCatching { manager.requestAudioFocus(request) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
            res == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
        ) {
            activeFocusRequest = request
        }
    }

    private fun abandonAudioFocusLocked() {
        val req = activeFocusRequest ?: return
        activeFocusRequest = null
        runCatching { audioManager?.abandonAudioFocusRequest(req) }
    }

    private fun scheduleWatchdog(token: Long) {
        val task = object : Runnable {
            override fun run() {
                var setupTimedOut = false
                val shouldAutoStop = synchronized(lock) {
                    if (token != sessionToken || !capturingMic || drainingStop) {
                        return
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (!setupComplete) {
                        setupTimedOut = (now - startedAtElapsedMs) >= SETUP_TIMEOUT_MS
                        false
                    } else {
                        val sinceReady = now - readyAtElapsedMs
                        val sinceActivity = now - lastActivityElapsedMs
                        val silenceLimit = if (hadAnySpeechOrTranscript) {
                            POST_SPEECH_SILENCE_TIMEOUT_MS
                        } else {
                            INITIAL_SILENCE_TIMEOUT_MS
                        }
                        sinceReady >= MAX_SESSION_DURATION_MS || sinceActivity >= silenceLimit
                    }
                }
                if (setupTimedOut) {
                    failSession(token, VoiceErrorKind.NETWORK)
                } else if (shouldAutoStop) {
                    stop(flush = true)
                } else {
                    mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS)
                }
            }
        }
        synchronized(lock) {
            cancelWatchdogLocked()
            watchdogRunnable = task
            mainHandler.postDelayed(task, WATCHDOG_INTERVAL_MS)
        }
    }

    private fun completeDrainOrStop(token: Long) {
        val endToken = synchronized(lock) {
            if (token != sessionToken) return
            val next = ++sessionToken
            teardownLocked()
            next
        }
        mainHandler.post {
            if (isTokenCurrent(endToken)) {
                callbacks.onAmplitudeChanged(0f)
                callbacks.onSessionFinished()
            }
        }
    }

    private fun failSession(token: Long, kind: VoiceErrorKind) {
        val endToken = synchronized(lock) {
            if (token != sessionToken) return
            val next = ++sessionToken
            teardownLocked()
            next
        }
        mainHandler.post {
            if (isTokenCurrent(endToken)) {
                callbacks.onAmplitudeChanged(0f)
                callbacks.onPhaseChanged(VoicePhase.ERROR, kind)
            }
        }
    }

    private fun isTokenCurrent(token: Long): Boolean =
        synchronized(lock) { token == sessionToken }

    private fun isCapturing(token: Long): Boolean =
        synchronized(lock) { token == sessionToken && capturingMic }

    private fun teardownLocked() {
        capturingMic = false
        setupComplete = false
        drainingStop = false
        hasUnfinalizedAudio = false
        earlyAudioChunks.clear()
        cancelWatchdogLocked()
        drainTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        drainTimeoutRunnable = null
        stopMicLocked()
        abandonAudioFocusLocked()
        activeWebSocket?.let { ws ->
            runCatching { ws.close(1000, "Closed") }
        }
        activeWebSocket = null
    }

    private fun cancelWatchdogLocked() {
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        watchdogRunnable = null
    }

    private fun stopMicLocked() {
        captureThread?.interrupt()
        captureThread = null
        // Only stop() here to unblock read(); capture thread's finally owns release() safely
        activeAudioRecord?.let { rec ->
            runCatching {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            }
        }
        activeAudioRecord = null
    }

    companion object {
        const val TRANSCRIBE_LIVE_MODEL = "models/gemini-transcribe-live-1"
        private const val WS_ENDPOINT =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

        internal const val SAMPLE_RATE_HZ = 16_000
        // 40 ms of 16 kHz mono PCM16 = 640 samples * 2 bytes = 1280 bytes
        internal const val CHUNK_BYTES = 1_280
        // Buffer up to 2.0 s (50 x 40 ms) while WS + setupComplete completes
        internal const val MAX_BUFFERED_CHUNKS = 50

        private const val SETUP_TIMEOUT_MS = 10_000L
        private const val DRAIN_TIMEOUT_MS = 650L
        private const val WATCHDOG_INTERVAL_MS = 500L
        private const val INITIAL_SILENCE_TIMEOUT_MS = 10_000L
        private const val POST_SPEECH_SILENCE_TIMEOUT_MS = 8_000L
        private const val MAX_SESSION_DURATION_MS = 9L * 60_000L + 30_000L
        private const val SILENCED_THRESHOLD_MS = 1_000L
        private const val SILENCE_CHECK_EVERY_CHUNKS = 4

        private val sharedHttpClient: OkHttpClient by lazy {
            GeminiTextAssistant.sharedHttpClient.newBuilder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build()
        }

        internal fun buildSetupJson(
            mode: VoiceTranscriptionMode,
            primaryLanguage: Language,
        ): String {
            val languageCodes = JSONArray().apply {
                if (primaryLanguage == Language.RU) {
                    put("ru-RU")
                    put("en-US")
                } else {
                    put("en-US")
                    put("ru-RU")
                }
            }
            val transcriptionConfig = JSONObject()
                .put("mode", mode.wireValue)
                .put("languageCodes", languageCodes)
            val generationConfig = JSONObject()
                .put("responseModalities", JSONArray().put("TEXT"))
            val setup = JSONObject()
                .put("model", TRANSCRIBE_LIVE_MODEL)
                .put("generationConfig", generationConfig)
                .put("inputAudioTranscription", transcriptionConfig)
            return JSONObject().put("setup", setup).toString()
        }

        internal fun buildAudioChunkJson(pcmBytes: ByteArray, length: Int): String {
            val slice = if (length == pcmBytes.size) pcmBytes else pcmBytes.copyOf(length)
            val base64 = Base64.getEncoder().encodeToString(slice)
            val audio = JSONObject()
                .put("mimeType", "audio/pcm;rate=$SAMPLE_RATE_HZ")
                .put("data", base64)
            return JSONObject()
                .put("realtimeInput", JSONObject().put("audio", audio))
                .toString()
        }

        internal fun buildAudioStreamEndJson(): String =
            JSONObject()
                .put("realtimeInput", JSONObject().put("audioStreamEnd", true))
                .toString()

        internal fun parseServerEvents(rawJson: String): List<ServerEvent> {
            val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
            val out = mutableListOf<ServerEvent>()

            if (root.has("error")) {
                val errObj = root.optJSONObject("error")
                val msg = errObj?.optString("message").orEmpty().ifEmpty { "Server error" }
                val code = errObj?.takeIf { it.has("code") }?.optInt("code")
                out += ServerEvent.ErrorMessage(message = msg, code = code)
                return out
            }

            if (root.has("setupComplete") || root.has("setup_complete")) {
                out += ServerEvent.SetupComplete
            }

            val sc = root.optJSONObject("serverContent") ?: root.optJSONObject("server_content")
            if (sc != null) {
                val interimObj = sc.optJSONObject("interimInputTranscription")
                    ?: sc.optJSONObject("interim_input_transcription")
                if (interimObj != null && interimObj.has("text")) {
                    out += ServerEvent.InterimTranscript(interimObj.optString("text", ""))
                }
                val finalObj = sc.optJSONObject("inputTranscription")
                    ?: sc.optJSONObject("input_transcription")
                if (finalObj != null && finalObj.has("text")) {
                    val text = finalObj.optString("text", "")
                    if (finalObj.has("finished") && !finalObj.optBoolean("finished", true)) {
                        out += ServerEvent.InterimTranscript(text)
                    } else {
                        out += ServerEvent.FinalTranscript(text)
                    }
                }
                if (sc.optBoolean("turnComplete", false) || sc.optBoolean("turn_complete", false)) {
                    out += ServerEvent.TurnComplete
                }
            }
            return out
        }

        internal fun classifyError(
            httpCode: Int?,
            wsCode: Int?,
            message: String?,
        ): VoiceErrorKind {
            if (httpCode == 401 || httpCode == 403 || httpCode == 400) {
                return VoiceErrorKind.AUTH
            }
            if (httpCode == 429) {
                return VoiceErrorKind.RATE_LIMIT
            }
            val lower = message?.lowercase().orEmpty()
            if (lower.contains("api key") ||
                lower.contains("api_key") ||
                lower.contains("unauthenticated") ||
                lower.contains("permission_denied") ||
                lower.contains("invalid argument") ||
                wsCode == 1008
            ) {
                return VoiceErrorKind.AUTH
            }
            if (lower.contains("quota") ||
                lower.contains("rate") ||
                lower.contains("resource_exhausted") ||
                lower.contains("too many")
            ) {
                return VoiceErrorKind.RATE_LIMIT
            }
            return VoiceErrorKind.NETWORK
        }

        internal fun computeNormalizedMicRms(pcm16Le: ByteArray, length: Int): Float {
            val sampleCount = length / 2
            if (sampleCount <= 0) return 0f
            var sumSq = 0.0
            var i = 0
            while (i + 1 < length) {
                val lo = pcm16Le[i].toInt() and 0xFF
                val hi = pcm16Le[i + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort().toDouble()
                sumSq += sample * sample
                i += 2
            }
            val rms = sqrt(sumSq / sampleCount)
            return (rms / 6000.0).toFloat().coerceIn(0f, 1f)
        }
    }
}
