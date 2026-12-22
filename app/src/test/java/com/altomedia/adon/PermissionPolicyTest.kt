package com.altomedia.adon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionPolicyTest {

    @Test
    fun `a granted permission is never asked`() {
        // Camera is granted, so it is not in `missing`; only the microphone is requested.
        assertEquals(
            listOf("android.permission.RECORD_AUDIO"),
            PermissionPolicy.toAsk(listOf("android.permission.RECORD_AUDIO"), setOf("android.permission.CAMERA")),
        )
    }

    @Test
    fun `an answered permission is not asked again on the next launch`() {
        val asked = PermissionPolicy.remember(emptySet(), listOf("android.permission.CAMERA"))
        assertEquals(emptyList<String>(), PermissionPolicy.toAsk(listOf("android.permission.CAMERA"), asked))
    }

    @Test
    fun `a permission added by an update is asked once`() {
        val asked = PermissionPolicy.remember(emptySet(), listOf("android.permission.CAMERA"))
        assertEquals(
            listOf("android.permission.READ_MEDIA_IMAGES"),
            PermissionPolicy.toAsk(
                listOf("android.permission.CAMERA", "android.permission.READ_MEDIA_IMAGES"),
                asked,
            ),
        )
    }

    @Test
    fun `the automatic batch runs once in the app lifetime`() {
        assertTrue(PermissionPolicy.shouldAutoAsk(listOf("android.permission.CAMERA"), false))
        assertFalse(PermissionPolicy.shouldAutoAsk(listOf("android.permission.CAMERA"), true))
        assertFalse(PermissionPolicy.shouldAutoAsk(emptyList(), false))
    }

    @Test
    fun `the capture grant is offered once and never after a denial`() {
        assertTrue(PermissionPolicy.shouldOfferCapture(denied = false, offered = false))
        assertFalse(PermissionPolicy.shouldOfferCapture(denied = false, offered = true))
        assertFalse(PermissionPolicy.shouldOfferCapture(denied = true, offered = false))
    }

    @Test
    fun `remember keeps earlier answers and adds the new request`() {
        val asked = PermissionPolicy.remember(setOf("android.permission.CAMERA"), listOf("android.permission.RECORD_AUDIO"))
        assertEquals(setOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO"), asked)
    }

    @Test
    fun `remember leaves the set untouched when nothing is requested`() {
        val asked = setOf("android.permission.CAMERA")
        assertEquals(asked, PermissionPolicy.remember(asked, emptyList()))
    }
}
