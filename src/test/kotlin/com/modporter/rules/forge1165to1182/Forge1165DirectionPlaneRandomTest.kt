package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165DirectionPlaneRandomTest {
    @TempDir lateinit var root: Path
    private fun source(body:String)="package test; import java.util.Random; import net.minecraft.util.Direction; class Probe {$body}"
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.directionPlaneRandom.mcp" else "modporter.directionPlaneRandom.source")
        val target=System.getProperty("modporter.directionPlaneRandom.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165NearestDirectionPass.planeProfile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165NearestDirectionPass(marker,planeOnly=true).apply(project)
    }

    private val body="String draw(long seed){final Random r=new Random(seed);return Direction.Plane.VERTICAL.getRandomDirection(r).getAxis().name()+r.nextLong();}"

    @Test fun routesRebindBothDialectsToTheSameNativePlaneCall() {
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body.replace("getRandomDirection","random"),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        assertEquals(Files.readString(a),Files.readString(b))
        assertTrue(Files.readString(a).contains("net.minecraft.core.Direction.Plane.VERTICAL.getRandomDirection(r).getAxis().name()+r.nextLong()"))
    }

    @Test fun borrowedNullAndSubclassRngDoNotWrite() {
        for((key,arg) in mapOf("null" to "null","borrowed" to "r","subclass" to "new Random(1){}")) {
            val text="String draw(Random r){return Direction.Plane.HORIZONTAL.getRandomDirection($arg).name();}"
            val (f,r)=run(key,text)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(text),Files.readString(f))
        }
    }

    @Test fun mixedPlaneAndSixWayCallRefusesTheWholeCohort() {
        val text=body+"String six(){return Direction.getRandom(new Random(1)).name();}"
        val (f,r)=run("mixed",text)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(source(text),Files.readString(f))
    }

    @Test fun inverseSdkAuthorityDoesNotWrite() {
        val (f,r)=run("reverse",body,reversed=true)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(source(body),Files.readString(f))
    }
}
