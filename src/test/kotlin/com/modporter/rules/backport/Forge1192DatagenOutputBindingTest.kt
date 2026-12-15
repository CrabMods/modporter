package com.modporter.rules.backport

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.RuleOutcome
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

    private fun metadataLauncher() =
        launcher.replace("import net.minecraft.data.PackOutput;", """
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

    @Test fun metadataCannotMoveToAnotherGenerator() {
        val source = metadataLauncher()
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

    private val registration = "if (event.includeServer()) gen.addProvider(true, meta);"
    private fun defaultBuild() {
        root.resolve("build.gradle").writeText("""
            plugins {
                id 'net.minecraftforge.gradle' version '[6.0,6.2)'
            }
            minecraft {
                mappings channel: mapping_channel, version: mapping_version
            }
            dependencies {
                minecraft "net.minecraftforge:forge:${'$'}{minecraft_version}-${'$'}{forge_version}"
            }
        """.trimIndent() + "\n")
    }

    private fun guarded(): String {
        defaultBuild()
        return metadataLauncher().replace("gen = next;\n        ", "")
            .replace("gen.addProvider(true, meta);", registration)
    }

    @Test fun guardedMetadataKeepsRegistrationConditionalAfterConstruction() {
        val source = guarded()
        val file = java("Register", source)
        val passes = listOf(Forge1192PackMetadata, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(1, dry.totalChanges)
        assertEquals(0, dry.totalSkipped)
        assertEquals(RuleOutcome("forge1192-native-pack-metadata", true, 1, 0, 0, 0),
            dry.passResults.first().ruleOutcomes().single())
        assertEquals(source, file.readText())
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val text = file.readText()
        assertEquals(1, text.lines().count { it.trim() == registration })
        val rest = text.replace(registration, "")
        assertTrue("addProvider(" !in rest && "includeServer(" !in rest)
        assertTrue("PackOutput" !in text && "PackMetadataGenerator" !in text)
        val construction = text.indexOf("new net.minecraft.data.DataProvider()")
        val write = text.indexOf("() -> gen.getOutputFolder().resolve(\"pack.mcmeta\")")
        assertTrue(construction >= 0 && write > construction && text.indexOf(registration) > write)
        assertTrue("DataProvider.saveStable(output, contents, metadataFile.get());" in text)
        val idle = Pipeline(passes, dryRun = true).run(root)
        assertEquals(0, idle.totalErrors)
        assertEquals(0, idle.totalChanges)
        assertEquals(RuleOutcome("forge1192-native-pack-metadata", true, 0, 0, 0, 0),
            idle.passResults.first().ruleOutcomes().single())
        assertEquals(text, file.readText())
    }

    @Test fun aRenamedGuardUsesTheExistingWriterWithoutChangingTheDirectRoute() {
        val source = guarded().replace(" event)", " request)")
            .replace("event.get", "request.get").replace("event.include", "request.include")
            .replace(Regex("\\bgen\\b"), "producer").replace(Regex("\\bmeta\\b"), "writer")
        val direct = "producer.addProvider(true, writer);"
        val gate = "if (request.includeServer()) $direct"
        val file = java("Register", source)
        assertEquals(1, Forge1192PackMetadata.apply(root).changeCount)
        val after = file.readText()
        assertTrue(gate in after && "producer.getOutputFolder()" in after)
        file.writeText(source.replace(gate, direct))
        assertEquals(1, Forge1192PackMetadata.apply(root).changeCount)
        assertEquals(after.replace(gate, direct), file.readText())
    }

    @Test fun guardedMetadataStillRefusesChangedInputs() {
        val source = guarded()
        for (edit in listOf("gen = next;", "((gen)) = next;", "event = null;", "output = next.getPackOutput();")) {
            held(Forge1192PackMetadata,
                source.replace("        PackMetadataGenerator meta", "        $edit\n        PackMetadataGenerator meta"))
        }
    }

    private fun blocked(source: String) {
        val file = java("Register", source)
        val dry = Forge1192PackMetadata.analyze(root)
        assertEquals(dry, Forge1192PackMetadata.apply(root))
        assertTrue(dry.errorCount > 0 && dry.changes.isEmpty() && dry.fallbacks.isEmpty(), dry.toString())
        assertEquals(source, file.readText())
    }

    @Test fun conditionalRegistrationDoesNotAbsorbOtherActions() {
        val source = guarded()
        for (alternative in listOf(
            "$registration else return;",
            registration.replace("true", "false"),
            registration.replace("true", "event.includeClient()"),
            registration.replace("gen.addProvider", "next.addProvider"),
            registration.replace("event.includeServer()", "event.includeClient()"),
            registration.replace("event.includeServer()", "other.includeServer()"),
            registration.replace("gen.addProvider", "{ gen.addProvider") + " }",
            registration.replace("gen.addProvider", "/* keep */ gen.addProvider"),
            registration.replace("gen.addProvider", "\n            gen.addProvider"),
        )) blocked(source.replace(registration, alternative))
    }

    @Test fun conditionalRegistrationRequiresClosedOwnersAndUnshadowedCapture() {
        val source = guarded()
        for (name in listOf("dataFormat", "resourceFormat", "packDescription")) {
            blocked(source.replace(Regex("\\bgen\\b"), name))
        }
        blocked(source.replace("output", "captured").replace(Regex("\\bgen\\b"), "output"))
        blocked(source.replace("static DataGenerator next;", "static class PackMetadataSection {}"))
        blocked(source.replace("        PackMetadataGenerator meta", "        Object copy = output;\n        PackMetadataGenerator meta"))
        root.resolve("build.gradle").writeText(root.resolve("build.gradle").readText() +
            "sourceSets.main.java.srcDir 'build/generated'\n")
        blocked(source)
        val original = guarded()
        java("Peer", "package net.minecraft.data; class DataGenerator {}")
        blocked(original)
    }

    private fun mixedLauncher(extra: String = ""): Path {
        model()
        val start = "        PackMetadataGenerator meta"
        val client = "        gen.addProvider(event.includeClient(), new NativeModel(output, files));\n"
        return java("Register", guarded().replace(start, client + extra + start))
    }

    @Test fun guardedMetadataSeesTheProjectedModelRegistration() {
        val file = mixedLauncher()
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192ModelProvidersDatagen, Forge1192PackMetadata, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(0, dry.totalSkipped)
        assertEquals(listOf(2, 1, 0), dry.passResults.map { it.changeCount })
        assertEquals(RuleOutcome("forge1192-native-pack-metadata", true, 1, 0, 0, 0),
            dry.passResults[1].ruleOutcomes().single())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val text = file.readText()
        assertTrue("gen.addProvider(event.includeClient(), new NativeModel(gen, files));" in text)
        assertEquals(1, text.lines().count { it.trim() == registration })
        assertTrue("gen.getOutputFolder()" in text && "PackOutput" !in text)
    }

    @Test fun mixedMetadataDoesNotDropAnUnrelatedReader() {
        val file = mixedLauncher("        Object copy = output;\n")
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192ModelProvidersDatagen, Forge1192PackMetadata, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(listOf(2, 0, 0), dry.passResults.map { it.changeCount })
        assertEquals(listOf(0, 1, 1), dry.passResults.map { it.errorCount })
        assertTrue("single-use conditional metadata output" in dry.passResults[1].errors.single())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        assertEquals(before.getValue(file).replace("new NativeModel(output, files)", "new NativeModel(gen, files)"),
            file.readText())
    }

    @Test fun metadataNeverTrustsMissingDuplicateOrStalePlans() {
        val file = mixedLauncher()
        val original = file.readText()
        val plan = Forge1192ModelProvidersDatagen.analyze(root)
        assertEquals(2, plan.changeCount)
        val pass = Forge1192PackMetadata
        for (bad in listOf(
            emptyList(), listOf(plan, plan), listOf(plan.copy(passName = pass.name)),
            listOf(plan.copy(changes = plan.changes.filter { it.file == file })),
            listOf(plan.copy(changes = plan.changes.map { it.copy(after = "unverified") }))
        )) {
            val dry = pass.analyze(root, bad)
            assertTrue(dry.errorCount > 0 && dry.changes.isEmpty(), dry.toString())
        }
        assertEquals(original, file.readText())
        val changed = original.replace("gen.addProvider(event.includeClient()", "gen = next; gen.addProvider(event.includeClient()")
        file.writeText(changed)
        val stale = pass.analyze(root, listOf(plan))
        assertTrue(stale.errorCount > 0 && stale.changes.isEmpty())
        assertEquals(changed, file.readText())
    }

    @Test fun metadataRechecksAllEarlierOwnersInPhaseOrder() {
        val (file, owners) = shared()
        val lines = file.readText().lines().filter { "gen.addProvider(" in it }.joinToString("\n")
        val start = "        PackMetadataGenerator meta"
        file.writeText(guarded().replace(start, lines + "\n" + start))
        val passes = owners + listOf(Forge1192PackMetadata, Forge1192DataProviders)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(listOf(2, 2, 2, 1, 0), dry.passResults.map { it.changeCount })
        val prior = dry.passResults.take(owners.size)
        assertTrue(Forge1192PackMetadata.analyze(root, prior.reversed()).errorCount > 0)
        assertTrue(Forge1192PackMetadata.analyze(root, prior.dropLast(1)).errorCount > 0)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        assertTrue("PackOutput" !in file.readText() && registration in file.readText())
    }

    private fun guardAll(source: String, declaration: String = "PackMetadataGenerator meta"): String {
        val start = source.indexOf("        $declaration")
        val end = source.indexOf(registration) + registration.length
        val body = source.substring(start, end).replace(registration, "gen.addProvider(true, meta);")
            .lines().joinToString("\n") { "    $it" }
        return source.replaceRange(start, end, "        if (event.includeServer()) {\n$body\n        }")
    }

    @Test fun serverBlockGuardsConstructionAndTheSameNativeWriter() {
        val registerOnly = guarded()
        val source = guardAll(registerOnly)
        val file = java("Register", source)
        val passes = listOf(Forge1192PackMetadata, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(listOf(1, 0), dry.passResults.map { it.changeCount })
        assertEquals(RuleOutcome("forge1192-native-pack-metadata", true, 1, 0, 0, 0),
            dry.passResults.first().ruleOutcomes().single())
        assertEquals(source, file.readText())
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val text = file.readText()
        val order = listOf("if (event.includeServer()) {", "new net.minecraft.data.DataProvider()",
            "dataFormat =", "packDescription = Component.literal", "resourceFormat =",
            "() -> gen.getOutputFolder()", "gen.addProvider(true, meta);\n        }\n    }").map { text.indexOf(it) }
        assertTrue(order.first() >= 0 && order.zipWithNext().all { (a, b) -> a < b }, text)
        assertTrue("PackOutput" !in text && "PackMetadataGenerator" !in text)
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)

        // Compare the entire emitted file, not just the condition or the final call.
        file.writeText(registerOnly)
        assertEquals(1, Forge1192PackMetadata.apply(root).changeCount)
        assertEquals(guardAll(file.readText(), "net.minecraft.data.DataProvider meta"), text)
    }

    @Test fun serverBlockRetainsEarlierClientRegistrationInBothModes() {
        model()
        val client = "gen.addProvider(event.includeClient(), new NativeModel(output, files));"
        val source = guardAll(guarded()).replace("if (event.includeServer())", "$client\n        if (event.includeServer())")
        val file = java("Register", source)
        val passes = listOf(Forge1192ModelProvidersDatagen, Forge1192PackMetadata, Forge1192DataProviders)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(listOf(2, 1, 0), dry.passResults.map { it.changeCount })
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val text = file.readText()
        val edge = "new NativeModel(gen, files));\n        if (event.includeServer()) {\n" +
            "            net.minecraft.data.DataProvider meta"
        assertTrue(edge in text && "PackOutput" !in text)
    }

    @Test fun serverBlockDoesNotEraseElseActionsOrUnknownExpressions() {
        val source = guardAll(guarded())
        val call = "gen.addProvider(true, meta);"
        for (bad in listOf(
            source.replace("        }\n    }", "        } else {\n            throw new IllegalStateException(\"server data disabled\");\n        }\n    }"),
            source.replace("event.includeServer()", "event.includeClient()"),
            source.replace("event.includeServer()", "other.includeServer()"),
            source.replace(call, "gen.addProvider(false, meta);"),
            source.replace(call, "next.addProvider(true, meta);"),
            source.replace(call, "if (event.includeServer()) $call"),
            source.replace(call, "notifyUser();\n            $call"),
            source.replace(call, "$call // keep"),
            source.replace("Map<PackType, Integer> formats", "@Keep Map<PackType, Integer> formats"),
            source.replace("new PackMetadataSection(", "owner().new PackMetadataSection("),
            source.replace("        }\n    }", "        }\n        notifyUser();\n    }")
        )) {
            assertTrue(bad != source)
            blocked(bad)
        }
    }

    @Test fun serverBlockPreservesRootAndSingleUseProofs() {
        val source = guardAll(guarded())
        val gate = "if (event.includeServer()) {"
        for (edit in listOf("gen = next;", "output = next.getPackOutput();", "event = null;")) {
            held(Forge1192PackMetadata, source.replace(gate, "$edit\n        $gate"))
        }
        blocked(source.replace(gate, "Object extra = output;\n        $gate"))
        blocked(source.replace(Regex("\\bgen\\b"), "resourceFormat"))
        blocked(source.replace("static DataGenerator next;", "static class PackMetadataSection {}"))
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'build/generated'\n")
        blocked(source)
    }

    private fun inferredItem(): String {
        defaultBuild()
        model()
        return launcher.replace("import net.minecraft.data.PackOutput;\n", "")
            .replace("PackOutput output =", "var output =")
    }

    private fun inferredBlocked(source: String, pass: Pass = Forge1192ModelProvidersDatagen) {
        java("Register", source)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = pass.analyze(root)
        assertEquals(dry, pass.apply(root))
        assertTrue(dry.changes.isEmpty() && dry.fallbacks.isEmpty() &&
            (dry.errorCount > 0 || dry.refusals.isNotEmpty()), dry.toString())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun inferredPackOutputMovesTheConstructorAndItsOnlyUseTogether() {
        val source = inferredItem()
        val file = java("Register", source)
        val provider = root.resolve("src/main/java/sample/NativeModel.java")
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192ModelProvidersDatagen, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount })
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        assertEquals(source.replace("var output = gen.getPackOutput();", "")
            .replace("new NativeModel(output, files)", "new NativeModel(gen, files)"), file.readText())
        assertEquals(before.getValue(provider).replace("PackOutput", "DataGenerator"), provider.readText())
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
    }

    @Test fun inferredOutputBindsToDeclarationsNotNames() {
        val source = inferredItem().replace(" event)", " request)").replace("event.get", "request.get")
            .replace("event.include", "request.include").replace(Regex("\\bgen\\b"), "producer")
            .replace(Regex("\\boutput\\b"), "pack").replace(Regex("\\bfiles\\b"), "assets")
        val file = java("Register", source)
        val pass = Forge1192ModelProvidersDatagen
        val plan = pass.analyze(root)
        assertEquals(2, plan.changeCount, plan.toString())
        assertEquals(plan, pass.apply(root))
        assertEquals(source.replace("var pack = producer.getPackOutput();", "")
            .replace("new NativeModel(pack, assets)", "new NativeModel(producer, assets)"), file.readText())
    }

    @Test fun inferredOutputCannotLeaveAnAliasOrDelayedReadWithoutAPackImport() {
        val source = inferredItem()
        val call = "gen.addProvider(event.includeClient(), new NativeModel(output, files));"
        for (read in listOf(
            "Object extra = output;",
            "java.util.function.Supplier<String> name = output::toString;",
            "Runnable later = () -> output.toString();",
            "var second = gen.getPackOutput();"
        )) inferredBlocked(source.replace(call, "$read\n        $call"))
        inferredBlocked(source.replace("var output =", "var output = /* preserve */"))
        inferredBlocked(source.replace("gen.getPackOutput()", "next.getPackOutput()"))
        inferredBlocked(source.replace("gen.getPackOutput()", "pick(gen.getPackOutput())"))
    }

    @Test fun inferredOutputCannotBypassOriginalOrderingAndCaptureProofs() {
        val source = inferredItem()
        val call = "gen.addProvider(event.includeClient(), new NativeModel(output, files));"
        for (edit in listOf("gen = next;", "(output) = next.getPackOutput();", "event = null;",
            "files = event.getExistingFileHelper();")) {
            held(Forge1192ModelProvidersDatagen, source.replace(call, "$edit\n        $call"))
        }
        held(Forge1192ModelProvidersDatagen, source.replace(call, "Runnable later = () -> { $call };"))
    }

    @Test fun inferredOutputRequiresTheVerifiedDefaultLayoutAndActualSdkOwners() {
        val source = inferredItem()
        inferredBlocked(source.replace("class Register {", "class Register extends Peer {"))
        inferredBlocked(source.replace("static DataGenerator next;", "static class NativeModel {}"))
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'build/generated'\n")
        inferredBlocked(source)
        defaultBuild()
        java("Peer", "package net.minecraft.data; class DataGenerator {}")
        inferredBlocked(source)
    }

    private fun ownerModel(member: String): Path {
        val file = model()
        file.writeText(file.readText().replace("    @Override", "    $member\n    @Override"))
        return file
    }

    @Test fun samePackageGeneratorCannotChangeTheProviderReturnType() {
        val inferred = inferredItem()
        java("DataGenerator", "package sample;\n\npublic final class DataGenerator {}")
        ownerModel("public static DataGenerator originalOwner() { return new sample.DataGenerator(); }")
        val passes = listOf(Forge1192ModelProvidersDatagen, Forge1192DataProviders)
        for (text in listOf(launcher, inferred)) {
            java("Register", text)
            val before = Forge1192DatagenSourcePass.readSources(root)
            val dry = Pipeline(passes, dryRun = true).run(root)
            assertEquals(listOf(0, 0), dry.passResults.map { it.changeCount })
            assertTrue("preserve existing DataGenerator bindings" in dry.passResults.first().errors.single())
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        }
    }

    @Test fun generatorOwnersIncludeMemberReferencesNestedAndStaticScopes() {
        val source = inferredItem()
        java("DataGenerator", """
            package sample;
            public final class DataGenerator {
                static final int ID = 1;
                static int id() { return ID; }
                static final class View {}
            }
        """)
        java("Register", source)
        for (member in listOf(
            "private DataGenerator.View view;",
            "private int id = DataGenerator.ID;",
            "private int id() { return DataGenerator.id(); }",
            "private java.util.function.IntSupplier id = DataGenerator::id;",
            "private java.util.List<DataGenerator> data;",
            "private static class DataGenerator {}",
            "private <DataGenerator> void keep(DataGenerator original) {}"
        )) {
            ownerModel(member)
            val before = Forge1192DatagenSourcePass.readSources(root)
            val pass = Forge1192ModelProvidersDatagen
            val dry = pass.analyze(root)
            assertTrue("preserve existing DataGenerator bindings" in dry.errors.single())
            assertEquals(dry, pass.apply(root))
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        }
    }

    @Test fun qualifiedProjectTypeAndUnrelatedIdentifiersRetainTheirMeaning() {
        val inferred = inferredItem()
        val peer = java("DataGenerator", "package sample; public final class DataGenerator {}")
        val member = "public static sample.DataGenerator DataGenerator() { return new sample.DataGenerator(); }"
        for (text in listOf(launcher, inferred)) {
            java("Register", text)
            val provider = ownerModel(member)
            val pass = Forge1192ModelProvidersDatagen
            val before = provider.readText()
            val dry = pass.analyze(root)
            assertEquals(2, dry.changeCount, dry.toString())
            assertEquals(dry, pass.apply(root))
            assertEquals(before.replace("PackOutput", "DataGenerator"), provider.readText())
            assertTrue(member in provider.readText())
            assertEquals("package sample; public final class DataGenerator {}", peer.readText())
        }
    }

    private fun siblingProviders(short: Set<String>): Map<Path, String> {
        fun provider(name: String, text: String) {
            val owner = if (name in short) "DataGenerator" else "sample.DataGenerator"
            java(name, text.replace("public static sample.DataGenerator originalOwner()",
                "public static $owner originalOwner()"))
        }
        java("DataGenerator", """
            package sample;

            public final class DataGenerator {}

        """)
        java("Register", """
            package sample;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.PackOutput;
            import net.minecraft.core.HolderLookup;
            import java.util.concurrent.CompletableFuture;
            import net.minecraftforge.common.data.ExistingFileHelper;
            import net.minecraftforge.data.event.GatherDataEvent;
            public final class Register {
                static DataGenerator next;
                static void gather(GatherDataEvent event) {
                    DataGenerator gen = event.getGenerator();
                    PackOutput output = gen.getPackOutput();
                    ExistingFileHelper files = event.getExistingFileHelper();
                    CompletableFuture<HolderLookup.Provider> lookup = event.getLookupProvider();
                    gen.addProvider(event.includeClient(), new Sounds(output, files));
                    gen.addProvider(event.includeServer(), new WaterTags(output, lookup, files));
                    gen.addProvider(event.includeServer(), new Loot(output));
                }
            }
        """)
        provider("Sounds", """
            package sample;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.common.data.SoundDefinitionsProvider;
            import net.minecraftforge.common.data.ExistingFileHelper;
            public final class Sounds extends SoundDefinitionsProvider {
                public Sounds(PackOutput output, ExistingFileHelper helper) { super(output, "sample", helper); }
                public static sample.DataGenerator originalOwner() { return new sample.DataGenerator(); }
                @Override public void registerSounds() {
                    add("migration", definition().with(sound("sample:migration")));
                }
            }
        """)
        provider("WaterTags", """
            package sample;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.tags.FluidTagsProvider;
            import net.minecraft.core.HolderLookup;
            import java.util.concurrent.CompletableFuture;
            import net.minecraftforge.common.data.ExistingFileHelper;
            import net.minecraft.tags.FluidTags;
            import net.minecraft.world.level.material.Fluids;
            public final class WaterTags extends FluidTagsProvider {
                public WaterTags(PackOutput output, CompletableFuture<HolderLookup.Provider> lookup, ExistingFileHelper helper) {
                    super(output, lookup, "sample", helper);
                }
                public static sample.DataGenerator originalOwner() { return new sample.DataGenerator(); }
                @Override protected void addTags(HolderLookup.Provider unused) {
                    this.tag(FluidTags.WATER).add(Fluids.WATER);
                }
            }
        """)
        provider("Loot", """
            package sample;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.common.data.GlobalLootModifierProvider;
            public final class Loot extends GlobalLootModifierProvider {
                private int rounds;
                public Loot(PackOutput output) { super(output, "sample"); }
                public static sample.DataGenerator originalOwner() { return new sample.DataGenerator(); }
                @Override protected void start() { rounds = Math.addExact(rounds, 1); }
            }
        """)
        return Forge1192DatagenSourcePass.readSources(root)
    }

    private val siblings = listOf(Forge1192SoundDefinitionsDatagen, Forge1192BuiltinTagsDatagen,
        Forge1192LootModifierDatagen, Forge1192DataProviders)

    @Test fun qualifiedProjectReturnTypesSurviveAllThreeNativeRegistrations() {
        val before = siblingProviders(emptySet())
        val dry = Pipeline(siblings, dryRun = true).run(root)
        assertEquals(listOf(2, 2, 2, 0), dry.passResults.map { it.changeCount })
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(siblings).run(root).passResults)
        val after = Forge1192DatagenSourcePass.readSources(root)
        for ((file, source) in before) {
            val result = after.getValue(file)
            when (file.fileName.toString()) {
                "DataGenerator.java" -> assertEquals(source, result)
                "Register.java" -> {
                    assertEquals(listOf("event.includeClient()", "event.includeServer()", "event.includeServer()"),
                        result.lines().filter { "gen.addProvider(" in it }
                            .map { it.substringAfter("gen.addProvider(").substringBefore(",") })
                    for (call in listOf("new Sounds(gen, files)", "new WaterTags(gen, files)", "new Loot(gen)"))
                        assertTrue(call in result)
                    assertTrue("PackOutput" !in result && "HolderLookup" !in result)
                }
                else -> {
                    assertTrue("import net.minecraft.data.DataGenerator;" in result)
                    assertTrue(source.lines().single { "originalOwner()" in it } in result.lines())
                    assertTrue("PackOutput" !in result)
                }
            }
        }
    }

    @Test fun siblingProviderImportsCannotRebindTheSamePackageReturnType() {
        val before = siblingProviders(setOf("Sounds", "WaterTags", "Loot"))
        val dry = Pipeline(siblings, dryRun = true).run(root)
        assertEquals(0, dry.totalChanges)
        for (pass in dry.passResults.take(3))
            assertTrue("preserve existing DataGenerator bindings" in pass.errors.single())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(siblings).run(root).passResults)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun aHeldReaderKeepsItsOwnConstructorCallAndSharedOutputBinding() {
        val providers = listOf("Sounds", "WaterTags", "Loot")
        for ((index, name) in providers.withIndex()) {
            val before = siblingProviders(setOf(name))
            val dry = Pipeline(siblings, dryRun = true).run(root)
            assertTrue("preserve existing DataGenerator bindings" in dry.passResults[index].errors.single())
            assertEquals(0, dry.passResults[index].changeCount)
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry.passResults, Pipeline(siblings).run(root).passResults)
            val after = Forge1192DatagenSourcePass.readSources(root)
            val file = root.resolve("src/main/java/sample/$name.java")
            val launcher = file.resolveSibling("Register.java")
            assertEquals(before.getValue(file), after.getValue(file))
            val source = before.getValue(launcher)
            val result = after.getValue(launcher)
            for (line in source.lines().filter {
                "import net.minecraft.data.PackOutput;" in it || "PackOutput output =" in it ||
                    "new $name(output" in it || (name == "WaterTags" && "event.getLookupProvider()" in it)
            }) assertTrue(line in result.lines(), line)
        }
    }

    private fun extraReader(statement: String): Path {
        siblingProviders(emptySet())
        val file = root.resolve("src/main/java/sample/Register.java")
        val before = "        gen.addProvider(event.includeClient()"
        file.writeText(file.readText().replace(before, "        $statement\n$before"))
        return file
    }

    @Test fun methodReferenceRetainsOutputUntilTheResidualProviderCheck() {
        val reader = "java.util.function.Supplier<String> retained = output::toString;"
        val file = extraReader(reader)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = Pipeline(siblings, dryRun = true).run(root)
        assertEquals(listOf(2, 2, 2, 0), dry.passResults.map { it.changeCount })
        assertEquals(listOf(0, 0, 0, 1), dry.passResults.map { it.errorCount })
        assertTrue("all PackOutput uses" in dry.passResults.last().errors.single())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(siblings).run(root).passResults)
        val result = file.readText()
        assertTrue("import net.minecraft.data.PackOutput;" in result)
        assertTrue("PackOutput output = gen.getPackOutput();" in result)
        assertTrue(reader in result && "getLookupProvider" !in result)
    }

    @Test fun typedOutputMethodReferencesSurviveEveryPossibleLastReader() {
        val reader = "java.util.function.Supplier<String> retained = output::toString;"
        for ((index, name) in listOf("Sounds", "WaterTags", "Loot").withIndex()) {
            val file = extraReader(reader)
            file.writeText(file.readText().lines().filterNot {
                "gen.addProvider(" in it && "new $name(" !in it
            }.joinToString("\n"))
            val pass = siblings[index]
            val dry = pass.analyze(root)
            assertEquals(2, dry.changeCount)
            assertEquals(dry, pass.apply(root))
            val result = file.readText()
            assertTrue("PackOutput output = gen.getPackOutput();" in result && reader in result)
        }
        model()
        val direct = "gen.addProvider(event.includeClient()"
        val file = java("Register", launcher.replace(direct, "$reader\n        $direct"))
        assertEquals(2, Forge1192ModelProvidersDatagen.apply(root).changeCount)
        assertTrue("PackOutput output = gen.getPackOutput();" in file.readText() && reader in file.readText())
    }

    @Test fun lookupConsumersCannotDisappearWithTheCallbackOrTheLocal() {
        val reader = "java.util.function.Supplier<?> later = lookup::join;"
        val file = extraReader(reader)
        val pass = Forge1192BuiltinTagsDatagen
        val dry = pass.analyze(root)
        assertEquals(2, dry.changeCount)
        assertEquals(dry, pass.apply(root))
        assertTrue("lookup = event.getLookupProvider();" in file.readText())
        assertTrue(reader in file.readText() && "new WaterTags(gen, files)" in file.readText())

        siblingProviders(emptySet())
        val tags = file.resolveSibling("WaterTags.java")
        tags.writeText(tags.readText().replace("this.tag", "java.util.function.Supplier<String> later = unused::toString;\n        this.tag"))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val refusal = pass.analyze(root)
        assertEquals(0, refusal.changeCount)
        assertTrue("native callback does not consume its lookup" in refusal.errors.single())
        assertEquals(refusal, pass.apply(root))
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun metadataProjectionDoesNotLoseAnOutputMethodReference() {
        val file = mixedLauncher("        java.util.function.Supplier<String> later = output::toString;\n")
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192ModelProvidersDatagen, Forge1192PackMetadata, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(listOf(2, 0, 0), dry.passResults.map { it.changeCount })
        assertTrue("single-use conditional metadata output" in dry.passResults[1].errors.single())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        assertEquals(before.getValue(file).replace("new NativeModel(output, files)", "new NativeModel(gen, files)"),
            file.readText())
    }

    @Test fun unrelatedMethodReferenceDoesNotKeepADeadOutput() {
        val reader = "java.util.function.Function<String,String> trim = String::trim;"
        val file = extraReader(reader)
        val dry = Pipeline(siblings, dryRun = true).run(root)
        assertEquals(0, dry.totalErrors)
        assertEquals(6, dry.totalChanges)
        assertEquals(dry.passResults, Pipeline(siblings).run(root).passResults)
        assertTrue("PackOutput" !in file.readText() && reader in file.readText())
    }

    private fun nativeClientProvider(locale: Boolean): Pair<Path, String> {
        defaultBuild()
        val provider = if (locale) java("Labels", """
            package sample;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.common.data.LanguageProvider;

            public final class Labels extends LanguageProvider {
                public Labels(PackOutput root) {
                    super(root, "sample", "en_us");
                }

                @Override
                protected void addTranslations() {
                    add("label.sample.assembly", "Assembly");
                }
            }
        """) else java("StateSheets", """
            package sample;
            import net.minecraft.data.PackOutput;
            import net.minecraft.world.level.block.Blocks;
            import net.minecraftforge.client.model.generators.BlockStateProvider;
            import net.minecraftforge.common.data.ExistingFileHelper;

            public final class StateSheets extends BlockStateProvider {
                public StateSheets(PackOutput root, ExistingFileHelper helper) {
                    super(root, "sample", helper);
                }

                @Override
                protected void registerStatesAndModels() {
                    simpleBlock(Blocks.BLACKSTONE);
                }
            }
        """)
        val code = if (locale) """
            package sample;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.data.event.GatherDataEvent;

            public final class Register {
                static void gather(GatherDataEvent request) {
                    DataGenerator producer = request.getGenerator();
                    PackOutput pack = producer.getPackOutput();
                    producer.addProvider(request.includeClient(), new Labels(pack));
                }
            }
        """ else """
            package sample;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.common.data.ExistingFileHelper;
            import net.minecraftforge.data.event.GatherDataEvent;

            public final class Register {
                static void gather(GatherDataEvent request) {
                    DataGenerator producer = request.getGenerator();
                    PackOutput pack = producer.getPackOutput();
                    ExistingFileHelper assets = request.getExistingFileHelper();
                    producer.addProvider(request.includeClient(), new StateSheets(pack, assets));
                }
            }
        """
        return provider to code.trimIndent()
    }

    private fun inferredClient(declared: String) = declared.replace("import net.minecraft.data.PackOutput;", "")
        .replace("PackOutput pack =", "var pack =")

    private fun sameNativeClientOutput(locale: Boolean) {
        val (provider, declared) = nativeClientProvider(locale)
        val original = provider.readText()
        val inferred = inferredClient(declared)
        val passes = listOf(Forge1192ModelProvidersDatagen, Forge1192DataProviders)
        fun migrate(code: String): Map<Path, String> {
            provider.writeText(original)
            val file = java("Register", code)
            val before = Forge1192DatagenSourcePass.readSources(root)
            val dry = Pipeline(passes, dryRun = true).run(root)
            assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount })
            assertEquals(0, dry.totalErrors, dry.toString())
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
            assertEquals(original.replace("PackOutput", "DataGenerator"), provider.readText())
            val expected = inferred.replace("var pack = producer.getPackOutput();", "")
                .replace("new Labels(pack)", "new Labels(producer)")
                .replace("new StateSheets(pack, assets)", "new StateSheets(producer, assets)")
            assertEquals(expected, file.readText())
            assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
            return Forge1192DatagenSourcePass.readSources(root)
        }
        assertEquals(migrate(declared), migrate(inferred))
    }

    @Test fun blockStateInferredRootMatchesTheExistingTypedConstructorAndGate() {
        sameNativeClientOutput(false)
    }

    @Test fun languageInferredRootKeepsNamespaceLocaleAndAuthoredTranslations() {
        sameNativeClientOutput(true)
    }

    private fun closedClientProvider(locale: Boolean) {
        val (provider, declared) = nativeClientProvider(locale)
        val inferred = inferredClient(declared)
        val call = "        producer.addProvider("
        val extra = "        java.util.function.Supplier<String> retained = pack::toString;"
        inferredBlocked(inferred.replace(call, "$extra\n$call"))
        inferredBlocked(inferred.replace(call, "        Object more = pack;\n$call"))
        inferredBlocked(inferred.replace("producer.getPackOutput()", "request.getGenerator().getPackOutput()"))
        inferredBlocked(inferred.replace("class Register {", "class Register extends Parent {"))
        inferredBlocked(inferred.replace("var pack =", "var pack = /* keep */"))
        held(Forge1192ModelProvidersDatagen,
            inferred.replace(call, "        producer = request.getGenerator();\n$call"))
        if (locale) {
            provider.writeText(provider.readText().replace("    @Override", "    public void run(Runnable r) { r.run(); }\n    @Override"))
            inferredBlocked(inferred)
        } else {
            held(Forge1192ModelProvidersDatagen,
                inferred.replace(call, "        assets = request.getExistingFileHelper();\n$call"))
            provider.writeText(provider.readText().replace("\"sample\"", "namespace()")
                .replace("    @Override", "    private static String namespace() { return \"sample\"; }\n    @Override"))
            inferredBlocked(inferred)
        }
    }

    @Test fun blockStateInferredRootNeedsOneReaderAndAStableHelper() {
        closedClientProvider(false)
    }

    @Test fun languageInferredRootCannotAbsorbAnotherReaderOrRunMethod() {
        closedClientProvider(true)
    }

    private fun rejectReplacedProviderOwner(locale: Boolean) {
        val (_, declared) = nativeClientProvider(locale)
        val inferred = inferredClient(declared)
        java("Peer", if (locale) "package net.minecraftforge.common.data; class LanguageProvider {}"
            else "package net.minecraftforge.client.model.generators; class BlockStateProvider {}")
        inferredBlocked(inferred)
    }

    @Test fun declaredSourceBlockStateProviderIsNotAnSdkAncestor() {
        rejectReplacedProviderOwner(false)
    }

    @Test fun declaredSourceLanguageProviderIsNotAnSdkAncestor() {
        rejectReplacedProviderOwner(true)
    }

    private val stateCall = "        producer.addProvider(request.includeClient(), new StateSheets(pack, assets));"
    private val labelCall = "        producer.addProvider(request.includeClient(), new Labels(pack));"
    private val itemCall = "        producer.addProvider(request.includeClient(), new NativeModel(pack, assets));"

    private fun sharedLauncher(withItems: Boolean, infer: Boolean): String {
        val (_, declared) = nativeClientProvider(false)
        nativeClientProvider(true)
        val calls = mutableListOf(stateCall, labelCall)
        if (withItems) {
            model()
            calls += itemCall
        }
        val source = declared.replace(stateCall, calls.joinToString("\n"))
        return if (infer) inferredClient(source) else source
    }

    private fun sameClientGroup(withItems: Boolean) {
        fun move(infer: Boolean): Map<Path, String> {
            val source = sharedLauncher(withItems, infer)
            val file = java("Register", source)
            val before = Forge1192DatagenSourcePass.readSources(root)
            val count = if (withItems) 3 else 2
            assertEquals(count + 1, before.size)
            val passes = listOf(Forge1192ModelProvidersDatagen, Forge1192DataProviders)
            val preview = Pipeline(passes, dryRun = true).run(root)
            assertEquals(listOf(2 * count, 0), preview.passResults.map { it.changeCount })
            assertEquals(0, preview.totalErrors, preview.toString())
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(preview.passResults, Pipeline(passes).run(root).passResults)
            val launch = inferredClient(source).replace("var pack = producer.getPackOutput();", "")
                .replace("(pack, assets)", "(producer, assets)").replace("Labels(pack)", "Labels(producer)")
            val expected = before.mapValues { (path, code) ->
                if (path == file) launch else code.replace("PackOutput", "DataGenerator")
            }
            assertEquals(expected, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
            return expected
        }
        assertEquals(move(false), move(true))
    }

    @Test fun stateAndLanguageShareExactlyTheSameRootAndGates() {
        sameClientGroup(false)
    }

    @Test fun threeDistinctWritersKeepRegistrationOrderAndUseOneDeclaration() {
        sameClientGroup(true)
    }

    @Test fun aReferenceOrUnclaimedReaderHoldsEveryConstructor() {
        val launch = sharedLauncher(true, true)
        val extra = "        java.util.function.Supplier<String> retained = pack::toString;"
        inferredBlocked(launch.replace(itemCall, "$extra\n$itemCall"))
        inferredBlocked(launch.replace(itemCall, "        Object retained = pack;\n$itemCall"))
        inferredBlocked(launch.replace(labelCall, "        java.util.Objects.requireNonNull(pack);\n$labelCall"))
        inferredBlocked(launch.replace(labelCall, "        if (request.includeClient()) {\n    $labelCall\n        }"))
    }

    @Test fun distinctCapturesOrAnUnstableInputDoNotMoveAnyProvider() {
        val launch = sharedLauncher(true, true)
        val second = "        var otherPack = producer.getPackOutput();"
        inferredBlocked(launch.replace(labelCall, "$second\n" + labelCall.replace("Labels(pack)", "Labels(otherPack)")))
        inferredBlocked(launch.replace("Labels(pack)", "Labels(null)"))
        for (change in listOf("assets = request.getExistingFileHelper();", "producer = request.getGenerator();")) {
            held(Forge1192ModelProvidersDatagen, launch.replace(itemCall, "        $change\n$itemCall"))
        }
    }

    @Test fun anotherWriterOfTheSameKindNeedsAnIndependentCacheProof() {
        val launch = sharedLauncher(false, true)
        val state = root.resolve("src/main/java/sample/StateSheets.java").readText()
        java("SecondSheets", state.replace("StateSheets", "SecondSheets"))
        val more = stateCall.replace("StateSheets", "SecondSheets")
        inferredBlocked(launch.replace(stateCall, "$stateCall\n$more"))
    }

    @Test fun sameSpellingInAnotherLauncherCannotSatisfyTheSharedBinding() {
        val launch = sharedLauncher(false, true)
        val extra = "        java.util.function.Supplier<String> retained = pack::toString;"
        val other = launch.replace("class Register", "class Other").replace(stateCall, extra)
        java("Other", other)
        inferredBlocked(launch.replace(labelCall, extra))
    }

    private val soundLauncher = """
        package sample;
        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.PackOutput;
        import net.minecraftforge.common.data.ExistingFileHelper;
        import net.minecraftforge.data.event.GatherDataEvent;

        public final class Register {
            static void gather(GatherDataEvent request) {
                DataGenerator producer = request.getGenerator();
                PackOutput pack = producer.getPackOutput();
                ExistingFileHelper assets = request.getExistingFileHelper();
                producer.addProvider(request.includeClient(), new Chimes(pack, assets));
            }
        }
    """.trimIndent()

    private fun chimes(): Path {
        defaultBuild()
        return java("Chimes", """
            package sample;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.common.data.SoundDefinitionsProvider;
            import net.minecraftforge.common.data.ExistingFileHelper;
            public final class Chimes extends SoundDefinitionsProvider {
                public Chimes(PackOutput output, ExistingFileHelper helper) { super(output, "sample", helper); }
                @Override public void registerSounds() {
                    add("chime", definition().with(sound("sample:chime")));
                }
            }
        """)
    }

    @Test fun soundWriterKeepsDefinitionsAndTheExactTypedOutput() {
        val inferred = inferredClient(soundLauncher)
        val passes = listOf(Forge1192SoundDefinitionsDatagen, Forge1192DataProviders)
        fun move(source: String): Map<Path, String> {
            val writer = chimes()
            val file = java("Register", source)
            val before = Forge1192DatagenSourcePass.readSources(root)
            val dry = Pipeline(passes, dryRun = true).run(root)
            assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount })
            assertEquals(0, dry.totalErrors, dry.toString())
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
            assertEquals(before.getValue(writer).replace("PackOutput", "DataGenerator"), writer.readText())
            assertEquals(inferred.replace("var pack = producer.getPackOutput();", "")
                .replace("new Chimes(pack, assets)", "new Chimes(producer, assets)"), file.readText())
            assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
            return Forge1192DatagenSourcePass.readSources(root)
        }
        assertEquals(move(soundLauncher), move(inferred))
    }

    @Test fun anInferredSoundRootNeedsAnUnsharedNativeLauncher() {
        chimes()
        val launch = inferredClient(soundLauncher)
        val call = "        producer.addProvider("
        val extra = "        java.util.function.Supplier<String> retained = pack::toString;"
        val pass = Forge1192SoundDefinitionsDatagen
        for (reader in listOf(extra, "        Object other = pack;", "        var other = producer.getPackOutput();"))
            inferredBlocked(launch.replace(call, "$reader\n$call"), pass)
        for (write in listOf("assets = request.getExistingFileHelper();", "producer = request.getGenerator();"))
            held(pass, launch.replace(call, "        $write\n$call"))
        inferredBlocked(launch.replace("class Register {", "class Register extends Peer {"), pass)
        inferredBlocked(launch.replace("var pack =", "var pack = /* keep */"), pass)
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'build/generated'\n")
        inferredBlocked(launch, pass)
    }

    @Test fun inferredSoundRegistrationNeedsTheOriginalFinalWriter() {
        val file = chimes()
        val original = file.readText()
        val launch = inferredClient(soundLauncher)
        val pass = Forge1192SoundDefinitionsDatagen
        for (source in listOf(
            original.replace("public final class Chimes", "public class Chimes"),
            original.replace("    @Override", "    public void run(Runnable r) { r.run(); }\n    @Override"),
            original.replace("\"sample\"", "namespace()")
                .replace("    @Override", "    private static String namespace() { return \"sample\"; }\n    @Override")
        )) {
            file.writeText(source)
            inferredBlocked(launch, pass)
        }
    }

    @Test fun aDeclaredSoundOwnerDoesNotQualifyAsTheSdk() {
        val writer = chimes()
        val original = writer.readText()
        val pass = Forge1192SoundDefinitionsDatagen
        val launch = inferredClient(soundLauncher)
        java("DataGenerator", "package sample; public class DataGenerator {}")
        val extra = "    public static DataGenerator existing() { return new sample.DataGenerator(); }"
        writer.writeText(original.replace("    @Override", "$extra\n    @Override"))
        inferredBlocked(launch, pass)

        writer.writeText(original)
        java("Peer", "package net.minecraftforge.common.data; class SoundDefinitionsProvider {}")
        inferredBlocked(launch, pass)
    }

    private fun inferInputs(source: String, generator: Boolean, helper: Boolean): String {
        var inferred = source
        if (generator) inferred = inferred.replace("import net.minecraft.data.DataGenerator;\n", "")
            .replace("DataGenerator producer =", "var producer =")
        if (helper) inferred = inferred.replace("import net.minecraftforge.common.data.ExistingFileHelper;\n", "")
            .replace("ExistingFileHelper assets =", "var assets =")
        return inferred
    }

    private fun preservesEventInputs(source: String, pass: Pass, writers: Int) {
        val launcher = java("Register", source)
        val before = Forge1192DatagenSourcePass.readSources(root)
        assertEquals(writers + 1, before.size)
        val passes = listOf(pass, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(listOf(writers * 2, 0), dry.passResults.map { it.changeCount })
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val after = before.mapValues { (file, code) ->
            if (file != launcher) code.replace("PackOutput", "DataGenerator")
            else source.replace("var pack = producer.getPackOutput();", "")
                .replace("(pack, assets)", "(producer, assets)").replace("Labels(pack)", "Labels(producer)")
        }
        assertEquals(after, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
    }

    @Test fun eachEventInputCanBeInferredIndependently() {
        for (inferGenerator in listOf(false, true)) {
            val source = inferInputs(sharedLauncher(false, true), inferGenerator, !inferGenerator)
            preservesEventInputs(source, Forge1192ModelProvidersDatagen, 2)
        }
    }

    @Test fun threeWritersUseTheSameOriginalInferredInputs() {
        val source = inferInputs(sharedLauncher(true, true), true, true)
        preservesEventInputs(source, Forge1192ModelProvidersDatagen, 3)
    }

    @Test fun aLanguageWriterNeverNeedsAnInventedHelper() {
        val (_, declared) = nativeClientProvider(true)
        val source = inferInputs(inferredClient(declared), true, false)
        preservesEventInputs(source, Forge1192ModelProvidersDatagen, 1)
    }

    @Test fun aSoundWriterKeepsTheActualInferredHelper() {
        chimes()
        val source = inferInputs(inferredClient(soundLauncher), true, true)
        preservesEventInputs(source, Forge1192SoundDefinitionsDatagen, 1)
    }

    @Test fun inferenceDoesNotProveAliasesWritesOrRetainedRoots() {
        val source = inferInputs(sharedLauncher(true, true), true, true)
        for (input in listOf("var producer = request.getGenerator();", "var assets = request.getExistingFileHelper();")) {
            val alias = "GatherDataEvent original = request;\n        " + input.replace("request.", "original.")
            inferredBlocked(source.replace(input, alias))
        }
        val retained = "        java.util.function.Supplier<String> retained = pack::toString;"
        inferredBlocked(source.replace(itemCall, "$retained\n$itemCall"))
        for (change in listOf("producer = request.getGenerator();", "assets = request.getExistingFileHelper();", "request = null;"))
            held(Forge1192ModelProvidersDatagen, source.replace(stateCall, "        $change\n$stateCall"))
        inferredBlocked(source.replace("request.getExistingFileHelper()", "other()"))
        inferredBlocked(source.replace("request.getGenerator()", "other()"))
    }

    @Test fun explicitAndInferredInputsStillNeedGenuineSdkOwners() {
        val source = sharedLauncher(true, true)
        val generator = inferInputs(source, true, false)
        val helper = inferInputs(source, false, true)
        inferredBlocked(generator.replace("import net.minecraftforge.common.data.ExistingFileHelper;\n", ""))
        inferredBlocked(helper.replace("import net.minecraft.data.DataGenerator;\n", ""))
        val inferred = inferInputs(source, true, true)
        inferredBlocked(inferred.replace("import net.minecraftforge.data.event.GatherDataEvent;", "import sample.GatherDataEvent;"))
        java("Peer", "package net.minecraftforge.common.data; class ExistingFileHelper {}")
        inferredBlocked(inferred)
    }

    private fun withReference(source: String, declaration: String): String {
        val call = "        producer.addProvider("
        require(call in source)
        return source.replaceFirst(call, "        $declaration\n$call")
    }

    private fun getterHeld(source: String, pass: Pass = Forge1192ModelProvidersDatagen) {
        val file = java("Register", source)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = pass.analyze(root)
        assertEquals(dry, pass.apply(root))
        assertTrue(dry.changes.isEmpty() && dry.fallbacks.isEmpty() && dry.refusals.isEmpty())
        assertTrue(dry.errors.single().endsWith("(unmigrated getPackOutput method reference): $file"))
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    private val boundGetter = "java.util.function.Supplier<?> later = producer::getPackOutput;"
    private val unboundGetter = "java.util.function.Function<DataGenerator, ?> later = DataGenerator::getPackOutput;"

    @Test fun typedAndInferredOutputsKeepTheOriginalBoundGetter() {
        val (_, source) = nativeClientProvider(true)
        for (text in listOf(source, inferredClient(source), inferInputs(inferredClient(source), true, false))) {
            val capture = withReference(text, boundGetter)
            getterHeld(capture)
            getterHeld(capture.replace("producer", "originalGenerator"))
            getterHeld(capture.replace("producer::", "(producer)::"))
        }
    }

    @Test fun importedGeneratorGetterKeepsTheWholeProviderGraph() {
        for (inferred in listOf(false, true))
            getterHeld(withReference(sharedLauncher(true, inferred), unboundGetter))
    }

    @Test fun delayedGeneratorReadHoldsTheSoundRegistrationToo() {
        chimes()
        for (text in listOf(soundLauncher, inferredClient(soundLauncher)))
            for (getter in listOf(boundGetter, unboundGetter))
                getterHeld(withReference(text, getter), Forge1192SoundDefinitionsDatagen)
    }

    private fun moveWithUnrelatedGetter(sound: Boolean) {
        val (writer, source) = if (sound) chimes() to soundLauncher else nativeClientProvider(true)
        val pass = if (sound) Forge1192SoundDefinitionsDatagen else Forge1192ModelProvidersDatagen
        val mirror = java("RootMirror", "package sample; class RootMirror { Object getPackOutput() { return this; } }")
        val code = source.replace("    static void gather(", """
            |    static java.util.function.Supplier<?> reader(RootMirror producer) { return producer::getPackOutput; }
            |    static void gather(
        """.trimMargin())
        val extra = listOf("RootMirror mirror = new RootMirror();", boundGetter.replace("producer::", "mirror::"),
            unboundGetter.replace("DataGenerator", "RootMirror").replace("later", "unbound"),
            "java.util.function.Supplier<?> other = producer::toString;").joinToString("\n        ")
        val original = writer.readText()
        for (text in listOf(code, inferredClient(code))) {
            writer.writeText(original)
            val input = withReference(text, extra)
            val file = java("Register", input)
            val before = Forge1192DatagenSourcePass.readSources(root)
            val passes = listOf(pass, Forge1192DataProviders)
            val dry = Pipeline(passes, dryRun = true).run(root)
            assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount })
            assertEquals(0, dry.totalErrors, dry.toString())
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
            assertEquals(inferredClient(input).replace("var pack = producer.getPackOutput();", "")
                .replace("(pack, assets)", "(producer, assets)").replace("Labels(pack)", "Labels(producer)"), file.readText())
            assertEquals(original.replace("PackOutput", "DataGenerator"), writer.readText())
            assertEquals(before.getValue(mirror), mirror.readText())
        }
    }

    @Test fun modelGetterChecksUseTheActualMethodAndReceiver() {
        moveWithUnrelatedGetter(false)
    }

    @Test fun soundGetterChecksUseTheActualMethodAndReceiver() {
        moveWithUnrelatedGetter(true)
    }

    @Test fun anUnimportedSamePackageTypeIsNotTheGeneratorOwner() {
        val (writer, source) = nativeClientProvider(true)
        val local = java("DataGenerator", "package sample; class DataGenerator { Object getPackOutput() { return this; } }")
        val input = withReference(inferInputs(inferredClient(source), true, false), unboundGetter)
        val file = java("Register", input)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val pass = Forge1192ModelProvidersDatagen
        val dry = pass.analyze(root)
        assertEquals(2, dry.changeCount)
        assertEquals(0, dry.errorCount)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry, pass.apply(root))
        assertEquals(input.replace("var pack = producer.getPackOutput();", "")
            .replace("Labels(pack)", "Labels(producer)"), file.readText())
        assertEquals(before.getValue(writer).replace("PackOutput", "DataGenerator"), writer.readText())
        assertEquals(before.getValue(local), local.readText())
    }

    private val nativeGenerator = "net.minecraft.data.DataGenerator"
    private val qualifiedGetter = unboundGetter.replace("DataGenerator", nativeGenerator)
    private val castGetter = boundGetter.replace("producer::", "((DataGenerator) producer)::")

    @Test fun aQualifiedGeneratorDoesNotRequireAnImport() {
        val (_, source) = nativeClientProvider(true)
        val inferred = inferredClient(source)
        for (text in listOf(source, inferred, inferInputs(inferred, true, false)))
            getterHeld(withReference(text, qualifiedGetter))
    }

    @Test fun explicitGeneratorCastsSelectTheOldGetter() {
        val (_, source) = nativeClientProvider(true)
        val inferred = inferredClient(source)
        for (text in listOf(source, inferred)) {
            getterHeld(withReference(text, castGetter))
            getterHeld(withReference(text, castGetter.replace("producer)::", "(producer))::")))
        }
        getterHeld(withReference(inferInputs(inferred, true, false), castGetter.replace("DataGenerator", nativeGenerator)))
    }

    @Test fun soundLaunchersAlsoHoldQualifiedAndCastGetters() {
        chimes()
        val inferred = inferredClient(soundLauncher)
        for (text in listOf(soundLauncher, inferred, inferInputs(inferred, true, true))) {
            getterHeld(withReference(text, qualifiedGetter), Forge1192SoundDefinitionsDatagen)
            getterHeld(withReference(text, castGetter.replace("DataGenerator", nativeGenerator)),
                Forge1192SoundDefinitionsDatagen)
        }
    }

    @Test fun qualifiedAndCastNamesakesAreNotNativeGetters() {
        val (writer, source) = nativeClientProvider(true)
        val local = java("DataGenerator", "package sample; class DataGenerator { Object getPackOutput() { return this; } }")
        val extra = listOf("sample.DataGenerator mirror = new sample.DataGenerator();",
            unboundGetter.replace("DataGenerator", "sample.DataGenerator"),
            castGetter.replace("DataGenerator", "sample.DataGenerator").replace("producer", "mirror")
                .replace("later", "bound"),
            castGetter.replace("getPackOutput", "toString").replace("later", "another")
        ).joinToString("\n        ")
        val input = withReference(inferredClient(source), extra)
        val file = java("Register", input)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val pass = Forge1192ModelProvidersDatagen
        val dry = pass.analyze(root)
        assertEquals(2, dry.changeCount)
        assertEquals(0, dry.errorCount)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry, pass.apply(root))
        assertEquals(input.replace("var pack = producer.getPackOutput();", "")
            .replace("Labels(pack)", "Labels(producer)"), file.readText())
        assertEquals(before.getValue(writer).replace("PackOutput", "DataGenerator"), writer.readText())
        assertEquals(before.getValue(local), local.readText())
    }

    private val soundCall = "        producer.addProvider(request.includeClient(), new Chimes(pack, assets));"
    private val pairedLauncher = soundLauncher.replace(soundCall, "$labelCall\n$soundCall")
    private val pairedPasses = listOf(Forge1192ModelProvidersDatagen, Forge1192SoundDefinitionsDatagen, Forge1192DataProviders)

    private fun pairedProject(text: String, changeSound: (String) -> String = { it }): Path {
        nativeClientProvider(true)
        val writer = chimes()
        writer.writeText(changeSound(writer.readText()))
        return java("Register", text)
    }

    private fun pairedMove(text: String): Map<Path, String> {
        val file = pairedProject(text)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = Pipeline(pairedPasses, dryRun = true).run(root)
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(0, dry.totalSkipped)
        assertEquals(listOf(2, 2, 0), dry.passResults.map { it.changeCount })
        assertEquals(RuleOutcome("forge1192-native-model-provider", false, 2, 0, 0, 0),
            dry.passResults[0].ruleOutcomes().single())
        assertEquals(RuleOutcome("forge1192-sound-definitions-provider", false, 2, 0, 0, 0),
            dry.passResults[1].ruleOutcomes().single())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(pairedPasses).run(root).passResults)
        val expected = before.mapValues { (path, code) ->
            if (path != file) code.replace("PackOutput", "DataGenerator")
            else inferredClient(code).replace("var pack = producer.getPackOutput();", "")
                .replace("Labels(pack)", "Labels(producer)").replace("Chimes(pack, assets)", "Chimes(producer, assets)")
        }
        assertEquals(expected, Forge1192DatagenSourcePass.readSources(root))
        return expected
    }

    @Test fun sharedLanguageAndSoundUseTheSameRootAsTheTypedLaunch() {
        assertEquals(pairedMove(pairedLauncher), pairedMove(inferredClient(pairedLauncher)))
    }

    @Test fun sharedSoundCanComeFirstWithItsOwnGuardAndInferredHelper() {
        val ordered = soundLauncher.replace(soundCall, "$soundCall\n$labelCall")
            .replace("request.includeClient(), new Chimes", "request.includeServer(), new Chimes")
        pairedMove(inferInputs(inferredClient(ordered), true, true))
    }

    private fun pairedHold(text: String, changeSound: (String) -> String = { it }) {
        pairedProject(text, changeSound)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = Pipeline(pairedPasses, dryRun = true).run(root)
        assertEquals(listOf(0, 0, 0), dry.passResults.map { it.changeCount })
        assertTrue(dry.passResults.all { it.errorCount > 0 })
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(pairedPasses).run(root).passResults)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun aThirdReadKeepsBothProvidersAndTheRegistrationUnchanged() {
        val source = inferredClient(pairedLauncher)
        pairedHold(withReference(source, "java.util.function.Supplier<String> retained = pack::toString;"))
        pairedHold(withReference(source, "Object alias = pack;"))
        pairedHold(withReference(source, boundGetter))
    }

    @Test fun theSecondNativeWriterMustBeProvedBeforeTheFirstEdit() {
        val source = inferredClient(pairedLauncher)
        pairedHold(source) { it.replace("final class Chimes", "class Chimes") }
        pairedHold(source) { it.replace("super(output, \"sample\"", "super(output, \"sample\".trim()") }
        pairedHold(source.replace("new Chimes(pack, assets)", "new Chimes(pack, request.getExistingFileHelper())"))
    }

    @Test fun theSoundRegistrationCannotUseADifferentGenerator() {
        val changed = soundCall.replace("producer.", "other.")
        val source = inferredClient(pairedLauncher).replace(soundCall,
            "        DataGenerator other = request.getGenerator();\n$changed")
        pairedHold(source)
    }

    @Test fun independentSoundAnalysisCannotTrustAnUnverifiedFirstPlan() {
        val file = pairedProject(inferredClient(pairedLauncher))
        val prior = Forge1192ModelProvidersDatagen.analyze(root)
        val sound = Forge1192SoundDefinitionsDatagen
        val before = Forge1192DatagenSourcePass.readSources(root)
        assertEquals(2, prior.changeCount)
        assertEquals(2, sound.analyze(root, listOf(prior)).changeCount)
        for (bad in listOf(emptyList(), listOf(prior, prior), listOf(prior.copy(passName = sound.name)),
            listOf(prior.copy(changes = prior.changes.take(1))))) {
            val result = sound.analyze(root, bad)
            assertTrue(result.errorCount > 0 && result.changes.isEmpty())
        }
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        file.writeText(withReference(before.getValue(file), "Object retained = pack;"))
        val changed = Forge1192DatagenSourcePass.readSources(root)
        val result = sound.analyze(root, listOf(prior))
        assertTrue(result.errorCount > 0 && result.changes.isEmpty())
        assertEquals(changed, Forge1192DatagenSourcePass.readSources(root))
    }

    private fun mixedLauncher(group: Boolean, infer: Boolean): String {
        chimes()
        val declared = if (group) {
            sharedLauncher(true, false).replace(labelCall, "$soundCall\n$labelCall")
        } else {
            model()
            soundLauncher.replace(soundCall, "$soundCall\n$itemCall")
        }
        return if (infer) inferredClient(declared) else declared
    }

    private fun mixedMove(source: String, models: Int): Map<Path, String> {
        val file = java("Register", source)
        val before = Forge1192DatagenSourcePass.readSources(root)
        assertEquals(models + 2, before.size)
        val dry = Pipeline(pairedPasses, dryRun = true).run(root)
        assertEquals(listOf(2 * models, 2, 0), dry.passResults.map { it.changeCount })
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(0, dry.totalSkipped)
        assertEquals(RuleOutcome("forge1192-native-model-provider", false, 2 * models, 0, 0, 0),
            dry.passResults.first().ruleOutcomes().single())
        assertEquals(RuleOutcome("forge1192-sound-definitions-provider", false, 2, 0, 0, 0),
            dry.passResults[1].ruleOutcomes().single())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(pairedPasses).run(root).passResults)
        val expected = before.mapValues { (path, code) ->
            if (path != file) code.replace("PackOutput", "DataGenerator")
            else inferredClient(code).replace("var pack = producer.getPackOutput();", "")
                .replace("(pack, assets)", "(producer, assets)").replace("Labels(pack)", "Labels(producer)")
        }
        assertEquals(expected, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(0, Pipeline(pairedPasses, dryRun = true).run(root).totalChanges)
        return expected
    }

    @Test fun itemWriterAndSoundMatchTheTypedRootWithSoundFirst() {
        assertEquals(mixedMove(mixedLauncher(false, false), 1), mixedMove(mixedLauncher(false, true), 1))
    }

    @Test fun interleavedSoundMatchesAllThreeTypedNativeWriters() {
        assertEquals(mixedMove(mixedLauncher(true, false), 3), mixedMove(mixedLauncher(true, true), 3))
    }

    @Test fun mixedProvidersKeepEachGateAndBothInferredInputLocals() {
        val source = mixedLauncher(true, true).replace("request.includeClient(), new Chimes",
            "request.includeServer(), new Chimes")
        mixedMove(inferInputs(source, true, true), 3)
    }

    private fun mixedHold(source: String) {
        java("Register", source)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = Pipeline(pairedPasses, dryRun = true).run(root)
        assertEquals(listOf(0, 0, 0), dry.passResults.map { it.changeCount })
        assertTrue(dry.passResults.all { it.errorCount > 0 })
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(pairedPasses).run(root).passResults)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun mixedOutputReferenceCannotBeRetiredByEitherPlanner() {
        val source = mixedLauncher(true, true)
        mixedHold(withReference(source, "java.util.function.Supplier<String> retained = pack::toString;"))
        mixedHold(withReference(source, "Object alias = pack;"))
    }

    @Test fun mixedWritersRejectDistinctLocalsEvenWithMatchingGetterText() {
        val source = mixedLauncher(true, true)
        for (call in listOf(itemCall, soundCall)) {
            val moved = call.replace("producer.", "other.")
            mixedHold(source.replace(call, "        DataGenerator other = request.getGenerator();\n$moved"))
        }
    }

    @Test fun dynamicItemNamespaceCannotJoinTheInferredSoundGroup() {
        val source = mixedLauncher(false, true)
        val writer = model()
        val before = writer.readText()
        val dynamic = before.replace("\"sample\"", "\"sample\".trim()")
        assertTrue(before != dynamic)
        writer.writeText(dynamic)
        mixedHold(source)
    }

    private val lootLauncher = """
        package sample;
        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.PackOutput;
        import net.minecraftforge.data.event.GatherDataEvent;

        public final class Register {
            static void gather(GatherDataEvent request) {
                DataGenerator producer = request.getGenerator();
                PackOutput pack = producer.getPackOutput();
                producer.addProvider(request.includeServer(), new Ledger(pack));
            }
        }
    """.trimIndent()

    private fun ledger(): Path {
        defaultBuild()
        return java("Ledger", """
            package sample;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.common.data.GlobalLootModifierProvider;

            public final class Ledger extends GlobalLootModifierProvider {
                private int rounds;
                public Ledger(PackOutput target) { super(target, "sample"); }
                @Override protected void start() { rounds = Math.addExact(rounds, 1); }
            }
        """)
    }

    private fun moveLoot(text: String): Map<Path, String> {
        val writer = ledger()
        val registrationFile = java("Register", text)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192LootModifierDatagen, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(0, dry.totalSkipped)
        assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount })
        assertEquals(RuleOutcome("forge1192-loot-modifier-provider", false, 2, 0, 0, 0),
            dry.passResults.first().ruleOutcomes().single())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val after = mapOf(writer to before.getValue(writer).replace("PackOutput", "DataGenerator"),
            registrationFile to inferredClient(text).replace("var pack = producer.getPackOutput();", "")
                .replace("new Ledger(pack)", "new Ledger(producer)"))
        assertEquals(after, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
        return after
    }

    @Test fun lootWriterAndItsOriginalStartMatchTheTypedRegistration() {
        assertEquals(moveLoot(lootLauncher), moveLoot(inferredClient(lootLauncher)))
    }

    @Test fun lootWriterKeepsTheGeneratorLocalAndTheOriginalGate() {
        val text = inferInputs(inferredClient(lootLauncher), true, false)
        moveLoot(text)
        moveLoot(text.replace("request.includeServer()", "false"))
    }

    @Test fun lootWriterRejectsExistingNativeGetterReferences() {
        ledger()
        val pass = Forge1192LootModifierDatagen
        for (source in listOf(lootLauncher, inferredClient(lootLauncher))) {
            for (ref in listOf(boundGetter, unboundGetter, qualifiedGetter, castGetter))
                getterHeld(withReference(source, ref), pass)
        }
        getterHeld(withReference(inferInputs(inferredClient(lootLauncher), true, false), boundGetter), pass)
    }

    @Test fun aProjectGetterOrOtherNativeMethodIsNotTheOutputGetter() {
        val other = lootLauncher.replace("    static void gather",
            "    static Object getPackOutput() { return \"own\"; }\n    static void gather")
        moveLoot(withReference(other, boundGetter.replace("producer::", "Register::")))
        moveLoot(withReference(inferredClient(lootLauncher), boundGetter.replace("getPackOutput", "toString")))
    }

    @Test fun everyRemainingLootOutputReadMustBeAccountedFor() {
        ledger()
        val text = inferredClient(lootLauncher)
        for (extra in listOf("java.util.function.Supplier<String> later = pack::toString;",
            "Object alias = pack;", "Object other = producer.getPackOutput();",
            "producer = request.getGenerator();"))
            inferredBlocked(withReference(text, extra), Forge1192LootModifierDatagen)
    }

    @Test fun theInferredLootWriterCannotReplaceAnAuthoredSchedulerOrCacheKey() {
        val file = ledger()
        val original = file.readText()
        val source = inferredClient(lootLauncher)
        val overrides = listOf(
            "@Override public String getName() { return \"custom\"; }",
            "@Override public java.util.concurrent.CompletableFuture<?> run(net.minecraft.data.CachedOutput cache)" +
                " { return super.run(cache); }",
            "static Ledger copy() { return new Ledger(null); }")
        for (member in overrides) {
            file.writeText(original.replace("private int rounds;", "private int rounds;\n    $member"))
            inferredBlocked(source, Forge1192LootModifierDatagen)
        }
    }

    @Test fun theInferredLootWriterNeedsOneFinalOwnerAndALiteralDomain() {
        val file = ledger()
        val original = file.readText()
        for (changed in listOf(original.replace("final class", "class"),
            original.replace("\"sample\"", "\"sample\".trim()"),
            original.replace("\"sample\"", "\"not a domain\""))) {
            assertTrue(changed != original)
            file.writeText(changed)
            inferredBlocked(inferredClient(lootLauncher), Forge1192LootModifierDatagen)
        }
    }

    @Test fun theInferredLootWriterNeedsTheClosedLauncherAndCapture() {
        ledger()
        val pass = Forge1192LootModifierDatagen
        val text = inferredClient(lootLauncher)
        inferredBlocked(text.replace("var pack =", "var pack = /* retain */"), pass)
        inferredBlocked(text.replace("new Ledger(pack)", "new Ledger(producer.getPackOutput())"), pass)
        inferredBlocked(text.replace("request.includeServer()", "Boolean.TRUE"), pass)
        root.resolve("build.gradle").writeText("sourceSets.main.java.srcDir 'build/generated'\n")
        inferredBlocked(text, pass)
    }

    private val serverCall = "        producer.addProvider(request.includeServer(), new Ledger(pack));"
    private val typedGroup = soundLauncher.replace(soundCall, "$serverCall\n$soundCall\n$labelCall")
        .replace("    static void gather",
            "    static Object getPackOutput() { return \"own\"; }\n    static void gather")

    private fun checkTypedGetter(text: String, blocked: Boolean) {
        val file = pairedProject(text)
        ledger()
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192ModelProvidersDatagen, Forge1192SoundDefinitionsDatagen,
            Forge1192LootModifierDatagen, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        if (blocked) {
            assertEquals(listOf(0, 0, 0, 0), dry.passResults.map { it.changeCount })
            for (owner in dry.passResults.take(3))
                assertTrue(owner.errors.single().endsWith("(unmigrated getPackOutput invocation): $file"))
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        } else {
            assertEquals(0, dry.totalErrors, dry.toString())
            assertEquals(0, dry.totalSkipped)
            assertEquals(listOf(2, 2, 2, 0), dry.passResults.map { it.changeCount })
            val expected = before.mapValues { (path, code) ->
                if (path != file) code.replace("PackOutput", "DataGenerator")
                else inferredClient(code).replace("var pack = producer.getPackOutput();", "")
                    .replace("Labels(pack)", "Labels(producer)").replace("Chimes(pack, assets)", "Chimes(producer, assets)")
                    .replace("Ledger(pack)", "Ledger(producer)")
            }
            assertEquals(expected, Forge1192DatagenSourcePass.readSources(root))
        }
    }

    @Test fun identicalSecondInvocationCannotRetireWithTheInitializer() {
        checkTypedGetter(withReference(typedGroup, "Object snapshot = producer.getPackOutput();"), true)
        checkTypedGetter(typedGroup.replace(serverCall, "$serverCall\n        ((producer)).getPackOutput();"), true)
    }

    @Test fun generatorCastsHoldEveryTypedWriterBeforeEdits() {
        for (type in listOf("DataGenerator", nativeGenerator))
            checkTypedGetter(withReference(typedGroup, "Object snapshot = (($type) producer).getPackOutput();"), true)
    }

    @Test fun deferredOrConditionalOutputCallsAreNotDiscarded() {
        checkTypedGetter(withReference(typedGroup, "if (request.includeClient()) producer.getPackOutput();"), true)
        checkTypedGetter(withReference(typedGroup,
            "java.util.function.Supplier<?> read = () -> producer.getPackOutput();"), true)
    }

    @Test fun primaryOutputAndProjectGetterRetainTheOriginalRegistrationOrder() {
        checkTypedGetter(typedGroup, false)
        checkTypedGetter(withReference(typedGroup, "Object snapshot = Register.getPackOutput();"), false)
    }

    @Test fun aFieldBeforeTheLocalAndAnotherMethodDoNotBindToTheGenerator() {
        val text = typedGroup.replace("    static Object getPackOutput()",
            "    static Register producer = new Register();\n" +
                "    static Object read(Register producer) { return producer.getPackOutput(); }\n" +
                "    Object getPackOutput()")
            .replace("        DataGenerator producer =",
                "        Object previous = producer.getPackOutput();\n        DataGenerator producer =")
        checkTypedGetter(text, false)
    }

    @Test fun aCastToAPeerAndOtherGeneratorCallsStayInPlace() {
        val text = typedGroup.replace("    static Object getPackOutput()", "    Object getPackOutput()")
        checkTypedGetter(withReference(text,
            "Object peer = ((Register) new Register()).getPackOutput();\n        producer.toString();"), false)
    }

    private fun fluidWriter() = java("WaterTags", """
        package sample;
        import net.minecraft.data.PackOutput;
        import net.minecraft.data.tags.FluidTagsProvider;
        import net.minecraft.core.HolderLookup;
        import java.util.concurrent.CompletableFuture;
        import net.minecraftforge.common.data.ExistingFileHelper;
        import net.minecraft.tags.FluidTags;
        import net.minecraft.world.level.material.Fluids;
        public final class WaterTags extends FluidTagsProvider {
            public WaterTags(PackOutput output, CompletableFuture<HolderLookup.Provider> lookup, ExistingFileHelper helper) {
                super(output, lookup, "sample", helper);
            }
            @Override protected void addTags(HolderLookup.Provider unused) {
                this.tag(FluidTags.WATER).add(Fluids.WATER);
            }
        }
    """)

    private fun tagsAndMetadata(reads: List<String>, rejectGetter: String? = null) {
        val tags = fluidWriter()
        val handlers = guardAll(guarded())
            .replace("import net.minecraft.data.DataGenerator;",
                "import net.minecraft.data.DataGenerator;\nimport net.minecraft.core.HolderLookup;\n" +
                    "import java.util.concurrent.CompletableFuture;")
            .replace("    static void gather",
                "    static Object getPackOutput() { return \"peer\"; }\n    static void gather")
        val block = "        if (event.includeServer()) {"
        val lookup = "        CompletableFuture<HolderLookup.Provider> lookup = event.getLookupProvider();\n"
        val call = "        gen.addProvider(event.includeServer(), new WaterTags(output, lookup, files));\n"
        val extra = reads.joinToString("") { "        $it\n" }
        val file = java("Register", handlers.replace(block, lookup + extra + call + block))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192BuiltinTagsDatagen, Forge1192PackMetadata, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        if (rejectGetter != null) {
            assertEquals(listOf(0, 0, 0), dry.passResults.map { it.changeCount })
            for (owner in dry.passResults.take(2))
                assertTrue(owner.errors.single().endsWith("(unmigrated getPackOutput $rejectGetter): $file"))
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            return
        }
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(0, dry.totalSkipped)
        assertEquals(listOf(2, 1, 0), dry.passResults.map { it.changeCount })
        assertEquals(RuleOutcome("forge1192-native-pack-metadata", true, 1, 0, 0, 0),
            dry.passResults[1].ruleOutcomes().single())
        val result = file.readText()
        val order = listOf("gen.addProvider(event.includeServer(), new WaterTags(gen, files));", block,
            "new net.minecraft.data.DataProvider()", "gen.addProvider(true, meta);").map { result.indexOf(it) }
        assertTrue(order.first() >= 0 && order.zipWithNext().all { (a, b) -> a < b }, result)
        assertTrue("PackOutput output =" !in result && "HolderLookup" !in result)
        for (statement in reads) assertTrue(statement in result)
        assertTrue("this.tag(FluidTags.WATER).add(Fluids.WATER);" in tags.readText())
    }

    @Test fun tagsThenConditionalMetadataCanStillRetireOneOutput() {
        tagsAndMetadata(emptyList())
    }

    @Test fun projectCallsAndReferencesSurviveBothNativePlanners() {
        tagsAndMetadata(listOf("Object snapshot = Register.getPackOutput();",
            "java.util.function.Supplier<?> later = Register::getPackOutput;"))
    }

    @Test fun tagAndMetadataPlannersHoldAdditionalSdkCallsBeforeWriting() {
        for (scope in listOf("gen", "((gen))", "((DataGenerator) gen)", "(($nativeGenerator) gen)"))
            tagsAndMetadata(listOf("Object snapshot = $scope.getPackOutput();"), "invocation")
    }

    @Test fun tagAndMetadataPlannersHoldBoundAndQualifiedReferences() {
        tagsAndMetadata(listOf("java.util.function.Supplier<?> snapshot = gen::getPackOutput;"), "method reference")
        tagsAndMetadata(listOf("java.util.function.Function<DataGenerator, ?> snapshot = $nativeGenerator::getPackOutput;"),
            "method reference")
    }

    @Test fun unguardedMetadataAlsoChecksTheOriginalGenerator() {
        val start = "        PackMetadataGenerator meta"
        val source = guarded().replace(registration, "gen.addProvider(true, meta);")
        val pass = Forge1192PackMetadata
        val file = java("Register", source.replace(start, "        Object snapshot = gen.getPackOutput();\n$start"))
        val before = file.readText()
        val dry = pass.analyze(root)
        assertTrue(dry.errors.single().endsWith("(unmigrated getPackOutput invocation): $file"))
        assertEquals(dry, pass.apply(root))
        assertEquals(before, file.readText())
    }

    @Test fun everyWriterInTheSiblingGraphRejectsAnUnmigratedReference() {
        val file = extraReader("java.util.function.Supplier<?> later = gen::getPackOutput;")
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = Pipeline(siblings, dryRun = true).run(root)
        assertEquals(listOf(0, 0, 0, 0), dry.passResults.map { it.changeCount })
        for (owner in dry.passResults.take(3))
            assertTrue(owner.errors.single().endsWith("(unmigrated getPackOutput method reference): $file"))
        assertEquals(dry.passResults, Pipeline(siblings).run(root).passResults)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    private val typedFluid = """
        package sample;
        import net.minecraft.data.DataGenerator;
        import net.minecraft.core.HolderLookup;
        import java.util.concurrent.CompletableFuture;
        import net.minecraft.data.PackOutput;
        import net.minecraftforge.common.data.ExistingFileHelper;
        import net.minecraftforge.data.event.GatherDataEvent;
        public final class Register {
            static void gather(GatherDataEvent event) {
                DataGenerator gen = event.getGenerator();
                PackOutput output = gen.getPackOutput();
                ExistingFileHelper files = event.getExistingFileHelper();
                CompletableFuture<HolderLookup.Provider> lookup = event.getLookupProvider();
                gen.addProvider(event.includeServer(), new WaterTags(output, lookup, files));
            }
        }
    """.trimIndent()
    private val shortFluid = typedFluid.replace("import net.minecraft.data.PackOutput;", "")
        .replace("PackOutput output =", "var output =")

    private fun moveFluid(source: String): Map<Path, String> {
        defaultBuild()
        val writer = fluidWriter()
        val registrationFile = java("Register", source)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192BuiltinTagsDatagen, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount })
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(0, dry.totalSkipped)
        assertEquals(RuleOutcome("forge1192-builtin-tags", false, 2, 0, 0, 0),
            dry.passResults.first().ruleOutcomes().single())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val after = Forge1192DatagenSourcePass.readSources(root)
        val tags = after.getValue(writer)
        assertTrue("super(output, \"sample\", helper);" in tags && "protected void addTags()" in tags)
        assertTrue("this.tag(FluidTags.WATER).add(Fluids.WATER);" in tags)
        val launch = after.getValue(registrationFile)
        assertTrue("getPackOutput" !in launch && "getLookupProvider" !in launch)
        assertTrue("gen.addProvider(event.includeServer(), new WaterTags(gen, files));" in launch)
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
        return after
    }

    @Test fun inferredFluidTagsMatchTheTypedRegistrationByteForByte() {
        assertEquals(moveFluid(typedFluid), moveFluid(shortFluid))
    }

    @Test fun retainedFluidLookupCannotBeDeletedOrHidden() {
        defaultBuild()
        fluidWriter()
        val anchor = "        gen.addProvider("
        for (read in listOf("java.util.function.Supplier<?> later = lookup::join;", "Object later = lookup;",
            "Object second = event.getLookupProvider();", "Object extra = CompletableFuture.completedFuture(0);",
            "java.util.function.Supplier<?> other = event::getLookupProvider;"))
            inferredBlocked(shortFluid.replace(anchor, "        $read\n$anchor"), Forge1192BuiltinTagsDatagen)
    }

    @Test fun inferredFluidCaptureRejectsAnotherGetterOrAnEscapingRoot() {
        defaultBuild()
        fluidWriter()
        val anchor = "        gen.addProvider("
        for (use in listOf("Object later = output;", "java.util.function.Supplier<?> captured = output::toString;",
            "java.util.function.Supplier<?> second = gen::getPackOutput;", "Object other = gen.getPackOutput();",
            "gen = event.getGenerator();", "lookup = event.getLookupProvider();"))
            inferredBlocked(shortFluid.replace(anchor, "        $use\n$anchor"), Forge1192BuiltinTagsDatagen)
    }

    @Test fun inferredFluidWriterMustRemainClosedWithItsOriginalNamespace() {
        defaultBuild()
        val writer = fluidWriter()
        val original = writer.readText()
        val callback = "    @Override"
        for (variant in listOf(
            original.replace("public final class WaterTags", "public class WaterTags"),
            original.replace(callback, "    public void run(Runnable task) { task.run(); }\n$callback"),
            original.replace("\"sample\"", "namespace()")
                .replace(callback, "    private static String namespace() { return \"sample\"; }\n$callback"),
            original.replace(callback, "    private final Object pending = CompletableFuture.completedFuture(0);\n$callback"),
            original.replace("this.tag(", "unused.toString(); this.tag(")
        )) {
            writer.writeText(variant)
            inferredBlocked(shortFluid, Forge1192BuiltinTagsDatagen)
        }
    }

    @Test fun inferredFluidRootDoesNotGuessOwnersOrCompanionTypes() {
        defaultBuild()
        fluidWriter()
        val pass = Forge1192BuiltinTagsDatagen
        for (variant in listOf(
            shortFluid.replace("DataGenerator gen =", "var gen ="),
            shortFluid.replace("ExistingFileHelper files =", "var files ="),
            shortFluid.replace("CompletableFuture<HolderLookup.Provider> lookup =", "var lookup ="),
            shortFluid.replace("var output =", "var output = /* keep */"),
            shortFluid.replace("class Register {", "class Register extends Peer {")
        )) inferredBlocked(variant, pass)
        root.resolve("build.gradle").writeText("sourceSets.main.java.srcDir 'build/generated'\n")
        inferredBlocked(shortFluid, pass)
    }

    @Test fun theInferredTagWriterDoesNotAssumeAnImportedSdkTypeIsStock() {
        defaultBuild()
        fluidWriter()
        val replacement = root.resolve("src/main/java/net/minecraft/data/tags/FluidTagsProvider.java")
        replacement.parent.createDirectories()
        replacement.writeText("package net.minecraft.data.tags; public class FluidTagsProvider {}")
        inferredBlocked(shortFluid, Forge1192BuiltinTagsDatagen)
    }

    private val measuredEvent = """
        package sample;
        import net.minecraftforge.data.event.GatherDataEvent;
        import net.minecraft.data.DataGenerator;
        import net.minecraftforge.fml.ModContainer;
        import net.minecraftforge.common.data.ExistingFileHelper;
        public final class MeasuredEvent extends GatherDataEvent {
            private int reads;
            public MeasuredEvent(ModContainer owner, DataGenerator generator, DataGeneratorConfig config, ExistingFileHelper files) {
                super(owner, generator, config, files);
            }
            @Override public java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider() {
                reads++;
                return super.getLookupProvider();
            }
            public int registerAndCount() {
                Register.gather(this);
                return reads;
            }
        }
    """.trimIndent()

    private fun observedLookup(source: String, event: String) {
        defaultBuild()
        fluidWriter()
        java("MeasuredEvent", event)
        val file = java("Register", source)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val pass = Forge1192BuiltinTagsDatagen
        val dry = pass.analyze(root)
        assertEquals(dry, pass.apply(root))
        assertTrue(dry.changes.isEmpty() && dry.fallbacks.isEmpty())
        val reason = dry.errors.single()
        assertTrue("preserve event lookup dispatch" in reason && "getLookupProvider()" in reason &&
            reason.endsWith(": $file"), reason)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun retiringTheLookupCannotDiscardAPublicEventOverride() {
        for (source in listOf(typedFluid, shortFluid)) observedLookup(source, measuredEvent)
    }

    @Test fun aOneArgumentEventOverloadIsNotTheLookupGetter() {
        val overload = measuredEvent.replace(
            "    @Override public java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider() {\n        reads++;\n        return super.getLookupProvider();\n    }",
            "    public int getLookupProvider(int start) {\n        reads++;\n        return reads + start;\n    }")
        val event = java("MeasuredEvent", overload)
        assertEquals(moveFluid(typedFluid), moveFluid(shortFluid))
        assertEquals(overload, event.readText())
    }

    @Test fun inheritedEventDispatchIsCheckedBeyondTheImmediateParent() {
        val derived = measuredEvent.replace("extends GatherDataEvent", "extends Forwarder") + "\n" + """
            class Forwarder extends GatherDataEvent {
                Forwarder(ModContainer owner, DataGenerator generator, DataGeneratorConfig config, ExistingFileHelper files) {
                    super(owner, generator, config, files);
                }
            }
        """.trimIndent()
        observedLookup(shortFluid, derived)
    }

    @Test fun anonymousEventOverridesAreObservableToo() {
        observedLookup(typedFluid, """
            package sample;
            import net.minecraftforge.data.event.GatherDataEvent;
            public final class MeasuredEvent {
                private int reads;
                void register(net.minecraftforge.fml.ModContainer owner, net.minecraft.data.DataGenerator generator,
                        GatherDataEvent.DataGeneratorConfig config, net.minecraftforge.common.data.ExistingFileHelper files) {
                    Register.gather(new GatherDataEvent(owner, generator, config, files) {
                        @Override public java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider() {
                            reads++;
                            return super.getLookupProvider();
                        }
                    });
                }
            }
        """.trimIndent())
    }

    @Test fun unrelatedZeroArgumentGettersDoNotBlockStaticFluidTags() {
        val observer = java("MeasuredEvent", """
            package sample;
            class Source { Object getLookupProvider() { return "local"; } }
            public final class MeasuredEvent extends Source {
                @Override Object getLookupProvider() { return super.getLookupProvider(); }
            }
        """)
        val original = observer.readText()
        assertEquals(moveFluid(typedFluid), moveFluid(shortFluid))
        assertEquals(original, observer.readText())
    }

    private fun retainedFuture(receiver: String, blocked: Boolean) {
        defaultBuild()
        fluidWriter()
        val peer = java("LookupSource", """
            package sample;
            public final class LookupSource {
                public LookupSource getLookupProvider() { return this; }
                public String join() { return "local"; }
            }
        """)
        val local = "var peer = new LookupSource().getLookupProvider();"
        val reader = "java.util.function.Supplier<?> later = $receiver::join;"
        val file = java("Register", typedFluid.replace("gen.addProvider(", "$local\n        $reader\n        gen.addProvider("))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val stages = listOf(Forge1192BuiltinTagsDatagen, Forge1192DataProviders)
        val dry = Pipeline(stages, dryRun = true).run(root)
        assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount })
        assertEquals(listOf(0, if (blocked) 1 else 0), dry.passResults.map { it.errorCount })
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(stages).run(root).passResults)
        assertEquals(before.getValue(peer), peer.readText())
        val launch = file.readText()
        assertTrue("PackOutput" !in launch && local in launch && reader in launch)
        assertTrue("gen.addProvider(event.includeServer(), new WaterTags(gen, files));" in launch)
        assertEquals(blocked, "lookup = event.getLookupProvider();" in launch)
        val after = Forge1192DatagenSourcePass.readSources(root)
        val check = Forge1192DataProviders.analyze(root)
        assertEquals(dry.passResults.last().errors, check.errors)
        if (blocked) {
            val reason = check.errors.single()
            assertTrue("GatherDataEvent.getLookupProvider() is unavailable" in reason &&
                reason.endsWith("): $file"), reason)
        }
        assertEquals(check, Forge1192DataProviders.apply(root))
        assertEquals(after, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun theTerminalProviderCheckReportsAnAuthoredLookupReader() {
        retainedFuture("lookup", true)
    }

    @Test fun theTerminalProviderCheckLeavesAnUnrelatedLookupGetterAlone() {
        retainedFuture("peer", false)
    }

    @Test fun retainedLookupIsVisibleAfterAnotherWriterRetiresTheLastOutput() {
        defaultBuild()
        val reader = "java.util.function.Supplier<?> later = lookup::join;"
        val file = extraReader(reader)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = Pipeline(siblings, dryRun = true).run(root)
        assertEquals(listOf(2, 2, 2, 0), dry.passResults.map { it.changeCount })
        assertEquals(listOf(0, 0, 0, 1), dry.passResults.map { it.errorCount })
        assertTrue("GatherDataEvent.getLookupProvider() is unavailable" in dry.passResults.last().errors.single())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(siblings).run(root).passResults)
        assertTrue("PackOutput" !in file.readText() && reader in file.readText() &&
            "lookup = event.getLookupProvider();" in file.readText())
    }

    private val typedResidual = """
        package sample;
        import net.minecraft.core.HolderLookup;
        import java.util.concurrent.CompletableFuture;
        import net.minecraftforge.data.event.GatherDataEvent;
        public final class Launcher {
            static void inspect(GatherDataEvent data) {
                CompletableFuture<HolderLookup.Provider> retained = data.getLookupProvider();
            }
        }
    """.trimIndent()

    @Test fun theRetainedReceiverIsAnActualEventNotJustAGetterName() {
        defaultBuild()
        val pass = Forge1192DataProviders
        val file = java("Launcher", typedResidual)
        assertEquals(1, pass.analyze(root).errorCount)
        for (variant in listOf(
            typedResidual.replace("data.getLookupProvider()", "peer.getLookupProvider()")
                .replace("static void inspect", "static LookupSource peer;\n    static void inspect"),
            typedResidual.replace("import net.minecraftforge.data.event.GatherDataEvent;", "import sample.peer.GatherDataEvent;"),
            typedResidual.replace("static void inspect", "static <GatherDataEvent> void inspect"),
            typedResidual.replace("getLookupProvider()", "getLookupProvider(1)")
        )) {
            file.writeText(variant)
            val dry = pass.analyze(root)
            assertTrue(dry.changes.isEmpty() && dry.errors.isEmpty())
            assertEquals(dry, pass.apply(root))
            assertEquals(variant, file.readText())
        }
    }

    @Test fun aProjectEventOwnerDoesNotReceiveTheStockLookupDiagnostic() {
        defaultBuild()
        java("Launcher", typedResidual)
        val event = root.resolve("src/main/java/net/minecraftforge/data/event/GatherDataEvent.java")
        event.parent.createDirectories()
        event.writeText("package net.minecraftforge.data.event; public class GatherDataEvent {}")
        val before = Forge1192DatagenSourcePass.readSources(root)
        val pass = Forge1192DataProviders
        val dry = pass.analyze(root)
        assertTrue(dry.changes.isEmpty() && dry.errors.isEmpty())
        assertEquals(dry, pass.apply(root))
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    private val inferredPair = shortFluid
        .replace("import net.minecraft.core.HolderLookup;", "")
        .replace("import java.util.concurrent.CompletableFuture;", "")
        .replace("CompletableFuture<HolderLookup.Provider> lookup =", "var lookup =")

    private fun inferRemaining(source: String) = source
        .replace("import net.minecraft.data.DataGenerator;", "")
        .replace("import net.minecraftforge.common.data.ExistingFileHelper;", "")
        .replace("DataGenerator gen =", "var gen =")
        .replace("ExistingFileHelper files =", "var files =")

    @Test fun inferredLookupAndOutputMatchTheExplicitLookupExactly() {
        assertEquals(moveFluid(shortFluid), moveFluid(inferredPair))
    }

    @Test fun inferredLauncherRetainsBothExistingAccessorsInPlace() {
        val explicit = moveFluid(inferredPair)
        val caller = root.resolve("src/main/java/sample/Register.java")
        val wanted = inferRemaining(explicit.getValue(caller))
        assertTrue("var gen = event.getGenerator();" in wanted &&
            "var files = event.getExistingFileHelper();" in wanted)
        assertEquals(explicit + (caller to wanted), moveFluid(inferRemaining(inferredPair)))
    }

    @Test fun inferredFutureCannotHaveASecondReaderOrAnEscapingReference() {
        defaultBuild()
        fluidWriter()
        val anchor = "        gen.addProvider("
        for (source in listOf(inferredPair, inferRemaining(inferredPair))) {
            for (read in listOf("java.util.function.Supplier<?> later = lookup::join;",
                "Object copy = lookup;", "Object second = event.getLookupProvider();",
                "java.util.function.Supplier<?> later = event::getLookupProvider;")) {
                inferredBlocked(source.replace(anchor, "        $read\n$anchor"), Forge1192BuiltinTagsDatagen)
            }
        }
    }

    @Test fun inferredFutureDoesNotEraseVirtualLookupEffects() {
        for (source in listOf(inferredPair, inferRemaining(inferredPair))) observedLookup(source, measuredEvent)
    }

    @Test fun inferredPairDoesNotGuessMixedImportsOrHelperProvenance() {
        defaultBuild()
        fluidWriter()
        for (variant in listOf(
            "import net.minecraft.core.HolderLookup;",
            "import java.util.concurrent.CompletableFuture;",
            "import another.HolderLookup;"
        )) inferredBlocked(inferredPair.replace("package sample;", "package sample;\n$variant"), Forge1192BuiltinTagsDatagen)
        for (mixed in listOf(
            inferredPair.replace("import net.minecraft.data.DataGenerator;", "").replace("DataGenerator gen =", "var gen ="),
            inferredPair.replace("import net.minecraftforge.common.data.ExistingFileHelper;", "")
                .replace("ExistingFileHelper files =", "var files ="),
            inferRemaining(inferredPair).replace("event.getExistingFileHelper()", "other.getExistingFileHelper()"),
            inferRemaining(inferredPair).replace("event.getGenerator()", "other.getGenerator()")
        )) inferredBlocked(mixed, Forge1192BuiltinTagsDatagen)
    }

    @Test fun inferredLookupNeedsADirectUnmodifiedLocalAndAnInferredOutput() {
        defaultBuild()
        fluidWriter()
        for (variant in listOf(
            inferredPair.replace("var lookup =", "var lookup = /* retain */"),
            inferredPair.replace("event.getLookupProvider()", "select(event.getLookupProvider())"),
            inferredPair.replace("var lookup =", "final var lookup ="),
            inferredPair.replace("var output =", "PackOutput output =")
                .replace("package sample;", "package sample;\nimport net.minecraft.data.PackOutput;")
        )) inferredBlocked(variant, Forge1192BuiltinTagsDatagen)
    }

    @Test fun allInferredStillRejectsOtherOutputReadsOrReassignments() {
        defaultBuild()
        fluidWriter()
        val anchor = "        gen.addProvider("
        for (use in listOf("Object extra = gen.getPackOutput();",
            "java.util.function.Supplier<?> after = gen::getPackOutput;",
            "Object other = output;", "gen = event.getGenerator();", "files = event.getExistingFileHelper();")) {
            inferredBlocked(inferRemaining(inferredPair).replace(anchor, "        $use\n$anchor"),
                Forge1192BuiltinTagsDatagen)
        }
    }

    @Test fun inferredPairsNeedTheOriginalLayoutAndARealEventType() {
        defaultBuild()
        fluidWriter()
        val pass = Forge1192BuiltinTagsDatagen
        val custom = root.resolve("build.gradle")
        val normal = custom.readText()
        custom.writeText("sourceSets.main.java.srcDir 'build/generated'\n")
        inferredBlocked(inferredPair, pass)
        custom.writeText(normal)
        val event = root.resolve("src/main/java/net/minecraftforge/data/event/GatherDataEvent.java")
        event.parent.createDirectories()
        event.writeText("package net.minecraftforge.data.event; public class GatherDataEvent {}")
        inferredBlocked(inferRemaining(inferredPair), pass)
    }

    private val ambientWriter = """
        package sample;
        import net.minecraft.data.PackOutput;
        import net.minecraft.data.tags.EntityTypeTagsProvider;
        import net.minecraft.core.HolderLookup;
        import java.util.concurrent.CompletableFuture;
        import net.minecraftforge.common.data.ExistingFileHelper;
        import net.minecraft.tags.EntityTypeTags;
        import net.minecraft.world.entity.EntityType;
        public final class AmbientTags extends EntityTypeTagsProvider {
            public AmbientTags(PackOutput folder, CompletableFuture<HolderLookup.Provider> registries, ExistingFileHelper helper) {
                super(folder, registries, "sample", helper);
            }
            @Override protected void addTags(HolderLookup.Provider unused) {
                this.tag(EntityTypeTags.BEEHIVE_INHABITORS).add(EntityType.BEE);
                this.tag(EntityTypeTags.POWDER_SNOW_WALKABLE_MOBS).add(EntityType.RABBIT);
            }
        }
    """.trimIndent()

    private fun ambientLauncher(source: String) = source.replace("new WaterTags(", "new AmbientTags(")

    private fun moveAmbient(source: String, writer: String = ambientWriter): Map<Path, String> {
        defaultBuild()
        val target = java("AmbientTags", writer)
        val caller = java("Register", ambientLauncher(source))
        val passes = listOf(Forge1192BuiltinTagsDatagen, Forge1192DataProviders)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount })
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(0, dry.totalSkipped)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val after = Forge1192DatagenSourcePass.readSources(root)
        val tags = after.getValue(target)
        assertTrue("super(folder, \"sample\", helper);" in tags && "protected void addTags()" in tags)
        assertEquals(writer.substringAfter("HolderLookup.Provider unused) {"), tags.substringAfter("void addTags() {"))
        val launch = after.getValue(caller)
        assertTrue("gen.addProvider(event.includeServer(), new AmbientTags(gen, files));" in launch)
        assertTrue("getPackOutput" !in launch && "getLookupProvider" !in launch)
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
        return after
    }

    @Test fun staticEntityEntriesUseTheSameNativeConstructorForEitherInferredRoot() {
        val typed = moveAmbient(typedFluid)
        assertEquals(typed, moveAmbient(shortFluid))
        assertEquals(typed, moveAmbient(inferredPair))
    }

    @Test fun inferredEntityEntriesKeepTheSurvivingEventReadsAndOrder() {
        val typed = moveAmbient(typedFluid)
        val file = root.resolve("src/main/java/sample/Register.java")
        assertEquals(typed + (file to inferRemaining(typed.getValue(file))), moveAmbient(inferRemaining(inferredPair)))
    }

    private fun rejectAmbient(writer: String, reason: String, source: String = typedFluid) {
        defaultBuild()
        val target = java("AmbientTags", writer)
        java("Register", ambientLauncher(source))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val pass = Forge1192BuiltinTagsDatagen
        val dry = pass.analyze(root)
        assertEquals(dry, pass.apply(root))
        assertTrue(dry.changes.isEmpty() && dry.fallbacks.isEmpty())
        val message = dry.errors.single()
        assertTrue(reason in message && message.endsWith(": $target"), message)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun targetMissingEntityConstantsKeepTheWholeWriterAndLauncher() {
        for (id in listOf("BLOCK_DISPLAY", "CAMEL", "INTERACTION", "ITEM_DISPLAY", "SNIFFER", "TEXT_DISPLAY")) {
            val source = ambientWriter.replace("EntityType.RABBIT", "EntityType.$id")
            rejectAmbient(source, "EntityType.$id")
            rejectAmbient(source, "EntityType.$id", inferredPair)
        }
    }

    @Test fun qualifiedMissingFieldWithoutAnImportIsAlsoHeld() {
        rejectAmbient(ambientWriter.replace("import net.minecraft.world.entity.EntityType;", "")
            .replace("EntityType.BEE", "net.minecraft.world.entity.EntityType.BEE")
            .replace("EntityType.RABBIT", "net.minecraft.world.entity.EntityType.CAMEL"), "EntityType.CAMEL")
    }

    @Test fun sameNamedEntryOnAProjectClassIsNotAMissingSdkConstant() {
        val peer = java("EntityType", """
            package sample;
            public final class EntityType {
                public static final net.minecraft.world.entity.EntityType<?> BEE = net.minecraft.world.entity.EntityType.BEE;
                public static final net.minecraft.world.entity.EntityType<?> CAMEL = net.minecraft.world.entity.EntityType.RABBIT;
            }
        """)
        val original = peer.readText()
        val writer = ambientWriter.replace("import net.minecraft.world.entity.EntityType;", "")
            .replace("EntityType.RABBIT", "EntityType.CAMEL")
        val after = moveAmbient(typedFluid, writer)
        assertEquals(original, after.getValue(peer))
        assertTrue("EntityType.CAMEL" in after.getValue(root.resolve("src/main/java/sample/AmbientTags.java")))
        java("AmbientTags", writer)
        inferredBlocked(ambientLauncher(inferredPair), Forge1192BuiltinTagsDatagen)
    }

    @Test fun inferredEntityCallbacksStillRequireAnOldTagConsumer() {
        for (id in listOf("FALL_DAMAGE_IMMUNE", "DISMOUNTS_UNDERWATER")) {
            val source = ambientWriter.replace("POWDER_SNOW_WALKABLE_MOBS", id)
            rejectAmbient(source, "EntityTypeTags.$id")
            rejectAmbient(source, "EntityTypeTags.$id", shortFluid)
        }
    }

    @Test fun entityInferenceRejectsHelperCallsAndUnresolvedRegistryValues() {
        defaultBuild()
        for (writer in listOf(
            ambientWriter.replace("EntityType.BEE", "pick()"),
            ambientWriter.replace("EntityTypeTags.BEEHIVE_INHABITORS", "resolve()"),
            ambientWriter.replace("this.tag(", "super.tag("),
            ambientWriter.replace("public final class", "public class"),
            ambientWriter.replace("    @Override", "    private int reads;\n    @Override"),
            ambientWriter.replace("import net.minecraft.tags.EntityTypeTags;", "import another.EntityTypeTags;")
        )) {
            java("AmbientTags", writer)
            inferredBlocked(ambientLauncher(shortFluid), Forge1192BuiltinTagsDatagen)
        }
    }

    @Test fun entityInferenceDoesNotDropASecondLookupConsumer() {
        defaultBuild()
        java("AmbientTags", ambientWriter)
        inferredBlocked(ambientLauncher(inferredPair).replace("gen.addProvider(",
            "java.util.function.Supplier<?> retained = lookup::join;\n        gen.addProvider("), Forge1192BuiltinTagsDatagen)
    }

    private val localEntries = """
        package sample;
        public final class LocalNames {
            public static final net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> FALL_DAMAGE_IMMUNE =
                net.minecraft.tags.EntityTypeTags.POWDER_SNOW_WALKABLE_MOBS;
            public static final net.minecraft.world.entity.EntityType<?> CAMEL = net.minecraft.world.entity.EntityType.RABBIT;
        }
    """.trimIndent()

    private fun importedWriter(tag: String, entity: String) = ambientWriter.replace(
        "package sample;", "package sample;\nimport static $tag.FALL_DAMAGE_IMMUNE;\nimport static $entity.CAMEL;"
    ).replace("this.tag(EntityTypeTags.POWDER_SNOW_WALKABLE_MOBS).add(EntityType.RABBIT);",
        "this.tag(FALL_DAMAGE_IMMUNE).add(CAMEL);")

    @Test fun theStaticTagImportUsesTheDeclaredOwnerNotTheAliasName() {
        java("LocalNames", localEntries)
        rejectAmbient(importedWriter("net.minecraft.tags.EntityTypeTags", "sample.LocalNames"),
            "EntityTypeTags.FALL_DAMAGE_IMMUNE")
    }

    @Test fun theStaticEntityImportUsesTheDeclaredOwnerNotTheAliasName() {
        java("LocalNames", localEntries)
        rejectAmbient(importedWriter("sample.LocalNames", "net.minecraft.world.entity.EntityType"), "EntityType.CAMEL")
    }

    @Test fun identicalSimpleNamesOnProjectImportsStillUseLocalValues() {
        val peer = java("LocalNames", localEntries)
        val after = moveAmbient(typedFluid, importedWriter("sample.LocalNames", "sample.LocalNames"))
        assertEquals(localEntries, after.getValue(peer))
        val writer = after.getValue(root.resolve("src/main/java/sample/AmbientTags.java"))
        assertTrue("this.tag(FALL_DAMAGE_IMMUNE).add(CAMEL);" in writer)
        assertTrue("import static sample.LocalNames.FALL_DAMAGE_IMMUNE;" in writer &&
            "import static sample.LocalNames.CAMEL;" in writer)
    }

    @Test fun anUnusedMissingImportCannotSilentlyPassEvenWhenTheBodyIsSupported() {
        val writer = ambientWriter.replace("package sample;",
            "package sample;\nimport static net.minecraft.world.entity.EntityType.CAMEL;")
        rejectAmbient(writer, "EntityType.CAMEL")
    }

    private fun demandWriter(vararg imports: String) = ambientWriter.replace(
        "package sample;", "package sample;" + imports.joinToString("") { "\nimport static $it;" }
    ).replace("this.tag(EntityTypeTags.POWDER_SNOW_WALKABLE_MOBS).add(EntityType.RABBIT);",
        "this.tag(FALL_DAMAGE_IMMUNE).add(CAMEL);")

    @Test fun wildcardTagStillNeedsAResolvableTargetArgument() {
        java("LocalNames", localEntries)
        rejectAmbient(demandWriter("net.minecraft.tags.EntityTypeTags.*", "sample.LocalNames.CAMEL"),
            "prove the target value FALL_DAMAGE_IMMUNE under static net.minecraft.tags.EntityTypeTags.*")
    }

    @Test fun wildcardEntityStillNeedsAResolvableTargetArgument() {
        java("LocalNames", localEntries)
        rejectAmbient(demandWriter("sample.LocalNames.FALL_DAMAGE_IMMUNE", "net.minecraft.world.entity.EntityType.*"),
            "prove the target value CAMEL under static net.minecraft.world.entity.EntityType.*")
    }

    @Test fun localWildcardValuesAreNotStockEntries() {
        val peer = java("LocalNames", localEntries)
        val after = moveAmbient(typedFluid, demandWriter("sample.LocalNames.*"))
        assertEquals(localEntries, after.getValue(peer))
    }

    @Test fun singleProjectFieldsTakePriorityOverBothNativeWildcards() {
        val peer = java("LocalNames", localEntries)
        val after = moveAmbient(typedFluid, demandWriter("net.minecraft.tags.EntityTypeTags.*",
            "net.minecraft.world.entity.EntityType.*", "sample.LocalNames.FALL_DAMAGE_IMMUNE", "sample.LocalNames.CAMEL"))
        assertEquals(localEntries, after.getValue(peer))
        val writer = after.getValue(root.resolve("src/main/java/sample/AmbientTags.java"))
        assertTrue("this.tag(FALL_DAMAGE_IMMUNE).add(CAMEL);" in writer)
        assertTrue("import static sample.LocalNames.FALL_DAMAGE_IMMUNE;" in writer &&
            "import static sample.LocalNames.CAMEL;" in writer)
    }

    @Test fun aSingleImportedMethodIsNotProofOfAnImportedValue() {
        java("LocalNames", localEntries)
        java("Functions", """
            package sample;
            public final class Functions { public static void CAMEL() {} }
        """)
        rejectAmbient(demandWriter("sample.LocalNames.FALL_DAMAGE_IMMUNE",
            "net.minecraft.world.entity.EntityType.*", "sample.Functions.CAMEL"),
            "prove the target value CAMEL")
    }

    @Test fun actualFieldsAndPrecedingLocalsOutrankOnDemandImports() {
        java("LocalNames", localEntries)
        val writer = demandWriter("sample.LocalNames.FALL_DAMAGE_IMMUNE", "net.minecraft.world.entity.EntityType.*")
        moveAmbient(typedFluid, writer.replace("    @Override",
            "    private static final EntityType<?> CAMEL = EntityType.RABBIT;\n    @Override"))
        moveAmbient(typedFluid, writer.replace("        this.tag(FALL_DAMAGE_IMMUNE)",
            "        var CAMEL = EntityType.RABBIT;\n        this.tag(FALL_DAMAGE_IMMUNE)"))
    }

    @Test fun unusedWildcardsAndQualifiedAliasesDoNotTriggerARefusal() {
        java("LocalNames", localEntries)
        moveAmbient(typedFluid, ambientWriter.replace("package sample;",
            "package sample;\nimport static net.minecraft.world.entity.EntityType.*;")
            .replace("EntityType.RABBIT", "LocalNames.CAMEL"))
    }

    private fun guardedTags(source: String, block: Boolean): String {
        val original = source.lines().single { it.trimStart().startsWith("gen.addProvider(event.includeServer(), ") }
        val invoke = original.trim().replace("event.includeServer(),", "true,")
        val arm = if (block) "{\n            $invoke\n        }" else invoke
        return source.replace(original, "        if (event.includeServer()) $arm")
    }

    private fun moveGuardedTags(source: String, block: Boolean, entity: Boolean = true) {
        val typed = if (entity) moveAmbient(typedFluid) else moveFluid(typedFluid)
        if (entity) java("AmbientTags", ambientWriter) else fluidWriter()
        val handler = if (entity) ambientLauncher(source) else source
        val caller = java("Register", guardedTags(handler, block))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val stages = listOf(Forge1192BuiltinTagsDatagen, Forge1192DataProviders)
        val dry = Pipeline(stages, dryRun = true).run(root)
        assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount })
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(0, dry.totalSkipped)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(stages).run(root).passResults)
        val expected = guardedTags(typed.getValue(caller), block)
        assertEquals(typed + (caller to expected), Forge1192DatagenSourcePass.readSources(root))
        assertEquals(0, Pipeline(stages, dryRun = true).run(root).totalChanges)
    }

    @Test fun singleServerGuardKeepsTheOnlyConstructionInsideTheBranch() {
        moveGuardedTags(shortFluid, false)
        moveGuardedTags(inferredPair, false)
    }

    @Test fun isolatedServerBlockMatchesTheCorrespondingTypedAssembly() {
        moveGuardedTags(typedFluid, true)
        moveGuardedTags(shortFluid, true)
        moveGuardedTags(inferredPair, true)
    }

    @Test fun anElseBranchOrASecondOperationDoesNotBecomeAnIsolatedEntry() {
        defaultBuild()
        java("AmbientTags", ambientWriter)
        val source = guardedTags(ambientLauncher(shortFluid), true)
        val close = "        }\n    }"
        for (variant in listOf(
            source.replace(close, "        } else {\n            gen.toString();\n$close"),
            source.replace("            gen.addProvider(", "            gen.toString();\n            gen.addProvider("),
            source.replace("if (event.includeServer()) {", "while (event.includeServer()) {")
        )) inferredBlocked(variant, Forge1192BuiltinTagsDatagen)
    }

    @Test fun theGuardReadsTheExactEventOnceAndTheInnerFlagMustBeTrue() {
        defaultBuild()
        java("AmbientTags", ambientWriter)
        val source = guardedTags(ambientLauncher(shortFluid), true)
        for (variant in listOf(
            source.replace("event.includeServer()", "event.includeServer() && gen != null"),
            source.replace("event.includeServer()", "other.includeServer()"),
            source.replace("event.includeServer()", "event.includeClient()"),
            source.replace("gen.addProvider(true,", "gen.addProvider(false,"),
            source.replace("gen.addProvider(true,", "gen.addProvider(event.includeServer(),")
        )) inferredBlocked(variant, Forge1192BuiltinTagsDatagen)
    }

    @Test fun aGuardDoesNotHideAReadOutsideTheConditional() {
        defaultBuild()
        java("AmbientTags", ambientWriter)
        val source = guardedTags(ambientLauncher(inferredPair), false)
        for (read in listOf("Object copy = output;",
            "java.util.function.Supplier<?> callback = lookup::join;", "gen = event.getGenerator();")) {
            inferredBlocked(source.replace("if (event.", "$read\n        if (event."), Forge1192BuiltinTagsDatagen)
        }
    }

    @Test fun theSameConditionalProofKeepsTheFluidWritersGate() {
        for (source in listOf(shortFluid, inferredPair)) {
            moveGuardedTags(source, true, entity = false)
            moveGuardedTags(source, false, entity = false)
        }
    }

    @Test fun aConditionalConstructionDoesNotLicenseDroppingObservedLookupDispatch() {
        for (block in listOf(false, true)) {
            observedLookup(guardedTags(shortFluid, block), measuredEvent)
            observedLookup(guardedTags(inferRemaining(inferredPair), block), measuredEvent)
        }
    }
}
