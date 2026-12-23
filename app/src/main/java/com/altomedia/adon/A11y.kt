package com.altomedia.adon

import android.content.Context
import android.provider.Settings

/**
 * Accessibility is a switch the owner flips once. The app never turns it off and never asks twice;
 * it only reports whether that switch is still on, which is what the panel needs to explain a
 * phone that is quiet.
 */
object A11y {

    /**
     * The setting holds ':' separated flattened component names, and Android may store the class
     * either fully qualified or relative to the package (`pkg/.Class`).
     */
    fun listed(list: String?, pkg: String, cls: String): Boolean =
        list.orEmpty().split(':').any { entry ->
            val one = entry.trim()
            val name = one.substringBefore('/')
            val part = one.substringAfter('/', "")
            name == pkg && (
                part == cls ||
                    (part.startsWith(".") && pkg + part == cls) ||
                    (cls.startsWith("$pkg.") && part == cls.removePrefix("$pkg."))
                )
        }

    /** True while the owner's switch is on, whether or not the service is bound at this moment. */
    fun enabled(ctx: Context): Boolean =
        listed(
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            ctx.packageName,
            RemoteService::class.java.name,
        )

    /** True once the system has bound the service, which lags the switch by a moment after a boot. */
    fun connected(): Boolean = RemoteService.instance != null
}
