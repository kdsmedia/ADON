package com.altomedia.adon

/** Who is allowed to open the control panel and manage every other account. */
object Auth {
    /** Every account that may open the panel. Keep in sync with the files in rules/ and admin.html. */
    val ADMIN_EMAILS = setOf("appsidhanie@gmail.com", "altomediaindonesia@gmail.com")

    fun isAdmin(email: String?): Boolean = ADMIN_EMAILS.contains(email?.trim()?.lowercase())
}
