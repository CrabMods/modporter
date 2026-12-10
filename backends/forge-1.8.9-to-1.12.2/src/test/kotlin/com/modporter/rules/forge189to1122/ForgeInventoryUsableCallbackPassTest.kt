package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals

class ForgeInventoryUsableCallbackPassTest {
    @TempDir lateinit var dir: Path
    private val source = """
        package sample;
        import net.minecraft.inventory.IInventory;
        import net.minecraft.entity.player.EntityPlayer;
        public abstract class AccessInventory implements IInventory {
            public boolean isUseableByPlayer(EntityPlayer player) {
                return player != null;
            }
        }
    """.trimIndent().replace("\n", "\r\n")

    @Test fun sameBodyAndExactNamedOverride() {
        val f = Files.writeString(dir.resolve("AccessInventory.java"), source)
        val p = ForgeInventoryUsableCallbackPass()
        assertEquals(1, p.analyze(dir).changes.size)
        assertEquals(source, Files.readString(f))
        assertEquals(1, p.apply(dir).changes.size)
        assertEquals(source.replace("isUseableByPlayer", "isUsableByPlayer"), Files.readString(f))
        assertEquals(0, p.apply(dir).changes.size)
    }
    @Test fun competingMethodAlreadyPresentIsHeld() {
        val src = source.replace("public boolean isUseableByPlayer", "public boolean isUsableByPlayer(EntityPlayer p) { return false; } public boolean isUseableByPlayer")
        val f = Files.writeString(dir.resolve("AccessInventory.java"), src)
        assertEquals(0, ForgeInventoryUsableCallbackPass().apply(dir).changes.size)
        assertEquals(src, Files.readString(f))
    }
    @Test fun foreignInterfaceIsHeld() {
        val src = source.replace("net.minecraft.inventory.IInventory", "foreign.IInventory")
        val f = Files.writeString(dir.resolve("AccessInventory.java"), src)
        assertEquals(0, ForgeInventoryUsableCallbackPass().apply(dir).changes.size)
        assertEquals(src, Files.readString(f))
    }
    @Test fun authoredReflectionIsHeld() {
        val f = Files.writeString(dir.resolve("AccessInventory.java"), source)
        Files.writeString(dir.resolve("External.java"),
            "package sample; class External { String reflectedMethod = \"isUseableByPlayer\"; }")
        assertEquals(0, ForgeInventoryUsableCallbackPass().apply(dir).changes.size)
        assertEquals(source, Files.readString(f))
    }
}
