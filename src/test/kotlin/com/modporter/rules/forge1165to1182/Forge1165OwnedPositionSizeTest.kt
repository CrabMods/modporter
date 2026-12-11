package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedPositionSizeTest {
    @TempDir lateinit var root: Path
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.ownedPositionSize.mcp" else "modporter.ownedPositionSize.source")
        val target=System.getProperty("modporter.ownedPositionSize.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165OwnedPositionSizePass.profile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165OwnedPositionSizePass(marker).apply(project)
    }
    private fun source(body:String)="package test; import net.minecraft.util.math.BlockPos; class Probe {$body}"
    private val body="int size(){final BlockPos a=new BlockPos(1,2,3);final BlockPos b=new BlockPos(3,4,5);final BlockPos z=b.subtract(a).offset(1,1,1);return z.getX()*z.getY()*z.getZ();}"

    @Test fun bothDialectsKeepExactSignedArithmetic() {
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body.replace(".offset(", ".add("),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        assertEquals(Files.readString(a),Files.readString(b))
        assertTrue(Files.readString(a).contains("b.subtract(a).offset(1,1,1)"))
    }

    @Test fun borrowedAndEscapingAreNotChanged() {
        for((name,s) in mapOf("borrowed" to "int k(BlockPos p){return p.subtract(new BlockPos(1,2,3)).offset(1,1,1).getX();}",
            "escape" to body.replace("return z.getX()", "System.out.println(z);return z.getX()"))) {
            val (f,r)=run(name,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun nullAndFractionalAreNotChanged() {
        for((name,s) in mapOf("null" to body.replace("subtract(a)", "subtract(null)"),
            "fractional" to body.replace("offset(1,1,1)", "offset(0.5,1,1)"))) {
            val (f,r)=run(name,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun reversedAuthorityCannotWrite() {
        val (f,r)=run("reversed",body,reversed=true)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(source(body),Files.readString(f))
    }
}
