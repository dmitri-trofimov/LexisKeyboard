package dev.vibecoder.lexiskeyboard

import android.content.Context
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

/**
 * Memory-mapped / zero-copy reader for the `LEX1` (v1 & v2) binary dictionary format containing:
 * - Tier 1 Core frequency-sorted vocabulary (`wordId 0` = most frequent) with UTF-8 string pool and fold flags
 * - Flat succinct normalized prefix Trie with `maxSubtreeLogProbQ` upper bounds for A* pruning
 * - Mid/tail character 3-gram rescue index for early-character typo recovery
 * - Pruned word bigrams and word trigrams for fast collocation scoring
 * - Tier 2 Minimal Morphological Surface DAWG (`v2`, millions of inflected, compound, and colloquial forms
 *   with exact surface diacritics / Russian `ё` and 4 priority tiers)
 * - Phonotactic Character 4-gram conditional log-probability table (`v2`) for OOV typo vs word discrimination
 */
class BinaryLexicon(rawBuffer: ByteBuffer) {

    data class DawgCandidate(
        val surface: String,
        val tier: Int,
        val isProperNoun: Boolean,
        val tailChars: Int,
    )

    data class PhonotacticScore(
        val avgLogProb: Float,
        val minLogProb: Float,
        val transitionCount: Int,
    )

    private val buf: ByteBuffer = rawBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)

    val langCode: Int
    val wordCount: Int
    val trigramEntryCount: Int
    val bigramHeaderCount: Int
    val trigramPhraseHeaderCount: Int
    val alphabetLen: Int

    private val asciiSymLookup = IntArray(128) { -1 }
    private val cyrillicSymLookup = IntArray(64) { -1 }

    private val wordOffsetsPos: Int
    private val wordLogProbQPos: Int
    private val wordFlagsPos: Int
    private val utf8PoolPos: Int

    private val trieNodesPos: Int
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

    // Tier 2 Minimal Surface DAWG (v2)
    val hasMorphDawg: Boolean
    val dawgAlphaLen: Int
    val dawgRootId: Int
    val dawgCapSym: Int
    val dawgNodeCount: Int
    private val dawgAlphabet: CharArray
    private val dawgNodesLoPos: Int
    private val dawgNodesHiPos: Int
    private val dawgEdgesPos: Int
    private val dawgAsciiLookup = IntArray(128) { -1 }
    private val dawgLatinExtLookup = IntArray(256) { -1 } // U+00C0..U+01BF
    private val dawgCyrillicLookup = IntArray(96) { -1 } // U+0410..U+046F

    // Phonotactic Character 4-gram table (v2)
    val hasPhonotactics: Boolean
    val phonCount: Int
    private val phonKeysPos: Int
    private val phonProbsPos: Int

    // Small direct-mapped cache so hot candidate words aren't re-decoded from UTF-8 repeatedly
    private val cachedIds = IntArray(WORD_CACHE_SIZE) { -1 }
    private val cachedStrings = arrayOfNulls<String>(WORD_CACHE_SIZE)

    init {
        val limit = buf.limit().toLong()
        require(limit >= 40L) { "Truncated LEX1 header: $limit bytes" }
        val magic = buf.getInt(0)
        require(magic == MAGIC_LEX1) { "Invalid LEX1 magic: 0x${Integer.toHexString(magic)}" }
        val version = buf.getInt(4)
        require(version == 1 || version == 2) { "Unsupported LEX1 version: $version" }

        langCode = buf.getInt(8)
        wordCount = buf.getInt(12)
        val trieNodeCount = buf.getInt(16)
        trigramEntryCount = buf.getInt(20)
        bigramHeaderCount = buf.getInt(24)
        trigramPhraseHeaderCount = buf.getInt(28)
        alphabetLen = buf.getInt(32)
        val extFlags = if (version >= 2) buf.getInt(36) else 0
        require(
            wordCount >= 0 && trieNodeCount >= 0 && trigramEntryCount >= 0 &&
                bigramHeaderCount >= 0 && trigramPhraseHeaderCount >= 0 && alphabetLen >= 0,
        ) { "Negative LEX1 header count" }

        fun advance(cur: Long, bytes: Long): Long {
            require(bytes >= 0L && cur + bytes <= limit) {
                "Truncated LEX1 buffer: need ${cur + bytes}, have $limit"
            }
            return cur + bytes
        }

        var pos = 40L
        val alphaEnd = advance(pos, align4Long(alphabetLen.toLong() * 2L))
        for (i in 0 until alphabetLen) {
            val ch = (buf.getShort(pos.toInt() + i * 2).toInt() and 0xFFFF).toChar()
            if (ch.code < 128) {
                asciiSymLookup[ch.code] = i
            } else if (ch.code in 0x0430..0x046F) {
                cyrillicSymLookup[ch.code - 0x0430] = i
            }
        }
        pos = alphaEnd

        wordOffsetsPos = pos.toInt()
        pos = advance(pos, (wordCount.toLong() + 1L) * 4L)

        wordLogProbQPos = pos.toInt()
        pos = advance(pos, align4Long(wordCount.toLong() * 2L))

        wordFlagsPos = pos.toInt()
        pos = advance(pos, align4Long(wordCount.toLong()))

        val utf8PoolLenPos = pos
        pos = advance(pos, 4L)
        val utf8PoolLen = buf.getInt(utf8PoolLenPos.toInt())
        require(utf8PoolLen >= 0) { "Negative UTF-8 pool length" }
        utf8PoolPos = pos.toInt()
        pos = advance(pos, align4Long(utf8PoolLen.toLong()))

        trieNodesPos = pos.toInt()
        pos = advance(pos, trieNodeCount.toLong() * 12L)

        val countsPos = pos
        pos = advance(pos, 8L)
        val edgeTotalCount = buf.getInt(countsPos.toInt())
        val termTotalCount = buf.getInt(countsPos.toInt() + 4)
        require(edgeTotalCount >= 0 && termTotalCount >= 0) { "Negative trie counts" }

        trieEdgesPos = pos.toInt()
        pos = advance(pos, edgeTotalCount.toLong() * 4L)

        trieTermsPos = pos.toInt()
        pos = advance(pos, termTotalCount.toLong() * 4L)

        val tgTotalPos = pos
        pos = advance(pos, 4L)
        val tgPostingsTotal = buf.getInt(tgTotalPos.toInt())
        require(tgPostingsTotal >= 0) { "Negative trigram postings count" }
        tgKeysPos = pos.toInt()
        pos = advance(pos, trigramEntryCount.toLong() * 4L)
        tgOffsetsPos = pos.toInt()
        pos = advance(pos, (trigramEntryCount.toLong() + 1L) * 4L)
        tgPostingsPos = pos.toInt()
        pos = advance(pos, tgPostingsTotal.toLong() * 4L)

        val bgTotalPos = pos
        pos = advance(pos, 4L)
        val bgTargetsTotal = buf.getInt(bgTotalPos.toInt())
        require(bgTargetsTotal >= 0) { "Negative bigram targets count" }
        bgPrevIdsPos = pos.toInt()
        pos = advance(pos, bigramHeaderCount.toLong() * 4L)
        bgOffsetsPos = pos.toInt()
        pos = advance(pos, (bigramHeaderCount.toLong() + 1L) * 4L)
        bgTargetsPos = pos.toInt()
        pos = advance(pos, bgTargetsTotal.toLong() * 4L)

        val tpTotalPos = pos
        pos = advance(pos, 4L)
        val tpTargetsTotal = buf.getInt(tpTotalPos.toInt())
        require(tpTargetsTotal >= 0) { "Negative trigram phrase targets count" }
        tpKeysPos = pos.toInt()
        pos = advance(pos, trigramPhraseHeaderCount.toLong() * 8L)
        tpOffsetsPos = pos.toInt()
        pos = advance(pos, (trigramPhraseHeaderCount.toLong() + 1L) * 4L)
        tpTargetsPos = pos.toInt()
        pos = advance(pos, tpTargetsTotal.toLong() * 4L)

        if (version >= 2 && (extFlags and EXT_HAS_DAWG) != 0 && pos + 28L <= limit && buf.getInt(pos.toInt()) == MAGIC_DAWG) {
            hasMorphDawg = true
            val hPos = pos.toInt()
            dawgAlphaLen = buf.getInt(hPos + 4)
            dawgRootId = buf.getInt(hPos + 8)
            dawgCapSym = buf.getInt(hPos + 12)
            dawgNodeCount = buf.getInt(hPos + 16)
            val dawgEdgeCount = buf.getInt(hPos + 20)
            require(dawgAlphaLen >= 0 && dawgNodeCount >= 0 && dawgEdgeCount >= 0) {
                "Negative DAWG header count"
            }
            pos = advance(pos, 28L)

            val dawgAlphaEnd = advance(pos, align4Long(dawgAlphaLen.toLong() * 2L))
            dawgAlphabet = CharArray(dawgAlphaLen)
            for (i in 0 until dawgAlphaLen) {
                val ch = (buf.getShort(pos.toInt() + i * 2).toInt() and 0xFFFF).toChar()
                dawgAlphabet[i] = ch
                when {
                    ch.code < 128 -> dawgAsciiLookup[ch.code] = i
                    ch.code in 0x00C0..0x01BF -> dawgLatinExtLookup[ch.code - 0x00C0] = i
                    ch.code in 0x0410..0x046F -> dawgCyrillicLookup[ch.code - 0x0410] = i
                }
            }
            pos = dawgAlphaEnd

            dawgNodesLoPos = pos.toInt()
            pos = advance(pos, dawgNodeCount.toLong() * 4L)
            dawgNodesHiPos = pos.toInt()
            pos = advance(pos, dawgNodeCount.toLong() * 4L)
            dawgEdgesPos = pos.toInt()
            pos = advance(pos, dawgEdgeCount.toLong() * 4L)
        } else {
            hasMorphDawg = false
            dawgAlphaLen = 0
            dawgRootId = -1
            dawgCapSym = -1
            dawgNodeCount = 0
            dawgAlphabet = CharArray(0)
            dawgNodesLoPos = 0
            dawgNodesHiPos = 0
            dawgEdgesPos = 0
        }

        if (version >= 2 && (extFlags and EXT_HAS_PHON) != 0 && pos + 8L <= limit && buf.getInt(pos.toInt()) == MAGIC_PHON) {
            hasPhonotactics = true
            phonCount = buf.getInt(pos.toInt() + 4)
            require(phonCount >= 0) { "Negative PHON count" }
            pos = advance(pos, 8L)
            phonKeysPos = pos.toInt()
            pos = advance(pos, phonCount.toLong() * 4L)
            phonProbsPos = pos.toInt()
            advance(pos, phonCount.toLong())
        } else {
            hasPhonotactics = false
            phonCount = 0
            phonKeysPos = 0
            phonProbsPos = 0
        }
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

    fun countNormalizedSymbols(raw: CharSequence): Int {
        var n = 0
        for (i in 0 until raw.length) {
            if (charToSymbol(raw[i]) >= 0) n++
        }
        return n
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

    // --- Tier 1 Trie accessors ---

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
     * Finds the exact Tier-1 wordId matching [rawWord] (case-insensitive, preferring exact diacritic/case
     * match first, else highest-frequency folded terminal).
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

    // --- Tier 2 Minimal Morphological DAWG accessors ---

    private fun dawgExactCharSym(ch: Char): Int {
        val low = if (ch == '’') '\'' else ch.lowercaseChar()
        val c = low.code
        return when {
            c < 128 -> dawgAsciiLookup[c]
            c in 0x00C0..0x01BF -> dawgLatinExtLookup[c - 0x00C0]
            c in 0x0410..0x046F -> dawgCyrillicLookup[c - 0x0410]
            else -> -1
        }
    }

    private fun dawgNodeEdgeCount(nodeId: Int): Int =
        (buf.getInt(dawgNodesLoPos + nodeId * 4) ushr 26) and 0x3F

    private fun dawgNodeEdgeStart(nodeId: Int): Int =
        buf.getInt(dawgNodesLoPos + nodeId * 4) and 0x03FFFFFF

    private fun dawgNodeTermTier(nodeId: Int): Int =
        buf.getInt(dawgNodesHiPos + nodeId * 4) and 0x7

    private fun dawgNodeMaxSubTier(nodeId: Int): Int =
        (buf.getInt(dawgNodesHiPos + nodeId * 4) ushr 3) and 0x7

    private fun dawgNodeMinRemLen(nodeId: Int): Int =
        (buf.getInt(dawgNodesHiPos + nodeId * 4) ushr 6) and 0xFF

    private fun findDawgChild(nodeId: Int, sym: Int): Int {
        if (!hasMorphDawg || nodeId !in 0 until dawgNodeCount || sym < 0) return -1
        val start = dawgNodeEdgeStart(nodeId)
        val count = dawgNodeEdgeCount(nodeId)
        var lo = 0
        var hi = count - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val packed = buf.getInt(dawgEdgesPos + (start + mid) * 4)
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
     * Checks whether [rawWord] exists verbatim (preserving exact diacritics / `ё`, case-insensitive)
     * in the Tier-2 Morphological DAWG. Returns its priority tier (`1..4`), or `0` if absent.
     */
    fun findExactSurfaceInDawg(rawWord: String): Int {
        if (!hasMorphDawg || rawWord.length < 2) return 0
        var bestTier = walkExactDawgPath(dawgRootId, rawWord)
        if (dawgCapSym >= 0) {
            val capNode = findDawgChild(dawgRootId, dawgCapSym)
            if (capNode >= 0) {
                bestTier = max(bestTier, walkExactDawgPath(capNode, rawWord))
            }
        }
        return bestTier
    }

    private fun walkExactDawgPath(startNode: Int, rawWord: String): Int {
        var node = startNode
        for (i in 0 until rawWord.length) {
            val s = dawgExactCharSym(rawWord[i])
            if (s < 0) return 0
            node = findDawgChild(node, s)
            if (node < 0) return 0
        }
        return dawgNodeTermTier(node)
    }

    /**
     * Expands a user-typed character into 1..3 candidate surface DAWG symbols (folding `е -> {е, ё}`
     * in Russian and `a/o/u/s/z -> diacritics` in Estonian while keeping explicit diacritics strict).
     */
    private fun expandFoldedDawgSyms(ch: Char, outSyms: IntArray): Int {
        val low = if (ch == '’') '\'' else ch.lowercaseChar()
        val primary = dawgExactCharSym(low)
        var n = 0
        if (primary >= 0) outSyms[n++] = primary
        when (langCode) {
            LANG_RU -> if (low == 'е') {
                val yo = dawgExactCharSym('ё')
                if (yo >= 0) outSyms[n++] = yo
            }
            LANG_ET -> when (low) {
                'a' -> dawgExactCharSym('ä').takeIf { it >= 0 }?.let { outSyms[n++] = it }
                'o' -> {
                    dawgExactCharSym('ö').takeIf { it >= 0 }?.let { outSyms[n++] = it }
                    dawgExactCharSym('õ').takeIf { it >= 0 }?.let { outSyms[n++] = it }
                }
                'u' -> dawgExactCharSym('ü').takeIf { it >= 0 }?.let { outSyms[n++] = it }
                's' -> dawgExactCharSym('š').takeIf { it >= 0 }?.let { outSyms[n++] = it }
                'z' -> dawgExactCharSym('ž').takeIf { it >= 0 }?.let { outSyms[n++] = it }
            }
        }
        return n
    }

    /**
     * Queries Tier-2 Morphological DAWG for exact/folded matches (`tailChars == 0`, e.g. `самолетом -> самолётом`,
     * `sunnipaevaks -> sünnipäevaks`, `шпилишь -> шпилишь`) and top prefix completions (`tailChars > 0`,
     * e.g. `гидронас -> гидронасос`, `кукарек -> кукарекать`).
     */
    fun queryDawgFoldedAndCompletions(typedWord: String, maxCompletions: Int = 10): List<DawgCandidate> {
        if (!hasMorphDawg || typedWord.length < 2) return emptyList()

        data class FrontierState(val nodeId: Int, val prefix: String, val isProper: Boolean)

        var frontier = ArrayList<FrontierState>(8)
        frontier.add(FrontierState(dawgRootId, "", false))
        if (dawgCapSym >= 0) {
            val capNode = findDawgChild(dawgRootId, dawgCapSym)
            if (capNode >= 0) {
                frontier.add(FrontierState(capNode, "", true))
            }
        }

        val symBuf = IntArray(4)
        for (i in 0 until typedWord.length) {
            val nSyms = expandFoldedDawgSyms(typedWord[i], symBuf)
            if (nSyms == 0) return emptyList()
            val next = ArrayList<FrontierState>(12)
            for (st in frontier) {
                for (k in 0 until nSyms) {
                    val s = symBuf[k]
                    val child = findDawgChild(st.nodeId, s)
                    if (child >= 0) {
                        next.add(FrontierState(child, st.prefix + dawgAlphabet[s], st.isProper))
                    }
                }
            }
            if (next.isEmpty()) return emptyList()
            frontier = if (next.size <= 12) {
                next
            } else {
                next.sortByDescending { dawgNodeMaxSubTier(it.nodeId) * 16 - dawgNodeMinRemLen(it.nodeId) }
                ArrayList(next.subList(0, 12))
            }
        }

        val results = ArrayList<DawgCandidate>(maxCompletions + 4)
        val seen = HashSet<String>(maxCompletions + 8)

        fun formatSurface(raw: String, isProper: Boolean): String =
            if (isProper && raw.isNotEmpty()) raw[0].uppercaseChar() + raw.substring(1) else raw

        // 1. Exact / folded full-length matches at frontier
        for (st in frontier) {
            val tier = dawgNodeTermTier(st.nodeId)
            if (tier > 0) {
                val disp = formatSurface(st.prefix, st.isProper)
                if (seen.add(disp)) {
                    results.add(DawgCandidate(disp, tier, st.isProper, tailChars = 0))
                }
            }
        }

        if (maxCompletions <= 0) return results

        // 2. Bounded best-first completion search ordered by (maxSubTier, -tailLen)
        data class SearchItem(
            val nodeId: Int,
            val text: String,
            val isProper: Boolean,
            val tailLen: Int,
            val priority: Float,
        )

        val queue = ArrayList<SearchItem>(48)
        for (st in frontier) {
            val eStart = dawgNodeEdgeStart(st.nodeId)
            val eCount = dawgNodeEdgeCount(st.nodeId)
            for (e in 0 until eCount) {
                val packed = buf.getInt(dawgEdgesPos + (eStart + e) * 4)
                val sym = (packed ushr 24) and 0xFF
                val child = packed and 0x00FFFFFF
                if (sym == dawgCapSym || sym >= dawgAlphaLen) continue
                val maxT = dawgNodeMaxSubTier(child)
                val minRem = dawgNodeMinRemLen(child)
                val prio = maxT * 2.15f - (1 + minRem) * 0.34f
                queue.add(SearchItem(child, st.prefix + dawgAlphabet[sym], st.isProper, 1, prio))
            }
        }

        val completions = ArrayList<DawgCandidate>(maxCompletions * 2)
        var expansions = 0
        while (queue.isNotEmpty() && expansions < 84) {
            var bestIdx = 0
            var bestPrio = queue[0].priority
            for (i in 1 until queue.size) {
                if (queue[i].priority > bestPrio) {
                    bestPrio = queue[i].priority
                    bestIdx = i
                }
            }
            val item = queue.removeAt(bestIdx)
            expansions++

            val tTier = dawgNodeTermTier(item.nodeId)
            if (tTier > 0) {
                val disp = formatSurface(item.text, item.isProper)
                if (seen.add(disp)) {
                    completions.add(DawgCandidate(disp, tTier, item.isProper, item.tailLen))
                    if (completions.size >= maxCompletions * 2) break
                }
            }

            if (item.tailLen >= 16) continue
            val eStart = dawgNodeEdgeStart(item.nodeId)
            val eCount = dawgNodeEdgeCount(item.nodeId)
            for (e in 0 until eCount) {
                val packed = buf.getInt(dawgEdgesPos + (eStart + e) * 4)
                val sym = (packed ushr 24) and 0xFF
                val child = packed and 0x00FFFFFF
                if (sym == dawgCapSym || sym >= dawgAlphaLen) continue
                val nextTail = item.tailLen + 1
                val maxT = dawgNodeMaxSubTier(child)
                val minRem = dawgNodeMinRemLen(child)
                val prio = maxT * 2.15f - (nextTail + minRem) * 0.34f
                if (queue.size < 96) {
                    queue.add(SearchItem(child, item.text + dawgAlphabet[sym], item.isProper, nextTail, prio))
                }
            }
        }

        completions.sortByDescending { it.tier * 2.15f - it.tailChars * 0.34f }
        for (i in 0 until min(maxCompletions, completions.size)) {
            results.add(completions[i])
        }
        return results
    }

    /**
     * Evaluates character 4-gram conditional log-probabilities across `[^, ^, w_0..w_{L-1}, $]`
     * so natural unknown words are distinguished from implausible typo clusters.
     */
    fun evaluatePhonotactics(typedWord: String): PhonotacticScore {
        if (!hasPhonotactics || phonCount == 0) {
            return PhonotacticScore(avgLogProb = -5.0f, minLogProb = -8.8f, transitionCount = 0)
        }
        val syms = normalizeToSymbols(typedWord)
        if (syms.size < 3) {
            return PhonotacticScore(avgLogProb = -5.0f, minLogProb = -8.8f, transitionCount = 0)
        }
        val bnd = alphabetLen
        val seqLen = syms.size + 3
        val seq = IntArray(seqLen)
        seq[0] = bnd
        seq[1] = bnd
        for (i in syms.indices) seq[i + 2] = syms[i]
        seq[seqLen - 1] = bnd

        var sum = 0f
        var minLp = 0f
        var count = 0
        for (i in 0..seqLen - 4) {
            val key24 = (seq[i] shl 18) or (seq[i + 1] shl 12) or (seq[i + 2] shl 6) or (seq[i + 3] and 0x3F)
            val idx = binarySearchInt(phonKeysPos, phonCount, key24)
            val lp = if (idx >= 0) {
                val q = buf.get(phonProbsPos + idx).toInt() and 0xFF
                (q / 25.5f) - 10.0f
            } else {
                MISSING_PHON_4GRAM_LOG_PROB
            }
            sum += lp
            if (count == 0 || lp < minLp) minLp = lp
            count++
        }
        val avg = if (count > 0) sum / count else -8.8f
        return PhonotacticScore(avgLogProb = avg, minLogProb = minLp, transitionCount = count)
    }

    /**
     * Collects up to [maxResults] highest-frequency Tier-1 prefix completions inside [startNode]'s subtree
     * using best-first search ordered by `nodeMaxSubtreeLogProb`.
     */
    fun collectTopCompletions(startNode: Int, maxResults: Int, outWordIds: IntArray): Int {
        if (startNode < 0 || maxResults <= 0) return 0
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

        val candIds = IntArray(maxResults)
        val candScores = FloatArray(maxResults)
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

    fun bigramLogProb(prevWordId: Int, targetWordId: Int): Float {
        if (prevWordId < 0 || bigramHeaderCount == 0) return Float.NaN
        val idx = binarySearchInt(bgPrevIdsPos, bigramHeaderCount, prevWordId)
        return if (idx < 0) Float.NaN else findPackedTargetLogProb(bgOffsetsPos, bgTargetsPos, idx, targetWordId)
    }

    fun topBigrams(prevWordId: Int, outWordIds: IntArray, outLogProbs: FloatArray): Int {
        if (prevWordId < 0 || bigramHeaderCount == 0) return 0
        val idx = binarySearchInt(bgPrevIdsPos, bigramHeaderCount, prevWordId)
        return if (idx < 0) 0 else readPackedTopTargets(bgOffsetsPos, bgTargetsPos, idx, outWordIds, outLogProbs)
    }

    fun trigramPhraseLogProb(prev2WordId: Int, prev1WordId: Int, targetWordId: Int): Float {
        if (prev2WordId < 0 || prev1WordId < 0 || trigramPhraseHeaderCount == 0) return Float.NaN
        val key = (prev2WordId.toLong() shl 32) or (prev1WordId.toLong() and 0xFFFFFFFFL)
        val idx = binarySearchLong(tpKeysPos, trigramPhraseHeaderCount, key)
        return if (idx < 0) Float.NaN else findPackedTargetLogProb(tpOffsetsPos, tpTargetsPos, idx, targetWordId)
    }

    fun topTrigramPhrases(
        prev2WordId: Int,
        prev1WordId: Int,
        outWordIds: IntArray,
        outLogProbs: FloatArray,
    ): Int {
        if (prev2WordId < 0 || prev1WordId < 0 || trigramPhraseHeaderCount == 0) return 0
        val key = (prev2WordId.toLong() shl 32) or (prev1WordId.toLong() and 0xFFFFFFFFL)
        val idx = binarySearchLong(tpKeysPos, trigramPhraseHeaderCount, key)
        return if (idx < 0) 0 else readPackedTopTargets(tpOffsetsPos, tpTargetsPos, idx, outWordIds, outLogProbs)
    }

    private fun findPackedTargetLogProb(offsetsPos: Int, targetsPos: Int, idx: Int, targetWordId: Int): Float {
        val start = buf.getInt(offsetsPos + idx * 4)
        val end = buf.getInt(offsetsPos + (idx + 1) * 4)
        for (k in start until end) {
            val packed = buf.getInt(targetsPos + k * 4)
            if ((packed and 0x3FFFF) == targetWordId) {
                return (((packed ushr 18) and 0x3FFF) / 1365.0f) - 12.0f
            }
        }
        return Float.NaN
    }

    private fun readPackedTopTargets(
        offsetsPos: Int,
        targetsPos: Int,
        idx: Int,
        outWordIds: IntArray,
        outLogProbs: FloatArray,
    ): Int {
        val start = buf.getInt(offsetsPos + idx * 4)
        val end = buf.getInt(offsetsPos + (idx + 1) * 4)
        val n = min(end - start, min(outWordIds.size, outLogProbs.size))
        for (i in 0 until n) {
            val packed = buf.getInt(targetsPos + (start + i) * 4)
            outWordIds[i] = packed and 0x3FFFF
            outLogProbs[i] = (((packed ushr 18) and 0x3FFF) / 1365.0f) - 12.0f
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
        const val MAGIC_DAWG: Int = 0x47574144
        const val MAGIC_PHON: Int = 0x4E4F4850

        const val EXT_HAS_DAWG: Int = 0x01
        const val EXT_HAS_PHON: Int = 0x02

        const val LANG_EN: Int = 0
        const val LANG_RU: Int = 1
        const val LANG_ET: Int = 2

        const val FLAG_PROPER_NOUN: Int = 0x01
        const val FLAG_HAS_FOLDED_CHARS: Int = 0x02
        const val FLAG_UNAMBIGUOUS_FOLD: Int = 0x04

        private const val WORD_CACHE_SIZE: Int = 2048
        private const val MISSING_PHON_4GRAM_LOG_PROB: Float = -8.8f

        fun align4(size: Int): Int = (size + 3) and 3.inv()

        fun align4Long(size: Long): Long = (size + 3L) and 3L.inv()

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
