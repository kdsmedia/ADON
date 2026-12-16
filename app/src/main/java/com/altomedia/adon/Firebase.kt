package com.altomedia.adon

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.storage.FirebaseStorage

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
    const val PROJECT = "altomedia-8f793"

    private const val API_KEY = "AIzaSyDGmV5ZIVsR38zyLCQ6dbtP1Fw9dV36qRk"
    private const val APP_ID = "1:327513974065:android:d5be38ffef1bbd3f91bc10"
    private const val SENDER_ID = "327513974065"
    const val DATABASE_URL = "https://altomedia-8f793-default-rtdb.asia-southeast1.firebasedatabase.app"
    private const val BUCKET = "altomedia-8f793.firebasestorage.app"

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
                        .setStorageBucket(BUCKET)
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

    fun storage(ctx: Context): FirebaseStorage? {
        if (!init(ctx)) return null
        return try {
            FirebaseStorage.getInstance()
        } catch (e: Exception) {
            Log.e(TAG, "Storage unavailable", e)
            null
        }
    }
}
