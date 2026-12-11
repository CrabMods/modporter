package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedEnchantmentLevelTest {
    @TempDir lateinit var root:Path
    private fun sdk(role:String):String {
        val p=System.getProperty("modporter.ownedEnchantmentLevel."+role)
        assumeTrue(p!=null,"Supply exact native SDK role $role")
        return requireNotNull(p)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165OwnedEnchantmentLevelPass {
        val marker=root.resolve("route-inputs")
        Files.writeString(marker,listOf(Forge1165OwnedEnchantmentLevelPass.profile,old,target,"").joinToString("\n"))
        return Forge1165OwnedEnchantmentLevelPass(marker)
    }
    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,"import net.minecraft.item.ItemStack; import net.minecraft.item.Items; import net.minecraft.enchantment.EnchantmentHelper; import net.minecraft.enchantment.Enchantments; class W { "+code+" }")
    }
    @Test fun exactMcpRolesKeepNativeSignedLevelWriterAndReader() {
        val f=source("int f(){ItemStack s=new ItemStack(Items.BOW);s.addEnchantment(Enchantments.POWER,255);return EnchantmentHelper.getEnchantmentLevel(Enchantments.POWER,s);}")
        val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("Enchantments.POWER_ARROWS,255" in after && ".getItemEnchantmentLevel(" in after)
    }
    @Test fun officialFreshLookupsKeepTheSameRoles() {
        val f=source("int f(){return EnchantmentHelper.getItemEnchantmentLevel(Enchantments.RESPIRATION,new ItemStack(Items.IRON_HELMET));}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("Enchantments.RESPIRATION" in Files.readString(f))
    }
    @Test fun guardedBorrowedAndUnknownTagPathsStayReadOnly() {
        val f=source("int f(ItemStack s){if(s==null||s.isEmpty())return 0; return EnchantmentHelper.getEnchantmentLevel(Enchantments.RESPIRATION,s);}")
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun inverseRolesNeverWrite() {
        val f=source("int f(){return EnchantmentHelper.getEnchantmentLevel(Enchantments.RESPIRATION,new ItemStack(Items.IRON_HELMET));}")
        val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
