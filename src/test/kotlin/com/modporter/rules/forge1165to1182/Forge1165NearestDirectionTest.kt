package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NearestDirectionTest {
    @TempDir lateinit var root: Path
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.nearestDirection.mcp" else "modporter.nearestDirection.source")
        val target=System.getProperty("modporter.nearestDirection.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165NearestDirectionPass.profile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165NearestDirectionPass(marker).apply(project)
    }
    private fun source(body:String)="package test; import net.minecraft.util.Direction; class Probe {$body}"
    private val body="String both(double x,float y){return Direction.getNearest(x,0.0d,0.0d).getAxis().name()+Direction.getNearest(y,0.0f,0.0f).name();}"

    @Test fun bothDialectOverloadsConvergeWithoutChangingArguments() {
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body.replace("getNearest","getFacingFromVector"),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        assertEquals(Files.readString(a),Files.readString(b))
        assertTrue(Files.readString(a).contains("Direction.getNearest(x,0.0d,0.0d).getAxis().name()"))
        assertTrue(Files.readString(a).contains("Direction.getNearest(y,0.0f,0.0f).name()"))
    }

    @Test fun directionAndAxisValuesMayNotEscape() {
        for((name,s) in mapOf("dir" to "Direction get(){return Direction.getNearest(1.0,0.0,0.0);}",
            "axis" to "Direction.Axis get(){return Direction.getNearest(1f,0f,0f).getAxis();}")) {
            val (f,r)=run(name,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun boxedOperandsAndForeignDialectAreRefused() {
        for((name,s) in mapOf("boxed" to "String get(Float f){return Direction.getNearest(f,0f,0f).name();}",
            "wrong" to body.replace("getNearest","getFacingFromVector"))) {
            val (f,r)=run(name,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun reversedAuthorityCannotWrite() {
        val (f,r)=run("inverse",body,reversed=true)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(source(body),Files.readString(f))
    }
}
