package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ByteLongArrayNbtTest {
    @TempDir lateinit var root: Path
    private fun run(name:String, body:String, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty("modporter.byteLongArrayNbt.source")
        val target=System.getProperty("modporter.byteLongArrayNbt.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165ClosedNbtPass.byteLongArrayProfile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165ClosedNbtPass(marker,stringsOnly=false,byteLongArraysOnly=true).apply(project)
    }
    private fun source(body:String)="package test; import net.minecraft.nbt.CompoundNBT; import net.minecraftforge.common.util.Constants.NBT; class Probe {$body}"
    private val fresh="final CompoundNBT n=new CompoundNBT();"

    @Test fun emitsTheNativeArrayTypesAndDiscriminators() {
        val body="boolean run(){$fresh n.putByteArray(\"b\",new byte[]{(byte)-128});n.putLongArray(\"l\",new long[]{Long.MIN_VALUE});return n.getByteArray(\"b\").length==1 && n.contains(\"b\", NBT.TAG_BYTE_ARRAY) && n.contains(\"l\", NBT.TAG_LONG_ARRAY);}"
        val (f,r)=run("ordinary",body)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertTrue(Files.readString(f).contains("((int) net.minecraft.nbt.Tag.TAG_BYTE_ARRAY)"))
        assertTrue(Files.readString(f).contains("((int) net.minecraft.nbt.Tag.TAG_LONG_ARRAY)"))
    }

    @Test fun unboundedOrEscapingAliasIsNotChanged() {
        for((name,body) in mapOf("unguarded" to "long run(){$fresh final long[] l=n.getLongArray(\"l\"); return l[0];}",
            "escaped" to "byte[] run(){$fresh return n.getByteArray(\"b\");}")) {
            val (f,r)=run(name,body)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(body),Files.readString(f))
        }
    }

    @Test fun unsupportedArrayAndTagKindsAreNotChanged() {
        for((name,body) in mapOf("foreign" to "void run(byte[] b){$fresh n.putByteArray(\"b\",b);}",
            "bad-kind" to "boolean run(){$fresh return n.contains(\"b\", NBT.TAG_INT_ARRAY);}")) {
            val (f,r)=run(name,body)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(body),Files.readString(f))
        }
    }

    @Test fun reversedAuthorityCannotWrite() {
        val body="int run(){$fresh return n.getByteArray(\"b\").length;}"
        val (f,r)=run("reversed",body,true)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(source(body),Files.readString(f))
    }
}
