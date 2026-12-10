package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122ClosedNbtListIntegrationTest {
    @Test fun exactBindingAndPassAtomicallyAgree(@TempDir root: Path) {
        val source = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target = System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV)
        assumeTrue(!source.isNullOrBlank() && !target.isNullOrBlank())
        val dir = Files.createDirectories(root.resolve("src/main/java"))
        val file = dir.resolve("Input.java")
        val pass = Forge1122NbtCompoundPass(source, null, target)
        fun input(callee: String = "root.getCompoundTag(\"chunk\")", sink: String = "", extras: String = "") =
            """
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.nbt.NBTTagList;
            class Input {
                void record(Object o) {}
                NBTTagCompound authored(NBTTagCompound o) { return o; }
                int read(NBTTagCompound root) {
                    final NBTTagCompound data = $callee;
                    int v = data.getInteger("version");
                    NBTTagList rows = data.getTagList("segments", 10);
                    int count = rows.tagCount(); // keep marker
                    for (int i = 0; i < count; i++) {
                        NBTTagCompound child = rows.getCompoundTagAt(i);
                        v += child.getIntArray("data").length + child.getByte("y") + child.getByteArray("tick").length;
                        $sink
                    }
                    return v;
                }
                $extras
            }
            """.trimIndent()
        val good = input()
        Files.writeString(file, good)
        val preview = pass.analyze(root)
        assertEquals(emptyList(), preview.errors)
        assertEquals(good, Files.readString(file))
        val applied = pass.apply(root)
        assertEquals(emptyList(), applied.errors)
        val converted = Files.readString(file)
        assertTrue("data.getList(" in converted && "rows.size(); // keep marker" in converted)
        assertTrue("rows.getCompound(i)" in converted)
        assertTrue("import net.minecraft.nbt.ListNBT;" in converted)
        assertTrue("ListNBT rows = data.getList(" in converted, converted)
        assertFalse("NBTTagList rows = data.getList(" in converted, converted)
        val compiler = checkNotNull(javax.tools.ToolProvider.getSystemJavaCompiler())
        val out = Files.createDirectories(root.resolve("named-target-classes"))
        val diagnostics = java.io.ByteArrayOutputStream()
        val compile = compiler.run(null, diagnostics, diagnostics, "-proc:none", "--release", "8",
            "-classpath", target, "-d", out.toString(), file.toString())
        assertEquals(0, compile, diagnostics.toString(java.nio.charset.StandardCharsets.UTF_8))
        assertTrue(Files.isRegularFile(out.resolve("Input.class")))
        assertFalse("import net.minecraft.nbt.NBTTagList;" in converted)

        for ((label, old) in listOf(
            "authored parent" to input("authored(root)"),
            "raw index" to input(sink = "record(rows.get(999));"),
            "captured child" to input(sink = "Runnable later = () -> record(child);"),
            "escape" to input(sink = "record(child);"),
            "list write" to input(sink = "rows.appendTag(child);"),
            "conflicting target" to input(extras = "static class ListNBT {}"),
        )) {
            Files.writeString(file, old)
            val held = pass.apply(root)
            assertEquals(emptyList(), held.errors, label)
            assertTrue("data.getTagList(" in Files.readString(file), label)
            assertTrue(held.skipped.any { "joint" in it || "closed NBT list" in it || "list use" in it ||
                "escapes" in it || "captured" in it || "foreign consumer" in it }, label)
        }
        Files.writeString(file, input(extras = "void other(NBTTagList rows) { rows.get(2); }"))
        assertEquals(emptyList(), pass.apply(root).errors)
        assertTrue("data.getList(" in Files.readString(file))
        assertTrue("import net.minecraft.nbt.NBTTagList;" in Files.readString(file))
        Files.writeString(file, good)
        assertEquals(emptyList(), Forge1122NbtCompoundPass(source, null, null).apply(root).errors)
        assertTrue("data.getTagList(" in Files.readString(file))
    }
}
