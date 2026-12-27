package dev.vibecoder.lexiskeyboard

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

    // Exact 5-row keypad + permanent 43.43 dp top bar geometry in dp (derived from 1080x2340 @ 420 dpi = 2.625 px/dp)
    // Visual top-bar pills (34 dp) center optically at y = 24.0 dp so top gap (7.0 dp) equals gap to digit row (7.0 dp).
    const val TOP_BAR_HEIGHT_DP: Float = 43.43f
    const val TOP_BAR_PILL_HEIGHT_DP: Float = 34.0f
    const val TOP_BAR_VISUAL_TOP_DP: Float = 7.0f
    const val TOP_BAR_VISUAL_CENTER_Y_DP: Float = 24.0f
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
    const val SIDE_MARGIN_DP: Float = 2.29f
    const val EN_ROW3_INSET_DP: Float = 22.48f
    const val EN_ROW4_EXTRA_SIDE_GAP_DP: Float = 4.19f

    val KEYPAD_HEIGHT_DP: Float =
        PADDING_TOP_DP +
            4f * ROW_HEIGHT_DP +
            4f * ROW_GAP_DP +
            BOTTOM_ROW_HEIGHT_DP +
            PADDING_BOTTOM_DP

    val TOTAL_HEIGHT_DP: Float = TOP_BAR_HEIGHT_DP + KEYPAD_HEIGHT_DP

    // Typography sizes in dp (calibrated pixel-exact against Yandex Keyboard at 110% font scale)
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
    const val DOUBLE_TAP_SHIFT_MS: Long = 300L
    const val LONG_PRESS_DELAY_MS: Long = 250L
    const val BACKSPACE_INITIAL_DELAY_MS: Long = 400L
    const val BACKSPACE_REPEAT_INTERVAL_MS: Long = 50L
    const val QUICK_PASTE_TTL_MS: Long = 180_000L
    const val TOP_BAR_EXPAND_DURATION_MS: Long = 320L
    const val TOP_BAR_COLLAPSE_DURATION_MS: Long = 240L
}
