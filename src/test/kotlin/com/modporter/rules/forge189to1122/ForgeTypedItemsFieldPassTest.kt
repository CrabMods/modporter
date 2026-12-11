package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedItemsFieldPassTest {
    @TempDir lateinit var temp: Path

    @Test fun selectorIsExplicitAndAbsentByDefault() {
        val route = MigrationRoute("forge-native-item-fields-test","forge@1.8.9","forge@1.12.2",
            listOf("forge189-forge1122"), "",RouteStatus.EXPERIMENTAL)
        val ctx = MigrationContext(route,PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
            allowExperimental = true)
        val p = Forge189ToForge1122RulePackProvider()
        assertTrue(p.create(ctx,PipelineOptions()).none { it is ForgeTypedItemsFieldPass })
        val selection = PipelineOptions(routeRuleInputs = root().resolve("profile.txt"),
            validatedRouteRuleInputProfile = ForgeTypedItemsFieldPass.profile)
        val selected = p.create(ctx,selection)
        assertTrue(selected.any { it is ForgeTypedItemsFieldPass })
        assertTrue(selected.none { it is ForgeTypedBlocksFieldPass || it is ForgeFreshIntBlockPosPass || it is ForgeItemsStaticFieldPass })
    }

    @Test fun rejectsUntrustedOldJarEvenWhenFileWouldBeANoop() {
        val project = root()
        val unit = source(project,"package proof; class A { int field; }")
        val untrusted = blankJar()
        blocked(project,unit,ForgeTypedItemsFieldPass(profile(untrusted,untrusted)),"old named SDK pin mismatch")
    }

    @Test fun importAndQualifiedSpellingAreStagedAndIdempotent() {
        val pass = exact()
        val a = root()
        val x = """
            package proof;
            import net.minecraft.init.Items;
            class A {
                Object[] read(){return new Object[]{Items /* preserve */ .cooked_porkchop, Items.gold_ingot};}
            }
        """.trimIndent()
        val oldA = source(a,x)
        val analyzed = pass.analyze(a)
        assertTrue(analyzed.errors.isEmpty(),analyzed.errors.toString())
        assertTrue(analyzed.changes.isNotEmpty())
        assertEquals(x,Files.readString(oldA))
        val expected = x.replace(".cooked_porkchop",".COOKED_PORKCHOP").replace(".gold_ingot",".GOLD_INGOT")
        apply(a,oldA,pass,expected)
        val repeat = pass.apply(a)
        assertTrue(repeat.errors.isEmpty(),repeat.errors.toString())
        assertTrue(repeat.changes.isEmpty())
        assertEquals(expected,Files.readString(oldA))
        val b = root()
        val y = """
            package proof;
            class A {
                Object[] read(){
                    return new Object[]{net.minecraft.init.Items.ender_pearl,net.minecraft.init.Items.glass_bottle};
                }
            }
        """.trimIndent()
        val oldB = source(b,y)
        apply(b,oldB,pass,y.replace(".ender_pearl",".ENDER_PEARL").replace(".glass_bottle",".GLASS_BOTTLE"))
    }

    @Test fun everyCatalogueFieldBindsToBothPinnedNativeTypes() {
        val catalogue = ForgeVanillaItemsFields.schema.fields
        assertEquals(185,catalogue.size)
        assertTrue(catalogue.none { it.old in setOf("enchanted_book","potionitem") })
        fun java(side: (NativeRegistryField)->String) =
            "package proof; import net.minecraft.init.Items; class A { Object[] read() { return new Object[]{"+
                catalogue.joinToString(",") { "Items." + side(it) } + "}; } }"
        val p = root()
        val old = source(p,java(NativeRegistryField::old))
        apply(p,old,exact(),java(NativeRegistryField::target))
    }

    @Test fun rejectsAuthoredSameNameAndSameFqn() {
        val pass = exact()
        val p = root()
        val local = source(p,"package proof; class A { static class Items { static int cooked_porkchop=1; } int read(){return Items.cooked_porkchop;} }")
        blocked(p,local,pass,"does not belong to the native typed owner")
        val q = root()
        val stock = source(q,"package net.minecraft.init; public class Items { public static final int cooked_porkchop=4; }",
            "net/minecraft/init/Items.java")
        blocked(q,stock,pass,"Authored stock namespace")
    }

    @Test fun explicitlyHoldsPotionAndEnchantmentShapeChanges() {
        val pass = exact()
        for ((held,why) in listOf("potionitem" to "metadata contract", "enchanted_book" to "descriptor differs")) {
            val p = root()
            val f = source(p,"package proof; import net.minecraft.init.Items; class A { Object[] read(){return new Object[]{Items.cooked_porkchop,Items.$held};} }")
            blocked(p,f,pass,why)
        }
    }

    @Test fun rejectsWrongTargetAuthorityAndFailedStagedAttribution() {
        val (old,_) = pinned()
        val p = root()
        val f = source(p,"package proof; import net.minecraft.init.Items; class A { Object read(){return Items.cooked_porkchop;} }")
        blocked(p,f,ForgeTypedItemsFieldPass(profile(old,blankJar())),"target named SDK pin mismatch")
        val q = root()
        val g = source(q,"""
            package proof;
            import net.minecraft.init.Items;
            import net.minecraft.world.World;
            class A { Object read(World w){w.getBiomeGenForCoords(w.getSpawnPoint());return Items.cooked_porkchop;} }
        """.trimIndent())
        blocked(q,g,exact(),"target javac attribution rejected")
    }

    @Test fun unrelatedAndUnknownSourceAreNeverEdited() {
        val pass = exact()
        val p = root()
        val text = "package proof; class A { static class Aisle { static int cooked_porkchop=4; } int a(){return Aisle.cooked_porkchop;} String b(){return \"Items.cooked_porkchop\";} }"
        val f = source(p,text)
        val noEdits=pass.apply(p)
        assertTrue(noEdits.errors.isEmpty(),noEdits.errors.toString())
        assertTrue(noEdits.changes.isEmpty())
        assertEquals(text,Files.readString(f))
        val q = root()
        val unknown = source(q,"package proof; import net.minecraft.init.Items; class A { Object read(){return Items.not_a_stock_item;} }")
        blocked(q,unknown,pass,"old javac attribution rejected")
    }

    private fun root() = Files.createTempDirectory(temp,"items-source-").toRealPath()
    private fun source(project: Path, text: String, name: String = "proof/A.java") = project.resolve("src/main/java").resolve(name).also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }

    private fun apply(project: Path, file: Path, pass: ForgeTypedItemsFieldPass, after: String) {
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(),result.errors.toString())
        assertTrue(result.changes.isNotEmpty())
        assertTrue(result.acceptedMatches.isNotEmpty())
        assertEquals(after,Files.readString(file))
    }

    private fun blocked(project: Path, file: Path, pass: ForgeTypedItemsFieldPass, why: String) {
        val before = Files.readString(file)
        val result = pass.apply(project)
        assertTrue(result.errors.any { why in it } || result.refusals.any { why in it.reason },result.toString())
        if (why == "metadata contract" || why == "descriptor differs") {
            assertEquals(1, result.refusals.size)
            assertEquals(file, result.refusals.single().file)
            assertTrue(result.refusals.single().line > 0)
            assertTrue(result.acceptedMatches.isEmpty())
        }
        assertTrue(result.changes.isEmpty())
        assertEquals(before,Files.readString(file))
    }

    private fun profile(old: Path,target: Path)=Files.createTempFile(temp,"items-profile-",".txt").toRealPath().also {
        Files.writeString(it,"${ForgeTypedItemsFieldPass.profile}\n$old\n$target\n")
    }
    private fun blankJar()=Files.createTempFile(temp,"untrusted-",".jar").toRealPath().also {
        JarOutputStream(Files.newOutputStream(it)).use {}
    }

    private fun exact()=pinned().let { (old,target)->ForgeTypedItemsFieldPass(profile(old,target)) }
    private fun pinned(): Pair<Path,Path> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Use the pinned Forge named SDKs, not replacement JARs")
        return Path.of(old!!).toRealPath() to Path.of(target!!).toRealPath()
    }
}

