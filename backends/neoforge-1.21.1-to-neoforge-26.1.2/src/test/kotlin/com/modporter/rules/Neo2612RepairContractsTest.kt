package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612BuildPass
import com.modporter.rules.neoforge1211to2612.Neo2612RepairContracts
import com.modporter.dependencies.PortCandidateCatalog
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RepairContractsTest {
    @TempDir lateinit var temp: Path
    private fun context() = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private fun put(root: Path, path: String, text: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(text) }
    @Test fun `material repair becomes a target component while project repair methods remain callable`() {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient { public boolean test(net.minecraft.world.item.ItemStack stack) { return false; } }",
            "net/minecraft/world/item/Tier.java" to "package net.minecraft.world.item; public interface Tier { int getUses(); net.minecraft.world.item.crafting.Ingredient getRepairIngredient(); }",
            "net/minecraft/world/item/Item.java" to """
                package net.minecraft.world.item;
                public class Item {
                    public static class Properties { public Properties durability(int value) { return this; } }
                    public Item(Properties properties) {}
                    public boolean isValidRepairItem(ItemStack original, ItemStack repair) { return false; }
                }
            """.trimIndent()
        ).forEach { (name, text) -> put(api, name, text) }
        val base = put(source, "src/main/java/example/Base.java", """
            package example;
            import net.minecraft.world.item.*;
            class Base extends Item {
                Base(Properties properties) { super(properties); }
                @Override public boolean isValidRepairItem(ItemStack original, ItemStack repair) { return false; }
            }
        """.trimIndent())
        val material = put(source, "src/main/java/example/Material.java", """
            package example;
            import net.minecraft.world.item.*;
            class Material extends Base {
                private final Tier material;
                Material(Properties properties, Tier material) { super(properties.durability(material.getUses())); this.material = material; }
                @Override public boolean isValidRepairItem(ItemStack original, ItemStack repair) { return this.material.getRepairIngredient().test(repair); }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(material.readText().contains("super(properties.durability(material.durability()).repairable(material.repairItems()))"), material.readText())
        assertTrue(material.readText().contains("return repair.is(this.material.repairItems())"), material.readText())
        assertFalse(base.readText().contains("@Override"), base.readText())
        assertTrue(base.readText().contains("boolean isValidRepairItem"))
    }
    @Test fun `a constant item tag repair test becomes the repairable tag component and other predicates consult the anvil mixin`() {
        val source = temp.resolve("tag").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("tag-api")
        mapOf(
            "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public boolean is(net.minecraft.tags.TagKey<Item> tag) { return false; } }",
            "net/minecraft/tags/ItemTags.java" to "package net.minecraft.tags; public class ItemTags { public static final TagKey<net.minecraft.world.item.Item> PLANKS = null; }",
            "net/minecraft/world/item/ShieldItem.java" to "package net.minecraft.world.item; public class ShieldItem extends Item { public ShieldItem(Properties properties) { super(properties); } @Override public boolean isValidRepairItem(ItemStack original, ItemStack repair) { return false; } }",
            "net/minecraft/world/item/Item.java" to """
                package net.minecraft.world.item;
                public class Item {
                    public static class Properties {}
                    public Item(Properties properties) {}
                    public boolean isValidRepairItem(ItemStack original, ItemStack repair) { return false; }
                }
            """.trimIndent()
        ).forEach { (name, text) -> put(api, name, text) }
        put(source, "src/main/java/example/Tags.java", """
            package example;
            public class Tags { public static final net.minecraft.tags.TagKey<net.minecraft.world.item.Item> INGOTS = new net.minecraft.tags.TagKey<>(); }
        """.trimIndent())
        val chain = put(source, "src/main/java/example/Chain.java", """
            package example;
            import net.minecraft.world.item.*;
            public class Chain extends Item {
                public Chain(Properties properties) { super(properties); }
                public Chain() { this(new Properties()); }
                @Override public boolean isValidRepairItem(ItemStack stack, ItemStack repairItem) { return repairItem.is(Tags.INGOTS); }
            }
        """.trimIndent())
        fun run(): com.modporter.core.pipeline.PassResult {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            return Neo2612ApiTypesPass(context(), { config }, { solver }).apply(source)
        }
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = chain.readText()
        assertTrue(text.contains("public Chain(Properties properties) { super(properties.repairable(Tags.INGOTS)); }"), text)
        assertTrue(text.contains("public Chain() { this(new Properties()); }") && !text.contains("@Override"), text)
        assertTrue(text.contains("return repairItem.is(Tags.INGOTS);"), text)
        // A predicate with an overriding subclass stays a method the generated anvil mixin consults.
        put(source, "src/main/java/example/Chain.java", """
            package example;
            import net.minecraft.world.item.*;
            public class Chain extends Item {
                public Chain(Properties properties) { super(properties); }
                @Override public boolean isValidRepairItem(ItemStack stack, ItemStack repairItem) { return repairItem.is(Tags.INGOTS); }
            }
        """.trimIndent())
        val heavy = put(source, "src/main/java/example/Heavy.java", """
            package example;
            import net.minecraft.world.item.*;
            public class Heavy extends Chain {
                public Heavy(Properties properties) { super(properties); }
                @Override public boolean isValidRepairItem(ItemStack stack, ItemStack repairItem) { return false; }
            }
        """.trimIndent())
        val guard = put(source, "src/main/java/example/Guard.java", """
            package example;
            import net.minecraft.world.item.*;
            public class Guard extends ShieldItem {
                public Guard(Properties properties) { super(properties); }
                @Override public boolean isValidRepairItem(ItemStack stack, ItemStack repair) { return repair.is(Tags.INGOTS) || !repair.is(Tags.INGOTS) && super.isValidRepairItem(stack, repair); }
            }
        """.trimIndent())
        val bow = put(source, "src/main/java/example/Bow.java", """
            package example;
            import net.minecraft.world.item.*;
            public class Bow extends Item {
                public Bow(Properties properties) { super(properties); }
                @Override public boolean isValidRepairItem(ItemStack stack, ItemStack repair) { return stack == repair || super.isValidRepairItem(stack, repair); }
            }
        """.trimIndent())
        val dispatched = run()
        assertTrue(dispatched.errors.isEmpty(), dispatched.errors.joinToString())
        val chains = chain.readText()
        assertTrue(chains.contains("public Chain(Properties properties) { super(properties); }") && !chains.contains("@Override") &&
            chains.contains("return repairItem.is(Tags.INGOTS);"), chains)
        // Heavy still overrides the project method.
        assertTrue(heavy.readText().contains("@Override public boolean isValidRepairItem(ItemStack stack, ItemStack repairItem) { return false; }"), heavy.readText())
        assertTrue(guard.readText().contains("return repair.is(Tags.INGOTS) || !repair.is(Tags.INGOTS) && repair.is(net.minecraft.tags.ItemTags.PLANKS);"), guard.readText())
        assertTrue(bow.readText().contains("return stack == repair || false;") && !bow.readText().contains("@Override"), bow.readText())
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612")
        val predicates = generated.resolve("items/LegacyRepairPredicates.java").readText()
        for (type in listOf("example.Bow", "example.Chain", "example.Guard", "example.Heavy")) {
            assertTrue(predicates.contains("if (item instanceof $type source) {\n            return source.isValidRepairItem(stack, repair);"), predicates)
        }
        val mixin = generated.resolve("mixin/LegacyAnvilRepairMixin.java").readText()
        assertTrue(mixin.contains("@WrapOperation(method = \"createResultInternal()V\"") &&
            mixin.contains("com.modporter.generated.example.v2612.items.LegacyRepairPredicates.isValidRepairItem(input, addition)"), mixin)
    }

    @Test fun `general getRepairIngredient test calls rewrite to repairItems inside dispatched isValidRepairItem`() {
        val source = temp.resolve("general-repair-test")
        val api = temp.resolve("general-repair-api")
        put(source, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item { public static class Properties {} public boolean isValidRepairItem(ItemStack s, ItemStack r) { return false; } }")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public Item getItem() { return null; } }")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", "package net.minecraft.world.item.crafting; public class Ingredient { public boolean test(net.minecraft.world.item.ItemStack s) { return false; } }")
        put(api, "net/minecraft/world/item/Tier.java", "package net.minecraft.world.item; public interface Tier { net.minecraft.world.item.crafting.Ingredient getRepairIngredient(); }")
        put(api, "net/minecraft/world/item/ArmorItem.java", "package net.minecraft.world.item; public class ArmorItem extends Item {}")
        put(api, "net/minecraft/world/item/BlockItem.java", "package net.minecraft.world.item; public class BlockItem extends Item {}")
        val skillet = put(source, "src/main/java/example/Skillet.java", """
            package example;
            import net.minecraft.world.item.*;
            public class Skillet extends BlockItem {
                public static final Tier SKILLET_TIER = null;
                @Override
                public boolean isValidRepairItem(ItemStack stack, ItemStack repair) {
                    return SKILLET_TIER.getRepairIngredient().test(repair) || false;
                }
            }
        """.trimIndent())
        val parser = com.github.javaparser.JavaParser(com.github.javaparser.ParserConfiguration()
            .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(
                com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
                    com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(api),
                    com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(source.resolve("src/main/java")),
                    com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver()
                )
            )))
        val unit = parser.parse(skillet).result.orElseThrow()
        val planner = Neo2612RepairContracts(source, listOf(unit))
        planner.plan(unit).forEach { it() }
        val printed = unit.toString()
        assertTrue(printed.contains("(repair).is((SKILLET_TIER).repairItems())"), printed)
    }

    @Test fun `dependency pin rewrites only real declarations and preserves configuration documentation and unrelated libraries`() {
        val source = temp.resolve("build").createDirectories()
        val build = put(source, "build.gradle", """
            // compileOnly "mezz.jei:jei-1.21.1-neoforge:19.21.2.313"
            def example = 'mezz.jei:jei-1.21.1-neoforge:19.21.2.313'
            dependencies {
                compileOnly "mezz.jei:jei-1.21.1-common-api:19.21.2.313"
                runtimeOnly("mezz.jei:jei-1.21.1-neoforge:19.21.2.313")
                compileOnly "net.fabricmc:fabric-loader:0.16.14"
            }
        """.trimIndent())
        val pass = Neo2612BuildPass(context())
        val before = build.readText()
        assertTrue(pass.analyze(source).errors.isEmpty())
        assertEquals(before, build.readText())
        val result = pass.apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = build.readText()
        assertTrue(output.contains("compileOnly \"mezz.jei:jei-26.1.2-common-api:29.53.0.115\""), output)
        assertTrue(output.contains("runtimeOnly(\"mezz.jei:jei-26.1.2-neoforge:29.53.0.115\")"), output)
        assertTrue(output.contains("compileOnly \"net.fabricmc:fabric-loader:0.16.14\""), output)
        assertTrue(output.contains("// compileOnly \"mezz.jei:jei-1.21.1-neoforge:19.21.2.313\""))
        assertTrue(output.contains("def example = 'mezz.jei:jei-1.21.1-neoforge:19.21.2.313'"))
        assertEquals(0, pass.apply(source).changeCount)
    }
    @Test fun `verified generated dependency retains its compile-only configuration and non-transitive pin`() {
        val source = temp.resolve("candidate-build").createDirectories()
        val build = put(source, "build.gradle.kts", "dependencies {\n    compileOnly(\"example:source:1\")\n}\n")
        val artifact = put(temp, "maven/example/port/2/port-2.jar", "integrity fixture, never used as compiler input")
        val receipt = put(temp, "receipt.json", "{\"fixture\":true}")
        fun sha(path: Path) = java.security.MessageDigest.getInstance("SHA-256").digest(path.readBytes()).joinToString("") { "%02x".format(it) }
        val catalog = put(temp, "catalog.json", """
            {"schemaVersion":1,"candidates":[{
                "sourceModule":"example:source","targetPlatform":"neoforge@26.1.2",
                "coordinate":"example:port:2","repository":"maven","sha256":"${sha(artifact)}",
                "upstreamUrl":"https://example.invalid/source","sourceRevision":"${"a".repeat(40)}",
                "license":"MIT","packagePrefixes":["example."],"validationReceipt":"receipt.json",
                "validationReceiptSha256":"${sha(receipt)}","transitive":false
            }]}
        """.trimIndent())
        val pass = Neo2612BuildPass(context(), PortCandidateCatalog.load(catalog))
        val result = pass.apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(build.readText().contains("compileOnly(\"example:port:2\") { setTransitive(false) }"), build.readText())
        assertEquals(0, pass.apply(source).changeCount)

        for ((file, option) in listOf("build.gradle" to "transitive = false",
            "build.gradle.kts" to "isTransitive = false", "build.gradle" to "setTransitive(false)")) {
            val module = temp.resolve("preserve-" + option.hashCode()).createDirectories()
            val script = put(module, file, "dependencies {\n    runtimeOnly(\"example:source:1\") { $option }\n}\n")
            val planned = Neo2612BuildPass(context(), PortCandidateCatalog.load(catalog))
            val migrated = planned.apply(module)
            assertTrue(migrated.errors.isEmpty(), migrated.errors.joinToString())
            assertTrue(script.readText().contains("runtimeOnly(\"example:port:2\") { $option }"), script.readText())
            assertEquals(0, planned.apply(module).changeCount)
        }
        for (option in listOf("transitive = true", "transitive = false; exclude group: 'other'", "custom()")) {
            val module = temp.resolve("reject-" + option.hashCode()).createDirectories()
            val script = put(module, "build.gradle", "dependencies {\n    runtimeOnly(\"example:source:1\") { $option }\n}\n")
            val before = script.readText()
            val rejected = Neo2612BuildPass(context(), PortCandidateCatalog.load(catalog)).apply(module)
            assertTrue(rejected.errors.isNotEmpty(), option)
            assertEquals(before, script.readText())
        }
    }
    @Test fun `bundled config dependency replaces only its duplicate runtime edge in both Gradle DSLs`() {
        for (kotlin in listOf(false, true)) {
            val source = temp.resolve(if (kotlin) "kotlin" else "groovy").createDirectories()
            val compile = if (kotlin) "compileOnly(\"mezz.jei:jei-1.21.1-neoforge:19.21.2.313\")" else "compileOnly \"mezz.jei:jei-1.21.1-neoforge:19.21.2.313\""
            val runtime = if (kotlin) "runtimeOnly(\"mezz.jei:jei-1.21.1-neoforge:19.21.2.313\")" else "runtimeOnly \"mezz.jei:jei-1.21.1-neoforge:19.21.2.313\""
            val build = put(source, if (kotlin) "build.gradle.kts" else "build.gradle", """
                dependencies {
                    $compile
                    $runtime
                }
            """.trimIndent())
            val pass = Neo2612BuildPass(context())
            val result = pass.apply(source)
            assertTrue(result.errors.isEmpty(), result.errors.joinToString())
            val output = build.readText()
            val expected = if (kotlin) "exclude(group = \"net.mezzdev.config\", module = \"mezz_config-26.1.2-neoforge\")"
                else "exclude(group: \"net.mezzdev.config\", module: \"mezz_config-26.1.2-neoforge\")"
            assertTrue(output.contains("runtimeOnly(\"mezz.jei:jei-26.1.2-neoforge:29.53.0.115\") { $expected }"), output)
            assertTrue(output.contains(compile.replace("jei-1.21.1-neoforge:19.21.2.313", "jei-26.1.2-neoforge:29.53.0.115") + "\n"), output)
            assertEquals(0, pass.apply(source).changeCount)
        }
    }
}
