package dev.vibecoder.lexiskeyboard

import android.content.Context
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.tanh

/**
 * Pure-Kotlin on-device `INT8` Weight-Tied GRU Language Model (`MLM1` binary format).
 *
 * Advances one recurrent GRU step on each committed word (`~0.5 ms`) and caches the projected
 * context vector `c_t` (`embedDim = 160`) + partition `logZ` so re-ranking any candidate word
 * during typing requires only a single 160-dim dot product (`~5 microseconds`).
 */
class QuantizedMiniLm(rawBuffer: ByteBuffer) {

    private val buf: ByteBuffer = rawBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)

    val vocabSize: Int
    val totalEmbedRows: Int
    val embedDim: Int
    val hiddenDim: Int
    val evalVocabSize: Int
    val bosId: Int
    val unkId: Int

    private val embScalePos: Int
    private val embWeightsPos: Int

    // Hot recurrent weights copied into contiguous primitive arrays for JIT SIMD loop speed (~450 KB)
    private val wIhScale: FloatArray
    private val wIhWeights: ByteArray
    private val bIh: FloatArray
    private val wHhScale: FloatArray
    private val wHhWeights: ByteArray
    private val bHh: FloatArray
    private val wProjScale: FloatArray
    private val wProjWeights: ByteArray
    private val bProj: FloatArray
    private val bOut: FloatArray

    class SessionState(hiddenDim: Int, embedDim: Int) {
        val hidden = FloatArray(hiddenDim)
        val contextProj = FloatArray(embedDim)
        var cachedLogZ: Float = 0f
        var stepCount: Int = 0
        val topWordIds = IntArray(TOP_PREDICTIONS_CAP) { -1 }
        val topLogProbs = FloatArray(TOP_PREDICTIONS_CAP) { -20f }
        var topCount: Int = 0

        // Scratch buffers to avoid per-step allocations
        internal val xBuf = FloatArray(embedDim)
        internal val giBuf = FloatArray(hiddenDim * 3)
        internal val ghBuf = FloatArray(hiddenDim * 3)
    }

    init {
        val magic = buf.getInt(0)
        require(magic == MAGIC_MLM1) { "Invalid MLM1 magic: 0x${Integer.toHexString(magic)}" }
        val version = buf.getInt(4)
        require(version == 1) { "Unsupported MLM1 version: $version" }

        vocabSize = buf.getInt(8)
        totalEmbedRows = buf.getInt(12)
        embedDim = buf.getInt(16)
        hiddenDim = buf.getInt(20)
        evalVocabSize = buf.getInt(24)
        bosId = vocabSize
        unkId = vocabSize + 1

        var pos = 32
        embScalePos = pos
        pos += BinaryLexicon.align4(totalEmbedRows * 4)

        embWeightsPos = pos
        pos += BinaryLexicon.align4(totalEmbedRows * embedDim)

        val gates = hiddenDim * 3
        wIhScale = readFloatArray(pos, gates)
        pos += BinaryLexicon.align4(gates * 4)

        wIhWeights = readByteArray(pos, gates * embedDim)
        pos += BinaryLexicon.align4(gates * embedDim)

        bIh = readFloatArray(pos, gates)
        pos += BinaryLexicon.align4(gates * 4)

        wHhScale = readFloatArray(pos, gates)
        pos += BinaryLexicon.align4(gates * 4)

        wHhWeights = readByteArray(pos, gates * hiddenDim)
        pos += BinaryLexicon.align4(gates * hiddenDim)

        bHh = readFloatArray(pos, gates)
        pos += BinaryLexicon.align4(gates * 4)

        wProjScale = readFloatArray(pos, embedDim)
        pos += BinaryLexicon.align4(embedDim * 4)

        wProjWeights = readByteArray(pos, embedDim * hiddenDim)
        pos += BinaryLexicon.align4(embedDim * hiddenDim)

        bProj = readFloatArray(pos, embedDim)
        pos += BinaryLexicon.align4(embedDim * 4)

        bOut = readFloatArray(pos, vocabSize)
    }

    fun newSessionState(): SessionState = SessionState(hiddenDim, embedDim).also {
        resetToBos(it, computeTopPredictions = false)
    }

    fun resetToBos(state: SessionState, computeTopPredictions: Boolean) {
        state.hidden.fill(0f)
        state.stepCount = 0
        state.topCount = 0
        stepToken(state, bosId, computeTopPredictions)
    }

    fun setContextWords(state: SessionState, wordIds: IntArray, count: Int, computeTopPredictions: Boolean) {
        state.hidden.fill(0f)
        state.stepCount = 0
        state.topCount = 0
        val hasWords = count > 0
        stepToken(state, bosId, computeTopPredictions = !hasWords && computeTopPredictions)
        for (i in 0 until count) {
            val wid = wordIds[i]
            val tok = if (wid in 0 until vocabSize) wid else unkId
            stepToken(state, tok, computeTopPredictions = (i == count - 1) && computeTopPredictions)
        }
    }

    fun advanceWord(state: SessionState, wordId: Int, computeTopPredictions: Boolean) {
        val tok = if (wordId in 0 until vocabSize) wordId else unkId
        stepToken(state, tok, computeTopPredictions)
    }

    /**
     * Returns contextual log-probability `log P(wordId | context)` in ~5 microseconds using
     * the cached projected context vector `c_t` and `logZ`.
     */
    fun scoreWord(state: SessionState, wordId: Int): Float {
        if (wordId !in 0 until vocabSize) return UNKNOWN_WORD_LOG_PROB
        val scale = buf.getFloat(embScalePos + wordId * 4)
        val rowBase = embWeightsPos + wordId * embedDim
        val c = state.contextProj
        var dot = 0f
        for (d in 0 until embedDim) {
            dot += buf.get(rowBase + d).toInt() * c[d]
        }
        val logit = dot * scale + bOut[wordId]
        return (logit - state.cachedLogZ).coerceIn(-18f, -0.01f)
    }

    private fun stepToken(state: SessionState, tokenIndex: Int, computeTopPredictions: Boolean) {
        val safeTok = if (tokenIndex in 0 until totalEmbedRows) tokenIndex else unkId
        val x = state.xBuf
        val xScale = buf.getFloat(embScalePos + safeTok * 4)
        val xBase = embWeightsPos + safeTok * embedDim
        for (d in 0 until embedDim) {
            x[d] = buf.get(xBase + d).toInt() * xScale
        }

        val H = hiddenDim
        val D = embedDim
        val gates = H * 3
        val gi = state.giBuf
        val gh = state.ghBuf
        val h = state.hidden

        // gi = W_ih * x + b_ih
        var wOff = 0
        for (g in 0 until gates) {
            var sum = 0f
            for (d in 0 until D) {
                sum += wIhWeights[wOff + d].toInt() * x[d]
            }
            gi[g] = sum * wIhScale[g] + bIh[g]
            wOff += D
        }

        // gh = W_hh * h + b_hh
        wOff = 0
        for (g in 0 until gates) {
            var sum = 0f
            for (k in 0 until H) {
                sum += wHhWeights[wOff + k].toInt() * h[k]
            }
            gh[g] = sum * wHhScale[g] + bHh[g]
            wOff += H
        }

        // PyTorch GRU gate order: r (0..H-1), z (H..2H-1), n (2H..3H-1)
        val zOff = H
        val nOff = H * 2
        for (i in 0 until H) {
            val r = sigmoid(gi[i] + gh[i])
            val z = sigmoid(gi[zOff + i] + gh[zOff + i])
            val n = fastTanh(gi[nOff + i] + r * gh[nOff + i])
            h[i] = (1f - z) * n + z * h[i]
        }

        // c_t = W_proj * h + b_proj
        val c = state.contextProj
        wOff = 0
        for (d in 0 until D) {
            var sum = 0f
            for (k in 0 until H) {
                sum += wProjWeights[wOff + k].toInt() * h[k]
            }
            c[d] = sum * wProjScale[d] + bProj[d]
            wOff += H
        }

        state.stepCount++
        if (computeTopPredictions) {
            evaluateTopPredictionsAndPartition(state)
        } else {
            estimatePartitionFast(state)
        }
    }

    private fun estimatePartitionFast(state: SessionState) {
        // Fast partition over top-512 words when full top-8k sweep is not needed
        val n = min(512, evalVocabSize)
        val c = state.contextProj
        val D = embedDim
        var maxLogit = -1e9f
        val sampleLogits = FloatArray(n)
        for (w in 0 until n) {
            val scale = buf.getFloat(embScalePos + w * 4)
            val base = embWeightsPos + w * D
            var dot = 0f
            for (d in 0 until D) {
                dot += buf.get(base + d).toInt() * c[d]
            }
            val l = dot * scale + bOut[w]
            sampleLogits[w] = l
            if (l > maxLogit) maxLogit = l
        }
        var sumExp = 0.0
        for (w in 0 until n) {
            sumExp += exp((sampleLogits[w] - maxLogit).toDouble())
        }
        // Account slightly for tail mass outside top-512
        state.cachedLogZ = (maxLogit + ln(sumExp * 1.18)).toFloat()
    }

    private fun evaluateTopPredictionsAndPartition(state: SessionState) {
        val V = min(evalVocabSize, vocabSize)
        val D = embedDim
        val c = state.contextProj

        val topIds = state.topWordIds
        val topScores = state.topLogProbs
        var count = 0
        var minTop = -1e9f

        var maxLogit = -1e9f
        val logits = FloatArray(V)

        for (w in 0 until V) {
            val scale = buf.getFloat(embScalePos + w * 4)
            val base = embWeightsPos + w * D
            var dot = 0f
            for (d in 0 until D) {
                dot += buf.get(base + d).toInt() * c[d]
            }
            val logit = dot * scale + bOut[w]
            logits[w] = logit
            if (logit > maxLogit) maxLogit = logit

            if (count < TOP_PREDICTIONS_CAP || logit > minTop) {
                var pos = if (count < TOP_PREDICTIONS_CAP) count++ else TOP_PREDICTIONS_CAP - 1
                while (pos > 0 && topScores[pos - 1] < logit) {
                    topIds[pos] = topIds[pos - 1]
                    topScores[pos] = topScores[pos - 1]
                    pos--
                }
                topIds[pos] = w
                topScores[pos] = logit
                if (count >= TOP_PREDICTIONS_CAP) {
                    minTop = topScores[TOP_PREDICTIONS_CAP - 1]
                }
            }
        }

        var sumExp = 0.0
        for (w in 0 until V) {
            sumExp += exp((logits[w] - maxLogit).toDouble())
        }
        val logZ = (maxLogit + ln(sumExp * 1.05)).toFloat()
        state.cachedLogZ = logZ
        state.topCount = count
        for (i in 0 until count) {
            topScores[i] = (topScores[i] - logZ).coerceIn(-18f, -0.01f)
        }
    }

    private fun readFloatArray(offset: Int, count: Int): FloatArray {
        val out = FloatArray(count)
        for (i in 0 until count) {
            out[i] = buf.getFloat(offset + i * 4)
        }
        return out
    }

    private fun readByteArray(offset: Int, count: Int): ByteArray {
        val out = ByteArray(count)
        val dup = buf.duplicate()
        dup.position(offset)
        dup.get(out, 0, count)
        return out
    }

    companion object {
        const val MAGIC_MLM1: Int = 0x314D4C4D
        const val TOP_PREDICTIONS_CAP: Int = 16
        private const val UNKNOWN_WORD_LOG_PROB: Float = -12.5f

        private fun sigmoid(x: Float): Float {
            val clamped = x.coerceIn(-18f, 18f)
            return (1.0f / (1.0f + exp(-clamped)))
        }

        private fun fastTanh(x: Float): Float =
            tanh(x.coerceIn(-12f, 12f))

        fun loadFromAssets(context: Context, assetName: String): QuantizedMiniLm? = runCatching {
            context.assets.openFd(assetName).use { afd ->
                FileInputStream(afd.fileDescriptor).channel.use { ch ->
                    val mapped = ch.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
                    QuantizedMiniLm(mapped)
                }
            }
        }.recoverCatching {
            val bytes = context.assets.open(assetName).use { it.readBytes() }
            QuantizedMiniLm(ByteBuffer.wrap(bytes))
        }.getOrNull()
    }
}
