package com.modporter.rules.neoforge1211to2612

import com.modporter.rules.neoforge1211to2612.snbt.LegacySnbtGrammar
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
    fun convert(snbt: String): ByteArray =
        write(unpackStructureTemplate(LegacySnbtGrammar.parseCompound(snbt, StructureTags)))

    private object StructureTags : LegacySnbtGrammar.Tags<Tag, CompoundTag> {
        override fun byteTag(value: Byte) = ByteTag(value)
        override fun shortTag(value: Short) = ShortTag(value)
        override fun intTag(value: Int) = IntTag(value)
        override fun longTag(value: Long) = LongTag(value)
        override fun floatTag(value: Float) = FloatTag(value)
        override fun doubleTag(value: Double) = DoubleTag(value)
        override fun stringTag(value: String) = StringTag(value)
        override fun list(values: List<Tag>) = ListTag(values.toMutableList())
        override fun compound(entries: Map<String, Tag>) = CompoundTag(LinkedHashMap(entries))
        override fun byteArray(values: List<Tag>) = ByteArrayTag(values.map { (it as ByteTag).value }.toByteArray())
        override fun intArray(values: List<Tag>) = IntArrayTag(values.map { (it as IntTag).value }.toIntArray())
        override fun longArray(values: List<Tag>) = LongArrayTag(values.map { (it as LongTag).value }.toLongArray())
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
