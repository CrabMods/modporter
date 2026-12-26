package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612GlobalLootResourcesTest {
    @TempDir lateinit var temp: Path
    private val main = "src/main/resources/"
    private val list = "data/neoforge/loot_modifiers/global_loot_modifiers.json"
    private val archive = "META-INF/modporter/neoforge-26.1.2/"
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }
    private fun fixture(name: String, selection: String = """{"replace":false,"entries":["example:z","example:a","example:m"]}"""): Path {
        val root = temp.resolve(name).createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, main + list, selection)
        for (id in listOf("z", "a", "m", "unused")) put(root, main + "data/example/loot_modifiers/$id.json", """{"type":"example:ordering_probe","conditions":[],"label":"$id"}""")
        return root
    }
    private fun pass() = Neo2612ResourcesPass(MigrationEngine.context(MigrationRoutes.planner.plan(
        PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true))
    private fun tree(root: Path) = Files.walk(root).use { files -> files.filter { it.isRegularFile() }.toList().associate { root.relativize(it).toString() to it.readBytes().toList() } }
    @Test fun `ordered source selection gets distinct native priorities and unselected definitions stay inactive`() {
        val root = fixture("normal")
        val original = root.resolve(main + list).readBytes().toList()
        val unused = root.resolve(main + "data/example/loot_modifiers/unused.json").readText()
        val before = tree(root)
        val preview = pass().analyze(root)
        assertTrue(preview.errors.isEmpty(), preview.errors.toString()); assertEquals(before, tree(root))
        val result = pass().apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertFalse(root.resolve(main + list).exists())
        assertEquals(original, root.resolve(main + archive + "legacy-global-loot-modifiers.json").readBytes().toList())
        for ((id, priority) in listOf("z" to 1002, "a" to 1001, "m" to 1000)) {
            val json = Json.parseToJsonElement(root.resolve(main + "data/example/loot_modifiers/$id.json").readText()).jsonObject
            assertEquals(priority, json.getValue("priority").jsonPrimitive.int)
            assertEquals(id, json.getValue("label").jsonPrimitive.content)
            assertEquals(JsonArray(emptyList()), json["conditions"])
        }
        assertFalse(root.resolve(main + "data/example/loot_modifiers/unused.json").exists())
        assertEquals(unused, root.resolve(main + archive + "disabled-loot-modifiers/example/unused.json").readText())
        val again = pass().apply(root)
        assertTrue(again.errors.isEmpty(), again.errors.toString()); assertTrue(again.changes.isEmpty(), again.changes.toString())
    }
    @Test fun `cross pack control foreign ids duplicate selections and authored priorities refuse atomically`() {
        val selections = listOf(
            """{"replace":true,"entries":["example:z"]}""",
            """{"replace":false,"entries":["foreign:z"]}""",
            """{"replace":false,"entries":["example:z","example:z"]}""",
            """{"replace":false,"entries":["example:missing"]}""")
        for ((i, source) in selections.withIndex()) {
            val root = fixture("refused$i", source); val before = tree(root)
            assertTrue(pass().apply(root).errors.isNotEmpty()); assertEquals(before, tree(root))
        }
        val root = fixture("priority")
        put(root, main + "data/example/loot_modifiers/z.json", """{"type":"example:ordering_probe","conditions":[],"priority":7}""")
        val before = tree(root)
        assertTrue(pass().apply(root).errors.any { "Authored priority" in it }); assertEquals(before, tree(root))
    }
    @Test fun `a source data generator that could overwrite priority output needs explicit source id transport`() {
        val root = fixture("generator")
        put(root, "src/main/java/example/Provider.java", """
            package example;
            import net.neoforged.neoforge.common.data.GlobalLootModifierProvider;
            abstract class Provider extends GlobalLootModifierProvider { void start() { add("z", null); } }
        """.trimIndent())
        val before = tree(root)
        assertTrue(pass().apply(root).errors.any { "datagen priority transport" in it }); assertEquals(before, tree(root))
    }
    @Test fun `generated global list inputs cannot be silently erased by the native generator cache`() {
        val root = fixture("generated")
        val old = root.resolve(main + list)
        val target = root.resolve("src/generated/resources/$list"); target.parent.createDirectories(); Files.move(old, target)
        val before = tree(root)
        assertTrue(pass().apply(root).errors.any { "datagen priority transport" in it }); assertEquals(before, tree(root))
    }

    @Test fun `generated global list paired with GlobalLootModifierProvider transports per-id priorities across passes`() {
        val root = temp.resolve("glm-datagen").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/generated/resources/$list", """{"replace":false,"entries":["example:first","example:second"]}""")
        put(root, "src/generated/resources/data/example/loot_modifiers/first.json", """{"type":"example:mod_first","conditions":[]}""")
        put(root, "src/generated/resources/data/example/loot_modifiers/second.json", """{"type":"example:mod_second","conditions":[]}""")
        val api = temp.resolve("glm-api").createDirectories()
        mapOf(
            "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
            "net/minecraft/world/level/storage/loot/predicates/LootItemCondition.java" to "package net.minecraft.world.level.storage.loot.predicates; public interface LootItemCondition {}",
            "net/neoforged/neoforge/common/loot/IGlobalLootModifier.java" to "package net.neoforged.neoforge.common.loot; public interface IGlobalLootModifier { int DEFAULT_PRIORITY = 1000; }",
            "net/neoforged/neoforge/common/loot/LootModifier.java" to "package net.neoforged.neoforge.common.loot; public abstract class LootModifier implements IGlobalLootModifier { protected LootModifier(net.minecraft.world.level.storage.loot.predicates.LootItemCondition[] conditions) {} }",
            "net/neoforged/neoforge/common/data/GlobalLootModifierProvider.java" to "package net.neoforged.neoforge.common.data; public abstract class GlobalLootModifierProvider { public GlobalLootModifierProvider(net.minecraft.data.PackOutput out, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> reg, String modid) {} public <T extends net.neoforged.neoforge.common.loot.IGlobalLootModifier> void add(String name, T inst) {} protected abstract void start(); }"
        ).forEach { (k, v) -> put(api, k, v) }
        val modFile = put(root, "src/main/java/example/ModLootModifier.java", """
            package example;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import net.neoforged.neoforge.common.loot.LootModifier;
            public class ModLootModifier extends LootModifier {
                public ModLootModifier(LootItemCondition[] conditions) { super(conditions); }
            }
        """.trimIndent())
        val provFile = put(root, "src/main/java/example/Provider.java", """
            package example;
            import net.minecraft.data.PackOutput;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import net.neoforged.neoforge.common.data.GlobalLootModifierProvider;
            import java.util.concurrent.CompletableFuture;
            public class Provider extends GlobalLootModifierProvider {
                public Provider(PackOutput o, CompletableFuture<HolderLookup.Provider> r) { super(o, r, "example"); }
                @Override protected void start() {
                    add("first", new ModLootModifier(new LootItemCondition[0]));
                    add("second", new ModLootModifier(new LootItemCondition[0]));
                }
            }
        """.trimIndent())
        val solver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver()
        val config = com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(solver))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(api, config))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(root.resolve("src/main/java"), config))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val apiResult = com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())
        val provText = provFile.readText()
        assertTrue(provText.contains("""add("first", new ModLootModifier(new LootItemCondition[0], 1001));"""), provText)
        assertTrue(provText.contains("""add("second", new ModLootModifier(new LootItemCondition[0], 1000));"""), provText)
        assertTrue(modFile.readText().contains("int modporterPriority"), modFile.readText())
        val resResult = pass().apply(root)
        assertTrue(resResult.errors.isEmpty(), resResult.errors.joinToString())
        assertTrue(root.resolve("src/main/resources/$archive/legacy-global-loot-modifiers.json").isRegularFile())
        assertFalse(root.resolve("src/generated/resources/$list").exists())
        assertEquals(1001, Json.parseToJsonElement(root.resolve("src/generated/resources/data/example/loot_modifiers/first.json").readText()).jsonObject["priority"]?.jsonPrimitive?.int)
        assertEquals(1000, Json.parseToJsonElement(root.resolve("src/generated/resources/data/example/loot_modifiers/second.json").readText()).jsonObject["priority"]?.jsonPrimitive?.int)
    }

    @Test fun `RecordCodecBuilder serializer method references bind Ingredient and ShapedRecipePattern map fields`() {
        val root = temp.resolve("codec-recipe").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/Recipes.java", """
            package example;
            import com.mojang.serialization.Codec;
            import com.mojang.serialization.MapCodec;
            import com.mojang.serialization.codecs.RecordCodecBuilder;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraft.world.item.crafting.ShapedRecipePattern;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class Recipes {
                public static final DeferredRegister<RecipeSerializer<?>> SERIALIZERS = DeferredRegister.create(Registries.RECIPE_SERIALIZER, "example");
                static {
                    SERIALIZERS.register("uncrafting", Uncrafting.Serializer::new);
                    SERIALIZERS.register("crumble", Crumble.Serializer::new);
                }
                public static class Uncrafting {
                    public static class Serializer {
                        public static final MapCodec<Uncrafting> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                            Codec.INT.optionalFieldOf("cost", -1).forGetter(r -> 0),
                            Ingredient.CODEC.fieldOf("input").forGetter(r -> null),
                            ShapedRecipePattern.MAP_CODEC.forGetter(r -> null)
                        ).apply(i, null));
                    }
                }
                public static class Crumble {
                    public static class Serializer {
                        public static final MapCodec<Crumble> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                            Codec.STRING.fieldOf("from").forGetter(r -> ""),
                            Codec.STRING.fieldOf("to").forGetter(r -> "")
                        ).apply(i, null));
                    }
                }
            }
        """.trimIndent())
        val uncraftingJson = put(root, "src/generated/resources/data/example/recipe/u.json", """
            {"type":"example:uncrafting","cost":4,"input":{"item":"minecraft:tipped_arrow"},"key":{"A":{"item":"minecraft:arrow"}},"pattern":["AAA"]}
        """.trimIndent())
        val crumbleJson = put(root, "src/generated/resources/data/example/recipe/c.json", """
            {"type":"example:crumble","from":"minecraft:stone","to":"minecraft:cobblestone"}
        """.trimIndent())
        val result = pass().apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val migrated = Json.parseToJsonElement(uncraftingJson.readText()).jsonObject
        assertEquals(JsonPrimitive("minecraft:tipped_arrow"), migrated["input"])
        assertEquals(JsonPrimitive("minecraft:arrow"), migrated["key"]?.jsonObject?.get("A"))
        assertEquals(JsonPrimitive("minecraft:stone"), Json.parseToJsonElement(crumbleJson.readText()).jsonObject["from"])
    }

    @Test fun `AddTableLootModifier subclasses and overloaded datagen helpers preserve per-id priorities across item lookup injection`() {
        val root = temp.resolve("glm-helpers").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/generated/resources/$list", """{"replace":false,"entries":["example:table","example:direct","example:short","example:full"]}""")
        for (id in listOf("table", "direct", "short", "full")) {
            put(root, "src/generated/resources/data/example/loot_modifiers/$id.json", """{"type":"example:t","conditions":[]}""")
        }
        val api = temp.resolve("glm-helper-api").createDirectories()
        mapOf(
            "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider { HolderGetter<Object> lookupOrThrow(Object key); } interface HolderGetter<T> {} }",
            "net/minecraft/core/registries/Registries.java" to "package net.minecraft.core.registries; public class Registries { public static final Object ITEM = new Object(); }",
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
            "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> {}",
            "net/minecraft/world/level/storage/loot/LootTable.java" to "package net.minecraft.world.level.storage.loot; public class LootTable {}",
            "net/minecraft/world/level/storage/loot/predicates/LootItemCondition.java" to "package net.minecraft.world.level.storage.loot.predicates; public interface LootItemCondition {}",
            "net/minecraft/advancements/critereon/ItemPredicate.java" to "package net.minecraft.advancements.critereon; public class ItemPredicate { public static class Builder { public static Builder item() { return new Builder(); } public Builder of(net.minecraft.tags.TagKey<?> tag) { return this; } } }",
            "net/neoforged/neoforge/common/loot/IGlobalLootModifier.java" to "package net.neoforged.neoforge.common.loot; public interface IGlobalLootModifier { int DEFAULT_PRIORITY = 1000; }",
            "net/neoforged/neoforge/common/loot/LootModifier.java" to "package net.neoforged.neoforge.common.loot; public abstract class LootModifier implements IGlobalLootModifier { protected LootModifier(net.minecraft.world.level.storage.loot.predicates.LootItemCondition[] conditions) {} }",
            "net/neoforged/neoforge/common/loot/AddTableLootModifier.java" to "package net.neoforged.neoforge.common.loot; public class AddTableLootModifier extends LootModifier { public AddTableLootModifier(net.minecraft.world.level.storage.loot.predicates.LootItemCondition[] conditions, net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> table) { super(conditions); } }",
            "net/neoforged/neoforge/common/data/GlobalLootModifierProvider.java" to "package net.neoforged.neoforge.common.data; public abstract class GlobalLootModifierProvider { protected net.minecraft.core.HolderLookup.Provider registries; public GlobalLootModifierProvider(net.minecraft.data.PackOutput out, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> reg, String modid) {} public <T extends net.neoforged.neoforge.common.loot.IGlobalLootModifier> void add(String name, T inst) {} protected abstract void start(); }"
        ).forEach { (k, v) -> put(api, k, v) }
        val tableFile = put(root, "src/main/java/example/CustomTableModifier.java", """
            package example;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.level.storage.loot.LootTable;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import net.neoforged.neoforge.common.loot.AddTableLootModifier;
            public class CustomTableModifier extends AddTableLootModifier {
                public CustomTableModifier(LootItemCondition[] conditionsIn, ResourceKey<LootTable> lootTable) { super(conditionsIn, lootTable); }
            }
        """.trimIndent())
        val itemFile = put(root, "src/main/java/example/CustomItemModifier.java", """
            package example;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import net.neoforged.neoforge.common.loot.LootModifier;
            public class CustomItemModifier extends LootModifier {
                public CustomItemModifier(LootItemCondition[] conditions, int count) { super(conditions); }
            }
        """.trimIndent())
        val provFile = put(root, "src/main/java/example/Provider.java", """
            package example;
            import net.minecraft.advancements.critereon.ItemPredicate;
            import net.minecraft.data.PackOutput;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.level.storage.loot.LootTable;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import net.neoforged.neoforge.common.data.GlobalLootModifierProvider;
            import java.util.concurrent.CompletableFuture;
            public class Provider extends GlobalLootModifierProvider {
                public Provider(PackOutput o, CompletableFuture<HolderLookup.Provider> r) { super(o, r, "example"); }
                @Override protected void start() {
                    this.add("table", this.makeTable(null));
                    this.add("direct", new CustomItemModifier(new LootItemCondition[0], 1));
                    this.add("short", this.knife(null, "a", "b"));
                    this.add("full", this.knife(null, true, "c"));
                }
                private CustomTableModifier makeTable(ResourceKey<LootTable> table) {
                    return new CustomTableModifier(new LootItemCondition[0], table);
                }
                private CustomItemModifier knife(TagKey<?> tag, String... ids) {
                    return this.knife(tag, false, ids);
                }
                private CustomItemModifier knife(TagKey<?> tag, boolean flag, String... ids) {
                    ItemPredicate.Builder.item().of(tag);
                    return new CustomItemModifier(new LootItemCondition[0], ids.length);
                }
            }
        """.trimIndent())
        val solver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver()
        val config = com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(solver))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(api, config))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(root.resolve("src/main/java"), config))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val apiResult = com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())
        assertTrue(tableFile.readText().contains("CustomTableModifier(LootItemCondition[] conditionsIn, int modporterPriority, ResourceKey<LootTable> lootTable)"), tableFile.readText())
        assertTrue(tableFile.readText().contains("super(conditionsIn, modporterPriority, lootTable);"), tableFile.readText())
        assertTrue(itemFile.readText().contains("CustomItemModifier(LootItemCondition[] conditions, int modporterPriority, int count)"), itemFile.readText())
        val provText = provFile.readText()
        assertTrue(provText.contains("""this.add("table", this.makeTable(1003, null));"""), provText)
        assertTrue(provText.contains("""this.add("direct", new CustomItemModifier(new LootItemCondition[0], 1002, 1));"""), provText)
        assertTrue(provText.contains("this.knife(this.registries.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM), 1001,"), provText)
        assertTrue(provText.contains("this.knife(this.registries.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM), 1000,"), provText)
        val resResult = pass().apply(root)
        assertTrue(resResult.errors.isEmpty(), resResult.errors.joinToString())
        assertEquals(1003, Json.parseToJsonElement(root.resolve("src/generated/resources/data/example/loot_modifiers/table.json").readText()).jsonObject["priority"]?.jsonPrimitive?.int)
        assertEquals(1000, Json.parseToJsonElement(root.resolve("src/generated/resources/data/example/loot_modifiers/full.json").readText()).jsonObject["priority"]?.jsonPrimitive?.int)

        // Fail closed when a helper ignores or mutates its priority parameter.
        val unmigrated = temp.resolve("glm-helper-refused").createDirectories()
        put(unmigrated, "gradle.properties", "mod_id=example\n")
        put(unmigrated, "src/generated/resources/$list", """{"replace":false,"entries":["example:first"]}""")
        put(unmigrated, "src/generated/resources/data/example/loot_modifiers/first.json", """{"type":"example:t","conditions":[]}""")
        put(unmigrated, "src/main/java/example/Provider.java", """
            package example;
            import net.neoforged.neoforge.common.data.GlobalLootModifierProvider;
            abstract class Provider extends GlobalLootModifierProvider {
                void start() { add("first", make(1000)); }
                Object make(int p) { p = 7; return new Object(null, p); }
            }
        """.trimIndent())
        assertTrue(pass().apply(unmigrated).errors.any { "datagen priority transport" in it })
    }

    @Test fun `helper calls with uninferred generic builder arguments keep fixed-arity priority transport`() {
        val root = temp.resolve("glm-helper-unsolved-arg").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/generated/resources/$list", """{"replace":false,"entries":["example:rice","example:wheat"]}""")
        put(root, "src/generated/resources/data/example/loot_modifiers/rice.json", """{"type":"example:t","conditions":[]}""")
        put(root, "src/generated/resources/data/example/loot_modifiers/wheat.json", """{"type":"example:t","conditions":[]}""")
        val api = temp.resolve("glm-unsolved-api").createDirectories()
        mapOf(
            "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
            "net/minecraft/world/level/storage/loot/predicates/LootItemCondition.java" to "package net.minecraft.world.level.storage.loot.predicates; public interface LootItemCondition { interface Builder {} }",
            "net/neoforged/neoforge/common/loot/IGlobalLootModifier.java" to "package net.neoforged.neoforge.common.loot; public interface IGlobalLootModifier { int DEFAULT_PRIORITY = 1000; }",
            "net/neoforged/neoforge/common/loot/LootModifier.java" to "package net.neoforged.neoforge.common.loot; public abstract class LootModifier implements IGlobalLootModifier { protected LootModifier(net.minecraft.world.level.storage.loot.predicates.LootItemCondition[] conditions) {} }",
            "net/neoforged/neoforge/common/data/GlobalLootModifierProvider.java" to "package net.neoforged.neoforge.common.data; public abstract class GlobalLootModifierProvider { public GlobalLootModifierProvider(net.minecraft.data.PackOutput out, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> reg, String modid) {} public <T extends net.neoforged.neoforge.common.loot.IGlobalLootModifier> void add(String name, T inst) {} protected abstract void start(); }"
        ).forEach { (k, v) -> put(api, k, v) }
        put(root, "src/main/java/example/CustomItemModifier.java", """
            package example;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import net.neoforged.neoforge.common.loot.LootModifier;
            public class CustomItemModifier extends LootModifier {
                public CustomItemModifier(LootItemCondition[] conditions) { super(conditions); }
            }
        """.trimIndent())
        val provFile = put(root, "src/main/java/example/Provider.java", """
            package example;
            import net.minecraft.data.PackOutput;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import net.neoforged.neoforge.common.data.GlobalLootModifierProvider;
            import java.util.concurrent.CompletableFuture;
            public class Provider extends GlobalLootModifierProvider {
                public Provider(PackOutput o, CompletableFuture<HolderLookup.Provider> r) { super(o, r, "example"); }
                static class Unsolved {
                    static <T extends LootItemCondition.Builder> T prop(T x) { return x; }
                }
                @Override protected void start() {
                    this.add("rice", this.straw(Unsolved.<LootItemCondition.Builder>prop(null), 1.0F));
                    this.add("wheat", this.straw(null, 0.5F));
                }
                private CustomItemModifier straw(LootItemCondition.Builder builder, float chance) {
                    return new CustomItemModifier(new LootItemCondition[0]);
                }
            }
        """.trimIndent())
        val solver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver()
        val config = com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(solver))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(api, config))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(root.resolve("src/main/java"), config))
        solver.add(com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val apiResult = com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())
        val provText = provFile.readText()
        assertTrue(provText.contains("""this.add("rice", this.straw(1001, Unsolved.<LootItemCondition.Builder>prop(null), 1.0F));"""), provText)
        assertTrue(provText.contains("""this.add("wheat", this.straw(1000, null, 0.5F));"""), provText)
        val resResult = pass().apply(root)
        assertTrue(resResult.errors.isEmpty(), resResult.errors.joinToString())
        assertEquals(1001, Json.parseToJsonElement(root.resolve("src/generated/resources/data/example/loot_modifiers/rice.json").readText()).jsonObject["priority"]?.jsonPrimitive?.int)
        assertEquals(1000, Json.parseToJsonElement(root.resolve("src/generated/resources/data/example/loot_modifiers/wheat.json").readText()).jsonObject["priority"]?.jsonPrimitive?.int)
    }
}
