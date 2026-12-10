package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RandomPatchesTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private fun project(name: String) = temp.resolve(name).createDirectories().also { put(it, "gradle.properties", "mod_id=example\n") }
    private fun context() = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private fun api(): Path = temp.resolve("api").also { api ->
        if (api.exists()) return@also
        mapOf(
            "net/minecraft/core/Holder.java" to "package net.minecraft.core; public record Holder<T>(T value) {}",
            "net/minecraft/world/level/levelgen/placement/PlacedFeature.java" to "package net.minecraft.world.level.levelgen.placement; public class PlacedFeature {}",
            "net/minecraft/world/level/levelgen/feature/configurations/FeatureConfiguration.java" to "package net.minecraft.world.level.levelgen.feature.configurations; public interface FeatureConfiguration {}",
            "net/minecraft/world/level/levelgen/feature/configurations/RandomPatchConfiguration.java" to """
                package net.minecraft.world.level.levelgen.feature.configurations;
                public record RandomPatchConfiguration(int tries,int xzSpread,int ySpread,net.minecraft.core.Holder<net.minecraft.world.level.levelgen.placement.PlacedFeature> feature) implements FeatureConfiguration { public static final Object CODEC = null; }
            """,
            "net/minecraft/world/level/levelgen/feature/Feature.java" to """
                package net.minecraft.world.level.levelgen.feature;
                import net.minecraft.world.level.levelgen.feature.configurations.*;
                public class Feature<C extends FeatureConfiguration> {
                    public Feature(Object codec) {}
                    public static final Feature<RandomPatchConfiguration> RANDOM_PATCH = new RandomPatchFeature(RandomPatchConfiguration.CODEC);
                    public static final Feature<RandomPatchConfiguration> FLOWER = new RandomPatchFeature(RandomPatchConfiguration.CODEC);
                }
            """,
            "net/minecraft/world/level/levelgen/feature/RandomPatchFeature.java" to """
                package net.minecraft.world.level.levelgen.feature;
                public class RandomPatchFeature extends Feature<net.minecraft.world.level.levelgen.feature.configurations.RandomPatchConfiguration> {
                    public RandomPatchFeature(Object codec) { super(codec); }
                }
            """
        ).forEach { (name, text) -> put(api, name, text) }
    }
    private fun migrate(source: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api(), config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        return Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
    }

    @Test fun `patch config constructors types subclasses and static field reads share registered support`() {
        val source = project("java")
        val file = put(source, "src/main/java/example/Patches.java", """
            package example;
            import net.minecraft.world.level.levelgen.feature.Feature;
            import net.minecraft.world.level.levelgen.feature.RandomPatchFeature;
            import net.minecraft.world.level.levelgen.feature.configurations.RandomPatchConfiguration;
            import static net.minecraft.world.level.levelgen.feature.Feature.RANDOM_PATCH;
            class Patches extends RandomPatchFeature {
                Patches() { super(RandomPatchConfiguration.CODEC); }
                static Feature<?> evaluated() { return null; }
                RandomPatchConfiguration config() { return new RandomPatchConfiguration(64, 1, 3, null); }
                Feature<RandomPatchConfiguration> flower = Feature.FLOWER;
                Feature<RandomPatchConfiguration> patch = RANDOM_PATCH;
                Feature<RandomPatchConfiguration> qualified = evaluated().FLOWER;
            }
        """)
        val result = migrate(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = file.readText()
        val helper = "com.modporter.generated.example.v2612.worldgen.LegacyRandomPatchFeature"
        assertTrue(text.contains("extends LegacyRandomPatchFeature"), text)
        assertTrue(text.contains("new LegacyRandomPatchConfiguration(64, 1, 3, null)"), text)
        assertTrue(text.contains("flower = $helper.FLOWER;"), text)
        assertTrue(text.contains("patch = $helper.RANDOM_PATCH;"), text)
        assertTrue(text.contains("qualified = $helper.flower(evaluated());"), text)
        assertFalse(text.contains("import static"), text)
        StaticJavaParser.parse(text)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/worldgen/LegacyRandomPatchFeature.java").readText()
        assertTrue(generated.contains("@EventBusSubscriber(modid = \"example\")"), generated)
        assertTrue(generated.contains("public static final Feature<LegacyRandomPatchConfiguration> FLOWER"), generated)
        assertTrue(generated.contains("\"modporter_legacy_flower\"), FLOWER"), generated)
    }

    @Test fun `nested feature resources get the same codec IDs dry run is read only and replay is idempotent`() {
        val source = project("resources")
        val resource = put(source, "src/generated/resources/data/example/worldgen/placed_feature/patch.json", """
            {"feature":{"type":"minecraft:flower","config":{"tries":64,"xz_spread":1,"y_spread":3,
              "feature":{"feature":{"type":"minecraft:random_patch","config":{"feature":"example:child"}},"placement":[]}}},"placement":[]}
        """)
        val untouched = put(source, "src/main/resources/assets/example/models/block/flower.json", """{"type":"minecraft:flower","config":{"feature":"example:child"}}""")
        val custom = put(source, "src/main/resources/data/example/worldgen/configured_feature/custom.json", """{"type":"example:flower","config":{"feature":"example:child"}}""")
        val before = resource.readText(); val otherBefore = untouched.readText(); val customBefore = custom.readText()
        val pass = Neo2612ResourcesPass(context())
        val dry = pass.analyze(source)
        assertTrue(dry.errors.isEmpty(), dry.errors.joinToString())
        assertTrue(dry.changes.any { it.ruleId == "neo2612-random-patch" })
        assertEquals(before, resource.readText())
        val support = source.resolve("src/main/java/com/modporter/generated/example/v2612/worldgen/LegacyRandomPatchFeature.java")
        assertFalse(support.exists())
        val applied = pass.apply(source)
        assertTrue(applied.errors.isEmpty(), applied.errors.joinToString())
        val outer = Json.parseToJsonElement(resource.readText()).jsonObject.getValue("feature").jsonObject
        assertEquals("example:modporter_legacy_flower", outer.getValue("type").jsonPrimitive.content)
        val config = outer.getValue("config").jsonObject
        assertEquals(64, config.getValue("tries").jsonPrimitive.int)
        assertEquals(1, config.getValue("xz_spread").jsonPrimitive.int)
        assertEquals(3, config.getValue("y_spread").jsonPrimitive.int)
        assertEquals("example:modporter_legacy_random_patch", config.getValue("feature").jsonObject.getValue("feature").jsonObject.getValue("type").jsonPrimitive.content)
        assertTrue(support.exists())
        assertEquals(otherBefore, untouched.readText())
        assertEquals(customBefore, custom.readText())
        val replay = pass.apply(source)
        assertTrue(replay.errors.isEmpty(), replay.errors.joinToString())
        assertTrue(replay.changes.isEmpty(), replay.changes.joinToString())
    }

    @Test fun `changed support or malformed legacy feature data refuses resource writes`() {
        for (altered in listOf(false, true)) {
            val source = project("refusal-$altered")
            val resource = put(source, "src/main/resources/data/example/worldgen/configured_feature/patch.json", if (altered)
                """{"type":"minecraft:random_patch","config":{"feature":"example:child"}}""" else """{"type":"minecraft:flower","config":{}}""")
            if (altered) put(source, "src/main/java/com/modporter/generated/example/v2612/worldgen/LegacyRandomPatchFeature.java", "package changed; class LegacyRandomPatchFeature {}")
            val before = resource.readText()
            val result = Neo2612ResourcesPass(context()).apply(source)
            assertTrue(result.errors.isNotEmpty(), result.toString())
            assertEquals(before, resource.readText())
        }
    }
}
