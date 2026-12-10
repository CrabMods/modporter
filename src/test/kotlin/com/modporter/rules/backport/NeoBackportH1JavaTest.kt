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
                "() -> new Prism(properties())"), projection.after)
        assertEquals(original, Files.readString(registry))
        assertEquals(entryWithRegistry(), Files.readString(entry))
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
}
