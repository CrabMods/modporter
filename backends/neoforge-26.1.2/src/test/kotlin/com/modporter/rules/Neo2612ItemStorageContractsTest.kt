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

class Neo2612ItemStorageContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also {
        it.parent.createDirectories(); it.writeText(text.trimIndent())
    }
    private val source = """
        package example;
        import net.neoforged.neoforge.items.ItemStackHandler;
        import net.minecraft.nbt.CompoundTag;
        import net.minecraft.core.HolderLookup;
        class Storage {
            int changed;
            ItemStackHandler create() {
                return new ItemStackHandler(size()) {
                    @Override public int getSlotLimit(int slot) { return 1; }
                    @Override protected void onContentsChanged(int slot) {
                        changed++;
                        super.onContentsChanged(slot);
                    }
                };
            }
            int size() { return 6; }
            ItemStackHandler inventory() { return null; }
            HolderLookup.Provider registries() { return null; }
            CompoundTag tag() { return null; }
            CompoundTag save() { return inventory().serializeNBT(registries()); }
            void load() { inventory().deserializeNBT(registries(), tag()); }
        }
    """.trimIndent()

    private fun run(label: String, text: String): Pair<com.modporter.core.pipeline.PassResult, Path> {
        val root = temp.resolve(label).createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api, "net/minecraft/nbt/CompoundTag.java", "package net.minecraft.nbt; public class CompoundTag {}")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider {} }")
        put(api, "net/neoforged/neoforge/items/ItemStackHandler.java", """
            package net.neoforged.neoforge.items;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.core.HolderLookup;
            public class ItemStackHandler {
                protected Object stacks;
                public ItemStackHandler() {} public ItemStackHandler(int size) {} public ItemStackHandler(java.util.List<Object> stacks) {}
                public int getSlotLimit(int slot) { return 64; }
                protected void onContentsChanged(int slot) {}
                public CompoundTag serializeNBT(HolderLookup.Provider provider) { return null; }
                public void deserializeNBT(HolderLookup.Provider provider, CompoundTag tag) {}
            }
        """)
        put(root, "src/main/java/example/Storage.java", text)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root) to root
    }

    private fun snapshot(root: Path) = Files.walk(root).use { stream -> stream.filter { it.isRegularFile() }
        .toList().associate { root.relativize(it).toString() to it.readText() } }

    @Test fun `construction and NBT adapters preserve SDK ABI and evaluate source expressions once`() {
        val (result, root) = run("accepted", source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Storage.java").readText()
        val parsed = StaticJavaParser.parse(output)
        val type = parsed.getClassByName("Storage").orElseThrow()
        assertEquals("ItemStackHandler", type.getMethodsByName("create").single().typeAsString)
        assertTrue(output.contains("new com.modporter.generated.example.v2612.transfer.LegacyItemStackHandler(size())"), output)
        assertTrue(output.contains("onCommittedContentsChanged(int slot)"), output)
        assertTrue(output.contains("super.onCommittedContentsChanged(slot)"), output)
        assertTrue(output.contains("LegacyItemStackHandler.serializeNBT(inventory(), registries())"), output)
        assertTrue(output.contains("LegacyItemStackHandler.deserializeNBT(inventory(), registries(), tag())"), output)
        for ((name, count) in mapOf("size" to 1, "inventory" to 2, "registries" to 2, "tag" to 1)) {
            assertEquals(count, parsed.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java).count { it.nameAsString == name })
        }
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/transfer/LegacyItemStackHandler.java").isRegularFile())
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/transfer/LegacyItemHandler.java").isRegularFile())
    }

    @Test fun `unjournaled overrides protected storage writes and aliased lists refuse every Java write`() {
        val variants = listOf(
            source.replace("getSlotLimit", "getSlots"),
            source.replace("changed++;", "this.stacks = null; changed++;"),
            source.replace("new ItemStackHandler(size())", "new ItemStackHandler(java.util.List.of())"),
            source.replace("return 1;", "return changed++;"),
            source.replace("int changed;", "int changed; java.util.function.Supplier<ItemStackHandler> factory = ItemStackHandler::new;"))
        for ((index, text) in variants.withIndex()) {
            val (result, root) = run("refused-$index", text)
            assertTrue(result.errors.isNotEmpty(), "unsupported storage accepted: $text")
            assertEquals(text, root.resolve("src/main/java/example/Storage.java").readText())
            assertEquals(2, snapshot(root).size)
        }
    }
}
