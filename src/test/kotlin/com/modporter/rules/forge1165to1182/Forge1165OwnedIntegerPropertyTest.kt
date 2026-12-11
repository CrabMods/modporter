package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedIntegerPropertyTest {
    @TempDir lateinit var root: Path
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.ownedIntegerProperty.mcp" else "modporter.ownedIntegerProperty.source")
        val target=System.getProperty("modporter.ownedIntegerProperty.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165OwnedIntegerPropertyPass.profile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165OwnedIntegerPropertyPass(marker).apply(project)
    }
    private fun source(body:String)="package test; import net.minecraft.state.IntegerProperty; class Probe {$body}"
    private val good="int k(){IntegerProperty p=IntegerProperty.create(\"rotated\",0,3);return p.getPossibleValues().size()+p.getValue(\"+03\").orElse(-1);}"
    @Test fun twoDialectsKeepCardinalityAndParsing() {
        val (a,r)=run("official",good)
        val (b,q)=run("mcp",good.replace("getPossibleValues","getAllowedValues").replace("getValue","parseValue"),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        assertEquals(Files.readString(a),Files.readString(b))
    }
    @Test fun publicAndBorrowedPropertyAreNotChanged() {
        for((n,s) in mapOf("borrowed" to "int k(IntegerProperty p){return p.getPossibleValues().size();}",
            "exposed" to "public static final IntegerProperty P=IntegerProperty.create(\"rotated\",0,3);int k(){return P.getPossibleValues().size();}")) {
            val (f,r)=run(n,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }
    @Test fun rangeAndOptionalEscapeAreNotChanged() {
        for((n,s) in mapOf("range" to good.replace("0,3","2,2"),
            "escape" to "Object k(){return IntegerProperty.create(\"rotated\",0,3).getValue(\"3\");}")) {
            val (f,r)=run(n,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }
    @Test fun inverseAuthorityCannotWrite() {
        val (f,r)=run("reverse",good,reversed=true)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(source(good),Files.readString(f))
    }
}
