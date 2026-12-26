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
        voiceAvailable: Boolean,
    ): RectBox {
        val barH = Theme.TOP_BAR_HEIGHT_DP * density
        val slotW = Theme.TOP_BAR_SLOT_WIDTH_DP * density
        val sidePad = 2f * density
        val settingsRight = sidePad + slotW
        val rightSlotsWidth = if (voiceAvailable) 2f * slotW else slotW
        val clipboardLeft = totalWidthPx - sidePad - rightSlotsWidth
        val stripLeft = settingsRight + 4f * density
        val stripRight = (clipboardLeft - 4f * density).coerceAtLeast(stripLeft)
        return RectBox(stripLeft, 0f, stripRight, barH)
    }

    fun findKeyAt(keys: List<PlacedKey>, x: Float, y: Float): PlacedKey? {
        for (key in keys) {
            if (key.hitRect.contains(x, y)) return key
        }
        return null
    }
}
