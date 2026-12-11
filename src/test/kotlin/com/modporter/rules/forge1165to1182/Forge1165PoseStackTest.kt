package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165PoseStackTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.poseStack."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165PoseStackPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165PoseStackPass.profile,old,target,"").joinToString("\n"))
        return Forge1165PoseStackPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import com.mojang.blaze3d.matrix.MatrixStack; class W { "+code+" }")
        return f
    }

    @Test fun preservesBalancedTransformAndDepthRead() {
        val f=source("boolean f(int x){MatrixStack p=new MatrixStack();p.push();p.translate(x,0,-1);p.scale(2F,2F,2F);p.pop();return p.clear();}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("com.mojang.blaze3d.vertex.PoseStack p=new com.mojang.blaze3d.vertex.PoseStack();p.pushPose();p.translate(x,0,-1);p.scale(2F,2F,2F);p.popPose();return p.clear();" in Files.readString(f))
    }

    @Test fun recognizesOfficialDepthNamesWithoutTreatingClearAsMutation() {
        val f=source("boolean f(){MatrixStack p=new MatrixStack();p.pushPose();boolean child=p.clear();p.popPose();boolean root=p.clear();return !child && root;}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("p.pushPose();boolean child=p.clear();p.popPose();boolean root=p.clear();" in Files.readString(f))
    }

    @Test fun refusesUnbalancedOrGappedFlows() {
        val f=source("boolean f(boolean early){MatrixStack p=new MatrixStack();p.push();if(early)return true;p.pop();return p.clear();} boolean g(){MatrixStack p=new MatrixStack();p.pop();return p.clear();}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongSdkRolesRefuse() {
        val f=source("boolean f(){MatrixStack p=new MatrixStack();p.push();p.pop();return p.clear();}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
