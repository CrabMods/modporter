package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ClosedBooleanNbtTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.closedBooleanNbt."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165ClosedNbtPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165ClosedNbtPass.booleanProfile,old,target,"").joinToString("\n"))
        return Forge1165ClosedNbtPass(marker,stringsOnly=false,booleansOnly=true)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.nbt.CompoundNBT; class W { "+code+" }")
        return f
    }

    @Test fun retainsBooleanLiteralKeyAndPrimitiveArgument() {
        val f=source("boolean f(boolean a){ CompoundNBT n=new CompoundNBT(); n.putBoolean(\"k\",a); return n.contains(\"k\",1)&&n.getBoolean(\"k\"); }")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val s=Files.readString(f)
        assertTrue("new net.minecraft.nbt.CompoundTag()" in s)
        assertTrue("n.putBoolean(\"k\",a)" in s)
        assertTrue("n.contains(\"k\",1)&&n.getBoolean(\"k\")" in s)
    }

    @Test fun doesNotReplaceNumericCoercionsOrType99() {
        val f=source("boolean f(){ CompoundNBT n=new CompoundNBT(); n.putInt(\"k\",256); return n.contains(\"k\",99)&&n.getBoolean(\"k\"); }")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun doesNotCaptureAuthoredCallbackOrDynamicKey() {
        val f=source("java.util.function.Supplier<Boolean> f(String k){ CompoundNBT n=new CompoundNBT(); n.putBoolean(k,true); return ()->n.getBoolean(k); }")
        val original=Files.readString(f)
        val r=pass(sdk("official")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongRoleRefused() {
        val f=source("boolean f(){ CompoundNBT n=new CompoundNBT(); return n.getBoolean(\"k\"); }")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
