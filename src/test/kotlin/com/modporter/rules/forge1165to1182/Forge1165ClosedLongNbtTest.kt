package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ClosedLongNbtTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.closedLongNbt."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165ClosedNbtPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165ClosedNbtPass.longProfile,old,target,"").joinToString("\n"))
        return Forge1165ClosedNbtPass(marker,stringsOnly=false,longsOnly=true)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.nbt.CompoundNBT; class W { "+code+" }")
        return f
    }

    @Test fun longPersistedAsLongWithoutNarrowing() {
        val f=source("long f(){CompoundNBT n=new CompoundNBT();n.putLong(\"k\",9007199254740993L); return n.contains(\"k\",4)?n.getLong(\"k\"):0L;}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val s=Files.readString(f)
        assertTrue("new net.minecraft.nbt.CompoundTag()" in s)
        assertTrue("putLong(\"k\",9007199254740993L)" in s)
        assertTrue("contains(\"k\",4)?n.getLong(\"k\")" in s)
    }

    @Test fun officialLongLiteralAndMissingGet() {
        val f=source("long f(){CompoundNBT n=new CompoundNBT();n.putLong(\"h\",Long.MIN_VALUE);return n.getLong(\"absent\");}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("putLong(\"h\",Long.MIN_VALUE)" in Files.readString(f))
    }

    @Test fun numericCoercionAndWrongDiscriminatorDoNotRewrite() {
        val f=source("long f(){CompoundNBT n=new CompoundNBT();n.putLong(\"k\",1L);n.putDouble(\"k\",1D);return n.contains(\"k\",99)?n.getLong(\"k\"):0;}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongRoleRefused() {
        val f=source("long f(){CompoundNBT n=new CompoundNBT();return n.getLong(\"k\");}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
