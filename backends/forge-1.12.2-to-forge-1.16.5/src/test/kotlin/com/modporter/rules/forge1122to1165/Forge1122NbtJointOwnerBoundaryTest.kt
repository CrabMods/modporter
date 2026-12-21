package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NbtJointOwnerBoundaryTest {
    @TempDir lateinit var root: Path
    private val file get() = root.resolve("src/main/java/Envelope.java")
    private val imports = "import net.minecraft.nbt.NBTTagCompound;\nimport net.minecraft.nbt.NBTTagList;\n"

    private fun visitor(): Forge1122NbtCompoundPass {
        val old = System.getProperty("modporter.test.forge1122.namedJar")
            ?: System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(!old.isNullOrBlank(), "Exact source ABI required")
        return Forge1122NbtCompoundPass(sdk = old, targetAbi = null)
    }

    private fun held(code: String, reason: String) {
        val source = imports + "class Envelope {\n$code\n}\n"
        Files.createDirectories(file.parent)
        Files.writeString(file, source)
        val pass = visitor()
        val preview = pass.analyze(root)
        assertEquals(source, Files.readString(file))
        val result = pass.apply(root)
        assertEquals(preview.skipped, result.skipped)
        assertTrue(result.skipped.any { reason in it }, result.toString())
        assertTrue(result.changes.isEmpty() && preview.changes.isEmpty() && result.errors.isEmpty(), result.toString())
        assertEquals(source, Files.readString(file))
    }

    @Test fun aBorrowedEntityTagWithARefusedListConsumerKeepsItsLegacyGuard() = held("""
        int contents(net.minecraft.entity.Entity owner) {
            NBTTagCompound data = owner.getEntityData();
            if (!data.hasKey("Items")) return 0;
            NBTTagList rows = data.getTagList("Items", 10);
            return rows.tagCount();
        }
    """.trimIndent(), "joint CompoundNBT")

    @Test fun aClosedReadNeedsItsTargetBeforeRenamingEvenTheScalar() = held("""
        int version(NBTTagCompound root) {
            final NBTTagCompound data = root.getCompoundTag("envelope");
            int count = data.getInteger("v");
            NBTTagList rows = data.getTagList("entries", 10);
            return count + rows.tagCount();
        }
    """.trimIndent(), "authenticated target ABI")

    @Test fun escapedListAndVoidSetterPreventAnUnlinkedPartialWrite() {
        held("""
            void save(NBTTagCompound root) {
                NBTTagList values = new NBTTagList();
                root.setInteger("v", 1);
                root.setTag("values", values);
            }
        """.trimIndent(), "fresh")
        held("""
            Runnable deferred(NBTTagCompound root) {
                root.setInteger("v", 1);
                return () -> root.setTag("later", new NBTTagCompound());
            }
        """.trimIndent(), "ordinary expression statement")
    }

    @Test fun homogeneousWriteRequiresItsCompleteCompanionPlan() = held("""
        void write() {
            final NBTTagCompound root = new NBTTagCompound();
            final NBTTagCompound row = new NBTTagCompound();
            final NBTTagList rows = new NBTTagList();
            row.setInteger("x", 1);
            rows.appendTag(row);
            root.setTag("list", rows);
        }
    """.trimIndent(), "authenticated target ABI")

    @Test fun unrelatedAuthorListSpellingDoesNotBlockAnIndependentScalar() {
        val code = """
            import net.minecraft.nbt.NBTTagCompound;
            class Envelope {
                static class Owner { int getTagList(String key, int n) { return n; } }
                int read(Owner owner, NBTTagCompound data) {
                    return owner.getTagList("entry", 10) + data.getInteger("v");
                }
            }
        """.trimIndent()
        Files.createDirectories(file.parent)
        Files.writeString(file, code)
        val result = visitor().apply(root)
        assertTrue(result.changes.isNotEmpty() && result.errors.isEmpty() && result.skipped.isEmpty(), result.toString())
        assertEquals(code.replace("NBTTagCompound", "CompoundNBT").replace("data.getInteger", "data.getInt"),
            Files.readString(file))
    }
}
