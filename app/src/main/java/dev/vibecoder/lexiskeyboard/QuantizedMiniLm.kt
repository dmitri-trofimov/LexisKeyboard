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

    val vocabSize: Int
    val totalEmbedRows: Int
    val embedDim: Int
    val hiddenDim: Int
    val evalVocabSize: Int
    val wholeWordCount: Int
    val contSubStartId: Int
    val eowTokenId: Int
    val hasSubwords: Boolean
    val bosId: Int
    val unkId: Int

    private val embScalePos: Int
    private val embWeightsPos: Int

    // Hot top-vocab embedding rows copied into contiguous arrays so top-K next-word softmax
    // and partition estimation avoid millions of per-byte MappedByteBuffer.get() calls (~1.3 MB).
    private val cachedEmbRows: Int
    private val cachedEmbScale: FloatArray
    private val cachedEmbWeights: ByteArray
    private val contPartitionRows: Int
    private val contPartitionScale: FloatArray
    private val contPartitionWeights: ByteArray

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

    class SessionState(val hiddenDim: Int, val embedDim: Int, evalVocabSize: Int = 8192) {
        val hidden = FloatArray(hiddenDim)
        val contextProj = FloatArray(embedDim)
        var cachedLogZ: Float = 0f
        var stepCount: Int = 0
        val topWordIds = IntArray(TOP_PREDICTIONS_CAP) { -1 }
        val topLogProbs = FloatArray(TOP_PREDICTIONS_CAP) { -20f }
        var topCount: Int = 0

        // Context memoization so typing letters 1..N of a word never replays the sentence GRU
        internal var lastContextWords: List<String>? = null
        internal var hasComputedTop: Boolean = false

        // Scratch buffers to avoid per-step allocations
        internal val xBuf = FloatArray(embedDim)
        internal val giBuf = FloatArray(hiddenDim * 3)
        internal val ghBuf = FloatArray(hiddenDim * 3)
        internal val subHiddenScratch = FloatArray(hiddenDim)
        internal val subProjScratch = FloatArray(embedDim)
        internal val evalLogitsScratch = FloatArray(evalVocabSize.coerceAtLeast(512))
        internal val contLogitsScratch = FloatArray(CONT_PARTITION_SAMPLE_CAP)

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
        val limit = buf.limit().toLong()
        require(limit >= 32L) { "Truncated MLM1 header: $limit bytes" }
        val magic = buf.getInt(0)
        require(magic == MAGIC_MLM1) { "Invalid MLM1 magic: 0x${Integer.toHexString(magic)}" }
        val version = buf.getInt(4)
        require(version == 1 || version == 2) { "Unsupported MLM1 version: $version" }

        vocabSize = buf.getInt(8)
        totalEmbedRows = buf.getInt(12)
        embedDim = buf.getInt(16)
        hiddenDim = buf.getInt(20)
        evalVocabSize = buf.getInt(24)
        val subMeta = if (version >= 2) buf.getInt(28) else 0
        val subwordCount = subMeta and 0xFFFF
        val initSubwordCount = (subMeta ushr 16) and 0xFFFF
        require(
            vocabSize > 0 && embedDim > 0 && hiddenDim > 0 && evalVocabSize >= 0 &&
                totalEmbedRows >= vocabSize + 2 &&
                subwordCount in 0..vocabSize &&
                initSubwordCount in 0..subwordCount,
        ) { "Invalid MLM1 header dimensions" }

        wholeWordCount = vocabSize - subwordCount
        contSubStartId = wholeWordCount + initSubwordCount
        eowTokenId = contSubStartId
        bosId = vocabSize
        unkId = vocabSize + 1

        fun advance(cur: Long, bytes: Long): Long {
            require(bytes >= 0L && cur + bytes <= limit) {
                "Truncated MLM1 buffer: need ${cur + bytes}, have $limit"
            }
            return cur + bytes
        }

        var pos = 32L
        embScalePos = pos.toInt()
        pos = advance(pos, BinaryLexicon.align4Long(totalEmbedRows.toLong() * 4L))

        embWeightsPos = pos.toInt()
        pos = advance(pos, BinaryLexicon.align4Long(totalEmbedRows.toLong() * embedDim.toLong()))

        cachedEmbRows = min(evalVocabSize, min(vocabSize, totalEmbedRows)).coerceAtLeast(0)
        cachedEmbScale = readFloatArray(embScalePos, cachedEmbRows)
        cachedEmbWeights = readByteArray(embWeightsPos, cachedEmbRows * embedDim)

        val contCount = (min(vocabSize, contSubStartId + CONT_PARTITION_SAMPLE_CAP) - contSubStartId).coerceAtLeast(0)
        contPartitionRows = contCount
        contPartitionScale = if (contCount > 0) readFloatArray(embScalePos + contSubStartId * 4, contCount) else FloatArray(0)
        contPartitionWeights = if (contCount > 0) readByteArray(embWeightsPos + contSubStartId * embedDim, contCount * embedDim) else ByteArray(0)

        val gates = hiddenDim * 3
        val gatesL = gates.toLong()
        val wIhScalePos = pos; pos = advance(pos, BinaryLexicon.align4Long(gatesL * 4L))
        wIhScale = readFloatArray(wIhScalePos.toInt(), gates)

        val wIhWPos = pos; pos = advance(pos, BinaryLexicon.align4Long(gatesL * embedDim.toLong()))
        wIhWeights = readByteArray(wIhWPos.toInt(), gates * embedDim)

        val bIhPos = pos; pos = advance(pos, BinaryLexicon.align4Long(gatesL * 4L))
        bIh = readFloatArray(bIhPos.toInt(), gates)

        val wHhScalePos = pos; pos = advance(pos, BinaryLexicon.align4Long(gatesL * 4L))
        wHhScale = readFloatArray(wHhScalePos.toInt(), gates)

        val wHhWPos = pos; pos = advance(pos, BinaryLexicon.align4Long(gatesL * hiddenDim.toLong()))
        wHhWeights = readByteArray(wHhWPos.toInt(), gates * hiddenDim)

        val bHhPos = pos; pos = advance(pos, BinaryLexicon.align4Long(gatesL * 4L))
        bHh = readFloatArray(bHhPos.toInt(), gates)

        val wProjScalePos = pos; pos = advance(pos, BinaryLexicon.align4Long(embedDim.toLong() * 4L))
        wProjScale = readFloatArray(wProjScalePos.toInt(), embedDim)

        val wProjWPos = pos; pos = advance(pos, BinaryLexicon.align4Long(embedDim.toLong() * hiddenDim.toLong()))
        wProjWeights = readByteArray(wProjWPos.toInt(), embedDim * hiddenDim)

        val bProjPos = pos; pos = advance(pos, BinaryLexicon.align4Long(embedDim.toLong() * 4L))
        bProj = readFloatArray(bProjPos.toInt(), embedDim)

        val bOutPos = pos; pos = advance(pos, BinaryLexicon.align4Long(vocabSize.toLong() * 4L))
        bOut = readFloatArray(bOutPos.toInt(), vocabSize)

        if (version >= 2 && subwordCount > 0 && pos + subwordCount.toLong() * 8L + 8L <= limit) {
            val subScoresPos = pos
            pos = advance(pos, BinaryLexicon.align4Long(subwordCount.toLong() * 4L))
            val subScores = readFloatArray(subScoresPos.toInt(), subwordCount)

            val subOffsetsPos = pos
            pos = advance(pos, (subwordCount.toLong() + 1L) * 4L)
            val subOffsets = IntArray(subwordCount + 1)
            for (i in 0..subwordCount) {
                subOffsets[i] = buf.getInt(subOffsetsPos.toInt() + i * 4)
            }
            val poolLenPos = pos
            pos = advance(pos, 4L)
            val poolLen = buf.getInt(poolLenPos.toInt())
            require(poolLen >= 0) { "Negative MLM1 subword pool length" }
            val poolStart = pos
            advance(pos, poolLen.toLong())
            val poolBytes = readByteArray(poolStart.toInt(), poolLen)

            val iMap = HashMap<String, SubPiece>(initSubwordCount * 2)
            val cMap = HashMap<String, SubPiece>((subwordCount - initSubwordCount) * 2)
            for (idx in 0 until subwordCount) {
                val s = subOffsets[idx]
                val e = subOffsets[idx + 1]
                require(s in 0..poolBytes.size && e in s..poolBytes.size) {
                    "Out-of-bounds MLM1 subword offset [$s..$e] for pool ${poolBytes.size}"
                }
                val str = String(poolBytes, s, e - s, Charsets.UTF_8)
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

    fun newSessionState(): SessionState = SessionState(hiddenDim, embedDim, evalVocabSize).also {
        resetToBos(it, computeTopPredictions = false)
    }

    fun resetToBos(state: SessionState, computeTopPredictions: Boolean) {
        state.hidden.fill(0f)
        state.stepCount = 0
        state.topCount = 0
        state.cacheOwnerStep = -1
        state.lastContextWords = null
        state.hasComputedTop = computeTopPredictions
        stepToken(
            state = state,
            tokenIndex = bosId,
            partitionMode = if (computeTopPredictions) PARTITION_FULL_TOP else PARTITION_FAST,
        )
    }

    /**
     * Synchronizes sentence context from actual surface words, decomposing any OOV word outside
     * `0 until wholeWordCount` into its Unigram-Viterbi subword chain + `##$` boundary so the GRU
     * retains exact morphological context instead of collapsing to `<UNK>`.
     *
     * Memoizes the last synced word sequence so typing letters 2..N of the same word costs 0 µs,
     * and incrementally advances a single word after Space instead of replaying the entire sentence.
     */
    fun setContextSurfaceWords(
        state: SessionState,
        words: List<String>,
        lex: BinaryLexicon,
        computeTopPredictions: Boolean,
    ) {
        val prev = state.lastContextWords
        if (prev != null && prev == words) {
            if (computeTopPredictions && !state.hasComputedTop) {
                evaluateTopPredictionsAndPartition(state)
                state.hasComputedTop = true
            }
            return
        }

        val finalMode = if (computeTopPredictions) PARTITION_FULL_TOP else PARTITION_FAST

        // Incremental 1-word append fast path (e.g. after pressing Space on a word in the same sentence)
        if (prev != null && words.size == prev.size + 1) {
            var prefixMatches = true
            for (i in prev.indices) {
                if (prev[i] != words[i]) {
                    prefixMatches = false
                    break
                }
            }
            if (prefixMatches) {
                state.cacheOwnerStep = -1
                stepSurfaceWord(state, words[words.lastIndex], lex, finalMode)
                state.lastContextWords = ArrayList(words)
                state.hasComputedTop = computeTopPredictions
                return
            }
        }

        state.hidden.fill(0f)
        state.stepCount = 0
        state.topCount = 0
        state.cacheOwnerStep = -1
        val hasWords = words.isNotEmpty()
        stepToken(
            state = state,
            tokenIndex = bosId,
            partitionMode = if (!hasWords) finalMode else PARTITION_NONE,
        )
        for (i in words.indices) {
            val isLastWord = i == words.lastIndex
            stepSurfaceWord(
                state = state,
                word = words[i],
                lex = lex,
                finalPartitionMode = if (isLastWord) finalMode else PARTITION_NONE,
            )
        }
        state.lastContextWords = ArrayList(words)
        state.hasComputedTop = computeTopPredictions
    }

    private fun stepSurfaceWord(
        state: SessionState,
        word: String,
        lex: BinaryLexicon,
        finalPartitionMode: Int,
    ) {
        val wid = lex.findWordId(word)
        if (wid in 0 until wholeWordCount) {
            stepToken(state, wid, finalPartitionMode)
        } else if (hasSubwords) {
            val seq = segmentToSubwordsWithEow(word)
            for (j in seq.indices) {
                val isFinalStep = j == seq.lastIndex
                stepToken(
                    state = state,
                    tokenIndex = seq[j],
                    partitionMode = if (isFinalStep) finalPartitionMode else PARTITION_NONE,
                )
            }
        } else {
            stepToken(state, unkId, finalPartitionMode)
        }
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
                    curLogZ = estimateContinuationPartitionFast(cCur, state.contLogitsScratch)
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
                curLogZ = estimateContinuationPartitionFast(cCur, state.contLogitsScratch)
            }
        }

        // Mild subword-depth smoothing when a compound splits into 3+ pieces before EOW so long
        // compounds ('гидро' + '##насос' + '##ом' + '##$') stay calibrated against 2-piece stems
        val morphPieces = (seq.size - 1).coerceAtLeast(1)
        val normalized = if (morphPieces <= 2) {
            totalLp
        } else {
            totalLp * (3.5f / (morphPieces + 1.5f))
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
        val D = embedDim
        val scale: Float
        val dot: Float
        if (tokenId < cachedEmbRows) {
            scale = cachedEmbScale[tokenId]
            dot = dotByteFloat(cachedEmbWeights, tokenId * D, proj, D)
        } else {
            val contIdx = tokenId - contSubStartId
            if (contIdx in 0 until contPartitionRows) {
                scale = contPartitionScale[contIdx]
                dot = dotByteFloat(contPartitionWeights, contIdx * D, proj, D)
            } else {
                scale = buf.getFloat(embScalePos + tokenId * 4)
                val rowBase = embWeightsPos + tokenId * D
                var acc = 0f
                for (d in 0 until D) {
                    acc += buf.get(rowBase + d).toInt() * proj[d]
                }
                dot = acc
            }
        }
        val logit = dot * scale + bOut[tokenId]
        return (logit - logZ).coerceIn(-18f, -0.01f)
    }

    private fun stepScratchGru(h: FloatArray, cOut: FloatArray, tokenIndex: Int, state: SessionState) {
        val safeTok = if (tokenIndex in 0 until totalEmbedRows) tokenIndex else unkId
        val x = state.xBuf
        val D = embedDim
        if (safeTok < cachedEmbRows) {
            val xScale = cachedEmbScale[safeTok]
            val xBase = safeTok * D
            for (d in 0 until D) {
                x[d] = cachedEmbWeights[xBase + d].toInt() * xScale
            }
        } else {
            val xScale = buf.getFloat(embScalePos + safeTok * 4)
            val xBase = embWeightsPos + safeTok * D
            for (d in 0 until D) {
                x[d] = buf.get(xBase + d).toInt() * xScale
            }
        }

        val H = hiddenDim
        val gates = H * 3
        val gi = state.giBuf
        val gh = state.ghBuf

        var wOff = 0
        for (g in 0 until gates) {
            gi[g] = dotByteFloat(wIhWeights, wOff, x, D) * wIhScale[g] + bIh[g]
            wOff += D
        }

        wOff = 0
        for (g in 0 until gates) {
            gh[g] = dotByteFloat(wHhWeights, wOff, h, H) * wHhScale[g] + bHh[g]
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
            cOut[d] = dotByteFloat(wProjWeights, wOff, h, H) * wProjScale[d] + bProj[d]
            wOff += H
        }
    }

    private fun estimateContinuationPartitionFast(c: FloatArray, logits: FloatArray): Float {
        val count = contPartitionRows
        if (count <= 0) return 0f
        val start = contSubStartId
        val D = embedDim
        var maxLogit = -1e9f
        var off = 0
        for (idx in 0 until count) {
            val dot = dotByteFloat(contPartitionWeights, off, c, D)
            val l = dot * contPartitionScale[idx] + bOut[start + idx]
            logits[idx] = l
            if (l > maxLogit) maxLogit = l
            off += D
        }
        var sumExp = 0.0
        for (idx in 0 until count) {
            sumExp += exp((logits[idx] - maxLogit).toDouble())
        }
        return (maxLogit + ln(sumExp * 1.04)).toFloat()
    }

    private fun stepToken(state: SessionState, tokenIndex: Int, partitionMode: Int) {
        stepScratchGru(state.hidden, state.contextProj, tokenIndex, state)
        state.stepCount++
        when (partitionMode) {
            PARTITION_FULL_TOP -> evaluateTopPredictionsAndPartition(state)
            PARTITION_FAST -> estimatePartitionFast(state)
        }
    }

    private fun estimatePartitionFast(state: SessionState) {
        val n = min(512, cachedEmbRows)
        if (n <= 0) {
            state.cachedLogZ = 0f
            return
        }
        val c = state.contextProj
        val D = embedDim
        var maxLogit = -1e9f
        val sampleLogits = state.evalLogitsScratch
        var off = 0
        for (w in 0 until n) {
            val dot = dotByteFloat(cachedEmbWeights, off, c, D)
            val l = dot * cachedEmbScale[w] + bOut[w]
            sampleLogits[w] = l
            if (l > maxLogit) maxLogit = l
            off += D
        }
        var sumExp = 0.0
        for (w in 0 until n) {
            sumExp += exp((sampleLogits[w] - maxLogit).toDouble())
        }
        val tailFactor = if (hasSubwords) 1.32 else 1.18
        state.cachedLogZ = (maxLogit + ln(sumExp * tailFactor)).toFloat()
    }

    private fun evaluateTopPredictionsAndPartition(state: SessionState) {
        val V = min(cachedEmbRows, wholeWordCount)
        val D = embedDim
        val c = state.contextProj

        val topIds = state.topWordIds
        val topScores = state.topLogProbs
        var count = 0
        var minTop = -1e9f

        var maxLogit = -1e9f
        val logits = if (state.evalLogitsScratch.size >= V) state.evalLogitsScratch else FloatArray(V)

        var off = 0
        for (w in 0 until V) {
            val dot = dotByteFloat(cachedEmbWeights, off, c, D)
            val logit = dot * cachedEmbScale[w] + bOut[w]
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
            off += D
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
        private const val CONT_PARTITION_SAMPLE_CAP: Int = 256
        private const val MAX_SUBWORD_PIECE_LEN: Int = 12
        private const val STEM_CACHE_SLOTS: Int = 16
        private const val UNKNOWN_WORD_LOG_PROB: Float = -12.5f
        private const val PARTITION_NONE: Int = 0
        private const val PARTITION_FAST: Int = 1
        private const val PARTITION_FULL_TOP: Int = 2

        private fun dotByteFloat(weights: ByteArray, offset: Int, vec: FloatArray, len: Int): Float {
            var s0 = 0f
            var s1 = 0f
            var s2 = 0f
            var s3 = 0f
            var d = 0
            val limit = len - 3
            while (d < limit) {
                val base = offset + d
                s0 += weights[base].toInt() * vec[d]
                s1 += weights[base + 1].toInt() * vec[d + 1]
                s2 += weights[base + 2].toInt() * vec[d + 2]
                s3 += weights[base + 3].toInt() * vec[d + 3]
                d += 4
            }
            var sum = (s0 + s1) + (s2 + s3)
            while (d < len) {
                sum += weights[offset + d].toInt() * vec[d]
                d++
            }
            return sum
        }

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
