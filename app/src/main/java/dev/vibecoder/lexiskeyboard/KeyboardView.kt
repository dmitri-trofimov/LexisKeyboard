package dev.vibecoder.lexiskeyboard

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import androidx.core.graphics.withClip
import androidx.core.graphics.withRotation
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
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
    private val templateStore: TemplateStore = TemplateStore(),
    private val hapticEngine: HapticEngine = HapticEngine(HapticEngine.NO_OP_BACKEND),
) : View(context) {

    interface Listener {
        fun onKeyAction(
            action: KeyAction,
            touchXPx: Float = -1f,
            touchYPx: Float = -1f,
            viewWidthPx: Float = 0f,
            density: Float = 1f,
            viewHeightPx: Float = 0f,
            topBarHeightPx: Float = 0f,
        )
        fun onCommitText(text: String)
        fun onSuggestionTapped(index: Int)
        fun onToggleToolbarExpanded()
        fun onCollapseToolbar()
        fun onAddWordToDictionary()
        fun onTopBarLeftActionTapped()
        fun onAiTranslateSelected(target: AiTranslateTarget)
        fun onSelectionCopyTapped()
        fun onSelectionCutTapped()
        fun onBackspace(graphemeCount: Int = 1, isRepeat: Boolean = false): Boolean
        fun onBackspaceSwipeStart(): Int
        fun onBackspaceSwipeUpdate(step: Int): Boolean
        fun onBackspaceSwipeEnd(commit: Boolean)
        fun onSpaceTrackpadStart(selectMode: Boolean = false): InputController.TrackpadBounds
        fun onSpaceTrackpadSelectModeChanged(selectMode: Boolean): InputController.TrackpadBounds
        fun onSpaceTrackpadStep(direction: Int): Boolean
        fun onSpaceTrackpadEnd()
        fun onShiftHoldActivated(): Boolean
        fun onShiftReleased(cancelled: Boolean, allowSelectionCaseCycle: Boolean = false)
        fun onSymbolsHoldStarted(): Boolean
        fun onSymbolsHoldActivated()
        fun onSymbolsReleased(cancelled: Boolean)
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
        fun onToggleTemplatesPanel()
        fun onTemplateEntryTapped(entry: TemplateEntry)
        fun onOpenTemplatesManager()
    }

    private enum class TopBarTarget {
        TOGGLE_TOOLBAR,
        DISMISS_EXPANDED_TOOLBAR,
        TOOL_SETTINGS,
        TOOL_ADD_WORD,
        TOOL_AI,
        TOOL_CLIPBOARD,
        TOOL_TEMPLATES,
        TOOL_VOICE,
        SUGGESTION_0,
        SUGGESTION_1,
        SUGGESTION_2,
        SELECTION_COPY,
        SELECTION_CUT,
        QUICK_PASTE,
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

    private enum class TemplatesPanelTarget {
        CLOSE,
        ACTION_MANAGE,
        CARD,
    }

    private val density: Float
        get() = resources.displayMetrics.density
    private var cachedMetrics: KeyboardMetrics = Theme.resolveMetrics(context, state.heightPreset)
    private var appliedThemePreset: KeyboardThemePreset = state.themePreset
    private var palette: KeyboardPalette = Theme.resolvePalette(state.themePreset)
    private fun currentMetrics(): KeyboardMetrics {
        if (cachedMetrics.preset != state.heightPreset) {
            cachedMetrics = Theme.resolveMetrics(context, state.heightPreset)
        }
        return cachedMetrics
    }
    private fun refreshCachedMetrics(): KeyboardMetrics =
        Theme.resolveMetrics(context, state.heightPreset).also { cachedMetrics = it }
    private val cornerRadiusPx: Float
        get() = currentMetrics().keyCornerRadiusDp * density
    private var touchSlopPx: Float = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val popupOverlay = KeyPopupOverlay(context)

    var onPopupShowingChanged: ((Boolean) -> Unit)?
        get() = popupOverlay.onShowingChanged
        set(value) {
            popupOverlay.onShowingChanged = value
        }

    var onVoiceTransitionActiveChanged: ((Boolean) -> Unit)? = null
    private var lastNotifiedVoiceTransitionActive: Boolean = false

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
    private var backspaceRepeatCount: Int = 0
    private var backspaceDeferredDelete: Boolean = false
    private var backspaceSwipeBlocked: Boolean = false
    private var inBackspaceSwipe: Boolean = false
    private var backspaceSwipeStep: Int = 0
    private var backspaceSwipeMaxSteps: Int = 0
    private var backspaceDownX: Float = 0f
    private var backspaceDownY: Float = 0f
    private var spaceTrackpadEligible: Boolean = false
    private var inSpaceTrackpad: Boolean = false
    private var spaceTrackpadSelectMode: Boolean = false
    private var spaceTrackpadShiftEngagedMidScrub: Boolean = false
    private var spaceDownX: Float = 0f
    private var spaceDownY: Float = 0f
    private val spaceTrackpadScroller = InputController.SpaceTrackpadScroller()
    private var shiftPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var inShiftDrag: Boolean = false
    private var shiftDownX: Float = 0f
    private var shiftDownY: Float = 0f
    private var shiftLastX: Float = 0f
    private var shiftLastY: Float = 0f
    private var symbolsPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var inSymbolsDrag: Boolean = false
    private var symbolsDownX: Float = 0f
    private var symbolsDownY: Float = 0f

    private var inTopBarGesture: Boolean = false
    private var activeTopBarTarget: TopBarTarget? = null
    private var inAiTranslatePicker: Boolean = false
    private var aiLongPressAnchorRect: RectBox? = null
    private val topBarPasteRect = RectF()
    private val topBarPasteHitRect = RectF()
    private var topBarSuggestionCount: Int = 0
    private var topBarPasteVisible: Boolean = false
    private var topBarPasteIconOnly: Boolean = false
    private var currentTopBarLayout: LayoutEngine.TopBarLayoutResult? = null
    private var toolbarExpandProgress: Float = 0f
    private var chevronRotateProgress: Float = 0f
    private var toolbarExpandTarget: Boolean = false
    private var toolbarExpandAnimator: ValueAnimator? = null
    // Material 3 Emphasized spatial pair + front-loaded chevron curves synchronized with the capsule settle
    private val toolbarExpandInterpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f)
    private val toolbarCollapseInterpolator = PathInterpolator(0.3f, 0.0f, 0.15f, 1.0f)
    private val chevronExpandInterpolator = PathInterpolator(0.18f, 0.0f, 0.0f, 1.0f)
    private val chevronCollapseInterpolator = PathInterpolator(0.25f, 0.0f, 0.15f, 1.0f)
    private var suggestionScrollX: Float = 0f
    private var isScrollingSuggestions: Boolean = false
    private var canScrollSuggestionGesture: Boolean = false
    private var suggestionTouchDownX: Float = 0f
    private var suggestionLastMoveX: Float = 0f
    private var lastSuggestionKey: String = ""
    private var lastStripWidthForScrollPx: Int = 0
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

    private var inTemplatesPanelGesture: Boolean = false
    private var activeTemplatesTarget: TemplatesPanelTarget? = null
    private var activeTemplatesCardIndex: Int = -1
    private var isScrollingTemplates: Boolean = false
    private var templatesTouchDownY: Float = 0f
    private var templatesLastMoveY: Float = 0f
    private var templatesScrollY: Float = 0f
    private val templatesActionRect = RectF()

    private val panelTransition = PanelTransitionState(state.activePanel)
    // Main-thread ValueAnimator; started/replaced in syncPanelTransition() and cancelled in snapPanelTransition()/onDetachedFromWindow().
    private var panelTransitionAnimator: ValueAnimator? = null
    private var lastVisibleVoiceUiState: VoiceUiState = VoiceUiState()

    private var activeVoiceTarget: VoiceTarget? = null
    private val voicePulseVisualizer = VoicePulseVisualizer()
    private var lastPulseFrameMs: Long = 0L
    private var breathRadians: Float = 0f
    private var cachedVoicePhase: VoicePhase? = null
    private var cachedVoiceError: VoiceErrorKind? = null
    private var cachedVoiceStatusText: String = ""
    private var cachedVoiceHintText: String? = null

    private val voiceCloseRect = RectF()
    private val voiceBackspaceRect = RectF()
    private val voiceEnterRect = RectF()
    private var voiceMicCx: Float = 0f
    private var voiceMicCy: Float = 0f
    private var voiceMicRadius: Float = 0f

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = palette.accentPillBorder
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.textPrimary
        textAlign = Paint.Align.CENTER
        typeface = Typeface.SANS_SERIF
    }
    private val leftTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.textPrimary
        textAlign = Paint.Align.LEFT
        typeface = Typeface.SANS_SERIF
    }
    private val suggestionTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.textPrimary
        textAlign = Paint.Align.CENTER
        typeface = Typeface.SANS_SERIF
    }
    private val typefaceMedium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.textHint
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val iconStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.textPrimary
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val iconFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.textPrimary
        style = Paint.Style.FILL
    }
    private val drawRectF = RectF()
    private val capsuleRectF = RectF()
    private val capsuleClipPath = Path()
    private val iconPath = Path()
    private val fm = Paint.FontMetrics()
    private val shaderMatrix = Matrix()
    private val capsuleBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = palette.toolbarBorderColor
    }
    private val capsuleShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x55000000
    }
    private var overlayBackdropShader: LinearGradient = buildOverlayBackdropShader(palette)
    private val overlayBackdropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        shader = overlayBackdropShader
    }
    private var capsulePocketFadeShader: LinearGradient = buildCapsulePocketFadeShader(palette)
    private val capsulePocketFadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        shader = capsulePocketFadeShader
    }
    private var edgeFadeShader: LinearGradient = buildEdgeFadeShader(palette)
    private val edgeFadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        shader = edgeFadeShader
    }
    private var spaceEdgeFadeShader: LinearGradient = buildSpaceEdgeFadeShader(palette)
    private val spaceEdgeFadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        shader = spaceEdgeFadeShader
    }

    private var voiceGlowShader: RadialGradient = buildVoiceGlowShader(palette)
    private val voiceGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        style = Paint.Style.FILL
        shader = voiceGlowShader
    }
    // Feathered soft-edged radial wave crest that rides outward on speech bursts without hard rings
    private var voiceWaveShader: RadialGradient = buildVoiceWaveShader(palette)
    private val voiceWavePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        style = Paint.Style.FILL
        shader = voiceWaveShader
    }

    private fun buildOverlayBackdropShader(p: KeyboardPalette): LinearGradient = LinearGradient(
        0f,
        0f,
        1f,
        0f,
        intArrayOf(
            p.bgColor and 0x00FFFFFF,
            (p.bgColor and 0x00FFFFFF) or (0xEB shl 24),
            p.bgColor,
        ),
        floatArrayOf(0f, 0.26f, 1f),
        Shader.TileMode.CLAMP,
    )

    private fun buildCapsulePocketFadeShader(p: KeyboardPalette): LinearGradient = LinearGradient(
        0f,
        0f,
        1f,
        0f,
        p.toolbarSurfaceBg and 0x00FFFFFF,
        p.toolbarSurfaceBg,
        Shader.TileMode.CLAMP,
    )

    private fun buildEdgeFadeShader(p: KeyboardPalette): LinearGradient = LinearGradient(
        0f,
        0f,
        1f,
        0f,
        p.bgColor,
        p.bgColor and 0x00FFFFFF,
        Shader.TileMode.CLAMP,
    )

    private fun buildSpaceEdgeFadeShader(p: KeyboardPalette): LinearGradient = LinearGradient(
        0f,
        0f,
        1f,
        0f,
        p.trackpadBg,
        p.trackpadBg and 0x00FFFFFF,
        Shader.TileMode.CLAMP,
    )

    private fun buildVoiceGlowShader(p: KeyboardPalette): RadialGradient = RadialGradient(
        0f,
        0f,
        1f,
        intArrayOf(
            p.voiceGlowCenter,
            p.voiceGlowMid,
            p.voiceGlowEdge,
            p.voiceHaloOuter,
            p.actionAccentBg and 0x00FFFFFF,
        ),
        floatArrayOf(0f, 0.46f, 0.68f, 0.84f, 1f),
        Shader.TileMode.CLAMP,
    )

    private fun buildVoiceWaveShader(p: KeyboardPalette): RadialGradient = RadialGradient(
        0f,
        0f,
        1f,
        intArrayOf(
            p.actionAccentBg and 0x00FFFFFF,
            p.actionAccentBg and 0x00FFFFFF,
            p.voiceHaloOuter,
            p.voiceWaveCrest,
            p.voiceHaloOuter,
            p.actionAccentBg and 0x00FFFFFF,
        ),
        floatArrayOf(0f, 0.70f, 0.80f, 0.88f, 0.95f, 1f),
        Shader.TileMode.CLAMP,
    )

    // Main-thread ValueAnimator; started/cancelled in syncVoiceAnimator() and cancelled+reset in onDetachedFromWindow().
    private val pulseAnimator = ValueAnimator.ofFloat(0f, (Math.PI * 2.0).toFloat()).apply {
        duration = 1_800L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { anim ->
            breathRadians = anim.animatedValue as Float
            val nowMs = SystemClock.uptimeMillis()
            val dtMs = if (lastPulseFrameMs > 0L) (nowMs - lastPulseFrameMs).toFloat().coerceIn(1f, 64f) else 16f
            lastPulseFrameMs = nowMs

            val ui = state.voiceUiState
            val canSpawnRipples = ui.phase == VoicePhase.LISTENING || ui.phase == VoicePhase.CONNECTING
            voicePulseVisualizer.step(
                dtMs = dtMs,
                rawAmplitude = if (canSpawnRipples) ui.amplitude else 0f,
                canSpawnRipples = canSpawnRipples,
                isTablet = currentMetrics().isTablet,
            )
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
        hapticEngine.perform(HapticEvent.LONG_PRESS)
        popupOverlay.showPicker(this, key.drawRect, popup, pickerOriginY)
        invalidate()
    }

    // Main-thread View Handler timer; cancelled in cancelTimers(), ACTION_UP/CANCEL, resetTouchState(), and detach.
    private val aiLongPressRunnable = Runnable {
        val anchor = aiLongPressAnchorRect ?: return@Runnable
        if (!inTopBarGesture ||
            activeTopBarTarget != TopBarTarget.TOOL_AI ||
            state.aiProofreadUiState != AiProofreadUiState.READY
        ) {
            return@Runnable
        }
        inAiTranslatePicker = true
        pickerOriginX = lastTouchX
        pickerOriginY = lastTouchY
        pickerUnlockedMove = false
        hapticEngine.perform(HapticEvent.LONG_PRESS)
        popupOverlay.showPicker(
            anchor = this,
            keyRect = anchor,
            spec = AI_TRANSLATE_POPUP_SPEC,
            originYInAnchor = pickerOriginY,
            isTextChipPicker = true,
        )
        invalidate()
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
                !state.templatesPanelVisible &&
                !inBackspaceSwipe &&
                activeKey?.spec?.action == KeyAction.Backspace
            val isVoiceBackspace = state.voiceUiState.visible &&
                activeVoiceTarget == VoiceTarget.BACKSPACE
            if (!isKeyBackspace && !isVoiceBackspace) return
            val firstDeferredTick = backspaceDeferredDelete
            backspaceDeferredDelete = false
            backspaceRepeatCount++
            val step = InputController.computeBackspaceRepeatStep(backspaceRepeatCount)
            val deleted = if (firstDeferredTick) {
                listener.onBackspace(graphemeCount = 1, isRepeat = false)
            } else {
                listener.onBackspace(graphemeCount = step.graphemeCount, isRepeat = true)
            }
            if (deleted) {
                hapticEngine.perform(HapticEvent.BACKSPACE_REPEAT)
            }
            postDelayed(this, step.delayMs)
        }
    }

    init {
        setBackgroundColor(palette.bgColor)
        popupOverlay.applyThemePalette(palette)
        isHapticFeedbackEnabled = true
    }

    fun applyThemePreset(preset: KeyboardThemePreset = state.themePreset) {
        if (preset == appliedThemePreset) return
        appliedThemePreset = preset
        palette = Theme.resolvePalette(preset)
        setBackgroundColor(palette.bgColor)
        pillBorderPaint.color = palette.accentPillBorder
        capsuleBorderPaint.color = palette.toolbarBorderColor
        hintPaint.color = palette.textHint
        overlayBackdropShader = buildOverlayBackdropShader(palette)
        overlayBackdropPaint.shader = overlayBackdropShader
        capsulePocketFadeShader = buildCapsulePocketFadeShader(palette)
        capsulePocketFadePaint.shader = capsulePocketFadeShader
        edgeFadeShader = buildEdgeFadeShader(palette)
        edgeFadePaint.shader = edgeFadeShader
        spaceEdgeFadeShader = buildSpaceEdgeFadeShader(palette)
        spaceEdgeFadePaint.shader = spaceEdgeFadeShader
        voiceGlowShader = buildVoiceGlowShader(palette)
        voiceGlowPaint.shader = voiceGlowShader
        voiceWaveShader = buildVoiceWaveShader(palette)
        voiceWavePaint.shader = voiceWaveShader
        popupOverlay.applyThemePalette(palette)
        invalidate()
    }

    fun refreshLayout(animatePanelTransition: Boolean = true) {
        applyThemePreset(state.themePreset)
        if (state.voiceUiState.visible) {
            lastVisibleVoiceUiState = state.voiceUiState
        }
        val w = width.toFloat()
        val h = height.toFloat()
        val m = refreshCachedMetrics()
        if (w > 0f) {
            val d = density
            placedKeys = LayoutEngine.computeKeys(
                rows = state.currentRows(m, w / d),
                totalWidthPx = w,
                density = d,
                metrics = m,
            )
            computeTopBarBounds(w)
            computeClipboardPanelBounds(w, h)
            computeVoicePanelBounds(w, h)
        }
        if (state.page != KeyboardPage.LETTERS && shiftPointerId != MotionEvent.INVALID_POINTER_ID) {
            shiftPointerId = MotionEvent.INVALID_POINTER_ID
            inShiftDrag = false
            spaceTrackpadShiftEngagedMidScrub = false
        }
        if (state.page != KeyboardPage.SYMBOLS_1 &&
            state.page != KeyboardPage.SYMBOLS_2 &&
            symbolsPointerId != MotionEvent.INVALID_POINTER_ID
        ) {
            symbolsPointerId = MotionEvent.INVALID_POINTER_ID
            inSymbolsDrag = false
        }
        syncPanelTransition(animate = animatePanelTransition)
        syncToolbarExpandAnimation(animate = false)
        syncVoiceAnimator()
        syncAiAnimator()
        invalidate()
    }

    fun onTypingUiChanged() {
        if (state.aiProofreadUiState != AiProofreadUiState.READY && (inAiTranslatePicker || aiLongPressAnchorRect != null)) {
            removeCallbacks(aiLongPressRunnable)
            if (inAiTranslatePicker) {
                inAiTranslatePicker = false
                popupOverlay.hide()
            }
            if (activeTopBarTarget == TopBarTarget.TOOL_AI) {
                activeTopBarTarget = null
            }
            aiLongPressAnchorRect = null
        }
        if (width > 0) {
            computeTopBarBounds(width.toFloat())
        }
        syncToolbarExpandAnimation(animate = true)
        syncAiAnimator()
        invalidate()
    }

    fun onVoiceUiUpdated(animatePanelTransition: Boolean = true) {
        if (state.voiceUiState.visible) {
            lastVisibleVoiceUiState = state.voiceUiState
        } else if (width > 0) {
            computeTopBarBounds(width.toFloat())
        }
        syncPanelTransition(animate = animatePanelTransition)
        syncVoiceAnimator()
        invalidate()
    }

    fun snapPanelTransition() {
        cancelPanelTransitionAnimatorOnly()
        panelTransition.snapTo(state.activePanel)
        resetInactivePanelScrolls()
        notifyVoiceTransitionActiveIfChanged()
        invalidate()
    }

    private fun clearKeyGestureState() {
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activeKey = null
        activeActionConsumedOnDown = false
        inLongPressPicker = false
        pickerUnlockedMove = false
        backspaceRepeatCount = 0
        backspaceDeferredDelete = false
        backspaceSwipeBlocked = false
        inBackspaceSwipe = false
        backspaceSwipeStep = 0
        backspaceSwipeMaxSteps = 0
        spaceTrackpadEligible = false
        inSpaceTrackpad = false
        spaceTrackpadSelectMode = false
        spaceTrackpadScroller.reset()
    }

    fun resetTouchState() {
        cancelTimers()
        cancelToolbarExpandAnimation()
        popupOverlay.dismiss()
        val wasBackspaceSwipe = inBackspaceSwipe
        val wasSpaceTrackpad = inSpaceTrackpad
        val hadHeldShift = shiftPointerId != MotionEvent.INVALID_POINTER_ID
        val wasMidScrubShift = spaceTrackpadShiftEngagedMidScrub
        shiftPointerId = MotionEvent.INVALID_POINTER_ID
        inShiftDrag = false
        spaceTrackpadShiftEngagedMidScrub = false
        val hadHeldSymbols = symbolsPointerId != MotionEvent.INVALID_POINTER_ID
        symbolsPointerId = MotionEvent.INVALID_POINTER_ID
        inSymbolsDrag = false
        clearKeyGestureState()
        activeVoiceTarget = null
        inTopBarGesture = false
        activeTopBarTarget = null
        inAiTranslatePicker = false
        aiLongPressAnchorRect = null
        isScrollingSuggestions = false
        canScrollSuggestionGesture = false
        inClipboardPanelGesture = false
        activeClipboardTarget = null
        activeClipboardCardIndex = -1
        isScrollingClipboard = false
        inTemplatesPanelGesture = false
        activeTemplatesTarget = null
        activeTemplatesCardIndex = -1
        isScrollingTemplates = false
        if (wasBackspaceSwipe) {
            listener.onBackspaceSwipeEnd(commit = false)
        }
        if (wasSpaceTrackpad) {
            listener.onSpaceTrackpadEnd()
        }
        if (hadHeldShift && !wasMidScrubShift) {
            listener.onShiftReleased(cancelled = true)
        }
        if (hadHeldSymbols) {
            listener.onSymbolsReleased(cancelled = true)
        }
        syncVoiceAnimator()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = MeasureSpec.getSize(widthMeasureSpec)
        val desiredHeight = (refreshCachedMetrics().totalHeightDp * density).roundToInt()
        setMeasuredDimension(desiredWidth, resolveSize(desiredHeight, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) {
            val wf = w.toFloat()
            val hf = h.toFloat()
            val d = density
            val m = refreshCachedMetrics()
            placedKeys = LayoutEngine.computeKeys(
                rows = state.currentRows(m, wf / d),
                totalWidthPx = wf,
                density = d,
                metrics = m,
            )
            computeTopBarBounds(wf)
            computeClipboardPanelBounds(wf, hf)
            computeVoicePanelBounds(wf, hf)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        cachedVoicePhase = null
        requestLayout()
        refreshLayout(animatePanelTransition = false)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncVoiceAnimator()
        syncAiAnimator()
    }

    override fun onDetachedFromWindow() {
        pulseAnimator.cancel()
        lastPulseFrameMs = 0L
        voicePulseVisualizer.reset()
        aiPulseAnimator.cancel()
        cancelToolbarExpandAnimation()
        cancelPanelTransitionAnimatorOnly()
        panelTransition.snapTo(state.activePanel)
        resetInactivePanelScrolls()
        notifyVoiceTransitionActiveIfChanged()
        super.onDetachedFromWindow()
        resetTouchState()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(palette.bgColor)

        if (!panelTransition.isTransitioning) {
            drawSettledPanel(canvas, state.activePanel)
            return
        }

        val outgoing = panelTransition.outgoing ?: run {
            drawSettledPanel(canvas, state.activePanel)
            return
        }
        val incoming = panelTransition.current
        val outAlpha = panelTransition.outgoingAlpha
        val inAlpha = panelTransition.incomingAlpha
        val inOffsetY = (1f - panelTransition.incomingEased) * PANEL_TRANSITION_SHIFT_DP * density

        if (panelTransition.involvesVoice) {
            drawFullPanelWithAlpha(canvas, outgoing, outAlpha, offsetY = 0f)
            drawFullPanelWithAlpha(canvas, incoming, inAlpha, offsetY = inOffsetY)
        } else {
            drawTopBar(canvas)
            val bodyTop = currentMetrics().topBarHeightDp * density
            drawBodyPanelWithAlpha(canvas, outgoing, outAlpha, bodyTop, offsetY = 0f)
            drawBodyPanelWithAlpha(canvas, incoming, inAlpha, bodyTop, offsetY = inOffsetY)
        }
    }

    private fun drawSettledPanel(canvas: Canvas, panel: ImePanel) {
        if (panel == ImePanel.VOICE) {
            drawVoicePanel(canvas)
            return
        }
        drawTopBar(canvas, panel)
        drawBodyPanel(canvas, panel)
    }

    private fun drawBodyPanel(canvas: Canvas, panel: ImePanel) {
        when (panel) {
            ImePanel.CLIPBOARD -> drawClipboardPanel(canvas)
            ImePanel.TEMPLATES -> drawTemplatesPanel(canvas)
            ImePanel.KEYPAD -> drawKeypad(canvas)
            ImePanel.VOICE -> drawVoicePanel(canvas)
        }
    }

    private fun drawFullPanelWithAlpha(canvas: Canvas, panel: ImePanel, alpha: Int, offsetY: Float) {
        if (alpha <= 0 || width <= 0 || height <= 0) return
        val saveCount = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), alpha)
        if (offsetY != 0f) {
            canvas.translate(0f, offsetY)
        }
        drawSettledPanel(canvas, panel)
        canvas.restoreToCount(saveCount)
    }

    private fun drawBodyPanelWithAlpha(
        canvas: Canvas,
        panel: ImePanel,
        alpha: Int,
        bodyTop: Float,
        offsetY: Float,
    ) {
        if (alpha <= 0 || width <= 0 || height <= 0) return
        val saveCount = canvas.saveLayerAlpha(0f, bodyTop, width.toFloat(), height.toFloat(), alpha)
        if (offsetY != 0f) {
            canvas.translate(0f, offsetY)
        }
        drawBodyPanel(canvas, panel)
        canvas.restoreToCount(saveCount)
    }

    private fun drawKeypad(canvas: Canvas) {
        val d = density
        val m = currentMetrics()
        val radius = m.keyCornerRadiusDp * d

        val pressedId = activeKey?.id ?: -1
        val pressedAction = activeKey?.spec?.action
        val shiftHeldVisual = shiftPointerId != MotionEvent.INVALID_POINTER_ID && !inShiftDrag
        val symbolsHeldVisual = symbolsPointerId != MotionEvent.INVALID_POINTER_ID && !inSymbolsDrag
        for (key in placedKeys) {
            val pressed = (key.id == pressedId && key.spec.action == pressedAction) ||
                (shiftHeldVisual && key.spec.action == KeyAction.Shift) ||
                (symbolsHeldVisual && key.spec.action == KeyAction.SwitchToLetters) ||
                (inSpaceTrackpad && key.spec.style == KeyStyle.SPACE) ||
                (inBackspaceSwipe && key.spec.action == KeyAction.Backspace)
            val bgColor = if (inSpaceTrackpad && pressed && key.spec.style == KeyStyle.SPACE) {
                palette.trackpadBg
            } else {
                resolveKeyBackground(key.spec.style, pressed)
            }
            val contentColor = resolveKeyContentColor(key.spec.style)
            if (bgColor != 0) {
                keyPaint.color = bgColor
                drawRectF.set(
                    key.drawRect.left,
                    key.drawRect.top,
                    key.drawRect.right,
                    key.drawRect.bottom,
                )
                canvas.drawRoundRect(drawRectF, radius, radius, keyPaint)
            }

            if (inSpaceTrackpad && pressed && key.spec.style == KeyStyle.SPACE) {
                drawSpaceTrackpadRuler(canvas, key.drawRect, radius, d)
            } else if (key.spec.icon != KeyIcon.NONE) {
                iconStrokePaint.color = contentColor
                iconFillPaint.color = contentColor
                labelPaint.color = contentColor
                drawKeyIcon(canvas, key.spec.icon, key.drawRect, m.iconScale)
            } else if (key.spec.label.isNotEmpty()) {
                labelPaint.color = contentColor
                labelPaint.textSize = (key.spec.textSizeDp ?: m.textLetterLowerDp) * d
                labelPaint.getFontMetrics(fm)
                val labelVerticalOffset = if (
                    key.spec.style == KeyStyle.CHARACTER &&
                    state.page == KeyboardPage.LETTERS &&
                    state.shiftState == ShiftState.LOWER
                ) {
                    -Theme.LOWERCASE_OPTICAL_UPWARD_OFFSET_DP * d
                } else {
                    0f
                }
                val baseline = key.drawRect.centerY + labelVerticalOffset - (fm.ascent + fm.descent) * 0.5f
                canvas.drawText(key.spec.label, key.drawRect.centerX, baseline, labelPaint)
            }

            val hint = key.spec.hint
            if (hint != null) {
                hintPaint.textSize = resolveHintTextSizeDp(hint, m) * d
                val hintX = key.drawRect.right - m.hintRightInsetDp * d
                val hintY = key.drawRect.top + resolveHintBaselineOffsetDp(hint, m) * d
                canvas.drawText(hint, hintX, hintY, hintPaint)
            }
        }
    }

    private fun drawSpaceTrackpadRuler(
        canvas: Canvas,
        rect: RectBox,
        radius: Float,
        d: Float,
    ) {
        val innerLeft = rect.left + 8f * d
        val innerRight = rect.right - 8f * d
        val innerTop = rect.top + 2f * d
        val innerBottom = rect.bottom - 2f * d

        if (innerRight > innerLeft + 2f * d) {
            val stepPx = Theme.SPACE_TRACKPAD_STEP_DP * d
            val offsetPx = spaceTrackpadScroller.visualRulerOffsetPx(lastTouchX, stepPx)
            val centerX = rect.centerX
            val cy = rect.centerY
            val firstIdx = floor((innerLeft - stepPx - centerX - offsetPx) / stepPx).toInt()
            val lastIdx = ceil((innerRight + stepPx - centerX - offsetPx) / stepPx).toInt()

            canvas.withClip(innerLeft, innerTop, innerRight, innerBottom) {
                for (k in firstIdx..lastIdx) {
                    val x = centerX + offsetPx + k * stepPx
                    if (x < innerLeft - 2f * d || x > innerRight + 2f * d) continue
                    val isMajor = k.mod(5) == 0
                    val halfH = if (isMajor) 5.5f * d else 3.1f * d
                    if (spaceTrackpadSelectMode) {
                        iconStrokePaint.color = if (isMajor) palette.actionAccentBg else palette.accentPillText
                        iconStrokePaint.alpha = if (isMajor) 255 else 165
                        iconStrokePaint.strokeWidth = if (isMajor) 1.7f * d else 1.25f * d
                    } else {
                        iconStrokePaint.color = if (isMajor) palette.accentPillText else palette.suggestionLiteralText
                        iconStrokePaint.alpha = if (isMajor) 225 else 150
                        iconStrokePaint.strokeWidth = if (isMajor) 1.5f * d else 1.2f * d
                    }
                    drawLine(x, cy - halfH, x, cy + halfH, iconStrokePaint)
                }
                iconStrokePaint.alpha = 255

                val fadeW = (18f * d).coerceAtMost((innerRight - innerLeft) * 0.35f)
                if (fadeW > 1f) {
                    drawHorizontalShader(this, spaceEdgeFadeShader, spaceEdgeFadePaint, innerLeft, innerTop, innerLeft + fadeW, innerBottom, fadeW, innerLeft)
                    drawHorizontalShader(this, spaceEdgeFadeShader, spaceEdgeFadePaint, innerRight - fadeW, innerTop, innerRight, innerBottom, -fadeW, innerRight)
                }
            }
        }

        val halfStroke = 0.5f * d
        drawRectF.set(
            rect.left + halfStroke,
            rect.top + halfStroke,
            rect.right - halfStroke,
            rect.bottom - halfStroke,
        )
        pillBorderPaint.color = if (spaceTrackpadSelectMode) palette.actionAccentBg else palette.accentPillBorder
        pillBorderPaint.strokeWidth = (if (spaceTrackpadSelectMode) 1.25f else 1f) * d
        pillBorderPaint.alpha = 255
        canvas.drawRoundRect(drawRectF, radius, radius, pillBorderPaint)
        pillBorderPaint.color = palette.accentPillBorder
    }

    private fun resolveHintTextSizeDp(hint: String, metrics: KeyboardMetrics): Float = when (hint) {
        ":", ";", "'", "\"", "“", "’", "*", "-", "_", "~", "…", "‹", "›", "«", "»" ->
            metrics.textHintPunctDp
        else -> metrics.textHintDp
    }

    private fun resolveHintBaselineOffsetDp(hint: String, metrics: KeyboardMetrics): Float = when (hint) {
        "'", "\"", "“", "’" -> metrics.hintBaselineQuotesDp
        "_" -> metrics.hintBaselineUnderscoreDp
        else -> metrics.hintBaselineDefaultDp
    }

    private fun drawHorizontalShader(
        canvas: Canvas,
        shader: LinearGradient,
        paint: Paint,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        scaleX: Float,
        translateX: Float,
    ) {
        shaderMatrix.setScale(scaleX, 1f)
        shaderMatrix.postTranslate(translateX, 0f)
        shader.setLocalMatrix(shaderMatrix)
        canvas.drawRect(left, top, right, bottom, paint)
    }

    private fun computeTopBarBounds(w: Float) {
        val d = density
        val m = currentMetrics()
        val barH = m.topBarHeightDp * d

        val showWordSuggestions = state.isShowingWordSuggestions(inlineAutofillController.hasSuggestions)
        val eval = state.suggestionEvaluation
        val slotCount = if (showWordSuggestions) eval.slots.size.coerceIn(0, 3) else 0

        val widthsMax: FloatArray
        val widthsMin: FloatArray
        if (slotCount > 0) {
            widthsMax = FloatArray(slotCount)
            widthsMin = FloatArray(slotCount)
            for (i in 0 until slotCount) {
                val cand = eval.slots[i]
                val isPrimary = i == eval.centerIndex && !cand.isLiteralKeep
                suggestionTextPaint.typeface = if (cand.isAutoCorrect || isPrimary) {
                    typefaceMedium
                } else {
                    Typeface.SANS_SERIF
                }
                suggestionTextPaint.textSize = m.textSuggestionDp * d
                widthsMax[i] = suggestionTextPaint.measureText(cand.text)
                suggestionTextPaint.textSize = m.textSuggestionMinDp * d
                widthsMin[i] = suggestionTextPaint.measureText(cand.text)
            }
        } else {
            widthsMax = EMPTY_FLOAT_ARRAY
            widthsMin = EMPTY_FLOAT_ARRAY
        }

        val panelOpen = state.clipboardPanelVisible || state.templatesPanelVisible
        val showSelection = state.isSelectionActionsVisible && slotCount == 0
        val inlineAvailable = inlineAutofillController.hasSuggestions &&
            !state.voiceUiState.visible &&
            !panelOpen &&
            slotCount == 0 &&
            !showSelection
        val quickPasteAvail = !panelOpen && clipboardController.isQuickPasteVisible()

        val copyPillWidthPx: Float
        val cutPillWidthPx: Float
        if (showSelection) {
            leftTextPaint.textSize = m.textTopBarChipDp * d
            val chromePx = (11.5f * 2f + 13.5f + 5.5f) * d
            copyPillWidthPx = chromePx + leftTextPaint.measureText(state.language.copyLabel)
            cutPillWidthPx = chromePx + leftTextPaint.measureText(state.language.cutLabel)
        } else {
            copyPillWidthPx = 0f
            cutPillWidthPx = 0f
        }

        val resolved = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = slotCount > 0,
            inlineAutofillVisible = inlineAvailable,
            clipboardPanelVisible = state.clipboardPanelVisible,
            templatesPanelVisible = state.templatesPanelVisible,
            templatesAvailable = state.templatesAvailable,
            addWordAvailable = state.isAddWordToDictionaryVisible,
            selectionActionsVisible = showSelection,
            copyPillWidthPx = copyPillWidthPx,
            cutPillWidthPx = cutPillWidthPx,
            quickPasteAvailable = quickPasteAvail,
            voiceInputAvailable = state.isVoiceInputAvailable,
            aiState = state.aiProofreadUiState,
            centerIndex = eval.centerIndex,
            textWidthsAtMaxPx = widthsMax,
            textWidthsAtMinPx = widthsMin,
            metrics = m,
        )

        currentTopBarLayout = resolved
        topBarSuggestionCount = if (resolved.showSuggestions) slotCount else 0

        val sig = if (topBarSuggestionCount > 0) {
            buildString(48) {
                append(eval.centerIndex)
                for (i in 0 until topBarSuggestionCount) {
                    append('|').append(eval.slots[i].text)
                }
            }
        } else {
            ""
        }
        val stripWInt = resolved.stripRect.width.roundToInt()
        if (sig != lastSuggestionKey || stripWInt != lastStripWidthForScrollPx) {
            lastSuggestionKey = sig
            lastStripWidthForScrollPx = stripWInt
            suggestionScrollX = resolved.defaultScrollXPx
            isScrollingSuggestions = false
        } else {
            suggestionScrollX = suggestionScrollX.coerceIn(0f, resolved.maxScrollXPx)
        }

        if (resolved.showCompactPaste) {
            val leftEdge = resolved.pinnedLeftAiRect?.let {
                it.right + (if (resolved.showSelectionActions) 4f else 2f) * d
            } ?: (m.topBarEdgeMarginDp * d)
            val box = LayoutEngine.computeCompactPasteRect(d, m, leftEdgePx = leftEdge)
            topBarPasteRect.set(box.left, box.top, box.right, box.bottom)
            topBarPasteHitRect.set(
                (box.left - 4f * d).coerceAtLeast(0f),
                0f,
                (box.right + 3f * d).coerceAtMost(resolved.stripRect.left),
                barH,
            )
            topBarPasteVisible = true
            topBarPasteIconOnly = true
            return
        }

        if (!resolved.showIdlePaste) {
            topBarPasteVisible = false
            topBarPasteRect.setEmpty()
            topBarPasteHitRect.setEmpty()
            topBarPasteIconOnly = false
            return
        }

        val stripLeft = resolved.stripRect.left
        val stripRight = resolved.stripRect.right
        val availW = resolved.stripRect.width.coerceAtLeast(0f)

        val label = state.language.pasteLabel
        leftTextPaint.textSize = m.textTopBarChipDp * d
        val textW = leftTextPaint.measureText(label)
        val iconSpan = 13.5f * d
        val iconGap = 5.5f * d
        val hPad = 12.5f * d
        val fullPillW = hPad * 2f + iconSpan + iconGap + textW

        val iconOnly = fullPillW > availW
        val pillW = if (iconOnly) (m.topBarCompactPasteWidthDp * d).coerceAtMost(availW) else fullPillW
        val pillH = m.topBarPillHeightDp * d
        val pillLeft = stripLeft
        val pillTop = m.topBarVisualTopDp * d

        topBarPasteRect.set(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)
        topBarPasteHitRect.set(
            (pillLeft - 4f * d).coerceAtLeast(0f),
            0f,
            (pillLeft + pillW + 6f * d).coerceAtMost(stripRight),
            barH,
        )
        topBarPasteVisible = true
        topBarPasteIconOnly = iconOnly
    }

    private fun drawTopBar(canvas: Canvas, activePanel: ImePanel = state.activePanel) {
        val d = density
        val m = currentMetrics()
        val barH = m.topBarHeightDp * d
        val cy = m.topBarVisualCenterYDp * d
        val layout = currentTopBarLayout ?: return

        // Layer 1: Optional far-left pinned AI button (LOADING/UNDO during suggestions, or READY/LOADING/UNDO during selection)
        val pinnedAi = layout.pinnedLeftAiRect
        if (pinnedAi != null) {
            if (layout.showSelectionActions && state.aiProofreadUiState == AiProofreadUiState.READY) {
                val pillTop = m.topBarVisualTopDp * d
                val pillBottom = pillTop + m.topBarPillHeightDp * d
                val pillRadius = (pillBottom - pillTop) * 0.5f
                drawRectF.set(pinnedAi.left, pillTop, pinnedAi.right, pillBottom)
                keyPaint.color = if (activeTopBarTarget == TopBarTarget.TOOL_AI) {
                    palette.toolbarSurfacePressedBg
                } else {
                    palette.toolbarSurfaceBg
                }
                keyPaint.alpha = 255
                canvas.drawRoundRect(drawRectF, pillRadius, pillRadius, keyPaint)
                if (palette.toolbarBorderColor != 0) {
                    capsuleBorderPaint.strokeWidth = 1f * d
                    capsuleBorderPaint.alpha = 255
                    canvas.drawRoundRect(drawRectF, pillRadius, pillRadius, capsuleBorderPaint)
                }
            }
            drawAiToolGlyph(
                canvas = canvas,
                cx = pinnedAi.centerX,
                cy = cy,
                pressed = activeTopBarTarget == TopBarTarget.TOOL_AI &&
                    !(layout.showSelectionActions && state.aiProofreadUiState == AiProofreadUiState.READY),
                inCapsule = false,
                alpha = 255,
            )
        }

        // Layer 2: Left-side Quick-Paste pill (full capsule when idle, compact icon pill when typing)
        if (topBarPasteVisible && !topBarPasteRect.isEmpty) {
            val pillRadius = topBarPasteRect.height() * 0.5f
            val pastePressed = activeTopBarTarget == TopBarTarget.QUICK_PASTE
            keyPaint.color = if (pastePressed) palette.accentPillPressedBg else palette.accentPillBg
            keyPaint.alpha = 255
            canvas.drawRoundRect(topBarPasteRect, pillRadius, pillRadius, keyPaint)

            pillBorderPaint.strokeWidth = 1f * d
            pillBorderPaint.alpha = 255
            canvas.drawRoundRect(topBarPasteRect, pillRadius, pillRadius, pillBorderPaint)

            val pillCy = topBarPasteRect.centerY()
            if (topBarPasteIconOnly) {
                drawPasteIcon(
                    canvas = canvas,
                    cx = topBarPasteRect.centerX(),
                    cy = pillCy,
                    scale = 0.96f,
                    color = palette.accentPillText,
                )
            } else {
                val label = state.language.pasteLabel
                leftTextPaint.color = palette.accentPillText
                leftTextPaint.alpha = 255
                leftTextPaint.textSize = m.textTopBarChipDp * d
                val iconCx = topBarPasteRect.left + 12.5f * d + 6.5f * d
                drawPasteIcon(
                    canvas = canvas,
                    cx = iconCx,
                    cy = pillCy,
                    scale = 0.90f,
                    color = palette.accentPillText,
                )
                leftTextPaint.getFontMetrics(fm)
                val baseline = pillCy - (fm.ascent + fm.descent) * 0.5f
                val textX = topBarPasteRect.left + 12.5f * d + 13.5f * d + 5.5f * d
                canvas.drawText(label, textX, baseline, leftTextPaint)
            }
        }

        // Layer 3: Word Suggestion Strip OR Active Selection Actions (with Overlay Glide 14 dp parallax & gentle dim)
        val p = if (layout.isCollapsible) toolbarExpandProgress.coerceIn(0f, 1f) else 1f
        if (topBarSuggestionCount > 0) {
            val parallaxPx = if (layout.isCollapsible) -Theme.TOP_BAR_OVERLAY_PARALLAX_DP * d * p else 0f
            val dimAlpha = if (layout.isCollapsible) (1f - 0.48f * p).coerceIn(0.45f, 1f) else 1f
            drawSuggestionStrip(canvas, barH, parallaxPx = parallaxPx, dimAlpha = dimAlpha)
        } else if (layout.showSelectionActions) {
            val parallaxPx = if (layout.isCollapsible) -Theme.TOP_BAR_OVERLAY_PARALLAX_DP * d * p else 0f
            val dimAlpha = if (layout.isCollapsible) (1f - 0.48f * p).coerceIn(0.45f, 1f) else 1f
            drawSelectionActionPills(canvas, barH, layout, parallaxPx = parallaxPx, dimAlpha = dimAlpha)
        }

        // Layer 4: Right-anchored Tools Capsule (with Overlay Glide backdrop & shadow when sliding over suggestions)
        val collapsed = layout.capsuleCollapsedRect
        val expanded = layout.capsuleExpandedRect
        val capLeft = if (layout.isCollapsible) {
            collapsed.left + (expanded.left - collapsed.left) * p
        } else {
            expanded.left
        }
        val capRight = collapsed.right
        val capTop = collapsed.top
        val capBottom = collapsed.bottom
        val capRadius = (capBottom - capTop) * 0.5f
        val capCy = (capTop + capBottom) * 0.5f

        if (layout.isCollapsible && p > 0.01f) {
            val backdropLeft = (capLeft - 20f * d).coerceAtLeast(0f)
            val backdropSpan = (width.toFloat() - backdropLeft).coerceAtLeast(1f)
            overlayBackdropPaint.alpha = (255f * p).roundToInt().coerceIn(0, 255)
            drawHorizontalShader(canvas, overlayBackdropShader, overlayBackdropPaint, backdropLeft, 0f, width.toFloat(), barH, backdropSpan, backdropLeft)

            capsuleRectF.set(
                capLeft - 2.2f * d,
                capTop - 0.5f * d + 1.5f * d,
                capRight + 2.2f * d,
                capBottom + 2.4f * d + 1.5f * d,
            )
            capsuleShadowPaint.alpha = (0x55 * p).roundToInt().coerceIn(0, 0x55)
            canvas.drawRoundRect(capsuleRectF, capRadius + 2.2f * d, capRadius + 2.2f * d, capsuleShadowPaint)
        }

        capsuleRectF.set(capLeft, capTop, capRight, capBottom)
        keyPaint.color = palette.toolbarSurfaceBg
        keyPaint.alpha = 255
        canvas.drawRoundRect(capsuleRectF, capRadius, capRadius, keyPaint)

        // Draw tools inside clipped capsule interior
        capsuleClipPath.rewind()
        capsuleClipPath.addRoundRect(capsuleRectF, capRadius, capRadius, Path.Direction.CW)
        canvas.withClip(capsuleClipPath) {
            val toggleBox = layout.toggleRect
            val pocketEdgeX = if (layout.isCollapsible && toggleBox != null) toggleBox.left else capRight
            val originX = if (layout.isCollapsible && toggleBox != null) toggleBox.centerX else capRight
            val toolCount = layout.capsuleTools.size

            // Clip emerging icons strictly to the left of the chevron pocket so they glide out from under it
            withClip(capLeft, capTop, pocketEdgeX, capBottom) {
                for (idx in 0 until toolCount) {
                    val placed = layout.capsuleTools[idx]
                    val visP = if (!layout.isCollapsible) {
                        1f
                    } else {
                        ((p - 0.02f) / 0.32f).coerceIn(0f, 1f)
                    }
                    if (visP <= 0.01f) continue
                    val cx = if (layout.isCollapsible) {
                        originX + (placed.rect.centerX - originX) * p
                    } else {
                        placed.rect.centerX
                    }
                    val alpha = (255f * visP).roundToInt().coerceIn(0, 255)
                    val iconPopScale = if (layout.isCollapsible) 0.78f + 0.22f * p else 1f
                    val capHighlightR = 15.5f * d

                    when (placed.tool) {
                        ToolbarTool.SETTINGS -> {
                            if (activeTopBarTarget == TopBarTarget.TOOL_SETTINGS) {
                                keyPaint.color = palette.toolbarToolHoverBg
                                keyPaint.alpha = alpha
                                drawCircle(cx, capCy, capHighlightR, keyPaint)
                            }
                            drawSettingsGearIcon(
                                canvas = this,
                                cx = cx,
                                cy = capCy,
                                scale = 1.04f * iconPopScale,
                                color = palette.toolbarIconColor,
                                alpha = alpha,
                            )
                        }
                        ToolbarTool.ADD_TO_DICTIONARY -> {
                            if (activeTopBarTarget == TopBarTarget.TOOL_ADD_WORD) {
                                keyPaint.color = palette.toolbarToolHoverBg
                                keyPaint.alpha = alpha
                                drawCircle(cx, capCy, capHighlightR, keyPaint)
                            }
                            drawAddDictionaryIcon(
                                canvas = this,
                                cx = cx,
                                cy = capCy,
                                scale = 1.04f * iconPopScale,
                                color = palette.toolbarIconColor,
                                alpha = alpha,
                            )
                        }
                        ToolbarTool.AI_PROOFREAD -> {
                            drawAiToolGlyph(
                                canvas = this,
                                cx = cx,
                                cy = capCy,
                                pressed = activeTopBarTarget == TopBarTarget.TOOL_AI,
                                inCapsule = true,
                                alpha = alpha,
                                scaleBoost = iconPopScale,
                            )
                        }
                        ToolbarTool.CLIPBOARD_HISTORY -> {
                            val clipActive = activePanel == ImePanel.CLIPBOARD
                            val clipPressed = activeTopBarTarget == TopBarTarget.TOOL_CLIPBOARD
                            if (clipActive || clipPressed) {
                                keyPaint.color = if (clipActive) {
                                    if (clipPressed) palette.activeCapsulePressedBg else palette.activeCapsuleBg
                                } else {
                                    palette.toolbarToolHoverBg
                                }
                                keyPaint.alpha = alpha
                                drawCircle(cx, capCy, capHighlightR, keyPaint)
                            }
                            val clipIconColor = if (clipActive) {
                                palette.activeCapsuleIconColor
                            } else {
                                palette.toolbarIconColor
                            }
                            drawClipboardIcon(
                                this,
                                cx,
                                capCy,
                                scale = 1.04f * iconPopScale,
                                color = clipIconColor,
                                alpha = alpha,
                            )
                        }
                        ToolbarTool.TEMPLATES -> {
                            val tmplActive = activePanel == ImePanel.TEMPLATES
                            val tmplPressed = activeTopBarTarget == TopBarTarget.TOOL_TEMPLATES
                            if (tmplActive || tmplPressed) {
                                keyPaint.color = if (tmplActive) {
                                    if (tmplPressed) palette.activeCapsulePressedBg else palette.activeCapsuleBg
                                } else {
                                    palette.toolbarToolHoverBg
                                }
                                keyPaint.alpha = alpha
                                drawCircle(cx, capCy, capHighlightR, keyPaint)
                            }
                            val tmplIconColor = if (tmplActive) {
                                palette.activeCapsuleIconColor
                            } else {
                                palette.toolbarIconColor
                            }
                            drawTemplatesIcon(
                                canvas = this,
                                cx = cx,
                                cy = capCy,
                                scale = 1.04f * iconPopScale,
                                color = tmplIconColor,
                                alpha = alpha,
                            )
                        }
                        ToolbarTool.VOICE_INPUT -> {
                            if (activeTopBarTarget == TopBarTarget.TOOL_VOICE) {
                                keyPaint.color = palette.toolbarToolHoverBg
                                keyPaint.alpha = alpha
                                drawCircle(cx, capCy, capHighlightR, keyPaint)
                            }
                            drawMicrophoneIcon(
                                canvas = this,
                                cx = cx,
                                cy = capCy,
                                scale = 1.18f * iconPopScale,
                                color = palette.toolbarIconColor,
                                alpha = alpha,
                            )
                        }
                    }
                }
            }

            // Soft capsule-color fade lip next to the chevron pocket so icons emerge & tuck back smoothly
            if (layout.isCollapsible && toggleBox != null) {
                val pocketFadeStrength = when {
                    p <= 0.01f || p >= 0.99f -> 0f
                    p > 0.90f -> ((1f - p) / 0.10f).coerceIn(0f, 1f)
                    else -> 1f
                }
                if (pocketFadeStrength > 0.01f) {
                    val fadeW = (15f * d).coerceAtMost((pocketEdgeX - capLeft).coerceAtLeast(0f))
                    if (fadeW > 1f) {
                        val fadeLeft = pocketEdgeX - fadeW
                        capsulePocketFadePaint.alpha = (255f * pocketFadeStrength).roundToInt().coerceIn(0, 255)
                        drawHorizontalShader(this, capsulePocketFadeShader, capsulePocketFadePaint, fadeLeft, capTop, pocketEdgeX, capBottom, fadeW, fadeLeft)
                    }
                }

                // Inner divider + dedicated ease-in-out rotating chevron on the right end of capsule
                val divAlpha = ((p - 0.25f) / 0.55f).coerceIn(0f, 1f)
                if (divAlpha > 0.02f) {
                    val divX = toggleBox.left - 1f * d
                    val divH = 16f * d
                    val divTop = capCy - divH * 0.5f
                    iconStrokePaint.color = palette.toolbarToolHoverBg
                    iconStrokePaint.alpha = (255f * divAlpha).roundToInt().coerceIn(0, 255)
                    iconStrokePaint.strokeWidth = 1f * d
                    drawLine(divX, divTop, divX, divTop + divH, iconStrokePaint)
                }

                val toggleCx = toggleBox.centerX
                if (activeTopBarTarget == TopBarTarget.TOGGLE_TOOLBAR) {
                    keyPaint.color = palette.toolbarToolHoverBg
                    keyPaint.alpha = 255
                    drawCircle(toggleCx, capCy, 15.5f * d, keyPaint)
                }
                withRotation(180f * chevronRotateProgress.coerceIn(0f, 1f), toggleCx, capCy) {
                    drawChevronIcon(
                        canvas = this,
                        cx = toggleCx,
                        cy = capCy,
                        color = palette.toolbarIconColor,
                    )
                }
            }
        }

        // Crisp 1 dp capsule border (Sapphire only; Slate uses borderless capsule)
        if (palette.toolbarBorderColor != 0) {
            capsuleBorderPaint.strokeWidth = 1f * d
            capsuleBorderPaint.alpha = 255
            canvas.drawRoundRect(capsuleRectF, capRadius, capRadius, capsuleBorderPaint)
        }

        // Reset shared paint alphas
        keyPaint.alpha = 255
        iconStrokePaint.alpha = 255
        iconFillPaint.alpha = 255
    }

    private fun drawAiToolGlyph(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        pressed: Boolean,
        inCapsule: Boolean,
        alpha: Int,
        scaleBoost: Float = 1f,
    ) {
        val d = density
        val highlightR = if (inCapsule) 15.5f * d else 17f * d
        val iconScale = (if (inCapsule) 1.04f else 1.06f) * scaleBoost
        when (state.aiProofreadUiState) {
            AiProofreadUiState.HIDDEN -> Unit
            AiProofreadUiState.READY -> {
                if (pressed) {
                    keyPaint.color = if (inCapsule) {
                        palette.activeCapsulePressedBg
                    } else {
                        palette.accentPillPressedBg
                    }
                    keyPaint.alpha = alpha
                    canvas.drawCircle(cx, cy, highlightR, keyPaint)
                }
                drawAiSparklesIcon(canvas, cx, cy, scale = iconScale, color = palette.accentPillText, alpha = alpha)
            }
            AiProofreadUiState.LOADING -> {
                val pulse = 0.5f + 0.5f * sin(aiPulseRadians)
                keyPaint.color = palette.voiceHaloInner
                keyPaint.alpha = ((0x4D * alpha) / 255).coerceIn(0, 0x4D)
                canvas.drawCircle(cx, cy, ((if (inCapsule) 12.5f else 14.0f) + 3.4f * pulse) * d, keyPaint)
                drawAiSparklesIcon(
                    canvas = canvas,
                    cx = cx,
                    cy = cy,
                    scale = iconScale * (0.92f + 0.12f * pulse),
                    color = palette.textPrimary,
                    alpha = alpha,
                )
            }
            AiProofreadUiState.UNDO_AVAILABLE -> {
                val badgeR = if (inCapsule) 15.0f * d else 16.5f * d
                keyPaint.color = if (pressed) palette.accentPillPressedBg else palette.accentPillBg
                keyPaint.alpha = alpha
                canvas.drawCircle(cx, cy, badgeR, keyPaint)
                pillBorderPaint.strokeWidth = 1f * d
                pillBorderPaint.alpha = alpha
                canvas.drawCircle(cx, cy, badgeR, pillBorderPaint)
                drawUndoArrowIcon(canvas, cx, cy, palette.accentPillText, alpha = alpha)
            }
        }
    }

    private fun computeClipboardPanelBounds(w: Float, h: Float) {
        val d = density
        val m = currentMetrics()
        val side = 8f * d
        val bottomY = h - m.paddingBottomDp * d
        val barH = 44f * d
        val barTopY = bottomY - barH

        clipboardCloseRect.set(side, barTopY, side + 68f * d, bottomY)

        labelPaint.textSize = m.textClipboardItemDp * d
        val clearTextW = labelPaint.measureText(state.language.clearLabel)
        val clearW = (clearTextW + 30f * d).coerceAtLeast(88f * d)
        clipboardClearRect.set(w - side - clearW, barTopY, w - side, bottomY)

        clipboardListTop = m.topBarHeightDp * d + 4f * d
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
                color = palette.textHint,
            )
            labelPaint.color = palette.textHint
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

                    keyPaint.color = if (cardPressed) palette.panelCardPressedBg else palette.panelCardBg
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
                        keyPaint.color = palette.panelCardDeletePressedBg
                        drawCircle(delCx, delCy, 15f * d, keyPaint)
                    }
                    iconStrokePaint.color = if (deletePressed) palette.textPrimary else palette.textHint
                    iconStrokePaint.strokeWidth = 1.75f * d
                    val r = 4.3f * d
                    drawLine(delCx - r, delCy - r, delCx + r, delCy + r, iconStrokePaint)
                    drawLine(delCx + r, delCy - r, delCx - r, delCy + r, iconStrokePaint)
                }

                if (maxScroll > 0f) {
                    drawPanelScrollThumb(this, w, maxScroll, clipboardScrollY)
                }
            }
        }

        // Bottom bar: Return to keyboard (left), count hint (center), Clear (right)
        val btnRadius = cornerRadiusPx
        keyPaint.color = if (activeClipboardTarget == ClipboardPanelTarget.CLOSE) {
            palette.toolbarSurfacePressedBg
        } else {
            palette.toolbarSurfaceBg
        }
        canvas.drawRoundRect(clipboardCloseRect, btnRadius, btnRadius, keyPaint)
        drawKeyboardReturnIcon(
            canvas = canvas,
            cx = clipboardCloseRect.centerX(),
            cy = clipboardCloseRect.centerY(),
            color = palette.toolbarIconColor,
        )

        if (entries.isNotEmpty()) {
            labelPaint.color = palette.textHint
            labelPaint.textSize = 12.2f * d
            labelPaint.getFontMetrics(fm)
            val countBaseline = clipboardCloseRect.centerY() - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(
                "${entries.size} / ${ClipboardController.MAX_HISTORY_ITEMS}",
                w * 0.5f,
                countBaseline,
                labelPaint,
            )

            keyPaint.color = if (activeClipboardTarget == ClipboardPanelTarget.CLEAR_ALL) {
                palette.toolbarSurfacePressedBg
            } else {
                palette.toolbarSurfaceBg
            }
            canvas.drawRoundRect(clipboardClearRect, btnRadius, btnRadius, keyPaint)
            labelPaint.color = palette.toolbarIconColor
            labelPaint.textSize = 14.2f * d
            labelPaint.getFontMetrics(fm)
            val baseline = clipboardClearRect.centerY() - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(
                state.language.clearLabel,
                clipboardClearRect.centerX(),
                baseline,
                labelPaint,
            )
        }
    }

    private fun updateTemplatesActionRect(w: Float, h: Float) {
        if (clipboardListBottom <= clipboardListTop && w > 0f) {
            computeClipboardPanelBounds(w, h)
        }
        val d = density
        val m = currentMetrics()
        val side = 8f * d
        labelPaint.textSize = m.textClipboardItemDp * d
        val actionTextW = labelPaint.measureText(state.language.manageTemplatesLabel)
        val actionW = (actionTextW + 30f * d).coerceAtLeast(94f * d)
        templatesActionRect.set(w - side - actionW, clipboardCloseRect.top, w - side, clipboardCloseRect.bottom)
    }

    private fun drawPanelScrollThumb(
        canvas: Canvas,
        w: Float,
        maxScroll: Float,
        scrollY: Float,
    ) {
        val d = density
        val viewportH = clipboardListBottom - clipboardListTop
        val contentH = viewportH + maxScroll
        val thumbH = (viewportH * (viewportH / contentH)).coerceAtLeast(20f * d)
        val thumbTop = clipboardListTop + (viewportH - thumbH) * (scrollY / maxScroll)
        keyPaint.color = palette.panelScrollThumb
        drawRectF.set(w - 4.5f * d, thumbTop, w - 2.0f * d, thumbTop + thumbH)
        canvas.drawRoundRect(drawRectF, 1.5f * d, 1.5f * d, keyPaint)
    }

    private fun drawTemplatesPanel(canvas: Canvas) {
        val d = density
        val w = width.toFloat()
        val h = height.toFloat()
        val entries = templateStore.entries
        updateTemplatesActionRect(w, h)

        val maxScroll = maxClipboardScrollPx(entries.size)
        templatesScrollY = templatesScrollY.coerceIn(0f, maxScroll)

        if (entries.isEmpty()) {
            val midY = (clipboardListTop + clipboardListBottom) * 0.5f
            drawTemplatesIcon(
                canvas = canvas,
                cx = w * 0.5f,
                cy = midY - 14f * d,
                scale = 1.6f,
                color = palette.textHint,
            )
            labelPaint.color = palette.textHint
            labelPaint.textSize = 14.8f * d
            canvas.drawText(state.language.templatesEmptyLabel, w * 0.5f, midY + 18f * d, labelPaint)
        } else {
            val cardMargin = 8f * d
            val cardLeft = cardMargin
            val cardRight = w - cardMargin
            val cardH = CLIPBOARD_CARD_HEIGHT_DP * d
            val cardGap = CLIPBOARD_CARD_GAP_DP * d
            val cardR = 8f * d

            canvas.withClip(0f, clipboardListTop, w, clipboardListBottom) {
                for (i in entries.indices) {
                    val top = clipboardListTop + i * (cardH + cardGap) - templatesScrollY
                    val bottom = top + cardH
                    if (bottom < clipboardListTop || top > clipboardListBottom) continue

                    val cardPressed = !isScrollingTemplates &&
                        activeTemplatesTarget == TemplatesPanelTarget.CARD &&
                        activeTemplatesCardIndex == i

                    keyPaint.color = if (cardPressed) palette.panelCardPressedBg else palette.panelCardBg
                    drawRectF.set(cardLeft, top, cardRight, bottom)
                    drawRoundRect(drawRectF, cardR, cardR, keyPaint)

                    val textLeft = cardLeft + 13f * d
                    val textMaxW = (cardRight - 13f * d - textLeft).coerceAtLeast(20f * d)
                    drawTemplateCardText(
                        canvas = this,
                        entry = entries[i],
                        left = textLeft,
                        centerY = (top + bottom) * 0.5f,
                        maxWidth = textMaxW,
                    )
                }

                if (maxScroll > 0f) {
                    drawPanelScrollThumb(this, w, maxScroll, templatesScrollY)
                }
            }
        }

        // Bottom bar: Return to keyboard (left), count hint (center), + Add / Manage (right)
        val btnRadius = cornerRadiusPx
        keyPaint.color = if (activeTemplatesTarget == TemplatesPanelTarget.CLOSE) {
            palette.toolbarSurfacePressedBg
        } else {
            palette.toolbarSurfaceBg
        }
        canvas.drawRoundRect(clipboardCloseRect, btnRadius, btnRadius, keyPaint)
        drawKeyboardReturnIcon(
            canvas = canvas,
            cx = clipboardCloseRect.centerX(),
            cy = clipboardCloseRect.centerY(),
            color = palette.toolbarIconColor,
        )

        if (entries.isNotEmpty()) {
            labelPaint.color = palette.textHint
            labelPaint.textSize = 12.2f * d
            labelPaint.getFontMetrics(fm)
            val countBaseline = clipboardCloseRect.centerY() - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(
                "${entries.size} / ${TemplateStore.MAX_TEMPLATES}",
                w * 0.5f,
                countBaseline,
                labelPaint,
            )
        }

        keyPaint.color = if (activeTemplatesTarget == TemplatesPanelTarget.ACTION_MANAGE) {
            palette.toolbarSurfacePressedBg
        } else {
            palette.toolbarSurfaceBg
        }
        canvas.drawRoundRect(templatesActionRect, btnRadius, btnRadius, keyPaint)
        labelPaint.color = palette.toolbarIconColor
        labelPaint.textSize = 14.2f * d
        labelPaint.getFontMetrics(fm)
        val baseline = templatesActionRect.centerY() - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(
            state.language.manageTemplatesLabel,
            templatesActionRect.centerX(),
            baseline,
            labelPaint,
        )
    }

    private fun drawTemplateCardText(
        canvas: Canvas,
        entry: TemplateEntry,
        left: Float,
        centerY: Float,
        maxWidth: Float,
    ) {
        if (entry.title.isEmpty()) {
            drawClipboardCardText(
                canvas = canvas,
                rawText = entry.text,
                left = left,
                centerY = centerY,
                maxWidth = maxWidth,
            )
            return
        }

        val d = density
        val m = currentMetrics()
        val lineHalfGap = 8.8f * d

        // Line 1: Optional overline title (visual label only, never inserted)
        leftTextPaint.typeface = typefaceMedium
        leftTextPaint.color = palette.templateTitleText
        leftTextPaint.textSize = (m.textClipboardItemDp - 1.8f) * d
        leftTextPaint.getFontMetrics(fm)
        val titleCenterOffset = -(fm.ascent + fm.descent) * 0.5f
        val titleLine = ellipsizeSingleLine(entry.title, maxWidth)
        canvas.drawText(titleLine, left, centerY - lineHalfGap + titleCenterOffset, leftTextPaint)

        // Line 2: Single-line preview of the inserted template body
        leftTextPaint.typeface = Typeface.SANS_SERIF
        leftTextPaint.color = palette.textPrimary
        leftTextPaint.textSize = m.textClipboardItemDp * d
        leftTextPaint.getFontMetrics(fm)
        val bodyCenterOffset = -(fm.ascent + fm.descent) * 0.5f
        val bodyLine = ellipsizeSingleLine(formatClipboardPreview(entry.text), maxWidth)
        canvas.drawText(bodyLine, left, centerY + lineHalfGap + bodyCenterOffset, leftTextPaint)
    }

    private fun ellipsizeSingleLine(text: String, maxWidth: Float): String {
        val count = leftTextPaint.breakText(text, true, maxWidth, null)
        if (count >= text.length) return text
        var safeEnd = (count - 1).coerceAtLeast(0)
        if (safeEnd > 0 && text[safeEnd - 1].isHighSurrogate()) {
            safeEnd--
        }
        return text.substring(0, safeEnd).trimEnd() + "…"
    }

    private fun drawClipboardCardText(
        canvas: Canvas,
        rawText: String,
        left: Float,
        centerY: Float,
        maxWidth: Float,
    ) {
        val d = density
        val m = currentMetrics()
        val snippet = formatClipboardPreview(rawText)
        leftTextPaint.typeface = Typeface.SANS_SERIF
        leftTextPaint.color = palette.textPrimary
        leftTextPaint.textSize = m.textClipboardItemDp * d
        leftTextPaint.getFontMetrics(fm)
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
        val line2 = ellipsizeSingleLine(remainder, maxWidth)

        val lineHalfGap = 8.8f * d
        canvas.drawText(line1, left, centerY - lineHalfGap + textCenterOffset, leftTextPaint)
        if (line2.isNotEmpty()) {
            leftTextPaint.color = palette.panelCardSecondaryText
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

        val topBarBottomPx = currentMetrics().topBarHeightDp * density
        if (inTopBarGesture || (event.actionMasked == MotionEvent.ACTION_DOWN && event.y < topBarBottomPx)) {
            return handleTopBarTouch(event)
        }

        if (state.clipboardPanelVisible || inClipboardPanelGesture) {
            return handleClipboardPanelTouch(event)
        }

        if (state.templatesPanelVisible || inTemplatesPanelGesture) {
            return handleTemplatesPanelTouch(event)
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val pointerId = event.getPointerId(0)
                startPointerOnKey(pointerId, event.x, event.y)
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (inSpaceTrackpad) {
                    val idx = event.actionIndex
                    val newX = event.getX(idx)
                    val newY = event.getY(idx)
                    if (shiftPointerId == MotionEvent.INVALID_POINTER_ID && newY >= topBarBottomPx) {
                        val hit = LayoutEngine.findKeyAt(placedKeys, newX, newY)
                        if (hit?.spec?.action == KeyAction.Shift) {
                            shiftPointerId = event.getPointerId(idx)
                            inShiftDrag = false
                            spaceTrackpadSelectMode = true
                            spaceTrackpadShiftEngagedMidScrub = true
                            hapticEngine.perform(HapticEvent.MODIFIER_TAP)
                            val bounds = listener.onSpaceTrackpadSelectModeChanged(true)
                            spaceTrackpadScroller.syncBounds(bounds)
                            invalidate()
                        }
                    }
                    return true
                }
                if (inBackspaceSwipe || inLongPressPicker) {
                    return true
                }
                val idx = event.actionIndex
                val newX = event.getX(idx)
                val newY = event.getY(idx)
                val holdingShiftForChord = shiftPointerId != MotionEvent.INVALID_POINTER_ID && !inShiftDrag
                if (holdingShiftForChord && activePointerId == shiftPointerId) {
                    // Keep Shift held on its pointer while another finger types uppercase letters or grabs Space
                    if (newY >= topBarBottomPx &&
                        !state.clipboardPanelVisible &&
                        !state.templatesPanelVisible &&
                        !state.voiceUiState.visible
                    ) {
                        val hit = LayoutEngine.findKeyAt(placedKeys, newX, newY)
                        val isSpaceTrackpadChord = hit?.spec?.action == KeyAction.Space && state.page != KeyboardPage.NUMPAD
                        if (state.isShiftHeld || isSpaceTrackpadChord) {
                            clearKeyGestureState()
                            if (state.isShiftHeld) {
                                listener.onShiftHoldActivated()
                            }
                            startPointerOnKey(event.getPointerId(idx), newX, newY)
                        } else {
                            clearKeyGestureState()
                            releaseHeldShiftIfNeeded(cancelled = false, allowSelectionCaseCycle = false)
                            startPointerOnKey(event.getPointerId(idx), newX, newY)
                        }
                    }
                    return true
                }
                val holdingSymbolsForChord = symbolsPointerId != MotionEvent.INVALID_POINTER_ID && !inSymbolsDrag
                if (holdingSymbolsForChord && activePointerId == symbolsPointerId) {
                    // Keep #1? held on its pointer while another finger types symbols
                    if (newY >= topBarBottomPx &&
                        !state.clipboardPanelVisible &&
                        !state.templatesPanelVisible &&
                        !state.voiceUiState.visible
                    ) {
                        clearKeyGestureState()
                        listener.onSymbolsHoldActivated()
                        startPointerOnKey(event.getPointerId(idx), newX, newY)
                    }
                    return true
                }
                // Multi-touch fast typing: commit current held key immediately before activating new key
                val wasShiftDragPointer = inShiftDrag && activePointerId == shiftPointerId
                val wasSymbolsDragPointer = inSymbolsDrag && activePointerId == symbolsPointerId
                finishActivePointer(commit = true)
                if (wasShiftDragPointer) {
                    releaseHeldShiftIfNeeded(cancelled = false)
                }
                if (wasSymbolsDragPointer) {
                    releaseHeldSymbolsIfNeeded(cancelled = false)
                }
                if (newY >= topBarBottomPx &&
                    !state.clipboardPanelVisible &&
                    !state.templatesPanelVisible &&
                    !state.voiceUiState.visible
                ) {
                    if (holdingShiftForChord && state.isShiftHeld) {
                        listener.onShiftHoldActivated()
                    }
                    if (holdingSymbolsForChord) {
                        listener.onSymbolsHoldActivated()
                    }
                    val pointerId = event.getPointerId(idx)
                    startPointerOnKey(pointerId, newX, newY)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (shiftPointerId != MotionEvent.INVALID_POINTER_ID) {
                    val shiftIdx = event.findPointerIndex(shiftPointerId)
                    if (shiftIdx >= 0) {
                        shiftLastX = event.getX(shiftIdx)
                        shiftLastY = event.getY(shiftIdx)
                    }
                }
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
                        if (popupOverlay.updateSelection(x, y)) {
                            hapticEngine.perform(HapticEvent.PICKER_STEP)
                        }
                    }
                } else if (inBackspaceSwipe) {
                    updateBackspaceSwipeFromTouch(x)
                } else if (inSpaceTrackpad) {
                    updateSpaceTrackpadFromTouch(x)
                } else if (activeKey?.spec?.action == KeyAction.Backspace &&
                    backspaceDeferredDelete &&
                    !backspaceSwipeBlocked
                ) {
                    val dxLeft = backspaceDownX - x
                    val dy = abs(y - backspaceDownY)
                    val activationPx = backspaceSwipeActivationPx()
                    if (dxLeft >= activationPx && dxLeft > dy * 1.15f) {
                        val maxSteps = listener.onBackspaceSwipeStart()
                        if (maxSteps >= 0) {
                            removeCallbacks(backspaceRepeatRunnable)
                            backspaceDeferredDelete = false
                            inBackspaceSwipe = true
                            backspaceSwipeMaxSteps = maxSteps
                            backspaceSwipeStep = 0
                            updateBackspaceSwipeFromTouch(x)
                        } else {
                            backspaceSwipeBlocked = true
                        }
                    }
                } else if (spaceTrackpadEligible && activeKey?.spec?.action == KeyAction.Space) {
                    val adx = abs(x - spaceDownX)
                    val ady = abs(y - spaceDownY)
                    val activationPx = spaceTrackpadActivationPx()
                    if (adx >= activationPx && adx > ady * 1.35f) {
                        inSpaceTrackpad = true
                        val selectMode = shiftPointerId != MotionEvent.INVALID_POINTER_ID && !inShiftDrag
                        spaceTrackpadSelectMode = selectMode
                        popupOverlay.hide()
                        val initialBounds = listener.onSpaceTrackpadStart(selectMode)
                        val stepPx = Theme.SPACE_TRACKPAD_STEP_DP * density
                        spaceTrackpadScroller.onActivated(spaceDownX, x, stepPx, initialBounds)
                        updateSpaceTrackpadFromTouch(x)
                    } else if (!activeActionConsumedOnDown) {
                        val current = activeKey
                        if (current != null && y < current.hitRect.top && ady > adx * 1.2f) {
                            val hovered = LayoutEngine.findKeyAt(placedKeys, x, y)
                            if (hovered != null && hovered.id != current.id) {
                                switchHoveredKey(hovered)
                            }
                        }
                    }
                } else if (inShiftDrag) {
                    updateModifierDragHover(x, y, originAction = KeyAction.Shift)
                } else if (inSymbolsDrag) {
                    updateModifierDragHover(x, y, originAction = KeyAction.SwitchToLetters)
                } else if (shiftPointerId == activePointerId &&
                    activeKey?.spec?.action == KeyAction.Shift &&
                    hypot(x - shiftDownX, y - shiftDownY) >= touchSlopPx
                ) {
                    val hovered = LayoutEngine.findKeyAt(placedKeys, x, y)
                    if (hovered != null && hovered.spec.action is KeyAction.CommitText && state.isShiftHeld) {
                        inShiftDrag = true
                        listener.onShiftHoldActivated()
                        val upperHovered = LayoutEngine.findKeyAt(placedKeys, x, y)
                        if (upperHovered != null && upperHovered.spec.action is KeyAction.CommitText) {
                            activeActionConsumedOnDown = false
                            switchHoveredKey(upperHovered)
                        } else {
                            inShiftDrag = false
                        }
                    }
                } else if (symbolsPointerId == activePointerId &&
                    hypot(x - symbolsDownX, y - symbolsDownY) >= touchSlopPx
                ) {
                    val hovered = LayoutEngine.findKeyAt(placedKeys, x, y)
                    if (hovered != null && hovered.spec.action is KeyAction.CommitText && state.isSymbolsHeld) {
                        inSymbolsDrag = true
                        listener.onSymbolsHoldActivated()
                        activeActionConsumedOnDown = false
                        switchHoveredKey(hovered)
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
                val pointerId = event.getPointerId(idx)
                if (pointerId == activePointerId) {
                    finishActivePointer(commit = true)
                }
                if (pointerId == shiftPointerId) {
                    shiftLastX = event.getX(idx)
                    shiftLastY = event.getY(idx)
                    if (inSpaceTrackpad && spaceTrackpadSelectMode) {
                        spaceTrackpadSelectMode = false
                        val bounds = listener.onSpaceTrackpadSelectModeChanged(false)
                        spaceTrackpadScroller.syncBounds(bounds)
                    }
                    releaseHeldShiftIfNeeded(cancelled = false)
                }
                if (pointerId == symbolsPointerId) {
                    // Commit any held chord key before returning to letters so overlapping thumb lifts never drop or morph it
                    if (activePointerId != MotionEvent.INVALID_POINTER_ID &&
                        !inLongPressPicker &&
                        !inBackspaceSwipe &&
                        !inSpaceTrackpad
                    ) {
                        finishActivePointer(commit = true)
                    }
                    releaseHeldSymbolsIfNeeded(cancelled = false)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (shiftPointerId != MotionEvent.INVALID_POINTER_ID) {
                    val shiftIdx = event.findPointerIndex(shiftPointerId)
                    if (shiftIdx >= 0) {
                        shiftLastX = event.getX(shiftIdx)
                        shiftLastY = event.getY(shiftIdx)
                    }
                }
                finishActivePointer(commit = true)
                releaseHeldShiftIfNeeded(cancelled = false)
                releaseHeldSymbolsIfNeeded(cancelled = false)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                finishActivePointer(commit = false)
                releaseHeldShiftIfNeeded(cancelled = true)
                releaseHeldSymbolsIfNeeded(cancelled = true)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleTopBarTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelTimers()
                popupOverlay.hide()
                inTopBarGesture = true
                inAiTranslatePicker = false
                aiLongPressAnchorRect = null
                isScrollingSuggestions = false
                activePointerId = event.getPointerId(0)
                lastTouchX = event.x
                lastTouchY = event.y
                val target = findTopBarTargetAt(event.x, event.y)
                activeTopBarTarget = target
                val isSuggestionHit = target == TopBarTarget.SUGGESTION_0 ||
                    target == TopBarTarget.SUGGESTION_1 ||
                    target == TopBarTarget.SUGGESTION_2
                canScrollSuggestionGesture = isSuggestionHit &&
                    (currentTopBarLayout?.maxScrollXPx ?: 0f) > 0.5f
                suggestionTouchDownX = event.x
                suggestionLastMoveX = event.x
                if (target != null) {
                    hapticEngine.perform(HapticEvent.MODIFIER_TAP)
                }
                if (target == TopBarTarget.TOOL_AI && state.aiProofreadUiState == AiProofreadUiState.READY) {
                    aiLongPressAnchorRect = resolveAiToolAnchorRect()
                    if (aiLongPressAnchorRect != null) {
                        postDelayed(aiLongPressRunnable, Theme.LONG_PRESS_DELAY_MS)
                    }
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                lastTouchX = x
                lastTouchY = y
                if (inAiTranslatePicker) {
                    if (!pickerUnlockedMove &&
                        hypot(x - pickerOriginX, y - pickerOriginY) >= touchSlopPx * 0.5f
                    ) {
                        pickerUnlockedMove = true
                    }
                    if (pickerUnlockedMove) {
                        if (popupOverlay.updateSelection(x, y)) {
                            hapticEngine.perform(HapticEvent.PICKER_STEP)
                        }
                    }
                    return true
                }
                if (canScrollSuggestionGesture) {
                    if (!isScrollingSuggestions && abs(x - suggestionTouchDownX) > touchSlopPx * 0.7f) {
                        isScrollingSuggestions = true
                        activeTopBarTarget = null
                        suggestionLastMoveX = x
                    }
                    if (isScrollingSuggestions) {
                        val maxScroll = currentTopBarLayout?.maxScrollXPx ?: 0f
                        val dx = x - suggestionLastMoveX
                        suggestionLastMoveX = x
                        suggestionScrollX = (suggestionScrollX - dx).coerceIn(0f, maxScroll)
                        invalidate()
                        return true
                    }
                }
                if (activeTopBarTarget != null) {
                    val current = findTopBarTargetAt(x, y)
                    if (current != activeTopBarTarget) {
                        removeCallbacks(aiLongPressRunnable)
                        aiLongPressAnchorRect = null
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
                removeCallbacks(aiLongPressRunnable)
                val wasTranslatePicker = inAiTranslatePicker
                val pickedLabel = if (wasTranslatePicker) popupOverlay.selectedText() else null
                val target = if (isScrollingSuggestions || wasTranslatePicker) null else activeTopBarTarget
                inTopBarGesture = false
                inAiTranslatePicker = false
                aiLongPressAnchorRect = null
                isScrollingSuggestions = false
                canScrollSuggestionGesture = false
                activeTopBarTarget = null
                activePointerId = MotionEvent.INVALID_POINTER_ID
                if (wasTranslatePicker) {
                    popupOverlay.hide()
                }
                invalidate()
                if (wasTranslatePicker) {
                    val chosen = pickedLabel?.let { label ->
                        AiTranslateTarget.entries.firstOrNull { it.label == label }
                    }
                    if (chosen != null) {
                        listener.onAiTranslateSelected(chosen)
                    }
                    return true
                }
                when (target) {
                    TopBarTarget.TOGGLE_TOOLBAR -> listener.onToggleToolbarExpanded()
                    TopBarTarget.DISMISS_EXPANDED_TOOLBAR -> listener.onCollapseToolbar()
                    TopBarTarget.TOOL_SETTINGS -> listener.onOpenSettings()
                    TopBarTarget.TOOL_ADD_WORD -> listener.onAddWordToDictionary()
                    TopBarTarget.TOOL_AI -> listener.onTopBarLeftActionTapped()
                    TopBarTarget.TOOL_CLIPBOARD -> listener.onToggleClipboardPanel()
                    TopBarTarget.TOOL_TEMPLATES -> listener.onToggleTemplatesPanel()
                    TopBarTarget.TOOL_VOICE -> listener.onStartVoiceInput()
                    TopBarTarget.SUGGESTION_0 -> listener.onSuggestionTapped(0)
                    TopBarTarget.SUGGESTION_1 -> listener.onSuggestionTapped(1)
                    TopBarTarget.SUGGESTION_2 -> listener.onSuggestionTapped(2)
                    TopBarTarget.SELECTION_COPY -> listener.onSelectionCopyTapped()
                    TopBarTarget.SELECTION_CUT -> listener.onSelectionCutTapped()
                    TopBarTarget.QUICK_PASTE -> listener.onQuickPasteTapped()
                    null -> Unit
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(aiLongPressRunnable)
                if (inAiTranslatePicker) {
                    popupOverlay.hide()
                }
                inTopBarGesture = false
                inAiTranslatePicker = false
                aiLongPressAnchorRect = null
                isScrollingSuggestions = false
                canScrollSuggestionGesture = false
                activeTopBarTarget = null
                activePointerId = MotionEvent.INVALID_POINTER_ID
                invalidate()
                return true
            }
        }
        return true
    }

    private fun resolveAiToolAnchorRect(): RectBox? {
        val layout = currentTopBarLayout ?: return null
        val d = density
        val m = currentMetrics()
        val pillTop = m.topBarVisualTopDp * d
        val pillBottom = pillTop + m.topBarPillHeightDp * d
        val pinned = layout.pinnedLeftAiRect
        if (pinned != null) {
            return RectBox(pinned.left, pillTop, pinned.right, pillBottom)
        }
        val tool = layout.capsuleTools.firstOrNull { it.tool == ToolbarTool.AI_PROOFREAD } ?: return null
        return RectBox(tool.rect.left, pillTop, tool.rect.right, pillBottom)
    }

    private fun findTopBarTargetAt(x: Float, y: Float): TopBarTarget? {
        val d = density
        val m = currentMetrics()
        val barH = m.topBarHeightDp * d
        if (y < 0f || y > barH + 4f * d) return null
        val clampedY = y.coerceIn(0f, barH - 0.1f)
        val layout = currentTopBarLayout ?: return null
        val edge = m.topBarEdgeMarginDp * d
        val rightEdgeClampedX = x.coerceAtMost((width - edge).coerceAtLeast(0f))

        // Right-edge toggle button (‹ / ›) when collapsible
        val toggleBox = layout.toggleRect
        if (layout.isCollapsible && toggleBox != null && toggleBox.contains(rightEdgeClampedX, clampedY)) {
            return TopBarTarget.TOGGLE_TOOLBAR
        }

        // Tools inside the right-anchored capsule (active when idle or when expanded)
        val capsuleToolsInteractive = !layout.isCollapsible || state.toolbarExpanded
        if (capsuleToolsInteractive && layout.capsuleTools.isNotEmpty()) {
            for (placed in layout.capsuleTools) {
                if (placed.rect.contains(rightEdgeClampedX, clampedY)) {
                    return toolTargetFor(placed.tool)
                }
            }
            // Cover rounded capsule caps & divider gap so edge taps never miss or dismiss
            val capLeft = layout.capsuleExpandedRect.left
            val capRight = if (layout.isCollapsible && toggleBox != null) toggleBox.left else width.toFloat()
            if (x >= capLeft && x <= capRight) {
                val first = layout.capsuleTools.first()
                return toolTargetFor(if (x < first.rect.left) first.tool else layout.capsuleTools.last().tool)
            }
        }

        // Pinned left AI loading / undo button during suggestions
        val pinnedAi = layout.pinnedLeftAiRect
        if (pinnedAi != null && pinnedAi.contains(x.coerceAtLeast(pinnedAi.left), clampedY)) {
            return TopBarTarget.TOOL_AI
        }

        // Left-side Quick-Paste Sapphire pill
        if (topBarPasteVisible &&
            !topBarPasteHitRect.isEmpty &&
            topBarPasteHitRect.contains(x, clampedY)
        ) {
            return TopBarTarget.QUICK_PASTE
        }

        // Tapping back on dimmed suggestions (or empty area to the left of the expanded capsule) hides tools!
        if (layout.isCollapsible && state.toolbarExpanded) {
            return TopBarTarget.DISMISS_EXPANDED_TOOLBAR
        }

        // Active selection Copy / Cut pills when collapsed
        if (layout.showSelectionActions) {
            val pad = 3f * d
            val copy = layout.copyRect
            if (copy != null && x >= copy.left - pad && x <= copy.right + pad) {
                return TopBarTarget.SELECTION_COPY
            }
            val cut = layout.cutRect
            if (cut != null && x >= cut.left - pad && x <= cut.right + pad) {
                return TopBarTarget.SELECTION_CUT
            }
        }

        // Active word suggestion slots when collapsed
        if (topBarSuggestionCount > 0 &&
            x >= layout.stripRect.left &&
            x <= layout.stripRect.right
        ) {
            val contentX = x - layout.stripRect.left + suggestionScrollX
            for (i in 0 until topBarSuggestionCount) {
                if (contentX >= layout.slotLeftsPx[i] && contentX <= layout.slotRightsPx[i]) {
                    return suggestionTargetFor(i)
                }
            }
        }
        return null
    }

    private fun toolTargetFor(tool: ToolbarTool): TopBarTarget = when (tool) {
        ToolbarTool.SETTINGS -> TopBarTarget.TOOL_SETTINGS
        ToolbarTool.ADD_TO_DICTIONARY -> TopBarTarget.TOOL_ADD_WORD
        ToolbarTool.AI_PROOFREAD -> TopBarTarget.TOOL_AI
        ToolbarTool.CLIPBOARD_HISTORY -> TopBarTarget.TOOL_CLIPBOARD
        ToolbarTool.TEMPLATES -> TopBarTarget.TOOL_TEMPLATES
        ToolbarTool.VOICE_INPUT -> TopBarTarget.TOOL_VOICE
    }

    private fun suggestionTargetFor(index: Int): TopBarTarget = when (index) {
        0 -> TopBarTarget.SUGGESTION_0
        1 -> TopBarTarget.SUGGESTION_1
        else -> TopBarTarget.SUGGESTION_2
    }

    private fun drawSuggestionStrip(
        canvas: Canvas,
        barH: Float,
        parallaxPx: Float = 0f,
        dimAlpha: Float = 1f,
    ) {
        val d = density
        val m = currentMetrics()
        val layout = currentTopBarLayout ?: return
        val eval = state.suggestionEvaluation
        val count = topBarSuggestionCount
            .coerceAtMost(eval.slots.size)
            .coerceAtMost(layout.slotLeftsPx.size)
        if (count <= 0) return

        val stripLeft = layout.stripRect.left
        val stripRight = layout.stripRect.right
        if (stripRight <= stripLeft) return

        val pillH = m.topBarPillHeightDp * d
        val pillTop = m.topBarVisualTopDp * d
        val pillBottom = pillTop + pillH
        val visualCy = m.topBarVisualCenterYDp * d
        val pillRadius = 10.5f * d
        val pillInsetX = 2.5f * d
        val textSizePx = layout.resolvedTextSizeDp * d
        val alphaInt = (255f * dimAlpha).roundToInt().coerceIn(0, 255)

        canvas.withClip(stripLeft, 0f, stripRight, barH) {
            for (i in 0 until count) {
                val cand = eval.slots[i]
                val slotLeft = stripLeft + layout.slotLeftsPx[i] - suggestionScrollX + parallaxPx
                val slotRight = stripLeft + layout.slotRightsPx[i] - suggestionScrollX + parallaxPx
                if (slotRight < stripLeft || slotLeft > stripRight) continue

                val pressed = !isScrollingSuggestions && activeTopBarTarget == suggestionTargetFor(i)
                if (cand.isAutoCorrect) {
                    drawRectF.set(
                        slotLeft + pillInsetX,
                        pillTop,
                        slotRight - pillInsetX,
                        pillBottom,
                    )
                    keyPaint.color = if (pressed) palette.accentPillPressedBg else palette.accentPillBg
                    keyPaint.alpha = alphaInt
                    drawRoundRect(drawRectF, pillRadius, pillRadius, keyPaint)
                    pillBorderPaint.strokeWidth = 1f * d
                    pillBorderPaint.alpha = alphaInt
                    drawRoundRect(drawRectF, pillRadius, pillRadius, pillBorderPaint)
                } else if (pressed) {
                    drawRectF.set(
                        slotLeft + pillInsetX,
                        pillTop,
                        slotRight - pillInsetX,
                        pillBottom,
                    )
                    keyPaint.color = palette.toolbarSurfaceBg
                    keyPaint.alpha = alphaInt
                    drawRoundRect(drawRectF, pillRadius, pillRadius, keyPaint)
                }

                val isPrimary = i == eval.centerIndex && !cand.isLiteralKeep
                suggestionTextPaint.typeface = if (cand.isAutoCorrect || isPrimary) {
                    typefaceMedium
                } else {
                    Typeface.SANS_SERIF
                }
                suggestionTextPaint.color = when {
                    cand.isAutoCorrect -> palette.textPrimary
                    cand.isLiteralKeep -> palette.suggestionLiteralText
                    isPrimary -> palette.textPrimary
                    else -> palette.suggestionFlankText
                }
                suggestionTextPaint.alpha = alphaInt
                suggestionTextPaint.textSize = textSizePx

                suggestionTextPaint.getFontMetrics(fm)
                val baseline = visualCy - (fm.ascent + fm.descent) * 0.5f
                drawText(cand.text, (slotLeft + slotRight) * 0.5f, baseline, suggestionTextPaint)

                if (i < count - 1) {
                    val nextCand = eval.slots[i + 1]
                    if (!cand.isAutoCorrect && !nextCand.isAutoCorrect) {
                        val divH = 16f * d
                        val divTop = visualCy - divH * 0.5f
                        iconStrokePaint.color = palette.suggestionDivider
                        iconStrokePaint.alpha = alphaInt
                        iconStrokePaint.strokeWidth = 1f * d
                        drawLine(slotRight, divTop, slotRight, divTop + divH, iconStrokePaint)
                    }
                }
            }

            val fadeW = (Theme.SUGGESTION_EDGE_FADE_DP * d)
                .coerceAtMost((stripRight - stripLeft) * 0.3f)
            if (fadeW > 1f) {
                if (suggestionScrollX > 0.5f || parallaxPx < -0.5f) {
                    drawHorizontalShader(this, edgeFadeShader, edgeFadePaint, stripLeft, 0f, stripLeft + fadeW, barH, fadeW, stripLeft)
                }
                if (suggestionScrollX < layout.maxScrollXPx - 0.5f) {
                    drawHorizontalShader(this, edgeFadeShader, edgeFadePaint, stripRight - fadeW, 0f, stripRight, barH, -fadeW, stripRight)
                }
            }
        }
        keyPaint.alpha = 255
        pillBorderPaint.alpha = 255
        suggestionTextPaint.alpha = 255
        iconStrokePaint.alpha = 255
    }

    private fun drawSelectionActionPills(
        canvas: Canvas,
        barH: Float,
        layout: LayoutEngine.TopBarLayoutResult,
        parallaxPx: Float = 0f,
        dimAlpha: Float = 1f,
    ) {
        val copyBox = layout.copyRect ?: return
        val cutBox = layout.cutRect ?: return
        val d = density
        val m = currentMetrics()
        val alphaInt = (255f * dimAlpha).roundToInt().coerceIn(0, 255)
        val stripLeft = layout.stripRect.left
        val stripRight = layout.stripRect.right
        if (stripRight <= stripLeft) return

        canvas.withClip(stripLeft, 0f, stripRight, barH) {
            drawSelectionPill(
                canvas = this,
                box = copyBox,
                label = state.language.copyLabel,
                pressed = activeTopBarTarget == TopBarTarget.SELECTION_COPY,
                isCopy = true,
                parallaxPx = parallaxPx,
                alphaInt = alphaInt,
                metrics = m,
            )
            drawSelectionPill(
                canvas = this,
                box = cutBox,
                label = state.language.cutLabel,
                pressed = activeTopBarTarget == TopBarTarget.SELECTION_CUT,
                isCopy = false,
                parallaxPx = parallaxPx,
                alphaInt = alphaInt,
                metrics = m,
            )
        }
        keyPaint.alpha = 255
        capsuleBorderPaint.alpha = 255
        leftTextPaint.alpha = 255
        iconStrokePaint.alpha = 255
        iconFillPaint.alpha = 255
    }

    private fun drawSelectionPill(
        canvas: Canvas,
        box: RectBox,
        label: String,
        pressed: Boolean,
        isCopy: Boolean,
        parallaxPx: Float,
        alphaInt: Int,
        metrics: KeyboardMetrics,
    ) {
        val d = density
        val left = box.left + parallaxPx
        val right = box.right + parallaxPx
        val pillW = (right - left).coerceAtLeast(1f)
        val radius = box.height * 0.5f

        drawRectF.set(left, box.top, right, box.bottom)
        keyPaint.color = if (pressed) palette.toolbarSurfacePressedBg else palette.toolbarSurfaceBg
        keyPaint.alpha = alphaInt
        canvas.drawRoundRect(drawRectF, radius, radius, keyPaint)

        if (palette.toolbarBorderColor != 0) {
            capsuleBorderPaint.strokeWidth = 1f * d
            capsuleBorderPaint.alpha = alphaInt
            canvas.drawRoundRect(drawRectF, radius, radius, capsuleBorderPaint)
        }

        val cy = box.centerY
        leftTextPaint.color = palette.textPrimary
        leftTextPaint.alpha = alphaInt
        leftTextPaint.textSize = metrics.textTopBarChipDp * d
        val rawTextW = leftTextPaint.measureText(label)
        val iconSpan = 13.5f * d
        val iconGap = 5.5f * d
        val hPad = 11.5f * d
        val fullContentW = iconSpan + iconGap + rawTextW

        if (hPad * 2f + fullContentW <= pillW + 1f) {
            val contentLeft = left + (pillW - fullContentW) * 0.5f
            val iconCx = contentLeft + iconSpan * 0.5f
            if (isCopy) {
                drawCopyIcon(canvas, iconCx, cy, scale = 0.90f, color = palette.toolbarIconColor, alpha = alphaInt)
            } else {
                drawCutIcon(canvas, iconCx, cy, scale = 0.90f, color = palette.toolbarIconColor, alpha = alphaInt)
            }
            leftTextPaint.getFontMetrics(fm)
            val baseline = cy - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(label, contentLeft + iconSpan + iconGap, baseline, leftTextPaint)
        } else {
            // Ultra-narrow viewport fallback: icon-only pill so text never clips awkwardly
            val iconCx = (left + right) * 0.5f
            if (isCopy) {
                drawCopyIcon(canvas, iconCx, cy, scale = 0.96f, color = palette.toolbarIconColor, alpha = alphaInt)
            } else {
                drawCutIcon(canvas, iconCx, cy, scale = 0.96f, color = palette.toolbarIconColor, alpha = alphaInt)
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
                    hapticEngine.perform(HapticEvent.MODIFIER_TAP)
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
                    clipboardLastMoveY = y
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

    private fun handleTemplatesPanelTouch(event: MotionEvent): Boolean {
        val entries = templateStore.entries
        if (width > 0) {
            updateTemplatesActionRect(width.toFloat(), height.toFloat())
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelTimers()
                inTemplatesPanelGesture = true
                isScrollingTemplates = false
                activePointerId = event.getPointerId(0)
                templatesTouchDownY = event.y
                templatesLastMoveY = event.y
                val hit = findTemplatesTargetAt(event.x, event.y, entries)
                activeTemplatesTarget = hit.first
                activeTemplatesCardIndex = hit.second
                if (hit.first != null) {
                    hapticEngine.perform(HapticEvent.MODIFIER_TAP)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                val maxScroll = maxClipboardScrollPx(entries.size)

                if (!isScrollingTemplates &&
                    maxScroll > 0f &&
                    templatesTouchDownY in clipboardListTop..clipboardListBottom &&
                    abs(y - templatesTouchDownY) > touchSlopPx
                ) {
                    isScrollingTemplates = true
                    templatesLastMoveY = y
                    activeTemplatesTarget = null
                    activeTemplatesCardIndex = -1
                }

                if (isScrollingTemplates) {
                    val dy = templatesLastMoveY - y
                    templatesScrollY = (templatesScrollY + dy).coerceIn(0f, maxScroll)
                    templatesLastMoveY = y
                    invalidate()
                } else if (activeTemplatesTarget != null) {
                    val current = findTemplatesTargetAt(x, y, entries)
                    if (current.first != activeTemplatesTarget || current.second != activeTemplatesCardIndex) {
                        activeTemplatesTarget = null
                        activeTemplatesCardIndex = -1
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
                val target = activeTemplatesTarget
                val cardIdx = activeTemplatesCardIndex
                val wasScrolling = isScrollingTemplates

                inTemplatesPanelGesture = false
                isScrollingTemplates = false
                activeTemplatesTarget = null
                activeTemplatesCardIndex = -1
                activePointerId = MotionEvent.INVALID_POINTER_ID
                invalidate()

                if (!wasScrolling) {
                    when (target) {
                        TemplatesPanelTarget.CLOSE -> listener.onToggleTemplatesPanel()
                        TemplatesPanelTarget.ACTION_MANAGE -> listener.onOpenTemplatesManager()
                        TemplatesPanelTarget.CARD ->
                            entries.getOrNull(cardIdx)?.let { listener.onTemplateEntryTapped(it) }
                        null -> Unit
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                inTemplatesPanelGesture = false
                isScrollingTemplates = false
                activeTemplatesTarget = null
                activeTemplatesCardIndex = -1
                activePointerId = MotionEvent.INVALID_POINTER_ID
                invalidate()
                return true
            }
        }
        return true
    }

    private fun findTemplatesTargetAt(
        x: Float,
        y: Float,
        entries: List<TemplateEntry>,
    ): Pair<TemplatesPanelTarget?, Int> {
        val d = density
        val pad = 4f * d
        if (x >= clipboardCloseRect.left - pad &&
            x <= clipboardCloseRect.right + pad &&
            y >= clipboardCloseRect.top - pad &&
            y <= clipboardCloseRect.bottom + pad
        ) {
            return TemplatesPanelTarget.CLOSE to -1
        }
        if (x >= templatesActionRect.left - pad &&
            x <= templatesActionRect.right + pad &&
            y >= templatesActionRect.top - pad &&
            y <= templatesActionRect.bottom + pad
        ) {
            return TemplatesPanelTarget.ACTION_MANAGE to -1
        }

        if (y in clipboardListTop..clipboardListBottom && entries.isNotEmpty()) {
            val cardMargin = 8f * d
            val cardLeft = cardMargin
            val cardRight = width - cardMargin
            if (x in cardLeft..cardRight) {
                val cardH = CLIPBOARD_CARD_HEIGHT_DP * d
                val cardGap = CLIPBOARD_CARD_GAP_DP * d
                val stride = cardH + cardGap
                val relY = y - clipboardListTop + templatesScrollY
                if (relY >= 0f) {
                    val idx = (relY / stride).toInt()
                    val offsetInStride = relY - idx * stride
                    if (idx in entries.indices && offsetInStride <= cardH) {
                        return TemplatesPanelTarget.CARD to idx
                    }
                }
            }
        }
        return null to -1
    }

    private fun startPointerOnKey(pointerId: Int, x: Float, y: Float) {
        cancelTimers()
        inLongPressPicker = false
        pickerUnlockedMove = false
        activeActionConsumedOnDown = false
        spaceTrackpadEligible = false
        inSpaceTrackpad = false
        spaceTrackpadScroller.reset()
        lastTouchX = x
        lastTouchY = y

        val key = LayoutEngine.findKeyAt(placedKeys, x, y) ?: run {
            popupOverlay.hide()
            activePointerId = MotionEvent.INVALID_POINTER_ID
            activeKey = null
            invalidate()
            return
        }

        activePointerId = pointerId
        activeKey = key
        hapticEngine.perform(hapticEventForKey(key.spec.style))

        when (key.spec.action) {
            KeyAction.Backspace -> {
                popupOverlay.hide()
                activeActionConsumedOnDown = true
                backspaceRepeatCount = 0
                backspaceSwipeBlocked = false
                inBackspaceSwipe = false
                backspaceSwipeStep = 0
                backspaceSwipeMaxSteps = 0
                backspaceDownX = x
                backspaceDownY = y
                val swipeEligible = state.page != KeyboardPage.NUMPAD && !state.isPasswordField
                if (swipeEligible) {
                    backspaceDeferredDelete = true
                    postDelayed(backspaceRepeatRunnable, Theme.BACKSPACE_INITIAL_DELAY_MS)
                } else {
                    backspaceDeferredDelete = false
                    listener.onBackspace(graphemeCount = 1, isRepeat = false)
                    postDelayed(backspaceRepeatRunnable, Theme.BACKSPACE_INITIAL_DELAY_MS)
                }
            }
            KeyAction.Shift -> {
                popupOverlay.hide()
                if (shiftPointerId != MotionEvent.INVALID_POINTER_ID && shiftPointerId != pointerId) {
                    activeActionConsumedOnDown = true
                    invalidate()
                    return
                }
                // Apply Shift immediately on press so rapid two-thumb Shift+letter capitalizes reliably
                // Always track shiftPointerId while held so Shift+Spacebar selection works from any ShiftState
                activeActionConsumedOnDown = true
                listener.onKeyAction(KeyAction.Shift)
                shiftPointerId = pointerId
                inShiftDrag = false
                spaceTrackpadShiftEngagedMidScrub = false
                shiftDownX = x
                shiftDownY = y
                shiftLastX = x
                shiftLastY = y
            }
            KeyAction.SwitchToSymbols1 -> {
                popupOverlay.hide()
                if (state.page == KeyboardPage.LETTERS) {
                    // Switch immediately on press so symbols appear right away for drag and two-hand chording
                    activeActionConsumedOnDown = true
                    listener.onSymbolsHoldStarted()
                    if (state.isSymbolsHeld) {
                        symbolsPointerId = pointerId
                        inSymbolsDrag = false
                        symbolsDownX = x
                        symbolsDownY = y
                        activeKey = LayoutEngine.findKeyAt(placedKeys, x, y)
                    } else {
                        symbolsPointerId = MotionEvent.INVALID_POINTER_ID
                        inSymbolsDrag = false
                    }
                }
            }
            KeyAction.SwitchToLetters -> {
                popupOverlay.hide()
                if (symbolsPointerId != MotionEvent.INVALID_POINTER_ID && symbolsPointerId != pointerId) {
                    activeActionConsumedOnDown = true
                }
            }
            KeyAction.Space -> {
                popupOverlay.hide()
                spaceTrackpadEligible = key.spec.style == KeyStyle.SPACE && state.page != KeyboardPage.NUMPAD
                spaceDownX = x
                spaceDownY = y
            }
            else -> {
                if (key.spec.showTapPreview && key.spec.label.isNotEmpty()) {
                    popupOverlay.showTapPreview(this, key.drawRect, key.spec.label)
                } else {
                    popupOverlay.hide()
                }
                scheduleKeyLongPressIfApplicable(key)
            }
        }
        invalidate()
    }

    private fun switchHoveredKey(hovered: PlacedKey) {
        cancelTimers()
        spaceTrackpadEligible = false
        activeKey = hovered
        if (hovered.spec.showTapPreview && hovered.spec.label.isNotEmpty()) {
            popupOverlay.showTapPreview(this, hovered.drawRect, hovered.spec.label)
        } else {
            popupOverlay.hide()
        }
        scheduleKeyLongPressIfApplicable(hovered)
        invalidate()
    }

    private fun updateModifierDragHover(x: Float, y: Float, originAction: KeyAction) {
        val hovered = LayoutEngine.findKeyAt(placedKeys, x, y)
        when {
            hovered == null -> {
                if (activeKey != null) {
                    cancelTimers()
                    popupOverlay.hide()
                    activeKey = null
                    activeActionConsumedOnDown = true
                    invalidate()
                }
            }
            hovered.spec.action is KeyAction.CommitText -> {
                if (hovered.id != activeKey?.id) {
                    activeActionConsumedOnDown = false
                    switchHoveredKey(hovered)
                }
            }
            hovered.spec.action == originAction -> {
                if (activeKey?.id != hovered.id) {
                    cancelTimers()
                    popupOverlay.hide()
                    activeKey = hovered
                    activeActionConsumedOnDown = true
                    invalidate()
                }
            }
            else -> {
                if (activeKey != null) {
                    cancelTimers()
                    popupOverlay.hide()
                    activeKey = null
                    activeActionConsumedOnDown = true
                    invalidate()
                }
            }
        }
    }

    private fun scheduleKeyLongPressIfApplicable(key: PlacedKey) {
        if (!inShiftDrag && !inSymbolsDrag && key.spec.popup != null) {
            postDelayed(longPressRunnable, Theme.LONG_PRESS_DELAY_MS)
        }
    }

    private fun finishActivePointer(commit: Boolean) {
        cancelTimers()
        val key = activeKey
        val wasPicker = inLongPressPicker
        val wasConsumed = activeActionConsumedOnDown
        val wasBackspaceSwipe = inBackspaceSwipe
        val wasSpaceTrackpad = inSpaceTrackpad
        val wasDeferredBackspace = backspaceDeferredDelete
        val pickedText = if (wasPicker && commit) popupOverlay.selectedText() else null
        val commitX = lastTouchX
        val commitY = lastTouchY

        popupOverlay.hide()
        clearKeyGestureState()

        if (wasBackspaceSwipe) {
            listener.onBackspaceSwipeEnd(commit = commit)
        } else if (wasSpaceTrackpad) {
            listener.onSpaceTrackpadEnd()
        } else if (wasDeferredBackspace && commit) {
            listener.onBackspace(graphemeCount = 1, isRepeat = false)
        } else if (commit) {
            if (wasPicker) {
                if (pickedText != null) {
                    listener.onCommitText(pickedText)
                }
            } else if (key != null && !wasConsumed) {
                if (key.spec.action == KeyAction.Shift) {
                    // Sliding from an adjacent key onto Shift lifts immediately; release Shift so shiftHeld cannot stick
                    if (shiftPointerId == MotionEvent.INVALID_POINTER_ID) {
                        listener.onKeyAction(KeyAction.Shift)
                        listener.onShiftReleased(cancelled = false)
                    }
                } else {
                    val m = currentMetrics()
                    val d = density
                    listener.onKeyAction(
                        action = key.spec.action,
                        touchXPx = commitX,
                        touchYPx = commitY,
                        viewWidthPx = width.toFloat(),
                        density = d,
                        viewHeightPx = height.toFloat(),
                        topBarHeightPx = m.topBarHeightDp * d,
                    )
                }
            }
        }
        invalidate()
    }

    private fun releaseHeldShiftIfNeeded(
        cancelled: Boolean,
        allowSelectionCaseCycle: Boolean = true,
    ) {
        if (shiftPointerId == MotionEvent.INVALID_POINTER_ID) return
        val wasMidScrub = spaceTrackpadShiftEngagedMidScrub
        val wasShiftDrag = inShiftDrag
        val endedOnShift = !cancelled &&
            LayoutEngine.findKeyAt(placedKeys, shiftLastX, shiftLastY)?.spec?.action == KeyAction.Shift
        shiftPointerId = MotionEvent.INVALID_POINTER_ID
        inShiftDrag = false
        spaceTrackpadShiftEngagedMidScrub = false
        if (!wasMidScrub) {
            listener.onShiftReleased(
                cancelled = cancelled,
                allowSelectionCaseCycle = allowSelectionCaseCycle && !cancelled && !wasShiftDrag && endedOnShift,
            )
        }
        invalidate()
    }

    private fun releaseHeldSymbolsIfNeeded(cancelled: Boolean) {
        if (symbolsPointerId == MotionEvent.INVALID_POINTER_ID) return
        symbolsPointerId = MotionEvent.INVALID_POINTER_ID
        inSymbolsDrag = false
        listener.onSymbolsReleased(cancelled = cancelled)
        invalidate()
    }

    private fun backspaceSwipeActivationPx(): Float =
        maxOf(touchSlopPx, Theme.BACKSPACE_SWIPE_ACTIVATION_DP * density)

    private fun spaceTrackpadActivationPx(): Float =
        maxOf(touchSlopPx, Theme.SPACE_TRACKPAD_ACTIVATION_DP * density)

    private fun updateSpaceTrackpadFromTouch(x: Float) {
        val d = density
        val stepPx = Theme.SPACE_TRACKPAD_STEP_DP * d
        val hystPx = Theme.SPACE_TRACKPAD_REVERSAL_HYSTERESIS_DP * d
        var hitWall = false
        val steps = spaceTrackpadScroller.update(
            x = x,
            stepPx = stepPx,
            reversalHysteresisPx = hystPx,
            onWallHit = { hitWall = true },
        ) { dir ->
            listener.onSpaceTrackpadStep(dir)
        }
        if (hitWall) {
            hapticEngine.perform(HapticEvent.BOUNDARY_THUD)
        } else if (steps > 0) {
            hapticEngine.perform(HapticEvent.SCRUB_TICK)
        }
        invalidate()
    }

    private fun updateBackspaceSwipeFromTouch(x: Float) {
        val d = density
        val dxLeft = backspaceDownX - x
        val activationPx = backspaceSwipeActivationPx()
        val stepW = (width / 13f).coerceIn(
            Theme.BACKSPACE_SWIPE_STEP_MIN_DP * d,
            Theme.BACKSPACE_SWIPE_STEP_MAX_DP * d,
        )
        val hysteresisPx = (stepW * 0.22f).coerceIn(5f * d, 9f * d)
        val nextStep = InputController.computeSwipeDeleteStep(
            dxLeftPx = dxLeft,
            currentStep = backspaceSwipeStep,
            maxStep = backspaceSwipeMaxSteps,
            activationThresholdPx = activationPx,
            stepWidthPx = stepW,
            hysteresisPx = hysteresisPx,
        )
        if (nextStep != backspaceSwipeStep) {
            backspaceSwipeStep = nextStep
            if (listener.onBackspaceSwipeUpdate(nextStep)) {
                hapticEngine.perform(HapticEvent.SCRUB_TICK)
            }
        }
    }

    private fun hapticEventForKey(style: KeyStyle): HapticEvent = when (style) {
        KeyStyle.CHARACTER, KeyStyle.DIGIT, KeyStyle.PUNCTUATION -> HapticEvent.KEY_TAP
        KeyStyle.MODIFIER, KeyStyle.SPACE, KeyStyle.ENTER -> HapticEvent.MODIFIER_TAP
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
                    hapticEngine.perform(HapticEvent.MODIFIER_TAP)
                    if (target == VoiceTarget.BACKSPACE) {
                        backspaceRepeatCount = 0
                        backspaceDeferredDelete = false
                        inBackspaceSwipe = false
                        listener.onBackspace(graphemeCount = 1, isRepeat = false)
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
                        backspaceRepeatCount = 0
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
                backspaceRepeatCount = 0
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
                backspaceRepeatCount = 0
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
        val m = currentMetrics()
        val side = m.sideMarginDp * d
        val gap = m.keyGapTightDp * d
        val bottomY = h - m.paddingBottomDp * d
        val topY = bottomY - m.bottomRowHeightDp * d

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
        voiceMicRadius = (if (m.isTablet) 38f else 33f) * d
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

    private fun gapHalf(d: Float): Float = (currentMetrics().keyGapTightDp * 0.5f) * d

    private fun drawVoicePanel(canvas: Canvas) {
        val d = density
        if (voiceMicRadius <= 0f && width > 0) {
            computeVoicePanelBounds(width.toFloat(), height.toFloat())
        }
        val ui = if (state.voiceUiState.visible) state.voiceUiState else lastVisibleVoiceUiState
        val radius = cornerRadiusPx

        // Dynamic voice visualization drawn behind status captions and buttons so wide ripples
        // sweep freely across the panel without washing over text or controls.
        val isVoiceActive = state.voiceUiState.visible && (
            ui.phase == VoicePhase.CONNECTING ||
                ui.phase == VoicePhase.LISTENING ||
                ui.phase == VoicePhase.FINISHING
            )
        val isTablet = currentMetrics().isTablet
        if (isVoiceActive) {
            val breath = 0.055f * (0.5f + 0.5f * sin(breathRadians))
            val auraLevel = (voicePulseVisualizer.auraLevel + breath).coerceIn(0f, 1f)
            val coreLevel = (voicePulseVisualizer.coreLevel + breath * 0.65f).coerceIn(0f, 1f)
            val outerTravel = if (isTablet) 68f else 58f
            val innerTravel = if (isTablet) 44f else 36f

            // Soft ambient glow backdrop
            drawRadialVoiceLayer(
                canvas = canvas,
                shader = voiceGlowShader,
                paint = voiceGlowPaint,
                radius = voiceMicRadius + (14f + outerTravel * auraLevel) * d,
                alpha = (55f + 95f * auraLevel).roundToInt().coerceIn(0, 255),
            )

            // Outward-propagating sonic ripples spanning up to ~96% of vertical half-height
            val verticalHalfSpan = minOf(voiceMicCy, height - voiceMicCy)
            val maxRippleRadius = minOf(width * 0.48f, verticalHalfSpan * 0.96f)
            val startRadius = voiceMicRadius * 1.02f
            for (i in 0 until voicePulseVisualizer.rippleCapacity) {
                if (!voicePulseVisualizer.isRippleActive(i)) continue
                val strength = voicePulseVisualizer.rippleStrength(i)
                val eased = voicePulseVisualizer.rippleEasedProgress(i)
                val reach = 0.78f + 0.22f * strength
                val endRadius = maxOf(startRadius + 40f * d, maxRippleRadius * reach)
                val waveRadius = startRadius + (endRadius - startRadius) * eased
                val waveAlpha = (235f * voicePulseVisualizer.rippleAlphaFraction(i))
                    .roundToInt()
                    .coerceIn(0, 255)
                if (waveAlpha > 0) {
                    drawRadialVoiceLayer(
                        canvas = canvas,
                        shader = voiceWaveShader,
                        paint = voiceWavePaint,
                        radius = waveRadius,
                        alpha = waveAlpha,
                    )
                }
            }

            // Snappy syllable-reactive inner bloom
            drawRadialVoiceLayer(
                canvas = canvas,
                shader = voiceGlowShader,
                paint = voiceGlowPaint,
                radius = voiceMicRadius + (8f + innerTravel * coreLevel) * d,
                alpha = (115f + 135f * coreLevel).roundToInt().coerceIn(0, 255),
            )
        }

        // Status title & secondary hint (cached per phase/error so pulseAnimator does 0 string lookups)
        if (cachedVoicePhase != ui.phase || cachedVoiceError != ui.errorKind) {
            cachedVoicePhase = ui.phase
            cachedVoiceError = ui.errorKind
            cachedVoiceStatusText = resolveVoiceStatusText(ui)
            cachedVoiceHintText = when (ui.phase) {
                VoicePhase.CONNECTING, VoicePhase.LISTENING ->
                    resources.getString(R.string.voice_hint_tap_to_stop)
                VoicePhase.ERROR ->
                    resources.getString(R.string.voice_hint_tap_to_retry)
                VoicePhase.FINISHING, VoicePhase.IDLE -> null
            }
        }
        labelPaint.color = if (ui.phase == VoicePhase.ERROR) {
            palette.voiceErrorText
        } else {
            palette.textPrimary
        }
        labelPaint.textSize = 16.5f * d
        canvas.drawText(cachedVoiceStatusText, width * 0.5f, 34f * d, labelPaint)

        val hintText = cachedVoiceHintText
        if (hintText != null) {
            labelPaint.color = palette.textHint
            labelPaint.textSize = 12.8f * d
            canvas.drawText(hintText, width * 0.5f, 54f * d, labelPaint)
        }

        // Center microphone circle with elastic syllable swell
        val micPressed = activeVoiceTarget == VoiceTarget.MIC
        keyPaint.color = if (ui.phase == VoicePhase.ERROR) {
            if (micPressed) palette.voiceErrorMicPressedBg else palette.voiceErrorMicBg
        } else {
            if (micPressed) palette.actionAccentPressedBg else palette.actionAccentBg
        }
        val maxBtnSwell = if (isTablet) 5.0f else 4.2f
        val activeMicRadius = if (isVoiceActive) {
            voiceMicRadius + (maxBtnSwell * voicePulseVisualizer.coreLevel) * d
        } else {
            voiceMicRadius
        }
        canvas.drawCircle(voiceMicCx, voiceMicCy, activeMicRadius, keyPaint)
        drawMicrophoneIcon(
            canvas = canvas,
            cx = voiceMicCx,
            cy = voiceMicCy,
            scale = if (isTablet) 2.0f else 1.75f,
            color = if (ui.phase == VoicePhase.ERROR) palette.textEnter else palette.voiceMicActiveIconColor,
        )

        // Bottom-left: Return to keyboard button
        keyPaint.color = if (activeVoiceTarget == VoiceTarget.CLOSE) {
            palette.toolbarSurfacePressedBg
        } else {
            palette.toolbarSurfaceBg
        }
        canvas.drawRoundRect(voiceCloseRect, radius, radius, keyPaint)
        drawKeyboardReturnIcon(
            canvas = canvas,
            cx = voiceCloseRect.centerX(),
            cy = voiceCloseRect.centerY(),
            color = palette.toolbarIconColor,
        )

        // Bottom-right: Backspace + Contextual Enter
        keyPaint.color = if (activeVoiceTarget == VoiceTarget.BACKSPACE) {
            palette.toolbarSurfacePressedBg
        } else {
            palette.toolbarSurfaceBg
        }
        canvas.drawRoundRect(voiceBackspaceRect, radius, radius, keyPaint)
        iconStrokePaint.color = palette.toolbarIconColor
        iconFillPaint.color = palette.toolbarIconColor
        val iconSc = currentMetrics().iconScale
        drawBackspaceIcon(canvas, voiceBackspaceRect.centerX(), voiceBackspaceRect.centerY(), iconSc)

        keyPaint.color = if (activeVoiceTarget == VoiceTarget.ENTER) {
            palette.voiceEnterPressedBg
        } else {
            palette.voiceEnterBg
        }
        canvas.drawRoundRect(voiceEnterRect, radius, radius, keyPaint)
        iconStrokePaint.color = palette.textEnter
        iconFillPaint.color = palette.textEnter
        drawEnterIcon(canvas, voiceEnterRect.centerX(), voiceEnterRect.centerY(), state.enterAction, iconSc)
    }

    private fun drawRadialVoiceLayer(
        canvas: Canvas,
        shader: RadialGradient,
        paint: Paint,
        radius: Float,
        alpha: Int,
    ) {
        shaderMatrix.setScale(radius, radius)
        shaderMatrix.postTranslate(voiceMicCx, voiceMicCy)
        shader.setLocalMatrix(shaderMatrix)
        paint.alpha = alpha
        canvas.drawCircle(voiceMicCx, voiceMicCy, radius, paint)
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

    private fun cancelPanelTransitionAnimatorOnly() {
        val prev = panelTransitionAnimator
        panelTransitionAnimator = null
        prev?.cancel()
    }

    private fun resetInactivePanelScrolls() {
        if (panelTransition.current != ImePanel.CLIPBOARD && panelTransition.outgoing != ImePanel.CLIPBOARD) {
            clipboardScrollY = 0f
        }
        if (panelTransition.current != ImePanel.TEMPLATES && panelTransition.outgoing != ImePanel.TEMPLATES) {
            templatesScrollY = 0f
        }
    }

    private fun notifyVoiceTransitionActiveIfChanged() {
        val active = panelTransition.isTransitioning && panelTransition.involvesVoice
        if (active != lastNotifiedVoiceTransitionActive) {
            lastNotifiedVoiceTransitionActive = active
            onVoiceTransitionActiveChanged?.invoke(active)
        }
    }

    private fun syncPanelTransition(animate: Boolean) {
        val target = state.activePanel
        val canAnimate = animate && isAttachedToWindow && ValueAnimator.areAnimatorsEnabled()
        if (target == panelTransition.current && canAnimate) {
            return
        }
        cancelPanelTransitionAnimatorOnly()
        val shouldAnimate = panelTransition.transitionTo(target, animate = canAnimate)
        resetInactivePanelScrolls()
        notifyVoiceTransitionActiveIfChanged()
        if (!shouldAnimate) {
            return
        }
        val startProgress = panelTransition.progress
        val durationMs = panelTransition.remainingDurationMs(Theme.PANEL_TRANSITION_DURATION_MS)
        val animator = ValueAnimator.ofFloat(startProgress, 1f).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                if (panelTransitionAnimator !== anim) return@addUpdateListener
                panelTransition.onProgress(anim.animatedValue as Float)
                if (!panelTransition.isTransitioning) {
                    resetInactivePanelScrolls()
                    notifyVoiceTransitionActiveIfChanged()
                }
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (panelTransitionAnimator !== animation) return
                    panelTransitionAnimator = null
                    panelTransition.onProgress(1f)
                    resetInactivePanelScrolls()
                    notifyVoiceTransitionActiveIfChanged()
                    invalidate()
                }
            })
        }
        panelTransitionAnimator = animator
        animator.start()
    }

    private fun syncVoiceAnimator() {
        val ui = state.voiceUiState
        val shouldAnimate = isAttachedToWindow &&
            ValueAnimator.areAnimatorsEnabled() &&
            ui.visible &&
            (ui.phase == VoicePhase.CONNECTING ||
                ui.phase == VoicePhase.LISTENING ||
                ui.phase == VoicePhase.FINISHING)
        if (shouldAnimate) {
            if (!pulseAnimator.isStarted) {
                lastPulseFrameMs = 0L
                pulseAnimator.start()
            }
        } else {
            if (pulseAnimator.isStarted) {
                pulseAnimator.cancel()
            }
            lastPulseFrameMs = 0L
            voicePulseVisualizer.reset()
        }
    }

    private fun syncToolbarExpandAnimation(animate: Boolean) {
        val collapsible = currentTopBarLayout?.isCollapsible == true
        if (!collapsible) {
            toolbarExpandAnimator?.cancel()
            toolbarExpandAnimator = null
            toolbarExpandTarget = false
            toolbarExpandProgress = 0f
            chevronRotateProgress = 0f
            return
        }
        val desired = state.toolbarExpanded
        val targetVal = if (desired) 1f else 0f
        if (!animate || !isAttachedToWindow) {
            toolbarExpandAnimator?.cancel()
            toolbarExpandAnimator = null
            toolbarExpandTarget = desired
            toolbarExpandProgress = targetVal
            chevronRotateProgress = targetVal
            return
        }
        if (desired == toolbarExpandTarget &&
            (toolbarExpandAnimator?.isRunning == true ||
                (toolbarExpandProgress == targetVal && chevronRotateProgress == targetVal))
        ) {
            return
        }
        toolbarExpandAnimator?.cancel()
        toolbarExpandTarget = desired
        val startSpatial = toolbarExpandProgress
        val startChevron = chevronRotateProgress
        if (abs(targetVal - startSpatial) < 0.005f && abs(targetVal - startChevron) < 0.005f) {
            toolbarExpandProgress = targetVal
            chevronRotateProgress = targetVal
            return
        }
        val durationMs = if (desired) Theme.TOP_BAR_EXPAND_DURATION_MS else Theme.TOP_BAR_COLLAPSE_DURATION_MS
        val spatialCurve = if (desired) toolbarExpandInterpolator else toolbarCollapseInterpolator
        val chevronCurve = if (desired) chevronExpandInterpolator else chevronCollapseInterpolator
        val chevronWindow = if (desired) 0.82f else 0.95f
        toolbarExpandAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val rawT = anim.animatedValue as Float
                val spatialT = spatialCurve.getInterpolation(rawT)
                val chevronT = chevronCurve.getInterpolation((rawT / chevronWindow).coerceIn(0f, 1f))
                toolbarExpandProgress = startSpatial + (targetVal - startSpatial) * spatialT
                chevronRotateProgress = startChevron + (targetVal - startChevron) * chevronT
                invalidate()
            }
            start()
        }
    }

    private fun cancelToolbarExpandAnimation() {
        toolbarExpandAnimator?.cancel()
        toolbarExpandAnimator = null
        val collapsible = currentTopBarLayout?.isCollapsible == true
        val desired = collapsible && state.toolbarExpanded
        toolbarExpandTarget = desired
        val snapped = if (desired) 1f else 0f
        toolbarExpandProgress = snapped
        chevronRotateProgress = snapped
    }

    private fun syncAiAnimator() {
        val shouldAnimate = isAttachedToWindow &&
            !state.voiceUiState.visible &&
            !state.clipboardPanelVisible &&
            !state.templatesPanelVisible &&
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
        removeCallbacks(aiLongPressRunnable)
        removeCallbacks(backspaceRepeatRunnable)
    }

    private fun resolveKeyBackground(style: KeyStyle, pressed: Boolean): Int = when (style) {
        KeyStyle.CHARACTER -> if (pressed) palette.keyCharPressedBg else palette.keyCharBg
        KeyStyle.DIGIT -> if (pressed) palette.keyDigitPressedBg else palette.keyDigitBg
        KeyStyle.PUNCTUATION -> if (pressed) palette.keyPunctPressedBg else palette.keyPunctBg
        KeyStyle.SPACE -> if (pressed) palette.keySpacePressedBg else palette.keySpaceBg
        KeyStyle.MODIFIER -> if (pressed) palette.keyModPressedBg else palette.keyModBg
        KeyStyle.ENTER -> if (pressed) palette.keyEnterPressedBg else palette.keyEnterBg
    }

    private fun resolveKeyContentColor(style: KeyStyle): Int = when (style) {
        KeyStyle.CHARACTER -> palette.textPrimary
        KeyStyle.DIGIT -> palette.textDigit
        KeyStyle.PUNCTUATION -> palette.textPunct
        KeyStyle.SPACE -> palette.textSpace
        KeyStyle.MODIFIER -> palette.textMod
        KeyStyle.ENTER -> palette.textEnter
    }

    private fun drawKeyIcon(canvas: Canvas, icon: KeyIcon, rect: RectBox, scale: Float) {
        val cx = rect.centerX
        val cy = rect.centerY
        when (icon) {
            KeyIcon.SHIFT -> drawShiftIcon(canvas, cx, cy, state.shiftState, scale)
            KeyIcon.BACKSPACE -> drawBackspaceIcon(canvas, cx, cy, scale)
            KeyIcon.GLOBE -> drawGlobeIcon(canvas, cx, cy, scale)
            KeyIcon.ENTER -> drawEnterIcon(canvas, cx, cy, state.enterAction, scale)
            KeyIcon.SPACE_SYMBOL -> drawSpaceSymbolIcon(canvas, cx, cy, scale)
            KeyIcon.NUMPAD_1234 -> drawNumpad1234Icon(canvas, cx, cy, scale)
            KeyIcon.NONE -> Unit
        }
    }

    private fun drawChevronIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        color: Int,
    ) {
        val s = density
        iconStrokePaint.color = color
        iconStrokePaint.strokeWidth = 2.15f * s
        val halfH = 6.2f * s
        val dx = 3.1f * s
        iconPath.reset()
        iconPath.moveTo(cx + dx, cy - halfH)
        iconPath.lineTo(cx - dx, cy)
        iconPath.lineTo(cx + dx, cy + halfH)
        canvas.drawPath(iconPath, iconStrokePaint)
    }

    private fun drawSettingsGearIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        scale: Float,
        color: Int,
        alpha: Int = 255,
    ) {
        val s = density * scale
        iconStrokePaint.color = color
        if (alpha < 255) iconStrokePaint.alpha = alpha
        iconStrokePaint.strokeWidth = (1.65f * s).coerceAtLeast(1.05f * density)

        val teeth = 8
        val step = (Math.PI * 2.0 / teeth).toFloat()
        val rInner = 7.0f * s
        val rOuter = 9.4f * s

        iconPath.reset()
        for (i in 0 until teeth) {
            val base = i * step
            val x0 = cx + rInner * cos(base)
            val y0 = cy + rInner * sin(base)
            if (i == 0) iconPath.moveTo(x0, y0) else iconPath.lineTo(x0, y0)
            iconPath.lineTo(cx + rOuter * cos(base + step * 0.17f), cy + rOuter * sin(base + step * 0.17f))
            iconPath.lineTo(cx + rOuter * cos(base + step * 0.50f), cy + rOuter * sin(base + step * 0.50f))
            iconPath.lineTo(cx + rInner * cos(base + step * 0.67f), cy + rInner * sin(base + step * 0.67f))
        }
        iconPath.close()
        canvas.drawPath(iconPath, iconStrokePaint)
        canvas.drawCircle(cx, cy, 3.1f * s, iconStrokePaint)
    }

    private fun drawAddDictionaryIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        scale: Float,
        color: Int = palette.toolbarIconColor,
        alpha: Int = 255,
    ) {
        val s = density * scale
        iconStrokePaint.color = color
        iconStrokePaint.alpha = alpha
        iconStrokePaint.strokeWidth = 1.65f * s

        val top = cy - 5.8f * s
        val bot = cy + 5.6f * s
        val left = cx - 8.2f * s
        val spineX = cx - 0.6f * s
        val right = cx + 7.0f * s

        // Left page (full spread)
        iconPath.reset()
        iconPath.moveTo(spineX, top + 1.3f * s)
        iconPath.quadTo(cx - 4.2f * s, top - 0.5f * s, left, top + 0.7f * s)
        iconPath.lineTo(left, bot - 0.4f * s)
        iconPath.quadTo(cx - 4.2f * s, bot - 1.6f * s, spineX, bot + 0.3f * s)
        canvas.drawPath(iconPath, iconStrokePaint)

        // Center spine
        canvas.drawLine(spineX, top + 1.3f * s, spineX, bot + 0.3f * s, iconStrokePaint)

        // Right page (stops cleanly above the bottom-right '+' pocket)
        iconPath.reset()
        iconPath.moveTo(spineX, top + 1.3f * s)
        iconPath.quadTo(cx + 3.0f * s, top - 0.5f * s, right, top + 0.7f * s)
        iconPath.lineTo(right, cy + 0.1f * s)
        canvas.drawPath(iconPath, iconStrokePaint)

        // Bottom-right '+' badge
        val px = cx + 5.0f * s
        val py = cy + 4.7f * s
        val pr = 3.25f * s
        iconStrokePaint.strokeWidth = 1.85f * s
        canvas.drawLine(px - pr, py, px + pr, py, iconStrokePaint)
        canvas.drawLine(px, py - pr, px, py + pr, iconStrokePaint)
    }

    private fun drawAiSparklesIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        scale: Float,
        color: Int,
        alpha: Int = 255,
    ) {
        val s = density * scale
        iconFillPaint.color = color
        if (alpha < 255) iconFillPaint.alpha = alpha
        drawFourPointStar(canvas, cx - 2.0f * s, cy + 1.2f * s, 7.4f * s, 2.0f * s)
        drawFourPointStar(canvas, cx + 6.0f * s, cy - 5.6f * s, 3.5f * s, 0.95f * s)
        canvas.drawCircle(cx + 5.6f * s, cy + 5.6f * s, 1.05f * s, iconFillPaint)
    }

    private fun drawFourPointStar(canvas: Canvas, cx: Float, cy: Float, outerR: Float, innerR: Float) {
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
        alpha: Int = 255,
    ) {
        val s = density
        iconStrokePaint.color = color
        iconStrokePaint.alpha = alpha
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
        alpha: Int = 255,
    ) {
        val s = density * scale
        iconStrokePaint.color = color
        iconStrokePaint.alpha = alpha
        iconStrokePaint.strokeWidth = 1.65f * s

        val left = cx - 7.2f * s
        val right = cx + 5.0f * s
        val top = cy - 6.3f * s
        val bottom = cy + 7.7f * s
        val corner = 1.7f * s
        val tabLeft = cx - 4.1f * s
        val tabRight = cx + 1.9f * s

        iconPath.reset()
        iconPath.moveTo(tabLeft, top)
        iconPath.lineTo(left + corner, top)
        iconPath.quadTo(left, top, left, top + corner)
        iconPath.lineTo(left, bottom - corner)
        iconPath.quadTo(left, bottom, left + corner, bottom)
        iconPath.lineTo(cx - 1.6f * s, bottom)
        canvas.drawPath(iconPath, iconStrokePaint)

        iconPath.reset()
        iconPath.moveTo(tabRight, top)
        iconPath.lineTo(right - corner, top)
        iconPath.quadTo(right, top, right, top + corner)
        iconPath.lineTo(right, cy - 1.5f * s)
        canvas.drawPath(iconPath, iconStrokePaint)

        drawRectF.set(tabLeft, cy - 8.1f * s, tabRight, cy - 4.8f * s)
        canvas.drawRoundRect(drawRectF, 1.2f * s, 1.2f * s, iconStrokePaint)

        val clockCx = cx + 3.9f * s
        val clockCy = cy + 4.2f * s
        canvas.drawCircle(clockCx, clockCy, 4.25f * s, iconStrokePaint)

        iconPath.reset()
        iconPath.moveTo(clockCx, clockCy - 2.15f * s)
        iconPath.lineTo(clockCx, clockCy + 0.1f * s)
        iconPath.lineTo(clockCx + 1.65f * s, clockCy + 1.05f * s)
        canvas.drawPath(iconPath, iconStrokePaint)
    }

    private fun drawTemplatesIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        scale: Float,
        color: Int,
        alpha: Int = 255,
    ) {
        val s = density * scale
        iconStrokePaint.color = color
        iconStrokePaint.alpha = alpha
        iconStrokePaint.strokeWidth = 1.65f * s

        val left = cx - 5.8f * s
        val right = cx + 5.8f * s
        val top = cy - 7.4f * s
        val bottom = cy + 7.6f * s
        val corner = 2.0f * s
        val notchY = cy + 3.4f * s

        iconPath.reset()
        iconPath.moveTo(left + corner, top)
        iconPath.lineTo(right - corner, top)
        iconPath.quadTo(right, top, right, top + corner)
        iconPath.lineTo(right, bottom)
        iconPath.lineTo(cx, notchY)
        iconPath.lineTo(left, bottom)
        iconPath.lineTo(left, top + corner)
        iconPath.quadTo(left, top, left + corner, top)
        iconPath.close()
        canvas.drawPath(iconPath, iconStrokePaint)

        iconStrokePaint.strokeWidth = 1.45f * s
        canvas.drawLine(cx - 2.9f * s, cy - 3.3f * s, cx + 2.9f * s, cy - 3.3f * s, iconStrokePaint)
        canvas.drawLine(cx - 2.9f * s, cy - 0.5f * s, cx + 1.1f * s, cy - 0.5f * s, iconStrokePaint)
    }

    private fun drawPasteIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        scale: Float,
        color: Int,
        alpha: Int = 255,
    ) {
        drawPasteGlyph(
            canvas = canvas,
            cx = cx,
            cy = cy,
            density = density,
            scale = scale,
            color = color,
            alpha = alpha,
            strokePaint = iconStrokePaint,
            path = iconPath,
            rectF = drawRectF,
        )
    }

    private fun drawCopyIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        scale: Float,
        color: Int,
        alpha: Int = 255,
    ) {
        val s = density * scale
        iconStrokePaint.color = color
        iconStrokePaint.alpha = alpha
        iconStrokePaint.strokeWidth = 1.55f * s

        val r = 1.7f * s
        // Front page (bottom-right)
        drawRectF.set(cx - 2.3f * s, cy - 3.0f * s, cx + 5.7f * s, cy + 6.4f * s)
        canvas.drawRoundRect(drawRectF, r, r, iconStrokePaint)

        // Back page L-outline (top-left) so strokes don't clutter the interior
        iconPath.reset()
        iconPath.moveTo(cx - 2.5f * s, cy + 3.2f * s)
        iconPath.lineTo(cx - 4.1f * s, cy + 3.2f * s)
        iconPath.quadTo(cx - 5.7f * s, cy + 3.2f * s, cx - 5.7f * s, cy + 1.6f * s)
        iconPath.lineTo(cx - 5.7f * s, cy - 4.8f * s)
        iconPath.quadTo(cx - 5.7f * s, cy - 6.4f * s, cx - 4.1f * s, cy - 6.4f * s)
        iconPath.lineTo(cx + 1.5f * s, cy - 6.4f * s)
        iconPath.quadTo(cx + 3.0f * s, cy - 6.4f * s, cx + 3.0f * s, cy - 4.9f * s)
        canvas.drawPath(iconPath, iconStrokePaint)
    }

    private fun drawCutIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        scale: Float,
        color: Int,
        alpha: Int = 255,
    ) {
        val s = density * scale
        iconStrokePaint.color = color
        iconStrokePaint.alpha = alpha
        iconStrokePaint.strokeWidth = 1.55f * s

        val handleR = 2.4f * s
        val h1Cx = cx - 3.6f * s
        val h1Cy = cy - 3.6f * s
        val h2Cx = cx - 3.6f * s
        val h2Cy = cy + 3.6f * s
        canvas.drawCircle(h1Cx, h1Cy, handleR, iconStrokePaint)
        canvas.drawCircle(h2Cx, h2Cy, handleR, iconStrokePaint)

        // Crossing scissor blades
        canvas.drawLine(h1Cx + 1.9f * s, h1Cy + 1.5f * s, cx + 5.7f * s, cy + 4.4f * s, iconStrokePaint)
        canvas.drawLine(h2Cx + 1.9f * s, h2Cy - 1.5f * s, cx + 5.7f * s, cy - 4.4f * s, iconStrokePaint)
    }

    private fun drawMicrophoneIcon(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        scale: Float,
        color: Int,
        alpha: Int = 255,
    ) {
        val s = density * scale
        iconFillPaint.color = color
        iconFillPaint.alpha = alpha
        iconStrokePaint.color = color
        iconStrokePaint.alpha = alpha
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
        for (dx in KEYBOARD_RETURN_DOT_COLS) {
            canvas.drawCircle(cx + dx * s, cy - 3.0f * s, dotR, iconFillPaint)
            canvas.drawCircle(cx + dx * s, cy + 0.3f * s, dotR, iconFillPaint)
        }
        canvas.drawLine(cx - 5.2f * s, cy + 3.9f * s, cx + 5.2f * s, cy + 3.9f * s, iconStrokePaint)
    }

    private fun drawShiftIcon(canvas: Canvas, cx: Float, cy: Float, shift: ShiftState, scale: Float = 1f) {
        val s = density * scale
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

    private fun drawBackspaceIcon(canvas: Canvas, cx: Float, cy: Float, scale: Float = 1f) {
        val s = density * scale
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

    private fun drawGlobeIcon(canvas: Canvas, cx: Float, cy: Float, scale: Float = 1f) {
        val s = density * scale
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

    private fun drawEnterIcon(canvas: Canvas, cx: Float, cy: Float, action: EnterAction, scale: Float = 1f) {
        val s = density * scale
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

    private fun drawSpaceSymbolIcon(canvas: Canvas, cx: Float, cy: Float, scale: Float = 1f) {
        val s = density * scale
        iconStrokePaint.strokeWidth = 2.2f * s
        iconPath.reset()
        iconPath.moveTo(cx - 9.0f * s, cy - 1.8f * s)
        iconPath.lineTo(cx - 9.0f * s, cy + 3.4f * s)
        iconPath.lineTo(cx + 9.0f * s, cy + 3.4f * s)
        iconPath.lineTo(cx + 9.0f * s, cy - 1.8f * s)
        canvas.drawPath(iconPath, iconStrokePaint)
    }

    private fun drawNumpad1234Icon(canvas: Canvas, cx: Float, cy: Float, scale: Float = 1f) {
        val s = density * scale
        labelPaint.textSize = 15.0f * s
        labelPaint.getFontMetrics(fm)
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
        private val EMPTY_FLOAT_ARRAY = FloatArray(0)
        private val KEYBOARD_RETURN_DOT_COLS = floatArrayOf(-6.6f, -2.2f, 2.2f, 6.6f)

        internal fun drawPasteGlyph(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            density: Float,
            scale: Float,
            color: Int,
            alpha: Int = 255,
            strokePaint: Paint,
            path: Path,
            rectF: RectF,
        ) {
            val s = density * scale
            strokePaint.color = color
            if (alpha < 255) strokePaint.alpha = alpha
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
        }

        private const val PANEL_TRANSITION_SHIFT_DP: Float = 8f

        private val AI_TRANSLATE_POPUP_SPEC = PopupSpec(
            rows = listOf(AiTranslateTarget.entries.map { it.label }),
            defaultRow = 0,
            defaultCol = 0,
        )
    }
}
