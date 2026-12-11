package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ClosedNbtDoubleListTest {
    @TempDir lateinit var root: Path

    private fun run(mode: String, source: String, reverse: Boolean = false): Pair<Path, com.modporter.core.pipeline.PassResult> {
        val old = System.getProperty("modporter.doubleList.source")
        val target = System.getProperty("modporter.doubleList.target")
        assumeTrue(old != null && target != null, "Requires two pinned stock Forge SDKs")
        val project = Files.createDirectory(root.resolve(mode))
        val f = project.resolve("src/main/java/proof/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f, source)
        val marker = root.resolve("$mode.marker")
        val inputs = if (reverse) "$target\n$old" else "$old\n$target"
        Files.writeString(marker, "${Forge1165ClosedNbtListPass.doubleProfile}\n$inputs\n")
        return f to Forge1165ClosedNbtListPass(marker,doubleList=true).apply(project)
    }




    private fun source(body:String) = "package proof; import net.minecraft.nbt.ListNBT; import net.minecraft.nbt.DoubleNBT; public class Probe { double read(){$body} }"

    @Test fun orderedNativeAppendAndScalarRead() {
        val (f,r)=run("positive",source("ListNBT t=new ListNBT(); t.add(DoubleNBT.valueOf(-0d)); t.add(DoubleNBT.valueOf(4d)); return t.getDouble(1);"))
        assertEquals(1,r.changes.size)
        assertTrue(r.skipped.isEmpty())
        assertTrue(r.errors.isEmpty())
        assertTrue(Files.readString(f).contains("net.minecraft.nbt.DoubleTag.valueOf(-0d)"))
        assertTrue(Files.readString(f).contains("net.minecraft.nbt.DoubleTag.valueOf(4d)"))
    }

    @Test fun rawReadAndAliasCannotWrite() {
        for ((name,body) in listOf("raw" to "ListNBT t=new ListNBT(); t.add(DoubleNBT.valueOf(1d)); return ((DoubleNBT)t.get(0)).getAsDouble();",
            "alias" to "ListNBT t=new ListNBT(); t.add(DoubleNBT.valueOf(2d)); ListNBT t2=t; return t2.getDouble(0);")) {
            val before=source(body)
            val (f,r)=run(name,before)
            assertTrue(r.skipped.isNotEmpty())
            assertTrue(r.changes.isEmpty())
            assertEquals(before,Files.readString(f))
        }
    }

    @Test fun refusesMixedNativeTags() {
        val before=source("ListNBT t=new ListNBT(); t.add(DoubleNBT.valueOf(1d)); t.add(net.minecraft.nbt.IntNBT.valueOf(1)); return t.getDouble(0);")
        val (f,r)=run("mixed",before)
        assertTrue(r.skipped.isNotEmpty())
        assertTrue(r.changes.isEmpty())
        assertEquals(before,Files.readString(f))
    }

    @Test fun inverseRolesCannotWrite() {
        val before=source("ListNBT t=new ListNBT(); t.add(DoubleNBT.valueOf(1d)); return t.getDouble(0);")
        val (f,r)=run("inverse",before,reverse=true)
        assertTrue(r.errors.isNotEmpty())
        assertTrue(r.changes.isEmpty())
        assertEquals(before,Files.readString(f))
    }
}
