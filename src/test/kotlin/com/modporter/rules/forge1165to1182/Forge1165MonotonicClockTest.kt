package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165MonotonicClockTest {
    @TempDir lateinit var root: Path
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.monotonicClock.mcp" else "modporter.monotonicClock.source")
        val target=System.getProperty("modporter.monotonicClock.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165MonotonicClockPass.profile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165MonotonicClockPass(marker).apply(project)
    }
    private fun source(body:String)="package test; import net.minecraft.util.Util; class Probe {$body}"
    private val body="long age(long start){return Util.getMillis()-start;} long nanos(){return Util.getNanos();}"
    @Test fun sourceDialectsConvergeOnNativeMonotonicReaders() {
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body.replace("getMillis","milliTime").replace("getNanos","nanoTime"),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        assertEquals(Files.readString(a),Files.readString(b))
        assertTrue(Files.readString(a).contains("net.minecraft.Util.getMillis()-start"))
    }
    @Test fun supplierAndEpochRemainUntouched() {
        for((name,s) in mapOf("supplier" to "long read(){Util.timeSource=null;return Util.getMillis();}",
            "epoch" to "long now(){return Util.getEpochMillis();}")) {
            val (f,r)=run(name,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }
    @Test fun methodReferencesAndEvaluatedQualifiersAreNotAdmitted() {
        for((name,s) in mapOf("reference" to "java.util.function.LongSupplier now(){return Util::getMillis;}",
            "qualified" to "long now(Util u){return u.getMillis();}")) {
            val (f,r)=run(name,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }
    @Test fun inverseAuthorityCannotWrite() {
        val (f,r)=run("reverse",body,reversed=true)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(source(body),Files.readString(f))
    }
}
