package com.altomedia.adon

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.database.FirebaseDatabase

/**
 * The app and the web panel share one Firebase project, so a signed-in device and the panel user
 * end up with the same uid and the panel can read `phoneset/users/{uid}/devices/...`.
 *
 * The project is configured here instead of a google-services.json: the panel project already has
 * an Android app registered, and initialising by hand keeps the options visible next to the code
 * that uses them.
 */
object Firebase {
    private const val TAG = "Firebase"
    const val PROJECT = "adon-app-5c5c6"

    internal const val API_KEY = "AIzaSyCZ5MZhCPLXc0s_9iZjD1lC36UMu_IE8Tg"
    internal const val APP_ID = "1:342289398625:android:f63a406340c9dd79c26320"
    internal const val SENDER_ID = "342289398625"

    /**
     * Web OAuth client from the same project. GoogleSignIn mints its ID token for this audience
     * and Firebase checks that audience, so it cannot be an Android client id.
     */
    const val WEB_CLIENT_ID = "342289398625-ij0eaj9sg63pim78erl8igncfm53lut9.apps.googleusercontent.com"
    const val DATABASE_URL = "https://adon-app-5c5c6-default-rtdb.asia-southeast1.firebasedatabase.app"

    @Volatile
    private var ready = false

    fun init(ctx: Context): Boolean {
        if (ready) return true
        synchronized(this) {
            if (ready) return true
            val existing = FirebaseApp.getApps(ctx.applicationContext)
                .firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
            val app = existing ?: try {
                FirebaseApp.initializeApp(
                    ctx.applicationContext,
                    FirebaseOptions.Builder()
                        .setApiKey(API_KEY)
                        .setApplicationId(APP_ID)
                        .setProjectId(PROJECT)
                        .setGcmSenderId(SENDER_ID)
                        .setDatabaseUrl(DATABASE_URL)
                        .build(),
                )
            } catch (e: Exception) {
                Log.e(TAG, "Cannot initialise Firebase", e)
                null
            }
            ready = app != null
        }
        return ready
    }

    fun database(ctx: Context): FirebaseDatabase? {
        if (!init(ctx)) return null
        return try {
            FirebaseDatabase.getInstance()
        } catch (e: Exception) {
            Log.e(TAG, "Realtime Database unavailable", e)
            null
        }
    }

}
