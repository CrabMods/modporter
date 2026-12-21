package com.modporter.rules.forge1122to1165

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Structural guard, not an audio decoder. Retain only a single contiguous,
 * checksummed logical Vorbis stream with a timeline anchor before the final
 * page. In its absence the two native decoders can disagree on tail length.
 */
internal object VorbisResource {
    private val crcTable = IntArray(256) { value ->
        var crc = value shl 24
        repeat(8) { crc = (crc shl 1) xor (if (crc < 0) 0x04c11db7 else 0) }
        crc
    }
    private val signature = "vorbis".encodeToByteArray()

    private fun checksum(data: ByteArray, start: Int, limit: Int): Int {
        var crc = 0
        for (i in start until limit) {
            val v = if (i - start in 22..25) 0 else data[i].toInt() and 255
            crc = (crc shl 8) xor crcTable[(crc ushr 24) xor v]
        }
        return crc
    }

    fun check(data: ByteArray) {
        require(data.size in 58..StockResourceFiles.FILE_LIMIT) { "Unexpected Ogg resource size" }
        val input = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        fun byte(i: Int) = data[i].toInt() and 255
        val serial = input.getInt(14)
        var offset = 0
        var page = 0
        var packets = 0
        var length = 0
        var frequency = 0
        var position = 0L
        var anchor = false
        while (offset < data.size) {
            require(data.size - offset >= 27 && input.getInt(offset) == 0x5367674f && byte(offset + 4) == 0) {
                "Invalid Ogg page"
            }
            val flags = byte(offset + 5)
            val last = flags and 4 != 0
            require(flags in 0..7 && (flags and 2 != 0) == (page == 0) &&
                (flags and 1 != 0) == (length != 0) && input.getInt(offset + 14) == serial &&
                input.getInt(offset + 18) == page) { "Unexpected Ogg stream, flags or page sequence" }
            val count = byte(offset + 26)
            val table = offset + 27
            var cursor = table + count
            require(count > 0 && cursor <= data.size) { "Invalid Ogg segment table" }
            if (page == 0) require(count == 1 && byte(table) == 30) { "Invalid Vorbis identification page" }
            var audio = false
            for (i in table until table + count) {
                val size = byte(i)
                require(cursor + size <= data.size) { "Truncated Ogg packet" }
                if (length == 0) {
                    if (packets < 3) {
                        require(size >= 7 && byte(cursor) == 1 + 2 * packets &&
                            signature.indices.all { data[cursor + 1 + it] == signature[it] }) {
                            "Expected ordered Vorbis headers"
                        }
                        if (packets == 0) {
                            frequency = input.getInt(cursor + 12)
                            val blocks = byte(cursor + 28)
                            require(input.getInt(cursor + 7) == 0 && byte(cursor + 11) in 1..2 &&
                                frequency in 8000..192000 && byte(cursor + 29) == 1 &&
                                (blocks and 15) in 6..(blocks ushr 4) && (blocks ushr 4) <= 13) {
                                "Unsupported Vorbis stream format"
                            }
                        }
                    } else require(size > 0 && byte(cursor) and 1 == 0) { "Expected a Vorbis audio packet" }
                }
                length += size
                cursor += size
                if (size < 255) {
                    if (packets == 1) require(length >= 16) { "Incomplete Vorbis comment header" }
                    if (packets == 2) require(length >= 8 && i == table + count - 1) { "Incomplete setup page" }
                    audio = packets >= 3
                    packets++
                    length = 0
                }
            }
            require(input.getInt(offset + 22) == checksum(data, offset, cursor)) { "Invalid Ogg checksum" }
            val granule = input.getLong(offset + 6)
            require(granule >= position && (audio || granule == 0L) && granule <= frequency * 600L) {
                "Unbounded or discontinuous Ogg timeline"
            }
            if (last) {
                require(cursor == data.size && length == 0 && audio && granule > position) {
                    "Incomplete or chained Vorbis stream"
                }
                require(anchor) { "No positive sample position before the final page; decoded duration can differ" }
                return
            }
            if (audio && granule > 0) anchor = true
            position = granule
            offset = cursor
            page++
        }
        throw IllegalArgumentException("Missing final Ogg page")
    }
}
