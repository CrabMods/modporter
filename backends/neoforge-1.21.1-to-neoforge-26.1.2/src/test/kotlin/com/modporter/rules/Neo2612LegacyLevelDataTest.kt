package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** Round 14 task 3: a project level data over the overworld's data with a game rule blacklist (the Aether's AetherLevelData shape). */
class Neo2612LegacyLevelDataTest {
    @TempDir lateinit var temp: Path
    private val mixins = Neo2612GeneratedMixins()
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source.trimIndent()) }

    private fun api(): Path {
        val api = temp.resolve("api")
        mapOf(
            "net/minecraft/world/level/GameRules.java" to """
                package net.minecraft.world.level;
                public class GameRules {
                    public static final Key<BooleanValue> RULE_DOFIRETICK = null;
                    public static final Key<BooleanValue> RULE_WEATHER_CYCLE = null;
                    public static final Key<BooleanValue> RULE_DAYLIGHT = null;
                    public static final Key<BooleanValue> RULE_MOBGRIEFING = null;
                    public <T extends Value<T>> T getRule(Key<T> key) { return null; }
                    public boolean getBoolean(Key<BooleanValue> key) { return false; }
                    public static final class Key<T extends Value<T>> {}
                    public abstract static class Value<T extends Value<T>> {}
                    public static class BooleanValue extends Value<BooleanValue> { public boolean get() { return false; } }
                }""",
            "net/minecraft/world/level/storage/LevelData.java" to """
                package net.minecraft.world.level.storage;
                public interface LevelData {
                    long getGameTime();
                    long getDayTime();
                    void setRaining(boolean raining);
                    net.minecraft.world.level.GameRules getGameRules();
                }""",
            "net/minecraft/world/level/storage/WritableLevelData.java" to "package net.minecraft.world.level.storage; public interface WritableLevelData extends LevelData {}",
            "net/minecraft/world/level/storage/ServerLevelData.java" to """
                package net.minecraft.world.level.storage;
                public interface ServerLevelData extends WritableLevelData {
                    void setThundering(boolean thundering);
                    void setRainTime(int time);
                    void setThunderTime(int time);
                    void setClearWeatherTime(int time);
                    void setGameTime(long time);
                    void setDayTime(long time);
                }""",
            "net/minecraft/world/level/storage/WorldData.java" to """
                package net.minecraft.world.level.storage;
                public interface WorldData { ServerLevelData overworldData(); net.minecraft.world.level.GameRules getGameRules(); }""",
            "net/minecraft/world/level/storage/DerivedLevelData.java" to """
                package net.minecraft.world.level.storage;
                public class DerivedLevelData implements ServerLevelData {
                    public DerivedLevelData(WorldData world, ServerLevelData wrapped) {}
                    public long getGameTime() { return 0L; }
                    public long getDayTime() { return 0L; }
                    public void setRaining(boolean raining) {}
                    public net.minecraft.world.level.GameRules getGameRules() { return null; }
                    public void setThundering(boolean thundering) {}
                    public void setRainTime(int time) {}
                    public void setThunderTime(int time) {}
                    public void setClearWeatherTime(int time) {}
                    public void setGameTime(long time) {}
                    public void setDayTime(long time) {}
                }""",
            "net/minecraft/server/MinecraftServer.java" to """
                package net.minecraft.server;
                public class MinecraftServer { public net.minecraft.world.level.storage.WorldData getWorldData() { return null; } }""",
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                public class Level {
                    public long getDayTime() { return 0L; }
                    public net.minecraft.world.level.storage.LevelData getLevelData() { return null; }
                    public GameRules getGameRules() { return null; }
                    public boolean isClientSide() { return false; }
                }""",
            "net/minecraft/server/level/ServerLevel.java" to """
                package net.minecraft.server.level;
                public class ServerLevel extends net.minecraft.world.level.Level { public net.minecraft.server.MinecraftServer getServer() { return null; } }""",
            "com/google/common/collect/ImmutableSet.java" to """
                package com.google.common.collect;
                public abstract class ImmutableSet<E> implements java.util.Set<E> { @SafeVarargs public static <E> ImmutableSet<E> of(E... elements) { return null; } }""",
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; }",
            "org/spongepowered/asm/mixin/Mutable.java" to "package org.spongepowered.asm.mixin; public @interface Mutable {}",
            "org/spongepowered/asm/mixin/gen/Accessor.java" to "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value() default \"\"; }"
        ).forEach { (path, value) -> put(api, path, value) }
        return api
    }

    private fun project(data: String = DATA, rules: String = RULES, hooks: String = HOOKS, name: String = "input"): Path {
        val source = temp.resolve(name).createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        put(source, "src/main/java/example/world/ExampleLevelData.java", data)
        put(source, "src/main/java/example/world/WrappedRules.java", rules)
        put(source, "src/main/java/example/mixin/ServerLevelAccessor.java", """
            package example.mixin;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.storage.ServerLevelData;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Mutable;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(ServerLevel.class)
            public interface ServerLevelAccessor {
                @Accessor("serverLevelData")
                ServerLevelData example${'$'}getServerLevelData();
                @Mutable
                @Accessor("serverLevelData")
                void example${'$'}setServerLevelData(ServerLevelData serverLevelData);
            }""")
        put(source, "src/main/java/example/mixin/LevelAccessor.java", """
            package example.mixin;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.storage.WritableLevelData;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Mutable;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(Level.class)
            public interface LevelAccessor {
                @Accessor("levelData")
                WritableLevelData example${'$'}getLevelData();
                @Mutable
                @Accessor("levelData")
                void example${'$'}setLevelData(WritableLevelData levelData);
            }""")
        put(source, "src/main/java/example/Hooks.java", hooks)
        return source
    }

    private fun pass(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins).apply(source)
    }

    private val helper = "com.modporter.generated.example.v2612.server.LegacyServerApis"

    @Test fun `a project level data with a weather and fire blacklist keeps its weather dispatch and the blacklist through a generated mixin`() {
        val api = api()
        val source = project()
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val hooks = source.resolve("src/main/java/example/Hooks.java").readText()
        assertContains(hooks, "$helper.setRainTime(accessor.example\$getServerLevelData(), 0);")
        assertContains(hooks, "$helper.setThundering(accessor.example\$getServerLevelData(), false);")
        assertContains(hooks, "$helper.levelDataRules(accessor.example\$getServerLevelData()).get(net.minecraft.world.level.gamerules.GameRules.ADVANCE_TIME).booleanValue()")
        val data = source.resolve("src/main/java/example/world/ExampleLevelData.java").readText()
        assertContains(data, "$helper.setClearWeatherTime(this.wrapped, time);")
        assertContains(data, "public void setClearWeatherTime(int time)")
        assertFalse("getGameRules" in data, data)
        assertFalse("WrappedRules" in data, data)
        assertFalse("RULE_" in data, data)
        assertEquals(1, Regex("@Override").findAll(data).count(), data)
        val rules = source.resolve("src/main/java/example/world/WrappedRules.java").readText()
        assertContains(rules, "public class WrappedRules {")
        assertContains(rules, "private WrappedRules()")
        assertFalse("extends" in rules || "getBoolean" in rules, rules)
        val apis = source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerApis.java").readText()
        assertContains(apis, "if (data instanceof example.world.ExampleLevelData legacy) {\n            legacy.setRainTime(value);\n            return;\n        }")
        assertContains(apis, "if (data instanceof example.world.ExampleLevelData) {\n            return;\n        }\n        WeatherData weather = weather(data, \"setRaining\");")
        assertContains(apis, "data.getClass() == DerivedLevelData.class || data instanceof example.world.ExampleLevelData)) {\n            return server.getGameRules();")
        assertContains(apis, "return data != null && (data.getClass() == DerivedLevelData.class || data instanceof example.world.ExampleLevelData);")
        val mixin = mixins.registered(source).single { it.name == "LegacyLevelRulesMixin" }
        assertEquals("net.minecraft.server.level.ServerLevel", mixin.target)
        assertContains(mixin.source, "return data instanceof example.world.ExampleLevelData;")
        assertEquals(2, Regex("return data instanceof example.world.ExampleLevelData;").findAll(mixin.source).count(), mixin.source)
        assertContains(mixin.source, "SPDX-License-Identifier: Apache-2.0")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        for (text in listOf(apis, mixin.source.replace("@PACKAGE@", "example.mixin"), data, rules)) assertTrue(parser.parse(text).isSuccessful, text)
        val notes = result.notes.map { it.text }
        assertTrue(notes.any { "LegacyServerApis.setRainTime" in it && "src/main/java/example/Hooks.java:18" in it }, notes.joinToString("\n"))
        assertTrue(notes.any { "drops getGameRules()" in it && "doFireTick" in it }, notes.joinToString("\n"))
        assertTrue(notes.any { "is no game rule set in 26.1.2" in it }, notes.joinToString("\n"))
        // Opt-in export for the JDK 25 compile probe against the 26.1.2 classpath (delivery gate).
        System.getenv("MODPORTER_LEVELDATA_PROBE")?.let { probe ->
            val out = Path.of(probe)
            fun write(relative: String, text: String) = out.resolve(relative).also { it.parent.createDirectories() }.writeText(text)
            write("com/modporter/generated/example/v2612/server/LegacyServerApis.java", apis)
            write("com/modporter/generated/example/v2612/mixin/LegacyLevelRulesMixin.java", mixin.source.replace("@PACKAGE@", "com.modporter.generated.example.v2612.mixin"))
            write("example/world/WrappedRules.java", rules)
            write("example/world/ExampleLevelData.java", data)
        }
    }

    @Test fun `a project level data with a day time of its own keeps the day time reads closed until they are transported`() {
        val api = api()
        val source = project(data = DATA.replace("    public long getOverworldGameTime() {", """
                @Override
                public long getDayTime() {
                    return this.dayTime;
                }
                @Override
                public void setDayTime(long time) {
                    this.dayTime = time;
                }
                public long getOverworldGameTime() {"""), hooks = HOOKS.replace("return 0L;", "return level.getDayTime();"))
        val result = pass(source, api)
        // Its installs carry no dimension type effects guard, so no legacy clock holds its day time (round 14 design D).
        assertTrue(result.errors.any { "holds a day time of its own" in it && "is installed outside a" in it && "level.getDayTime()" in it }, result.errors.joinToString("\n"))
        // A one-sided day time override fails closed.
        val oneSided = pass(project(data = DATA.replace("    public long getOverworldGameTime() {", """
                @Override
                public long getDayTime() {
                    return this.dayTime;
                }
                public long getOverworldGameTime() {"""), name = "one-sided"), api)
        assertTrue(oneSided.errors.any { "overrides only one of getDayTime() and setDayTime(long)" in it }, oneSided.errors.joinToString("\n"))
    }

    @Test fun `inexact level data and wrapper shapes fail closed`() {
        val api = api()
        val cases = listOf(
            Triple("weather", { project(data = DATA.replace("GameRules.RULE_WEATHER_CYCLE, ", ""), name = "weather") }, "lacks RULE_WEATHER_CYCLE"),
            Triple("key", { project(data = DATA.replace("GameRules.RULE_DOFIRETICK", "GameRules.RULE_MOBGRIEFING"), name = "key") }, "RULE_MOBGRIEFING"),
            Triple("member", { project(rules = RULES.replace("public boolean getBoolean", "public int size() { return 0; }\n    public boolean getBoolean"), name = "member") },
                "must declare only its fields, constructor, getRule and getBoolean"),
            Triple("removed", { project(data = DATA.replace("public long getOverworldGameTime() {", "public boolean isRaining() { return true; }\n    public long getOverworldGameTime() {"),
                name = "removed") }, "it overrides 1.21.1 isRaining"),
            Triple("wrapped", { project(hooks = HOOKS.replace("level.getServer().getWorldData().overworldData()", "other"), name = "wrapped") }, "must pass <server>.getWorldData()"),
            Triple("installed", { project(hooks = HOOKS.replace("accessor.example\$setServerLevelData(data);", "accessor.example\$setServerLevelData(other);"), name = "installed") },
                "accessor setter is given something other than a new proven level data"))
        for ((name, source, expected) in cases) {
            val result = pass(source(), api)
            assertTrue(result.errors.any { expected in it }, "$name: " + result.errors.joinToString("\n"))
        }
    }

    @Test fun `project level data setRaining override cooperates with LegacyWeatherData when base LevelData reads exist`() {
        val api = api()
        put(api, "net/minecraft/world/level/storage/LevelData.java", """
            package net.minecraft.world.level.storage;
            public interface LevelData {
                long getGameTime();
                long getDayTime();
                boolean isRaining();
                boolean isThundering();
                void setRaining(boolean raining);
                net.minecraft.world.level.GameRules getGameRules();
            }""")
        put(api, "net/minecraft/world/level/storage/DerivedLevelData.java", """
            package net.minecraft.world.level.storage;
            public class DerivedLevelData implements ServerLevelData {
                public DerivedLevelData(WorldData world, ServerLevelData wrapped) {}
                public long getGameTime() { return 0L; }
                public long getDayTime() { return 0L; }
                public boolean isRaining() { return false; }
                public boolean isThundering() { return false; }
                public void setRaining(boolean raining) {}
                public net.minecraft.world.level.GameRules getGameRules() { return null; }
                public void setThundering(boolean thundering) {}
                public void setRainTime(int time) {}
                public void setThunderTime(int time) {}
                public void setClearWeatherTime(int time) {}
                public void setGameTime(long time) {}
                public void setDayTime(long time) {}
            }""")
        val source = project(
            data = DATA.replace("@Override\n                public void setClearWeatherTime(int time) {", """
                @Override
                public void setRaining(boolean raining) {
                    this.wrapped.setRaining(raining);
                }
                @Override
                public void setClearWeatherTime(int time) {"""),
            hooks = HOOKS.replace("public static long day(ServerLevel level) {", """
                public static boolean clientRain(net.minecraft.world.level.Level level) {
                    return level.getLevelData().isRaining();
                }
                public static long day(ServerLevel level) {"""),
            name = "weather-cooperate"
        )
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val data = source.resolve("src/main/java/example/world/ExampleLevelData.java").readText()
        assertContains(data, "$helper.setRaining(this.wrapped, raining);")
        val hooks = source.resolve("src/main/java/example/Hooks.java").readText()
        assertContains(hooks, "com.modporter.generated.example.v2612.weather.LegacyWeatherData.isRaining(level.getLevelData())")
        val weather = source.resolve("src/main/java/com/modporter/generated/example/v2612/weather/LegacyWeatherData.java").readText()
        assertContains(weather, "if (data instanceof example.world.ExampleLevelData legacy) {\n            legacy.setRaining(value);\n            return;\n        }")
        assertContains(weather, "data.getClass() == DerivedLevelData.class || data instanceof example.world.ExampleLevelData")
    }

    private companion object {
        val DATA = """
            package example.world;
            import com.google.common.collect.ImmutableSet;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.GameRules;
            import net.minecraft.world.level.storage.DerivedLevelData;
            import net.minecraft.world.level.storage.ServerLevelData;
            import net.minecraft.world.level.storage.WorldData;
            public class ExampleLevelData extends DerivedLevelData {
                private final ServerLevel level;
                private final ServerLevelData wrapped;
                private final WrappedRules gameRules;
                private long dayTime;
                public ExampleLevelData(ServerLevel level, WorldData worldData, ServerLevelData overworldData, long dayTime) {
                    super(worldData, overworldData);
                    this.level = level;
                    this.wrapped = overworldData;
                    this.gameRules = new WrappedRules(worldData.getGameRules(), ImmutableSet.of(GameRules.RULE_WEATHER_CYCLE, GameRules.RULE_DOFIRETICK));
                    this.dayTime = dayTime;
                }
                public long getOverworldGameTime() {
                    return this.wrapped.getGameTime();
                }
                @Override
                public void setClearWeatherTime(int time) {
                    this.wrapped.setClearWeatherTime(time);
                }
                @Override
                public void setRainTime(int time) {
                    this.wrapped.setRainTime(time);
                }
                @Override
                public void setThundering(boolean thundering) {
                    this.wrapped.setThundering(thundering);
                }
                @Override
                public void setThunderTime(int time) {
                    this.wrapped.setThunderTime(time);
                }
                @Override
                public WrappedRules getGameRules() {
                    return this.gameRules;
                }
                @Override
                public long getGameTime() {
                    return this.wrapped.getGameTime();
                }
            }"""

        val RULES = """
            package example.world;
            import net.minecraft.world.level.GameRules;
            import java.util.Set;
            /** Blacklisted rules read false. */
            public class WrappedRules extends GameRules {
                private final GameRules gameRules;
                private final Set<Key<BooleanValue>> blacklist;
                public WrappedRules(GameRules gameRules, Set<GameRules.Key<GameRules.BooleanValue>> keys) {
                    this.gameRules = gameRules;
                    this.blacklist = keys;
                }
                @Override
                public <T extends Value<T>> T getRule(Key<T> key) {
                    return this.gameRules.getRule(key);
                }
                @Override
                public boolean getBoolean(Key<GameRules.BooleanValue> key) {
                    return !this.blacklist.contains(key) && this.getRule(key).get();
                }
            }"""

        val HOOKS = """
            package example;
            import example.mixin.LevelAccessor;
            import example.mixin.ServerLevelAccessor;
            import example.world.ExampleLevelData;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.GameRules;
            import net.minecraft.world.level.storage.ServerLevelData;
            public class Hooks {
                public static void install(ServerLevel level, ServerLevelData other) {
                    ExampleLevelData data = new ExampleLevelData(level, level.getServer().getWorldData(), level.getServer().getWorldData().overworldData(), 0L);
                    ServerLevelAccessor accessor = (ServerLevelAccessor) level;
                    LevelAccessor levelAccessor = (LevelAccessor) level;
                    accessor.example${'$'}setServerLevelData(data);
                    levelAccessor.example${'$'}setLevelData(data);
                }
                public static void sleep(ServerLevel level) {
                    ServerLevelAccessor accessor = (ServerLevelAccessor) level;
                    accessor.example${'$'}getServerLevelData().setRainTime(0);
                    accessor.example${'$'}getServerLevelData().setThundering(false);
                }
                public static boolean daylight(ServerLevel level) {
                    ServerLevelAccessor accessor = (ServerLevelAccessor) level;
                    return accessor.example${'$'}getServerLevelData().getGameRules().getBoolean(GameRules.RULE_DAYLIGHT);
                }
                public static long day(ServerLevel level) {
                    return 0L;
                }
            }"""
    }
}
