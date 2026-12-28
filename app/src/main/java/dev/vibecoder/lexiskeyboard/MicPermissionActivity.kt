package dev.vibecoder.lexiskeyboard

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle

/**
 * Translucent permission shim launched from the IME when the user initiates voice dictation before
 * granting microphone access, keeping the underlying app and text field visible.
 */
class MicPermissionActivity : Activity() {

    private var rationaleBeforeRequest: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rationaleBeforeRequest = savedInstanceState?.getBoolean(KEY_RATIONALE_BEFORE, false) ?: false
        if (KeyboardSettings.hasMicPermission(this)) {
            finish()
            onPermissionGranted?.invoke()
            return
        }
        if (savedInstanceState == null) {
            rationaleBeforeRequest = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_RECORD_AUDIO)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_RATIONALE_BEFORE, rationaleBeforeRequest)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_RECORD_AUDIO) {
            finish()
            return
        }
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (granted) {
            finish()
            onPermissionGranted?.invoke()
        } else {
            val rationaleAfter = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
            if (!rationaleBeforeRequest && !rationaleAfter) {
                KeyboardSettings.openAppDetailsSettings(this)
            }
            finish()
        }
    }

    companion object {
        private const val REQUEST_RECORD_AUDIO = 1001
        private const val KEY_RATIONALE_BEFORE = "rationale_before"

        @Volatile
        var onPermissionGranted: (() -> Unit)? = null
    }
}
