package com.vvtool.vitremote

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceInfoTest {

    @Test
    fun `encodes every value type as valid JSON`() {
        val json = DeviceInfo.toJson(
            linkedMapOf<String, Any?>(
                "t" to "info",
                "model" to "Samsung SM-J710F",
                "sdk" to 37,
                "charging" to true,
                "battery" to -1,
                "ramTotal" to 3_000_000_000L,
                "batTemp" to 31.5,
                "missing" to null,
            )
        )
        assertEquals(
            "{\"t\":\"info\",\"model\":\"Samsung SM-J710F\",\"sdk\":37,\"charging\":true," +
                "\"battery\":-1,\"ramTotal\":3000000000,\"batTemp\":31.5,\"missing\":null}",
            json
        )
    }

    @Test
    fun `escapes the characters that would break the message`() {
        assertEquals("{\"m\":\"A\\\"B\"}", DeviceInfo.toJson(mapOf("m" to "A\"B")))
        assertEquals("{\"m\":\"a\\\\b\"}", DeviceInfo.toJson(mapOf("m" to "a\\b")))
        // Control characters become \uXXXX so the message stays one line and parseable
        assertEquals(
            "{\"m\":\"a" + "\\u000a" + "b" + "\\u0009" + "c\"}",
            DeviceInfo.toJson(mapOf("m" to "a\nb\tc"))
        )
    }

    @Test
    fun `keeps unicode text untouched`() {
        assertEquals("{\"m\":\"Halo \u2713 \u65e5\u672c\u8a9e\"}", DeviceInfo.toJson(mapOf("m" to "Halo \u2713 \u65e5\u672c\u8a9e")))
    }
}
