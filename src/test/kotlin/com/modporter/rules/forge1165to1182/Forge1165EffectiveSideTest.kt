package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165EffectiveSideTest {
    @TempDir lateinit var root: Path
    private val oldOwner="net.minecraftforge.fml.common.thread.EffectiveSide"
    private val newOwner="net.minecraftforge.fml.util.thread.EffectiveSide"

    private fun probe(label: String, body: String, reverse: Boolean=false): Triple<String,String,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty("modporter.effectiveSide.old")
        val target=System.getProperty("modporter.effectiveSide.target")
        assumeTrue(old!=null && target!=null,"Pinned stock Forge universal and FMLCore components are required")
        val p=root.resolve(label); val src=p.resolve("src/main/java/Probe.java")
        Files.createDirectories(src.parent)
        val initial="import $oldOwner;\nfinal class Probe { $body }\n"
        Files.writeString(src,initial)
        val marker=root.resolve("$label.marker")
        val roles=if(reverse) "$target\n$old" else "$old\n$target"
        Files.writeString(marker,"${Forge1165EffectiveSidePass.profile}\n$roles\n")
        val pass=Forge1165EffectiveSidePass(marker)
        val analysis=pass.analyze(p)
        assertEquals(initial,Files.readString(src))
        val result=pass.apply(p)
        assertEquals(analysis.changes.size,result.changes.size)
        return Triple(initial,Files.readString(src),result)
    }

    @Test fun acceptsSourceAndTargetNativeOwnerAndPreservesBothPredicateNames() {
        val (before, after, result)=probe("positive",
            """String side(){return EffectiveSide.get().isClient()?"CL":"SV";}
               boolean gate(boolean eligible){return eligible && EffectiveSide.get().isServer();}""")
        assertNotEquals(before, after)
        assertTrue(after.contains("$newOwner.get().isClient()"))
        assertTrue(after.contains("eligible && $newOwner.get().isServer()"))
        assertTrue(result.errors.isEmpty() && result.skipped.isEmpty())
        assertEquals(1,result.changes.size)
    }

    @Test fun escapedResultOrMethodReferenceHoldsTheEntireUnit() {
        for ((index,extra) in listOf(
                "net.minecraftforge.fml.LogicalSide escaped(){return EffectiveSide.get();}",
                "java.util.function.Supplier<net.minecraftforge.fml.LogicalSide> ref=EffectiveSide::get;"
        ).withIndex()) {
            val (before,after,result)=probe("escape-$index","boolean f(){return EffectiveSide.get().isServer();} $extra")
            assertEquals(before,after)
            assertTrue(result.changes.isEmpty() && result.skipped.isNotEmpty())
        }
    }

    @Test fun reflectionLiteralHoldsTheEntireUnit() {
        val (before,after,result)=probe("reflection","boolean f(){return EffectiveSide.get().isServer();} String owner=\"$oldOwner\";")
        assertEquals(before,after)
        assertTrue(result.changes.isEmpty() && result.skipped.isNotEmpty())
    }

    @Test fun swappingComponentRolesCannotBeUsedAsEvidence() {
        val (before,after,result)=probe("wrong-role","boolean f(){return EffectiveSide.get().isServer();}",reverse=true)
        assertEquals(before,after)
        assertTrue(result.changes.isEmpty() && result.errors.isNotEmpty())
    }
}
