package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeComparatorPassTest {
    @TempDir lateinit var project: Path
    @Test fun movesOnlyTheExactNativeStaticComparatorOwner() {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeComparatorPass.TARGET_ENV)
        assumeTrue(old!=null&&target!=null)
        val unit=project.resolve("src/main/java/Carrier.java")
        Files.createDirectories(unit.parent)
        val before="""
            import net.minecraft.inventory.Container;
            import net.minecraft.inventory.IInventory;
            import net.minecraft.tileentity.TileEntity;
            class Carrier {
                static int byInventory(IInventory i) { return Container.calcRedstoneFromInventory(i); }
                static int byTile(TileEntity t) { return net.minecraft.inventory.Container.calcRedstone(t); }
            }
        """.trimIndent()
        val pass=Forge1122NativeComparatorPass(old,target,null)
        Files.writeString(unit,before)
        assertEquals(1,pass.analyze(project).changes.size)
        assertEquals(before,Files.readString(unit))
        assertEquals(1,pass.apply(project).changes.size)
        assertTrue("net.minecraft.inventory.container.Container.calcRedstone(t)" in Files.readString(unit))
        assertTrue("net.minecraft.inventory.container.Container.calcRedstoneFromInventory(i)" in Files.readString(unit))
        for (held in listOf(
            before.replace("Container.calcRedstoneFromInventory(i)", "((Container) null).calcRedstoneFromInventory(i)"),
            before.replace("static int byInventory", "static java.util.function.ToIntFunction<IInventory> reference(){ return Container::calcRedstoneFromInventory; } static int byInventory"),
            before.replace("class Carrier {", "class Carrier { static class net{}"),
            before.replace("import net.minecraft.inventory.Container;", "import static net.minecraft.inventory.Container.calcRedstoneFromInventory;").replace("Container.calcRedstoneFromInventory(i)", "calcRedstoneFromInventory(i)")
        )) {
            Files.writeString(unit,held)
            assertTrue(pass.apply(project).changes.isEmpty())
            assertEquals(held,Files.readString(unit))
        }
    }
}
