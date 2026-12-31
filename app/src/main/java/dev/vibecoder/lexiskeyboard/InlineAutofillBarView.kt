package dev.vibecoder.lexiskeyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.TextPaint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.inline.InlineContentView
import androidx.annotation.RequiresApi
import androidx.core.view.isVisible
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor")
class ImeRootView(
    context: Context,
    private val state: KeyboardState,
    val keyboardView: KeyboardView,
    val inlineBarView: InlineAutofillBarView?,
) : FrameLayout(context) {

    init {
        addView(
            keyboardView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
        if (inlineBarView != null) {
            addView(
                inlineBarView,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = MeasureSpec.getSize(widthMeasureSpec)
        val density = resources.displayMetrics.density
        val metrics = Theme.resolveMetrics(context, state.heightPreset)
        val desiredHeight = resolveSize(
            (metrics.totalHeightDp * density).roundToInt(),
            heightMeasureSpec,
        )

        keyboardView.measure(
            MeasureSpec.makeMeasureSpec(desiredWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(desiredHeight, MeasureSpec.EXACTLY),
        )

        val bar = inlineBarView
        if (bar != null && bar.visibility != View.GONE) {
            val strip = LayoutEngine.computeTopBarAutofillStrip(desiredWidth.toFloat(), density, metrics)
            val stripW = (strip.right.roundToInt() - strip.left.roundToInt()).coerceAtLeast(0)
            val stripH = (strip.bottom.roundToInt() - strip.top.roundToInt()).coerceAtLeast(0)
            bar.measure(
                MeasureSpec.makeMeasureSpec(stripW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(stripH, MeasureSpec.EXACTLY),
            )
        }

        setMeasuredDimension(desiredWidth, desiredHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        keyboardView.layout(0, 0, w, h)

        val bar = inlineBarView
        if (bar != null && bar.visibility != View.GONE) {
            val density = resources.displayMetrics.density
            val metrics = Theme.resolveMetrics(context, state.heightPreset)
            val strip = LayoutEngine.computeTopBarAutofillStrip(w.toFloat(), density, metrics)
            bar.layout(
                strip.left.roundToInt(),
                strip.top.roundToInt(),
                strip.right.roundToInt(),
                strip.bottom.roundToInt(),
            )
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        requestLayout()
        inlineBarView?.requestLayout()
    }
}

@RequiresApi(Build.VERSION_CODES.R)
data class InflatedInlineChip(
    val view: InlineContentView,
    val isPinned: Boolean,
)

@RequiresApi(Build.VERSION_CODES.R)
@SuppressLint("ViewConstructor")
class InlineAutofillBarView(
    context: Context,
    private val state: KeyboardState,
    private val clipboardController: ClipboardController,
    private val inlineAutofillController: InlineAutofillController,
    private val onQuickPasteTapped: () -> Unit,
    private val onChipTapHaptic: () -> Unit = {},
) : LinearLayout(context) {

    private val density: Float
        get() = resources.displayMetrics.density

    private val scrollRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
    }

    private val scrollView = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        isFillViewport = true
        clipToPadding = true
        addView(
            scrollRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        setOnScrollChangeListener { _, _, _, _, _ ->
            updateInlineClipBounds()
        }
    }

    private val pinnedRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
    }

    private val pasteChipView = QuickPasteChipView(
        context = context,
        state = state,
        labelProvider = { state.language.pasteLabel },
        onTap = onQuickPasteTapped,
        onTapHaptic = onChipTapHaptic,
    )

    private val scrollableInlineViews = ArrayList<InlineContentView>(InlineAutofillController.MAX_SUGGESTION_COUNT)
    private val pinnedInlineViews = ArrayList<InlineContentView>(2)
    private val tempClipRect = Rect()
    private var popupShowing: Boolean = false

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE

        addView(
            scrollView,
            LayoutParams(0, LayoutParams.MATCH_PARENT, 1f),
        )
        addView(
            pinnedRow,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT),
        )
    }

    fun setSuggestions(chips: List<InflatedInlineChip>, isPopupCurrentlyShowing: Boolean) {
        popupShowing = isPopupCurrentlyShowing
        detachAllInlineViews()
        if (chips.isEmpty()) {
            syncVisibilityAndPaste()
            return
        }

        val d = density
        val metrics = Theme.resolveMetrics(context, state.heightPreset)
        val pillHeightPx = (metrics.topBarPillHeightDp * d).roundToInt()
        val gapPx = (CHIP_GAP_DP * d).roundToInt()

        val unpinned = chips.filterNot { it.isPinned }
        val pinned = chips.filter { it.isPinned }
        val dockPinned = InlineAutofillController.shouldDockPinnedSeparately(
            unpinnedCount = unpinned.size,
            pinnedCount = pinned.size,
        )

        val rowItems = if (dockPinned) unpinned else chips
        for ((index, chip) in rowItems.withIndex()) {
            addInlineChip(chip.view, scrollRow, scrollableInlineViews, pillHeightPx, if (index > 0) gapPx else 0)
        }

        val pasteLp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            if (rowItems.isNotEmpty()) marginStart = gapPx
        }
        scrollRow.addView(pasteChipView, pasteLp)

        if (dockPinned) {
            for (chip in pinned) {
                addInlineChip(chip.view, pinnedRow, pinnedInlineViews, pillHeightPx, gapPx)
            }
            pinnedRow.visibility = View.VISIBLE
        } else {
            pinnedRow.visibility = View.GONE
        }

        scrollView.scrollTo(0, 0)
        syncVisibilityAndPaste()
        post { updateInlineClipBounds() }
    }

    fun clearSuggestions() {
        detachAllInlineViews()
        syncVisibilityAndPaste()
    }

    private var voiceTransitionActive: Boolean = false

    fun setPopupShowing(showing: Boolean) {
        if (popupShowing == showing) return
        popupShowing = showing
        updateInlineClipBounds()
    }

    fun setVoiceTransitionActive(active: Boolean) {
        if (voiceTransitionActive == active) return
        voiceTransitionActive = active
        syncVisibilityAndPaste()
    }

    fun syncVisibilityAndPaste() {
        val shouldShow = inlineAutofillController.isStripVisible(
            voicePanelVisible = state.voiceUiState.visible || voiceTransitionActive,
            clipboardPanelVisible = state.clipboardPanelVisible,
            templatesPanelVisible = state.templatesPanelVisible,
            wordSuggestionsVisible = state.isShowingWordSuggestions(inlineAutofillController.hasSuggestions),
            selectionActionsVisible = state.isSelectionActionsVisible,
            toolbarExpanded = state.toolbarExpanded,
        ) && (scrollableInlineViews.isNotEmpty() || pinnedInlineViews.isNotEmpty())

        if (!shouldShow) {
            clearAllZOrder()
            if (visibility != View.GONE) {
                visibility = View.GONE
                (parent as? View)?.requestLayout()
            }
            return
        }

        val pasteVisible = clipboardController.isQuickPasteVisible()
        val desiredPasteVis = if (pasteVisible) View.VISIBLE else View.GONE
        if (pasteChipView.visibility != desiredPasteVis) {
            pasteChipView.visibility = desiredPasteVis
        }
        pasteChipView.refreshLabel()

        if (visibility != View.VISIBLE) {
            visibility = View.VISIBLE
        }
        (parent as? View)?.requestLayout()
        requestLayout()
        updateInlineClipBounds()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        updateInlineClipBounds()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        val gapPx = (CHIP_GAP_DP * density).roundToInt()
        for (i in 1 until scrollRow.childCount) {
            (scrollRow.getChildAt(i).layoutParams as? LayoutParams)?.marginStart = gapPx
        }
        for (i in 0 until pinnedRow.childCount) {
            (pinnedRow.getChildAt(i).layoutParams as? LayoutParams)?.marginStart = gapPx
        }
        pasteChipView.requestLayout()
        requestLayout()
    }

    override fun onDetachedFromWindow() {
        clearAllZOrder()
        super.onDetachedFromWindow()
    }

    private fun addInlineChip(
        view: InlineContentView,
        container: LinearLayout,
        targetList: MutableList<InlineContentView>,
        pillHeightPx: Int,
        marginStartPx: Int,
    ) {
        view.setZOrderedOnTop(!popupShowing)
        val origLp = view.layoutParams
        val chipW = origLp?.width?.takeIf { it > 0 } ?: LayoutParams.WRAP_CONTENT
        val chipH = origLp?.height?.takeIf { it > 0 } ?: pillHeightPx
        val lp = LayoutParams(chipW, chipH).apply {
            if (marginStartPx > 0) marginStart = marginStartPx
        }
        container.addView(view, lp)
        targetList.add(view)
    }

    private fun clearAllZOrder() {
        for (v in scrollableInlineViews) v.setZOrderedOnTop(false)
        for (v in pinnedInlineViews) v.setZOrderedOnTop(false)
    }

    private fun detachAllInlineViews() {
        clearAllZOrder()
        scrollableInlineViews.clear()
        pinnedInlineViews.clear()
        scrollRow.removeAllViews()
        pinnedRow.removeAllViews()
        pinnedRow.visibility = View.GONE
    }

    private fun updateInlineClipBounds() {
        val active = isVisible
        val zOnTop = active && !popupShowing

        for (view in scrollableInlineViews) {
            view.setZOrderedOnTop(zOnTop)
            if (!active) continue
            val slice = InlineAutofillController.computeHorizontalClip(
                childLeftPx = view.left,
                childWidthPx = view.width,
                scrollXPx = scrollView.scrollX,
                viewportWidthPx = scrollView.width,
            )
            if (slice.visible) {
                if (view.visibility != View.VISIBLE) {
                    view.visibility = View.VISIBLE
                }
                tempClipRect.set(slice.clipLeftPx, 0, slice.clipRightPx, view.height)
                view.clipBounds = tempClipRect
            } else {
                view.clipBounds = EMPTY_RECT
                if (view.visibility != View.INVISIBLE) {
                    view.visibility = View.INVISIBLE
                }
            }
        }

        for (view in pinnedInlineViews) {
            view.setZOrderedOnTop(zOnTop)
            if (!active) continue
            if (view.visibility != View.VISIBLE) {
                view.visibility = View.VISIBLE
            }
            if (view.width > 0 && view.height > 0) {
                tempClipRect.set(0, 0, view.width, view.height)
                view.clipBounds = tempClipRect
            } else {
                view.clipBounds = EMPTY_RECT
            }
        }
    }

    fun onThemeChanged() {
        pasteChipView.invalidate()
    }

    @SuppressLint("ViewConstructor")
    private class QuickPasteChipView(
        context: Context,
        private val state: KeyboardState,
        private val labelProvider: () -> String,
        onTap: () -> Unit,
        private val onTapHaptic: () -> Unit,
    ) : View(context) {

        private val density: Float
            get() = resources.displayMetrics.density

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Theme.POPUP_SELECTED_BG
        }
        private val iconStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Theme.TEXT_SPACE
            textAlign = Paint.Align.LEFT
            typeface = Typeface.SANS_SERIF
        }
        private val drawRectF = RectF()
        private val iconPath = Path()
        private val fm = Paint.FontMetrics()
        private var cachedLabel: String = ""
        private var cachedTextSizePx: Float = 0f

        init {
            isClickable = true
            isFocusable = false
            isHapticFeedbackEnabled = true
            setOnClickListener { onTap() }
            refreshLabel()
        }

        fun refreshLabel() {
            val next = labelProvider()
            contentDescription = next
            if (next != cachedLabel) {
                cachedLabel = next
                requestLayout()
                invalidate()
            }
        }

        override fun dispatchSetPressed(pressed: Boolean) {
            super.dispatchSetPressed(pressed)
            invalidate()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                onTapHaptic()
            }
            return super.onTouchEvent(event)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val d = density
            val metrics = Theme.resolveMetrics(context, state.heightPreset)
            val label = labelProvider()
            cachedLabel = label
            cachedTextSizePx = metrics.textTopBarChipDp * d
            textPaint.textSize = cachedTextSizePx
            val textW = textPaint.measureText(label)
            val hPad = 12.5f * d
            val iconSpan = 13.5f * d
            val iconGap = 5.5f * d
            val w = (hPad * 2f + iconSpan + iconGap + textW).roundToInt()
            val h = (metrics.topBarPillHeightDp * d).roundToInt()
            setMeasuredDimension(
                resolveSize(w, widthMeasureSpec),
                resolveSize(h, heightMeasureSpec),
            )
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val d = density
            val palette = Theme.resolvePalette(state.themePreset)
            val halfStroke = 0.5f * d
            val pillRadius = (h - d) * 0.5f

            drawRectF.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke)
            fillPaint.color = if (isPressed) palette.accentPillPressedBg else palette.accentPillBg
            canvas.drawRoundRect(drawRectF, pillRadius, pillRadius, fillPaint)

            borderPaint.color = palette.accentPillBorder
            borderPaint.strokeWidth = 1f * d
            canvas.drawRoundRect(drawRectF, pillRadius, pillRadius, borderPaint)

            val cy = h * 0.5f
            val iconCx = 12.5f * d + 6.5f * d
            KeyboardView.drawPasteGlyph(
                canvas = canvas,
                cx = iconCx,
                cy = cy,
                density = d,
                scale = 0.90f,
                color = palette.accentPillText,
                strokePaint = iconStrokePaint,
                path = iconPath,
                rectF = drawRectF,
            )

            textPaint.color = palette.accentPillText
            textPaint.textSize = if (cachedTextSizePx > 0f) {
                cachedTextSizePx
            } else {
                Theme.resolveMetrics(context, state.heightPreset).textTopBarChipDp * d
            }
            textPaint.getFontMetrics(fm)
            val baseline = cy - (fm.ascent + fm.descent) * 0.5f
            val textX = 12.5f * d + 13.5f * d + 5.5f * d
            canvas.drawText(cachedLabel, textX, baseline, textPaint)
        }
    }

    companion object {
        private const val CHIP_GAP_DP: Float = 6.0f
        private val EMPTY_RECT: Rect = Rect(0, 0, 0, 0)
    }
}
