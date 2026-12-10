package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** The temporary regeneration level shape (seed swap, inert progress listener, level-held random sequences). */
class Neo2612ServerInternalsTest {
    @TempDir lateinit var temp: Path
    private val holder = "com.modporter.generated.example.v2612.level.LegacyLevelRandomSequences"
    private fun generated(source: Path, name: String) = source.resolve("src/main/java/com/modporter/generated/example/v2612/$name.java")
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }
    private fun fixture(): Pair<Path, Path> {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "net/minecraft/server/MinecraftServer.java" to "package net.minecraft.server; public class MinecraftServer { public net.minecraft.world.level.storage.WorldData getWorldData() { return null; } public net.minecraft.server.level.ServerLevel overworld() { return null; } }",
            "net/minecraft/server/level/progress/LoggerChunkProgressListener.java" to "package net.minecraft.server.level.progress; public class LoggerChunkProgressListener implements ChunkProgressListener { public static LoggerChunkProgressListener create(int radius) { return null; } public void start() {} public void stop() {} }",
            "net/minecraft/world/level/storage/WorldData.java" to "package net.minecraft.world.level.storage; public interface WorldData { net.minecraft.world.level.levelgen.WorldOptions worldGenOptions(); ServerLevelData overworldData(); }",
            "net/minecraft/world/level/storage/ServerLevelData.java" to "package net.minecraft.world.level.storage; public interface ServerLevelData {}",
            "net/minecraft/world/level/storage/PrimaryLevelData.java" to "package net.minecraft.world.level.storage; public class PrimaryLevelData implements WorldData, ServerLevelData { public net.minecraft.world.level.levelgen.WorldOptions worldOptions; public net.minecraft.world.level.levelgen.WorldOptions worldGenOptions() { return worldOptions; } public ServerLevelData overworldData() { return this; } }",
            "net/minecraft/world/level/levelgen/WorldOptions.java" to "package net.minecraft.world.level.levelgen; public class WorldOptions { public long seed() { return 0; } public WorldOptions withSeed(java.util.OptionalLong seed) { return this; } }",
            "net/minecraft/world/level/dimension/LevelStem.java" to "package net.minecraft.world.level.dimension; public class LevelStem { public LevelStem(Object type, Object generator) {} }",
            "net/minecraft/world/RandomSequences.java" to "package net.minecraft.world; public class RandomSequences { public RandomSequences(long seed) {} public net.minecraft.util.RandomSource get(net.minecraft.resources.ResourceLocation key) { return null; } }",
            "net/minecraft/util/RandomSource.java" to "package net.minecraft.util; public interface RandomSource {}",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public final class ResourceLocation {}",
            "net/minecraft/server/level/progress/ChunkProgressListener.java" to "package net.minecraft.server.level.progress; public interface ChunkProgressListener { void start(); void stop(); }",
            "net/minecraft/server/level/ServerLevel.java" to """
                package net.minecraft.server.level;
                public class ServerLevel implements AutoCloseable {
                    public ServerLevel(net.minecraft.server.MinecraftServer server, Object executor, Object storage, net.minecraft.world.level.storage.ServerLevelData data,
                        Object dimension, net.minecraft.world.level.dimension.LevelStem stem, net.minecraft.server.level.progress.ChunkProgressListener progress,
                        boolean debug, long seed, java.util.List<Object> spawners, boolean tick, net.minecraft.world.RandomSequences sequences) {}
                    public net.minecraft.server.MinecraftServer getServer() { return null; }
                    public net.minecraft.world.RandomSequences getRandomSequences() { return null; }
                    public net.minecraft.util.RandomSource getRandomSequence(net.minecraft.resources.ResourceLocation key) { return null; }
                    public long getSeed() { return 0; }
                    public void close() {}
                }
            """.trimIndent()
        ).forEach { (path, value) -> put(api, path, value) }
        put(source, "src/main/java/example/GenListener.java", """
            package example;
            import net.minecraft.server.level.progress.ChunkProgressListener;
            class GenListener implements ChunkProgressListener {
                @Override
                public void start() {
                }

                @Override
                public void stop() {
                }
            }
        """.trimIndent())
        return source to api
    }
    private fun pass(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }
    private val regen = """
        package example;
        import java.util.OptionalLong;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.level.dimension.LevelStem;
        import net.minecraft.world.level.levelgen.WorldOptions;
        import net.minecraft.world.level.storage.PrimaryLevelData;
        class Regen {
            ServerLevel world() { return null; }
            void regen(OptionalLong requested) {
                ServerLevel originalWorld = world();
                PrimaryLevelData levelProperties = (PrimaryLevelData) originalWorld.getServer().getWorldData().overworldData();
                WorldOptions originalOpts = levelProperties.worldGenOptions();
                long seed = requested.orElse(originalWorld.getSeed());
                WorldOptions newOpts = requested.isPresent() ? originalOpts.withSeed(OptionalLong.of(seed)) : originalOpts;
                levelProperties.worldOptions = newOpts;
                Object key = null;
                try (ServerLevel level = new ServerLevel(originalWorld.getServer(), null, null, null, key, new LevelStem(null, null), new GenListener(), false, seed, java.util.List.of(), false, originalWorld.getRandomSequences())) {
                    level.getSeed();
                } finally {
                    levelProperties.worldOptions = originalOpts;
                }
            }
        }
    """.trimIndent()

    @Test fun `a temporary level's seed swap becomes its seed override and its shared sequences go through the holder`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Regen.java", regen)
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("WorldOptions originalOpts = originalWorld.getServer().getWorldGenSettings().options();"), output)
        assertFalse(output.contains("worldOptions ="), output)
        assertTrue(output.contains("new LevelStem(null, null, java.util.OptionalLong.of(newOpts.seed()))"), output)
        assertTrue(output.contains("try (ServerLevel level = $holder.construct(() -> new ServerLevel(originalWorld.getServer(), null, null, null, key, " +
            "new LevelStem(null, null, java.util.OptionalLong.of(newOpts.seed())), false, seed, java.util.List.of(), $holder.share(false, originalWorld)))) {"), output)
        val holderSource = generated(source, "level/LegacyLevelRandomSequences").readText()
        assertTrue(holderSource.contains("package com.modporter.generated.example.v2612.level;"), holderSource)
        for (mixin in listOf("LegacyLevelRandomSequencesMixin", "LegacyLootRandomSequenceMixin", "LegacyRandomCommandMixin")) {
            val text = generated(source, "mixin/$mixin").readText()
            assertTrue(text.contains("package com.modporter.generated.example.v2612.mixin;") && text.contains("$holder.") && !text.contains("@HOLDER@"), text)
        }
        val listener = source.resolve("src/main/java/example/GenListener.java").readText()
        assertFalse(listener.contains("ChunkProgressListener"), listener)
        assertFalse(listener.contains("@Override"), listener)
        assertTrue(listener.contains("public void start()"), listener)
    }

    @Test fun `comments between the construction arguments survive the holder rewrite`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Regen.java", regen.replace(
            "false, seed, java.util.List.of(), false, originalWorld.getRandomSequences())",
            "false, seed, // No spawners are needed for this world.\n            java.util.List.of(), // This controls ticking, we don't need it so set it to false.\n            false, originalWorld.getRandomSequences())"))
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("// No spawners are needed for this world."), output)
        assertTrue(output.contains("// This controls ticking, we don't need it so set it to false."), output)
        assertTrue(output.contains("$holder.share(false, originalWorld)"), output)
    }

    @Test fun `an inline vanilla logger and a private stateless listener field are dropped, also for anonymous subclasses`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Scratch.java", """
            package example;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.progress.ChunkProgressListener;
            import net.minecraft.server.level.progress.LoggerChunkProgressListener;
            import net.minecraft.world.level.dimension.LevelStem;
            class Scratch {
                private static final ChunkProgressListener NOOP = new ChunkProgressListener() {
                    @Override
                    public void start() {
                    }

                    @Override
                    public void stop() {
                    }
                };

                void make(MinecraftServer server) {
                    ServerLevel a = new ServerLevel(server, null, null, null, null, new LevelStem(null, null), NOOP, false, 0L, java.util.List.of(), false, server.overworld().getRandomSequences()) {
                        @Override
                        public long getSeed() { return 1L; }
                    };
                    ServerLevel b = new ServerLevel(server, null, null, null, null, new LevelStem(null, null), LoggerChunkProgressListener.create(0), false, 0L, java.util.List.of(), false, server.overworld().getRandomSequences());
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertFalse(output.contains("NOOP"), output)
        assertFalse(output.contains("ChunkProgressListener"), output)
        assertEquals(2, Regex("""${Regex.escape(holder)}\.construct\(\(\) -> new ServerLevel\(server, null, null, null, null, new LevelStem\(null, null\), false, 0L, """ +
            """java\.util\.List\.of\(\), ${Regex.escape(holder)}\.share\(false, server\.overworld\(\)\)\)""").findAll(output).count(), output)
        assertTrue(output.contains("public long getSeed() { return 1L; }"), output)
        assertTrue(output.contains("        });"), output)
    }

    @Test fun `a level given its own fresh random sequences owns them through the holder`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Fresh.java", """
            package example;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.dimension.LevelStem;
            class Fresh {
                void make(MinecraftServer server) {
                    ServerLevel level = new ServerLevel(server, null, null, null, null, new LevelStem(null, null), new GenListener(), false, 0L, java.util.List.of(), false, null);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("ServerLevel level = $holder.construct(() -> new ServerLevel(server, null, null, null, null, new LevelStem(null, null), false, 0L, " +
            "java.util.List.of(), $holder.own(false)));"), output)
        assertTrue(generated(source, "mixin/LegacyLevelRandomSequencesMixin").exists())
        // An owning level whose 26.1.2 file is absent reads its 1.21.1 data/random_sequences.dat as SavedDataStorage reads a file.
        val holderSource = generated(source, "level/LegacyLevelRandomSequences").readText()
        val accessor = "com.modporter.generated.example.v2612.mixin.LegacySavedDataStorageAccessor"
        for (line in listOf("LEVELS.put(level, new Sequences(ownSequences(level), seed));",
            "RandomSequences current = storage.get(RandomSequences.TYPE);",
            "Path folder = (($accessor) (Object) storage).modporter${'$'}dataFolder();",
            "Path file = RandomSequences.TYPE.id().withSuffix(\".dat\").resolveAgainst(folder);",
            "Path legacy = folder.resolve(\"random_sequences.dat\");",
            "if (!Files.exists(file) && Files.exists(legacy)) {",
            "int version = NbtUtils.getDataVersion(tag, 1343);",
            "tag = RandomSequences.TYPE.dataFixType().update(level.getServer().getFixerUpper(), tag, version,",
            "storage.set(RandomSequences.TYPE, migrated);", "migrated.setDirty(false);",
            "return storage.computeIfAbsent(RandomSequences.TYPE);")) assertTrue(holderSource.contains(line), line + "\n" + holderSource)
        // The 1.21.1 file stays where it is.
        assertFalse(Regex("""Files\.(delete|move)|\.delete\(|tryCleanupTempFiles""").containsMatchIn(holderSource), holderSource)
        assertFalse(holderSource.contains("@ACCESSOR@"), holderSource)
        val accessorSource = generated(source, "mixin/LegacySavedDataStorageAccessor").readText()
        assertTrue(accessorSource.contains("@Mixin(SavedDataStorage.class)") && accessorSource.contains("@Accessor(\"dataFolder\")"), accessorSource)
    }

    @Test fun `a level owning its sequences while the world seed is swapped seeds them with its seed override`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Regen.java", regen.replace("originalWorld.getRandomSequences()", "null"))
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("new LevelStem(null, null, java.util.OptionalLong.of(newOpts.seed())), false, seed, java.util.List.of(), $holder.ownWithSeedOverride(false))))"), output)
    }

    @Test fun `project reads of level-held sequences go through the holder when the project builds levels`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Loot.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.dimension.LevelStem;
            class Loot {
                ServerLevel make(MinecraftServer server) {
                    return new ServerLevel(server, null, null, null, null, new LevelStem(null, null), new GenListener(), false, 0L, java.util.List.of(), false, null);
                }
                Object roll(ServerLevel level, ResourceLocation key) { return level.getRandomSequence(key); }
                Object all(ServerLevel level) { return level.getRandomSequences(); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("Object roll(ServerLevel level, ResourceLocation key) { return $holder.random(level, key); }") ||
            output.contains("return $holder.random(level, key);"), output)
        assertTrue(output.contains("return $holder.sequences(level);"), output)
    }

    @Test fun `project reads of level-held sequences read the server's when the project builds no level`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Loot.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.level.ServerLevel;
            class Loot {
                Object roll(ServerLevel level, ResourceLocation key) { return level.getRandomSequence(key); }
                Object all(ServerLevel level) { return level.getRandomSequences(); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("return level.getServer().getRandomSequence(key);"), output)
        assertTrue(output.contains("return level.getServer().getRandomSequences();"), output)
        assertFalse(generated(source, "level/LegacyLevelRandomSequences").exists())
        assertFalse(generated(source, "mixin/LegacyRandomCommandMixin").exists())
    }

    @Test fun `random sequence calls that read the removed stored world seed fail closed`() {
        for (body in listOf("return level.getRandomSequences().get(key);", "return new net.minecraft.world.RandomSequences(1L);")) {
            val (source, api) = fixture()
            val file = put(source, "src/main/java/example/Loot.java", """
                package example;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.server.level.ServerLevel;
                class Loot {
                    Object roll(ServerLevel level, ResourceLocation key) { $body }
                }
            """.trimIndent())
            val before = file.readText()
            val result = pass(source, api)
            assertTrue(result.errors.any { "stored world seed" in it || "no longer stores a world seed" in it }, result.errors.joinToString())
            assertEquals(before, file.readText())
            temp.resolve("input").toFile().deleteRecursively()
            temp.resolve("api").toFile().deleteRecursively()
        }
    }

    @Test fun `construction arguments a supplier lambda cannot evaluate unchanged fail closed`() {
        val cases = mapOf(
            "long seed = 0L; seed += 1; new ServerLevel(server, null, null, null, null, new LevelStem(null, null), new GenListener(), false, seed, java.util.List.of(), false, null);" to "`seed` is assigned",
            "try { new ServerLevel(server, null, open(), null, null, new LevelStem(null, null), new GenListener(), false, 0L, java.util.List.of(), false, null); } catch (java.io.IOException e) {}" to "declares a checked exception")
        for ((statements, reason) in cases) {
            val (source, api) = fixture()
            val file = put(source, "src/main/java/example/Fresh.java", """
                package example;
                import net.minecraft.server.MinecraftServer;
                import net.minecraft.server.level.ServerLevel;
                import net.minecraft.world.level.dimension.LevelStem;
                class Fresh {
                    Object open() throws java.io.IOException { return null; }
                    void make(MinecraftServer server) { $statements }
                }
            """.trimIndent())
            val before = file.readText()
            val result = pass(source, api)
            assertTrue(result.errors.any { reason in it }, result.errors.joinToString())
            assertEquals(before, file.readText())
            temp.resolve("input").toFile().deleteRecursively()
            temp.resolve("api").toFile().deleteRecursively()
        }
    }

    @Test fun `options swapped to something other than a seed fail closed and change nothing`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Regen.java",
            regen.replace("requested.isPresent() ? originalOpts.withSeed(OptionalLong.of(seed)) : originalOpts", "requested.isPresent() ? null : originalOpts"))
        val before = file.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "provable temporary-level seed swap" in it }, result.errors.joinToString())
        assertEquals(before, file.readText())
    }
}
