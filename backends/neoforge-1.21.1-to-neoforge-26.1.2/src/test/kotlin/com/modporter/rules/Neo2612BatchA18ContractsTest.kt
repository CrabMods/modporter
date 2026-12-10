package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.rules.neoforge1211to2612.Neo2612DimensionEffects
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyGeometryResources
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA18ContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    @Test fun `dimension effects prepare before AST mutation and emit starBrightness skyFogRuns formula`() {
        val project = temp.resolve("sky-formula").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/generated/resources/data/example/dimension_type/sky.json", """{"effects": "example:sky"}""")

        val api = temp.resolve("api").createDirectories()
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public final class ResourceLocation { public static ResourceLocation fromNamespaceAndPath(String n, String p) { return null; } }")
        put(api, "net/minecraft/resources/ResourceKey.java", "package net.minecraft.resources; public final class ResourceKey<T> { public static <T> ResourceKey<T> create(ResourceKey<? extends net.minecraft.core.Registry<T>> r, ResourceLocation l) { return null; } public ResourceLocation location() { return null; } }")
        put(api, "net/minecraft/core/Registry.java", "package net.minecraft.core; public interface Registry<T> {}")
        put(api, "net/minecraft/core/registries/Registries.java", "package net.minecraft.core.registries; public class Registries { public static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<Object>> DIMENSION_TYPE = null; }")
        put(api, "net/minecraft/client/multiplayer/ClientLevel.java", "package net.minecraft.client.multiplayer; public class ClientLevel { public float getStarBrightness(float p) { return 0; } }")
        put(api, "net/minecraft/client/renderer/DimensionSpecialEffects.java", """
            package net.minecraft.client.renderer;
            public abstract class DimensionSpecialEffects {
                public enum SkyType { NONE, NORMAL, END }
                protected DimensionSpecialEffects(float cloud, boolean ground, SkyType sky, boolean bright, boolean ambient) {}
                public abstract boolean isFoggyAt(int x, int z);
                public static class OverworldEffects extends DimensionSpecialEffects {
                    public OverworldEffects() { super(192.0F, true, SkyType.NORMAL, false, false); }
                    public boolean isFoggyAt(int x, int z) { return false; }
                }
            }
        """)
        put(api, "net/neoforged/neoforge/client/event/RegisterDimensionSpecialEffectsEvent.java",
            "package net.neoforged.neoforge.client.event; public class RegisterDimensionSpecialEffectsEvent { public void register(net.minecraft.resources.ResourceLocation id, net.minecraft.client.renderer.DimensionSpecialEffects effects) {} }")

        val src = project.resolve("src/main/java")
        put(src, "example/SkyEffects.java", """
            package example;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.renderer.DimensionSpecialEffects;
            public class SkyEffects extends DimensionSpecialEffects {
                public SkyEffects() { super(9.5F, true, DimensionSpecialEffects.SkyType.NORMAL, false, false); }
                @Override public boolean isFoggyAt(int x, int z) { return false; }
                public boolean renderSky(ClientLevel level, int ticks, float partialTick, Object m, Object c, Object p, boolean isFoggy, Runnable setupFog) {
                    if (com.mojang.blaze3d.systems.RenderSystem.getShader() != null) {
                        float stars = level.getStarBrightness(partialTick);
                        if (stars > 0.0F) {
                            if (net.minecraft.client.renderer.GameRenderer.getPositionShader() != null) {
                                setupFog.run();
                            }
                        }
                    }
                    return true;
                }
            }
        """)
        put(src, "example/Effects.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.neoforge.client.event.RegisterDimensionSpecialEffectsEvent;
            public class Effects {
                public static final ResourceKey<Object> KEY = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("example", "sky"));
                public static final DimensionSpecialEffects EFFECT = new SkyEffects();
                static void register(RegisterDimensionSpecialEffectsEvent e) { e.register(KEY.location(), EFFECT); }
            }
        """)

        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(src, config)); solver.add(ReflectionTypeSolver())
        val effectsUnit = JavaParser(config).parse(src.resolve("example/Effects.java")).result.get()
        val skyUnit = JavaParser(config).parse(src.resolve("example/SkyEffects.java")).result.get()
        val dimEffects = Neo2612DimensionEffects({ listOf(effectsUnit, skyUnit) })
        dimEffects.prepare()
        // Simulate Pass 1 AST mutations after prepare():
        effectsUnit.types.clear()

        assertEquals("com.modporter.generated.example.v2612.client.LegacyDimensionEffects.isFoggyAt", dimEffects.isFoggyAt(project))
        val generated = dimEffects.generated(project).values.single()
        assertTrue("return modporter\$starBrightness(level, partialTick) > 0.0F ? 1 : 0;" in generated, generated)
        assertTrue("private static float modporter\$starBrightness(ClientLevel level, float partialTick)" in generated, generated)
        assertFalse("Map.entry(\"example:sky\", -1)" in generated, generated)
        assertTrue(JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)).parse(generated).isSuccessful, generated)
    }

    @Test fun `separate_transforms itemModel supports perspective children reaching custom geometry via composite`() {
        val project = temp.resolve("separate-custom").createDirectories()
        val resources = project.resolve("src/main/resources")
        put(project, "gradle.properties", "mod_id=example\n")
        put(resources, "assets/example/models/item/tool_separate.json", """
            {
              "parent": "item/generated",
              "base": {"parent": "example:item/tool_base"},
              "perspectives": {
                "gui": {"parent": "example:item/tool_base"},
                "ground": {"parent": "example:item/tool_composite"},
                "fixed": {"parent": "example:item/tool_composite"}
              },
              "loader": "neoforge:separate_transforms"
            }
        """)
        put(resources, "assets/example/models/item/tool_base.json", """{"parent":"item/generated","textures":{"layer0":"example:item/tool"}}""")
        put(resources, "assets/example/models/item/tool_composite.json", """
            {
              "parent": "item/generated",
              "children": {
                "base": {"parent": "example:item/tool_base"},
                "custom": {"parent": "example:item/tool_custom"}
              },
              "loader": "neoforge:composite"
            }
        """)
        put(resources, "assets/example/models/item/tool_custom.json", """{"parent":"item/generated","loader":"example:custom_tool"}""")

        val geometry = Neo2612LegacyGeometryResources()
        geometry.request(project, Neo2612LegacyGeometryResources.Spec("example", setOf("example:custom_tool")))
        val itemDef = assertNotNull(geometry.itemModel(project, listOf(resources), "example:item/tool_separate"))
        val text = Json.encodeToString(JsonObject.serializer(), itemDef)
        assertTrue("minecraft:select" in text, text)
        assertTrue("example:modporter_legacy_geometry_item" in text, text)
        assertTrue("example:item/tool_composite" in text, text)
        assertTrue("example:item/tool_base" in text, text)
        // Blockstate usage still refuses:
        assertFailsWith<IllegalArgumentException> {
            geometry.reaches(listOf(resources), Neo2612LegacyGeometryResources.Spec("example", setOf("example:custom_tool")), "example:item/tool_separate")
        }
    }
}
