package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165StaticPrimitiveAccessTransformTest {
    @TempDir lateinit var root:Path
    private fun input(role:String):String {
        val v=System.getProperty("modporter.staticPrimitiveAt."+role)
        assumeTrue(v!=null,"Supply exact native compiler proof role $role")
        return requireNotNull(v)
    }
    private fun pass(oldMap:String=input("oldMap"),newMap:String=input("targetMap"),
        old:String=input("official"),target:String=input("target")):Forge1165StaticPrimitiveAccessTransformPass {
        val marker=root.resolve("route-inputs")
        Files.writeString(marker,listOf(Forge1165StaticPrimitiveAccessTransformPass.profile,old,target,oldMap,newMap,"").joinToString("\n"))
        return Forge1165StaticPrimitiveAccessTransformPass(marker)
    }
    private fun at(code:String):Path {
        val f=root.resolve("src/main/resources/META-INF/accesstransformer.cfg")
        Files.createDirectories(f.parent)
        return Files.writeString(f,code)
    }
    private val example="public net.minecraft.client.renderer.FogRenderer field_205093_c # original comment\r\n"
    @Test fun mappedFieldPreservesAuthorFormatting() {
        val f=at(example);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(example,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertEquals(example.replace("field_205093_c","f_109010_"),Files.readString(f))
    }
    @Test fun mixedAndFinalMutationNeverWritePartially() {
        val raw=example+"public-f net.minecraft.item.Item field_77699_b\r\n"
        val f=at(raw);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(raw,Files.readString(f))
    }
    @Test fun inverseMapPairNeverWrites() {
        val f=at(example)
        assertTrue(pass(input("targetMap"),input("oldMap")).apply(root).errors.isNotEmpty())
        assertEquals(example,Files.readString(f))
    }
    @Test fun mcpSnapshotIsNotTheExpectedOfficialFieldProof() {
        val f=at(example)
        assertTrue(pass(old=input("old")).apply(root).errors.isNotEmpty())
        assertEquals(example,Files.readString(f))
    }
}
