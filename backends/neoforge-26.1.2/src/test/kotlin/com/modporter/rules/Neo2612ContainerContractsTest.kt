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

class Neo2612ContainerContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, value: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(value) }
    @Test fun `container helpers preserve input arguments and inherited component access`() {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        val declarations = mapOf(
            "net/minecraft/nbt/Tag.java" to "package net.minecraft.nbt; public interface Tag {}",
            "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag implements Tag {}",
            "net/minecraft/core/NonNullList.java" to "package net.minecraft.core; public class NonNullList<T> extends java.util.ArrayList<T> {}",
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
            "net/minecraft/core/component/DataComponentType.java" to "package net.minecraft.core.component; public class DataComponentType<T> {}",
            "net/minecraft/world/item/component/CustomData.java" to "package net.minecraft.world.item.component; public class CustomData { public static final CustomData EMPTY = new CustomData(); public net.minecraft.nbt.CompoundTag copyTag() { return new net.minecraft.nbt.CompoundTag(); } }",
            "net/minecraft/core/component/DataComponents.java" to "package net.minecraft.core.component; public class DataComponents { public static final DataComponentType<net.minecraft.world.item.component.CustomData> BLOCK_ENTITY_DATA = new DataComponentType<>(); }",
            "net/minecraft/core/component/DataComponentHolder.java" to "package net.minecraft.core.component; public interface DataComponentHolder { default <T> T getOrDefault(DataComponentType<T> type, T fallback) { return fallback; } }",
            "net/minecraft/world/item/ItemStack.java" to """
                package net.minecraft.world.item;
                public class ItemStack implements net.minecraft.core.component.DataComponentHolder {
                    public static ItemStack parseOptional(net.minecraft.core.HolderLookup.Provider registries, net.minecraft.nbt.CompoundTag tag) { return new ItemStack(); }
                    public net.minecraft.nbt.Tag save(net.minecraft.core.HolderLookup.Provider registries, net.minecraft.nbt.Tag tag) { return tag; }
                }
            """.trimIndent(),
            "net/minecraft/world/ContainerHelper.java" to """
                package net.minecraft.world;
                public class ContainerHelper {
                    public static void loadAllItems(net.minecraft.nbt.CompoundTag tag, net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> stacks, net.minecraft.core.HolderLookup.Provider registries) {}
                    public static net.minecraft.nbt.CompoundTag saveAllItems(net.minecraft.nbt.CompoundTag tag, net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> stacks, net.minecraft.core.HolderLookup.Provider registries) { return tag; }
                }
            """.trimIndent()
        )
        declarations.forEach { (path, value) -> put(api, path, value) }
        val file = put(source, "src/main/java/example/Handler.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.core.component.*;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.CustomData;
            import net.minecraft.world.ContainerHelper;
            class Handler {
                void read(ItemStack stack, NonNullList<ItemStack> items, HolderLookup.Provider registries) {
                    CompoundTag tag = stack.getOrDefault(DataComponents.BLOCK_ENTITY_DATA, CustomData.EMPTY).copyTag();
                    ContainerHelper.loadAllItems(tag, items, registries);
                    ContainerHelper.saveAllItems(tag, items, registries);
                    ContainerHelper.saveAllItems(stack.getOrDefault(DataComponents.BLOCK_ENTITY_DATA, CustomData.EMPTY).copyTag(), items, registries);
                    ItemStack parsed = ItemStack.parseOptional(registries, tag);
                    parsed.save(registries, tag);
                }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("LegacyNbt.blockEntityTag(stack)"), output)
        assertTrue(output.contains("LegacyNbt.loadAllItems(tag, items, registries)"), output)
        assertTrue(output.contains("LegacyNbt.saveAllItems(tag, items, registries)"), output)
        assertTrue(output.contains("LegacyNbt.saveAllItems(com.modporter.generated.example.v2612.nbt.LegacyNbt.blockEntityTag(stack), items, registries)"), output)
        assertTrue(output.contains("LegacyNbt.parseOptionalItem(registries, tag)"), output)
        assertTrue(output.contains("LegacyNbt.saveItem(parsed, registries, tag)"), output)
    }
}
