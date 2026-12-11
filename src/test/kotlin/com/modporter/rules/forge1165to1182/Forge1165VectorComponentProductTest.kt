package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165VectorComponentProductTest {
    @TempDir lateinit var root: Path
    private fun source(body:String)="package test; import net.minecraft.util.math.vector.Vector3d; class Probe {$body}"
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.vectorProduct.mcp" else "modporter.vectorProduct.source")
        val target=System.getProperty("modporter.vectorProduct.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165VectorTurnPass.productProfile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165VectorTurnPass(marker,componentProduct=true).apply(project)
    }

    private val body="double p(int x,int y){return new Vector3d(x,-0.0,y).multiply(x++,0.25,y++).z;}"

    @Test fun rebindsBothDialectsWithoutChangingOperandEvaluation() {
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body.replace(".multiply(", ".mul("),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        assertEquals(Files.readString(a),Files.readString(b))
        assertTrue(Files.readString(a).contains("new net.minecraft.world.phys.Vec3(x,-0.0,y).multiply(x++,0.25,y++).z"))
    }

    @Test fun nonfiniteAndOpaqueValuesDoNotWrite() {
        for((key,s) in mapOf("nan" to body.replace("0.25","Double.NaN"),"opaque" to "double p(double x){return new Vector3d(x,0,0).multiply(1,1,1).x;}")) {
            val (f,r)=run(key,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun borrowedReceiverAndEscapedResultDoNotWrite() {
        for((name,s) in mapOf("borrowed" to "double p(Vector3d a){return a.multiply(1,2,3).x;}",
            "escape" to "Object p(){return new Vector3d(1,2,3).multiply(1,2,3);}")) {
            val (f,r)=run(name,s)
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
