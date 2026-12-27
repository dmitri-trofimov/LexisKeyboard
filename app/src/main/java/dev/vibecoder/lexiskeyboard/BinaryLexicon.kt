package dev.vibecoder.lexiskeyboard

import android.content.Context
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

/**
 * Memory-mapped / zero-copy reader for the compact `LEX1` binary dictionary format containing:
 * - Frequency-sorted vocabulary (`wordId 0` = most frequent) with UTF-8 string pool and fold flags
 * - Flat succinct normalized prefix Trie with `maxSubtreeLogProbQ` upper bounds for A* pruning
 * - Mid/tail character 3-gram rescue index for early-character typo recovery
 * - Pruned word bigrams and word trigrams for fast collocation scoring
 */
class BinaryLexicon(rawBuffer: ByteBuffer) {

    private val buf: ByteBuffer = rawBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)

    val langCode: Int
    val wordCount: Int
    val trieNodeCount: Int
    val trigramEntryCount: Int
    val bigramHeaderCount: Int
    val trigramPhraseHeaderCount: Int
    val alphabetLen: Int
    val alphabet: CharArray

    private val asciiSymLookup = IntArray(128) { -1 }
    private val cyrillicSymLookup = IntArray(64) { -1 }

    private val wordOffsetsPos: Int
    private val wordLogProbQPos: Int
    private val wordFlagsPos: Int
    private val utf8PoolPos: Int
    private val utf8PoolLen: Int

    private val trieNodesPos: Int
    private val edgeTotalCount: Int
    private val termTotalCount: Int
    private val trieEdgesPos: Int
    private val trieTermsPos: Int

    private val tgKeysPos: Int
    private val tgOffsetsPos: Int
    private val tgPostingsPos: Int

    private val bgPrevIdsPos: Int
    private val bgOffsetsPos: Int
    private val bgTargetsPos: Int

    private val tpKeysPos: Int
    private val tpOffsetsPos: Int
    private val tpTargetsPos: Int

    // Small direct-mapped cache so hot candidate words aren't re-decoded from UTF-8 repeatedly
    private val cachedIds = IntArray(WORD_CACHE_SIZE) { -1 }
    private val cachedStrings = arrayOfNulls<String>(WORD_CACHE_SIZE)
    private val lookupMapLock = Any()
    @Volatile
    private var exactWordIndex: HashMap<String, Int>? = null

    init {
        val magic = buf.getInt(0)
        require(magic == MAGIC_LEX1) { "Invalid LEX1 magic: 0x${Integer.toHexString(magic)}" }
        val version = buf.getInt(4)
        require(version == 1) { "Unsupported LEX1 version: $version" }

        langCode = buf.getInt(8)
        wordCount = buf.getInt(12)
        trieNodeCount = buf.getInt(16)
        trigramEntryCount = buf.getInt(20)
        bigramHeaderCount = buf.getInt(24)
        trigramPhraseHeaderCount = buf.getInt(28)
        alphabetLen = buf.getInt(32)

        var pos = 40
        alphabet = CharArray(alphabetLen)
        for (i in 0 until alphabetLen) {
            val ch = (buf.getShort(pos + i * 2).toInt() and 0xFFFF).toChar()
            alphabet[i] = ch
            if (ch.code < 128) {
                asciiSymLookup[ch.code] = i
            } else if (ch.code in 0x0430..0x046F) {
                cyrillicSymLookup[ch.code - 0x0430] = i
            }
        }
        pos += align4(alphabetLen * 2)

        wordOffsetsPos = pos
        pos += (wordCount + 1) * 4

        wordLogProbQPos = pos
        pos += align4(wordCount * 2)

        wordFlagsPos = pos
        pos += align4(wordCount)

        utf8PoolLen = buf.getInt(pos)
        pos += 4
        utf8PoolPos = pos
        pos += align4(utf8PoolLen)

        trieNodesPos = pos
        pos += trieNodeCount * 12

        edgeTotalCount = buf.getInt(pos)
        termTotalCount = buf.getInt(pos + 4)
        pos += 8

        trieEdgesPos = pos
        pos += edgeTotalCount * 4

        trieTermsPos = pos
        pos += termTotalCount * 4

        val tgPostingsTotal = buf.getInt(pos)
        pos += 4
        tgKeysPos = pos
        pos += trigramEntryCount * 4
        tgOffsetsPos = pos
        pos += (trigramEntryCount + 1) * 4
        tgPostingsPos = pos
        pos += tgPostingsTotal * 4

        val bgTargetsTotal = buf.getInt(pos)
        pos += 4
        bgPrevIdsPos = pos
        pos += bigramHeaderCount * 4
        bgOffsetsPos = pos
        pos += (bigramHeaderCount + 1) * 4
        bgTargetsPos = pos
        pos += bgTargetsTotal * 4

        val tpTargetsTotal = buf.getInt(pos)
        pos += 4
        tpKeysPos = pos
        pos += trigramPhraseHeaderCount * 8
        tpOffsetsPos = pos
        pos += (trigramPhraseHeaderCount + 1) * 4
        tpTargetsPos = pos
        pos += tpTargetsTotal * 4
    }

    fun charToSymbol(ch: Char): Int {
        val folded = foldChar(ch, langCode)
        val code = folded.code
        if (code < 128) return asciiSymLookup[code]
        if (code in 0x0430..0x046F) return cyrillicSymLookup[code - 0x0430]
        return -1
    }

    fun normalizeToSymbols(raw: CharSequence): IntArray {
        val tmp = IntArray(raw.length)
        var n = 0
        for (i in 0 until raw.length) {
            val s = charToSymbol(raw[i])
            if (s >= 0) {
                tmp[n++] = s
            }
        }
        return if (n == tmp.size) tmp else tmp.copyOf(n)
    }

    fun word(wordId: Int): String {
        if (wordId !in 0 until wordCount) return ""
        val slot = wordId and (WORD_CACHE_SIZE - 1)
        synchronized(cachedIds) {
            if (cachedIds[slot] == wordId) {
                cachedStrings[slot]?.let { return it }
            }
        }
        val start = buf.getInt(wordOffsetsPos + wordId * 4)
        val end = buf.getInt(wordOffsetsPos + (wordId + 1) * 4)
        val len = (end - start).coerceAtLeast(0)
        val bytes = ByteArray(len)
        val dup = buf.duplicate()
        dup.position(utf8PoolPos + start)
        dup.get(bytes, 0, len)
        val decoded = String(bytes, Charsets.UTF_8)
        synchronized(cachedIds) {
            cachedIds[slot] = wordId
            cachedStrings[slot] = decoded
        }
        return decoded
    }

    fun wordLogProbQ(wordId: Int): Int =
        buf.getShort(wordLogProbQPos + wordId * 2).toInt() and 0xFFFF

    fun wordLogProb(wordId: Int): Float =
        dequantizeUnigramLogProb(wordLogProbQ(wordId))

    fun wordFlags(wordId: Int): Int =
        buf.get(wordFlagsPos + wordId).toInt() and 0xFF

    fun isProperNoun(wordId: Int): Boolean =
        (wordFlags(wordId) and FLAG_PROPER_NOUN) != 0

    fun hasFoldedChars(wordId: Int): Boolean =
        (wordFlags(wordId) and FLAG_HAS_FOLDED_CHARS) != 0

    fun isUnambiguousFold(wordId: Int): Boolean =
        (wordFlags(wordId) and FLAG_UNAMBIGUOUS_FOLD) != 0

    // --- Trie accessors ---

    fun nodeEdgeCount(nodeId: Int): Int {
        val pack = buf.getInt(trieNodesPos + nodeId * 12)
        return (pack ushr 26) and 0x3F
    }

    fun nodeEdgeStart(nodeId: Int): Int {
        val pack = buf.getInt(trieNodesPos + nodeId * 12)
        return pack and 0x03FFFFFF
    }

    fun nodeTermCount(nodeId: Int): Int {
        val pack = buf.getInt(trieNodesPos + nodeId * 12 + 4)
        return (pack ushr 26) and 0x3F
    }

    fun nodeTermStart(nodeId: Int): Int {
        val pack = buf.getInt(trieNodesPos + nodeId * 12 + 4)
        return pack and 0x03FFFFFF
    }

    fun nodeMaxSubtreeLogProb(nodeId: Int): Float {
        val q = buf.getShort(trieNodesPos + nodeId * 12 + 8).toInt() and 0xFFFF
        return dequantizeUnigramLogProb(q)
    }

    fun edgeSymbol(edgeIndex: Int): Int =
        (buf.getInt(trieEdgesPos + edgeIndex * 4) ushr 24) and 0xFF

    fun edgeChild(edgeIndex: Int): Int =
        buf.getInt(trieEdgesPos + edgeIndex * 4) and 0x00FFFFFF

    fun termWordId(termIndex: Int): Int =
        buf.getInt(trieTermsPos + termIndex * 4)

    fun findChild(nodeId: Int, sym: Int): Int {
        val start = nodeEdgeStart(nodeId)
        val count = nodeEdgeCount(nodeId)
        var lo = 0
        var hi = count - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val packed = buf.getInt(trieEdgesPos + (start + mid) * 4)
            val midSym = (packed ushr 24) and 0xFF
            when {
                midSym < sym -> lo = mid + 1
                midSym > sym -> hi = mid - 1
                else -> return packed and 0x00FFFFFF
            }
        }
        return -1
    }

    /**
     * Finds the exact wordId matching [rawWord] (case-insensitive, preferring exact diacritic/case
     * match first, else highest-frequency folded terminal if unambiguous).
     */
    fun findWordId(rawWord: String): Int {
        if (rawWord.isEmpty()) return -1
        val syms = normalizeToSymbols(rawWord)
        if (syms.isEmpty()) return -1
        var node = 0
        for (s in syms) {
            node = findChild(node, s)
            if (node < 0) return -1
        }
        val tStart = nodeTermStart(node)
        val tCount = nodeTermCount(node)
        if (tCount == 0) return -1
        var caseInsensitiveMatch = -1
        for (i in 0 until tCount) {
            val wid = termWordId(tStart + i)
            val w = word(wid)
            if (w == rawWord) return wid
            if (caseInsensitiveMatch < 0 && w.equals(rawWord, ignoreCase = true)) {
                caseInsensitiveMatch = wid
            }
        }
        return if (caseInsensitiveMatch >= 0) caseInsensitiveMatch else termWordId(tStart)
    }

    /**
     * Collects up to [maxResults] highest-frequency prefix completions inside [startNode]'s subtree
     * using best-first search ordered by `nodeMaxSubtreeLogProb`.
     */
    fun collectTopCompletions(startNode: Int, maxResults: Int, outWordIds: IntArray): Int {
        if (startNode < 0 || maxResults <= 0) return 0
        // Tiny bounded max-heap of (nodeId, maxLogProb)
        val heapNodes = IntArray(64)
        val heapScores = FloatArray(64)
        var heapSize = 0

        fun push(node: Int, score: Float) {
            if (heapSize >= heapNodes.size) return
            var idx = heapSize++
            heapNodes[idx] = node
            heapScores[idx] = score
            while (idx > 0) {
                val parent = (idx - 1) ushr 1
                if (heapScores[parent] >= heapScores[idx]) break
                val tn = heapNodes[parent]; heapNodes[parent] = heapNodes[idx]; heapNodes[idx] = tn
                val ts = heapScores[parent]; heapScores[parent] = heapScores[idx]; heapScores[idx] = ts
                idx = parent
            }
        }

        fun popNode(): Int {
            val top = heapNodes[0]
            heapSize--
            if (heapSize > 0) {
                heapNodes[0] = heapNodes[heapSize]
                heapScores[0] = heapScores[heapSize]
                var idx = 0
                while (true) {
                    val left = idx * 2 + 1
                    val right = left + 1
                    var best = idx
                    if (left < heapSize && heapScores[left] > heapScores[best]) best = left
                    if (right < heapSize && heapScores[right] > heapScores[best]) best = right
                    if (best == idx) break
                    val tn = heapNodes[idx]; heapNodes[idx] = heapNodes[best]; heapNodes[best] = tn
                    val ts = heapScores[idx]; heapScores[idx] = heapScores[best]; heapScores[best] = ts
                    idx = best
                }
            }
            return top
        }

        // Candidate buffer sorted by logProb
        val candIds = IntArray(maxResults * 3)
        val candScores = FloatArray(maxResults * 3)
        var candCount = 0
        var kthThreshold = -1e9f

        fun considerWord(wid: Int) {
            val sc = wordLogProb(wid)
            if (candCount >= maxResults && sc <= kthThreshold) return
            var pos = candCount
            if (candCount < candIds.size) {
                candCount++
            } else {
                pos = candCount - 1
            }
            while (pos > 0 && candScores[pos - 1] < sc) {
                candIds[pos] = candIds[pos - 1]
                candScores[pos] = candScores[pos - 1]
                pos--
            }
            candIds[pos] = wid
            candScores[pos] = sc
            if (candCount >= maxResults) {
                kthThreshold = candScores[maxResults - 1]
            }
        }

        push(startNode, nodeMaxSubtreeLogProb(startNode))
        var expansions = 0
        while (heapSize > 0 && expansions < 96) {
            val bestBound = heapScores[0]
            if (candCount >= maxResults && bestBound <= kthThreshold) break
            val u = popNode()
            expansions++

            val tStart = nodeTermStart(u)
            val tCount = nodeTermCount(u)
            for (i in 0 until tCount) {
                considerWord(termWordId(tStart + i))
            }

            val eStart = nodeEdgeStart(u)
            val eCount = nodeEdgeCount(u)
            for (i in 0 until eCount) {
                val child = edgeChild(eStart + i)
                val bound = nodeMaxSubtreeLogProb(child)
                if (candCount < maxResults || bound > kthThreshold) {
                    push(child, bound)
                }
            }
        }

        val n = min(candCount, min(maxResults, outWordIds.size))
        for (i in 0 until n) {
            outWordIds[i] = candIds[i]
        }
        return n
    }

    /**
     * Rescues candidate wordIds matching interior/tail character 3-grams of [syms] (`pos >= 1`),
     * recovering words even when the first 1–3 letters suffered severe or compound typos.
     */
    fun rescueByTailTrigrams(syms: IntArray, maxCandidates: Int, outWordIds: IntArray): Int {
        if (syms.size < 5 || trigramEntryCount == 0) return 0
        val hitIds = IntArray(256)
        val hitCounts = IntArray(256)
        var uniqueCount = 0

        val startPos = 1
        val totalTrigrams = syms.size - 2 - startPos
        if (totalTrigrams <= 0) return 0

        for (p in startPos..syms.size - 3) {
            val key = (syms[p] shl 12) or (syms[p + 1] shl 6) or syms[p + 2]
            val idx = binarySearchInt(tgKeysPos, trigramEntryCount, key)
            if (idx < 0) continue
            val pStart = buf.getInt(tgOffsetsPos + idx * 4)
            val pEnd = buf.getInt(tgOffsetsPos + (idx + 1) * 4)
            val limit = min(pEnd, pStart + 48)
            for (k in pStart until limit) {
                val wid = buf.getInt(tgPostingsPos + k * 4)
                var found = -1
                for (j in 0 until uniqueCount) {
                    if (hitIds[j] == wid) {
                        found = j
                        break
                    }
                }
                if (found >= 0) {
                    hitCounts[found]++
                } else if (uniqueCount < hitIds.size) {
                    hitIds[uniqueCount] = wid
                    hitCounts[uniqueCount] = 1
                    uniqueCount++
                }
            }
        }

        val minHits = if (totalTrigrams >= 3) 2 else 1
        // Rank by (hitCount * 100_000 - wordId) since lower wordId = higher frequency
        val rankedIdx = ArrayList<Int>(uniqueCount)
        for (i in 0 until uniqueCount) {
            if (hitCounts[i] >= minHits) {
                rankedIdx.add(i)
            }
        }
        rankedIdx.sortWith { a, b ->
            val cmp = hitCounts[b].compareTo(hitCounts[a])
            if (cmp != 0) cmp else hitIds[a].compareTo(hitIds[b])
        }
        val n = min(rankedIdx.size, min(maxCandidates, outWordIds.size))
        for (i in 0 until n) {
            outWordIds[i] = hitIds[rankedIdx[i]]
        }
        return n
    }

    /**
     * Looks up conditional bigram log-probability `log P(targetWordId | prevWordId)` or returns [ Float.NaN ] if absent.
     */
    fun bigramLogProb(prevWordId: Int, targetWordId: Int): Float {
        if (prevWordId < 0 || bigramHeaderCount == 0) return Float.NaN
        val idx = binarySearchInt(bgPrevIdsPos, bigramHeaderCount, prevWordId)
        if (idx < 0) return Float.NaN
        val start = buf.getInt(bgOffsetsPos + idx * 4)
        val end = buf.getInt(bgOffsetsPos + (idx + 1) * 4)
        for (k in start until end) {
            val packed = buf.getInt(bgTargetsPos + k * 4)
            val tid = packed and 0x3FFFF
            if (tid == targetWordId) {
                val q14 = (packed ushr 18) and 0x3FFF
                return (q14 / 1365.0f) - 12.0f
            }
        }
        return Float.NaN
    }

    /**
     * Populates top bigram continuations after [prevWordId]. Returns number of entries written.
     */
    fun topBigrams(prevWordId: Int, outWordIds: IntArray, outLogProbs: FloatArray): Int {
        if (prevWordId < 0 || bigramHeaderCount == 0) return 0
        val idx = binarySearchInt(bgPrevIdsPos, bigramHeaderCount, prevWordId)
        if (idx < 0) return 0
        val start = buf.getInt(bgOffsetsPos + idx * 4)
        val end = buf.getInt(bgOffsetsPos + (idx + 1) * 4)
        val n = min(end - start, min(outWordIds.size, outLogProbs.size))
        for (i in 0 until n) {
            val packed = buf.getInt(bgTargetsPos + (start + i) * 4)
            outWordIds[i] = packed and 0x3FFFF
            val q14 = (packed ushr 18) and 0x3FFF
            outLogProbs[i] = (q14 / 1365.0f) - 12.0f
        }
        return n
    }

    /**
     * Looks up conditional word-trigram log-probability `log P(targetWordId | prev2WordId, prev1WordId)` or [Float.NaN].
     */
    fun trigramPhraseLogProb(prev2WordId: Int, prev1WordId: Int, targetWordId: Int): Float {
        if (prev2WordId < 0 || prev1WordId < 0 || trigramPhraseHeaderCount == 0) return Float.NaN
        val key = (prev2WordId.toLong() shl 32) or (prev1WordId.toLong() and 0xFFFFFFFFL)
        val idx = binarySearchLong(tpKeysPos, trigramPhraseHeaderCount, key)
        if (idx < 0) return Float.NaN
        val start = buf.getInt(tpOffsetsPos + idx * 4)
        val end = buf.getInt(tpOffsetsPos + (idx + 1) * 4)
        for (k in start until end) {
            val packed = buf.getInt(tpTargetsPos + k * 4)
            val tid = packed and 0x3FFFF
            if (tid == targetWordId) {
                val q14 = (packed ushr 18) and 0x3FFF
                return (q14 / 1365.0f) - 12.0f
            }
        }
        return Float.NaN
    }

    /**
     * Populates top word-trigram continuations after `(prev2WordId, prev1WordId)`.
     */
    fun topTrigramPhrases(
        prev2WordId: Int,
        prev1WordId: Int,
        outWordIds: IntArray,
        outLogProbs: FloatArray,
    ): Int {
        if (prev2WordId < 0 || prev1WordId < 0 || trigramPhraseHeaderCount == 0) return 0
        val key = (prev2WordId.toLong() shl 32) or (prev1WordId.toLong() and 0xFFFFFFFFL)
        val idx = binarySearchLong(tpKeysPos, trigramPhraseHeaderCount, key)
        if (idx < 0) return 0
        val start = buf.getInt(tpOffsetsPos + idx * 4)
        val end = buf.getInt(tpOffsetsPos + (idx + 1) * 4)
        val n = min(end - start, min(outWordIds.size, outLogProbs.size))
        for (i in 0 until n) {
            val packed = buf.getInt(tpTargetsPos + (start + i) * 4)
            outWordIds[i] = packed and 0x3FFFF
            val q14 = (packed ushr 18) and 0x3FFF
            outLogProbs[i] = (q14 / 1365.0f) - 12.0f
        }
        return n
    }

    private fun binarySearchInt(basePos: Int, count: Int, target: Int): Int {
        var lo = 0
        var hi = count - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val v = buf.getInt(basePos + mid * 4)
            when {
                v < target -> lo = mid + 1
                v > target -> hi = mid - 1
                else -> return mid
            }
        }
        return -1
    }

    private fun binarySearchLong(basePos: Int, count: Int, target: Long): Int {
        var lo = 0
        var hi = count - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val v = buf.getLong(basePos + mid * 8)
            when {
                v < target -> lo = mid + 1
                v > target -> hi = mid - 1
                else -> return mid
            }
        }
        return -1
    }

    companion object {
        const val MAGIC_LEX1: Int = 0x3158454C
        const val LANG_EN: Int = 0
        const val LANG_RU: Int = 1
        const val LANG_ET: Int = 2

        const val FLAG_PROPER_NOUN: Int = 0x01
        const val FLAG_HAS_FOLDED_CHARS: Int = 0x02
        const val FLAG_UNAMBIGUOUS_FOLD: Int = 0x04

        private const val WORD_CACHE_SIZE: Int = 2048

        fun align4(size: Int): Int = (size + 3) and 3.inv()

        fun dequantizeUnigramLogProb(q: Int): Float =
            (max(1, q) / 3000.0f) - 20.0f

        fun foldChar(ch: Char, langCode: Int): Char {
            val low = ch.lowercaseChar()
            return when (langCode) {
                LANG_RU -> if (low == 'ё') 'е' else low
                LANG_ET -> when (low) {
                    'ä' -> 'a'
                    'ö', 'õ' -> 'o'
                    'ü' -> 'u'
                    'š' -> 's'
                    'ž' -> 'z'
                    else -> low
                }
                else -> low
            }
        }

        fun loadFromAssets(context: Context, assetName: String): BinaryLexicon? = runCatching {
            context.assets.openFd(assetName).use { afd ->
                FileInputStream(afd.fileDescriptor).channel.use { ch ->
                    val mapped = ch.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
                    BinaryLexicon(mapped)
                }
            }
        }.recoverCatching {
            val bytes = context.assets.open(assetName).use { it.readBytes() }
            BinaryLexicon(ByteBuffer.wrap(bytes))
        }.getOrNull()
    }
}
