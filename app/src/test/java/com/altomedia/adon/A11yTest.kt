package com.altomedia.adon

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The accessibility switch is a one-time promise to the owner: reading its state wrong makes the
 * panel either nag for a permission that is already on or stay quiet while the service is dead.
 */
class A11yTest {

    private val pkg = "com.altomedia.adon"
    private val cls = "com.altomedia.adon.RemoteService"

    @Test
    fun `finds the service among other enabled services`() {
        val list = "com.android.talkback/com.android.talkback.TalkBackService:$pkg/$cls"
        assertTrue(A11y.listed(list, pkg, cls))
    }

    @Test
    fun `accepts the relative class name android stores`() {
        assertTrue(A11y.listed("$pkg/.RemoteService", pkg, cls))
    }

    @Test
    fun `accepts the short class name`() {
        assertTrue(A11y.listed("$pkg/RemoteService", pkg, cls))
    }

    @Test
    fun `ignores another app using the same class name`() {
        assertFalse(A11y.listed("com.other.app/.RemoteService", pkg, cls))
    }

    @Test
    fun `empty or missing setting means the switch is off`() {
        assertFalse(A11y.listed(null, pkg, cls))
        assertFalse(A11y.listed("", pkg, cls))
        assertFalse(A11y.listed(":", pkg, cls))
    }

    @Test
    fun `survives the trailing colon android sometimes leaves`() {
        assertTrue(A11y.listed("$pkg/$cls:", pkg, cls))
    }
}
