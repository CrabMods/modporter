package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.ClientContractManifest
import com.modporter.rules.neoforge1211to2612.DimensionEffectsContract
import com.modporter.rules.neoforge1211to2612.Neo2612DimensionEffects
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** Round 12 lead decision 4: the 1.21.1 isFoggyAt of the client level's dimension effects, by dimension type. */
class Neo2612DimensionEffectsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }

    @Test fun `the entry answers vanilla, own and linked library types and throws for any other type`() {
        val project = temp.resolve("mod").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/resources/data/example/dimension_type/sky.json", "{\"natural\": true}")
        put(project, "src/generated/resources/data/example/dimension_type/veil.json", "{\"effects\": \"minecraft:the_nether\", \"fixed_time\": 18000}")
        put(project, "src/main/resources/data/example/dimension_type/void.json", "{\"effects\": \"the_end\"}")
        val library = ClientContractManifest(1, "neoforge@1.21.1", "neoforge@26.1.2", "lib",
            dimensionEffects = DimensionEffectsContract("com.modporter.generated.lib.v2612.client.LegacyDimensionEffects", listOf("lib:deep", "lib:abyss")))
        val effects = Neo2612DimensionEffects(linked = { listOf(library) })
        assertTrue(effects.generated(project).isEmpty(), "nothing is generated before a family requests the entry")
        assertEquals("com.modporter.generated.example.v2612.client.LegacyDimensionEffects.isFoggyAt", effects.isFoggyAt(project))
        val (file, source) = effects.generated(project).entries.single()
        assertEquals(project.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyDimensionEffects.java"), file)
        for (entry in listOf("Map.entry(\"example:sky\", false)", "Map.entry(\"example:veil\", true)", "Map.entry(\"example:void\", false)",
            "Map.entry(\"minecraft:overworld\", false)", "Map.entry(\"minecraft:overworld_caves\", false)", "Map.entry(\"minecraft:the_end\", false)",
            "Map.entry(\"minecraft:the_nether\", true)"))
            assertTrue(entry in source, "$entry\n$source")
        assertTrue("if (type.equals(\"lib:abyss\") || type.equals(\"lib:deep\")) {\n            return com.modporter.generated.lib.v2612.client." +
            "LegacyDimensionEffects.isFoggyAt(level, x, y);\n        }" in source, source)
        // 1.21.1 time of day: fixed times of the vanilla nether and end and of declared fixed-time types, else the default clock.
        for (entry in listOf("Map.entry(\"example:veil\", 18000L)", "Map.entry(\"minecraft:the_end\", 6000L)", "Map.entry(\"minecraft:the_nether\", 18000L)"))
            assertTrue(entry in source, "$entry\n$source")
        assertFalse("Map.entry(\"example:sky\", 0L)" in source || Regex("Map.entry\\(\"minecraft:overworld\", \\d+L\\)").containsMatchIn(source), source)
        assertTrue("public static float timeOfDay(ClientLevel level, float partialTick)" in source &&
            "level.clockManager().getTotalTicks(clock)" in source &&
            "public static int skyFogRuns(ClientLevel level, Camera camera, float partialTick, boolean foggy)" in source &&
            "public static String skyType(ClientLevel level)" in source &&
            "return com.modporter.generated.lib.v2612.client.LegacyDimensionEffects.timeOfDay(level, partialTick);" in source &&
            "return com.modporter.generated.lib.v2612.client.LegacyDimensionEffects.skyFogRuns(level, camera, partialTick, foggy);" in source &&
            "return com.modporter.generated.lib.v2612.client.LegacyDimensionEffects.skyType(level);" in source, source)
        // 1.21.1 effects SkyType by type: the vanilla table and the effects each declared type names.
        for (entry in listOf("Map.entry(\"minecraft:overworld\", \"NORMAL\")", "Map.entry(\"minecraft:overworld_caves\", \"NORMAL\")",
            "Map.entry(\"minecraft:the_nether\", \"NONE\")", "Map.entry(\"minecraft:the_end\", \"END\")", "Map.entry(\"example:sky\", \"NORMAL\")",
            "Map.entry(\"example:veil\", \"NONE\")", "Map.entry(\"example:void\", \"END\")"))
            assertTrue(entry in source, "$entry\n$source")
        // Generated helpers must parse as 26.1.2 target source (Neo2612ApiTypesPass checks every generated Java file).
        assertTrue(com.github.javaparser.JavaParser(com.github.javaparser.ParserConfiguration().setLanguageLevel(
            com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_25)).parse(source).isSuccessful, source)
        assertTrue("public static boolean isFoggyAt(ClientLevel level, int x, int y)" in source && "return new IllegalStateException(\"Dimension type \" + type" in source &&
            "throw modporter\$unknown(type, \"DimensionSpecialEffects#isFoggyAt(\" + x + \", \" + y + \")\");" in source &&
            "declared by example and not covered" in source && listOf("@PACKAGE@", "@FOGGY@", "@LINKED@", "@MODID@").none { it in source }, source)
        assertTrue("round 12 lead decision 4" in effects.note(project))
    }

    @Test fun `a mod's own effects answer when their isFoggyAt is constant and fail closed otherwise`() {
        val project = temp.resolve("forest").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/generated/resources/data/example/dimension_type/forest.json", "{\"effects\": \"example:renderer\", \"fixed_time\": 13000}")
        put(project, "src/main/resources/data/example/dimension_type/sky.json", "{\"effects\": \"example:the_sky\"}")
        val error = assertFailsWith<IllegalArgumentException> { Neo2612DimensionEffects().isFoggyAt(project) }.message.orEmpty()
        assertTrue("example:forest" in error && "example:renderer" in error && "round 12 lead decision 4" in error && "no proven" in error, error)

        val api = temp.resolve("api")
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public final class ResourceLocation { public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return null; } }
        """.trimIndent())
        put(api, "net/minecraft/resources/ResourceKey.java", """
            package net.minecraft.resources;
            public final class ResourceKey<T> {
                public static <T> ResourceKey<T> create(ResourceKey<? extends net.minecraft.core.Registry<T>> registry, ResourceLocation location) { return null; }
                public ResourceLocation location() { return null; }
            }
        """.trimIndent())
        put(api, "net/minecraft/core/Registry.java", "package net.minecraft.core; public interface Registry<T> {}")
        put(api, "net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public class Registries { public static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<Object>> DIMENSION_TYPE = null; }
        """.trimIndent())
        put(api, "net/minecraft/client/renderer/DimensionSpecialEffects.java", """
            package net.minecraft.client.renderer;
            public abstract class DimensionSpecialEffects {
                public enum SkyType { NONE, NORMAL, END }
                protected DimensionSpecialEffects(float cloudLevel, boolean hasGround, SkyType skyType, boolean bright, boolean constant) {}
                public abstract boolean isFoggyAt(int x, int z);
                public static class OverworldEffects extends DimensionSpecialEffects {
                    public OverworldEffects() { super(192.0F, true, SkyType.NORMAL, false, false); }
                    public boolean isFoggyAt(int x, int z) { return false; }
                }
                public static class NetherEffects extends DimensionSpecialEffects {
                    public NetherEffects() { super(Float.NaN, true, SkyType.NONE, false, true); }
                    public boolean isFoggyAt(int x, int z) { return true; }
                }
            }
        """.trimIndent())
        put(api, "net/neoforged/neoforge/client/event/RegisterDimensionSpecialEffectsEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class RegisterDimensionSpecialEffectsEvent {
                public void register(net.minecraft.resources.ResourceLocation id, net.minecraft.client.renderer.DimensionSpecialEffects effects) {}
            }
        """.trimIndent())
        val src = project.resolve("src/main/java")
        // The Aether's form: a key's location(), a static instance, and isFoggyAt delegating to an OverworldEffects field.
        put(src, "example/SkyEffects.java", """
            package example;
            import net.minecraft.client.renderer.DimensionSpecialEffects;
            public class SkyEffects extends DimensionSpecialEffects {
                private final DimensionSpecialEffects OVERWORLD = new DimensionSpecialEffects.OverworldEffects();
                public SkyEffects(float cloud, DimensionSpecialEffects.SkyType sky) { super(cloud, true, sky, false, false); }
                @Override public boolean isFoggyAt(int x, int z) { return OVERWORLD.isFoggyAt(x, z); }
            }
        """.trimIndent())
        // Twilight Forest's form: a helper id and an isFoggyAt reading the player's biome.
        put(src, "example/ForestEffects.java", """
            package example;
            public class ForestEffects extends net.minecraft.client.renderer.DimensionSpecialEffects {
                static boolean dark;
                @Override public boolean isFoggyAt(int x, int z) { return dark && x > 0; }
            }
        """.trimIndent())
        // A constant isFoggyAt but its own renderSky (the Aether's real AetherSkyRenderEffects): its sky fog runs need the ported renderer.
        put(src, "example/VoidEffects.java", """
            package example;
            public class VoidEffects extends net.minecraft.client.renderer.DimensionSpecialEffects {
                @Override public boolean isFoggyAt(int x, int z) { return false; }
                public boolean renderSky(Object level, int ticks, float partialTick, Object modelView, Object camera, Object projection,
                                         boolean isFoggy, Runnable setupFog) { setupFog.run(); return true; }
            }
        """.trimIndent())
        put(src, "example/Effects.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.neoforge.client.event.RegisterDimensionSpecialEffectsEvent;
            public class Effects {
                public static final ResourceKey<Object> SKY = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("example", "the_sky"));
                public static final SkyEffects SKY_EFFECTS = new SkyEffects(9.5F, net.minecraft.client.renderer.DimensionSpecialEffects.SkyType.NORMAL);
                static ResourceLocation prefix(String name) { return ResourceLocation.fromNamespaceAndPath("example", name); }
                static void register(RegisterDimensionSpecialEffectsEvent event) {
                    event.register(SKY.location(), SKY_EFFECTS);
                    event.register(prefix("renderer"), new ForestEffects());
                    event.register(prefix("void"), new VoidEffects());
                }
            }
        """.trimIndent())
        val solver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver()
        val config = com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(solver))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(api, config))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(src, config))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver())
        val units = listOf("Effects", "SkyEffects", "ForestEffects", "VoidEffects").map { com.github.javaparser.JavaParser(config).parse(src.resolve("example/$it.java")).result.get() }
        val custom = Neo2612DimensionEffects.constantEffects(units)
        assertEquals(false, custom.getValue("example:the_sky").foggy)
        assertNull(custom.getValue("example:the_sky").renderSky)
        assertEquals("NORMAL", custom.getValue("example:the_sky").skyType)
        assertNull(custom.getValue("example:renderer").foggy)
        assertEquals(false, custom.getValue("example:void").foggy)
        assertEquals("example.VoidEffects", custom.getValue("example:void").renderSky)
        put(project, "src/main/resources/data/example/dimension_type/abyss.json", "{\"effects\": \"example:void\"}")
        val abyss = assertFailsWith<IllegalArgumentException> { Neo2612DimensionEffects({ units }).isFoggyAt(project) }.message.orEmpty()
        assertTrue("example:abyss" in abyss && "renderSky override (example.VoidEffects)" in abyss, abyss)
        project.resolve("src/main/resources/data/example/dimension_type/abyss.json").deleteExisting()
        val forest = assertFailsWith<IllegalArgumentException> { Neo2612DimensionEffects({ units }).isFoggyAt(project) }.message.orEmpty()
        assertTrue("example:forest" in forest && "registered as ForestEffects" in forest && "example.ForestEffects#isFoggyAt reads more than a constant" in forest &&
            "example:sky" !in forest, forest)
        project.resolve("src/generated/resources/data/example/dimension_type/forest.json").deleteExisting()
        val effects = Neo2612DimensionEffects({ units })
        effects.isFoggyAt(project)
        val generated = effects.generated(project).values.single()
        assertTrue("Map.entry(\"example:sky\", false)" in generated && "Map.entry(\"example:sky\", \"NORMAL\")" in generated, generated)
    }
}
