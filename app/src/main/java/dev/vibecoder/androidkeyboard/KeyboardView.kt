package dev.vibecoder.androidkeyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor")
class KeyboardView(
    context: Context,
    private val state: KeyboardState,
    private val listener: Listener,
) : View(context) {

    interface Listener {
        fun onKeyAction(action: KeyAction)
        fun onCommitText(text: String)
        fun onBackspace()
    }

    private val density: Float
        get() = resources.displayMetrics.density
    private val cornerRadiusPx: Float
        get() = Theme.KEY_CORNER_RADIUS_DP * density
    private val popupOverlay = KeyPopupOverlay(context)

    private var placedKeys: List<PlacedKey> = emptyList()
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var activeKey: PlacedKey? = null
    private var activeActionConsumedOnDown: Boolean = false
    private var inLongPressPicker: Boolean = false

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.TEXT_PRIMARY
        textAlign = Paint.Align.CENTER
        typeface = Typeface.SANS_SERIF
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.TEXT_HINT
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.SANS_SERIF
    }
    private val iconStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.TEXT_PRIMARY
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val iconFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.TEXT_PRIMARY
        style = Paint.Style.FILL
    }
    private val drawRectF = RectF()
    private val iconPath = Path()

    private val longPressRunnable = Runnable {
        val key = activeKey ?: return@Runnable
        val popup = key.spec.popup ?: return@Runnable
        inLongPressPicker = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        popupOverlay.showPicker(this, key.drawRect, popup)
        invalidate()
    }

    private val backspaceRepeatRunnable = object : Runnable {
        override fun run() {
            if (activeKey?.spec?.action != KeyAction.Backspace) return
            listener.onBackspace()
            postDelayed(this, Theme.BACKSPACE_REPEAT_INTERVAL_MS)
        }
    }

    init {
        setBackgroundColor(Theme.BG_COLOR)
        isHapticFeedbackEnabled = true
    }

    fun refreshLayout() {
        val w = width.toFloat()
        if (w > 0f) {
            placedKeys = LayoutEngine.computeKeys(state.currentRows(), w, density)
        }
        invalidate()
    }

    fun resetTouchState() {
        cancelTimers()
        popupOverlay.dismiss()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activeKey = null
        activeActionConsumedOnDown = false
        inLongPressPicker = false
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = MeasureSpec.getSize(widthMeasureSpec)
        val desiredHeight = (Theme.TOTAL_HEIGHT_DP * density).roundToInt()
        setMeasuredDimension(desiredWidth, resolveSize(desiredHeight, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) {
            placedKeys = LayoutEngine.computeKeys(state.currentRows(), w.toFloat(), density)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        requestLayout()
        refreshLayout()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        resetTouchState()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Theme.BG_COLOR)

        val d = density
        val radius = cornerRadiusPx
        hintPaint.textSize = Theme.TEXT_HINT_DP * d

        val pressedId = activeKey?.id ?: -1
        for (key in placedKeys) {
            val pressed = key.id == pressedId
            keyPaint.color = resolveKeyBackground(key.spec.style, pressed)
            val contentColor = resolveKeyContentColor(key.spec.style)
            drawRectF.set(
                key.drawRect.left,
                key.drawRect.top,
                key.drawRect.right,
                key.drawRect.bottom,
            )
            canvas.drawRoundRect(drawRectF, radius, radius, keyPaint)

            if (key.spec.icon != KeyIcon.NONE) {
                iconStrokePaint.color = contentColor
                iconFillPaint.color = contentColor
                labelPaint.color = contentColor
                drawKeyIcon(canvas, key.spec.icon, key.drawRect)
            } else if (key.spec.label.isNotEmpty()) {
                labelPaint.color = contentColor
                labelPaint.textSize = (key.spec.textSizeDp ?: Theme.TEXT_LETTER_LOWER_DP) * d
                val fm = labelPaint.fontMetrics
                val baseline = key.drawRect.centerY - (fm.ascent + fm.descent) * 0.5f
                canvas.drawText(key.spec.label, key.drawRect.centerX, baseline, labelPaint)
            }

            val hint = key.spec.hint
            if (hint != null) {
                val hintX = key.drawRect.right - 3.6f * d
                val hintY = key.drawRect.top + 13.0f * d
                canvas.drawText(hint, hintX, hintY, hintPaint)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val pointerId = event.getPointerId(0)
                startPointerOnKey(pointerId, event.x, event.y)
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // Multi-touch fast typing: commit current held key immediately before activating new key
                finishActivePointer(commit = true)
                val idx = event.actionIndex
                val pointerId = event.getPointerId(idx)
                startPointerOnKey(pointerId, event.getX(idx), event.getY(idx))
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                if (inLongPressPicker) {
                    popupOverlay.updateSelection(x, y)
                } else if (!activeActionConsumedOnDown) {
                    val current = activeKey
                    val hovered = LayoutEngine.findKeyAt(placedKeys, x, y)
                    if (hovered != null && hovered.id != current?.id) {
                        switchHoveredKey(hovered)
                    }
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                if (event.getPointerId(idx) == activePointerId) {
                    finishActivePointer(commit = true)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                finishActivePointer(commit = true)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                finishActivePointer(commit = false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun startPointerOnKey(pointerId: Int, x: Float, y: Float) {
        cancelTimers()
        popupOverlay.dismiss()
        inLongPressPicker = false
        activeActionConsumedOnDown = false

        val key = LayoutEngine.findKeyAt(placedKeys, x, y) ?: run {
            activePointerId = MotionEvent.INVALID_POINTER_ID
            activeKey = null
            invalidate()
            return
        }

        activePointerId = pointerId
        activeKey = key
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

        when (key.spec.action) {
            KeyAction.Backspace -> {
                activeActionConsumedOnDown = true
                listener.onBackspace()
                postDelayed(backspaceRepeatRunnable, Theme.BACKSPACE_INITIAL_DELAY_MS)
            }
            KeyAction.Shift -> {
                // Apply Shift immediately on press so rapid two-thumb Shift+letter capitalizes reliably
                activeActionConsumedOnDown = true
                listener.onKeyAction(KeyAction.Shift)
            }
            else -> {
                if (key.spec.showTapPreview && key.spec.label.isNotEmpty()) {
                    popupOverlay.showTapPreview(this, key.drawRect, key.spec.label)
                }
                if (key.spec.popup != null) {
                    postDelayed(longPressRunnable, Theme.LONG_PRESS_DELAY_MS)
                }
            }
        }
        invalidate()
    }

    private fun switchHoveredKey(hovered: PlacedKey) {
        cancelTimers()
        activeKey = hovered
        if (hovered.spec.showTapPreview && hovered.spec.label.isNotEmpty()) {
            popupOverlay.showTapPreview(this, hovered.drawRect, hovered.spec.label)
        } else {
            popupOverlay.dismiss()
        }
        if (hovered.spec.popup != null) {
            postDelayed(longPressRunnable, Theme.LONG_PRESS_DELAY_MS)
        }
        invalidate()
    }

    private fun finishActivePointer(commit: Boolean) {
        cancelTimers()
        val key = activeKey
        val wasPicker = inLongPressPicker
        val wasConsumed = activeActionConsumedOnDown
        val pickedText = if (wasPicker && commit) popupOverlay.selectedText() else null

        popupOverlay.dismiss()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activeKey = null
        activeActionConsumedOnDown = false
        inLongPressPicker = false

        if (commit) {
            if (pickedText != null) {
                listener.onCommitText(pickedText)
            } else if (key != null && !wasConsumed) {
                listener.onKeyAction(key.spec.action)
            }
        }
        invalidate()
    }

    private fun cancelTimers() {
        removeCallbacks(longPressRunnable)
        removeCallbacks(backspaceRepeatRunnable)
    }

    private fun resolveKeyBackground(style: KeyStyle, pressed: Boolean): Int = when (style) {
        KeyStyle.CHARACTER -> if (pressed) Theme.KEY_CHAR_PRESSED_BG else Theme.KEY_CHAR_BG
        KeyStyle.DIGIT -> if (pressed) Theme.KEY_DIGIT_PRESSED_BG else Theme.KEY_DIGIT_BG
        KeyStyle.PUNCTUATION -> if (pressed) Theme.KEY_PUNCT_PRESSED_BG else Theme.KEY_PUNCT_BG
        KeyStyle.SPACE -> if (pressed) Theme.KEY_SPACE_PRESSED_BG else Theme.KEY_SPACE_BG
        KeyStyle.MODIFIER -> if (pressed) Theme.KEY_MOD_PRESSED_BG else Theme.KEY_MOD_BG
        KeyStyle.ENTER -> if (pressed) Theme.KEY_ENTER_PRESSED_BG else Theme.KEY_ENTER_BG
    }

    private fun resolveKeyContentColor(style: KeyStyle): Int = when (style) {
        KeyStyle.CHARACTER -> Theme.TEXT_PRIMARY
        KeyStyle.DIGIT -> Theme.TEXT_DIGIT
        KeyStyle.PUNCTUATION -> Theme.TEXT_PUNCT
        KeyStyle.SPACE -> Theme.TEXT_SPACE
        KeyStyle.MODIFIER -> Theme.TEXT_MOD
        KeyStyle.ENTER -> Theme.TEXT_ENTER
    }

    private fun drawKeyIcon(canvas: Canvas, icon: KeyIcon, rect: RectBox) {
        val cx = rect.centerX
        val cy = rect.centerY
        when (icon) {
            KeyIcon.SHIFT -> drawShiftIcon(canvas, cx, cy, state.shiftState)
            KeyIcon.BACKSPACE -> drawBackspaceIcon(canvas, cx, cy)
            KeyIcon.GLOBE -> drawGlobeIcon(canvas, cx, cy)
            KeyIcon.ENTER -> drawEnterIcon(canvas, cx, cy, state.enterAction)
            KeyIcon.SPACE_SYMBOL -> drawSpaceSymbolIcon(canvas, cx, cy)
            KeyIcon.NUMPAD_1234 -> drawNumpad1234Icon(canvas, cx, cy)
            KeyIcon.NONE -> Unit
        }
    }

    private fun drawShiftIcon(canvas: Canvas, cx: Float, cy: Float, shift: ShiftState) {
        val s = density
        val yOffset = if (shift == ShiftState.CAPS_LOCK) -1.6f * s else 0f
        iconPath.reset()
        iconPath.moveTo(cx, cy - 9.8f * s + yOffset)
        iconPath.lineTo(cx + 9.8f * s, cy + 0.5f * s + yOffset)
        iconPath.lineTo(cx + 4.6f * s, cy + 0.5f * s + yOffset)
        iconPath.lineTo(cx + 4.6f * s, cy + 8.4f * s + yOffset)
        iconPath.lineTo(cx - 4.6f * s, cy + 8.4f * s + yOffset)
        iconPath.lineTo(cx - 4.6f * s, cy + 0.5f * s + yOffset)
        iconPath.lineTo(cx - 9.8f * s, cy + 0.5f * s + yOffset)
        iconPath.close()

        if (shift == ShiftState.LOWER) {
            iconStrokePaint.strokeWidth = 2.15f * s
            canvas.drawPath(iconPath, iconStrokePaint)
        } else {
            canvas.drawPath(iconPath, iconFillPaint)
            if (shift == ShiftState.CAPS_LOCK) {
                iconStrokePaint.strokeWidth = 2.2f * s
                canvas.drawLine(
                    cx - 5.4f * s,
                    cy + 10.4f * s,
                    cx + 5.4f * s,
                    cy + 10.4f * s,
                    iconStrokePaint,
                )
            }
        }
    }

    private fun drawBackspaceIcon(canvas: Canvas, cx: Float, cy: Float) {
        val s = density
        iconStrokePaint.strokeWidth = 2.1f * s
        iconPath.reset()
        iconPath.moveTo(cx - 12.0f * s, cy)
        iconPath.lineTo(cx - 5.2f * s, cy - 7.8f * s)
        iconPath.lineTo(cx + 11.0f * s, cy - 7.8f * s)
        iconPath.lineTo(cx + 11.0f * s, cy + 7.8f * s)
        iconPath.lineTo(cx - 5.2f * s, cy + 7.8f * s)
        iconPath.close()
        canvas.drawPath(iconPath, iconStrokePaint)

        // X inside the backspace tag
        val xCx = cx + 2.5f * s
        val r = 3.5f * s
        canvas.drawLine(xCx - r, cy - r, xCx + r, cy + r, iconStrokePaint)
        canvas.drawLine(xCx + r, cy - r, xCx - r, cy + r, iconStrokePaint)
    }

    private fun drawGlobeIcon(canvas: Canvas, cx: Float, cy: Float) {
        val s = density
        val r = 12.0f * s
        iconStrokePaint.strokeWidth = 1.9f * s
        canvas.drawCircle(cx, cy, r, iconStrokePaint)
        // Central meridian oval
        drawRectF.set(cx - r * 0.48f, cy - r, cx + r * 0.48f, cy + r)
        canvas.drawOval(drawRectF, iconStrokePaint)
        // Upper and lower latitude chords
        val latY = r * 0.38f
        val latHalfW = r * 0.92f
        canvas.drawLine(cx - latHalfW, cy - latY, cx + latHalfW, cy - latY, iconStrokePaint)
        canvas.drawLine(cx - latHalfW, cy + latY, cx + latHalfW, cy + latY, iconStrokePaint)
    }

    private fun drawEnterIcon(canvas: Canvas, cx: Float, cy: Float, action: EnterAction) {
        val s = density
        iconStrokePaint.strokeWidth = 2.3f * s
        when (action) {
            EnterAction.NEWLINE -> {
                // Return arrow: starts top-right, goes down, then left with arrowhead
                iconPath.reset()
                iconPath.moveTo(cx + 10.0f * s, cy - 6.2f * s)
                iconPath.lineTo(cx + 10.0f * s, cy + 2.2f * s)
                iconPath.lineTo(cx - 9.2f * s, cy + 2.2f * s)
                canvas.drawPath(iconPath, iconStrokePaint)

                iconPath.reset()
                iconPath.moveTo(cx - 4.0f * s, cy - 3.2f * s)
                iconPath.lineTo(cx - 9.8f * s, cy + 2.2f * s)
                iconPath.lineTo(cx - 4.0f * s, cy + 7.6f * s)
                canvas.drawPath(iconPath, iconStrokePaint)
            }
            EnterAction.SEARCH -> {
                val r = 7.0f * s
                val circleCx = cx - 2.2f * s
                val circleCy = cy - 2.2f * s
                canvas.drawCircle(circleCx, circleCy, r, iconStrokePaint)
                canvas.drawLine(
                    circleCx + r * 0.72f,
                    circleCy + r * 0.72f,
                    cx + 9.6f * s,
                    cy + 9.6f * s,
                    iconStrokePaint,
                )
            }
            EnterAction.GO, EnterAction.NEXT -> {
                canvas.drawLine(cx - 9.2f * s, cy, cx + 9.2f * s, cy, iconStrokePaint)
                iconPath.reset()
                iconPath.moveTo(cx + 3.0f * s, cy - 6.2f * s)
                iconPath.lineTo(cx + 9.5f * s, cy)
                iconPath.lineTo(cx + 3.0f * s, cy + 6.2f * s)
                canvas.drawPath(iconPath, iconStrokePaint)
            }
            EnterAction.SEND -> {
                iconPath.reset()
                iconPath.moveTo(cx - 9.6f * s, cy - 8.4f * s)
                iconPath.lineTo(cx + 10.6f * s, cy)
                iconPath.lineTo(cx - 9.6f * s, cy + 8.4f * s)
                iconPath.lineTo(cx - 5.6f * s, cy)
                iconPath.close()
                canvas.drawPath(iconPath, iconFillPaint)
            }
            EnterAction.DONE -> {
                iconPath.reset()
                iconPath.moveTo(cx - 8.6f * s, cy + 0.6f * s)
                iconPath.lineTo(cx - 2.2f * s, cy + 6.8f * s)
                iconPath.lineTo(cx + 9.6f * s, cy - 6.2f * s)
                canvas.drawPath(iconPath, iconStrokePaint)
            }
        }
    }

    private fun drawSpaceSymbolIcon(canvas: Canvas, cx: Float, cy: Float) {
        val s = density
        iconStrokePaint.strokeWidth = 2.2f * s
        iconPath.reset()
        iconPath.moveTo(cx - 9.0f * s, cy - 1.8f * s)
        iconPath.lineTo(cx - 9.0f * s, cy + 3.4f * s)
        iconPath.lineTo(cx + 9.0f * s, cy + 3.4f * s)
        iconPath.lineTo(cx + 9.0f * s, cy - 1.8f * s)
        canvas.drawPath(iconPath, iconStrokePaint)
    }

    private fun drawNumpad1234Icon(canvas: Canvas, cx: Float, cy: Float) {
        val s = density
        labelPaint.textSize = 15.0f * s
        val fm = labelPaint.fontMetrics
        val baselineShift = -(fm.ascent + fm.descent) * 0.5f
        val dx = 7.0f * s
        val dy = 8.0f * s
        canvas.drawText("1", cx - dx, cy - dy + baselineShift, labelPaint)
        canvas.drawText("2", cx + dx, cy - dy + baselineShift, labelPaint)
        canvas.drawText("3", cx - dx, cy + dy + baselineShift, labelPaint)
        canvas.drawText("4", cx + dx, cy + dy + baselineShift, labelPaint)
    }
}
