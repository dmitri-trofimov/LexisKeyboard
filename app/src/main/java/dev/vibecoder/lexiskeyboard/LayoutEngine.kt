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
    val spec: KeySpec,
    val drawRect: RectBox,
    val hitRect: RectBox,
)

object LayoutEngine {

    fun computeKeys(
        rows: List<RowSpec>,
        totalWidthPx: Float,
        density: Float,
        metrics: KeyboardMetrics = Theme.PHONE_NORMAL_METRICS,
    ): List<PlacedKey> {
        if (rows.isEmpty() || totalWidthPx <= 0f || density <= 0f) return emptyList()

        val placed = ArrayList<PlacedKey>(50)
        val topOffsetPx = metrics.topBarHeightDp * density
        val topPadPx = metrics.paddingTopDp * density
        val bottomPadPx = metrics.paddingBottomDp * density
        val rowGapPx = metrics.rowGapDp * density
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

    /**
     * Computes the available horizontal strip for Android 11+ system inline autofill pills
     * to the left of the collapsed right-anchored `( ‹ )` tools capsule.
     */
    fun computeTopBarAutofillStrip(
        totalWidthPx: Float,
        density: Float,
        metrics: KeyboardMetrics = Theme.PHONE_NORMAL_METRICS,
    ): RectBox {
        val barTop = metrics.paddingTopDp * density
        val barBottom = metrics.topBarHeightDp * density
        val edge = metrics.topBarEdgeMarginDp * density
        val toggleW = metrics.topBarCapsuleToggleWidthDp * density
        val stripLeft = edge
        val stripRight = (totalWidthPx - edge - toggleW - 6f * density).coerceAtLeast(stripLeft)
        return RectBox(stripLeft, barTop, stripRight, barBottom)
    }

    fun computeCompactPasteRect(
        density: Float,
        metrics: KeyboardMetrics = Theme.PHONE_NORMAL_METRICS,
        leftEdgePx: Float = metrics.topBarEdgeMarginDp * density,
    ): RectBox {
        val pillH = metrics.topBarPillHeightDp * density
        val pillW = metrics.topBarCompactPasteWidthDp * density
        val pillTop = metrics.topBarVisualTopDp * density
        return RectBox(leftEdgePx, pillTop, leftEdgePx + pillW, pillTop + pillH)
    }

    data class PlacedTopBarTool(
        val tool: ToolbarTool,
        val rect: RectBox,
    )

    data class TopBarLayoutResult(
        /** Right-anchored tools capsule pill bounds in its collapsed state (or idle full capsule). */
        val capsuleCollapsedRect: RectBox,
        /** Right-anchored tools capsule pill bounds in its expanded state. */
        val capsuleExpandedRect: RectBox,
        /** True when the capsule is collapsible (during word suggestions or inline autofill). */
        val isCollapsible: Boolean,
        /** Right-edge toggle button rect inside the capsule when [isCollapsible] is true. */
        val toggleRect: RectBox?,
        /** Tools positioned inside the expanded/idle right capsule (left-to-right). */
        val capsuleTools: List<PlacedTopBarTool>,
        /** Optional pinned far-left AI tool rect when `LOADING` or `UNDO_AVAILABLE` during suggestions. */
        val pinnedLeftAiRect: RectBox?,
        /** True when word suggestions are active (rendered beneath the sliding overlay when expanded). */
        val showSuggestions: Boolean,
        /** True when active selection Copy / Cut pills are shown in the center strip. */
        val showSelectionActions: Boolean = false,
        /** Bounds of the active selection Copy pill when [showSelectionActions] is true. */
        val copyRect: RectBox? = null,
        /** Bounds of the active selection Cut pill when [showSelectionActions] is true. */
        val cutRect: RectBox? = null,
        /** True when compact left-side Quick-Paste icon pill should show alongside suggestions. */
        val showCompactPaste: Boolean,
        /** True when full left-side Quick-Paste capsule should show while idle. */
        val showIdlePaste: Boolean,
        /** Available left-side strip rect (suggestions when typing, or idle paste space). */
        val stripRect: RectBox,
        val resolvedTextSizeDp: Float,
        val slotLeftsPx: FloatArray,
        val slotRightsPx: FloatArray,
        val defaultScrollXPx: Float,
        val maxScrollXPx: Float,
    )

    fun resolveTopBarLayout(
        totalWidthPx: Float,
        density: Float,
        wordSuggestionsVisible: Boolean,
        inlineAutofillVisible: Boolean,
        clipboardPanelVisible: Boolean,
        templatesPanelVisible: Boolean = false,
        templatesAvailable: Boolean = true,
        addWordAvailable: Boolean = false,
        selectionActionsVisible: Boolean = false,
        copyPillWidthPx: Float = 0f,
        cutPillWidthPx: Float = 0f,
        quickPasteAvailable: Boolean,
        voiceInputAvailable: Boolean,
        aiState: AiProofreadUiState,
        centerIndex: Int,
        textWidthsAtMaxPx: FloatArray,
        textWidthsAtMinPx: FloatArray,
        metrics: KeyboardMetrics = Theme.PHONE_NORMAL_METRICS,
    ): TopBarLayoutResult {
        val barH = metrics.topBarHeightDp * density
        val pillH = metrics.topBarPillHeightDp * density
        val pillTop = metrics.topBarVisualTopDp * density
        val pillBottom = pillTop + pillH
        val edge = metrics.topBarEdgeMarginDp * density
        val toolW = metrics.topBarCapsuleToolWidthDp * density
        val toggleW = metrics.topBarCapsuleToggleWidthDp * density
        val hPad = Theme.TOP_BAR_CAPSULE_HPAD_DP * density
        val divGap = Theme.TOP_BAR_CAPSULE_DIVIDER_GAP_DP * density

        val panelOpen = clipboardPanelVisible || templatesPanelVisible
        val count = textWidthsAtMaxPx.size.coerceAtMost(textWidthsAtMinPx.size).coerceAtMost(3)
        val hasSuggestions = !panelOpen && wordSuggestionsVisible && count > 0
        val showSelection = !panelOpen && !hasSuggestions && selectionActionsVisible
        val aiPinnedLeft = (hasSuggestions &&
            (aiState == AiProofreadUiState.LOADING || aiState == AiProofreadUiState.UNDO_AVAILABLE)) ||
            (showSelection && aiState != AiProofreadUiState.HIDDEN)

        // Build right-anchored capsule tools in consistent left-to-right order
        val capsuleToolTypes = ArrayList<ToolbarTool>(6)
        capsuleToolTypes.add(ToolbarTool.SETTINGS)
        if (!panelOpen && addWordAvailable) {
            capsuleToolTypes.add(ToolbarTool.ADD_TO_DICTIONARY)
        }
        if (!panelOpen && aiState != AiProofreadUiState.HIDDEN && !aiPinnedLeft) {
            capsuleToolTypes.add(ToolbarTool.AI_PROOFREAD)
        }
        capsuleToolTypes.add(ToolbarTool.CLIPBOARD_HISTORY)
        if (templatesAvailable) {
            capsuleToolTypes.add(ToolbarTool.TEMPLATES)
        }
        if (voiceInputAvailable) {
            capsuleToolTypes.add(ToolbarTool.VOICE_INPUT)
        }

        val capsuleRight = totalWidthPx - edge

        // Mode 1: Idle (no active word suggestions, selection actions, or inline autofill) or sub-panel open
        // Tools capsule stays permanently open on the right; idle Quick-Paste docks on the left.
        if (!hasSuggestions && !inlineAutofillVisible && !showSelection) {
            val capsuleW = hPad * 2f + capsuleToolTypes.size * toolW
            val capsuleLeft = (capsuleRight - capsuleW).coerceAtLeast(edge)
            val capsuleRect = RectBox(capsuleLeft, pillTop, capsuleRight, pillBottom)
            val placedTools = capsuleToolTypes.mapIndexed { idx, tool ->
                val tLeft = capsuleLeft + hPad + idx * toolW
                PlacedTopBarTool(tool, RectBox(tLeft, 0f, tLeft + toolW, barH))
            }
            val leftStripRight = (capsuleLeft - 8f * density).coerceAtLeast(edge)
            val strip = RectBox(edge, 0f, leftStripRight, barH)
            return TopBarLayoutResult(
                capsuleCollapsedRect = capsuleRect,
                capsuleExpandedRect = capsuleRect,
                isCollapsible = false,
                toggleRect = null,
                capsuleTools = placedTools,
                pinnedLeftAiRect = null,
                showSuggestions = false,
                showSelectionActions = false,
                copyRect = null,
                cutRect = null,
                showCompactPaste = false,
                showIdlePaste = !panelOpen && quickPasteAvailable,
                stripRect = strip,
                resolvedTextSizeDp = metrics.textSuggestionDp,
                slotLeftsPx = EMPTY_FLOATS,
                slotRightsPx = EMPTY_FLOATS,
                defaultScrollXPx = 0f,
                maxScrollXPx = 0f,
            )
        }

        // Collapsible capsule geometry (shared by Selection Actions, Inline Autofill, and Word Suggestions)
        val collapsedLeft = (capsuleRight - toggleW).coerceAtLeast(edge)
        val collapsedRect = RectBox(collapsedLeft, pillTop, capsuleRight, pillBottom)
        val toggleRect = RectBox(collapsedLeft, 0f, capsuleRight, barH)

        val expandedW = hPad + capsuleToolTypes.size * toolW + divGap + toggleW
        val expandedLeft = (capsuleRight - expandedW).coerceAtLeast(edge)
        val expandedRect = RectBox(expandedLeft, pillTop, capsuleRight, pillBottom)
        val placedTools = capsuleToolTypes.mapIndexed { idx, tool ->
            val tLeft = expandedLeft + hPad + idx * toolW
            PlacedTopBarTool(tool, RectBox(tLeft, 0f, tLeft + toolW, barH))
        }

        // Mode 2A: Active text selection — Copy / Cut pills centered between optional left ✨/Paste and ( ‹ )
        if (showSelection) {
            val pinnedAiRect = if (aiPinnedLeft) {
                RectBox(edge, 0f, edge + toggleW, barH)
            } else {
                null
            }
            val showCompactPaste = quickPasteAvailable
            val stripLeft = when {
                pinnedAiRect != null && showCompactPaste -> {
                    val pasteBox = computeCompactPasteRect(density, metrics, leftEdgePx = pinnedAiRect.right + 4f * density)
                    pasteBox.right + 6f * density
                }
                pinnedAiRect != null -> pinnedAiRect.right + 6f * density
                showCompactPaste -> {
                    val pasteBox = computeCompactPasteRect(density, metrics, leftEdgePx = edge)
                    pasteBox.right + 6f * density
                }
                else -> edge
            }
            val stripRight = (collapsedLeft - 6f * density).coerceAtLeast(stripLeft)
            val strip = RectBox(stripLeft, 0f, stripRight, barH)
            val pillGap = 6f * density
            val availW = strip.width.coerceAtLeast(0f)
            val rawCopyW = copyPillWidthPx.coerceAtLeast(48f * density)
            val rawCutW = cutPillWidthPx.coerceAtLeast(48f * density)
            val copyW: Float
            val cutW: Float
            if (rawCopyW + pillGap + rawCutW <= availW) {
                copyW = rawCopyW
                cutW = rawCutW
            } else {
                val usable = (availW - pillGap).coerceAtLeast(0f)
                val ratio = rawCopyW / (rawCopyW + rawCutW).coerceAtLeast(1f)
                copyW = usable * ratio
                cutW = usable - copyW
            }
            val groupW = copyW + pillGap + cutW
            val groupLeft = stripLeft + ((availW - groupW) * 0.5f).coerceAtLeast(0f)
            val copyBox = RectBox(groupLeft, pillTop, groupLeft + copyW, pillBottom)
            val cutBox = RectBox(copyBox.right + pillGap, pillTop, copyBox.right + pillGap + cutW, pillBottom)
            return TopBarLayoutResult(
                capsuleCollapsedRect = collapsedRect,
                capsuleExpandedRect = expandedRect,
                isCollapsible = true,
                toggleRect = toggleRect,
                capsuleTools = placedTools,
                pinnedLeftAiRect = pinnedAiRect,
                showSuggestions = false,
                showSelectionActions = true,
                copyRect = copyBox,
                cutRect = cutBox,
                showCompactPaste = showCompactPaste,
                showIdlePaste = false,
                stripRect = strip,
                resolvedTextSizeDp = metrics.textSuggestionDp,
                slotLeftsPx = EMPTY_FLOATS,
                slotRightsPx = EMPTY_FLOATS,
                defaultScrollXPx = 0f,
                maxScrollXPx = 0f,
            )
        }

        // Mode 2B: System Inline Autofill active (no word suggestions)
        if (!hasSuggestions) {
            val strip = computeTopBarAutofillStrip(totalWidthPx, density, metrics)
            return TopBarLayoutResult(
                capsuleCollapsedRect = collapsedRect,
                capsuleExpandedRect = expandedRect,
                isCollapsible = true,
                toggleRect = toggleRect,
                capsuleTools = placedTools,
                pinnedLeftAiRect = null,
                showSuggestions = false,
                showCompactPaste = false,
                showIdlePaste = false,
                stripRect = strip,
                resolvedTextSizeDp = metrics.textSuggestionDp,
                slotLeftsPx = EMPTY_FLOATS,
                slotRightsPx = EMPTY_FLOATS,
                defaultScrollXPx = 0f,
                maxScrollXPx = 0f,
            )
        }

        // Mode 3: Word Suggestions active — suggestions span the left/center strip beneath the
        // right-anchored collapsible capsule (Overlay Glide slides the capsule over the right edge).
        val pinnedAiRect = if (aiPinnedLeft) {
            RectBox(2f * density, 0f, 2f * density + Theme.TOP_BAR_SLOT_WIDTH_DP * density, barH)
        } else {
            null
        }
        val showCompactPaste = quickPasteAvailable
        val stripLeft = when {
            pinnedAiRect != null && showCompactPaste -> {
                val pasteBox = computeCompactPasteRect(density, metrics, leftEdgePx = pinnedAiRect.right + 2f * density)
                pasteBox.right + 5f * density
            }
            pinnedAiRect != null -> pinnedAiRect.right + 4f * density
            showCompactPaste -> {
                val pasteBox = computeCompactPasteRect(density, metrics, leftEdgePx = edge)
                pasteBox.right + 5f * density
            }
            else -> edge
        }
        val stripRight = (collapsedLeft - 6f * density).coerceAtLeast(stripLeft)
        val strip = RectBox(stripLeft, 0f, stripRight, barH)

        val padPx = Theme.SUGGESTION_SLOT_H_PAD_DP * density
        val minSlotPx = Theme.SUGGESTION_MIN_SLOT_WIDTH_DP * density
        val natMax = FloatArray(count) { i -> (textWidthsAtMaxPx[i] + padPx).coerceAtLeast(minSlotPx) }
        val natMin = FloatArray(count) { i -> (textWidthsAtMinPx[i] + padPx).coerceAtLeast(minSlotPx) }
        val sumMax = natMax.sum()
        val sumMin = natMin.sum()

        val availW = strip.width.coerceAtLeast(1f)
        val slotWidths = FloatArray(count)
        val resolvedTextSizeDp: Float

        if (sumMax <= availW) {
            resolvedTextSizeDp = metrics.textSuggestionDp
            distributeFittingWidths(natMax, sumMax, availW, centerIndex, slotWidths)
        } else if (sumMin <= availW) {
            val denom = (sumMax - sumMin).coerceAtLeast(0.01f)
            val t = ((availW - sumMin) / denom).coerceIn(0f, 1f)
            resolvedTextSizeDp = metrics.textSuggestionMinDp +
                t * (metrics.textSuggestionDp - metrics.textSuggestionMinDp)
            val interp = FloatArray(count) { i -> natMin[i] + t * (natMax[i] - natMin[i]) }
            val interpSum = interp.sum()
            distributeFittingWidths(interp, interpSum, availW, centerIndex, slotWidths)
        } else {
            resolvedTextSizeDp = metrics.textSuggestionMinDp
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
            capsuleCollapsedRect = collapsedRect,
            capsuleExpandedRect = expandedRect,
            isCollapsible = true,
            toggleRect = toggleRect,
            capsuleTools = placedTools,
            pinnedLeftAiRect = pinnedAiRect,
            showSuggestions = true,
            showCompactPaste = showCompactPaste,
            showIdlePaste = false,
            stripRect = strip,
            resolvedTextSizeDp = resolvedTextSizeDp,
            slotLeftsPx = slotLefts,
            slotRightsPx = slotRights,
            defaultScrollXPx = defaultScrollX,
            maxScrollXPx = maxScrollX,
        )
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
