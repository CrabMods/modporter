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
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** 1.21.1 SmithingTemplateItem constructions and factories become registered LegacySmithingTemplateItems. */
class Neo2612SmithingTemplatesTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, content: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(content.trimIndent()) }
    private fun snapshot(root: Path) = Files.walk(root).use { stream -> stream.filter { it.isRegularFile() }
        .toList().associate { root.relativize(it).toString() to it.readText() } }
    private val items = "com.modporter.generated.example.v2612.items"

    private fun fixture(label: String): Pair<Path, Path> {
        val source = temp.resolve(label).createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api-$label")
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}")
        put(api, "net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public interface Component { static Component translatable(String key) { return null; } }")
        put(api, "net/minecraft/world/flag/FeatureFlag.java", "package net.minecraft.world.flag; public class FeatureFlag {}")
        put(api, "net/minecraft/world/flag/FeatureFlags.java", "package net.minecraft.world.flag; public class FeatureFlags { public static final FeatureFlag BUNDLE = null; }")
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public final class ResourceLocation {
                public static ResourceLocation parse(String id) { return null; }
                public static ResourceLocation withDefaultNamespace(String path) { return null; }
                public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return null; }
            }
        """)
        put(api, "net/minecraft/resources/ResourceKey.java", "package net.minecraft.resources; public final class ResourceKey<T> {}")
        put(api, "net/minecraft/core/Registry.java", "package net.minecraft.core; public interface Registry<T> {}")
        put(api, "net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public final class Registries { public static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<net.minecraft.world.item.Item>> ITEM = null; }
        """)
        put(api, "net/neoforged/neoforge/registries/DeferredHolder.java", "package net.neoforged.neoforge.registries; public class DeferredHolder<R, T extends R> { public T get() { return null; } }")
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<T> {
                public static <T> DeferredRegister<T> create(net.minecraft.resources.ResourceKey<? extends net.minecraft.core.Registry<T>> key, String namespace) { return null; }
                public <I extends T> DeferredHolder<T, I> register(String name, java.util.function.Supplier<? extends I> factory) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item implements net.minecraft.world.level.ItemLike {
                public Item(Properties properties) {}
                public static class Properties {}
            }
        """)
        put(api, "net/minecraft/world/item/SmithingTemplateItem.java", """
            package net.minecraft.world.item;
            import java.util.List;
            import net.minecraft.network.chat.Component;
            import net.minecraft.resources.ResourceLocation;
            public class SmithingTemplateItem extends Item {
                public SmithingTemplateItem(Component a, Component b, Component c, Component d, Component e, List<ResourceLocation> f, List<ResourceLocation> g,
                    net.minecraft.world.flag.FeatureFlag... flags) { super(null); }
                public static SmithingTemplateItem createArmorTrimTemplate(ResourceLocation id, net.minecraft.world.flag.FeatureFlag... flags) { return null; }
                public static SmithingTemplateItem createNetheriteUpgradeTemplate() { return null; }
            }
        """)
        return source to api
    }

    private fun apply(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    private fun registry(body: String) = """
        package example;
        import java.util.List;
        import net.minecraft.core.registries.Registries;
        import net.minecraft.network.chat.Component;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.item.*;
        import net.neoforged.neoforge.registries.*;
        public class ModItems {
            public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, "example");
            $body
        }
    """

    @Test fun `smithing templates keep the 1_21_1 tooltip and icons with a registered identity`() {
        val (source, api) = fixture("templates")
        val file = put(source, "src/main/java/example/ModItems.java", registry("""
            public static final DeferredHolder<Item, Item> SCROLL = ITEMS.register("scroll", () -> new SmithingTemplateItem(Component.translatable("a"),
                Component.translatable("b"), Component.translatable("c"), Component.translatable("d"), Component.translatable("e"), icons(),
                List.of(ResourceLocation.parse("minecraft:item/empty_slot_ingot"))));
            public static final DeferredHolder<Item, Item> TRIM = ITEMS.register("trim", () -> SmithingTemplateItem.createArmorTrimTemplate(ResourceLocation.fromNamespaceAndPath("example", "mimic")));
            private static List<ResourceLocation> icons() {
                return List.of(ResourceLocation.parse("item/empty_slot_sword"), ResourceLocation.withDefaultNamespace("item/empty_armor_slot_helmet"));
            }
        """))
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText().replace(Regex("\\s+"), " ")
        assertTrue(output.contains("ITEMS.register(\"scroll\", modporterRegistrationId -> new $items.LegacySmithingTemplateItem(Component.translatable(\"a\"), " +
            "Component.translatable(\"b\"), Component.translatable(\"c\"), Component.translatable(\"d\"), Component.translatable(\"e\"), icons(), " +
            "List.of(Identifier.parse(\"minecraft:container/slot/ingot\")), new net.minecraft.world.item.Item.Properties().requiredFeatures()" +
            ".setId(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ITEM, modporterRegistrationId))))"), output)
        assertTrue(output.contains("modporterRegistrationId1 -> $items.LegacySmithingTemplateItem.createArmorTrimTemplate(Identifier.fromNamespaceAndPath(\"example\", \"mimic\"), " +
            "new net.minecraft.world.item.Item.Properties().requiredFeatures().setId("), output)
        assertTrue(output.contains("return List.of(Identifier.parse(\"container/slot/sword\"), Identifier.withDefaultNamespace(\"container/slot/helmet\"));"), output)
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacySmithingTemplateItem.java").readText()
        assertTrue(helper.contains("builder.accept(this.upgradeDescription);") && helper.contains("package $items;"), helper)
    }

    @Test fun `smithing template shapes without a registered literal transport refuse atomically`() {
        val cases = listOf(
            registry("static final Item LOOSE = SmithingTemplateItem.createNetheriteUpgradeTemplate();") to "outside a registry factory",
            registry("""public static final DeferredHolder<Item, Item> S = ITEMS.register("s", () -> new SmithingTemplateItem(Component.translatable("a"),
                Component.translatable("b"), Component.translatable("c"), Component.translatable("d"), Component.translatable("e"),
                List.of(ResourceLocation.fromNamespaceAndPath("example", "item/empty_slot_gem")), List.of()));""") to "has no generated 26.1.2 GUI sprite",
            registry("""public static final DeferredHolder<Item, Item> S = ITEMS.register("s", () -> new SmithingTemplateItem(Component.translatable("a"),
                Component.translatable("b"), Component.translatable("c"), Component.translatable("d"), Component.translatable("e"),
                List.of(ResourceLocation.parse("item/empty_slot_gem")), List.of()));""") to "minecraft:item/empty_slot_gem has no 26.1.2 GUI sprite",
        )
        for ((index, case) in cases.withIndex()) {
            val (source, api) = fixture("templates-refused$index")
            put(source, "src/main/java/example/ModItems.java", case.first)
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { case.second in it }, "case $index: " + result.errors.joinToString())
            assertEquals(before, snapshot(source))
        }
    }

    @Test fun `smithing template subclasses transport via DeferredRegister or construct-then-register and loose subclasses refuse`() {
        // Case 1: DeferredRegister-registered SmithingTemplateItem subclass
        val (deferredSrc, deferredApi) = fixture("template-sub-deferred")
        val subFile = put(deferredSrc, "src/main/java/example/CustomTemplate.java", """
            package example;
            import java.util.List;
            import net.minecraft.network.chat.Component;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.SmithingTemplateItem;
            public class CustomTemplate extends SmithingTemplateItem {
                public CustomTemplate(Component a, Component b, Component c, Component d, Component e, List<ResourceLocation> f, List<ResourceLocation> g) {
                    super(a, b, c, d, e, f, g);
                }
            }
        """)
        put(deferredSrc, "src/main/java/example/ModItems.java", registry("""
            public static final DeferredHolder<Item, Item> CUSTOM = ITEMS.register("custom", () -> new CustomTemplate(
                Component.translatable("a"), Component.translatable("b"), Component.translatable("c"),
                Component.translatable("d"), Component.translatable("e"), List.of(), List.of()));
        """))
        val deferredRes = apply(deferredSrc, deferredApi)
        assertTrue(deferredRes.errors.isEmpty(), deferredRes.errors.joinToString())
        val subOut = subFile.readText().replace(Regex("\\s+"), " ")
        assertTrue(subOut.contains("extends $items.LegacySmithingTemplateItem"), subOut)
        assertTrue(subOut.contains("CustomTemplate(net.minecraft.resources.Identifier modporterConstructionId,"), subOut)
        assertTrue(subOut.contains("ResourceKey.create(net.minecraft.core.registries.Registries.ITEM, modporterConstructionId)"), subOut)

        // Case 2: Construct-then-register SmithingTemplateItem subclass + Item subclass (Zeta/library style)
        val (selfSrc, selfApi) = fixture("template-sub-selfreg")
        put(selfSrc, "src/main/java/example/CustomRegistry.java", """
            package example;
            import net.minecraft.core.Registry;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Item;
            public class CustomRegistry {
                public ResourceLocation newId(String name) { return ResourceLocation.fromNamespaceAndPath("example", name); }
                public <T> void register(T obj, ResourceLocation id, ResourceKey<Registry<T>> reg) {}
                public void registerItem(Item item, String name) { register(item, newId(name), Registries.ITEM); }
            }
        """)
        val selfTemplate = put(selfSrc, "src/main/java/example/SelfTemplate.java", """
            package example;
            import java.util.List;
            import net.minecraft.network.chat.Component;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.SmithingTemplateItem;
            public class SelfTemplate extends SmithingTemplateItem {
                protected static final ResourceLocation ICON = ResourceLocation.withDefaultNamespace("item/empty_slot_sword");
                public SelfTemplate(String regname, CustomRegistry reg, Component a, Component b, Component c, Component d, Component e, List<ResourceLocation> f, List<ResourceLocation> g) {
                    super(a, b, c, d, e, f, g);
                    if (reg == null) return;
                    reg.registerItem(this, regname);
                }
            }
        """)
        val selfItem = put(selfSrc, "src/main/java/example/SelfItem.java", """
            package example;
            import net.minecraft.world.item.Item;
            public class SelfItem extends Item {
                public SelfItem(String regname, CustomRegistry reg, Properties props) {
                    super(props);
                    if (reg == null) return;
                    reg.registerItem(this, regname);
                }
            }
        """)
        val selfRes = apply(selfSrc, selfApi)
        assertTrue(selfRes.errors.isEmpty(), selfRes.errors.joinToString())
        val selfTemplateOut = selfTemplate.readText().replace(Regex("\\s+"), " ")
        assertTrue(selfTemplateOut.contains("extends $items.LegacySmithingTemplateItem"), selfTemplateOut)
        assertTrue(selfTemplateOut.contains("\"container/slot/sword\""), selfTemplateOut)
        assertTrue(selfTemplateOut.contains("reg != null ? new net.minecraft.world.item.Item.Properties().requiredFeatures().setId(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ITEM, reg.newId(regname)))"), selfTemplateOut)
        val selfItemOut = selfItem.readText().replace(Regex("\\s+"), " ")
        assertTrue(selfItemOut.contains("super((reg != null ? props.setId(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ITEM, reg.newId(regname))) : props));"), selfItemOut)
        val helperText = selfSrc.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacySmithingTemplateItem.java").readText()
        assertTrue(helperText.contains("normalizeIcons(baseSlotEmptyIcons)"), helperText)

        // Case 3: Unproven loose SmithingTemplateItem subclass refuses atomically
        val (looseSrc, looseApi) = fixture("template-sub-loose")
        put(looseSrc, "src/main/java/example/LooseTemplate.java", """
            package example;
            import java.util.List;
            import net.minecraft.network.chat.Component;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.SmithingTemplateItem;
            public class LooseTemplate extends SmithingTemplateItem {
                public LooseTemplate(Component a, Component b, Component c, Component d, Component e, List<ResourceLocation> f, List<ResourceLocation> g) {
                    super(a, b, c, d, e, f, g);
                }
            }
        """)
        val beforeLoose = snapshot(looseSrc)
        val looseRes = apply(looseSrc, looseApi)
        assertTrue(looseRes.errors.any { "Source subclass of the 1.21.1 SmithingTemplateItem needs explicit constructor transport" in it }, looseRes.errors.joinToString())
        assertEquals(beforeLoose, snapshot(looseSrc))
    }
}
