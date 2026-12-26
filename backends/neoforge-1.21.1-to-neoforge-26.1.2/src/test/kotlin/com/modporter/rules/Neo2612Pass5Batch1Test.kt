package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612BuildPass
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612Pass5Batch1Test {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, value: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun runPass(
        apiStubs: Map<String, String>,
        projectFiles: Map<String, String>,
        subDir: String
    ): Pair<Path, com.modporter.core.pipeline.PassResult> {
        val caseDir = temp.resolve(subDir)
        val sdk = caseDir.resolve("sdk")
        val proj = caseDir.resolve("proj")
        put(proj, "gradle.properties", "mod_id=example\n")
        put(proj, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n[[mods]]\nmodId=\"example\"\n")
        apiStubs.forEach { (k, v) -> put(sdk, k, v) }
        projectFiles.forEach { (k, v) -> put(proj, k, v) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(sdk, config))
        solver.add(JavaParserTypeSolver(proj.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val pass = Neo2612ApiTypesPass(
            context = context,
            configuration = { config },
            types = { solver },
            mixins = Neo2612GeneratedMixins()
        )
        return proj to pass.apply(proj)
    }

    @Test
    fun `armor templates use 26_1_2 SoundEvent value, CAULDRON_CAN_REMOVE_DYE, and Holder TrimMaterial`() {
        val armorItems = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyArmorItems.java.template"))
            .bufferedReader().use { it.readText() }
        assertTrue(armorItems.contains("SoundEvents.WOLF_ARMOR_BREAK.value()"))
        assertTrue(armorItems.contains("ItemTags.CAULDRON_CAN_REMOVE_DYE"))
        assertFalse(armorItems.contains("ItemTags.DYEABLE"))

        val armorMaterials = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyArmorMaterials.java.template"))
            .bufferedReader().use { it.readText() }
        assertTrue(armorMaterials.contains("Holder<TrimMaterial> provides = entry.value().components().get(DataComponents.PROVIDES_TRIM_MATERIAL);"))
        assertFalse(armorMaterials.contains("ProvidesTrimMaterial"))
    }

    @Test
    fun `relocates WanderingTrader, Pufferfish, Turtle, Dolphin, and PolarBear to 26_1_2 packages`() {
        val api = mapOf(
            "net/minecraft/world/entity/npc/WanderingTrader.java" to "package net.minecraft.world.entity.npc; public class WanderingTrader {}",
            "net/minecraft/world/entity/animal/Pufferfish.java" to "package net.minecraft.world.entity.animal; public class Pufferfish {}",
            "net/minecraft/world/entity/animal/Turtle.java" to "package net.minecraft.world.entity.animal; public class Turtle {}",
            "net/minecraft/world/entity/animal/Dolphin.java" to "package net.minecraft.world.entity.animal; public class Dolphin {}",
            "net/minecraft/world/entity/animal/PolarBear.java" to "package net.minecraft.world.entity.animal; public class PolarBear {}"
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/Mobs.java" to """
                    package com.example;
                    import net.minecraft.world.entity.npc.WanderingTrader;
                    import net.minecraft.world.entity.animal.Pufferfish;
                    import net.minecraft.world.entity.animal.Turtle;
                    import net.minecraft.world.entity.animal.Dolphin;
                    import net.minecraft.world.entity.animal.PolarBear;
                    public class Mobs {
                        public boolean check(Object o) {
                            return o instanceof WanderingTrader || o instanceof Pufferfish || o instanceof Turtle || o instanceof Dolphin || o instanceof PolarBear;
                        }
                    }
                """
            ),
            "relocations"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/Mobs.java").readText()
        assertTrue(out.contains("net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader"), out)
        assertTrue(out.contains("net.minecraft.world.entity.animal.fish.Pufferfish"), out)
        assertTrue(out.contains("net.minecraft.world.entity.animal.turtle.Turtle"), out)
        assertTrue(out.contains("net.minecraft.world.entity.animal.dolphin.Dolphin"), out)
        assertTrue(out.contains("net.minecraft.world.entity.animal.polarbear.PolarBear"), out)
    }

    @Test
    fun `cross-file MetadataSectionSerializer getSection wraps serializer with modporter asType`() {
        val api = mapOf(
            "com/google/gson/JsonObject.java" to "package com.google.gson; public class JsonObject {}",
            "net/minecraft/server/packs/metadata/MetadataSectionSerializer.java" to """
                package net.minecraft.server.packs.metadata;
                public interface MetadataSectionSerializer<T> {
                    String getMetadataSectionName();
                    T fromJson(com.google.gson.JsonObject json);
                }
            """,
            "net/minecraft/server/packs/resources/ResourceMetadata.java" to """
                package net.minecraft.server.packs.resources;
                import java.util.Optional;
                import net.minecraft.server.packs.metadata.MetadataSectionSerializer;
                public interface ResourceMetadata {
                    <T> Optional<T> getSection(MetadataSectionSerializer<T> serializer);
                }
            """
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/MySection.java" to """
                    package com.example;
                    import com.google.gson.JsonObject;
                    import net.minecraft.server.packs.metadata.MetadataSectionSerializer;
                    public class MySection {
                        public static final Serializer SERIALIZER = new Serializer();
                        public static class Serializer implements MetadataSectionSerializer<MySection> {
                            public String getMetadataSectionName() { return "my_section"; }
                            public MySection fromJson(JsonObject json) { return new MySection(); }
                        }
                    }
                """,
                "src/main/java/com/example/Reader.java" to """
                    package com.example;
                    import net.minecraft.server.packs.resources.ResourceMetadata;
                    public class Reader {
                        public MySection read(ResourceMetadata meta) {
                            return meta.getSection(MySection.SERIALIZER).orElse(new MySection());
                        }
                        public String unrelated(Other o) { return o.getSection("raw"); }
                        public static class Other { public String getSection(String k) { return k; } }
                    }
                """
            ),
            "meta-cross-file"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val readerOut = proj.resolve("src/main/java/com/example/Reader.java").readText()
        assertTrue(readerOut.contains("LegacyMetadataSectionSerializer.asType(MySection.SERIALIZER)"), readerOut)
        assertTrue(readerOut.contains("o.getSection(\"raw\")"), readerOut)
    }

    @Test
    fun `vanilla MetadataSectionSerializer and bare parameter getSection are not wrapped in LegacyMetadataSectionSerializer asType`() {
        val api = mapOf(
            "com/google/gson/JsonObject.java" to "package com.google.gson; public class JsonObject {}",
            "net/minecraft/server/packs/metadata/MetadataSectionSerializer.java" to """
                package net.minecraft.server.packs.metadata;
                public interface MetadataSectionSerializer<T> {
                    String getMetadataSectionName();
                    T fromJson(com.google.gson.JsonObject json);
                }
            """,
            "net/minecraft/server/packs/resources/ResourceMetadata.java" to """
                package net.minecraft.server.packs.resources;
                import java.util.Optional;
                import net.minecraft.server.packs.metadata.MetadataSectionSerializer;
                public interface ResourceMetadata {
                    <T> Optional<T> getSection(MetadataSectionSerializer<T> serializer);
                }
            """,
            "net/minecraft/client/resources/metadata/animation/VillagerMetaDataSection.java" to """
                package net.minecraft.client.resources.metadata.animation;
                import com.google.gson.JsonObject;
                import net.minecraft.server.packs.metadata.MetadataSectionSerializer;
                public class VillagerMetaDataSection {
                    public static final VillagerMetaDataSectionSerializer SERIALIZER = new VillagerMetaDataSectionSerializer();
                    public enum Hat { NONE }
                    public Hat getHat() { return Hat.NONE; }
                }
            """,
            "net/minecraft/client/resources/metadata/animation/VillagerMetaDataSectionSerializer.java" to """
                package net.minecraft.client.resources.metadata.animation;
                import com.google.gson.JsonObject;
                import net.minecraft.server.packs.metadata.MetadataSectionSerializer;
                public class VillagerMetaDataSectionSerializer implements MetadataSectionSerializer<VillagerMetaDataSection> {
                    public String getMetadataSectionName() { return "villager"; }
                    public VillagerMetaDataSection fromJson(JsonObject json) { return new VillagerMetaDataSection(); }
                }
            """
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/MySection.java" to """
                    package com.example;
                    import com.google.gson.JsonObject;
                    import net.minecraft.server.packs.metadata.MetadataSectionSerializer;
                    public class MySection {
                        public static final Serializer SERIALIZER = new Serializer();
                        public static class Serializer implements MetadataSectionSerializer<MySection> {
                            public String getMetadataSectionName() { return "my_section"; }
                            public MySection fromJson(JsonObject json) { return new MySection(); }
                        }
                    }
                """,
                "src/main/java/com/example/VanillaReader.java" to """
                    package com.example;
                    import net.minecraft.client.resources.metadata.animation.VillagerMetaDataSection;
                    import net.minecraft.server.packs.metadata.MetadataSectionSerializer;
                    import net.minecraft.server.packs.resources.ResourceMetadata;
                    public class VanillaReader {
                        public VillagerMetaDataSection.Hat readVanilla(ResourceMetadata meta) {
                            return meta.getSection(VillagerMetaDataSection.SERIALIZER).map(VillagerMetaDataSection::getHat).orElse(VillagerMetaDataSection.Hat.NONE);
                        }
                        public <T> T readParam(ResourceMetadata meta, MetadataSectionSerializer<T> param) {
                            return meta.getSection(param).orElse(null);
                        }
                        public MySection readCustom(ResourceMetadata meta) {
                            return meta.getSection(MySection.SERIALIZER).orElse(new MySection());
                        }
                    }
                """
            ),
            "meta-vanilla-no-wrap"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/VanillaReader.java").readText()
        assertTrue(out.contains("meta.getSection(VillagerMetadataSection.TYPE)"), out)
        assertTrue(out.contains("meta.getSection(param)"), out)
        assertTrue(out.contains("LegacyMetadataSectionSerializer.asType(MySection.SERIALIZER)"), out)
    }

    @Test
    fun `RenderLevelStageEvent listener does not emit duplicate stage forwarders`() {
        val api = mapOf(
            "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
            "net/neoforged/neoforge/client/event/RenderLevelStageEvent.java" to """
                package net.neoforged.neoforge.client.event;
                public class RenderLevelStageEvent {
                    public Stage getStage() { return Stage.AFTER_SKY; }
                    public static class Stage { public static final Stage AFTER_SKY = new Stage(); }
                }
            """
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/StageListener.java" to """
                    package com.example;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
                    public class StageListener {
                        @SubscribeEvent
                        public void onStage(RenderLevelStageEvent event) {
                            if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
                                int x = 1;
                            }
                        }
                    }
                """
            ),
            "stage-dedup"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/StageListener.java").readText()
        val count = Regex("void\\s+modporter\\\$onStage_AfterSky\\s*\\(").findAll(out).count()
        assertEquals(1, count, out)
    }

    @Test
    fun `direct IGlobalLootModifier implementor gets default priority while existing priority is untouched`() {
        val api = mapOf(
            "it/unimi/dsi/fastutil/objects/ObjectArrayList.java" to "package it.unimi.dsi.fastutil.objects; public class ObjectArrayList<T> {}",
            "com/mojang/serialization/MapCodec.java" to "package com.mojang.serialization; public interface MapCodec<T> {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/level/storage/loot/LootContext.java" to "package net.minecraft.world.level.storage.loot; public class LootContext {}",
            "net/neoforged/neoforge/common/loot/IGlobalLootModifier.java" to """
                package net.neoforged.neoforge.common.loot;
                import com.mojang.serialization.MapCodec;
                import it.unimi.dsi.fastutil.objects.ObjectArrayList;
                import net.minecraft.world.item.ItemStack;
                import net.minecraft.world.level.storage.loot.LootContext;
                public interface IGlobalLootModifier {
                    int DEFAULT_PRIORITY = 1000;
                    ObjectArrayList<ItemStack> apply(ObjectArrayList<ItemStack> list, LootContext ctx);
                    MapCodec<? extends IGlobalLootModifier> codec();
                }
            """
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/DirectModifier.java" to """
                    package com.example;
                    import com.mojang.serialization.MapCodec;
                    import it.unimi.dsi.fastutil.objects.ObjectArrayList;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.level.storage.loot.LootContext;
                    import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
                    public class DirectModifier implements IGlobalLootModifier {
                        public ObjectArrayList<ItemStack> apply(ObjectArrayList<ItemStack> list, LootContext ctx) { return list; }
                        public MapCodec<? extends IGlobalLootModifier> codec() { return null; }
                    }
                """,
                "src/main/java/com/example/ExplicitPriorityModifier.java" to """
                    package com.example;
                    import com.mojang.serialization.MapCodec;
                    import it.unimi.dsi.fastutil.objects.ObjectArrayList;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.level.storage.loot.LootContext;
                    import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
                    public class ExplicitPriorityModifier implements IGlobalLootModifier {
                        public ObjectArrayList<ItemStack> apply(ObjectArrayList<ItemStack> list, LootContext ctx) { return list; }
                        public MapCodec<? extends IGlobalLootModifier> codec() { return null; }
                        public int priority() { return 42; }
                    }
                """
            ),
            "direct-glm"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val directOut = proj.resolve("src/main/java/com/example/DirectModifier.java").readText()
        assertTrue(directOut.contains("public int priority()"), directOut)
        assertTrue(directOut.contains("DEFAULT_PRIORITY"), directOut)
        val explicitOut = proj.resolve("src/main/java/com/example/ExplicitPriorityModifier.java").readText()
        assertEquals(1, Regex("""int\s+priority\s*\(""").findAll(explicitOut).count(), explicitOut)
        assertTrue(explicitOut.contains("return 42;"), explicitOut)
    }

    @Test
    fun `NonTameRandomTargetGoal predicate and StructureSpawnOverrideBuilder addSpawn migrate cleanly`() {
        val api = mapOf(
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T> {}",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
            "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends LivingEntity {}",
            "net/minecraft/world/entity/TamableAnimal.java" to "package net.minecraft.world.entity; public class TamableAnimal extends Mob {}",
            "net/minecraft/world/entity/ai/targeting/TargetingConditions.java" to "package net.minecraft.world.entity.ai.targeting; public class TargetingConditions { public interface Selector {} }",
            "net/minecraft/world/entity/ai/goal/target/NearestAttackableTargetGoal.java" to """
                package net.minecraft.world.entity.ai.goal.target;
                import java.util.function.Predicate;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.entity.Mob;
                public class NearestAttackableTargetGoal<T extends LivingEntity> {
                    public NearestAttackableTargetGoal(Mob mob, Class<T> cls, int interval, boolean mustSee, boolean mustReach, Predicate<LivingEntity> pred) {}
                }
            """,
            "net/minecraft/world/entity/ai/goal/target/NonTameRandomTargetGoal.java" to """
                package net.minecraft.world.entity.ai.goal.target;
                import java.util.function.Predicate;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.entity.TamableAnimal;
                public class NonTameRandomTargetGoal<T extends LivingEntity> extends NearestAttackableTargetGoal<T> {
                    public NonTameRandomTargetGoal(TamableAnimal mob, Class<T> cls, boolean mustSee, Predicate<LivingEntity> pred) {
                        super(mob, cls, 10, mustSee, false, pred);
                    }
                }
            """,
            "net/minecraft/util/random/Weight.java" to "package net.minecraft.util.random; public class Weight { public int asInt() { return 1; } }",
            "net/minecraft/util/random/WeightedEntry.java" to "package net.minecraft.util.random; public interface WeightedEntry { class IntrusiveBase {} }",
            "net/minecraft/world/level/biome/MobSpawnSettings.java" to """
                package net.minecraft.world.level.biome;
                import net.minecraft.world.entity.EntityType;
                public class MobSpawnSettings {
                    public static class SpawnerData {
                        public SpawnerData(EntityType<?> type, int weight, int min, int max) {}
                    }
                }
            """,
            "net/neoforged/neoforge/common/world/StructureSettingsBuilder.java" to """
                package net.neoforged.neoforge.common.world;
                import net.minecraft.world.level.biome.MobSpawnSettings;
                public class StructureSettingsBuilder {
                    public static class StructureSpawnOverrideBuilder {
                        public void addSpawn(MobSpawnSettings.SpawnerData data) {}
                    }
                }
            """
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/GoalsAndSpawns.java" to """
                    package com.example;
                    import java.util.function.Predicate;
                    import net.minecraft.world.entity.EntityType;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.entity.TamableAnimal;
                    import net.minecraft.world.entity.ai.goal.target.NonTameRandomTargetGoal;
                    import net.minecraft.world.level.biome.MobSpawnSettings;
                    import net.neoforged.neoforge.common.world.StructureSettingsBuilder;
                    public class GoalsAndSpawns {
                        public Object goal(TamableAnimal t) {
                            return new NonTameRandomTargetGoal<>(t, LivingEntity.class, false, (Predicate<LivingEntity>) null);
                        }
                        public void spawn(StructureSettingsBuilder.StructureSpawnOverrideBuilder b, EntityType<?> e, MobSpawnSettings.SpawnerData existing) {
                            b.addSpawn(new MobSpawnSettings.SpawnerData(e, 5, 1, 3));
                            b.addSpawn(existing);
                        }
                    }
                """
            ),
            "goal-and-spawn"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/GoalsAndSpawns.java").readText()
        assertTrue(out.contains("LegacyTargetSelectors.selector((Predicate<LivingEntity>) null)"), out)
        assertTrue(out.contains("b.addSpawn(new net.minecraft.world.level.biome.MobSpawnSettings.SpawnerData(e, 1, 3), 5);"), out)
        assertTrue(out.contains("b.addSpawn(existing.toWeighted());"), out)
    }

    @Test
    fun `ItemUtils onContainerDestroyed wraps Iterable to Stream and preserves inner NBT edits`() {
        val api = mapOf(
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
            "net/minecraft/core/component/DataComponentType.java" to "package net.minecraft.core.component; public interface DataComponentType<T> {}",
            "net/minecraft/core/component/DataComponents.java" to """
                package net.minecraft.core.component;
                import net.minecraft.world.item.component.CustomData;
                public class DataComponents {
                    public static final DataComponentType<CustomData> BLOCK_ENTITY_DATA = null;
                }
            """,
            "net/minecraft/nbt/Tag.java" to "package net.minecraft.nbt; public interface Tag {}",
            "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag implements Tag { public CompoundTag copy() { return this; } }",
            "net/minecraft/world/item/component/CustomData.java" to """
                package net.minecraft.world.item.component;
                import net.minecraft.nbt.CompoundTag;
                public class CustomData {
                    public static final CustomData EMPTY = new CustomData();
                    public CompoundTag copyTag() { return new CompoundTag(); }
                }
            """,
            "net/minecraft/world/item/ItemStack.java" to """
                package net.minecraft.world.item;
                import net.minecraft.core.component.DataComponentType;
                public class ItemStack {
                    public <T> T getOrDefault(DataComponentType<? extends T> type, T fallback) { return fallback; }
                }
            """,
            "net/minecraft/world/entity/item/ItemEntity.java" to "package net.minecraft.world.entity.item; public class ItemEntity { public net.minecraft.world.item.ItemStack getItem() { return null; } }",
            "net/minecraft/world/item/ItemUtils.java" to """
                package net.minecraft.world.item;
                import net.minecraft.world.entity.item.ItemEntity;
                public class ItemUtils {
                    public static void onContainerDestroyed(ItemEntity entity, Iterable<ItemStack> contents) {}
                }
            """
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/ContainerDrop.java" to """
                    package com.example;
                    import java.util.List;
                    import net.minecraft.core.component.DataComponents;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.world.entity.item.ItemEntity;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.ItemUtils;
                    import net.minecraft.world.item.component.CustomData;
                    public class ContainerDrop {
                        public void drop(ItemEntity entity, List<ItemStack> list) {
                            ItemStack stack = entity.getItem();
                            CustomData customData = stack.getOrDefault(DataComponents.BLOCK_ENTITY_DATA, CustomData.EMPTY);
                            CompoundTag tag = customData.copyTag();
                            if (tag != null) {
                                ItemUtils.onContainerDestroyed(entity, list);
                            }
                        }
                    }
                """
            ),
            "container-drop"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/ContainerDrop.java").readText()
        assertTrue(out.contains("net.minecraft.nbt.CompoundTag customData = com.modporter.generated.example.v2612.nbt.LegacyNbt.blockEntityTag(stack);"), out)
        assertTrue(out.contains("customData.copy()"), out)
        assertTrue(out.contains("ItemUtils.onContainerDestroyed(entity, list.stream())"), out)
    }

    @Test
    fun `build pass adds transitive loader dependency once and ignores already declared coordinates`() {
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val buildPass = Neo2612BuildPass(context)
        val script = """
            dependencies {
                implementation "net.example:foo:1.0"
            }
        """.trimIndent() + "\n"
        val updated = buildPass.addTransitiveLoaderDependency(script, "org.antlr:antlr4-runtime", "4.13.1")
        assertTrue(updated.contains("jarJar(implementation(\"org.antlr:antlr4-runtime:4.13.1\"))"), updated)
        assertEquals(updated, buildPass.addTransitiveLoaderDependency(updated, "org.antlr:antlr4-runtime", "4.13.1"))
    }
}
