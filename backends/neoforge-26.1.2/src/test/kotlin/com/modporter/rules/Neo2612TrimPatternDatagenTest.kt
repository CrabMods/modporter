// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612TrimPatternDatagen
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612TrimPatternDatagenTest {
    @TempDir lateinit var temp: Path

    private enum class Call { NONE, NATIVE, FOREIGN, SOURCE_NATIVE_FQN }

    private fun put(root: Path, path: String, text: String) = root.resolve(path).also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent() + "\n")
    }

    private fun pattern(root: Path, namespace: String, key: String, json: String, generated: Boolean = false) = put(
        root,
        "src/${if (generated) "generated" else "main"}/resources/data/$namespace/trim_pattern/$key.json",
        json
    )

    private fun units(root: Path, call: Call): List<CompilationUnit> {
        val api = root.resolve("api").createDirectories()
        put(api, "net/minecraft/world/item/crafting/Ingredient.java",
            "package net.minecraft.world.item.crafting; public final class Ingredient {}")
        put(api, "net/minecraft/data/recipes/RecipeCategory.java",
            "package net.minecraft.data.recipes; public enum RecipeCategory { TOOLS }")
        val builderPackage = if (call == Call.FOREIGN) "example" else "net.minecraft.data.recipes"
        val builderRoot = if (call == Call.SOURCE_NATIVE_FQN) root.resolve("src/main/java") else api
        if (call != Call.NONE) put(builderRoot, "${builderPackage.replace('.', '/')}/SmithingTrimRecipeBuilder.java", """
            package $builderPackage;
            public final class SmithingTrimRecipeBuilder {
                public static SmithingTrimRecipeBuilder smithingTrim(
                    net.minecraft.world.item.crafting.Ingredient template,
                    net.minecraft.world.item.crafting.Ingredient base,
                    net.minecraft.world.item.crafting.Ingredient addition,
                    net.minecraft.data.recipes.RecipeCategory category
                ) { return null; }
            }
        """)
        put(root, "src/main/java/example/Recipes.java", if (call != Call.NONE) """
            package example;
            import net.minecraft.data.recipes.RecipeCategory;
            import $builderPackage.SmithingTrimRecipeBuilder;
            import net.minecraft.world.item.crafting.Ingredient;
            final class Recipes {
                static void build(Ingredient template, Ingredient base, Ingredient addition) {
                    SmithingTrimRecipeBuilder.smithingTrim(template, base, addition, RecipeCategory.TOOLS);
                }
            }
        """ else "package example; final class Recipes {}")
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        return java.nio.file.Files.walk(root.resolve("src/main/java")).use { stream ->
            stream.filter { it.extension == "java" }.sorted().map { source ->
                val result = JavaParser(config).parse(source)
                assertTrue(result.isSuccessful, result.problems.joinToString("\n"))
                result.result.orElseThrow()
            }.toList()
        }
    }

    @Test fun `native trim recipe contributes real module pattern values without a mod id`() {
        val project = temp.resolve("source-values").createDirectories()
        val module = project.resolve("loader").createDirectories()
        put(module, "build.gradle", "plugins { id 'net.neoforged.moddev' }")
        pattern(module, "alpha", "nested/mechanical", """
            {
              "asset_id": "alpha:visual/mechanical",
              "description": "Quoted \"path\\name\"\nline",
              "template_item": "alpha:mechanical_template",
              "decal": true
            }
        """)
        pattern(module, "beta", "translated", """
            {
              "asset_id": "beta:translated",
              "description": {"translate": "trim_pattern.beta.translated"},
              "template_item": "beta:translated_template"
            }
        """)
        val bootstrap = assertNotNull(Neo2612TrimPatternDatagen(project, units(module, Call.NATIVE)).bootstrap())
        assertEquals("TRIM_PATTERN", bootstrap.registry)
        assertEquals("bootstrapTrimPatterns", bootstrap.method)
        assertFalse(project.resolve("gradle.properties").exists())
        assertFalse(module.resolve("gradle.properties").exists())
        assertContains(bootstrap.source,
            "net.minecraft.resources.ResourceKey.create(\n                        net.minecraft.core.registries.Registries.TRIM_PATTERN")
        assertContains(bootstrap.source, "net.minecraft.resources.Identifier.parse(\"alpha:nested/mechanical\")")
        assertContains(bootstrap.source, "net.minecraft.resources.Identifier.parse(\"alpha:visual/mechanical\")")
        assertContains(bootstrap.source, "net.minecraft.network.chat.Component.literal(\"Quoted \\\"path\\\\name\\\"\\nline\")")
        assertContains(bootstrap.source, "net.minecraft.network.chat.Component.translatable(\"trim_pattern.beta.translated\")")
        assertContains(bootstrap.source, "                        true));")
        assertContains(bootstrap.source, "                        false));")
        assertFalse("smc:" in bootstrap.source)
        assertTrue(bootstrap.notes.isNotEmpty())
        val parsed = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
            .parse("final class LegacyDatagenRegistries {\n${bootstrap.source}\n}\n")
        assertTrue(parsed.isSuccessful, parsed.problems.joinToString("\n"))
        verifyEmittedBootstrap(project, bootstrap.source)
    }

    @Test fun `missing native call source lookalikes or missing canonical patterns are a no-op`() {
        val noCall = temp.resolve("no-call").createDirectories()
        pattern(noCall, "example", "broken", "{ this is deliberately not json }")
        assertNull(Neo2612TrimPatternDatagen(noCall, units(noCall, Call.NONE)).bootstrap())

        val noPatterns = temp.resolve("no-patterns").createDirectories()
        assertNull(Neo2612TrimPatternDatagen(noPatterns, units(noPatterns, Call.NATIVE)).bootstrap())

        for (kind in listOf(Call.FOREIGN, Call.SOURCE_NATIVE_FQN)) {
            val lookalike = temp.resolve("lookalike-${kind.name.lowercase()}").createDirectories()
            pattern(lookalike, "example", "broken", "{ this is deliberately not json }")
            assertNull(Neo2612TrimPatternDatagen(lookalike, units(lookalike, kind)).bootstrap())
            assertFalse(lookalike.resolve("gradle.properties").exists())
        }
        assertFalse(noCall.resolve("gradle.properties").exists())
        assertFalse(noPatterns.resolve("gradle.properties").exists())
    }

    @Test fun `unknown conditional duplicate and generated patterns refuse a bootstrap`() {
        val cases = listOf<Pair<String, (Path) -> Unit>>(
            "unknown-description" to { root ->
                pattern(root, "example", "unknown", """
                    {"asset_id":"example:unknown","description":{"translate":"trim.example","with":[]},"template_item":"example:template"}
                """)
            },
            "conditional" to { root ->
                pattern(root, "example", "conditional", """
                    {"asset_id":"example:conditional","description":"Conditional","template_item":"example:template","neoforge:conditions":[]}
                """)
            },
            "duplicate-template" to { root ->
                pattern(root, "example", "one", """
                    {"asset_id":"example:one","description":"One","template_item":"example:template"}
                """)
                pattern(root, "example", "two", """
                    {"asset_id":"example:two","description":"Two","template_item":"example:template"}
                """)
            },
            "missing-template" to { root ->
                pattern(root, "example", "missing-template", """
                    {"asset_id":"example:missing_template","description":"Missing template"}
                """)
            },
            "invalid-asset" to { root ->
                pattern(root, "example", "invalid-asset", """
                    {"asset_id":"Example:UPPER","description":"Invalid asset","template_item":"example:template"}
                """)
            },
            "nonboolean-decal" to { root ->
                pattern(root, "example", "nonboolean", """
                    {"asset_id":"example:nonboolean","description":"Nonboolean","template_item":"example:template","decal":"false"}
                """)
            },
            "generated-root" to { root ->
                pattern(root, "example", "source", """
                    {"asset_id":"example:source","description":"Source","template_item":"example:source_template"}
                """)
                pattern(root, "example", "generated", """
                    {"asset_id":"example:generated","description":"Generated","template_item":"example:generated_template"}
                """, generated = true)
            },
            "generated-only" to { root ->
                pattern(root, "example", "generated", """
                    {"asset_id":"example:generated","description":"Generated","template_item":"example:generated_template"}
                """, generated = true)
            },
            "carried-root" to { root ->
                pattern(root, "example", "source", """
                    {"asset_id":"example:source","description":"Source","template_item":"example:source_template"}
                """)
                put(root, "src/carried/resources/data/example/trim_pattern/carried.json", """
                    {"asset_id":"example:carried","description":"Carried","template_item":"example:carried_template"}
                """)
            }
        )
        for ((name, setup) in cases) {
            val root = temp.resolve("refuse-$name").createDirectories()
            setup(root)
            val failure = assertFailsWith<IllegalArgumentException>(name) {
                Neo2612TrimPatternDatagen(root, units(root, Call.NATIVE)).bootstrap()
            }
            assertTrue("trim pattern" in failure.message.orEmpty().lowercase(), failure.message)
        }
    }

    private fun verifyEmittedBootstrap(root: Path, bootstrap: String) {
        val sources = root.resolve("bootstrap-runtime/sources").createDirectories()
        put(sources, "probe/LegacyDatagenRegistries.java", """
            package probe;
            public final class LegacyDatagenRegistries {
            $bootstrap
                public static String verify() {
                    net.minecraft.data.worldgen.BootstrapContext<net.minecraft.world.item.equipment.trim.TrimPattern> context =
                        new net.minecraft.data.worldgen.BootstrapContext<>();
                    bootstrapTrimPatterns(context);
                    net.minecraft.resources.ResourceKey<net.minecraft.world.item.equipment.trim.TrimPattern> key =
                        net.minecraft.resources.ResourceKey.create(
                            net.minecraft.core.registries.Registries.TRIM_PATTERN,
                            net.minecraft.resources.Identifier.parse("alpha:nested/mechanical"));
                    return context.values().get(key).description().value();
                }
            }
        """)
        mapOf(
            "net/minecraft/core/Registry.java" to "package net.minecraft.core; public final class Registry<T> {}",
            "net/minecraft/resources/Identifier.java" to """
                package net.minecraft.resources;
                public record Identifier(String value) { public static Identifier parse(String value) { return new Identifier(value); } }
            """,
            "net/minecraft/resources/ResourceKey.java" to """
                package net.minecraft.resources;
                public record ResourceKey<T>(Identifier identifier) {
                    public static <T> ResourceKey<T> create(net.minecraft.core.Registry<T> registry, Identifier identifier) {
                        return new ResourceKey<>(identifier);
                    }
                }
            """,
            "net/minecraft/core/registries/Registries.java" to """
                package net.minecraft.core.registries;
                public final class Registries {
                    public static final net.minecraft.core.Registry<net.minecraft.world.item.equipment.trim.TrimPattern> TRIM_PATTERN =
                        new net.minecraft.core.Registry<>();
                }
            """,
            "net/minecraft/network/chat/Component.java" to """
                package net.minecraft.network.chat;
                public record Component(String kind, String value) {
                    public static Component literal(String value) { return new Component("literal", value); }
                    public static Component translatable(String value) { return new Component("translate", value); }
                }
            """,
            "net/minecraft/world/item/equipment/trim/TrimPattern.java" to """
                package net.minecraft.world.item.equipment.trim;
                public record TrimPattern(net.minecraft.resources.Identifier assetId,
                    net.minecraft.network.chat.Component description, boolean decal) {}
            """,
            "net/minecraft/data/worldgen/BootstrapContext.java" to """
                package net.minecraft.data.worldgen;
                public final class BootstrapContext<T> {
                    private final java.util.Map<net.minecraft.resources.ResourceKey<T>, T> values = new java.util.LinkedHashMap<>();
                    public void register(net.minecraft.resources.ResourceKey<T> key, T value) { values.put(key, value); }
                    public java.util.Map<net.minecraft.resources.ResourceKey<T>, T> values() { return values; }
                }
            """
        ).forEach { (name, source) -> put(sources, name, source) }
        val classes = root.resolve("bootstrap-runtime/classes").createDirectories()
        val diagnostics = java.io.ByteArrayOutputStream()
        val files = java.nio.file.Files.walk(sources).use { stream ->
            stream.filter { it.extension == "java" }.map { it.toString() }.sorted().toList()
        }
        val args = listOf("--release", "17", "-proc:none", "-d", classes.toString()) + files
        assertEquals(0, assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler()).run(
            null, diagnostics, diagnostics, *args.toTypedArray()), diagnostics.toString())
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            assertEquals("Quoted \"path\\name\"\nline",
                loader.loadClass("probe.LegacyDatagenRegistries").getMethod("verify").invoke(null))
        }
    }
}
