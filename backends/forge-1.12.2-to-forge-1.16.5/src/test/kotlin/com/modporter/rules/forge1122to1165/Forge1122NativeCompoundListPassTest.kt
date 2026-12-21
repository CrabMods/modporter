package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeCompoundListPassTest {
    @TempDir lateinit var project: Path
    @Test fun retainsStockCompoundListSizeAndOwnedChildIdentity() {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeCompoundListPass.TARGET_ENV)
        assumeTrue(old!=null&&target!=null)
        val unit=project.resolve("src/main/java/Carrier.java")
        Files.createDirectories(unit.parent)
        val before="""
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.nbt.NBTTagList;
            class Carrier {
                static int read(int i) {
                    NBTTagCompound root = new NBTTagCompound();
                    NBTTagCompound child = new NBTTagCompound();
                    child.setInteger("n", 40);
                    NBTTagList list = new NBTTagList();
                    list.appendTag(child);
                    root.setTag("items", list);
                    NBTTagList decoded = root.getTagList("items",10);
                    NBTTagCompound result = decoded.getCompoundTagAt(i);
                    return result.getInteger("n") + decoded.tagCount();
                }
            }
        """.trimIndent()
        val pass=Forge1122NativeCompoundListPass(old,target,null)
        Files.writeString(unit,before)
        assertEquals(1,pass.analyze(project).changes.size)
        assertEquals(before,Files.readString(unit))
        assertEquals(1,pass.apply(project).changes.size)
        assertTrue("decoded.getCompound(i)" in Files.readString(unit))
        assertTrue("decoded.size()" in Files.readString(unit))
        for (held in listOf(
            before.replace("list.appendTag(child)","list.appendTag(new net.minecraft.nbt.NBTTagString(\"not compound\"))"),
            before.replace("int i)", "int i, NBTTagCompound incoming)").replace("root.getTagList", "incoming.getTagList"),
            before.replace("return result.getInteger", "Object escaped = decoded; return result.getInteger"),
            before.replace("new NBTTagList()", "new NBTTagList() {}"),
            before.replace("return result.getInteger(\"n\")", "return ((java.util.function.IntSupplier) () -> result.getInteger(\"n\")).getAsInt()")
        )) {
            Files.writeString(unit,held)
            assertTrue(pass.apply(project).changes.isEmpty())
            assertEquals(held,Files.readString(unit))
        }
    }
}
