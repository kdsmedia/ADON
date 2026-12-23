package com.altomedia.adon

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The watch may only speak when the owner is the one who has to act. A phone that is merely still
 * binding must never get a "turn it on again" reminder for a switch that is already on.
 */
class A11yWatchTest {

    @Test
    fun `switch on with nothing bound asks the owner`() {
        assertTrue(A11yWatch.needsOwner(enabled = true, connected = false))
    }

    @Test
    fun `a bound service is not a problem`() {
        assertFalse(A11yWatch.needsOwner(enabled = true, connected = true))
    }

    @Test
    fun `a switch the owner never flipped stays quiet`() {
        assertFalse(A11yWatch.needsOwner(enabled = false, connected = false))
        assertFalse(A11yWatch.needsOwner(enabled = false, connected = true))
    }
}
