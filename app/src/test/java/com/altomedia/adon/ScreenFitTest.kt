package com.altomedia.adon

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenFitTest {

    @Test
    fun `phones keep two game columns`() {
        assertEquals(2, ScreenFit.columns(320))
        assertEquals(2, ScreenFit.columns(360))
        assertEquals(2, ScreenFit.columns(411))
        assertEquals(2, ScreenFit.columns(599))
    }

    @Test
    fun `tablets and landscape get a third column`() {
        assertEquals(3, ScreenFit.columns(600))
        assertEquals(3, ScreenFit.columns(800))
    }

    @Test
    fun `gutters shrink on very narrow screens`() {
        assertEquals(12, ScreenFit.sidePadding(320))
        assertEquals(12, ScreenFit.sidePadding(339))
        assertEquals(16, ScreenFit.sidePadding(340))
        assertEquals(16, ScreenFit.sidePadding(412))
    }
}
