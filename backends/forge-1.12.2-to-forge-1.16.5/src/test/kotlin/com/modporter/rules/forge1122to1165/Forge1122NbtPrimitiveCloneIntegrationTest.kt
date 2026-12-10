package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NbtPrimitiveCloneIntegrationTest {
    @Test fun changedSetterOnlyPreservesArrayCloneAndHoldsUnknownTypes(@TempDir root: Path) {
        val sourceAbi = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val targetAbi = System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV)
        assumeTrue(!sourceAbi.isNullOrBlank() && !targetAbi.isNullOrBlank())
        val file = Files.createDirectories(root.resolve("src/main/java")).resolve("Input.java")
        val source = """
            import net.minecraft.nbt.NBTTagCompound;
            class Input {
                static class Other {
                    void setIntArray(String k, int[] v) {}
                }
                void store(NBTTagCompound t, Other other) {
                    final int[] ids = { 2, 5 };
                    final byte[] raw = { 7, 8 };
                    final String valid = "segment";
                    t.setIntArray(valid, /* copy isolation */ ids.clone());
                    t.setByteArray("ticks", (raw.clone()));
                    other.setIntArray(valid, ids.clone());
                    t.setIntArray("null", null);
                    t.setIntArray("factory", new int[]{2}.clone());
                }
            }
        """.trimIndent()
        val pass = Forge1122NbtCompoundPass(sourceAbi, null, targetAbi)
        Files.writeString(file,source)
        val analyzed = pass.analyze(root)
        assertTrue(analyzed.errors.isEmpty())
        assertEquals(source, Files.readString(file))
        val applied = pass.apply(root)
        assertTrue(applied.errors.isEmpty())
        assertEquals(analyzed.changes,applied.changes)
        val out = Files.readString(file)
        assertTrue("t.putIntArray(valid, /* copy isolation */ ids.clone())" in out)
        assertTrue("t.putByteArray(\"ticks\", (raw.clone()))" in out)
        assertTrue("other.setIntArray(valid, ids.clone())" in out)
        assertTrue("t.setIntArray(\"null\", null)" in out)
        assertTrue("t.setIntArray(\"factory\", new int[]{2}.clone())" in out)
        assertFalse("putIntArray(\"null\"" in out)
        assertEquals(2, applied.changes.count { it.after in setOf("putIntArray","putByteArray") })
        Files.writeString(file,source)
        val withoutTarget = Forge1122NbtCompoundPass(sourceAbi, null, null).apply(root)
        assertTrue(withoutTarget.errors.isEmpty())
        assertTrue("t.setIntArray(valid, /* copy isolation */ ids.clone())" in Files.readString(file))
        assertTrue(withoutTarget.skipped.any { "missing authenticated target ABI" in it })
    }
}
