package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyDataAndTagContracts
import com.modporter.rules.neoforge1211to2612.Neo2612MixinTargetContracts
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612Wave6MixinTargetContractsTest {
    @TempDir
    lateinit var temp: Path

    private data class Fixture(
        val root: Path,
        val units: Map<String, CompilationUnit>,
        val solver: CombinedTypeSolver
    )

    private fun project(
        name: String,
        sources: Map<String, String>,
        mixinsJsonEntries: List<String> = emptyList()
    ): Fixture {
        val root = temp.resolve(name)
        val apiRoot = root.resolve("api")
        val srcRoot = root.resolve("src/main/java")
        root.resolve("src/main/resources/META-INF").createDirectories()
        root.resolve("src/main/resources/META-INF/neoforge.mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[4,)"
            license="MIT"
            [[mods]]
            modId="sample"
            version="1.0"
            """.trimIndent() + "\n"
        )
        if (mixinsJsonEntries.isNotEmpty()) {
            val entries = mixinsJsonEntries.joinToString(", ") { "\"$it\"" }
            root.resolve("src/main/resources/sample.mixins.json").writeText(
                """
                {
                  "required": true,
                  "package": "fixture",
                  "mixins": [$entries]
                }
                """.trimIndent() + "\n"
            )
        }
        for ((rel, text) in stubApi()) {
            apiRoot.resolve(rel).also { it.parent.createDirectories() }.writeText(text.trimIndent() + "\n")
        }
        val files = linkedMapOf<String, Path>()
        for ((rel, text) in sources) {
            val file = srcRoot.resolve(rel).also { it.parent.createDirectories() }
            file.writeText(text.trimIndent() + "\n")
            files[rel] = file
        }
        val solver = CombinedTypeSolver(
            ReflectionTypeSolver(),
            JavaParserTypeSolver(apiRoot),
            JavaParserTypeSolver(srcRoot)
        )
        val parser = JavaParser(
            ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
                .setSymbolResolver(JavaSymbolSolver(solver))
        )
        val units = files.mapValues { (_, path) ->
            val res = parser.parse(path)
            assertTrue(res.isSuccessful, "Parse failed for $path: ${res.problems}")
            res.result.orElseThrow()
        }
        return Fixture(root, units, solver)
    }

    private fun apply(
        fixture: Fixture,
        mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins()
    ): Pair<Map<String, String>, Neo2612MixinTargetContracts> {
        val rule = Neo2612MixinTargetContracts(fixture.root, fixture.units.values.toList(), fixture.solver, mixins)
        fixture.units.values.forEach { unit -> rule.plan(unit).forEach { it() } }
        fixture.units.values.forEach { unit -> rule.detached.applyLate(unit) }
        val targetParser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val printed = fixture.units.mapValues { (_, unit) ->
            Neo2612PrintedSource.printVerified(unit, targetParser, true) { unit.toString() }.source
        }
        return printed to rule
    }

    @Test
    fun `migrates all 8 Wave 6 mixin target incompatibilities cleanly without reflection`() {
        val fixture = project(
            "wave6-all-mixins",
            sources = mapOf(
                "fixture/AccessItem.java" to """
                    package fixture;
                    import net.minecraft.core.component.DataComponentMap;
                    import net.minecraft.world.item.Item;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Mutable;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(Item.class)
                    public interface AccessItem {
                        @Accessor("components")
                        DataComponentMap sample${'$'}getComponents();
                        @Mutable
                        @Accessor("components")
                        void sample${'$'}setComponents(DataComponentMap components);
                    }
                """,
                "fixture/AccessExplosion.java" to """
                    package fixture;
                    import net.minecraft.world.damagesource.DamageSource;
                    import net.minecraft.world.level.Explosion;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(Explosion.class)
                    public interface AccessExplosion {
                        @Accessor("damageSource")
                        DamageSource sample${'$'}getDamageSource();
                    }
                """,
                "fixture/AccessRecipeManager.java" to """
                    package fixture;
                    import com.google.common.collect.Multimap;
                    import java.util.Map;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.world.item.crafting.RecipeHolder;
                    import net.minecraft.world.item.crafting.RecipeManager;
                    import net.minecraft.world.item.crafting.RecipeType;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(RecipeManager.class)
                    public interface AccessRecipeManager {
                        @Accessor("byType")
                        Multimap<RecipeType<?>, RecipeHolder<?>> sample${'$'}getByType();
                        @Accessor("byType")
                        void sample${'$'}setByType(Multimap<RecipeType<?>, RecipeHolder<?>> recipeMap);
                        @Accessor("byName")
                        Map<ResourceLocation, RecipeHolder<?>> sample${'$'}getByName();
                        @Accessor("byName")
                        void sample${'$'}setByName(Map<ResourceLocation, RecipeHolder<?>> byName);
                    }
                """,
                "fixture/AccessSmithingTransformRecipe.java" to """
                    package fixture;
                    import net.minecraft.world.item.crafting.Ingredient;
                    import net.minecraft.world.item.crafting.SmithingTransformRecipe;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(SmithingTransformRecipe.class)
                    public interface AccessSmithingTransformRecipe {
                        @Accessor("template")
                        Ingredient sample${'$'}getTemplate();
                        @Accessor("base")
                        Ingredient sample${'$'}getBase();
                        @Accessor("addition")
                        Ingredient sample${'$'}getAddition();
                    }
                """,
                "fixture/AccessSmithingTrimRecipe.java" to """
                    package fixture;
                    import net.minecraft.world.item.crafting.Ingredient;
                    import net.minecraft.world.item.crafting.SmithingTrimRecipe;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    import org.spongepowered.asm.mixin.gen.Invoker;
                    @Mixin(SmithingTrimRecipe.class)
                    public interface AccessSmithingTrimRecipe {
                        @Invoker("<init>")
                        static SmithingTrimRecipe sample${'$'}create(Ingredient a, Ingredient b, Ingredient c) {
                            throw new UnsupportedOperationException();
                        }
                        @Accessor("template")
                        Ingredient sample${'$'}getTemplate();
                        @Accessor("base")
                        Ingredient sample${'$'}getBase();
                        @Accessor("addition")
                        Ingredient sample${'$'}getAddition();
                    }
                """,
                "fixture/MixinIngredient.java" to """
                    package fixture;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.crafting.Ingredient;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(Ingredient.class)
                    public class MixinIngredient {
                        @Inject(method = "getItems", at = @At("HEAD"))
                        public void sample${'$'}onItems(CallbackInfoReturnable<ItemStack[]> cir) {
                            System.out.println("items");
                        }
                    }
                """,
                "fixture/AccessLootModifierManager.java" to """
                    package fixture;
                    import java.util.Map;
                    import net.minecraft.resources.ResourceLocation;
                    import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
                    import net.neoforged.neoforge.common.loot.LootModifierManager;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(value = LootModifierManager.class, remap = false)
                    public interface AccessLootModifierManager {
                        @Accessor(value = "registeredLootModifiers", remap = false)
                        Map<ResourceLocation, IGlobalLootModifier> sample${'$'}getModifiers();
                        @Accessor(value = "registeredLootModifiers", remap = false)
                        void sample${'$'}setModifiers(Map<ResourceLocation, IGlobalLootModifier> map);
                    }
                """,
                "fixture/AccessNeoForgeInternalHandler.java" to """
                    package fixture;
                    import net.neoforged.neoforge.common.NeoForgeInternalHandler;
                    import net.neoforged.neoforge.common.loot.LootModifierManager;
                    import net.neoforged.neoforge.registries.DataMapLoader;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    import org.spongepowered.asm.mixin.gen.Invoker;
                    @Mixin(value = NeoForgeInternalHandler.class, remap = false)
                    public interface AccessNeoForgeInternalHandler {
                        @Accessor("DATA_MAPS")
                        static DataMapLoader sample${'$'}getDataMap() {
                            throw new UnsupportedOperationException();
                        }
                        @Invoker(value = "getLootModifierManager", remap = false)
                        static LootModifierManager sample${'$'}getLootModifierManager() {
                            throw new UnsupportedOperationException();
                        }
                    }
                """,
                "caller/Caller.java" to """
                    package caller;
                    import fixture.AccessItem;
                    import fixture.AccessRecipeManager;
                    import fixture.AccessSmithingTrimRecipe;
                    import fixture.AccessNeoForgeInternalHandler;
                    import net.minecraft.world.item.crafting.Ingredient;
                    public class Caller {
                        public void use(Object obj, Ingredient a, Ingredient b, Ingredient c) {
                            ((AccessItem) obj).sample${'$'}getComponents();
                            ((AccessRecipeManager) obj).sample${'$'}getByName();
                            ((fixture.AccessSmithingTransformRecipe) obj).sample${'$'}getTemplate();
                            AccessSmithingTrimRecipe.sample${'$'}create(a, b, c);
                            AccessNeoForgeInternalHandler.sample${'$'}getLootModifierManager();
                        }
                    }
                """,
                "fixture/SamePkgCaller.java" to """
                    package fixture;
                    public class SamePkgCaller {
                        public void use(Object obj) {
                            ((AccessLootModifierManager) obj).sample${'$'}getModifiers();
                        }
                    }
                """
            ),
            mixinsJsonEntries = listOf(
                "AccessItem",
                "AccessExplosion",
                "AccessRecipeManager",
                "AccessSmithingTransformRecipe",
                "AccessSmithingTrimRecipe",
                "MixinIngredient",
                "AccessLootModifierManager",
                "AccessNeoForgeInternalHandler"
            )
        )
        val mixins = Neo2612GeneratedMixins()
        val (printed, rule) = apply(fixture, mixins)

        // 1. AccessItem detached + LegacyItemComponentsAccessMixin registered & relocated out of active mixin pkg
        val accessItem = printed.getValue("fixture/AccessItem.java")
        assertContains(accessItem, "package com.modporter.relocated.sample.v2612;")
        assertFalse("@Mixin" in accessItem, accessItem)
        assertFalse("@Accessor" in accessItem, accessItem)
        assertFalse("@Mutable" in accessItem, accessItem)

        // 2. AccessExplosion retargeted to ServerExplosion (still active mixin)
        val accessExplosion = printed.getValue("fixture/AccessExplosion.java")
        assertContains(accessExplosion, "package fixture;")
        assertContains(accessExplosion, "@Mixin(net.minecraft.world.level.ServerExplosion.class)")

        // 3. AccessRecipeManager detached + LegacyRecipeManagerAccess + 2 mixins
        val accessRecipeMgr = printed.getValue("fixture/AccessRecipeManager.java")
        assertContains(accessRecipeMgr, "package com.modporter.relocated.sample.v2612;")
        assertFalse("@Mixin" in accessRecipeMgr, accessRecipeMgr)
        assertFalse("@Accessor" in accessRecipeMgr, accessRecipeMgr)

        // 4. AccessSmithingTransformRecipe detached + emptyIngredientUsed
        val accessTransform = printed.getValue("fixture/AccessSmithingTransformRecipe.java")
        assertContains(accessTransform, "package com.modporter.relocated.sample.v2612;")
        assertFalse("@Mixin" in accessTransform, accessTransform)
        assertTrue(rule.usesEmptyIngredient())

        // 5. AccessSmithingTrimRecipe detached + static body calls LegacySmithingTrimAccess.create
        val accessTrim = printed.getValue("fixture/AccessSmithingTrimRecipe.java")
        assertContains(accessTrim, "package com.modporter.relocated.sample.v2612;")
        assertFalse("@Mixin" in accessTrim, accessTrim)
        assertFalse("@Invoker" in accessTrim, accessTrim)
        assertContains(accessTrim, "com.modporter.generated.sample.v2612.recipes.LegacySmithingTrimAccess.create(a, b, c)")

        // 6. MixinIngredient retargeted to items + CallbackInfoReturnable<Stream<Holder<Item>>> (still active mixin)
        val mixinIng = printed.getValue("fixture/MixinIngredient.java")
        assertContains(mixinIng, "package fixture;")
        assertContains(mixinIng, "method = \"items\"")
        assertContains(mixinIng, "CallbackInfoReturnable<java.util.stream.Stream<net.minecraft.core.Holder<net.minecraft.world.item.Item>>>")

        // 7. AccessLootModifierManager detached
        val accessLoot = printed.getValue("fixture/AccessLootModifierManager.java")
        assertContains(accessLoot, "package com.modporter.relocated.sample.v2612;")
        assertFalse("@Mixin" in accessLoot, accessLoot)
        assertFalse("@Accessor" in accessLoot, accessLoot)

        // 8. AccessNeoForgeInternalHandler detached + static bodies delegate to LegacyNeoForgeReloadAccess
        val accessNf = printed.getValue("fixture/AccessNeoForgeInternalHandler.java")
        assertContains(accessNf, "package com.modporter.relocated.sample.v2612;")
        assertFalse("@Mixin" in accessNf, accessNf)
        assertContains(accessNf, "com.modporter.generated.sample.v2612.events.LegacyNeoForgeReloadAccess.getDataMapLoader()")
        assertContains(accessNf, "com.modporter.generated.sample.v2612.events.LegacyNeoForgeReloadAccess.getLootModifierManager()")

        // Callers (explicit imports, FQN casts, and same-package references) updated to relocated detached interfaces
        val caller = printed.getValue("caller/Caller.java")
        assertContains(caller, "import com.modporter.relocated.sample.v2612.AccessItem;")
        assertContains(caller, "import com.modporter.relocated.sample.v2612.AccessRecipeManager;")
        assertContains(caller, "import com.modporter.relocated.sample.v2612.AccessSmithingTrimRecipe;")
        assertContains(caller, "import com.modporter.relocated.sample.v2612.AccessNeoForgeInternalHandler;")
        assertContains(caller, "com.modporter.relocated.sample.v2612.AccessSmithingTransformRecipe")
        assertFalse("fixture.Access" in caller, caller)

        val samePkgCaller = printed.getValue("fixture/SamePkgCaller.java")
        assertContains(samePkgCaller, "import com.modporter.relocated.sample.v2612.AccessLootModifierManager;")

        // Mixin registrations retired in sample.mixins.json
        val retired = mixins.retired(fixture.root)["sample.mixins.json"].orEmpty()
        assertEquals(
            setOf(
                "AccessItem",
                "AccessRecipeManager",
                "AccessSmithingTransformRecipe",
                "AccessSmithingTrimRecipe",
                "AccessLootModifierManager",
                "AccessNeoForgeInternalHandler"
            ),
            retired
        )

        // Generated mixins (7 classes) & generated helpers (4 files) with ZERO reflection
        val registeredNames = mixins.registered(fixture.root).map { it.name }.toSet()
        assertEquals(
            setOf(
                "LegacyItemComponentsAccessMixin",
                "LegacyRecipeMapAccessMixin",
                "LegacyRecipeManagerAccessMixin",
                "LegacySmithingTransformAccessMixin",
                "LegacySmithingTrimAccessMixin",
                "LegacyLootModifierManagerAccessMixin",
                "LegacyNeoForgeReloadListenersMixin"
            ),
            registeredNames
        )
        val allGenerated = mixins.javaSources(fixture.root) + rule.generated()
        assertEquals(11, allGenerated.size)
        for ((path, src) in allGenerated) {
            for (banned in listOf("java.lang.reflect", "setAccessible", "getDeclaredField", "getDeclaredMethod", "Class.forName")) {
                assertFalse(banned in src, "Banned reflection token '$banned' found in $path")
            }
        }
        val genItemMixin = allGenerated.entries.first { it.key.fileName.toString() == "LegacyItemComponentsAccessMixin.java" }.value
        assertContains(genItemMixin, "implements com.modporter.relocated.sample.v2612.AccessItem")
    }

    @Test
    fun `refuses MixinIngredient getItems injection when CallbackInfoReturnable parameter is used`() {
        val bad = project(
            "negative-ingredient-cir",
            mapOf(
                "fixture/BadMixinIngredient.java" to """
                    package fixture;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.crafting.Ingredient;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(Ingredient.class)
                    public class BadMixinIngredient {
                        @Inject(method = "getItems", at = @At("HEAD"), cancellable = true)
                        public void bad(CallbackInfoReturnable<ItemStack[]> cir) {
                            cir.setReturnValue(new ItemStack[0]);
                        }
                    }
                """
            )
        )
        assertFailsWith<IllegalArgumentException> {
            Neo2612MixinTargetContracts(bad.root, bad.units.values.toList(), bad.solver, Neo2612GeneratedMixins())
        }
    }

    @Test
    fun `places loader-module detached mixin implementations in mixin loader subpackage for multi-module projects`() {
        val root = temp.resolve("multi-module-loader-subpackage")
        val apiRoot = root.resolve("api")
        for ((rel, text) in stubApi()) {
            apiRoot.resolve(rel).also { it.parent.createDirectories() }.writeText(text.trimIndent() + "\n")
        }
        val commonSrc = root.resolve("common/src/main/java")
        val neoforgeDir = root.resolve("neoforge")
        val neoforgeSrc = neoforgeDir.resolve("src/main/java")
        neoforgeDir.resolve("src/main/resources/META-INF").createDirectories()
        neoforgeDir.resolve("src/main/resources/META-INF/neoforge.mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[4,)"
            license="MIT"
            [[mods]]
            modId="sample"
            version="1.0"
            """.trimIndent() + "\n"
        )
        val accessItemPath = commonSrc.resolve("fixture/common/AccessItem.java").also { it.parent.createDirectories() }
        accessItemPath.writeText(
            """
            package fixture.common;
            import net.minecraft.core.component.DataComponentMap;
            import net.minecraft.world.item.Item;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(Item.class)
            public interface AccessItem {
                @Accessor("components")
                DataComponentMap sample${'$'}getComponents();
            }
            """.trimIndent() + "\n"
        )
        val accessLootPath = neoforgeSrc.resolve("fixture/neoforge/AccessLootModifierManager.java").also { it.parent.createDirectories() }
        accessLootPath.writeText(
            """
            package fixture.neoforge;
            import java.util.Map;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
            import net.neoforged.neoforge.common.loot.LootModifierManager;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(value = LootModifierManager.class, remap = false)
            public interface AccessLootModifierManager {
                @Accessor(value = "registeredLootModifiers", remap = false)
                Map<ResourceLocation, IGlobalLootModifier> sample${'$'}getModifiers();
            }
            """.trimIndent() + "\n"
        )
        val solver = CombinedTypeSolver(
            ReflectionTypeSolver(),
            JavaParserTypeSolver(apiRoot),
            JavaParserTypeSolver(commonSrc),
            JavaParserTypeSolver(neoforgeSrc)
        )
        val parser = JavaParser(
            ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
                .setSymbolResolver(JavaSymbolSolver(solver))
        )
        val commonUnit = parser.parse(accessItemPath).result.orElseThrow().setStorage(accessItemPath)
        val neoforgeUnit = parser.parse(accessLootPath).result.orElseThrow().setStorage(accessLootPath)
        val mixins = Neo2612GeneratedMixins()
        Neo2612MixinTargetContracts(neoforgeDir, listOf(commonUnit, neoforgeUnit), solver, mixins)

        val javaSources = mixins.javaSources(neoforgeDir)
        val itemMixinPath = neoforgeSrc.resolve("com/modporter/generated/sample/v2612/mixin/LegacyItemComponentsAccessMixin.java")
        val lootMixinPath = neoforgeSrc.resolve("com/modporter/generated/sample/v2612/mixin/loader/LegacyLootModifierManagerAccessMixin.java")
        assertTrue(itemMixinPath in javaSources, "Expected :common-detached mixin in base mixin package: ${javaSources.keys}")
        assertTrue(lootMixinPath in javaSources, "Expected :neoforge-detached mixin in mixin.loader subpackage: ${javaSources.keys}")
        assertContains(javaSources.getValue(lootMixinPath), "package com.modporter.generated.sample.v2612.mixin.loader;")

        val (_, configJson) = requireNotNull(mixins.configuration(neoforgeDir))
        assertContains(configJson, "\"LegacyItemComponentsAccessMixin\"")
        assertContains(configJson, "\"loader.LegacyLootModifierManagerAccessMixin\"")
    }

    @Test
    fun `relocates multi-module common and loader detached interfaces into detached and detached loader packages`() {
        val root = temp.resolve("multi-module-detached-relocation")
        val apiRoot = root.resolve("api")
        for ((rel, text) in stubApi()) {
            apiRoot.resolve(rel).also { it.parent.createDirectories() }.writeText(text.trimIndent() + "\n")
        }
        val commonRes = root.resolve("common/src/main/resources").also { it.createDirectories() }
        commonRes.resolve("sample.mixins.json").writeText(
            """{"required":true,"package":"fixture","mixins":["common.AccessItem"]}""" + "\n"
        )
        val commonSrc = root.resolve("common/src/main/java")
        val neoforgeDir = root.resolve("neoforge")
        val neoforgeRes = neoforgeDir.resolve("src/main/resources").also { it.createDirectories() }
        neoforgeRes.resolve("sample.neoforge.mixins.json").writeText(
            """{"required":true,"package":"fixture","mixins":["neoforge.AccessLootModifierManager"]}""" + "\n"
        )
        neoforgeRes.resolve("META-INF").createDirectories()
        neoforgeRes.resolve("META-INF/neoforge.mods.toml").writeText(
            "modLoader=\"javafml\"\nloaderVersion=\"[4,)\"\nlicense=\"MIT\"\n[[mods]]\nmodId=\"sample\"\nversion=\"1.0\"\n"
        )
        val neoforgeSrc = neoforgeDir.resolve("src/main/java")
        val accessItemPath = commonSrc.resolve("fixture/common/AccessItem.java").also { it.parent.createDirectories() }
        accessItemPath.writeText(
            """
            package fixture.common;
            import net.minecraft.core.component.DataComponentMap;
            import net.minecraft.world.item.Item;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(Item.class)
            public interface AccessItem {
                @Accessor("components")
                DataComponentMap sample${'$'}getComponents();
            }
            """.trimIndent() + "\n"
        )
        val accessLootPath = neoforgeSrc.resolve("fixture/neoforge/AccessLootModifierManager.java").also { it.parent.createDirectories() }
        accessLootPath.writeText(
            """
            package fixture.neoforge;
            import java.util.Map;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
            import net.neoforged.neoforge.common.loot.LootModifierManager;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(value = LootModifierManager.class, remap = false)
            public interface AccessLootModifierManager {
                @Accessor(value = "registeredLootModifiers", remap = false)
                Map<ResourceLocation, IGlobalLootModifier> sample${'$'}getModifiers();
            }
            """.trimIndent() + "\n"
        )
        val solver = CombinedTypeSolver(
            ReflectionTypeSolver(),
            JavaParserTypeSolver(apiRoot),
            JavaParserTypeSolver(commonSrc),
            JavaParserTypeSolver(neoforgeSrc)
        )
        val parser = JavaParser(
            ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
                .setSymbolResolver(JavaSymbolSolver(solver))
        )
        val commonUnit = parser.parse(accessItemPath).result.orElseThrow().setStorage(accessItemPath)
        val neoforgeUnit = parser.parse(accessLootPath).result.orElseThrow().setStorage(accessLootPath)
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612MixinTargetContracts(neoforgeDir, listOf(commonUnit, neoforgeUnit), solver, mixins)
        listOf(commonUnit, neoforgeUnit).forEach { u -> rule.plan(u).forEach { it() } }
        listOf(commonUnit, neoforgeUnit).forEach { u -> rule.detached.applyLate(u) }

        assertEquals(
            commonSrc.resolve("com/modporter/relocated/sample/v2612/common/AccessItem.java").normalize(),
            rule.detached.relocatedPath(commonUnit, commonSrc)
        )
        assertEquals(
            neoforgeSrc.resolve("com/modporter/relocated/sample/v2612/loader/neoforge/AccessLootModifierManager.java").normalize(),
            rule.detached.relocatedPath(neoforgeUnit, neoforgeSrc)
        )
        val genSources = mixins.javaSources(neoforgeDir)
        assertContains(
            genSources.getValue(neoforgeSrc.resolve("com/modporter/generated/sample/v2612/mixin/LegacyItemComponentsAccessMixin.java")),
            "implements com.modporter.relocated.sample.v2612.common.AccessItem"
        )
        assertContains(
            genSources.getValue(neoforgeSrc.resolve("com/modporter/generated/sample/v2612/mixin/loader/LegacyLootModifierManagerAccessMixin.java")),
            "com.modporter.relocated.sample.v2612.loader.neoforge.AccessLootModifierManager"
        )
    }

    @Test
    fun `relocates detached tag and reloadable server resources interfaces in Neo2612LegacyDataAndTagContracts`() {
        val root = temp.resolve("tag-detached-relocation")
        val apiRoot = root.resolve("api")
        val srcRoot = root.resolve("src/main/java")
        root.resolve("src/main/resources/META-INF").createDirectories()
        root.resolve("src/main/resources/META-INF/neoforge.mods.toml").writeText(
            "modLoader=\"javafml\"\nloaderVersion=\"[4,)\"\nlicense=\"MIT\"\n[[mods]]\nmodId=\"sample\"\nversion=\"1.0\"\n"
        )
        root.resolve("src/main/resources/sample.mixins.json").writeText(
            """{"required":true,"package":"fixture.mixin","mixins":["AccessReloadableServerResources","AccessTagNetworkSerialization"]}""" + "\n"
        )
        val extraApi = stubApi() + mapOf(
            "net/minecraft/server/ReloadableServerResources.java" to "package net.minecraft.server; public class ReloadableServerResources {}",
            "net/minecraft/tags/TagManager.java" to "package net.minecraft.tags; public class TagManager {}",
            "net/minecraft/tags/TagNetworkSerialization.java" to "package net.minecraft.tags; public class TagNetworkSerialization { public static class NetworkPayload {} }",
            "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> {}",
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}"
        )
        for ((rel, text) in extraApi) {
            apiRoot.resolve(rel).also { it.parent.createDirectories() }.writeText(text.trimIndent() + "\n")
        }
        val sources = mapOf(
            "fixture/mixin/AccessReloadableServerResources.java" to """
                package fixture.mixin;
                import net.minecraft.server.ReloadableServerResources;
                import net.minecraft.tags.TagManager;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.gen.Accessor;
                @Mixin(ReloadableServerResources.class)
                public interface AccessReloadableServerResources {
                    @Accessor("tagManager")
                    TagManager sample${'$'}getTagManager();
                }
            """,
            "fixture/mixin/AccessTagNetworkSerialization.java" to """
                package fixture.mixin;
                import net.minecraft.core.Registry;
                import net.minecraft.resources.ResourceKey;
                import net.minecraft.tags.TagNetworkSerialization;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.gen.Invoker;
                @Mixin(TagNetworkSerialization.class)
                public interface AccessTagNetworkSerialization {
                    @Invoker("deserializeTagsFromNetwork")
                    static <T> void sample${'$'}deserialize(ResourceKey<? extends Registry<T>> k, Registry<T> r, TagNetworkSerialization.NetworkPayload p, TagNetworkSerialization.TagOutput<T> out) {
                        throw new AssertionError();
                    }
                }
            """,
            "fixture/caller/TagCaller.java" to """
                package fixture.caller;
                import fixture.mixin.AccessReloadableServerResources;
                import fixture.mixin.AccessTagNetworkSerialization;
                public class TagCaller {
                    public AccessReloadableServerResources hold(Object r) {
                        AccessTagNetworkSerialization.sample${'$'}deserialize(null, null, null, null);
                        return (AccessReloadableServerResources) r;
                    }
                }
            """
        )
        for ((rel, text) in sources) {
            srcRoot.resolve(rel).also { it.parent.createDirectories() }.writeText(text.trimIndent() + "\n")
        }
        val solver = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(apiRoot), JavaParserTypeSolver(srcRoot))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver)))
        val units = sources.keys.map { rel ->
            val p = srcRoot.resolve(rel)
            parser.parse(p).result.orElseThrow().setStorage(p)
        }
        val mixins = Neo2612GeneratedMixins()
        val detached = com.modporter.rules.neoforge1211to2612.Neo2612DetachedMixinInterfaces(root, units, mixins)
        val tagContracts = Neo2612LegacyDataAndTagContracts(root, units, solver, mixins, detached)
        units.forEach { u -> tagContracts.planEarly(u).forEach { it() } }
        units.forEach { u -> tagContracts.planLate(u).forEach { it() } }
        units.forEach { u -> detached.applyLate(u) }

        val targetParser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val printed = units.map { u -> Neo2612PrintedSource.printVerified(u, targetParser, true) { u.toString() }.source }
        assertContains(printed[0], "package com.modporter.relocated.sample.v2612;")
        assertFalse("@Mixin" in printed[0], printed[0])
        assertContains(printed[1], "package com.modporter.relocated.sample.v2612;")
        assertFalse("@Mixin" in printed[1], printed[1])
        assertContains(printed[2], "import com.modporter.relocated.sample.v2612.AccessReloadableServerResources;")
        assertContains(printed[2], "import com.modporter.relocated.sample.v2612.AccessTagNetworkSerialization;")
        val tagsMixin = mixins.javaSources(root).entries.first { it.key.fileName.toString() == "LegacyReloadableServerResourcesTagsMixin.java" }.value
        assertContains(tagsMixin, "com.modporter.relocated.sample.v2612.AccessReloadableServerResources")
        assertEquals(setOf("AccessReloadableServerResources", "AccessTagNetworkSerialization"), mixins.retired(root)["sample.mixins.json"])
    }

    private fun stubApi(): Map<String, String> = mapOf(
        "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; boolean remap() default true; }",
        "org/spongepowered/asm/mixin/Mutable.java" to "package org.spongepowered.asm.mixin; public @interface Mutable {}",
        "org/spongepowered/asm/mixin/gen/Accessor.java" to "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value() default \"\"; boolean remap() default true; }",
        "org/spongepowered/asm/mixin/gen/Invoker.java" to "package org.spongepowered.asm.mixin.gen; public @interface Invoker { String value() default \"\"; boolean remap() default true; }",
        "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
        "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At[] at(); boolean cancellable() default false; }",
        "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfoReturnable<R> { public void setReturnValue(R v) {} }",
        "com/google/common/collect/Multimap.java" to "package com.google.common.collect; public interface Multimap<K, V> {}",
        "net/minecraft/core/component/DataComponentMap.java" to "package net.minecraft.core.component; public interface DataComponentMap {}",
        "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
        "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; public class DamageSource {}",
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
        "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient {}",
        "net/minecraft/world/item/crafting/Recipe.java" to "package net.minecraft.world.item.crafting; public interface Recipe<T> {}",
        "net/minecraft/world/item/crafting/RecipeHolder.java" to "package net.minecraft.world.item.crafting; public class RecipeHolder<T> {}",
        "net/minecraft/world/item/crafting/RecipeManager.java" to "package net.minecraft.world.item.crafting; public class RecipeManager {}",
        "net/minecraft/world/item/crafting/RecipeType.java" to "package net.minecraft.world.item.crafting; public interface RecipeType<T> {}",
        "net/minecraft/world/item/crafting/SmithingTransformRecipe.java" to "package net.minecraft.world.item.crafting; public class SmithingTransformRecipe {}",
        "net/minecraft/world/item/crafting/SmithingTrimRecipe.java" to "package net.minecraft.world.item.crafting; public class SmithingTrimRecipe {}",
        "net/minecraft/world/level/Explosion.java" to "package net.minecraft.world.level; public class Explosion {}",
        "net/neoforged/neoforge/common/NeoForgeInternalHandler.java" to "package net.neoforged.neoforge.common; public class NeoForgeInternalHandler {}",
        "net/neoforged/neoforge/common/loot/IGlobalLootModifier.java" to "package net.neoforged.neoforge.common.loot; public interface IGlobalLootModifier {}",
        "net/neoforged/neoforge/common/loot/LootModifierManager.java" to "package net.neoforged.neoforge.common.loot; public class LootModifierManager {}",
        "net/neoforged/neoforge/registries/DataMapLoader.java" to "package net.neoforged.neoforge.registries; public class DataMapLoader {}"
    )
}
