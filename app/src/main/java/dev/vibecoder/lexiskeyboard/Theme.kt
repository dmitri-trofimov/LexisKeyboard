package dev.vibecoder.lexiskeyboard

import android.content.Context
import kotlin.math.min
import kotlin.math.roundToInt

data class KeyboardMetrics(
    val isTablet: Boolean,
    val isLandscape: Boolean,
    val preset: KeyboardHeightPreset,
    val topBarHeightDp: Float,
    val topBarPillHeightDp: Float,
    val topBarVisualTopDp: Float,
    val topBarVisualCenterYDp: Float,
    val topBarCapsuleToolWidthDp: Float,
    val topBarCapsuleToggleWidthDp: Float,
    val topBarEdgeMarginDp: Float,
    val topBarCompactPasteWidthDp: Float,
    val paddingTopDp: Float,
    val paddingBottomDp: Float,
    val rowHeightDp: Float,
    val bottomRowHeightDp: Float,
    val rowGapDp: Float,
    val keyCornerRadiusDp: Float,
    val sideMarginDp: Float,
    val keyGapDefaultDp: Float,
    val keyGapTightDp: Float,
    val keyGapWideDp: Float,
    val ruRow4KeyGapDp: Float,
    val enRow4ExtraSideGapDp: Float,
    val textLetterLowerDp: Float,
    val textLetterUpperDp: Float,
    val textDigitDp: Float,
    val textNumpadDigitDp: Float,
    val textModDp: Float,
    val textSpaceDp: Float,
    val textSuggestionDp: Float,
    val textSuggestionMinDp: Float,
    val textTopBarChipDp: Float,
    val textClipboardItemDp: Float,
    val textHintDp: Float,
    val textHintPunctDp: Float,
    val hintRightInsetDp: Float,
    val hintBaselineDefaultDp: Float,
    val hintBaselineQuotesDp: Float,
    val hintBaselineUnderscoreDp: Float,
    val iconScale: Float,
) {
    val keypadHeightDp: Float
        get() = paddingTopDp + 4f * rowHeightDp + 4f * rowGapDp + bottomRowHeightDp + paddingBottomDp

    val totalHeightDp: Float
        get() = topBarHeightDp + keypadHeightDp

    /**
     * Scales English Row 3 (`A–L`) side inset proportionally to total keyboard width so all 9 keys
     * stagger cleanly by half a key pitch on phones, foldables, and tablets alike while keeping
     * exact `22.48 dp` on the `411.43 dp` phone reference width.
     */
    fun enRow3InsetDp(totalWidthDp: Float): Float {
        if (totalWidthDp <= 0f) return Theme.EN_ROW3_INSET_DP
        return (totalWidthDp * Theme.EN_ROW3_INSET_WIDTH_RATIO).coerceAtLeast(sideMarginDp)
    }
}

data class KeyboardPalette(
    val bgColor: Int,
    val keyCharBg: Int,
    val keyCharPressedBg: Int,
    val keyDigitBg: Int,
    val keyDigitPressedBg: Int,
    val keyPunctBg: Int,
    val keyPunctPressedBg: Int,
    val keySpaceBg: Int,
    val keySpacePressedBg: Int,
    val keyModBg: Int,
    val keyModPressedBg: Int,
    val keyEnterBg: Int,
    val keyEnterPressedBg: Int,
    val textPrimary: Int,
    val textDigit: Int,
    val textPunct: Int,
    val textSpace: Int,
    val textMod: Int,
    val textEnter: Int,
    val textHint: Int,
    val toolbarSurfaceBg: Int,
    val toolbarSurfacePressedBg: Int,
    val toolbarToolHoverBg: Int,
    val toolbarBorderColor: Int,
    val toolbarIconColor: Int,
    val suggestionFlankText: Int,
    val suggestionLiteralText: Int,
    val suggestionDivider: Int,
    val accentPillBg: Int,
    val accentPillPressedBg: Int,
    val accentPillBorder: Int,
    val accentPillText: Int,
    val trackpadBg: Int,
    val activeCapsuleBg: Int,
    val activeCapsulePressedBg: Int,
    val activeCapsuleIconColor: Int,
    val panelCardBg: Int,
    val panelCardPressedBg: Int,
    val panelCardSecondaryText: Int,
    val panelCardDeletePressedBg: Int,
    val panelScrollThumb: Int,
    val templateTitleText: Int,
    val popupBg: Int,
    val popupSelectedBg: Int,
    val popupBorder: Int,
    val actionAccentBg: Int,
    val actionAccentPressedBg: Int,
    val voiceMicActiveIconColor: Int,
    val voiceEnterBg: Int,
    val voiceEnterPressedBg: Int,
    val voiceErrorMicBg: Int,
    val voiceErrorMicPressedBg: Int,
    val voiceGlowCenter: Int,
    val voiceGlowMid: Int,
    val voiceGlowEdge: Int,
    val voiceWaveCrest: Int,
    val voiceHaloOuter: Int,
    val voiceHaloInner: Int,
    val voiceErrorText: Int,
)

object Theme {
    // Fixed dark "Sapphire Bar" palette with distinct tonal & chromatic roles per key category
    const val BG_COLOR: Int = 0xFF121212.toInt()
    const val KEY_CHAR_BG: Int = 0xFF323439.toInt()
    const val KEY_CHAR_PRESSED_BG: Int = 0xFF26282C.toInt()
    const val KEY_DIGIT_BG: Int = 0xFF25272B.toInt()
    const val KEY_DIGIT_PRESSED_BG: Int = 0xFF1C1E21.toInt()
    const val KEY_PUNCT_BG: Int = 0xFF272A30.toInt()
    const val KEY_PUNCT_PRESSED_BG: Int = 0xFF1D2025.toInt()
    const val KEY_SPACE_BG: Int = 0xFF1F2E4D.toInt()
    const val KEY_SPACE_PRESSED_BG: Int = 0xFF17233B.toInt()
    const val KEY_MOD_BG: Int = 0xFF1D2026.toInt()
    const val KEY_MOD_PRESSED_BG: Int = 0xFF15181D.toInt()
    const val KEY_ENTER_BG: Int = 0xFF4169E1.toInt()
    const val KEY_ENTER_PRESSED_BG: Int = 0xFF3154C2.toInt()
    const val TEXT_PRIMARY: Int = 0xFFF0F2F6.toInt()
    const val TEXT_DIGIT: Int = 0xFFBEC4D0.toInt()
    const val TEXT_PUNCT: Int = 0xFFD5DAE4.toInt()
    const val TEXT_SPACE: Int = 0xFFB0C7F5.toInt()
    const val TEXT_MOD: Int = 0xFF9EB2D6.toInt()
    const val TEXT_ENTER: Int = 0xFFFFFFFF.toInt()
    const val TEXT_HINT: Int = 0xFF959CAB.toInt()
    const val POPUP_BG: Int = 0xFF323439.toInt()
    const val POPUP_SELECTED_BG: Int = 0xFF2A3F6B.toInt()
    const val POPUP_BORDER: Int = 0xFF1D2026.toInt()
    const val SUGGESTION_DIVIDER: Int = 0xFF25272B.toInt()
    const val VOICE_HALO_OUTER: Int = 0x264169E1
    const val VOICE_HALO_INNER: Int = 0x4D4169E1
    const val VOICE_ERROR_TEXT: Int = 0xFFFF8A80.toInt()

    val SAPPHIRE_PALETTE: KeyboardPalette = KeyboardPalette(
        bgColor = BG_COLOR,
        keyCharBg = KEY_CHAR_BG,
        keyCharPressedBg = KEY_CHAR_PRESSED_BG,
        keyDigitBg = KEY_DIGIT_BG,
        keyDigitPressedBg = KEY_DIGIT_PRESSED_BG,
        keyPunctBg = KEY_PUNCT_BG,
        keyPunctPressedBg = KEY_PUNCT_PRESSED_BG,
        keySpaceBg = KEY_SPACE_BG,
        keySpacePressedBg = KEY_SPACE_PRESSED_BG,
        keyModBg = KEY_MOD_BG,
        keyModPressedBg = KEY_MOD_PRESSED_BG,
        keyEnterBg = KEY_ENTER_BG,
        keyEnterPressedBg = KEY_ENTER_PRESSED_BG,
        textPrimary = TEXT_PRIMARY,
        textDigit = TEXT_DIGIT,
        textPunct = TEXT_PUNCT,
        textSpace = TEXT_SPACE,
        textMod = TEXT_MOD,
        textEnter = TEXT_ENTER,
        textHint = TEXT_HINT,
        toolbarSurfaceBg = KEY_MOD_BG,
        toolbarSurfacePressedBg = KEY_MOD_PRESSED_BG,
        toolbarToolHoverBg = KEY_PUNCT_BG,
        toolbarBorderColor = SUGGESTION_DIVIDER,
        toolbarIconColor = TEXT_MOD,
        suggestionFlankText = TEXT_PUNCT,
        suggestionLiteralText = TEXT_MOD,
        suggestionDivider = SUGGESTION_DIVIDER,
        accentPillBg = KEY_SPACE_BG,
        accentPillPressedBg = KEY_SPACE_PRESSED_BG,
        accentPillBorder = POPUP_SELECTED_BG,
        accentPillText = TEXT_SPACE,
        trackpadBg = KEY_SPACE_PRESSED_BG,
        activeCapsuleBg = KEY_SPACE_BG,
        activeCapsulePressedBg = KEY_SPACE_PRESSED_BG,
        activeCapsuleIconColor = TEXT_SPACE,
        panelCardBg = KEY_DIGIT_BG,
        panelCardPressedBg = KEY_CHAR_BG,
        panelCardSecondaryText = TEXT_DIGIT,
        panelCardDeletePressedBg = KEY_MOD_BG,
        panelScrollThumb = KEY_CHAR_BG,
        templateTitleText = TEXT_SPACE,
        popupBg = POPUP_BG,
        popupSelectedBg = POPUP_SELECTED_BG,
        popupBorder = POPUP_BORDER,
        actionAccentBg = KEY_ENTER_BG,
        actionAccentPressedBg = KEY_ENTER_PRESSED_BG,
        voiceMicActiveIconColor = TEXT_ENTER,
        voiceEnterBg = KEY_ENTER_BG,
        voiceEnterPressedBg = KEY_ENTER_PRESSED_BG,
        voiceErrorMicBg = KEY_CHAR_BG,
        voiceErrorMicPressedBg = KEY_CHAR_PRESSED_BG,
        voiceGlowCenter = 0xE06B94FF.toInt(),
        voiceGlowMid = 0xBF4169E1.toInt(),
        voiceGlowEdge = 0x664169E1,
        voiceWaveCrest = 0xB27AA2FF.toInt(),
        voiceHaloOuter = VOICE_HALO_OUTER,
        voiceHaloInner = VOICE_HALO_INNER,
        voiceErrorText = VOICE_ERROR_TEXT,
    )

    // Fixed dark "Slate" borderless palette (flat #29323D canvas, borderless keys, #3D4651 pills)
    val SLATE_PALETTE: KeyboardPalette = KeyboardPalette(
        bgColor = 0xFF29323D.toInt(),
        keyCharBg = 0,
        keyCharPressedBg = 0xFF3D4651.toInt(),
        keyDigitBg = 0,
        keyDigitPressedBg = 0xFF3D4651.toInt(),
        keyPunctBg = 0,
        keyPunctPressedBg = 0xFF3D4651.toInt(),
        keySpaceBg = 0,
        keySpacePressedBg = 0xFF3D4651.toInt(),
        keyModBg = 0,
        keyModPressedBg = 0xFF3D4651.toInt(),
        keyEnterBg = 0,
        keyEnterPressedBg = 0xFF3D4651.toInt(),
        textPrimary = 0xFFFFFFFF.toInt(),
        textDigit = 0xFFFFFFFF.toInt(),
        textPunct = 0xFFFFFFFF.toInt(),
        textSpace = 0xFFFFFFFF.toInt(),
        textMod = 0xFFFFFFFF.toInt(),
        textEnter = 0xFFFFFFFF.toInt(),
        textHint = 0xFFD4D6D8.toInt(),
        toolbarSurfaceBg = 0xFF3D4651.toInt(),
        toolbarSurfacePressedBg = 0xFF495461.toInt(),
        toolbarToolHoverBg = 0xFF4E5966.toInt(),
        toolbarBorderColor = 0,
        toolbarIconColor = 0xFFFFFFFF.toInt(),
        suggestionFlankText = 0xFFD4D6D8.toInt(),
        suggestionLiteralText = 0xFFAEB7C2.toInt(),
        suggestionDivider = 0xFF3D4651.toInt(),
        accentPillBg = 0xFF3D4651.toInt(),
        accentPillPressedBg = 0xFF495461.toInt(),
        accentPillBorder = 0xFF5A6572.toInt(),
        accentPillText = 0xFFFFFFFF.toInt(),
        trackpadBg = 0xFF3D4651.toInt(),
        activeCapsuleBg = 0xFF566270.toInt(),
        activeCapsulePressedBg = 0xFF626F7E.toInt(),
        activeCapsuleIconColor = 0xFFFFFFFF.toInt(),
        panelCardBg = 0xFF3D4651.toInt(),
        panelCardPressedBg = 0xFF495461.toInt(),
        panelCardSecondaryText = 0xFFD4D6D8.toInt(),
        panelCardDeletePressedBg = 0xFF4E5966.toInt(),
        panelScrollThumb = 0xFF566270.toInt(),
        templateTitleText = 0xFFAEB7C2.toInt(),
        popupBg = 0xFF3D4651.toInt(),
        popupSelectedBg = 0xFF566270.toInt(),
        popupBorder = 0xFF535E6B.toInt(),
        actionAccentBg = 0xFFFFFFFF.toInt(),
        actionAccentPressedBg = 0xFFDCE2E8.toInt(),
        voiceMicActiveIconColor = 0xFF29323D.toInt(),
        voiceEnterBg = 0xFF3D4651.toInt(),
        voiceEnterPressedBg = 0xFF495461.toInt(),
        voiceErrorMicBg = 0xFF3D4651.toInt(),
        voiceErrorMicPressedBg = 0xFF495461.toInt(),
        voiceGlowCenter = 0xD8FFFFFF.toInt(),
        voiceGlowMid = 0x78E4E9EF.toInt(),
        voiceGlowEdge = 0x38CBD2DA,
        voiceWaveCrest = 0x99E6EBF0.toInt(),
        voiceHaloOuter = 0x1CCBD2DA,
        voiceHaloInner = 0x40FFFFFF,
        voiceErrorText = VOICE_ERROR_TEXT,
    )

    fun resolvePalette(preset: KeyboardThemePreset): KeyboardPalette = when (preset) {
        KeyboardThemePreset.SAPPHIRE -> SAPPHIRE_PALETTE
        KeyboardThemePreset.SLATE -> SLATE_PALETTE
    }

    const val TABLET_SW_THRESHOLD_DP: Int = 600

    // Phone Normal reference geometry in dp (derived from 1080x2340 @ 420 dpi = 2.625 px/dp -> 411.43 dp wide)
    const val TOP_BAR_HEIGHT_DP: Float = 43.43f
    const val TOP_BAR_PILL_HEIGHT_DP: Float = 34.0f
    const val TOP_BAR_SLOT_WIDTH_DP: Float = 44.0f
    const val TOP_BAR_CAPSULE_TOOL_WIDTH_DP: Float = 41.0f
    const val TOP_BAR_CAPSULE_TOGGLE_WIDTH_DP: Float = 38.0f
    const val TOP_BAR_CAPSULE_HPAD_DP: Float = 4.0f
    const val TOP_BAR_CAPSULE_DIVIDER_GAP_DP: Float = 6.0f
    const val TOP_BAR_EDGE_MARGIN_DP: Float = 6.0f
    const val TOP_BAR_OVERLAY_PARALLAX_DP: Float = 14.0f
    const val TOP_BAR_COMPACT_PASTE_WIDTH_DP: Float = 38.0f
    const val SUGGESTION_EDGE_FADE_DP: Float = 14.0f
    const val SUGGESTION_SLOT_H_PAD_DP: Float = 20.0f
    const val SUGGESTION_MIN_SLOT_WIDTH_DP: Float = 56.0f
    const val PADDING_TOP_DP: Float = 4.57f
    const val PADDING_BOTTOM_DP: Float = 4.57f
    const val ROW_HEIGHT_DP: Float = 47.24f
    const val BOTTOM_ROW_HEIGHT_DP: Float = 51.81f
    const val ROW_GAP_DP: Float = 8.76f
    const val KEY_CORNER_RADIUS_DP: Float = 6.10f
    const val KEY_GAP_DEFAULT_DP: Float = 4.20f
    const val KEY_GAP_TIGHT_DP: Float = 3.81f
    const val KEY_GAP_WIDE_DP: Float = 4.57f
    const val RU_ROW4_KEY_GAP_DP: Float = 3.62f
    const val SIDE_MARGIN_DP: Float = 2.29f
    const val EN_ROW3_INSET_DP: Float = 22.48f
    const val EN_ROW3_INSET_WIDTH_RATIO: Float = 22.48f / 411.42856f
    const val EN_ROW4_EXTRA_SIDE_GAP_DP: Float = 4.19f

    val KEYPAD_HEIGHT_DP: Float =
        PADDING_TOP_DP +
            4f * ROW_HEIGHT_DP +
            4f * ROW_GAP_DP +
            BOTTOM_ROW_HEIGHT_DP +
            PADDING_BOTTOM_DP

    val TOTAL_HEIGHT_DP: Float = TOP_BAR_HEIGHT_DP + KEYPAD_HEIGHT_DP

    // Optical x-height compensation for lowercase letters (`FontMetrics` reserves ascender + diacritic
    // headroom above x-height; nudging lowercase slightly upward centers the visual x-height body).
    const val LOWERCASE_OPTICAL_UPWARD_OFFSET_DP: Float = 1.6f

    // Phone Normal typography sizes in dp
    const val TEXT_LETTER_LOWER_DP: Float = 27.5f
    const val TEXT_LETTER_UPPER_DP: Float = 26.0f
    const val TEXT_DIGIT_DP: Float = 25.3f
    const val TEXT_NUMPAD_DIGIT_DP: Float = 30.0f
    const val TEXT_MOD_DP: Float = 18.5f
    const val TEXT_SPACE_DP: Float = 15.5f
    const val TEXT_SUGGESTION_DP: Float = 15.2f
    const val TEXT_SUGGESTION_MIN_DP: Float = 14.0f
    const val TEXT_TOP_BAR_CHIP_DP: Float = 13.8f
    const val TEXT_CLIPBOARD_ITEM_DP: Float = 14.2f
    const val TEXT_HINT_DP: Float = 13.8f
    const val TEXT_HINT_PUNCT_DP: Float = 15.6f
    const val TEXT_POPUP_DP: Float = 30.0f

    // Interaction timings
    const val DOUBLE_TAP_SHIFT_MS: Long = 350L
    const val DOUBLE_TAP_SHIFT_MAX_HOLD_MS: Long = 400L
    const val LONG_PRESS_DELAY_MS: Long = 250L
    const val POPUP_CANCEL_BOTTOM_MARGIN_DP: Float = 20.0f
    const val POPUP_CANCEL_ORIGIN_DOWN_DP: Float = 28.0f
    const val POPUP_CANCEL_OUTER_MARGIN_DP: Float = 44.0f
    const val BACKSPACE_INITIAL_DELAY_MS: Long = 350L
    const val BACKSPACE_REPEAT_INTERVAL_MS: Long = 55L
    const val BACKSPACE_SWIPE_ACTIVATION_DP: Float = 16.0f
    const val BACKSPACE_SWIPE_STEP_MIN_DP: Float = 24.0f
    const val BACKSPACE_SWIPE_STEP_MAX_DP: Float = 38.0f
    const val SPACE_TRACKPAD_ACTIVATION_DP: Float = 11.0f
    const val SPACE_TRACKPAD_STEP_DP: Float = 8.5f
    const val SPACE_TRACKPAD_REVERSAL_HYSTERESIS_DP: Float = 2.8f
    const val QUICK_PASTE_TTL_MS: Long = 180_000L
    const val TOP_BAR_EXPAND_DURATION_MS: Long = 320L
    const val TOP_BAR_COLLAPSE_DURATION_MS: Long = 240L
    const val PANEL_TRANSITION_DURATION_MS: Long = 260L

    val PHONE_NORMAL_METRICS: KeyboardMetrics = resolveMetrics(
        smallestScreenWidthDp = 411,
        screenWidthDp = 411,
        screenHeightDp = 891,
        preset = KeyboardHeightPreset.NORMAL,
    )

    fun resolveMetrics(
        context: Context,
        preset: KeyboardHeightPreset = KeyboardSettings.DEFAULT_KEYBOARD_HEIGHT_PRESET,
    ): KeyboardMetrics {
        val cfg = context.resources.configuration
        val dm = context.resources.displayMetrics
        val density = dm.density.takeIf { it > 0f } ?: 1f
        val wDp = cfg.screenWidthDp.takeIf { it > 0 } ?: (dm.widthPixels / density).roundToInt()
        val hDp = cfg.screenHeightDp.takeIf { it > 0 } ?: (dm.heightPixels / density).roundToInt()
        val swDp = cfg.smallestScreenWidthDp.takeIf { it > 0 } ?: min(wDp, hDp)
        return resolveMetrics(
            smallestScreenWidthDp = swDp,
            screenWidthDp = wDp,
            screenHeightDp = hDp,
            preset = preset,
        )
    }

    fun resolveMetrics(
        smallestScreenWidthDp: Int,
        screenWidthDp: Int,
        screenHeightDp: Int,
        preset: KeyboardHeightPreset = KeyboardHeightPreset.NORMAL,
    ): KeyboardMetrics {
        val effectiveSw = if (smallestScreenWidthDp > 0) {
            smallestScreenWidthDp
        } else {
            min(screenWidthDp, screenHeightDp)
        }
        val isTablet = effectiveSw >= TABLET_SW_THRESHOLD_DP
        val isLandscape = screenWidthDp > screenHeightDp && screenHeightDp > 0
        val rScale = preset.keypadRowScale
        val fScale = preset.fontScale
        val hScale = preset.hintOffsetScale

        if (!isTablet) {
            val topBarH = TOP_BAR_HEIGHT_DP
            val pillH = TOP_BAR_PILL_HEIGHT_DP
            val padTop = PADDING_TOP_DP
            val padBot = PADDING_BOTTOM_DP
            val visTop = (topBarH + padTop - pillH) * 0.5f
            return KeyboardMetrics(
                isTablet = false,
                isLandscape = isLandscape,
                preset = preset,
                topBarHeightDp = topBarH,
                topBarPillHeightDp = pillH,
                topBarVisualTopDp = visTop,
                topBarVisualCenterYDp = visTop + pillH * 0.5f,
                topBarCapsuleToolWidthDp = TOP_BAR_CAPSULE_TOOL_WIDTH_DP,
                topBarCapsuleToggleWidthDp = TOP_BAR_CAPSULE_TOGGLE_WIDTH_DP,
                topBarEdgeMarginDp = TOP_BAR_EDGE_MARGIN_DP,
                topBarCompactPasteWidthDp = TOP_BAR_COMPACT_PASTE_WIDTH_DP,
                paddingTopDp = padTop,
                paddingBottomDp = padBot,
                rowHeightDp = ROW_HEIGHT_DP * rScale,
                bottomRowHeightDp = BOTTOM_ROW_HEIGHT_DP * rScale,
                rowGapDp = ROW_GAP_DP,
                keyCornerRadiusDp = KEY_CORNER_RADIUS_DP,
                sideMarginDp = SIDE_MARGIN_DP,
                keyGapDefaultDp = KEY_GAP_DEFAULT_DP,
                keyGapTightDp = KEY_GAP_TIGHT_DP,
                keyGapWideDp = KEY_GAP_WIDE_DP,
                ruRow4KeyGapDp = RU_ROW4_KEY_GAP_DP,
                enRow4ExtraSideGapDp = EN_ROW4_EXTRA_SIDE_GAP_DP,
                textLetterLowerDp = TEXT_LETTER_LOWER_DP * fScale,
                textLetterUpperDp = TEXT_LETTER_UPPER_DP * fScale,
                textDigitDp = TEXT_DIGIT_DP * fScale,
                textNumpadDigitDp = TEXT_NUMPAD_DIGIT_DP * fScale,
                textModDp = TEXT_MOD_DP * fScale,
                textSpaceDp = TEXT_SPACE_DP,
                textSuggestionDp = TEXT_SUGGESTION_DP,
                textSuggestionMinDp = TEXT_SUGGESTION_MIN_DP,
                textTopBarChipDp = TEXT_TOP_BAR_CHIP_DP,
                textClipboardItemDp = TEXT_CLIPBOARD_ITEM_DP,
                textHintDp = TEXT_HINT_DP * fScale,
                textHintPunctDp = TEXT_HINT_PUNCT_DP * fScale,
                hintRightInsetDp = 4.4f,
                hintBaselineDefaultDp = 14.3f * hScale,
                hintBaselineQuotesDp = 15.5f * hScale,
                hintBaselineUnderscoreDp = 12.8f * hScale,
                iconScale = 1.0f,
            )
        }

        // Tablet geometry (sw600dp+): taller rows in portrait (~386.6 dp at Normal),
        // moderated height in landscape (~356.0 dp at Normal) so IME + nav bar stay well below 50% screen.
        val topBarH = if (isLandscape) 46.0f else 48.0f
        val pillH = if (isLandscape) 36.0f else 37.0f
        val padTop = if (isLandscape) 5.0f else 5.4f
        val padBot = if (isLandscape) 5.0f else 5.4f
        val visTop = (topBarH + padTop - pillH) * 0.5f
        val baseRowH = if (isLandscape) 52.8f else 58.0f
        val baseBotRowH = if (isLandscape) 57.6f else 63.0f
        val rowGap = if (isLandscape) 7.8f else 8.2f

        return KeyboardMetrics(
            isTablet = true,
            isLandscape = isLandscape,
            preset = preset,
            topBarHeightDp = topBarH,
            topBarPillHeightDp = pillH,
            topBarVisualTopDp = visTop,
            topBarVisualCenterYDp = visTop + pillH * 0.5f,
            topBarCapsuleToolWidthDp = 44.0f,
            topBarCapsuleToggleWidthDp = 40.0f,
            topBarEdgeMarginDp = if (isLandscape) 8.0f else 6.5f,
            topBarCompactPasteWidthDp = 40.0f,
            paddingTopDp = padTop,
            paddingBottomDp = padBot,
            rowHeightDp = baseRowH * rScale,
            bottomRowHeightDp = baseBotRowH * rScale,
            rowGapDp = rowGap,
            keyCornerRadiusDp = if (isLandscape) 7.6f else 7.8f,
            sideMarginDp = if (isLandscape) 8.0f else 6.0f,
            keyGapDefaultDp = if (isLandscape) 6.0f else 5.6f,
            keyGapTightDp = if (isLandscape) 5.4f else 5.0f,
            keyGapWideDp = if (isLandscape) 6.2f else 5.8f,
            ruRow4KeyGapDp = if (isLandscape) 5.2f else 4.8f,
            enRow4ExtraSideGapDp = if (isLandscape) 7.5f else 6.5f,
            textLetterLowerDp = (if (isLandscape) 28.5f else 29.5f) * fScale,
            textLetterUpperDp = (if (isLandscape) 27.0f else 28.0f) * fScale,
            textDigitDp = (if (isLandscape) 26.2f else 27.0f) * fScale,
            textNumpadDigitDp = (if (isLandscape) 31.5f else 32.5f) * fScale,
            textModDp = (if (isLandscape) 19.0f else 19.5f) * fScale,
            textSpaceDp = if (isLandscape) 16.0f else 16.5f,
            textSuggestionDp = if (isLandscape) 15.8f else 16.2f,
            textSuggestionMinDp = if (isLandscape) 14.5f else 14.8f,
            textTopBarChipDp = if (isLandscape) 14.4f else 14.6f,
            textClipboardItemDp = if (isLandscape) 14.8f else 15.0f,
            textHintDp = (if (isLandscape) 14.2f else 14.6f) * fScale,
            textHintPunctDp = (if (isLandscape) 16.0f else 16.4f) * fScale,
            hintRightInsetDp = if (isLandscape) 6.6f else 6.2f,
            hintBaselineDefaultDp = (if (isLandscape) 15.2f else 15.8f) * hScale,
            hintBaselineQuotesDp = (if (isLandscape) 16.4f else 17.0f) * hScale,
            hintBaselineUnderscoreDp = (if (isLandscape) 13.7f else 14.2f) * hScale,
            iconScale = if (isLandscape) 1.05f else 1.08f,
        )
    }
}
