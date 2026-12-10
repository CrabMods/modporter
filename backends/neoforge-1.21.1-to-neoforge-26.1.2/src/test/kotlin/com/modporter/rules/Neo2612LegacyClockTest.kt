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
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** Round 14 design D + 5b: a project level data with a day time of its own becomes a dedicated legacy clock (the Aether's time shape). */
class Neo2612LegacyClockTest {
    @TempDir lateinit var temp: Path
    private val mixins = Neo2612GeneratedMixins()
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source.trimIndent()) }

    private fun api(): Path {
        val api = temp.resolve("api")
        mapOf(
            "net/minecraft/resources/ResourceLocation.java" to """
                package net.minecraft.resources;
                public final class ResourceLocation {
                    public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return null; }
                    public static ResourceLocation parse(String id) { return null; }
                }""",
            "net/minecraft/resources/ResourceKey.java" to """
                package net.minecraft.resources;
                public final class ResourceKey<T> {
                    public static <T> ResourceKey<T> create(ResourceKey<? extends Object> registry, ResourceLocation id) { return null; }
                    public ResourceLocation location() { return null; }
                }""",
            "net/minecraft/core/registries/Registries.java" to """
                package net.minecraft.core.registries;
                public final class Registries { public static final net.minecraft.resources.ResourceKey<Object> DIMENSION_TYPE = null; }""",
            "net/minecraft/util/Mth.java" to "package net.minecraft.util; public final class Mth { public static double frac(double value) { return 0; } }",
            "net/minecraft/world/level/dimension/DimensionType.java" to """
                package net.minecraft.world.level.dimension;
                public final class DimensionType {
                    public net.minecraft.resources.ResourceLocation effectsLocation() { return null; }
                    public float timeOfDay(long dayTime) { return 0F; }
                    public int moonPhase(long dayTime) { return 0; }
                }""",
            "net/minecraft/world/level/GameRules.java" to """
                package net.minecraft.world.level;
                public class GameRules {
                    public static final Key<BooleanValue> RULE_DOFIRETICK = null;
                    public static final Key<BooleanValue> RULE_WEATHER_CYCLE = null;
                    public static final Key<BooleanValue> RULE_DAYLIGHT = null;
                    public <T extends Value<T>> T getRule(Key<T> key) { return null; }
                    public boolean getBoolean(Key<BooleanValue> key) { return false; }
                    public static final class Key<T extends Value<T>> {}
                    public abstract static class Value<T extends Value<T>> {}
                    public static class BooleanValue extends Value<BooleanValue> { public boolean get() { return false; } }
                }""",
            "net/minecraft/world/level/storage/LevelData.java" to """
                package net.minecraft.world.level.storage;
                public interface LevelData { long getGameTime(); long getDayTime(); void setRaining(boolean raining); net.minecraft.world.level.GameRules getGameRules(); }""",
            "net/minecraft/world/level/storage/WritableLevelData.java" to "package net.minecraft.world.level.storage; public interface WritableLevelData extends LevelData {}",
            "net/minecraft/world/level/storage/ServerLevelData.java" to """
                package net.minecraft.world.level.storage;
                public interface ServerLevelData extends WritableLevelData {
                    void setThundering(boolean thundering); void setRainTime(int time); void setThunderTime(int time); void setClearWeatherTime(int time);
                    void setGameTime(long time); void setDayTime(long time);
                }""",
            "net/minecraft/world/level/storage/WorldData.java" to """
                package net.minecraft.world.level.storage;
                public interface WorldData { ServerLevelData overworldData(); net.minecraft.world.level.GameRules getGameRules(); }""",
            "net/minecraft/world/level/storage/DerivedLevelData.java" to """
                package net.minecraft.world.level.storage;
                public class DerivedLevelData implements ServerLevelData {
                    public DerivedLevelData(WorldData world, ServerLevelData wrapped) {}
                    public long getGameTime() { return 0L; } public long getDayTime() { return 0L; } public void setRaining(boolean raining) {}
                    public net.minecraft.world.level.GameRules getGameRules() { return null; } public void setThundering(boolean thundering) {}
                    public void setRainTime(int time) {} public void setThunderTime(int time) {} public void setClearWeatherTime(int time) {}
                    public void setGameTime(long time) {} public void setDayTime(long time) {}
                }""",
            "net/minecraft/server/MinecraftServer.java" to """
                package net.minecraft.server;
                public class MinecraftServer {
                    public net.minecraft.world.level.storage.WorldData getWorldData() { return null; }
                    public net.minecraft.server.players.PlayerList getPlayerList() { return null; }
                }""",
            "net/minecraft/server/players/PlayerList.java" to """
                package net.minecraft.server.players;
                public class PlayerList { public void broadcastAll(Object packet, net.minecraft.resources.ResourceKey<?> dimension) {} }""",
            "net/minecraft/network/protocol/game/ClientboundSetTimePacket.java" to """
                package net.minecraft.network.protocol.game;
                public class ClientboundSetTimePacket { public ClientboundSetTimePacket(long gameTime, long dayTime, boolean tick) {} }""",
            "net/minecraft/world/level/LevelReader.java" to """
                package net.minecraft.world.level;
                public interface LevelReader { net.minecraft.world.level.dimension.DimensionType dimensionType(); }""",
            "net/minecraft/world/level/LevelTimeAccess.java" to "package net.minecraft.world.level; public interface LevelTimeAccess extends LevelReader { long dayTime(); default int getMoonPhase() { return dimensionType().moonPhase(dayTime()); } }",
            "net/minecraft/world/level/LevelAccessor.java" to "package net.minecraft.world.level; public interface LevelAccessor extends LevelTimeAccess { net.minecraft.world.level.storage.LevelData getLevelData(); default long dayTime() { return getLevelData().getDayTime(); } }",
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                public abstract class Level implements LevelAccessor {
                    public net.minecraft.world.level.dimension.DimensionType dimensionType() { return null; }
                    public long getDayTime() { return 0L; }
                    public long getGameTime() { return 0L; }
                    public net.minecraft.world.level.storage.LevelData getLevelData() { return null; }
                    public GameRules getGameRules() { return null; }
                    public boolean isClientSide() { return false; }
                    public net.minecraft.resources.ResourceKey<Level> dimension() { return null; }
                }""",
            "net/minecraft/server/level/ServerLevel.java" to """
                package net.minecraft.server.level;
                public class ServerLevel extends net.minecraft.world.level.Level {
                    public net.minecraft.server.MinecraftServer getServer() { return null; }
                    public void setDayTime(long time) {}
                }""",
            "net/minecraft/client/multiplayer/ClientLevel.java" to """
                package net.minecraft.client.multiplayer;
                public class ClientLevel extends net.minecraft.world.level.Level { public void setDayTime(long time) {} }""",
            "net/neoforged/bus/api/Event.java" to "package net.neoforged.bus.api; public abstract class Event {}",
            "net/neoforged/neoforge/event/level/SleepFinishedTimeEvent.java" to """
                package net.neoforged.neoforge.event.level;
                public class SleepFinishedTimeEvent extends net.neoforged.bus.api.Event {
                    public net.minecraft.world.level.LevelAccessor getLevel() { return null; }
                    public long getNewTime() { return 0L; }
                    public boolean setTimeAddition(long time) { return false; }
                }""",
            "com/google/common/collect/ImmutableSet.java" to """
                package com.google.common.collect;
                public abstract class ImmutableSet<E> implements java.util.Set<E> { @SafeVarargs public static <E> ImmutableSet<E> of(E... elements) { return null; } }""",
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; }",
            "org/spongepowered/asm/mixin/Mutable.java" to "package org.spongepowered.asm.mixin; public @interface Mutable {}",
            "org/spongepowered/asm/mixin/gen/Accessor.java" to "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value() default \"\"; }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to """
                package org.spongepowered.asm.mixin.injection;
                public @interface Inject { String[] method(); At[] at(); boolean cancellable() default false; }""",
            "org/spongepowered/asm/mixin/injection/ModifyVariable.java" to """
                package org.spongepowered.asm.mixin.injection;
                public @interface ModifyVariable { String[] method(); At at(); int index() default -1; }""",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java" to """
                package org.spongepowered.asm.mixin.injection.callback;
                public class CallbackInfoReturnable<R> { public void setReturnValue(R value) {} }"""
        ).forEach { (path, value) -> put(api, path, value) }
        return api
    }

    private fun project(time: String = TIME, hooks: String = HOOKS, name: String = "input"): Path {
        val source = temp.resolve(name).createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        put(source, "src/main/resources/data/example/dimension_type/sky.json", """{"effects": "example:sky", "has_skylight": true}""")
        put(source, "src/main/java/example/world/SkyLevelData.java", DATA)
        put(source, "src/main/java/example/world/WrappedRules.java", RULES)
        put(source, "src/main/java/example/world/SkyTime.java", time)
        put(source, "src/main/java/example/world/SkyDimensions.java", """
            package example.world;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.level.dimension.DimensionType;
            public class SkyDimensions {
                public static final ResourceKey<DimensionType> SKY_TYPE = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("example", "sky"));
            }""")
        put(source, "src/main/java/example/mixin/DimensionTypeMixin.java", """
            package example.mixin;
            import example.world.SkyDimensions;
            import example.world.SkyTime;
            import net.minecraft.util.Mth;
            import net.minecraft.world.level.dimension.DimensionType;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.ModifyVariable;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            @Mixin(DimensionType.class)
            public class DimensionTypeMixin {
                @ModifyVariable(at = @At(value = "STORE"), method = "timeOfDay(J)F", index = 3)
                private double modifyTimeOfDay(double d0, long dayTime) {
                    DimensionType dimensionType = (DimensionType) (Object) this;
                    if (dimensionType.effectsLocation().equals(SkyDimensions.SKY_TYPE.location())) {
                        return Mth.frac(dayTime / (double) SkyTime.getTicksPerDay() - 0.25);
                    } else {
                        return d0;
                    }
                }
                @Inject(at = @At("HEAD"), method = "moonPhase(J)I", cancellable = true)
                private void moonPhase(long dayTime, CallbackInfoReturnable<Integer> cir) {
                    DimensionType dimensionType = (DimensionType) (Object) this;
                    if (dimensionType.effectsLocation().equals(SkyDimensions.SKY_TYPE.location())) {
                        cir.setReturnValue((int) (dayTime / (long) SkyTime.getTicksPerDay() % 8L + 8L) % 8);
                    }
                }
            }""")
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
    private val client = "com.modporter.generated.example.v2612.client.LegacyClientClocks"

    @Test fun `moon queries reuse the proved variable legacy period and retain signed boundaries`() {
        val api = api()
        val source = project(name = "moon-clock")
        val queries = MoonPhaseExecution.queries("example", "MoonQueries")
        val file = put(source, "src/main/java/example/MoonQueries.java", queries)
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val apis = source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerApis.java").readText()
        val clocks = source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyClocks.java").readText()
        assertContains(apis, "int multiplier = com.modporter.generated.example.v2612.server.LegacyClocks.multiplier(\"example:modporter_legacy/sky\");")
        assertContains(apis, "time / (long)(24000 * multiplier)")
        MoonPhaseExecution.verify(temp.resolve("moon-clock-execution"), queries, file.readText(), "example.MoonQueries", apis, clocks)
    }

    @Test fun `a level data day time becomes a legacy clock with its timelines, transports and mixins`() {
        val api = api()
        val source = project()
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val hooks = source.resolve("src/main/java/example/Hooks.java").readText()
        assertContains(hooks, "$helper.effectsIs(serverLevel, \"example:sky\")")
        assertContains(hooks, "$helper.effectsIs(level, \"example:sky\")")
        assertContains(hooks, "$helper.setDayTime(serverLevel, $helper.getDayTime(level) + 1L);")
        assertContains(hooks, "$helper.sleepTimeAddition(event, $helper.sleepNewTime(event) + 24000L)")
        assertContains(hooks, "level.getServer().getPlayerList().broadcastAll($helper.timePacket(level), level.dimension());")
        assertContains(hooks, "$client.setDayTime(clientLevel, $helper.getDayTime(clientLevel) - 1)")
        assertContains(hooks, "$client.daylight(clientLevel)")
        val data = source.resolve("src/main/java/example/world/SkyLevelData.java").readText()
        assertContains(data, "return $helper.dataDayTime(this.wrapped);")
        assertContains(data, "$helper.dataSetDayTime(this.wrapped, time);")
        assertFalse("@Override" in data, data)
        val mixin = source.resolve("src/main/java/example/mixin/DimensionTypeMixin.java").readText()
        assertFalse("timeOfDay" in mixin || "moonPhase" in mixin, mixin)
        val clocks = source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyClocks.java").readText()
        assertContains(clocks, "Set.of(\"example:modporter_legacy/sky\")")
        assertContains(clocks, "Map.entry(\"example:modporter_legacy/sky/day_x3\", new Gate(\"example:modporter_legacy/sky\", 3, false))")
        assertContains(clocks, "Map.entry(\"example:modporter_legacy/sky/moon_x1\", new Gate(\"example:modporter_legacy/sky\", 1, true))")
        assertContains(clocks, "int value = example.world.SkyTime.getTicksPerDayMultiplier();")
        assertContains(clocks, "if (value == 1 || value == 3) {")
        assertContains(clocks, "if (data instanceof example.world.SkyLevelData legacy) {\n            return legacy.getDayTime();")
        val apis = source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerApis.java").readText()
        assertContains(apis, "if (com.modporter.generated.example.v2612.server.LegacyClocks.legacy(level)) {\n            return level.getDefaultClockTime();")
        assertContains(apis, "java.util.Map.entry(\"example:sky\", \"example:sky\")")
        assertContains(apis, "if (\"example:sky\".equals(effects)) {")
        val clientClocks = source.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyClientClocks.java").readText()
        assertContains(clientClocks, "Set.of(\"example:modporter_legacy/sky\")")
        val day = Json.parseToJsonElement(source.resolve("src/main/resources/data/example/timeline/modporter_legacy/sky/day_x3.json").readText()).jsonObject
        assertEquals("example:modporter_legacy/sky", day.getValue("clock").jsonPrimitive.content)
        assertEquals(72000, day.getValue("period_ticks").jsonPrimitive.int)
        assertEquals(133 * 3, day.getValue("tracks").jsonObject.getValue("minecraft:visual/sky_color").jsonObject.getValue("keyframes").jsonArray[0].jsonObject.getValue("ticks").jsonPrimitive.int)
        assertNull(day["time_markers"])
        val moon = Json.parseToJsonElement(source.resolve("src/main/resources/data/example/timeline/modporter_legacy/sky/moon_x3.json").readText()).jsonObject
        assertEquals(576000, moon.getValue("period_ticks").jsonPrimitive.int)
        val early = Json.parseToJsonElement(source.resolve("src/main/resources/data/example/timeline/modporter_legacy/sky/early_game.json").readText()).jsonObject
        assertNull(early["period_ticks"])
        assertEquals(1000, early.getValue("time_markers").jsonObject.getValue("minecraft:day").jsonObject.getValue("ticks").jsonPrimitive.int)
        assertEquals(24000, Json.parseToJsonElement(source.resolve("src/main/resources/data/example/timeline/modporter_legacy/sky/villager_schedule.json").readText())
            .jsonObject.getValue("period_ticks").jsonPrimitive.int)
        assertEquals(JsonObject(emptyMap()), Json.parseToJsonElement(source.resolve("src/main/resources/data/example/world_clock/modporter_legacy/sky.json").readText()))
        val registered = mixins.registered(source).filter { it.family == "legacy day time clock" }
        assertEquals(12, registered.size, registered.joinToString { it.name })
        assertEquals(4, registered.count { it.side == Neo2612GeneratedMixins.Side.CLIENT })
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val sources = listOf(clocks, apis, clientClocks, hooks, data) + registered.map { it.source.replace("@PACKAGE@", "example.mixin") }
        for (text in sources) {
            assertTrue(parser.parse(text).isSuccessful, text)
            assertFalse(Regex("@[A-Z_]+@").containsMatchIn(text), text)
        }
        assertTrue((listOf(clocks, clientClocks) + registered.map { it.source }).all { "SPDX-License-Identifier: Apache-2.0" in it })
        val notes = result.notes.map { it.text }
        assertTrue(notes.any { "LegacyServerApis.effectsIs" in it }, notes.joinToString("\n"))
        assertTrue(notes.any { "is removed: 26.1.2 DimensionType has no timeOfDay" in it }, notes.joinToString("\n"))
        System.getenv("MODPORTER_CLOCK_PROBE")?.let { probe ->
            val out = Path.of(probe)
            fun write(relative: String, text: String) = out.resolve(relative).also { it.parent.createDirectories() }.writeText(text)
            write("com/modporter/generated/example/v2612/server/LegacyClocks.java", clocks)
            write("com/modporter/generated/example/v2612/server/LegacyServerApis.java", apis)
            write("com/modporter/generated/example/v2612/client/LegacyClientClocks.java", clientClocks)
            for (each in registered) write("com/modporter/generated/example/v2612/mixin/${each.name}.java", each.source.replace("@PACKAGE@", "com.modporter.generated.example.v2612.mixin"))
            // The transported project classes the generated code names.
            for (name in listOf("SkyLevelData", "SkyTime", "WrappedRules")) write("example/world/$name.java", source.resolve("src/main/java/example/world/$name.java").readText())
        }
    }

    @Test fun `unproven day length multipliers and unguarded installs fail closed`() {
        val api = api()
        val cases = listOf(
            Triple("multiplier", { project(time = TIME.replace("return ticksPerDayMultiplier;", "return ticksPerDayMultiplier * 2;"), name = "multiplier") },
                "must return a static field"),
            Triple("guard", { project(hooks = HOOKS.replace(" && serverLevel.dimensionType().effectsLocation().equals(SkyDimensions.SKY_TYPE.location())", ""), name = "guard") },
                "is installed outside a"))
        for ((name, source, expected) in cases) {
            val result = pass(source(), api)
            assertTrue(result.errors.any { expected in it }, "$name: " + result.errors.joinToString("\n"))
        }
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
            public class SkyLevelData extends DerivedLevelData {
                private final ServerLevel level;
                private final ServerLevelData wrapped;
                private final WrappedRules gameRules;
                private long dayTime;
                public SkyLevelData(ServerLevel level, WorldData worldData, ServerLevelData overworldData, long dayTime) {
                    super(worldData, overworldData);
                    this.level = level;
                    this.wrapped = overworldData;
                    this.gameRules = new WrappedRules(worldData.getGameRules(), ImmutableSet.of(GameRules.RULE_WEATHER_CYCLE, GameRules.RULE_DOFIRETICK));
                    this.dayTime = dayTime;
                }
                @Override
                public long getDayTime() {
                    if (SkyTime.synced(this.level)) {
                        return this.wrapped.getDayTime();
                    } else {
                        return this.dayTime;
                    }
                }
                @Override
                public void setDayTime(long time) {
                    if (SkyTime.synced(this.level)) {
                        this.wrapped.setDayTime(time);
                    }
                    this.dayTime = time;
                }
                @Override
                public void setRainTime(int time) {
                    this.wrapped.setRainTime(time);
                }
                @Override
                public WrappedRules getGameRules() {
                    return this.gameRules;
                }
            }"""

        val RULES = """
            package example.world;
            import net.minecraft.world.level.GameRules;
            import java.util.Set;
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

        val TIME = """
            package example.world;
            import net.minecraft.world.level.Level;
            public class SkyTime {
                private static int ticksPerDayMultiplier = -1;
                public static boolean synced(Level level) {
                    return false;
                }
                public static void configsChanged() {
                    int multiplier = configMultiplier();
                    if (ticksPerDayMultiplier != multiplier) {
                        ticksPerDayMultiplier = multiplier;
                    }
                }
                public static int getTicksPerDayMultiplier() {
                    if (ticksPerDayMultiplier < 0) {
                        ticksPerDayMultiplier = Boolean.getBoolean("x") ? 1 : 3;
                    }
                    return ticksPerDayMultiplier;
                }
                public static int getTicksPerDay() {
                    return 24000 * getTicksPerDayMultiplier();
                }
                public static int configMultiplier() {
                    return Boolean.getBoolean("x") ? 1 : 3;
                }
            }"""

        val HOOKS = """
            package example;
            import example.mixin.ServerLevelAccessor;
            import example.world.SkyDimensions;
            import example.world.SkyLevelData;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.GameRules;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.LevelAccessor;
            import net.neoforged.neoforge.event.level.SleepFinishedTimeEvent;
            public class Hooks {
                public static void install(LevelAccessor level) {
                    if (level instanceof ServerLevel serverLevel && serverLevel.dimensionType().effectsLocation().equals(SkyDimensions.SKY_TYPE.location())) {
                        SkyLevelData data = new SkyLevelData(serverLevel, serverLevel.getServer().getWorldData(), serverLevel.getServer().getWorldData().overworldData(), 0L);
                        ServerLevelAccessor serverAccessor = (ServerLevelAccessor) serverLevel;
                        example.mixin.LevelAccessor levelAccessor = (example.mixin.LevelAccessor) level;
                        serverAccessor.example${'$'}setServerLevelData(data);
                        levelAccessor.example${'$'}setLevelData(data);
                    }
                }
                public static void tick(Level level) {
                    if (level.dimensionType().effectsLocation().equals(SkyDimensions.SKY_TYPE.location()) && level instanceof ServerLevel serverLevel) {
                        serverLevel.setDayTime(level.getDayTime() + 1L);
                    }
                }
                public static void sleep(SleepFinishedTimeEvent event) {
                    if (event.setTimeAddition(event.getNewTime() + 24000L)) {
                        return;
                    }
                }
                public static void altar(ServerLevel level) {
                    level.getServer().getPlayerList().broadcastAll(new ClientboundSetTimePacket(level.getGameTime(), level.getDayTime(), level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT)), level.dimension());
                }
                public static void clientTick(ClientLevel clientLevel) {
                    example.mixin.LevelAccessor accessor = (example.mixin.LevelAccessor) clientLevel;
                    if (accessor.example${'$'}getLevelData().getGameRules().getBoolean(GameRules.RULE_DAYLIGHT)) {
                        clientLevel.setDayTime(clientLevel.getDayTime() - 1);
                    }
                }
            }"""
    }
}
