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
 * Pure-Kotlin on-device `INT8` Weight-Tied GRU Language Model (`MLM1` v1 & v2 binary format).
 *
 * In `v2` (Hybrid Whole-Word + Unigram-Viterbi Subword mode), the vocabulary (`V = 32,768`) combines:
 * - `0 until wholeWordCount` (`24,576`): whole frequent words scored in a single 160-dim dot product (`~5 µs`)
 * - `wholeWordCount until vocabSize` (`8,192`): morphological prefixes, stems, continuation roots,
 *   inflectional endings, and an explicit End-Of-Word boundary token (`##$`), eliminating `<UNK>` on rare
 *   words and ranking Russian / Estonian / English grammatical case & verb endings in context.
 */
class QuantizedMiniLm(rawBuffer: ByteBuffer) {

    private data class SubPiece(
        val tokenId: Int,
        val score: Float,
    )

    private val buf: ByteBuffer = rawBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)

    val version: Int
    val vocabSize: Int
    val totalEmbedRows: Int
    val embedDim: Int
    val hiddenDim: Int
    val evalVocabSize: Int
    val subwordCount: Int
    val initSubwordCount: Int
    val wholeWordCount: Int
    val contSubStartId: Int
    val eowTokenId: Int
    val hasSubwords: Boolean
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

    private val initSubMap: HashMap<String, SubPiece>
    private val contSubMap: HashMap<String, SubPiece>

    class SessionState(val hiddenDim: Int, val embedDim: Int) {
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
        internal val subHiddenScratch = FloatArray(hiddenDim)
        internal val subProjScratch = FloatArray(embedDim)

        // Small direct-mapped stem-state cache so sibling inflections ('кукарек' + '##ать'/'##аешь'/'##ает')
        // reuse the GRU stem transition within the same context step.
        internal var cacheOwnerStep: Int = -1
        internal val stemCacheKeys = LongArray(STEM_CACHE_SLOTS) { Long.MIN_VALUE }
        internal val stemCacheHidden = Array(STEM_CACHE_SLOTS) { FloatArray(hiddenDim) }
        internal val stemCacheProj = Array(STEM_CACHE_SLOTS) { FloatArray(embedDim) }
        internal val stemCacheLogZ = FloatArray(STEM_CACHE_SLOTS)
        internal val stemCachePrefixLogP = FloatArray(STEM_CACHE_SLOTS)
    }

    init {
        val magic = buf.getInt(0)
        require(magic == MAGIC_MLM1) { "Invalid MLM1 magic: 0x${Integer.toHexString(magic)}" }
        version = buf.getInt(4)
        require(version == 1 || version == 2) { "Unsupported MLM1 version: $version" }

        vocabSize = buf.getInt(8)
        totalEmbedRows = buf.getInt(12)
        embedDim = buf.getInt(16)
        hiddenDim = buf.getInt(20)
        evalVocabSize = buf.getInt(24)
        val subMeta = if (version >= 2) buf.getInt(28) else 0
        subwordCount = subMeta and 0xFFFF
        initSubwordCount = (subMeta ushr 16) and 0xFFFF
        wholeWordCount = (vocabSize - subwordCount).coerceAtLeast(0)
        contSubStartId = wholeWordCount + initSubwordCount
        eowTokenId = contSubStartId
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
        pos += BinaryLexicon.align4(vocabSize * 4)

        if (version >= 2 && subwordCount > 0 && pos + subwordCount * 8 + 8 <= buf.limit()) {
            val subScores = readFloatArray(pos, subwordCount)
            pos += BinaryLexicon.align4(subwordCount * 4)
            val subOffsets = IntArray(subwordCount + 1)
            for (i in 0..subwordCount) {
                subOffsets[i] = buf.getInt(pos + i * 4)
            }
            pos += (subwordCount + 1) * 4
            val poolLen = buf.getInt(pos)
            pos += 4
            val poolBytes = readByteArray(pos, poolLen)

            val iMap = HashMap<String, SubPiece>(initSubwordCount * 2)
            val cMap = HashMap<String, SubPiece>((subwordCount - initSubwordCount) * 2)
            for (idx in 0 until subwordCount) {
                val s = subOffsets[idx]
                val e = subOffsets[idx + 1]
                val str = String(poolBytes, s, (e - s).coerceAtLeast(0), Charsets.UTF_8)
                if (idx < initSubwordCount) {
                    if (!str.startsWith("~i")) {
                        iMap[str] = SubPiece(wholeWordCount + idx, subScores[idx])
                    }
                } else if (idx > initSubwordCount) {
                    if (str.startsWith("##") && !str.startsWith("##~c")) {
                        cMap[str.substring(2)] = SubPiece(wholeWordCount + idx, subScores[idx])
                    }
                }
            }
            initSubMap = iMap
            contSubMap = cMap
            hasSubwords = iMap.isNotEmpty() && cMap.isNotEmpty()
        } else {
            initSubMap = HashMap()
            contSubMap = HashMap()
            hasSubwords = false
        }
    }

    fun newSessionState(): SessionState = SessionState(hiddenDim, embedDim).also {
        resetToBos(it, computeTopPredictions = false)
    }

    fun resetToBos(state: SessionState, computeTopPredictions: Boolean) {
        state.hidden.fill(0f)
        state.stepCount = 0
        state.topCount = 0
        state.cacheOwnerStep = -1
        stepToken(state, bosId, computeTopPredictions)
    }

    fun setContextWords(state: SessionState, wordIds: IntArray, count: Int, computeTopPredictions: Boolean) {
        state.hidden.fill(0f)
        state.stepCount = 0
        state.topCount = 0
        state.cacheOwnerStep = -1
        val hasWords = count > 0
        stepToken(state, bosId, computeTopPredictions = !hasWords && computeTopPredictions)
        for (i in 0 until count) {
            val wid = wordIds[i]
            val tok = if (wid in 0 until wholeWordCount) wid else unkId
            stepToken(state, tok, computeTopPredictions = (i == count - 1) && computeTopPredictions)
        }
    }

    /**
     * Synchronizes sentence context from actual surface words, decomposing any OOV word outside
     * `0 until wholeWordCount` into its Unigram-Viterbi subword chain + `##$` boundary so the GRU
     * retains exact morphological context instead of collapsing to `<UNK>`.
     */
    fun setContextSurfaceWords(
        state: SessionState,
        words: List<String>,
        lex: BinaryLexicon,
        computeTopPredictions: Boolean,
    ) {
        state.hidden.fill(0f)
        state.stepCount = 0
        state.topCount = 0
        state.cacheOwnerStep = -1
        val hasWords = words.isNotEmpty()
        stepToken(state, bosId, computeTopPredictions = !hasWords && computeTopPredictions)
        for (i in words.indices) {
            val isLastWord = i == words.lastIndex
            val w = words[i]
            val wid = lex.findWordId(w)
            if (wid in 0 until wholeWordCount) {
                stepToken(state, wid, computeTopPredictions = isLastWord && computeTopPredictions)
            } else if (hasSubwords) {
                val seq = segmentToSubwordsWithEow(w)
                for (j in seq.indices) {
                    val isFinalStep = isLastWord && (j == seq.lastIndex)
                    stepToken(state, seq[j], computeTopPredictions = isFinalStep && computeTopPredictions)
                }
            } else {
                stepToken(state, unkId, computeTopPredictions = isLastWord && computeTopPredictions)
            }
        }
    }

    fun advanceWord(state: SessionState, wordId: Int, computeTopPredictions: Boolean) {
        state.cacheOwnerStep = -1
        val tok = if (wordId in 0 until wholeWordCount) wordId else unkId
        stepToken(state, tok, computeTopPredictions)
    }

    /**
     * Returns contextual log-probability `log P(wordId | context)` for a whole-word token in ~5 µs.
     */
    fun scoreWord(state: SessionState, wordId: Int): Float {
        if (wordId !in 0 until wholeWordCount) return UNKNOWN_WORD_LOG_PROB
        return scoreSingleTokenFromProj(state.contextProj, state.cachedLogZ, wordId)
    }

    /**
     * Scores any candidate word in context:
     * - Fast 1-dot-product path (`~5 µs`) if [wordId] is in `0 until wholeWordCount`.
     * - Subword chain path (`stem + ending + ##$`, with per-step stem state caching) for rare Tier-1,
     *   Tier-2 DAWG, and productive compound words so case & verb endings rank grammatically.
     */
    fun scoreWordOrSubwords(state: SessionState, wordId: Int, surfaceWord: String): Float {
        if (wordId in 0 until wholeWordCount) {
            return scoreWord(state, wordId)
        }
        if (!hasSubwords || surfaceWord.isEmpty()) {
            return UNKNOWN_WORD_LOG_PROB
        }
        val seq = segmentToSubwordsWithEow(surfaceWord)
        if (seq.isEmpty()) return UNKNOWN_WORD_LOG_PROB

        if (state.cacheOwnerStep != state.stepCount) {
            state.cacheOwnerStep = state.stepCount
            state.stemCacheKeys.fill(Long.MIN_VALUE)
        }

        // Single-piece + EOW (`[stem, ##$]`) or multi-piece (`[pref, ##stem, ##ending, ##$]`)
        val stemLen = seq.size - 2 // prefix before `[lastPiece, ##$]`, or 0 when `seq.size == 2`
        var startIdx = 0
        var totalLp = 0f
        val hCur = state.subHiddenScratch
        val cCur = state.subProjScratch
        var curLogZ: Float

        if (stemLen >= 1) {
            var prefixHash = 1469598103934665603L
            for (i in 0 until stemLen) {
                prefixHash = (prefixHash xor seq[i].toLong()) * 1099511628211L
            }
            val slot = (prefixHash.toInt() and 0x7FFFFFFF) % STEM_CACHE_SLOTS
            if (state.stemCacheKeys[slot] == prefixHash) {
                System.arraycopy(state.stemCacheHidden[slot], 0, hCur, 0, hiddenDim)
                System.arraycopy(state.stemCacheProj[slot], 0, cCur, 0, embedDim)
                curLogZ = state.stemCacheLogZ[slot]
                totalLp = state.stemCachePrefixLogP[slot]
                startIdx = stemLen
            } else {
                System.arraycopy(state.hidden, 0, hCur, 0, hiddenDim)
                System.arraycopy(state.contextProj, 0, cCur, 0, embedDim)
                curLogZ = state.cachedLogZ
                for (i in 0 until stemLen) {
                    val sid = seq[i]
                    totalLp += scoreSingleTokenFromProj(cCur, curLogZ, sid)
                    stepScratchGru(hCur, cCur, sid, state)
                    curLogZ = estimateContinuationPartitionFast(cCur)
                }
                state.stemCacheKeys[slot] = prefixHash
                System.arraycopy(hCur, 0, state.stemCacheHidden[slot], 0, hiddenDim)
                System.arraycopy(cCur, 0, state.stemCacheProj[slot], 0, embedDim)
                state.stemCacheLogZ[slot] = curLogZ
                state.stemCachePrefixLogP[slot] = totalLp
                startIdx = stemLen
            }
        } else {
            System.arraycopy(state.hidden, 0, hCur, 0, hiddenDim)
            System.arraycopy(state.contextProj, 0, cCur, 0, embedDim)
            curLogZ = state.cachedLogZ
        }

        for (i in startIdx until seq.size) {
            val sid = seq[i]
            totalLp += scoreSingleTokenFromProj(cCur, curLogZ, sid)
            if (i + 1 < seq.size) {
                stepScratchGru(hCur, cCur, sid, state)
                curLogZ = estimateContinuationPartitionFast(cCur)
            }
        }

        // Mild subword-depth smoothing when a compound splits into 3+ pieces before EOW so long
        // compounds ('гидро' + '##насос' + '##ом' + '##$') stay calibrated against 2-piece stems
        val morphPieces = (seq.size - 1).coerceAtLeast(1)
        val normalized = if (morphPieces <= 2) {
            totalLp
        } else {
            val endingAndEowLp = totalLp - (totalLp * ((morphPieces - 2f) / (morphPieces + 1.5f)))
            endingAndEowLp
        }
        return normalized.coerceIn(-17.5f, -0.05f)
    }

    /**
     * Bit-exact Unigram-Viterbi subword segmentation matching `SubwordSegmenter.segment_with_eow` in Python.
     */
    fun segmentToSubwordsWithEow(word: String): IntArray {
        if (!hasSubwords) return IntArray(0)
        val low = word.lowercase().replace('’', '\'')
        val L = low.length
        if (L == 0) return intArrayOf(eowTokenId)

        val dp = FloatArray(L + 1) { -1e9f }
        val backPos = IntArray(L + 1) { -1 }
        val backTok = IntArray(L + 1) { -1 }
        dp[0] = 0f

        for (i in 0 until L) {
            val baseSc = dp[i]
            if (baseSc <= -1e8f) continue
            val map = if (i == 0) initSubMap else contSubMap
            val lim = min(L, i + MAX_SUBWORD_PIECE_LEN)
            for (j in (i + 1)..lim) {
                val hit = map[low.substring(i, j)]
                if (hit != null) {
                    val candSc = baseSc + hit.score
                    if (candSc > dp[j]) {
                        dp[j] = candSc
                        backPos[j] = i
                        backTok[j] = hit.tokenId
                    }
                }
            }
        }

        if (backTok[L] < 0) return intArrayOf(eowTokenId)

        var pieceCount = 0
        var cur = L
        while (cur > 0) {
            pieceCount++
            cur = backPos[cur]
        }
        val out = IntArray(pieceCount + 1)
        out[pieceCount] = eowTokenId
        cur = L
        var idx = pieceCount - 1
        while (cur > 0) {
            out[idx--] = backTok[cur]
            cur = backPos[cur]
        }
        return out
    }

    private fun scoreSingleTokenFromProj(proj: FloatArray, logZ: Float, tokenId: Int): Float {
        if (tokenId !in 0 until vocabSize) return UNKNOWN_WORD_LOG_PROB
        val scale = buf.getFloat(embScalePos + tokenId * 4)
        val rowBase = embWeightsPos + tokenId * embedDim
        var dot = 0f
        for (d in 0 until embedDim) {
            dot += buf.get(rowBase + d).toInt() * proj[d]
        }
        val logit = dot * scale + bOut[tokenId]
        return (logit - logZ).coerceIn(-18f, -0.01f)
    }

    private fun stepScratchGru(h: FloatArray, cOut: FloatArray, tokenIndex: Int, state: SessionState) {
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

        var wOff = 0
        for (g in 0 until gates) {
            var sum = 0f
            for (d in 0 until D) {
                sum += wIhWeights[wOff + d].toInt() * x[d]
            }
            gi[g] = sum * wIhScale[g] + bIh[g]
            wOff += D
        }

        wOff = 0
        for (g in 0 until gates) {
            var sum = 0f
            for (k in 0 until H) {
                sum += wHhWeights[wOff + k].toInt() * h[k]
            }
            gh[g] = sum * wHhScale[g] + bHh[g]
            wOff += H
        }

        val zOff = H
        val nOff = H * 2
        for (i in 0 until H) {
            val r = sigmoid(gi[i] + gh[i])
            val z = sigmoid(gi[zOff + i] + gh[zOff + i])
            val n = fastTanh(gi[nOff + i] + r * gh[nOff + i])
            h[i] = (1f - z) * n + z * h[i]
        }

        wOff = 0
        for (d in 0 until D) {
            var sum = 0f
            for (k in 0 until H) {
                sum += wProjWeights[wOff + k].toInt() * h[k]
            }
            cOut[d] = sum * wProjScale[d] + bProj[d]
            wOff += H
        }
    }

    private fun estimateContinuationPartitionFast(c: FloatArray): Float {
        val start = contSubStartId
        val end = min(vocabSize, start + 256)
        val count = end - start
        if (count <= 0) return 0f
        val D = embedDim
        var maxLogit = -1e9f
        val logits = FloatArray(count)
        for (idx in 0 until count) {
            val w = start + idx
            val scale = buf.getFloat(embScalePos + w * 4)
            val base = embWeightsPos + w * D
            var dot = 0f
            for (d in 0 until D) {
                dot += buf.get(base + d).toInt() * c[d]
            }
            val l = dot * scale + bOut[w]
            logits[idx] = l
            if (l > maxLogit) maxLogit = l
        }
        var sumExp = 0.0
        for (idx in 0 until count) {
            sumExp += exp((logits[idx] - maxLogit).toDouble())
        }
        return (maxLogit + ln(sumExp * 1.04)).toFloat()
    }

    private fun stepToken(state: SessionState, tokenIndex: Int, computeTopPredictions: Boolean) {
        stepScratchGru(state.hidden, state.contextProj, tokenIndex, state)
        state.stepCount++
        if (computeTopPredictions) {
            evaluateTopPredictionsAndPartition(state)
        } else {
            estimatePartitionFast(state)
        }
    }

    private fun estimatePartitionFast(state: SessionState) {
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
        val tailFactor = if (hasSubwords) 1.32 else 1.18
        state.cachedLogZ = (maxLogit + ln(sumExp * tailFactor)).toFloat()
    }

    private fun evaluateTopPredictionsAndPartition(state: SessionState) {
        val V = min(evalVocabSize, wholeWordCount)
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
        private const val MAX_SUBWORD_PIECE_LEN: Int = 12
        private const val STEM_CACHE_SLOTS: Int = 16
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
