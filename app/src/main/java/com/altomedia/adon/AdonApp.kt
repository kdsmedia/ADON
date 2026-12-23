package com.altomedia.adon

import android.app.Application
import android.util.Log
import com.google.firebase.auth.FirebaseAuth

/**
 * Keeps the panel bridge alive without any UI: the accessibility service hosts the process and
 * this listener re-arms the bridge whenever Firebase restores a session, so the phone stays
 * reachable after a reboot or after Android restarts the service.
 */
class AdonApp : Application() {

    override fun onCreate() {
        super.onCreate()
        Firebase.init(this)
        if (A11y.enabled(this)) A11yWatch.arm(this)
        try {
            FirebaseAuth.getInstance().addAuthStateListener { auth ->
                if (auth.currentUser != null) {
                    Bridge.start(this)
                    // Firebase restores the session a moment after boot, when the services are
                    // already running without a relay. Healing here keeps projection working with
                    // the app closed instead of waiting for the owner to open the UI.
                    val svc = RemoteService.instance
                    if (svc != null) {
                        svc.ensureRelay()
                    } else {
                        runCatching { SyncService.start(this) }
                        SyncService.instance?.ensureRelay()
                    }
                } else {
                    Bridge.stop()
                }
            }
        } catch (e: Exception) {
            Log.w("AdonApp", "Auth listener not available", e)
        }
    }
}
