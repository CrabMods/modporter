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
import kotlin.test.assertTrue

/**
 * Synthetic-SDK positive & negative contract suite for declarative rule contracts under
 * `docs/rules/contracts/` on `neoforge-1.21.1-to-neoforge-26.1.2`.
 *
 * Compiles its synthetic 1.21.1 SDK JAR into a process-scoped temp directory (never `@TempDir`)
 * so `JarTypeSolver` ZIP file handles do not break Windows cleanup.
 */
class Neo2612DeclarativeRuleContractsTest {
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
    fun `rewrites reviewed 26_1_2 core, entity, advancement, and append-literal contracts using synthetic SDK jar`() {
        val project = temp.resolve("positive-contracts")
        put(project, "gradle.properties", "mod_id=contract2612")
        val coreFile = put(
            project,
            "src/main/java/example/CoreContracts.java",
            """
                package example;

                import com.mojang.blaze3d.platform.GlStateManager;
                import net.minecraft.client.gui.GuiGraphics;
                import net.minecraft.client.gui.components.toasts.ToastComponent;
                import net.minecraft.nbt.CompoundTag;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.world.entity.MobSpawnType;
                import net.minecraft.world.inventory.ClickType;
                import net.minecraft.world.level.block.BushBlock;
                import net.minecraft.world.level.block.FarmBlock;
                import net.minecraft.world.level.block.WaterlilyBlock;
                import net.minecraft.world.level.portal.DimensionTransition;
                import net.minecraft.world.level.storage.DimensionDataStorage;
                import net.neoforged.neoforge.client.model.data.ModelData;
                import net.neoforged.neoforge.event.entity.player.AnvilRepairEvent;
                import net.neoforged.neoforge.event.level.BlockEvent;

                public class CoreContracts {
                    public ResourceLocation id;
                    public ClickType click;
                    public DimensionTransition transition;
                    public GuiGraphics graphics;
                    public MobSpawnType spawnType;
                    public DimensionDataStorage storage;
                    public BushBlock bush;
                    public FarmBlock farm;
                    public WaterlilyBlock lily;
                    public ToastComponent toasts;
                    public GlStateManager gl;
                    public ModelData modelData;
                    public BlockEvent.BreakEvent breakEvent;
                    public AnvilRepairEvent anvilEvent;

                    public String readName(CompoundTag tag) {
                        return tag.getString("owner");
                    }
                }
            """,
        )
        val movesFile = put(
            project,
            "src/main/java/example/EntityAndAdvancementContracts.java",
            """
                package example;

                import net.minecraft.advancements.critereon.ContextAwarePredicate;
                import net.minecraft.advancements.critereon.EntityPredicate;
                import net.minecraft.advancements.critereon.InventoryChangeTrigger;
                import net.minecraft.advancements.critereon.ItemPredicate;
                import net.minecraft.advancements.critereon.LocationPredicate;
                import net.minecraft.advancements.critereon.MinMaxBounds;
                import net.minecraft.advancements.critereon.PlayerTrigger;
                import net.minecraft.world.entity.animal.Bee;
                import net.minecraft.world.entity.animal.Chicken;
                import net.minecraft.world.entity.animal.Fox;
                import net.minecraft.world.entity.animal.IronGolem;
                import net.minecraft.world.entity.animal.Wolf;
                import net.minecraft.world.entity.monster.Skeleton;
                import net.minecraft.world.entity.monster.Spider;
                import net.minecraft.world.entity.monster.Zombie;
                import net.minecraft.world.entity.npc.Villager;
                import net.minecraft.world.entity.projectile.AbstractArrow;
                import net.minecraft.world.entity.vehicle.AbstractMinecart;
                import net.minecraft.world.entity.vehicle.Boat;

                public class EntityAndAdvancementContracts {
                    public Bee bee;
                    public Chicken chicken;
                    public Fox fox;
                    public IronGolem golem;
                    public Wolf wolf;
                    public Skeleton skeleton;
                    public Spider spider;
                    public Zombie zombie;
                    public Villager villager;
                    public AbstractArrow arrow;
                    public AbstractMinecart cart;
                    public Boat.Status boatStatus;
                    public ContextAwarePredicate contextPredicate;
                    public EntityPredicate entityPredicate;
                    public InventoryChangeTrigger invTrigger;
                    public ItemPredicate itemPredicate;
                    public LocationPredicate locationPredicate;
                    public MinMaxBounds minMax;
                    public PlayerTrigger playerTrigger;

                    public boolean isBee(Object candidate) {
                        return candidate instanceof Bee b;
                    }
                }
            """,
        )

        val result = runApiPass(project)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val core = coreFile.readText()
        assertContains(core, "import com.mojang.blaze3d.opengl.GlStateManager;")
        assertContains(core, "import net.minecraft.client.gui.GuiGraphicsExtractor;")
        assertContains(core, "public GuiGraphicsExtractor graphics;")
        assertContains(core, "import net.minecraft.client.gui.components.toasts.ToastManager;")
        assertContains(core, "public ToastManager toasts;")
        assertContains(core, "import net.minecraft.resources.Identifier;")
        assertContains(core, "public Identifier id;")
        assertContains(core, "import net.minecraft.world.entity.EntitySpawnReason;")
        assertContains(core, "public EntitySpawnReason spawnType;")
        assertContains(core, "import net.minecraft.world.inventory.ContainerInput;")
        assertContains(core, "public ContainerInput click;")
        assertContains(core, "import net.minecraft.world.level.block.VegetationBlock;")
        assertContains(core, "public VegetationBlock bush;")
        assertContains(core, "import net.minecraft.world.level.block.FarmlandBlock;")
        assertContains(core, "public FarmlandBlock farm;")
        assertContains(core, "import net.minecraft.world.level.block.LilyPadBlock;")
        assertContains(core, "public LilyPadBlock lily;")
        assertContains(core, "import net.minecraft.world.level.portal.TeleportTransition;")
        assertContains(core, "public TeleportTransition transition;")
        assertContains(core, "import net.minecraft.world.level.storage.SavedDataStorage;")
        assertContains(core, "public SavedDataStorage storage;")
        assertContains(core, "import net.neoforged.neoforge.model.data.ModelData;")
        assertContains(core, "import net.neoforged.neoforge.event.entity.player.AnvilCraftEvent.Post;")
        assertContains(core, "BreakBlockEvent breakEvent;")
        assertContains(core, "public Post anvilEvent;")
        assertContains(core, """tag.getStringOr("owner", "")""")
        assertFalse("ResourceLocation" in core, core)
        assertFalse("ClickType" in core, core)
        assertFalse("BushBlock" in core, core)

        val moves = movesFile.readText()
        assertContains(moves, "import net.minecraft.advancements.criterion.ContextAwarePredicate;")
        assertContains(moves, "import net.minecraft.advancements.criterion.EntityPredicate;")
        assertContains(moves, "import net.minecraft.advancements.criterion.InventoryChangeTrigger;")
        assertContains(moves, "import net.minecraft.advancements.criterion.ItemPredicate;")
        assertContains(moves, "import net.minecraft.advancements.criterion.LocationPredicate;")
        assertContains(moves, "import net.minecraft.advancements.criterion.MinMaxBounds;")
        assertContains(moves, "import net.minecraft.advancements.criterion.PlayerTrigger;")
        assertContains(moves, "import net.minecraft.world.entity.animal.bee.Bee;")
        assertContains(moves, "import net.minecraft.world.entity.animal.chicken.Chicken;")
        assertContains(moves, "import net.minecraft.world.entity.animal.fox.Fox;")
        assertContains(moves, "import net.minecraft.world.entity.animal.golem.IronGolem;")
        assertContains(moves, "import net.minecraft.world.entity.animal.wolf.Wolf;")
        assertContains(moves, "import net.minecraft.world.entity.monster.skeleton.Skeleton;")
        assertContains(moves, "import net.minecraft.world.entity.monster.spider.Spider;")
        assertContains(moves, "import net.minecraft.world.entity.monster.zombie.Zombie;")
        assertContains(moves, "import net.minecraft.world.entity.npc.villager.Villager;")
        assertContains(moves, "import net.minecraft.world.entity.projectile.arrow.AbstractArrow;")
        assertContains(moves, "import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;")
        assertContains(moves, "AbstractBoat.Status boatStatus;")
        assertContains(moves, "candidate instanceof net.minecraft.world.entity.animal.bee.Bee b")
        assertFalse("advancements.critereon." in moves, moves)
    }

    @Test
    fun `leaves unrelated custom symbols untouched and qualifies shadowed target names without clobbering local types`() {
        val project = temp.resolve("negative-unrelated-and-shadow")
        put(project, "gradle.properties", "mod_id=contract2612")
        put(project, "src/main/java/custom/ResourceLocation.java", "package custom; public class ResourceLocation {}")
        put(project, "src/main/java/custom/ClickType.java", "package custom; public enum ClickType { PICKUP }")
        put(project, "src/main/java/custom/GuiGraphics.java", "package custom; public class GuiGraphics {}")
        put(project, "src/main/java/custom/BushBlock.java", "package custom; public class BushBlock {}")
        put(
            project,
            "src/main/java/custom/CompoundTag.java",
            "package custom; public class CompoundTag { public String getString(String key) { return key; } }",
        )
        val unrelatedFile = put(
            project,
            "src/main/java/example/UnrelatedContracts.java",
            """
                package example;

                import custom.BushBlock;
                import custom.ClickType;
                import custom.CompoundTag;
                import custom.GuiGraphics;
                import custom.ResourceLocation;

                public class UnrelatedContracts {
                    public ResourceLocation id;
                    public ClickType click = ClickType.PICKUP;
                    public GuiGraphics graphics;
                    public BushBlock bush;

                    public String read(CompoundTag tag) {
                        return tag.getString("local");
                    }
                }
            """,
        )
        val shadowedFile = put(
            project,
            "src/main/java/example/ShadowedTargetContracts.java",
            """
                package example;

                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.world.inventory.ClickType;

                public class ShadowedTargetContracts {
                    public static class Identifier {
                        public final int localId = 1;
                    }
                    public static class ContainerInput {
                        public final int localClick = 2;
                    }
                    public Identifier ownId;
                    public ContainerInput ownClick;
                    public ResourceLocation mcId;
                    public ClickType mcClick;
                }
            """,
        )

        val result = runApiPass(project)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val unrelated = unrelatedFile.readText()
        assertContains(unrelated, "import custom.ResourceLocation;")
        assertContains(unrelated, "import custom.ClickType;")
        assertContains(unrelated, "import custom.GuiGraphics;")
        assertContains(unrelated, "import custom.BushBlock;")
        assertContains(unrelated, "import custom.CompoundTag;")
        assertContains(unrelated, """return tag.getString("local");""")
        assertFalse("Identifier" in unrelated, unrelated)
        assertFalse("ContainerInput" in unrelated, unrelated)
        assertFalse("GuiGraphicsExtractor" in unrelated, unrelated)
        assertFalse("VegetationBlock" in unrelated, unrelated)
        assertFalse("getStringOr" in unrelated, unrelated)

        val shadowed = shadowedFile.readText()
        assertContains(shadowed, "public static class Identifier")
        assertContains(shadowed, "public static class ContainerInput")
        assertContains(shadowed, "public Identifier ownId;")
        assertContains(shadowed, "public ContainerInput ownClick;")
        assertContains(shadowed, "public net.minecraft.resources.Identifier mcId;")
        assertContains(shadowed, "public net.minecraft.world.inventory.ContainerInput mcClick;")
    }

    @Test
    fun `explicitly refuses DirectionProperty runtime identity, shadowed method reference package, and renamed pattern type`() {
        val dirPropProject = temp.resolve("refuse-direction-property")
        put(dirPropProject, "gradle.properties", "mod_id=contract2612")
        put(
            dirPropProject,
            "src/main/java/example/DirectionPropertyClassRef.java",
            """
                package example;

                import net.minecraft.world.level.block.state.properties.DirectionProperty;

                public class DirectionPropertyClassRef {
                    public Class<?> type() {
                        return DirectionProperty.class;
                    }
                }
            """,
        )
        val dirPropRes = runApiPass(dirPropProject)
        assertTrue(dirPropRes.errors.isNotEmpty(), "DirectionProperty.class must be explicitly refused")
        assertTrue(
            dirPropRes.errors.any { "Specialized property runtime identity needs a separate target contract" in it },
            dirPropRes.errors.joinToString("\n"),
        )

        val methodRefProject = temp.resolve("refuse-shadowed-method-ref")
        put(methodRefProject, "gradle.properties", "mod_id=contract2612")
        put(
            methodRefProject,
            "src/main/java/example/ShadowedMethodRef.java",
            """
                package example;

                import java.util.function.Function;
                import net.minecraft.resources.ResourceLocation;

                public class ShadowedMethodRef {
                    public static class Identifier {}

                    public Function<String, ResourceLocation> factory() {
                        int net = 42;
                        return ResourceLocation::parse;
                    }
                }
            """,
        )
        val methodRefRes = runApiPass(methodRefProject)
        assertTrue(methodRefRes.errors.isNotEmpty(), "Method reference with value-shadowed target package must fail loudly")
        assertTrue(
            methodRefRes.errors.any { "Method reference target package is shadowed by a value" in it },
            methodRefRes.errors.joinToString("\n"),
        )

        val patternProject = temp.resolve("refuse-renamed-pattern")
        put(patternProject, "gradle.properties", "mod_id=contract2612")
        put(
            patternProject,
            "src/main/java/example/RenamedPattern.java",
            """
                package example;

                import net.minecraft.resources.ResourceLocation;

                public class RenamedPattern {
                    public boolean check(Object x) {
                        return x instanceof ResourceLocation rl;
                    }
                }
            """,
        )
        val patternRes = runApiPass(patternProject)
        assertTrue(patternRes.errors.isNotEmpty(), "Renamed instanceof pattern type must be explicitly refused")
        assertTrue(
            patternRes.errors.any { "renamed or specialized pattern type needs a separate runtime identity contract" in it },
            patternRes.errors.joinToString("\n"),
        )
    }

    companion object {
        // JarTypeSolver holds open ZIP file handles until JVM exit on Windows; keep JARs out of @TempDir.
        private val sdkTempRoot: Path = Files.createTempDirectory("modporter-neo2612-contracts-sdk-").also {
            it.toFile().deleteOnExit()
        }

        private val syntheticSdkJar: Path by lazy {
            compileStubJar(
                sdkTempRoot.resolve("synthetic-sdk-build"),
                sdkTempRoot.resolve("neoforge-21.1.230-synthetic.jar"),
                mapOf(
                    "com/mojang/blaze3d/platform/GlStateManager.java" to "package com.mojang.blaze3d.platform; public class GlStateManager {}",
                    "net/minecraft/advancements/critereon/ContextAwarePredicate.java" to "package net.minecraft.advancements.critereon; public class ContextAwarePredicate {}",
                    "net/minecraft/advancements/critereon/EntityPredicate.java" to "package net.minecraft.advancements.critereon; public class EntityPredicate {}",
                    "net/minecraft/advancements/critereon/InventoryChangeTrigger.java" to "package net.minecraft.advancements.critereon; public class InventoryChangeTrigger {}",
                    "net/minecraft/advancements/critereon/ItemPredicate.java" to "package net.minecraft.advancements.critereon; public class ItemPredicate {}",
                    "net/minecraft/advancements/critereon/LocationPredicate.java" to "package net.minecraft.advancements.critereon; public class LocationPredicate {}",
                    "net/minecraft/advancements/critereon/MinMaxBounds.java" to "package net.minecraft.advancements.critereon; public class MinMaxBounds {}",
                    "net/minecraft/advancements/critereon/PlayerTrigger.java" to "package net.minecraft.advancements.critereon; public class PlayerTrigger {}",
                    "net/minecraft/client/gui/GuiGraphics.java" to "package net.minecraft.client.gui; public class GuiGraphics {}",
                    "net/minecraft/client/gui/components/toasts/ToastComponent.java" to "package net.minecraft.client.gui.components.toasts; public class ToastComponent {}",
                    "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { NORTH }",
                    "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag { public String getString(String key) { return \"\"; } }",
                    "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation parse(String s) { return new ResourceLocation(); } }",
                    "net/minecraft/world/entity/MobSpawnType.java" to "package net.minecraft.world.entity; public enum MobSpawnType { NATURAL }",
                    "net/minecraft/world/entity/animal/Bee.java" to "package net.minecraft.world.entity.animal; public class Bee {}",
                    "net/minecraft/world/entity/animal/Chicken.java" to "package net.minecraft.world.entity.animal; public class Chicken {}",
                    "net/minecraft/world/entity/animal/Fox.java" to "package net.minecraft.world.entity.animal; public class Fox {}",
                    "net/minecraft/world/entity/animal/IronGolem.java" to "package net.minecraft.world.entity.animal; public class IronGolem {}",
                    "net/minecraft/world/entity/animal/Wolf.java" to "package net.minecraft.world.entity.animal; public class Wolf {}",
                    "net/minecraft/world/entity/monster/Skeleton.java" to "package net.minecraft.world.entity.monster; public class Skeleton {}",
                    "net/minecraft/world/entity/monster/Spider.java" to "package net.minecraft.world.entity.monster; public class Spider {}",
                    "net/minecraft/world/entity/monster/Zombie.java" to "package net.minecraft.world.entity.monster; public class Zombie {}",
                    "net/minecraft/world/entity/npc/Villager.java" to "package net.minecraft.world.entity.npc; public class Villager {}",
                    "net/minecraft/world/entity/projectile/AbstractArrow.java" to "package net.minecraft.world.entity.projectile; public abstract class AbstractArrow {}",
                    "net/minecraft/world/entity/vehicle/AbstractMinecart.java" to "package net.minecraft.world.entity.vehicle; public abstract class AbstractMinecart {}",
                    "net/minecraft/world/entity/vehicle/Boat.java" to "package net.minecraft.world.entity.vehicle; public class Boat { public enum Status { IN_WATER } }",
                    "net/minecraft/world/inventory/ClickType.java" to "package net.minecraft.world.inventory; public enum ClickType { PICKUP }",
                    "net/minecraft/world/level/block/BushBlock.java" to "package net.minecraft.world.level.block; public class BushBlock {}",
                    "net/minecraft/world/level/block/FarmBlock.java" to "package net.minecraft.world.level.block; public class FarmBlock {}",
                    "net/minecraft/world/level/block/WaterlilyBlock.java" to "package net.minecraft.world.level.block; public class WaterlilyBlock {}",
                    "net/minecraft/world/level/block/state/properties/DirectionProperty.java" to "package net.minecraft.world.level.block.state.properties; public class DirectionProperty {}",
                    "net/minecraft/world/level/portal/DimensionTransition.java" to "package net.minecraft.world.level.portal; public class DimensionTransition {}",
                    "net/minecraft/world/level/storage/DimensionDataStorage.java" to "package net.minecraft.world.level.storage; public class DimensionDataStorage {}",
                    "net/neoforged/neoforge/client/model/data/ModelData.java" to "package net.neoforged.neoforge.client.model.data; public class ModelData {}",
                    "net/neoforged/neoforge/event/entity/player/AnvilRepairEvent.java" to "package net.neoforged.neoforge.event.entity.player; public class AnvilRepairEvent {}",
                    "net/neoforged/neoforge/event/level/BlockEvent.java" to "package net.neoforged.neoforge.event.level; public class BlockEvent { public static class BreakEvent {} }",
                ),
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
            assertTrue(ok, "Synthetic NeoForge 1.21.1 SDK stub compilation failed for $outJar")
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
