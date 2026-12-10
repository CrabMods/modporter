package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122FreshNbtListWriteIntegrationTest {
    @Test fun onlyFreshHomogeneousAppendAndFinalJointAttach(@TempDir root: Path) {
        val source = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target = System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV)
        assumeTrue(!source.isNullOrBlank() && !target.isNullOrBlank())
        val java = Files.createDirectories(root.resolve("src/main/java")).resolve("Input.java")
        val pass = Forge1122NbtCompoundPass(source, null, target)
        fun fixture(list: String = "new NBTTagList()", value: String = "new NBTTagCompound()",
                    argument: String = "child", attach: String = "if (n > 0) { outer.setTag(\"parts\", rows); }",
                    during: String = "", after: String = "", declarations: String = "") = """
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.nbt.NBTTagList;
            import net.minecraft.nbt.NBTTagString;
            class Input {
                void foreign(Object o) {}
                NBTTagCompound factory() { return null; }
                $declarations
                NBTTagCompound f(int n) {
                    final NBTTagCompound outer = new NBTTagCompound();
                    final NBTTagList rows = $list;
                    for (int i = 0; i < n; ++i) {
                        final NBTTagCompound child = $value;
                        child.setInteger("index", i);
                        rows.appendTag($argument); // keep marker
                        $during
                    }
                    $attach
                    $after
                    return outer;
                }
            }
        """.trimIndent()
        fun run(text: String, active: Forge1122NbtCompoundPass = pass): Pair<String, List<String>> {
            Files.writeString(java, text)
            val preview = active.analyze(root)
            assertEquals(emptyList(), preview.errors)
            assertEquals(text, Files.readString(java))
            val applied = active.apply(root)
            assertEquals(emptyList(), applied.errors)
            assertEquals(preview.changes, applied.changes)
            return Files.readString(java) to applied.skipped
        }
        val good = fixture()
        val (positive, _) = run(good)
        assertTrue("final ListNBT rows = new ListNBT();" in positive)
        assertTrue("rows.add(child); // keep marker" in positive)
        assertTrue("outer.put(\"parts\", rows)" in positive)
        assertTrue("import net.minecraft.nbt.ListNBT;" in positive)
        assertFalse("import net.minecraft.nbt.NBTTagList;" in positive)

        for ((label, text) in listOf(
            "not-fresh list" to fixture(list = "new NBTTagList() {}"),
            "opaque factory" to fixture(value = "factory()"),
            "anonymous compound" to fixture(value = "new NBTTagCompound() {}"),
            "target shadow" to fixture(declarations = "static class ListNBT {}"),
            "heterogeneous" to fixture(argument = "new NBTTagString(\"other\")"),
            "null or End" to fixture(argument = "null"),
            "End through API" to fixture(argument = "rows.get(99)"),
            "captured list" to fixture(during = "Runnable a = () -> rows.appendTag(child);"),
            "escaped list" to fixture(during = "foreign(rows);"),
            "extra legacy operation" to fixture(during = "rows.removeTag(0);"),
            "wrong sink" to fixture(attach = "foreign(rows);"),
            "no sink" to fixture(attach = ""),
            "two sinks" to fixture(attach = "outer.setTag(\"parts\", rows); outer.setTag(\"again\", rows);"),
            "late append" to fixture(after = "rows.appendTag(new NBTTagCompound());"),
        )) {
            val (unchanged, skipped) = run(text)
            assertTrue("rows.appendTag(" in unchanged, label)
            assertFalse("import net.minecraft.nbt.ListNBT;" in unchanged, label)
            assertTrue(skipped.any { "fresh" in it }, label)
        }
        val (noWitness, missing) = run(good, Forge1122NbtCompoundPass(source, null, null))
        assertTrue("rows.appendTag(" in noWitness)
        assertTrue(missing.any { "authenticated target ABI" in it })
        val (withOther, _) = run(fixture(declarations = "NBTTagList other() { return new NBTTagList(); }"))
        assertTrue("rows.add(child)" in withOther)
        assertTrue("import net.minecraft.nbt.NBTTagList;" in withOther)
    }
}
