package dev.vibecoder.lexiskeyboard

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.PopupWindow
import androidx.core.graphics.withClip
import kotlin.math.roundToInt

class KeyPopupOverlay(private val context: Context) {

    private val density: Float
        get() = context.resources.displayMetrics.density
    private val popupView = PopupCanvasView(context)
    private val popupWindow = PopupWindow(popupView, 1, 1, false).apply {
        isTouchable = false
        isFocusable = false
        isOutsideTouchable = false
        isClippingEnabled = false
        animationStyle = 0
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val anchorLoc = IntArray(2)
    private var contentVisible: Boolean = false
    private val idleDismissRunnable = Runnable {
        if (!contentVisible && popupWindow.isShowing) {
            runCatching { popupWindow.dismiss() }
            lastWindowW = 0
            lastWindowH = 0
        }
    }

    private var resolvedLayout: PopupSpec.ResolvedLayout? = null
    private var selectedRow: Int = NO_SELECTION
    private var selectedCol: Int = NO_SELECTION
    private var popupLeftInAnchor: Float = 0f
    private var popupTopInAnchor: Float = 0f
    private var anchorKeyBottomInAnchor: Float = 0f
    private var pickerOriginYInAnchor: Float = 0f
    private var innerWidthPx: Float = 0f
    private var cellHeightPx: Float = 0f
    private var padPx: Float = 0f
    private var windowTopHeadroomPx: Int = 0
    private var lastWindowX: Int = Int.MIN_VALUE
    private var lastWindowY: Int = Int.MIN_VALUE
    private var lastWindowW: Int = 0
    private var lastWindowH: Int = 0
    private var lastNotifiedShowing: Boolean = false

    private val currentAnchorRect = RectF()
    private var hasCurrentAnchorRect: Boolean = false
    private val animStartRect = RectF()
    private val animTargetRect = RectF()

    private val expandAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = PICKER_UNFURL_DURATION_MS
        interpolator = DecelerateInterpolator(1.5f)
        addUpdateListener { anim ->
            popupView.setExpandProgress(anim.animatedValue as Float)
        }
    }

    var onShowingChanged: ((Boolean) -> Unit)? = null

    val isShowing: Boolean
        get() = contentVisible && popupWindow.isShowing

    fun showTapPreview(anchor: View, keyRect: RectBox, label: String) {
        if (!anchor.isAttachedToWindow || anchor.windowToken == null || anchor.width <= 0) return
        mainHandler.removeCallbacks(idleDismissRunnable)
        expandAnimator.cancel()
        resolvedLayout = null

        val d = density
        val bubbleW = (keyRect.width * 1.24f).coerceAtLeast(46f * d)
        val bubbleH = 56f * d
        val gapAbove = 6f * d
        val margin = 4f * d
        val left = (keyRect.centerX - bubbleW * 0.5f).coerceIn(
            margin,
            (anchor.width - bubbleW - margin).coerceAtLeast(margin),
        )
        val top = keyRect.top - bubbleH - gapAbove
        currentAnchorRect.set(left, top, left + bubbleW, top + bubbleH)
        hasCurrentAnchorRect = true
        contentVisible = true

        if (!ensureFullWidthOverlayWindow(anchor)) {
            contentVisible = false
            return
        }
        popupView.configurePreview(
            label = label,
            boxInAnchor = currentAnchorRect,
            yOffsetPx = windowTopHeadroomPx.toFloat(),
        )
        notifyShowingIfChanged()
    }

    fun showPicker(
        anchor: View,
        keyRect: RectBox,
        spec: PopupSpec,
        originYInAnchor: Float = keyRect.centerY,
        isTextChipPicker: Boolean = false,
    ) {
        if (!anchor.isAttachedToWindow || anchor.windowToken == null || anchor.width <= 0) return
        mainHandler.removeCallbacks(idleDismissRunnable)
        expandAnimator.cancel()

        val d = density
        val maxCols = spec.maxColumnsForSizing()
        padPx = 5f * d
        val marginPx = 4f * d
        val baseCellWidthPx = if (isTextChipPicker) {
            val maxFitPerCell = ((anchor.width - 2f * marginPx - 2f * padPx) / maxCols.coerceAtLeast(1))
                .coerceAtLeast(48f * d)
            popupView.measureTextChipCellWidthPx(spec.rows, d)
                .coerceIn(82f * d, 108f * d)
                .coerceAtMost(maxFitPerCell)
        } else if (maxCols >= 6) {
            ((anchor.width - 20f * d - 2f * padPx) / maxCols).coerceIn(38f * d, 48f * d)
        } else {
            46f * d
        }
        val baseLayout = spec.resolveForKey(
            keyCenterX = keyRect.centerX,
            containerWidth = anchor.width.toFloat(),
            cellWidthPx = baseCellWidthPx,
            padPx = padPx,
            marginPx = marginPx,
        )
        val layout = if (isTextChipPicker && baseLayout.rows.size == 1 && baseLayout.rows[0].size > 1) {
            val cols = baseLayout.rows[0].size
            val cellW = baseLayout.innerWidth / cols
            val anchorCol = kotlin.math.floor((keyRect.centerX - (baseLayout.popupLeft + padPx)) / cellW)
                .toInt()
                .coerceIn(0, cols - 1)
            baseLayout.copy(defaultCol = anchorCol)
        } else {
            baseLayout
        }
        resolvedLayout = layout
        selectedRow = layout.defaultRow
        selectedCol = layout.defaultCol
        innerWidthPx = layout.innerWidth

        val rowCount = layout.rows.size
        cellHeightPx = when {
            isTextChipPicker -> 46f * d
            rowCount > 1 -> 48f * d
            else -> 54f * d
        }

        val popupW = layout.popupWidth.toFloat()
        val popupH = rowCount * cellHeightPx + 2f * padPx
        val gapAbove = 8f * d
        val left = layout.popupLeft
        val top = keyRect.top - popupH - gapAbove

        popupLeftInAnchor = left
        popupTopInAnchor = top
        anchorKeyBottomInAnchor = keyRect.bottom
        pickerOriginYInAnchor = originYInAnchor
        animTargetRect.set(left, top, left + popupW, top + popupH)

        if (hasCurrentAnchorRect && contentVisible && popupWindow.isShowing) {
            animStartRect.set(currentAnchorRect)
        } else {
            val seedHalfW = (keyRect.width * 0.55f).coerceAtLeast(23f * d)
            val seedLeft = (keyRect.centerX - seedHalfW).coerceIn(marginPx, (anchor.width - marginPx - seedHalfW * 2f).coerceAtLeast(marginPx))
            val seedH = if (isTextChipPicker) 46f * d else 54f * d
            val seedBottom = top + popupH
            animStartRect.set(seedLeft, seedBottom - seedH, seedLeft + seedHalfW * 2f, seedBottom)
        }
        currentAnchorRect.set(animTargetRect)
        hasCurrentAnchorRect = true
        contentVisible = true

        if (!ensureFullWidthOverlayWindow(anchor)) {
            contentVisible = false
            resolvedLayout = null
            return
        }
        popupView.configurePicker(
            pickerRows = layout.rows,
            defaultRow = layout.defaultRow,
            defaultCol = layout.defaultCol,
            selectedRow = selectedRow,
            selectedCol = selectedCol,
            startInAnchor = animStartRect,
            targetInAnchor = animTargetRect,
            yOffsetPx = windowTopHeadroomPx.toFloat(),
            innerWidth = innerWidthPx,
            cellHeight = cellHeightPx,
            padding = padPx,
            isTextChipPicker = isTextChipPicker,
        )
        expandAnimator.start()
        notifyShowingIfChanged()
    }

    fun updateSelection(pointerXInAnchor: Float, pointerYInAnchor: Float): Boolean {
        val layout = resolvedLayout ?: return false
        val hit = layout.resolveCell(
            pointerX = pointerXInAnchor,
            pointerY = pointerYInAnchor,
            popupTop = popupTopInAnchor,
            cellHeightPx = cellHeightPx,
            padPx = padPx,
            anchorKeyBottom = anchorKeyBottomInAnchor,
            originY = pickerOriginYInAnchor,
            density = density,
        )
        val newRow = hit?.first ?: NO_SELECTION
        val newCol = hit?.second ?: NO_SELECTION
        if (newRow != selectedRow || newCol != selectedCol) {
            selectedRow = newRow
            selectedCol = newCol
            popupView.updateSelected(selectedRow, selectedCol)
            return newRow != NO_SELECTION && newCol != NO_SELECTION
        }
        return false
    }

    fun selectedText(): String? {
        if (selectedRow < 0 || selectedCol < 0) return null
        return resolvedLayout?.charAt(selectedRow, selectedCol)
    }

    /**
     * Hides the drawn preview/picker immediately while keeping the non-touchable overlay window
     * warm for [IDLE_WINDOW_DISMISS_MS] so rapid typing never thrashes WindowManager add/remove IPCs.
     */
    fun hide() {
        expandAnimator.cancel()
        resolvedLayout = null
        hasCurrentAnchorRect = false
        if (contentVisible) {
            contentVisible = false
            popupView.clear()
        }
        notifyShowingIfChanged()
        mainHandler.removeCallbacks(idleDismissRunnable)
        if (popupWindow.isShowing) {
            mainHandler.postDelayed(idleDismissRunnable, IDLE_WINDOW_DISMISS_MS)
        }
    }

    fun dismiss() {
        mainHandler.removeCallbacks(idleDismissRunnable)
        expandAnimator.cancel()
        resolvedLayout = null
        hasCurrentAnchorRect = false
        contentVisible = false
        popupView.clear()
        if (popupWindow.isShowing) {
            runCatching { popupWindow.dismiss() }
        }
        lastWindowW = 0
        lastWindowH = 0
        notifyShowingIfChanged()
    }

    /**
     * Keeps a single non-touchable full-width overlay window anchored over [anchor] while a key is
     * held so Android's WindowManager never interpolates asymmetric top-left `(x, y)` relocations
     * when morphing a key's tap-preview bubble into a multi-column picker.
     */
    private fun ensureFullWidthOverlayWindow(anchor: View): Boolean {
        val headroom = (TOP_HEADROOM_DP * density).roundToInt()
        windowTopHeadroomPx = headroom

        anchor.getLocationInWindow(anchorLoc)
        val winX = anchorLoc[0]
        val winY = anchorLoc[1] - headroom
        val winW = anchor.width
        val winH = (anchor.height + headroom).coerceAtLeast(1)

        val ok = runCatching {
            if (popupWindow.isShowing) {
                if (winX != lastWindowX || winY != lastWindowY || winW != lastWindowW || winH != lastWindowH) {
                    popupWindow.update(winX, winY, winW, winH)
                }
            } else {
                popupWindow.width = winW
                popupWindow.height = winH
                popupWindow.showAtLocation(anchor, Gravity.NO_GRAVITY, winX, winY)
            }
        }.isSuccess
        if (!ok) return false
        lastWindowX = winX
        lastWindowY = winY
        lastWindowW = winW
        lastWindowH = winH
        return true
    }

    fun applyThemePalette(palette: KeyboardPalette) {
        popupView.applyThemePalette(palette)
    }

    private fun notifyShowingIfChanged() {
        val showing = isShowing
        if (showing != lastNotifiedShowing) {
            lastNotifiedShowing = showing
            onShowingChanged?.invoke(showing)
        }
    }

    private inner class PopupCanvasView(context: Context) : View(context) {
        private val shadowOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x22000000
            style = Paint.Style.FILL
        }
        private val shadowInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x3A000000
            style = Paint.Style.FILL
        }
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Theme.POPUP_BG
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Theme.POPUP_BORDER
            style = Paint.Style.STROKE
        }
        private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Theme.POPUP_SELECTED_BG
            style = Paint.Style.FILL
        }
        private val typefaceMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Theme.TEXT_PRIMARY
            textAlign = Paint.Align.CENTER
            typeface = Typeface.SANS_SERIF
        }
        private var textChipMode: Boolean = false

        fun applyThemePalette(palette: KeyboardPalette) {
            bgPaint.color = palette.popupBg
            borderPaint.color = palette.popupBorder
            selPaint.color = palette.popupSelectedBg
            textPaint.color = palette.textPrimary
            invalidate()
        }

        fun measureTextChipCellWidthPx(pickerRows: List<List<String>>, d: Float): Float {
            textPaint.typeface = typefaceMedium
            textPaint.textSize = TEXT_CHIP_LABEL_DP * d
            var widest = 0f
            for (row in pickerRows) {
                for (label in row) {
                    val w = textPaint.measureText(label)
                    if (w > widest) widest = w
                }
            }
            return widest + 24f * d
        }

        private val previewRect = RectF()
        private val startRect = RectF()
        private val targetRect = RectF()
        private val currentRect = RectF()
        private val shadowRect = RectF()
        private val cellRect = RectF()
        private val clipPath = Path()
        private val fm = Paint.FontMetrics()

        private var previewLabel: String? = null
        private var rows: List<List<String>>? = null
        private var defRow: Int = 0
        private var defCol: Int = 0
        private var selRow: Int = 0
        private var selCol: Int = 0
        private var innerW: Float = 0f
        private var cellH: Float = 0f
        private var pad: Float = 0f
        private var progress: Float = 1f

        fun clear() {
            if (previewLabel != null || rows != null) {
                previewLabel = null
                rows = null
                invalidate()
            }
        }

        fun configurePreview(label: String, boxInAnchor: RectF, yOffsetPx: Float) {
            previewLabel = label
            rows = null
            progress = 1f
            previewRect.set(
                boxInAnchor.left,
                boxInAnchor.top + yOffsetPx,
                boxInAnchor.right,
                boxInAnchor.bottom + yOffsetPx,
            )
            textChipMode = false
            textPaint.typeface = Typeface.SANS_SERIF
            textPaint.textSize = Theme.TEXT_POPUP_DP * density
            textPaint.alpha = 255
            invalidate()
        }

        fun configurePicker(
            pickerRows: List<List<String>>,
            defaultRow: Int,
            defaultCol: Int,
            selectedRow: Int,
            selectedCol: Int,
            startInAnchor: RectF,
            targetInAnchor: RectF,
            yOffsetPx: Float,
            innerWidth: Float,
            cellHeight: Float,
            padding: Float,
            isTextChipPicker: Boolean = false,
        ) {
            previewLabel = null
            rows = pickerRows
            defRow = defaultRow
            defCol = defaultCol
            selRow = selectedRow
            selCol = selectedCol
            startRect.set(
                startInAnchor.left,
                startInAnchor.top + yOffsetPx,
                startInAnchor.right,
                startInAnchor.bottom + yOffsetPx,
            )
            targetRect.set(
                targetInAnchor.left,
                targetInAnchor.top + yOffsetPx,
                targetInAnchor.right,
                targetInAnchor.bottom + yOffsetPx,
            )
            innerW = innerWidth
            cellH = cellHeight
            pad = padding
            progress = 0f
            textChipMode = isTextChipPicker
            if (isTextChipPicker) {
                textPaint.typeface = typefaceMedium
                textPaint.textSize = TEXT_CHIP_LABEL_DP * density
            } else {
                textPaint.typeface = Typeface.SANS_SERIF
                textPaint.textSize = (if (pickerRows.size > 1) 24f else 26f) * density
            }
            invalidate()
        }

        fun setExpandProgress(value: Float) {
            progress = value.coerceIn(0f, 1f)
            invalidate()
        }

        fun updateSelected(row: Int, col: Int) {
            selRow = row
            selCol = col
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (width <= 0 || height <= 0) return

            val d = density
            val cornerRadius = (if (textChipMode) 11f else 8f) * d
            val cellCornerRadius = (if (textChipMode) 8f else 6f) * d
            borderPaint.strokeWidth = 1f * d

            textPaint.getFontMetrics(fm)
            val baselineShift = -(fm.ascent + fm.descent) * 0.5f

            val label = previewLabel
            if (label != null) {
                drawBoxShadow(canvas, previewRect, cornerRadius, d)
                canvas.drawRoundRect(previewRect, cornerRadius, cornerRadius, bgPaint)
                canvas.drawRoundRect(previewRect, cornerRadius, cornerRadius, borderPaint)
                textPaint.alpha = 255
                canvas.drawText(
                    label,
                    previewRect.centerX(),
                    previewRect.centerY() + baselineShift,
                    textPaint,
                )
                return
            }

            val pickerRows = rows ?: return
            val p = progress
            currentRect.set(
                lerp(startRect.left, targetRect.left, p),
                lerp(startRect.top, targetRect.top, p),
                lerp(startRect.right, targetRect.right, p),
                lerp(startRect.bottom, targetRect.bottom, p),
            )

            drawBoxShadow(canvas, currentRect, cornerRadius, d)
            canvas.drawRoundRect(currentRect, cornerRadius, cornerRadius, bgPaint)

            val defRowList = pickerRows[defRow]
            val defCellW = innerW / defRowList.size
            val originCx = targetRect.left + pad + (defCol + 0.5f) * defCellW
            val originCy = targetRect.top + pad + (defRow + 0.5f) * cellH
            val spread = 0.45f + 0.55f * p
            val secondaryAlpha = ((0.25f + 0.75f * p) * 255f).roundToInt().coerceIn(0, 255)
            val cancelled = selRow < 0 || selCol < 0

            clipPath.rewind()
            clipPath.addRoundRect(currentRect, cornerRadius, cornerRadius, Path.Direction.CW)
            canvas.withClip(clipPath) {
                for (r in pickerRows.indices) {
                    val row = pickerRows[r]
                    val rowCellW = innerW / row.size
                    val targetTop = targetRect.top + pad + r * cellH
                    val targetCy = targetTop + cellH * 0.5f
                    val cy = lerp(originCy, targetCy, spread)
                    for (c in row.indices) {
                        val targetLeft = targetRect.left + pad + c * rowCellW
                        val targetCx = targetLeft + rowCellW * 0.5f
                        val cx = lerp(originCx, targetCx, spread)
                        if (r == selRow && c == selCol) {
                            val halfW = rowCellW * 0.5f - 1f * d
                            val halfH = cellH * 0.5f - 1f * d
                            cellRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                            drawRoundRect(cellRect, cellCornerRadius, cellCornerRadius, selPaint)
                        }
                        val baseAlpha = if (r == defRow && c == defCol) 255 else secondaryAlpha
                        textPaint.alpha = if (cancelled) (baseAlpha * 0.55f).roundToInt() else baseAlpha
                        drawText(row[c], cx, cy + baselineShift, textPaint)
                    }
                }
            }

            textPaint.alpha = 255
            canvas.drawRoundRect(currentRect, cornerRadius, cornerRadius, borderPaint)
        }

        private fun drawBoxShadow(canvas: Canvas, box: RectF, cornerRadius: Float, d: Float) {
            val outExpand = 3.2f * d
            val outShiftY = 2.4f * d
            shadowRect.set(
                box.left - outExpand,
                box.top - outExpand * 0.4f + outShiftY,
                box.right + outExpand,
                box.bottom + outExpand + outShiftY,
            )
            canvas.drawRoundRect(shadowRect, cornerRadius + outExpand, cornerRadius + outExpand, shadowOuterPaint)

            val inExpand = 1.3f * d
            val inShiftY = 1.1f * d
            shadowRect.set(
                box.left - inExpand,
                box.top - inExpand * 0.3f + inShiftY,
                box.right + inExpand,
                box.bottom + inExpand + inShiftY,
            )
            canvas.drawRoundRect(shadowRect, cornerRadius + inExpand, cornerRadius + inExpand, shadowInnerPaint)
        }

        private fun lerp(start: Float, end: Float, fraction: Float): Float =
            start + (end - start) * fraction
    }

    companion object {
        private const val NO_SELECTION: Int = -1
        private const val TOP_HEADROOM_DP: Float = 88f
        private const val TEXT_CHIP_LABEL_DP: Float = 15.5f
        private const val PICKER_UNFURL_DURATION_MS: Long = 135L
        private const val IDLE_WINDOW_DISMISS_MS: Long = 1_500L
    }
}
