package com.modporter.rules.forge1122to1165

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Inflater
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Read-only PNG and metadata contract for a model-bound local sprite.
 * A uniform animation is one vertical run of square frames. Neither frame
 * order nor transparency, color data, timing or source bytes are rewritten.
 */
internal object ClientSprite {
    private const val IHDR = 0x49484452
    private const val IDAT = 0x49444154
    private const val IEND = 0x49454e44

    private fun cadence(metadata: ByteArray): Int {
        require(metadata.size in 1..4096) { "Unexpected animation metadata size" }
        val root = StockModelTextures.readLiteral(metadata.decodeToString(throwOnInvalidSequence = true))
        val animation = root["animation"]
        require(root.size == 1 && animation is JsonObject && animation.keys == setOf("frametime")) {
            "Expected only a uniform animation frametime"
        }
        val value = animation.getValue("frametime")
        require(value is JsonPrimitive && !value.isString) { "Expected a literal animation duration" }
        val time = value.content.toIntOrNull()
        require(time != null && time > 0 && time.toString() == value.content) { "Invalid animation duration" }
        return time
    }

    /** Return the number of decoded scanline bytes charged to the enclosing transaction. */
    fun verify(bytes: ByteArray, metadata: ByteArray?, budget: Int): Int {
        val time = metadata?.let(::cadence)
        val buf = ByteBuffer.wrap(bytes)
        require(buf.remaining() in 45..StockResourceFiles.FILE_LIMIT &&
            buf.long == 0x89504e470d0a1a0aUL.toLong()) { "Expected a bounded PNG sprite" }
        var height = 0
        var stride = 0
        var indexed = false
        var palette = false
        var alpha = false
        var data = false
        var ended = false
        var chunks = 0
        val payload = ByteArrayOutputStream()
        while (buf.remaining() >= 12) {
            val size = buf.int
            val start = buf.position()
            require(++chunks <= 128 && size in 0..(buf.remaining() - 8)) { "Truncated sprite chunk" }
            val kind = buf.int
            val offset = buf.position()
            buf.position(offset + size)
            val crc = CRC32().apply { update(bytes, start, size + 4) }
            require(crc.value.toInt() == buf.int) { "Invalid sprite checksum" }
            if (chunks == 1) require(kind == IHDR) { "Missing sprite header" }
            if (data && kind != IDAT) ended = true
            when (kind) {
                IHDR -> {
                    require(chunks == 1 && size == 13)
                    val side = buf.getInt(offset)
                    height = buf.getInt(offset + 4)
                    val channels = when (buf.getInt(offset + 8)) {
                        0x08020000 -> 3
                        0x08060000 -> 4
                        0x08030000 -> { indexed = true; 1 }
                        else -> error("Expected RGB8, RGBA8 or indexed8 samples")
                    }
                    require(side in 1..512 && side and (side - 1) == 0 && buf.get(offset + 12).toInt() == 0 &&
                        height in side..8192 && height % side == 0 && height * side <= 1024 * 1024) {
                        "Expected bounded non-interlaced square frames"
                    }
                    val count = height / side
                    if (time == null) require(count == 1) { "Vertical sprite requires animation metadata" }
                    else require(count in 2..256 && time <= Int.MAX_VALUE / count) {
                        "Expected a bounded vertical animation strip"
                    }
                    stride = side * channels + 1
                    require(stride * height <= budget) { "Sprite scanline budget exceeded" }
                }
                0x504c5445 -> { // PLTE: a full 8-bit table covers every possible decoded index.
                    require(indexed && !palette && !data && size == 256 * 3) { "Expected a full indexed palette" }
                    palette = true
                }
                0x74524e53 -> { // tRNS
                    require(palette && !alpha && !data && size in 1..256) { "Unexpected palette transparency" }
                    alpha = true
                }
                IDAT -> {
                    require(!ended && (!indexed || palette)) { "Split sprite data or missing palette" }
                    payload.write(bytes, offset, size)
                    data = true
                }
                IEND -> {
                    require(data && size == 0 && !buf.hasRemaining()) { "Unexpected end of sprite" }
                    return scanlines(payload.toByteArray(), stride, height)
                }
                0x73524742 -> require(!data && size == 1 && buf.get(offset).toInt() in 0..3) // sRGB
                0x67414d41 -> require(!data && size == 4 && buf.getInt(offset) > 0) // gAMA
                0x74455874, 0x69545874 -> { // tEXt / iTXt: retain only bounded uncompressed metadata.
                    require(size in 2..16384)
                    val end = offset + size
                    val split = (offset until end).firstOrNull { bytes[it].toInt() == 0 } ?: error("Missing PNG keyword")
                    require(split - offset in 1..79)
                    if (kind == 0x69545874) require(split + 4 < end && bytes[split + 1].toInt() == 0 &&
                        bytes[split + 2].toInt() == 0 && (split + 3 until end).count { bytes[it].toInt() == 0 } == 2)
                }
                // Ancillary attributes are not decoded or inflated here.
                0x70485973, 0x624b4744, 0x74494d45, 0x7a545874, 0x69434350 -> Unit
                else -> error("Unsupported PNG sprite chunk")
            }
        }
        error("Missing sprite end marker")
    }

    private fun scanlines(data: ByteArray, stride: Int, height: Int): Int {
        val limit = stride * height
        val output = ByteArray(limit + 1)
        val decoder = Inflater()
        try {
            decoder.setInput(data)
            val size = decoder.inflate(output)
            require(size == limit && decoder.finished() && decoder.remaining == 0 &&
                (0 until height).all { output[it * stride].toInt() in 0..4 }) { "Invalid sprite scanlines" }
        } finally {
            decoder.end()
        }
        return limit
    }
}
