package com.altomedia.adon

/**
 * Screen-size decisions kept free of Android classes so plain JVM tests can check the bounds
 * that used to be hard-coded for one phone.
 */
object ScreenFit {
    /** Narrowest phone that still reads well with two game columns. */
    const val NARROW_WIDTH_DP = 340

    /** Tablet width where a third column stops looking empty. */
    const val WIDE_WIDTH_DP = 600

    fun columns(widthDp: Int): Int = if (widthDp >= WIDE_WIDTH_DP) 3 else 2

    fun sidePadding(widthDp: Int): Int = if (widthDp < NARROW_WIDTH_DP) 12 else 16
}
