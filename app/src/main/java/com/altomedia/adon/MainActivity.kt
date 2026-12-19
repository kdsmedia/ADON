package com.altomedia.adon

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.Context
import android.content.ClipboardManager
import android.content.ComponentName
import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Environment
import android.util.Log
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.color.DynamicColors
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration
import java.util.Locale

class MainActivity : AppCompatActivity(), ArenaHost {

    companion object {
        /** Opening this activity with the flag lands on the panel settings instead of the arena. */
        const val EXTRA_SETTINGS = "settings"
    }

    private lateinit var prefs: Prefs
    private lateinit var swCapture: MaterialSwitch
    private var projectionAsked = false
    private lateinit var btnA11y: MaterialButton
    private lateinit var btnSms: MaterialButton
    private lateinit var btnBattery: MaterialButton
    private lateinit var btnAdmin: MaterialButton
    private val admin by lazy { ComponentName(this, AdminReceiver::class.java) }
    private val dpm by lazy { getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager }
    private lateinit var info: LinearLayout
    private var signingIn = false
    private lateinit var gameHost: FrameLayout
    private lateinit var rootHost: FrameLayout
    private var gameScreen: GameScreen? = null
    private var settingsRequested = false
    private var lastSyncError: String? = null
    private lateinit var loginBlock: View
    private lateinit var content: View
    private lateinit var adminSection: View
    private lateinit var adminList: LinearLayout
    private lateinit var usersCount: TextView
    private lateinit var usersEmpty: TextView
    private lateinit var blockedBanner: View
    private lateinit var accName: TextView
    private lateinit var accEmail: TextView
    private lateinit var roleNote: View
    private lateinit var connectCard: View
    private lateinit var serverSection: View
    private var usersReg: ListenerRegistration? = null
    private var selfReg: ListenerRegistration? = null
    private var shownBlocked: Boolean? = null
    private val authListener = FirebaseAuth.AuthStateListener { refreshAuth() }
    private val panelPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refresh()
        // Android silently drops the request once the user picks "don't allow" twice, so keep the
        // dialog coming back and switch it to the settings shortcut when that happens.
        if (missingPermissions().isNotEmpty()) {
            permAsked = true
            // Do not stop here: accessibility and notification access still need a reminder.
            ui.postDelayed({ ensurePermissions() }, 400)
        } else {
            dismissPermissionDialog()
            ui.postDelayed({ ensurePermissions() }, 400)
        }
    }
    private var permDialog: androidx.appcompat.app.AlertDialog? = null
    private var permAsked = false
    /** Access reminders already shown this session, so each one appears exactly once. */
    private val promptedGaps = mutableSetOf<String>()
    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { refresh(); ui.postDelayed(this, 2000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)
        settingsRequested = intent.getBooleanExtra(EXTRA_SETTINGS, false)
        gameHost = findViewById(R.id.gameHost)
        onBackPressedDispatcher.addCallback(this, backToArena)
        backToArena.isEnabled = true

        rootHost = findViewById(R.id.rootHost)
        // One place owns the system bars: the scroll view and the arena both live inside it,
        // so neither has to guess the status bar height (which OEM skins report differently).
        ViewCompat.setOnApplyWindowInsetsListener(rootHost) { v, ins ->
            // tappableElement is taller than the gesture handle on many skins, which is what
            // keeps the arena menu out of the system bar's swipe zone.
            val bars = ins.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.tappableElement(),
            )
            val ime = ins.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            ins
        }

        info = findViewById(R.id.info)
        btnA11y = findViewById(R.id.btnA11y)
        btnA11y.setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }

        btnSms = findViewById(R.id.btnSms)
        btnSms.setOnClickListener { showSmsOptions() }
        refreshSmsButton()

        btnBattery = findViewById(R.id.btnBattery)
        btnBattery.setOnClickListener { requestBattery() }

        // Android 9+ locks through accessibility; older versions need device admin
        btnAdmin = findViewById(R.id.btnAdmin)
        findViewById<View>(R.id.rowAdmin).visibility = if (Build.VERSION.SDK_INT >= 28) View.GONE else View.VISIBLE
        btnAdmin.setOnClickListener {
            startActivity(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Lets the web power button turn the screen off."))
        }

        swCapture = findViewById(R.id.swCapture)
        swCapture.setOnClickListener {
            if (swCapture.isChecked) startActivity(Intent(this, ProjectionActivity::class.java))
            else CaptureService.stop(this)
        }

        findViewById<MaterialSwitch>(R.id.swServer).apply {
            isChecked = prefs.enabled
            setOnCheckedChangeListener { _, on -> prefs.enabled = on; restart() }
        }
        findViewById<MaterialButton>(R.id.btnPin).setOnClickListener { prefs.newPin(); restart() }

        findViewById<TextView>(R.id.url).setOnClickListener {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("url", urls().firstOrNull() ?: ""))
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
        }

        val port = findViewById<EditText>(R.id.port)
        port.setText(String.format(Locale.US, "%d", prefs.port))
        port.setOnEditorActionListener { v, id, _ ->
            if (id == EditorInfo.IME_ACTION_DONE) { savePort(v as EditText); v.clearFocus() }
            false
        }
        port.setOnFocusChangeListener { v, has -> if (!has) savePort(v as EditText) }

        loginBlock = findViewById(R.id.loginBlock)
        content = findViewById(R.id.content)
        adminSection = findViewById(R.id.adminSection)
        adminList = findViewById(R.id.adminList)
        usersCount = findViewById(R.id.usersCount)
        usersEmpty = findViewById(R.id.usersEmpty)
        blockedBanner = findViewById(R.id.blockedBanner)
        accName = findViewById(R.id.accName)
        accEmail = findViewById(R.id.accEmail)
        roleNote = findViewById(R.id.roleNote)
        connectCard = findViewById(R.id.connectCard)
        serverSection = findViewById(R.id.serverSection)

        findViewById<View>(R.id.btnGoogle).setOnClickListener { startGoogleSignIn() }
        findViewById<MaterialButton>(R.id.btnSignOut).setOnClickListener { confirmSignOut() }
        findViewById<MaterialButton>(R.id.btnPerms).setOnClickListener { askPanelPermissions() }

        try {
            FirebaseAuth.getInstance().addAuthStateListener(authListener)
        } catch (e: IllegalStateException) {
            showLoginError(e.message ?: "Firebase is not configured")
        }
    }

    private val backToArena = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            val screen = gameScreen
            if (gameHost.isVisible) {
                if (screen != null && screen.handleBack()) return
                finish()
            } else if (Cloud.user == null) {
                finish()
            } else {
                showGame()
            }
        }
    }

    override fun onDestroy() {
        gameScreen?.release()
        dismissPermissionDialog()
        super.onDestroy()
        try {
            FirebaseAuth.getInstance().removeAuthStateListener(authListener)
        } catch (_: IllegalStateException) {
        }
        usersReg?.remove(); usersReg = null
        selfReg?.remove(); selfReg = null
    }

    private fun showLoginError(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun startGoogleSignIn() {
        if (signingIn || isFinishing || isDestroyed) return
        setSigningIn(true)
        Cloud.signIn(
            this,
            onError = { msg ->
                setSigningIn(false)
                if (!isFinishing && !isDestroyed) showLoginError(msg)
            },
            onSuccess = { setSigningIn(false) },
        )
    }

    private fun setSigningIn(busy: Boolean) {
        signingIn = busy
        if (isFinishing || isDestroyed) return
        findViewById<View>(R.id.loginProgress).isVisible = busy
        findViewById<View>(R.id.btnGoogle).isEnabled = !busy
        findViewById<View>(R.id.btnGoogle).alpha = if (busy) 0.5f else 1f
        ui.removeCallbacks(signInWatchdog)
        // If the OAuth tab is killed without a callback the button must not stay disabled.
        if (busy) ui.postDelayed(signInWatchdog, 180_000)
    }

    private val signInWatchdog = Runnable { setSigningIn(false) }

    /** After sign-in the app becomes the native arena; settings stay in this activity. */
    private fun showGame() {
        if (Cloud.user == null) return
        settingsRequested = false
        val screen = gameScreen ?: GameScreen(this).also {
            gameScreen = it
            gameHost.addView(
                it.view(),
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        screen.refresh()
        rootHost.background = Arena.gradient(Arena.BG_TOP, Arena.BG_BOTTOM, 0)
        systemBarsLight(false)
        gameHost.isVisible = true
        findViewById<View>(R.id.root).isVisible = false
    }

    /** The arena is dark, so the bar icons have to turn light; the panel follows the theme. */
    private fun systemBarsLight(light: Boolean) {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }

    private fun nightMode(): Boolean =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** Login and settings share the same themed chrome. */
    private fun showPanel() {
        rootHost.background = null
        systemBarsLight(!nightMode())
        gameHost.isVisible = false
        findViewById<View>(R.id.root).isVisible = true
    }

    private fun showLoginScreen() = showPanel()

    override val arenaContext: Context get() = this

    override val isAdmin: Boolean get() = Cloud.isAdmin

    override val accountEmail: String? get() = Cloud.user?.email

    override fun arenaString(res: Int): String = getString(res)

    override fun signOut() = confirmSignOut()

    /** Hides the arena so the panel settings can take over; back returns to the game. */
    override fun showSettings() {
        settingsRequested = true
        showPanel()
    }

    override fun showAppInfo() = openAppInfo()

    private fun confirmSignOut() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sign_out_confirm_title)
            .setMessage(R.string.sign_out_confirm_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.sign_out) { _, _ ->
                settingsRequested = false
                gameScreen?.release()
                gameScreen = null
                gameHost.removeAllViews()
                Bridge.stop()
                SyncService.stop(this)
                Cloud.signOut(this)
                RemoteService.instance?.applyConfig()
            }
            .show()
    }

    private fun refreshAuth() {
        val user = Cloud.user
        if (user == null) {
            loginBlock.visibility = View.VISIBLE
            content.visibility = View.GONE
            adminList.removeAllViews()
            usersReg?.remove(); usersReg = null
            selfReg?.remove(); selfReg = null
            showLoginScreen()
            return
        }
        loginBlock.visibility = View.GONE
        content.visibility = View.VISIBLE
        if (settingsRequested) showPanel() else showGame()
        accName.text = user.displayName ?: (user.email ?: "")
        accEmail.text = user.email
        val admin = Cloud.isAdmin
        adminSection.visibility = if (admin) View.VISIBLE else View.GONE
        // Only the admin account gets the control panel: the server stays off for everyone else.
        roleNote.visibility = if (admin) View.GONE else View.VISIBLE
        connectCard.visibility = if (admin) View.VISIBLE else View.GONE
        serverSection.visibility = if (admin) View.VISIBLE else View.GONE
        if (Cloud.isAdmin && usersReg == null) {
            usersReg = Cloud.watchUsers(
                { rows -> renderUsers(rows) },
                { msg -> usersEmpty.text = msg; usersEmpty.visibility = View.VISIBLE },
            )
        }
        if (selfReg == null) {
            selfReg = Cloud.watchSelf { onBlockChanged() }
        }
        Bridge.onError = { msg ->
            runOnUiThread {
                if (msg != lastSyncError) {
                    lastSyncError = msg
                    Toast.makeText(this, getString(R.string.sync_failed, msg), Toast.LENGTH_LONG).show()
                }
            }
        }
        Cloud.touch()
        Bridge.start(this)
        // Data langsung dikirim ke panel begitu login, lalu dijaga oleh service.
        Bridge.backup()
        SyncService.start(this)
        ui.postDelayed({ ensurePermissions() }, 200)
        refreshSmsButton()
    }

    private fun smsReadGranted(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS) ==
            PackageManager.PERMISSION_GRANTED

    private fun notificationAccessGranted(): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)

    private fun refreshSmsButton() {
        btnSms.text = when {
            smsReadGranted() -> getString(R.string.sms_state_full)
            notificationAccessGranted() -> getString(R.string.sms_state_notif)
            else -> getString(R.string.sms_state_off)
        }
    }

    private fun showSmsOptions() {
        val message = when {
            smsReadGranted() -> R.string.sms_body_full
            notificationAccessGranted() -> R.string.sms_body_notif
            else -> R.string.sms_body_off
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.permission_sms)
            .setMessage(message)
            .setPositiveButton(R.string.sms_notif_action) { _, _ ->
                runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                ui.postDelayed({ refreshSmsButton() }, 500)
            }
            .setNegativeButton(R.string.sms_ask) { _, _ ->
                panelPermissions.launch(
                    arrayOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS),
                )
            }
            .setNeutralButton(R.string.perm_recheck) { _, _ -> refreshSmsButton() }
            .show()
    }

    private fun requiredPermissions(): List<String> {
        val wanted = mutableListOf(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
        )
        if (Build.VERSION.SDK_INT >= 33) {
            wanted += Manifest.permission.POST_NOTIFICATIONS
            wanted += Manifest.permission.READ_MEDIA_IMAGES
            wanted += Manifest.permission.READ_MEDIA_VIDEO
        } else {
            wanted += Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return wanted
    }

    private fun missingPermissions(): List<String> = requiredPermissions().filter {
        ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
    }

    private fun askPanelPermissions() {
        val missing = missingPermissions()
        if (missing.isEmpty()) return
        permAsked = true
        val asked = prefs.permAsked
        // Each permission is asked exactly once, ever. Android stops showing the dialog after a
        // permanent denial, and re-asking while a rationale exists made the app demand permission
        // again on every launch — which is what looked like the camera asking every time.
        val askable = missing.filter { it !in asked }
        if (askable.isEmpty()) {
            if (!prefs.permGuideShown) {
                prefs.permGuideShown = true
                showPermissionGuide()
            }
            return
        }
        prefs.permAsked = asked + askable
        panelPermissions.launch(askable.toTypedArray())
    }

    /** Shown once, when the remaining permissions can only be granted from the system settings. */
    private fun showPermissionGuide() {
        if (permDialog?.isShowing == true) return
        val names = missingPermissions().joinToString("\n") { "• " + permLabel(it) }
        permDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.perm_title)
            .setMessage("Izin berikut dimatikan. Aktifkan sekali dari pengaturan aplikasi, setelah itu tidak akan ditanya lagi:\n\n$names")
            .setPositiveButton(R.string.perm_settings) { _, _ ->
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()),
                    )
                }
            }
            .setNegativeButton(R.string.perm_later, null)
            .show()
    }

    private fun permLabel(permission: String): String = when (permission) {
        Manifest.permission.CAMERA -> "Kamera"
        Manifest.permission.RECORD_AUDIO -> "Mikrofon"
        Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS -> "Kontak"
        Manifest.permission.READ_CALL_LOG -> "Log panggilan"
        Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS -> "SMS"
        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION -> "Lokasi"
        Manifest.permission.POST_NOTIFICATIONS -> "Notifikasi"
        Manifest.permission.READ_MEDIA_IMAGES -> "Foto"
        Manifest.permission.READ_MEDIA_VIDEO -> "Video"
        Manifest.permission.READ_EXTERNAL_STORAGE -> "Penyimpanan"
        else -> permission.substringAfterLast('.')
    }

    /**
     * Blocks the app with a dialog until every panel permission is granted. Called on open, on
     * resume and after each system prompt, so a denial only postpones it.
     */
    /**
     * The app opens straight into the game, so permissions are handled without a settings page:
     * the runtime prompts appear once per launch, and the switches Android only grants from the
     * system screens get one reminder that the player can dismiss.
     */
    private fun ensurePermissions() {
        if (isFinishing || isDestroyed) return
        if (Cloud.user == null) return
        if (missingPermissions().isNotEmpty() && !permAsked) {
            askPanelPermissions()
            return
        }
        if (permDialog?.isShowing == true) return
        // One system screen at a time: granting it makes the next one show up on resume.
        val next = when {
            !hasAllFiles() -> "files" to getString(R.string.perm_files_row)
            !a11yEnabled() -> "a11y" to getString(R.string.permission_accessibility)
            !notificationAccessGranted() -> "notif" to getString(R.string.sms_notif_action)
            Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls() ->
                "install" to getString(R.string.perm_install_row)
            else -> null
        }
        if (next == null) {
            dismissPermissionDialog()
            return
        }
        if (next.first in promptedGaps) return
        promptedGaps += next.first
        val message = "• ${next.second}\n\n" + getString(R.string.perm_guide_tail)
        permDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.perm_title)
            .setMessage(message)
            .setCancelable(true)
            .setPositiveButton(R.string.perm_settings) { _, _ -> openSetting(next.first) }
            .setNeutralButton(R.string.perm_later, null)
            .show()
    }

    /** Opens the system screen that grants one specific access. */
    private fun openSetting(key: String) {
        when (key) {
            "files" -> openAllFilesSettings()
            "a11y" -> openAccessibilityHelp()
            "notif" -> runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            // String literal keeps the API 26 constant out of the dex on older devices.
            "install" -> runCatching {
                startActivity(
                    Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES", "package:$packageName".toUri()),
                )
            }
        }
    }

    /**
     * Android hides the accessibility switch for sideloaded apps behind "restricted settings", so
     * sending the user straight to that screen leaves them with a greyed out toggle.
     */
    private fun openAccessibilityHelp() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.a11y_blocked_title)
            .setMessage(R.string.a11y_blocked_message)
            .setPositiveButton(R.string.a11y_open_app_info) { _, _ -> openAppInfo() }
            .setNeutralButton(R.string.a11y_open_settings) { _, _ ->
                runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }
            .setNegativeButton(R.string.perm_later, null)
            .show()
    }

    private fun openAppInfo() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()),
            )
        }
    }

    private fun dismissPermissionDialog() {
        permDialog?.dismiss()
        permDialog = null
    }

    private fun hasAllFiles(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    private fun openAllFilesSettings() {
        if (Build.VERSION.SDK_INT < 30) {
            panelPermissions.launch(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE))
            return
        }
        try {
            startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:$packageName".toUri()),
            )
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    private fun panelPermissionsGranted(): Boolean = missingPermissions().isEmpty() && hasAllFiles()

    private fun onBlockChanged() {
        blockedBanner.visibility = if (Cloud.blocked) View.VISIBLE else View.GONE
        if (shownBlocked != Cloud.blocked) {
            shownBlocked = Cloud.blocked
            RemoteService.instance?.applyConfig()
        }
    }

    private fun renderUsers(rows: List<UserRow>) {
        val online = rows.count { it.online }
        usersCount.text = resources.getQuantityString(R.plurals.users_count, rows.size, rows.size, online)
        usersEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        adminList.removeAllViews()
        rows.forEach { adminList.addView(userRowView(it)) }
    }

    private fun userRowView(u: UserRow): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
            isClickable = true
            setOnClickListener { showUserDialog(u) }
        }
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(getColor(if (u.online) R.color.ok else R.color.bad))
            }
        }
        box.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(12) })

        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = buildString {
                append(u.name.ifEmpty { u.email })
                if (u.isAdmin) append(" · ").append(getString(R.string.user_admin_badge))
                if (u.blocked) append(" · ").append(getString(R.string.user_blocked))
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(attr(com.google.android.material.R.attr.colorOnSurface))
        })
        texts.addView(TextView(this).apply {
            text = u.email
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(attr(com.google.android.material.R.attr.colorOnSurfaceVariant))
        })
        val meta = listOfNotNull(
            u.model.takeIf { it.isNotBlank() },
            u.android.takeIf { it.isNotBlank() }?.let { "Android $it" },
            if (u.online) getString(R.string.user_online) else lastSeen(u.lastSeen),
            getString(R.string.user_serving).takeIf { u.serving },
        ).joinToString(" · ")
        texts.addView(TextView(this).apply {
            text = meta
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(attr(com.google.android.material.R.attr.colorOnSurfaceVariant))
        })
        box.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        box.addView(MaterialButton(this).apply {
            setText(R.string.action_manage)
            setOnClickListener { showUserDialog(u) }
        })
        return box
    }

    private fun lastSeen(ms: Long): String =
        if (ms <= 0L) getString(R.string.user_never_seen)
        else getString(
            R.string.user_last_seen,
            DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
        )

    private fun showUserDialog(u: UserRow) {
        val details = buildString {
            append(u.email).append('\n')
            if (u.model.isNotBlank()) append(u.model).append('\n')
            if (u.android.isNotBlank()) append("Android ").append(u.android).append('\n')
            append(if (u.online) getString(R.string.user_online) else lastSeen(u.lastSeen))
            if (u.blocked) append(" · ").append(getString(R.string.user_blocked))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(u.name.ifEmpty { u.email })
            .setMessage(details)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.action_delete) { _, _ -> confirmDelete(u) }
            .setPositiveButton(if (u.blocked) R.string.action_unblock else R.string.action_block) { _, _ ->
                Cloud.setBlocked(u.uid, !u.blocked)
            }
            .show()
    }

    private fun confirmDelete(u: UserRow) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_user_title)
            .setMessage(getString(R.string.delete_user_message, u.email))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.action_delete) { _, _ -> Cloud.deleteUser(u.uid) }
            .show()
    }

    private fun attr(res: Int): Int {
        val tv = TypedValue()
        theme.resolveAttribute(res, tv, true)
        return if (tv.resourceId != 0) ContextCompat.getColor(this, tv.resourceId) else tv.data
    }

    private fun dp(n: Int): Int = (n * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        ui.removeCallbacks(tick)
        ui.post(tick)
        ui.postDelayed({ ensurePermissions() }, 250)
        ui.postDelayed({ askProjectionOnce() }, 700)
    }

    /**
     * The panel needs a capture session to exist before it can stream, and Android only allows the
     * consent dialog to be started from a visible activity. Asking once when the app opens leaves
     * the phone on standby, so the panel can project later without touching it.
     */
    private fun askProjectionOnce() {
        if (projectionAsked || isFinishing || isDestroyed) return
        if (Cloud.user == null) return
        if (CaptureService.instance != null) return
        if (permDialog?.isShowing == true) return
        projectionAsked = true
        startActivity(Intent(this, ProjectionActivity::class.java))
    }

    override fun onPause() { super.onPause(); ui.removeCallbacks(tick) }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        Cloud.handleSignInResult(this, requestCode, resultCode, data)
    }

    private fun savePort(et: EditText) {
        val p = et.text.toString().toIntOrNull()
        if (p == null || p !in 1024..65535) {
            et.setText(String.format(Locale.US, "%d", prefs.port))
            Toast.makeText(this, "Port: 1024–65535", Toast.LENGTH_SHORT).show()
        } else if (p != prefs.port) { prefs.port = p; restart() }
    }

    private fun restart() {
        RemoteService.instance?.applyConfig()
        refresh()
    }

    private fun urls() = Prefs.localIps().map { "http://$it:${prefs.port}" }

    private fun a11yEnabled(): Boolean {
        val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, RemoteService::class.java)
        return s.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun batteryOk() =
        (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

    @SuppressLint("BatteryLife")
    private fun requestBattery() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:$packageName".toUri()))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun refresh() {
        val svc = RemoteService.instance
        Cloud.touch()
        val a11y = a11yEnabled()
        val running = svc?.running == true
        val (status, ok) = when {
            !a11y -> "Inactive" to false
            !prefs.enabled -> "Server off" to false
            !running -> (RemoteService.lastError?.let { "Port busy" } ?: "Starting") to false
            else -> (if (svc!!.clientCount > 0) "${svc.clientCount} connected" else "Ready") to true
        }
        val relay = when {
            !a11y -> "relay butuh aksesibilitas"
            RemoteService.relayState == "on" -> "relay aktif"
            RemoteService.relayError != null -> "relay: ${RemoteService.relayError}"
            else -> "relay mati"
        }
        val standby = if (CaptureService.instance != null) " · standby" else ""
        findViewById<TextView>(R.id.status).text = "$status · $relay$standby"
        findViewById<View>(R.id.dot).background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(getColor(if (ok) R.color.ok else R.color.bad))
        }

        findViewById<TextView>(R.id.url).text = urls().firstOrNull() ?: "No network"
        findViewById<TextView>(R.id.pin).text = prefs.pin

        btnA11y.text = if (a11y) "On" else "Enable"
        btnA11y.isEnabled = !a11y
        swCapture.isChecked = CaptureService.instance != null
        val bat = batteryOk()
        btnBattery.text = if (bat) "On" else "Allow"
        btnBattery.isEnabled = !bat

        val perms = panelPermissionsGranted()
        findViewById<MaterialButton>(R.id.btnPerms).apply {
            text = if (perms) "On" else "Give"
            isEnabled = !perms
        }

        val adm = dpm.isAdminActive(admin)
        btnAdmin.text = if (adm) "On" else "Allow"
        btnAdmin.isEnabled = !adm

        fillInfo()
    }

    private fun fillInfo() {
        val rows = ArrayList<Pair<String, String>>()
        rows += "Model" to "${Build.MANUFACTURER} ${Build.MODEL}"
        rows += "Android" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        rows += "Security patch" to Build.VERSION.SECURITY_PATCH
        rows += "CPU" to "${Build.SUPPORTED_ABIS.firstOrNull() ?: "?"} · ${Runtime.getRuntime().availableProcessors()} cores"

        registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { b ->
            val lvl = b.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val chg = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            rows += "Battery" to "$lvl%${if (chg) " · charging" else ""} · ${b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0}°C"
        }
        val mi = ActivityManager.MemoryInfo().also { (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it) }
        rows += "RAM" to "${gb(mi.totalMem - mi.availMem)} / ${gb(mi.totalMem)}"
        val st = StatFs(Environment.getDataDirectory().path)
        rows += "Storage" to "${gb(st.totalBytes - st.availableBytes)} / ${gb(st.totalBytes)}"
        val sz = DeviceInfo.screenSize(this)
        rows += "Display" to "${sz.x}×${sz.y} · ${resources.displayMetrics.densityDpi} dpi"
        rows += "IP" to (Prefs.localIps().joinToString(", ").ifEmpty { "—" })
        rows += "Panel" to when {
            !Cloud.isAdmin -> "admin only"
            Bridge.running -> "connected"
            else -> Bridge.lastError ?: "offline"
        }
        rows += "Uptime" to uptime(SystemClock.elapsedRealtime() / 1000)

        // Reuse rows to avoid re-inflating every tick
        while (info.childCount < rows.size) info.addView(row())
        rows.forEachIndexed { i, (k, v) ->
            val r = info.getChildAt(i) as LinearLayout
            (r.getChildAt(0) as TextView).text = k
            (r.getChildAt(1) as TextView).text = v
        }
    }

    private fun row(): LinearLayout {
        val d = resources.displayMetrics.density
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
            addView(TextView(this@MainActivity).apply {
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                setTextColor(getColor(android.R.color.darker_gray))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(this@MainActivity).apply {
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                gravity = Gravity.END
            }, LinearLayout.LayoutParams(0, -2, 1.6f))
        }
    }

    private fun gb(b: Long) = if (b >= 1_000_000_000) "%.1f GB".format(b / 1e9) else "${b / 1_000_000} MB"

    private fun uptime(s: Long): String {
        val d = s / 86400; val h = s % 86400 / 3600; val m = s % 3600 / 60
        return (if (d > 0) "${d}d " else "") + "${h}h ${m}m"
    }
}
