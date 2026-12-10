package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612GeneralContracts
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

/** Advancement item predicates deferred into the data run, and the removed NeoForge advancement provider. */
class Neo2612DeferredAdvancementsTest {
    @Test
    fun promotedDatagenReadSurvivesAnEarlierArgumentClone() {
        val unit = com.github.javaparser.StaticJavaParser.parse(
            "class Fixture { void loot() { emit(HAS_SHEARS); } }"
        )
        val call = unit.findFirst(com.github.javaparser.ast.expr.MethodCallExpr::class.java).orElseThrow()
        val original = call.getArgument(0)
        val transport = com.modporter.rules.neoforge1211to2612.bindPromotedFieldRead(unit, original) {
            com.github.javaparser.StaticJavaParser.parseExpression("modporterField_HAS_SHEARS(items)")
        }
        call.setArgument(0, com.github.javaparser.StaticJavaParser.parseExpression("HAS_SHEARS"))
        transport()
        assertTrue(call.toString().contains("emit(modporterField_HAS_SHEARS(items))"), call.toString())
        kotlin.test.assertFailsWith<IllegalArgumentException> { transport() }
    }

    @Test
    fun promotedDatagenFieldUsesTheLiveRewrittenDeclaration() {
        val unit = StaticJavaParser.parse("""
            class Fixture {
                private static final ItemPredicate STYLE = test(ORIGINAL);
            }
            class Other {
                private static final ItemPredicate STYLE = unrelated();
            }
        """.trimIndent())
        val owner = unit.getClassByName("Fixture").orElseThrow()
        val before = owner.fields.single()
        owner.members[0] = StaticJavaParser.parseBodyDeclaration("private static final ItemPredicate STYLE = test(items, ORIGINAL);")
        assertFalse(owner.fields.single() === before)
        com.modporter.rules.neoforge1211to2612.promoteDatagenField(unit, "Fixture", "STYLE", "modporterField_STYLE", "items")
        val helper = owner.getMethodsByName("modporterField_STYLE").single()
        assertContains(helper.body.orElseThrow().toString(), "return test(items, ORIGINAL);")
        assertTrue(owner.fields.isEmpty())
        assertContains(unit.getClassByName("Other").orElseThrow().fields.single().toString(), "unrelated()")
    }

    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, value: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun run(source: Path, api: Path, library: Path? = null): PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        library?.let { solver.add(JarTypeSolver(it)) }
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    /** The deferral analysis alone, over the unported project. */
    private fun analysis(source: Path, api: Path, library: Path?): com.modporter.rules.neoforge1211to2612.Neo2612DeferredAdvancements {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        library?.let { solver.add(JarTypeSolver(it)) }
        val parser = com.github.javaparser.JavaParser(config)
        val units = source.resolve("src/main/java").toFile().walkTopDown().filter { it.extension == "java" }.sorted()
            .map { parser.parse(it.toPath()).result.orElseThrow() }.toList()
        return com.modporter.rules.neoforge1211to2612.Neo2612DeferredAdvancements(source, units, solver).also { it.analyze() }
    }

    /** A compiled library whose string helper only its class file defines (as Create's catnip Lang.asId). */
    private fun library(): Path = libraryJar

    private val libraryJar: Path by lazy {
        // Read class files without the JDK's shared jar cache, which would hold the jar open past the temporary
        // directory's cleanup on Windows.
        Class.forName("javassist.ClassPool").getField("cacheOpenedJarFile").setBoolean(null, false)
        val sources = temp.resolve("library-src").createDirectories()
        val file = put(sources, "lib/Lang.java", """
            package lib;
            public final class Lang {
                private Lang() {}
                public static String asId(String name) { return name.toLowerCase(java.util.Locale.ROOT); }
            }
        """)
        val classes = temp.resolve("library-classes").createDirectories()
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(), file.toString()))
        val jar = temp.resolve("library.jar")
        JarOutputStream(jar.outputStream()).use { out ->
            out.putNextEntry(JarEntry("lib/Lang.class")); out.write(classes.resolve("lib/Lang.class").readBytes()); out.closeEntry()
        }
        jar
    }

    private val api = mapOf(
        "net/minecraft/resources/ResourceLocation.java" to """
            package net.minecraft.resources;
            public class ResourceLocation {
                public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return null; }
                public static ResourceLocation parse(String value) { return null; }
            }
        """,
        "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
        "net/minecraft/core/registries/Registries.java" to """
            package net.minecraft.core.registries;
            public class Registries { public static final net.minecraft.resources.ResourceKey<Object> ITEM = null; }
        """,
        "net/minecraft/tags/TagKey.java" to """
            package net.minecraft.tags;
            public class TagKey<T> { public static <T> TagKey<T> create(net.minecraft.resources.ResourceKey<?> registry, net.minecraft.resources.ResourceLocation id) { return null; } }
        """,
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike {}",
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
        "net/minecraft/world/level/ItemLike.java" to "package net.minecraft.world.level; public interface ItemLike {}",
        "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component { static Component literal(String text) { return null; } }",
        "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
        "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
        "net/minecraft/data/CachedOutput.java" to "package net.minecraft.data; public interface CachedOutput {}",
        "net/minecraft/data/DataProvider.java" to """
            package net.minecraft.data;
            public interface DataProvider { java.util.concurrent.CompletableFuture<?> run(CachedOutput output); String getName(); }
        """,
        "net/minecraft/advancements/AdvancementHolder.java" to "package net.minecraft.advancements; public class AdvancementHolder {}",
        "net/minecraft/advancements/AdvancementType.java" to "package net.minecraft.advancements; public enum AdvancementType { TASK }",
        "net/minecraft/advancements/Criterion.java" to "package net.minecraft.advancements; public record Criterion<T>(T instance) {}",
        "net/neoforged/neoforge/common/data/ExistingFileHelper.java" to "package net.neoforged.neoforge.common.data; public class ExistingFileHelper {}",
        "net/neoforged/neoforge/common/extensions/IAdvancementBuilderExtension.java" to """
            package net.neoforged.neoforge.common.extensions;
            public interface IAdvancementBuilderExtension {
                default net.minecraft.advancements.AdvancementHolder save(java.util.function.Consumer<net.minecraft.advancements.AdvancementHolder> saver,
                    net.minecraft.resources.ResourceLocation id, net.neoforged.neoforge.common.data.ExistingFileHelper helper) { return null; }
            }
        """,
        "net/minecraft/advancements/Advancement.java" to """
            package net.minecraft.advancements;
            public class Advancement {
                public static class Builder implements net.neoforged.neoforge.common.extensions.IAdvancementBuilderExtension {
                    public static Builder advancement() { return new Builder(); }
                    public static Builder recipeAdvancement() { return new Builder(); }
                    public Builder addCriterion(String name, Criterion<?> criterion) { return this; }
                    public Builder parent(AdvancementHolder parent) { return this; }
                    public Builder display(net.minecraft.world.item.ItemStack icon, net.minecraft.network.chat.Component title, net.minecraft.network.chat.Component description,
                        net.minecraft.resources.ResourceLocation background, AdvancementType type, boolean toast, boolean announce, boolean hidden) { return this; }
                    public AdvancementHolder save(java.util.function.Consumer<AdvancementHolder> output, String id) { return null; }
                }
            }
        """,
        "net/minecraft/advancements/critereon/ItemPredicate.java" to """
            package net.minecraft.advancements.critereon;
            public record ItemPredicate(Object items) {
                public static class Builder {
                    public static Builder item() { return new Builder(); }
                    public Builder of(net.minecraft.world.level.ItemLike... items) { return this; }
                    public Builder of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return this; }
                    public ItemPredicate build() { return null; }
                }
            }
        """,
        "net/minecraft/advancements/critereon/InventoryChangeTrigger.java" to """
            package net.minecraft.advancements.critereon;
            public class InventoryChangeTrigger {
                public record TriggerInstance(Object items) {
                    public static net.minecraft.advancements.Criterion<TriggerInstance> hasItems(ItemPredicate... items) { return null; }
                    public static net.minecraft.advancements.Criterion<TriggerInstance> hasItems(net.minecraft.world.level.ItemLike... items) { return null; }
                }
            }
        """
    )

    private fun createShaped(name: String, leak: Boolean = false, tagFile: Boolean = true): Path {
        val source = temp.resolve(name).createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        if (tagFile) put(source, "src/generated/resources/data/example/tags/item/tracks.json", """{"values": ["example:track"]}""")
        put(source, "src/main/java/example/NameSpace.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            public enum NameSpace {
                MOD(Mod.ID);
                public final String id;
                NameSpace(String id) { this.id = id; }
                public ResourceLocation id(Enum<?> entry, String pathOverride) {
                    return ResourceLocation.fromNamespaceAndPath(this.id, pathOverride != null ? pathOverride : lib.Lang.asId(entry.name()));
                }
            }
        """)
        put(source, "src/main/java/example/Mod.java", "package example; public class Mod { public static final String ID = \"example\"; }")
        put(source, "src/main/java/example/ModTags.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            import static example.NameSpace.MOD;
            public enum ModTags {
                TRACKS;
                public final TagKey<Item> tag;
                ModTags() { this(MOD); }
                ModTags(NameSpace namespace) { this(namespace, null); }
                ModTags(NameSpace namespace, String pathOverride) { this.tag = TagKey.create(Registries.ITEM, namespace.id(this, pathOverride)); }
            }
        """)
        put(source, "src/main/java/example/ModAdvancement.java", """
            package example;
            import java.util.function.Consumer;
            import java.util.function.UnaryOperator;
            import net.minecraft.advancements.Advancement;
            import net.minecraft.advancements.AdvancementHolder;
            import net.minecraft.advancements.AdvancementType;
            import net.minecraft.advancements.Criterion;
            import net.minecraft.advancements.critereon.InventoryChangeTrigger;
            import net.minecraft.advancements.critereon.ItemPredicate;
            import net.minecraft.network.chat.Component;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.ItemLike;
            public class ModAdvancement {
                private Advancement.Builder builder;
                private final String id;
                AdvancementHolder result;
                public ModAdvancement(String id, UnaryOperator<Builder> b) {
                    this.builder = Advancement.Builder.advancement();
                    this.id = id;
                    Builder t = new Builder();
                    b.apply(t);
                    builder.display(t.icon, Component.literal(id), Component.literal(id), null, AdvancementType.TASK, true, true, false);
                    Advancements.ENTRIES.add(this);
                }
                void save(Consumer<AdvancementHolder> t) {
                    result = builder.save(t, "example:" + id);
                }
                ${if (leak) "Advancement.Builder leak() { return builder; }" else ""}
                class Builder {
                    private int keyIndex;
                    private ItemStack icon;
                    Builder whenItemCollected(TagKey<Item> tag) {
                        return externalTrigger(InventoryChangeTrigger.TriggerInstance.hasItems(ItemPredicate.Builder.item().of(tag).build()));
                    }
                    Builder whenItemCollected(ItemLike item) {
                        return externalTrigger(InventoryChangeTrigger.TriggerInstance.hasItems(item));
                    }
                    Builder externalTrigger(Criterion<?> trigger) {
                        builder.addCriterion(String.valueOf(keyIndex), trigger);
                        keyIndex++;
                        return this;
                    }
                }
            }
        """)
        put(source, "src/main/java/example/Advancements.java", """
            package example;
            import java.util.ArrayList;
            import java.util.List;
            import java.util.concurrent.CompletableFuture;
            import java.util.function.Consumer;
            import net.minecraft.advancements.AdvancementHolder;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.CachedOutput;
            import net.minecraft.data.DataProvider;
            import net.minecraft.data.PackOutput;
            public class Advancements implements DataProvider {
                public static final List<ModAdvancement> ENTRIES = new ArrayList<>();
                public static final ModAdvancement TRACK = create("track", b -> b.whenItemCollected(ModTags.TRACKS.tag));
                private static ModAdvancement create(String id, java.util.function.UnaryOperator<ModAdvancement.Builder> b) { return new ModAdvancement(id, b); }
                private final CompletableFuture<HolderLookup.Provider> registries;
                public Advancements(PackOutput output, CompletableFuture<HolderLookup.Provider> registries) { this.registries = registries; }
                @Override public CompletableFuture<?> run(CachedOutput cache) {
                    return registries.thenCompose(provider -> {
                        Consumer<AdvancementHolder> consumer = advancement -> {};
                        for (ModAdvancement advancement : ENTRIES) advancement.save(consumer);
                        return CompletableFuture.completedFuture(null);
                    });
                }
                @Override public String getName() { return "Advancements"; }
            }
        """)
        return source
    }

    private fun createApi(name: String): Path = temp.resolve(name).also { root -> api.forEach { (path, value) -> put(root, path, value) } }

    @Test fun `tag predicates built while a class initializes are deferred into the data run that saves them`() {
        val source = createShaped("deferred")
        val proven = analysis(source, createApi("deferred-analysis-api"), library())
        assertTrue(proven.any && proven.failures.isEmpty(), proven.failures.joinToString())
        val result = run(source, createApi("deferred-api"), library())
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val recorder = "com.modporter.generated.example.v2612.datagen.LegacyAdvancementRecorder"
        val advancement = source.resolve("src/main/java/example/ModAdvancement.java").readText()
        assertTrue(advancement.contains("private $recorder builder;"), advancement)
        assertTrue(advancement.contains("this.builder = $recorder.advancement();"), advancement)
        assertTrue(advancement.contains("return externalTrigger((net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> modporterItems) -> " +
            "InventoryChangeTrigger.TriggerInstance.hasItems(ItemPredicate.Builder.item().of(modporterItems, tag).build()));"), advancement)
        assertTrue(advancement.contains("return externalTrigger($recorder.Deferred.of(InventoryChangeTrigger.TriggerInstance.hasItems(item)));"), advancement)
        assertTrue(advancement.contains("Builder externalTrigger($recorder.Deferred trigger)"), advancement)
        // The recorder replays with the data run's registries (its item lookup and the item component defaults).
        assertTrue(advancement.contains("void save(net.minecraft.core.HolderLookup.Provider modporterRegistries, Consumer<AdvancementHolder> t)"), advancement)
        assertTrue(advancement.contains("result = builder.save(modporterRegistries, t, \"example:\" + id);"), advancement)
        val provider = source.resolve("src/main/java/example/Advancements.java").readText()
        assertTrue(provider.contains("advancement.save(provider, consumer);"), provider)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyAdvancementRecorder.java")
        assertTrue(generated.readText().contains("public AdvancementHolder save(HolderLookup.Provider registries, Consumer<AdvancementHolder> output, String name)"))
    }

    /** [createApi] plus stacks with components, vanilla items and the component types an icon helper edits. */
    private fun iconApi(name: String): Path = createApi(name).also { root ->
        put(root, "net/minecraft/world/item/Items.java", "package net.minecraft.world.item; public class Items { public static final Item BONE = new Item(); public static final Item AIR = new Item(); }")
        put(root, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {
                public ItemStack(net.minecraft.world.level.ItemLike item) {}
                public ItemStack(net.minecraft.world.level.ItemLike item, int count) {}
                public Item getItem() { return null; }
                public int getCount() { return 1; }
                public <T> T set(net.minecraft.core.component.DataComponentType<T> type, T value) { return null; }
                public <T> T remove(net.minecraft.core.component.DataComponentType<? extends T> type) { return null; }
            }
        """)
        put(root, "net/minecraft/core/component/DataComponentType.java", "package net.minecraft.core.component; public interface DataComponentType<T> {}")
        put(root, "net/minecraft/core/component/DataComponents.java", """
            package net.minecraft.core.component;
            public class DataComponents { public static final DataComponentType<net.minecraft.world.item.component.CustomData> CUSTOM_DATA = null; }
        """)
        put(root, "net/minecraft/world/item/component/CustomData.java", "package net.minecraft.world.item.component; public final class CustomData { public static CustomData of(Object tag) { return null; } }")
    }

    /** The icon rule alone, over the unported project. */
    private fun iconAnalysis(source: Path, api: Path): com.modporter.rules.neoforge1211to2612.Neo2612AdvancementIcons {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        solver.add(JarTypeSolver(library()))
        val parser = com.github.javaparser.JavaParser(config)
        val units = source.resolve("src/main/java").toFile().walkTopDown().filter { it.extension == "java" }.sorted()
            .map { parser.parse(it.toPath()).result.orElseThrow() }.toList()
        val deferred = com.modporter.rules.neoforge1211to2612.Neo2612DeferredAdvancements(source, units, solver).also { it.analyze() }
        return com.modporter.rules.neoforge1211to2612.Neo2612AdvancementIcons(units, solver) { deferred.recorded(it) }.also { it.analyze() }
    }

    /** [createShaped] whose advancements carry icons: a vanilla item, and a patch-only helper (Create's trimmed cardboard chestplate). */
    private fun createIcons(name: String, icon: String = "net.minecraft.world.item.Items.BONE", extra: String = ""): Path {
        val source = createShaped(name)
        val advancement = source.resolve("src/main/java/example/ModAdvancement.java")
        advancement.writeText(advancement.readText().replace("private ItemStack icon;", """
            private ItemStack icon;
            Builder icon(ItemLike item) { return icon(new ItemStack(item)); }
            Builder icon(ItemStack stack) { icon = stack; return this; }
            Builder whenIconCollected() { return whenItemCollected(icon.getItem()); }
            Builder whenStackCollected(ItemLike item) { return whenItemCollected(new ItemStack(item).getItem()); }
            $extra
        """.trimIndent()))
        val provider = source.resolve("src/main/java/example/Advancements.java")
        provider.writeText(provider.readText()
            .replace("b -> b.whenItemCollected(ModTags.TRACKS.tag));", "b -> b.icon($icon).whenItemCollected(ModTags.TRACKS.tag));\n" +
                "    public static final ModAdvancement TRIM = create(\"trim\", b -> b.icon(trimmed()).whenIconCollected());\n" +
                "    private static net.minecraft.world.item.ItemStack trimmed() {\n" +
                "        net.minecraft.world.item.ItemStack stack = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BONE);\n" +
                "        stack.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(\"trim\"));\n" +
                "        return stack;\n" +
                "    }"))
        return source
    }

    @Test fun `advancement icons built as stacks become templates from the source`() {
        val source = createIcons("icons")
        val proven = iconAnalysis(source, iconApi("icons-analysis-api"))
        assertTrue(proven.failures.isEmpty(), proven.failures.joinToString())
        val result = run(source, iconApi("icons-api"), library())
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val template = "net.minecraft.world.item.ItemStackTemplate"
        val stack = "com.modporter.generated.example.v2612.datagen.LegacyIconStack"
        val advancement = source.resolve("src/main/java/example/ModAdvancement.java").readText()
        assertTrue(advancement.contains("private $template icon;"), advancement)
        assertTrue(advancement.contains("Builder icon(ItemLike item) { return icon(new $template((item).asItem())); }"), advancement)
        assertTrue(advancement.contains("Builder icon($template stack) { icon = stack; return this; }"), advancement)
        assertTrue(advancement.contains("return whenItemCollected(icon.item().value());"), advancement)
        // A stack built only to read its item reads the item.
        assertTrue(advancement.contains("Builder whenStackCollected(ItemLike item) { return whenItemCollected((item).asItem()); }"), advancement)
        val provider = source.resolve("src/main/java/example/Advancements.java").readText()
        assertTrue(provider.contains("private static $template trimmed()"), provider + "\n" + result.notes.joinToString("\n") { it.text })
        assertTrue(provider.contains("$stack stack = $stack.of((net.minecraft.world.item.Items.BONE).asItem());"), provider)
        assertTrue(provider.contains("return stack.template();"), provider)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen")
        assertTrue(generated.resolve("LegacyIconStack.java").readText().contains("public ItemStackTemplate template()"))
        val recorder = generated.resolve("LegacyAdvancementRecorder.java").readText()
        assertTrue(recorder.contains("builder.display(normalize(icon, registries)"))
        assertTrue(recorder.contains("LegacyDatagenDefaults.components(registries, icon.item().value())"))
        assertTrue(generated.resolve("LegacyDatagenDefaults.java").exists())
        val notes = result.notes.filter { it.section == "Advancement icon templates" }.map { it.text }
        assertTrue(notes.any { "ModAdvancement:" in it && "vanilla Items.BONE" in it && "`stack`" in it }, notes.joinToString("\n"))
        assertTrue(notes.any { it.startsWith("Platform-wide 26.1.2 difference accepted") && "\"count\": 1" in it }, notes.joinToString("\n"))

        // AIR, or a use of the stack beyond the template flow, keeps the icon an ItemStack (the early-stack analysis decides).
        val air = iconAnalysis(createIcons("icons-air", icon = "net.minecraft.world.item.Items.AIR"), iconApi("icons-air-api"))
        assertTrue(air.failures.any { "is Items.AIR" in it }, air.failures.joinToString())
        val read = iconAnalysis(createIcons("icons-read", extra = "int count() { return icon.getCount(); }"), iconApi("icons-read-api"))
        assertTrue(read.failures.any { "beyond the template flow" in it }, read.failures.joinToString())
    }

    @Test fun `deferral fails closed when the tag is not the project's own or the builder escapes`() {
        for ((name, source, reason) in listOf(
            Triple("undefined-tag", createShaped("undefined-tag", tagFile = false), "tag #example:tracks is not defined by the project's data"),
            Triple("leaked", createShaped("leaked", leak = true), "builder field `builder` escapes")
        )) {
            val refused = analysis(source, createApi("$name-api"), library())
            assertFalse(refused.any, name)
            assertTrue(refused.failures.any { reason in it }, "$name: ${refused.failures}")
        }
    }

    @Test fun `the removed NeoForge advancement provider maps onto the vanilla provider with the generators' lookup`() {
        val root = createApi("provider-api")
        put(root, "net/minecraft/data/advancements/AdvancementSubProvider.java", """
            package net.minecraft.data.advancements;
            public interface AdvancementSubProvider {
                void generate(net.minecraft.core.HolderLookup.Provider registries, java.util.function.Consumer<net.minecraft.advancements.AdvancementHolder> output);
            }
        """)
        put(root, "net/minecraft/data/advancements/AdvancementProvider.java", """
            package net.minecraft.data.advancements;
            public class AdvancementProvider implements net.minecraft.data.DataProvider {
                public AdvancementProvider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registries,
                    java.util.List<AdvancementSubProvider> subProviders) {}
                public java.util.concurrent.CompletableFuture<?> run(net.minecraft.data.CachedOutput output) { return null; }
                public String getName() { return "Advancements"; }
            }
        """)
        put(root, "net/neoforged/neoforge/common/data/AdvancementProvider.java", """
            package net.neoforged.neoforge.common.data;
            public class AdvancementProvider extends net.minecraft.data.advancements.AdvancementProvider {
                public AdvancementProvider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registries,
                    ExistingFileHelper helper, java.util.List<AdvancementGenerator> subProviders) { super(output, registries, java.util.List.of()); }
                public interface AdvancementGenerator {
                    void generate(net.minecraft.core.HolderLookup.Provider registries, java.util.function.Consumer<net.minecraft.advancements.AdvancementHolder> saver, ExistingFileHelper helper);
                }
            }
        """)
        // Beyond the Veil's own forms: the criterion through CriteriaTriggers.INVENTORY_CHANGED and a provider factory cast.
        put(root, "net/minecraft/data/DataProvider.java", """
            package net.minecraft.data;
            public interface DataProvider {
                java.util.concurrent.CompletableFuture<?> run(CachedOutput output); String getName();
                @FunctionalInterface interface Factory<T extends DataProvider> { T create(PackOutput output); }
            }
        """)
        put(root, "net/minecraft/advancements/critereon/MinMaxBounds.java", """
            package net.minecraft.advancements.critereon;
            public interface MinMaxBounds { final class Ints implements MinMaxBounds { public static final Ints ANY = new Ints(); } }
        """)
        put(root, "net/minecraft/advancements/critereon/InventoryChangeTrigger.java", """
            package net.minecraft.advancements.critereon;
            public class InventoryChangeTrigger {
                public net.minecraft.advancements.Criterion<TriggerInstance> createCriterion(TriggerInstance instance) { return null; }
                // Classes rather than records: the source symbol solver cannot solve a type nested in a source record.
                public static class TriggerInstance {
                    public TriggerInstance(java.util.Optional<Object> player, Slots slots, java.util.List<ItemPredicate> items) {}
                    public static class Slots { public Slots(MinMaxBounds.Ints occupied, MinMaxBounds.Ints full, MinMaxBounds.Ints empty) {} }
                    public static net.minecraft.advancements.Criterion<TriggerInstance> hasItems(ItemPredicate... items) { return null; }
                    public static net.minecraft.advancements.Criterion<TriggerInstance> hasItems(net.minecraft.world.level.ItemLike... items) { return null; }
                }
            }
        """)
        put(root, "net/minecraft/advancements/CriteriaTriggers.java", """
            package net.minecraft.advancements;
            public class CriteriaTriggers { public static final net.minecraft.advancements.critereon.InventoryChangeTrigger INVENTORY_CHANGED = null; }
        """)
        val source = temp.resolve("provider").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val generator = put(source, "src/main/java/example/Advs.java", """
            package example;
            import java.util.function.Consumer;
            import net.minecraft.advancements.Advancement;
            import net.minecraft.advancements.AdvancementHolder;
            import net.minecraft.advancements.Criterion;
            import net.minecraft.advancements.CriteriaTriggers;
            import net.minecraft.advancements.critereon.*;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.level.ItemLike;
            import net.neoforged.neoforge.common.data.AdvancementProvider;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            public class Advs implements AdvancementProvider.AdvancementGenerator {
                static final ItemLike EYE = null;
                @Override
                public void generate(HolderLookup.Provider registries, Consumer<AdvancementHolder> saver, ExistingFileHelper existingFileHelper) {
                    Advancement.Builder.recipeAdvancement().addCriterion("has_eye", has(EYE)).save(saver, ResourceLocation.fromNamespaceAndPath("example", "ingredients/eye"), existingFileHelper);
                }
                private Criterion<InventoryChangeTrigger.TriggerInstance> has(ItemLike item) {
                    return CriteriaTriggers.INVENTORY_CHANGED.createCriterion(new InventoryChangeTrigger.TriggerInstance(java.util.Optional.empty(),
                        new InventoryChangeTrigger.TriggerInstance.Slots(MinMaxBounds.Ints.ANY, MinMaxBounds.Ints.ANY, MinMaxBounds.Ints.ANY),
                        java.util.List.of(ItemPredicate.Builder.item().of(item).build())));
                }
            }
        """)
        val setup = put(source, "src/main/java/example/Setup.java", """
            package example;
            import net.minecraft.data.DataProvider;
            import net.neoforged.neoforge.common.data.AdvancementProvider;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            class Setup {
                Object create(java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registries, ExistingFileHelper helper) {
                    return (DataProvider.Factory<AdvancementProvider>) output -> new AdvancementProvider(output, registries, helper, java.util.List.of(new Advs()));
                }
            }
        """)
        val result = run(source, root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = generator.readText()
        val shim = "com.modporter.generated.example.v2612.datagen.LegacyAdvancementProvider"
        assertTrue(text.contains("implements $shim.AdvancementGenerator") || text.contains("import $shim;") && text.contains("implements LegacyAdvancementProvider.AdvancementGenerator"), text)
        assertTrue(text.contains("$shim.save(Advancement.Builder.recipeAdvancement().addCriterion(\"has_eye\", has(registries.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM), EYE)), saver, "), text)
        assertTrue(text.contains("has(net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> modporterItems, ItemLike item)") &&
            text.contains("java.util.List.of(net.minecraft.advancements.criterion.ItemPredicate.Builder.item().of(modporterItems, item).build())"), text)
        assertTrue(setup.readText().contains("(DataProvider.Factory<LegacyAdvancementProvider>) output -> new LegacyAdvancementProvider(output, registries, helper, java.util.List.of(new Advs()))"), setup.readText())
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen")
        assertTrue(generated.resolve("LegacyAdvancementProvider.java").exists() && generated.resolve("LegacyGeneratedResources.java").exists())
    }

    @Test fun `loot predicate fallback yields a field claimed by datagen`() {
        val stubs = temp.resolve("loot-predicate-api").createDirectories()
        api.forEach { (path, text) -> put(stubs, path, text) }
        put(stubs, "net/minecraft/data/loot/BlockLootSubProvider.java", """
            package net.minecraft.data.loot;
            public abstract class BlockLootSubProvider {
                protected final net.minecraft.core.HolderLookup.Provider registries = null;
            }
        """)
        put(stubs, "net/minecraft/world/level/storage/loot/predicates/LootItemCondition.java", """
            package net.minecraft.world.level.storage.loot.predicates;
            public interface LootItemCondition { interface Builder {} }
        """)
        put(stubs, "net/minecraft/world/level/storage/loot/predicates/MatchTool.java", """
            package net.minecraft.world.level.storage.loot.predicates;
            public class MatchTool {
                public static LootItemCondition.Builder toolMatches(net.minecraft.advancements.critereon.ItemPredicate.Builder item) { return null; }
            }
        """)
        val project = temp.resolve("loot-predicate-project").createDirectories()
        put(project, "gradle.properties", "mod_id=example")
        val java = put(project, "src/main/java/example/ToolLoot.java", """
            package example;
            import net.minecraft.advancements.critereon.ItemPredicate;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.data.loot.BlockLootSubProvider;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import net.minecraft.world.level.storage.loot.predicates.MatchTool;
            public class ToolLoot extends BlockLootSubProvider {
                private static final TagKey<Item> TAG = TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath("example", "tools"));
                private static final LootItemCondition.Builder TOOL = MatchTool.toolMatches(ItemPredicate.Builder.item().of(TAG));
                public LootItemCondition.Builder condition() { return TOOL; }
            }
        """)
        val solver = CombinedTypeSolver()
        val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(stubs, configuration))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), configuration))
        solver.add(ReflectionTypeSolver())
        val parser = com.github.javaparser.JavaParser(configuration)

        val unclaimed = parser.parse(java).result.orElseThrow()
        Neo2612GeneralContracts().plan(project, unclaimed, solver).forEach { it() }
        val fallback = unclaimed.getClassByName("ToolLoot").orElseThrow()
        assertTrue(fallback.getFieldByName("TOOL").isEmpty, unclaimed.toString())
        assertEquals(1, fallback.getMethodsByName("modporter\$TOOL").size, unclaimed.toString())

        val claimed = parser.parse(java).result.orElseThrow()
        val owner = claimed.getClassByName("ToolLoot").orElseThrow()
        val field = owner.getFieldByName("TOOL").orElseThrow()
        Neo2612GeneralContracts().plan(project, claimed, solver, ownsPromotedField = { it === field }).forEach { it() }
        assertTrue(owner.getFieldByName("TOOL").orElseThrow() === field, claimed.toString())
        assertTrue(owner.getMethodsByName("modporter\$TOOL").isEmpty(), claimed.toString())
        assertContains(owner.getMethodsByName("condition").single().toString(), "return TOOL;")
    }

    @Test fun `static datagen ingredient fields promote into helper methods and fail when read at runtime`() {
        val root = temp.resolve("promo-api").createDirectories()
        api.forEach { (path, text) -> put(root, path, text) }
        put(root, "net/minecraft/core/HolderGetter.java", "package net.minecraft.core; public interface HolderGetter<T> { HolderSet.Named<T> getOrThrow(net.minecraft.tags.TagKey<T> key); }")
        put(root, "net/minecraft/core/HolderSet.java", "package net.minecraft.core; public interface HolderSet<T> { class Named<T> {} }")
        put(root, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient {
                public static Ingredient of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return new Ingredient(); }
            }
        """)
        put(root, "net/minecraft/data/recipes/RecipeOutput.java", "package net.minecraft.data.recipes; public interface RecipeOutput {}")
        put(root, "net/minecraft/data/recipes/RecipeProvider.java", """
            package net.minecraft.data.recipes;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.CachedOutput;
            import net.minecraft.data.DataProvider;
            import net.minecraft.data.PackOutput;
            public abstract class RecipeProvider implements DataProvider {
                protected RecipeProvider(PackOutput output, CompletableFuture<HolderLookup.Provider> registries) {}
                protected abstract void buildRecipes(RecipeOutput output);
                @Override public CompletableFuture<?> run(CachedOutput output) { return null; }
                @Override public String getName() { return "Recipes"; }
            }
        """)
        fun setupProject(name: String, extraRuntimeUse: String): Path {
            val proj = temp.resolve(name).createDirectories()
            put(proj, "gradle.properties", "mod_id=example\n")
            put(proj, "src/main/java/example/ToolRecipes.java", """
                package example;
                import net.minecraft.core.registries.Registries;
                import net.minecraft.data.recipes.RecipeOutput;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.tags.TagKey;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.crafting.Ingredient;
                public class ToolRecipes {
                    public static final TagKey<Item> TAG = TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath("example", "tools"));
                    public static Ingredient TOOLS = matchesTool(TAG);
                    public static Ingredient DIRECT = Ingredient.of(TAG);
                    public static void register(RecipeOutput output) { emit(output); }
                    private static void emit(RecipeOutput output) { consume(TOOLS); consume(DIRECT); }
                    private static Ingredient matchesTool(TagKey<Item> tag) { return Ingredient.of(tag); }
                    private static void consume(Ingredient ing) {}
                    $extraRuntimeUse
                }
            """)
            put(proj, "src/main/java/example/Recipes.java", """
                package example;
                import java.util.concurrent.CompletableFuture;
                import net.minecraft.core.HolderLookup;
                import net.minecraft.data.PackOutput;
                import net.minecraft.data.recipes.RecipeOutput;
                import net.minecraft.data.recipes.RecipeProvider;
                public class Recipes extends RecipeProvider {
                    public Recipes(PackOutput output, CompletableFuture<HolderLookup.Provider> registries) { super(output, registries); }
                    @Override protected void buildRecipes(RecipeOutput output) { ToolRecipes.register(output); }
                }
            """)
            return proj
        }

        val okProj = setupProject("promo-ok", "")
        val okRes = run(okProj, root)
        assertTrue(okRes.errors.isEmpty(), okRes.errors.joinToString())
        val toolText = okProj.resolve("src/main/java/example/ToolRecipes.java").readText()
        assertFalse(toolText.contains("Ingredient TOOLS ="), toolText)
        assertFalse(toolText.contains("Ingredient DIRECT ="), toolText)
        assertTrue(toolText.contains("modporterField_TOOLS(net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> modporterItems)"), toolText)
        assertTrue(toolText.contains("modporterField_DIRECT(net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> modporterItems)"), toolText)
        assertTrue(toolText.contains("consume(modporterField_TOOLS(modporterItems))"), toolText)
        assertTrue(toolText.contains("consume(modporterField_DIRECT(modporterItems))"), toolText)

        val badProj = setupProject("promo-bad", "@Override public String toString() { return TOOLS.toString() + DIRECT.toString(); }")
        val badRes = run(badProj, root)
        assertTrue(badRes.errors.any { it.contains("needs a runtime transport") }, badRes.errors.joinToString())
    }
}
