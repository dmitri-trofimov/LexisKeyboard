package dev.vibecoder.lexiskeyboard

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings

/**
 * Translucent permission shim launched from the IME when the user initiates voice dictation before
 * granting microphone access, keeping the underlying app and text field visible.
 */
class MicPermissionActivity : Activity() {

    private var rationaleBeforeRequest: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (KeyboardSettings.hasMicPermission(this)) {
            onPermissionGranted?.invoke()
            finish()
            return
        }
        if (savedInstanceState == null) {
            rationaleBeforeRequest = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_RECORD_AUDIO)
        }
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
            onPermissionGranted?.invoke()
        } else {
            val rationaleAfter = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
            if (!rationaleBeforeRequest && !rationaleAfter) {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null),
                    ),
                )
            }
        }
        finish()
    }

    companion object {
        private const val REQUEST_RECORD_AUDIO = 1001

        @Volatile
        var onPermissionGranted: (() -> Unit)? = null
    }
}
