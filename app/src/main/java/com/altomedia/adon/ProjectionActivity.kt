package com.altomedia.adon

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle

/** Invisible activity that shows the system "start screen capture" consent dialog. */
class ProjectionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A live session already covers every viewer; a second consent would replace it.
        if (savedInstanceState == null && CaptureService.instance == null) {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            @Suppress("DEPRECATION")
            startActivityForResult(mpm.createScreenCaptureIntent(), 1)
        } else {
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val prefs = Prefs(this)
        if (resultCode == RESULT_OK && data != null) {
            prefs.screenDenied = false
            CaptureService.start(this, resultCode, data)
        } else {
            prefs.screenDenied = true
            RemoteService.instance?.notifyAll("err", "Screen capture was denied on the phone")
        }
        finish()
    }
}
