package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165VectorZeroTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.vectorZero."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165VectorZeroPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165VectorZeroPass.profile,old,target,"").joinToString("\n"))
        return Forge1165VectorZeroPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.util.math.vector.Vector3d; import net.minecraft.block.PortalInfo; class W { "+code+" }")
        return f
    }

    @Test fun identityIsNotValueEquality() {
        val f=source("boolean f(){return Vector3d.ZERO == new Vector3d(0,0,0);} boolean g(){return Vector3d.ZERO.equals(new Vector3d(-0.0,0,0));}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val s=Files.readString(f)
        assertTrue("Vec3.ZERO == new net.minecraft.world.phys.Vec3(0,0,0)" in s)
        assertTrue("Vec3.ZERO.equals(new net.minecraft.world.phys.Vec3(-0.0,0,0))" in s)
    }

    @Test fun onlyImmediateNativePortalField() {
        val f=source("boolean f(){return new PortalInfo(new Vector3d(1,2,3),Vector3d.ZERO,0f,0f).motion == Vector3d.ZERO;}")
        val r=pass().apply(root)
        assertEquals(1,r.changes.size)
        assertTrue("new net.minecraft.world.level.portal.PortalInfo(" in Files.readString(f))
        assertTrue(".speed == net.minecraft.world.phys.Vec3.ZERO" in Files.readString(f))
    }

    @Test fun noAuthorOverrideOrPortalEscape() {
        val f=source("boolean f(){return new Vector3d(0,0,0){public boolean equals(Object x){return false;}}.equals(Vector3d.ZERO);} public PortalInfo g(){return new PortalInfo(Vector3d.ZERO,Vector3d.ZERO,0f,0f);}")
        val original=Files.readString(f)
        val r=pass(sdk("official")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongRoleRefused() {
        val f=source("boolean f(){return Vector3d.ZERO==null;}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
