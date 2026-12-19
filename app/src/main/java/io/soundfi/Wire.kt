package io.soundfi

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

internal object Wire {
    const val HELLO = 1
    const val REQUEST = 2
    const val REPLY = 3
    const val SEARCH = 4
    const val PART_BYTES = 87
    const val OVERHEAD = 9
    private const val MAX_PARTS = 13
    const val MAX_MESSAGE = PART_BYTES * MAX_PARTS
    const val MAX_QUERY = 256
    const val MAX_PAGE_TEXT = 4096
    private const val GZIP = 0x80

    data class Packet(val type: Int, val id: Int, val index: Int, val total: Int, val body: ByteArray)
    data class Page(val kind: Int, val body: ByteArray)

    fun packets(type: Int, id: Int, data: ByteArray): List<ByteArray> {
        val total = (data.size + PART_BYTES - 1) / PART_BYTES
        require(total in 1..MAX_PARTS)
        return List(total) { index ->
            val from = index * PART_BYTES
            val to = minOf(from + PART_BYTES, data.size)
            val buffer = ByteBuffer.allocate(to - from + OVERHEAD)
            buffer.put(type.toByte()).putShort(id.toShort()).put(index.toByte()).put(total.toByte())
            buffer.put(data, from, to - from)
            buffer.putInt(checksum(buffer.array(), buffer.position()))
            buffer.array()
        }
    }

    fun parse(data: ByteArray): Packet? {
        if (data.size !in (OVERHEAD + 1)..(OVERHEAD + PART_BYTES)) return null
        val buffer = ByteBuffer.wrap(data)
        val type = buffer.get().toInt() and 255
        val id = buffer.short.toInt() and 65535
        val index = buffer.get().toInt() and 255
        val total = buffer.get().toInt() and 255
        if (type !in HELLO..SEARCH || total !in 1..MAX_PARTS || index >= total) return null
        val body = ByteArray(data.size - OVERHEAD)
        buffer.get(body)
        if (buffer.int != checksum(data, data.size - 4)) return null
        return Packet(type, id, index, total, body)
    }

    class Assembly(total: Int) {
        private val parts = arrayOfNulls<ByteArray>(total)
        var bytes = 0
            private set
        var count = 0
            private set

        fun add(packet: Packet): ByteArray? {
            if (packet.total != parts.size || parts[packet.index] != null) return null
            parts[packet.index] = packet.body
            count++
            bytes += packet.body.size
            if (count != parts.size) return null
            val result = ByteArrayOutputStream(bytes)
            parts.forEach { result.write(checkNotNull(it)) }
            return result.toByteArray()
        }
    }

    fun packagePage(kind: Int, body: ByteArray): ByteArray {
        val buffer = ByteArrayOutputStream()
        GZIPOutputStream(buffer).use { it.write(body) }
        val compressed = buffer.toByteArray()
        return if (compressed.size < body.size) {
            byteArrayOf((kind or GZIP).toByte()) + compressed
        } else {
            byteArrayOf(kind.toByte()) + body
        }
    }

    fun unpackPage(data: ByteArray): Page {
        require(data.isNotEmpty())
        val flags = data[0].toInt() and 255
        val body = data.copyOfRange(1, data.size)
        val decoded = if (flags and GZIP != 0) {
            GZIPInputStream(body.inputStream()).use { readBounded(it, MAX_PAGE_TEXT) }
        } else {
            body
        }
        return Page(flags and 127, decoded)
    }

    fun utf8Prefix(bytes: ByteArray, limit: Int): ByteArray {
        if (bytes.size <= limit) return bytes
        var end = limit
        while (end > 0 && bytes[end].toInt() and 0xc0 == 0x80) end--
        return bytes.copyOf(end)
    }

    fun readBounded(input: java.io.InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(256)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return output.toByteArray()
            require(output.size() + count <= limit) { "Website exceeds the demo size limit." }
            output.write(buffer, 0, count)
        }
    }

    private fun checksum(data: ByteArray, length: Int): Int =
        CRC32().apply { update(data, 0, length) }.value.toInt()
}
