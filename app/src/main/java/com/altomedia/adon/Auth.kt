package com.altomedia.adon

/** Who is allowed to open the control panel and manage every other account. */
object Auth {
    const val ADMIN_EMAIL = "appsidhanie@gmail.com"

    fun isAdmin(email: String?): Boolean = email?.trim()?.lowercase() == ADMIN_EMAIL
}
