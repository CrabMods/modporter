package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedPrimitiveRegistryExperienceCohortPassTest {
    @TempDir lateinit var tmp:Path
    private fun rule():ForgeTypedPartialMathCohortPass {
        val path=System.getenv("MODPORTER_FORGE189_REGISTRY_COHORT_INPUTS")
        assumeTrue(!path.isNullOrBlank())
        return ForgeTypedPartialMathCohortPass(Path.of(requireNotNull(path)),registry=true)
    }
    private fun write(root:Path,name:String,source:String):Path =
        Files.writeString(Files.createDirectories(root.resolve("src/main/java")).resolve("$name.java"),source)
    @Test fun reusesPublishedSchemasWithoutChangingFakeMembers() {
        val pass=rule()
        val root=Files.createDirectory(tmp.resolve("project"))
        val native="import net.minecraft.init.Items; class A { Object a(){return Items.cooked_porkchop;} Object b(){return net.minecraft.init.Blocks.ender_chest;} }"
        val fake="class B { static class Items { static Object cooked_porkchop; } Object a(){return Items.cooked_porkchop;} }"
        val a=write(root,"A",native); val b=write(root,"B",fake)
        val actual=pass.apply(root)
        assertEquals(2,actual.acceptedMatches.size)
        assertEquals(1,actual.changes.size)
        assertEquals(native.replace("cooked_porkchop","COOKED_PORKCHOP").replace("ender_chest","ENDER_CHEST"),Files.readString(a))
        assertEquals(fake,Files.readString(b))
    }
    @Test fun evaluatedStockStaticQualifierIsNotErased() {
        val pass=rule()
        val root=Files.createDirectory(tmp.resolve("project"))
        val source="import net.minecraft.init.Items; class A { Items get(){ throw new RuntimeException(); } Object a(){return get().cooked_porkchop;} }"
        val a=write(root,"A",source)
        val actual=pass.apply(root)
        assertTrue(actual.refusals.isNotEmpty())
        assertEquals(source,Files.readString(a))
    }
    @Test fun excludesTheKnownLegacyPotionMetadataContract() {
        val pass=rule()
        val root=Files.createDirectory(tmp.resolve("project"))
        val source="import net.minecraft.init.Items; class A { Object a(){return Items.potionitem;} Object b(){return Items.cooked_porkchop;} }"
        val a=write(root,"A",source)
        val actual=pass.apply(root)
        assertTrue(actual.refusals.single().reason.contains("potion metadata"))
        assertEquals(source,Files.readString(a))
    }
}
