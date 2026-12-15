package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformProfiles
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NeoBackportH1JavaTest {
    @TempDir lateinit var root: Path
    private val route = requireNotNull(MigrationRoutes.get("neoforge-26.1.2-to-neoforge-1.21.1"))
    private val relative = "src/main/java/example/ModEntry.java"
    private val current = "net.neoforged.fml.loading.FMLLoader.getCurrent().getDist()"
    private val legacy = "net.neoforged.fml.loading.FMLLoader.getDist()"
    private val before = """
        package example;
        import net.minecraft.resources.Identifier;
        import net.neoforged.bus.api.IEventBus;
        import net.neoforged.fml.common.Mod;
        @Mod(ModEntry.ID)
        public final class ModEntry {
            static final String ID = "sample";
            Identifier key;
            public ModEntry(IEventBus bus) {
                if ($current == net.neoforged.api.distmarker.Dist.CLIENT) bus.addListener(this::setup);
            }
            private void setup() {}
        }
    """.trimIndent() + "\n"

    private fun init(source: String = before, owner: String = "sample"): Path {
        val input = root.resolve(relative)
        Files.createDirectories(input.parent)
        Files.writeString(input, source)
        val meta = root.resolve("src/main/resources/META-INF/neoforge.mods.toml")
        Files.createDirectories(meta.parent)
        Files.writeString(meta, """
            license = "MIT"
            [[mods]]
            modId = "$owner"
            version = "1"
            [[dependencies.$owner]]
            modId = "neoforge"
            type = "required"
            versionRange = "[26.1.2.126,)"
            ordering = "NONE"
            side = "BOTH"
            [[dependencies.$owner]]
            modId = "minecraft"
            type = "required"
            versionRange = "[26.1.2]"
            ordering = "NONE"
            side = "BOTH"
        """.trimIndent() + "\n")
        Files.writeString(root.resolve("build.gradle"), "plugins { id('java') }\n")
        return input
    }

    private fun metadata() = BackportMetadataPass(route.source, route.target).analyze(root)
    private fun analyze(identifier: PassResult = BackportIdentifierPass().analyze(root)) =
        NeoBackportH1Java.plan(root, route.id, identifier, metadata())

    @Test fun completeCompositionPreservesSingleCanonicalEditAndSource() {
        val f = init()
        val identifier = BackportIdentifierPass().analyze(root)
        val plan = analyze(identifier)
        assertEquals(emptyList(), plan.errors)
        val only = plan.changes.single()
        assertEquals(f, only.file)
        assertEquals("backport-identifier+fml-loaded-dist", only.ruleId)
        assertEquals(before, only.before)
        assertEquals(identifier.changes.single().after.replace(current, legacy), only.after)
        assertEquals(before, Files.readString(f))
        assertEquals("sample", metadata().notes.single().text)
    }

    @Test fun conflictAndWrongRouteAreRefusedBeforeWrites() {
        val f = init()
        val identifier = BackportIdentifierPass().analyze(root)
        val forged = identifier.changes.single().copy(before = "different")
        assertTrue(analyze(identifier.copy(changes = listOf(forged))).errors.single().contains("preimage"))
        assertTrue(analyze(identifier.copy(changes = listOf(forged, forged))).errors.single().contains("Conflicting"))
        assertFailsWith<IllegalArgumentException> {
            NeoBackportH1Java.plan(root, "neoforge-1.21.1-to-neoforge-26.1.2", identifier, metadata())
        }
        assertEquals(before, Files.readString(f))
    }

    @Test fun pendingPublicHooksCanNeverAdvanceWholeProject() {
        val f = init()
        val hook = f.resolveSibling("Hook.java")
        val publicHook = "package example; class Hook { void doIt() { if ($current == net.neoforged.api.distmarker.Dist.CLIENT) return; } }"
        Files.writeString(hook, publicHook)
        val plan = analyze()
        assertTrue(plan.errors.single().contains("outside FML construction"))
        assertEquals(before, Files.readString(f))
        assertEquals(publicHook, Files.readString(hook))
        require(plan.changes.count { it.file == f } == 1)
    }

    @Test fun unownedAnnotationAndManualConstructionContinueToRefuse() {
        val f = init(owner = "other")
        assertTrue(analyze().errors.single().contains("TOML owner"))
        init()
        val manual = f.resolveSibling("Helper.java")
        Files.writeString(manual, "package example; class Helper { Object construct() { return new ModEntry(null); } }")
        assertTrue(analyze().errors.single().contains("non-FML constructors"))
        assertEquals(before, Files.readString(f))
    }

    @Test fun projectOwnedPlatformLookalikeCannotBePortedAsNative() {
        val f = init()
        val fake = root.resolve("src/main/java/net/neoforged/fml/loading/FMLLoader.java")
        Files.createDirectories(fake.parent)
        Files.writeString(fake, "package net.neoforged.fml.loading; public class FMLLoader {}")
        assertTrue(analyze().errors.single().contains("NeoForge-owned"))
        assertEquals(before, Files.readString(f))
    }

    @Test fun untouchedInputStaysUnchangedAndExternalClasspathIsNotAssumed() {
        val unrelated = before.replace(current, "thirdparty.Loader.getCurrent().getDist()") + "\n// $current\n"
        val f = init(unrelated)
        val identifier = BackportIdentifierPass().analyze(root)
        assertSame(identifier, analyze(identifier))
        assertEquals(unrelated, Files.readString(f))
        init()
        Files.writeString(root.resolve("build.gradle"), "plugins { id('java') }\ndependencies { compileOnly 'example:library:1' }\n")
        assertTrue(analyze().errors.single().contains("External Gradle dependencies"))
        assertEquals(before, Files.readString(f))
    }

    private fun itemRegistry(body: String = ""): Pair<Path, String> {
        val path = root.resolve("src/main/java/example/OrdinaryItems.java")
        val contents = """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.Identifier;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public final class OrdinaryItems {
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, ModEntry.ID);
                private Identifier preserved;
                public static final DeferredHolder<Item, Item> PRISM = ITEMS.register("prism",
                    id -> new Prism(properties().setId(ResourceKey.create(Registries.ITEM, id)).useItemDescriptionPrefix()));
                private static Item.Properties properties() { return new Item.Properties().stacksTo(1); }
                $body
            }
        """.trimIndent() + "\n"
        Files.writeString(path, contents)
        Files.writeString(path.resolveSibling("Prism.java"), """
            package example;
            import net.minecraft.world.item.Item;
            public final class Prism extends Item {
                public Prism(Properties p) { super(p.fireResistant()); }
            }
        """.trimIndent() + "\n")
        return path to contents
    }

    private fun entryWithRegistry() =
        before.replace("public ModEntry(IEventBus bus) {", "public ModEntry(IEventBus bus) {\n        OrdinaryItems.ITEMS.register(bus);")

    @Test fun nativeItemFactoriesComposeWithIdentifierAndNeverWriteDuringPlan() {
        val entry = init(entryWithRegistry())
        val (registry, original) = itemRegistry()
        val result = analyze()
        assertEquals(emptyList(), result.errors)
        assertEquals(2, result.changeCount)
        val edits = result.changes.associateBy { it.file }
        val projection = edits.getValue(registry)
        assertEquals("backport-identifier+stock-direct-item-factory", projection.ruleId)
        assertEquals("backport-identifier+fml-loaded-dist", edits.getValue(entry).ruleId)
        assertEquals(original, projection.before)
        assertEquals(original.replace("Identifier", "ResourceLocation")
            .replace("id -> new Prism(properties().setId(ResourceKey.create(Registries.ITEM, id)).useItemDescriptionPrefix())",
                "id -> new Prism(properties())"), projection.after)
        assertEquals(original, Files.readString(registry))
        assertEquals(entryWithRegistry(), Files.readString(entry))
    }

    @Test fun nativeFactoryKeepsItsSingleArgumentOverloadAndTrivia() {
        val entry = init(entryWithRegistry())
        val (registry, raw) = itemRegistry()
        val source = raw.replace("id ->", "slot /* deferred key */ ->").replace("ITEM, id)", "ITEM, slot)")
        Files.writeString(registry, source)
        val plan = developerPlan()
        assertEquals(emptyList(), plan.java.errors)
        val witness = requireNotNull(plan.recipeResultIdentity)
        val after = plan.java.changes.single { it.file == registry }.after
        assertEquals(source.replace("Identifier", "ResourceLocation")
            .replace(".setId(ResourceKey.create(Registries.ITEM, slot)).useItemDescriptionPrefix()", ""), after)
        witness.checkPlannedEdit(registry, source, after)
        val token = "slot /* deferred key */"
        for (different in listOf("()", "(slot)", "other")) {
            assertFailsWith<IllegalArgumentException> {
                witness.checkPlannedEdit(registry, source, after.replace(token, different))
            }
        }
        assertEquals(source, Files.readString(registry))
        assertEquals(entryWithRegistry(), Files.readString(entry))
    }

    @Test fun targetItemWitnessRejectsSupplierWrongArityAndAdditionalKeyUse() {
        val entry = init(entryWithRegistry())
        val (registry, _) = itemRegistry()
        val item = registry.resolveSibling("Prism.java")
        val edits = developerPlan().java.changes.associate { it.file to it.after }
        val projected = edits.getValue(registry)
        val relativeRegistry = "src/main/java/example/OrdinaryItems.java"
        fun inspect(contents: String) = NeoBackportStaticItemFactories.inspect(
            mapOf(relative to edits.getValue(entry), relativeRegistry to contents,
                "src/main/java/example/Prism.java" to Files.readString(item)),
            relative, relativeRegistry, false)
        assertEquals("sample:prism", inspect(projected).items().single().itemId())
        val bad = listOf("()", "(a, b)", "(id)", "(ResourceLocation id)").map {
            projected.replace("id ->", "$it ->")
        } + listOf(
            projected.replace("new Prism(properties())", "new Prism(properties(), id)"),
            projected.replace("new Prism(properties())", "new Prism(properties(), id.toString())")
        )
        for (changed in bad) {
            assertTrue(changed != projected)
            assertFailsWith<IllegalArgumentException> { inspect(changed) }
        }
    }

    @Test fun propertyProofUsesTheInvokedDeclarationRegardlessOfOverloadOrder() {
        init(entryWithRegistry())
        val (registry, original) = itemRegistry()
        val recipe = ownedRecipe()
        val untouched = Files.readString(recipe)
        val ordinary = "private static Item.Properties properties() { return new Item.Properties().stacksTo(1); }"
        val unknown = ordinary.replace("stacksTo(1)", "durability(13)")
        for (parameter in listOf("int n", "int... n")) {
            for (invokedFirst in listOf(false, true)) {
                fun source(invoked: String, overload: String): String {
                    val other = overload.replace("properties()", "properties($parameter)")
                    val pair = if (invokedFirst) "$invoked\n    $other" else "$other\n    $invoked"
                    return original.replace(ordinary, pair).also { assertTrue(it != original) }
                }
                val unsupported = source(unknown, ordinary)
                Files.writeString(registry, unsupported)
                val held = developerPlan()
                assertTrue(held.java.errors.any { "not a fresh ordinary Item.Properties" in it })
                assertTrue(held.java.changes.none { "item-factory" in it.ruleId })
                assertTrue(held.recipeResultIdentity == null)
                assertEquals(unsupported, Files.readString(registry))

                val supported = source(ordinary, unknown)
                Files.writeString(registry, supported)
                val plan = developerPlan()
                assertTrue(plan.java.errors.isEmpty(), plan.java.errors.toString())
                val edited = plan.java.changes.single { it.file == registry }
                assertEquals(supported.replace("Identifier", "ResourceLocation")
                    .replace(".setId(ResourceKey.create(Registries.ITEM, id)).useItemDescriptionPrefix()", ""), edited.after)
                val witness = requireNotNull(plan.recipeResultIdentity)
                witness.checkStage(root)
                witness.checkPlannedEdit(registry, supported, edited.after)
                assertTrue(NeoBackport1211RecipePass(witness).analyze(root).errors.isEmpty())
                assertTrue(NeoBackport1211RecipePass().analyze(root).errors.single().contains("result: sample:prism"))
                assertEquals(supported, Files.readString(registry))
                assertEquals(untouched, Files.readString(recipe))
            }
        }
    }

    @Test fun conflictingZeroArgumentDeclarationsCannotMintAnItemProof() {
        init(entryWithRegistry())
        val (registry, source) = itemRegistry("private static Object properties() { return null; }")
        val plan = developerPlan()
        assertTrue(plan.java.errors.any { "zero-argument properties supplier" in it })
        assertTrue(plan.java.changes.none { "item-factory" in it.ruleId })
        assertTrue(plan.recipeResultIdentity == null)
        assertEquals(source, Files.readString(registry))
    }

    @Test fun directItemSubscriptionRequiresTheOriginalInjectedBusOnNormalReturn() {
        val subscribe = "OrdinaryItems.ITEMS.register(bus);"
        val entry = entryWithRegistry().replace("if ($current == net.neoforged.api.distmarker.Dist.CLIENT) bus.addListener(this::setup);", "")
        val main = init(entry)
        val (registry, original) = itemRegistry()
        for (earlier in listOf(
            "if (bus != null) return;",
            "try { if (bus != null) return; } finally {}",
            "bus = null;",
            "if (bus != null) ((bus)) = null;",
            "java.util.Objects.isNull(bus = null);",
            "new java.util.concurrent.atomic.AtomicReference<IEventBus>(bus = null) {};"
        )) {
            val modified = entry.replace(subscribe, "$earlier $subscribe")
            Files.writeString(main, modified)
            val plan = developerPlan()
            assertTrue(plan.java.errors.any { "skip the ITEM subscription or replace" in it }, plan.java.errors.toString())
            assertTrue(plan.java.changes.none { "item-factory" in it.ruleId })
            assertTrue(plan.recipeResultIdentity == null)
            assertEquals(modified, Files.readString(main))
            assertEquals(original, Files.readString(registry))
        }
        for (safe in listOf(
            entry.replace("private void setup", "private IEventBus bus; private void setup")
                .replace(subscribe, "this.bus = bus; $subscribe"),
            entry.replace(subscribe, "Runnable action = () -> { return; }; action.run(); $subscribe"),
            entry.replace(subscribe, "class Local { IEventBus bus; void set() { bus = null; return; } } new Local().set(); $subscribe"),
            entry.replace(subscribe, "$subscribe bus = null; return;")
        )) {
            Files.writeString(main, safe)
            val plan = developerPlan()
            assertTrue(plan.java.errors.isEmpty(), plan.java.errors.toString())
            requireNotNull(plan.recipeResultIdentity).checkStage(root)
        }
    }

    @Test fun itemEntryInjectionIsPublicExactAndUniqueAfterImportResolution() {
        val entry = entryWithRegistry().replace("if ($current == net.neoforged.api.distmarker.Dist.CLIENT) bus.addListener(this::setup);", "")
        val main = init(entry)
        itemRegistry()
        val nested = entry.replace("private void setup", "interface IEventBus extends net.neoforged.bus.api.IEventBus {} private void setup")
        val container = "net.neoforged.fml.ModContainer"
        val dist = "net.neoforged.api.distmarker.Dist"
        val extra = entry.replace("package example;", "package example; import $container;")
            .replace("IEventBus bus)", "IEventBus bus, ModContainer first)")
        for (changed in listOf(
            entry.replace("public final class", "final class") to "FML lifecycle owner",
            nested to "shadows the FML injection",
            extra.replace("private void setup", "static class ModContainer {} private void setup") to "shadows the FML injection",
            extra.replace("ModContainer first)", "ModContainer first, $container second)") to "duplicate FML injection",
            entry.replace("IEventBus bus)", "IEventBus bus, $dist first, $dist second)") to "duplicate FML injection"
        )) {
            Files.writeString(main, changed.first)
            val plan = developerPlan()
            assertTrue(plan.java.errors.any { changed.second in it }, plan.java.errors.toString())
            assertTrue(plan.java.changes.none { "item-factory" in it.ruleId })
            assertTrue(plan.recipeResultIdentity == null)
        }
        for (safe in listOf(
            nested.replace("IEventBus bus)", "net.neoforged.bus.api.IEventBus bus)"),
            extra.replace("ModContainer first)", "ModContainer first, $dist side)")
        )) {
            Files.writeString(main, safe)
            val plan = developerPlan()
            assertTrue(plan.java.errors.isEmpty(), plan.java.errors.toString())
            requireNotNull(plan.recipeResultIdentity).checkStage(root)
        }
    }

    @Test fun itemProofUsesTheActualLexicalConstructorAndNamespace() {
        init(entryWithRegistry())
        val (registry, original) = itemRegistry()
        val nested = "static class Prism extends Item { public Prism(Properties p) { super(p.durability(13)); } }"
        val other = "static class ModEntry { static final String ID = \"different\"; }"
        fun withMember(member: String) = original.replace("OrdinaryItems {", "OrdinaryItems {\n    $member")
        val extended = original.replace("OrdinaryItems {", "OrdinaryItems extends foreign.Carrier {")
        for (contents in listOf(
            withMember(nested), withMember(other),
            withMember("static final Alias ModEntry = new Alias(); static class Alias { final String ID = \"different\"; }"),
            original.replace("package example;", "package example; import foreign.Carrier.Prism;"),
            original.replace("package example;", "package example; import foreign.Carrier.ModEntry;"),
            withMember("static class example { $nested }").replace("new Prism(", "new example.Prism("),
            withMember("static class example { $other }").replace("ModEntry.ID", "example.ModEntry.ID"),
            extended, extended.replace("extends", "implements")
        )) {
            Files.writeString(registry, contents)
            val plan = developerPlan()
            assertTrue(plan.java.errors.any { "ITEM proof owner" in it || "registration scope" in it }, plan.java.errors.toString())
            assertTrue(plan.java.changes.none { "item-factory" in it.ruleId })
            assertTrue(plan.recipeResultIdentity == null)
            assertEquals(contents, Files.readString(registry))
        }
        for (safe in listOf(
            withMember(nested).replace("new Prism(", "new example.Prism("),
            withMember(other).replace("ModEntry.ID", "example.ModEntry.ID"),
            withMember("static class Other { $nested $other }"),
            withMember("static final int Prism = 1;"),
            original.replace("package example;", "package example; import example.Prism; import example.ModEntry;"),
            original.replace("package example;", "package example; import foreign.Carrier.Prism;")
                .replace("new Prism(", "new example.Prism(")
        )) {
            Files.writeString(registry, safe)
            val plan = developerPlan()
            assertTrue(plan.java.errors.isEmpty(), plan.java.errors.toString())
            requireNotNull(plan.recipeResultIdentity).checkStage(root)
        }
    }

    @Test fun qualifiedItemOwnersAndBusSubscriptionCannotUseATypeOrValueAsPackage() {
        val entry = entryWithRegistry().replace("if ($current == net.neoforged.api.distmarker.Dist.CLIENT) bus.addListener(this::setup);", "")
        val main = init(entry)
        Files.writeString(main.resolveSibling("Alias.java"), """
            package example;
            class Alias {
                static Object unknown() { return new Alias(); }
                final Table OrdinaryItems = new Table();
                static class Table { final Sink ITEMS = new Sink(); }
                static class Sink { void register(net.neoforged.bus.api.IEventBus bus) {} }
            }
        """.trimIndent())
        val (registry, original) = itemRegistry()
        for (changed in listOf(
            entry.replace("package example;", "package example; import foreign.Carrier.OrdinaryItems;"),
            entry.replace("OrdinaryItems.ITEMS", "Alias example = new Alias(); example.OrdinaryItems.ITEMS"),
            entry.replace("OrdinaryItems.ITEMS", "if (!(Alias.unknown() instanceof Alias example)) throw new Error(); example.OrdinaryItems.ITEMS")
        )) {
            Files.writeString(main, changed)
            val plan = developerPlan()
            assertTrue(plan.java.errors.any { "ITEM proof owner" in it || "ITEM subscriber" in it }, plan.java.errors.toString())
            assertTrue(plan.recipeResultIdentity == null)
        }
        Files.writeString(main, entry)
        Files.writeString(registry, original.replace("new Prism(", "new example.Prism("))
        Files.writeString(registry.resolveSibling("example.java"), """
            package example;
            import net.minecraft.world.item.Item;
            class example {
                static class Prism extends Item { public Prism(Properties p) { super(p.durability(13)); } }
            }
        """.trimIndent())
        val plan = developerPlan()
        assertTrue(plan.java.errors.any { "ITEM proof owner" in it }, plan.java.errors.toString())
        assertTrue(plan.recipeResultIdentity == null)
    }

    @Test fun itemRegistrationAmbiguityAndUnknownConstructorDoNotAdvance() {
        init(entryWithRegistry())
        val (registry, alias) = itemRegistry("static Object unknown() { return ITEMS; }")
        assertTrue(analyze().errors.any { "unproved local alias" in it })
        assertEquals(alias, Files.readString(registry))
        val (_, original) = itemRegistry()
        val factory = registry.resolveSibling("Prism.java")
        // Extra native property calls or constructor effects are not covered by this route slice.
        Files.writeString(factory, Files.readString(factory).replace("p.fireResistant()", "p.durability(13)"))
        val held = analyze()
        assertTrue(held.errors.any { "sample:prism" in it })
        assertTrue(held.changes.none { "item-factory" in it.ruleId })
        assertEquals(original, Files.readString(registry))
    }

    @Test fun upstreamTokenRefusalKeepsIndependentBlockersButNeverMergesRawSourceProposals() {
        val entry = init(entryWithRegistry())
        val (registry, _) = itemRegistry()
        val hook = entry.resolveSibling("Hook.java")
        val originalHook = "package example; class Hook { void hook() { if ($current == net.neoforged.api.distmarker.Dist.CLIENT) return; } }"
        Files.writeString(hook, originalHook)
        val factory = registry.resolveSibling("Prism.java")
        val originalFactory = Files.readString(factory).replace("p.fireResistant()", "p.durability(13)")
        Files.writeString(factory, originalFactory)
        val bad = entry.resolveSibling("Unknown.java")
        val originalBad = "package example; import net.minecraft.nbt.CompoundTag; class Unknown { Object f(Object other) { return other.getStringOr(\"key\", \"\"); } }"
        Files.writeString(bad, originalBad)
        val original = listOf(entry, registry, hook, factory, bad).associateWith { Files.readString(it) }

        val upstream = BackportIdentifierPass().analyze(root)
        assertTrue(upstream.errors.single().contains("does not declare the native versioned type"))
        val combined = analyze(upstream)
        assertEquals(upstream.errors.single(), combined.errors.first())
        assertTrue(combined.errors.any { "unedited source:" in it && "Hook.java" in it })
        assertTrue(combined.errors.any { "unedited source:" in it && "sample:prism" in it })
        assertEquals(upstream.changes, combined.changes)
        assertEquals(upstream.notes, combined.notes)
        assertEquals(original, original.keys.associateWith { Files.readString(it) })
    }

    @Test fun upstreamSkippedWorkStaysBlockingAndRawSourceFindingsStayDiagnostic() {
        val entry = init(entryWithRegistry())
        val (registry, originalRegistry) = itemRegistry()
        val projected = BackportIdentifierPass().analyze(root)
        assertTrue(projected.errors.isEmpty())
        val admitted = analyze(projected)
        assertTrue(admitted.changes.any { "item-factory" in it.ruleId })
        val incomplete = projected.copy(skipped = listOf("Unresolved source witness"))
        val held = analyze(incomplete)
        assertEquals(incomplete.skipped, held.skipped)
        assertEquals(incomplete.changes, held.changes)
        assertTrue(held.changes.none { "item-factory" in it.ruleId || "loaded-dist" in it.ruleId })
        assertEquals(entryWithRegistry(), Files.readString(entry))
        assertEquals(originalRegistry, Files.readString(registry))
    }

    private fun ownedRecipe(namespace: String = "sample", id: String = "sample:prism",
                            ingredient: String = "minecraft:diamond"): Path {
        val f = root.resolve("src/main/resources/data/${namespace}/recipe/ordinary.json")
        Files.createDirectories(f.parent)
        Files.writeString(f, """{"type":"minecraft:crafting_shapeless","ingredients":["$ingredient"],"result":{"id":"$id"}}""" + "\n")
        return f
    }

    private fun developerPlan() =
        NeoBackportH1Java.developerPlan(root, route.id, BackportIdentifierPass().analyze(root), metadata())

    @Test fun witnessedResultIsOnlyForTheSamePrivateTransactionAndDoesNotEnableDefaultProvider() {
        val entry = init(entryWithRegistry())
        val (registry, originalRegistry) = itemRegistry()
        val recipe = ownedRecipe()
        val originalRecipe = Files.readString(recipe)
        val plan = developerPlan()
        assertTrue(plan.java.errors.isEmpty(), plan.java.errors.toString())
        val witness = requireNotNull(plan.recipeResultIdentity)
        val registryEdit = plan.java.changes.single { it.file == registry }

        witness.checkStage(root)
        witness.checkPlannedEdit(registry, originalRegistry, registryEdit.after)
        assertFailsWith<IllegalArgumentException> {
            witness.checkPlannedEdit(registry, originalRegistry, originalRegistry)
        }
        val admitted = NeoBackport1211RecipePass(witness).analyze(root)
        assertTrue(admitted.errors.isEmpty(), admitted.errors.toString())
        val carrier = admitted.changes.single()
        assertEquals(recipe, carrier.file)
        assertTrue(carrier.after.contains("\"id\": \"sample:prism\""))
        assertTrue(carrier.after.contains("\"item\": \"minecraft:diamond\""))
        assertTrue(NeoBackport1211RecipePass(witness).apply(root).errors.single().contains("cannot leave"))
        assertTrue(NeoBackport1211RecipePass().analyze(root).errors.single().contains("result: sample:prism"))
        assertTrue(NeoBackport1211RecipePass().apply(root).errors.single().contains("result: sample:prism"))

        val twin = Files.createTempDirectory(root, "other-stage")
        Files.copy(root.resolve("build.gradle"), twin.resolve("build.gradle"))
        for (p in listOf(entry, registry, registry.resolveSibling("Prism.java"), recipe,
                root.resolve("src/main/resources/META-INF/neoforge.mods.toml"))) {
            val t = twin.resolve(root.relativize(p))
            Files.createDirectories(t.parent)
            Files.copy(p, t)
        }
        assertTrue(NeoBackport1211RecipePass(witness).analyze(twin).errors.single().contains("another staged project"))

        val classFile = registry.resolveSibling("Prism.java")
        val originalFactory = Files.readString(classFile)
        Files.writeString(classFile, originalFactory + "// byte drift\n")
        assertTrue(NeoBackport1211RecipePass(witness).analyze(root).errors.single().contains("Java input changed"))
        Files.writeString(classFile, originalFactory)
        val other = registry.resolveSibling("Other.java")
        Files.writeString(other, "package example; class Other {}\n")
        assertTrue(NeoBackport1211RecipePass(witness).analyze(root).errors.single().contains("source set changed"))
        Files.delete(other)
        assertEquals(originalRegistry, Files.readString(registry))
        assertEquals(originalRecipe, Files.readString(recipe))
    }

    @Test fun resultEvidenceRejectsDifferentNamespaceUnownedOutputsAndEveryProjectIngredientOrTag() {
        init(entryWithRegistry())
        itemRegistry()
        val witness = requireNotNull(developerPlan().recipeResultIdentity)
        val invalid = listOf(
            Triple("elsewhere", "sample:prism", "minecraft:diamond") to "result: sample:prism",
            Triple("sample", "elsewhere:prism", "minecraft:diamond") to "result: elsewhere:prism",
            Triple("sample", "sample:unregistered", "minecraft:diamond") to "result: sample:unregistered",
            Triple("sample", "sample:prism", "sample:prism") to "ingredient: sample:prism",
            Triple("sample", "sample:prism", "#sample:prism") to "tag membership evidence: #sample:prism",
        )
        for ((input, message) in invalid) {
            val f = ownedRecipe(input.first, input.second, input.third)
            val original = Files.readString(f)
            val held = NeoBackport1211RecipePass(witness).analyze(root)
            assertTrue(held.changes.isEmpty())
            assertTrue(held.errors.single().contains(message), held.errors.toString())
            assertEquals(original, Files.readString(f))
            Files.delete(f)
        }
    }
}
