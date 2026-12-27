package dev.vibecoder.lexiskeyboard

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import androidx.core.graphics.withClip
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

@SuppressLint("ViewConstructor")
class KeyboardView(
    context: Context,
    private val state: KeyboardState,
    private val clipboardController: ClipboardController,
    private val inlineAutofillController: InlineAutofillController,
    private val listener: Listener,
) : View(context) {

    interface Listener {
        fun onKeyAction(
            action: KeyAction,
            touchXPx: Float = -1f,
            touchYPx: Float = -1f,
            viewWidthPx: Float = 0f,
            density: Float = 1f,
        )
        fun onCommitText(text: String)
        fun onSuggestionTapped(index: Int)
        fun onTopBarLeftActionTapped()
        fun onBackspace()
        fun onStartVoiceInput()
        fun onVoiceMicTapped()
        fun onVoiceCloseTapped()
        fun onVoiceEnterTapped()
        fun onOpenSettings()
        fun onQuickPasteTapped()
        fun onToggleClipboardPanel()
        fun onClipboardEntryTapped(entry: ClipboardEntry)
        fun onClipboardEntryDeleted(entryId: Long)
        fun onClipboardClearAll()
    }

    private enum class TopBarTarget {
        LEFT_ACTION,
        SUGGESTION_0,
        SUGGESTION_1,
        SUGGESTION_2,
        QUICK_PASTE,
        CLIPBOARD_HISTORY,
        MIC,
    }

    private enum class VoiceTarget {
        MIC,
        CLOSE,
        BACKSPACE,
        ENTER,
    }

    private enum class ClipboardPanelTarget {
        CLOSE,
        CLEAR_ALL,
        CARD,
        CARD_DELETE,
    }

    private val density: Float
        get() = resources.displayMetrics.density
    private val cornerRadiusPx: Float
        get() = Theme.KEY_CORNER_RADIUS_DP * density
    private val touchSlopPx: Float = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val popupOverlay = KeyPopupOverlay(context)

    var onPopupShowingChanged: ((Boolean) -> Unit)?
        get() = popupOverlay.onShowingChanged
        set(value) {
            popupOverlay.onShowingChanged = value
        }

    val isPopupShowing: Boolean
        get() = popupOverlay.isShowing

    private var placedKeys: List<PlacedKey> = emptyList()
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var activeKey: PlacedKey? = null
    private var activeActionConsumedOnDown: Boolean = false
    private var inLongPressPicker: Boolean = false
    private var lastTouchX: Float = 0f
    private var lastTouchY: Float = 0f
    private var pickerOriginX: Float = 0f
    private var pickerOriginY: Float = 0f
    private var pickerUnlockedMove: Boolean = false

    private var inTopBarGesture: Boolean = false
    private var activeTopBarTarget: TopBarTarget? = null
    private val topBarSettingsRect = RectF()
    private val topBarPasteRect = RectF()
    private val topBarClipboardRect = RectF()
    private val topBarMicRect = RectF()
    private val topBarSuggestionRects = Array(3) { RectF() }
    private var topBarSuggestionCount: Int = 0
    private var topBarPasteVisible: Boolean = false
    private var topBarPasteIconOnly: Boolean = false
    private var aiPulseRadians: Float = 0f

    private var inClipboardPanelGesture: Boolean = false
    private var activeClipboardTarget: ClipboardPanelTarget? = null
    private var activeClipboardCardIndex: Int = -1
    private var isScrollingClipboard: Boolean = false
    private var clipboardTouchDownY: Float = 0f
    private var clipboardLastMoveY: Float = 0f
    private var clipboardScrollY: Float = 0f
    private val clipboardCloseRect = RectF()
    private val clipboardClearRect = RectF()
    private var clipboardListTop: Float = 0f
    private var clipboardListBottom: Float = 0f

    private var activeVoiceTarget: VoiceTarget? = null
    private var smoothedVoiceAmp: Float = 0f
    private var breathRadians: Float = 0f

    private val voiceCloseRect = RectF()
    private val voiceBackspaceRect = RectF()
    private val voiceEnterRect = RectF()
    private var voiceMicCx: Float = 0f
    private var voiceMicCy: Float = 0f
    private var voiceMicRadius: Float = 0f

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Theme.POPUP_SELECTED_BG
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.TEXT_PRIMARY
        textAlign = Paint.Align.CENTER
        typeface = Typeface.SANS_SERIF
    }
    private val leftTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.TEXT_PRIMARY
        textAlign = Paint.Align.LEFT
        typeface = Typeface.SANS_SERIF
    }
    private val suggestionTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.TEXT_PRIMARY
        textAlign = Paint.Align.CENTER
        typeface = Typeface.SANS_SERIF
    }
    private val typefaceMedium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.TEXT_HINT
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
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

    private val pulseAnimator = ValueAnimator.ofFloat(0f, (Math.PI * 2.0).toFloat()).apply {
        duration = 1_800L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { anim ->
            breathRadians = anim.animatedValue as Float
            val targetAmp = state.voiceUiState.amplitude
            val factor = if (targetAmp > smoothedVoiceAmp) 0.45f else 0.16f
            smoothedVoiceAmp += (targetAmp - smoothedVoiceAmp) * factor
            invalidate()
        }
    }

    private val longPressRunnable = Runnable {
        val key = activeKey ?: return@Runnable
        val popup = key.spec.popup ?: return@Runnable
        inLongPressPicker = true
        pickerOriginX = lastTouchX
        pickerOriginY = lastTouchY
        pickerUnlockedMove = false
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        popupOverlay.showPicker(this, key.drawRect, popup)
        invalidate()
    }

    private val spaceVoiceLongPressRunnable = Runnable {
        val key = activeKey ?: return@Runnable
        if (key.spec.action != KeyAction.Space || key.spec.style != KeyStyle.SPACE) return@Runnable
        if (!state.isVoiceInputAvailable) return@Runnable
        activeActionConsumedOnDown = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        resetTouchState()
        listener.onStartVoiceInput()
    }

    private val globeSettingsLongPressRunnable = Runnable {
        val key = activeKey ?: return@Runnable
        if (key.spec.action != KeyAction.ToggleLanguage) return@Runnable
        activeActionConsumedOnDown = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        resetTouchState()
        listener.onOpenSettings()
    }

    private val aiPulseAnimator = ValueAnimator.ofFloat(0f, (Math.PI * 2.0).toFloat()).apply {
        duration = 1_300L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { anim ->
            aiPulseRadians = anim.animatedValue as Float
            invalidate()
        }
    }

    private val backspaceRepeatRunnable = object : Runnable {
        override fun run() {
            val isKeyBackspace = !state.voiceUiState.visible &&
                !state.clipboardPanelVisible &&
                activeKey?.spec?.action == KeyAction.Backspace
            val isVoiceBackspace = state.voiceUiState.visible &&
                activeVoiceTarget == VoiceTarget.BACKSPACE
            if (!isKeyBackspace && !isVoiceBackspace) return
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
        val h = height.toFloat()
        if (w > 0f) {
            placedKeys = LayoutEngine.computeKeys(state.currentRows(), w, density)
            computeTopBarBounds(w)
            computeClipboardPanelBounds(w, h)
            computeVoicePanelBounds(w, h)
        }
        if (!state.clipboardPanelVisible) {
            clipboardScrollY = 0f
        }
        syncVoiceAnimator()
        syncAiAnimator()
        invalidate()
    }

    fun onClipboardStateChanged() {
        if (width > 0) {
            computeTopBarBounds(width.toFloat())
            computeClipboardPanelBounds(width.toFloat(), height.toFloat())
        }
        syncAiAnimator()
        invalidate()
    }

    fun onTypingUiChanged() {
        if (width > 0) {
            computeTopBarBounds(width.toFloat())
        }
        syncAiAnimator()
        invalidate()
    }

    fun onVoiceUiUpdated() {
        syncVoiceAnimator()
        invalidate()
    }

    fun resetTouchState() {
        cancelTimers()
        popupOverlay.dismiss()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activeKey = null
        activeVoiceTarget = null
        inTopBarGesture = false
        activeTopBarTarget = null
        inClipboardPanelGesture = false
        activeClipboardTarget = null
        activeClipboardCardIndex = -1
        isScrollingClipboard = false
        activeActionConsumedOnDown = false
        inLongPressPicker = false
        pickerUnlockedMove = false
        syncVoiceAnimator()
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
            val wf = w.toFloat()
            val hf = h.toFloat()
            placedKeys = LayoutEngine.computeKeys(state.currentRows(), wf, density)
            computeTopBarBounds(wf)
            computeClipboardPanelBounds(wf, hf)
            computeVoicePanelBounds(wf, hf)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        requestLayout()
        refreshLayout()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncVoiceAnimator()
        syncAiAnimator()
    }

    override fun onDetachedFromWindow() {
        pulseAnimator.cancel()
        aiPulseAnimator.cancel()
        super.onDetachedFromWindow()
        resetTouchState()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Theme.BG_COLOR)

        if (state.voiceUiState.visible) {
            drawVoicePanel(canvas)
            return
        }

        if (width > 0) {
            computeTopBarBounds(width.toFloat())
        }
        drawTopBar(canvas)

        if (state.clipboardPanelVisible) {
            drawClipboardPanel(canvas)
            return
        }

        drawKeypad(canvas)
    }

    private fun drawKeypad(canvas: Canvas) {
        val d = density
        val radius = cornerRadiusPx
        val showSpaceMic = state.isVoiceInputAvailable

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
                val labelVerticalOffset = if (
                    key.spec.style == KeyStyle.CHARACTER && state.page != KeyboardPage.NUMPAD
                ) {
                    2.2f * d
                } else {
                    0f
                }
                val baseline = key.drawRect.centerY + labelVerticalOffset - (fm.ascent + fm.descent) * 0.5f
                canvas.drawText(key.spec.label, key.drawRect.centerX, baseline, labelPaint)
            }

            if (showSpaceMic &&
                key.spec.style == KeyStyle.SPACE &&
                key.spec.action == KeyAction.Space &&
                key.drawRect.width >= 92f * d
            ) {
                drawMicrophoneIcon(
                    canvas = canvas,
                    cx = key.drawRect.right - 16.0f * d,
                    cy = key.drawRect.centerY,
                    scale = 1.0f,
                    color = Theme.SPACE_MIC_ICON,
                )
            }

            val hint = key.spec.hint
            if (hint != null) {
                hintPaint.textSize = resolveHintTextSizeDp(hint) * d
                val hintX = key.drawRect.right - 4.4f * d
                val hintY = key.drawRect.top + resolveHintBaselineOffsetDp(hint) * d
                canvas.drawText(hint, hintX, hintY, hintPaint)
            }
        }
    }

    private fun resolveHintTextSizeDp(hint: String): Float = when (hint) {
        ":", ";", "'", "\"", "“", "’", "*", "-", "_", "~", "…", "‹", "›", "«", "»" ->
            Theme.TEXT_HINT_PUNCT_DP
        else -> Theme.TEXT_HINT_DP
    }

    private fun resolveHintBaselineOffsetDp(hint: String): Float = when (hint) {
        "'", "\"", "“", "’" -> 15.5f
        "_" -> 12.8f
        else -> 14.3f
    }

    private fun computeTopBarBounds(w: Float) {
        val d = density
        val barH = Theme.TOP_BAR_HEIGHT_DP * d
        val slotW = Theme.TOP_BAR_SLOT_WIDTH_DP * d
        val sidePad = 2f * d

        topBarSettingsRect.set(0f, 0f, sidePad + slotW, barH)

        if (state.isVoiceInputAvailable) {
            topBarMicRect.set(w - sidePad - slotW, 0f, w, barH)
            topBarClipboardRect.set(topBarMicRect.left - slotW, 0f, topBarMicRect.left, barH)
        } else {
            topBarMicRect.setEmpty()
            topBarClipboardRect.set(w - sidePad - slotW, 0f, w, barH)
        }

        val centerStrip = LayoutEngine.computeTopBarCenterStrip(w, d, state.isVoiceInputAvailable)
        val stripLeft = centerStrip.left
        val stripRight = centerStrip.right
        val availW = centerStrip.width.coerceAtLeast(0f)

        val showWordSuggestions = state.isShowingWordSuggestions(inlineAutofillController.hasSuggestions)
        if (showWordSuggestions && availW > 12f * d) {
            topBarPasteVisible = false
            topBarPasteRect.setEmpty()
            topBarPasteIconOnly = false

            val count = state.suggestionEvaluation.slots.size.coerceIn(0, 3)
            topBarSuggestionCount = count
            for (r in topBarSuggestionRects) r.setEmpty()
            when (count) {
                1 -> {
                    topBarSuggestionRects[0].set(stripLeft, 0f, stripRight, barH)
                }
                2 -> {
                    val split = if (state.suggestionEvaluation.centerIndex == 1) 0.46f else 0.50f
                    val mid = stripLeft + availW * split
                    topBarSuggestionRects[0].set(stripLeft, 0f, mid, barH)
                    topBarSuggestionRects[1].set(mid, 0f, stripRight, barH)
                }
                3 -> {
                    val w0 = availW * 0.32f
                    val w1 = availW * 0.36f
                    val x1 = stripLeft + w0
                    val x2 = x1 + w1
                    topBarSuggestionRects[0].set(stripLeft, 0f, x1, barH)
                    topBarSuggestionRects[1].set(x1, 0f, x2, barH)
                    topBarSuggestionRects[2].set(x2, 0f, stripRight, barH)
                }
            }
            return
        }

        topBarSuggestionCount = 0
        for (r in topBarSuggestionRects) r.setEmpty()

        val showPaste = !state.clipboardPanelVisible &&
            !inlineAutofillController.isStripVisible(
                voicePanelVisible = state.voiceUiState.visible,
                clipboardPanelVisible = state.clipboardPanelVisible,
                wordSuggestionsVisible = false,
            ) &&
            clipboardController.isQuickPasteVisible()
        topBarPasteVisible = showPaste
        if (!showPaste) {
            topBarPasteRect.setEmpty()
            topBarPasteIconOnly = false
            return
        }

        val label = state.language.pasteLabel
        leftTextPaint.textSize = Theme.TEXT_TOP_BAR_CHIP_DP * d
        val textW = leftTextPaint.measureText(label)
        val iconSpan = 13.5f * d
        val iconGap = 5.5f * d
        val hPad = 12.5f * d
        val fullPillW = hPad * 2f + iconSpan + iconGap + textW

        val iconOnly = fullPillW > availW
        val pillW = if (iconOnly) (38f * d).coerceAtMost(availW) else fullPillW
        val pillH = Theme.TOP_BAR_PILL_HEIGHT_DP * d
        val maxLeft = (stripRight - pillW).coerceAtLeast(stripLeft)
        val pillLeft = (w * 0.5f - pillW * 0.5f).coerceIn(stripLeft, maxLeft)
        val pillTop = (barH - pillH) * 0.5f

        topBarPasteRect.set(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)
        topBarPasteIconOnly = iconOnly
    }

    private fun drawTopBar(canvas: Canvas) {
        val d = density
        val barH = Theme.TOP_BAR_HEIGHT_DP * d
        val cy = barH * 0.52f
        val hitHighlightR = 17f * d

        // Left: Settings gear icon or contextual ✨ AI Proofread / Undo button
        val settingsCx = topBarSettingsRect.centerX()
        val leftPressed = activeTopBarTarget == TopBarTarget.LEFT_ACTION
        when (state.aiProofreadUiState) {
            AiProofreadUiState.HIDDEN -> {
                if (leftPressed) {
                    keyPaint.color = Theme.KEY_MOD_BG
                    canvas.drawCircle(settingsCx, cy, hitHighlightR, keyPaint)
                }
                drawSettingsGearIcon(canvas, settingsCx, cy, Theme.TEXT_MOD)
            }
            AiProofreadUiState.READY -> {
                if (leftPressed) {
                    keyPaint.color = Theme.KEY_SPACE_PRESSED_BG
                    canvas.drawCircle(settingsCx, cy, hitHighlightR, keyPaint)
                }
                drawAiSparklesIcon(canvas, settingsCx, cy, scale = 1.0f, color = Theme.TEXT_SPACE)
            }
            AiProofreadUiState.LOADING -> {
                val pulse = 0.5f + 0.5f * sin(aiPulseRadians)
                keyPaint.color = Theme.VOICE_HALO_INNER
                canvas.drawCircle(settingsCx, cy, (13.5f + 4.0f * pulse) * d, keyPaint)
                drawAiSparklesIcon(
                    canvas = canvas,
                    cx = settingsCx,
                    cy = cy,
                    scale = 0.92f + 0.12f * pulse,
                    color = Theme.TEXT_PRIMARY,
                )
            }
            AiProofreadUiState.UNDO_AVAILABLE -> {
                keyPaint.color = if (leftPressed) Theme.KEY_SPACE_PRESSED_BG else Theme.KEY_SPACE_BG
                canvas.drawCircle(settingsCx, cy, 15.5f * d, keyPaint)
                pillBorderPaint.strokeWidth = 1f * d
                canvas.drawCircle(settingsCx, cy, 15.5f * d, pillBorderPaint)
                drawUndoArrowIcon(canvas, settingsCx, cy, Theme.TEXT_SPACE)
            }
        }

        // Center: Yandex-style 1..3 Word Suggestion Strip OR Dynamic Quick-Paste pill
        if (topBarSuggestionCount > 0) {
            drawSuggestionStrip(canvas, barH)
        } else if (topBarPasteVisible && !topBarPasteRect.isEmpty) {
            val pillRadius = topBarPasteRect.height() * 0.5f
            val pastePressed = activeTopBarTarget == TopBarTarget.QUICK_PASTE
            keyPaint.color = if (pastePressed) Theme.KEY_SPACE_PRESSED_BG else Theme.KEY_SPACE_BG
            canvas.drawRoundRect(topBarPasteRect, pillRadius, pillRadius, keyPaint)

            pillBorderPaint.strokeWidth = 1f * d
            canvas.drawRoundRect(topBarPasteRect, pillRadius, pillRadius, pillBorderPaint)

            val pillCy = topBarPasteRect.centerY()
            if (topBarPasteIconOnly) {
                drawClipboardIcon(
                    canvas = canvas,
                    cx = topBarPasteRect.centerX(),
                    cy = pillCy,
                    scale = 0.86f,
                    color = Theme.TEXT_SPACE,
                )
            } else {
                val label = state.language.pasteLabel
                leftTextPaint.color = Theme.TEXT_SPACE
                leftTextPaint.textSize = Theme.TEXT_TOP_BAR_CHIP_DP * d
                val iconCx = topBarPasteRect.left + 12.5f * d + 6.5f * d
                drawClipboardIcon(
                    canvas = canvas,
                    cx = iconCx,
                    cy = pillCy,
                    scale = 0.82f,
                    color = Theme.TEXT_SPACE,
                )
                val fm = leftTextPaint.fontMetrics
                val baseline = pillCy - (fm.ascent + fm.descent) * 0.5f
                val textX = topBarPasteRect.left + 12.5f * d + 13.5f * d + 5.5f * d
                canvas.drawText(label, textX, baseline, leftTextPaint)
            }
        }

        // Right 1: Clipboard History toggle icon
        val clipCx = topBarClipboardRect.centerX()
        val clipPressed = activeTopBarTarget == TopBarTarget.CLIPBOARD_HISTORY
        if (state.clipboardPanelVisible || clipPressed) {
            keyPaint.color = if (state.clipboardPanelVisible) {
                if (clipPressed) Theme.KEY_SPACE_PRESSED_BG else Theme.KEY_SPACE_BG
            } else {
                Theme.KEY_MOD_BG
            }
            canvas.drawCircle(clipCx, cy, hitHighlightR, keyPaint)
        }
        val clipIconColor = if (state.clipboardPanelVisible) Theme.TEXT_SPACE else Theme.TEXT_MOD
        drawClipboardIcon(canvas, clipCx, cy, scale = 0.96f, color = clipIconColor)

        // Right 2: Microphone icon (when voice input is available)
        if (!topBarMicRect.isEmpty) {
            val micCx = topBarMicRect.centerX()
            if (activeTopBarTarget == TopBarTarget.MIC) {
                keyPaint.color = Theme.KEY_MOD_BG
                canvas.drawCircle(micCx, cy, hitHighlightR, keyPaint)
            }
            drawMicrophoneIcon(
                canvas = canvas,
                cx = micCx,
                cy = cy,
                scale = 1.12f,
                color = Theme.TEXT_MOD,
            )
        }
    }

    private fun computeClipboardPanelBounds(w: Float, h: Float) {
        val d = density
        val side = 8f * d
        val bottomY = h - Theme.PADDING_BOTTOM_DP * d
        val barH = 44f * d
        val barTopY = bottomY - barH

        clipboardCloseRect.set(side, barTopY, side + 68f * d, bottomY)

        labelPaint.textSize = 14.2f * d
        val clearTextW = labelPaint.measureText(state.language.clearLabel)
        val clearW = (clearTextW + 30f * d).coerceAtLeast(88f * d)
        clipboardClearRect.set(w - side - clearW, barTopY, w - side, bottomY)

        clipboardListTop = Theme.TOP_BAR_HEIGHT_DP * d + 4f * d
        clipboardListBottom = (barTopY - 8f * d).coerceAtLeast(clipboardListTop + 1f)
    }

    private fun maxClipboardScrollPx(entryCount: Int): Float {
        if (entryCount <= 0) return 0f
        val d = density
        val cardH = CLIPBOARD_CARD_HEIGHT_DP * d
        val cardGap = CLIPBOARD_CARD_GAP_DP * d
        val contentH = entryCount * cardH + (entryCount - 1).coerceAtLeast(0) * cardGap
        val viewportH = (clipboardListBottom - clipboardListTop).coerceAtLeast(1f)
        return (contentH - viewportH).coerceAtLeast(0f)
    }

    private fun drawClipboardPanel(canvas: Canvas) {
        val d = density
        val w = width.toFloat()
        val h = height.toFloat()
        if (clipboardListBottom <= clipboardListTop && w > 0f) {
            computeClipboardPanelBounds(w, h)
        }

        val entries = clipboardController.entries
        val maxScroll = maxClipboardScrollPx(entries.size)
        clipboardScrollY = clipboardScrollY.coerceIn(0f, maxScroll)

        if (entries.isEmpty()) {
            val midY = (clipboardListTop + clipboardListBottom) * 0.5f
            drawClipboardIcon(
                canvas = canvas,
                cx = w * 0.5f,
                cy = midY - 14f * d,
                scale = 1.6f,
                color = Theme.TEXT_HINT,
            )
            labelPaint.color = Theme.TEXT_HINT
            labelPaint.textSize = 14.8f * d
            canvas.drawText(state.language.clipboardEmptyLabel, w * 0.5f, midY + 18f * d, labelPaint)
        } else {
            val cardMargin = 8f * d
            val cardLeft = cardMargin
            val cardRight = w - cardMargin
            val cardH = CLIPBOARD_CARD_HEIGHT_DP * d
            val cardGap = CLIPBOARD_CARD_GAP_DP * d
            val cardR = 8f * d
            val deleteZoneW = 40f * d

            canvas.withClip(0f, clipboardListTop, w, clipboardListBottom) {
                for (i in entries.indices) {
                    val top = clipboardListTop + i * (cardH + cardGap) - clipboardScrollY
                    val bottom = top + cardH
                    if (bottom < clipboardListTop || top > clipboardListBottom) continue

                    val cardPressed = !isScrollingClipboard &&
                        activeClipboardTarget == ClipboardPanelTarget.CARD &&
                        activeClipboardCardIndex == i
                    val deletePressed = !isScrollingClipboard &&
                        activeClipboardTarget == ClipboardPanelTarget.CARD_DELETE &&
                        activeClipboardCardIndex == i

                    keyPaint.color = if (cardPressed) Theme.KEY_CHAR_BG else Theme.KEY_DIGIT_BG
                    drawRectF.set(cardLeft, top, cardRight, bottom)
                    drawRoundRect(drawRectF, cardR, cardR, keyPaint)

                    // Text preview (1 or 2 lines)
                    val textLeft = cardLeft + 13f * d
                    val textMaxW = (cardRight - deleteZoneW - 6f * d - textLeft).coerceAtLeast(20f * d)
                    drawClipboardCardText(
                        canvas = this,
                        rawText = entries[i].text,
                        left = textLeft,
                        centerY = (top + bottom) * 0.5f,
                        maxWidth = textMaxW,
                    )

                    // Delete '×' icon on right edge of card
                    val delCx = cardRight - deleteZoneW * 0.5f
                    val delCy = (top + bottom) * 0.5f
                    if (deletePressed) {
                        keyPaint.color = Theme.KEY_MOD_BG
                        drawCircle(delCx, delCy, 15f * d, keyPaint)
                    }
                    iconStrokePaint.color = if (deletePressed) Theme.TEXT_PRIMARY else Theme.TEXT_HINT
                    iconStrokePaint.strokeWidth = 1.75f * d
                    val r = 4.3f * d
                    drawLine(delCx - r, delCy - r, delCx + r, delCy + r, iconStrokePaint)
                    drawLine(delCx + r, delCy - r, delCx - r, delCy + r, iconStrokePaint)
                }

                if (maxScroll > 0f) {
                    val viewportH = clipboardListBottom - clipboardListTop
                    val contentH = viewportH + maxScroll
                    val thumbH = (viewportH * (viewportH / contentH)).coerceAtLeast(20f * d)
                    val thumbTop = clipboardListTop + (viewportH - thumbH) * (clipboardScrollY / maxScroll)
                    keyPaint.color = Theme.KEY_CHAR_BG
                    drawRectF.set(w - 4.5f * d, thumbTop, w - 2.0f * d, thumbTop + thumbH)
                    drawRoundRect(drawRectF, 1.5f * d, 1.5f * d, keyPaint)
                }
            }
        }

        // Bottom bar: Return to keyboard (left), count hint (center), Clear (right)
        val btnRadius = cornerRadiusPx
        keyPaint.color = resolveKeyBackground(
            KeyStyle.MODIFIER,
            pressed = activeClipboardTarget == ClipboardPanelTarget.CLOSE,
        )
        canvas.drawRoundRect(clipboardCloseRect, btnRadius, btnRadius, keyPaint)
        drawKeyboardReturnIcon(
            canvas = canvas,
            cx = clipboardCloseRect.centerX(),
            cy = clipboardCloseRect.centerY(),
            color = Theme.TEXT_MOD,
        )

        if (entries.isNotEmpty()) {
            labelPaint.color = Theme.TEXT_HINT
            labelPaint.textSize = 12.2f * d
            val countFm = labelPaint.fontMetrics
            val countBaseline = clipboardCloseRect.centerY() - (countFm.ascent + countFm.descent) * 0.5f
            canvas.drawText(
                "${entries.size} / ${ClipboardController.MAX_HISTORY_ITEMS}",
                w * 0.5f,
                countBaseline,
                labelPaint,
            )

            keyPaint.color = resolveKeyBackground(
                KeyStyle.MODIFIER,
                pressed = activeClipboardTarget == ClipboardPanelTarget.CLEAR_ALL,
            )
            canvas.drawRoundRect(clipboardClearRect, btnRadius, btnRadius, keyPaint)
            labelPaint.color = Theme.TEXT_MOD
            labelPaint.textSize = 14.2f * d
            val fm = labelPaint.fontMetrics
            val baseline = clipboardClearRect.centerY() - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(
                state.language.clearLabel,
                clipboardClearRect.centerX(),
                baseline,
                labelPaint,
            )
        }
    }

    private fun drawClipboardCardText(
        canvas: Canvas,
        rawText: String,
        left: Float,
        centerY: Float,
        maxWidth: Float,
    ) {
        val d = density
        val snippet = formatClipboardPreview(rawText)
        leftTextPaint.color = Theme.TEXT_PRIMARY
        leftTextPaint.textSize = Theme.TEXT_CLIPBOARD_ITEM_DP * d
        val fm = leftTextPaint.fontMetrics
        val textCenterOffset = -(fm.ascent + fm.descent) * 0.5f

        val firstCount = leftTextPaint.breakText(snippet, true, maxWidth, null)
        if (firstCount >= snippet.length) {
            canvas.drawText(snippet, left, centerY + textCenterOffset, leftTextPaint)
            return
        }

        // Split cleanly at a space boundary on line 1 when reasonably close to end
        var splitAt = firstCount
        val lastSpace = snippet.lastIndexOf(' ', startIndex = (firstCount - 1).coerceAtLeast(0))
        if (lastSpace >= (firstCount * 0.6f).toInt()) {
            splitAt = lastSpace + 1
        }
        val line1 = snippet.substring(0, splitAt).trimEnd()
        val remainder = snippet.substring(splitAt).trimStart()
        val secondCount = leftTextPaint.breakText(remainder, true, maxWidth, null)
        val line2 = if (secondCount >= remainder.length) {
            remainder
        } else {
            val safeEnd = (secondCount - 1).coerceAtLeast(0)
            remainder.substring(0, safeEnd).trimEnd() + "…"
        }

        val lineHalfGap = 8.8f * d
        canvas.drawText(line1, left, centerY - lineHalfGap + textCenterOffset, leftTextPaint)
        if (line2.isNotEmpty()) {
            leftTextPaint.color = Theme.TEXT_DIGIT
            canvas.drawText(line2, left, centerY + lineHalfGap + textCenterOffset, leftTextPaint)
        }
    }

    private fun formatClipboardPreview(raw: String): String {
        val limit = raw.length.coerceAtMost(220)
        val sb = StringBuilder(limit)
        var lastWasSpace = false
        var i = 0
        while (i < limit) {
            val ch = raw[i]
            when {
                ch == '\r' -> {
                    if (i + 1 < limit && raw[i + 1] == '\n') i++
                    if (sb.isNotEmpty() && !lastWasSpace) sb.append(' ')
                    sb.append('↵')
                    sb.append(' ')
                    lastWasSpace = true
                }
                ch == '\n' -> {
                    if (sb.isNotEmpty() && !lastWasSpace) sb.append(' ')
                    sb.append('↵')
                    sb.append(' ')
                    lastWasSpace = true
                }
                ch.isWhitespace() -> {
                    if (sb.isNotEmpty() && !lastWasSpace) {
                        sb.append(' ')
                        lastWasSpace = true
                    }
                }
                else -> {
                    sb.append(ch)
                    lastWasSpace = false
                }
            }
            i++
        }
        if (raw.length > limit) {
            sb.append('…')
        }
        return sb.toString().trim()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (state.voiceUiState.visible) {
            return handleVoicePanelTouch(event)
        }

        val topBarBottomPx = Theme.TOP_BAR_HEIGHT_DP * density
        if (inTopBarGesture || (event.actionMasked == MotionEvent.ACTION_DOWN && event.y < topBarBottomPx)) {
            return handleTopBarTouch(event)
        }

        if (state.clipboardPanelVisible || inClipboardPanelGesture) {
            return handleClipboardPanelTouch(event)
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val pointerId = event.getPointerId(0)
                startPointerOnKey(pointerId, event.x, event.y)
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // Multi-touch fast typing: commit current held key immediately before activating new key
                val idx = event.actionIndex
                val newY = event.getY(idx)
                finishActivePointer(commit = true)
                if (newY >= topBarBottomPx) {
                    val pointerId = event.getPointerId(idx)
                    startPointerOnKey(pointerId, event.getX(idx), newY)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                lastTouchX = x
                lastTouchY = y
                if (inLongPressPicker) {
                    if (!pickerUnlockedMove &&
                        hypot(x - pickerOriginX, y - pickerOriginY) >= touchSlopPx * 0.5f
                    ) {
                        pickerUnlockedMove = true
                    }
                    if (pickerUnlockedMove) {
                        popupOverlay.updateSelection(x, y)
                    }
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

    private fun handleTopBarTouch(event: MotionEvent): Boolean {
        if (width > 0) {
            computeTopBarBounds(width.toFloat())
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelTimers()
                popupOverlay.dismiss()
                inTopBarGesture = true
                activePointerId = event.getPointerId(0)
                val target = findTopBarTargetAt(event.x, event.y)
                activeTopBarTarget = target
                if (target != null) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx >= 0 && activeTopBarTarget != null) {
                    val current = findTopBarTargetAt(event.getX(idx), event.getY(idx))
                    if (current != activeTopBarTarget) {
                        activeTopBarTarget = null
                        invalidate()
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP &&
                    event.getPointerId(event.actionIndex) != activePointerId
                ) {
                    return true
                }
                val target = activeTopBarTarget
                inTopBarGesture = false
                activeTopBarTarget = null
                activePointerId = MotionEvent.INVALID_POINTER_ID
                invalidate()
                when (target) {
                    TopBarTarget.LEFT_ACTION -> listener.onTopBarLeftActionTapped()
                    TopBarTarget.SUGGESTION_0 -> listener.onSuggestionTapped(0)
                    TopBarTarget.SUGGESTION_1 -> listener.onSuggestionTapped(1)
                    TopBarTarget.SUGGESTION_2 -> listener.onSuggestionTapped(2)
                    TopBarTarget.QUICK_PASTE -> listener.onQuickPasteTapped()
                    TopBarTarget.CLIPBOARD_HISTORY -> listener.onToggleClipboardPanel()
                    TopBarTarget.MIC -> listener.onStartVoiceInput()
                    null -> Unit
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                inTopBarGesture = false
                activeTopBarTarget = null
                activePointerId = MotionEvent.INVALID_POINTER_ID
                invalidate()
                return true
            }
        }
        return true
    }

    private fun findTopBarTargetAt(x: Float, y: Float): TopBarTarget? {
        val d = density
        val barH = Theme.TOP_BAR_HEIGHT_DP * d
        if (y < 0f || y > barH + 4f * d) return null
        val clampedY = y.coerceIn(0f, barH - 0.1f)
        if (topBarSettingsRect.contains(x, clampedY)) {
            return TopBarTarget.LEFT_ACTION
        }
        if (!topBarMicRect.isEmpty && topBarMicRect.contains(x, clampedY)) {
            return TopBarTarget.MIC
        }
        if (topBarClipboardRect.contains(x, clampedY)) {
            return TopBarTarget.CLIPBOARD_HISTORY
        }
        for (i in 0 until topBarSuggestionCount) {
            if (topBarSuggestionRects[i].contains(x, clampedY)) {
                return suggestionTargetFor(i)
            }
        }
        if (topBarPasteVisible &&
            !topBarPasteRect.isEmpty &&
            x >= topBarPasteRect.left - 6f * d &&
            x <= topBarPasteRect.right + 6f * d
        ) {
            return TopBarTarget.QUICK_PASTE
        }
        return null
    }

    private fun suggestionTargetFor(index: Int): TopBarTarget = when (index) {
        0 -> TopBarTarget.SUGGESTION_0
        1 -> TopBarTarget.SUGGESTION_1
        else -> TopBarTarget.SUGGESTION_2
    }

    private fun drawSuggestionStrip(canvas: Canvas, barH: Float) {
        val d = density
        val eval = state.suggestionEvaluation
        val count = topBarSuggestionCount.coerceAtMost(eval.slots.size)
        if (count <= 0) return

        val pillH = Theme.TOP_BAR_PILL_HEIGHT_DP * d
        val pillTop = (barH - pillH) * 0.5f
        val pillBottom = pillTop + pillH
        val pillRadius = 9.5f * d
        val pillInsetX = 2.5f * d

        for (i in 0 until count) {
            val cand = eval.slots[i]
            val slotRect = topBarSuggestionRects[i]
            if (slotRect.isEmpty) continue

            val pressed = activeTopBarTarget == suggestionTargetFor(i)
            if (cand.isAutoCorrect) {
                drawRectF.set(
                    slotRect.left + pillInsetX,
                    pillTop,
                    slotRect.right - pillInsetX,
                    pillBottom,
                )
                keyPaint.color = if (pressed) Theme.KEY_SPACE_PRESSED_BG else Theme.KEY_SPACE_BG
                canvas.drawRoundRect(drawRectF, pillRadius, pillRadius, keyPaint)
                pillBorderPaint.strokeWidth = 1f * d
                canvas.drawRoundRect(drawRectF, pillRadius, pillRadius, pillBorderPaint)
            } else if (pressed) {
                drawRectF.set(
                    slotRect.left + pillInsetX,
                    pillTop,
                    slotRect.right - pillInsetX,
                    pillBottom,
                )
                keyPaint.color = Theme.KEY_MOD_BG
                canvas.drawRoundRect(drawRectF, pillRadius, pillRadius, keyPaint)
            }

            val isPrimary = i == eval.centerIndex && !cand.isLiteralKeep
            suggestionTextPaint.typeface = if (cand.isAutoCorrect || isPrimary) {
                typefaceMedium
            } else {
                Typeface.SANS_SERIF
            }
            suggestionTextPaint.color = when {
                cand.isAutoCorrect -> Theme.TEXT_PRIMARY
                cand.isLiteralKeep -> Theme.TEXT_MOD
                isPrimary -> Theme.TEXT_PRIMARY
                else -> Theme.TEXT_PUNCT
            }

            val maxTextW = (slotRect.width() - 12f * d).coerceAtLeast(16f * d)
            var sizePx = Theme.TEXT_SUGGESTION_DP * d
            val minSizePx = 11.8f * d
            suggestionTextPaint.textSize = sizePx
            var measured = suggestionTextPaint.measureText(cand.text)
            while (measured > maxTextW && sizePx > minSizePx) {
                sizePx = (sizePx - 0.6f * d).coerceAtLeast(minSizePx)
                suggestionTextPaint.textSize = sizePx
                measured = suggestionTextPaint.measureText(cand.text)
            }
            val displayLabel = if (measured > maxTextW) {
                TextUtils.ellipsize(cand.text, suggestionTextPaint, maxTextW, TextUtils.TruncateAt.END).toString()
            } else {
                cand.text
            }

            val fm = suggestionTextPaint.fontMetrics
            val baseline = barH * 0.5f - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(displayLabel, slotRect.centerX(), baseline, suggestionTextPaint)

            if (i < count - 1) {
                val nextCand = eval.slots[i + 1]
                if (!cand.isAutoCorrect && !nextCand.isAutoCorrect) {
                    val divH = 15f * d
                    val divTop = (barH - divH) * 0.5f
                    iconStrokePaint.color = Theme.SUGGESTION_DIVIDER
                    iconStrokePaint.strokeWidth = 1f * d
                    canvas.drawLine(slotRect.right, divTop, slotRect.right, divTop + divH, iconStrokePaint)
                }
            }
        }
    }

    private fun handleClipboardPanelTouch(event: MotionEvent): Boolean {
        if (width > 0 && clipboardListBottom <= clipboardListTop) {
            computeClipboardPanelBounds(width.toFloat(), height.toFloat())
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelTimers()
                inClipboardPanelGesture = true
                isScrollingClipboard = false
                activePointerId = event.getPointerId(0)
                clipboardTouchDownY = event.y
                clipboardLastMoveY = event.y
                val hit = findClipboardTargetAt(event.x, event.y)
                activeClipboardTarget = hit.first
                activeClipboardCardIndex = hit.second
                if (hit.first != null) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                val entriesCount = clipboardController.entries.size
                val maxScroll = maxClipboardScrollPx(entriesCount)

                if (!isScrollingClipboard &&
                    maxScroll > 0f &&
                    clipboardTouchDownY in clipboardListTop..clipboardListBottom &&
                    abs(y - clipboardTouchDownY) > touchSlopPx
                ) {
                    isScrollingClipboard = true
                    activeClipboardTarget = null
                    activeClipboardCardIndex = -1
                }

                if (isScrollingClipboard) {
                    val dy = clipboardLastMoveY - y
                    clipboardScrollY = (clipboardScrollY + dy).coerceIn(0f, maxScroll)
                    clipboardLastMoveY = y
                    invalidate()
                } else if (activeClipboardTarget != null) {
                    val current = findClipboardTargetAt(x, y)
                    if (current.first != activeClipboardTarget || current.second != activeClipboardCardIndex) {
                        activeClipboardTarget = null
                        activeClipboardCardIndex = -1
                        invalidate()
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP &&
                    event.getPointerId(event.actionIndex) != activePointerId
                ) {
                    return true
                }
                val target = activeClipboardTarget
                val cardIdx = activeClipboardCardIndex
                val wasScrolling = isScrollingClipboard

                inClipboardPanelGesture = false
                isScrollingClipboard = false
                activeClipboardTarget = null
                activeClipboardCardIndex = -1
                activePointerId = MotionEvent.INVALID_POINTER_ID
                invalidate()

                if (!wasScrolling) {
                    val entries = clipboardController.entries
                    when (target) {
                        ClipboardPanelTarget.CLOSE -> listener.onToggleClipboardPanel()
                        ClipboardPanelTarget.CLEAR_ALL -> listener.onClipboardClearAll()
                        ClipboardPanelTarget.CARD -> {
                            entries.getOrNull(cardIdx)?.let { listener.onClipboardEntryTapped(it) }
                        }
                        ClipboardPanelTarget.CARD_DELETE -> {
                            entries.getOrNull(cardIdx)?.let { listener.onClipboardEntryDeleted(it.id) }
                        }
                        null -> Unit
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                inClipboardPanelGesture = false
                isScrollingClipboard = false
                activeClipboardTarget = null
                activeClipboardCardIndex = -1
                activePointerId = MotionEvent.INVALID_POINTER_ID
                invalidate()
                return true
            }
        }
        return true
    }

    private fun findClipboardTargetAt(x: Float, y: Float): Pair<ClipboardPanelTarget?, Int> {
        val d = density
        val pad = 4f * d
        if (x >= clipboardCloseRect.left - pad &&
            x <= clipboardCloseRect.right + pad &&
            y >= clipboardCloseRect.top - pad &&
            y <= clipboardCloseRect.bottom + pad
        ) {
            return ClipboardPanelTarget.CLOSE to -1
        }
        val entries = clipboardController.entries
        if (entries.isNotEmpty() &&
            x >= clipboardClearRect.left - pad &&
            x <= clipboardClearRect.right + pad &&
            y >= clipboardClearRect.top - pad &&
            y <= clipboardClearRect.bottom + pad
        ) {
            return ClipboardPanelTarget.CLEAR_ALL to -1
        }

        if (y in clipboardListTop..clipboardListBottom && entries.isNotEmpty()) {
            val cardMargin = 8f * d
            val cardLeft = cardMargin
            val cardRight = width - cardMargin
            if (x in cardLeft..cardRight) {
                val cardH = CLIPBOARD_CARD_HEIGHT_DP * d
                val cardGap = CLIPBOARD_CARD_GAP_DP * d
                val stride = cardH + cardGap
                val relY = y - clipboardListTop + clipboardScrollY
                if (relY >= 0f) {
                    val idx = (relY / stride).toInt()
                    val offsetInStride = relY - idx * stride
                    if (idx in entries.indices && offsetInStride <= cardH) {
                        val deleteZoneLeft = cardRight - 42f * d
                        return if (x >= deleteZoneLeft) {
                            ClipboardPanelTarget.CARD_DELETE to idx
                        } else {
                            ClipboardPanelTarget.CARD to idx
                        }
                    }
                }
            }
        }
        return null to -1
    }

    private fun startPointerOnKey(pointerId: Int, x: Float, y: Float) {
        cancelTimers()
        popupOverlay.dismiss()
        inLongPressPicker = false
        pickerUnlockedMove = false
        activeActionConsumedOnDown = false
        lastTouchX = x
        lastTouchY = y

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
                scheduleKeyLongPressIfApplicable(key)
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
        scheduleKeyLongPressIfApplicable(hovered)
        invalidate()
    }

    private fun scheduleKeyLongPressIfApplicable(key: PlacedKey) {
        if (key.spec.popup != null) {
            postDelayed(longPressRunnable, Theme.LONG_PRESS_DELAY_MS)
        } else if (key.spec.action == KeyAction.Space &&
            key.spec.style == KeyStyle.SPACE &&
            state.isVoiceInputAvailable
        ) {
            postDelayed(spaceVoiceLongPressRunnable, Theme.SPACE_VOICE_LONG_PRESS_DELAY_MS)
        } else if (key.spec.action == KeyAction.ToggleLanguage) {
            postDelayed(globeSettingsLongPressRunnable, Theme.LONG_PRESS_DELAY_MS)
        }
    }

    private fun finishActivePointer(commit: Boolean) {
        cancelTimers()
        val key = activeKey
        val wasPicker = inLongPressPicker
        val wasConsumed = activeActionConsumedOnDown
        val pickedText = if (wasPicker && commit) popupOverlay.selectedText() else null
        val commitX = lastTouchX
        val commitY = lastTouchY

        popupOverlay.dismiss()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activeKey = null
        activeActionConsumedOnDown = false
        inLongPressPicker = false
        pickerUnlockedMove = false

        if (commit) {
            if (pickedText != null) {
                listener.onCommitText(pickedText)
            } else if (key != null && !wasConsumed) {
                listener.onKeyAction(
                    action = key.spec.action,
                    touchXPx = commitX,
                    touchYPx = commitY,
                    viewWidthPx = width.toFloat(),
                    density = density,
                )
            }
        }
        invalidate()
    }

    private fun handleVoicePanelTouch(event: MotionEvent): Boolean {
        if (width > 0 && voiceMicRadius <= 0f) {
            computeVoicePanelBounds(width.toFloat(), height.toFloat())
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelTimers()
                val target = findVoiceTargetAt(event.x, event.y)
                activePointerId = event.getPointerId(0)
                activeVoiceTarget = target
                if (target != null) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    if (target == VoiceTarget.BACKSPACE) {
                        listener.onBackspace()
                        postDelayed(backspaceRepeatRunnable, Theme.BACKSPACE_INITIAL_DELAY_MS)
                    }
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx >= 0 && activeVoiceTarget != null) {
                    val current = findVoiceTargetAt(event.getX(idx), event.getY(idx))
                    if (current != activeVoiceTarget) {
                        cancelTimers()
                        activeVoiceTarget = null
                        invalidate()
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP &&
                    event.getPointerId(event.actionIndex) != activePointerId
                ) {
                    return true
                }
                val target = activeVoiceTarget
                cancelTimers()
                activePointerId = MotionEvent.INVALID_POINTER_ID
                activeVoiceTarget = null
                invalidate()
                when (target) {
                    VoiceTarget.MIC -> listener.onVoiceMicTapped()
                    VoiceTarget.CLOSE -> listener.onVoiceCloseTapped()
                    VoiceTarget.ENTER -> listener.onVoiceEnterTapped()
                    VoiceTarget.BACKSPACE, null -> Unit
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelTimers()
                activePointerId = MotionEvent.INVALID_POINTER_ID
                activeVoiceTarget = null
                invalidate()
                return true
            }
        }
        return true
    }

    private fun computeVoicePanelBounds(w: Float, h: Float) {
        val d = density
        val side = Theme.SIDE_MARGIN_DP * d
        val gap = Theme.KEY_GAP_TIGHT_DP * d
        val bottomY = h - Theme.PADDING_BOTTOM_DP * d
        val topY = bottomY - Theme.BOTTOM_ROW_HEIGHT_DP * d

        val closeWidth = 74f * d
        val enterWidth = 74f * d
        val backspaceWidth = 64f * d

        voiceCloseRect.set(side, topY, side + closeWidth, bottomY)
        voiceEnterRect.set(w - side - enterWidth, topY, w - side, bottomY)
        voiceBackspaceRect.set(
            voiceEnterRect.left - gap - backspaceWidth,
            topY,
            voiceEnterRect.left - gap,
            bottomY,
        )

        voiceMicCx = w * 0.5f
        voiceMicCy = (topY + 58f * d) * 0.5f
        voiceMicRadius = 33f * d
    }

    private fun findVoiceTargetAt(x: Float, y: Float): VoiceTarget? {
        val d = density
        val pad = 6f * d
        if (x >= voiceCloseRect.left - pad &&
            x <= voiceCloseRect.right + pad &&
            y >= voiceCloseRect.top - pad &&
            y <= voiceCloseRect.bottom + pad
        ) {
            return VoiceTarget.CLOSE
        }
        if (x >= voiceEnterRect.left - gapHalf(d) &&
            x <= voiceEnterRect.right + pad &&
            y >= voiceEnterRect.top - pad &&
            y <= voiceEnterRect.bottom + pad
        ) {
            return VoiceTarget.ENTER
        }
        if (x >= voiceBackspaceRect.left - pad &&
            x <= voiceBackspaceRect.right + gapHalf(d) &&
            y >= voiceBackspaceRect.top - pad &&
            y <= voiceBackspaceRect.bottom + pad
        ) {
            return VoiceTarget.BACKSPACE
        }
        val dist = hypot(x - voiceMicCx, y - voiceMicCy)
        if (dist <= voiceMicRadius + 14f * d) {
            return VoiceTarget.MIC
        }
        return null
    }

    private fun gapHalf(d: Float): Float = (Theme.KEY_GAP_TIGHT_DP * 0.5f) * d

    private fun drawVoicePanel(canvas: Canvas) {
        val d = density
        if (voiceMicRadius <= 0f && width > 0) {
            computeVoicePanelBounds(width.toFloat(), height.toFloat())
        }
        val ui = state.voiceUiState
        val radius = cornerRadiusPx

        // Status title & secondary hint
        val statusText = resolveVoiceStatusText(ui)
        labelPaint.color = if (ui.phase == VoicePhase.ERROR) {
            Theme.VOICE_ERROR_TEXT
        } else {
            Theme.TEXT_PRIMARY
        }
        labelPaint.textSize = 16.5f * d
        canvas.drawText(statusText, width * 0.5f, 34f * d, labelPaint)

        val hintText = when (ui.phase) {
            VoicePhase.CONNECTING, VoicePhase.LISTENING ->
                resources.getString(R.string.voice_hint_tap_to_stop)
            VoicePhase.ERROR ->
                resources.getString(R.string.voice_hint_tap_to_retry)
            VoicePhase.FINISHING, VoicePhase.IDLE -> null
        }
        if (hintText != null) {
            labelPaint.color = Theme.TEXT_HINT
            labelPaint.textSize = 12.8f * d
            canvas.drawText(hintText, width * 0.5f, 54f * d, labelPaint)
        }

        // Animated RMS + idle breathing halos while active
        if (ui.phase == VoicePhase.CONNECTING ||
            ui.phase == VoicePhase.LISTENING ||
            ui.phase == VoicePhase.FINISHING
        ) {
            val breath = 0.05f * (0.5f + 0.5f * sin(breathRadians))
            val level = (smoothedVoiceAmp + breath).coerceIn(0f, 1f)
            keyPaint.color = Theme.VOICE_HALO_OUTER
            canvas.drawCircle(voiceMicCx, voiceMicCy, voiceMicRadius + (7f + 24f * level) * d, keyPaint)
            keyPaint.color = Theme.VOICE_HALO_INNER
            canvas.drawCircle(voiceMicCx, voiceMicCy, voiceMicRadius + (3f + 13f * level) * d, keyPaint)
        }

        // Center microphone circle
        val micPressed = activeVoiceTarget == VoiceTarget.MIC
        keyPaint.color = if (ui.phase == VoicePhase.ERROR) {
            if (micPressed) Theme.KEY_CHAR_PRESSED_BG else Theme.KEY_CHAR_BG
        } else {
            if (micPressed) Theme.KEY_ENTER_PRESSED_BG else Theme.KEY_ENTER_BG
        }
        canvas.drawCircle(voiceMicCx, voiceMicCy, voiceMicRadius, keyPaint)
        drawMicrophoneIcon(
            canvas = canvas,
            cx = voiceMicCx,
            cy = voiceMicCy,
            scale = 1.75f,
            color = Theme.TEXT_ENTER,
        )

        // Bottom-left: Return to keyboard button
        keyPaint.color = resolveKeyBackground(
            KeyStyle.MODIFIER,
            pressed = activeVoiceTarget == VoiceTarget.CLOSE,
        )
        canvas.drawRoundRect(voiceCloseRect, radius, radius, keyPaint)
        drawKeyboardReturnIcon(
            canvas = canvas,
            cx = voiceCloseRect.centerX(),
            cy = voiceCloseRect.centerY(),
            color = Theme.TEXT_MOD,
        )

        // Bottom-right: Backspace + Contextual Enter
        keyPaint.color = resolveKeyBackground(
            KeyStyle.MODIFIER,
            pressed = activeVoiceTarget == VoiceTarget.BACKSPACE,
        )
        canvas.drawRoundRect(voiceBackspaceRect, radius, radius, keyPaint)
        iconStrokePaint.color = Theme.TEXT_MOD
        iconFillPaint.color = Theme.TEXT_MOD
        drawBackspaceIcon(canvas, voiceBackspaceRect.centerX(), voiceBackspaceRect.centerY())

        keyPaint.color = resolveKeyBackground(
            KeyStyle.ENTER,
            pressed = activeVoiceTarget == VoiceTarget.ENTER,
        )
        canvas.drawRoundRect(voiceEnterRect, radius, radius, keyPaint)
        iconStrokePaint.color = Theme.TEXT_ENTER
        iconFillPaint.color = Theme.TEXT_ENTER
        drawEnterIcon(canvas, voiceEnterRect.centerX(), voiceEnterRect.centerY(), state.enterAction)
    }

    private fun resolveVoiceStatusText(ui: VoiceUiState): String = when (ui.phase) {
        VoicePhase.CONNECTING -> resources.getString(R.string.voice_status_connecting)
        VoicePhase.LISTENING, VoicePhase.IDLE -> resources.getString(R.string.voice_status_listening)
        VoicePhase.FINISHING -> resources.getString(R.string.voice_status_finishing)
        VoicePhase.ERROR -> when (ui.errorKind) {
            VoiceErrorKind.MIC_BUSY -> resources.getString(R.string.voice_error_mic_busy)
            VoiceErrorKind.MIC_UNAVAILABLE -> resources.getString(R.string.voice_error_mic_unavailable)
            VoiceErrorKind.AUTH -> resources.getString(R.string.voice_error_auth)
            VoiceErrorKind.RATE_LIMIT -> resources.getString(R.string.voice_error_rate_limit)
            VoiceErrorKind.NETWORK, null -> resources.getString(R.string.voice_error_network)
        }
    }

    private fun syncVoiceAnimator() {
        val ui = state.voiceUiState
        val shouldAnimate = isAttachedToWindow &&
            ui.visible &&
            (ui.phase == VoicePhase.CONNECTING ||
                ui.phase == VoicePhase.LISTENING ||
                ui.phase == VoicePhase.FINISHING)
        if (shouldAnimate) {
            if (!pulseAnimator.isStarted) {
                pulseAnimator.start()
            }
        } else {
            if (pulseAnimator.isStarted) {
                pulseAnimator.cancel()
            }
            smoothedVoiceAmp = 0f
        }
    }

    private fun syncAiAnimator() {
        val shouldAnimate = isAttachedToWindow &&
            !state.voiceUiState.visible &&
            state.aiProofreadUiState == AiProofreadUiState.LOADING
        if (shouldAnimate) {
            if (!aiPulseAnimator.isStarted) {
                aiPulseAnimator.start()
            }
        } else if (aiPulseAnimator.isStarted) {
            aiPulseAnimator.cancel()
        }
    }

    private fun cancelTimers() {
        removeCallbacks(longPressRunnable)
        removeCallbacks(spaceVoiceLongPressRunnable)
        removeCallbacks(globeSettingsLongPressRunnable)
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

    private fun drawSettingsGearIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        color: Int,
    ) {
        val s = density
        iconStrokePaint.color = color
        iconStrokePaint.strokeWidth = 1.65f * s

        val teeth = 8
        val step = (Math.PI * 2.0 / teeth).toFloat()
        val rInner = 7.0f * s
        val rOuter = 9.4f * s

        iconPath.reset()
        for (i in 0 until teeth) {
            val base = i * step
            val a0 = base
            val a1 = base + step * 0.17f
            val a2 = base + step * 0.50f
            val a3 = base + step * 0.67f

            val x0 = cx + rInner * cos(a0)
            val y0 = cy + rInner * sin(a0)
            if (i == 0) {
                iconPath.moveTo(x0, y0)
            } else {
                iconPath.lineTo(x0, y0)
            }
            iconPath.lineTo(cx + rOuter * cos(a1), cy + rOuter * sin(a1))
            iconPath.lineTo(cx + rOuter * cos(a2), cy + rOuter * sin(a2))
            iconPath.lineTo(cx + rInner * cos(a3), cy + rInner * sin(a3))
        }
        iconPath.close()
        canvas.drawPath(iconPath, iconStrokePaint)

        canvas.drawCircle(cx, cy, 3.1f * s, iconStrokePaint)
    }

    private fun drawAiSparklesIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        scale: Float,
        color: Int,
    ) {
        val s = density * scale
        iconFillPaint.color = color

        // Primary 4-point sparkle star
        drawFourPointStar(canvas, cx - 2.0f * s, cy + 1.2f * s, outerR = 7.4f * s, innerR = 2.0f * s)
        // Companion upper-right mini sparkle
        drawFourPointStar(canvas, cx + 6.0f * s, cy - 5.6f * s, outerR = 3.5f * s, innerR = 0.95f * s)
        // Tiny lower-right accent dot
        canvas.drawCircle(cx + 5.6f * s, cy + 5.6f * s, 1.05f * s, iconFillPaint)
    }

    private fun drawFourPointStar(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        outerR: Float,
        innerR: Float,
    ) {
        iconPath.reset()
        iconPath.moveTo(cx, cy - outerR)
        iconPath.quadTo(cx + innerR * 0.45f, cy - innerR * 0.45f, cx + outerR, cy)
        iconPath.quadTo(cx + innerR * 0.45f, cy + innerR * 0.45f, cx, cy + outerR)
        iconPath.quadTo(cx - innerR * 0.45f, cy + innerR * 0.45f, cx - outerR, cy)
        iconPath.quadTo(cx - innerR * 0.45f, cy - innerR * 0.45f, cx, cy - outerR)
        iconPath.close()
        canvas.drawPath(iconPath, iconFillPaint)
    }

    private fun drawUndoArrowIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        color: Int,
    ) {
        val s = density
        iconStrokePaint.color = color
        iconStrokePaint.strokeWidth = 1.85f * s

        drawRectF.set(cx - 5.2f * s, cy - 3.8f * s, cx + 6.4f * s, cy + 6.8f * s)
        canvas.drawArc(drawRectF, 200f, 225f, false, iconStrokePaint)

        iconPath.reset()
        iconPath.moveTo(cx - 2.2f * s, cy - 5.8f * s)
        iconPath.lineTo(cx - 6.3f * s, cy - 2.6f * s)
        iconPath.lineTo(cx - 1.9f * s, cy + 0.1f * s)
        canvas.drawPath(iconPath, iconStrokePaint)
    }

    private fun drawClipboardIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        scale: Float,
        color: Int,
    ) {
        drawClipboardGlyph(
            canvas = canvas,
            cx = cx,
            cy = cy,
            density = density,
            scale = scale,
            color = color,
            strokePaint = iconStrokePaint,
            path = iconPath,
            rectF = drawRectF,
        )
    }

    private fun drawMicrophoneIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        scale: Float,
        color: Int,
    ) {
        val s = density * scale
        iconFillPaint.color = color
        iconStrokePaint.color = color
        iconStrokePaint.strokeWidth = 1.65f * s

        // Vertical capsule head (Yandex Keyboard style)
        val halfW = 2.45f * s
        drawRectF.set(cx - halfW, cy - 6.8f * s, cx + halfW, cy + 1.3f * s)
        canvas.drawRoundRect(drawRectF, halfW, halfW, iconFillPaint)

        // U-cradle arc around lower capsule
        val arcR = 4.95f * s
        val arcCy = cy - 1.15f * s
        drawRectF.set(cx - arcR, arcCy - arcR, cx + arcR, arcCy + arcR)
        canvas.drawArc(drawRectF, 0f, 180f, false, iconStrokePaint)

        // Short vertical stem
        canvas.drawLine(cx, arcCy + arcR, cx, cy + 6.6f * s, iconStrokePaint)
    }

    private fun drawKeyboardReturnIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        color: Int,
    ) {
        val s = density
        iconStrokePaint.color = color
        iconFillPaint.color = color
        iconStrokePaint.strokeWidth = 1.9f * s

        drawRectF.set(cx - 11.5f * s, cy - 7.2f * s, cx + 11.5f * s, cy + 7.2f * s)
        canvas.drawRoundRect(drawRectF, 2.4f * s, 2.4f * s, iconStrokePaint)

        val dotR = 1.15f * s
        val cols = floatArrayOf(-6.6f, -2.2f, 2.2f, 6.6f)
        for (dx in cols) {
            canvas.drawCircle(cx + dx * s, cy - 3.0f * s, dotR, iconFillPaint)
            canvas.drawCircle(cx + dx * s, cy + 0.3f * s, dotR, iconFillPaint)
        }
        canvas.drawLine(cx - 5.2f * s, cy + 3.9f * s, cx + 5.2f * s, cy + 3.9f * s, iconStrokePaint)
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

    companion object {
        private const val CLIPBOARD_CARD_HEIGHT_DP: Float = 48.0f
        private const val CLIPBOARD_CARD_GAP_DP: Float = 6.0f

        internal fun drawClipboardGlyph(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            density: Float,
            scale: Float,
            color: Int,
            strokePaint: Paint,
            path: Path,
            rectF: RectF,
        ) {
            val s = density * scale
            strokePaint.color = color
            strokePaint.strokeWidth = 1.7f * s

            val left = cx - 6.4f * s
            val right = cx + 6.4f * s
            val top = cy - 6.4f * s
            val bottom = cy + 8.4f * s
            val corner = 1.8f * s
            val tabHalf = 3.2f * s

            path.reset()
            path.moveTo(cx - tabHalf, top)
            path.lineTo(left + corner, top)
            path.quadTo(left, top, left, top + corner)
            path.lineTo(left, bottom - corner)
            path.quadTo(left, bottom, left + corner, bottom)
            path.lineTo(right - corner, bottom)
            path.quadTo(right, bottom, right, bottom - corner)
            path.lineTo(right, top + corner)
            path.quadTo(right, top, right - corner, top)
            path.lineTo(cx + tabHalf, top)
            canvas.drawPath(path, strokePaint)

            rectF.set(cx - tabHalf, cy - 8.3f * s, cx + tabHalf, cy - 4.7f * s)
            canvas.drawRoundRect(rectF, 1.3f * s, 1.3f * s, strokePaint)

            canvas.drawLine(cx - 3.3f * s, cy - 0.3f * s, cx + 3.3f * s, cy - 0.3f * s, strokePaint)
            canvas.drawLine(cx - 3.3f * s, cy + 3.6f * s, cx + 1.8f * s, cy + 3.6f * s, strokePaint)
        }
    }
}
