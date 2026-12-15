package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA12ContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, source: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(source.trimIndent() + "\n") }

    private fun runApiPass(source: Path, api: Path) {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
    }

    @Test fun `identifier parsing moves exception and argument types without changing a project namesake`() {
        val api = temp.resolve("id-api")
        val root = temp.resolve("id-source")
        put(root, "gradle.properties", "mod_id=example")
        put(api, "net/minecraft/ResourceLocationException.java",
            "package net.minecraft; public class ResourceLocationException extends RuntimeException {}")
        put(api, "net/minecraft/commands/arguments/ResourceLocationArgument.java",
            "package net.minecraft.commands.arguments; public class ResourceLocationArgument { public static ResourceLocationArgument id(){ return null; } }")
        val file = put(root, "src/main/java/example/Arguments.java", """
            package example;
            import net.minecraft.ResourceLocationException;
            import net.minecraft.commands.arguments.ResourceLocationArgument;
            public class Arguments {
                public Object parse() {
                    try { return ResourceLocationArgument.id(); }
                    catch (ResourceLocationException e) { return null; }
                }
            }
        """)
        val own = put(root, "src/main/java/local/ResourceLocationArgument.java",
            "package local; public class ResourceLocationArgument {}")
        runApiPass(root, api)
        val output = file.readText()
        assertContains(output, "net.minecraft.IdentifierException")
        assertContains(output, "IdentifierArgument.id()")
        assertFalse("ResourceLocationArgument.id()" in output, output)
        assertContains(own.readText(), "class ResourceLocationArgument")
    }

    private fun minimalApi(api: Path) {
        mapOf(
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos { public int getX() { return 0; } }",
            "net/minecraft/util/RandomSource.java" to "package net.minecraft.util; public interface RandomSource {}",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
            "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> {}",
            "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> { T value(); interface Reference<T> extends Holder<T> {} }",
            "net/minecraft/core/HolderSet.java" to "package net.minecraft.core; public interface HolderSet<T> { interface Named<T> extends HolderSet<T> {} }",
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
            "net/minecraft/core/NonNullList.java" to "package net.minecraft.core; public class NonNullList<T> extends java.util.ArrayList<T> { public static <T> NonNullList<T> create() { return new NonNullList<>(); } }",
            "net/minecraft/world/level/LevelReader.java" to "package net.minecraft.world.level; public interface LevelReader { int getSeaLevel(); }",
            "net/minecraft/world/level/LevelAccessor.java" to "package net.minecraft.world.level; public interface LevelAccessor extends LevelReader {}",
            "net/minecraft/world/level/LevelSimulatedReader.java" to "package net.minecraft.world.level; public interface LevelSimulatedReader {}",
            "net/minecraft/world/level/WorldGenLevel.java" to "package net.minecraft.world.level; public interface WorldGenLevel extends LevelAccessor, LevelSimulatedReader {}",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level implements LevelAccessor { public int getSeaLevel() { return 63; } }",
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block { public static class Properties {} }",
            "net/minecraft/world/level/block/state/BlockBehaviour.java" to "package net.minecraft.world.level.block.state; public class BlockBehaviour { public static class Properties {} }",
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/level/block/SnowyDirtBlock.java" to "package net.minecraft.world.level.block; public class SnowyDirtBlock extends Block { public SnowyDirtBlock(Properties p) {} }",
            "net/minecraft/world/level/block/SpreadingSnowyDirtBlock.java" to "package net.minecraft.world.level.block; public class SpreadingSnowyDirtBlock extends SnowyDirtBlock { public SpreadingSnowyDirtBlock(Properties p) { super(p); } }",
            "net/minecraft/util/valueproviders/IntProvider.java" to "package net.minecraft.util.valueproviders; public abstract class IntProvider { public static final Object NON_NEGATIVE_CODEC = null; public static Object codec(int min, int max) { return null; } public int getMinValue() { return 0; } public int getMaxValue() { return 1; } }",
            "net/minecraft/util/valueproviders/UniformInt.java" to "package net.minecraft.util.valueproviders; public class UniformInt extends IntProvider { public static UniformInt of(int min, int max) { return new UniformInt(); } }",
            "net/minecraft/world/level/levelgen/feature/stateproviders/BlockStateProvider.java" to "package net.minecraft.world.level.levelgen.feature.stateproviders; public abstract class BlockStateProvider { public abstract net.minecraft.world.level.block.state.BlockState getState(net.minecraft.util.RandomSource r, net.minecraft.core.BlockPos p); }",
            "net/minecraft/world/level/levelgen/feature/stateproviders/SimpleStateProvider.java" to "package net.minecraft.world.level.levelgen.feature.stateproviders; public class SimpleStateProvider extends BlockStateProvider { public net.minecraft.world.level.block.state.BlockState getState(net.minecraft.util.RandomSource r, net.minecraft.core.BlockPos p) { return null; } }",
            "net/minecraft/world/level/storage/loot/parameters/LootContextParam.java" to "package net.minecraft.world.level.storage.loot.parameters; public class LootContextParam<T> {}",
            "net/minecraft/world/level/storage/loot/LootContext.java" to "package net.minecraft.world.level.storage.loot; public class LootContext { public <T> T getParam(net.minecraft.world.level.storage.loot.parameters.LootContextParam<T> p) { return null; } }",
            "net/minecraft/sounds/SoundEvent.java" to "package net.minecraft.sounds; public class SoundEvent {}",
            "net/minecraft/sounds/SoundEvents.java" to "package net.minecraft.sounds; public class SoundEvents { public static SoundEvent COW_AMBIENT = new SoundEvent(); public static SoundEvent PIG_AMBIENT = new SoundEvent(); public static SoundEvent SHIELD_BLOCK = new SoundEvent(); }",
            "net/minecraft/world/item/ArmorItem.java" to "package net.minecraft.world.item; public class ArmorItem {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public static class Properties {} }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/DyeColor.java" to "package net.minecraft.world.item; public enum DyeColor { WHITE }",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public double getX() { return 0; } public double getEyeY() { return 0; } public double getZ() { return 0; } public void setOwner(Entity e) {} }",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
            "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T> {}",
            "net/minecraft/world/entity/projectile/ThrowableProjectile.java" to "package net.minecraft.world.entity.projectile; public abstract class ThrowableProjectile extends net.minecraft.world.entity.Entity { protected ThrowableProjectile(net.minecraft.world.entity.EntityType<?> t, net.minecraft.world.entity.LivingEntity s, net.minecraft.world.level.Level l) {} }",
            "net/minecraft/world/entity/animal/Sheep.java" to "package net.minecraft.world.entity.animal; public class Sheep { public static int getColor(net.minecraft.world.item.DyeColor c) { return 0; } }",
            "net/minecraft/world/item/crafting/RecipeInput.java" to "package net.minecraft.world.item.crafting; public interface RecipeInput { int size(); net.minecraft.world.item.ItemStack getItem(int i); }",
            "net/minecraft/world/item/crafting/Recipe.java" to "package net.minecraft.world.item.crafting; public interface Recipe<I extends RecipeInput> { boolean matches(I i, net.minecraft.world.level.Level l); net.minecraft.world.item.ItemStack assemble(I i, net.minecraft.core.HolderLookup.Provider p); boolean canCraftInDimensions(int w, int h); net.minecraft.world.item.ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider p); }",
            "net/neoforged/neoforge/event/AddReloadListenerEvent.java" to "package net.neoforged.neoforge.event; public class AddReloadListenerEvent {}",
            "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
            "net/neoforged/neoforge/common/data/ExistingFileHelper.java" to "package net.neoforged.neoforge.common.data; public class ExistingFileHelper {}",
            "net/neoforged/neoforge/common/data/SoundDefinitionsProvider.java" to "package net.neoforged.neoforge.common.data; public abstract class SoundDefinitionsProvider { protected SoundDefinitionsProvider(net.minecraft.data.PackOutput o, String id, ExistingFileHelper h) {} }",
            "net/minecraft/world/level/biome/Biome.java" to "package net.minecraft.world.level.biome; public class Biome { public static class BiomeBuilder { public BiomeBuilder specialEffects(BiomeSpecialEffects e) { return this; } } }",
            "net/minecraft/world/level/biome/BiomeSpecialEffects.java" to "package net.minecraft.world.level.biome; public class BiomeSpecialEffects { public static class Builder { public Builder fogColor(int c) { return this; } public BiomeSpecialEffects build() { return new BiomeSpecialEffects(); } } }"
        ).forEach { (k, v) -> put(api, k, v) }
    }

    @Test
    fun `templates include SPDX license headers and LegacySpawnerData has MAP_CODEC plus accessors`() {
        val templates = listOf(
            "LegacySpawnerData.java.template",
            "LegacyRecipeCompat.java.template",
            "LegacyBiomeCompat.java.template",
            "LegacyServerCompat.java.template",
            "LegacySkullAccessorMixin.java.template",
            "LegacyFurnaceAccessorMixin.java.template",
            "LegacyItemAbilities.java.template"
        )
        for (name in templates) {
            val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name")) { "Missing $name" }
                .bufferedReader().use { it.readText() }
            assertTrue(text.lineSequence().first() == "// SPDX-License-Identifier: Apache-2.0", "$name missing SPDX line 1")
        }
        val spawner = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacySpawnerData.java.template"))
            .bufferedReader().use { it.readText() }
        assertContains(spawner, "public static final MapCodec<LegacySpawnerData> MAP_CODEC")
        assertContains(spawner, "public static final Codec<LegacySpawnerData> CODEC = MAP_CODEC.codec()")
        assertContains(spawner, "public EntityType<?> type()")
        assertContains(spawner, "public int minCount()")
        assertContains(spawner, "public int maxCount()")
    }

    @Test
    fun `batch A12 contracts migrate worldgen, sounds, plain recipes, reload listeners, biomes, datagen, and unused imports`() {
        val source = temp.resolve("mod").createDirectories()
        val api = temp.resolve("api").createDirectories()
        minimalApi(api)
        put(source, "gradle.properties", "mod_id=example\n")

        val worldgenFile = put(source, "src/main/java/example/WorldgenProbe.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.util.RandomSource;
            import net.minecraft.util.valueproviders.IntProvider;
            import net.minecraft.util.valueproviders.UniformInt;
            import net.minecraft.world.level.WorldGenLevel;
            import net.minecraft.world.level.block.SnowyDirtBlock;
            import net.minecraft.world.level.levelgen.feature.stateproviders.SimpleStateProvider;
            import net.minecraft.world.level.storage.loot.LootContext;
            import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
            public class WorldgenProbe extends SnowyDirtBlock {
                public static final Object C = IntProvider.codec(1, 4);
                public static final Object D = IntProvider.NON_NEGATIVE_CODEC;
                public WorldgenProbe(Properties p) { super(p); }
                static void outer(WorldGenLevel level, RandomSource rand, BlockPos pos, SimpleStateProvider prov, UniformInt u) {
                    int m = u.getMinValue();
                    helper(rand, pos, prov);
                }
                private static void helper(RandomSource rand, BlockPos pos, SimpleStateProvider prov) {
                    prov.getState(rand, pos);
                }
                static <T> T read(LootContext ctx, LootContextParam<T> key) { return ctx.getParam(key); }
            }
        """)

        val soundsFile = put(source, "src/main/java/example/SoundProbe.java", """
            package example;
            import net.minecraft.sounds.SoundEvents;
            public class SoundProbe {
                public static Object[] reads() {
                    return new Object[] { SoundEvents.COW_AMBIENT, SoundEvents.PIG_AMBIENT, SoundEvents.SHIELD_BLOCK };
                }
            }
        """)

        val recipeRecord = put(source, "src/main/java/example/PlainRecordRecipe.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeInput;
            import net.minecraft.world.level.Level;
            public record PlainRecordRecipe(ItemStack out) implements Recipe<RecipeInput> {
                @Override public boolean matches(RecipeInput in, Level l) { return true; }
                @Override public ItemStack assemble(RecipeInput in, HolderLookup.Provider p) { return out; }
                @Override public boolean canCraftInDimensions(int w, int h) { return true; }
                @Override public ItemStack getResultItem(HolderLookup.Provider p) { return out; }
            }
        """)

        val reloadAndImport = put(source, "src/main/java/example/ModHooks.java", """
            package example;
            import java.util.function.Consumer;
            import net.minecraft.world.item.ArmorItem;
            import net.neoforged.neoforge.event.AddReloadListenerEvent;
            public class ModHooks {
                public void init(Object bus) {
                    Consumer<AddReloadListenerEvent> c = e -> {};
                }
            }
        """)

        val biomeAndMisc = put(source, "src/main/java/example/MiscProbe.java", """
            package example;
            import net.minecraft.data.PackOutput;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.animal.Sheep;
            import net.minecraft.world.entity.projectile.ThrowableProjectile;
            import net.minecraft.world.item.DyeColor;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.world.level.biome.BiomeSpecialEffects;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            import net.neoforged.neoforge.common.data.SoundDefinitionsProvider;
            public class MiscProbe {
                static Biome.BiomeBuilder makeBiome(Biome.BiomeBuilder b) {
                    return b.specialEffects(new BiomeSpecialEffects.Builder().fogColor(0x112233).build());
                }
                static int sheep() { return Sheep.getColor(DyeColor.WHITE); }
                static class Proj extends ThrowableProjectile {
                    Proj(EntityType<?> t, LivingEntity shooter, Level l) { super(t, shooter, l); }
                }
                static class Sounds extends SoundDefinitionsProvider {
                    Sounds(PackOutput o, ExistingFileHelper h) { super(o, "example", h); }
                }
            }
        """)

        runApiPass(source, api)

        val wgOut = worldgenFile.readText()
        assertContains(wgOut, "SnowyBlock")
        assertContains(wgOut, "IntProviders.codec(1, 4)")
        assertContains(wgOut, "net.minecraft.util.valueproviders.IntProviders.NON_NEGATIVE_CODEC")
        assertContains(wgOut, "u.minInclusive()")
        assertContains(wgOut, "prov.getState(modporterWgl, rand, pos)")
        assertContains(wgOut, "helper(level, rand, pos, prov)")
        assertContains(wgOut, "ContextKey<T>")
        assertContains(wgOut, "ctx.getParameter(key)")

        val sndOut = soundsFile.readText()
        assertContains(sndOut, "LegacySoundEvents.COW_AMBIENT")
        assertContains(sndOut, "LegacySoundEvents.PIG_AMBIENT")
        assertContains(sndOut, "SoundEvents.SHIELD_BLOCK.value()")
        val generatedSoundHelper = source.resolve("src/main/java/com/modporter/generated/example/v2612/sounds/LegacySoundEvents.java").readText()
        assertContains(generatedSoundHelper, "COW_SOUNDS.get(net.minecraft.world.entity.animal.cow.CowSoundVariants.SoundSet.CLASSIC)).ambientSound()")
        assertContains(generatedSoundHelper, "PIG_SOUNDS.get(net.minecraft.world.entity.animal.pig.PigSoundVariants.SoundSet.CLASSIC)).adultSounds().ambientSound()")

        val recOut = recipeRecord.readText()
        assertContains(recOut, "LegacySpecialRecipe<RecipeInput>")
        assertContains(recOut, "public net.minecraft.world.item.ItemStack assemble(RecipeInput in)")

        val hooksOut = reloadAndImport.readText()
        assertFalse(hooksOut.contains("import net.minecraft.world.item.ArmorItem;"), hooksOut)
        assertContains(hooksOut, "AddServerReloadListenersEvent")

        val miscOut = biomeAndMisc.readText()
        assertContains(miscOut, "LegacyBiomeCompat.fogColor")
        assertContains(miscOut, "LegacyBiomeCompat.applySpecialEffects")
        assertContains(miscOut, "ColorLerper.Type.SHEEP.getColor")
        assertContains(miscOut, "this.setOwner(shooter);")
        assertContains(miscOut, "super(o, \"example\")")

        // LPP verify comment/syntax preservation on all outputs
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        for (p in listOf(worldgenFile, soundsFile, recipeRecord, reloadAndImport, biomeAndMisc)) {
            val parsed = parser.parse(p)
            assertTrue(parsed.isSuccessful, "Parse failed on $p: ${parsed.problems}")
        }
    }

    @Test
    fun `block tag renames migrate SMALL_DRIPLEAF_PLACEABLE BIG_DRIPLEAF_PLACEABLE and MUSHROOM_GROW_BLOCK`() {
        val source = temp.resolve("tags-project").createDirectories()
        val api = temp.resolve("tags-api").createDirectories()
        minimalApi(api)
        put(source, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/tags/BlockTags.java", """
            package net.minecraft.tags;
            public final class BlockTags {
                public static final TagKey<Object> SMALL_DRIPLEAF_PLACEABLE = new TagKey<>();
                public static final TagKey<Object> BIG_DRIPLEAF_PLACEABLE = new TagKey<>();
                public static final TagKey<Object> MUSHROOM_GROW_BLOCK = new TagKey<>();
            }
        """)
        val tagUser = put(source, "src/main/java/example/TagUser.java", """
            package example;
            import net.minecraft.tags.BlockTags;
            public class TagUser {
                public Object[] tags() {
                    return new Object[] {
                        BlockTags.SMALL_DRIPLEAF_PLACEABLE,
                        BlockTags.BIG_DRIPLEAF_PLACEABLE,
                        BlockTags.MUSHROOM_GROW_BLOCK
                    };
                }
            }
        """)
        runApiPass(source, api)
        val out = tagUser.readText()
        assertContains(out, "BlockTags.SUPPORTS_SMALL_DRIPLEAF")
        assertContains(out, "BlockTags.SUPPORTS_BIG_DRIPLEAF")
        assertContains(out, "BlockTags.OVERRIDES_MUSHROOM_LIGHT_REQUIREMENT")
    }
}
