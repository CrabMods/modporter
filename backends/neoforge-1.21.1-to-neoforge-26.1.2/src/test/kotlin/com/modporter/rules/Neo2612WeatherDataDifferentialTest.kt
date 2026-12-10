package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612WeatherData
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Neo2612WeatherDataDifferentialTest {
    @TempDir lateinit var temp: Path

    private data class Rendered(val access: String, val helper: String, val derivedMixin: String, val packetMixin: String)

    @Test fun `compiled model preserves server derived client transition identity order and null semantics`() {
        val rendered = rendered()
        val legacy = compileAndRun("legacy", legacySources(), "probe.Driver")
        val target = compileAndRun("target", targetSources(rendered), "probe.Driver")
        assertEquals(legacy, target)
        assertEquals(
            "primary:true,true|derived:true,true,true|start:true,true,false|rain02:true,false|" +
                "thunder:true,false|stop:true,false,true|setterOnly:true,1.0|reload:false,true|" +
                "null:RA,java.lang.NullPointerException|derivedNoOp:true",
            target
        )
    }

    @Test fun `compiled target refuses unknown runtime classes and noncurrent primary`() {
        val rendered = rendered()
        val sources = targetSources(rendered).toMutableMap()
        sources["probe/GuardDriver.java"] = """
            package probe;
            public final class GuardDriver {
                private static String failure(Runnable action) {
                    try { action.run(); return "none"; }
                    catch (Throwable failure) { return failure.getClass().getName() + ":" + failure.getMessage(); }
                }
                public static String run() {
                    net.minecraft.world.level.storage.PrimaryLevelData primary = new net.minecraft.world.level.storage.PrimaryLevelData();
                    net.minecraft.world.level.saveddata.WeatherData weather = new net.minecraft.world.level.saveddata.WeatherData();
                    net.minecraft.server.MinecraftServer server = new net.minecraft.server.MinecraftServer(primary, weather);
                    net.neoforged.neoforge.server.ServerLifecycleHooks.setCurrentServer(server);
                    String unknown = failure(() -> com.modporter.generated.example.v2612.weather.LegacyWeatherData.isRaining(new UnknownData()));
                    String otherPrimary = failure(() -> com.modporter.generated.example.v2612.weather.LegacyWeatherData.isRaining(
                        new net.minecraft.world.level.storage.PrimaryLevelData()));
                    net.minecraft.world.level.storage.DerivedLevelData derived =
                        new net.minecraft.world.level.storage.DerivedLevelData(new UnknownServerData());
                    String derivedWrite = failure(() -> com.modporter.generated.example.v2612.weather.LegacyWeatherData.setRaining(derived, true));
                    return unknown + "|" + otherPrimary + "|derivedWrite:" + derivedWrite;
                }
                static final class UnknownData implements net.minecraft.world.level.storage.LevelData {}
                static final class UnknownServerData implements net.minecraft.world.level.storage.ServerLevelData {}
            }
        """
        assertEquals(
            "java.lang.IllegalStateException:1.21.1 LevelData#isRaining receiver has an untransported runtime class: probe.GuardDriver\$UnknownData|" +
                "java.lang.IllegalStateException:1.21.1 PrimaryLevelData#isRaining receiver is not the current server primary data|derivedWrite:none",
            compileAndRun("guards", sources, "probe.GuardDriver")
        )
    }

    private fun rendered(): Rendered {
        val root = temp.resolve("rendered").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val api = root.resolve("api")
        put(api, "net/minecraft/world/level/storage/LevelData.java", """
            package net.minecraft.world.level.storage;
            public interface LevelData {
                boolean isRaining();
                boolean isThundering();
                void setRaining(boolean value);
            }
        """)
        val sourceRoot = root.resolve("src/main/java")
        val source = """
            package example;
            class Use { boolean run(net.minecraft.world.level.storage.LevelData data) { return data.isRaining(); } }
        """
        put(sourceRoot, "example/Use.java", source)
        val solver = CombinedTypeSolver()
        val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, configuration))
        solver.add(JavaParserTypeSolver(sourceRoot, configuration))
        solver.add(ReflectionTypeSolver())
        val unit = LexicalPreservingPrinter.setup(JavaParser(configuration).parse(source.trimIndent()).result.orElseThrow())
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612WeatherData(root, listOf(unit), solver, mixins)
        rule.plan(unit).forEach { it() }
        assertTrue(LexicalPreservingPrinter.print(unit).contains("LegacyWeatherData.isRaining(data)"))
        val generated = rule.generated().values
        val access = generated.single { "interface LegacyDerivedWeatherDataAccess" in it }
        val helper = generated.single { "final class LegacyWeatherData" in it }
        val registered = mixins.registered(root).associateBy { it.name }
        return Rendered(
            access,
            helper,
            registered.getValue("LegacyDerivedWeatherDataMixin").source.replace("@PACKAGE@", "generated.mixin"),
            registered.getValue("LegacyWeatherPacketMixin").source.replace("@PACKAGE@", "generated.mixin")
        )
    }

    private fun legacySources(): Map<String, String> = buildMap {
        put("net/minecraft/world/level/storage/LevelData.java", """
            package net.minecraft.world.level.storage;
            public interface LevelData {
                boolean isRaining(); boolean isThundering(); void setRaining(boolean value);
            }
        """)
        put("net/minecraft/world/level/storage/ServerLevelData.java", """
            package net.minecraft.world.level.storage;
            public interface ServerLevelData extends LevelData {}
        """)
        put("net/minecraft/world/level/storage/PrimaryLevelData.java", """
            package net.minecraft.world.level.storage;
            public class PrimaryLevelData implements ServerLevelData {
                private boolean raining; private boolean thundering;
                public boolean isRaining() { return raining; }
                public boolean isThundering() { return thundering; }
                public void setRaining(boolean value) { raining = value; }
                public void setThundering(boolean value) { thundering = value; }
            }
        """)
        put("net/minecraft/world/level/storage/DerivedLevelData.java", """
            package net.minecraft.world.level.storage;
            public class DerivedLevelData implements ServerLevelData {
                private final ServerLevelData wrapped;
                public DerivedLevelData(ServerLevelData wrapped) { this.wrapped = wrapped; }
                public boolean isRaining() { return wrapped.isRaining(); }
                public boolean isThundering() { return wrapped.isThundering(); }
                public void setRaining(boolean value) {}
            }
        """)
        put("net/minecraft/client/multiplayer/ClientLevel.java", legacyClientLevel())
        put("probe/Driver.java", legacyDriver())
    }

    private fun targetSources(rendered: Rendered): Map<String, String> = buildMap {
        put("com/modporter/generated/example/v2612/weather/LegacyDerivedWeatherDataAccess.java", rendered.access)
        put("com/modporter/generated/example/v2612/weather/LegacyWeatherData.java", rendered.helper)
        put("generated/mixin/LegacyDerivedWeatherDataMixin.java", rendered.derivedMixin)
        put("generated/mixin/LegacyWeatherPacketMixin.java", rendered.packetMixin)
        put("net/minecraft/world/level/storage/LevelData.java", """
            package net.minecraft.world.level.storage;
            public interface LevelData {}
        """)
        put("net/minecraft/world/level/storage/ServerLevelData.java", """
            package net.minecraft.world.level.storage;
            public interface ServerLevelData extends LevelData {}
        """)
        put("net/minecraft/world/level/storage/PrimaryLevelData.java", """
            package net.minecraft.world.level.storage;
            public class PrimaryLevelData implements ServerLevelData {}
        """)
        put("net/minecraft/world/level/storage/DerivedLevelData.java", """
            package net.minecraft.world.level.storage;
            public class DerivedLevelData implements ServerLevelData,
                    com.modporter.generated.example.v2612.weather.LegacyDerivedWeatherDataAccess {
                private final ServerLevelData wrapped;
                public DerivedLevelData(ServerLevelData wrapped) { this.wrapped = wrapped; }
                public ServerLevelData modporter${'$'}legacyWeatherWrapped() { return wrapped; }
            }
        """)
        put("net/minecraft/world/level/saveddata/WeatherData.java", """
            package net.minecraft.world.level.saveddata;
            public class WeatherData {
                private boolean raining; private boolean thundering;
                public boolean isRaining() { return raining; }
                public boolean isThundering() { return thundering; }
                public void setRaining(boolean value) { raining = value; }
                public void setThundering(boolean value) { thundering = value; }
            }
        """)
        put("net/minecraft/server/MinecraftServer.java", """
            package net.minecraft.server;
            public class MinecraftServer {
                private final WorldData worldData;
                private final net.minecraft.world.level.saveddata.WeatherData weather;
                public MinecraftServer(net.minecraft.world.level.storage.PrimaryLevelData primary,
                        net.minecraft.world.level.saveddata.WeatherData weather) {
                    this.worldData = new WorldData(primary); this.weather = weather;
                }
                public WorldData getWorldData() { return worldData; }
                public net.minecraft.world.level.saveddata.WeatherData getWeatherData() { return weather; }
                public static final class WorldData {
                    private final net.minecraft.world.level.storage.PrimaryLevelData primary;
                    WorldData(net.minecraft.world.level.storage.PrimaryLevelData primary) { this.primary = primary; }
                    public net.minecraft.world.level.storage.PrimaryLevelData overworldData() { return primary; }
                }
            }
        """)
        put("net/neoforged/neoforge/server/ServerLifecycleHooks.java", """
            package net.neoforged.neoforge.server;
            public final class ServerLifecycleHooks {
                private static net.minecraft.server.MinecraftServer current;
                public static net.minecraft.server.MinecraftServer getCurrentServer() { return current; }
                public static void setCurrentServer(net.minecraft.server.MinecraftServer value) { current = value; }
            }
        """)
        put("net/minecraft/client/multiplayer/ClientLevel.java", targetClientLevel())
        put("net/minecraft/client/multiplayer/ClientPacketListener.java", """
            package net.minecraft.client.multiplayer;
            public class ClientPacketListener {}
        """)
        put("org/spongepowered/asm/mixin/Mixin.java", """
            package org.spongepowered.asm.mixin;
            @java.lang.annotation.Target(java.lang.annotation.ElementType.TYPE)
            @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.CLASS)
            public @interface Mixin { Class<?>[] value() default {}; String[] targets() default {}; }
        """)
        put("org/spongepowered/asm/mixin/gen/Accessor.java", """
            package org.spongepowered.asm.mixin.gen;
            @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
            @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.CLASS)
            public @interface Accessor { String value() default ""; }
        """)
        put("org/spongepowered/asm/mixin/injection/At.java", """
            package org.spongepowered.asm.mixin.injection;
            @java.lang.annotation.Target({java.lang.annotation.ElementType.METHOD, java.lang.annotation.ElementType.ANNOTATION_TYPE})
            @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.CLASS)
            public @interface At { String value(); String target() default ""; int ordinal() default -1; }
        """)
        put("com/llamalad7/mixinextras/injector/wrapoperation/WrapOperation.java", """
            package com.llamalad7.mixinextras.injector.wrapoperation;
            @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
            @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.CLASS)
            public @interface WrapOperation { String[] method(); org.spongepowered.asm.mixin.injection.At at(); }
        """)
        put("com/llamalad7/mixinextras/injector/wrapoperation/Operation.java", """
            package com.llamalad7.mixinextras.injector.wrapoperation;
            public interface Operation<R> { R call(Object... args); }
        """)
        put("probe/PacketProbe.java", """
            package probe;
            public final class PacketProbe extends generated.mixin.LegacyWeatherPacketMixin {}
        """)
        put("probe/Driver.java", targetDriver())
    }

    private fun legacyClientLevel() = """
        package net.minecraft.client.multiplayer;
        public class ClientLevel {
            private float rainLevel; private float thunderLevel;
            public void setRainLevel(float value) { rainLevel = value; }
            public void setThunderLevel(float value) { thunderLevel = value; }
            public float rainLevel() { return rainLevel; }
            public boolean isRaining() { return rainLevel > 0.2F; }
            public boolean isThundering() { return thunderLevel > 0.9F; }
            public static class ClientLevelData implements net.minecraft.world.level.storage.LevelData {
                private boolean raining;
                public boolean isRaining() { return raining; }
                public boolean isThundering() { return false; }
                public void setRaining(boolean value) { raining = value; }
            }
        }
    """

    private fun targetClientLevel() = """
        package net.minecraft.client.multiplayer;
        public class ClientLevel {
            private final ClientLevelData data; private float rainLevel; private float thunderLevel;
            public ClientLevel(ClientLevelData data) { this.data = data; }
            public ClientLevelData getLevelData() { return data; }
            public void setRainLevel(float value) { rainLevel = value; }
            public void setThunderLevel(float value) { thunderLevel = value; }
            public float rainLevel() { return rainLevel; }
            public boolean isRaining() { return rainLevel > 0.2F; }
            public boolean isThundering() { return thunderLevel > 0.9F; }
            public static class ClientLevelData implements net.minecraft.world.level.storage.LevelData {}
        }
    """

    private fun legacyDriver() = """
        package probe;
        public final class Driver {
            private static net.minecraft.world.level.storage.LevelData nullReceiver(StringBuilder trace) { trace.append("R"); return null; }
            private static boolean argument(StringBuilder trace) { trace.append("A"); return true; }
            public static String run() {
                net.minecraft.world.level.storage.PrimaryLevelData primary = new net.minecraft.world.level.storage.PrimaryLevelData();
                primary.setRaining(true); primary.setThundering(true);
                net.minecraft.world.level.storage.DerivedLevelData derived = new net.minecraft.world.level.storage.DerivedLevelData(primary);
                derived.setRaining(false);
                String primaryPart = "primary:" + primary.isRaining() + "," + primary.isThundering();
                String derivedPart = "derived:" + derived.isRaining() + "," + derived.isThundering() + "," + primary.isRaining();
                net.minecraft.client.multiplayer.ClientLevel.ClientLevelData data = new net.minecraft.client.multiplayer.ClientLevel.ClientLevelData();
                net.minecraft.client.multiplayer.ClientLevel level = new net.minecraft.client.multiplayer.ClientLevel();
                data.setRaining(true); boolean startOrder = data.isRaining(); level.setRainLevel(0.0F);
                String start = "start:" + startOrder + "," + data.isRaining() + "," + level.isRaining();
                level.setRainLevel(0.2F);
                String rain02 = "rain02:" + data.isRaining() + "," + level.isRaining();
                level.setThunderLevel(1.0F);
                String thunder = "thunder:" + level.isThundering() + "," + data.isThundering();
                data.setRaining(false); boolean stopOrder = !data.isRaining(); level.setRainLevel(1.0F);
                String stop = "stop:" + stopOrder + "," + data.isRaining() + "," + level.isRaining();
                data.setRaining(true);
                String setterOnly = "setterOnly:" + data.isRaining() + "," + level.rainLevel();
                net.minecraft.client.multiplayer.ClientLevel.ClientLevelData reload = new net.minecraft.client.multiplayer.ClientLevel.ClientLevelData();
                String reloadPart = "reload:" + reload.isRaining() + "," + data.isRaining();
                StringBuilder trace = new StringBuilder(); String nullPart;
                try { nullReceiver(trace).setRaining(argument(trace)); nullPart = "none"; }
                catch (Throwable failure) { nullPart = failure.getClass().getName(); }
                net.minecraft.world.level.storage.DerivedLevelData noOp = new net.minecraft.world.level.storage.DerivedLevelData(primary);
                noOp.setRaining(false);
                return primaryPart + "|" + derivedPart + "|" + start + "|" + rain02 + "|" + thunder + "|" + stop + "|" +
                    setterOnly + "|" + reloadPart + "|null:" + trace + "," + nullPart + "|derivedNoOp:" + primary.isRaining();
            }
        }
    """

    private fun targetDriver() = """
        package probe;
        public final class Driver {
            private static net.minecraft.world.level.storage.LevelData nullReceiver(StringBuilder trace) { trace.append("R"); return null; }
            private static boolean argument(StringBuilder trace) { trace.append("A"); return true; }
            private static void packet(String name, net.minecraft.client.multiplayer.ClientLevel level,
                    com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> operation) {
                try {
                    java.lang.reflect.Method method = generated.mixin.LegacyWeatherPacketMixin.class.getDeclaredMethod(
                        name, net.minecraft.client.multiplayer.ClientLevel.class, float.class,
                        com.llamalad7.mixinextras.injector.wrapoperation.Operation.class);
                    method.setAccessible(true);
                    float value = name.contains("Start") ? 0.0F : 1.0F;
                    method.invoke(new PacketProbe(), level, value, operation);
                } catch (ReflectiveOperationException failure) { throw new RuntimeException(failure); }
            }
            public static String run() {
                net.minecraft.world.level.storage.PrimaryLevelData primary = new net.minecraft.world.level.storage.PrimaryLevelData();
                net.minecraft.world.level.saveddata.WeatherData weather = new net.minecraft.world.level.saveddata.WeatherData();
                weather.setRaining(true); weather.setThundering(true);
                net.minecraft.server.MinecraftServer server = new net.minecraft.server.MinecraftServer(primary, weather);
                net.neoforged.neoforge.server.ServerLifecycleHooks.setCurrentServer(server);
                net.minecraft.world.level.storage.DerivedLevelData derived = new net.minecraft.world.level.storage.DerivedLevelData(primary);
                com.modporter.generated.example.v2612.weather.LegacyWeatherData.setRaining(derived, false);
                String primaryPart = "primary:" + com.modporter.generated.example.v2612.weather.LegacyWeatherData.isRaining(primary) + "," +
                    com.modporter.generated.example.v2612.weather.LegacyWeatherData.isThundering(primary);
                String derivedPart = "derived:" + com.modporter.generated.example.v2612.weather.LegacyWeatherData.isRaining(derived) + "," +
                    com.modporter.generated.example.v2612.weather.LegacyWeatherData.isThundering(derived) + "," + weather.isRaining();
                net.minecraft.client.multiplayer.ClientLevel.ClientLevelData data = new net.minecraft.client.multiplayer.ClientLevel.ClientLevelData();
                net.minecraft.client.multiplayer.ClientLevel level = new net.minecraft.client.multiplayer.ClientLevel(data);
                final boolean[] startOrder = new boolean[1];
                packet("modporter${'$'}legacyStartRaining", level, args -> {
                    startOrder[0] = com.modporter.generated.example.v2612.weather.LegacyWeatherData.isRaining(data);
                    ((net.minecraft.client.multiplayer.ClientLevel) args[0]).setRainLevel((Float) args[1]); return null;
                });
                String start = "start:" + startOrder[0] + "," + com.modporter.generated.example.v2612.weather.LegacyWeatherData.isRaining(data) + "," + level.isRaining();
                level.setRainLevel(0.2F);
                String rain02 = "rain02:" + com.modporter.generated.example.v2612.weather.LegacyWeatherData.isRaining(data) + "," + level.isRaining();
                level.setThunderLevel(1.0F);
                String thunder = "thunder:" + level.isThundering() + "," + com.modporter.generated.example.v2612.weather.LegacyWeatherData.isThundering(data);
                final boolean[] stopOrder = new boolean[1];
                packet("modporter${'$'}legacyStopRaining", level, args -> {
                    stopOrder[0] = !com.modporter.generated.example.v2612.weather.LegacyWeatherData.isRaining(data);
                    ((net.minecraft.client.multiplayer.ClientLevel) args[0]).setRainLevel((Float) args[1]); return null;
                });
                String stop = "stop:" + stopOrder[0] + "," + com.modporter.generated.example.v2612.weather.LegacyWeatherData.isRaining(data) + "," + level.isRaining();
                com.modporter.generated.example.v2612.weather.LegacyWeatherData.setRaining(data, true);
                String setterOnly = "setterOnly:" + com.modporter.generated.example.v2612.weather.LegacyWeatherData.isRaining(data) + "," + level.rainLevel();
                net.minecraft.client.multiplayer.ClientLevel.ClientLevelData reload = new net.minecraft.client.multiplayer.ClientLevel.ClientLevelData();
                String reloadPart = "reload:" + com.modporter.generated.example.v2612.weather.LegacyWeatherData.isRaining(reload) + "," +
                    com.modporter.generated.example.v2612.weather.LegacyWeatherData.isRaining(data);
                StringBuilder trace = new StringBuilder(); String nullPart;
                try { com.modporter.generated.example.v2612.weather.LegacyWeatherData.setRaining(nullReceiver(trace), argument(trace)); nullPart = "none"; }
                catch (Throwable failure) { nullPart = failure.getClass().getName(); }
                net.minecraft.world.level.storage.DerivedLevelData noOp = new net.minecraft.world.level.storage.DerivedLevelData(primary);
                com.modporter.generated.example.v2612.weather.LegacyWeatherData.setRaining(noOp, false);
                return primaryPart + "|" + derivedPart + "|" + start + "|" + rain02 + "|" + thunder + "|" + stop + "|" +
                    setterOnly + "|" + reloadPart + "|null:" + trace + "," + nullPart + "|derivedNoOp:" + weather.isRaining();
            }
        }
    """

    private fun put(root: Path, name: String, text: String): Path = root.resolve(name).also { file ->
        file.parent.createDirectories()
        file.writeText(text.trimIndent())
    }

    private fun compileAndRun(name: String, sources: Map<String, String>, driver: String): String {
        val root = temp.resolve(name)
        val sourceRoot = root.resolve("src").createDirectories()
        val classes = root.resolve("classes").createDirectories()
        val files = sources.map { (path, source) -> put(sourceRoot, path, source) }
        val diagnostics = ByteArrayOutputStream()
        assertEquals(
            0,
            assertNotNull(ToolProvider.getSystemJavaCompiler()).run(
                null,
                diagnostics,
                diagnostics,
                *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }).toTypedArray()
            ),
            diagnostics.toString("UTF-8")
        )
        URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            return Class.forName(driver, true, loader).getMethod("run").invoke(null) as String
        }
    }
}
