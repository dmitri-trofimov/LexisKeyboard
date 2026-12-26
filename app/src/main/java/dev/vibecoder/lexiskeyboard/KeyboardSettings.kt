package dev.vibecoder.lexiskeyboard

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

object KeyboardSettings {

    private const val PREFS_NAME = "lexis_keyboard_prefs"
    const val KEY_AUTO_CAPITALIZATION = "auto_capitalization"
    const val DEFAULT_AUTO_CAPITALIZATION = true

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAutoCapitalizationEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_CAPITALIZATION, DEFAULT_AUTO_CAPITALIZATION)

    fun setAutoCapitalizationEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_AUTO_CAPITALIZATION, enabled) }
    }

    fun registerListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        prefs(context).registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        prefs(context).unregisterOnSharedPreferenceChangeListener(listener)
    }
}
