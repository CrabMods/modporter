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

/** A type delta listed before the delta of a type nested in it must not lose the nested rename. */
class Neo2612TypeRenameOrderTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    @Test fun `a type nested in a renamed generic type keeps its own rename whatever the delta order`() {
        val root = temp.resolve("project").createDirectories()
        val api = temp.resolve("api")
        put(root, "gradle.properties", "mod_id=example\n")
        // api-types.json lists SimpleCraftingRecipeSerializer (outer) before FarmBlock (inner).
        put(api, "net/minecraft/world/item/crafting/SimpleCraftingRecipeSerializer.java",
            "package net.minecraft.world.item.crafting; public class SimpleCraftingRecipeSerializer<T> {}")
        put(api, "net/minecraft/world/level/block/FarmBlock.java", "package net.minecraft.world.level.block; public class FarmBlock {}")
        put(root, "src/main/java/example/Serializers.java", """
            package example;
            import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
            import net.minecraft.world.level.block.FarmBlock;
            public class Serializers {
                public static SimpleCraftingRecipeSerializer<FarmBlock> farmland() { return null; }
                public static Object cast(Object value) { return (SimpleCraftingRecipeSerializer<FarmBlock>) value; }
            }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = root.resolve("src/main/java/example/Serializers.java").readText()
        assertTrue(out.contains("public static RecipeSerializer<FarmlandBlock> farmland()"), out)
        assertTrue(out.contains("(RecipeSerializer<FarmlandBlock>) value"), out)
        assertFalse(out.contains("FarmBlock"), out)
    }

    @Test fun `a moved owner type keeps its member type printable inside type arguments`() {
        // Registrate shape: Criterion<EnterBlockTrigger.TriggerInstance>, where only the owner's package moved.
        val root = temp.resolve("member").createDirectories()
        val api = temp.resolve("member-api")
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/advancements/Criterion.java", "package net.minecraft.advancements; public class Criterion<T> {}")
        put(api, "net/minecraft/advancements/critereon/EnterBlockTrigger.java",
            "package net.minecraft.advancements.critereon; public class EnterBlockTrigger { public static class TriggerInstance {} }")
        put(root, "src/main/java/example/Triggers.java", """
            package example;
            import java.util.List;
            import net.minecraft.advancements.Criterion;
            import net.minecraft.advancements.critereon.EnterBlockTrigger;
            public class Triggers {
                public static Criterion<EnterBlockTrigger.TriggerInstance> insideOf() { return null; }
                public static List<Criterion<EnterBlockTrigger.TriggerInstance>> all() { return null; }
                public static EnterBlockTrigger.TriggerInstance instance() { return null; }
            }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = root.resolve("src/main/java/example/Triggers.java").readText()
        assertFalse(out.contains("critereon"), out)
        assertEquals(3, Regex("""criterion\.EnterBlockTrigger\.TriggerInstance|\bEnterBlockTrigger\.TriggerInstance""").findAll(out).count(), out)
        assertTrue(out.contains("insideOf()") && out.contains("all()") && out.contains("instance()"), out)
    }

    @Test fun `the model data builder keeps both nested type spellings after the package move`() {
        val root = temp.resolve("model-data").createDirectories()
        val api = temp.resolve("model-data-api")
        put(root, "gradle.properties", "mod_id=example\n")
        val oldPackage = "net.neoforged.neoforge.client.model.data"
        val newPackage = "net.neoforged.neoforge.model.data"
        put(api, "${oldPackage.replace('.', '/')}/ModelData.java", """
            package $oldPackage;
            public class ModelData { public static class Builder {} }
        """)
        val file = put(root, "src/main/java/example/Models.java", """
            package example;
            import $oldPackage.ModelData;
            import $oldPackage.ModelData.Builder;
            public class Models {
                public ModelData.Builder model(Builder builder) { return builder; }
            }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("import $newPackage.ModelData.Builder;"), output)
        assertTrue(output.contains("$newPackage.ModelData.Builder model($newPackage.ModelData.Builder builder)"), output)
        assertFalse(output.contains(oldPackage), output)
    }

    @Test fun `a renamed anonymous class creation keeps the comments and layout of its body`() {
        val root = temp.resolve("anonymous").createDirectories()
        val api = temp.resolve("anonymous-api")
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/advancements/critereon/EnterBlockTrigger.java",
            "package net.minecraft.advancements.critereon; public class EnterBlockTrigger { public int value() { return 0; } public static class TriggerInstance {} }")
        put(root, "src/main/java/example/Anonymous.java", """
            package example;
            import net.minecraft.advancements.critereon.EnterBlockTrigger;
            public class Anonymous {
                public static Object make() {
                    return new EnterBlockTrigger() {
                        // Overridden for the anonymous trigger.
                        @Override
                        public int value() {
                            return 1; /* keep */
                        }
                    };
                }
                public static Object member() {
                    return new EnterBlockTrigger.TriggerInstance() {
                        // A member type with a body.
                    };
                }
            }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = root.resolve("src/main/java/example/Anonymous.java").readText()
        assertFalse(out.contains("critereon"), out)
        assertTrue(out.contains("// Overridden for the anonymous trigger."), out)
        assertTrue(out.contains("return 1; /* keep */"), out)
        assertTrue(out.contains("// A member type with a body."), out)
        assertTrue(Regex("""new (net\.minecraft\.advancements\.criterion\.)?EnterBlockTrigger\(\) \{""").containsMatchIn(out), out)
        assertTrue(Regex("""new (net\.minecraft\.advancements\.criterion\.)?EnterBlockTrigger\.TriggerInstance\(\) \{""").containsMatchIn(out), out)
    }
}
