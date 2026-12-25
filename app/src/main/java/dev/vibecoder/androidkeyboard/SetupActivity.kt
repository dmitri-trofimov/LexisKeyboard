package dev.vibecoder.androidkeyboard

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

class SetupActivity : Activity() {

    private lateinit var statusView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val d = resources.displayMetrics.density
        val pad = (24 * d).roundToInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Theme.BG_COLOR)
            setPadding(pad, (48 * d).roundToInt(), pad, pad)
        }

        val title = TextView(this).apply {
            text = getString(R.string.setup_title)
            setTextColor(Theme.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(title)

        val subtitle = TextView(this).apply {
            text = getString(R.string.setup_subtitle)
            setTextColor(Theme.TEXT_HINT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(0, (8 * d).roundToInt(), 0, (16 * d).roundToInt())
        }
        root.addView(subtitle)

        statusView = TextView(this).apply {
            setTextColor(Theme.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, 0, 0, (20 * d).roundToInt())
        }
        root.addView(statusView)

        val enableButton = createActionButton(
            label = getString(R.string.setup_enable_button),
            bgColor = Theme.KEY_SPACE_BG,
        ) {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        root.addView(enableButton)

        val selectButton = createActionButton(
            label = getString(R.string.setup_select_button),
            bgColor = Theme.KEY_ENTER_BG,
        ) {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
        root.addView(selectButton)

        val testInput = EditText(this).apply {
            hint = getString(R.string.setup_test_hint)
            setTextColor(Theme.TEXT_PRIMARY)
            setHintTextColor(Theme.TEXT_HINT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.TOP or Gravity.START
            minLines = 3
            val inner = (14 * d).roundToInt()
            setPadding(inner, inner, inner, inner)
            background = GradientDrawable().apply {
                setColor(Theme.KEY_CHAR_BG)
                cornerRadius = 10f * d
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = (20 * d).roundToInt()
            }
        }
        root.addView(testInput)

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            refreshStatus()
        }
    }

    private fun refreshStatus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val isEnabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val defaultIme = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        val isSelected = defaultIme?.startsWith("$packageName/") == true

        val line1 = getString(
            if (isEnabled) R.string.setup_status_enabled else R.string.setup_status_not_enabled,
        )
        val line2 = getString(
            if (isSelected) R.string.setup_status_selected else R.string.setup_status_not_selected,
        )
        statusView.text = getString(R.string.setup_status_format, line1, line2)
    }

    private fun createActionButton(label: String, bgColor: Int, onClick: () -> Unit): Button {
        val d = resources.displayMetrics.density
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Theme.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 10f * d
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (52 * d).roundToInt(),
            ).apply {
                bottomMargin = (12 * d).roundToInt()
            }
            setOnClickListener { onClick() }
        }
    }
}
