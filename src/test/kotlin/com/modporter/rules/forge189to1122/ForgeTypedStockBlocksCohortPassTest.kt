package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedStockBlocksCohortPassTest {
    @TempDir lateinit var temp: Path
    private val schema = ForgeTypedStockBlocksCohortPass.blocks
    private val profile = ForgeTypedStockBlocksCohortPass.profile

    @Test fun stableCatalogueHasNoGuessedRegistryKeysOrDuplicateSrgIds() {
        assertEquals(191, schema.fields.size)
        assertEquals(191, schema.fields.map { it.srg }.distinct().size)
        assertEquals(191, schema.fields.map { it.registryKey }.distinct().size)
        assertTrue(schema.fields.containsAll(ForgeTypedItemsBlocksFieldUnionPass.blockSchema.fields))
        assertEquals("fence", schema.byOldName.getValue("oak_fence").registryKey)
        assertEquals("fence_gate", schema.byOldName.getValue("oak_fence_gate").registryKey)
        assertEquals("slime", schema.byOldName.getValue("slime_block").registryKey)
        assertEquals(setOf("acacia_door", "birch_door", "dark_oak_door", "iron_door",
            "jungle_door", "oak_door", "spruce_door"), schema.held.keys)
        assertTrue(schema.byOldName.keys.intersect(schema.held.keys).isEmpty())
    }

    @Test fun earlierProfilesAndDefaultDoNotSelectThisCohort() {
        val route = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
            listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL)
        val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
            allowExperimental = true)
        val provider = Forge189ToForge1122RulePackProvider()
        assertTrue(profile in provider.routeRuleInputProfiles)
        assertTrue(provider.create(context, PipelineOptions()).none { it is ForgeTypedStockBlocksCohortPass })
        fun choose(name: String) = provider.create(context, PipelineOptions(
            routeRuleInputs = temp.resolve("manifest"), validatedRouteRuleInputProfile = name))
        assertTrue(choose(ForgeTypedItemsBlocksWorldFieldUnionPass.profile).single() is ForgeTypedItemsBlocksWorldFieldUnionPass)
        assertTrue(choose(profile).single() is ForgeTypedStockBlocksCohortPass)
    }

    @Test fun allNativeFieldsAndBothAdjacentOwnersAreOneAtomicEdit() {
        val pass = nativePass()
        val project = Files.createDirectory(temp.resolve("source"))
        val helper = java(project, "Helper", "class Helper { static int constant() {return 8;} }")
        val helperBefore = Files.readString(helper)
        fun input(target: Boolean): String {
            val expressions = schema.fields.mapIndexed { i, field ->
                val owner = if (i % 2 == 0) "Blocks" else "net.minecraft.init.Blocks"
                val name = if (target) field.target else field.old
                "$owner./*preserve*/$name"
            } + if (target) listOf("Items.APPLE", "e.world") else listOf("Items.apple", "e.worldObj")
            return "import net.minecraft.init.Blocks;\r\nimport net.minecraft.init.Items;\r\n" +
                "class All { Object[] read(net.minecraft.entity.Entity e){return new Object[]{\r\n" +
                expressions.joinToString(",\r\n") + ", Helper.constant(), \"Blocks.fire\"};}}\r\n"
        }
        val source = java(project, "All", input(false))
        val dry = pass.analyze(project)
        assertEquals(0, dry.errorCount, dry.errors.toString())
        assertEquals(193, dry.acceptedMatches.size)
        assertEquals(input(false), Files.readString(source))
        val applied = pass.apply(project)
        assertEquals(0, applied.errorCount, applied.errors.toString())
        assertEquals(1, applied.changeCount)
        assertEquals(List(193) { profile }, applied.acceptedMatches)
        assertTrue(applied.fallbacks.isEmpty())
        assertEquals(input(true), Files.readString(source))
        assertEquals(helperBefore, Files.readString(helper))
        val reentry = pass.apply(project)
        assertEquals(0, reentry.errorCount, reentry.errors.toString())
        assertEquals(0, reentry.changeCount)
    }

    @Test fun descriptorDriftHoldsEveryDoorAndVetoesOtherEdits() {
        val pass = nativePass()
        for (door in schema.held.keys) {
            val project = Files.createDirectory(temp.resolve(door))
            val original = "import net.minecraft.init.Blocks; import net.minecraft.block.Block; " +
                "import net.minecraft.block.BlockDoor; class Choice { int pick(Block x){return 1;} " +
                "int pick(BlockDoor x){return 2;} int test(){Object keep=Blocks.stone;return pick(Blocks.$door);} }"
            val source = java(project, "Choice", original)
            val result = pass.apply(project)
            assertTrue("BlockDoor" in result.refusals.single().reason)
            assertTrue(result.acceptedMatches.isEmpty())
            assertEquals(0, result.changeCount)
            assertEquals(original, Files.readString(source))
        }
    }

    @Test fun noWriteForShadowStaticImportEvaluatedQualifierOrChangedTarget() {
        val pass = nativePass()
        val imported = "import net.minecraft.init.Blocks; "
        for ((index, original) in listOf(
            "class Test {static class Blocks {static int bedrock;} int f(){return Blocks.bedrock;}}",
            "import static net.minecraft.init.Blocks.tallgrass; class Test {Object f(){return tallgrass;}}",
            imported + "class Test {Blocks evaluated(){return null;} Object f(){return evaluated().fire;}}",
            imported + "class Test {Object f(net.minecraft.world.World w){w.getBiomeGenForCoords(w.getSpawnPoint());return Blocks.stone;}}"
        ).withIndex()) {
            val project = Files.createDirectory(temp.resolve("negative$index"))
            val source = java(project, "Test", original)
            val result = pass.apply(project)
            assertTrue(result.errorCount > 0, original)
            assertEquals(0, result.changeCount)
            assertEquals(original, Files.readString(source))
        }
    }

    @Test fun multiFileEditCannotPartiallyApply() {
        val project = Files.createDirectory(temp.resolve("many"))
        val inputs = mapOf("First" to "net.minecraft.init.Blocks.bedrock", "Second" to "net.minecraft.init.Items.apple")
            .map { (name, field) ->
                val text = "class $name {Object f(){return $field;}}"
                java(project, name, text) to text
            }
        val result = nativePass().apply(project)
        assertTrue(result.errors.single().contains("atomically write one"))
        assertEquals(0, result.changeCount)
        inputs.forEach { (file, text) -> assertEquals(text, Files.readString(file)) }
    }

    private fun java(project: Path, name: String, source: String): Path =
        Files.createDirectories(project.resolve("src/main/java")).resolve("$name.java").also {
            Files.writeString(it, source)
        }

    private fun nativePass(): ForgeTypedStockBlocksCohortPass {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "Requires both exact named compiler archives")
        val manifest = temp.resolve("profile.txt")
        Files.writeString(manifest, "$profile\n$old\n$target\n")
        return ForgeTypedStockBlocksCohortPass(manifest)
    }
}
