package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedAabbObservationTest {
    @TempDir lateinit var root: Path
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.ownedAabbObs.mcp" else "modporter.ownedAabbObs.source")
        val target=System.getProperty("modporter.ownedAabbObs.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165OwnedAabbObservationPass.profile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165OwnedAabbObservationPass(marker).apply(project)
    }
    private fun source(body:String)="package test; import net.minecraft.util.math.AxisAlignedBB; class Probe {$body}"
    private val body="double observe(){final AxisAlignedBB b=new AxisAlignedBB(0d,0d,0d,1d,2d,3d); return b.getXsize()+b.getYsize()+b.getZsize()+b.getSize()+b.getCenter().z;}"

    @Test fun bothDialectsKeepNativeExtentAndMidpoint() {
        val (a,r)=run("official",body)
        val m=body.replace("getXsize","getXSize").replace("getYsize","getYSize")
            .replace("getZsize","getZSize").replace("getSize","getAverageEdgeLength")
        val (b,q)=run("mcp",m,mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        assertEquals(Files.readString(a),Files.readString(b))
        assertTrue(Files.readString(a).contains("b.getSize()+b.getCenter().z"))
    }

    @Test fun borrowedOrReassignedBoxesCannotWrite() {
        for((name,s) in mapOf("borrowed" to "double size(AxisAlignedBB b){return b.getSize();}",
            "reassigned" to "double size(AxisAlignedBB p){AxisAlignedBB b=new AxisAlignedBB(0,0,0,1,1,1);b=p;return b.getXsize();}")) {
            val (f,r)=run(name,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun boxedCoordinateAndEscapingCenterCannotWrite() {
        for((name,s) in mapOf("boxed" to "double center(Double n){return new AxisAlignedBB(n,0,0,1,1,1).getCenter().x;}",
            "escape" to "Object center(){return new AxisAlignedBB(0,0,0,1,1,1).getCenter();}")) {
            val (f,r)=run(name,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun reversedAuthorityCannotWrite() {
        val (f,r)=run("reverse",body,reversed=true)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(source(body),Files.readString(f))
    }
}
