package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165DirectionRngTest {
    @TempDir lateinit var root: Path
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.directionRng.mcp" else "modporter.directionRng.source")
        val target=System.getProperty("modporter.directionRng.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165NearestDirectionPass.randomProfile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165NearestDirectionPass(marker,randomOnly=true).apply(project)
    }
    private fun source(body:String)="package test; import net.minecraft.util.Direction; import java.util.Random; class Probe {$body}"
    private val body="String name(long n){final Random r=new Random(n);r.nextInt(10);return Direction.getRandom(r).name()+r.nextLong();}"

    @Test fun bothDialectsRetainTheOriginalSeededGenerator() {
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body.replace("getRandom","getRandomDirection"),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        assertEquals(Files.readString(a),Files.readString(b))
        assertTrue(Files.readString(a).contains("r.nextInt(10);return net.minecraft.core.Direction.getRandom(r).name()+r.nextLong()"))
    }

    @Test fun borrowedNullAndSubclassRngsRemainUntouched() {
        for((name,s) in mapOf("borrowed" to "String a(Random r){return Direction.getRandom(r).name();}",
            "null" to "String a(){return Direction.getRandom(null).name();}",
            "override" to "String a(){return Direction.getRandom(new Random(1L){public int nextInt(int n){return -1;}}).name();}")) {
            val (f,r)=run(name,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun directionEscapeIsNotChanged() {
        val s="Direction a(){return Direction.getRandom(new Random(3L));}"
        val (f,r)=run("escape",s)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(source(s),Files.readString(f))
    }

    @Test fun inverseAuthorityCannotWrite() {
        val (f,r)=run("inverse",body,reversed=true)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(source(body),Files.readString(f))
    }
}
