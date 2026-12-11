package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165ResourceIdObservationTest {
    @TempDir lateinit var temp: Path
    private val old = "net.minecraft.util.ResourceLocation"
    private val target = "net.minecraft.resources.ResourceLocation"

    private fun profile(swap: Boolean = false): Path {
        val configured = listOf("old", "target", "old-brigadier", "target-brigadier").map {
            System.getProperty("modporter.forgeResourceId.$it")
        }
        assumeTrue(configured.all { it != null }, "Stock source/target translation SDKs and Brigadier inputs not configured")
        val paths = configured.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("native-proof")
        val ordered = if (swap) listOf(paths[1], paths[0], paths[2], paths[3]) else paths
        Files.writeString(marker, (listOf(Forge1165TranslatableConstructorPass.resourceProfile) + ordered).joinToString("\n", postfix = "\n"))
        return marker
    }

    private fun source(body: String): Path {
        val file = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, "import $old;\nfinal class Proof { $body }\n")
        return file
    }

    @Test fun primitivePathAndQualifiedLiteralHaveClosedTextualResults() {
        val p=source("""
            static final String NS="example";
            String k(int variant) {return new ResourceLocation(NS,"texture/" + variant + ".png").toString();}
            String j() {return new ResourceLocation("minecraft:stone").getPath();}
        """)
        val pre=Files.readString(p)
        val pass=Forge1165TranslatableConstructorPass(profile(), resourceId=true)
        assertEquals(2,pass.analyze(temp).acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
        assertEquals(2,pass.apply(temp).acceptedMatches.size)
        assertTrue("new $target(NS,\"texture/\" + variant + \".png\").toString()" in Files.readString(p))
        assertTrue("new $target(\"minecraft:stone\").getPath()" in Files.readString(p))
    }

    @Test fun dynamicGrammarAndNonIntegerPreventWholeCohortWrites() {
        val p=source("""
            String ok(){return new ResourceLocation("a:b").getNamespace();}
            String bad1(String input){return new ResourceLocation("a","root/" + input).getPath();}
            String bad2(float input){return new ResourceLocation("a","root/" + input).getPath();}
            String bad3(){return new ResourceLocation("a","invalid:X").getPath();}
        """)
        val pre=Files.readString(p)
        val r=Forge1165TranslatableConstructorPass(profile(), resourceId=true).apply(temp)
        assertEquals(4,r.refusals.size)
        assertEquals(0,r.acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun nullPathAndPublicResourceReturnAreRefused() {
        val p=source("""
            public ResourceLocation open(){return new ResourceLocation("minecraft:stone");}
            String bad(){return new ResourceLocation("a",(String)null).getPath();}
        """)
        val pre=Files.readString(p)
        val r=Forge1165TranslatableConstructorPass(profile(), resourceId=true).apply(temp)
        assertEquals(2,r.refusals.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun reversedExactSdkRolesFailBeforeWrite() {
        val p=source("String k(){return new ResourceLocation(\"a:b\").toString();}")
        val pre=Files.readString(p)
        val r=Forge1165TranslatableConstructorPass(profile(swap=true), resourceId=true).apply(temp)
        assertEquals(1,r.errors.size)
        assertEquals(pre,Files.readString(p))
    }
}
