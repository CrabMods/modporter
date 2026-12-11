package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165VoxelNonemptyTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.voxelNonempty."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165VoxelUnionPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165VoxelUnionPass.compareProfile,old,target,"").joinToString("\n"))
        return Forge1165VoxelUnionPass(marker,compare=true)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        val imports="import net.minecraft.util.math.shapes.VoxelShapes; import net.minecraft.util.math.shapes.IBooleanFunction; "
        Files.writeString(f,imports+"class W { "+code+" }")
        return f
    }

    @Test fun preservesAndAndOnlySecondWithPositiveThickness() {
        val a="VoxelShapes.create(0,0,0,3D/16D,1,1)"
        val b="VoxelShapes.create(3D/16D,0,0,1,1,1)"
        val f=source("boolean f(){return VoxelShapes.compare($a,$b,IBooleanFunction.AND) || VoxelShapes.compare($a,$b,IBooleanFunction.ONLY_SECOND);}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val emitted=Files.readString(f)
        assertEquals(2,"Shapes.joinIsNotEmpty".toRegex(RegexOption.LITERAL).findAll(emitted).count())
        assertTrue("Shapes.box(0,0,0,3D/16D,1,1),net.minecraft.world.phys.shapes.Shapes.box(3D/16D,0,0,1,1,1)" in emitted)
        assertTrue("BooleanOp.ONLY_SECOND" in emitted)
    }

    @Test fun officialOnlySecondBothEmptyIsStillFalse() {
        val f=source("boolean f(){return VoxelShapes.joinIsNotEmpty(VoxelShapes.empty(),VoxelShapes.empty(),IBooleanFunction.ONLY_SECOND);}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("BooleanOp.ONLY_SECOND" in Files.readString(f))
    }

    @Test fun emptyAndAndDegenerateFactoryHoldWithoutWriting() {
        val f=source("boolean f(){return VoxelShapes.compare(VoxelShapes.empty(),VoxelShapes.empty(),IBooleanFunction.AND) || VoxelShapes.compare(VoxelShapes.empty(),VoxelShapes.create(0,0,0,0,1,1),IBooleanFunction.ONLY_SECOND);}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongRoleRefused() {
        val f=source("boolean f(){return VoxelShapes.compare(VoxelShapes.empty(),VoxelShapes.empty(),IBooleanFunction.ONLY_SECOND);}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
