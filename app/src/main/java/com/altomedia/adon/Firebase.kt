package com.altomedia.adon

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.database.FirebaseDatabase

/**
 * Firebase settings come from app/google-services.json through the Google Services plugin, so the
 * project id, API key, database URL, storage bucket and web client id all live in one file.
 * This object only makes sure the default app exists before Auth, Database or Storage is used.
 */
object Firebase {
    private const val TAG = "Firebase"

    @Volatile
    private var ready = false

    fun init(ctx: Context): Boolean {
        if (ready) return true
        synchronized(this) {
            if (ready) return true
            val existing = FirebaseApp.getApps(ctx.applicationContext)
                .firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
            val app = existing ?: try {
                FirebaseApp.initializeApp(ctx.applicationContext)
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
