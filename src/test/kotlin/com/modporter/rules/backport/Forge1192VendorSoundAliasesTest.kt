package com.modporter.rules.backport

import java.security.MessageDigest
import java.util.HexFormat
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class Forge1192VendorSoundAliasesTest {
    private val same = "{\"hash\":\"1111111111111111111111111111111111111111\",\"size\":17}"
    private val changed = "{\"hash\":\"2222222222222222222222222222222222222222\",\"size\":17}"
    private val differentSize = "{\"hash\":\"1111111111111111111111111111111111111111\",\"size\":18}"

    private fun fixture(vararg entries: Pair<String,String>): Pair<ByteArray,String> {
        val raw=entries.joinToString(",","{\"objects\":{","}}") { (path,record) -> "\"minecraft/sounds/$path.ogg\":$record" }.encodeToByteArray()
        val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw))
        return raw to digest
    }
    private fun parse(vararg entries: Pair<String,String>): MojangSoundIndex {
        val (raw,pin)=fixture(*entries)
        return MojangSoundIndex.parse(raw,pin)
    }

    @Test fun `converges on one identical older path while preserving Minecraft qualification`() {
        val source=parse("new/file" to same)
        val target=parse("old/file" to same)
        assertEquals("minecraft:old/file",source.alias(target,"minecraft:new/file"))
        assertEquals("old/file",source.alias(target,"new/file"))
        assertEquals("old/file",source.alias(target,"old/file"))
    }

    @Test fun `rejects changed same name even with an alias and rejects absent or ambiguous matches`() {
        val source=parse("new/file" to same)
        for ((target,reason) in listOf(
            parse("new/file" to changed,"old/file" to same) to "Same-name",
            parse("old/file" to changed) to "No identical",
            parse("old/file" to differentSize) to "No identical",
            parse("old/file" to same,"old/duplicate" to same) to "Ambiguous",
            parse("old/file" to same) to "Unproved source"
        )) {
            val name=if(reason=="Unproved source") "absent/file" else "new/file"
            assertTrue(assertFailsWith<IllegalArgumentException> { source.alias(target,name) }.message.orEmpty().contains(reason))
        }
    }

    @Test fun `rejects either untrusted manifest before parsing its aliases`() {
        val (raw,pin)=fixture("same" to same)
        assertFailsWith<IllegalArgumentException> { MojangSoundIndex.parse(raw+" ".encodeToByteArray(),pin) }
        assertFailsWith<IllegalArgumentException> { MojangSoundIndex.parse(raw,"0".repeat(64)) }
    }
    @Test fun `an authored override in a nonstandard resource root is not a vendor candidate`(
        @org.junit.jupiter.api.io.TempDir root: java.nio.file.Path
    ) {
        val asset = root.resolve("extra-resources/assets/minecraft/sounds/new/file.ogg")
        java.nio.file.Files.createDirectories(asset.parent)
        java.nio.file.Files.write(asset, byteArrayOf(1, 2, 3))
        val sound = root.resolve("src/main/resources/assets/example/sounds.json")
        java.nio.file.Files.createDirectories(sound.parent)
        val original = """{"sample":{"sounds":["minecraft:new/file"]}}"""
        java.nio.file.Files.writeString(sound, original)
        val result = Forge1192VendorSoundAliases.withReviewedIndices(root, root.resolve("absent-indices"), true)
        assertTrue(result.errors.isEmpty(), result.toString())
        assertTrue(result.changes.isEmpty(), result.toString())
        assertEquals(original, java.nio.file.Files.readString(sound))
    }
}
