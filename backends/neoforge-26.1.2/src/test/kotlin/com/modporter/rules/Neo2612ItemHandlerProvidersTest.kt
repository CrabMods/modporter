package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ItemHandlerProvidersTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }
    private val provider = """
        package example;
        import net.minecraft.world.item.ItemStack;
        import net.neoforged.neoforge.items.IItemHandler;
        class Selector implements IItemHandler {
            static final int INPUT = 2;
            private final IItemHandler delegate;
            private final Side side;
            Selector(IItemHandler delegate, Side side) { this.delegate = delegate; this.side = side; }
            public int getSlots() { return delegate.getSlots(); }
            public ItemStack getStackInSlot(int slot) { return delegate.getStackInSlot(slot); }
            public int getSlotLimit(int slot) { return delegate.getSlotLimit(slot); }
            public boolean isItemValid(int slot, ItemStack stack) { return delegate.isItemValid(slot, stack); }
            public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
                if (side == null || side.equals(Side.UP)) return slot < INPUT ? delegate.insertItem(slot, stack, simulate) : stack;
                return stack;
            }
            public ItemStack extractItem(int slot, int amount, boolean simulate) {
                if (side == null || side.equals(Side.UP)) return ItemStack.EMPTY;
                return slot >= INPUT ? delegate.extractItem(slot, amount, simulate) : ItemStack.EMPTY;
            }
        }
        enum Side { UP, DOWN }
        class External { static int writes; }
    """.trimIndent()

    private fun run(label: String, text: String): Triple<com.modporter.core.pipeline.PassResult, Path, Map<String, String>> {
        val source = temp.resolve(label).createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public static final ItemStack EMPTY = new ItemStack(); }")
        put(api, "net/neoforged/neoforge/items/IItemHandler.java", """
            package net.neoforged.neoforge.items;
            import net.minecraft.world.item.ItemStack;
            public interface IItemHandler {
                int getSlots(); ItemStack getStackInSlot(int slot); int getSlotLimit(int slot);
                boolean isItemValid(int slot, ItemStack stack);
                ItemStack insertItem(int slot, ItemStack stack, boolean simulate);
                ItemStack extractItem(int slot, int amount, boolean simulate);
            }
        """)
        val file = put(source, "src/main/java/example/Selector.java", text)
        val before = snapshot(source)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Triple(Neo2612ApiTypesPass(context, { config }, { solver }).apply(source), file, before)
    }

    private fun snapshot(root: Path) = Files.walk(root).use { files -> files.filter { it.isRegularFile() }.toList()
        .associate { root.relativize(it).toString() to it.readText() } }
    private fun projectRoot(file: Path) = generateSequence(file.parent) { it.parent }
        .first { it.resolve("gradle.properties").isRegularFile() }

    @Test fun `immutable selectors retain exact source filters while becoming native resource handlers`() {
        val (result, file) = run("valid", provider)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val sourceType = StaticJavaParser.parse(provider).getClassByName("Selector").orElseThrow()
        val outputType = StaticJavaParser.parse(file.readText()).getClassByName("Selector").orElseThrow()
        assertEquals(setOf("IItemHandler", "LegacyItemHandler"), outputType.implementedTypes.map { it.nameAsString }.toSet())
        for (name in listOf("insertItem", "extractItem")) {
            assertEquals(sourceType.getMethodsByName(name).single().body.orElseThrow(), outputType.getMethodsByName(name).single().body.orElseThrow())
        }
        val helper = projectRoot(file).resolve("src/main/java/com/modporter/generated/example/v2612/transfer/LegacyItemHandler.java").readText()
        assertTrue(helper.contains("interface LegacyItemHandler extends net.neoforged.neoforge.items.IItemHandler, ResourceHandler<ItemResource>"))
    }

    @Test fun `mutable state query mutations constructor effects and dynamic constants are refused atomically`() {
        val mutations = listOf(
            provider.replace("static final int INPUT = 2;", "static int INPUT = 2;"),
            provider.replace("if (side == null || side.equals(Side.UP)) return slot < INPUT", "External.writes++; if (side == null || side.equals(Side.UP)) return slot < INPUT"),
            provider.replace("this.side = side;", "this.side = side; External.writes++;"),
            provider.replace("return delegate.getStackInSlot(slot);", "return delegate.extractItem(slot, 1, false);"),
            provider.replace("static final int INPUT = 2;", "static final int INPUT = External.writes++;"))
        for ((index, text) in mutations.withIndex()) {
            val (result, file, before) = run("refused-$index", text)
            assertTrue(result.errors.any { "transactional snapshot ownership" in it }, result.errors.joinToString())
            assertEquals(before, snapshot(projectRoot(file)))
        }
    }
}
