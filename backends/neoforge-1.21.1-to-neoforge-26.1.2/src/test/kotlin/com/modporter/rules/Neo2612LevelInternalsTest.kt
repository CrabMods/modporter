package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612AccessWidenings
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** Level data, dragon fights, chunk tickets, paletted containers, border delegates, carvers and structure starts. */
class Neo2612LevelInternalsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }

    /**
     * Round 12 lead decision 1: LegacyNaturalSyncMixin changes nothing but the network sync of gameplay/nether_portal_spawns_piglin.
     * It is the only member of a mixin on EnvironmentAttribute: one HEAD injection into `isSyncable()` that answers true for that
     * attribute alone and otherwise lets the method run. In minecraft-patched-26.1.2.126 `isSyncable()` is read only by the
     * synchronized registry codecs (EnvironmentAttributeMap.java:37 NETWORK_CODEC, Timeline.java:56 NETWORK_CODEC; no NeoForge
     * 26.1.2.126 class names it), and the attribute only by NetherPortalBlock.java:70 (a server random tick).
     */
    private fun assertNaturalSyncOnly(source: String) {
        val unit = com.github.javaparser.StaticJavaParser.parse(source)
        val type = unit.types.single() as com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
        assertEquals("@Mixin(EnvironmentAttribute.class)", type.annotations.single().toString())
        assertTrue(type.isAbstract && type.fields.isEmpty() && type.constructors.isEmpty() && type.members.size == 1, type.toString())
        val method = type.methods.single()
        assertEquals("@Inject(method = \"isSyncable\", at = @At(\"HEAD\"), cancellable = true)", method.annotations.single().toString())
        assertEquals(listOf("CallbackInfoReturnable<Boolean>"), method.parameters.map { it.typeAsString })
        val statement = method.body.get().statements.single() as com.github.javaparser.ast.stmt.IfStmt
        assertEquals("(Object) this == EnvironmentAttributes.NETHER_PORTAL_SPAWNS_PIGLINS", statement.condition.toString())
        assertFalse(statement.elseStmt.isPresent)
        assertEquals("cir.setReturnValue(true);", (statement.thenStmt as com.github.javaparser.ast.stmt.BlockStmt).statements.single().toString())
        assertEquals(setOf("net.minecraft.world.attribute.EnvironmentAttribute", "net.minecraft.world.attribute.EnvironmentAttributes",
            "org.spongepowered.asm.mixin.Mixin", "org.spongepowered.asm.mixin.injection.At", "org.spongepowered.asm.mixin.injection.Inject",
            "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable"), unit.imports.map { it.nameAsString }.toSet())
    }

    private fun fixture(base: Path = temp): Pair<Path, Path> {
        val source = base.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = base.resolve("api")
        mapOf(
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos { public static final BlockPos ZERO = null; public BlockPos(int x, int y, int z) {} public int getY() { return 0; } }",
            "net/minecraft/core/IdMap.java" to "package net.minecraft.core; public interface IdMap<T> {}",
            "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> {}",
            "net/minecraft/core/RegistryAccess.java" to "package net.minecraft.core; public interface RegistryAccess {}",
            "net/minecraft/server/MinecraftServer.java" to "package net.minecraft.server; public class MinecraftServer { public net.minecraft.world.level.storage.WorldData getWorldData() { return null; } }",
            "net/minecraft/world/level/storage/LevelData.java" to "package net.minecraft.world.level.storage; public interface LevelData { long getDayTime(); }",
            "net/minecraft/world/level/storage/ServerLevelData.java" to "package net.minecraft.world.level.storage; public interface ServerLevelData extends LevelData {}",
            "net/minecraft/world/level/storage/WorldData.java" to "package net.minecraft.world.level.storage; public interface WorldData { ServerLevelData overworldData(); }",
            "net/minecraft/world/level/storage/DerivedLevelData.java" to """
                package net.minecraft.world.level.storage;
                public class DerivedLevelData implements ServerLevelData {
                    public DerivedLevelData(WorldData world, ServerLevelData wrapped) {}
                    public long getDayTime() { return 0L; }
                }
            """.trimIndent(),
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                public class Level { public long getDayTime() { return 0L; } }
            """.trimIndent(),
            "net/minecraft/world/level/ChunkPos.java" to "package net.minecraft.world.level; public class ChunkPos { public long toLong() { return 0L; } }",
            "net/minecraft/server/level/ServerLevel.java" to """
                package net.minecraft.server.level;
                public class ServerLevel extends net.minecraft.world.level.Level {
                    public ServerLevel(net.minecraft.server.MinecraftServer server, net.minecraft.world.level.storage.ServerLevelData data) {}
                    public void setDayTime(long time) {}
                    public void setWeatherParameters(int clear, int rain, boolean raining, boolean thundering) {}
                    public void setDragonFight(net.minecraft.world.level.dimension.end.EndDragonFight fight) {}
                    public net.minecraft.world.level.dimension.end.EndDragonFight getDragonFight() { return null; }
                    public ServerChunkCache getChunkSource() { return null; }
                }
            """.trimIndent(),
            "net/minecraft/server/level/ServerChunkCache.java" to """
                package net.minecraft.server.level;
                public class ServerChunkCache {
                    public <T> void addRegionTicket(TicketType<T> type, net.minecraft.world.level.ChunkPos pos, int distance, T key) {}
                    public <T> void removeRegionTicket(TicketType<T> type, net.minecraft.world.level.ChunkPos pos, int distance, T key) {}
                }
            """.trimIndent(),
            "net/minecraft/server/level/TicketType.java" to """
                package net.minecraft.server.level;
                public class TicketType<T> {
                    public static final TicketType<net.minecraft.core.BlockPos> PORTAL = null;
                    public static final TicketType<Integer> POST_TELEPORT = null;
                    public static <T> TicketType<T> create(String name, java.util.Comparator<T> comparator) { return null; }
                    public static <T> TicketType<T> create(String name, java.util.Comparator<T> comparator, long timeout) { return null; }
                }
            """.trimIndent(),
            "net/minecraft/world/level/dimension/end/EndDragonFight.java" to """
                package net.minecraft.world.level.dimension.end;
                public class EndDragonFight {
                    public EndDragonFight(net.minecraft.server.level.ServerLevel level, long seed, Data data) {}
                    public EndDragonFight(net.minecraft.server.level.ServerLevel level, long seed, Data data, net.minecraft.core.BlockPos origin) {}
                    public void tick() {}
                    public Data saveData() { return null; }
                    public record Data(boolean needsStateScanning) { public static final Data DEFAULT = new Data(true); }
                }
            """.trimIndent(),
            "net/minecraft/world/level/chunk/PalettedContainer.java" to """
                package net.minecraft.world.level.chunk;
                public class PalettedContainer<T> {
                    public PalettedContainer(net.minecraft.core.IdMap<T> registry, T value, Strategy strategy) {}
                    public abstract static class Strategy { public static final Strategy SECTION_STATES = null; public static final Strategy SECTION_BIOMES = null; }
                }
            """.trimIndent(),
            "net/minecraft/world/level/border/WorldBorder.java" to """
                package net.minecraft.world.level.border;
                public class WorldBorder { public void addListener(BorderChangeListener listener) {} }
            """.trimIndent(),
            "net/minecraft/world/level/border/BorderChangeListener.java" to """
                package net.minecraft.world.level.border;
                public interface BorderChangeListener {
                    class DelegateBorderChangeListener implements BorderChangeListener { public DelegateBorderChangeListener(WorldBorder border) {} }
                }
            """.trimIndent(),
            "net/minecraft/world/level/levelgen/GenerationStep.java" to """
                package net.minecraft.world.level.levelgen;
                public class GenerationStep { public enum Carving { AIR, LIQUID } }
            """.trimIndent(),
            "net/minecraft/world/level/biome/BiomeGenerationSettings.java" to """
                package net.minecraft.world.level.biome;
                public class BiomeGenerationSettings {
                    public Iterable<Object> getCarvers(net.minecraft.world.level.levelgen.GenerationStep.Carving step) { return null; }
                    public static class PlainBuilder {
                        public PlainBuilder addCarver(net.minecraft.world.level.levelgen.GenerationStep.Carving step, net.minecraft.core.Holder<Object> carver) { return this; }
                    }
                }
            """.trimIndent(),
            "net/minecraft/server/level/WorldGenRegion.java" to "package net.minecraft.server.level; public class WorldGenRegion {}",
            "net/minecraft/world/level/levelgen/RandomState.java" to "package net.minecraft.world.level.levelgen; public class RandomState {}",
            "net/minecraft/world/level/biome/BiomeManager.java" to "package net.minecraft.world.level.biome; public class BiomeManager {}",
            "net/minecraft/world/level/StructureManager.java" to "package net.minecraft.world.level; public class StructureManager {}",
            "net/minecraft/world/level/chunk/ChunkAccess.java" to "package net.minecraft.world.level.chunk; public class ChunkAccess {}",
            "net/minecraft/world/level/chunk/ChunkGeneratorStructureState.java" to "package net.minecraft.world.level.chunk; public class ChunkGeneratorStructureState {}",
            "net/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager.java" to
                "package net.minecraft.world.level.levelgen.structure.templatesystem; public class StructureTemplateManager {}",
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
            "net/minecraft/core/SectionPos.java" to "package net.minecraft.core; public class SectionPos {}",
            "net/minecraft/world/level/levelgen/structure/StructureSet.java" to """
                package net.minecraft.world.level.levelgen.structure;
                public class StructureSet { public static class StructureSelectionEntry {} }
            """.trimIndent(),
            "net/minecraft/world/level/chunk/ChunkGenerator.java" to """
                package net.minecraft.world.level.chunk;
                public abstract class ChunkGenerator {
                    public abstract void applyCarvers(net.minecraft.server.level.WorldGenRegion region, long seed, net.minecraft.world.level.levelgen.RandomState random,
                        net.minecraft.world.level.biome.BiomeManager biomes, net.minecraft.world.level.StructureManager structures, ChunkAccess chunk,
                        net.minecraft.world.level.levelgen.GenerationStep.Carving step);
                    public void createStructures(net.minecraft.core.RegistryAccess access, ChunkGeneratorStructureState state, net.minecraft.world.level.StructureManager structures,
                        ChunkAccess chunk, net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager templates) {}
                    protected boolean tryGenerateStructure(net.minecraft.world.level.levelgen.structure.StructureSet.StructureSelectionEntry entry,
                        net.minecraft.world.level.StructureManager structures, net.minecraft.core.RegistryAccess access,
                        net.minecraft.world.level.levelgen.RandomState random,
                        net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager templates,
                        long seed, ChunkAccess chunk, net.minecraft.world.level.ChunkPos pos, net.minecraft.core.SectionPos section) { return false; }
                }
            """.trimIndent(),
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                public class Entity {
                    public boolean teleportTo(net.minecraft.server.level.ServerLevel level, double x, double y, double z, java.util.Set<Object> relatives, float yRot, float xRot) { return true; }
                }
            """.trimIndent(),
            "net/minecraft/server/level/ServerPlayer.java" to """
                package net.minecraft.server.level;
                public class ServerPlayer extends net.minecraft.world.entity.Entity {
                    @Override public boolean teleportTo(ServerLevel level, double x, double y, double z, java.util.Set<Object> relatives, float yRot, float xRot) { return true; }
                }
            """.trimIndent()
        ).forEach { (path, value) -> put(api, path, value) }
        return source to api
    }

    private fun pass(source: Path, api: Path, widenings: Neo2612AccessWidenings = Neo2612AccessWidenings()) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }, mixins = Neo2612GeneratedMixins(), widenings = widenings).apply(source)
    }

    private val helper = "com.modporter.generated.example.v2612.server.LegacyServerApis"

    @Test fun `derived level day time and weather dispatch over the level data and every site is listed`() {
        val (source, api) = fixture()
        val sync = put(source, "src/main/java/example/Sync.java", """
            package example;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.storage.DerivedLevelData;
            class Sync {
                ServerLevel scratch(MinecraftServer server) {
                    return new ServerLevel(server, new DerivedLevelData(server.getWorldData(), server.getWorldData().overworldData()));
                }
                void sync(ServerLevel source, ServerLevel mirror, net.minecraft.world.level.Level any) {
                    mirror.setDayTime(source.getDayTime());
                    mirror.setWeatherParameters(0, 6000, true, false);
                    long day = any.getDayTime() / 24000L;
                }
            }
        """.trimIndent())
        put(source, "src/main/resources/data/example/dimension_type/mirror.json", "{}")
        put(source, "src/main/resources/data/other/dimension/extra.json", "{}")
        put(source, "src/generated/resources/data/minecraft/dimension/the_nether.json", "{}")
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val mixin = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyDerivedLevelMixin.java").readText()
        assertTrue(mixin.contains("package com.modporter.generated.example.v2612.mixin;") &&
            mixin.contains("MODPORTER_NAMESPACES = Set.of(\"example\");") && mixin.contains("MODPORTER_DIMENSION_TYPES = Set.of(\"example:mirror\");") &&
            mixin.contains("getClass() != DerivedLevelData.class") && mixin.contains("ClockAdjustment;apply("), mixin)
        val output = sync.readText()
        assertTrue(output.contains("$helper.setDayTime(mirror, $helper.getDayTime(source));"), output)
        assertTrue(output.contains("$helper.setWeatherParameters(mirror, 0, 6000, true, false);"), output)
        assertTrue(output.contains("long day = $helper.getDayTime(any) / 24000L;"), output)
        val notes = result.notes.filter { it.section == "26.1.2 day time and weather" }.map { it.text }
        assertEquals(4, notes.size, notes.joinToString(" | "))
        assertTrue(notes.any { it.startsWith("`src/main/java/example/Sync.java:11` `mirror.setWeatherParameters(0, 6000, true, false)`") && "does nothing for a DerivedLevelData" in it }, notes.joinToString(" | "))
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerApis.java").readText()
        assertTrue(generated.contains("level.getOverworldClockTime()") && generated.contains("level.getServer().setWeatherParameters(") &&
            generated.contains("class BorderDelegate implements BorderChangeListener"), generated)
    }

    /** 1.21.1 `DimensionType#natural()` and the level views that expose a dimension type. */
    private fun naturalApi(api: Path) {
        put(api, "net/minecraft/world/level/dimension/DimensionType.java",
            "package net.minecraft.world.level.dimension; public class DimensionType { public boolean natural() { return true; } }")
        put(api, "net/minecraft/world/level/LevelReader.java",
            "package net.minecraft.world.level; public interface LevelReader { net.minecraft.world.level.dimension.DimensionType dimensionType(); }")
        put(api, "net/minecraft/world/level/Level.java", """
            package net.minecraft.world.level;
            public class Level implements LevelReader {
                public long getDayTime() { return 0L; }
                public net.minecraft.world.level.dimension.DimensionType dimensionType() { return null; }
            }
        """.trimIndent())
    }

    @Test fun `natural reads on a level take the 1_21_1 flags of vanilla and project types and the synced attribute otherwise`() {
        val (source, api) = fixture()
        naturalApi(api)
        val clock = put(source, "src/main/java/example/Clock.java", """
            package example;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.Level;
            class Clock {
                Level level;
                boolean natural() { return level.dimensionType().natural(); }
                float hand(ServerLevel world) { return world.dimensionType().natural() ? 1.0F : 0.0F; }
            }
        """.trimIndent())
        put(source, "src/main/resources/data/example/dimension_type/sky.json", "{\"natural\": true}")
        put(source, "src/generated/resources/data/example/dimension_type/cave.json", "{\"natural\": false}")
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = clock.readText()
        assertTrue(output.contains("return $helper.natural(level);") && output.contains("return $helper.natural(world) ? 1.0F : 0.0F;"), output)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerApis.java").readText()
        assertTrue(generated.contains("NATURAL_TYPES = Set.of(Identifier.parse(\"example:sky\"));") &&
            generated.contains("UNNATURAL_TYPES = Set.of(Identifier.parse(\"example:cave\"));") && "@NATURAL_TYPES@" !in generated &&
            generated.contains("applyModifier(EnvironmentAttributes.NETHER_PORTAL_SPAWNS_PIGLINS"), generated)
        val sync = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyNaturalSyncMixin.java").readText()
        assertTrue(sync.contains("@Mixin(EnvironmentAttribute.class)") && sync.contains("EnvironmentAttributes.NETHER_PORTAL_SPAWNS_PIGLINS"), sync)
        assertNaturalSyncOnly(sync)
        val notes = result.notes.filter { it.section == "26.1.2 natural dimension types" }.map { it.text }
        assertEquals(2, notes.size, notes.joinToString(" | "))
        assertTrue(notes.all { "round 11 lead decision 2" in it && "LegacyNaturalSyncMixin" in it }, notes.joinToString(" | "))

        val (view, viewApi) = fixture(temp.resolve("view").createDirectories())
        naturalApi(viewApi)
        put(view, "src/main/java/example/View.java", """
            package example;
            class View { boolean natural(net.minecraft.world.level.LevelReader reader) { return reader.dimensionType().natural(); } }
        """.trimIndent())
        val failed = pass(view, viewApi)
        assertTrue(failed.errors.any { "only `<level>.dimensionType().natural()` on a Level receiver" in it }, failed.errors.joinToString())
    }

    @Test fun `a library without a mod id declares no levels of its own and gets no derived level mixin`() {
        val (source, api) = fixture(temp.resolve("library").createDirectories())
        put(source, "gradle.properties", "")
        put(source, "settings.gradle", "rootProject.name = 'registrate'\n")
        put(source, "src/main/java/example/Holder.java", """
            package example;
            class Holder { net.minecraft.world.level.Level level; }
        """.trimIndent())
        // A test mod's datagen output in another namespace, as Registrate ships in src/generated/resources.
        put(source, "src/generated/resources/data/testmod/dimension/test_dimension.json", "{}")
        put(source, "src/generated/resources/data/testmod/dimension_type/test_dimension_type.json", "{}")
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse(source.resolve("src/main/java/com/modporter/generated").toFile().walk().any { it.name == "LegacyDerivedLevelMixin.java" })

        val (builder, builderApi) = fixture(temp.resolve("builder").createDirectories())
        put(builder, "gradle.properties", "")
        put(builder, "settings.gradle", "rootProject.name = 'builder'\n")
        put(builder, "src/main/java/example/Scratch.java", """
            package example;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.world.level.storage.DerivedLevelData;
            class Scratch {
                Object data(MinecraftServer server) { return new DerivedLevelData(server.getWorldData(), server.getWorldData().overworldData()); }
            }
        """.trimIndent())
        val failed = pass(builder, builderApi)
        assertTrue(failed.errors.any { "needs a literal mod id" in it }, failed.errors.joinToString())
    }

    @Test fun `local tickets stay per invocation and delayed removals use the same reference`() {
        for (wrongKey in listOf(false, true)) {
            val (source, api) = fixture(temp.resolve("local-$wrongKey").createDirectories())
            val file = put(source, "src/main/java/example/Region.java", """
                package example;
                import net.minecraft.server.level.ServerLevel;
                import net.minecraft.server.level.TicketType;
                import net.minecraft.world.level.ChunkPos;
                class Region {
                    private static final TicketType<ChunkPos> GLOBAL =
                        TicketType.create("global", java.util.Comparator.comparingLong(ChunkPos::toLong));
                    Runnable hold(ServerLevel level, ChunkPos pos, ChunkPos other) {
                        var temporary = net.minecraft.server.level.TicketType.create("ephemeral",
                            java.util.Comparator.comparingLong(net.minecraft.world.level.ChunkPos::toLong));
                        level.getChunkSource().addRegionTicket(temporary, pos, 2, pos);
                        level.getChunkSource().removeRegionTicket(temporary, pos, 2, pos);
                        TicketType<ChunkPos> ticket = TicketType.create("temp",
                            java.util.Comparator.comparingLong(net.minecraft.world.level.ChunkPos::toLong), 80);
                        level.getChunkSource().addRegionTicket(GLOBAL, pos, 2, pos);
                        level.getChunkSource().removeRegionTicket(GLOBAL, pos, 2, pos);
                        level.getChunkSource().addRegionTicket(ticket, pos, 2, pos);
                        return () -> level.getChunkSource().removeRegionTicket(ticket, pos, 2, ${if (wrongKey) "other" else "pos"});
                    }
                }
            """.trimIndent())
            val result = pass(source, api)
            if (wrongKey) {
                assertTrue(result.errors.any { "position as its key" in it }, result.errors.joinToString())
            } else {
                assertTrue(result.errors.isEmpty(), result.errors.joinToString())
                val output = file.readText()
                assertTrue("TicketType ticket = new net.minecraft.server.level.TicketType(80," in output, output)
                assertTrue("var temporary = new net.minecraft.server.level.TicketType(0L," in output, output)
                assertTrue("removeTicketWithRadius(temporary, pos, 2)" in output, output)
                assertTrue("addTicketWithRadius(ticket, pos, 2)" in output && "removeTicketWithRadius(ticket, pos, 2)" in output, output)
                assertTrue("removeTicketWithRadius(GLOBAL, pos, 2)" in output, output)
            }
        }
    }

    @Test fun `dragon fights tickets containers border delegates carvers and structure starts take their 26_1_2 forms`() {
        val (source, api) = fixture()
        val world = put(source, "src/main/java/example/World.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.TicketType;
            import net.minecraft.world.level.ChunkPos;
            import net.minecraft.world.level.border.BorderChangeListener;
            import net.minecraft.world.level.chunk.PalettedContainer;
            import net.minecraft.world.level.dimension.end.EndDragonFight;
            class World {
                private static final TicketType<ChunkPos> PRELOAD = TicketType.create("preload", (a, b) -> Long.compare(a.toLong(), b.toLong()), 100);
                void fight(ServerLevel level, long seed) {
                    level.setDragonFight(new EndDragonFight(level, seed, EndDragonFight.Data.DEFAULT));
                    EndDragonFight fight = level.getDragonFight();
                    fight.tick();
                }
                void load(ServerLevel level, ChunkPos chunkPos, BlockPos portal) {
                    level.getChunkSource().addRegionTicket(PRELOAD, chunkPos, 0, chunkPos);
                    level.getChunkSource().addRegionTicket(TicketType.PORTAL, chunkPos, 3, new BlockPos(1, portal.getY(), 2));
                }
                Object biomes(net.minecraft.core.IdMap<Object> registry, Object plains) {
                    return new PalettedContainer<>(registry, plains, PalettedContainer.Strategy.SECTION_BIOMES);
                }
                void border(net.minecraft.world.level.border.WorldBorder from, net.minecraft.world.level.border.WorldBorder to) {
                    from.addListener(new BorderChangeListener.DelegateBorderChangeListener(to));
                }
            }
        """.trimIndent())
        val generator = put(source, "src/main/java/example/Generator.java", """
            package example;
            import net.minecraft.world.level.levelgen.GenerationStep;
            abstract class Generator extends net.minecraft.world.level.chunk.ChunkGenerator {
                net.minecraft.world.level.chunk.ChunkGenerator delegate;
                @Override
                public void applyCarvers(net.minecraft.server.level.WorldGenRegion region, long seed, net.minecraft.world.level.levelgen.RandomState random,
                                         net.minecraft.world.level.biome.BiomeManager biomes, net.minecraft.world.level.StructureManager structures,
                                         net.minecraft.world.level.chunk.ChunkAccess chunk, GenerationStep.Carving step) {
                    this.delegate.applyCarvers(region, seed, random, biomes, structures, chunk, step);
                }
                @Override
                public void createStructures(net.minecraft.core.RegistryAccess access, net.minecraft.world.level.chunk.ChunkGeneratorStructureState state,
                                             net.minecraft.world.level.StructureManager structures, net.minecraft.world.level.chunk.ChunkAccess chunk,
                                             net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager templates) {
                    super.createStructures(access, state, structures, chunk, templates);
                }
                void biome(net.minecraft.world.level.biome.BiomeGenerationSettings.PlainBuilder builder, net.minecraft.core.Holder<Object> carver) {
                    builder.addCarver(GenerationStep.Carving.AIR, carver);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = world.readText()
        assertTrue(output.contains("private static final TicketType PRELOAD = new net.minecraft.server.level.TicketType(100, " +
            "net.minecraft.server.level.TicketType.FLAG_LOADING | net.minecraft.server.level.TicketType.FLAG_SIMULATION | " +
            "net.minecraft.server.level.TicketType.FLAG_CAN_EXPIRE_IF_UNLOADED);"), output)
        assertTrue(output.contains("$helper.setDragonFight(level, $helper.newDragonFight(level, seed, net.minecraft.core.BlockPos.ZERO));"), output)
        assertTrue(output.contains("EnderDragonFight fight = level.getDragonFight();"), output)
        assertTrue(output.contains("level.getChunkSource().addTicketWithRadius(PRELOAD, chunkPos, 0);"), output)
        assertTrue(output.contains("level.getChunkSource().addTicketWithRadius(TicketType.PORTAL, chunkPos, 3);"), output)
        assertTrue(output.contains("return new PalettedContainer<>(plains, net.minecraft.world.level.chunk.Strategy.createForBiomes(registry));"), output)
        assertTrue(output.contains("from.addListener(new $helper.BorderDelegate(to));"), output)
        val generated = generator.readText()
        assertTrue(generated.contains("net.minecraft.world.level.chunk.ChunkAccess chunk) {") &&
            generated.contains("this.delegate.applyCarvers(region, seed, random, biomes, structures, chunk);"), generated)
        assertTrue(generated.contains("net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager templates, " +
            "net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> level) {") &&
            generated.contains("super.createStructures(access, state, structures, chunk, templates, level);"), generated)
        assertTrue(generated.contains("builder.addCarver(carver);"), generated)
        assertTrue(result.notes.any { it.section == "26.1.2 vanilla chunk tickets" && "TicketType.PORTAL" in it.text }, result.notes.joinToString())
        assertTrue(result.notes.any { it.section == "26.1.2 dragon fights" }, result.notes.joinToString())
    }

    @Test fun `a ServerPlayer teleport with an empty relative set runs the 1_21_1 body`() {
        val (source, api) = fixture()
        val travel = put(source, "src/main/java/example/Travel.java", """
            package example;
            class Travel {
                void go(net.minecraft.server.level.ServerPlayer player, net.minecraft.server.level.ServerLevel level) {
                    player.teleportTo(level, 1.0, 2.0, 3.0, java.util.Set.of(), 0.0F, 0.0F);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(travel.readText().contains("com.modporter.generated.example.v2612.server.LegacyServerPlayers.teleportTo(player, level, 1.0, 2.0, 3.0, java.util.Set.of(), 0.0F, 0.0F);"),
            travel.readText())
    }

    @Test fun `levels with their own data and inexact world internals fail closed`() {
        val cases = mapOf(
            "own data" to ("""
                package example;
                class Data {
                    Object data(net.minecraft.server.MinecraftServer server, net.minecraft.world.level.storage.ServerLevelData other) {
                        return new net.minecraft.world.level.storage.DerivedLevelData(server.getWorldData(), other);
                    }
                    long day(net.minecraft.world.level.Level level) { return level.getDayTime(); }
                }
            """ to "a DerivedLevelData over data other than"),
            "fight data" to ("""
                package example;
                class Fight {
                    Object fight(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.dimension.end.EndDragonFight old) {
                        return new net.minecraft.world.level.dimension.end.EndDragonFight(level, 1L, old.saveData());
                    }
                }
            """ to "only a fight built from EndDragonFight.Data.DEFAULT"),
            "ticket removal" to ("""
                package example;
                class Tickets {
                    static final net.minecraft.server.level.TicketType<Integer> HOLD = net.minecraft.server.level.TicketType.create("hold", Integer::compareTo, 10);
                    void hold(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.ChunkPos pos, int id) {
                        level.getChunkSource().addRegionTicket(HOLD, pos, 1, id);
                        level.getChunkSource().removeRegionTicket(HOLD, pos, 1, id);
                    }
                }
            """ to "a removal names one keyed ticket"),
            "liquid" to ("""
                package example;
                class Liquid {
                    void add(net.minecraft.world.level.biome.BiomeGenerationSettings.PlainBuilder builder, net.minecraft.core.Holder<Object> carver) {
                        builder.addCarver(net.minecraft.world.level.levelgen.GenerationStep.Carving.LIQUID, carver);
                    }
                }
            """ to "only the AIR step"),
            "relative" to ("""
                package example;
                class Relative {
                    void go(net.minecraft.world.entity.Entity entity, net.minecraft.server.level.ServerLevel level) {
                        entity.teleportTo(level, 1.0, 2.0, 3.0, java.util.Set.of(), 0.0F, 0.0F);
                    }
                }
            """ to "only a ServerPlayer receiver with a literal empty relative set")
        )
        for ((name, case) in cases) {
            val (source, api) = fixture(temp.resolve(name.replace(' ', '-')).createDirectories())
            put(source, "src/main/java/example/Case.java", case.first.trimIndent())
            val result = pass(source, api)
            assertTrue(result.errors.any { case.second in it }, "$name: " + result.errors.joinToString())
        }
    }

    @Test fun `tryGenerateStructure inside createStructures lambdas receives the level key and records widening while outside calls fail closed`() {
        val (source, api) = fixture()
        val gen = put(source, "src/main/java/example/StructureGen.java", """
            package example;
            import java.util.List;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.core.SectionPos;
            import net.minecraft.world.level.ChunkPos;
            import net.minecraft.world.level.StructureManager;
            import net.minecraft.world.level.chunk.ChunkAccess;
            import net.minecraft.world.level.chunk.ChunkGenerator;
            import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
            import net.minecraft.world.level.levelgen.RandomState;
            import net.minecraft.world.level.levelgen.structure.StructureSet;
            import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
            abstract class StructureGen extends ChunkGenerator {
                @Override
                public void createStructures(RegistryAccess access, ChunkGeneratorStructureState state, StructureManager structures,
                                             ChunkAccess chunk, StructureTemplateManager templates) {
                    List<StructureSet.StructureSelectionEntry> entries = List.of();
                    entries.forEach(entry -> this.tryGenerateStructure(entry, structures, access, null, templates, 0L, chunk, null, null));
                }
            }
        """.trimIndent())
        val widenings = Neo2612AccessWidenings()
        val result = pass(source, api, widenings)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = gen.readText()
        assertTrue(text.contains("ResourceKey<net.minecraft.world.level.Level> level"), text)
        assertTrue(text.contains("this.tryGenerateStructure(entry, structures, access, null, templates, 0L, chunk, null, null, level)"), text)
        val atLines = widenings.entries(source).map { it.line }
        assertTrue(atLines.any { it.startsWith("public net.minecraft.world.level.chunk.ChunkGenerator tryGenerateStructure(") }, atLines.toString())

        val (badSource, badApi) = fixture(temp.resolve("outside-try").createDirectories())
        put(badSource, "src/main/java/example/Outside.java", """
            package example;
            import net.minecraft.world.level.chunk.ChunkGenerator;
            abstract class Outside extends ChunkGenerator {
                void helper(net.minecraft.world.level.levelgen.structure.StructureSet.StructureSelectionEntry entry,
                            net.minecraft.world.level.StructureManager structures, net.minecraft.core.RegistryAccess access,
                            net.minecraft.world.level.levelgen.RandomState random,
                            net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager templates,
                            net.minecraft.world.level.chunk.ChunkAccess chunk) {
                    this.tryGenerateStructure(entry, structures, access, random, templates, 0L, chunk, null, null);
                }
            }
        """.trimIndent())
        val badResult = pass(badSource, badApi)
        assertTrue(badResult.errors.isNotEmpty(), "Expected outside tryGenerateStructure call to fail closed")
    }

    @Test fun `addRegionTicket POST_TELEPORT with entity getId rewrites to LegacyServerApis while remove fails closed`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/world/entity/Entity.java", """
            package net.minecraft.world.entity;
            public class Entity {
                public int getId() { return 1; }
            }
        """.trimIndent())
        val teleport = put(source, "src/main/java/example/PortalTicket.java", """
            package example;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.TicketType;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.ChunkPos;
            class PortalTicket {
                void mark(ServerLevel level, ChunkPos pos, Entity entity) {
                    level.getChunkSource().addRegionTicket(TicketType.POST_TELEPORT, pos, 1, entity.getId());
                }
            }
        """.trimIndent())
        val ok = pass(source, api)
        assertTrue(ok.errors.isEmpty(), ok.errors.joinToString())
        val out = teleport.readText()
        assertTrue(out.contains("addTicketWithRadius($helper.POST_TELEPORT_TICKET, pos, 1)"), out)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerApis.java").readText().contains("POST_TELEPORT_TICKET"))

        val (badSource, badApi) = fixture(temp.resolve("bad-post-teleport").createDirectories())
        put(badApi, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity { public int getId() { return 1; } }")
        put(badSource, "src/main/java/example/BadPortalTicket.java", """
            package example;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.TicketType;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.ChunkPos;
            class BadPortalTicket {
                void unmark(ServerLevel level, ChunkPos pos, Entity entity) {
                    level.getChunkSource().removeRegionTicket(TicketType.POST_TELEPORT, pos, 1, entity.getId());
                }
            }
        """.trimIndent())
        val bad = pass(badSource, badApi)
        assertTrue(bad.errors.isNotEmpty(), "Expected removeRegionTicket(POST_TELEPORT) to fail closed")
    }
}
