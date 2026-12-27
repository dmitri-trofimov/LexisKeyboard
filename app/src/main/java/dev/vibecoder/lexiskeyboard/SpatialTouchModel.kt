package dev.vibecoder.lexiskeyboard

import kotlin.math.hypot
import kotlin.math.min

/**
 * Spatial 2D touch-coordinate model computed directly from Lexis Keyboard's exact 5-row
 * `QWERTY` and `ЙЦУКЕН` key geometry ([Layouts] + [LayoutEngine]).
 *
 * Each typed character records not just a discrete char, but continuous substitution costs to
 * every key on the layout based on the Euclidean distance (in key-width units) from the actual
 * touch `(x, y)` to neighboring key centers.
 */
class SpatialTouchModel(
    val language: Language,
) {
    data class KeyCenter(
        val baseChar: Char,
        val centerX: Float,
        val centerY: Float,
        val width: Float,
        val height: Float,
    )

    data class TapSample(
        val typedChar: Char,
        val wasUpperCase: Boolean,
        /** Normalized touch X in `[0, REF_WIDTH]`, or `-1f` if synthesized without touch coords. */
        val normX: Float,
        /** Normalized touch Y in `[0, REF_HEIGHT]`, or `-1f` if synthesized without touch coords. */
        val normY: Float,
    )

    private val keyCenters: List<KeyCenter>
    private val byChar: Map<Char, KeyCenter>
    private val avgKeyWidth: Float

    init {
        val rows = Layouts.buildRows(language, KeyboardPage.LETTERS, ShiftState.LOWER)
        val placed = LayoutEngine.computeKeys(rows, REF_WIDTH, density = 1f)
        val centers = ArrayList<KeyCenter>(36)
        var widthSum = 0f
        for (pk in placed) {
            if (pk.spec.style == KeyStyle.CHARACTER && pk.spec.label.length == 1) {
                val ch = pk.spec.label[0].lowercaseChar()
                centers.add(
                    KeyCenter(
                        baseChar = ch,
                        centerX = pk.drawRect.centerX,
                        centerY = pk.drawRect.centerY,
                        width = pk.drawRect.width,
                        height = pk.drawRect.height,
                    ),
                )
                widthSum += pk.drawRect.width
            }
        }
        keyCenters = centers
        byChar = centers.associateBy { it.baseChar }
        avgKeyWidth = if (centers.isNotEmpty()) widthSum / centers.size else 34f
    }

    fun createTap(
        typedText: String,
        touchXPx: Float = -1f,
        touchYPx: Float = -1f,
        viewWidthPx: Float = 0f,
        density: Float = 1f,
        viewHeightPx: Float = 0f,
        topBarHeightPx: Float = 0f,
    ): TapSample? {
        if (typedText.length != 1) return null
        val rawCh = typedText[0]
        if (!rawCh.isLetter() && rawCh != '\'') return null
        val isUpper = rawCh.isUpperCase()
        if (touchXPx >= 0f && touchYPx >= 0f && viewWidthPx > 0f && density > 0f) {
            val scaleX = REF_WIDTH / viewWidthPx
            val normX = touchXPx * scaleX
            val normY = if (viewHeightPx > topBarHeightPx && topBarHeightPx > 0f) {
                val keypadSpanPx = (viewHeightPx - topBarHeightPx).coerceAtLeast(1f)
                Theme.TOP_BAR_HEIGHT_DP + ((touchYPx - topBarHeightPx) / keypadSpanPx) * Theme.KEYPAD_HEIGHT_DP
            } else {
                touchYPx / density
            }
            return TapSample(rawCh, isUpper, normX, normY)
        }
        return TapSample(rawCh, isUpper, -1f, -1f)
    }

    /**
     * Computes a substitution penalty array indexed by `lexicon`'s symbol index (`0 until lexicon.alphabetLen`).
     * Exact tapped letter = `0f`, border-adjacent key = `~0.75..1.45f`, distant key = `3.9f`.
     */
    fun computeSymbolCosts(tap: TapSample, lexicon: BinaryLexicon): FloatArray {
        val alphaLen = lexicon.alphabetLen
        val costs = FloatArray(alphaLen) { MAX_SUBSTITUTION_COST }
        val primarySym = lexicon.charToSymbol(tap.typedChar)
        if (primarySym in 0 until alphaLen) {
            costs[primarySym] = 0f
        }

        val anchorX: Float
        val anchorY: Float
        val foldedBase = BinaryLexicon.foldChar(tap.typedChar, lexicon.langCode)
        val knownCenter = byChar[foldedBase]
        if (tap.normX >= 0f && tap.normY >= 0f) {
            anchorX = tap.normX
            anchorY = tap.normY
        } else if (knownCenter != null) {
            anchorX = knownCenter.centerX
            anchorY = knownCenter.centerY
        } else {
            return costs
        }

        for (kc in keyCenters) {
            val sym = lexicon.charToSymbol(kc.baseChar)
            if (sym !in 0 until alphaLen || sym == primarySym) continue
            val dx = (anchorX - kc.centerX) / avgKeyWidth
            // Normalize vertical distance slightly tighter because rows are taller than narrow keys
            val dy = (anchorY - kc.centerY) / (kc.height * 0.92f)
            val dist = hypot(dx, dy)
            val penalty = when {
                dist <= 0.65f -> 0.65f + dist * 0.55f
                dist <= 1.35f -> 0.85f + dist * dist * 0.62f
                dist <= 1.95f -> 1.45f + dist * 0.85f
                else -> MAX_SUBSTITUTION_COST
            }
            costs[sym] = min(costs[sym], penalty)
        }
        return costs
    }

    /**
     * Returns distance from actual touch `(normX, normY)` to the tapped key's own center in
     * key-width units (`0f` = exact center, `~0.5f` = key border), or `-1f` when touch coordinates
     * were not provided.
     */
    fun tapCenterDistance(tap: TapSample): Float {
        if (tap.normX < 0f || tap.normY < 0f) return -1f
        val base = tap.typedChar.lowercaseChar()
        val kc = byChar[base] ?: byChar[if (base == 'ё') 'е' else base] ?: return -1f
        val dx = (tap.normX - kc.centerX) / avgKeyWidth
        val dy = (tap.normY - kc.centerY) / (kc.height * 0.92f)
        return hypot(dx, dy)
    }

    companion object {
        const val REF_WIDTH: Float = 411.4f
        const val MAX_SUBSTITUTION_COST: Float = 3.9f
    }
}
