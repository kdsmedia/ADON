package com.altomedia.adon

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.auth.api.signin.GoogleSignInStatusCodes
import com.google.android.gms.common.api.ApiException
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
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

    /** Set once Firestore reports a hard failure (no database, rules, quota) to stop retrying. */
    @Volatile
    private var dbBroken = false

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

    fun signIn(activity: Activity, onError: (String) -> Unit, onSuccess: () -> Unit = {}) {
        if (!Firebase.init(activity)) {
            onError("Firebase tidak bisa diinisialisasi")
            return
        }
        val a = auth ?: run { onError("Firebase Auth tidak tersedia"); return }
        if (!hasNetwork(activity)) {
            onError("Tidak ada koneksi internet")
            return
        }
        pending = Pending(onSuccess, onError)
        val native = startNative(activity)
        note(if (native) "login: memakai account picker" else "login: picker tidak tersedia, memakai browser")
        if (!native) startBrowser(activity)
    }

    /**
     * Opens the system account chooser. Returns false when this device has no usable Google
     * Play Services, in which case the caller falls back to the OAuth tab.
     */
    private fun startNative(activity: Activity): Boolean {
        val clientId = webClientId(activity)
        if (clientId == null) {
            note("picker dilewati: web client id kosong")
            return false
        }
        return try {
            val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestIdToken(clientId)
                .requestEmail()
                .build()
            val client = GoogleSignIn.getClient(activity, options)
            // Clearing the cached account is what makes the chooser appear every time.
            client.signOut().addOnCompleteListener {
                try {
                    activity.startActivityForResult(client.signInIntent, RC_GOOGLE)
                } catch (e: Exception) {
                    startBrowser(activity)
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Called from the activity's onActivityResult; true when this result was ours. */
    fun handleSignInResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != RC_GOOGLE) return false
        val current = pending ?: return true
        val account = try {
            GoogleSignIn.getSignedInAccountFromIntent(data).getResult(ApiException::class.java)
        } catch (e: ApiException) {
            note("picker gagal: status=" + e.statusCode + " pesan=" + e.message)
            if (e.statusCode == GoogleSignInStatusCodes.SIGN_IN_CANCELLED) {
                pending = null
                current.fail("Login dibatalkan")
            } else {
                // DEVELOPER_ERROR means this build's signature is not registered in Firebase,
                // so the chooser can never succeed here: use the OAuth tab instead.
                startBrowser(activity, "kode " + e.statusCode)
            }
            return true
        }
        val token = account.idToken
        if (token.isNullOrEmpty()) {
            startBrowser(activity)
            return true
        }
        val a = auth
        if (a == null) {
            pending = null
            current.fail("Firebase Auth tidak tersedia")
            return true
        }
        a.signInWithCredential(GoogleAuthProvider.getCredential(token, null))
            .addOnSuccessListener { pending = null; current.ok() }
            .addOnFailureListener { e -> pending = null; current.fail(signInMessage(e)) }
        return true
    }

    private fun startBrowser(activity: Activity, reason: String? = null) {
        val current = pending ?: return
        if (reason != null) toast(activity, "Popup akun gagal ($reason), memakai browser")
        val a = auth
        if (a == null) {
            pending = null
            current.fail("Firebase Auth tidak tersedia")
            return
        }
        try {
            val provider = OAuthProvider.newBuilder("google.com")
                .setScopes(listOf("email", "profile"))
                .addCustomParameter("prompt", "select_account")
                .build()
            a.startActivityForSignInWithProvider(activity, provider)
                .addOnSuccessListener { pending = null; current.ok() }
                .addOnFailureListener { e -> pending = null; current.fail(signInMessage(e)) }
        } catch (e: Exception) {
            pending = null
            current.fail(signInMessage(e))
        }
    }

    /** The resource only exists when the Google Services plugin runs; this project sets it by hand. */
    private fun webClientId(ctx: Context): String? {
        val fromResource = try {
            val id = ctx.resources.getIdentifier("default_web_client_id", "string", ctx.packageName)
            if (id == 0) null else ctx.getString(id).ifBlank { null }
        } catch (e: Exception) {
            null
        }
        return fromResource ?: Firebase.WEB_CLIENT_ID.ifBlank { null }
    }

    private fun note(msg: String) = Log.w("AdonAuth", msg)

    private fun toast(activity: Activity, msg: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(activity, msg, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private class Pending(val ok: () -> Unit, val fail: (String) -> Unit)

    @Volatile
    private var pending: Pending? = null

    private const val RC_GOOGLE = 0x6f6f

    /** A failed OAuth tab looks like a hang, so check connectivity before opening it. */
    private fun hasNetwork(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (e: Exception) {
        true
    }

    fun signOut(ctx: Context) {
        markOffline()
        auth?.signOut()
    }

    private fun signInMessage(e: Exception): String {
        val code = (e as? com.google.firebase.auth.FirebaseAuthException)?.errorCode ?: ""
        val raw = e.message ?: ""
        return when {
            e is FirebaseNetworkException || code.contains("NETWORK") -> "Tidak ada koneksi internet"
            code.contains("WEB_CONTEXT_CANCELED") || raw.contains("canceled", true) -> "Login dibatalkan"
            code.contains("WEB_CONTEXT_ALREADY_PRESENTED") -> "Jendela login masih terbuka"
            code.contains("OPERATION_NOT_ALLOWED") -> "Login Google belum diaktifkan di Firebase Console"
            code.contains("APP_NOT_AUTHORIZED") -> "Aplikasi belum diizinkan memakai login Google"
            code.contains("INVALID_CREDENTIAL") || code.contains("INVALID_IDP_RESPONSE") ->
                "Akun Google tidak valid, coba akun lain"
            code.contains("ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL") ->
                "Email ini sudah terdaftar dengan metode login lain"
            code.contains("USER_DISABLED") -> "Akun ini dinonaktifkan"
            code.contains("TOO_MANY_REQUESTS") -> "Terlalu banyak percobaan, coba lagi nanti"
            code.contains("API_NOT_AVAILABLE") -> "Google Play Services tidak tersedia di perangkat ini"
            raw.isNotBlank() -> raw
            else -> "Login gagal"
        }
    }

    /** Publishes this device to the registry; throttled so the 2 s UI tick cannot spam Firestore. */
    fun touch(serving: Boolean = RemoteService.instance != null) {
        if (dbBroken) return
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
            .addOnFailureListener { e ->
                Log.w(TAG, "touch failed", e)
                if (e is com.google.firebase.firestore.FirebaseFirestoreException &&
                    e.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.NOT_FOUND
                ) {
                    dbBroken = true
                }
            }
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
