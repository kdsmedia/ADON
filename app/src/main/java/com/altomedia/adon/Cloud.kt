package com.altomedia.adon

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.OAuthProvider
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions

/** One row of the admin panel. */
data class UserRow(
    val uid: String,
    val email: String,
    val name: String,
    val model: String,
    val android: String,
    val online: Boolean,
    val serving: Boolean,
    val blocked: Boolean,
    val lastSeen: Long,
) {
    val isAdmin: Boolean get() = Auth.isAdmin(email)
}

/**
 * Firebase Auth + Firestore. Every signed-in device publishes itself to `users/{uid}`; the admin
 * account watches the whole collection. The admin check is enforced by Firestore security rules,
 * not only by this class.
 */
object Cloud {
    private const val TAG = "Cloud"
    private const val COLLECTION = "users"
    private const val TOUCH_INTERVAL = 30_000L

    /** Set by [watchSelf]; the server refuses to run while the admin has blocked this account. */
    @Volatile
    var blocked = false
        private set

    @Volatile
    private var lastTouch = 0L

    private val auth: FirebaseAuth? get() = try {
        FirebaseAuth.getInstance()
    } catch (e: IllegalStateException) {
        Log.w(TAG, "Firebase is not configured", e)
        null
    }

    private val db: FirebaseFirestore? get() = try {
        FirebaseFirestore.getInstance()
    } catch (e: IllegalStateException) {
        Log.w(TAG, "Firestore is not configured", e)
        null
    }

    val user: FirebaseUser? get() = auth?.currentUser
    val email: String? get() = user?.email
    val isAdmin: Boolean get() = Auth.isAdmin(email)

    fun signIn(activity: Activity, onError: (String) -> Unit) {
        if (!Firebase.init(activity)) {
            onError("Firebase tidak bisa diinisialisasi")
            return
        }
        val a = auth ?: run { onError("Firebase Auth tidak tersedia"); return }
        try {
            // The provider flow runs the same OAuth page the web panel uses, so no Android
            // OAuth client id is needed in the app.
            val provider = OAuthProvider.newBuilder("google.com")
                .addCustomParameter("prompt", "select_account")
                .build()
            a.startActivityForSignInWithProvider(activity, provider)
                .addOnFailureListener { e -> onError(signInMessage(e)) }
        } catch (e: Exception) {
            onError(signInMessage(e))
        }
    }

    fun signOut(ctx: Context) {
        markOffline()
        auth?.signOut()
    }

    private fun signInMessage(e: Exception): String = when {
        e is FirebaseNetworkException -> "Tidak ada koneksi internet"
        e.message?.contains("10") == true -> "Login Google belum aktif di Firebase Console"
        else -> e.message ?: "Login gagal"
    }

    /** Publishes this device to the registry; throttled so the 2 s UI tick cannot spam Firestore. */
    fun touch(serving: Boolean = RemoteService.instance != null) {
        val user = user ?: return
        val db = db ?: return
        val now = System.currentTimeMillis()
        if (now - lastTouch < TOUCH_INTERVAL) return
        lastTouch = now
        val doc = mapOf(
            "email" to (user.email ?: ""),
            "name" to (user.displayName ?: user.email ?: ""),
            "photo" to (user.photoUrl?.toString() ?: ""),
            "model" to "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            "android" to Build.VERSION.RELEASE,
            "sdk" to Build.VERSION.SDK_INT,
            "online" to true,
            "serving" to serving,
            "lastSeen" to now,
            "role" to if (isAdmin) "admin" else "user",
        )
        db.collection(COLLECTION).document(user.uid)
            .set(doc, SetOptions.merge())
            .addOnFailureListener { Log.w(TAG, "touch failed", it) }
    }

    fun markOffline() {
        val user = user ?: return
        val db = db ?: return
        db.collection(COLLECTION).document(user.uid)
            .set(mapOf("online" to false, "lastSeen" to System.currentTimeMillis()), SetOptions.merge())
            .addOnFailureListener { Log.w(TAG, "markOffline failed", it) }
    }

    /** Admin only. Returns null when the signed-in account is not the admin. */
    fun watchUsers(onData: (List<UserRow>) -> Unit, onError: (String) -> Unit): ListenerRegistration? {
        val db = db ?: return null
        if (!isAdmin) return null
        return db.collection(COLLECTION).addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.w(TAG, "users listener failed", error)
                onError(error.message ?: "Cannot read users")
                return@addSnapshotListener
            }
            val rows = snapshot?.documents?.map { d ->
                UserRow(
                    uid = d.id,
                    email = d.getString("email") ?: "",
                    name = d.getString("name") ?: "",
                    model = d.getString("model") ?: "",
                    android = d.getString("android") ?: "",
                    online = d.getBoolean("online") ?: false,
                    serving = d.getBoolean("serving") ?: false,
                    blocked = d.getBoolean("blocked") ?: false,
                    lastSeen = d.getLong("lastSeen") ?: 0L,
                )
            }.orEmpty().sortedWith(
                compareByDescending<UserRow> { it.online }.thenByDescending { it.lastSeen },
            )
            onData(rows)
        }
    }

    /** Watches this device's own document so a block from the admin takes effect immediately. */
    fun watchSelf(onChange: () -> Unit): ListenerRegistration? {
        val user = user ?: return null
        val db = db ?: return null
        return db.collection(COLLECTION).document(user.uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "self listener failed", error)
                    return@addSnapshotListener
                }
                blocked = snapshot?.getBoolean("blocked") ?: false
                onChange()
            }
    }

    fun setBlocked(uid: String, blocked: Boolean) {
        db?.collection(COLLECTION)?.document(uid)
            ?.set(mapOf("blocked" to blocked), SetOptions.merge())
            ?.addOnFailureListener { Log.w(TAG, "setBlocked failed", it) }
    }

    fun deleteUser(uid: String) {
        db?.collection(COLLECTION)?.document(uid)
            ?.delete()
            ?.addOnFailureListener { Log.w(TAG, "deleteUser failed", it) }
    }
}
