package dev.vibecoder.lexiskeyboard

data class RectBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun contains(x: Float, y: Float): Boolean = x >= left && x <= right && y >= top && y <= bottom
}

data class PlacedKey(
    val id: Int,
    val rowIndex: Int,
    val colIndex: Int,
    val spec: KeySpec,
    val drawRect: RectBox,
    val hitRect: RectBox,
)

object LayoutEngine {

    fun computeKeys(
        rows: List<RowSpec>,
        totalWidthPx: Float,
        density: Float,
        topOffsetDp: Float = Theme.TOP_BAR_HEIGHT_DP,
    ): List<PlacedKey> {
        if (rows.isEmpty() || totalWidthPx <= 0f || density <= 0f) return emptyList()

        val placed = ArrayList<PlacedKey>(50)
        val topOffsetPx = topOffsetDp * density
        val topPadPx = Theme.PADDING_TOP_DP * density
        val bottomPadPx = Theme.PADDING_BOTTOM_DP * density
        val rowGapPx = Theme.ROW_GAP_DP * density
        var y = topOffsetPx + topPadPx
        var nextId = 0

        for (rIndex in rows.indices) {
            val row = rows[rIndex]
            val rowHeightPx = row.heightDp * density
            val drawTop = y
            val drawBottom = y + rowHeightPx

            // Vertical hit bounds absorb half the vertical gap above/below (respecting top bar boundary)
            val hitTop = if (rIndex == 0) topOffsetPx else drawTop - rowGapPx * 0.5f
            val hitBottom = if (rIndex == rows.lastIndex) {
                drawBottom + bottomPadPx
            } else {
                drawBottom + rowGapPx * 0.5f
            }

            val keys = row.keys
            if (keys.isNotEmpty()) {
                val insetPx = row.sideInsetDp * density
                val baseGapPx = row.keyGapDp * density
                val extraGapsPx = keys.indices.sumOf { i ->
                    var extra = 0.0
                    if (i > 0) extra += keys[i].extraGapLeftDp * density
                    if (i < keys.lastIndex) extra += keys[i].extraGapRightDp * density
                    extra
                }.toFloat()
                val totalGapsPx = baseGapPx * (keys.size - 1) + extraGapsPx
                val usableWidth = (totalWidthPx - 2f * insetPx - totalGapsPx).coerceAtLeast(1f)
                val totalWeight = keys.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(1f)

                val drawLefts = FloatArray(keys.size)
                val drawRights = FloatArray(keys.size)
                var x = insetPx
                for (cIndex in keys.indices) {
                    val key = keys[cIndex]
                    if (cIndex > 0) {
                        x += baseGapPx +
                            keys[cIndex - 1].extraGapRightDp * density +
                            key.extraGapLeftDp * density
                    }
                    val keyW = usableWidth * (key.weight / totalWeight)
                    drawLefts[cIndex] = x
                    drawRights[cIndex] = x + keyW
                    x += keyW
                }

                // Horizontal hit bounds partition gaps evenly so there are zero dead zones
                for (cIndex in keys.indices) {
                    val hitLeft = if (cIndex == 0) {
                        0f
                    } else {
                        (drawRights[cIndex - 1] + drawLefts[cIndex]) * 0.5f
                    }
                    val hitRight = if (cIndex == keys.lastIndex) {
                        totalWidthPx
                    } else {
                        (drawRights[cIndex] + drawLefts[cIndex + 1]) * 0.5f
                    }
                    placed.add(
                        PlacedKey(
                            id = nextId++,
                            rowIndex = rIndex,
                            colIndex = cIndex,
                            spec = keys[cIndex],
                            drawRect = RectBox(drawLefts[cIndex], drawTop, drawRights[cIndex], drawBottom),
                            hitRect = RectBox(hitLeft, hitTop, hitRight, hitBottom),
                        )
                    )
                }
            }

            y = drawBottom + rowGapPx
        }
        return placed
    }

    fun computeTopBarCenterStrip(
        totalWidthPx: Float,
        density: Float,
        hasLeftAction: Boolean = false,
        hasRightHistory: Boolean = true,
        hasCompactPaste: Boolean = false,
    ): RectBox {
        val barH = Theme.TOP_BAR_HEIGHT_DP * density
        val slotW = Theme.TOP_BAR_SLOT_WIDTH_DP * density
        val sidePad = 2f * density
        val outerEdgePad = 6f * density

        val stripLeft = if (hasLeftAction) {
            sidePad + slotW + 4f * density
        } else {
            outerEdgePad
        }

        val rawRight = when {
            hasRightHistory && hasCompactPaste -> {
                val pasteBox = computeCompactPasteRect(totalWidthPx, density, hasRightHistory = true)
                pasteBox.left - 5f * density
            }
            hasRightHistory -> {
                val clipboardLeft = totalWidthPx - sidePad - slotW
                clipboardLeft - 4f * density
            }
            hasCompactPaste -> {
                val pasteBox = computeCompactPasteRect(totalWidthPx, density, hasRightHistory = false)
                pasteBox.left - 5f * density
            }
            else -> totalWidthPx - outerEdgePad
        }

        val stripRight = rawRight.coerceAtLeast(stripLeft)
        return RectBox(stripLeft, 0f, stripRight, barH)
    }

    fun computeCompactPasteRect(
        totalWidthPx: Float,
        density: Float,
        hasRightHistory: Boolean,
    ): RectBox {
        val barH = Theme.TOP_BAR_HEIGHT_DP * density
        val pillH = Theme.TOP_BAR_PILL_HEIGHT_DP * density
        val pillW = Theme.TOP_BAR_COMPACT_PASTE_WIDTH_DP * density
        val pillTop = (barH - pillH) * 0.5f
        val rightEdge = if (hasRightHistory) {
            val clipboardLeft = totalWidthPx - 2f * density - Theme.TOP_BAR_SLOT_WIDTH_DP * density
            clipboardLeft - 2f * density
        } else {
            totalWidthPx - 6f * density
        }
        val leftEdge = (rightEdge - pillW).coerceAtLeast(0f)
        return RectBox(leftEdge, pillTop, rightEdge, pillTop + pillH)
    }

    data class TopBarLayoutResult(
        val showLeftAi: Boolean,
        val showRightHistory: Boolean,
        val showCompactPaste: Boolean,
        val showCenteredPaste: Boolean,
        val stripRect: RectBox,
        val resolvedTextSizeDp: Float,
        val slotLeftsPx: FloatArray,
        val slotRightsPx: FloatArray,
        val contentWidthPx: Float,
        val defaultScrollXPx: Float,
        val maxScrollXPx: Float,
        val globeActions: List<GlobeAction>,
    )

    fun resolveTopBarLayout(
        totalWidthPx: Float,
        density: Float,
        wordSuggestionsVisible: Boolean,
        inlineAutofillVisible: Boolean,
        clipboardPanelVisible: Boolean,
        quickPasteAvailable: Boolean,
        aiState: AiProofreadUiState,
        centerIndex: Int,
        textWidthsAtMaxPx: FloatArray,
        textWidthsAtMinPx: FloatArray,
        aiLatchedHidden: Boolean = false,
        historyLatchedHidden: Boolean = false,
    ): TopBarLayoutResult {
        if (clipboardPanelVisible) {
            val strip = computeTopBarCenterStrip(
                totalWidthPx = totalWidthPx,
                density = density,
                hasLeftAction = false,
                hasRightHistory = true,
                hasCompactPaste = false,
            )
            return TopBarLayoutResult(
                showLeftAi = false,
                showRightHistory = true,
                showCompactPaste = false,
                showCenteredPaste = false,
                stripRect = strip,
                resolvedTextSizeDp = Theme.TEXT_SUGGESTION_DP,
                slotLeftsPx = EMPTY_FLOATS,
                slotRightsPx = EMPTY_FLOATS,
                contentWidthPx = 0f,
                defaultScrollXPx = 0f,
                maxScrollXPx = 0f,
                globeActions = listOf(GlobeAction.SETTINGS),
            )
        }

        val count = textWidthsAtMaxPx.size.coerceAtMost(textWidthsAtMinPx.size)
        if (!wordSuggestionsVisible || count <= 0) {
            val showLeftAi = aiState != AiProofreadUiState.HIDDEN
            val showRightHistory = true
            val strip = computeTopBarCenterStrip(
                totalWidthPx = totalWidthPx,
                density = density,
                hasLeftAction = showLeftAi,
                hasRightHistory = showRightHistory,
                hasCompactPaste = false,
            )
            return TopBarLayoutResult(
                showLeftAi = showLeftAi,
                showRightHistory = showRightHistory,
                showCompactPaste = false,
                showCenteredPaste = !inlineAutofillVisible && quickPasteAvailable,
                stripRect = strip,
                resolvedTextSizeDp = Theme.TEXT_SUGGESTION_DP,
                slotLeftsPx = EMPTY_FLOATS,
                slotRightsPx = EMPTY_FLOATS,
                contentWidthPx = 0f,
                defaultScrollXPx = 0f,
                maxScrollXPx = 0f,
                globeActions = buildGlobeActions(aiState, showLeftAi, showRightHistory),
            )
        }

        // Priority 1: compact Quick-Paste pill stays visible alongside word suggestions when fresh clip exists
        val showCompactPaste = quickPasteAvailable
        val aiPinned = aiState == AiProofreadUiState.LOADING || aiState == AiProofreadUiState.UNDO_AVAILABLE
        var showLeftAi = aiPinned || (aiState == AiProofreadUiState.READY && !aiLatchedHidden)
        var showRightHistory = !historyLatchedHidden

        val padPx = Theme.SUGGESTION_SLOT_H_PAD_DP * density
        val minSlotPx = Theme.SUGGESTION_MIN_SLOT_WIDTH_DP * density
        val natMax = FloatArray(count) { i -> (textWidthsAtMaxPx[i] + padPx).coerceAtLeast(minSlotPx) }
        val natMin = FloatArray(count) { i -> (textWidthsAtMinPx[i] + padPx).coerceAtLeast(minSlotPx) }
        val sumMax = natMax.sum()
        val sumMin = natMin.sum()

        var strip = computeTopBarCenterStrip(totalWidthPx, density, showLeftAi, showRightHistory, showCompactPaste)
        if (sumMax > strip.width) {
            // Priority 3 hides first: ✨ AI Proofread (unless pinned in LOADING / UNDO_AVAILABLE)
            if (showLeftAi && !aiPinned) {
                showLeftAi = false
                strip = computeTopBarCenterStrip(totalWidthPx, density, false, showRightHistory, showCompactPaste)
            }
            // Priority 2 hides next: Clipboard History
            if (sumMax > strip.width && showRightHistory) {
                showRightHistory = false
                strip = computeTopBarCenterStrip(totalWidthPx, density, showLeftAi, false, showCompactPaste)
            }
        }

        val availW = strip.width.coerceAtLeast(1f)
        val slotWidths = FloatArray(count)
        val resolvedTextSizeDp: Float

        if (sumMax <= availW) {
            resolvedTextSizeDp = Theme.TEXT_SUGGESTION_DP
            distributeFittingWidths(natMax, sumMax, availW, centerIndex, slotWidths)
        } else if (sumMin <= availW) {
            val denom = (sumMax - sumMin).coerceAtLeast(0.01f)
            val t = ((availW - sumMin) / denom).coerceIn(0f, 1f)
            resolvedTextSizeDp = Theme.TEXT_SUGGESTION_MIN_DP +
                t * (Theme.TEXT_SUGGESTION_DP - Theme.TEXT_SUGGESTION_MIN_DP)
            val interp = FloatArray(count) { i -> natMin[i] + t * (natMax[i] - natMin[i]) }
            val interpSum = interp.sum()
            distributeFittingWidths(interp, interpSum, availW, centerIndex, slotWidths)
        } else {
            resolvedTextSizeDp = Theme.TEXT_SUGGESTION_MIN_DP
            for (i in 0 until count) {
                slotWidths[i] = natMin[i]
            }
        }

        val slotLefts = FloatArray(count)
        val slotRights = FloatArray(count)
        var cursor = 0f
        for (i in 0 until count) {
            slotLefts[i] = cursor
            cursor += slotWidths[i]
            slotRights[i] = cursor
        }
        val contentW = cursor
        val maxScrollX = (contentW - availW).coerceAtLeast(0f)
        val defaultScrollX = if (maxScrollX <= 0f) {
            0f
        } else {
            val safeCenter = centerIndex.coerceIn(0, count - 1)
            val pLeft = slotLefts[safeCenter]
            val pRight = slotRights[safeCenter]
            val pWidth = pRight - pLeft
            val rawIdeal = if (pWidth > availW) {
                pLeft
            } else {
                (pLeft + pRight) * 0.5f - availW * 0.5f
            }
            rawIdeal.coerceIn(0f, maxScrollX)
        }

        return TopBarLayoutResult(
            showLeftAi = showLeftAi,
            showRightHistory = showRightHistory,
            showCompactPaste = showCompactPaste,
            showCenteredPaste = false,
            stripRect = strip,
            resolvedTextSizeDp = resolvedTextSizeDp,
            slotLeftsPx = slotLefts,
            slotRightsPx = slotRights,
            contentWidthPx = contentW,
            defaultScrollXPx = defaultScrollX,
            maxScrollXPx = maxScrollX,
            globeActions = buildGlobeActions(aiState, showLeftAi, showRightHistory),
        )
    }

    private fun buildGlobeActions(
        aiState: AiProofreadUiState,
        showLeftAi: Boolean,
        showRightHistory: Boolean,
    ): List<GlobeAction> = buildList(3) {
        add(GlobeAction.SETTINGS)
        if (!showRightHistory) {
            add(GlobeAction.CLIPBOARD_HISTORY)
        }
        if (aiState == AiProofreadUiState.READY && !showLeftAi) {
            add(GlobeAction.AI_PROOFREAD)
        }
    }

    private fun distributeFittingWidths(
        natural: FloatArray,
        naturalSum: Float,
        availW: Float,
        centerIndex: Int,
        outWidths: FloatArray,
    ) {
        val count = natural.size
        when (count) {
            1 -> outWidths[0] = availW
            2 -> {
                val w0Weight = if (centerIndex == 1) 0.46f else 0.50f
                val w1Weight = 1f - w0Weight
                val base0 = availW * w0Weight
                val base1 = availW * w1Weight
                if (natural[0] <= base0 && natural[1] <= base1) {
                    outWidths[0] = base0
                    outWidths[1] = base1
                } else {
                    val slack = (availW - naturalSum).coerceAtLeast(0f)
                    outWidths[0] = natural[0] + slack * w0Weight
                    outWidths[1] = (availW - outWidths[0]).coerceAtLeast(natural[1])
                }
            }
            else -> {
                val weights = floatArrayOf(0.32f, 0.36f, 0.32f)
                val fitsBaseline = (0 until count).all { i -> natural[i] <= availW * weights[i] }
                if (fitsBaseline) {
                    outWidths[0] = availW * weights[0]
                    outWidths[1] = availW * weights[1]
                    outWidths[2] = availW - outWidths[0] - outWidths[1]
                } else {
                    val slack = (availW - naturalSum).coerceAtLeast(0f)
                    var used = 0f
                    for (i in 0 until count - 1) {
                        val w = natural[i] + slack * weights[i]
                        outWidths[i] = w
                        used += w
                    }
                    outWidths[count - 1] = (availW - used).coerceAtLeast(natural[count - 1])
                }
            }
        }
    }

    private val EMPTY_FLOATS = FloatArray(0)

    fun findKeyAt(keys: List<PlacedKey>, x: Float, y: Float): PlacedKey? {
        for (key in keys) {
            if (key.hitRect.contains(x, y)) return key
        }
        return null
    }
}
