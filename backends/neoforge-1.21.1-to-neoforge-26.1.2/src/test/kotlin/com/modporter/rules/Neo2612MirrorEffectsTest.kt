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

/** Round 13 task 2: a dimension type's effects id carried into a client level effects override (InstantWorldMirror's shape). */
class Neo2612MirrorEffectsTest {
    @TempDir lateinit var temp: Path
    private val mixins = Neo2612GeneratedMixins()
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source.trimIndent()) }

    private fun api(): Path {
        val api = temp.resolve("api")
        mapOf(
            "net/minecraft/resources/ResourceLocation.java" to """
                package net.minecraft.resources;
                public final class ResourceLocation {
                    public static ResourceLocation parse(String id) { return null; }
                    public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return null; }
                    public String getPath() { return null; }
                }""",
            "net/minecraft/world/level/dimension/DimensionType.java" to """
                package net.minecraft.world.level.dimension;
                public final class DimensionType { public net.minecraft.resources.ResourceLocation effectsLocation() { return null; } }""",
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                public class Level { public net.minecraft.world.level.dimension.DimensionType dimensionType() { return null; } }""",
            "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {}",
            "net/minecraft/client/multiplayer/ClientLevel.java" to "package net.minecraft.client.multiplayer; public class ClientLevel extends net.minecraft.world.level.Level {}",
            "net/minecraft/client/renderer/DimensionSpecialEffects.java" to "package net.minecraft.client.renderer; public abstract class DimensionSpecialEffects {}",
            "net/neoforged/neoforge/client/DimensionSpecialEffectsManager.java" to """
                package net.neoforged.neoforge.client;
                public final class DimensionSpecialEffectsManager {
                    public static net.minecraft.client.renderer.DimensionSpecialEffects getForType(net.minecraft.resources.ResourceLocation id) { return null; }
                }""",
            "net/minecraft/network/FriendlyByteBuf.java" to """
                package net.minecraft.network;
                public class FriendlyByteBuf {
                    public FriendlyByteBuf writeUtf(String value) { return this; }
                    public String readUtf() { return null; }
                    public FriendlyByteBuf writeVarInt(int value) { return this; }
                    public int readVarInt() { return 0; }
                }""",
            "net/minecraft/network/codec/StreamCodec.java" to """
                package net.minecraft.network.codec;
                public interface StreamCodec<B, V> {
                    static <B, V> StreamCodec<B, V> of(java.util.function.BiConsumer<B, V> encoder, java.util.function.Function<B, V> decoder) { return null; }
                }""",
            "org/slf4j/Logger.java" to "package org.slf4j; public interface Logger { void debug(String format, Object... arguments); }",
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to """
                package org.spongepowered.asm.mixin.injection;
                public @interface Inject { String[] method(); At[] at(); boolean cancellable() default false; }""",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java" to """
                package org.spongepowered.asm.mixin.injection.callback;
                public class CallbackInfoReturnable<R> { public void setReturnValue(R value) {} }"""
        ).forEach { (path, value) -> put(api, path, value) }
        return api
    }

    private fun project(manager: String = MANAGER): Path {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        put(source, "src/main/resources/data/example/dimension_type/mirror.json", """{"effects": "minecraft:overworld", "has_skylight": true}""")
        put(source, "src/main/java/example/Server.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.level.ServerLevel;
            public class Server {
                static org.slf4j.Logger LOGGER;
                static Packet sync(ServerLevel sourceLevel) {
                    ResourceLocation effectsLoc;
                    if (sourceLevel != null) {
                        effectsLoc = sourceLevel.dimensionType().effectsLocation();
                    } else {
                        effectsLoc = ResourceLocation.fromNamespaceAndPath("minecraft", "overworld");
                    }
                    Packet packet = new Packet(3, effectsLoc.toString());
                    LOGGER.debug("Synced {}", effectsLoc);
                    return packet;
                }
            }""")
        put(source, "src/main/java/example/Packet.java", """
            package example;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraft.network.codec.StreamCodec;
            import net.minecraft.resources.ResourceLocation;
            public class Packet {
                public static final StreamCodec<FriendlyByteBuf, Packet> STREAM_CODEC = StreamCodec.of((buf, message) -> Packet.encode(message, buf), Packet::decode);
                private final int index;
                private final String sourceEffects;
                public Packet(int index, String sourceEffects) {
                    this.index = index;
                    this.sourceEffects = sourceEffects;
                }
                public static void encode(Packet packet, FriendlyByteBuf buf) {
                    buf.writeVarInt(packet.index);
                    buf.writeUtf(packet.sourceEffects);
                }
                public static Packet decode(FriendlyByteBuf buf) {
                    int index = buf.readVarInt();
                    String sourceEffects = buf.readUtf();
                    return new Packet(index, sourceEffects);
                }
                public static void handle(Packet packet) {
                    ResourceLocation effectsLoc = ResourceLocation.parse(packet.sourceEffects);
                    Manager.setSourceEffects(packet.index, effectsLoc);
                }
            }""")
        put(source, "src/main/java/example/Manager.java", manager)
        put(source, "src/main/java/example/ClientLevelMixin.java", """
            package example;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.renderer.DimensionSpecialEffects;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            @Mixin(ClientLevel.class)
            public class ClientLevelMixin {
                @Inject(method = "effects", at = @At("HEAD"), cancellable = true)
                private void onGetEffects(CallbackInfoReturnable<DimensionSpecialEffects> cir) {
                    ClientLevel self = (ClientLevel) (Object) this;
                    DimensionSpecialEffects overridden = Manager.getEffectsForLevel(self);
                    if (overridden != null) {
                        cir.setReturnValue(overridden);
                    }
                }
            }""")
        return source
    }

    private fun pass(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins).apply(source)
    }

    @Test fun `the effects id carried into a client level override becomes the dimension type key and the override generated mixins`() {
        val api = api()
        val source = project()
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val server = source.resolve("src/main/java/example/Server.java").readText()
        assertContains(server, "com.modporter.generated.example.v2612.server.LegacyServerApis.effectsKey(sourceLevel)")
        assertFalse("effectsLocation()" in server)
        val manager = source.resolve("src/main/java/example/Manager.java").readText()
        val effects = "com.modporter.generated.example.v2612.client.LegacyDimensionSpecialEffects"
        assertContains(manager, "$effects.forType(key)")
        assertContains(manager, ", $effects> CACHE")
        assertContains(manager, "public static $effects getEffectsForLevel(")
        assertFalse("import net.minecraft.client.renderer.DimensionSpecialEffects;" in manager)
        val mixin = source.resolve("src/main/java/example/ClientLevelMixin.java").readText()
        assertFalse("onGetEffects" in mixin, mixin)
        assertFalse("DimensionSpecialEffects" in mixin, mixin)
        assertContains(mixin, "@Mixin(ClientLevel.class)")
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyDimensionSpecialEffects.java").readText()
        assertContains(generated, "return example.Manager.getEffectsForLevel(client);")
        // The provenance pass refuses generated support sources without the declared license (Neo2612ProvenancePass).
        assertTrue((listOf(generated) + mixins.registered(source).filter { it.family == "dimension effects override" }.map { it.source })
            .all { "SPDX-License-Identifier: Apache-2.0" in it })
        assertContains(generated, "Map.entry(\"example:mirror\", \"minecraft:overworld\")")
        assertContains(generated, "Map.entry(\"minecraft:the_nether\", \"minecraft:the_nether\")")
        assertContains(source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerApis.java").readText(), "public static Identifier effectsKey(Level level)")
        val registered = mixins.registered(source)
        assertEquals(listOf("LegacyEffectsLayersMixin", "LegacyEffectsTimelineMixin", "LegacyEffectsSkyboxMixin", "LegacyEffectsShadeMixin", "LegacyEffectsLightingMixin"),
            registered.filter { it.family == "dimension effects override" }.map { it.name })
        assertTrue(registered.filter { it.family == "dimension effects override" }.all { it.side == Neo2612GeneratedMixins.Side.CLIENT })
        // Every generated Java file parses at the 26.1.2 language level (the API pass parses all of them).
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val sources = listOf(generated) + registered.filter { it.family == "dimension effects override" }.map { it.source.replace("@PACKAGE@", "example.mixin") }
        for (text in sources) assertTrue(parser.parse(text).isSuccessful, text)
        // Opt-in export for the JDK 25 compile probe against the 26.1.2 classpath (delivery gate).
        System.getenv("MODPORTER_MIRROR_PROBE")?.let { probe ->
            val out = Path.of(probe)
            fun write(relative: String, text: String) = out.resolve(relative).also { it.parent.createDirectories() }.writeText(text)
            write("com/modporter/generated/example/v2612/client/LegacyDimensionSpecialEffects.java", generated)
            write("com/modporter/generated/example/v2612/server/LegacyServerApis.java",
                source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerApis.java").readText())
            for (mixin in registered.filter { it.family == "dimension effects override" })
                write("com/modporter/generated/example/v2612/mixin/${mixin.name}.java", mixin.source.replace("@PACKAGE@", "com.modporter.generated.example.v2612.mixin"))
        }
        val notes = result.notes.map { it.text }
        assertTrue(notes.any { "LegacyServerApis.effectsKey" in it && "src/main/java/example/Server.java:9" in it }, notes.joinToString("\n"))
        assertTrue(notes.any { "this log line shows the source dimension type id" in it }, notes.joinToString("\n"))
        assertTrue(notes.any { "is removed" in it && "LegacyEffectsLayersMixin" in it }, notes.joinToString("\n"))
    }

    @Test fun `an effects id read for anything else than the carried lookup fails closed`() {
        val api = api()
        val source = project(MANAGER.replace("SOURCES.put(index, sourceEffects);", "SOURCES.put(index, sourceEffects); String path = sourceEffects.getPath();"))
        val result = pass(source, api)
        assertTrue(result.errors.any { "the value's own member is read" in it && "sourceEffects.getPath()" in it }, result.errors.joinToString("\n"))
        assertFalse("effectsKey" in source.resolve("src/main/java/example/Server.java").readText())
    }

    @Test fun `a carrier that also holds another effects id fails closed`() {
        val api = api()
        val source = project(MANAGER.replace("SOURCES.put(index, sourceEffects);",
            "SOURCES.put(index, sourceEffects); SOURCES.put(index + 1, ResourceLocation.parse(\"othermod:renderer\"));"))
        val result = pass(source, api)
        assertTrue(result.errors.any { "also holds a value that is not the carried id" in it && "othermod:renderer" in it }, result.errors.joinToString("\n"))
    }

    private companion object {
        val MANAGER = """
            package example;
            import java.util.Map;
            import java.util.concurrent.ConcurrentHashMap;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.renderer.DimensionSpecialEffects;
            import net.minecraft.resources.ResourceLocation;
            public class Manager {
                private static final Map<Integer, ResourceLocation> SOURCES = new ConcurrentHashMap<>();
                private static final Map<ResourceLocation, DimensionSpecialEffects> CACHE = new ConcurrentHashMap<>();
                static org.slf4j.Logger LOGGER;
                public static void setSourceEffects(int index, ResourceLocation sourceEffects) {
                    SOURCES.put(index, sourceEffects);
                    LOGGER.debug("Set {} to {}", index, sourceEffects);
                }
                public static void clear(int index) {
                    SOURCES.remove(index);
                    CACHE.clear();
                }
                public static DimensionSpecialEffects getEffectsForLevel(ClientLevel level) {
                    if (level == null) return null;
                    ResourceLocation sourceEffects = SOURCES.get(3);
                    if (sourceEffects == null) {
                        return null;
                    }
                    return getOrCreate(sourceEffects);
                }
                private static DimensionSpecialEffects getOrCreate(ResourceLocation effectsKey) {
                    return CACHE.computeIfAbsent(effectsKey, key -> {
                        return net.neoforged.neoforge.client.DimensionSpecialEffectsManager.getForType(key);
                    });
                }
            }"""
    }
}
