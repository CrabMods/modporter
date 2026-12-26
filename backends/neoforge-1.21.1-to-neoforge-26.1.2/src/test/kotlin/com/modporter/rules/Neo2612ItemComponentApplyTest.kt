package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612ItemComponentApply
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.streams.toList
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612ItemComponentApplyTest {
    @TempDir lateinit var temp: Path

    private data class Project(
        val root: Path,
        val units: List<CompilationUnit>,
        val solver: CombinedTypeSolver,
        val parser: JavaParser
    )

    private fun put(root: Path, relative: String, source: String): Path = root.resolve(relative).also {
        it.parent.createDirectories()
        it.writeText(source.trimIndent())
    }

    private fun apiStubs(): Map<String, String> = mapOf(
        "net/minecraft/network/chat/Component.java" to """
            package net.minecraft.network.chat;
            import java.util.Objects;
            public record Component(String key, boolean literal) {
                public static Component translatable(String key) { return new Component(key, false); }
                public static Component literal(String text) { return new Component(text, true); }
            }
        """,
        "net/minecraft/core/component/DataComponentType.java" to """
            package net.minecraft.core.component;
            public final class DataComponentType<T> {
                private final String id;
                public DataComponentType(String id) { this.id = id; }
                @Override public String toString() { return id; }
            }
        """,
        "net/minecraft/core/component/DataComponents.java" to """
            package net.minecraft.core.component;
            import net.minecraft.network.chat.Component;
            public final class DataComponents {
                public static final DataComponentType<String> ITEM_MODEL = new DataComponentType<>("item_model");
                public static final DataComponentType<Component> ITEM_NAME = new DataComponentType<>("item_name");
                public static final DataComponentType<String> CUSTOM_DATA = new DataComponentType<>("custom_data");
            }
        """,
        "net/minecraft/core/component/DataComponentMap.java" to """
            package net.minecraft.core.component;
            import java.util.LinkedHashMap;
            import java.util.Map;
            import java.util.function.Predicate;
            public class DataComponentMap {
                protected final Map<DataComponentType<?>, Object> values = new LinkedHashMap<>();
                public DataComponentMap() {}
                public DataComponentMap(Map<DataComponentType<?>, Object> initial) { values.putAll(initial); }
                @SuppressWarnings("unchecked")
                public <T> T get(DataComponentType<? extends T> type) { return (T) values.get(type); }
                public Map<DataComponentType<?>, Object> entries() { return values; }
                public DataComponentMap filter(Predicate<DataComponentType<?>> keep) {
                    DataComponentMap copy = new DataComponentMap();
                    for (Map.Entry<DataComponentType<?>, Object> e : values.entrySet()) {
                        if (keep.test(e.getKey())) copy.values.put(e.getKey(), e.getValue());
                    }
                    return copy;
                }
            }
        """,
        "net/minecraft/core/component/DataComponentPatch.java" to """
            package net.minecraft.core.component;
            import java.util.LinkedHashMap;
            import java.util.Map;
            import java.util.Optional;
            public class DataComponentPatch {
                private final Map<DataComponentType<?>, Optional<?>> map = new LinkedHashMap<>();
                public <T> DataComponentPatch set(DataComponentType<T> type, T value) {
                    map.put(type, Optional.of(value));
                    return this;
                }
                @SuppressWarnings("unchecked")
                public <T> Optional<T> getPatch(DataComponentType<? extends T> type) {
                    return (Optional<T>) map.get(type);
                }
                public Map<DataComponentType<?>, Optional<?>> entries() { return map; }
            }
        """,
        "net/minecraft/world/item/Item.java" to """
            package net.minecraft.world.item;
            public class Item {
                private final String descriptionId;
                public Item(String descriptionId) { this.descriptionId = descriptionId; }
                public String getDescriptionId() { return descriptionId; }
            }
        """,
        "net/minecraft/world/item/ItemStack.java" to """
            package net.minecraft.world.item;
            import net.minecraft.core.component.*;
            import net.minecraft.network.chat.Component;
            import java.util.Optional;
            public class ItemStack {
                private final Item item;
                private final DataComponentMap components = new DataComponentMap();
                private final DataComponentPatch patch = new DataComponentPatch();
                public ItemStack(Item item, String modelId, Component itemName) {
                    this.item = item;
                    if (item != null) {
                        components.entries().put(DataComponents.ITEM_MODEL, modelId);
                        components.entries().put(DataComponents.ITEM_NAME, itemName);
                    }
                }
                public boolean isEmpty() { return item == null; }
                public Item getItem() { return item; }
                public DataComponentMap getComponents() { return components; }
                public DataComponentPatch getComponentsPatch() { return patch; }
                public <T> void setPatched(DataComponentType<T> type, T value) {
                    components.entries().put(type, value);
                    patch.set(type, value);
                }
                public void applyComponents(DataComponentMap map) {
                    components.entries().putAll(map.entries());
                }
                public void applyComponents(DataComponentPatch p) {
                    for (var e : p.entries().entrySet()) {
                        e.getValue().ifPresent(v -> setPatched((DataComponentType) e.getKey(), v));
                    }
                }
            }
        """
    )

    private fun project(name: String, api: Map<String, String>, sources: Map<String, String>): Project {
        val root = temp.resolve(name)
        val apiRoot = root.resolve("api")
        val sourceRoot = root.resolve("src/main/java")
        api.forEach { (path, source) -> put(apiRoot, path, source) }
        val files = sources.map { (path, source) -> put(sourceRoot, path, source) }
        put(root, "src/main/resources/META-INF/neoforge.mods.toml", """
            modLoader="javafml"
            loaderVersion="[1,)"
            license="Apache-2.0"
            [[mods]]
            modId="contracts"
            version="1"
            displayName="Contracts"
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(apiRoot, config))
        solver.add(JavaParserTypeSolver(sourceRoot, config))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        val units = files.map { LexicalPreservingPrinter.setup(parser.parse(it).result.orElseThrow()) }
        return Project(root, units, solver, parser)
    }

    private fun print(project: Project): Map<String, String> = project.units.associate { unit ->
        val relative = project.root.resolve("src/main/java").relativize(unit.storage.orElseThrow().path)
            .toString().replace('\\', '/')
        val (printed, _) = Neo2612PrintedSource.restoreLostComments(unit, LexicalPreservingPrinter.print(unit), project.parser)
        Neo2612PrintedSource.verify(unit, printed, project.parser)
        relative to printed
    }

    private fun generated(project: Project, rule: Neo2612ItemComponentApply): Map<String, String> =
        rule.generated().mapKeys { (path, _) ->
            project.root.relativize(path).toString().replace('\\', '/')
        }

    private fun compileAndRun(name: String, sources: Map<String, String>, mainClass: String, method: String = "run"): String {
        val root = temp.resolve("compile-$name")
        sources.forEach { (path, source) -> put(root, path, source) }
        val classes = root.resolve("classes").createDirectories()
        val files = Files.walk(root).use { stream ->
            stream.filter { it.toString().endsWith(".java") }.map { it.toString() }.toList()
        }
        val output = ByteArrayOutputStream()
        val result = requireNotNull(ToolProvider.getSystemJavaCompiler()).run(
            null, output, output, "-proc:none", "-d", classes.toString(), *files.toTypedArray()
        )
        assertEquals(0, result, output.toString())
        return URLClassLoader(arrayOf(classes.toUri().toURL())).use { loader ->
            loader.loadClass(mainClass).getMethod(method).invoke(null).toString()
        }
    }

    @Test
    fun `rewrites ItemStack applyComponents from stack and map while preserving patch overloads and custom classes`() {
        val api = apiStubs() + mapOf(
            "sample/CustomHolder.java" to """
                package sample;
                import net.minecraft.core.component.DataComponentMap;
                public class CustomHolder {
                    public void applyComponents(DataComponentMap map) {}
                }
            """
        )
        val source = """
            package sample;
            import net.minecraft.core.component.DataComponentMap;
            import net.minecraft.core.component.DataComponentPatch;
            import net.minecraft.world.item.ItemStack;
            public class Copier {
                public void copy(ItemStack target, ItemStack source, DataComponentMap map, DataComponentPatch patch, CustomHolder custom) {
                    target.applyComponents(source.getComponents());
                    target.applyComponents(map);
                    target.applyComponents(patch);
                    custom.applyComponents(map);
                }
            }
        """
        val input = project("rewrite", api, mapOf("sample/Copier.java" to source))
        val rule = Neo2612ItemComponentApply(input.root, input.solver)
        input.units.forEach { unit -> rule.plan(unit).forEach { it() } }
        val printed = print(input).getValue("sample/Copier.java")
        assertContains(printed, "com.modporter.generated.contracts.v2612.items.LegacyItemComponents.applyComponentsFromStack(target, source);")
        assertContains(printed, "com.modporter.generated.contracts.v2612.items.LegacyItemComponents.applyComponents(target, map);")
        assertContains(printed, "target.applyComponents(patch);")
        assertContains(printed, "custom.applyComponents(map);")

        val gen = generated(input, rule)
        assertTrue(gen.containsKey("src/main/java/com/modporter/generated/contracts/v2612/items/LegacyItemComponents.java"))

        val secondRule = Neo2612ItemComponentApply(input.root, input.solver)
        val extraApi = api + gen.mapKeys { (k, _) -> k.removePrefix("src/main/java/") }
        val secondPass = project("idempotent", extraApi, mapOf(
            "sample/Copier.java" to printed,
            "com/modporter/generated/contracts/v2612/items/LegacyItemComponents.java" to gen.values.single()
        ))
        val rerunActions = secondPass.units.sumOf { secondRule.plan(it).size }
        assertEquals(0, rerunActions)
        assertTrue(secondRule.generated().isEmpty())
    }

    @Test
    fun `fails closed on ItemStack applyComponents method reference`() {
        val source = """
            package sample;
            import java.util.function.BiConsumer;
            import net.minecraft.core.component.DataComponentMap;
            import net.minecraft.world.item.ItemStack;
            class RefUse {
                BiConsumer<ItemStack, DataComponentMap> ref = ItemStack::applyComponents;
            }
        """
        val input = project("mref", apiStubs(), mapOf("sample/RefUse.java" to source))
        val rule = Neo2612ItemComponentApply(input.root, input.solver)
        assertFailsWith<IllegalArgumentException> {
            input.units.forEach { rule.plan(it) }
        }
    }

    @Test
    fun `runtime behavior strips ITEM_MODEL and unpatched default ITEM_NAME while preserving custom and patched names`() {
        val source = """
            package sample;
            import net.minecraft.core.component.DataComponentMap;
            import net.minecraft.world.item.ItemStack;
            public class Bridge {
                public static void fromMap(ItemStack target, DataComponentMap map) {
                    target.applyComponents(map);
                }
                public static void fromStack(ItemStack target, ItemStack source) {
                    target.applyComponents(source.getComponents());
                }
            }
        """
        val input = project("runtime", apiStubs(), mapOf("sample/Bridge.java" to source))
        val rule = Neo2612ItemComponentApply(input.root, input.solver)
        input.units.forEach { unit -> rule.plan(unit).forEach { it() } }
        val printed = print(input).getValue("sample/Bridge.java")
        val gen = generated(input, rule).mapKeys { (k, _) -> k.removePrefix("src/main/java/") }
        val harness = """
            package sample;
            import net.minecraft.core.component.*;
            import net.minecraft.network.chat.Component;
            import net.minecraft.world.item.*;
            public class Harness {
                public static String run() {
                    Item swordItem = new Item("item.mod.sword");
                    Item invItem = new Item("item.mod.sword_inv");
                    Item customProtoItem = new Item("item.mod.custom");

                    // 1. From map: strips ITEM_MODEL, copies non-model components
                    ItemStack t1 = new ItemStack(invItem, "mod:sword_inv", Component.translatable("item.mod.sword_inv"));
                    DataComponentMap map = new DataComponentMap();
                    map.entries().put(DataComponents.ITEM_MODEL, "mod:sword");
                    map.entries().put(DataComponents.CUSTOM_DATA, "keep_me");
                    Bridge.fromMap(t1, map);
                    String r1 = t1.getComponents().get(DataComponents.ITEM_MODEL) + "|" + t1.getComponents().get(DataComponents.CUSTOM_DATA);

                    // 2. From stack with unpatched default ITEM_NAME: keeps target ITEM_MODEL and target ITEM_NAME
                    ItemStack sDefault = new ItemStack(swordItem, "mod:sword", Component.translatable("item.mod.sword"));
                    sDefault.setPatched(DataComponents.CUSTOM_DATA, "from_sword");
                    ItemStack t2 = new ItemStack(invItem, "mod:sword_inv", Component.translatable("item.mod.sword_inv"));
                    Bridge.fromStack(t2, sDefault);
                    String r2 = t2.getComponents().get(DataComponents.ITEM_MODEL) + "|"
                        + t2.getComponents().get(DataComponents.ITEM_NAME).key() + "|"
                        + t2.getComponents().get(DataComponents.CUSTOM_DATA);

                    // 3. From stack with explicitly patched ITEM_NAME: strips ITEM_MODEL, copies patched ITEM_NAME
                    ItemStack sPatched = new ItemStack(swordItem, "mod:sword", Component.translatable("item.mod.sword"));
                    sPatched.setPatched(DataComponents.ITEM_NAME, Component.literal("Renamed"));
                    ItemStack t3 = new ItemStack(invItem, "mod:sword_inv", Component.translatable("item.mod.sword_inv"));
                    Bridge.fromStack(t3, sPatched);
                    String r3 = t3.getComponents().get(DataComponents.ITEM_MODEL) + "|"
                        + t3.getComponents().get(DataComponents.ITEM_NAME).key();

                    // 4. From stack with custom prototype ITEM_NAME != default translatable(descriptionId): strips ITEM_MODEL, copies ITEM_NAME
                    ItemStack sProto = new ItemStack(customProtoItem, "mod:custom", Component.literal("Special"));
                    ItemStack t4 = new ItemStack(invItem, "mod:sword_inv", Component.translatable("item.mod.sword_inv"));
                    Bridge.fromStack(t4, sProto);
                    String r4 = t4.getComponents().get(DataComponents.ITEM_MODEL) + "|"
                        + t4.getComponents().get(DataComponents.ITEM_NAME).key();

                    return r1 + " ; " + r2 + " ; " + r3 + " ; " + r4;
                }
            }
        """
        val out = compileAndRun(
            "runtime",
            apiStubs() + gen + mapOf("sample/Bridge.java" to printed, "sample/Harness.java" to harness),
            "sample.Harness"
        )
        assertEquals(
            "mod:sword_inv|keep_me ; mod:sword_inv|item.mod.sword_inv|from_sword ; mod:sword_inv|Renamed ; mod:sword_inv|Special",
            out
        )
        assertFalse(gen.values.single().contains("java.lang.reflect"))
    }
}
