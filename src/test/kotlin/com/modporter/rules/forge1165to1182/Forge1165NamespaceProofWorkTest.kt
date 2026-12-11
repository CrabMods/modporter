package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NamespaceProofWorkTest {
    @TempDir lateinit var root: Path
    private val events=mutableListOf<Forge1165NamespaceProofWork>()

    private fun select(math:Boolean, badMap:Boolean=false):com.modporter.core.pipeline.Pass {
        val pins=listOf("old","target","tsrg","moj").map { System.getProperty("modporter.native.namespace.$it") }.toMutableList()
        assumeTrue(pins.all { it!=null },"Supply four independently pinned Forge native inputs")
        if(badMap) pins[2]=Files.writeString(root.resolve("wrong.tsrg"),"not the official map\n").toString()
        val profile=if(math) Forge1165NativeNamespacePass.scalarProfile else Forge1165NativeNamespacePass.profile
        val marker=Files.writeString(root.resolve("selected.marker"),(listOf(profile)+pins).joinToString("\n",postfix="\n"))
        return requireNotNull(Forge1165NativeNamespacePass.optInObserved(marker,selectScalars=math) { events.add(it) })
    }
    private fun insert(text:String):Path {
        val file=root.resolve("src/main/java/proof/Case.java")
        Files.createDirectories(file.parent)
        return Files.writeString(file,text.trimIndent()+"\n")
    }
    private fun count(step:Forge1165NamespaceProofWork)=events.count { it==step }

    @Test fun mathOnlyStillPinsMapsAndRebindsTargetButNeverBuildsNamespaceCatalogue() {
        val pass=select(true)
        val file=insert("""
            package proof;
            import net.minecraft.util.math.MathHelper;
            final class Case { int draw(java.util.Random seed){return MathHelper.nextInt(seed,-1,1);} }
        """)
        val original=Files.readString(file)
        val report=pass.analyze(root)
        assertEquals(1,report.changeCount,report.errors.toString())
        assertEquals(0,report.errorCount)
        assertEquals(original,Files.readString(file))
        assertEquals(4,count(Forge1165NamespaceProofWork.MAPPING_PIN))
        assertEquals(0,count(Forge1165NamespaceProofWork.CLASS_CATALOGUE))
        assertEquals(0,count(Forge1165NamespaceProofWork.TARGET_PACKAGE_OR_TYPE))
        assertEquals(1,count(Forge1165NamespaceProofWork.TARGET_SOURCE_BINDING))
    }

    @Test fun nativeWildcardStillRequestsTargetPackageProofAndRetainsDiagnostic() {
        val pass=select(true)
        insert("""
            package proof;
            import net.minecraft.util.math.vector.*;
            final class Case {
                int keepPackageDiagnostic(){return net.minecraft.util.math.MathHelper.clamp(2,1,3);}
            }
        """)
        val report=pass.analyze(root)
        assertTrue(report.skipped.any { "Unchanged wildcard needs package/consumer migration: net.minecraft.util.math.vector.*" in it },report.toString())
        assertEquals(4,count(Forge1165NamespaceProofWork.MAPPING_PIN))
        assertEquals(0,count(Forge1165NamespaceProofWork.CLASS_CATALOGUE))
        assertEquals(1,count(Forge1165NamespaceProofWork.TARGET_PACKAGE_OR_TYPE))
        assertEquals(1,count(Forge1165NamespaceProofWork.TARGET_SOURCE_BINDING))
    }

    @Test fun namespaceModeRetainsCatalogueAndNativeEnumTypeChecks() {
        val pass=select(false)
        insert("""
            package proof;
            import net.minecraft.world.gen.Heightmap;
            final class Case { Heightmap.Type choose(){return Heightmap.Type.WORLD_SURFACE;} }
        """)
        val report=pass.analyze(root)
        assertEquals(1,report.changeCount,report.toString())
        assertEquals(0,report.errorCount)
        assertEquals(4,count(Forge1165NamespaceProofWork.MAPPING_PIN))
        assertEquals(1,count(Forge1165NamespaceProofWork.CLASS_CATALOGUE))
        assertEquals(1,count(Forge1165NamespaceProofWork.TARGET_PACKAGE_OR_TYPE))
        assertEquals(1,count(Forge1165NamespaceProofWork.TARGET_SOURCE_BINDING))
    }

    @Test fun mathematicalProfileStillRejectsUnpinnedMappingBeforeAnySourceWrite() {
        val pass=select(true,badMap=true)
        val file=insert("""
            package proof;
            import net.minecraft.util.math.MathHelper;
            final class Case { int f(float x){return MathHelper.floor(x);} }
        """)
        val before=Files.readString(file)
        val report=pass.apply(root)
        assertEquals(1,report.errorCount)
        assertEquals(0,report.changeCount)
        assertEquals(before,Files.readString(file))
        assertTrue(report.errors.any { "Namespace mapping does not match independently pinned producer bytes" in it })
        assertEquals(1,count(Forge1165NamespaceProofWork.MAPPING_PIN))
        assertEquals(0,count(Forge1165NamespaceProofWork.TARGET_SOURCE_BINDING))
    }
}
