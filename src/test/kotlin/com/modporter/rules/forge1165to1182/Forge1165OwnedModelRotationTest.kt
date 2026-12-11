package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedModelRotationTest {
    @TempDir lateinit var root: Path
    private fun source(body:String)="package test; import net.minecraft.client.renderer.model.ModelRenderer; class Probe {$body}"
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.rotatedModel.mcp" else "modporter.rotatedModel.source")
        val target=System.getProperty("modporter.rotatedModel.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165OwnedModelPartPass.rotationProfile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165OwnedModelPartPass(marker,literalRotations=true).apply(project)
    }

    private val body="""float build(){
      final ModelRenderer p=new ModelRenderer(64,64,0,0);
      p.setPos(0,-0.0F,0);
      p.zRot=-0.71F; p.xRot=0.33F; p.yRot=0.22F;
      p.addBox(-4,-8,-4,8,8,8,0.51F,false);
      final ModelRenderer b=new ModelRenderer(64,64,5,7);
      b.addBox(0,1,2,3,4,5,0.0F,true);
      final ModelRenderer a=new ModelRenderer(64,64,7,9);
      a.addBox(1,2,0,3,2,1,0.0F,false);
      p.addChild(b);
      p.addChild(a);
      return p.y;
    }"""

    @Test fun nativeOrderedGraphAndPoseConvergeAcrossDialects() {
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body.replace(".setPos(", ".setRotationPoint(").replace("p.y;","p.rotationPointY;").replace(".xRot=",".rotateAngleX=").replace(".yRot=",".rotateAngleY=").replace(".zRot=",".rotateAngleZ="),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        val x=Files.readString(a)
        assertEquals(x,Files.readString(b))
        assertTrue(x.indexOf(".put(\"b\", b)") in 0 until x.indexOf(".put(\"a\", a)"))
        assertTrue(x.contains("new java.util.LinkedHashMap<>()"))
        assertFalse(x.contains("LayerDefinition"))
        assertTrue(x.contains(".offsetAndRotation(") && x.contains("0.33F, 0.22F, -0.71F)"))
    }

    @Test fun cyclesAndDuplicateAttachmentAreHeldWithoutAnyWrite() {
        for((name,s) in mapOf("cycle" to body.replace("p.addChild(a);","p.addChild(a);a.addChild(p);"),
            "duplicate" to body.replace("p.addChild(a);","p.addChild(b);"))) {
            val (f,r)=run(name,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun openCallbacksAndCommentsAreNotDropped() {
        for((name,s) in mapOf("callback" to body.replace("float build()","Object build()").replace("return p.y;","return p;"),
            "comment" to body.replace("p.addChild(a);","/* Keep A second */ p.addChild(a);"))) {
            val (f,r)=run(name,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun opaqueRepeatedAndCompoundRotationsAreNotWritten() {
        for((n,s) in mapOf("repeat" to body.replace("return p.y;","p.xRot=0F;return p.y;"),
            "nonfinite" to body.replace("p.xRot=0.33F","p.xRot=Float.NaN"),
            "increment" to body.replace("p.xRot=0.33F","p.xRot+=0.33F"))) {
            val (f,r)=run(n,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun inverseSdkAuthorityDoesNotWrite() {
        val (f,r)=run("reverse",body,reversed=true)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(source(body),Files.readString(f))
    }
}
