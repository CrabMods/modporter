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

class Neo2612TransferContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }
    @Test fun `item handler query preserves single stack evaluation and rejects provider implementations`() {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "net/neoforged/neoforge/items/IItemHandler.java" to "package net.neoforged.neoforge.items; public interface IItemHandler { int getSlots(); }",
            "net/neoforged/neoforge/capabilities/ItemCapability.java" to "package net.neoforged.neoforge.capabilities; public class ItemCapability<T> {}",
            "net/neoforged/neoforge/capabilities/Capabilities.java" to """
                package net.neoforged.neoforge.capabilities;
                public class Capabilities { public static class ItemHandler {
                    public static final ItemCapability<net.neoforged.neoforge.items.IItemHandler> ITEM = new ItemCapability<>();
                } }
            """.trimIndent(),
            "net/minecraft/world/item/ItemStack.java" to """
                package net.minecraft.world.item;
                public class ItemStack {
                    public <T> T getCapability(net.neoforged.neoforge.capabilities.ItemCapability<T> capability) { return null; }
                }
            """.trimIndent()
        ).forEach { (name, value) -> put(api, name, value) }
        val file = put(source, "src/main/java/example/Consumer.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.capabilities.Capabilities;
            import net.neoforged.neoforge.items.IItemHandler;
            class Consumer {
                static ItemStack stack() { return null; }
                int count() {
                    IItemHandler handler = stack().getCapability(Capabilities.ItemHandler.ITEM);
                    return handler == null ? 0 : handler.getSlots();
                }
            }
        """.trimIndent())
        fun run(): com.modporter.core.pipeline.PassResult {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        }
        val provider = put(source, "src/main/java/example/Provider.java", """
            package example;
            import net.neoforged.neoforge.items.IItemHandler;
            class Provider implements IItemHandler { public int getSlots() { return 1; } }
        """.trimIndent())
        val before = file.readText()
        val rejected = run()
        assertTrue(rejected.errors.any { "transactional snapshot ownership" in it }, rejected.errors.joinToString())
        assertEquals(before, file.readText())
        // Change this fixture into an unrelated provider before verifying the supported consumer contract.
        provider.writeText("package example; class Provider {}")
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("IItemHandler handler = com.modporter.generated.example.v2612.transfer.LegacyItemHandler.of(stack())"), file.readText())
        assertTrue(file.readText().contains("import net.neoforged.neoforge.items.IItemHandler;"))
        assertFalse(file.readText().contains("Capabilities.ItemHandler.ITEM"))
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/transfer/LegacyItemHandler.java").exists())
    }
}
