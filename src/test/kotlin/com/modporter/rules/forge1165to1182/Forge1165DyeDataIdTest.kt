package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165DyeDataIdTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.dyeDataId."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165DyeDataIdPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165DyeDataIdPass.profile,old,target,"").joinToString("\n"))
        return Forge1165DyeDataIdPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.item.DyeColor; class W { "+code+" }")
        return f
    }

    @Test fun retainsNativeWhiteFallbackAndBareName() {
        val f=source("int i(){return DyeColor.byId(Integer.MIN_VALUE).getId();} String n(){return DyeColor.byId(16).getTranslationKey();}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val s=Files.readString(f)
        assertTrue("DyeColor.byId(Integer.MIN_VALUE).getId()" in s)
        assertTrue("DyeColor.byId(16).getName()" in s)
        assertFalse("floorMod" in s)
    }

    @Test fun officialLocalReadsAreClosed() {
        val f=source("String n(java.util.Random r){DyeColor c=DyeColor.byId(r.nextInt(16));return c.getName()+c.getId();}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.world.item.DyeColor c=net.minecraft.world.item.DyeColor.byId(r.nextInt(16))" in Files.readString(f))
    }

    @Test fun noColorAliasOrRenderAccess() {
        val f=source("int f(int i){DyeColor a=DyeColor.byId(i);DyeColor b=a;return b.getTextColor();}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongRoleRefused() {
        val f=source("int f(){return DyeColor.byId(0).getId();}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
