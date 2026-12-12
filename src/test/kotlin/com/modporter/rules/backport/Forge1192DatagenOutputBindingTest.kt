package com.modporter.rules.backport

import com.modporter.core.pipeline.Pass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Forge1192DatagenOutputBindingTest {
    @TempDir lateinit var root: Path
    private fun java(name: String, text: String) = root.resolve("src/main/java/sample/$name.java").also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent())
    }

    private val launcher = """
        package sample;
        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.PackOutput;
        import net.minecraftforge.common.data.ExistingFileHelper;
        import net.minecraftforge.data.event.GatherDataEvent;
        public final class Register {
            static DataGenerator next;
            static void gather(GatherDataEvent event) {
                DataGenerator gen = event.getGenerator();
                PackOutput output = gen.getPackOutput();
                ExistingFileHelper files = event.getExistingFileHelper();
                gen.addProvider(event.includeClient(), new NativeModel(output, files));
            }
        }
    """.trimIndent()
    private fun model() = java("NativeModel", """
        package sample;
        import net.minecraft.data.PackOutput;
        import net.minecraftforge.client.model.generators.ItemModelProvider;
        import net.minecraftforge.common.data.ExistingFileHelper;

        public final class NativeModel extends ItemModelProvider {
            public NativeModel(PackOutput output, ExistingFileHelper files) { super(output, "sample", files); }
            @Override
            protected void registerModels() {
                withExistingParent("migration", "item/generated").texture("layer0", "item/migration");
            }
        }
    """)
    private fun held(pass: Pass, source: String) {
        val file = java("Register", source)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = pass.analyze(root)
        assertEquals(dry, pass.apply(root))
        assertTrue(dry.changes.isEmpty() && dry.fallbacks.isEmpty(), dry.toString())
        val refusal = dry.refusals.single()
        assertEquals(file, refusal.file)
        assertTrue(refusal.ruleId in dry.registeredRuleIds)
        assertTrue(refusal.reason.contains("original root"))
        assertTrue(file.readText().lines()[refusal.line - 1].contains("new "))
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun capturedRootAndEventMustStillBelongToTheSameDeclaration() {
        model()
        val call = "gen.addProvider(event.includeClient(), new NativeModel(output, files));"
        val variants = listOf(
            "gen = next; $call",
            "if (event.includeServer()) ((gen)) = next; $call",
            "output = next.getPackOutput(); $call",
            "files = event.getExistingFileHelper(); $call",
            "event = null; $call",
            "Runnable delayed = () -> { $call }; delayed.run();"
        ).map { launcher.replace(call, it) } + listOf(
            launcher.replace("PackOutput output = gen.getPackOutput();", "PackOutput output = gen.getPackOutput(), other = gen.getPackOutput();"),
            launcher.replace("static DataGenerator next;", "static DataGenerator gen;")
                .replace("DataGenerator gen = event.getGenerator();\n        PackOutput output = gen.getPackOutput();",
                    "PackOutput output = gen.getPackOutput();\n        DataGenerator gen = event.getGenerator();")
        )
        for (source in variants) held(Forge1192ModelProvidersDatagen, source)
    }

    @Test fun recipeClosureAlsoRejectsAnEnclosedAssignment() {
        val source = launcher.replace("new NativeModel(output, files)", "new Recipes(output)")
            .replace("gen.addProvider", "(gen) = next; gen.addProvider")
        assertNull(Forge1192VerifiedDatagenLauncherEdge.rewrite(source, "sample.Recipes",
            setOf("sample.Register", "sample.Recipes")))
    }

    private fun shared(): Pair<Path, List<Pass>> {
        model()
        java("Sounds", """
            package sample;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.common.data.SoundDefinitionsProvider;
            import net.minecraftforge.common.data.ExistingFileHelper;
            public final class Sounds extends SoundDefinitionsProvider {
                public Sounds(PackOutput output, ExistingFileHelper helper) { super(output, "sample", helper); }
                @Override public void registerSounds() {
                    add("migration", definition().with(sound("sample:migration")));
                }
            }
        """)
        java("Loot", """
            package sample;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.common.data.GlobalLootModifierProvider;
            public final class Loot extends GlobalLootModifierProvider {
                public Loot(PackOutput output) { super(output, "sample"); }
                @Override protected void start() { replacing(); }
            }
        """)
        val file = java("Register", launcher.replace("new NativeModel(output, files));",
            "new NativeModel(output, files));\n        gen.addProvider(event.includeClient(), new Sounds(output, files));\n" +
                "        gen.addProvider(event.includeServer(), new Loot(output));"))
        return file to listOf(Forge1192ModelProvidersDatagen, Forge1192SoundDefinitionsDatagen, Forge1192LootModifierDatagen)
    }

    @Test fun successiveOwnersShareOneOutputUntilTheLastVerifiedConsumer() {
        val (file, passes) = shared()
        val before = Forge1192DatagenSourcePass.readSources(root)
        val plans = passes.map { it.analyze(root) }
        assertTrue(plans.all { it.changeCount == 2 && it.errorCount == 0 }, plans.toString())
        val dry = Forge1192DataProviders.analyze(root, plans)
        assertEquals(0, dry.errorCount, dry.toString())
        assertTrue(dry.changes.isEmpty())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        for ((index, pass) in passes.withIndex()) {
            assertEquals(plans[index], pass.apply(root))
            assertEquals(index < passes.lastIndex, "PackOutput" in file.readText())
        }
        assertEquals(dry, Forge1192DataProviders.apply(root))
        val after = file.readText()
        assertTrue("event.includeClient(), new NativeModel(gen, files)" in after)
        assertTrue("event.includeClient(), new Sounds(gen, files)" in after)
        assertTrue("event.includeServer(), new Loot(gen)" in after)
    }

    @Test fun staleOrPartialPlansCannotHideAReaderAndAllThreeOwnersRejectSwappedRoots() {
        val (file, passes) = shared()
        val original = file.readText()
        val plans = passes.map { it.analyze(root) }
        for (bad in listOf(plans.dropLast(1), plans + plans.first(), plans.map {
            it.copy(changes = it.changes.map { change -> change.copy(after = "unproved") })
        })) assertTrue(Forge1192DataProviders.analyze(root, bad).errorCount > 0)
        val swapped = original.replace("gen.addProvider(event.includeClient(), new NativeModel", "gen = next; gen.addProvider(event.includeClient(), new NativeModel")
        for (pass in passes) held(pass, swapped)
        assertTrue(Forge1192DataProviders.analyze(root, plans).errorCount > 0)
        assertEquals(swapped, file.readText())
    }

    @Test fun metadataCannotMoveToAnotherGenerator() {
        val source = launcher.replace("import net.minecraft.data.PackOutput;", """
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.metadata.PackMetadataGenerator;
            import net.minecraft.SharedConstants;
            import net.minecraft.network.chat.Component;
            import net.minecraft.server.packs.PackType;
            import net.minecraft.server.packs.metadata.pack.PackMetadataSection;
            import java.util.Map;
        """.trimIndent()).replace("gen.addProvider(event.includeClient(), new NativeModel(output, files));",
            "gen = next;\n        PackMetadataGenerator meta = new PackMetadataGenerator(output);\n" +
                "        Map<PackType, Integer> formats = Map.of(PackType.SERVER_DATA, SharedConstants.getCurrentVersion().getPackVersion(PackType.SERVER_DATA));\n" +
                "        meta.add(PackMetadataSection.TYPE, new PackMetadataSection(Component.literal(\"test\"), SharedConstants.getCurrentVersion().getPackVersion(PackType.CLIENT_RESOURCES), formats));\n" +
                "        gen.addProvider(true, meta);")
        held(Forge1192PackMetadata, source)
        val file = java("Register", source.replace("gen = next;\n        ", ""))
        val plan = Forge1192PackMetadata.analyze(root)
        assertEquals(1, plan.changeCount, plan.toString())
        val dry = Forge1192DataProviders.analyze(root, listOf(plan))
        assertEquals(0, dry.errorCount, dry.toString())
        assertEquals(plan, Forge1192PackMetadata.apply(root))
        assertEquals(dry, Forge1192DataProviders.apply(root))
        assertTrue("PackOutput" !in file.readText())
    }
}
