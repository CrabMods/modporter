package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.DatagenContractEntry
import com.modporter.rules.neoforge1211to2612.DatagenContractManifest
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612Datagen
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** Tag ingredients a library keeps in a value class across its API boundary (Neo2612LookupCarriers, datagen contracts). */
class Neo2612LookupCarriersTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, value: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun run(source: Path, api: Path, extra: Path? = null, linked: List<DatagenContractEntry>? = null): PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); extra?.let { solver.add(JavaParserTypeSolver(it, config)) }
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val datagen = Neo2612Datagen().also { if (linked != null) it.linkedContracts = linked }
        return Neo2612ApiTypesPass(context, { config }, { solver }, datagen = datagen).apply(source)
    }

    private fun api(name: String): Path {
        val api = temp.resolve(name)
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider {} }")
        put(api, "net/minecraft/data/PackOutput.java", "package net.minecraft.data; public class PackOutput {}")
        put(api, "net/minecraft/data/DataProvider.java", "package net.minecraft.data; public interface DataProvider {}")
        put(api, "net/minecraft/data/recipes/RecipeOutput.java", "package net.minecraft.data.recipes; public interface RecipeOutput {}")
        put(api, "net/minecraft/data/recipes/RecipeProvider.java", """
            package net.minecraft.data.recipes;
            public abstract class RecipeProvider implements net.minecraft.data.DataProvider {
                public RecipeProvider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) {}
                protected abstract void buildRecipes(RecipeOutput output);
            }
        """)
        put(api, "net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public class TagKey<T> {}")
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike {}")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient {
                public static Ingredient of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return null; }
                public static Ingredient of(net.minecraft.world.level.ItemLike... items) { return null; }
                public boolean isEmpty() { return false; }
            }
        """)
        return api
    }

    private val carrier = """
        package lib;
        public final class Carrier {
            private final net.minecraft.world.item.crafting.Ingredient parent;
            private final Object id;
            private Carrier(net.minecraft.world.item.crafting.Ingredient parent, Object id) {
                this.parent = parent;
                this.id = id;
            }
            public static Carrier items(net.minecraft.world.level.ItemLike item) { return ingredient(net.minecraft.world.item.crafting.Ingredient.of(item), item); }
            public static Carrier tag(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) {
                return ingredient(net.minecraft.world.item.crafting.Ingredient.of(tag), tag);
            }
            public static Carrier ingredient(net.minecraft.world.item.crafting.Ingredient parent, Object id) { return new Carrier(parent, id); }
            public net.minecraft.world.item.crafting.Ingredient toVanilla() {
                return parent;
            }
            public boolean isEmpty() {
                return this.parent.isEmpty();
            }
        }
    """

    @Test fun `a library carrier defers its tag ingredient to the reader that has the data run's lookup and publishes the contract`() {
        val source = temp.resolve("library").createDirectories()
        put(source, "settings.gradle", "rootProject.name = 'shared'\n")
        val api = api("library-api")
        val carrierFile = put(source, "src/main/java/lib/Carrier.java", carrier)
        val providerFile = put(source, "src/main/java/lib/Recipes.java", """
            package lib;
            public class Recipes extends net.minecraft.data.recipes.RecipeProvider {
                public Recipes(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup); }
                @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) {}
                public void cut(Carrier source) { use(source.toVanilla()); }
                private void use(net.minecraft.world.item.crafting.Ingredient ingredient) {}
                private net.minecraft.resources.ResourceLocation id;
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val text = carrierFile.readText()
        assertTrue(text.contains("private net.minecraft.world.item.crafting.Ingredient parent;"), text)
        assertTrue(text.contains("return Carrier.modporterDeferParent(ingredient((net.minecraft.world.item.crafting.Ingredient) null, tag), tag);"), text)
        assertTrue(text.contains("return this.modporterParent(null);"), text)
        assertTrue(text.contains("return this.modporterParent(null).isEmpty();"), text)
        assertTrue(text.contains("public net.minecraft.world.item.crafting.Ingredient toVanilla(net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> modporterItems)"), text)
        assertTrue(text.contains("this.parent = net.minecraft.world.item.crafting.Ingredient.of(items.getOrThrow(this.modporterParentTag));"), text)
        assertTrue(providerFile.readText().contains("use(source.toVanilla(this.items));"), providerFile.readText())
        val manifest = Json.decodeFromString(DatagenContractManifest.serializer(), source.resolve("src/main/resources/META-INF/modporter/datagen-contracts.json").readText())
        assertEquals("shared", manifest.library)
        val materialize = manifest.entries.single { it.kind == "materialize" }
        assertEquals(listOf("lib.Carrier", "toVanilla"), listOf(materialize.owner, materialize.method))
        assertTrue(materialize.concrete.any { it.startsWith("items(") } && materialize.concrete.any { it.startsWith("ingredient(") } &&
            materialize.concrete.none { it.startsWith("tag(") }, materialize.concrete.joinToString())
        assertEquals("isEmpty", manifest.entries.single { it.kind == "materializeOnly" }.method)
    }

    @Test fun `a consumer passes its data-run lookup to linked carrier readers and fails closed elsewhere`() {
        val api = api("consumer-api")
        val library = temp.resolve("consumer-lib")
        put(library, "lib/Carrier.java", carrier)
        val contracts = listOf(
            DatagenContractEntry("lib.Carrier", "toVanilla", emptyList(), "materialize",
                listOf("items(net.minecraft.world.level.ItemLike)", "ingredient(net.minecraft.world.item.crafting.Ingredient,java.lang.Object)")),
            DatagenContractEntry("lib.Carrier", "isEmpty", emptyList(), "materializeOnly",
                listOf("items(net.minecraft.world.level.ItemLike)", "ingredient(net.minecraft.world.item.crafting.Ingredient,java.lang.Object)")))
        val source = temp.resolve("consumer").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val recipes = """
            package example;
            class Recipes extends net.minecraft.data.recipes.RecipeProvider {
                static net.minecraft.tags.TagKey<net.minecraft.world.item.Item> TAG;
                static final java.util.function.Supplier<lib.Carrier> SUPPLIED = () -> lib.Carrier.tag(TAG);
                Recipes(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup); }
                @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) {
                    use(SUPPLIED.get().toVanilla());
                    use(lib.Carrier.items(null).toVanilla());
                }
                private void use(net.minecraft.world.item.crafting.Ingredient ingredient) {}
                private net.minecraft.resources.ResourceLocation id;
                %s
            }
        """
        val file = put(source, "src/main/java/example/Recipes.java", recipes.format(""))
        val accepted = run(source, api, library, contracts)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString("\n"))
        val text = file.readText()
        assertTrue(text.contains("() -> lib.Carrier.tag(TAG);"), text)
        assertTrue(text.contains("use(SUPPLIED.get().toVanilla(this.items));"), text)
        assertTrue(text.contains("use(lib.Carrier.items(null).toVanilla());"), text)

        put(source, "src/main/java/example/Recipes.java", recipes.format("static boolean runtime() { return SUPPLIED.get().isEmpty(); }"))
        val refused = run(source, api, library, contracts)
        assertTrue(refused.errors.any { "lib.Carrier#isEmpty" in it && "deferred" in it }, refused.errors.joinToString("\n"))
    }
}
