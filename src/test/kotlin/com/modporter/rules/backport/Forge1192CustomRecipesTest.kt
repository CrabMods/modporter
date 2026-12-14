package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192CustomRecipesTest {
    @TempDir lateinit var root: Path

    private val reviewed = """
        package test;
        import net.minecraft.core.RegistryAccess;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.inventory.CraftingContainer;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.crafting.CraftingBookCategory;
        import net.minecraft.world.item.crafting.CustomRecipe;
        import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;

        class WandRecipe extends CustomRecipe {
            static final SimpleCraftingRecipeSerializer<WandRecipe> SERIALIZER = new SimpleCraftingRecipeSerializer<>(WandRecipe::new);
            WandRecipe(ResourceLocation id, CraftingBookCategory category) {
                super(id, category);
            }
            @Override public ItemStack assemble(CraftingContainer inv, RegistryAccess access) {
                return inv.getItem(0).copy();
            }
        }
    """.trimIndent()

    private val catalog = """
        package shelf;
        import net.minecraft.world.item.crafting.RecipeSerializer;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.RegistryObject;
        import net.minecraftforge.registries.ForgeRegistries;
        import test.Ash;
        import test.Ivy;
        public final class Catalog {
            public static final DeferredRegister<RecipeSerializer<?>> LIST =
                DeferredRegister.create(ForgeRegistries.RECIPE_SERIALIZERS, "garden");
            public static final RegistryObject<RecipeSerializer<Ash>> FIRST =
                LIST.register("ash", () -> Ash.SERIALIZER);
            public static final RegistryObject<RecipeSerializer<Ivy>> NEXT =
                LIST.register("vine", () -> Ivy.MAKER);
        }
    """.trimIndent()

    private fun entry(name: String, codec: String) = reviewed
        .replace("package test;", "package test;\nimport net.minecraft.world.item.crafting.RecipeSerializer;")
        .replace("class WandRecipe", "public final class WandRecipe")
        .replace("static final", "public static final")
        .replace("WandRecipe(ResourceLocation", "public WandRecipe(ResourceLocation")
        .replace("WandRecipe", name).replace("SERIALIZER", codec)
        .dropLast(1) + "    @Override public RecipeSerializer<?> getSerializer() { return $codec; }\n}"

    private fun bind(table: String, next: String, extra: String = ""): Map<Path, String> {
        val java = root.resolve("src/main/java")
        val graph = linkedMapOf(
            java.resolve("test/Ash.java") to entry("Ash", "SERIALIZER"),
            java.resolve("test/Ivy.java") to next,
            java.resolve("shelf/Catalog.java") to table,
            java.resolve("other/Peer.java") to "package other; $extra"
        )
        graph.forEach { (p, text) -> p.parent.createDirectories(); p.writeText(text) }
        return graph
    }

    @Test fun deferredLocalSuppliersPreserveDirectGettersAndTableBytes() {
        val graph = bind(catalog, entry("Ivy", "MAKER"), "class Peer { /* Catalog */ }")
        val plan = Forge1192CustomRecipes.analyze(root)
        assertTrue(plan.errors.isEmpty(), plan.toString())
        assertEquals(6, plan.changes.size)
        assertEquals(graph, graph.mapValues { it.key.readText() })
        assertEquals(plan, Forge1192CustomRecipes.apply(root))
        for ((file, before) in graph) {
            val after = file.readText()
            if (file.parent.fileName.toString() != "test") assertEquals(before, after)
            else {
                assertEquals(before.substringAfter("getSerializer()"), after.substringAfter("getSerializer()"))
                assertContains(after, "SimpleRecipeSerializer<")
                assertFalse("CraftingBookCategory" in after || "RegistryAccess" in after)
            }
        }
        assertTrue(Forge1192CustomRecipes.analyze(root).changes.isEmpty())
    }

    private val bootstrap = """
        import net.minecraftforge.fml.common.Mod;
        import shelf.Catalog;
        @Mod("garden") public final class Peer {
            public Peer() { Catalog.LIST.register(Mod.EventBusSubscriber.Bus.MOD.bus().get()); }
        }
    """.trimIndent()

    @Test fun directModBusRegistrationIsPreservedWithoutChangingTheTableOrEntry() {
        val graph = bind(catalog, entry("Ivy", "MAKER"), bootstrap)
        val plan = Forge1192CustomRecipes.analyze(root)
        assertTrue(plan.errors.isEmpty(), plan.toString())
        assertEquals(6, plan.changes.size)
        assertEquals(graph, graph.mapValues { it.key.readText() })
        assertEquals(plan, Forge1192CustomRecipes.apply(root))
        for ((file, before) in graph) {
            val after = file.readText()
            if (file.parent.fileName.toString() != "test") assertEquals(before, after)
            else {
                assertEquals(before.substringAfter("getSerializer()"), after.substringAfter("getSerializer()"))
                assertContains(after, "SimpleRecipeSerializer<")
            }
        }
        assertTrue(Forge1192CustomRecipes.analyze(root).changes.isEmpty())
    }

    @Test fun differentBusLifetimeAnnotationOrRegistrationOwnerRefusesTheWholeGroup() {
        val ivy = entry("Ivy", "MAKER")
        val line = "Catalog.LIST.register(Mod.EventBusSubscriber.Bus.MOD.bus().get());"
        for (bad in listOf(
            bootstrap.replace("Bus.MOD", "Bus.FORGE"),
            bootstrap.replace("Bus.MOD.bus().get()", "Bus.MOD.bus()"),
            bootstrap.replace(".get()", ".get(0)"),
            bootstrap.replace(".bus()", ".<Object>bus()"),
            bootstrap.replace("garden", "garden_extra"),
            bootstrap.replace("shelf.Catalog", "other.Catalog"),
            bootstrap.replace("shelf.Catalog", "shelf.*"),
            bootstrap.replace("net.minecraftforge.fml.common.Mod", "other.Mod"),
            bootstrap.replace("Catalog.LIST", "Catalog.OTHER"),
            bootstrap.replace("Catalog.LIST", "alias.Catalog.LIST"),
            bootstrap.replace("class Peer", "class Peer<Mod>"),
            bootstrap.replace("class Peer", "class Peer extends Parent"),
            bootstrap.replace("public Peer()", "public Peer(int key)"),
            bootstrap.replace("public Peer()", "public Peer() {} public void later()"),
            bootstrap.replace("public Peer()", "static class Mod {} public Peer()"),
            bootstrap.replace(line, "$line $line"),
            bootstrap.replace(line, "if (true) $line"),
            bootstrap.replace(line, "Object alias = Catalog.LIST; $line"),
            bootstrap.replace("public Peer()", "private Peer()"),
            bootstrap + " class Extra {}"
        )) rejectGroup(bind(catalog, ivy, bad))
        rejectGroup(bind(catalog, ivy.replace("return inv", "new other.Peer(); return inv"), bootstrap))
        val graph = bind(catalog, ivy, bootstrap)
        val extra = root.resolve("src/main/java/other/Second.java")
        val second = graph.getValue(extra.resolveSibling("Peer.java")).replace("Peer", "Second")
        extra.writeText(second)
        rejectGroup(graph + (extra to second))
    }

    private fun rejectGroup(graph: Map<Path, String>) {
        val plan = Forge1192CustomRecipes.analyze(root)
        assertTrue(plan.errors.isNotEmpty() && plan.changes.isEmpty(), plan.toString())
        assertEquals(plan, Forge1192CustomRecipes.apply(root))
        assertEquals(graph, graph.mapValues { it.key.readText() })
    }

    @Test fun crossedGettersUnboundPeersAliasesAndLaterFailedCallbacksStayAtomic() {
        val ivy = entry("Ivy", "MAKER")
        for (bad in listOf(
            ivy.replace("return MAKER;", "return Ash.SERIALIZER;"),
            ivy.replace("return MAKER;", "return shelf.Catalog.NEXT.get();"),
            ivy.replace("return MAKER;", "return shelf.Catalog.FIRST.get();"),
            ivy.replace("package test;", "package elsewhere;"),
            ivy.replace("package test;", "package test; import shelf.*;"),
            ivy.replace("import net.minecraft.world.item.crafting.CustomRecipe;", ""),
            ivy.replace("return inv", "access.toString(); return inv"),
            ivy.replace("return inv", "Object copy = MAKER; return inv"),
            ivy.replace("return inv", "shelf.Catalog.NEXT.get(); return inv"),
            ivy.replace("return inv", "Object alias = this; return inv"),
            ivy.replace(" class Ivy", " class Ivy<SimpleRecipeSerializer>"),
            ivy.replace("return inv", "super.isSpecial(); return inv"),
            ivy.replace("package test;", "package test; import shelf.Catalog;")
                .replace("return MAKER;", "return Catalog.NEXT.get();")
        )) rejectGroup(bind(catalog, bad))
    }

    @Test fun deferredGroupNeedsUniqueKeysExactOwnersAndClosedConsumers() {
        val ivy = entry("Ivy", "MAKER")
        for (bad in listOf(
            catalog.replace("Ivy.MAKER", "Ivy.SERIALIZER"),
            catalog.replace("Ivy.MAKER", "Ash.SERIALIZER"),
            catalog.replace("() -> Ivy.MAKER", "Ivy::factory"),
            catalog.replace("\"vine\"", "\"ash\""),
            catalog.replace("RecipeSerializer<Ivy>", "RecipeSerializer<?>"),
            catalog.replace("LIST.register(\"vine\"", "Registry.LIST.register(\"vine\""),
            catalog.replace("class Catalog", "class Catalog extends Parent"),
            catalog.replace("ForgeRegistries.RECIPE_SERIALIZERS", "ForgeRegistries.RECIPE_TYPES"),
            catalog.replace("import test.Ivy;", "import other.Ivy;"),
            catalog.replace("import test.Ivy;", "import test.*;"),
            catalog.replace("\"garden\"", "Names.MOD_ID"),
            catalog.replace(" NEXT =", " Ash =")
        )) rejectGroup(bind(bad, ivy))
        for (peer in listOf(
            "class Peer { Object alias = test.Ash.SERIALIZER; }",
            "class Peer { Object copy = shelf.Catalog.LIST; }",
            "class Peer { SpecialRecipeBuilder writer; }",
            "class Peer { Object alias = test.\\u0049vy.MAKER; }"
        )) rejectGroup(bind(catalog, ivy, peer))
    }

    @Test fun `adapts target callback but keeps implementation and constructor reference`() {
        val java = root.resolve("src/main/java/test").createDirectories().resolve("WandRecipe.java")
        java.writeText(reviewed)
        val dry = Forge1192CustomRecipes.analyze(root)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(3, dry.changes.size)
        assertEquals(reviewed, java.readText())
        assertEquals(dry, Forge1192CustomRecipes.apply(root))
        val result = java.readText()
        for (token in listOf("super(id);", "assemble(CraftingContainer inv)", "inv.getItem(0).copy()",
            "SimpleRecipeSerializer<WandRecipe>", "new SimpleRecipeSerializer<>(WandRecipe::new)")) assertContains(result, token)
        for (token in listOf("RegistryAccess", "CraftingBookCategory", "SimpleCraftingRecipeSerializer")) assertFalse(result.contains(token))
        val next = Forge1192CustomRecipes.analyze(root)
        assertTrue(next.errors.isEmpty() && next.changes.isEmpty(), next.toString())
    }

    @Test fun `rejects serializer type capture before touching any recipe signature`() {
        val file = root.resolve("src/main/java/test").createDirectories().resolve("WandRecipe.java")
        val header = "class WandRecipe extends CustomRecipe {"
        for (declaration in listOf(
            "$header private interface SimpleRecipeSerializer<X> {}",
            "$header static final class SimpleCraftingRecipeSerializer<X> {}",
            "$header enum SimpleRecipeSerializer { VALUE }",
            "class WandRecipe<SimpleRecipeSerializer> extends CustomRecipe {",
            "class WandRecipe extends CustomRecipe implements AdditionalTypes {"
        )) {
            val source = reviewed.replace(header, declaration)
            file.writeText(source)
            val preview = Forge1192CustomRecipes.analyze(root)
            assertTrue(preview.errors.single().contains("serializer type conflict"), preview.toString())
            assertTrue(preview.changes.isEmpty())
            assertEquals(source, file.readText())
            assertEquals(preview, Forge1192CustomRecipes.apply(root))
            assertEquals(source, file.readText())
        }
        // A value name alone cannot capture a type in a field or constructor.
        val control = reviewed.replace(header, "$header static final int SimpleRecipeSerializer = 7;")
        file.writeText(control)
        val applied = Forge1192CustomRecipes.apply(root)
        assertTrue(applied.errors.isEmpty() && applied.changes.size == 3, applied.toString())
        assertContains(file.readText(), "static final int SimpleRecipeSerializer = 7;")
        assertContains(file.readText(), "new SimpleRecipeSerializer<>(WandRecipe::new)")
    }

    @Test fun refusesMethodReferencesOnRemovedParameters() {
        val java = root.resolve("src/main/java/test").createDirectories().resolve("WandRecipe.java")
        val forward = "super(id, category);"
        val result = "return inv.getItem(0).copy();"
        val marker = "java.util.function.IntSupplier marker = "
        for (variant in listOf(
            reviewed.replace(forward, "$forward ${marker}category::hashCode;"),
            reviewed.replace(result, "${marker}access::hashCode; $result")
        )) {
            java.writeText(variant)
            val preview = Forge1192CustomRecipes.analyze(root)
            assertTrue(preview.changes.isEmpty(), preview.toString())
            assertContains(preview.errors.single(), "method reference")
            assertEquals(variant, java.readText())
            assertEquals(preview, Forge1192CustomRecipes.apply(root))
            assertEquals(variant, java.readText())
        }
    }

    @Test fun preservesReferencesOnRetainedParameters() {
        val java = root.resolve("src/main/java/test").createDirectories().resolve("WandRecipe.java")
        val forward = "super(id, category);"
        val result = "return inv.getItem(0).copy();"
        val first = "java.util.function.IntSupplier first = id::hashCode;"
        val second = "java.util.function.IntSupplier second = inv::hashCode;"
        val text = "String label = \"access::hashCode\";"
        val source = reviewed.replace(forward, "$forward $first").replace(result, "$second $text $result")
        java.writeText(source)
        val preview = Forge1192CustomRecipes.analyze(root)
        assertTrue(preview.errors.isEmpty(), preview.toString())
        assertEquals(3, preview.changes.size)
        assertEquals(source, java.readText())
        assertEquals(preview, Forge1192CustomRecipes.apply(root))
        assertContains(java.readText(), first)
        assertContains(java.readText(), second)
        assertContains(java.readText(), text)
    }

    @Test fun `does not drop used category or registry access or unidentified constructor`() {
        val dir = root.resolve("src/main/java/test").createDirectories()
        val good = dir.resolve("A.java")
        val bad = dir.resolve("Z.java")
        good.writeText(reviewed)
        for (variant in listOf(reviewed.replace("super(id, category);", "super(id, category); audit(category);"),
            reviewed.replace("return inv", "audit(access); return inv"),
            reviewed.replace("WandRecipe::new", "OtherRecipe::new"))) {
            bad.writeText(variant)
            val result = Forge1192CustomRecipes.apply(root)
            assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
            assertEquals(reviewed, good.readText())
            assertEquals(variant, bad.readText())
        }
    }

    @Test fun `holds additional local constructor calls and method references across sources`() {
        val dir = root.resolve("src/main/java/test").createDirectories()
        val backing = dir.resolve("WandRecipe.java")
        val caller = dir.resolve("Another.java")
        for (body in listOf(
            "return new WandRecipe(id, category);",
            "return new test.WandRecipe(id, category) {};",
            "return ((java.util.function.BiFunction<ResourceLocation, CraftingBookCategory, WandRecipe>) WandRecipe::new).apply(id, category);",
            "return new test.WandRe" + '\\' + "u0063ipe(id, category);"
        )) {
            backing.writeText(reviewed)
            val text = """
                package test;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.world.item.crafting.CraftingBookCategory;
                class Another {
                    Object make(ResourceLocation id, CraftingBookCategory category) { $body }
                }
            """.trimIndent()
            caller.writeText(text)
            val preview = Forge1192CustomRecipes.analyze(root)
            assertTrue(preview.changes.isEmpty() && preview.errors.isNotEmpty(), preview.toString())
            assertContains(preview.errors.single(), "additional source recipe constructor use")
            assertEquals(preview, Forge1192CustomRecipes.apply(root))
            assertEquals(reviewed, backing.readText())
            assertEquals(text, caller.readText())
        }
        caller.writeText("package test; class Another {}")
        assertEquals(3, Forge1192CustomRecipes.apply(root).changes.size)
    }

    private fun externalFixture(): Pair<Path, Path> {
        val recipe = root.resolve("src/main/java/example/craft").createDirectories().resolve("WandRecipe.java")
        val owner = root.resolve("src/main/java/example/setup").createDirectories().resolve("Serializers.java")
        val recipeText = """
            package example.craft;
            import example.setup.Serializers;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.inventory.CraftingContainer;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.CraftingBookCategory;
            import net.minecraft.world.item.crafting.CustomRecipe;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class WandRecipe extends CustomRecipe {
                public WandRecipe(ResourceLocation id, CraftingBookCategory category) { super(id, category); }
                public ItemStack assemble(CraftingContainer inv, RegistryAccess access) { return inv.getItem(0).copy(); }
                @Override public RecipeSerializer<?> getSerializer() { return Serializers.WAND.get(); }
            }
        """.trimIndent()
        val ownerText = """
            package example.setup;
            import example.craft.WandRecipe;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            public class Serializers {
                public static final DeferredRegister<RecipeSerializer<?>> RECIPES = DeferredRegister.create(ForgeRegistries.RECIPE_SERIALIZERS, "example");
                public static final RegistryObject<RecipeSerializer<WandRecipe>> WAND = RECIPES.register("wand", () -> new SimpleCraftingRecipeSerializer<>(WandRecipe::new));
            }
        """.trimIndent()
        recipe.writeText(recipeText)
        owner.writeText(ownerText)
        return recipe to owner
    }

    private val usage = """
        package example.usage;
        import example.craft.WandRecipe;
        import net.minecraft.core.RegistryAccess;
        import net.minecraft.world.inventory.CraftingContainer;
        import net.minecraft.world.item.ItemStack;

        final class Caller {
            ItemStack assemble(CraftingContainer inv, RegistryAccess access) { return inv.getItem(0).copy(); }
            void other(WandRecipe peer) {}
            ItemStack sample(WandRecipe bound, Caller peer, CraftingContainer inv, RegistryAccess access) {
                return peer.assemble(inv, access);
            }
        }
    """.trimIndent()

    private val referenceUsage = usage.replace(
        "ItemStack sample(WandRecipe bound, Caller peer, CraftingContainer inv, RegistryAccess access)",
        "java.util.function.BiFunction<CraftingContainer, RegistryAccess, ItemStack> sample(WandRecipe bound, Caller peer)"
    ).replace("return peer.assemble(inv, access);", "return peer::assemble;")

    private val localUsage = """
        package example.usage;
        import example.craft.WandRecipe;
        import net.minecraft.core.RegistryAccess;
        import net.minecraft.world.inventory.CraftingContainer;
        import net.minecraft.world.item.ItemStack;

        public final class Caller {
            public ItemStack assemble(CraftingContainer inv, RegistryAccess access) {
                return inv.getItem(0).copy();
            }

            public ItemStack sample(WandRecipe input, Caller other, CraftingContainer inv, RegistryAccess access) {
                final WandRecipe copy = input;
                final Caller peer = other;
                return peer.assemble(inv, access);
            }

            public java.util.function.BiFunction<CraftingContainer, RegistryAccess, ItemStack> reference(WandRecipe input, Caller other) {
                final WandRecipe copy = input;
                final Caller peer = other;
                return peer::assemble;
            }
        }
    """.trimIndent()

    private fun assertCallerHeld(recipe: Path, owner: Path, caller: Path, source: String, line: Int) {
        val recipeText = recipe.readText()
        val ownerText = owner.readText()
        caller.writeText(source)
        val preview = Forge1192CustomRecipes.analyze(root)
        assertTrue(preview.changes.isEmpty(), preview.toString())
        assertContains(preview.errors.single(), "unproved assemble receiver at $caller:$line")
        assertEquals(preview, Forge1192CustomRecipes.apply(root))
        assertEquals(recipeText, recipe.readText())
        assertEquals(ownerText, owner.readText())
        assertEquals(source, caller.readText())
    }

    @Test fun holdsTypedLocalCallsAndReferencesWithoutEditingTheCaller() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        val direct = localUsage.replace("peer.assemble", "copy.assemble")
        val reference = localUsage.replace("peer::assemble", "copy::assemble")
        for (source in listOf(
            direct, direct.replace("copy.assemble", "(copy).assemble"),
            direct.replace("WandRecipe copy", "var copy"),
            direct.replace("peer::assemble", "copy::assemble")
        )) assertCallerHeld(recipe, owner, caller, source, 15)
        assertCallerHeld(recipe, owner, caller, reference, 21)
        assertCallerHeld(recipe, owner, caller, reference.replace("copy::assemble", "(copy)::assemble"), 21)
    }

    @Test fun independentLocalsDoNotShareBindingsWithOtherMethods() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        val source = localUsage.removeSuffix("}") + """
            void unrelated(WandRecipe peer) {}
        }
        """.trimIndent()
        caller.writeText(source)
        val preview = Forge1192CustomRecipes.analyze(root)
        assertTrue(preview.errors.isEmpty(), preview.toString())
        assertEquals(3, preview.changes.size)
        assertEquals(preview, Forge1192CustomRecipes.apply(root))
        assertContains(recipe.readText(), "assemble(CraftingContainer inv)")
        assertContains(owner.readText(), "new SimpleRecipeSerializer<>(WandRecipe::new)")
        assertEquals(source, caller.readText())
    }

    private val branchUsage = """
        package example.usage;
        import example.craft.WandRecipe;
        import net.minecraft.core.RegistryAccess;
        import net.minecraft.world.inventory.CraftingContainer;
        import net.minecraft.world.item.ItemStack;

        public final class Caller {
            public ItemStack assemble(CraftingContainer inv, RegistryAccess access) {
                return inv.getItem(0).copy();
            }

            public ItemStack sample(WandRecipe input, Caller other, CraftingContainer inv, RegistryAccess access) {
                final WandRecipe copy = input;
                final Caller peer = other;
                if (inv != null) {
                    return peer.assemble(inv, access);
                }
                return null;
            }

            public java.util.function.BiFunction<CraftingContainer, RegistryAccess, ItemStack> reference(WandRecipe input, Caller other) {
                if (other == null) {
                    return null;
                } else {
                    final WandRecipe copy = input;
                    final Caller peer = other;
                    return peer::assemble;
                }
            }
        }
    """.trimIndent()

    @Test fun independentReceiverBeforeThenAndInsideElseRetainsTheCaller() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        caller.writeText(branchUsage)
        val preview = Forge1192CustomRecipes.analyze(root)
        assertTrue(preview.errors.isEmpty(), preview.toString())
        assertEquals(3, preview.changes.size)
        assertEquals(preview, Forge1192CustomRecipes.apply(root))
        assertContains(recipe.readText(), "assemble(CraftingContainer inv)")
        assertContains(owner.readText(), "new SimpleRecipeSerializer<>(WandRecipe::new)")
        assertEquals(branchUsage, caller.readText())
    }

    @Test fun recipeCallInThenCannotBorrowAnIndependentReceiver() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        val direct = branchUsage.replace("peer.assemble", "copy.assemble")
            .replace("return peer::assemble;", "return null;")
        assertCallerHeld(recipe, owner, caller, direct, 16)
    }

    @Test fun boundReferenceInElseCannotBorrowTheSiblingReceiver() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        val reference = branchUsage.replace("return peer.assemble(inv, access);", "return null;")
        assertCallerHeld(recipe, owner, caller, reference.replace("peer::assemble", "copy::assemble"), 27)
        val sibling = reference.replace("if (other == null) {", "if (other == null) { final Caller slot = this;")
            .replace("final WandRecipe copy = input;", "final WandRecipe slot = input;")
            .replace("peer::assemble", "slot::assemble")
        assertCallerHeld(recipe, owner, caller, sibling, 27)
    }

    @Test fun bracedLoopAndCapturedLambdaRemainOutsideTheLexicalProof() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        val loop = branchUsage.replace("if (inv != null)", "while (inv != null)")
        val capture = branchUsage.replace("return peer.assemble(inv, access);",
            "java.util.function.Supplier<ItemStack> later = () -> { return peer.assemble(inv, access); }; return later.get();")
        assertCallerHeld(recipe, owner, caller, loop, 16)
        assertCallerHeld(recipe, owner, caller, capture, 16)
    }

    @Test fun scansGetterConsumersEvenWhenTheCallingFileOmitsTheRecipeName() {
        val (recipe, owner) = externalFixture()
        val dir = root.resolve("src/main/java/example/usage").createDirectories()
        val caller = dir.resolve("Caller.java")
        val bridge = dir.resolve("Bridge.java")
        val bridgeText = """
            package example.usage;
            import example.craft.WandRecipe;
            final class Bridge {
                private final WandRecipe value;
                Bridge(WandRecipe value) { this.value = value; }
                WandRecipe current() { return value; }
            }
        """.trimIndent()
        bridge.writeText(bridgeText)
        val direct = """
            package example.usage;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.world.inventory.CraftingContainer;
            import net.minecraft.world.item.ItemStack;
            final class Caller {
                ItemStack sample(Bridge bridge, CraftingContainer inv, RegistryAccess access) {
                    return bridge.current().assemble(inv, access);
                }
            }
        """.trimIndent()
        val reference = direct.replace(
            "ItemStack sample(Bridge bridge, CraftingContainer inv, RegistryAccess access)",
            "java.util.function.BiFunction<CraftingContainer, RegistryAccess, ItemStack> sample(Bridge bridge)"
        ).replace(".assemble(inv, access)", "::assemble")
        for (source in listOf(direct, reference)) {
            assertFalse("WandRecipe" in source)
            assertCallerHeld(recipe, owner, caller, source, 7)
            assertEquals(bridgeText, bridge.readText())
        }
    }

    @Test fun aValueCanShadowAnOtherwiseIndependentStaticOwner() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        val source = """
            package example.usage;
            import example.craft.WandRecipe;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.world.inventory.CraftingContainer;
            import net.minecraft.world.item.ItemStack;
            final class Caller {
                static ItemStack assemble(CraftingContainer inv, RegistryAccess access) { return inv.getItem(0).copy(); }
            }
            final class Holder {
                private final WandRecipe Caller;
                Holder(WandRecipe value) { Caller = value; }
                java.util.function.BiFunction<CraftingContainer, RegistryAccess, ItemStack> sample() {
                    return Caller::assemble;
                }
            }
        """.trimIndent()
        assertCallerHeld(recipe, owner, caller, source, 13)
    }

    @Test fun unknownDispatchIsHeldWithoutAttributingItToTheRecipe() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        for (source in listOf(
            localUsage.replace("final Caller peer", "final var peer"),
            localUsage.replace("return peer.assemble", "return (other == null ? this : peer).assemble")
        )) assertCallerHeld(recipe, owner, caller, source, 15)
    }

    private val fieldUsage = """
        package example.usage;
        import example.craft.WandRecipe;
        import net.minecraft.core.RegistryAccess;
        import net.minecraft.world.inventory.CraftingContainer;
        import net.minecraft.world.item.ItemStack;

        public final class Caller {
            private final WandRecipe bound;
            private final Caller peer = this;

            public Caller(WandRecipe bound) {
                this.bound = bound;
            }

            public ItemStack assemble(CraftingContainer inv, RegistryAccess access) {
                return inv.getItem(0).copy();
            }

            public ItemStack sample(CraftingContainer inv, RegistryAccess access) {
                return this.peer.assemble(inv, access);
            }

            public java.util.function.BiFunction<CraftingContainer, RegistryAccess, ItemStack> reference() {
                return this.peer::assemble;
            }
        }
    """.trimIndent()

    @Test fun holdsDirectCallsAndReferencesOnDeclaredRecipeFields() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        val recipeText = recipe.readText()
        val ownerText = owner.readText()
        val call = fieldUsage.replace("this.peer.assemble", "this.bound.assemble")
        val reference = fieldUsage.replace("this.peer::assemble", "this.bound::assemble")
        val both = fieldUsage.replace("this.peer", "this.bound")
        for (source in listOf(
            call, reference, both,
            call.replace("this.bound.assemble", "(this.bound).assemble"),
            reference.replace("this.bound::assemble", "(this.bound)::assemble"),
            both.replace("import example.craft.WandRecipe;", "").replace("WandRecipe", "example.craft.WandRecipe")
        )) {
            caller.writeText(source)
            val preview = Forge1192CustomRecipes.analyze(root)
            assertTrue(preview.changes.isEmpty() && preview.errors.isNotEmpty(), preview.toString())
            assertEquals(preview, Forge1192CustomRecipes.apply(root))
            assertEquals(recipeText, recipe.readText())
            assertEquals(ownerText, owner.readText())
            assertEquals(source, caller.readText())
        }
    }

    @Test fun permitsUnrelatedFieldCallsAndRespectsTheNearestDeclaringClass() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        val source = fieldUsage.removeSuffix("}") + """
            java.util.function.IntSupplier marker() { return this.bound::hashCode; }
            final class Nested {
                private final Caller bound = Caller.this;
                ItemStack sample(CraftingContainer inv, RegistryAccess access) {
                    return this.bound.assemble(inv, access);
                }
                java.util.function.BiFunction<CraftingContainer, RegistryAccess, ItemStack> reference() {
                    return this.bound::assemble;
                }
            }
        }
        """.trimIndent()
        caller.writeText(source)
        val preview = Forge1192CustomRecipes.analyze(root)
        assertTrue(preview.errors.isEmpty(), preview.toString())
        assertEquals(3, preview.changes.size)
        assertEquals(preview, Forge1192CustomRecipes.apply(root))
        assertContains(recipe.readText(), "assemble(CraftingContainer inv)")
        assertContains(owner.readText(), "new SimpleRecipeSerializer<>(WandRecipe::new)")
        assertEquals(source, caller.readText())
    }

    private val unboundUsage = """
        package example.usage;
        import example.craft.WandRecipe;
        import net.minecraft.core.RegistryAccess;
        import net.minecraft.world.inventory.CraftingContainer;
        import net.minecraft.world.item.ItemStack;

        public interface Caller {
            ItemStack invoke(WandRecipe value, CraftingContainer inv, RegistryAccess access);
            static ItemStack assemble(WandRecipe value, CraftingContainer inv, RegistryAccess access) {
                return inv.getItem(0).copy();
            }
            static Caller sample() { return Caller::assemble; }
        }
    """.trimIndent()

    @Test fun refusesUnboundAssemblyReferencesToTheExternalRecipeType() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        val recipeText = recipe.readText()
        val ownerText = owner.readText()
        val unbound = unboundUsage.replace("Caller::assemble", "WandRecipe::assemble")
        for (source in listOf(
            unbound,
            unbound.replace("import example.craft.WandRecipe;", "").replace("WandRecipe", "example.craft.WandRecipe"),
            unbound.replace("import example.craft.WandRecipe;", "import example.craft.*;")
        )) {
            caller.writeText(source)
            val preview = Forge1192CustomRecipes.analyze(root)
            assertTrue(preview.changes.isEmpty() && preview.errors.isNotEmpty(), preview.toString())
            assertEquals(preview, Forge1192CustomRecipes.apply(root))
            assertEquals(recipeText, recipe.readText())
            assertEquals(ownerText, owner.readText())
            assertEquals(source, caller.readText())
        }
    }

    @Test fun unrelatedStaticReferenceAndUnchangedRecipeMemberDoNotBlockMigration() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        val source = unboundUsage.replace(
            "return Caller::assemble;",
            "java.util.function.ToIntFunction<WandRecipe> marker = WandRecipe::hashCode; return Caller::assemble;"
        )
        caller.writeText(source)
        val preview = Forge1192CustomRecipes.analyze(root)
        assertTrue(preview.errors.isEmpty(), preview.toString())
        assertEquals(3, preview.changes.size)
        assertEquals(preview, Forge1192CustomRecipes.apply(root))
        assertContains(recipe.readText(), "assemble(CraftingContainer inv)")
        assertContains(owner.readText(), "new SimpleRecipeSerializer<>(WandRecipe::new)")
        assertEquals(source, caller.readText())
    }

    @Test fun refusesBoundAssemblyReferencesOnExternalRecipeParameters() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        val recipeText = recipe.readText()
        val ownerText = owner.readText()
        val bound = referenceUsage.replace("peer::assemble", "bound::assemble")
        for (source in listOf(
            bound,
            bound.replace("bound::assemble", "(bound)::assemble"),
            bound.replace("import example.craft.WandRecipe;", "").replace("WandRecipe", "example.craft.WandRecipe")
        )) {
            caller.writeText(source)
            val preview = Forge1192CustomRecipes.analyze(root)
            assertTrue(preview.changes.isEmpty() && preview.errors.isNotEmpty(), preview.toString())
            assertEquals(preview, Forge1192CustomRecipes.apply(root))
            assertEquals(recipeText, recipe.readText())
            assertEquals(ownerText, owner.readText())
            assertEquals(source, caller.readText())
        }
    }

    @Test fun unrelatedAssemblyReferenceAndUnchangedBoundMemberDoNotBlockMigration() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        val source = referenceUsage.replace(
            "return peer::assemble;", "java.util.function.IntSupplier marker = bound::hashCode; return peer::assemble;"
        )
        caller.writeText(source)
        val preview = Forge1192CustomRecipes.analyze(root)
        assertTrue(preview.errors.isEmpty(), preview.toString())
        assertEquals(3, preview.changes.size)
        assertEquals(preview, Forge1192CustomRecipes.apply(root))
        assertContains(recipe.readText(), "assemble(CraftingContainer inv)")
        assertContains(owner.readText(), "new SimpleRecipeSerializer<>(WandRecipe::new)")
        assertEquals(source, caller.readText())
    }

    @Test fun refusesDirectTwoArgumentAssemblyOnExternalRecipeParameters() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        val recipeText = recipe.readText()
        val ownerText = owner.readText()
        val bound = usage.replace("peer.assemble", "bound.assemble")
        for (source in listOf(
            bound,
            bound.replace("bound.assemble", "(bound).assemble"),
            bound.replace("import example.craft.WandRecipe;", "").replace("WandRecipe", "example.craft.WandRecipe"),
            bound.replace("import example.craft.WandRecipe;", "import example.craft.*;")
        )) {
            caller.writeText(source)
            val preview = Forge1192CustomRecipes.analyze(root)
            assertTrue(preview.changes.isEmpty() && preview.errors.isNotEmpty(), preview.toString())
            assertEquals(preview, Forge1192CustomRecipes.apply(root))
            assertEquals(recipeText, recipe.readText())
            assertEquals(ownerText, owner.readText())
            assertEquals(source, caller.readText())
        }
    }

    @Test fun unrelatedFormalWithSameNameInAnotherMethodDoesNotBlockAssembly() {
        val (recipe, owner) = externalFixture()
        val caller = root.resolve("src/main/java/example/usage").createDirectories().resolve("Caller.java")
        caller.writeText(usage)
        val preview = Forge1192CustomRecipes.analyze(root)
        assertTrue(preview.errors.isEmpty(), preview.toString())
        assertEquals(3, preview.changes.size)
        assertEquals(preview, Forge1192CustomRecipes.apply(root))
        assertContains(recipe.readText(), "assemble(CraftingContainer inv)")
        assertContains(owner.readText(), "new SimpleRecipeSerializer<>(WandRecipe::new)")
        assertEquals(usage, caller.readText())
    }

    private fun assertRegistrarImportHeld(expression: String) {
        val (recipe, owner) = externalFixture()
        val original = recipe.readText()
        val local = owner.resolveSibling("SimpleRecipeSerializer.java")
        val helper = """
            package example.setup;
            public final class SimpleRecipeSerializer {
                public static final int ORIGIN = 7;
                public static int originMarker() { return ORIGIN; }
            }
        """.trimIndent()
        val registrar = owner.readText().replace("public class Serializers {",
            "public class Serializers {\n    public static int readMarker() { return $expression; }")
        local.writeText(helper)
        owner.writeText(registrar)
        val preview = Forge1192CustomRecipes.analyze(root)
        assertTrue(preview.changes.isEmpty(), preview.toString())
        assertContains(preview.errors.single(), "unproved serializer import receiver at $owner:")
        assertEquals(preview, Forge1192CustomRecipes.apply(root))
        assertEquals(original, recipe.readText())
        assertEquals(registrar, owner.readText())
        assertEquals(helper, local.readText())
    }

    @Test fun nativeImportCannotCaptureASamePackageMethodReceiver() {
        assertRegistrarImportHeld("SimpleRecipeSerializer.originMarker()")
    }

    @Test fun nativeImportCannotCaptureASamePackageFieldReceiver() {
        assertRegistrarImportHeld("SimpleRecipeSerializer.ORIGIN")
    }

    @Test fun localSerializerAlsoChecksTheUnitReceivingTheImport() {
        val file = root.resolve("src/main/java/test").createDirectories().resolve("WandRecipe.java")
        val helper = file.resolveSibling("SimpleRecipeSerializer.java")
        val source = reviewed.replace("class WandRecipe extends CustomRecipe {",
            "class WandRecipe extends CustomRecipe {\n    static int marker() { return SimpleRecipeSerializer.originMarker(); }")
        val other = "package test; class SimpleRecipeSerializer { static int originMarker() { return 7; } }"
        file.writeText(source)
        helper.writeText(other)
        val preview = Forge1192CustomRecipes.analyze(root)
        assertTrue(preview.changes.isEmpty(), preview.toString())
        assertContains(preview.errors.single(), "unproved serializer import receiver at $file:")
        assertEquals(preview, Forge1192CustomRecipes.apply(root))
        assertEquals(source, file.readText())
        assertEquals(other, helper.readText())
    }

    @Test fun explicitQualificationAndDeclaredValueDoNotCaptureTheImport() {
        val (recipe, owner) = externalFixture()
        val helper = owner.resolveSibling("SimpleRecipeSerializer.java")
        val other = "package example.setup; class SimpleRecipeSerializer { static int originMarker() { return 7; } }"
        helper.writeText(other)
        val qualified = "return example.setup.SimpleRecipeSerializer.originMarker();"
        val value = "return SimpleRecipeSerializer.length();"
        val field = "private static final String SimpleRecipeSerializer = \"marker\";"
        val addition = "$field\n    static int marker() { $qualified }\n    static int size() { $value }"
        owner.writeText(owner.readText().replace("public class Serializers {", "public class Serializers {\n    $addition"))
        val preview = Forge1192CustomRecipes.analyze(root)
        assertTrue(preview.errors.isEmpty(), preview.toString())
        assertEquals(3, preview.changes.size)
        assertEquals(preview, Forge1192CustomRecipes.apply(root))
        assertContains(recipe.readText(), "assemble(CraftingContainer inv)")
        assertContains(owner.readText(), "new SimpleRecipeSerializer<>(WandRecipe::new)")
        assertContains(owner.readText(), addition)
        assertEquals(other, helper.readText())
    }

    @Test fun `links a unique external Forge registration without rewriting unrelated owners`() {
        val (recipe, owner) = externalFixture()
        val recipeText = recipe.readText()
        val ownerText = owner.readText()
        val registrar = "public class Serializers {"
        for (bad in listOf(
            ownerText.replace(registrar, "$registrar private interface SimpleRecipeSerializer<T> {}"),
            ownerText.replace(registrar, "public class Serializers extends UnresolvedParent {"),
            ownerText.replace(registrar, "$registrar SimpleRecipeSerializer<?> existing;"),
            ownerText.replace("WandRecipe::new", "OtherRecipe::new"),
            ownerText.replace("ForgeRegistries.RECIPE_SERIALIZERS", "ForgeRegistries.BLOCKS"))) {
            owner.writeText(bad)
            val refusal = Forge1192CustomRecipes.apply(root)
            assertTrue(refusal.changes.isEmpty() && refusal.errors.isNotEmpty(), refusal.toString())
            assertEquals(recipeText, recipe.readText())
            assertEquals(bad, owner.readText())
        }
        owner.writeText(ownerText)
        val preview = Forge1192CustomRecipes.analyze(root)
        assertEquals(3, preview.changes.size)
        assertTrue(preview.errors.isEmpty(), preview.toString())
        assertEquals(recipeText, recipe.readText())
        assertEquals(ownerText, owner.readText())
        assertEquals(preview, Forge1192CustomRecipes.apply(root))
        assertContains(recipe.readText(), "public WandRecipe(ResourceLocation id)")
        assertContains(recipe.readText(), "inv.getItem(0).copy()")
        assertContains(recipe.readText(), "return Serializers.WAND.get()")
        assertContains(owner.readText(), "RECIPES.register(\"wand\", () -> new SimpleRecipeSerializer<>(WandRecipe::new))")
        val again = Forge1192CustomRecipes.apply(root)
        assertTrue(again.changes.isEmpty() && again.errors.isEmpty(), again.toString())
    }
}
