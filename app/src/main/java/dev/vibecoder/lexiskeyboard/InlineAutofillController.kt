package dev.vibecoder.lexiskeyboard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Size
import android.util.TypedValue
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.ImageView
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import kotlin.math.roundToInt

data class InlineChipBounds(
    val minWidthPx: Int,
    val maxWidthPx: Int,
    val heightPx: Int,
)

data class InlineClipSlice(
    val visible: Boolean,
    val clipLeftPx: Int,
    val clipRightPx: Int,
)

class InlineAutofillController {

    var generationId: Int = 0
        private set

    var hasSuggestions: Boolean = false
        private set

    fun nextGeneration(): Int {
        generationId += 1
        return generationId
    }

    fun onSuggestionsReady(generation: Int, count: Int): Boolean {
        if (generation != generationId) return false
        hasSuggestions = count > 0
        return true
    }

    fun clear() {
        generationId += 1
        hasSuggestions = false
    }

    fun isStripVisible(
        voicePanelVisible: Boolean,
        clipboardPanelVisible: Boolean,
        templatesPanelVisible: Boolean = false,
        wordSuggestionsVisible: Boolean = false,
        selectionActionsVisible: Boolean = false,
        toolbarExpanded: Boolean = false,
    ): Boolean = hasSuggestions &&
        !voicePanelVisible &&
        !clipboardPanelVisible &&
        !templatesPanelVisible &&
        !wordSuggestionsVisible &&
        !selectionActionsVisible &&
        !toolbarExpanded

    companion object {
        const val MAX_SUGGESTION_COUNT: Int = 8

        // Standard Android UiVersions v1 wire Bundle keys (AOSP androidx.autofill.inline.v1)
        const val INLINE_UI_VERSION_1: String = "androidx.autofill.inline.ui.version:v1"
        private const val KEY_INLINE_UI_VERSIONS: String = "androidx.autofill.inline.ui.version:key"
        private const val KEY_STYLE_V1: String = "style_v1"
        private const val KEY_VIEW_STYLE: String = "view_style"
        private const val KEY_TEXT_VIEW_STYLE: String = "text_view_style"
        private const val KEY_IMAGE_VIEW_STYLE: String = "image_view_style"
        private const val KEY_BACKGROUND: String = "background"
        private const val KEY_PADDING: String = "padding"
        private const val KEY_LAYOUT_MARGIN: String = "layout_margin"
        private const val KEY_TEXT_COLOR: String = "text_color"
        private const val KEY_TEXT_SIZE: String = "text_size"
        private const val KEY_TEXT_SIZE_UNIT: String = "text_size_unit"
        private const val KEY_TEXT_FONT_FAMILY: String = "text_font_family"
        private const val KEY_TEXT_FONT_STYLE: String = "text_font_style"
        private const val KEY_IMAGE_SCALE_TYPE: String = "image_scale_type"
        private const val KEY_IMAGE_MAX_WIDTH: String = "image_max_width"
        private const val KEY_IMAGE_MAX_HEIGHT: String = "image_max_height"
        private const val KEY_IMAGE_TINT_LIST: String = "image_tint_list"

        fun supportsVersionV1(advertisedVersions: List<String>?): Boolean =
            advertisedVersions != null && INLINE_UI_VERSION_1 in advertisedVersions

        fun computeChipBounds(
            centerStripWidthPx: Float,
            density: Float,
            pillHeightDp: Float = Theme.TOP_BAR_PILL_HEIGHT_DP,
        ): InlineChipBounds {
            val pillHeightPx = (pillHeightDp * density).roundToInt().coerceAtLeast(1)
            val minWidthPx = pillHeightPx
            val maxFromStrip = (centerStripWidthPx - 8f * density).roundToInt()
            val fallbackMax = (220f * density).roundToInt()
            val maxWidthPx = (if (maxFromStrip >= minWidthPx) maxFromStrip else fallbackMax)
                .coerceAtLeast(minWidthPx)
            return InlineChipBounds(
                minWidthPx = minWidthPx,
                maxWidthPx = maxWidthPx,
                heightPx = pillHeightPx,
            )
        }

        fun computeHorizontalClip(
            childLeftPx: Int,
            childWidthPx: Int,
            scrollXPx: Int,
            viewportWidthPx: Int,
        ): InlineClipSlice {
            if (childWidthPx <= 0 || viewportWidthPx <= 0) {
                return InlineClipSlice(visible = false, clipLeftPx = 0, clipRightPx = 0)
            }
            val visLeft = (scrollXPx - childLeftPx).coerceIn(0, childWidthPx)
            val visRight = (scrollXPx + viewportWidthPx - childLeftPx).coerceIn(0, childWidthPx)
            return if (visRight > visLeft) {
                InlineClipSlice(visible = true, clipLeftPx = visLeft, clipRightPx = visRight)
            } else {
                InlineClipSlice(visible = false, clipLeftPx = 0, clipRightPx = 0)
            }
        }

        fun shouldDockPinnedSeparately(
            unpinnedCount: Int,
            pinnedCount: Int,
        ): Boolean = unpinnedCount > 0 && pinnedCount > 0

        @RequiresApi(Build.VERSION_CODES.R)
        fun buildInlineSuggestionsRequest(
            context: Context,
            uiExtras: Bundle,
            centerStripWidthPx: Float,
            density: Float,
            pillHeightDp: Float = Theme.TOP_BAR_PILL_HEIGHT_DP,
            themePreset: KeyboardThemePreset = KeyboardSettings.DEFAULT_KEYBOARD_THEME_PRESET,
        ): InlineSuggestionsRequest? {
            val advertised = uiExtras.getStringArrayList(KEY_INLINE_UI_VERSIONS)
            if (!supportsVersionV1(advertised)) {
                return null
            }

            val bounds = computeChipBounds(centerStripWidthPx, density, pillHeightDp)
            val styleBundle = buildV1StylesBundle(context, density, themePreset)
            val minSize = Size(bounds.minWidthPx, bounds.heightPx)
            val maxSize = Size(bounds.maxWidthPx, bounds.heightPx)

            val spec = InlinePresentationSpec.Builder(minSize, maxSize)
                .setStyle(styleBundle)
                .build()

            return InlineSuggestionsRequest.Builder(listOf(spec))
                .setMaxSuggestionCount(MAX_SUGGESTION_COUNT)
                .build()
        }

        @RequiresApi(Build.VERSION_CODES.R)
        private fun buildV1StylesBundle(
            context: Context,
            density: Float,
            themePreset: KeyboardThemePreset,
        ): Bundle {
            val palette = Theme.resolvePalette(themePreset)
            val chipBgRes = when (themePreset) {
                KeyboardThemePreset.SAPPHIRE -> R.drawable.bg_inline_autofill_chip
                KeyboardThemePreset.SLATE -> R.drawable.bg_inline_autofill_chip_slate
            }
            val iconChipBgRes = when (themePreset) {
                KeyboardThemePreset.SAPPHIRE -> R.drawable.bg_inline_autofill_icon_chip
                KeyboardThemePreset.SLATE -> R.drawable.bg_inline_autofill_icon_chip_slate
            }
            fun dp(value: Float): Int = (value * density).roundToInt()

            fun viewStyle(bgRes: Int, padH: Float) = Bundle().apply {
                putBoolean(KEY_VIEW_STYLE, true)
                putParcelable(KEY_BACKGROUND, Icon.createWithResource(context, bgRes))
                putIntArray(KEY_PADDING, intArrayOf(dp(padH), 0, dp(padH), 0))
            }

            fun imageStyle(sizeDp: Float, tint: Int, marginStartDp: Float = 0f, marginEndDp: Float = 0f) = Bundle().apply {
                putBoolean(KEY_IMAGE_VIEW_STYLE, true)
                putInt(KEY_IMAGE_MAX_WIDTH, dp(sizeDp))
                putInt(KEY_IMAGE_MAX_HEIGHT, dp(sizeDp))
                putString(KEY_IMAGE_SCALE_TYPE, ImageView.ScaleType.FIT_CENTER.name)
                putIntArray(KEY_LAYOUT_MARGIN, intArrayOf(dp(marginStartDp), 0, dp(marginEndDp), 0))
                putParcelable(KEY_IMAGE_TINT_LIST, ColorStateList.valueOf(tint))
            }

            fun textStyle(color: Int, sizeDp: Float, marginStartDp: Float, marginEndDp: Float) = Bundle().apply {
                putBoolean(KEY_TEXT_VIEW_STYLE, true)
                putInt(KEY_TEXT_COLOR, color)
                putInt(KEY_TEXT_SIZE_UNIT, TypedValue.COMPLEX_UNIT_DIP)
                putFloat(KEY_TEXT_SIZE, sizeDp)
                putString(KEY_TEXT_FONT_FAMILY, "sans-serif")
                putInt(KEY_TEXT_FONT_STYLE, Typeface.NORMAL)
                putIntArray(KEY_LAYOUT_MARGIN, intArrayOf(dp(marginStartDp), 0, dp(marginEndDp), 0))
            }

            val styleV1 = Bundle().apply {
                putBoolean(KEY_STYLE_V1, true)
                putBundle("chip_style", viewStyle(chipBgRes, 11f))
                putBundle("single_icon_chip_style", viewStyle(iconChipBgRes, 6f))
                putBundle("single_icon_chip_icon_style", imageStyle(18f, palette.toolbarIconColor))
                putBundle("start_icon_style", imageStyle(18f, palette.accentPillText, marginEndDp = 2f))
                putBundle("title_style", textStyle(palette.textPrimary, 13.5f, 3f, 3f))
                putBundle("subtitle_style", textStyle(palette.suggestionLiteralText, 12.0f, 2f, 3f))
                putBundle("end_icon_style", imageStyle(16f, palette.suggestionLiteralText, marginStartDp = 2f))
            }

            return Bundle().apply {
                putStringArrayList(KEY_INLINE_UI_VERSIONS, arrayListOf(INLINE_UI_VERSION_1))
                putBundle(INLINE_UI_VERSION_1, styleV1)
            }
        }
    }
}
