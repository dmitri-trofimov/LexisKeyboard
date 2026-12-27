package dev.vibecoder.lexiskeyboard

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class VoiceTranscriptionMode(val wireValue: String) {
    SMART("SMART"),
    VERBATIM("VERBATIM"),
    ;

    companion object {
        fun fromStorage(raw: String?): VoiceTranscriptionMode =
            entries.firstOrNull { it.wireValue.equals(raw, ignoreCase = true) } ?: SMART
    }
}

object KeyboardSettings {

    private const val PREFS_NAME = "lexis_keyboard_prefs"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEYSTORE_ALIAS = "lexis_gemini_api_key_v1"
    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    const val KEY_AUTO_CAPITALIZATION = "auto_capitalization"
    const val DEFAULT_AUTO_CAPITALIZATION = true

    const val KEY_SUGGESTIONS_ENABLED = "suggestions_enabled"
    const val DEFAULT_SUGGESTIONS_ENABLED = true

    const val KEY_AUTOCORRECT_ENABLED = "autocorrect_enabled"
    const val DEFAULT_AUTOCORRECT_ENABLED = true

    const val KEY_RESTORE_RUSSIAN_YO = "restore_russian_yo"
    const val DEFAULT_RESTORE_RUSSIAN_YO = true

    const val KEY_DOUBLE_SPACE_PERIOD = "double_space_period"
    const val DEFAULT_DOUBLE_SPACE_PERIOD = false

    const val KEY_CLOUD_SUGGESTIONS_ENABLED = "cloud_suggestions_enabled"
    const val DEFAULT_CLOUD_SUGGESTIONS_ENABLED = true

    const val KEY_AI_PROOFREAD_ENABLED = "ai_proofread_enabled"
    const val DEFAULT_AI_PROOFREAD_ENABLED = true

    const val KEY_PERSONAL_DICT_RESET_SEQ = "personal_dict_reset_seq"

    const val KEY_VOICE_INPUT_ENABLED = "voice_input_enabled"
    const val DEFAULT_VOICE_INPUT_ENABLED = true

    const val KEY_VOICE_TRANSCRIPTION_MODE = "voice_transcription_mode"
    val DEFAULT_VOICE_TRANSCRIPTION_MODE = VoiceTranscriptionMode.SMART

    const val KEY_GEMINI_API_KEY_ENC = "gemini_api_key_enc"
    private const val BOOTSTRAP_KEY_FILENAME = "bootstrap_gemini_key"

    private val apiKeyCacheLock = Any()
    @Volatile
    private var bootstrapChecked: Boolean = false
    @Volatile
    private var cachedEncryptedPayload: String? = null
    @Volatile
    private var cachedDecryptedApiKey: String? = null

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAutoCapitalizationEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_CAPITALIZATION, DEFAULT_AUTO_CAPITALIZATION)

    fun setAutoCapitalizationEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_AUTO_CAPITALIZATION, enabled) }
    }

    fun isSuggestionsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SUGGESTIONS_ENABLED, DEFAULT_SUGGESTIONS_ENABLED)

    fun setSuggestionsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_SUGGESTIONS_ENABLED, enabled) }
    }

    fun isAutoCorrectEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTOCORRECT_ENABLED, DEFAULT_AUTOCORRECT_ENABLED)

    fun setAutoCorrectEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_AUTOCORRECT_ENABLED, enabled) }
    }

    fun isRestoreRussianYoEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_RESTORE_RUSSIAN_YO, DEFAULT_RESTORE_RUSSIAN_YO)

    fun setRestoreRussianYoEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_RESTORE_RUSSIAN_YO, enabled) }
    }

    fun isDoubleSpacePeriodEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DOUBLE_SPACE_PERIOD, DEFAULT_DOUBLE_SPACE_PERIOD)

    fun setDoubleSpacePeriodEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_DOUBLE_SPACE_PERIOD, enabled) }
    }

    fun isCloudSuggestionsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CLOUD_SUGGESTIONS_ENABLED, DEFAULT_CLOUD_SUGGESTIONS_ENABLED)

    fun setCloudSuggestionsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_CLOUD_SUGGESTIONS_ENABLED, enabled) }
    }

    fun isAiProofreadEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AI_PROOFREAD_ENABLED, DEFAULT_AI_PROOFREAD_ENABLED)

    fun setAiProofreadEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_AI_PROOFREAD_ENABLED, enabled) }
    }

    fun notifyPersonalDictionaryCleared(context: Context) {
        val next = prefs(context).getInt(KEY_PERSONAL_DICT_RESET_SEQ, 0) + 1
        prefs(context).edit { putInt(KEY_PERSONAL_DICT_RESET_SEQ, next) }
    }

    fun isVoiceInputEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_VOICE_INPUT_ENABLED, DEFAULT_VOICE_INPUT_ENABLED)

    fun setVoiceInputEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_VOICE_INPUT_ENABLED, enabled) }
    }

    fun getVoiceTranscriptionMode(context: Context): VoiceTranscriptionMode =
        VoiceTranscriptionMode.fromStorage(prefs(context).getString(KEY_VOICE_TRANSCRIPTION_MODE, null))

    fun setVoiceTranscriptionMode(context: Context, mode: VoiceTranscriptionMode) {
        prefs(context).edit { putString(KEY_VOICE_TRANSCRIPTION_MODE, mode.wireValue) }
    }

    fun getGeminiApiKey(context: Context): String {
        if (!bootstrapChecked) {
            consumeBootstrapKeyIfPresent(context)
        }
        val encoded = prefs(context).getString(KEY_GEMINI_API_KEY_ENC, null)
        if (encoded.isNullOrBlank()) {
            cachedEncryptedPayload = null
            cachedDecryptedApiKey = ""
            return ""
        }
        if (encoded == cachedEncryptedPayload) {
            cachedDecryptedApiKey?.let { return it }
        }
        synchronized(apiKeyCacheLock) {
            if (encoded == cachedEncryptedPayload) {
                cachedDecryptedApiKey?.let { return it }
            }
            val decrypted = decryptSecret(encoded)
            if (decrypted != null) {
                cachedEncryptedPayload = encoded
                cachedDecryptedApiKey = decrypted
                return decrypted
            }
            cachedEncryptedPayload = null
            cachedDecryptedApiKey = ""
            prefs(context).edit { remove(KEY_GEMINI_API_KEY_ENC) }
            return ""
        }
    }

    private fun consumeBootstrapKeyIfPresent(context: Context) {
        synchronized(apiKeyCacheLock) {
            if (bootstrapChecked) return
            bootstrapChecked = true
            val file = File(context.applicationContext.filesDir, BOOTSTRAP_KEY_FILENAME)
            if (!file.exists()) return
            val raw = runCatching { file.readText(Charsets.UTF_8).trim() }.getOrNull()
            runCatching { file.delete() }
            if (!raw.isNullOrEmpty()) {
                setGeminiApiKey(context, raw)
            }
        }
    }

    fun setGeminiApiKey(context: Context, rawApiKey: String) {
        val trimmed = rawApiKey.trim()
        synchronized(apiKeyCacheLock) {
            if (trimmed.isEmpty()) {
                cachedEncryptedPayload = null
                cachedDecryptedApiKey = ""
                prefs(context).edit { remove(KEY_GEMINI_API_KEY_ENC) }
                return
            }
            val encrypted = encryptSecret(trimmed)
            if (encrypted != null) {
                cachedEncryptedPayload = encrypted
                cachedDecryptedApiKey = trimmed
                prefs(context).edit { putString(KEY_GEMINI_API_KEY_ENC, encrypted) }
            }
        }
    }

    fun hasMicPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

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

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEYSTORE_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encryptSecret(plainText: String): String? = runCatching {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val ivBase64 = Base64.getEncoder().encodeToString(cipher.iv)
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val cipherBase64 = Base64.getEncoder().encodeToString(cipherBytes)
        "$ivBase64:$cipherBase64"
    }.getOrNull()

    private fun decryptSecret(payload: String): String? = runCatching {
        val sep = payload.indexOf(':')
        if (sep <= 0 || sep >= payload.lastIndex) return null
        val iv = Base64.getDecoder().decode(payload.substring(0, sep))
        val cipherBytes = Base64.getDecoder().decode(payload.substring(sep + 1))
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
    }.getOrNull()
}
