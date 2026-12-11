package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165StockEntitySerializerTest {
    @TempDir lateinit var root: Path
    private fun source(body:String)="package test; import net.minecraft.network.datasync.DataSerializers; class Probe {$body}"
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.stockSerializer.mcp" else "modporter.stockSerializer.source")
        val target=System.getProperty("modporter.stockSerializer.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165StockEntitySerializerPass.profile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165StockEntitySerializerPass(marker).apply(project)
    }

    private val body="""String id(){return DataSerializers.INT.copy(-17)+":"+DataSerializers.STRING.createAccessor(254).getId();}"""

    @Test fun preservesGenericRoleAndExplicitIdWithoutAllocation() {
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body.replace(".INT", ".VARINT").replace(".copy(", ".copyValue(").replace(".createAccessor(", ".createKey("),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        val out=Files.readString(a)
        assertEquals(out,Files.readString(b))
        assertTrue(out.contains("EntityDataSerializers.INT.copy(-17)"))
        assertTrue(out.contains("EntityDataSerializers.STRING.createAccessor(254).getId()"))
        assertFalse(out.contains("defineId"))
    }

    @Test fun opaqueCopyAndDynamicOrOutOfRangeAccessorDoNotWrite() {
        for((key,s) in mapOf("dynamic-value" to "int f(int n){return DataSerializers.INT.copy(n);}",
            "dynamic-id" to "int f(int n){return DataSerializers.INT.createAccessor(n).getId();}",
            "outside" to "int f(){return DataSerializers.INT.createAccessor(255).getId();}")) {
            val (f,r)=run(key,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun registryAndEscapingHandleAreNotAdmitted() {
        for((name,s) in mapOf("get" to "Object f(){return DataSerializers.getSerializer(1);}",
            "escape" to "Object f(){return DataSerializers.BOOLEAN.createAccessor(9);}")) {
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
