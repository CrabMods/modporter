package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165VoxelOrderedListTest {
    @TempDir lateinit var root:Path
    private val header="import net.minecraft.util.math.shapes.VoxelShapes; import net.minecraft.util.math.shapes.IBooleanFunction; class W { "
    private val slab="VoxelShapes.combine(VoxelShapes.create(0,0,0,.25,1,1),VoxelShapes.create(.5,0,0,1,1,1),IBooleanFunction.OR).simplify().toBoundingBoxList()"
    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.voxelOrderedList."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165VoxelUnionPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165VoxelUnionPass.optimizedProfile,old,target,"").joinToString("\n"))
        return Forge1165VoxelUnionPass(marker,optimizedList=true)
    }
    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent);Files.writeString(f,code)
        return f
    }
    @Test fun orderedIndexKeepsExplicitOptimizationAndReadOnlyAnalyze() {
        val code=header+" double f(){return "+slab+".get(1).minX;} }"
        val f=source(code);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(code,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue(".optimize().toAabbs().get(1).minX" in Files.readString(f))
    }
    @Test fun genuineMultiAxisOrOpenConsumerNotOfficialRewrite() {
        val code=header+"int f(){return "+slab.replace(".5,0,0,1,1,1",".5,.125,0,1,1,1")+".size();} }"
        val f=source(code);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
    @Test fun officialLambdaObservesOnlySameOrderedScalars() {
        val call=slab.replace(".create(",".box(").replace(".combine(",".joinUnoptimized(")
            .replace(".simplify()",".optimize()").replace(".toBoundingBoxList()",".toAabbs()")
        val code=header+"void sink(double a,double b,double c,double d,double e,double f){} void f(){"+call+
            ".forEach(v->sink(v.minX,v.minY,v.minZ,v.maxX,v.maxY,v.maxZ));} }"
        val f=source(code)
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("v->sink(v.minX,v.minY,v.minZ,v.maxX,v.maxY,v.maxZ)" in Files.readString(f))
    }
    @Test fun swappedSdkRolesDoNotWrite() {
        val code=header+" int f(){return "+slab+".size();} }"
        val f=source(code);val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
}
