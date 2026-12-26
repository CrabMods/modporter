package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Expanded synthetic-SDK positive and negative contract suite covering all 87 Wave 8
 * declarative rule contracts (33 entity relocations and 54 advancement criteria moves)
 * on `neoforge-1.21.1-to-neoforge-26.1.2`.
 *
 * Compiles its synthetic 1.21.1 SDK JAR into a process-scoped temp directory (never `@TempDir`)
 * so `JarTypeSolver` ZIP file handles do not interfere with Windows cleanup.
 */
class Neo2612ExpandedDeclarativeRuleContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, rel: String, source: String): Path =
        root.resolve(rel).also {
            it.parent.createDirectories()
            it.writeText(source.trimIndent() + "\n")
        }

    private fun runApiPass(project: Path): PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JarTypeSolver(syntheticSdkJar))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(
                PlatformCoordinate("neoforge", "1.21.1"),
                PlatformCoordinate("neoforge", "26.1.2"),
            ),
            allowExperimental = true,
        )
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(project)
    }

    @Test
    fun `binds all 87 Wave 8 entity and advancement criteria contracts to injective api-types rows`() {
        val raw = requireNotNull(
            Neo2612ApiTypesPass::class.java.getResourceAsStream("/rules/neoforge1211to2612/api-types.json"),
        ).bufferedReader().use { it.readText() }
        val rows = Json.parseToJsonElement(raw).jsonObject.getValue("types").jsonArray
        val byFrom = rows.associate { elem ->
            val obj = elem.jsonObject
            obj.getValue("from").jsonPrimitive.content to obj
        }
        val targets = rows.map { it.jsonObject.getValue("to").jsonPrimitive.content }

        assertEquals(87, ALL_WAVE8_PAIRS.size)
        for ((from, to) in ALL_WAVE8_PAIRS) {
            val row = assertNotNull(byFrom[from], "Missing api-types.json row for $from")
            assertEquals(to, row.getValue("to").jsonPrimitive.content, "Target mismatch for $from")
            assertEquals(
                to.replace('.', '/') + ".java",
                row.getValue("targetSource").jsonPrimitive.content,
                "Unexpected targetSource for $from",
            )
            assertTrue(
                row.getValue("targetSourceSha256").jsonPrimitive.content.matches(Regex("[0-9a-f]{64}")),
                "Missing SHA-256 provenance for $from",
            )
            assertFalse("outsideMixins" in row, "Unexpected outsideMixins flag on plain SDK rename $from")
            assertFalse("keepNested" in row, "Unexpected keepNested flag on plain SDK rename $from")
            assertEquals(1, targets.count { it == to }, "Expected 1:1 injective target $to for $from")
        }
    }

    @Test
    fun `rewrites all 87 Wave 8 entity and advancement criteria contracts using synthetic SDK jar`() {
        val project = temp.resolve("wave8-positive-contracts")
        put(project, "gradle.properties", "mod_id=contract2612w8")

        val entityFile = put(
            project,
            "src/main/java/example/ExpandedEntityContracts.java",
            buildString {
                appendLine("package example;")
                appendLine()
                for ((from, _) in ENTITY_PAIRS) {
                    appendLine("import $from;")
                }
                appendLine()
                appendLine("public class ExpandedEntityContracts {")
                ENTITY_PAIRS.forEachIndexed { idx, (from, _) ->
                    val simple = from.substringAfterLast('.')
                    appendLine("    public $simple entity$idx;")
                }
                appendLine("}")
            },
        )

        val criteriaFile = put(
            project,
            "src/main/java/example/ExpandedAdvancementContracts.java",
            buildString {
                appendLine("package example;")
                appendLine()
                for ((from, _) in ADVANCEMENT_PAIRS) {
                    appendLine("import $from;")
                }
                appendLine()
                appendLine("public class ExpandedAdvancementContracts {")
                ADVANCEMENT_PAIRS.forEachIndexed { idx, (from, _) ->
                    val simple = from.substringAfterLast('.')
                    appendLine("    public $simple criterion$idx;")
                }
                appendLine("}")
            },
        )

        val result = runApiPass(project)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val entityOut = entityFile.readText()
        for ((from, to) in ENTITY_PAIRS) {
            assertContains(entityOut, "import $to;", message = "Missing rewritten entity import for $from -> $to")
            assertFalse("import $from;" in entityOut, "Stale entity import remained: $from")
        }

        val criteriaOut = criteriaFile.readText()
        for ((from, to) in ADVANCEMENT_PAIRS) {
            assertContains(criteriaOut, "import $to;", message = "Missing rewritten criterion import for $from -> $to")
            assertFalse("import $from;" in criteriaOut, "Stale criterion import remained: $from")
        }
        assertFalse("advancements.critereon." in criteriaOut, criteriaOut)
    }

    @Test
    fun `leaves custom same-name classes untouched and preserves local shadowed nested types`() {
        val project = temp.resolve("wave8-negative-contracts")
        put(project, "gradle.properties", "mod_id=contract2612w8")

        val customNames = listOf(
            "Drowned",
            "Husk",
            "Ocelot",
            "Pillager",
            "Snowball",
            "MinecartChest",
            "TradeTrigger",
            "DistancePredicate",
            "UsedTotemTrigger",
            "TameAnimalTrigger",
            "Arrow",
            "Squid",
        )
        for (name in customNames) {
            put(project, "src/main/java/custom/$name.java", "package custom; public class $name {}")
        }

        val unrelatedFile = put(
            project,
            "src/main/java/example/CustomUnrelatedContracts.java",
            buildString {
                appendLine("package example;")
                appendLine()
                for (name in customNames) {
                    appendLine("import custom.$name;")
                }
                appendLine()
                appendLine("public class CustomUnrelatedContracts {")
                customNames.forEachIndexed { idx, name ->
                    appendLine("    public $name local$idx;")
                }
                appendLine("}")
            },
        )

        val shadowedFile = put(
            project,
            "src/main/java/example/ShadowedLocalContracts.java",
            """
                package example;

                public class ShadowedLocalContracts {
                    public static class Drowned {
                        public final int marker = 1;
                    }
                    public static class TradeTrigger {
                        public final int marker = 2;
                    }

                    public Drowned ownDrowned;
                    public TradeTrigger ownTrigger;
                    public net.minecraft.world.entity.monster.Drowned vanillaDrowned;
                    public net.minecraft.advancements.critereon.TradeTrigger vanillaTrigger;
                }
            """,
        )

        val result = runApiPass(project)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val unrelatedOut = unrelatedFile.readText()
        for (name in customNames) {
            assertContains(unrelatedOut, "import custom.$name;")
        }
        assertFalse("net.minecraft." in unrelatedOut, unrelatedOut)

        val shadowedOut = shadowedFile.readText()
        assertContains(shadowedOut, "public static class Drowned")
        assertContains(shadowedOut, "public static class TradeTrigger")
        assertContains(shadowedOut, "public Drowned ownDrowned;")
        assertContains(shadowedOut, "public TradeTrigger ownTrigger;")
        assertContains(shadowedOut, "public net.minecraft.world.entity.monster.zombie.Drowned vanillaDrowned;")
        assertContains(shadowedOut, "public net.minecraft.advancements.criterion.TradeTrigger vanillaTrigger;")
    }

    companion object {
        private val ENTITY_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.world.entity.animal.AbstractSchoolingFish" to "net.minecraft.world.entity.animal.fish.AbstractSchoolingFish",
            "net.minecraft.world.entity.animal.Ocelot" to "net.minecraft.world.entity.animal.feline.Ocelot",
            "net.minecraft.world.entity.animal.ShoulderRidingEntity" to "net.minecraft.world.entity.animal.parrot.ShoulderRidingEntity",
            "net.minecraft.world.entity.animal.SnowGolem" to "net.minecraft.world.entity.animal.golem.SnowGolem",
            "net.minecraft.world.entity.animal.Squid" to "net.minecraft.world.entity.animal.squid.Squid",
            "net.minecraft.world.entity.animal.TropicalFish" to "net.minecraft.world.entity.animal.fish.TropicalFish",
            "net.minecraft.world.entity.animal.WaterAnimal" to "net.minecraft.world.entity.animal.fish.WaterAnimal",
            "net.minecraft.world.entity.animal.horse.Horse" to "net.minecraft.world.entity.animal.equine.Horse",
            "net.minecraft.world.entity.animal.horse.SkeletonHorse" to "net.minecraft.world.entity.animal.equine.SkeletonHorse",
            "net.minecraft.world.entity.boss.EnderDragonPart" to "net.minecraft.world.entity.boss.enderdragon.EnderDragonPart",
            "net.minecraft.world.entity.decoration.PaintingVariant" to "net.minecraft.world.entity.decoration.painting.PaintingVariant",
            "net.minecraft.world.entity.monster.AbstractSkeleton" to "net.minecraft.world.entity.monster.skeleton.AbstractSkeleton",
            "net.minecraft.world.entity.monster.Pillager" to "net.minecraft.world.entity.monster.illager.Pillager",
            "net.minecraft.world.entity.monster.ZombieVillager" to "net.minecraft.world.entity.monster.zombie.ZombieVillager",
            "net.minecraft.world.entity.monster.ZombifiedPiglin" to "net.minecraft.world.entity.monster.zombie.ZombifiedPiglin",
            "net.minecraft.world.entity.monster.WitherSkeleton" to "net.minecraft.world.entity.monster.skeleton.WitherSkeleton",
            "net.minecraft.world.entity.monster.Husk" to "net.minecraft.world.entity.monster.zombie.Husk",
            "net.minecraft.world.entity.monster.Drowned" to "net.minecraft.world.entity.monster.zombie.Drowned",
            "net.minecraft.world.entity.npc.AbstractVillager" to "net.minecraft.world.entity.npc.villager.AbstractVillager",
            "net.minecraft.world.entity.npc.VillagerData" to "net.minecraft.world.entity.npc.villager.VillagerData",
            "net.minecraft.world.entity.npc.VillagerDataHolder" to "net.minecraft.world.entity.npc.villager.VillagerDataHolder",
            "net.minecraft.world.entity.npc.VillagerType" to "net.minecraft.world.entity.npc.villager.VillagerType",
            "net.minecraft.world.entity.projectile.AbstractHurtingProjectile" to "net.minecraft.world.entity.projectile.hurtingprojectile.AbstractHurtingProjectile",
            "net.minecraft.world.entity.projectile.Arrow" to "net.minecraft.world.entity.projectile.arrow.Arrow",
            "net.minecraft.world.entity.projectile.DragonFireball" to "net.minecraft.world.entity.projectile.hurtingprojectile.DragonFireball",
            "net.minecraft.world.entity.projectile.LargeFireball" to "net.minecraft.world.entity.projectile.hurtingprojectile.LargeFireball",
            "net.minecraft.world.entity.projectile.SmallFireball" to "net.minecraft.world.entity.projectile.hurtingprojectile.SmallFireball",
            "net.minecraft.world.entity.projectile.Snowball" to "net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball",
            "net.minecraft.world.entity.projectile.ThrowableItemProjectile" to "net.minecraft.world.entity.projectile.throwableitemprojectile.ThrowableItemProjectile",
            "net.minecraft.world.entity.projectile.ThrownEgg" to "net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEgg",
            "net.minecraft.world.entity.vehicle.Minecart" to "net.minecraft.world.entity.vehicle.minecart.Minecart",
            "net.minecraft.world.entity.vehicle.MinecartChest" to "net.minecraft.world.entity.vehicle.minecart.MinecartChest",
            "net.minecraft.world.entity.vehicle.MinecartFurnace" to "net.minecraft.world.entity.vehicle.minecart.MinecartFurnace",
        )

        private val ADVANCEMENT_NAMES: List<String> = listOf(
            "AnyBlockInteractionTrigger",
            "BeeNestDestroyedTrigger",
            "BredAnimalsTrigger",
            "BrewedPotionTrigger",
            "ChangeDimensionTrigger",
            "ChanneledLightningTrigger",
            "CollectionContentsPredicate",
            "CollectionCountsPredicate",
            "CollectionPredicate",
            "ConstructBeaconTrigger",
            "ConsumeItemTrigger",
            "CuredZombieVillagerTrigger",
            "DefaultBlockInteractionTrigger",
            "DistancePredicate",
            "DistanceTrigger",
            "EnchantedItemTrigger",
            "EntityEquipmentPredicate",
            "EntityFlagsPredicate",
            "EntityHurtPlayerTrigger",
            "EntitySubPredicate",
            "EntitySubPredicates",
            "FallAfterExplosionTrigger",
            "FilledBucketTrigger",
            "FishingHookPredicate",
            "FishingRodHookedTrigger",
            "GameTypePredicate",
            "ImpossibleTrigger",
            "ItemDurabilityTrigger",
            "LevitationTrigger",
            "LightningBoltPredicate",
            "LightningStrikeTrigger",
            "LightPredicate",
            "LootTableTrigger",
            "MobEffectsPredicate",
            "MovementPredicate",
            "PickedUpItemTrigger",
            "PlayerHurtEntityTrigger",
            "PlayerInteractTrigger",
            "RaiderPredicate",
            "RecipeCraftedTrigger",
            "ShotCrossbowTrigger",
            "SingleComponentItemPredicate",
            "SlideDownBlockTrigger",
            "SlimePredicate",
            "SlotsPredicate",
            "StartRidingTrigger",
            "SummonedEntityTrigger",
            "TagPredicate",
            "TameAnimalTrigger",
            "TargetBlockTrigger",
            "TradeTrigger",
            "UsedEnderEyeTrigger",
            "UsedTotemTrigger",
            "UsingItemTrigger",
        )

        private val ADVANCEMENT_PAIRS: List<Pair<String, String>> = ADVANCEMENT_NAMES.map { name ->
            "net.minecraft.advancements.critereon.$name" to "net.minecraft.advancements.criterion.$name"
        }

        private val ALL_WAVE8_PAIRS: List<Pair<String, String>> = ENTITY_PAIRS + ADVANCEMENT_PAIRS

        // JarTypeSolver holds open ZIP file handles until JVM exit on Windows; keep JARs out of @TempDir.
        private val sdkTempRoot: Path = Files.createTempDirectory("modporter-neo2612-expanded-contracts-sdk-").also {
            it.toFile().deleteOnExit()
        }

        private val syntheticSdkJar: Path by lazy {
            val sources = ALL_WAVE8_PAIRS.associate { (from, _) ->
                val pkg = from.substringBeforeLast('.')
                val simple = from.substringAfterLast('.')
                val rel = from.replace('.', '/') + ".java"
                rel to "package $pkg; public class $simple {}"
            }
            compileStubJar(
                sdkTempRoot.resolve("synthetic-sdk-build"),
                sdkTempRoot.resolve("neoforge-21.1.230-wave8-synthetic.jar"),
                sources,
            )
        }

        private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>): Path {
            val classesDir = srcRoot.resolve("classes").createDirectories()
            val javaFiles = sources.map { (rel, body) ->
                val p = srcRoot.resolve("src/$rel")
                p.parent.createDirectories()
                p.writeText(body)
                p
            }
            val javac = ToolProvider.getSystemJavaCompiler()
            val fm = javac.getStandardFileManager(null, null, null)
            val ok = javac.getTask(
                null,
                fm,
                null,
                listOf("-d", classesDir.toString()),
                null,
                fm.getJavaFileObjectsFromPaths(javaFiles),
            ).call()
            fm.close()
            assertTrue(ok, "Synthetic NeoForge 1.21.1 Wave 8 SDK stub compilation failed for $outJar")
            JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
                Files.walk(classesDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                        jar.putNextEntry(JarEntry(classesDir.relativize(cls).toString().replace('\\', '/')))
                        jar.write(Files.readAllBytes(cls))
                        jar.closeEntry()
                    }
                }
            }
            return outJar
        }
    }
}
