package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612BuildPass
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
    @Test fun `dependency pin rewrites only real declarations and preserves configuration documentation and absent target dependencies`() {
        val source = temp.resolve("build").createDirectories()
        val build = put(source, "build.gradle", """
            // compileOnly "mezz.jei:jei-1.21.1-neoforge:19.21.2.313"
            def example = 'mezz.jei:jei-1.21.1-neoforge:19.21.2.313'
            dependencies {
                compileOnly "mezz.jei:jei-1.21.1-common-api:19.21.2.313"
                runtimeOnly("mezz.jei:jei-1.21.1-neoforge:19.21.2.313")
                compileOnly "vazkii.botania:botania-neoforge-1.21.1:452-SNAPSHOT"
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
        assertTrue(output.contains("compileOnly \"vazkii.botania:botania-neoforge-1.21.1:452-SNAPSHOT\""), output)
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
