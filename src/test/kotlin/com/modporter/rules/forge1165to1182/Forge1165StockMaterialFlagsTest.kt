package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165StockMaterialFlagsTest {
    @TempDir lateinit var root:Path
    private fun sdk(role:String):String {
        val p=System.getProperty("modporter.stockMaterialFlags."+role)
        assumeTrue(p!=null,"Supply exact native SDK role $role")
        return requireNotNull(p)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165StockMaterialFlagsPass {
        val marker=root.resolve("route-inputs")
        Files.writeString(marker,listOf(Forge1165StockMaterialFlagsPass.profile,old,target,"").joinToString("\n"))
        return Forge1165StockMaterialFlagsPass(marker)
    }
    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,"import net.minecraft.block.material.Material; class W { "+code+" }")
    }
    @Test fun mcpSnowAndBlockingBindTheCorrectPhysicalRole() {
        val f=source("boolean f(){return Material.SNOW.isReplaceable() && !Material.GLASS.isOpaque();}")
        val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("Material.TOP_SNOW.isReplaceable()" in after && "Material.GLASS.isSolidBlocking()" in after)
    }
    @Test fun officialSnowIsNotTheMcpSnowField() {
        val f=source("boolean f(){return Material.SNOW.isSolid();}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("net.minecraft.world.level.material.Material.SNOW.isSolid()" in Files.readString(f))
    }
    @Test fun removedCoralAndDynamicReceiverCannotBeWritten() {
        val f=source("boolean f(Material m){return m.isSolid() && Material.CORAL.isSolid();}")
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun inversePhysicalRolesCannotBeWritten() {
        val f=source("boolean f(){return Material.WATER.isLiquid();}")
        val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
