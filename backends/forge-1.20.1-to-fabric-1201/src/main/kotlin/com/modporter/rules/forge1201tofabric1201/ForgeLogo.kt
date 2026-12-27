package com.modporter.rules.forge1201tofabric1201

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

/** Only root filenames inventoried without links can become a Fabric icon. Keep the original bytes. */
internal object ForgeLogo {
    val path = Regex("""src/main/resources/[A-Za-z0-9_-]+\.png""")

    // ImageIO alone ignores APNG chunks, some CRC errors and data after the last complete row.
    fun verify(bytes: ByteArray) {
        val input = ByteBuffer.wrap(bytes)
        require(bytes.size in 57..(8 * 1024 * 1024) && input.long == 0x89504e470d0a1a0aUL.toLong()) {
            "Expected a bounded PNG logo"
        }
        var size = 0
        var channels = 0
        var palette = 0
        val compressed = ByteArrayOutputStream()
        val seen = mutableSetOf<String>()
        while (true) {
            require(input.remaining() >= 12) { "Incomplete PNG logo" }
            val length = input.int
            require(length in 0..input.remaining() - 8) { "Invalid PNG chunk length" }
            val pos = input.position()
            val type = String(bytes, pos, 4, Charsets.US_ASCII)
            val data = pos + 4
            input.position(data + length)
            val crc = CRC32().apply { update(bytes, pos, length + 4) }
            require(input.int == crc.value.toInt()) { "Invalid PNG logo CRC" }
            require(size != 0 || type == "IHDR") { "Expected PNG header" }
            require(type == "IDAT" || type == "IEND" ||
                ("IDAT" !in seen && (type in setOf("tEXt", "iTXt") || seen.add(type)))) {
                "Duplicate or misplaced PNG logo chunk"
            }
            when (type) {
                "IHDR" -> {
                    require(length == 13)
                    size = input.getInt(data)
                    require(size in 1..2048 && input.getInt(data + 4) == size) { "Expected a square PNG logo up to 2048px" }
                    channels = when (bytes[data + 9].toInt()) {
                        2 -> 3
                        3 -> 1
                        6 -> 4
                        else -> error("Unsupported PNG logo color type")
                    }
                    require(bytes[data + 8].toInt() == 8 && (10..12).all { bytes[data + it].toInt() == 0 }) {
                        "Expected non-interlaced 8-bit PNG logo"
                    }
                }
                "PLTE" -> {
                    require(channels == 1 && length in 3..768 && length % 3 == 0)
                    palette = length / 3
                }
                "tRNS" -> require(length in 1..palette)
                "sRGB" -> require(length == 1 && bytes[data].toInt() in 0..3 && palette == 0)
                // Accept only the standard companion gamma for an already declared sRGB image.
                "gAMA" -> require(length == 4 && palette == 0 && "sRGB" in seen && input.getInt(data) == 45455) {
                    "Unsupported PNG logo gamma"
                }
                "pHYs" -> require(length == 9 && bytes[data + 8].toInt() in 0..1)
                "tEXt", "iTXt" -> {
                    val end = (data until data + length).firstOrNull { bytes[it].toInt() == 0 }
                    require(end != null && end - data in 1..79)
                    if (type == "iTXt") require(end + 4 < data + length && input.getShort(end + 1).toInt() == 0)
                }
                "IDAT" -> {
                    require(channels != 1 || palette > 0)
                    seen.add(type)
                    compressed.write(bytes, data, length)
                }
                "IEND" -> {
                    require(length == 0 && !input.hasRemaining() && compressed.size() > 0) { "Invalid PNG end" }
                    break
                }
                else -> error("Animated or unsupported PNG logo chunk")
            }
        }

        val inflater = Inflater()
        try {
            inflater.setInput(compressed.toByteArray())
            val expected = size * (1 + size * channels)
            val output = ByteArray(expected + 1)
            val count = inflater.inflate(output)
            require(count == expected && inflater.finished() && inflater.remaining == 0) { "Invalid PNG image stream" }
        } catch (_: DataFormatException) {
            error("Corrupt PNG image stream")
        } finally {
            inflater.end()
        }
        MemoryCacheImageInputStream(bytes.inputStream()).use { stream ->
            val reader = ImageIO.getImageReadersByFormatName("PNG").next()
            try {
                reader.setInput(stream, true, true)
                val image = reader.read(0)
                require(image.width == size && image.height == size)
                if (channels == 1) {
                    val raster = image.raster
                    for (y in 0 until size) for (x in 0 until size) {
                        require(raster.getSample(x, y, 0) < palette) { "Invalid PNG palette index" }
                    }
                }
            } finally {
                reader.dispose()
            }
        }
    }
}
