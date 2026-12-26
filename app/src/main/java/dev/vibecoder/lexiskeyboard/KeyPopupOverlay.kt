package dev.vibecoder.lexiskeyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.PopupWindow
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
    }

    private var popupSpec: PopupSpec? = null
    private var selectedRow: Int = 0
    private var selectedCol: Int = 0
    private var popupLeftInAnchor: Float = 0f
    private var popupTopInAnchor: Float = 0f
    private var cellWidthPx: Float = 0f
    private var cellHeightPx: Float = 0f
    private var padPx: Float = 0f
    private var lastNotifiedShowing: Boolean = false

    var onShowingChanged: ((Boolean) -> Unit)? = null

    val isShowing: Boolean
        get() = popupWindow.isShowing

    val isShowingPicker: Boolean
        get() = popupWindow.isShowing && popupSpec != null

    fun showTapPreview(anchor: View, keyRect: RectBox, label: String) {
        if (!anchor.isAttachedToWindow || anchor.windowToken == null) return
        popupSpec = null
        val bubbleW = (keyRect.width * 1.24f).coerceAtLeast(46f * density).roundToInt()
        val bubbleH = (56f * density).roundToInt()
        val gapAbove = (6f * density)

        popupView.configurePreview(label)
        showAnchored(anchor, keyRect, bubbleW, bubbleH, gapAbove)
    }

    fun showPicker(anchor: View, keyRect: RectBox, spec: PopupSpec) {
        if (!anchor.isAttachedToWindow || anchor.windowToken == null) return
        popupSpec = spec
        selectedRow = spec.defaultRow.coerceIn(0, spec.rows.lastIndex)
        selectedCol = spec.defaultCol.coerceIn(0, spec.rows[selectedRow].lastIndex)

        val maxCols = spec.rows.maxOf { it.size }
        val rowCount = spec.rows.size
        padPx = 5f * density
        cellWidthPx = if (maxCols >= 6) {
            ((anchor.width - 20f * density - 2f * padPx) / maxCols).coerceIn(38f * density, 48f * density)
        } else {
            (46f * density)
        }
        cellHeightPx = if (rowCount > 1) 48f * density else 54f * density

        val popupW = (maxCols * cellWidthPx + 2f * padPx).roundToInt()
        val popupH = (rowCount * cellHeightPx + 2f * padPx).roundToInt()
        val gapAbove = 8f * density

        popupView.configurePicker(spec, selectedRow, selectedCol, cellWidthPx, cellHeightPx, padPx)
        showAnchored(anchor, keyRect, popupW, popupH, gapAbove)
    }

    fun updateSelection(pointerXInAnchor: Float, pointerYInAnchor: Float) {
        val spec = popupSpec ?: return
        val rowCount = spec.rows.size
        val newRow = if (rowCount == 1) {
            0
        } else {
            val relY = pointerYInAnchor - (popupTopInAnchor + padPx)
            ((relY / cellHeightPx).toInt()).coerceIn(0, rowCount - 1)
        }
        val cols = spec.rows[newRow].size
        val relX = pointerXInAnchor - (popupLeftInAnchor + padPx)
        val newCol = ((relX / cellWidthPx).toInt()).coerceIn(0, cols - 1)
        if (newRow != selectedRow || newCol != selectedCol) {
            selectedRow = newRow
            selectedCol = newCol
            popupView.updateSelected(selectedRow, selectedCol)
        }
    }

    fun selectedText(): String? = popupSpec?.charAt(selectedRow, selectedCol)

    fun dismiss() {
        popupSpec = null
        if (popupWindow.isShowing) {
            popupWindow.dismiss()
        }
        notifyShowingIfChanged()
    }

    private fun showAnchored(
        anchor: View,
        keyRect: RectBox,
        popupW: Int,
        popupH: Int,
        gapAbove: Float,
    ) {
        val d = density
        popupWindow.elevation = 6f * d
        val anchorLoc = IntArray(2)
        anchor.getLocationInWindow(anchorLoc)

        val margin = (4f * d).roundToInt()
        val desiredLeftInAnchor = (keyRect.centerX - popupW * 0.5f).roundToInt()
        val clampedLeftInAnchor = desiredLeftInAnchor.coerceIn(
            margin,
            (anchor.width - popupW - margin).coerceAtLeast(margin),
        )
        val topInAnchor = (keyRect.top - popupH - gapAbove).roundToInt()

        popupLeftInAnchor = clampedLeftInAnchor.toFloat()
        popupTopInAnchor = topInAnchor.toFloat()

        val windowX = anchorLoc[0] + clampedLeftInAnchor
        val windowY = anchorLoc[1] + topInAnchor

        if (popupWindow.isShowing) {
            popupWindow.update(windowX, windowY, popupW, popupH)
        } else {
            popupWindow.width = popupW
            popupWindow.height = popupH
            popupWindow.showAtLocation(anchor, Gravity.NO_GRAVITY, windowX, windowY)
        }
        popupView.invalidate()
        notifyShowingIfChanged()
    }

    private fun notifyShowingIfChanged() {
        val showing = popupWindow.isShowing
        if (showing != lastNotifiedShowing) {
            lastNotifiedShowing = showing
            onShowingChanged?.invoke(showing)
        }
    }

    private inner class PopupCanvasView(context: Context) : View(context) {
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
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Theme.TEXT_PRIMARY
            textAlign = Paint.Align.CENTER
            typeface = Typeface.SANS_SERIF
        }
        private val rect = RectF()

        private var previewLabel: String? = null
        private var spec: PopupSpec? = null
        private var selRow: Int = 0
        private var selCol: Int = 0
        private var cellW: Float = 0f
        private var cellH: Float = 0f
        private var pad: Float = 0f

        fun configurePreview(label: String) {
            previewLabel = label
            spec = null
            textPaint.textSize = Theme.TEXT_POPUP_DP * density
            invalidate()
        }

        fun configurePicker(
            popupSpec: PopupSpec,
            selectedRow: Int,
            selectedCol: Int,
            cellWidth: Float,
            cellHeight: Float,
            padding: Float,
        ) {
            previewLabel = null
            spec = popupSpec
            selRow = selectedRow
            selCol = selectedCol
            cellW = cellWidth
            cellH = cellHeight
            pad = padding
            textPaint.textSize = (if (popupSpec.rows.size > 1) 24f else 26f) * density
            invalidate()
        }

        fun updateSelected(row: Int, col: Int) {
            selRow = row
            selCol = col
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val d = density
            val cornerRadius = 8f * d
            val cellCornerRadius = 6f * d
            borderPaint.strokeWidth = 1f * d

            rect.set(0.5f, 0.5f, w - 0.5f, h - 0.5f)
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, bgPaint)
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, borderPaint)

            val fm = textPaint.fontMetrics
            val baselineShift = -(fm.ascent + fm.descent) * 0.5f

            val label = previewLabel
            if (label != null) {
                canvas.drawText(label, w * 0.5f, h * 0.5f + baselineShift, textPaint)
                return
            }

            val picker = spec ?: return
            for (r in picker.rows.indices) {
                val row = picker.rows[r]
                for (c in row.indices) {
                    val left = pad + c * cellW
                    val top = pad + r * cellH
                    if (r == selRow && c == selCol) {
                        rect.set(left + 1f * d, top + 1f * d, left + cellW - 1f * d, top + cellH - 1f * d)
                        canvas.drawRoundRect(rect, cellCornerRadius, cellCornerRadius, selPaint)
                    }
                    canvas.drawText(
                        row[c],
                        left + cellW * 0.5f,
                        top + cellH * 0.5f + baselineShift,
                        textPaint,
                    )
                }
            }
        }
    }
}
