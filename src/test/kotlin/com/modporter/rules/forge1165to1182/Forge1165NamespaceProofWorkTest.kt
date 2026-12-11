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
    private val mappingIO=mutableListOf<Forge1165MappingIO>()
    private var eachPairBytes=0
    private var eachPairChars=0

    private fun select(math:Boolean, badMap:Boolean=false):com.modporter.core.pipeline.Pass {
        val pins=listOf("old","target","tsrg","moj").map { System.getProperty("modporter.native.namespace.$it") }.toMutableList()
        assumeTrue(pins.all { it!=null },"Supply four independently pinned Forge native inputs")
        eachPairBytes=pins.drop(2).sumOf { Files.size(Path.of(requireNotNull(it))).toInt() }
        eachPairChars=pins.drop(2).sumOf { Files.readString(Path.of(requireNotNull(it))).length }
        if(badMap) pins[2]=Files.write(root.resolve("wrong.tsrg"), byteArrayOf(0x80.toByte(),0xff.toByte(),0,65)).toString()
        val profile=if(math) Forge1165NativeNamespacePass.scalarProfile else Forge1165NativeNamespacePass.profile
        val marker=Files.writeString(root.resolve("selected.marker"),(listOf(profile)+pins).joinToString("\n",postfix="\n"))
        return requireNotNull(Forge1165NativeNamespacePass.optInObserved(marker,selectScalars=math,
            observeProof={ events.add(it) },observeMappingIO={ mappingIO.add(it) }))
    }
    private fun insert(text:String):Path {
        val file=root.resolve("src/main/java/proof/Case.java")
        Files.createDirectories(file.parent)
        return Files.writeString(file,text.trimIndent()+"\n")
    }
    private fun count(step:Forge1165NamespaceProofWork)=events.count { it==step }
    private fun printIO(label:String) {
        println("MAPPING_IO $label reads=${mappingIO.size} bytes=${mappingIO.sumOf { it.readBytes }} " +
            "fullPayloadBytes=${mappingIO.sumOf { it.fullPayloadBytes }} decodedChars=${mappingIO.sumOf { it.decodedTextChars }} " +
            "buffers=${mappingIO.map { it.scratchBufferBytes }}")
    }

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
        assertEquals(0,count(Forge1165NamespaceProofWork.MAPPING_TEXT))
        assertEquals(0,count(Forge1165NamespaceProofWork.CLASS_CATALOGUE))
        assertEquals(2*eachPairBytes,mappingIO.sumOf { it.readBytes })
        assertEquals(0,mappingIO.sumOf { it.fullPayloadBytes })
        assertEquals(0,mappingIO.sumOf { it.decodedTextChars })
        assertEquals(4,mappingIO.size)
        assertTrue(mappingIO.all { it.scratchBufferBytes==65536 })
        assertEquals(0,count(Forge1165NamespaceProofWork.TARGET_PACKAGE_OR_TYPE))
        assertEquals(1,count(Forge1165NamespaceProofWork.TARGET_SOURCE_BINDING))

        printIO("math-analyze")
        events.clear(); mappingIO.clear()
        val applied=pass.apply(root)
        assertEquals(1,applied.changeCount,applied.errors.toString())
        assertTrue("net.minecraft.util.Mth.nextInt(seed,-1,1)" in Files.readString(file))
        // Apply additionally pins both maps once more after staging and before publication.
        assertEquals(6,count(Forge1165NamespaceProofWork.MAPPING_PIN))
        assertEquals(3*eachPairBytes,mappingIO.sumOf { it.readBytes })
        assertTrue(mappingIO.all { it.scratchBufferBytes==65536 && it.fullPayloadBytes==0 && it.decodedTextChars==0 })
        assertEquals(6,mappingIO.size)
        printIO("math-apply")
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
        assertEquals(0,count(Forge1165NamespaceProofWork.MAPPING_TEXT))
        assertEquals(0,count(Forge1165NamespaceProofWork.CLASS_CATALOGUE))
        assertEquals(2*eachPairBytes,mappingIO.sumOf { it.readBytes })
        assertEquals(0,mappingIO.sumOf { it.fullPayloadBytes })
        assertEquals(0,mappingIO.sumOf { it.decodedTextChars })
        assertEquals(4,mappingIO.size)
        assertTrue(mappingIO.all { it.scratchBufferBytes==65536 })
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
        assertEquals(2,count(Forge1165NamespaceProofWork.MAPPING_TEXT))
        assertEquals(1,count(Forge1165NamespaceProofWork.CLASS_CATALOGUE))
        assertEquals(2*eachPairBytes,mappingIO.sumOf { it.readBytes })
        assertEquals(eachPairBytes,mappingIO.sumOf { it.fullPayloadBytes })
        assertEquals(eachPairChars,mappingIO.sumOf { it.decodedTextChars })
        assertEquals(listOf(0,0,65536,65536),mappingIO.map { it.scratchBufferBytes })
        printIO("namespace-enum")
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
        assertEquals(listOf(Forge1165MappingIO(4,0,0,65536)),mappingIO)
        printIO("bad-mapping")
        assertEquals(0,count(Forge1165NamespaceProofWork.MAPPING_TEXT))
        assertEquals(0,count(Forge1165NamespaceProofWork.TARGET_SOURCE_BINDING))
    }
}
