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

class Neo2612ClientBoundaryContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }
    @Test fun `client tooltips retain inherited server behavior and static callbacks retain explicit side dispatch`() {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "net/neoforged/api/distmarker/Dist.java" to "package net.neoforged.api.distmarker; public enum Dist { CLIENT, DEDICATED_SERVER }",
            "net/neoforged/api/distmarker/OnlyIn.java" to "package net.neoforged.api.distmarker; public @interface OnlyIn { Dist value(); }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/TooltipFlag.java" to "package net.minecraft.world.item; public interface TooltipFlag {}",
            "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public class Component {}",
            "net/minecraft/world/item/Item.java" to """
                package net.minecraft.world.item;
                public class Item { public static class TooltipContext {}
                    public void appendHoverText(ItemStack stack, TooltipContext context, java.util.List<net.minecraft.network.chat.Component> lines, TooltipFlag flag) {}
                }
            """.trimIndent()
        ).forEach { (name, value) -> put(api, name, value) }
        val file = put(source, "src/main/java/example/ClientItem.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            import net.minecraft.world.item.*;
            import net.minecraft.network.chat.Component;
            class ClientItem extends Item {
                @OnlyIn(Dist.CLIENT) @Override
                public void appendHoverText(ItemStack stack, TooltipContext context, java.util.List<Component> lines, TooltipFlag flag) { lines.add(new Component()); }
                @OnlyIn(Dist.CLIENT) static void setup() { observe(); }
                @OnlyIn(Dist.CLIENT) public int progression() { return 7; }
                static void observe() {}
            }
        """.trimIndent())
        val unsupported = put(source, "src/main/java/example/Unsupported.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            class Unsupported { @OnlyIn(Dist.CLIENT) static Object value() { return new Object(); } }
        """.trimIndent())
        val inheritedUnsupported = put(source, "src/main/java/example/Inherited.java", """
            package example;
            import net.neoforged.api.distmarker.*;
            class Parent { int inheritedGetter() { return 1; } }
            class Inherited extends Parent {
                @OnlyIn(Dist.CLIENT) int inheritedGetter() { return 2; }
            }
        """.trimIndent())
        fun run(): com.modporter.core.pipeline.PassResult {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        }
        val before = file.readText()
        val refused = run()
        assertTrue(refused.errors.any { "return values" in it }, refused.errors.joinToString())
        assertTrue(refused.errors.any { "inheritedGetter" in it }, refused.errors.joinToString())
        assertEquals(before, file.readText())
        unsupported.writeText("package example; class Unsupported {}")
        inheritedUnsupported.writeText("package example; class Inherited {}")
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertFalse(output.contains("@OnlyIn"), output)
        assertTrue(output.contains("getDist() != net.neoforged.api.distmarker.Dist.CLIENT"), output)
        assertTrue(output.contains("super.appendHoverText(stack, context, modporterTooltipDisplay, lines, flag);"), output)
        assertTrue(output.contains("lines.accept(new Component())"), output)
        assertTrue(output.contains("return;"), output)
        assertTrue(output.contains("observe();"), output)
        assertTrue(output.contains("throw new java.lang.NoSuchMethodError(\"Client-only method: example.ClientItem.progression()\")"), output)
        assertTrue(output.contains("return 7;"), output)
    }
}
