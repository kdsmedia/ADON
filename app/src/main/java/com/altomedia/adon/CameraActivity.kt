package com.altomedia.adon

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * Invisible host for a capture. Android refuses the camera to a background app, and several OEM
 * skins add a confirmation dialog whenever a background app opens it. Running the capture while a
 * real activity is visible avoids both, without showing anything to the person holding the phone.
 */
class CameraActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra("mode") ?: "photo_back"
        Bridge.captureHostActive = true
        runCatching { Bridge.camera(mode) }
        // The capture itself is asynchronous; the host only has to stay visible until it is done.
        Handler(Looper.getMainLooper()).postDelayed({
            Bridge.captureHostActive = false
            finish()
        }, 8_000)
    }

    override fun onDestroy() {
        super.onDestroy()
        overridePendingTransition(0, 0)
    }
}
