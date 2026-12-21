package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativeUuidTagPassTest {
    @TempDir lateinit var root: Path
    private val old = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target = System.getenv(Forge1122NativeUuidTagPass.TARGET_ENV)
    private val header = "import java.util.UUID; import net.minecraft.nbt.NBTUtil; import net.minecraft.nbt.NBTTagCompound;\n"
    private fun pins() = assumeTrue(old != null && target != null)
    private fun put(raw: String): Path {
        val f = root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f, raw)
    }

    @Test fun closedOwnerPreservesTwoLongStorageAndPairedRead() {
        pins()
        val raw = header + """
            class Carrier {
                UUID f(UUID u) {
                    NBTTagCompound tag = new NBTTagCompound();
                    tag.setTag("origin", NBTUtil.createUUIDTag(u));
                    return NBTUtil.getUUIDFromTag(tag.getCompoundTag("origin"));
                }
            }
        """.trimIndent()
        val f = put(raw)
        val pass = Forge1122NativeUuidTagPass(old, target, null)
        assertEquals(1, pass.analyze(root).changes.size)
        assertEquals(raw, Files.readString(f))
        assertEquals(1, pass.apply(root).changes.size)
        val text = Files.readString(f)
        assertTrue(text.contains("tag.putLong(\"M\", value.getMostSignificantBits())"))
        assertTrue(text.contains("tag.putLong(\"L\", value.getLeastSignificantBits())"))
        assertTrue(text.contains("tag.getLong(\"M\"), tag.getLong(\"L\")"))
        assertTrue(text.contains("tag.put(\"origin\","))
        assertTrue(text.contains("tag.getCompound(\"origin\")"))
        assertFalse(text.contains("putUniqueId"))
    }

    @Test fun borrowedRootCustomConstructorMismatchedChildAndEscapeStayUnchanged() {
        pins()
        val pass = Forge1122NativeUuidTagPass(old, target, null)
        val template = "class Carrier { UUID f(UUID u){ DECL tag.setTag(\"origin\",NBTUtil.createUUIDTag(u)); " +
            "return NBTUtil.getUUIDFromTag(tag.getCompoundTag(\"KEY\")); } SUFFIX }"
        val init = "NBTTagCompound tag=new NBTTagCompound();"
        for (body in listOf(
            "class Carrier { UUID f(NBTTagCompound tag){return NBTUtil.getUUIDFromTag(tag);} }",
            template.replace("DECL", init).replace("KEY", "elsewhere").replace("SUFFIX", ""),
            template.replace("DECL", "NBTTagCompound tag=new Custom();").replace("KEY", "origin")
                .replace("SUFFIX", "static class Custom extends NBTTagCompound {}"),
            template.replace("DECL", init).replace("KEY", "origin")
                .replace("SUFFIX", "Object f2(UUID u){return NBTUtil.createUUIDTag(u);}"),
        )) {
            val text = header + body
            val f = put(text)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(text, Files.readString(f))
        }
    }

    @Test fun disabledOrWrongTargetDoesNotWrite() {
        val text = header + "class Carrier { UUID f(UUID u){return NBTUtil.getUUIDFromTag(NBTUtil.createUUIDTag(u));} }"
        val f = put(text)
        assertTrue(Forge1122NativeUuidTagPass(old, null, null).apply(root).changes.isEmpty())
        if (old != null) assertTrue(Forge1122NativeUuidTagPass(old, old, null).apply(root).changes.isEmpty())
        assertEquals(text, Files.readString(f))
    }
}
