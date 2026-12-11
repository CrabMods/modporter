package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ResourceTryParseTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.resourceTryParse."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165ResourceTryParsePass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165ResourceTryParsePass.profile,old,target,"").joinToString("\n"))
        return Forge1165ResourceTryParsePass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.util.ResourceLocation; class W { "+code+" }")
        return f
    }

    @Test fun keepsInstanceofShortCircuitAndOriginalCast() {
        val f=source("java.util.function.Predicate<Object> f(){return s->s instanceof String && ResourceLocation.tryCreate((String)s)!=null;}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("s instanceof String && net.minecraft.resources.ResourceLocation.tryParse((String)s)!=null" in Files.readString(f))
    }

    @Test fun neverNormalizesInvalidStringIntoAResource() {
        val f=source("boolean f(){return null==ResourceLocation.tryParse(\"a:b:c\");}")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("null==net.minecraft.resources.ResourceLocation.tryParse(\"a:b:c\")" in Files.readString(f))
    }

    @Test fun fieldRereadAndNullAreNotProvedByInstanceof() {
        val f=source("Object s; boolean f(){return s instanceof String && ResourceLocation.tryCreate((String)s)!=null;} boolean g(){return ResourceLocation.tryCreate(null)!=null;}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongRoleRefused() {
        val f=source("boolean f(){return ResourceLocation.tryCreate(\"a:b\")!=null;}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
