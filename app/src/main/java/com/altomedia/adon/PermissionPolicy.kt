package com.altomedia.adon

/**
 * Decides which runtime permissions may still be requested.
 *
 * A permission is asked at most once, ever: once the user answered, the system dialog is never
 * shown for it again, and a granted permission never appears in `missing` in the first place.
 * Only permissions that are missing and have never been asked get a prompt, so a permission added
 * by an app update still gets its single ask.
 */
object PermissionPolicy {

    fun toAsk(missing: Collection<String>, asked: Set<String>): List<String> =
        missing.filterNot { it in asked }

    fun remember(asked: Set<String>, requested: Collection<String>): Set<String> =
        if (requested.isEmpty()) asked else asked + requested

    /**
     * The automatic batch runs at most once per installed version, so opening the app again never
     * repeats a prompt, while a version that adds a permission still gets its single ask. The
     * "Give" button is not limited by this; it asks whatever is still missing.
     */
    fun shouldAutoAsk(askable: Collection<String>, installedVersion: Int, lastAutoVersion: Int): Boolean =
        askable.isNotEmpty() && installedVersion > lastAutoVersion
}
