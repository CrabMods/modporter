package com.modporter.rules.neoforge1211to2612

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.GZIPOutputStream

/**
 * 1.21.1 loaded `gameteststructures/<path>.snbt` through `NbtUtils.snbtToStructure` (TagParser.parseTag, then
 * unpackStructureTemplate). 26.1.2 resource templates are binary `data/<ns>/structure/<path>.nbt` read without
 * that unpack step (TemplateSource.load(..., asText = false)). This converts one text template into the exact
 * compound 1.21.1 handed to StructureTemplate.load, written as gzip binary NBT. Any input the 1.21.1 parser or
 * unpacker rejected, or logged as broken game data, is refused instead of guessed.
 */
internal object Neo2612LegacyStructureSnbt {
    sealed interface Tag { val id: Int }
    data class ByteTag(val value: Byte) : Tag { override val id = 1 }
    data class ShortTag(val value: Short) : Tag { override val id = 2 }
    data class IntTag(val value: Int) : Tag { override val id = 3 }
    data class LongTag(val value: Long) : Tag { override val id = 4 }
    data class FloatTag(val value: Float) : Tag { override val id = 5 }
    data class DoubleTag(val value: Double) : Tag { override val id = 6 }
    class ByteArrayTag(val value: ByteArray) : Tag { override val id = 7 }
    data class StringTag(val value: String) : Tag { override val id = 8 }
    class ListTag(val values: MutableList<Tag> = mutableListOf()) : Tag {
        override val id = 9
        val elementType: Int get() = values.firstOrNull()?.id ?: 0
    }
    class CompoundTag(val entries: LinkedHashMap<String, Tag> = linkedMapOf()) : Tag { override val id = 10 }
    class IntArrayTag(val value: IntArray) : Tag { override val id = 11 }
    class LongArrayTag(val value: LongArray) : Tag { override val id = 12 }

    /** The binary resource for one 1.21.1 test-structure SNBT file. */
    fun convert(snbt: String): ByteArray = write(unpackStructureTemplate(Parser(snbt).readSingleStruct()))

    // --- TagParser (1.21.1) over Brigadier StringReader semantics -------------------------------------------------
    private val doubleNoSuffix = Regex("[-+]?(?:[0-9]+[.]|[0-9]*[.][0-9]+)(?:e[-+]?[0-9]+)?", RegexOption.IGNORE_CASE)
    private val doublePattern = Regex("[-+]?(?:[0-9]+[.]?|[0-9]*[.][0-9]+)(?:e[-+]?[0-9]+)?d", RegexOption.IGNORE_CASE)
    private val floatPattern = Regex("[-+]?(?:[0-9]+[.]?|[0-9]*[.][0-9]+)(?:e[-+]?[0-9]+)?f", RegexOption.IGNORE_CASE)
    private val bytePattern = Regex("[-+]?(?:0|[1-9][0-9]*)b", RegexOption.IGNORE_CASE)
    private val longPattern = Regex("[-+]?(?:0|[1-9][0-9]*)l", RegexOption.IGNORE_CASE)
    private val shortPattern = Regex("[-+]?(?:0|[1-9][0-9]*)s", RegexOption.IGNORE_CASE)
    private val intPattern = Regex("[-+]?(?:0|[1-9][0-9]*)")

    private class Parser(private val text: String) {
        private var cursor = 0
        private fun canRead(length: Int = 1) = cursor + length <= text.length
        private fun peek(offset: Int = 0) = text[cursor + offset]
        private fun fail(message: String): Nothing = throw IllegalArgumentException("$message at character $cursor")
        private fun skipWhitespace() { while (canRead() && Character.isWhitespace(peek())) cursor++ }
        private fun quoted(c: Char) = c == '"' || c == '\''
        private fun unquotedChar(c: Char) = c in '0'..'9' || c in 'A'..'Z' || c in 'a'..'z' || c == '_' || c == '-' || c == '.' || c == '+'
        private fun readUnquoted(): String { val start = cursor; while (canRead() && unquotedChar(peek())) cursor++; return text.substring(start, cursor) }
        private fun readUntil(terminator: Char): String {
            val result = StringBuilder(); var escaped = false
            while (canRead()) {
                val c = text[cursor++]
                if (escaped) {
                    if (c == terminator || c == '\\') { result.append(c); escaped = false } else { cursor--; fail("Invalid escape sequence '$c' in quoted string") }
                } else if (c == '\\') escaped = true
                else if (c == terminator) return result.toString()
                else result.append(c)
            }
            fail("Unclosed quoted string")
        }
        private fun readString(): String {
            if (!canRead()) return ""
            val next = peek()
            if (quoted(next)) { cursor++; return readUntil(next) }
            return readUnquoted()
        }
        private fun expect(c: Char) { skipWhitespace(); if (!canRead() || peek() != c) fail("Expected '$c'"); cursor++ }
        private fun hasElementSeparator(): Boolean {
            skipWhitespace()
            if (canRead() && peek() == ',') { cursor++; skipWhitespace(); return true }
            return false
        }

        fun readSingleStruct(): CompoundTag {
            val result = readStruct()
            skipWhitespace()
            if (canRead()) fail("Trailing data")
            return result
        }

        private fun readStruct(): CompoundTag {
            expect('{')
            val compound = CompoundTag()
            skipWhitespace()
            while (canRead() && peek() != '}') {
                skipWhitespace()
                if (!canRead()) fail("Expected key")
                val key = readString()
                if (key.isEmpty()) fail("Expected key")
                expect(':')
                compound.entries[key] = readValue()
                if (!hasElementSeparator()) break
                if (!canRead()) fail("Expected key")
            }
            expect('}')
            return compound
        }

        private fun readValue(): Tag {
            skipWhitespace()
            if (!canRead()) fail("Expected value")
            return when (peek()) {
                '{' -> readStruct()
                '[' -> if (canRead(3) && !quoted(peek(1)) && peek(2) == ';') readArray() else readList()
                else -> readTypedValue()
            }
        }

        private fun readTypedValue(): Tag {
            skipWhitespace()
            if (quoted(peek())) { val q = peek(); cursor++; return StringTag(readUntil(q)) }
            val value = readUnquoted()
            if (value.isEmpty()) fail("Expected value")
            return type(value)
        }

        private fun readList(): Tag {
            expect('[')
            skipWhitespace()
            if (!canRead()) fail("Expected value")
            val list = ListTag()
            var type = -1
            while (peek() != ']') {
                val tag = readValue()
                if (type == -1) type = tag.id else if (tag.id != type) fail("Can't insert tag type ${tag.id} into list of ${type}")
                list.values += tag
                if (!hasElementSeparator()) break
                if (!canRead()) fail("Expected value")
            }
            expect(']')
            return list
        }

        private fun readArray(): Tag {
            expect('[')
            val kind = text[cursor++]
            cursor++
            skipWhitespace()
            if (!canRead()) fail("Expected value")
            val elementId = when (kind) { 'B' -> 1; 'L' -> 4; 'I' -> 3; else -> fail("Invalid array type '$kind'") }
            val values = mutableListOf<Tag>()
            while (peek() != ']') {
                val tag = readValue()
                if (tag.id != elementId) fail("Can't insert tag type ${tag.id} into array of $elementId")
                values += tag
                if (!hasElementSeparator()) break
                if (!canRead()) fail("Expected value")
            }
            expect(']')
            return when (kind) {
                'B' -> ByteArrayTag(values.map { (it as ByteTag).value }.toByteArray())
                'L' -> LongArrayTag(values.map { (it as LongTag).value }.toLongArray())
                else -> IntArrayTag(values.map { (it as IntTag).value }.toIntArray())
            }
        }
    }

    /** TagParser#type: the first matching pattern wins; a NumberFormatException keeps the unquoted string. */
    private fun type(value: String): Tag {
        try {
            if (floatPattern.matches(value)) return FloatTag(java.lang.Float.parseFloat(value.dropLast(1)))
            if (bytePattern.matches(value)) return ByteTag(java.lang.Byte.parseByte(value.dropLast(1)))
            if (longPattern.matches(value)) return LongTag(java.lang.Long.parseLong(value.dropLast(1)))
            if (shortPattern.matches(value)) return ShortTag(java.lang.Short.parseShort(value.dropLast(1)))
            if (intPattern.matches(value)) return IntTag(java.lang.Integer.parseInt(value))
            if (doublePattern.matches(value)) return DoubleTag(java.lang.Double.parseDouble(value.dropLast(1)))
            if (doubleNoSuffix.matches(value)) return DoubleTag(java.lang.Double.parseDouble(value))
            if (value.equals("true", ignoreCase = true)) return ByteTag(1)
            if (value.equals("false", ignoreCase = true)) return ByteTag(0)
        } catch (_: NumberFormatException) {
        }
        return StringTag(value)
    }

    // --- NbtUtils#unpackStructureTemplate (1.21.1) ------------------------------------------------------------------
    /** CompoundTag#getList(key, type): a list of another element type reads as a fresh empty list. */
    private fun getList(tag: CompoundTag, key: String, type: Int): ListTag {
        val value = tag.entries[key] as? ListTag ?: return ListTag()
        return if (value.values.isNotEmpty() && value.elementType != type) ListTag() else value
    }

    private fun stringOf(tag: CompoundTag, key: String): String = (tag.entries[key] as? StringTag)?.value ?: ""

    private fun unpackStructureTemplate(template: CompoundTag): CompoundTag {
        val packed = getList(template, "palette", 8)
        val palette = linkedMapOf<String, Tag>()
        for (entry in packed.values) {
            val key = (entry as StringTag).value
            require(palette.put(key, unpackBlockState(key)) == null) { "Duplicate packed palette entry: $key" }
        }
        if ((template.entries["palettes"] as? ListTag) != null) {
            val unpacked = getList(template, "palettes", 10).values.map { old ->
                ListTag(palette.keys.map { key -> unpackBlockState(stringOf(old as CompoundTag, key)) }.toMutableList()) as Tag
            }
            template.entries["palettes"] = ListTag(unpacked.toMutableList())
            template.entries.remove("palette")
        } else {
            template.entries["palette"] = ListTag(palette.values.toMutableList())
        }
        if ((template.entries["data"] as? ListTag) != null) {
            val ids = HashMap<String, Int>()
            packed.values.forEachIndexed { index, entry -> ids[(entry as StringTag).value] = index }
            val blocks = getList(template, "data", 10)
            for (block in blocks.values) {
                block as CompoundTag
                val state = stringOf(block, "state")
                val id = ids[state] ?: throw IllegalArgumentException("Entry $state missing from palette")
                block.entries["state"] = IntTag(id)
            }
            template.entries["blocks"] = blocks
            template.entries.remove("data")
        }
        return template
    }

    private fun unpackBlockState(packed: String): CompoundTag {
        val result = CompoundTag()
        val brace = packed.indexOf('{')
        val name: String
        if (brace >= 0) {
            name = packed.substring(0, brace)
            val properties = CompoundTag()
            if (brace + 2 <= packed.length) {
                val close = packed.indexOf('}', brace)
                require(close >= 0) { "Unclosed block state properties in palette entry: $packed" }
                packed.substring(brace + 1, close).split(',').forEach { property ->
                    val parts = property.split(':', limit = 2)
                    require(parts.size == 2) { "1.21.1 logged malformed block state property '$property' in palette entry: $packed" }
                    properties.entries[parts[0]] = StringTag(parts[1])
                }
                result.entries["Properties"] = properties
            }
        } else name = packed
        result.entries["Name"] = StringTag(name)
        return result
    }

    // --- binary NBT (NbtIo.writeCompressed: gzip, unnamed root compound) -------------------------------------------
    private fun write(root: CompoundTag): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { output ->
            output.writeByte(10)
            output.writeUTF("")
            payload(output, root)
        }
        return bytes.toByteArray()
    }

    private fun payload(output: DataOutputStream, tag: Tag) {
        when (tag) {
            is ByteTag -> output.writeByte(tag.value.toInt())
            is ShortTag -> output.writeShort(tag.value.toInt())
            is IntTag -> output.writeInt(tag.value)
            is LongTag -> output.writeLong(tag.value)
            is FloatTag -> output.writeFloat(tag.value)
            is DoubleTag -> output.writeDouble(tag.value)
            is ByteArrayTag -> { output.writeInt(tag.value.size); output.write(tag.value) }
            is StringTag -> output.writeUTF(tag.value)
            is ListTag -> {
                output.writeByte(tag.elementType)
                output.writeInt(tag.values.size)
                tag.values.forEach { payload(output, it) }
            }
            is CompoundTag -> {
                for ((key, value) in tag.entries) {
                    output.writeByte(value.id)
                    output.writeUTF(key)
                    payload(output, value)
                }
                output.writeByte(0)
            }
            is IntArrayTag -> { output.writeInt(tag.value.size); tag.value.forEach { output.writeInt(it) } }
            is LongArrayTag -> { output.writeInt(tag.value.size); tag.value.forEach { output.writeLong(it) } }
        }
    }
}
