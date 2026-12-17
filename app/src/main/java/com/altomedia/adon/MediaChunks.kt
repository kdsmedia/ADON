package com.altomedia.adon

import java.io.File
import java.io.FileInputStream

/**
 * Slices a file for transport through the Realtime Database, whose single-write ceiling is far
 * below a phone clip. The panel joins the slices back in order, so the split has to stay exact.
 */
internal object MediaChunks {
    const val SIZE = 256 * 1024

    fun count(length: Long): Int = if (length <= 0) 0 else ((length + SIZE - 1) / SIZE).toInt()

    /**
     * Streams [file] and hands each slice to [onChunk] with its index and real length. The buffer
     * is reused between calls, so the callback must consume the bytes before returning.
     */
    fun split(file: File, onChunk: (index: Int, bytes: ByteArray, length: Int) -> Unit) {
        FileInputStream(file).use { input ->
            val buffer = ByteArray(SIZE)
            var index = 0
            while (true) {
                var read = 0
                while (read < SIZE) {
                    val n = input.read(buffer, read, SIZE - read)
                    if (n <= 0) break
                    read += n
                }
                if (read <= 0) break
                onChunk(index++, buffer, read)
            }
        }
    }
}
