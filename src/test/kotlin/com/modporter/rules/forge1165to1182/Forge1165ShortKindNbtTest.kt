package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ShortKindNbtTest {
    @TempDir lateinit var root: Path
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.shortKindNbt.mcp" else "modporter.shortKindNbt.source")
        val target=System.getProperty("modporter.shortKindNbt.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165ClosedNbtPass.shortKindProfile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165ClosedNbtPass(marker,stringsOnly=false,shortKindOnly=true).apply(project)
    }
    private fun source(body:String)="package test; import net.minecraft.nbt.CompoundNBT; import net.minecraftforge.common.util.Constants.NBT; class Probe {$body}"
    private val fresh="final CompoundNBT n=new CompoundNBT();"

    @Test fun bothNamingRolesEmitIdenticalTypedKindCall() {
        val body="byte kind(){${fresh}n.putShort(\"s\",(short)-32768);return n.contains(\"s\",NBT.TAG_SHORT)?n.getTagType(\"s\"):(byte)0;}"
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body.replace("getTagType","getTagId"),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        assertEquals(Files.readString(a),Files.readString(b))
        assertTrue(Files.readString(a).contains("((int) net.minecraft.nbt.Tag.TAG_SHORT)"))
        assertTrue(Files.readString(a).contains("n.getTagType(\"s\")"))
    }

    @Test fun borrowedAndBoxedAreNotChanged() {
        for((name,body) in mapOf("borrowed" to "short run(CompoundNBT t){return t.getShort(\"s\");}",
            "boxed" to "void run(Short v){${fresh}n.putShort(\"s\",v);}")) {
            val (f,r)=run(name,body)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(body),Files.readString(f))
        }
    }

    @Test fun wrongDiscriminatorAndGetterAreNotChanged() {
        for((name,body) in mapOf("kind" to "boolean run(){${fresh}return n.contains(\"s\",NBT.TAG_BYTE);}",
            "dialect" to "byte run(){${fresh}return n.getTagId(\"s\");}")) {
            val (f,r)=run(name,body)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(body),Files.readString(f))
        }
    }

    @Test fun reversedAuthorityCannotWrite() {
        val body="short run(){${fresh}return n.getShort(\"s\");}"
        val (f,r)=run("reversed",body,reversed=true)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(source(body),Files.readString(f))
    }
}
