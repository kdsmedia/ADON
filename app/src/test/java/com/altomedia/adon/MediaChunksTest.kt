package com.altomedia.adon

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class MediaChunksTest {

    private fun tempFile(bytes: ByteArray): File =
        File.createTempFile("chunk", ".bin").apply {
            writeBytes(bytes)
            deleteOnExit()
        }

    @Test
    fun `the chunk count rounds up`() {
        assertEquals(0, MediaChunks.count(0))
        assertEquals(1, MediaChunks.count(1))
        assertEquals(1, MediaChunks.count(MediaChunks.SIZE.toLong()))
        assertEquals(2, MediaChunks.count(MediaChunks.SIZE.toLong() + 1))
        assertEquals(40, MediaChunks.count(MediaChunks.SIZE.toLong() * 40))
    }

    @Test
    fun `the slices rebuild the original file in order`() {
        val source = ByteArray(MediaChunks.SIZE * 2 + 517) { (it % 251).toByte() }
        val collected = ArrayList<Byte>()
        var slices = 0
        MediaChunks.split(tempFile(source)) { index, bytes, length ->
            assertEquals(slices, index)
            slices++
            for (i in 0 until length) collected += bytes[i]
        }
        assertEquals(3, slices)
        assertArrayEquals(source, collected.toByteArray())
    }

    @Test
    fun `a slice never exceeds the transport size`() {
        val source = ByteArray(MediaChunks.SIZE * 3) { 7 }
        MediaChunks.split(tempFile(source)) { _, _, length ->
            assert(length in 1..MediaChunks.SIZE)
        }
    }

    @Test
    fun `an empty file yields no slices`() {
        var slices = 0
        MediaChunks.split(tempFile(ByteArray(0))) { _, _, _ -> slices++ }
        assertEquals(0, slices)
    }
}
