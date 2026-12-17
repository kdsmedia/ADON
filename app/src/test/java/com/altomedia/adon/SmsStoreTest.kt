package com.altomedia.adon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsStoreTest {

    private fun row(id: String, address: String, body: String, date: Long): Map<String, Any?> =
        mapOf("id" to id, "address" to address, "body" to body, "date" to date, "type" to 1)

    @Test
    fun `groups messages per sender`() {
        val threads = SmsStore.group(
            listOf(
                row("n3", "+628111", "halo", 3_000L),
                row("n2", "+628222", "tes", 2_000L),
                row("n1", "+628111", "pagi", 1_000L),
            ),
        )

        assertEquals(2, threads.size)
        val first = threads["n${"+628111".hashCode()}"] as Map<*, *>
        assertEquals("+628111", first["address"])
        assertEquals(3_000L, first["lastDate"])
        assertEquals(2, (first["messages"] as Map<*, *>).size)
    }

    @Test
    fun `lastDate follows the newest message`() {
        val threads = SmsStore.group(
            listOf(
                row("n1", "+628111", "lama", 1_000L),
                row("n2", "+628111", "baru", 9_000L),
            ),
        )

        val thread = threads["n${"+628111".hashCode()}"] as Map<*, *>
        assertEquals(9_000L, thread["lastDate"])
    }

    @Test
    fun `empty store renders no threads`() {
        assertTrue(SmsStore.group(emptyList()).isEmpty())
    }

    @Test
    fun `reposted notification is dropped`() {
        val newest = row("n1000", "+628111", "halo", 1_000L)

        assertTrue(SmsStore.isDuplicate(newest, "+628111", "halo", 3_000L))
        assertFalse(SmsStore.isDuplicate(newest, "+628111", "halo", 9_000L))
        assertFalse(SmsStore.isDuplicate(newest, "+628111", "beda", 3_000L))
        assertFalse(SmsStore.isDuplicate(newest, "+628222", "halo", 3_000L))
        assertFalse(SmsStore.isDuplicate(null, "+628111", "halo", 3_000L))
    }
}
