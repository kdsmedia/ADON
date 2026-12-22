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
     * The automatic batch runs once in the app's lifetime, not once per version: the owner asked
     * for a single prompt, so an update never reopens the dialogs. The "Give" button is not
     * limited by this; it asks whatever is still missing.
     */
    fun shouldAutoAsk(askable: Collection<String>, batchDone: Boolean): Boolean =
        askable.isNotEmpty() && !batchDone

    /**
     * The screen-capture grant is optional (accessibility screenshots already show the screen), so
     * it is offered once by notification and never by a dialog. A denial, or an earlier offer,
     * ends the offer for good; only the Capture switch in the app can open the dialog after that.
     */
    fun shouldOfferCapture(denied: Boolean, offered: Boolean): Boolean =
        !denied && !offered
}
