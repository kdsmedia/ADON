package com.altomedia.adon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceSettingsTest {

    @Test
    fun `missing node keeps the old behaviour`() {
        val settings = DeviceSettings.from(null)
        assertEquals(DeviceSettings.DEFAULT, settings)
        assertEquals(30_000L, settings.infoMs)
        assertEquals(300_000L, settings.backupMs)
        assertFalse(settings.wifiOnly)
        assertTrue(settings.sync.sms)
    }

    @Test
    fun `seconds are converted and clamped`() {
        val fast = DeviceSettings.from(mapOf("infoSeconds" to 5, "backupSeconds" to 1))
        assertEquals(10_000L, fast.infoMs)
        assertEquals(60_000L, fast.backupMs)

        val slow = DeviceSettings.from(mapOf("infoSeconds" to 99_999, "backupSeconds" to 99_999_999))
        assertEquals(3_600_000L, slow.infoMs)
        assertEquals(86_400_000L, slow.backupMs)
    }

    @Test
    fun `numbers arriving as strings still parse`() {
        val settings = DeviceSettings.from(mapOf("infoSeconds" to "60"))
        assertEquals(60_000L, settings.infoMs)
    }

    @Test
    fun `sync switches default to on and honour false`() {
        val settings = DeviceSettings.from(
            mapOf(
                "wifiOnly" to true,
                "sync" to mapOf("gallery" to false, "sms" to true),
            ),
        )
        assertTrue(settings.wifiOnly)
        assertFalse(settings.sync.gallery)
        assertTrue(settings.sync.sms)
        assertTrue(settings.sync.contacts)
        assertFalse(settings.sync.enabled("gallery"))
        assertTrue(settings.sync.enabled("location"))
    }

    @Test
    fun `r2 settings keep the worker url clean`() {
        val off = DeviceSettings.from(null)
        assertFalse(off.useR2)
        // A device that never received settings still knows the deployed worker.
        assertEquals(DEFAULT_R2_WORKER, off.r2Worker)

        val on = DeviceSettings.from(
            mapOf("useR2" to true, "r2Worker" to "  https://adon-media.example.workers.dev/  "),
        )
        assertTrue(on.useR2)
        assertEquals("https://adon-media.example.workers.dev", on.r2Worker)

        // A blank field in the panel means "use the bundled worker", not "disable uploads".
        val cleared = DeviceSettings.from(mapOf("useR2" to true, "r2Worker" to "   "))
        assertEquals(DEFAULT_R2_WORKER, cleared.r2Worker)
    }

    @Test
    fun `a malformed node falls back instead of throwing`() {
        val settings = DeviceSettings.from("bukan map")
        assertEquals(DeviceSettings.DEFAULT, settings)
    }
}
