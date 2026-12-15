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

    private fun wholeServerArm(source: String): String {
        val lines = guardedTags(source, true).lines()
        val i = lines.indexOf("        if (event.includeServer()) {")
        check(i >= 5 && lines[i - 5].endsWith("gather(GatherDataEvent event) {"))
        val locals = lines.subList(i - 4, i).map { "    $it" }
        return (lines.take(i - 4) + lines[i] + locals + lines.drop(i + 1)).joinToString("\n")
    }

    private fun moveWholeServerArm(source: String, entity: Boolean): Map<Path, String> {
        val control = if (entity) moveAmbient(source) else moveFluid(source)
        if (entity) java("AmbientTags", ambientWriter) else fluidWriter()
        val handler = if (entity) ambientLauncher(source) else source
        val file = java("Register", wholeServerArm(handler))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val stages = listOf(Forge1192BuiltinTagsDatagen, Forge1192DataProviders)
        val dry = Pipeline(stages, dryRun = true).run(root)
        assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount })
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(0, dry.totalSkipped)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(stages).run(root).passResults)
        val after = Forge1192DatagenSourcePass.readSources(root)
        val wanted = wholeServerArm(control.getValue(file))
        assertEquals(control + (file to wanted), after)
        val body = after.getValue(file).substringAfter("gather(GatherDataEvent event) {")
        assertTrue(body.trimStart().startsWith("if (event.includeServer()) {"))
        assertTrue(body.indexOf(".getGenerator()") < body.indexOf(".getExistingFileHelper()"))
        assertTrue(body.indexOf(".getExistingFileHelper()") < body.indexOf(".addProvider(true, new "))
        assertEquals(0, Pipeline(stages, dryRun = true).run(root).totalChanges)
        return after
    }

    @Test fun conditionalTagLocalsCannotEscapeAboveTheServerGate() {
        val typed = moveWholeServerArm(typedFluid, true)
        for (source in listOf(shortFluid, inferredPair)) assertEquals(typed, moveWholeServerArm(source, true))
    }

    @Test fun conditionalFluidLocalsKeepTheInferredGeneratorAndHelperInside() {
        val typed = moveWholeServerArm(typedFluid, false)
        val file = root.resolve("src/main/java/sample/Register.java")
        val expected = typed + (file to inferRemaining(typed.getValue(file)))
        assertEquals(expected, moveWholeServerArm(inferRemaining(inferredPair), false))
    }

    private fun rejectWholeArm(transform: (String) -> List<String>) {
        defaultBuild()
        java("AmbientTags", ambientWriter)
        for (source in listOf(typedFluid, shortFluid, inferredPair)) {
            val before = wholeServerArm(ambientLauncher(source))
            for (variant in transform(before)) {
                assertTrue(variant != before)
                inferredBlocked(variant, Forge1192BuiltinTagsDatagen)
            }
        }
    }

    @Test fun armLocalReadersAndAdditionalOperationsKeepEveryDeclaration() {
        rejectWholeArm { source ->
            listOf("Object retained = output;", "Object copy = lookup;",
                "java.util.function.Supplier<?> fn = output::toString;", "files.toString();").map {
                source.replace("gen.addProvider(", "$it\n            gen.addProvider(")
            }
        }
    }

    @Test fun armLocalDeclarationsNeedTheActualServerGateAndNoElse() {
        rejectWholeArm { source ->
            val end = "        }\n    }"
            listOf(source.replace("event.includeServer()", "event.includeClient()"),
                source.replace("event.includeServer()", "event.includeServer() && event != null"),
                source.replace("gen.addProvider(true,", "gen.addProvider(false,"),
                source.replace(end, "        } else {\n            event.toString();\n$end"))
        }
    }

    @Test fun scopedLocalsStillProveTheirEventAndFinalRegistration() {
        rejectWholeArm { source ->
            listOf(source.replace("event.getExistingFileHelper()", "other.getExistingFileHelper()"),
                source.replace("event.getLookupProvider()", "other.getLookupProvider()"),
                source.replace("gen.addProvider(", "other.addProvider("),
                source.replace("gen.addProvider(", "if (event != null) gen.addProvider("))
        }
    }

    @Test fun guardedLookupsStillRespectAnObservableOverride() {
        for (source in listOf(typedFluid, shortFluid, inferRemaining(inferredPair))) {
            observedLookup(wholeServerArm(source), measuredEvent)
        }
    }

    private fun twoTagRegistrations(source: String, waterFirst: Boolean = false): String {
        val water = source.lines().single { it.trimStart().startsWith("gen.addProvider(") }
        val ambient = ambientLauncher(water)
        check(water != ambient)
        return source.replace(water, if (waterFirst) "$water\n$ambient" else "$ambient\n$water")
    }

    private fun applyBoth(source: String, waterFirst: Boolean): Map<Path, String> {
        defaultBuild()
        val water = fluidWriter()
        val ambient = java("AmbientTags", ambientWriter)
        val caller = java("Register", twoTagRegistrations(source, waterFirst))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192BuiltinTagsDatagen, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(listOf(4, 0), dry.passResults.map { it.changeCount })
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(0, dry.totalSkipped)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val after = Forge1192DatagenSourcePass.readSources(root)
        assertEquals(before.keys, after.keys)
        for (writer in listOf(water, ambient)) {
            assertTrue("protected void addTags()" in after.getValue(writer))
            assertEquals(before.getValue(writer).substringAfter("HolderLookup.Provider unused) {"),
                after.getValue(writer).substringAfter("void addTags() {"))
        }
        val registrations = after.getValue(caller).lines().filter { "addProvider" in it }
        val expected = before.getValue(caller).lines().filter { "addProvider" in it }
            .map { it.replace("(output, lookup, files)", "(gen, files)") }
        assertEquals(2, expected.size)
        assertEquals(expected, registrations)
        assertTrue(registrations.all { "gen.addProvider(event.includeServer(), new " in it })
        assertTrue("getPackOutput" !in after.getValue(caller) && "getLookupProvider" !in after.getValue(caller))
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
        return after
    }

    @Test fun oneOutputAndOneLookupCanFeedTwoClosedStaticRegistrations() {
        val typed = applyBoth(typedFluid, false)
        assertEquals(typed, applyBoth(shortFluid, false))
        assertEquals(typed, applyBoth(inferredPair, false))
    }

    @Test fun encounterOrderIsNotDeclarationOrderAndNeitherGateIsCollapsed() {
        val typed = applyBoth(typedFluid, true)
        assertEquals(typed, applyBoth(inferredPair, true))
        val file = root.resolve("src/main/java/sample/Register.java")
        val expected = typed + (file to inferRemaining(typed.getValue(file)))
        assertEquals(expected, applyBoth(inferRemaining(inferredPair), true))
    }

    private fun refuseBoth(variants: (String) -> List<String>) {
        defaultBuild()
        fluidWriter()
        java("AmbientTags", ambientWriter)
        val source = twoTagRegistrations(inferredPair)
        for (text in variants(source)) {
            assertTrue(text != source)
            inferredBlocked(text, Forge1192BuiltinTagsDatagen)
        }
    }

    @Test fun referencesOrEscapingReadsCannotRetireEitherInputOfThePair() {
        refuseBoth { source ->
            listOf("Object saved = output;", "Object future = lookup;",
                "java.util.function.Supplier<?> observe = output::toString;",
                "java.util.function.Supplier<?> join = lookup::join;").map { line ->
                source.replace("    }\n}", "        $line\n    }\n}")
            }
        }
    }

    @Test fun separateRootsOrFuturesDoNotFormOneObservedPair() {
        refuseBoth { source ->
            val call = "        gen.addProvider(event.includeServer(), new WaterTags("
            listOf(source.replace(call, "        var other = event.getLookupProvider();\n$call")
                .replace("WaterTags(output, lookup,", "WaterTags(output, other,"),
                source.replace(call, "        var second = gen.getPackOutput();\n$call")
                    .replace("WaterTags(output,", "WaterTags(second,"),
                source.replace(call, "        ExistingFileHelper peer = event.getExistingFileHelper();\n$call")
                    .replace("WaterTags(output, lookup, files)", "WaterTags(output, lookup, peer)"))
        }
    }

    @Test fun sharingAnOutputDoesNotAuthorizeAnAdditionalOperationOrAChangedGuard() {
        refuseBoth { source ->
            val call = "        gen.addProvider(event.includeServer(), new WaterTags("
            listOf(source.replace(call, "        files.toString();\n$call"),
                source.replace(call, "        if (event.includeServer()) " + call.trimStart()),
                source.replace(call, call.replace("event.includeServer()", "event.includeClient()")))
        }
    }

    @Test fun bothWriterBodiesMustProveStaticEntriesBeforeEitherMoves() {
        defaultBuild()
        val water = fluidWriter()
        java("AmbientTags", ambientWriter)
        val original = water.readText()
        val pair = twoTagRegistrations(inferredPair)
        java("CustomTags", """
            package sample;
            import net.minecraft.tags.FluidTags;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.level.material.Fluid;
            final class CustomTags {
                static final TagKey<Fluid> WATER = FluidTags.WATER;
                static Fluid resolve(Fluid value) { return value; }
            }
        """)
        for (change in listOf(original.replace("Fluids.WATER", "CustomTags.resolve(Fluids.WATER)"),
            original.replace("FluidTags.WATER", "CustomTags.WATER"),
            original.replace("Fluids.WATER", "net.minecraft.world.level.material.Fluids.WATER"))) {
            water.writeText(change)
            inferredBlocked(pair, Forge1192BuiltinTagsDatagen)
        }
    }

    @Test fun oneVirtualLookupOverrideHoldsTheEntireTagTransaction() {
        java("AmbientTags", ambientWriter)
        observedLookup(twoTagRegistrations(inferredPair), measuredEvent)
    }

    @Test fun identicallyNamedLocalsInDifferentHandlersAreNotTheSameCapture() {
        defaultBuild()
        fluidWriter()
        java("AmbientTags", ambientWriter)
        java("Separate", inferredPair.replace("class Register", "class Separate"))
        inferredBlocked(ambientLauncher(inferredPair), Forge1192BuiltinTagsDatagen)
    }

    @Test fun aSecondProviderForTheSameRegistryDoesNotJoinTheMixedPair() {
        defaultBuild()
        val water = fluidWriter()
        java("OtherWater", water.readText().replace("WaterTags", "OtherWater"))
        val sameOwner = twoTagRegistrations(inferredPair).replace("new AmbientTags(", "new OtherWater(")
        inferredBlocked(sameOwner, Forge1192BuiltinTagsDatagen)
    }

    @Test fun aNamesakeGetterIsNotAVirtualDispatchOfTheGenerator() {
        val peer = java("Catalog", "package sample; class Catalog { Object getPackOutput() { return this; } }")
        val moved = applyBoth(inferredPair, false)
        assertEquals("package sample; class Catalog { Object getPackOutput() { return this; } }", moved.getValue(peer))
        // Parser-level dispatch precondition only. Do not assume the local
        // hierarchy is valid or bind a getter on an unknown receiver.
        java("Catalog", """
            package sample;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.PackOutput;
            abstract class Catalog extends DataGenerator {
                protected Catalog(java.nio.file.Path path, net.minecraft.WorldVersion version) {
                    super(path, version, true);
                }
                public int reads;
                @Override public PackOutput getPackOutput() {
                    reads++;
                    return super.getPackOutput();
                }
            }
        """)
        fluidWriter()
        java("AmbientTags", ambientWriter)
        inferredBlocked(twoTagRegistrations(inferredPair), Forge1192BuiltinTagsDatagen)
    }

    @Test fun oneCustomEventGeneratorMustNotDelayAnUnprovedGetter() {
        defaultBuild()
        fluidWriter()
        java("AmbientTags", ambientWriter)
        val derived = measuredEvent
            .replace("java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider()",
                "DataGenerator getGenerator()")
            .replace("return super.getLookupProvider();", "return super.getGenerator();")
        assertTrue("DataGenerator getGenerator()" in derived && "getLookupProvider" !in derived)
        java("MeasuredEvent", derived)
        inferredBlocked(twoTagRegistrations(inferredPair), Forge1192BuiltinTagsDatagen)
    }

    private fun guardedClient(code: String, block: Boolean): String {
        val line = code.lines().single { it.trimStart().startsWith("producer.addProvider(") }
        val call = line.trimStart().replace("request.includeClient(), new ", "true, new ")
        check(call.startsWith("producer.addProvider(true, new "))
        val condition = "        if (request.includeClient())"
        return code.replace(line, if (block) "$condition {\n            $call\n        }" else "$condition $call")
    }

    private fun sameGuardedClient(language: Boolean, block: Boolean) {
        val (writer, declared) = if (language) nativeClientProvider(true) else chimes() to soundLauncher
        val provider = writer.readText()
        val pass = if (language) Forge1192ModelProvidersDatagen else Forge1192SoundDefinitionsDatagen
        val passes = listOf(pass, Forge1192DataProviders)
        val file = root.resolve("src/main/java/sample/Register.java")
        fun move(source: String): Map<Path, String> {
            writer.writeText(provider)
            java("Register", source)
            val before = Forge1192DatagenSourcePass.readSources(root)
            val dry = Pipeline(passes, dryRun = true).run(root)
            assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount })
            assertEquals(0, dry.totalSkipped)
            assertEquals(0, dry.totalErrors, dry.toString())
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
            val after = Forge1192DatagenSourcePass.readSources(root)
            val expected = inferredClient(source)
                .replace("var pack = producer.getPackOutput();", "")
                .replace("new Labels(pack)", "new Labels(producer)")
                .replace("new Chimes(pack, assets)", "new Chimes(producer, assets)")
            assertEquals(mapOf(file to expected, writer to provider.replace("PackOutput", "DataGenerator")), after)
            val gateAt = expected.indexOf("if (request.includeClient())")
            assertTrue(expected.indexOf("request.getGenerator()") in 0 until gateAt)
            if (!language) assertTrue(expected.indexOf("request.getExistingFileHelper()") in 0 until gateAt)
            assertTrue(expected.indexOf("producer.addProvider(true, new ") > gateAt)
            assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
            return after
        }
        val typed = guardedClient(declared, block)
        val original = move(typed)
        val inferred = inferredClient(typed)
        assertEquals(original, move(inferred))
        val both = inferInputs(inferred, true, !language)
        assertEquals(original + (file to inferInputs(original.getValue(file), true, !language)), move(both))
    }

    @Test fun aSingleTranslationRegistrationKeepsItsClientGuardAndLocale() {
        sameGuardedClient(true, true)
        sameGuardedClient(true, false)
    }

    @Test fun soundConstructionStaysConditionalAndItsHelperStaysUnconditional() {
        sameGuardedClient(false, false)
        sameGuardedClient(false, true)
    }

    private fun rejectGuardedClient(language: Boolean, variants: (String) -> List<String>) {
        val (_, declared) = if (language) nativeClientProvider(true) else chimes() to soundLauncher
        val pass = if (language) Forge1192ModelProvidersDatagen else Forge1192SoundDefinitionsDatagen
        val source = guardedClient(inferredClient(declared), true)
        for (case in variants(source)) {
            assertTrue(case != source)
            inferredBlocked(case, pass)
        }
    }

    @Test fun anElseArmOrANonClientConditionHoldsTheTranslationGraph() {
        rejectGuardedClient(true) { code ->
            listOf(code.replace("\n        }\n", "\n        } else { producer.toString(); }\n"),
                code.replace("if (request.includeClient())", "if (request.includeServer())"),
                code.replace("request.includeClient()", "request.includeClient() && request.includeServer()"),
                code.replace("addProvider(true,", "addProvider(false,"))
        }
    }

    @Test fun aSeparateOperationIsNotJustAGuardForOneSoundRegistration() {
        rejectGuardedClient(false) { code ->
            listOf(code.replace("if (request", "assets.toString();\n        if (request"),
                code.replace("            producer.addProvider", "            assets.toString();\n            producer.addProvider"),
                code.replace("addProvider(true,", "addProvider(request.includeClient(),"))
        }
    }

    @Test fun retainedClientOutputOrGeneratorReferencesHoldBothFiles() {
        rejectGuardedClient(false) { code ->
            listOf("pack::toString", "producer::getPackOutput").map { target ->
                code.replace("if (request", "java.util.function.Supplier<?> value = $target;\n        if (request")
            }
        }
    }

    @Test fun aDifferentClientHelperCannotParticipateInTheProof() {
        rejectGuardedClient(false) { code ->
            val declared = code.replace("    static void gather",
                "    static ExistingFileHelper choose(ExistingFileHelper original) { return original; }\n    static void gather")
            listOf(declared.replace("request.getExistingFileHelper()", "choose(request.getExistingFileHelper())"),
                declared.replace("Chimes(pack, assets)", "Chimes(pack, choose(assets))"))
        }
    }

    @Test fun clientGuardDoesNotOptOtherModelFamiliesIntoANewRoute() {
        val (writer, declared) = nativeClientProvider(false)
        // The stock state hook is covered separately. A helper-taking
        // constructor alone does not prove a custom second hook.
        val original = writer.readText()
        val extra = original.replace("    @Override", "    protected void registerModels() {}\n    @Override")
        assertTrue(extra != original)
        writer.writeText(extra)
        inferredBlocked(guardedClient(inferredClient(declared), true))
    }

    @Test fun aCustomClientGeneratorIsNotKnownToHaveAStockGetter() {
        val (_, declared) = nativeClientProvider(true)
        val event = measuredEvent
            .replace("java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider()",
                "DataGenerator getGenerator()")
            .replace("return super.getLookupProvider();", "return super.getGenerator();")
        java("MeasuredEvent", event)
        inferredBlocked(guardedClient(inferredClient(declared), false))
    }
    private fun clientPairSource(soundFirst: Boolean = false): String {
        val calls = if (soundFirst) listOf(soundCall, labelCall) else listOf(labelCall, soundCall)
        val block = calls.joinToString("\n") { "    " + it.replace("request.includeClient(),", "true,") }
        return soundLauncher.replace(soundCall, "        if (request.includeClient()) {\n$block\n        }")
    }

    @Test fun aGuardedLanguageAndSoundPairRetainsOneConditionAndBothOrders() {
        for (soundFirst in listOf(false, true)) {
            val typed = clientPairSource(soundFirst)
            val result = pairedMove(typed)
            assertEquals(result, pairedMove(inferredClient(typed)))
            val text = result.getValue(root.resolve("src/main/java/sample/Register.java"))
            val gate = "if (request.includeClient())"
            assertEquals(text.indexOf(gate), text.lastIndexOf(gate))
            assertTrue(text.indexOf("request.getExistingFileHelper()") in 0 until text.indexOf(gate))
            assertTrue(text.indexOf("producer.addProvider(true,") > text.indexOf(gate))
            assertEquals(soundFirst, text.indexOf("new Chimes(") < text.indexOf("new Labels("))
        }
    }

    @Test fun aGuardedPairCanKeepExplicitOrInferredHelperAndGeneratorDeclarations() {
        for (generator in listOf(false, true)) for (helper in listOf(false, true)) {
            if (generator || helper)
                pairedMove(inferInputs(inferredClient(clientPairSource(true)), generator, helper))
        }
    }

    @Test fun onlyTheClosedClientPairMayShareTheBranch() {
        val source = inferredClient(clientPairSource())
        listOf(
            source.replace("if (request.includeClient())", "if (request.includeServer())"),
            source.replace("        }\n", "        } else { producer.toString(); }\n"),
            source.replace("true, new Chimes", "false, new Chimes"),
            source.replace("true, new Labels", "request.includeClient(), new Labels"),
            source.replace("        }\n", "            assets.toString();\n        }\n"),
            source.replace("        }\n", "            java.util.function.Supplier<?> saved = pack::toString;\n        }\n")
        ).forEach { check(it != source); pairedHold(it) }
    }

    @Test fun anUnprovedSoundWriterKeepsBothGuardedWritersUnchanged() {
        val source = inferredClient(clientPairSource())
        pairedHold(source) { it.replace("final class Chimes", "class Chimes") }
        pairedHold(source) { it.replace("super(output, \"sample\"", "super(output, \"sample\".trim()") }
        pairedHold(source.replace("Chimes(pack, assets)", "Chimes(pack, request.getExistingFileHelper())"))
    }

    @Test fun theGuardedReadersCannotBelongToDifferentRoots() {
        val source = inferredClient(clientPairSource())
        pairedHold(source.replace("if (request", "DataGenerator other = request.getGenerator();\n        if (request")
            .replace("producer.addProvider(true, new Chimes", "other.addProvider(true, new Chimes"))
        pairedHold(source.replace("if (request", "var other = producer.getPackOutput();\n        if (request")
            .replace("new Chimes(pack,", "new Chimes(other,"))
    }

    @Test fun theGuardDoesNotConcealAnOverriddenGeneratorGetter() {
        val event = measuredEvent
            .replace("java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider()",
                "DataGenerator getGenerator()")
            .replace("return super.getLookupProvider();", "return super.getGenerator();")
        java("MeasuredEvent", event)
        pairedHold(inferredClient(clientPairSource(true)))
    }

    @Test fun projectedLanguageMustBeProvedFromTheActualCurrentSources() {
        val source = inferredClient(clientPairSource()).replace("Labels(pack)", "Labels(producer)")
        val file = pairedProject(source)
        val language = file.resolveSibling("Labels.java")
        val verified = language.readText().replace("PackOutput", "DataGenerator")
        language.writeText(verified)
        val sound = Forge1192SoundDefinitionsDatagen
        val projected = sound.analyze(root)
        assertEquals(0, projected.errorCount)
        assertEquals(2, projected.changeCount)
        for (broken in listOf(
            verified.replace("net.minecraftforge.common.data.LanguageProvider", "custom.LanguageProvider"),
            verified.replace("net.minecraft.data.DataGenerator", "custom.DataGenerator"),
            verified.replace("super(root,", "super(null,"),
            verified.replace("final class Labels", "class Labels")
        )) {
            check(broken != verified)
            language.writeText(broken)
            inferredBlocked(source, sound)
        }
        language.writeText(verified)
        inferredBlocked(source.replace("package sample;", "package sample;\nimport other.Labels;"), sound)
    }

    @Test fun aGuardedSoundProjectionRequiresTheCompleteCurrentModelPlan() {
        val source = inferredClient(clientPairSource(true))
        val file = pairedProject(source)
        val modelPlan = Forge1192ModelProvidersDatagen.analyze(root)
        val sound = Forge1192SoundDefinitionsDatagen
        assertEquals(2, modelPlan.changeCount)
        assertEquals(2, sound.analyze(root, listOf(modelPlan)).changeCount)
        for (plans in listOf(emptyList(), listOf(modelPlan, modelPlan),
            listOf(modelPlan.copy(changes = modelPlan.changes.take(1))))) {
            val rejected = sound.analyze(root, plans)
            assertTrue(rejected.errorCount > 0 && rejected.changes.isEmpty())
        }
        file.writeText(source.replace("true, new Labels", "false, new Labels"))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val stale = sound.analyze(root, listOf(modelPlan))
        assertTrue(stale.errorCount > 0 && stale.changes.isEmpty())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }
    private fun scopedClient(source: String): String {
        val first = source.indexOf("        DataGenerator producer = request.getGenerator();")
        val call = source.lines().single { it.trimStart().startsWith("producer.addProvider(") }
        val last = source.indexOf(call)
        check(first > 0 && last > first)
        val declarations = source.substring(first, last).trimEnd('\n').lines().joinToString("\n") { "    $it" }
        val registration = call.replace("request.includeClient(), new ", "true, new ")
        return source.replaceRange(first, last + call.length,
            "        if (request.includeClient()) {\n$declarations\n    $registration\n        }")
    }

    private fun scopedClientMoves(language: Boolean, condition: String = "request.includeClient()") {
        val (writer, declared) = if (language) nativeClientProvider(true) else chimes() to soundLauncher
        val provider = writer.readText()
        val pass = if (language) Forge1192ModelProvidersDatagen else Forge1192SoundDefinitionsDatagen
        val passes = listOf(pass, Forge1192DataProviders)
        fun move(source: String): Map<Path, String> {
            writer.writeText(provider)
            val file = java("Register", source)
            val before = Forge1192DatagenSourcePass.readSources(root)
            val dry = Pipeline(passes, dryRun = true).run(root)
            assertEquals(0, dry.totalErrors, dry.toString())
            assertEquals(0, dry.totalSkipped)
            assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount })
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
            val after = Forge1192DatagenSourcePass.readSources(root)
            val expected = inferredClient(source)
                .replace("var pack = producer.getPackOutput();", "")
                .replace("new Labels(pack)", "new Labels(producer)")
                .replace("new Chimes(pack, assets)", "new Chimes(producer, assets)")
            assertEquals(mapOf(writer to provider.replace("PackOutput", "DataGenerator"), file to expected), after)
            val gate = expected.indexOf("if ($condition)")
            val getter = expected.indexOf("request.getGenerator()")
            val register = expected.indexOf("producer.addProvider(true, new ")
            assertTrue(gate in 0 until getter && getter < register)
            if (!language) assertTrue(expected.indexOf("request.getExistingFileHelper()") in getter until register)
            assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
            return after
        }
        val typed = scopedClient(declared).replace("if (request.includeClient())", "if ($condition)")
        val inferred = inferredClient(typed)
        val result = move(typed)
        assertEquals(result, move(inferred))
        val file = root.resolve("src/main/java/sample/Register.java")
        assertEquals(result + (file to inferInputs(result.getValue(file), true, !language)),
            move(inferInputs(inferred, true, !language)))
    }

    @Test fun aClientOnlyTranslationKeepsItsGeneratorAcquisitionInsideTheBranch() {
        scopedClientMoves(true)
    }

    @Test fun aClientOnlySoundWriterDoesNotAcquireItsHelperOnTheFalseEdge() {
        scopedClientMoves(false)
    }

    @Test fun anElseOrDifferentSelectorIsNotAClosedClientTransaction() {
        val (_, declared) = nativeClientProvider(true)
        val block = scopedClient(declared)
        for (text in listOf(block, inferredClient(block))) {
            inferredBlocked(text.replace("        }\n", "        } else { request.toString(); }\n"))
            inferredBlocked(text.replace("request.includeClient()", "request.includeServer()"))
            inferredBlocked(text.replace("request.includeClient()", "request.includeClient() && request.includeServer()"))
            inferredBlocked(text.replace("addProvider(true,", "addProvider(false,"))
        }
    }

    @Test fun retainedClientReferencesAndExtraOperationsHoldTheLocalSoundWriter() {
        chimes()
        val block = scopedClient(soundLauncher)
        for (text in listOf(block, inferredClient(block))) for (extra in listOf(
            "java.util.function.Supplier<?> saved = pack::toString;",
            "java.util.function.Supplier<?> deferred = producer::getPackOutput;",
            "assets.toString();"
        )) {
            inferredBlocked(text.replace("producer.addProvider", "$extra\n            producer.addProvider"),
                Forge1192SoundDefinitionsDatagen)
        }
    }

    @Test fun aClientBlockDoesNotBorrowGeneratorDeclarationsFromOutside() {
        val (_, declared) = nativeClientProvider(true)
        val block = scopedClient(declared)
        val moved = block.replace("            DataGenerator producer = request.getGenerator();\n", "")
            .replace("        if (request", "        DataGenerator producer = request.getGenerator();\n        if (request")
        for (text in listOf(moved, inferredClient(moved))) inferredBlocked(text)
    }

    @Test fun aScopedSoundWriterStillNeedsTheLiteralNamespaceAndOriginalHelper() {
        val writer = chimes()
        val block = scopedClient(soundLauncher)
        for (text in listOf(block, inferredClient(block)))
            inferredBlocked(text.replace("Chimes(pack, assets)", "Chimes(pack, request.getExistingFileHelper())"),
                Forge1192SoundDefinitionsDatagen)
        writer.writeText(writer.readText().replace("super(output, \"sample\",", "super(output, \"sample\".trim(),"))
        for (text in listOf(block, inferredClient(block)))
            inferredBlocked(text, Forge1192SoundDefinitionsDatagen)
    }

    @Test fun aConditionalGetterCannotBeAssumedToBeStockForACustomEventSubclass() {
        val (_, declared) = nativeClientProvider(true)
        val event = measuredEvent
            .replace("java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider()",
                "DataGenerator getGenerator()")
            .replace("return super.getLookupProvider();", "return super.getGenerator();")
        java("MeasuredEvent", event)
        val block = scopedClient(declared)
        for (text in listOf(block, inferredClient(block))) inferredBlocked(text)
    }

    @Test fun unsupportedModelCallbacksDoNotAcquireScopedClientEligibility() {
        val (writer, declared) = nativeClientProvider(false)
        val original = writer.readText()
        val extra = original.replace("    @Override", "    public void run(Runnable r) { r.run(); }\n    @Override")
        assertTrue(extra != original)
        writer.writeText(extra)
        val block = scopedClient(declared)
        for (text in listOf(block, inferredClient(block))) inferredBlocked(text)
    }

    private fun scopedClientPair(soundFirst: Boolean = false): String {
        val source = clientPairSource(soundFirst)
        val start = source.indexOf("        DataGenerator producer =")
        val gate = "        if (request.includeClient()) {"
        val end = source.indexOf(gate)
        check(start > 0 && end > start)
        val declarations = source.substring(start, end).trimEnd('\n').lines().joinToString("\n") { "    $it" }
        return source.replaceRange(start, end + gate.length, "$gate\n$declarations")
    }

    @Test fun aWholeClientPairReadsTheSharedRootOnlyAfterItsSoleGate() {
        for (soundFirst in listOf(false, true)) {
            val typed = scopedClientPair(soundFirst)
            val result = pairedMove(typed)
            assertEquals(result, pairedMove(inferredClient(typed)))
            val text = result.getValue(root.resolve("src/main/java/sample/Register.java"))
            val gate = text.indexOf("request.includeClient()")
            val getter = text.indexOf("request.getGenerator()")
            val helper = text.indexOf("request.getExistingFileHelper()")
            assertTrue(gate in 0 until getter && getter < helper && helper < text.indexOf("producer.addProvider("))
            assertEquals(gate, text.lastIndexOf("request.includeClient()"))
            assertEquals(soundFirst, text.indexOf("new Chimes(") < text.indexOf("new Labels("))
            assertEquals(0, Pipeline(pairedPasses, dryRun = true).run(root).totalChanges)
        }
    }

    @Test fun scopedClientPairsRetainTheOriginalGeneratorAndHelperDeclarationKinds() {
        val source = inferredClient(scopedClientPair(true))
        for (generator in listOf(false, true)) for (helper in listOf(false, true)) {
            if (generator || helper) pairedMove(inferInputs(source, generator, helper))
        }
    }

    @Test fun anOpenSoundWriterMustNotPublishAClosedScopedLanguageHalf() {
        val typed = scopedClientPair()
        for (source in listOf(typed, inferredClient(typed))) {
            pairedHold(source) { it.replace("final class Chimes", "class Chimes") }
            pairedHold(source) { it.replace("super(output, \"sample\"", "super(output, \"sample\".trim()") }
        }
    }

    @Test fun scopedClientPairsKeepBothOriginalWritersOnAnyUnconsumedRead() {
        val typed = scopedClientPair()
        for (source in listOf(typed, inferredClient(typed))) {
            for (read in listOf("Object saved = pack;", "java.util.function.Supplier<?> ref = pack::toString;",
                "java.util.function.Supplier<?> ref = producer::getPackOutput;")) {
                val extra = source.replace("        }\n", "            $read\n        }\n")
                check(extra != source)
                pairedHold(extra)
            }
        }
    }

    @Test fun bothScopedRegistrationsRequireTheirExactReceiverAndTheSameTrueArm() {
        val typed = scopedClientPair(true)
        for (source in listOf(typed, inferredClient(typed))) {
            for (edited in listOf(
                source.replace("true, new Labels", "false, new Labels"),
                source.replace("true, new Chimes", "request.includeClient(), new Chimes"),
                source.replace("producer.addProvider(true, new Labels", "request.getGenerator().addProvider(true, new Labels"),
                source.replace("Chimes(pack, assets)", "Chimes(pack, request.getExistingFileHelper())"),
                source.replace("        }\n", "        } else { request.toString(); }\n"),
                source.replace("if (request.includeClient())", "if (request.includeServer())")
            )) {
                check(source != edited)
                pairedHold(edited)
            }
        }
    }

    @Test fun aScopedPairRejectsASplitRootAndAConditionallyAcquiredCustomGenerator() {
        val typed = scopedClientPair()
        for (source in listOf(typed, inferredClient(typed))) {
            val different = source.replace("ExistingFileHelper assets =",
                "var second = producer.getPackOutput();\n            ExistingFileHelper assets =")
                .replace("Chimes(pack, assets)", "Chimes(second, assets)")
            pairedHold(different)
        }
        val event = measuredEvent
            .replace("java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider()",
                "DataGenerator getGenerator()")
            .replace("return super.getLookupProvider();", "return super.getGenerator();")
        java("MeasuredEvent", event)
        for (source in listOf(typed, inferredClient(typed))) pairedHold(source)
    }

    @Test fun aWholeClientArmNeedsTheActualLanguageProjectionEvenWhenSoundWasFirst() {
        val typed = scopedClientPair(true)
        val sound = Forge1192SoundDefinitionsDatagen
        for (source in listOf(typed, inferredClient(typed))) {
            val file = pairedProject(source)
            val plan = Forge1192ModelProvidersDatagen.analyze(root)
            assertEquals(2, plan.changeCount)
            assertEquals(2, sound.analyze(root, listOf(plan)).changeCount)
            val before = Forge1192DatagenSourcePass.readSources(root)
            for (plans in listOf(emptyList(), listOf(plan, plan),
                listOf(plan.copy(changes = plan.changes.take(1))),
                listOf(plan.copy(changes = plan.changes.takeLast(1))))) {
                val reject = sound.analyze(root, plans)
                assertTrue(reject.errorCount > 0 && reject.changes.isEmpty(), reject.toString())
            }
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            file.writeText(source.replace("true, new Labels", "false, new Labels"))
            val stale = sound.analyze(root, listOf(plan))
            assertTrue(stale.errorCount > 0 && stale.changes.isEmpty())
        }
    }

    @Test fun aSameNamedSourceCannotCountAsAProjectedWriterOfTheScopedPair() {
        val typed = scopedClientPair().replace("Labels(pack)", "Labels(producer)")
        for (source in listOf(typed, inferredClient(typed))) {
            val file = pairedProject(source)
            val language = file.resolveSibling("Labels.java")
            val verified = language.readText().replace("PackOutput", "DataGenerator")
            language.writeText(verified)
            val sound = Forge1192SoundDefinitionsDatagen
            assertEquals(2, sound.analyze(root).changeCount)
            for (other in listOf(
                verified.replace("net.minecraftforge.common.data.LanguageProvider", "local.LanguageProvider"),
                verified.replace("net.minecraft.data.DataGenerator", "local.DataGenerator"),
                verified.replace("super(root,", "super(null,")
            )) {
                check(other != verified)
                language.writeText(other)
                inferredBlocked(source, sound)
            }
        }
    }

    private val itemLauncher = soundLauncher.replace("new Chimes(", "new NativeModel(")

    private fun moveClientItem(declared: String) {
        defaultBuild()
        moveSingleClientModel(model(), declared, "NativeModel")
    }

    private fun moveSingleClientModel(writer: Path, declared: String, owner: String) {
        val provider = writer.readText()
        val passes = listOf(Forge1192ModelProvidersDatagen, Forge1192DataProviders)
        fun move(code: String): Map<Path, String> {
            writer.writeText(provider)
            val file = java("Register", code)
            val before = Forge1192DatagenSourcePass.readSources(root)
            val dry = Pipeline(passes, dryRun = true).run(root)
            assertEquals(0, dry.totalErrors, dry.toString())
            assertEquals(0, dry.totalSkipped)
            assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount })
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
            val expected = inferredClient(code)
                .replace("var pack = producer.getPackOutput();", "")
                .replace("new $owner(pack, assets)", "new $owner(producer, assets)")
            val actual = Forge1192DatagenSourcePass.readSources(root)
            assertEquals(mapOf(file to expected, writer to provider.replace("PackOutput", "DataGenerator")), actual)
            assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
            return actual
        }
        val result = move(declared)
        val inferred = inferredClient(declared)
        assertEquals(result, move(inferred))
        val file = root.resolve("src/main/java/sample/Register.java")
        val text = result.getValue(file)
        val condition = text.indexOf("if (request.includeClient())")
        val getter = text.indexOf("request.getGenerator()")
        val helper = text.indexOf("request.getExistingFileHelper()")
        val call = text.indexOf("producer.addProvider(true, new $owner(")
        assertTrue(condition in 0 until call && getter in 0 until helper && helper < call)
        assertEquals(declared.indexOf("request.getGenerator()") < declared.indexOf("if ("), getter < condition)
        assertEquals(declared.indexOf("request.getExistingFileHelper()") < declared.indexOf("if ("), helper < condition)
        assertEquals(result + (file to inferInputs(text, true, true)), move(inferInputs(inferred, true, true)))
    }

    @Test fun guardedItemConstructionKeepsTheGettersOutsideTheGate() {
        moveClientItem(guardedClient(itemLauncher, false))
        moveClientItem(guardedClient(itemLauncher, true))
    }

    @Test fun scopedItemConstructionDoesNotReadTheEventOnTheFalseArm() {
        moveClientItem(scopedClient(itemLauncher))
    }

    @Test fun clientItemsCannotAcquireADynamicOrCustomCacheName() {
        defaultBuild()
        val writer = model()
        val original = writer.readText()
        val scoped = scopedClient(itemLauncher)
        for (edit in listOf(
            original.replace("\"sample\"", "\"sample\".trim()"),
            original.replace("\"sample\"", "\"NOT_A_NAMESPACE\""),
            original.replace("    @Override", "    @Override public String getName() { return \"custom\"; }\n    @Override")
        )) {
            assertTrue(original != edit)
            writer.writeText(edit)
            inferredBlocked(scoped)
            inferredBlocked(inferredClient(scoped))
            inferredBlocked(inferredClient(guardedClient(itemLauncher, false)))
        }
    }

    @Test fun conditionalItemsDoNotAbsorbExtraReadersOrAPair() {
        defaultBuild()
        model()
        val block = scopedClient(itemLauncher)
        val call = "producer.addProvider(true, new NativeModel(pack, assets));"
        for (prefix in listOf("java.util.function.Supplier<?> read = pack::toString;", call)) {
            val edit = block.replace(call, "$prefix\n            $call")
            assertTrue(edit != block)
            inferredBlocked(edit)
            inferredBlocked(inferredClient(edit))
        }
    }

    @Test fun clientItemsNeedTheSameConditionAndActualHelper() {
        defaultBuild()
        model()
        val block = scopedClient(itemLauncher)
        for (edit in listOf(
            block.replace("includeClient()", "includeServer()"),
            block.replace("        }\n", "        } else { return; }\n"),
            block.replace("addProvider(true,", "addProvider(false,"),
            block.replace("NativeModel(pack, assets)", "NativeModel(pack, request.getExistingFileHelper())")
        )) {
            assertTrue(edit != block)
            inferredBlocked(edit)
            inferredBlocked(inferredClient(edit))
        }
    }

    @Test fun aScopedClientItemNeedsTheActualNativeClassNotAProjectNamesake() {
        defaultBuild()
        model()
        java("Peer", "package net.minecraftforge.client.model.generators; class ItemModelProvider {}")
        val block = scopedClient(itemLauncher)
        inferredBlocked(block)
        inferredBlocked(inferredClient(block))
        inferredBlocked(inferredClient(guardedClient(itemLauncher, true)))
    }

    @Test fun aCustomGeneratorAcquisitionIsNotCertifiedForGuardedItemModels() {
        defaultBuild()
        model()
        val event = measuredEvent
            .replace("java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider()",
                "DataGenerator getGenerator()")
            .replace("return super.getLookupProvider();", "return super.getGenerator();")
        java("MeasuredEvent", event)
        val block = scopedClient(itemLauncher)
        inferredBlocked(block)
        inferredBlocked(inferredClient(block))
        inferredBlocked(inferredClient(guardedClient(itemLauncher, false)))
    }

    @Test fun failedItemCertificationHasTheSameResidualReasonWithAndWithoutPriorResults() {
        defaultBuild()
        val writer = model()
        writer.writeText(writer.readText().replace("\"sample\"", "\"sample\".trim()"))
        java("Register", scopedClient(itemLauncher))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192ModelProvidersDatagen, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(2, dry.totalErrors, dry.toString())
        assertEquals(0, dry.totalChanges)
        val residual = dry.passResults.last()
        assertTrue(residual.errors.single().contains("dedicated model provider has not certified this complete graph"))
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        // Pipeline.summarizePass adds the pass's registered IDs. Compare raw
        // proofs to raw proofs, then check both rendered summaries unchanged.
        val pass = Forge1192DataProviders
        val direct = pass.analyze(root)
        assertEquals(direct, pass.analyze(root, dry.passResults.dropLast(1)))
        assertTrue(direct.registeredRuleIds.isEmpty() && direct.changes.isEmpty())
        assertEquals(direct, pass.apply(root))
        assertEquals(direct.errors, residual.errors)
        assertEquals(setOf("forge1192-datagen-provider"), pass.registeredRuleIds)
        assertEquals(pass.registeredRuleIds, residual.registeredRuleIds)
        assertTrue(residual.acceptedMatches.isEmpty() && residual.hiddenRuleChanges.isEmpty())
        assertEquals(residual, Pipeline(listOf(pass), dryRun = true).run(root).passResults.single())
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    private fun lookupObserver(receiver: String, reference: Boolean): String {
        val read = if (reference) "java.util.function.Supplier<?> selected = $receiver::getLookupProvider;"
            else "var selected = $receiver.getLookupProvider();"
        return """
            package sample;
            import net.minecraftforge.data.event.GatherDataEvent;
            public final class Observer {
                static Object inspect(GatherDataEvent source) {
                    LookupSource peer = new LookupSource();
                    $read
                    return selected;
                }
            }
        """.trimIndent()
    }

    private fun lookupPeer() = java("LookupSource", """
        package sample;
        public final class LookupSource {
            public Object getLookupProvider() { return this; }
        }
    """)

    private fun observeAfterRetirement(receiver: String, reference: Boolean, expected: String?) =
        observeOnWriter(lookupObserver(receiver, reference), expected)

    private fun observeOnWriter(observation: String, expected: String?) {
        defaultBuild()
        val writer = model()
        val source = guardedClient(itemLauncher, false)
        val launcher = java("Register", source)
        val peer = lookupPeer()
        val observer = java("Observer", observation)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val gate = Forge1192DataProviders
        val passes = listOf(Forge1192ModelProvidersDatagen, gate)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount })
        assertEquals(listOf(0, if (expected != null) 1 else 0), dry.passResults.map { it.errorCount })
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        val last = dry.passResults.last()
        assertEquals(gate.registeredRuleIds, last.registeredRuleIds)
        assertTrue(last.acceptedMatches.isEmpty() && last.fallbacks.isEmpty())
        if (expected != null) {
            val reason = last.errors.single()
            assertTrue("GatherDataEvent.getLookupProvider() is unavailable on Forge 1.19.2" in reason &&
                reason.endsWith("; $expected): $observer"), reason)
        }
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val moved = inferredClient(source).replace("var pack = producer.getPackOutput();", "")
            .replace("new NativeModel(pack, assets)", "new NativeModel(producer, assets)")
        val after = mapOf(
            launcher to moved, writer to before.getValue(writer).replace("PackOutput", "DataGenerator"),
            peer to before.getValue(peer), observer to observation
        )
        assertEquals(after, Forge1192DatagenSourcePass.readSources(root))
        val residual = gate.analyze(root)
        assertEquals(last.errors, residual.errors)
        assertEquals(residual, gate.apply(root))
        assertEquals(after, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun anInferredEventReadSurvivesAnIndependentWriterAndIsReported() {
        observeAfterRetirement("source", false, "retained lookup future")
    }

    @Test fun aBoundEventReferenceIsReportedWithoutClaimingItHasRun() {
        observeAfterRetirement("source", true, "retained lookup method reference")
    }

    @Test fun aLocalGetterAndReferenceAreIndependentOfTheEventObserver() {
        observeAfterRetirement("peer", false, null)
        observeAfterRetirement("peer", true, null)
    }

    private fun observerWithoutStockClaim(source: String) {
        val path = java("Observer", source)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val pass = Forge1192DataProviders
        val dry = pass.analyze(root)
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty() && dry.changes.isEmpty())
        assertEquals(dry, pass.apply(root))
        assertEquals(source, path.readText())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun anEventNameAloneCannotProveTheDeclaringOwnerOrTheArity() {
        defaultBuild()
        lookupPeer()
        for (reference in listOf(false, true)) {
            val text = lookupObserver("source", reference)
            observerWithoutStockClaim(text.replace("net.minecraftforge.data.event", "local"))
            observerWithoutStockClaim(text.replace("static Object inspect", "static <GatherDataEvent> Object inspect"))
            observerWithoutStockClaim(text.replace("static Object inspect", "static LookupSource source;\n    static Object inspect")
                .replace("GatherDataEvent source)", "GatherDataEvent data)"))
        }
        observerWithoutStockClaim(lookupObserver("source", false).replace("getLookupProvider()", "getLookupProvider(1)"))
    }

    @Test fun aProjectDeclarationCannotSupplyTheStockEventContract() {
        defaultBuild()
        lookupPeer()
        val path = root.resolve("src/main/java/net/minecraftforge/data/event/GatherDataEvent.java")
        path.parent.createDirectories()
        path.writeText("package net.minecraftforge.data.event; public class GatherDataEvent {" +
            " public Object getLookupProvider() { return this; } }")
        for (reference in listOf(false, true)) observerWithoutStockClaim(lookupObserver("source", reference))
    }

    @Test fun anUnprovedSourceRootDoesNotBecomeAStockEventDiagnostic() {
        defaultBuild()
        lookupPeer()
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'build/generated'\n")
        for (reference in listOf(false, true)) observerWithoutStockClaim(lookupObserver("source", reference))
    }

    private fun returnLookup(value: String, ret: String = "Object"): String =
        """
            package sample;
            import net.minecraftforge.data.event.GatherDataEvent;
            public final class Observer {
                static $ret inspect(GatherDataEvent source) {
                    LookupSource peer = new LookupSource();
                    return $value;
                }
            }
        """.trimIndent()

    @Test fun aReturnedEventGetterIsReportedWithoutChangingTheExpression() {
        observeOnWriter(returnLookup("source.getLookupProvider()"), "retained lookup invocation")
    }

    @Test fun aReturnedEventReferenceIsAReferenceNotAnAcquiredFuture() {
        observeOnWriter(returnLookup("source::getLookupProvider", "java.util.function.Supplier<?>"),
            "retained lookup method reference")
    }

    @Test fun aLambdaCapturesTheEventWithoutProvingThatItRuns() {
        observeOnWriter(returnLookup("() -> source.getLookupProvider()", "java.util.function.Supplier<?>"),
            "retained lookup invocation")
    }

    @Test fun aLocalResultAndALocalReferenceDoNotPointToTheEventParameter() {
        observeOnWriter(returnLookup("peer.getLookupProvider()"), null)
        observeOnWriter(returnLookup("peer::getLookupProvider", "java.util.function.Supplier<?>"), null)
    }

    @Test fun anAnonymousInitializerCanReadItsOwnFieldNamedLikeTheParameter() {
        observeOnWriter(returnLookup("new Object() { private final LookupSource source = new LookupSource();" +
            " final Object selected = source.getLookupProvider(); }"), null)
    }

    @Test fun anAnonymousMethodCanReferToItsOwnFieldNamedLikeTheParameter() {
        observeOnWriter(returnLookup("new Object() { private final LookupSource source = new LookupSource();" +
            " java.util.function.Supplier<?> read() { return source::getLookupProvider; } }"), null)
    }

    @Test fun anAnonymousConstructorArgumentStillUsesTheEnclosingParameter() {
        val text = returnLookup("new java.util.concurrent.atomic.AtomicReference<Object>(source.getLookupProvider())" +
            " { private final LookupSource source = new LookupSource(); }")
        observeOnWriter(text, "retained lookup invocation")
    }

    @Test fun aDirectFutureDiagnosisStillWinsOverAnEarlierNestedInvocation() {
        val text = returnLookup("captured").replace("return captured;",
            "java.util.function.Supplier<?> later = () -> source.getLookupProvider();" +
            " var captured = source.getLookupProvider(); return captured;")
        observeOnWriter(text, "retained lookup future")
    }

    @Test fun guardedBlockStatesKeepTheHelperAndGeneratorOutsideTheCondition() {
        for (block in listOf(false, true)) {
            val (writer, declared) = nativeClientProvider(false)
            // Includes the previously unsupported inferred registration block.
            moveSingleClientModel(writer, guardedClient(declared, block), "StateSheets")
        }
    }

    @Test fun scopedBlockStatesKeepBothGettersInsideTheOriginalClientArm() {
        val (writer, declared) = nativeClientProvider(false)
        moveSingleClientModel(writer, scopedClient(declared), "StateSheets")
    }

    @Test fun aStateNamespaceNeedsALiteralBeforeRetiringItsPackOutput() {
        val (writer, declared) = nativeClientProvider(false)
        val original = writer.readText()
        val block = scopedClient(declared)
        for (ns in listOf("\"sample\".trim()", "\"BAD_DOMAIN\"", "\"\"")) {
            val changed = original.replace("\"sample\"", ns)
            assertTrue(changed != original)
            writer.writeText(changed)
            inferredBlocked(block)
            inferredBlocked(inferredClient(block))
            inferredBlocked(inferredClient(guardedClient(declared, true)))
        }
    }

    @Test fun blockStatesDoNotOwnAnExtraReaderOrASecondRegistration() {
        val (_, declared) = nativeClientProvider(false)
        val block = scopedClient(declared)
        val call = "producer.addProvider(true, new StateSheets(pack, assets));"
        for (first in listOf(call, "java.util.function.Supplier<?> exposed = pack::toString;")) {
            val changed = block.replace(call, "$first\n            $call")
            assertTrue(changed != block)
            inferredBlocked(changed)
            inferredBlocked(inferredClient(changed))
        }
    }

    @Test fun aStateWriterMustKeepTheOriginalEventAndHelperBinding() {
        val (_, declared) = nativeClientProvider(false)
        val block = scopedClient(declared)
        for (changed in listOf(
            block.replace("includeClient()", "includeServer()"),
            block.replace("        }\n", "        } else { return; }\n"),
            block.replace("addProvider(true,", "addProvider(false,"),
            block.replace("StateSheets(pack, assets)", "StateSheets(pack, request.getExistingFileHelper())")
        )) {
            assertTrue(block != changed)
            inferredBlocked(changed)
            inferredBlocked(inferredClient(changed))
        }
    }

    @Test fun aProjectBlockStateProviderCannotBeProvedByItsHookAlone() {
        val (_, declared) = nativeClientProvider(false)
        java("Peer", "package net.minecraftforge.client.model.generators; class BlockStateProvider {}")
        val block = scopedClient(declared)
        inferredBlocked(block)
        inferredBlocked(inferredClient(block))
        inferredBlocked(inferredClient(guardedClient(declared, false)))
    }

    @Test fun stateRegistrationCannotDiscardAUserObservedGenerator() {
        val (_, declared) = nativeClientProvider(false)
        val event = measuredEvent
            .replace("java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider()",
                "DataGenerator getGenerator()")
            .replace("return super.getLookupProvider();", "return super.getGenerator();")
        assertTrue("DataGenerator getGenerator()" in event && "getLookupProvider" !in event)
        java("MeasuredEvent", event)
        val block = scopedClient(declared)
        inferredBlocked(block)
        inferredBlocked(inferredClient(block))
        inferredBlocked(inferredClient(guardedClient(declared, true)))
    }

    private fun scopedStateLabels(stateFirst: Boolean): String {
        val (_, declared) = nativeClientProvider(false)
        nativeClientProvider(true)
        val scope = scopedClient(declared)
        val calls = if (stateFirst) listOf(stateCall, labelCall) else listOf(labelCall, stateCall)
        fun registered(call: String) = "    " + call.replace("request.includeClient(),", "true,")
        check(registered(stateCall) in scope)
        return scope.replace(registered(stateCall), calls.joinToString("\n") { registered(it) })
    }

    private fun moveStateLabels(stateFirst: Boolean, transform: (String) -> String): Map<Path, String> {
        val source = transform(scopedStateLabels(stateFirst))
        val file = java("Register", source)
        val before = Forge1192DatagenSourcePass.readSources(root)
        assertEquals(3, before.size)
        val dry = Pipeline(pairedPasses, dryRun = true).run(root)
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(0, dry.totalSkipped)
        assertEquals(listOf(4, 0, 0), dry.passResults.map { it.changeCount })
        assertTrue(dry.passResults.first().changes.all { it.ruleId == "forge1192-native-model-provider" })
        assertTrue(dry.passResults.all { it.fallbacks.isEmpty() && it.refusals.isEmpty() })
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(pairedPasses).run(root).passResults)
        val caller = inferredClient(source).replace("var pack = producer.getPackOutput();", "")
            .replace("new StateSheets(pack, assets)", "new StateSheets(producer, assets)")
            .replace("new Labels(pack)", "new Labels(producer)")
        val expected = before.mapValues { (path, text) ->
            if (path == file) caller else text.replace("PackOutput", "DataGenerator")
        }
        assertEquals(expected, Forge1192DatagenSourcePass.readSources(root))
        val condition = caller.indexOf("request.includeClient()")
        val generator = caller.indexOf("request.getGenerator()")
        val helper = caller.indexOf("request.getExistingFileHelper()")
        assertTrue(condition in 0 until generator && generator < helper && helper < caller.indexOf("producer.addProvider("))
        assertEquals(condition, caller.lastIndexOf("request.includeClient()"))
        assertEquals(stateFirst, caller.indexOf("new StateSheets(") < caller.indexOf("new Labels("))
        val repeat = Pipeline(pairedPasses, dryRun = true).run(root)
        assertEquals(0, repeat.totalChanges)
        assertEquals(0, repeat.totalErrors)
        return expected
    }

    @Test fun scopedStateAndLocaleMoveBothWritersInEitherOrderWithoutASoundHandoff() {
        for (first in listOf(false, true)) {
            assertEquals(moveStateLabels(first) { it }, moveStateLabels(first, ::inferredClient))
        }
    }

    @Test fun scopedStateAndLocaleCanRetainInferredGeneratorAndHelperDeclarations() {
        for (first in listOf(false, true)) for (generator in listOf(false, true)) {
            moveStateLabels(first) { inferInputs(inferredClient(it), generator, true) }
        }
    }

    @Test fun anOpenOrDynamicallyNamedStateWriterKeepsTheLocaleWriterUnchanged() {
        val typed = scopedStateLabels(false)
        val writer = root.resolve("src/main/java/sample/StateSheets.java")
        val original = writer.readText()
        for (edit in listOf(original.replace("public final class", "public class"),
            original.replace("\"sample\"", "\"sample\".trim()"))) {
            assertTrue(edit != original)
            writer.writeText(edit)
            inferredBlocked(typed)
            inferredBlocked(inferredClient(typed))
        }
    }

    @Test fun aStateAndLocaleGroupCannotPublishWithAnOpenOrCustomLocaleWriter() {
        val typed = scopedStateLabels(true)
        val writer = root.resolve("src/main/java/sample/Labels.java")
        val original = writer.readText()
        for (edit in listOf(original.replace("public final class", "public class"),
            original.replace("\"en_us\"", "java.util.Locale.ROOT.toString()"))) {
            assertTrue(edit != original)
            writer.writeText(edit)
            inferredBlocked(typed)
            inferredBlocked(inferredClient(typed))
        }
    }

    @Test fun anUnconsumedOutputInAScopedStateAndLocaleGraphHoldsBothWriters() {
        val typed = scopedStateLabels(false)
        for (extra in listOf("java.util.function.Supplier<?> kept = pack::toString;", "Object other = pack;")) {
            val changed = typed.replace("        }\n", "            $extra\n        }\n")
            assertTrue(typed != changed)
            inferredBlocked(changed)
            inferredBlocked(inferredClient(changed))
        }
    }

    @Test fun scopedStateAndLocaleMustUseExactlyTheTwoOriginalInputsAndOneClientEdge() {
        val typed = scopedStateLabels(false)
        for (other in listOf(
            typed.replace("Labels(pack)", "Labels(other)"),
            typed.replace("pack, assets", "pack, request.getExistingFileHelper()"),
            typed.replace("true, new Labels", "request.includeClient(), new Labels"),
            typed.replace("        }\n", "        } else { return; }\n")
        )) {
            assertTrue(typed != other)
            inferredBlocked(other)
            inferredBlocked(inferredClient(other))
        }
    }

    @Test fun equalLookingStateAndLocaleDeclarationsInDifferentLaunchersCannotBeJoined() {
        val typed = scopedStateLabels(false)
        fun alternate(old: String, alias: String, sdk: String) {
            val text = root.resolve("src/main/java/sample/$old.java").readText()
                .replace(old, alias).replace("import $sdk;", "")
                .replace("extends " + sdk.substringAfterLast('.'), "extends $sdk")
            check("extends $sdk" in text)
            java(alias, text)
        }
        alternate("StateSheets", "AnotherState", "net.minecraftforge.client.model.generators.BlockStateProvider")
        alternate("Labels", "AnotherLocale", "net.minecraftforge.common.data.LanguageProvider")
        for (source in listOf(typed, inferredClient(typed))) {
            java("OtherRegister", source.replace("class Register", "class OtherRegister")
                .replace("new Labels(", "new AnotherLocale("))
            inferredBlocked(source.replace("new StateSheets(", "new AnotherState("))
            assertTrue(Forge1192ModelProvidersDatagen.analyze(root).errors.single()
                .contains("one scoped state and language output declaration"))
        }
    }

    private fun guardedModelPair(item: Boolean, scoped: Boolean, first: Boolean): String {
        nativeClientProvider(true)
        if (item) model() else nativeClientProvider(false)
        val pair = if (scoped) scopedClientPair(first) else clientPairSource(first)
        return pair.replace("new Chimes(", if (item) "new NativeModel(" else "new StateSheets(")
    }

    private fun checkGuardedPair(item: Boolean, scoped: Boolean) {
        fun move(first: Boolean, inferred: Boolean): Map<Path, String> {
            val declared = guardedModelPair(item, scoped, first)
            val file = java("Register", if (inferred) inferredClient(declared) else declared)
            val before = Forge1192DatagenSourcePass.readSources(root)
            assertEquals(3, before.size)
            val dry = Pipeline(pairedPasses, dryRun = true).run(root)
            assertEquals(0, dry.totalErrors, dry.toString())
            assertEquals(listOf(4, 0, 0), dry.passResults.map { it.changeCount })
            assertTrue(dry.passResults.all { it.fallbacks.isEmpty() && it.refusals.isEmpty() && it.skipped.isEmpty() })
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry.passResults, Pipeline(pairedPasses).run(root).passResults)
            val caller = inferredClient(declared).replace("var pack = producer.getPackOutput();", "")
                .replace("(pack, assets)", "(producer, assets)").replace("Labels(pack)", "Labels(producer)")
            val expected = before.mapValues { (path, text) ->
                if (path == file) caller else text.replace("PackOutput", "DataGenerator")
            }
            assertEquals(expected, Forge1192DatagenSourcePass.readSources(root))
            val gate = caller.indexOf("request.includeClient()")
            val generator = caller.indexOf("request.getGenerator()")
            val helper = caller.indexOf("request.getExistingFileHelper()")
            assertEquals(gate, caller.lastIndexOf("request.includeClient()"))
            assertTrue(generator in 0 until helper && gate in 0 until caller.indexOf("producer.addProvider("))
            assertEquals(scoped, generator > gate)
            assertEquals(scoped, helper > gate)
            assertEquals(first, caller.indexOf("(producer, assets)") < caller.indexOf("Labels(producer)"))
            val repeat = Pipeline(pairedPasses, dryRun = true).run(root)
            assertEquals(0, repeat.totalChanges)
            assertEquals(0, repeat.totalErrors)
            return expected
        }
        for (first in listOf(false, true)) assertEquals(move(first, false), move(first, true))
    }

    @Test fun outerStateAndLocaleKeepBothGettersBeforeTheClientBranch() {
        checkGuardedPair(item = false, scoped = false)
    }

    @Test fun itemAndLocaleShareExactlyOneClientEdgeWithEitherDeclarationOwner() {
        for (inside in listOf(false, true)) checkGuardedPair(item = true, scoped = inside)
    }

    @Test fun helperAndGeneratorMayRetainTheirOwnInferredDeclarationsForAClientModelPair() {
        for (inside in listOf(false, true)) for (first in listOf(false, true)) {
            val source = inferredClient(guardedModelPair(true, inside, first))
            preservesEventInputs(inferInputs(source, first, true), Forge1192ModelProvidersDatagen, 2)
        }
    }

    @Test fun aPairedItemNeedsOneDefaultCacheNameAndALiteralNamespace() {
        val declared = guardedModelPair(true, true, false)
        val writer = root.resolve("src/main/java/sample/NativeModel.java")
        val original = writer.readText()
        for (edit in listOf(original.replace("\"sample\"", "\"sample\".trim()"),
            original.replace("\"sample\"", "\"BAD\""),
            original.replace("    @Override", "    @Override public String getName() { return \"custom\"; }\n    @Override"))) {
            assertTrue(original != edit)
            writer.writeText(edit)
            inferredBlocked(declared)
            inferredBlocked(inferredClient(declared))
        }
    }

    @Test fun anOuterPairRejectsAnExtraReadOrAnUnprovedOwnerWithoutPartialPublication() {
        val source = inferredClient(guardedModelPair(false, false, false))
        for (other in listOf(
            source.replace("        }\n", "            java.util.function.Supplier<?> kept = pack::toString;\n        }\n"),
            source.replace("true, new Labels", "request.includeClient(), new Labels"),
            source.replace("request.includeClient()", "request.includeServer()"),
            source.replace("        }\n", "        } else { return; }\n"),
            source.replace("pack, assets", "pack, request.getExistingFileHelper()")
        )) {
            assertTrue(other != source)
            inferredBlocked(other)
        }
        val writer = root.resolve("src/main/java/sample/StateSheets.java")
        writer.writeText(writer.readText().replace("public final class", "public class"))
        inferredBlocked(source)
    }

    @Test fun aSingleHelperWriterCannotClaimAnOuterPairWithAnUncertifiedOneArgumentClass() {
        val source = inferredClient(guardedModelPair(true, false, true))
        val label = root.resolve("src/main/java/sample/Labels.java")
        val code = label.readText().replace("import net.minecraftforge.common.data.LanguageProvider;", "")
            .replace("extends LanguageProvider", "extends net.minecraftforge.common.data.LanguageProvider")
        check("extends net.minecraftforge.common.data.LanguageProvider" in code)
        label.writeText(code)
        inferredBlocked(source)
    }

    @Test fun outerPairIdentityDoesNotComeFromIdenticalLocalSpellingsInTwoHandlers() {
        val source = inferredClient(guardedModelPair(false, false, true))
        fun alias(old: String, name: String, owner: String) {
            val original = root.resolve("src/main/java/sample/$old.java").readText()
            val sdk = owner.substringAfterLast('.')
            java(name, original.replace(old, name).replace("import $owner;", "").replace("extends $sdk", "extends $owner"))
        }
        alias("Labels", "OtherLabels", "net.minecraftforge.common.data.LanguageProvider")
        alias("StateSheets", "OtherStates", "net.minecraftforge.client.model.generators.BlockStateProvider")
        java("Another", source.replace("class Register", "class Another").replace("new Labels(", "new OtherLabels("))
        inferredBlocked(source.replace("new StateSheets(", "new OtherStates("))
        assertTrue(Forge1192ModelProvidersDatagen.analyze(root).errors.single()
            .contains("one scoped state and language output declaration"))
    }

    private fun dualModels(scoped: Boolean, locale: Boolean, itemFirst: Boolean): String {
        val (_, declared) = nativeClientProvider(false)
        model()
        if (locale) nativeClientProvider(true)
        val ordered = mutableListOf(stateCall, itemCall)
        if (locale) ordered.add(1, labelCall)
        if (itemFirst) ordered.reverse()
        fun registration(line: String) = "    " + line.replace("request.includeClient(),", "true,")
        val calls = ordered.joinToString("\n") { registration(it) }
        return if (scoped) scopedClient(declared).replace(registration(stateCall), calls)
        else declared.replace(stateCall, "        if (request.includeClient()) {\n$calls\n        }")
    }

    private fun verifyDualModels(locale: Boolean, scoped: Boolean) {
        val count = if (locale) 3 else 2
        fun move(first: Boolean, infer: Boolean): Map<Path, String> {
            val declared = dualModels(scoped, locale, first)
            val file = java("Register", if (infer) inferredClient(declared) else declared)
            val before = Forge1192DatagenSourcePass.readSources(root)
            assertEquals(count + 1, before.size)
            val dry = Pipeline(pairedPasses, dryRun = true).run(root)
            assertEquals(listOf(2 * count, 0, 0), dry.passResults.map { it.changeCount }, dry.toString())
            assertEquals(0, dry.totalErrors)
            assertTrue(dry.passResults.all { it.refusals.isEmpty() && it.skipped.isEmpty() && it.fallbacks.isEmpty() })
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry.passResults, Pipeline(pairedPasses).run(root).passResults)
            val caller = inferredClient(declared).replace("var pack = producer.getPackOutput();", "")
                .replace("(pack, assets)", "(producer, assets)").replace("Labels(pack)", "Labels(producer)")
            val expected = before.mapValues { (path, source) ->
                if (path == file) caller else source.replace("PackOutput", "DataGenerator")
            }
            assertEquals(expected, Forge1192DatagenSourcePass.readSources(root))
            val branch = caller.indexOf("request.includeClient()")
            assertEquals(branch, caller.lastIndexOf("request.includeClient()"))
            assertTrue(branch in 0 until caller.indexOf("producer.addProvider("))
            assertEquals(scoped, caller.indexOf("request.getGenerator()") > branch)
            assertEquals(scoped, caller.indexOf("request.getExistingFileHelper()") > branch)
            assertEquals(first, caller.indexOf("new NativeModel(") < caller.indexOf("new StateSheets("))
            val next = Pipeline(pairedPasses, dryRun = true).run(root)
            assertEquals(0, next.totalChanges)
            assertEquals(0, next.totalErrors)
            return expected
        }
        for (first in listOf(true, false)) assertEquals(move(first, false), move(first, true))
    }

    @Test fun twoDistinctModelOwnersCanShareOneExistingHelper() {
        for (scoped in listOf(false, true)) verifyDualModels(locale = false, scoped = scoped)
    }

    @Test fun bothModelOwnersAndTheLocaleWriterMoveInAClosedSet() {
        for (scoped in listOf(false, true)) verifyDualModels(locale = true, scoped = scoped)
    }

    @Test fun threeGuardedWritersRetainTheOriginalInferredInputDeclarations() {
        for (scoped in listOf(true, false)) {
            val source = inferredClient(dualModels(scoped, true, true))
            preservesEventInputs(inferInputs(source, true, true), Forge1192ModelProvidersDatagen, 3)
        }
    }

    @Test fun oneUnprovenWriterHoldsAllThreeOriginalFilesAndTheLauncher() {
        val source = dualModels(true, true, true)
        val writer = root.resolve("src/main/java/sample/NativeModel.java")
        val original = writer.readText()
        for (edit in listOf(original.replace("public final class", "public class"),
            original.replace("\"sample\"", "\"sample\".trim()"),
            original.replace("registerModels()", "customModels()"))) {
            check(edit != original)
            writer.writeText(edit)
            inferredBlocked(source)
            inferredBlocked(inferredClient(source))
        }
    }

    @Test fun theGroupCannotInferARepeatedRoleOrASecondHelperInvocation() {
        for (inside in listOf(false, true)) {
            val source = inferredClient(dualModels(inside, true, true))
            for (other in listOf(
                source.replace("NativeModel(pack, assets)", "StateSheets(pack, assets)"),
                source.replace("StateSheets(pack, assets)", "StateSheets(pack, request.getExistingFileHelper())"),
                source.replace("true, new Labels", "false, new Labels"),
                source.replace("true, new NativeModel", "request.includeClient(), new NativeModel")
            )) {
                check(other != source)
                inferredBlocked(other)
            }
        }
    }

    @Test fun anotherReadOrAnElseCannotJoinAnOtherwiseClosedGroup() {
        for (inside in listOf(false, true)) {
            val source = inferredClient(dualModels(inside, true, false))
            for (tail in listOf("} else { return; }", "    java.util.function.Supplier<?> saved = pack::toString;\n        }")) {
                val other = source.replace("        }\n", "        $tail\n")
                check(other != source)
                inferredBlocked(other)
            }
        }
    }

    @Test fun twoModelConstructorsNeedBothDeclaredNativeRoles() {
        val source = dualModels(true, false, false)
        val item = root.resolve("src/main/java/sample/NativeModel.java")
        val alias = item.readText().replace("import net.minecraftforge.client.model.generators.ItemModelProvider;", "")
            .replace("extends ItemModelProvider", "extends net.minecraftforge.client.model.generators.ItemModelProvider")
        check("extends net.minecraftforge.client.model.generators.ItemModelProvider" in alias)
        item.writeText(alias)
        inferredBlocked(source)
        inferredBlocked(inferredClient(source))
    }

    private fun capturedStateCall(pair: Boolean, late: Boolean): String {
        val text = if (pair) sharedLauncher(false, false) else nativeClientProvider(false).second
        val point = if (late) "producer.addProvider" else "DataGenerator producer"
        val offset = text.indexOf("        $point")
        val capture = (if (late) "var" else "final boolean") + " selected = request.includeClient();"
        return text.substring(0, offset) + "        $capture\n" + text.substring(offset)
            .replace("addProvider(request.includeClient(),", "addProvider(selected,")
    }

    private fun exactCapturedFlow(pair: Boolean, late: Boolean) =
        exactCapturedWriter(Forge1192ModelProvidersDatagen, if (pair) 2 else 1) { capturedStateCall(pair, late) }

    private fun exactCapturedWriter(pass: Pass, count: Int, project: () -> String) {
        for (inferred in listOf(false, true)) {
            val declared = project()
            val source = if (inferred) inferredClient(declared) else declared
            val caller = java("Register", source)
            val original = Forge1192DatagenSourcePass.readSources(root)
            val passes = listOf(pass, Forge1192DataProviders)
            val dry = Pipeline(passes, dryRun = true).run(root)
            assertEquals(listOf(2 * count, 0), dry.passResults.map { it.changeCount })
            assertEquals(0, dry.totalErrors, dry.toString())
            assertEquals(original, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
            val launch = inferredClient(declared).replace("var pack = producer.getPackOutput();", "")
                .replace("(pack, assets)", "(producer, assets)").replace("Labels(pack)", "Labels(producer)")
            assertEquals(original.mapValues { (p, code) ->
                if (p == caller) launch else code.replace("PackOutput", "DataGenerator")
            }, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
        }
    }

    @Test fun earlyClientBooleanStaysBeforeTheGeneratorRead() = exactCapturedFlow(false, false)

    @Test fun lateClientVarRemainsOneReadBeforeTwoEagerRegistrations() = exactCapturedFlow(true, true)

    @Test fun thePositionAndNumberOfCapturedWritersAreIndependent() {
        exactCapturedFlow(false, true)
        exactCapturedFlow(true, false)
        preservesEventInputs(inferInputs(inferredClient(capturedStateCall(true, false)), true, true),
            Forge1192ModelProvidersDatagen, 2)
    }

    @Test fun aReassignedOrObservedFlagIsNotAnExclusiveCapture() {
        val source = capturedStateCall(true, true)
        for (extra in listOf("selected = false;", "boolean copy = selected;", "boolean copy = request.includeClient();")) {
            val changed = source.replace("selected = request.includeClient();", "selected = request.includeClient(); $extra")
            assertTrue(changed != source)
            inferredBlocked(changed)
            inferredBlocked(inferredClient(changed))
        }
    }

    @Test fun onlyTheNativeEventDeterminesThisClientFlag() {
        val source = capturedStateCall(true, true)
        java("Selection", "package sample; final class Selection { static boolean includeClient() { return false; } }")
        for (other in listOf("Selection.includeClient()", "request.includeServer()",
                "request.includeClient() && request.includeServer()", "false", "!request.includeClient()")) {
            val changed = source.replace("request.includeClient()", other)
            inferredBlocked(changed)
            inferredBlocked(inferredClient(changed))
        }
    }

    @Test fun boxedFlagsOrSplitEligibilityDoNotShareTheCapture() {
        val source = capturedStateCall(true, true)
        for (changed in listOf(
                source.replace("var selected", "Boolean selected"),
                source.replace("selected, new Labels", "request.includeClient(), new Labels"),
                source.replace("selected, new Labels", "true, new Labels"),
                source.replace("selected, new Labels", "!selected, new Labels"))) {
            assertTrue(changed != source)
            inferredBlocked(changed)
            inferredBlocked(inferredClient(changed))
        }
    }

    @Test fun aSavedFlagDoesNotRelaxTheVirtualGeneratorContract() {
        val source = capturedStateCall(false, false)
        java("MeasuredEvent", measuredEvent
            .replace("java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider()",
                "DataGenerator getGenerator()")
            .replace("return super.getLookupProvider();", "return super.getGenerator();"))
        inferredBlocked(source)
        inferredBlocked(inferredClient(source))
    }

    @Test fun aRetainedOutputPreventsRetiringTheDeclarationForSavedFlags() {
        val source = capturedStateCall(true, false).replace("producer.addProvider(selected, new Labels",
            "Object retained = pack;\n        producer.addProvider(selected, new Labels")
        assertTrue("Object retained" in source)
        inferredBlocked(source)
        inferredBlocked(inferredClient(source))
    }

    private val aliasRead = "Object witness = mirror.getPackOutput();"
    private val aliasRef = "java.util.function.Supplier<?> saved = mirror::getPackOutput;"

    @Test fun aCopiedGeneratorStillRequiresItsStockGetterForEveryTypedWriter() {
        for (type in listOf("final var", "DataGenerator", "net.minecraft.data.DataGenerator")) {
            checkTypedGetter(withReference(typedGroup, "$type mirror = producer; $aliasRead"), true)
        }
    }

    @Test fun theAliasReferenceIsAReadRegardlessOfTheParserScopeKind() {
        val (_, text) = nativeClientProvider(false)
        for (source in listOf(text, inferredClient(text), inferInputs(inferredClient(text), true, true))) {
            getterHeld(withReference(source, "final var mirror = producer; $aliasRef"))
            getterHeld(withReference(source, "var mirror = (producer); " +
                aliasRef.replace("mirror::", "(mirror)::")))
        }
    }

    @Test fun receiverCopiesResolveInsideADeferredOrNestedRead() {
        val prefix = "DataGenerator copy = (producer);"
        checkTypedGetter(withReference(typedGroup,
            "$prefix if (request.includeClient()) { var mirror = copy; $aliasRead }"), true)
        checkTypedGetter(withReference(typedGroup,
            "$prefix Runnable deferred = () -> { var mirror = copy; $aliasRead };"), true)
        val reference = "if (request.includeClient()) { final var mirror = copy; $aliasRef }"
        getterHeld(withReference(sharedLauncher(false, false), "$prefix $reference"))
    }

    @Test fun aSoundWriterAlsoOwnsTheOriginalGeneratorReferenceChain() {
        chimes()
        val extra = "var primary = producer; final var mirror = primary; $aliasRef"
        getterHeld(withReference(soundLauncher, extra), Forge1192SoundDefinitionsDatagen)
    }

    @Test fun aProjectInstanceAndItsCopiedReceiverKeepBothReads() {
        val text = typedGroup.replace("    static Object getPackOutput()", "    Object getPackOutput()")
        checkTypedGetter(withReference(text,
            "final var peer = new Register(); final var mirror = peer; $aliasRead $aliasRef"), false)
    }

    @Test fun aLaterAliasDoesNotOwnAnEarlierFieldRead() {
        val text = typedGroup.replace("    static Object getPackOutput()",
            "    static Register mirror = new Register();\n    Object getPackOutput()")
        checkTypedGetter(withReference(text, "$aliasRead $aliasRef final var mirror = producer;"), false)
    }

    @Test fun anAnonymousFieldHidesAnOuterGeneratorCopy() {
        val text = typedGroup.replace("    static Object getPackOutput()", "    Object getPackOutput()")
        checkTypedGetter(withReference(text, "final var mirror = producer; Object nested = new Object() { " +
            "Register mirror = new Register(); $aliasRead $aliasRef };"), false)
    }

    @Test fun generatorCopiesCanStillBeUsedForOtherMembers() {
        checkTypedGetter(withReference(typedGroup, "final var mirror = producer; " +
            "Object witness = mirror.toString(); java.util.function.Supplier<?> saved = mirror::toString;"), false)
    }

    @Test fun anotherGeneratorReadOnTheGatheringEventStillOwnsTheGetter() {
        checkTypedGetter(withReference(typedGroup, "Object sample = request.getGenerator().getPackOutput();"), true)
        checkTypedGetter(withReference(typedGroup,
            "java.util.function.Supplier<?> sample = () -> ((request).getGenerator()).getPackOutput();"), true)
    }

    @Test fun aReacquisitionCanPrecedeTheLauncherLocal() {
        val place = "        DataGenerator producer ="
        val input = typedGroup.replace(place,
            "        final var mirror = request.getGenerator(); $aliasRead\n$place")
        checkTypedGetter(input, true)
    }

    @Test fun aFreshGeneratorAndItsNestedCopiesAreNotAnUnrelatedProjectReceiver() {
        for (type in listOf("final var", "DataGenerator", "net.minecraft.data.DataGenerator")) {
            checkTypedGetter(withReference(typedGroup,
                "$type copy = (request.getGenerator()); if (request.includeClient()) { var mirror = copy; $aliasRead }"),
                true)
        }
    }

    @Test fun aSecondAcquisitionCanAlsoBeTheMethodReferenceReceiver() {
        val (_, text) = nativeClientProvider(false)
        for (source in listOf(text, inferredClient(text), inferInputs(inferredClient(text), true, true))) {
            getterHeld(withReference(source, "final var mirror = request.getGenerator(); $aliasRef"))
            getterHeld(withReference(source, aliasRef.replace("mirror::", "(request).getGenerator()::")))
        }
    }

    @Test fun aSoundWriterAlsoHoldsAReacquiredReferenceFromTheGatheringParameter() {
        chimes()
        val extra = "var copy = request.getGenerator(); final var mirror = (copy); $aliasRef"
        getterHeld(withReference(soundLauncher, extra), Forge1192SoundDefinitionsDatagen)
    }

    private val peerGeneratorGroup = typedGroup.replace("    static Object getPackOutput()",
        "    Register getGenerator() { return this; }\n    Object getPackOutput()")

    @Test fun aProjectFactoryCanExposeBothMethodsWithoutOwningTheSdkContract() {
        checkTypedGetter(withReference(peerGeneratorGroup, "Register fallback = new Register(); " +
            "Object result = fallback.getGenerator().getPackOutput(); var mirror = fallback.getGenerator(); " +
            "$aliasRead $aliasRef"), false)
    }

    @Test fun anAnonymousFieldHidesTheGatheringParameter() {
        checkTypedGetter(withReference(peerGeneratorGroup, "Object nested = new Object() { " +
            "Register request = new Register(); Object result = request.getGenerator().getPackOutput(); " +
            "java.util.function.Supplier<?> saved = request.getGenerator()::getPackOutput; };"), false)
    }

    @Test fun unrelatedMembersOnAReacquiredGeneratorStillRunAtTheirOriginalSites() {
        checkTypedGetter(withReference(typedGroup, "Object witness = request.getGenerator().toString(); " +
            "java.util.function.Supplier<?> saved = request.getGenerator()::toString;"), false)
    }

    private fun savedItemProject(order: List<String>, late: Boolean): String {
        defaultBuild()
        model()
        if (stateCall in order) nativeClientProvider(false)
        if (labelCall in order) nativeClientProvider(true)
        val point = if (late) soundCall else "        DataGenerator producer ="
        val type = if (late) "var" else "final boolean"
        val capture = "        $type enabled = request.includeClient();"
        val calls = order.joinToString("\n") { it.replace("request.includeClient(),", "enabled,") }
        return soundLauncher.replace(point, "$capture\n$point").replace(soundCall, calls)
    }

    private fun exactSavedItemProject(order: List<String>, late: Boolean) {
        for (inferred in listOf(false, true)) {
            val declared = savedItemProject(order, late)
            val source = if (inferred) inferredClient(declared) else declared
            val file = java("Register", source)
            val original = Forge1192DatagenSourcePass.readSources(root)
            assertEquals(order.size + 1, original.size)
            val passes = listOf(Forge1192ModelProvidersDatagen, Forge1192DataProviders)
            val dry = Pipeline(passes, dryRun = true).run(root)
            assertEquals(listOf(2 * order.size, 0), dry.passResults.map { it.changeCount })
            assertEquals(0, dry.totalErrors, dry.toString())
            assertEquals(original, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
            val expected = inferredClient(declared).replace("var pack = producer.getPackOutput();", "")
                .replace("(pack, assets)", "(producer, assets)").replace("Labels(pack)", "Labels(producer)")
            assertEquals(original.mapValues { (path, code) ->
                if (path == file) expected else code.replace("PackOutput", "DataGenerator")
            }, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
        }
    }

    @Test fun theSavedClientGateMayPrecedeTheItemGenerator() =
        exactSavedItemProject(listOf(itemCall), false)

    @Test fun bothHelperWritersKeepTheirOrderAndOneLateClientRead() =
        exactSavedItemProject(listOf(itemCall, stateCall), true)

    @Test fun anItemWriterAndATranslatorCanOwnOneSavedBoolean() =
        exactSavedItemProject(listOf(labelCall, itemCall), false)

    @Test fun threeRolesCanShareOneGateAndOneExistingHelper() {
        val order = listOf(labelCall, stateCall, itemCall)
        exactSavedItemProject(order, false)
        preservesEventInputs(inferInputs(inferredClient(savedItemProject(order, true)), true, true),
            Forge1192ModelProvidersDatagen, 3)
    }

    @Test fun aThirdProviderCannotUseADifferentClientDecision() {
        val source = savedItemProject(listOf(labelCall, stateCall, itemCall), false)
        for (expression in listOf("request.includeClient()", "true", "!enabled")) {
            val mixed = source.replace("enabled, new NativeModel", "$expression, new NativeModel")
            assertTrue(mixed != source)
            inferredBlocked(mixed)
            inferredBlocked(inferredClient(mixed))
        }
    }

    @Test fun aSharedFlagDoesNotOpenTheItemModelClassOrItsNamespace() {
        val source = savedItemProject(listOf(itemCall, stateCall), true)
        val item = root.resolve("src/main/java/sample/NativeModel.java")
        val code = item.readText()
        for (altered in listOf(code.replace("public final class", "public class"),
                code.replace("\"sample\"", "String.valueOf(\"sample\")"),
                code.replace("    @Override", "    public String getName() { return \"custom\"; }\n    @Override"))) {
            assertTrue(altered != code)
            item.writeText(altered)
            inferredBlocked(source)
            inferredBlocked(inferredClient(source))
        }
    }

    @Test fun neitherASavedBooleanNorTheSharedOutputMayEscape() {
        val source = savedItemProject(listOf(itemCall, stateCall, labelCall), true)
        for (extra in listOf("boolean copy = enabled;", "enabled = false;", "Object saved = pack;",
                "java.util.function.Supplier<?> saved = pack::toString;")) {
            val observed = withReference(source, extra)
            inferredBlocked(observed)
            inferredBlocked(inferredClient(observed))
        }
    }

    // Both single-provider projects intentionally stay eager. The branch
    // condition is a local value read at its original declaration site.
    private fun savedClientWriter(sound: Boolean, late: Boolean): String {
        val source = if (sound) { chimes(); soundLauncher } else nativeClientProvider(true).second
        val point = if (late) "        producer.addProvider" else "        DataGenerator producer ="
        val capture = (if (late) "var" else "final boolean") + " register = request.includeClient();"
        return source.replace(point, "        $capture\n$point")
            .replace("addProvider(request.includeClient(),", "addProvider(register,")
    }

    @Test fun aSingleLanguageWriterKeepsItsCapturedGateAndDoesNotAcquireAHelper() {
        for (late in listOf(false, true)) exactCapturedWriter(Forge1192ModelProvidersDatagen, 1) {
            savedClientWriter(false, late)
        }
        preservesEventInputs(inferInputs(inferredClient(savedClientWriter(false, true)), true, false),
            Forge1192ModelProvidersDatagen, 1)
    }

    @Test fun aSingleSoundWriterKeepsItsOriginalGeneratorHelperAndDecisionOrder() {
        for (late in listOf(false, true)) exactCapturedWriter(Forge1192SoundDefinitionsDatagen, 1) {
            savedClientWriter(true, late)
        }
        preservesEventInputs(inferInputs(inferredClient(savedClientWriter(true, false)), true, true),
            Forge1192SoundDefinitionsDatagen, 1)
    }

    @Test fun boxedOrComputedLanguageGatesAreNotPrimitiveEventCaptures() {
        val base = savedClientWriter(false, false)
        for (other in listOf(base.replace("final boolean", "Boolean"),
                base.replace("request.includeClient()", "request.includeClient() && request.includeServer()"))) {
            assertTrue(other != base)
            inferredBlocked(other)
            inferredBlocked(inferredClient(other))
        }
    }

    @Test fun anEscapeInEitherSingleSoundBindingHoldsTheCompleteResult() {
        val base = savedClientWriter(true, true)
        for (other in listOf("boolean backup = register;", "java.util.function.Supplier<?> saved = pack::toString;")) {
            val escaped = withReference(base, other)
            inferredBlocked(escaped, Forge1192SoundDefinitionsDatagen)
            inferredBlocked(inferredClient(escaped), Forge1192SoundDefinitionsDatagen)
        }
    }

    @Test fun aHelperIsNotEvidenceForAnUnprovedSoundNamespace() {
        val source = savedClientWriter(true, false)
        val path = root.resolve("src/main/java/sample/Chimes.java")
        val original = path.readText()
        val changed = original.replace("\"sample\"", "\"sample\".trim()")
        assertTrue(changed != original)
        path.writeText(changed)
        inferredBlocked(source, Forge1192SoundDefinitionsDatagen)
        inferredBlocked(inferredClient(source), Forge1192SoundDefinitionsDatagen)
    }

    private fun savedPair(soundFirst: Boolean): String {
        val point = if (soundFirst) soundCall else "        DataGenerator producer ="
        val type = if (soundFirst) "var" else "final boolean"
        val calls = if (soundFirst) "$soundCall\n$labelCall" else "$labelCall\n$soundCall"
        return soundLauncher.replace(point, "        $type enable = request.includeClient();\n$point")
            .replace(soundCall, calls).replace("addProvider(request.includeClient(),", "addProvider(enable,")
    }

    @Test fun oneEarlyDecisionIsSharedAcrossTwoDistinctPasses() {
        val source = savedPair(false)
        assertEquals(pairedMove(source), pairedMove(inferredClient(source)))
    }

    @Test fun soundMayComeFirstWithAnAlreadyCapturedDecision() {
        val source = savedPair(true)
        assertEquals(pairedMove(source), pairedMove(inferredClient(source)))
        pairedMove(inferInputs(inferredClient(source), true, true))
    }

    @Test fun aChangedSoundDecisionDoesNotAllowPublishingLanguageAlone() {
        val source = savedPair(false).replace("enable, new Chimes", "!enable, new Chimes")
        assertTrue("!enable" in source)
        pairedHold(source)
        pairedHold(inferredClient(source))
    }

    @Test fun anUncertifiedPartnerKeepsTheLanguageWriterAndWholeLaunchUntouched() {
        for (source in listOf(savedPair(true), inferredClient(savedPair(false)))) {
            pairedHold(source) { it.replace("\"sample\", helper", "\"sample\".trim(), helper") }
            pairedHold(source) { it.replace("final class", "class") }
        }
    }

    @Test fun aSavedDecisionStillRequiresBothExactOutputUses() {
        for (source in listOf(savedPair(false), inferredClient(savedPair(true)))) {
            pairedHold(withReference(source, "java.util.function.Supplier<?> escaped = pack::toString;"))
            pairedHold(withReference(source, "boolean copy = enable;"))
        }
    }

    private fun savedBranch(source: String, type: String = "final boolean"): String {
        val head = "        if (request.includeClient()) {"
        require(head in source)
        return source.replaceFirst(head, "        $type enabled = request.includeClient();\n        if (enabled) {")
    }

    @Test fun aSavedPredicateKeepsTheTranslatorGettersInsideTheSelectedArm() =
        exactCapturedWriter(Forge1192ModelProvidersDatagen, 1) {
            savedBranch(scopedClient(nativeClientProvider(true).second))
        }

    @Test fun aSavedPredicateDoesNotConstructTheSoundWriterWhenFalse() =
        exactCapturedWriter(Forge1192SoundDefinitionsDatagen, 1) {
            chimes()
            savedBranch(scopedClient(soundLauncher), "var")
        }

    @Test fun bothProjectedWritersKeepAClientOnlyDecision() {
        for (first in listOf(false, true)) {
            val source = savedBranch(scopedClientPair(first), "var")
            assertEquals(pairedMove(source), pairedMove(inferredClient(source)))
            pairedMove(inferInputs(inferredClient(source), true, true))
        }
    }

    @Test fun allScopedModelRolesUseThePriorDecisionWithoutHoisting() {
        for (first in listOf(false, true)) exactCapturedWriter(Forge1192ModelProvidersDatagen, 3) {
            savedBranch(dualModels(true, true, first))
        }
    }

    @Test fun theCapturedBlockOnlyAcceptsTheDirectClientPredicate() {
        val text = savedBranch(scopedClient(nativeClientProvider(true).second))
        for (gate in listOf("request.includeServer()", "!request.includeClient()", "true", "Boolean.TRUE")) {
            val changed = text.replace("request.includeClient()", gate)
            assertTrue(text != changed)
            inferredBlocked(changed)
            inferredBlocked(inferredClient(changed))
        }
    }

    @Test fun anAlternateArmOrAnAdditionalFlagReadHoldsBothWriters() {
        val source = savedBranch(scopedClientPair(true))
        for (changed in listOf(source.replace("if (enabled)", "if (!enabled)"),
                source.replace("if (enabled)", "boolean copy = enabled;\n        if (enabled)"),
                source.replace("        }\n    }", "        } else { return; }\n    }"))) {
            assertTrue(source != changed)
            pairedHold(changed)
            pairedHold(inferredClient(changed))
        }
    }

    @Test fun aFlagCaptureDoesNotAuthorizeExtraReadsInsideTheSelectedBlock() {
        val source = savedBranch(scopedClient(nativeClientProvider(true).second))
        val changed = withReference(source, "java.util.function.Supplier<?> keep = pack::toString;")
        inferredBlocked(changed)
        inferredBlocked(inferredClient(changed))
    }

    @Test fun aBoxedDecisionCannotBeRecastAsAnExactNativeRead() {
        val source = savedBranch(scopedClient(nativeClientProvider(true).second), "Boolean")
        inferredBlocked(source)
        inferredBlocked(inferredClient(source))
    }
    @Test fun aCaptureOfTheGatheringParameterStillOwnsTheGeneratorRead() {
        for (type in listOf("final var", "GatherDataEvent", "net.minecraftforge.data.event.GatherDataEvent")) {
            checkTypedGetter(withReference(typedGroup,
                "$type eventCopy = (request); Object witness = eventCopy.getGenerator().getPackOutput();"), true)
        }
    }

    @Test fun deferredAndNestedReadsFollowOnlyEarlierEventCopies() {
        checkTypedGetter(withReference(typedGroup, "var first = request; Runnable job = () -> { " +
            "var second = first; final var mirror = second.getGenerator(); $aliasRead };"), true)
    }

    @Test fun aBoundReferenceUsesTheEventAliasEvenWithoutAGeneratorLocal() {
        val (_, text) = nativeClientProvider(false)
        for (source in listOf(text, inferredClient(text), inferInputs(inferredClient(text), true, true))) {
            getterHeld(withReference(source, "var entry = request; " +
                aliasRef.replace("mirror::", "(entry).getGenerator()::")))
        }
    }

    @Test fun soundTracksBothTheEventAndGeneratorThroughPlainLocals() {
        chimes()
        val copied = "var original = request; final var alias = (original); var mirror = alias.getGenerator();"
        getterHeld(withReference(soundLauncher, "$copied $aliasRef"), Forge1192SoundDefinitionsDatagen)
    }

    @Test fun aProjectEventCopyCanStillProvideAnUnrelatedGetter() {
        checkTypedGetter(withReference(peerGeneratorGroup, "Register fallback = new Register(); " +
            "var entry = fallback; final var mirror = entry.getGenerator(); $aliasRead $aliasRef"), false)
    }

    @Test fun aLaterEventAliasCannotRebindAnEarlierFieldRead() {
        val text = peerGeneratorGroup.replace("    static void gather",
            "    static Register entry = new Register();\n    static void gather")
        checkTypedGetter(withReference(text, "var mirror = entry.getGenerator(); $aliasRead $aliasRef " +
            "var entry = request;"), false)
    }

    @Test fun aFieldInAnAnonymousBodyIsNotTheOuterEventCopy() {
        checkTypedGetter(withReference(peerGeneratorGroup, "final var entry = request; Object nested = new Object() { " +
            "Register entry = new Register(); Object witness = entry.getGenerator().getPackOutput(); " +
            "java.util.function.Supplier<?> saved = entry.getGenerator()::getPackOutput; };"), false)
    }

    @Test fun anEventCopyDoesNotDisqualifyAnotherGeneratorMember() {
        checkTypedGetter(withReference(typedGroup, "var entry = request; var mirror = entry.getGenerator(); " +
            "Object witness = mirror.toString(); java.util.function.Supplier<?> saved = mirror::toString;"), false)
    }
    private fun finalInputs(text: String): String = text
        .replace("DataGenerator producer =", "final DataGenerator producer =")
        .replace("ExistingFileHelper assets =", "final ExistingFileHelper assets =")
        .replace("PackOutput pack =", "final PackOutput pack =")

    private fun immutableBranch(changes: List<Int>, build: () -> String) {
        for (variant in 0..2) {
            val declared = finalInputs(build())
            val source = when (variant) {
                0 -> declared
                1 -> inferredClient(declared)
                else -> inferInputs(inferredClient(declared), true, true)
            }
            val file = java("Register", source)
            val before = Forge1192DatagenSourcePass.readSources(root)
            val dry = Pipeline(pairedPasses, dryRun = true).run(root)
            assertEquals(changes, dry.passResults.map { it.changeCount }, dry.toString())
            assertEquals(0, dry.totalErrors)
            assertEquals(0, dry.totalSkipped)
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry.passResults, Pipeline(pairedPasses).run(root).passResults)
            val expected = inferredClient(source).replace("final var pack = producer.getPackOutput();", "")
                .replace("(pack, assets)", "(producer, assets)").replace("Labels(pack)", "Labels(producer)")
            assertTrue("getPackOutput" !in expected)
            assertTrue("final var producer =" in expected || "final DataGenerator producer =" in expected)
            if ("getExistingFileHelper()" in source)
                assertTrue("final var assets =" in expected || "final ExistingFileHelper assets =" in expected)
            assertEquals(before.mapValues { (path, content) ->
                if (path == file) expected else content.replace("PackOutput", "DataGenerator")
            }, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(0, Pipeline(pairedPasses, dryRun = true).run(root).totalChanges)
        }
    }

    @Test fun aGuardedLocalePreservesTheFinalGeneratorLocal() =
        immutableBranch(listOf(2, 0, 0)) { savedBranch(scopedClient(nativeClientProvider(true).second)) }

    @Test fun aSoundWriterRetainsItsImmutableHelper() =
        immutableBranch(listOf(0, 2, 0)) {
            chimes()
            scopedClient(soundLauncher)
        }

    @Test fun anImmutableHandoffWaitsForTheLastSoundReadInEitherOrder() {
        for (first in listOf(false, true)) immutableBranch(listOf(2, 2, 0)) {
            val source = savedBranch(scopedClientPair(first), "var")
            pairedProject(source)
            source
        }
    }

    @Test fun allThreeWritersPreserveImmutableInputsInsideTheBlock() {
        for (first in listOf(false, true)) immutableBranch(listOf(6, 0, 0)) {
            savedBranch(dualModels(true, true, first))
        }
    }

    @Test fun aLocalAnnotationIsNotPartOfTheFinalKeyword() {
        val text = finalInputs(savedBranch(scopedClient(nativeClientProvider(true).second)))
        for (input in listOf("DataGenerator producer", "PackOutput pack")) {
            val annotated = text.replace("final $input", "@SuppressWarnings(\"unused\") final $input")
            assertTrue(annotated != text)
            inferredBlocked(annotated)
            inferredBlocked(inferredClient(annotated))
        }
    }

    @Test fun aFinalOutputStillHasToBelongOnlyToTheTwoWriters() {
        val source = finalInputs(savedBranch(scopedClientPair(true)))
        val retained = withReference(source, "java.util.function.Supplier<?> retained = pack::toString;")
        pairedHold(retained)
        pairedHold(inferredClient(retained))
    }

    @Test fun aCommentCannotBeSwallowedByTheNewInferredEdit() {
        val input = inferredClient(finalInputs(scopedClient(nativeClientProvider(true).second)))
        val commented = input.replace("var pack =", "var /* author */ pack =")
        assertTrue(commented != input)
        inferredBlocked(commented)
    }

    @Test fun unscopedFinalInferenceDoesNotBorrowTheWholeArmProof() {
        val input = inferredClient(finalInputs(nativeClientProvider(true).second))
        assertTrue("final var pack" in input)
        inferredBlocked(input)
    }

    @Test fun aSavedLocaleDecisionStillConstructsItsWriterOnTheFalseEdge() {
        for (late in listOf(false, true)) immutableBranch(listOf(2, 0, 0)) {
            savedClientWriter(false, late)
        }
    }

    @Test fun aSavedSoundDecisionPreservesTheOrderOfBothImmutableInputs() {
        for (late in listOf(false, true)) immutableBranch(listOf(0, 2, 0)) {
            savedClientWriter(true, late)
        }
    }

    @Test fun anEagerImmutableHandoffStillWaitsForTheLastSoundRead() {
        for (first in listOf(false, true)) immutableBranch(listOf(2, 2, 0)) {
            val source = savedPair(first)
            pairedProject(source)
            source
        }
    }

    @Test fun threeEagerWritersMayConsumeOneImmutableInferredRoot() {
        for (late in listOf(false, true)) immutableBranch(listOf(6, 0, 0)) {
            savedItemProject(listOf(labelCall, stateCall, itemCall), late)
        }
    }

    @Test fun anAnnotatedOutputIsNotAnOrdinaryCapturedLocal() {
        val source = inferredClient(finalInputs(savedClientWriter(false, false)))
        val annotated = source.replace("final var pack", "@SuppressWarnings(\"unused\") final var pack")
        assertTrue(annotated != source)
        inferredBlocked(annotated)
    }

    @Test fun aCapturedFlagDoesNotPermitErasingTheAuthorsComment() {
        val source = inferredClient(finalInputs(savedClientWriter(true, true)))
        val marked = source.replace("var pack =", "var /* retain */ pack =")
        assertTrue(marked != source)
        inferredBlocked(marked, Forge1192SoundDefinitionsDatagen)
    }

    @Test fun aFinalOutputRetainedByTheLauncherIsNotOwnedByTheWriters() {
        val source = inferredClient(finalInputs(savedPair(true)))
        pairedHold(withReference(source, "java.util.function.Supplier<?> later = pack::toString;"))
    }

    @Test fun aFinalDeclarationDoesNotAuthorizeAnUnrelatedBoolean() {
        val source = inferredClient(finalInputs(savedPair(false)))
        val other = source.replace("request.includeClient()", "request.includeServer()")
        assertTrue(other != source)
        pairedHold(other)
    }

    private fun outerClientChoice(code: String, late: Boolean): String {
        val gate = "        if (request.includeClient()) {"
        require(gate in code)
        if (late) return savedBranch(code, "var")
        val point = "        DataGenerator producer ="
        require(point in code)
        return code.replace(point, "        final boolean enabled = request.includeClient();\n$point")
            .replace(gate, "        if (enabled) {")
    }

    @Test fun outerLocaleReadsRemainOnBothEdgesOfTheSavedDecision() {
        for (late in listOf(false, true)) immutableBranch(listOf(2, 0, 0)) {
            outerClientChoice(guardedClient(nativeClientProvider(true).second, true), late)
        }
    }

    @Test fun onlyTheSoundConstructorAndRegistrationAreConditional() {
        for (late in listOf(false, true)) immutableBranch(listOf(0, 2, 0)) {
            chimes()
            outerClientChoice(guardedClient(soundLauncher, true), late)
        }
    }

    @Test fun bothWritersKeepTheirOrderAfterAnOuterClientSample() {
        for (first in listOf(false, true)) immutableBranch(listOf(2, 2, 0)) {
            val source = outerClientChoice(clientPairSource(first), first)
            pairedProject(source)
            source
        }
    }

    @Test fun threeWritersMayShareTheOuterGettersButNotEscapeTheCondition() {
        for (first in listOf(false, true)) immutableBranch(listOf(6, 0, 0)) {
            outerClientChoice(dualModels(false, true, first), first)
        }
    }

    @Test fun aSavedOuterFlagCannotBeNegatedOrReplacedByABoxedValue() {
        val source = inferredClient(finalInputs(outerClientChoice(guardedClient(nativeClientProvider(true).second, true), false)))
        for (bad in listOf(source.replace("if (enabled)", "if (!enabled)"),
            source.replace("final boolean enabled", "final Boolean enabled"),
            source.replace("request.includeClient()", "request.includeServer()"))) {
            assertTrue(bad != source)
            inferredBlocked(bad)
        }
    }

    @Test fun anElseKeepsBothConditionalWritersOnTheOriginalOuterRoot() {
        val source = inferredClient(finalInputs(outerClientChoice(clientPairSource(true), true)))
        val other = source.replace("        }\n    }\n}", "        } else { producer.toString(); }\n    }\n}")
        assertTrue(other != source)
        pairedHold(other)
    }

    @Test fun sharingTheOuterPredicateWithAnotherReaderStopsBothPasses() {
        val source = inferredClient(finalInputs(outerClientChoice(clientPairSource(false), false)))
        val extra = source.replace("if (enabled)", "boolean also = enabled;\n        if (enabled)")
        assertTrue(extra != source)
        pairedHold(extra)
    }

    @Test fun anEscapedOuterOutputIsNotConsumedByTheConditionalPair() {
        val source = inferredClient(finalInputs(outerClientChoice(clientPairSource(false), true)))
        val extra = source.replace("if (enabled)", "java.util.function.Supplier<?> view = pack::toString;\n        if (enabled)")
        assertTrue(extra != source)
        pairedHold(extra)
    }

    private val checkedGenerator = "final DataGenerator mirror = java.util.Objects.requireNonNull(producer);"

    @Test fun aDeclaredGeneratorOwnsTheRetainedGetterWithoutAnIdentityProof() {
        checkTypedGetter(withReference(typedGroup, "$checkedGenerator $aliasRead"), true)
    }

    @Test fun theDeclaredReceiverTypeStillControlsAReferenceAfterAFactoryCall() {
        val (_, original) = nativeClientProvider(false)
        val source = original.replace("    static void gather",
            "    static DataGenerator choose(DataGenerator value) { return value; }\n    static void gather")
        for (text in listOf(source, inferredClient(source))) {
            getterHeld(withReference(text, "DataGenerator mirror = choose(producer); $aliasRef"))
        }
    }

    @Test fun aPlainCopyInALambdaKeepsTheExplicitReceiverTypeProof() {
        val prefix = checkedGenerator.replace("mirror", "owner")
        checkTypedGetter(withReference(typedGroup, "$prefix Runnable action = () -> { var mirror = owner; $aliasRead };"), true)
    }

    @Test fun aLaterAssignmentCannotChangeTheDeclaredSdkType() {
        checkTypedGetter(withReference(typedGroup, "DataGenerator mirror; mirror = producer; $aliasRead"), true)
    }

    @Test fun aSoundWriterDoesNotRetireAReferenceOnAnotherDeclaredGenerator() {
        chimes()
        getterHeld(withReference(soundLauncher, "$checkedGenerator $aliasRef"), Forge1192SoundDefinitionsDatagen)
    }

    @Test fun theSameFactoryAndMemberNamesOnAProjectReceiverStayUntouched() {
        val text = typedGroup.replace("static Object getPackOutput()", "Object getPackOutput()")
        val other = "final Register mirror = java.util.Objects.requireNonNull(new Register());"
        checkTypedGetter(withReference(text, "$other $aliasRead $aliasRef"), false)
    }

    @Test fun aFieldInsideAnAnonymousObjectDoesNotUseTheOuterDeclaredType() {
        val text = typedGroup.replace("static Object getPackOutput()", "Object getPackOutput()")
        checkTypedGetter(withReference(text, "$checkedGenerator Object nested = new Object() { " +
            "Register mirror = new Register(); $aliasRead $aliasRef };"), false)
    }

    @Test fun aDifferentMethodOnAnExplicitGeneratorIsNotAReasonToRefuse() {
        checkTypedGetter(withReference(typedGroup, "$checkedGenerator Object item = mirror.toString(); " +
            "java.util.function.Supplier<?> saved = mirror::toString;"), false)
    }

    private fun singleClientChoice(code: String, late: Boolean): String {
        val plain = guardedClient(code, false)
        val gate = "        if (request.includeClient()) "
        require(gate in plain)
        if (late) return plain.replace(gate, "        var enabled = request.includeClient();\n        if (enabled) ")
        val start = "        DataGenerator producer ="
        require(start in plain)
        return plain.replace(start, "        final boolean enabled = request.includeClient();\n$start")
            .replace(gate, "        if (enabled) ")
    }

    @Test fun aSingleGuardedTranslationRetainsItsEarlyOrLateSample() {
        for (late in listOf(false, true)) immutableBranch(listOf(2, 0, 0)) {
            singleClientChoice(nativeClientProvider(true).second, late)
        }
    }

    @Test fun aSingleGuardedSoundWriterRetainsItsOuterHelperAndShortCircuit() {
        for (late in listOf(false, true)) immutableBranch(listOf(0, 2, 0)) {
            chimes()
            singleClientChoice(soundLauncher, late)
        }
    }

    @Test fun aSingleSavedRegistrationCannotReverseTheClientDecision() {
        val source = inferredClient(finalInputs(singleClientChoice(nativeClientProvider(true).second, false)))
        for (bad in listOf(source.replace("if (enabled)", "if (!enabled)"),
            source.replace("includeClient()", "includeServer()"),
            source.replace("addProvider(true,", "addProvider(false,"))) {
            assertTrue(source != bad)
            inferredBlocked(bad)
        }
    }

    @Test fun aBareSoundRegistrationMustHaveNoElse() {
        chimes()
        val source = inferredClient(finalInputs(singleClientChoice(soundLauncher, true)))
        val call = "new Chimes(pack, assets));"
        assertTrue(call in source)
        inferredBlocked(source.replace(call, "$call else producer.toString();"), Forge1192SoundDefinitionsDatagen)
    }

    @Test fun anAdditionalReaderStillOwnsTheSameConditionalOutput() {
        val source = inferredClient(finalInputs(singleClientChoice(nativeClientProvider(true).second, true)))
        val anchor = "        if (enabled)"
        assertTrue(anchor in source)
        for (statement in listOf("Object retained = pack;", "boolean again = enabled;")) {
            inferredBlocked(source.replace(anchor, "        $statement\n$anchor"))
        }
    }

    @Test fun aNestedGuardIsNotTheImmediateClientArm() {
        chimes()
        val source = inferredClient(finalInputs(singleClientChoice(soundLauncher, false)))
        val branch = "if (enabled)"
        assertTrue(branch in source)
        inferredBlocked(source.replace(branch, "$branch if (request.includeClient())"), Forge1192SoundDefinitionsDatagen)
    }

    @Test fun aDirectTranslationGateKeepsItsImmutableOuterGenerator() {
        for (block in listOf(false, true)) immutableBranch(listOf(2, 0, 0)) {
            guardedClient(nativeClientProvider(true).second, block)
        }
    }

    @Test fun onlyTheWriterExpressionIsGuardedAfterTheDirectSoundInputs() {
        for (block in listOf(false, true)) immutableBranch(listOf(0, 2, 0)) {
            chimes()
            guardedClient(soundLauncher, block)
        }
    }

    @Test fun aGuardedBlockStateModelCanStillUseItsOriginalOuterHelper() {
        for (captured in listOf(false, true)) immutableBranch(listOf(2, 0, 0)) {
            val code = nativeClientProvider(false).second
            if (captured) singleClientChoice(code, false) else guardedClient(code, false)
        }
    }

    @Test fun onlyTheApprovedItemModelReceivesItsOriginalGenerator() {
        for (captured in listOf(false, true)) immutableBranch(listOf(2, 0, 0)) {
            defaultBuild()
            model()
            if (captured) singleClientChoice(itemLauncher, true) else guardedClient(itemLauncher, true)
        }
    }

    @Test fun anImmutableDeclarationMustStillBeTheExactDisposableStatement() {
        val input = inferredClient(finalInputs(guardedClient(nativeClientProvider(true).second, false)))
        for (bad in listOf(input.replace("final var pack", "final var /* keep */ pack"),
            input.replace("final var pack", "@SuppressWarnings(\"unused\") final var pack"),
            input.replace("includeClient()", "includeServer()"))) {
            assertTrue(input != bad)
            inferredBlocked(bad)
        }
    }

    @Test fun aDirectConditionDoesNotAuthorizeAnUnrelatedReaderInAnotherPass() {
        val source = inferredClient(finalInputs(clientPairSource(false)))
        val gate = "        if (request.includeClient())"
        assertTrue(gate in source)
        pairedHold(source.replace(gate, "        Object view = pack;\n$gate"))
    }

    @Test fun aDirectEventTestCanGuardBothWritersOfOneImmutableRoot() {
        for (soundFirst in listOf(false, true)) immutableBranch(listOf(2, 2, 0)) {
            val source = clientPairSource(soundFirst)
            pairedProject(source)
            source
        }
    }

    @Test fun bothModelOwnersKeepTheOuterFinalHelperAndTheDirectCondition() {
        for (first in listOf(false, true)) immutableBranch(listOf(4, 0, 0)) {
            dualModels(false, false, first)
        }
    }

    @Test fun aDirectArmCanShareFinalInputsAcrossBothModelOwnersAndLanguage() {
        for (first in listOf(false, true)) immutableBranch(listOf(6, 0, 0)) {
            dualModels(false, true, first)
        }
    }

    @Test fun anElseDoesNotBelongToTheImmutablePair() {
        val source = inferredClient(finalInputs(clientPairSource(true)))
        val other = source.replace("        }\n    }\n}", "        } else { producer.toString(); }\n    }\n}")
        assertTrue(other != source)
        pairedHold(other)
    }

    @Test fun aThirdReadBeforeTheDirectDecisionStillOwnsTheFinalRoot() {
        val source = inferredClient(finalInputs(dualModels(false, true, false)))
        val extra = source.replace("if (request.includeClient())",
            "Object retained = pack;\n        if (request.includeClient())")
        assertTrue(extra != source)
        inferredBlocked(extra)
    }

    @Test fun aDelayedReaderIsNotASecondProviderOfTheImmutablePair() {
        val source = inferredClient(finalInputs(clientPairSource()))
        val extra = source.replace("if (request.includeClient())",
            "java.util.function.Supplier<?> after = pack::toString;\n        if (request.includeClient())")
        assertTrue(extra != source)
        pairedHold(extra)
    }

    @Test fun theFinalKeywordCannotCertifyADifferentExistingHelper() {
        val source = inferredClient(finalInputs(clientPairSource(true)))
        val other = source.replace("Chimes(pack, assets)", "Chimes(pack, request.getExistingFileHelper())")
        assertTrue(other != source)
        pairedHold(other)
    }

    @Test fun anUnresolvedSecondWriterCannotConsumeAFinalOutput() {
        pairedHold(inferredClient(finalInputs(clientPairSource()))) {
            val dynamic = it.replace("super(output, \"sample\"", "super(output, \"sample\".trim()")
            check(dynamic != it)
            dynamic
        }
    }

    private val castLocal = "final Object selected = producer; final var mirror = (DataGenerator) selected;"

    @Test fun aCastInitializerSelectsTheApiOfAnInferredGeneratorRead() {
        checkTypedGetter(withReference(typedGroup, "$castLocal $aliasRead"), true)
    }

    @Test fun aReferenceToANarrowedGeneratorKeepsBothInputs() {
        val (_, source) = nativeClientProvider(false)
        for (text in listOf(source, inferredClient(source)))
            getterHeld(withReference(text, "$castLocal $aliasRef"))
    }

    @Test fun parenthesesAroundTheCastStillSelectTheImportedGenerator() {
        val enclosed = castLocal.replace("(DataGenerator) selected", "((DataGenerator) selected)")
        assertTrue(enclosed != castLocal)
        checkTypedGetter(withReference(typedGroup, "$enclosed $aliasRead"), true)
    }

    @Test fun aSoundWriterRejectsTheReferenceAfterAnInferredGeneratorCast() {
        chimes()
        getterHeld(withReference(soundLauncher, "$castLocal $aliasRef"), Forge1192SoundDefinitionsDatagen)
    }

    @Test fun copyingTheNarrowedLocalIntoALambdaKeepsItsMemberOwner() {
        val prefix = castLocal.replace("mirror", "origin")
        checkTypedGetter(withReference(typedGroup, "$prefix Runnable action = () -> { var mirror = origin; $aliasRead };"), true)
    }

    @Test fun castingToAProjectTypeDoesNotChangeItsOwnGetter() {
        val source = typedGroup.replace("static Object getPackOutput()", "Object getPackOutput()")
        val peer = "Object selected = new Register(); final var mirror = (Register) selected;"
        checkTypedGetter(withReference(source, "$peer $aliasRead $aliasRef"), false)
    }

    @Test fun anAnonymousFieldIsNotTheOuterVarWithTheGeneratorCast() {
        val source = typedGroup.replace("static Object getPackOutput()", "Object getPackOutput()")
        checkTypedGetter(withReference(source, "$castLocal Object nested = new Object() { " +
            "Register mirror = new Register(); $aliasRead $aliasRef };"), false)
    }

    @Test fun anotherMemberOfTheCastReceiverRemainsUsable() {
        checkTypedGetter(withReference(typedGroup, "$castLocal Object witness = mirror.toString(); " +
            "java.util.function.Supplier<?> saved = mirror::toString;"), false)
    }

    private val checkedEvent = "final GatherDataEvent checked = java.util.Objects.requireNonNull(request);"
    private val narrowedEvent = "Object selected = request; final var checked = (GatherDataEvent) selected;"
    private val checkedRead = "Object witness = checked.getGenerator().getPackOutput();"
    private val checkedReference = "java.util.function.Supplier<?> stored = checked.getGenerator()::getPackOutput;"

    @Test fun aCheckedEventHasTheNativeGeneratorApiWithoutAnIdentityProof() {
        checkTypedGetter(withReference(typedGroup, "$checkedEvent $checkedRead"), true)
    }

    @Test fun theStaticEventTypeControlsAReferenceToANewlyAcquiredGenerator() {
        val (_, original) = nativeClientProvider(false)
        for (source in listOf(original, inferredClient(original)))
            getterHeld(withReference(source, "$checkedEvent $checkedReference"))
    }

    @Test fun anEventCastInAnInferredDeclarationAlsoSelectsTheNativeGeneratorApi() {
        checkTypedGetter(withReference(typedGroup, "$narrowedEvent $checkedRead"), true)
    }

    @Test fun aSoundRegistrationCannotLeaveTheReferenceFromANarrowedEvent() {
        chimes()
        getterHeld(withReference(soundLauncher, "$narrowedEvent $checkedReference"), Forge1192SoundDefinitionsDatagen)
    }

    @Test fun aLambdaCanReadAnAliasOfTheCheckedEvent() {
        val prefix = checkedEvent.replace(" checked =", " outer =")
        checkTypedGetter(withReference(typedGroup, "$prefix Runnable job = () -> { var checked = outer; $checkedRead };"), true)
    }

    @Test fun aProjectEventCanHaveBothNamesAfterAFactoryOrCast() {
        for (declaration in listOf("Register checked = java.util.Objects.requireNonNull(new Register());",
            "Object selected = new Register(); final var checked = (Register) selected;")) {
            checkTypedGetter(withReference(peerGeneratorGroup, "$declaration $checkedRead $checkedReference"), false)
        }
    }

    @Test fun aFieldOnANestedObjectIsNotTheCheckedEventWithTheSameName() {
        checkTypedGetter(withReference(peerGeneratorGroup, "$checkedEvent Object holder = new Object() { " +
            "Register checked = new Register(); $checkedRead $checkedReference };"), false)
    }

    @Test fun observingAnotherGeneratorMethodDoesNotClaimAnOutputRead() {
        val reads = "$checkedRead $checkedReference".replace("getPackOutput", "toString")
        checkTypedGetter(withReference(typedGroup, "$narrowedEvent $reads"), false)
    }

    private fun betweenClientReads(source: String, afterOutput: Boolean, local: String = "enabled"): String {
        val flag = source.lines().single { it.endsWith(" $local = request.includeClient();") }
        val getter = if (afterOutput) " = producer.getPackOutput();" else " = request.getGenerator();"
        val anchor = source.lines().single { it.endsWith(getter) }
        val moved = source.replace("$flag\n", "").replace(anchor, "$anchor\n$flag")
        require(moved != source)
        return moved
    }

    @Test fun aTranslatorMayObserveTheFlagImmediatelyAfterAcquiringTheGenerator() {
        for (block in listOf(true, false)) immutableBranch(listOf(2, 0, 0)) {
            val original = nativeClientProvider(true).second
            val saved = if (block) outerClientChoice(guardedClient(original, true), false)
                else singleClientChoice(original, true)
            betweenClientReads(saved, false)
        }
    }

    @Test fun aSoundWriterPreservesTheDecisionRelativeToTheHelper() {
        for (after in listOf(true, false)) immutableBranch(listOf(0, 2, 0)) {
            chimes()
            betweenClientReads(outerClientChoice(guardedClient(soundLauncher, true), after), after)
        }
    }

    @Test fun thePairKeepsOneSampleBetweenTheSameGettersInBothPasses() {
        for (first in listOf(false, true)) immutableBranch(listOf(2, 2, 0)) {
            val source = betweenClientReads(outerClientChoice(clientPairSource(first), first), first)
            pairedProject(source)
            source
        }
    }

    @Test fun threeModelWritersStayAfterTheIntermediateCondition() {
        for (after in listOf(true, false)) immutableBranch(listOf(6, 0, 0)) {
            betweenClientReads(outerClientChoice(dualModels(false, true, after), after), after)
        }
    }

    @Test fun anIntermediateServerFlagDoesNotAuthorizeClientWriters() {
        val code = betweenClientReads(outerClientChoice(clientPairSource(true), true), true)
        val other = code.replace("request.includeClient()", "request.includeServer()")
        assertTrue(other != code)
        pairedHold(inferredClient(finalInputs(other)))
    }

    @Test fun aSecondReadOfTheIntermediateFlagStillBlocksTheGroup() {
        val code = betweenClientReads(outerClientChoice(dualModels(false, true, false), false), false)
        val extra = code.replace("if (enabled)", "boolean also = enabled;\n        if (enabled)")
        assertTrue(extra != code)
        inferredBlocked(inferredClient(finalInputs(extra)))
    }

    @Test fun theIntermediateFlagCannotBeBoxedOrRequireAnotherEvaluation() {
        val original = outerClientChoice(guardedClient(nativeClientProvider(true).second, true), false)
        val source = inferredClient(finalInputs(betweenClientReads(original, false)))
        for (bad in listOf(source.replace("final boolean enabled", "final Boolean enabled"),
            source.replace("request.includeClient()", "!request.includeClient()"))) {
            assertTrue(bad != source)
            inferredBlocked(bad)
        }
    }

    @Test fun anIntermediateDecisionDoesNotPermitAnElseArmOrAnEscapedOutput() {
        val source = inferredClient(finalInputs(betweenClientReads(outerClientChoice(clientPairSource(), true), true)))
        for (bad in listOf(source.replace("        }\n    }\n}", "        } else { producer.toString(); }\n    }\n}"),
            source.replace("if (enabled)", "Object witness = pack;\n        if (enabled)"))) {
            assertTrue(bad != source)
            pairedHold(bad)
        }
    }

    private val inlineEvent = "((GatherDataEvent) selected).getGenerator()"
    private val inlineCall = "Object witness = $inlineEvent.getPackOutput();"
    private val inlineReference = "java.util.function.Supplier<?> stored = $inlineEvent::getPackOutput;"

    @Test fun anInlineEventCastAlsoSelectsTheNativeGeneratorApi() {
        checkTypedGetter(withReference(typedGroup, "Object selected = request; $inlineCall"), true)
    }

    @Test fun anInlineCastCanSelectTheReceiverOfABoundReference() {
        val (_, source) = nativeClientProvider(false)
        for (text in listOf(source, inferredClient(source)))
            getterHeld(withReference(text, "Object selected = request; $inlineReference"))
    }

    @Test fun aSoundWriterCannotKeepTheMissingMemberAfterAnInlineEventCast() {
        chimes()
        getterHeld(withReference(soundLauncher, "Object selected = request; $inlineReference"),
            Forge1192SoundDefinitionsDatagen)
    }

    @Test fun aLambdaDoesNotAcquireANewTypeForTheInlineCast() {
        val task = "Object selected = request; Runnable task = () -> { $inlineCall };"
        checkTypedGetter(withReference(typedGroup, task), true)
    }

    @Test fun theInlineCastCanChooseAnApiEvenWhenItsOperandIsACall() {
        val text = inlineCall.replace("selected", "java.util.Objects.requireNonNull(selected)")
        assertTrue(text != inlineCall)
        checkTypedGetter(withReference(typedGroup, "Object selected = request; $text"), true)
    }

    @Test fun anInlineProjectCastPreservesItsOwnCallAndMethodReference() {
        val peer = "$inlineCall $inlineReference".replace("(GatherDataEvent)", "(Register)")
        assertTrue("GatherDataEvent" !in peer)
        checkTypedGetter(withReference(peerGeneratorGroup, "Object selected = new Register(); $peer"), false)
    }

    @Test fun theExtraApiReadMustStillSelectTheSpecificMissingMember() {
        val other = "$inlineCall $inlineReference".replace("getPackOutput", "toString")
        assertTrue("getPackOutput" !in other)
        checkTypedGetter(withReference(typedGroup, "Object selected = request; $other"), false)
    }

    @Test fun anInheritedMemberTypeMayHideTheEventImportInsideAnAnonymousBody() {
        java("ClientNames", """
            package sample;
            public class ClientNames {
                public static class GatherDataEvent {
                    public Register getGenerator() { return new Register(); }
                }
            }
        """.trimIndent())
        val body = "Object client = new ClientNames() { Object selected = new ClientNames.GatherDataEvent(); " +
            "$inlineCall $inlineReference };"
        checkTypedGetter(withReference(peerGeneratorGroup, body), false)
    }

    @Test fun anEagerTranslatorSamplesItsClientFlagAfterTheGenerator() {
        for (late in listOf(false, true)) immutableBranch(listOf(2, 0, 0)) {
            betweenClientReads(savedClientWriter(false, late), false, "register")
        }
    }

    @Test fun eagerSoundsKeepTheClientDecisionOnTheSameSideOfTheOutput() {
        for (after in listOf(false, true)) immutableBranch(listOf(0, 2, 0)) {
            betweenClientReads(savedClientWriter(true, after), after, "register")
        }
    }

    @Test fun anInterleavedFlagStaysEagerAcrossBothWriterPasses() {
        for (first in listOf(false, true)) immutableBranch(listOf(2, 2, 0)) {
            val source = betweenClientReads(savedPair(first), first, "enable")
            pairedProject(source)
            source
        }
    }

    @Test fun threeEagerWritersStillConsumeOneInterleavedDecision() {
        for (after in listOf(false, true)) immutableBranch(listOf(6, 0, 0)) {
            val order = listOf(labelCall, stateCall, itemCall)
            betweenClientReads(savedItemProject(if (after) order.reversed() else order, after), after)
        }
    }

    @Test fun aSavedServerDecisionCannotStandInForTheEagerClientFlag() {
        val source = betweenClientReads(savedPair(true), true, "enable")
        val bad = source.replace("request.includeClient()", "request.includeServer()")
        assertTrue(bad != source)
        pairedHold(inferredClient(finalInputs(bad)))
    }

    @Test fun anUnrelatedReadStillBlocksAllEagerModelWriters() {
        val source = betweenClientReads(savedItemProject(listOf(labelCall, stateCall, itemCall), false), false)
        val extra = withReference(source, "boolean observed = enabled;")
        inferredBlocked(inferredClient(finalInputs(extra)))
    }

    @Test fun neitherBoxingNorInvertingAnEagerDecisionIsAuthorized() {
        val source = inferredClient(finalInputs(betweenClientReads(savedClientWriter(false, false), false, "register")))
        for (bad in listOf(source.replace("final boolean register", "final Boolean register"),
            source.replace("request.includeClient()", "!request.includeClient()"))) {
            assertTrue(bad != source)
            inferredBlocked(bad)
        }
    }

    @Test fun theInterleavedFlagCannotHideAnotherPackReader() {
        val source = betweenClientReads(savedPair(false), true, "enable")
        val retained = withReference(source, "java.util.function.Supplier<?> witness = pack::toString;")
        pairedHold(inferredClient(finalInputs(retained)))
    }

    private val observedEvent = "final var observedEvent = (GatherDataEvent) selected;"
    private val observedCall = "Object sample = observedEvent.getGenerator().getPackOutput();"
    private val observedRef = "java.util.function.Supplier<?> ref = observedEvent.getGenerator()::getPackOutput;"

    private fun nestedEvent(use: String, declaration: String = observedEvent): String =
        "Object selected = request; if (selected != null) { $declaration $use }"

    @Test fun aBlockLocalEventCastStillSelectsTheGeneratorApi() {
        checkTypedGetter(withReference(typedGroup, nestedEvent(observedCall)), true)
    }

    @Test fun aBlockLocalMayBindTheExtraGetterAsAMethodReference() {
        val (_, source) = nativeClientProvider(false)
        for (text in listOf(source, inferredClient(source)))
            getterHeld(withReference(text, nestedEvent(observedRef)))
    }

    @Test fun theExplicitEventTypeStillSelectsTheStockMemberInABlock() {
        val declared = observedEvent.replace("final var", "GatherDataEvent")
        checkTypedGetter(withReference(typedGroup, nestedEvent(observedCall, declared)), true)
    }

    @Test fun aLambdaBlockMayCaptureTheSameReceiverInAnAdditionalLocal() {
        val copy = "final var again = observedEvent; " + observedCall.replace("observedEvent", "again")
        val task = "Runnable task = () -> { " + nestedEvent(copy) + " };"
        checkTypedGetter(withReference(typedGroup, task), true)
    }

    @Test fun aBlockLocalSoundReferenceCannotKeepAnUnknownReceiverGetter() {
        chimes()
        getterHeld(withReference(soundLauncher, nestedEvent(observedRef)), Forge1192SoundDefinitionsDatagen)
    }

    @Test fun aNestedProjectCastKeepsItsOwnTwoMethods() {
        val block = nestedEvent("$observedCall $observedRef").replace("= request;", "= new Register();")
            .replace("(GatherDataEvent)", "(Register)")
        assertTrue("GatherDataEvent" !in block)
        checkTypedGetter(withReference(peerGeneratorGroup, block), false)
    }

    @Test fun anotherMethodOnTheNestedGeneratorIsNotTheMissingOutput() {
        val block = nestedEvent("$observedCall $observedRef").replace("getPackOutput", "toString")
        assertTrue("getPackOutput" !in block)
        checkTypedGetter(withReference(typedGroup, block), false)
    }

    @Test fun aBlockInAnAnonymousInitializerCanInheritADifferentEventType() {
        java("EventNames", """
            package sample;
            public class EventNames {
                public static class GatherDataEvent {
                    public Register getGenerator() { return new Register(); }
                }
            }
        """.trimIndent())
        for (decl in listOf(observedEvent, observedEvent.replace("final var", "GatherDataEvent"))) {
            val init = nestedEvent("$observedCall $observedRef", decl)
                .replace("= request;", "= new EventNames.GatherDataEvent();")
            val source = "Object other = new EventNames() { { $init } };"
            checkTypedGetter(withReference(peerGeneratorGroup, source), false)
        }
    }

    private fun earlyHelper(code: String, first: Boolean): String {
        val assets = code.lines().single { it.endsWith(" = request.getExistingFileHelper();") }
        val generator = code.lines().single { it.endsWith(" = request.getGenerator();") }
        val moved = code.replace("$assets\n", "")
            .replace(generator, if (first) "$assets\n$generator" else "$generator\n$assets")
        require(moved != code)
        return moved
    }

    @Test fun anOuterHelperMayStayBetweenGeneratorAndOutputAcrossBothPasses() {
        for (first in listOf(false, true)) immutableBranch(listOf(2, 2, 0)) {
            val source = earlyHelper(outerClientChoice(clientPairSource(first), first), false)
            pairedProject(source)
            source
        }
    }

    @Test fun aHelperBeforeTheGeneratorMayStillBelongToTheTrueArmOnly() {
        for (first in listOf(false, true)) immutableBranch(listOf(6, 0, 0)) {
            earlyHelper(savedBranch(dualModels(true, true, first)), true)
        }
    }

    @Test fun anEarlyHelperKeepsBothEagerConstructorsAfterTheSavedDecision() {
        for (first in listOf(false, true)) immutableBranch(listOf(2, 2, 0)) {
            val source = earlyHelper(savedPair(first), true)
            pairedProject(source)
            source
        }
    }

    @Test fun aScopedHandoffPreservesTheIntermediateHelperAndTheDirectGate() {
        for (first in listOf(false, true)) immutableBranch(listOf(2, 2, 0)) {
            val source = earlyHelper(scopedClientPair(first), false)
            pairedProject(source)
            source
        }
    }

    @Test fun eagerModelWritersKeepTheSampleAndTheHelperBeforeTheOutput() {
        for (first in listOf(false, true)) immutableBranch(listOf(6, 0, 0)) {
            val order = listOf(labelCall, stateCall, itemCall)
            earlyHelper(betweenClientReads(savedItemProject(order, first), false), first)
        }
    }

    @Test fun anEarlyHelperCannotJustifyAcquiringAnotherGenerator() {
        val source = earlyHelper(savedPair(false), true)
            .replace("producer.getPackOutput()", "request.getGenerator().getPackOutput()")
        pairedHold(inferredClient(finalInputs(source)))
    }

    @Test fun anIndirectHelperIsNotTheEventGetterInTheConditionalArm() {
        val source = earlyHelper(scopedClientPair(true), true)
            .replace("request.getExistingFileHelper()", "java.util.Objects.requireNonNull(request.getExistingFileHelper())")
        pairedHold(inferredClient(finalInputs(source)))
    }

    @Test fun aRetainedReferenceStillOwnsTheOutputAfterAnEarlierHelper() {
        val source = earlyHelper(savedPair(true), false)
        val retained = withReference(source, "java.util.function.Supplier<?> witness = pack::toString;")
        pairedHold(inferredClient(finalInputs(retained)))
    }

    private fun sampledServer(input: String, type: String = "final boolean"): String {
        val line = "        if (event.includeServer()) {"
        require(input.lines().count { it == line } == 1)
        return input.replace(line, "        $type active = event.includeServer();\n        if (active) {")
    }

    private fun savedServerMove(source: String, entity: Boolean, type: String) {
        val direct = moveWholeServerArm(source, entity)
        if (entity) java("AmbientTags", ambientWriter) else fluidWriter()
        val launcher = wholeServerArm(if (entity) ambientLauncher(source) else source)
        val file = java("Register", sampledServer(launcher, type))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val stages = listOf(Forge1192BuiltinTagsDatagen, Forge1192DataProviders)
        val dry = Pipeline(stages, dryRun = true).run(root)
        assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount }, dry.toString())
        assertEquals(0, dry.totalErrors)
        assertEquals(0, dry.totalSkipped)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(stages).run(root).passResults)
        val expected = sampledServer(direct.getValue(file), type)
        assertEquals(direct + (file to expected), Forge1192DatagenSourcePass.readSources(root))
        assertTrue(expected.indexOf("if (active)") < expected.indexOf("event.getGenerator()"))
        assertTrue(expected.indexOf("event.getExistingFileHelper()") < expected.indexOf("gen.addProvider(true,"))
        assertEquals(0, Pipeline(stages, dryRun = true).run(root).totalChanges)
    }

    @Test fun theSavedServerDecisionStillGuardsEveryEntityTagInput() {
        for (source in listOf(typedFluid, shortFluid))
            savedServerMove(source, true, "final boolean")
    }

    @Test fun inferredEntityInputsDoNotMoveOutsideTheSavedServerArm() =
        savedServerMove(inferRemaining(inferredPair), true, "final var")

    @Test fun typedFluidTagsKeepTheAuthorsSingleServerSample() =
        savedServerMove(typedFluid, false, "boolean")

    @Test fun inferredFluidTagsKeepAllSurvivingReadsAfterTheDecision() =
        savedServerMove(inferRemaining(inferredPair), false, "var")

    @Test fun aDifferentSavedSelectorIsNotAnOwnedServerDecision() {
        rejectWholeArm { source ->
            val gate = sampledServer(source)
            listOf(gate.replace("event.includeServer()", "event.includeClient()"),
                gate.replace("event.includeServer()", "!event.includeServer()"))
        }
    }

    @Test fun anExtraReadOfTheServerSampleKeepsTheEntireTagTransaction() {
        rejectWholeArm { source ->
            listOf(sampledServer(source).replace("if (active)", "boolean copy = active;\n        if (active)"))
        }
    }

    @Test fun aSavedServerFlagDoesNotAuthorizeAnAlternativeAction() {
        rejectWholeArm { source ->
            val end = "        }\n    }"
            listOf(sampledServer(source).replace(end, "        } else {\n            event.toString();\n$end"))
        }
    }

    @Test fun aBoxedOrMutatedSampleIsNotAPlainServerDecision() {
        rejectWholeArm { source ->
            listOf(sampledServer(source, "Boolean"),
                sampledServer(source, "boolean").replace("if (active)", "active = true;\n        if (active)"))
        }
    }

    private val nullableGenerator = measuredEvent
        .replace("java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider()",
            "DataGenerator getGenerator()")
        .replace("reads++;\n        return super.getLookupProvider();",
            "return null;\n    }\n    @Override public ExistingFileHelper getExistingFileHelper() {\n" +
                "        reads++;\n        return super.getExistingFileHelper();")

    private fun protectedTagOutput(source: String, edge: String = "getGenerator()") {
        defaultBuild()
        fluidWriter()
        val file = java("Register", source)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val pass = Forge1192BuiltinTagsDatagen
        val dry = pass.analyze(root)
        assertEquals(dry, pass.apply(root))
        assertTrue(dry.changes.isEmpty() && dry.fallbacks.isEmpty(), dry.toString())
        val error = dry.errors.single()
        assertTrue("preserve generator dispatch" in error && edge in error && error.endsWith(": $file"), error)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun aSingleOutputReadMustPrecedeTheHelpersObservableEffect() {
        assertTrue(typedFluid.indexOf("gen.getPackOutput()") in 0 until typedFluid.indexOf("event.getExistingFileHelper()"))
        assertTrue("return null;" in nullableGenerator && "getLookupProvider" !in nullableGenerator)
        java("MeasuredEvent", nullableGenerator)
        for (source in listOf(typedFluid, shortFluid)) protectedTagOutput(source)
    }

    @Test fun aConditionalWriterCannotDelayTheFirstGeneratorDereference() {
        java("MeasuredEvent", nullableGenerator)
        for (source in listOf(typedFluid, inferredPair)) protectedTagOutput(wholeServerArm(source))
    }

    @Test fun aSavedDecisionCannotHideTheOutputGetterThroughAnEventSubtype() {
        java("MeasuredEvent", nullableGenerator)
        protectedTagOutput(sampledServer(wholeServerArm(typedFluid)))
        protectedTagOutput(sampledServer(wholeServerArm(inferRemaining(inferredPair)), "var"))
    }

    @Test fun aTypedOutputCannotLoseADereferenceThroughAnIntermediateEventClass() {
        java("MeasuredEvent", nullableGenerator.replace("extends GatherDataEvent", "extends Forwarder") + "\n" + """
            class Forwarder extends GatherDataEvent {
                Forwarder(ModContainer owner, DataGenerator generator, DataGeneratorConfig config, ExistingFileHelper files) {
                    super(owner, generator, config, files);
                }
            }
        """.trimIndent())
        protectedTagOutput(guardedTags(typedFluid, true))
    }

    @Test fun anAnonymousGeneratorSelectionIsNotTheStockGetter() {
        java("Observer", """
            package sample;
            import net.minecraftforge.data.event.GatherDataEvent;
            import net.minecraft.data.DataGenerator;
            class Observer {
                void submit(net.minecraftforge.fml.ModContainer owner, DataGenerator gen,
                        GatherDataEvent.DataGeneratorConfig cfg, net.minecraftforge.common.data.ExistingFileHelper files) {
                    Register.gather(new GatherDataEvent(owner, gen, cfg, files) {
                        @Override public DataGenerator getGenerator() { return null; }
                    });
                }
            }
        """)
        protectedTagOutput(shortFluid)
    }

    @Test fun aPossibleGeneratorOverrideCannotLoseTheSingleOutputCall() {
        // Parser-level hierarchy control, not an assumption of SDK subclassability.
        java("Catalog", """
            package sample;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.PackOutput;
            abstract class Catalog extends DataGenerator {
                Catalog(java.nio.file.Path path, net.minecraft.WorldVersion version) {
                    super(path, version, true);
                }
                @Override public abstract PackOutput getPackOutput();
            }
        """)
        for (source in listOf(typedFluid, shortFluid)) protectedTagOutput(source, "getPackOutput()")
    }

    @Test fun aOneArgumentEventGetterDoesNotOverrideTheNoArgumentCall() {
        val text = nullableGenerator.replace("@Override public DataGenerator getGenerator()",
            "public DataGenerator getGenerator(int selector)")
        val other = java("MeasuredEvent", text)
        savedServerMove(typedFluid, false, "boolean")
        assertEquals(text, other.readText())
    }

    @Test fun anUnrelatedProjectsGetterCannotBlockTheStockRegistration() {
        val text = "package sample; class Other { Object getGenerator() { return null; } }"
        val other = java("Other", text)
        assertEquals(moveWholeServerArm(typedFluid, false), moveWholeServerArm(inferredPair, false))
        assertEquals(text, other.readText())
    }

    private val measuredClientEvent = nullableGenerator.replace("public int registerAndCount()",
        "@Override public boolean includeClient() { reads++; return true; }\n    public int registerAndCount()")

    private fun clientSelectionHeld(source: String, pass: Pass, edge: String = "getGenerator()") {
        val file = java("Register", source)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = pass.analyze(root)
        assertEquals(dry, pass.apply(root))
        assertTrue(dry.changes.isEmpty() && dry.fallbacks.isEmpty(), dry.toString())
        val error = dry.errors.single()
        assertTrue("preserve generator dispatch" in error && edge in error && error.endsWith(": $file"), error)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun directLanguageSelectionMustNotObserveAFlagAfterAFailedGeneratorRead() {
        val (_, source) = nativeClientProvider(true)
        assertTrue("return null;" in measuredClientEvent && "includeClient() { reads++" in measuredClientEvent)
        java("MeasuredEvent", measuredClientEvent)
        for (code in listOf(source, inferredClient(source)))
            clientSelectionHeld(code, Forge1192ModelProvidersDatagen)
    }

    @Test fun stateWritersMustKeepTheSameOrderingAsTheHelperRead() {
        val (_, source) = nativeClientProvider(false)
        java("MeasuredEvent", measuredClientEvent)
        for (code in listOf(source, inferredClient(source)))
            clientSelectionHeld(code, Forge1192ModelProvidersDatagen)
    }

    @Test fun aDirectSoundRegistrationCannotDelayTheGeneratorCheckEither() {
        chimes()
        java("MeasuredEvent", measuredClientEvent)
        for (code in listOf(soundLauncher, inferredClient(soundLauncher)))
            clientSelectionHeld(code, Forge1192SoundDefinitionsDatagen)
    }

    @Test fun aTypedOuterOutputWasReadEvenOnTheFalseRegistrationEdge() {
        val (_, source) = nativeClientProvider(true)
        java("MeasuredEvent", measuredClientEvent.replace("reads++; return true;", "reads++; return false;"))
        for (block in listOf(false, true))
            clientSelectionHeld(guardedClient(source, block), Forge1192ModelProvidersDatagen)
    }

    @Test fun aSharedDirectClientRootIsRejectedBeforeEitherWriterChanges() {
        java("MeasuredEvent", measuredClientEvent)
        pairedHold(pairedLauncher)
        pairedHold(inferredClient(pairedLauncher))
    }

    @Test fun anItemAndSoundWriterCannotExposeTheClientArgumentOnDifferentPasses() {
        java("MeasuredEvent", measuredClientEvent)
        for (inferred in listOf(false, true)) mixedHold(mixedLauncher(false, inferred))
    }

    @Test fun aPossibleOutputOverrideIsNotAssumedToBeAPlainClientGetter() {
        val (_, source) = nativeClientProvider(true)
        // This tests the parser's local dispatch graph, not SDK subclassability.
        java("Catalog", """
            package sample;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.PackOutput;
            abstract class Catalog extends DataGenerator {
                Catalog(java.nio.file.Path path, net.minecraft.WorldVersion version) {
                    super(path, version, true);
                }
                @Override public abstract PackOutput getPackOutput();
            }
        """)
        clientSelectionHeld(source, Forge1192ModelProvidersDatagen, "getPackOutput()")
    }

    @Test fun aOneArgumentGeneratorOverloadIsNotTheNativeGetter() {
        val event = measuredClientEvent.replace("@Override public DataGenerator getGenerator()",
            "public DataGenerator getGenerator(int selector)")
        val file = java("MeasuredEvent", event)
        assertEquals(pairedMove(pairedLauncher), pairedMove(inferredClient(pairedLauncher)))
        assertEquals(event, file.readText())
    }

    @Test fun aProjectClientsUnrelatedGetterDoesNotChangeEitherWriter() {
        val text = "package sample; class Other { Object getGenerator() { return null; } }"
        val file = java("Other", text)
        assertEquals(pairedMove(pairedLauncher), pairedMove(inferredClient(pairedLauncher)))
        assertEquals(text, file.readText())
    }

    @Test fun anOverrideWithoutANativeWriterIsNotAClientMigration() {
        java("MeasuredEvent", measuredClientEvent)
        java("Register", "package sample; class Register { static void gather(MeasuredEvent event) {} }")
        val before = Forge1192DatagenSourcePass.readSources(root)
        for (pass in listOf(Forge1192ModelProvidersDatagen, Forge1192SoundDefinitionsDatagen)) {
            val dry = pass.analyze(root)
            assertEquals(0, dry.errorCount)
            assertEquals(0, dry.changeCount)
            assertEquals(dry, pass.apply(root))
        }
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    private fun witness(text: String, path: String = "src/test/java/sample/Fixture.java") =
        root.resolve(path).also { it.parent.createDirectories(); it.writeText(text) }

    private val independentWitness =
        "package sample; class Fixture { Object getGenerator() { return null; } }"

    @Test fun aProjectTestGetterIsNotAnOverrideOfTheTagGenerator() {
        val other = witness(independentWitness)
        moveFluid(typedFluid)
        assertEquals(independentWitness, other.readText())
        assertTrue(Forge1192DatagenOutputBinding.outputConflict(root) != null)
    }

    private fun independentTypedClient(sound: Boolean) {
        val other = witness(independentWitness)
        val (writer, source) = if (sound) chimes() to soundLauncher else nativeClientProvider(true)
        val pass = if (sound) Forge1192SoundDefinitionsDatagen else Forge1192ModelProvidersDatagen
        val file = java("Register", source)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = pass.analyze(root)
        assertEquals(0, dry.errorCount, dry.toString())
        assertEquals(2, dry.changeCount)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry, pass.apply(root))
        assertEquals(before.getValue(writer).replace("PackOutput", "DataGenerator"), writer.readText())
        val expected = source.replace("import net.minecraft.data.PackOutput;", "")
            .replace("PackOutput pack = producer.getPackOutput();", "")
            .replace("Chimes(pack,", "Chimes(producer,").replace("Labels(pack)", "Labels(producer)")
        assertEquals(expected, file.readText())
        assertEquals(independentWitness, other.readText())
    }

    @Test fun aSoundWriterMayKeepAnUnrelatedJavaTest() = independentTypedClient(true)

    @Test fun aLanguageWriterMayKeepAnUnrelatedJavaTest() = independentTypedClient(false)

    @Test fun aTagGeneratorCanStillBeOverriddenInTestSources() {
        val other = witness(nullableGenerator, "src/test/java/sample/MeasuredEvent.java")
        protectedTagOutput(typedFluid)
        assertEquals(nullableGenerator, other.readText())
    }

    @Test fun theClientDispatchProofReadsTheWitnessGraphToo() {
        val other = witness(measuredClientEvent, "src/test/java/sample/MeasuredEvent.java")
        chimes()
        clientSelectionHeld(soundLauncher, Forge1192SoundDefinitionsDatagen)
        assertEquals(measuredClientEvent, other.readText())
    }

    @Test fun aTestConstructorReferenceHoldsTheSourceContract() {
        val use = """
            package sample;
            class Fixture {
                java.util.function.BiFunction<net.minecraft.data.PackOutput,
                    net.minecraftforge.common.data.ExistingFileHelper, Chimes> provider = Chimes::new;
            }
        """.trimIndent()
        val other = witness(use)
        chimes()
        clientSelectionHeld(soundLauncher, Forge1192SoundDefinitionsDatagen, "changed provider contract")
        assertEquals(use, other.readText())
    }

    @Test fun evenAnUnrelatedUnparsedTestCannotCertifyTheClosure() {
        witness("package sample; class Broken {")
        protectedTagOutput(typedFluid, "unparsed Java witness")
    }

    @Test fun aMixedOrUnknownRootDoesNotAuthorizeTheTypedClient() {
        witness(independentWitness)
        val other = witness("package sample; class Other {}", "src/custom/java/sample/Other.java")
        chimes()
        clientSelectionHeld(soundLauncher, Forge1192SoundDefinitionsDatagen, "open source root")
        witness("package sample; class Foreign", "src/test/kotlin/sample/Foreign.kt")
        clientSelectionHeld(soundLauncher, Forge1192SoundDefinitionsDatagen, "open source root")
        assertEquals("package sample; class Other {}", other.readText())
    }

    private fun externalGenerator(tag: Boolean, withTest: Boolean) {
        val source = if (tag) {
            defaultBuild()
            fluidWriter()
            typedFluid
        } else {
            chimes()
            soundLauncher
        }
        val pass = if (tag) Forge1192BuiltinTagsDatagen else Forge1192SoundDefinitionsDatagen
        val extra = witness(nullableGenerator, "fixtures/java/sample/MeasuredEvent.java")
        val tests = if (withTest) witness(independentWitness) else null
        val build = root.resolve("build.gradle")
        val custom = build.readText() + "sourceSets.main.java.srcDir 'fixtures/java'\n"
        build.writeText(custom)
        clientSelectionHeld(source, pass, "unproved Java source roots")
        assertEquals(custom, build.readText())
        assertEquals(nullableGenerator, extra.readText())
        if (tests != null) assertEquals(independentWitness, tests.readText())
    }

    @Test fun aTagOverrideCanLiveInAnExtraGradleSourceRoot() = externalGenerator(true, false)

    @Test fun aClientOverrideCanLiveInAnExtraGradleSourceRoot() = externalGenerator(false, false)

    @Test fun anOrdinaryTestCannotCloseACustomTagRoot() = externalGenerator(true, true)

    @Test fun anOrdinaryTestCannotCloseACustomClientRoot() = externalGenerator(false, true)

    @Test fun theMinecraftBlockCannotChangeTheDispatchRoots() {
        val (_, source) = nativeClientProvider(false)
        val build = root.resolve("build.gradle")
        build.writeText(build.readText().replace("minecraft {",
            "minecraft {\n    project.sourceSets.main.java.srcDir 'extras'"))
        clientSelectionHeld(source, Forge1192ModelProvidersDatagen, "unproved Java source roots")
    }

    @Test fun aNewSourceCannotHideInAResourceDeclaration() {
        chimes()
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() +
            "sourceSets.main.resources {\n    project.sourceSets.main.java.srcDir 'other'\n}\n")
        clientSelectionHeld(soundLauncher, Forge1192SoundDefinitionsDatagen, "unproved Java source roots")
    }

    @Test fun aSecondBuildScriptOrProjectLogicLeavesTheTypedWriterAlone() {
        val (_, source) = nativeClientProvider(true)
        root.resolve("settings.gradle.kts").writeText("include(\":extra\")")
        clientSelectionHeld(source, Forge1192ModelProvidersDatagen, "unproved Java source roots")
    }

    @Test fun aBareJavaTreeStillHasADirectlyInspectableRoot() {
        model()
        val source = java("Register", launcher)
        val pass = Forge1192ModelProvidersDatagen
        val dry = pass.analyze(root)
        assertEquals(0, dry.errorCount, dry.toString())
        assertEquals(2, dry.changeCount)
        assertEquals(dry, pass.apply(root))
        assertTrue("new NativeModel(gen, files)" in source.readText())
    }

    @Test fun knownRunsAndAResourceOnlySourceSetAreNotCustomJava() {
        chimes()
        val build = root.resolve("build.gradle")
        val script = build.readText().replace("minecraft {", """
            minecraft {
                runs {
                    client {
                        workingDirectory project.file('run')
                    }
                }
        """.trimIndent()) + "sourceSets.main.resources {\n    srcDir 'src/generated/resources'\n}\n"
        build.writeText(script)
        val file = java("Register", soundLauncher)
        val pass = Forge1192SoundDefinitionsDatagen
        val dry = pass.analyze(root)
        assertEquals(0, dry.errorCount, dry.toString())
        assertEquals(2, dry.changeCount)
        assertEquals(dry, pass.apply(root))
        assertEquals(script, build.readText())
        assertTrue("new Chimes(producer, assets)" in file.readText())
    }

    @Test fun theAdditionalMappingSpellingIsLocalToJavaRootProofs() {
        defaultBuild()
        val script = root.resolve("build.gradle").readText()
        assertTrue(Forge1192GroovyLayout.standardJavaRoots(script))
        assertTrue(Forge1192GroovyLayout.standardJavaRoots(script.replace("channel: mapping_channel, version: mapping_version",
            "channel: project.mapping_channel, version: project.mapping_version")))
        kotlin.test.assertFailsWith<IllegalArgumentException> { Forge1192GroovyLayout.dependencyLines(script, 0) }
        assertTrue(!Forge1192GroovyLayout.standardJavaRoots(script + "apply from: 'more.gradle'\n"))
    }

    @Test fun anInferredStaticTagWithAnIndependentTestMatchesTheTypedTree() {
        val other = witness(independentWitness)
        assertEquals(moveFluid(typedFluid), moveFluid(shortFluid))
        assertEquals(independentWitness, other.readText())
        assertTrue(!Forge1192DatagenOutputBinding.defaultLauncher(root))
    }

    @Test fun anInferredSoundWithAnIndependentTestMatchesTheTypedTree() {
        val other = witness(independentWitness)
        val pass = Forge1192SoundDefinitionsDatagen
        fun transfer(source: String): Map<Path, String> {
            val writer = chimes()
            val file = java("Register", source)
            val before = Forge1192DatagenSourcePass.readSources(root)
            val dry = pass.analyze(root)
            assertEquals(0, dry.errorCount, dry.toString())
            assertEquals(2, dry.changeCount)
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry, pass.apply(root))
            assertEquals(before.getValue(writer).replace("PackOutput", "DataGenerator"), writer.readText())
            assertEquals(inferredClient(soundLauncher).replace("var pack = producer.getPackOutput();", "")
                .replace("Chimes(pack,", "Chimes(producer,"), file.readText())
            assertEquals(independentWitness, other.readText())
            return Forge1192DatagenSourcePass.readSources(root)
        }
        assertEquals(transfer(soundLauncher), transfer(inferredClient(soundLauncher)))
    }

    @Test fun theInferredSoundRootCannotDiscardATestGeneratorOverride() {
        val other = witness(measuredClientEvent, "src/test/java/sample/MeasuredEvent.java")
        chimes()
        inferredBlocked(inferredClient(soundLauncher), Forge1192SoundDefinitionsDatagen)
        assertEquals(measuredClientEvent, other.readText())
    }

    @Test fun theInferredTagRootCannotDiscardATestLookupOverride() {
        val other = witness(measuredEvent, "src/test/java/sample/MeasuredEvent.java")
        defaultBuild()
        fluidWriter()
        inferredBlocked(shortFluid, Forge1192BuiltinTagsDatagen)
        assertEquals(measuredEvent, other.readText())
    }

    @Test fun aTestReadOfTheInferredProviderIsStillAContractUse() {
        val code = "package sample; class Fixture { Chimes writer; }"
        val other = witness(code)
        chimes()
        inferredBlocked(inferredClient(soundLauncher), Forge1192SoundDefinitionsDatagen)
        assertEquals(code, other.readText())
    }

    @Test fun testOwnershipStillIncludesTheActualProviderAncestor() {
        val text = "package net.minecraftforge.common.data; class SoundDefinitionsProvider {}"
        val other = witness(text, "src/test/java/net/minecraftforge/common/data/SoundDefinitionsProvider.java")
        chimes()
        inferredBlocked(inferredClient(soundLauncher), Forge1192SoundDefinitionsDatagen)
        assertEquals(text, other.readText())
    }

    @Test fun unrelatedTestCodeDoesNotAdmitExtraDeclaredJavaRoots() {
        val other = witness(independentWitness)
        chimes()
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'fixtures/java'\n")
        inferredBlocked(inferredClient(soundLauncher), Forge1192SoundDefinitionsDatagen)
        assertEquals(independentWitness, other.readText())
    }

    @Test fun testsCannotEnlargeTheInferredRegistrationLayout() {
        witness(independentWitness)
        chimes()
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.resources {\n    srcDir 'src/generated/resources'\n}\n")
        inferredBlocked(inferredClient(soundLauncher), Forge1192SoundDefinitionsDatagen)
    }

    @Test fun aSecondarySourceSetIsNotAConventionalTestWitness() {
        val other = witness(independentWitness, "src/integration/java/sample/Fixture.java")
        witness("package sample; class Other {}", "src/test/java/sample/Other.java")
        defaultBuild()
        fluidWriter()
        inferredBlocked(shortFluid, Forge1192BuiltinTagsDatagen)
        assertEquals(independentWitness, other.readText())
    }

    @Test fun theSharedSingleOutputContractHasNotChangedForLootWriters() {
        val other = witness(independentWitness)
        ledger()
        inferredBlocked(inferredClient(lootLauncher), Forge1192LootModifierDatagen)
        assertEquals(independentWitness, other.readText())
    }

    private val measuredLootEvent = measuredClientEvent.replace("includeClient()", "includeServer()")

    @Test fun aTypedLootRootMustKeepTheEarlyGeneratorDereference() {
        java("MeasuredEvent", measuredLootEvent)
        ledger()
        assertTrue("return null;" in measuredLootEvent && "includeServer() { reads++" in measuredLootEvent)
        clientSelectionHeld(lootLauncher, Forge1192LootModifierDatagen)
    }

    @Test fun anInferredLootRootMustKeepTheEarlyGeneratorDereference() {
        java("MeasuredEvent", measuredLootEvent)
        ledger()
        val source = inferredClient(lootLauncher)
        clientSelectionHeld(source, Forge1192LootModifierDatagen)
        clientSelectionHeld(inferInputs(source, true, false), Forge1192LootModifierDatagen)
    }

    @Test fun aPossibleOutputOverrideHoldsTheLootRegistration() {
        // A source-graph witness only, not an SDK subclassability assertion.
        java("Catalog", """
            package sample;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.PackOutput;
            abstract class Catalog extends DataGenerator {
                Catalog(java.nio.file.Path path, net.minecraft.WorldVersion version) {
                    super(path, version, true);
                }
                @Override public abstract PackOutput getPackOutput();
            }
        """)
        ledger()
        for (source in listOf(lootLauncher, inferredClient(lootLauncher)))
            clientSelectionHeld(source, Forge1192LootModifierDatagen, "getPackOutput()")
    }

    @Test fun aTestEventCanWitnessAChangedLootGate() {
        val other = witness(measuredLootEvent, "src/test/java/sample/MeasuredEvent.java")
        ledger()
        clientSelectionHeld(lootLauncher, Forge1192LootModifierDatagen)
        assertEquals(measuredLootEvent, other.readText())
    }

    @Test fun anExtraJavaRootCannotHideAProviderOverride() {
        val other = witness(measuredLootEvent, "other/java/sample/MeasuredEvent.java")
        ledger()
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'other/java'\n")
        clientSelectionHeld(lootLauncher, Forge1192LootModifierDatagen, "unproved Java source roots")
        assertEquals(measuredLootEvent, other.readText())
    }

    @Test fun aSharedClientAndServerRootCannotPartiallyRetireTheCall() {
        pairedProject(typedGroup)
        ledger()
        java("MeasuredEvent", measuredLootEvent)
        val passes = listOf(Forge1192ModelProvidersDatagen, Forge1192SoundDefinitionsDatagen,
            Forge1192LootModifierDatagen)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        assertEquals(listOf(0, 0, 0), dry.passResults.map { it.changeCount })
        for (stage in dry.passResults) assertTrue("preserve generator dispatch" in stage.errors.single())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
    }

    private fun independentLootGetter(text: String, name: String) {
        val peer = java(name, text)
        for (source in listOf(lootLauncher, inferredClient(lootLauncher))) {
            val writer = ledger()
            val file = java("Register", source)
            val before = Forge1192DatagenSourcePass.readSources(root)
            val pass = Forge1192LootModifierDatagen
            val dry = pass.analyze(root)
            assertEquals(0, dry.errorCount, dry.toString())
            assertEquals(2, dry.changeCount)
            assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
            assertEquals(dry, pass.apply(root))
            assertEquals(before.getValue(writer).replace("PackOutput", "DataGenerator"), writer.readText())
            assertEquals(inferredClient(source).replace("var pack = producer.getPackOutput();", "")
                .replace("new Ledger(pack)", "new Ledger(producer)"), file.readText())
            assertEquals(text, peer.readText())
        }
    }

    @Test fun anUnrelatedLootGetterIsNotAnEventOverride() = independentLootGetter(
        "package sample; class Other { Object getGenerator() { return null; } }", "Other")

    @Test fun anOverloadDoesNotObserveTheNoArgumentLootRead() = independentLootGetter(
        measuredLootEvent.replace("@Override public DataGenerator getGenerator()",
            "public DataGenerator getGenerator(int selector)"), "MeasuredEvent")

    private fun argumentMetadata() = guarded().replace(registration, "gen.addProvider(event.includeServer(), meta);")

    @Test fun metadataSelectorArgumentCannotRunAfterAFailedGeneratorRead() {
        java("MeasuredEvent", measuredLootEvent)
        val input = argumentMetadata()
        assertTrue(input.indexOf("gen.getPackOutput()") in 1 until input.indexOf("event.includeServer()"))
        clientSelectionHeld(input, Forge1192PackMetadata)
    }

    @Test fun metadataRegistrationCannotConsumeAnExtraFalseSelector() {
        java("MeasuredEvent", measuredLootEvent.replace("reads++; return true;", "reads++; return false;"))
        clientSelectionHeld(guarded(), Forge1192PackMetadata)
    }

    @Test fun metadataConstructionGuardStillFollowsTheOriginalOutputRead() {
        java("MeasuredEvent", measuredLootEvent)
        clientSelectionHeld(guardAll(guarded()), Forge1192PackMetadata)
    }

    @Test fun literalMetadataRegistrationMustNotDelayTheInitialOutputCheck() {
        java("MeasuredEvent", measuredLootEvent)
        val source = metadataLauncher().replace("gen = next;\n        ", "")
        clientSelectionHeld(source, Forge1192PackMetadata)
    }

    @Test fun anOutputGetterOverrideHoldsAllMetadataGates() {
        // Source-level dispatch witness only, independent of binary subclassability.
        java("Catalog", """
            package sample;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.PackOutput;
            abstract class Catalog extends DataGenerator {
                Catalog(java.nio.file.Path path, net.minecraft.WorldVersion version) {
                    super(path, version, true);
                }
                @Override public abstract PackOutput getPackOutput();
            }
        """)
        for (source in listOf(argumentMetadata(), guarded(), guardAll(guarded())))
            clientSelectionHeld(source, Forge1192PackMetadata, "getPackOutput()")
    }

    @Test fun externalJavaSourcesCannotProveOutputRetirementForMetadata() {
        val source = argumentMetadata()
        val other = witness(measuredLootEvent, "other/java/sample/MeasuredEvent.java")
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'other/java'\n")
        clientSelectionHeld(source, Forge1192PackMetadata, "unproved Java source roots")
        assertEquals(measuredLootEvent, other.readText())
    }

    private fun verifyMetadataSelectorMove() {
        for (input in listOf(argumentMetadata(), guarded(), guardAll(guarded()))) {
            val file = java("Register", input)
            val passes = listOf(Forge1192PackMetadata, Forge1192DataProviders)
            val plan = Pipeline(passes, dryRun = true).run(root)
            assertEquals(listOf(1, 0), plan.passResults.map { it.changeCount })
            assertEquals(0, plan.totalErrors, plan.toString())
            assertEquals(input, file.readText())
            assertEquals(plan.passResults, Pipeline(passes).run(root).passResults)
            val result = file.readText()
            val selector = result.indexOf("event.includeServer()")
            val writer = result.indexOf("new net.minecraft.data.DataProvider()")
            assertTrue(selector > 0 && writer > 0 && "PackOutput" !in result)
            assertEquals(input.contains("if (event.includeServer()) {"), selector < writer)
            assertEquals(selector, result.lastIndexOf("event.includeServer()"))
        }
    }

    @Test fun metadataKeepsItsThreeGatesWithAnUnrelatedProjectGetter() {
        val other = java("Other", "package sample; class Other { Object getGenerator() { return null; } }")
        val prior = other.readText()
        verifyMetadataSelectorMove()
        assertEquals(prior, other.readText())
    }

    @Test fun metadataMayStillMovePastAGetterWithDifferentArity() {
        val overload = measuredLootEvent.replace("@Override public DataGenerator getGenerator()",
            "public DataGenerator getGenerator(int index)")
        val other = java("MeasuredEvent", overload)
        verifyMetadataSelectorMove()
        assertEquals(overload, other.readText())
    }

    private fun inferredMetadata(text: String) = text.replace("import net.minecraft.data.PackOutput;\n", "")
        .replace("PackOutput output =", "var output =")

    private fun verifyInferredMetadata(typed: String) {
        val passes = listOf(Forge1192PackMetadata, Forge1192DataProviders)
        fun move(source: String): String {
            val file = java("Register", source)
            val plan = Pipeline(passes, dryRun = true).run(root)
            assertEquals(listOf(1, 0), plan.passResults.map { it.changeCount })
            assertEquals(0, plan.totalErrors, plan.toString())
            assertEquals(source, file.readText())
            assertEquals(plan.passResults, Pipeline(passes).run(root).passResults)
            val text = file.readText()
            assertTrue("PackOutput" !in text && "new net.minecraft.data.DataProvider()" in text)
            assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
            return text
        }
        val inferred = inferredMetadata(typed)
        assertTrue(inferred != typed && "var output =" in inferred)
        assertEquals(move(typed), move(inferred))
    }

    @Test fun inferredMetadataKeepsConditionalRegistrationAfterConstruction() {
        verifyInferredMetadata(guarded())
    }

    @Test fun inferredMetadataKeepsConditionalConstructionInsideTheServerBlock() {
        verifyInferredMetadata(guardAll(guarded()).replace("Component.literal", "Component.translatable")
            .replace(Regex("\\bgen\\b"), "producer"))
    }

    @Test fun aMetadataOutputReferenceOrValueReadStillOwnsTheRoot() {
        val source = inferredMetadata(guarded())
        for (read in listOf("Object seen = output;", "java.util.function.Supplier<String> memo = output::toString;",
            "Object other = gen.getPackOutput();")) {
            blocked(source.replace("        PackMetadataGenerator meta", "        $read\n        PackMetadataGenerator meta"))
        }
    }

    @Test fun inferredMetadataStillNeedsAStableGenerator() {
        val source = inferredMetadata(guarded())
        for (write in listOf("gen = next;", "((gen)) = next;", "event = null;")) {
            held(Forge1192PackMetadata, source.replace("        PackMetadataGenerator meta",
                "        $write\n        PackMetadataGenerator meta"))
        }
    }

    @Test fun inferredMetadataRejectsOtherGettersAndNoncanonicalDeclarations() {
        val source = inferredMetadata(guarded())
        blocked(source.replace("gen.getPackOutput()", "next.getPackOutput()"))
        blocked(source.replace("var output =", "@Deprecated final var output ="))
        blocked(source.replace("getPackOutput();", "getPackOutput(); // keep"))
        blocked(source.replace("import net.minecraft.data.DataGenerator;", "import sample.DataGenerator;"))
        held(Forge1192PackMetadata, source.replace("public final class Register", "public final class Register<PackOutput>"))
    }

    @Test fun inferredMetadataDoesNotConsumeAnUnrelatedExplicitOutputOwner() {
        val source = inferredMetadata(guarded())
        blocked(source.replace("import java.util.Map;", "import java.util.Map;\nimport net.minecraft.data.PackOutput;"))
        blocked(source.replace("static DataGenerator next;", "static DataGenerator next;\n    net.minecraft.data.PackOutput other;"))
    }

    @Test fun inferredMetadataRejectsOtherInclusionContracts() {
        val source = inferredMetadata(guarded())
        blocked(inferredMetadata(argumentMetadata()).replace("event.includeServer()", "other.includeClient()"))
        blocked(source.replace(registration, "gen.addProvider(Boolean.TRUE, meta);"))
        blocked(source.replace(registration, "$registration else return;"))
        blocked(source.replace("event.includeServer()", "event.includeClient()"))
    }

    @Test fun inferredMetadataCannotExposeServerSelectionToVirtualGeneratorDispatch() {
        java("MeasuredEvent", measuredLootEvent)
        val source = inferredMetadata(guarded())
        clientSelectionHeld(source, Forge1192PackMetadata)
        clientSelectionHeld(guardAll(source), Forge1192PackMetadata)
    }

    @Test fun inferredMetadataDoesNotProveOtherSourceRootsByConvention() {
        val source = inferredMetadata(guarded())
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'other/java'\n")
        blocked(source)
    }

    private fun nativeMetadataFactory(text: String) = text.replace("    static DataGenerator next;\n", "")
        .replace(Regex("\\bgen\\b"), "factory")

    private fun inferMetadataFactory(text: String) = text.replace("import net.minecraft.data.DataGenerator;\n", "")
        .replace("DataGenerator factory =", "var factory =")

    private fun checkFactory(source: String) {
        val baseline = nativeMetadataFactory(inferredMetadata(source))
        val inferred = inferMetadataFactory(baseline)
        assertTrue("DataGenerator" !in inferred && "var factory = event.getGenerator();" in inferred)
        fun migrate(input: String): String {
            val file = java("Register", input)
            val passes = listOf(Forge1192PackMetadata, Forge1192DataProviders)
            val dry = Pipeline(passes, dryRun = true).run(root)
            assertEquals(0, dry.totalErrors, dry.toString())
            assertEquals(input, file.readText())
            assertEquals(listOf(1, 0), dry.passResults.map { it.changeCount })
            assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
            val result = file.readText()
            assertTrue("factory.getOutputFolder()" in result && "PackOutput" !in result)
            assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
            return result
        }
        assertEquals(inferMetadataFactory(migrate(baseline)), migrate(inferred))
    }

    @Test fun metadataUsesTheSameInferredGeneratorForConditionalRegistration() {
        checkFactory(guarded())
    }

    @Test fun aServerBlockCanCaptureAnInferredGeneratorWithoutHoistingTheWriter() {
        checkFactory(guardAll(guarded()).replace("Component.literal", "Component.translatable"))
    }

    @Test fun inferredMetadataDoesNotConflateProjectGeneratorReferences() {
        val peer = java("DataGenerator", """
            package sample;
            public class DataGenerator { public Object getPackOutput() { return null; } }
        """)
        val prior = peer.readText()
        val source = inferMetadataFactory(nativeMetadataFactory(inferredMetadata(guarded())))
            .replace("var output =", "java.util.function.Function<DataGenerator, Object> project = DataGenerator::getPackOutput;\n        var output =")
        val file = java("Register", source)
        assertEquals(1, Forge1192PackMetadata.apply(root).changeCount)
        assertTrue("DataGenerator::getPackOutput;" in file.readText() && "var output =" !in file.readText())
        assertEquals(prior, peer.readText())
    }

    @Test fun keepReferencesToTheInferredNativeGeneratorOrItsRealType() {
        val source = inferMetadataFactory(nativeMetadataFactory(inferredMetadata(guarded())))
        for (read in listOf("java.util.function.Supplier<Object> left = factory::getPackOutput;",
            "java.util.function.Supplier<Object> left = event.getGenerator()::getPackOutput;",
            "java.util.function.Function<net.minecraft.data.DataGenerator, Object> left = net.minecraft.data.DataGenerator::getPackOutput;"))
            blocked(source.replace("var output =", "$read\n        var output ="))
    }

    @Test fun aChangedFactoryOrEventCannotSupplyAnInferredMetadataWriter() {
        val source = inferMetadataFactory(nativeMetadataFactory(inferredMetadata(guarded())))
        for (write in listOf("((factory)) = null;", "event = null;"))
            held(Forge1192PackMetadata, source.replace("        PackMetadataGenerator meta",
                "        $write\n        PackMetadataGenerator meta"))
    }

    @Test fun metadataDoesNotInferAFactoryFromAnotherValueOrAlias() {
        val source = inferMetadataFactory(nativeMetadataFactory(inferredMetadata(guarded())))
        blocked(source.replace("event.getGenerator();", "((GatherDataEvent) event).getGenerator();"))
        blocked(source.replace("var factory = event.getGenerator();", "var other = event.getGenerator();\n        var factory = other;"))
        blocked(source.replace("var output =", "var other = event.getGenerator();\n        var output ="))
    }

    @Test fun anInferredMetadataFactoryDoesNotConsumePartialTypeImports() {
        val source = nativeMetadataFactory(guarded())
        // An explicit native output is complete with a var generator: its
        // import and declaration agree. An unused type import is not proof.
        val mixed = inferMetadataFactory(source)
        verifyInferredMetadata(mixed)
        val unusedOutputImport = mixed.replace("PackOutput output =", "var output =")
        assertTrue(mixed != unusedOutputImport && "import net.minecraft.data.PackOutput;" in unusedOutputImport)
        blocked(unusedOutputImport)
        blocked(inferredMetadata(source).replace("DataGenerator factory =", "var factory ="))
        blocked(inferMetadataFactory(inferredMetadata(source)).replace(
            "import net.minecraftforge.data.event.GatherDataEvent;", "import sample.GatherDataEvent;"))
    }

    @Test fun anInferredMetadataFactoryMustRespectVirtualDispatch() {
        java("MeasuredEvent", measuredLootEvent)
        val source = inferMetadataFactory(nativeMetadataFactory(inferredMetadata(guarded())))
        clientSelectionHeld(source, Forge1192PackMetadata)
        clientSelectionHeld(inferMetadataFactory(nativeMetadataFactory(inferredMetadata(guardAll(guarded())))), Forge1192PackMetadata)
    }

    @Test fun conditionalMetadataRetainsOnlyProvenGeneratorLayouts() {
        val source = inferMetadataFactory(nativeMetadataFactory(inferredMetadata(guarded())))
        val direct = source.replace(registration.replace("gen.", "factory."), "factory.addProvider(true, meta);")
        assertEquals(inferMetadataFactory(nativeMetadataFactory(inferredMetadata(directArgument("true")))), direct)
        val file = java("Register", direct)
        val dry = Forge1192PackMetadata.analyze(root)
        assertEquals(1, dry.changeCount)
        assertEquals(0, dry.errorCount)
        assertEquals(dry, Forge1192PackMetadata.apply(root))
        assertTrue("factory.addProvider(true, meta);" in file.readText())
        blocked(direct.replace("true, meta", "Boolean.TRUE, meta"))
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'additional'\n")
        blocked(source)
        blocked(direct)
    }

    private fun metadataDeclaration(source: String, statement: String) = source
        .replace("public final class Register {",
            "public final class Register {\n    static int batches;\n    static int nextLength() { return ++batches; }")
        .replace("PackMetadataGenerator meta = new PackMetadataGenerator(output);", statement)

    private fun holdProviderSiblings(source: String) {
        val meta = "meta = new PackMetadataGenerator(output)"
        val other = "snapshots[] = new PackMetadataGenerator[nextLength()]"
        for (declarators in listOf("$meta, $other", "$other, $meta", "$meta, empty[][]")) {
            val input = metadataDeclaration(source, "PackMetadataGenerator $declarators;")
            assertTrue(declarators in input)
            val file = java("Register", input)
            val plan = Forge1192PackMetadata.analyze(root)
            assertEquals(listOf("Unproved native pack metadata (single metadata provider declarator): $file"), plan.errors)
            assertTrue(plan.changes.isEmpty() && plan.fallbacks.isEmpty())
            assertEquals(plan, Forge1192PackMetadata.apply(root))
            assertEquals(input, file.readText())
        }
    }

    @Test fun directMetadataCannotConsumeAnArrayDeclarator() {
        holdProviderSiblings(argumentMetadata())
        holdProviderSiblings(guarded().replace(registration, "gen.addProvider(true, meta);"))
    }

    @Test fun serverRegistrationCannotConsumeAnArrayDeclarator() {
        holdProviderSiblings(guarded())
        holdProviderSiblings(inferredMetadata(guarded()))
    }

    @Test fun aLocalFactoryDoesNotPermitExtraMetadataDeclarators() {
        holdProviderSiblings(inferMetadataFactory(nativeMetadataFactory(inferredMetadata(guarded()))))
    }

    @Test fun conditionalConstructionStillRequiresOneMetadataDeclarator() {
        holdProviderSiblings(guardAll(guarded()))
        holdProviderSiblings(inferredMetadata(guardAll(guarded())))
    }

    @Test fun aDistinctArrayInitializerIsNotPartOfTheMetadataDeclaration() {
        for (source in listOf(argumentMetadata(), guarded(), guardAll(guarded()), inferredMetadata(guarded()))) {
            val prefix = "int marker[] = new int[nextLength()];"
            val single = "PackMetadataGenerator meta = new PackMetadataGenerator(output);"
            val handler = "static void gather(GatherDataEvent event) {"
            val input = metadataDeclaration(source, single).replace(handler, "$handler\n        $prefix")
            assertTrue(prefix in input)
            val file = java("Register", input)
            val plan = Forge1192PackMetadata.analyze(root)
            assertEquals(1, plan.changeCount, plan.toString())
            assertEquals(0, plan.errorCount)
            assertEquals(input, file.readText())
            assertEquals(plan, Forge1192PackMetadata.apply(root))
            val after = file.readText()
            assertEquals(input.substringAfter(handler).substringBefore("DataGenerator gen ="),
                after.substringAfter(handler).substringBefore("DataGenerator gen ="))
            assertEquals(1, after.lines().count { prefix in it })
            assertTrue("new net.minecraft.data.DataProvider()" in after)
        }
    }

    private val captureText = "output dataFormat resourceFormat packDescription"

    private fun namedGeneratorMetadata(name: String, conditional: Boolean = false): String {
        val source = if (conditional) guarded() else argumentMetadata()
        return source.replace("PackOutput output =", "PackOutput destination =")
            .replace("new PackMetadataGenerator(output)", "new PackMetadataGenerator(destination)")
            .replace(Regex("\\bgen\\b"), name)
            .replace("Component.literal(\"test\")", "Component.literal(\"$captureText\")")
    }

    private fun verifyMetadataCapture(generator: String) {
        val source = namedGeneratorMetadata(generator)
        val file = java("Register", source)
        val passes = listOf(Forge1192PackMetadata, Forge1192DataProviders)
        val plan = Pipeline(passes, dryRun = true).run(root)
        assertEquals(0, plan.totalErrors, plan.toString())
        assertEquals(listOf(1, 0), plan.passResults.map { it.changeCount })
        assertEquals(source, file.readText())
        assertEquals(plan.passResults, Pipeline(passes).run(root).passResults)
        val text = file.readText()
        assertTrue("DataGenerator $generator = event.getGenerator();" in text)
        assertTrue("$generator.addProvider(event.includeServer(), meta);" in text)
        val anonymous = text.substringBefore("    private static void modporterWritePackMetadata1192(")
        fun member(base: String) = if (base == generator) base + "1192" else base
        val cache = member("output")
        val data = member("dataFormat")
        val description = member("packDescription")
        val resource = member("resourceFormat")
        assertTrue("private final int $data =" in anonymous)
        assertTrue("private final int $resource =" in anonymous)
        assertTrue("Component $description = Component.literal(\"$captureText\");" in anonymous)
        assertTrue("run(net.minecraft.data.CachedOutput $cache)" in anonymous)
        assertTrue("modporterWritePackMetadata1192($cache, () -> $generator.getOutputFolder().resolve(\"pack.mcmeta\"), " +
            "$description, $resource, $data);" in anonymous)
        assertTrue("private static void modporterWritePackMetadata1192(net.minecraft.data.CachedOutput output," in text)
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
    }

    @Test fun aCapturedOutputNameDoesNotResolveToTheRunParameter() = verifyMetadataCapture("output")
    @Test fun aCapturedDataFormatNameDoesNotResolveToAnInt() = verifyMetadataCapture("dataFormat")
    @Test fun aCapturedResourceFormatNameDoesNotResolveToAnInt() = verifyMetadataCapture("resourceFormat")
    @Test fun aCapturedDescriptionNameDoesNotResolveToAComponent() = verifyMetadataCapture("packDescription")

    @Test fun nonCollidingNamesNeedNoGeneratedSuffix() {
        for (name in listOf("output1192", "dataFormat1192", "packDescription1192", "resourceFormat1192"))
            verifyMetadataCapture(name)
    }

    @Test fun generatedCaptureNamesDoNotRelaxServerGuards() {
        for (name in listOf("output", "dataFormat", "resourceFormat", "packDescription"))
            blocked(namedGeneratorMetadata(name, conditional = true))
    }

    @Test fun freshNamesDoNotAuthorizeUnknownMetadataRoots() {
        val source = namedGeneratorMetadata("output")
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'extra'\n")
        blocked(source)
    }

    @Test fun freshNamesDoNotAuthorizeProjectGeneratorImports() {
        val source = namedGeneratorMetadata("dataFormat")
        java("Peer", "package net.minecraft.data; class DataGenerator {}")
        blocked(source)
    }

    @Test fun anInferredServerArgumentMatchesTheTypedMetadataWriter() {
        // The selector must remain an argument; it never skipped the call itself.
        val typed = argumentMetadata()
        verifyInferredMetadata(typed)
        val result = java("Register", inferredMetadata(typed))
        assertEquals(1, Forge1192PackMetadata.apply(root).changeCount)
        val text = result.readText()
        assertEquals(1, text.lines().count { it.trim() == "gen.addProvider(event.includeServer(), meta);" })
        assertTrue(text.indexOf("new net.minecraft.data.DataProvider()") < text.indexOf("event.includeServer()"))
        assertTrue("if (event.includeServer())" !in text)
    }

    @Test fun aServerSelectorArgumentCanFollowTwoInferredLocals() {
        checkFactory(argumentMetadata().replace("Component.literal", "Component.translatable"))
    }

    @Test fun anInferredServerArgumentKeepsTheCorrectCapturedGenerator() {
        val typed = namedGeneratorMetadata("output")
        val inferred = typed.replace("import net.minecraft.data.PackOutput;\n", "")
            .replace("PackOutput destination =", "var destination =")
        val file = java("Register", inferred)
        val dry = Forge1192PackMetadata.analyze(root)
        assertEquals(1, dry.changeCount)
        assertEquals(inferred, file.readText())
        assertEquals(dry, Forge1192PackMetadata.apply(root))
        val text = file.readText()
        assertTrue("run(net.minecraft.data.CachedOutput output1192)" in text)
        assertTrue("() -> output.getOutputFolder()" in text)
        assertTrue("output.addProvider(event.includeServer(), meta);" in text)
    }

    @Test fun theServerArgumentDoesNotLicenseOtherBooleanExpressions() {
        val direct = inferredMetadata(argumentMetadata())
        for (selector in listOf("(true)", "(false)", "event.<String>includeClient()", "!event.includeServer()",
            "event.includeServer() && event.includeClient()", "event.<String>includeServer()"))
            blocked(direct.replace("event.includeServer()", selector))
    }

    @Test fun inferredServerArgumentsCannotDiscardCommentsOrOtherStatements() {
        val direct = inferredMetadata(argumentMetadata())
        blocked(direct.replace("Map.of(", "Map.of(/* preserve */ "))
        blocked(direct.replace("        meta.add(", "\n        meta.add("))
        blocked(direct.replace("        gen.addProvider(", "        int remaining = 1;\n        gen.addProvider("))
    }

    @Test fun aRemainingOutputReadHoldsServerArgumentMetadata() {
        val direct = inferredMetadata(argumentMetadata())
        for (read in listOf("Object value = output;", "java.util.function.Supplier<String> saved = output::toString;",
            "Object other = gen.getPackOutput();"))
            blocked(direct.replace("        PackMetadataGenerator meta", "        $read\n        PackMetadataGenerator meta"))
        blocked(direct.replace("static DataGenerator next;", "static DataGenerator next;\n    net.minecraft.data.PackOutput other;"))
    }

    @Test fun aPotentialDispatchChangeHoldsTheInferredSelectorArgument() {
        java("MeasuredEvent", measuredLootEvent)
        val direct = inferredMetadata(argumentMetadata())
        clientSelectionHeld(direct, Forge1192PackMetadata)
        clientSelectionHeld(inferMetadataFactory(nativeMetadataFactory(direct)), Forge1192PackMetadata)
    }

    @Test fun aServerArgumentDoesNotRelaxMetadataOwnership() {
        val direct = inferredMetadata(argumentMetadata())
        blocked(direct.replace("import net.minecraftforge.data.event.GatherDataEvent;", "import sample.GatherDataEvent;"))
        blocked(direct.replace("import java.util.Map;", "import java.util.Map;\nimport demo.*;"))
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'more'\n")
        blocked(direct)
    }

    @Test fun directMetadataWithAnInferredOutputStillPreservesDeclaratorSiblings() {
        holdProviderSiblings(inferredMetadata(argumentMetadata()))
    }

    @Test fun aReassignedGeneratorOrEventDoesNotOwnTheSelectorArgument() {
        val direct = inferredMetadata(argumentMetadata())
        for (write in listOf("((gen)) = next;", "event = null;"))
            held(Forge1192PackMetadata, direct.replace("        PackMetadataGenerator meta",
                "        $write\n        PackMetadataGenerator meta"))
    }

    private fun writerSignature(source: String, prefix: String) {
        val file = java("Register", source)
        val passes = listOf(Forge1192PackMetadata, Forge1192DataProviders)
        val preview = Pipeline(passes, dryRun = true).run(root)
        assertEquals(0, preview.totalErrors, preview.toString())
        assertEquals(listOf(1, 0), preview.passResults.map { it.changeCount })
        assertEquals(source, file.readText())
        assertEquals(preview.passResults, Pipeline(passes).run(root).passResults)
        val output = file.readText()
        assertTrue("@${prefix}Override public ${prefix}String getName() { return \"Pack Metadata\"; }" in output)
        assertTrue("@${prefix}Override public void run(net.minecraft.data.CachedOutput output)" in output)
        assertTrue("gen.addProvider(event.includeServer(), meta);" in output)
        assertTrue("Component.literal(\"String Override\")" in output)
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
    }

    private fun argumentWithOwner(member: String = "") = argumentMetadata()
        .replace("static DataGenerator next;", "static DataGenerator next;\n    $member")
        .replace("Component.literal(\"test\")", "Component.literal(\"String Override\")")

    @Test fun aMetadataMemberReturnTypeDoesNotRebindTheWriter() {
        writerSignature(argumentWithOwner("static final class String {}"), "java.lang.")
    }

    @Test fun aMetadataMemberAnnotationDoesNotRebindTheWriter() {
        writerSignature(argumentWithOwner("@interface Override { int code(); }"), "java.lang.")
    }

    @Test fun metadataWriterChecksDeclaredPackageRatherThanFilename() {
        val peer = java("Headers", "package sample; final class String {}")
        writerSignature(argumentWithOwner(), "java.lang.")
        assertEquals("package sample; final class String {}", peer.readText())
    }

    @Test fun aPackageAnnotationCannotReplaceTheGeneratedMetadataMarker() {
        java("Headers", "package sample; @interface Override { int code(); }")
        writerSignature(argumentWithOwner(), "java.lang.")
    }

    @Test fun metadataValuesDoNotOwnTheWriterTypeNamespace() {
        writerSignature(argumentWithOwner("static int String, Override;"), "")
    }

    @Test fun unrelatedMetadataPeerTypesKeepTheExistingWriter() {
        java("Headers", "package unrelated; final class String {} @interface Override {}")
        writerSignature(argumentWithOwner(), "")
    }

    @Test fun explicitLanguageImportsBeatPackagePeersButNotMembers() {
        java("Headers", "package sample; final class String {} @interface Override {}")
        val input = argumentWithOwner().replace("import java.util.Map;",
            "import java.util.Map;\nimport java.lang.String;\nimport java.lang.Override;")
        writerSignature(input, "")
        writerSignature(input.replace("static DataGenerator next;", "static class String {}\n    static DataGenerator next;"),
            "java.lang.")
    }

    @Test fun aMetadataTypeParameterDoesNotChangeTheWriterSignature() {
        writerSignature(argumentWithOwner().replace("static void gather(", "static <String> void gather("), "java.lang.")
    }

    @Test fun metadataCannotQualifyThroughAProjectPackageRoot() {
        for (name in listOf("java", "com", "net"))
            blocked(argumentWithOwner("static class $name {} static class String {}"))
    }

    @Test fun aProjectPeerCannotStandInForTheJavaRoot() {
        java("Headers", "package sample; class java {} @interface Override {}")
        blocked(argumentWithOwner())
    }

    @Test fun directMetadataDoesNotGuessImportedOrInheritedPackageRoots() {
        blocked(argumentWithOwner().replace("import java.util.Map;", "import java.util.Map;\nimport other.*;"))
        blocked(argumentWithOwner().replace("class Register {", "class Register extends Parent {"))
    }

    @Test fun writerQualificationDoesNotWidenExistingProtectedMetadataGraphs() {
        val member = "static class String {}"
        val direct = argumentWithOwner(member)
        blocked(inferredMetadata(direct))
        blocked(direct.replace("gen.addProvider(event.includeServer(), meta);", registration))
    }

    private fun directArgument(selector: String) = argumentMetadata().replace("event.includeServer()", selector)

    private fun verifyArgumentPosition(selector: String) {
        val typed = directArgument(selector)
        verifyInferredMetadata(typed)
        val input = inferredMetadata(typed)
        val file = java("Register", input)
        assertEquals(1, Forge1192PackMetadata.apply(root).changeCount)
        val actual = file.readText()
        val call = "gen.addProvider($selector, meta);"
        assertEquals(1, actual.lines().count { it.trim() == call })
        assertTrue(actual.indexOf("new net.minecraft.data.DataProvider()") in 0 until actual.indexOf(call))
        assertTrue(actual.indexOf("getOutputFolder()") in 0 until actual.indexOf(call))
        assertTrue("if ($selector)" !in actual)
    }

    @Test fun trueArgumentRegistersAnInferredMetadataProvider() {
        verifyArgumentPosition("true")
    }

    @Test fun falseArgumentDoesNotSkipConstructionOrRegistration() {
        verifyArgumentPosition("false")
    }

    @Test fun theClientSelectorRemainsAnArgumentAfterConstruction() {
        verifyArgumentPosition("event.includeClient()")
    }

    @Test fun inferredMetadataGeneratorPreservesEachExactBooleanArgument() {
        for (flag in listOf("true", "false")) checkFactory(directArgument(flag))
    }

    @Test fun bothInferredDeclarationsPreserveClientSelection() {
        checkFactory(directArgument("event.includeClient()").replace("Component.literal", "Component.translatable"))
    }

    @Test fun anInferredArgumentIsNotAnArbitraryExpressionOrAnotherReceiver() {
        for (flag in listOf("!event.includeClient()", "event.includeClient() || event.includeServer()",
            "event.includeClient(false)", "(event).includeClient()", "event.includeClient() ? true : false"))
            blocked(inferredMetadata(directArgument(flag)))
        blocked(inferredMetadata(directArgument("false")).replace("gen.addProvider(", "gen.<String>addProvider("))
    }

    @Test fun newArgumentsDoNotAuthorizeAConditionalClientBlock() {
        for (source in listOf(guarded(), guardAll(guarded())))
            blocked(inferredMetadata(source.replace("event.includeServer()", "event.includeClient()")))
    }

    @Test fun knownArgumentsCannotDropOtherPackOutputReads() {
        for (flag in listOf("true", "false", "event.includeClient()")) {
            val direct = inferredMetadata(directArgument(flag))
            blocked(direct.replace("        PackMetadataGenerator meta",
                "        java.util.function.Supplier<String> saved = output::toString;\n        PackMetadataGenerator meta"))
        }
    }

    @Test fun aKnownArgumentStillRequiresOriginalGeneratorDispatch() {
        java("MeasuredEvent", measuredLootEvent)
        for (flag in listOf("false", "event.includeClient()"))
            clientSelectionHeld(inferMetadataFactory(nativeMetadataFactory(inferredMetadata(directArgument(flag)))),
                Forge1192PackMetadata)
    }

    @Test fun inferredArgumentsDoNotBypassExactStatementOrWriterOwnership() {
        val direct = inferredMetadata(directArgument("false"))
        blocked(direct.replace("false, meta", "false, /* own */ meta"))
        blocked(direct.replace("class Register {", "class Register {\n    static class String {}"))
        holdProviderSiblings(direct)
    }

    private fun preserveSectionRead(source: String) {
        val file = java("Register", source)
        val dry = Forge1192PackMetadata.analyze(root)
        assertEquals(listOf("Unproved native pack metadata (metadata section receiver binding): $file"), dry.errors)
        assertTrue(dry.changes.isEmpty() && dry.fallbacks.isEmpty())
        assertEquals(source, file.readText())
        assertEquals(dry, Forge1192PackMetadata.apply(root))
        assertEquals(source, file.readText())
    }

    private fun sectionSlot(name: String): String {
        java("SectionSlot", """
            package sample;
            import net.minecraft.server.packs.metadata.pack.PackMetadataSection;
            public final class SectionSlot { public static volatile PackMetadataSection $name; }
        """)
        return argumentWithOwner().replace("import java.util.Map;",
            "import java.util.Map;\nimport static sample.SectionSlot.$name;")
    }

    @Test fun aFalseArgumentStillEvaluatesTheVolatileSectionReceiver() {
        preserveSectionRead(argumentWithOwner("static volatile PackMetadataSection PackMetadataSection;")
            .replace("event.includeServer()", "false"))
    }

    @Test fun anImportedVolatileSectionReceiverIsNotAType() {
        preserveSectionRead(sectionSlot("PackMetadataSection").replace("event.includeServer()", "event.includeClient()"))
    }

    @Test fun anEarlierSectionLocalPreventsDiscardingTheReceiver() {
        preserveSectionRead(argumentWithOwner().replace("        PackMetadataGenerator meta",
            "        PackMetadataSection PackMetadataSection = null;\n        PackMetadataGenerator meta"))
    }

    @Test fun aSectionPatternInScopeAtTheRegistrationIsNotAnSdkOwner() {
        preserveSectionRead(argumentWithOwner("static Object candidate;").replace("        DataGenerator gen",
            "        if (!(candidate instanceof PackMetadataSection PackMetadataSection)) return;\n        DataGenerator gen"))
    }

    @Test fun aMemberTypeCannotClaimTheNativeSection() {
        preserveSectionRead(argumentWithOwner("static final class PackMetadataSection {}"))
    }

    @Test fun aSectionFieldDoesNotWeakenTheInferredOwnerGate() {
        blocked(inferredMetadata(argumentWithOwner("static volatile PackMetadataSection PackMetadataSection;")))
    }

    @Test fun anUnrelatedStaticSectionImportStillPermitsTheWriter() {
        writerSignature(sectionSlot("anotherSection"), "")
    }

    @Test fun anUnrelatedMethodMayNameItsParameterAfterTheSection() {
        writerSignature(argumentWithOwner("static void consume(Object PackMetadataSection) {}"), "")
    }

    @Test fun aSectionFieldInASeparateNestedClassIsNotAReceiver() {
        writerSignature(argumentWithOwner("static class Other { static volatile PackMetadataSection PackMetadataSection; }"), "")
    }

    @Test fun aMethodNamedLikeTheSectionDoesNotClaimItsValue() {
        writerSignature(argumentWithOwner("static int PackMetadataSection() { return 1; }"), "")
    }

    private fun mixedFactory(flag: String) = inferMetadataFactory(nativeMetadataFactory(directArgument(flag)))

    @Test fun anExplicitMetadataOutputCanFollowALocalGeneratorWithFalseSelection() {
        verifyInferredMetadata(mixedFactory("false"))
    }

    @Test fun anExplicitMetadataOutputKeepsClientSelectionAfterConstruction() {
        verifyInferredMetadata(mixedFactory("event.includeClient()").replace("Component.literal", "Component.translatable"))
    }

    @Test fun theMixedMetadataPairPreservesServerAndTrueArguments() {
        for (flag in listOf("true", "event.includeServer()")) verifyInferredMetadata(mixedFactory(flag))
    }

    @Test fun mixedMetadataRequiresTheRealEventAndGeneratorRoot() {
        val source = mixedFactory("true")
        blocked(source.replace("event.getGenerator()", "other.getGenerator()"))
        blocked(source.replace("var factory = event.getGenerator();", "var owner = event.getGenerator(); var factory = owner;"))
        blocked(source.replace("factory.getPackOutput()", "other.getPackOutput()"))
    }

    @Test fun mixedMetadataPreservesOtherReadsAndWrites() {
        val source = mixedFactory("false")
        for (read in listOf("java.util.function.Supplier<String> keep = output::toString;", "Object saved = output;",
            "Object copy = factory.getPackOutput();"))
            blocked(source.replace("        PackMetadataGenerator meta", "        $read\n        PackMetadataGenerator meta"))
        for (write in listOf("((factory)) = null;", "event = null;"))
            held(Forge1192PackMetadata, source.replace("        PackMetadataGenerator meta",
                "        $write\n        PackMetadataGenerator meta"))
    }

    @Test fun aMixedMetadataSelectorMustBeOneExactArgument() {
        for (flag in listOf("!event.includeServer()", "event.includeClient() && event.includeServer()", "other.includeClient()"))
            blocked(mixedFactory(flag))
        blocked(mixedFactory("true").replace("factory.addProvider(", "factory.<String>addProvider("))
    }

    @Test fun mixedMetadataDoesNotRelocateConditionalConstruction() {
        for (source in listOf(guarded(), guardAll(guarded()))) {
            val mixed = inferMetadataFactory(nativeMetadataFactory(source))
            verifyInferredMetadata(mixed)
            blocked(mixed.replace("event.includeServer()", "!event.includeServer()"))
        }
    }

    @Test fun mixedMetadataRequiresAClosedOwnerAndTheExactOutputImport() {
        val source = mixedFactory("false")
        blocked(source.replace("import net.minecraft.data.PackOutput;", "import sample.PackOutput;"))
        blocked(source.replace("class Register {", "class Register {\n    static volatile PackMetadataSection PackMetadataSection;"))
        holdProviderSiblings(source)
    }

    @Test fun mixedMetadataRejectsUnverifiedSourceRoots() {
        val source = mixedFactory("true")
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'other/java'\n")
        blocked(source)
    }

    @Test fun theMixedMetadataProofDoesNotAllowVirtualGeneratorEffects() {
        java("MeasuredEvent", measuredLootEvent)
        clientSelectionHeld(mixedFactory("false"), Forge1192PackMetadata)
    }

    private fun inferPackWriter(text: String) =
        text.replace("PackMetadataGenerator meta =", "var meta =").also { assertTrue(it != text) }

    private fun verifyPackWriter(text: String) {
        val inferred = inferPackWriter(text)
        verifyInferredMetadata(inferred)
        val fromInferred = root.resolve("src/main/java/sample/Register.java").readText()
        val file = java("Register", text)
        assertEquals(1, Forge1192PackMetadata.apply(root).changeCount)
        assertEquals(file.readText(), fromInferred)
    }

    @Test fun anInferredWriterKeepsTheFalseRegistrationWithTypedInputs() {
        verifyPackWriter(directArgument("false"))
    }

    @Test fun anInferredWriterAcceptsTheNativeGeneratorInEitherForm() {
        verifyPackWriter(mixedFactory("event.includeClient()").replace("Component.literal", "Component.translatable"))
    }

    @Test fun inferringTheWriterPreservesTheExactTrueAndServerExpressions() {
        for (flag in listOf("true", "event.includeServer()")) verifyPackWriter(directArgument(flag))
    }

    @Test fun anInferredWriterIsNotAnAliasOrAFactoryResult() {
        val input = inferPackWriter(directArgument("true"))
        for (constructor in listOf("select(output)", "new PackMetadataGenerator(copy)",
            "new PackMetadataGenerator(output) {}", "new PackMetadataGenerator(output, other)"))
            blocked(input.replace("new PackMetadataGenerator(output)", constructor))
    }

    @Test fun inferringTheWriterDoesNotRetireOtherOutputUses() {
        for (input in listOf(directArgument("true"), inferredMetadata(mixedFactory("false")))) {
            val source = inferPackWriter(input)
            for (read in listOf("Object saved = output;", "java.util.function.Supplier<String> keep = output::toString;"))
                blocked(source.replace("        var meta =", "        $read\n        var meta ="))
        }
    }

    @Test fun anInferredWriterStillNeedsAStableRootAndGenerator() {
        val typed = inferPackWriter(directArgument("true"))
        held(Forge1192PackMetadata, typed.replace("        var meta =", "        gen = next;\n        var meta ="))
        val mixed = inferPackWriter(mixedFactory("true"))
        held(Forge1192PackMetadata, mixed.replace("        var meta =", "        event = null;\n        var meta ="))
    }

    @Test fun providerInferenceDoesNotChangeTheConditionalRegistrationContract() {
        for (input in listOf(guarded(), guardAll(guarded()))) {
            verifyPackWriter(input)
            checkFactory(inferPackWriter(input))
            val wrongPredicate = input.replace("event.includeServer()", "event.includeClient()")
            blocked(inferPackWriter(wrongPredicate))
            blocked(inferPackWriter(inferredMetadata(inferMetadataFactory(nativeMetadataFactory(wrongPredicate)))))
        }
    }

    @Test fun providerInferenceRejectsComputedOrForeignSelectors() {
        for (flag in listOf("event.includeServer() || event.includeClient()", "!event.includeClient()", "other.includeServer()"))
            blocked(inferPackWriter(directArgument(flag)))
    }

    @Test fun anInferredProviderRequiresTheExactNativeOwnerAndAnIsolatedDeclaration() {
        val input = inferPackWriter(directArgument("false"))
        blocked(input.replace("import net.minecraft.data.metadata.PackMetadataGenerator;",
            "import net.minecraft.data.metadata.PackMetadataGenerator;\nimport sample.*;"))
        blocked(input.replace("class Register {", "class Register {\n    static class PackMetadataGenerator {}"))
        blocked(input.replace("var meta =", "@Deprecated final var meta ="))
        blocked(input.replace("var meta =", "touch(); final var meta ="))
        blocked(input.replace("var meta =", "touch(); var meta ="))
    }

    @Test fun anInferredProviderDoesNotAssumeUnexaminedSourceDirectoriesAreEmpty() {
        val input = inferPackWriter(directArgument("true"))
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'extra/java'\n")
        blocked(input)
    }

    private fun checkWriterPosition(typed: String, block: Boolean, full: Boolean) {
        val from = if (full) inferMetadataFactory(nativeMetadataFactory(inferredMetadata(typed))) else typed
        val source = inferPackWriter(from)
        val file = java("Register", source)
        val passes = listOf(Forge1192PackMetadata, Forge1192DataProviders)
        val plan = Pipeline(passes, dryRun = true).run(root)
        assertEquals(source, file.readText())
        assertEquals(0, plan.totalErrors, plan.toString())
        assertEquals(listOf(1, 0), plan.passResults.map { it.changeCount })
        assertEquals(plan.passResults, Pipeline(passes).run(root).passResults)
        val actual = file.readText()
        val receiver = if (full) "factory" else "gen"
        val gate = "if (event.includeServer())"
        val call = "$receiver.addProvider(true, meta);"
        val writer = "new net.minecraft.data.DataProvider()"
        val description = "packDescription = Component.translatable"
        val lookup = "$receiver.getOutputFolder()"
        val sequence = if (block) listOf("$gate {", writer, description, lookup, "$call\n        }\n    }")
            else listOf(writer, description, lookup, "$gate $call")
        assertTrue(sequence.all { token -> actual.indexOf(token) >= 0 && actual.indexOf(token) == actual.lastIndexOf(token) })
        assertTrue(sequence.map { actual.indexOf(it) }.zipWithNext().all { (a, b) -> a < b }, actual)
        assertEquals(1, actual.lines().count { "includeServer(" in it })
        assertEquals(1, actual.lines().count { "addProvider(" in it })
        assertTrue("PackOutput" !in actual && "PackMetadataGenerator" !in actual)
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
        assertEquals(actual, file.readText())
    }

    @Test fun varMetadataRegistrationRemainsAfterUnconditionalWriterConstruction() {
        checkWriterPosition(guarded().replace("Component.literal", "Component.translatable"), false, false)
    }

    @Test fun varMetadataConstructionStaysInsideTheServerBlock() {
        checkWriterPosition(guardAll(guarded()).replace("Component.literal", "Component.translatable"), true, false)
    }

    @Test fun inferredMetadataRootsPreserveAnOuterWriterAndATerminalGate() {
        checkWriterPosition(guarded().replace("Component.literal", "Component.translatable"), false, true)
    }

    @Test fun allVarRootsDoNotMoveAConditionalWriter() {
        checkWriterPosition(guardAll(guarded()).replace("Component.literal", "Component.translatable"), true, true)
    }

    @Test fun conditionalWriterInferenceDoesNotInventASecondBranch() {
        blocked(inferPackWriter(guarded()).replace(registration, "$registration else return;"))
        val input = inferPackWriter(guardAll(guarded()))
        val end = "gen.addProvider(true, meta);\n        }"
        assertTrue(end in input)
        blocked(input.replace(end, "$end else return;"))
    }

    @Test fun theGuardCannotHideAnotherReadOfTheMetadataRoot() {
        for (input in listOf(guarded(), guardAll(guarded()))) {
            val source = inferPackWriter(input)
            for (read in listOf("Object other = output;", "java.util.function.Supplier<String> keep = output::toString;")) {
                val line = "        PackOutput output = gen.getPackOutput();"
                assertTrue(line in source)
                blocked(source.replace(line, "$line\n        $read"))
            }
        }
    }

    @Test fun varMetadataDoesNotWeakenTheGateOrItsCall() {
        val input = inferPackWriter(guarded())
        for (selector in listOf("!event.includeServer()", "event.includeClient()", "enabled()", "other.includeServer()"))
            blocked(input.replace("event.includeServer()", selector))
        blocked(input.replace("addProvider(true,", "addProvider(false,"))
        blocked(input.replace("gen.addProvider", "next.addProvider"))
    }

    @Test fun guardedInferredMetadataRejectsSpecializedCallsAndNonIsolatedStatements() {
        val input = inferPackWriter(guarded())
        blocked(input.replace("Component.literal", "Component.<String>literal"))
        blocked(input.replace("meta.add(", "meta.<String>add("))
        blocked(input.replace("var meta =", "touch(); var meta ="))
        blocked(input.replace("var meta =", "var /* retained */ meta ="))
    }

    @Test fun guardedInferenceStillRequiresTheOriginalGeneratorProof() {
        for (input in listOf(guarded(), guardAll(guarded()))) {
            val source = inferPackWriter(input)
            val mixed = inferMetadataFactory(nativeMetadataFactory(source))
            verifyInferredMetadata(mixed)
            blocked(mixed.replace("event.getGenerator()", "other.getGenerator()"))
            held(Forge1192PackMetadata, source.replace("        PackOutput output", "        gen = next;\n        PackOutput output"))
        }
    }

    @Test fun aGuardedInferredProviderDoesNotUseAnUnprovedWriterNamespace() {
        val input = inferPackWriter(guardAll(guarded()))
        java("Marker", "package sample; @interface Override {}")
        blocked(input)
    }

    private fun mixedServer(block: Boolean): String {
        val text = if (block) guardAll(guarded()) else guarded()
        return inferMetadataFactory(nativeMetadataFactory(text))
    }

    private fun verifyMixedServer(block: Boolean, translated: Boolean) {
        val text = mixedServer(block)
        val source = if (translated) text.replace("Component.literal", "Component.translatable") else text
        verifyPackWriter(source)
        val result = root.resolve("src/main/java/sample/Register.java").readText()
        val make = "new net.minecraft.data.DataProvider()"
        val gate = "if (event.includeServer())"
        val add = "factory.addProvider(true, meta);"
        val pack = "packDescription = Component." + (if (translated) "translatable" else "literal")
        val path = "() -> factory.getOutputFolder()"
        val order = if (block) listOf("$gate {", make, pack, path, "$add\n        }\n    }")
            else listOf(make, pack, path, "$gate $add")
        assertTrue(order.all { result.indexOf(it) >= 0 && result.indexOf(it) == result.lastIndexOf(it) }, result)
        assertTrue(order.map { result.indexOf(it) }.zipWithNext().all { (a, b) -> a < b })
        assertEquals(1, result.lines().count { "includeServer(" in it })
        assertEquals(1, result.lines().count { "addProvider(" in it })
        assertTrue("var factory = event.getGenerator();" in result && "PackOutput" !in result)
    }

    @Test fun aMixedServerCallDoesNotMoveConstructionIntoTheGuard() {
        verifyMixedServer(block = false, translated = false)
    }

    @Test fun aMixedServerBlockDoesNotConstructBeforeTheGuard() {
        verifyMixedServer(block = true, translated = false)
    }

    @Test fun mixedServerMetadataPreservesTheTranslatableFactory() {
        verifyMixedServer(block = false, translated = true)
        verifyMixedServer(block = true, translated = true)
    }

    @Test fun mixedServerMetadataDoesNotBroadenThePredicateOrTheRegistration() {
        for (source in listOf(mixedServer(false), mixedServer(true))) {
            for (predicate in listOf("event.includeServer() && event.includeClient()", "event.includeClient()", "other.includeServer()"))
                blocked(source.replace("event.includeServer()", predicate))
            blocked(inferPackWriter(source).replace("addProvider(true,", "addProvider(false,"))
            blocked(source.replace("factory.addProvider", "other.addProvider"))
        }
    }

    @Test fun mixedServerMetadataRejectsAnElseOrAnExtraStatement() {
        val call = mixedServer(false)
        val line = "factory.addProvider(true, meta);"
        blocked(call.replace(line, "$line else return;"))
        blocked(inferPackWriter(mixedServer(true)).replace(line, "$line observe();"))
    }

    @Test fun mixedServerMetadataRequiresTheEventGeneratorAndOriginalOutput() {
        for (source in listOf(mixedServer(true), inferPackWriter(mixedServer(false)))) {
            blocked(source.replace("event.getGenerator()", "other.getGenerator()"))
            blocked(source.replace("factory.getPackOutput()", "other.getPackOutput()"))
            blocked(source.replace("import net.minecraft.data.PackOutput;", "import sample.PackOutput;"))
        }
    }

    @Test fun mixedServerMetadataCannotDropAnotherReadOrGetter() {
        val line = "        PackOutput output = factory.getPackOutput();"
        for (source in listOf(mixedServer(false), inferPackWriter(mixedServer(true)))) {
            assertTrue(line in source)
            for (read in listOf("Object keep = output;", "java.util.function.Supplier<String> keep = output::toString;",
                "Object other = factory.getPackOutput();"))
                blocked(source.replace(line, "$line\n        $read"))
        }
    }

    @Test fun aGuardCannotRescueAReboundMixedFactory() {
        val line = "        PackOutput output = factory.getPackOutput();"
        for (source in listOf(mixedServer(true), inferPackWriter(mixedServer(false)))) {
            assertTrue(line in source)
            for (write in listOf("((factory)) = null;", "event = null;"))
                held(Forge1192PackMetadata, source.replace(line, "$line\n        $write"))
        }
    }

    @Test fun mixedServerMetadataKeepsThePlainCallAndSingleDeclarationProof() {
        val source = mixedServer(false)
        blocked(source.replace("Component.literal", "Component.<String>literal"))
        blocked(source.replace("meta.add(", "meta.<String>add("))
        blocked(source.replace("factory.addProvider(", "factory.<String>addProvider("))
        blocked(source.replace("new PackMetadataGenerator(output);", "new PackMetadataGenerator(output), other[] = null;"))
    }

    @Test fun mixedServerMetadataDoesNotAssumeNativeDispatchAcrossAProjectOverride() {
        val input = mixedServer(true)
        java("MeasuredEvent", measuredLootEvent)
        clientSelectionHeld(input, Forge1192PackMetadata)
        clientSelectionHeld(inferPackWriter(input), Forge1192PackMetadata)
    }

    private fun preserveFormatReceiver(source: String) {
        val file = java("Register", source)
        val originals = Forge1192DatagenSourcePass.readSources(root)
        val plan = Forge1192PackMetadata.analyze(root)
        assertEquals(listOf("Unproved native pack metadata (metadata format receiver binding): $file"), plan.errors)
        assertTrue(plan.changes.isEmpty() && plan.fallbacks.isEmpty())
        assertEquals(originals, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(plan, Forge1192PackMetadata.apply(root))
        assertEquals(originals, Forge1192DatagenSourcePass.readSources(root))
    }

    private fun formatBindings() {
        java("Formats", """
            package sample;
            import net.minecraft.server.packs.PackType;
            public final class Formats {
                public static volatile Formats Map;
                public static volatile Formats Other;
                public static volatile net.minecraft.server.packs.PackType PackType;
                public static volatile net.minecraft.SharedConstants SharedConstants;
                public int reads;
                public java.util.Map<PackType, Integer> of(PackType key, Integer number) {
                    reads++;
                    return java.util.Map.of(key, number);
                }
            }
        """)
    }

    private fun importedFormat(name: String): String {
        formatBindings()
        return argumentWithOwner().replace("import java.util.Map;",
            "import java.util.Map;\nimport static sample.Formats.$name;")
    }

    private fun guardedFormatLookup(source: String, name: String = "Map"): String {
        formatBindings()
        val header = "static void gather(GatherDataEvent event) {"
        assertTrue(header in source)
        return source.replace(header,
            "static Object current = new Formats();\n    $header\n        if (!(current instanceof Formats $name)) return;")
    }

    @Test fun aMapImportMayDispatchToAnInstanceFactory() {
        preserveFormatReceiver(importedFormat("Map"))
    }

    @Test fun aConstantQueryCanStillReadTheImportedField() {
        preserveFormatReceiver(importedFormat("SharedConstants").replace("event.includeServer()", "false"))
    }

    @Test fun aPackTypeConstantCanStillEvaluateAnImportedReceiver() {
        preserveFormatReceiver(importedFormat("PackType"))
    }

    @Test fun aPatternMayOwnTheMapCallAfterAnEarlyReturn() {
        preserveFormatReceiver(guardedFormatLookup(argumentWithOwner()))
    }

    @Test fun aDirectVarWriterMustPreserveAFormatReceiver() {
        preserveFormatReceiver(guardedFormatLookup(inferPackWriter(directArgument("event.includeClient()"))))
    }

    @Test fun aServerGuardDoesNotAuthorizeAnEarlierPatternReceiver() {
        val input = inferMetadataFactory(nativeMetadataFactory(inferredMetadata(guarded())))
        preserveFormatReceiver(guardedFormatLookup(input))
    }

    @Test fun aConditionalWriterBlockCanAlsoCaptureAFormatReceiver() {
        preserveFormatReceiver(guardedFormatLookup(guardAll(guarded())))
    }

    @Test fun aNestedMapTypeCanDefineItsOwnFactory() {
        preserveFormatReceiver(argumentWithOwner("""
            static final class Map<K, V> extends java.util.HashMap<K, V> {
                static int calls;
                static <K, V> Map<K, V> of(K key, V value) {
                    calls++;
                    Map<K, V> result = new Map<>();
                    result.put(key, value);
                    return result;
                }
            }
        """.trimIndent()))
    }

    @Test fun anExplicitFormatImportWithAnotherNameIsNotTheReceiver() {
        writerSignature(importedFormat("Other"), "")
    }

    @Test fun anUnrelatedPatternDoesNotChangeTheMapFactory() {
        writerSignature(guardedFormatLookup(argumentWithOwner(), "aField"), "")
    }

    @Test fun anUnrelatedPatternDoesNotAffectTheInferredOutputProof() {
        verifyInferredMetadata(guardedFormatLookup(guarded(), "table"))
    }

    @Test fun aMethodNamedMapIsNotAFormatValue() {
        writerSignature(argumentWithOwner("static int Map() { return 41; }"), "")
    }

    @Test fun aNestedTypeWithAnotherNameIsNotTheFactory() {
        writerSignature(argumentWithOwner("static final class Table<K, V> extends java.util.HashMap<K, V> {}"), "")
    }

    @Test fun anotherMethodMayUseAFlowScopedMap() {
        val source = argumentWithOwner("static boolean isIndex(Object item) { return item instanceof java.util.Map<?, ?> Map && Map.isEmpty(); }")
        writerSignature(source, "")
    }

    private fun cannotQualifyFormatReads(source: String, name: String) {
        val input = guardedFormatLookup(source, name)
        val file = java("Register", input)
        val original = Forge1192DatagenSourcePass.readSources(root)
        val plan = Forge1192PackMetadata.analyze(root)
        assertEquals(listOf("Unproved native pack metadata (metadata package receiver binding): $file"), plan.errors)
        assertTrue(plan.changes.isEmpty() && plan.fallbacks.isEmpty())
        assertEquals(original, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(plan, Forge1192PackMetadata.apply(root))
        assertEquals(original, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun aLocalNetPatternWouldCaptureTheGeneratedVersionCall() {
        cannotQualifyFormatReads(argumentWithOwner(), "net")
    }

    @Test fun aLocalComPatternWouldCaptureTheGeneratedFormatConstants() {
        cannotQualifyFormatReads(directArgument("false"), "com")
    }

    @Test fun anInferredWriterCannotQualifyThroughALocalNetPattern() {
        cannotQualifyFormatReads(inferPackWriter(directArgument("event.includeClient()")), "net")
    }

    @Test fun anInferredWriterCannotQualifyThroughALocalComPattern() {
        cannotQualifyFormatReads(inferPackWriter(inferredMetadata(argumentMetadata())), "com")
    }

    @Test fun aGuardDoesNotHideTheGeneratedVersionReceiver() {
        cannotQualifyFormatReads(guarded(), "net")
    }

    @Test fun aGuardedBlockDoesNotHideTheGeneratedFormatReceiver() {
        cannotQualifyFormatReads(guardAll(guarded()), "com")
    }

    @Test fun javaAsAValueDoesNotChangeGeneratedTypeNames() {
        writerSignature(guardedFormatLookup(argumentWithOwner(), "java"), "")
    }

    @Test fun aSiblingMethodHasIndependentPackageRoots() {
        writerSignature(argumentWithOwner("static boolean has(Object obj) { return obj instanceof String net; }"), "")
    }

    @Test fun aPatternInAnotherClassIsNotAnEnclosingReceiver() {
        val member = "static class Info { static boolean has(Object obj) { return obj instanceof String com; } }"
        writerSignature(argumentWithOwner(member), "")
    }

    @Test fun anUnrelatedIdentifierStillAllowsTheAnonymousWriter() {
        writerSignature(guardedFormatLookup(argumentWithOwner(), "network"), "")
    }

    @Test fun aConditionalVarMetadataWriterCannotDiscardAnInstanceMapCall() {
        val source = inferPackWriter(inferMetadataFactory(nativeMetadataFactory(inferredMetadata(guarded()))))
        preserveFormatReceiver(guardedFormatLookup(source))
    }

    @Test fun aMixedMetadataBlockPreservesTheOriginalFormatReceiver() {
        preserveFormatReceiver(guardedFormatLookup(inferPackWriter(mixedServer(true))))
    }

    @Test fun aConditionalVarWriterCannotCaptureTheVersionNamespace() {
        val source = inferPackWriter(inferMetadataFactory(nativeMetadataFactory(inferredMetadata(guarded()))))
        cannotQualifyFormatReads(source, "net")
    }

    @Test fun aMixedVarWriterCannotCaptureThePackNamespace() {
        cannotQualifyFormatReads(inferPackWriter(mixedServer(true)), "com")
    }

    private fun patternDescription(
        source: String, name: String = "Component", write: Boolean = true
    ): String {
        java("Captions", """
            package sample;
            public final class Captions {
                int reads;
                net.minecraft.network.chat.Component literal(String key) {
                    reads++;
                    return net.minecraft.network.chat.Component.literal(key);
                }
                net.minecraft.network.chat.Component translatable(String key) {
                    reads++;
                    return net.minecraft.network.chat.Component.translatable(key);
                }
            }
        """)
        val header = "static void gather(GatherDataEvent event) {"
        assertTrue(header in source)
        val condition = "if (!(choice instanceof Captions $name)) return;"
        val replacement = if (write) "\n        $name = new Captions();" else ""
        return source.replace(header, "static Object choice = new Captions();\n    $header\n        $condition$replacement")
    }

    private fun keepLocalDescription(text: String) {
        val file = java("Register", text)
        val original = Forge1192DatagenSourcePass.readSources(root)
        val plan = Forge1192PackMetadata.analyze(root)
        assertEquals(listOf("Unproved native pack metadata (mutable metadata description receiver): $file"), plan.errors)
        assertTrue(plan.changes.isEmpty() && plan.fallbacks.isEmpty())
        assertEquals(original, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(plan, Forge1192PackMetadata.apply(root))
        assertEquals(original, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun aDirectWriterCannotCaptureAnAssignedPatternReceiver() {
        keepLocalDescription(patternDescription(argumentWithOwner()))
    }

    @Test fun translatedMetadataCannotCaptureAnAssignedPatternReceiver() {
        keepLocalDescription(patternDescription(guarded().replace("Component.literal", "Component.translatable")))
    }

    @Test fun aGuardedVarWriterCannotCaptureAReassignedDescription() {
        keepLocalDescription(patternDescription(inferPackWriter(guarded())))
    }

    @Test fun aMixedMetadataBlockCannotCaptureAReassignedDescription() {
        keepLocalDescription(patternDescription(inferPackWriter(mixedServer(true))))
    }

    @Test fun aParenthesizedWriteAlsoPreventsDescriptionCapture() {
        val source = patternDescription(mixedServer(false))
        val enclosed = source.replace("Component = new Captions();", "(Component) = new Captions();")
        assertTrue(enclosed != source)
        keepLocalDescription(enclosed)
    }

    @Test fun anEffectivelyFinalDescriptionCanStillBeCaptured() {
        verifyInferredMetadata(patternDescription(inferPackWriter(mixedServer(true)), write = false))
    }

    @Test fun aDifferentReassignedPatternDoesNotChangeTheDescription() {
        writerSignature(patternDescription(argumentWithOwner(), "decor"), "")
    }

    @Test fun aPatternAssignmentInAnotherMethodDoesNotReachTheDescription() {
        val method = "static void hint(Object o) { if (o instanceof String Component) Component = null; }"
        writerSignature(argumentWithOwner(method), "")
    }

    @Test fun aPatternWriteConfinedToAnotherBlockDoesNotReachTheDescription() {
        val statement = "{ if (new Object() instanceof String Component) Component = null; }"
        val source = argumentWithOwner()
        val header = "static void gather(GatherDataEvent event) {"
        assertTrue(header in source)
        writerSignature(source.replace(header, "$header\n        $statement"), "")
    }

    @Test fun aPositivePatternArmDoesNotCaptureTheFollowingDescription() {
        val arm = "if (new Object() instanceof String Component) Component = null;"
        val source = argumentWithOwner()
        val header = "static void gather(GatherDataEvent event) {"
        assertTrue(header in source)
        writerSignature(source.replace(header, "$header\n        $arm"), "")
    }

    private fun bracketRegistration(input: String): String {
        val gate = "if (event.includeServer())"
        val line = input.lines().single { it.trimStart().startsWith("$gate ") }
        val call = line.substringAfter("$gate ")
        assertTrue(call.endsWith(".addProvider(true, meta);"))
        val indent = line.takeWhile(Char::isWhitespace)
        return input.replace(line, "$indent$gate {\n$indent    $call\n$indent}")
    }

    private fun verifyBracketed(source: String) {
        // Compute the desired tree from the existing no-braces route alone.
        val file = java("Register", source)
        assertEquals(1, Forge1192PackMetadata.apply(root).changeCount)
        val expected = bracketRegistration(file.readText())
        val input = bracketRegistration(source)
        file.writeText(input)
        val passes = listOf(Forge1192PackMetadata, Forge1192DataProviders)
        val plan = Pipeline(passes, dryRun = true).run(root)
        assertEquals(listOf(1, 0), plan.passResults.map { it.changeCount })
        assertEquals(0, plan.totalErrors, plan.toString())
        assertEquals(input, file.readText())
        assertEquals(plan.passResults, Pipeline(passes).run(root).passResults)
        assertEquals(expected, file.readText())
        val writer = expected.indexOf("new net.minecraft.data.DataProvider()")
        val gate = expected.indexOf("if (event.includeServer()) {")
        assertTrue(writer >= 0 && writer < gate && gate < expected.indexOf(".addProvider(true, meta);"))
        assertEquals(input.substringAfter("if (event.includeServer()) {").substringBefore("\n    }"),
            expected.substringAfter("if (event.includeServer()) {").substringBefore("\n    }"))
        val idle = Pipeline(passes, dryRun = true).run(root)
        assertEquals(0, idle.totalErrors)
        assertEquals(0, idle.totalChanges)
    }

    @Test fun aBracedRegistrationDoesNotMoveTheTypedWriterBehindTheGate() {
        verifyBracketed(guarded())
    }

    @Test fun aBracedRegistrationKeepsTheInferredDescriptionAndCall() {
        verifyBracketed(inferPackWriter(guarded()).replace("Component.literal", "Component.translatable"))
    }

    @Test fun aBracedRegistrationKeepsTheMixedGeneratorAndOutputBinding() {
        verifyBracketed(inferPackWriter(mixedServer(false)))
    }

    @Test fun aBracedRegistrationAcceptsThreeLocallyInferredInputs() {
        verifyBracketed(inferredMetadata(inferPackWriter(mixedServer(false))))
    }

    @Test fun aBracedRegistrationDoesNotCaptureAnAssignedDescription() {
        keepLocalDescription(bracketRegistration(patternDescription(guarded())))
    }

    @Test fun bracedRegistrationStillRequiresOneNativeCallAndNoElse() {
        val input = bracketRegistration(guarded())
        val call = "gen.addProvider(true, meta);"
        for (extra in listOf("touch();\n            $call", "$call\n            touch();", "$call\n            $call"))
            blocked(input.replace(call, extra))
        val end = "$call\n        }"
        assertTrue(end in input)
        blocked(input.replace(end, "$end else { return; }"))
    }

    @Test fun bracedRegistrationKeepsTheExactSelectorAndFlagProof() {
        val input = bracketRegistration(inferPackWriter(mixedServer(false)))
        blocked(input.replace("event.includeServer()", "event.includeClient()"))
        blocked(input.replace("event.includeServer()", "event.includeServer() && ready()"))
        blocked(input.replace("factory.addProvider", "other.addProvider"))
        blocked(input.replace("addProvider(true,", "addProvider(false,"))
        blocked(input.replace("addProvider(true,", "addProvider(event.includeClient(),"))
    }

    @Test fun bracedRegistrationDoesNotRewriteUnverifiedStatementBoundaries() {
        val input = bracketRegistration(inferPackWriter(guarded()))
        val call = "gen.addProvider(true, meta);"
        for (edit in listOf("\n            $call", "/* keep */ $call", "gen.addProvider(\n                true, meta);"))
            blocked(input.replace(call, edit))
        blocked(input.replace("meta.add(", "meta.<Object>add("))
        blocked(input.replace("var meta =", "int prior = ping(); var meta ="))
    }

    @Test fun aBracedRegistrationStillNeedsSingleUseAndAnUnshadowedGenerator() {
        val input = bracketRegistration(guarded())
        blocked(input.replace("PackMetadataGenerator meta =", "Object keep = output;\n        PackMetadataGenerator meta ="))
        blocked(input.replace("PackMetadataGenerator meta =", "gen = next;\n        PackMetadataGenerator meta ="))
        blocked(input.replace(Regex("\\bgen\\b"), "dataFormat"))
    }

    @Test fun aBracedRegistrationCannotRemoveAnObservableGetter() {
        java("MeasuredEvent", measuredLootEvent)
        clientSelectionHeld(bracketRegistration(inferPackWriter(mixedServer(false))), Forge1192PackMetadata)
    }

    private val metadataPredecessor =
        "static int reads;\n    private static <T> T[] audit() { reads++; return null; }"

    private fun heldDirectBoundary(input: String) {
        val file = java("Register", input)
        val preview = Forge1192PackMetadata.analyze(root)
        assertEquals(listOf("Unproved native pack metadata (direct metadata statement boundaries): $file"),
            preview.errors)
        assertTrue(preview.changes.isEmpty() && preview.fallbacks.isEmpty())
        assertEquals(input, file.readText())
        assertEquals(preview, Forge1192PackMetadata.apply(root))
        assertEquals(input, file.readText())
    }

    @Test fun thePreviousMetadataArrayStatementIsNotPartOfTheWriter() {
        val prefix = "PackMetadataGenerator previous[] = audit(); "
        val text = argumentWithOwner(metadataPredecessor).replace("PackMetadataGenerator meta =",
            prefix + "PackMetadataGenerator meta =")
        assertTrue(prefix in text)
        heldDirectBoundary(text)
    }

    @Test fun aTypedMetadataCallCannotEraseFollowingClassMembers() {
        val tail = " } static final String TITLE = \"Harbor\"; static String label() { return TITLE;"
        val input = directArgument("true").replace("gen.addProvider(true, meta);", "gen.addProvider(true, meta);$tail")
        assertTrue(tail in input)
        heldDirectBoundary(input)
    }

    @Test fun aMetadataSelectorCannotEraseAFollowingInitializer() {
        val call = "gen.addProvider(event.includeServer(), meta);"
        val input = argumentWithOwner(metadataPredecessor)
            .replace(call, "$call } static Object[] cached = audit(); static void reset() { reads = 0;")
        assertTrue("cached = audit();" in input)
        heldDirectBoundary(input)
    }

    @Test fun commentsFollowingADirectRegistrationRemainOwnedByTheSource() {
        val call = "gen.addProvider(false, meta);"
        val input = directArgument("false").replace(call, "$call // keep this context;")
        assertTrue("keep this context;" in input)
        heldDirectBoundary(input)
    }

    @Test fun aSeparatePrecedingArrayReadIsPreserved() {
        val previous = "Object previous[] = audit();"
        val input = argumentWithOwner(metadataPredecessor)
            .replace("PackMetadataGenerator meta =", "$previous\n        PackMetadataGenerator meta =")
        writerSignature(input, "")
        val output = root.resolve("src/main/java/sample/Register.java").readText()
        assertTrue(output.indexOf(previous) in 0 until output.indexOf("new net.minecraft.data.DataProvider()"))
    }

    @Test fun aFollowingMemberOnItsOwnLineIsPreserved() {
        val call = "gen.addProvider(event.includeServer(), meta);"
        val tail = "\n    }\n    static final String TITLE = \"Harbor\";\n    static String label() { return TITLE;"
        writerSignature(argumentWithOwner().replace(call, "$call$tail"), "")
        assertTrue("$call$tail" in root.resolve("src/main/java/sample/Register.java").readText())
    }

    @Test fun typedMetadataStillAcceptsAMultilineSection() {
        val input = argumentWithOwner()
            .replace("meta.add(PackMetadataSection.TYPE, ", "meta.add(PackMetadataSection.TYPE,\n            ")
        assertTrue("PackMetadataSection.TYPE,\n" in input)
        writerSignature(input, "")
    }

    @Test fun indentationAndTrailingSpacesDoNotOwnASecondStatement() {
        val input = argumentWithOwner()
            .replace("        PackMetadataGenerator meta", "\tPackMetadataGenerator meta")
            .replace("gen.addProvider(event.includeServer(), meta);", "gen.addProvider(event.includeServer(), meta);  ")
        assertTrue("\tPackMetadataGenerator meta" in input)
        writerSignature(input, "")
    }

    private fun inferVersionMap(text: String, qualifier: String = ""): String {
        val changed = text.replace("Map<PackType, Integer> formats =", "${qualifier}var formats =")
        assertTrue(changed != text && "var formats = Map.of(" in changed)
        return changed
    }

    private fun compareVersionMaps(typed: String, qualifier: String = "") {
        fun migrate(input: String): String {
            val file = java("Register", input)
            val passes = listOf(Forge1192PackMetadata, Forge1192DataProviders)
            val preview = Pipeline(passes, dryRun = true).run(root)
            assertEquals(0, preview.totalErrors, preview.toString())
            assertEquals(listOf(1, 0), preview.passResults.map { it.changeCount })
            assertEquals(input, file.readText())
            assertEquals(preview.passResults, Pipeline(passes).run(root).passResults)
            val result = file.readText()
            val server = result.indexOf("getPackVersion(com.mojang.bridge.game.PackType.DATA)")
            val description = result.indexOf("packDescription = Component.")
            val client = result.indexOf("getPackVersion(com.mojang.bridge.game.PackType.RESOURCE)")
            assertTrue(server >= 0 && server < description && description < client)
            assertTrue("formats =" !in result && "PackMetadataGenerator" !in result)
            val idle = Pipeline(passes, dryRun = true).run(root)
            assertEquals(0, idle.totalChanges)
            assertEquals(0, idle.totalErrors)
            return result
        }
        assertEquals(migrate(typed), migrate(inferVersionMap(typed, qualifier)))
    }

    @Test fun theVersionMapMayBeInferredWithoutMovingTheSelector() {
        compareVersionMaps(argumentMetadata())
    }

    @Test fun aFinalInferredVersionMapStillConstructsBeforeAFalseFlag() {
        compareVersionMaps(directArgument("false"), "final ")
    }

    @Test fun aBracedServerGateRetainsAnEarlierInferredVersionRead() {
        compareVersionMaps(bracketRegistration(guarded()))
    }

    @Test fun anInferredVersionMapInsideAnEntireGuardStaysInsideIt() {
        compareVersionMaps(guardAll(guarded()).replace("Component.literal", "Component.translatable"))
    }

    @Test fun theLocalVersionMapCanFollowThreeOtherInferredDeclarations() {
        compareVersionMaps(bracketRegistration(inferredMetadata(inferPackWriter(mixedServer(false)))))
    }

    @Test fun anInferredVersionMapCannotDiscardAProjectFactoryRead() {
        blocked(inferVersionMap(guardedFormatLookup(argumentMetadata())))
    }

    @Test fun theInferredMapCannotChooseItsKeyOrVersionDynamically() {
        val input = inferVersionMap(argumentMetadata())
        blocked(input.replace("Map.of(PackType.SERVER_DATA,", "Map.of(event.includeClient() ? PackType.CLIENT_RESOURCES : PackType.SERVER_DATA,"))
        blocked(input.replace("getPackVersion(PackType.SERVER_DATA)", "getPackVersion(PackType.CLIENT_RESOURCES)"))
    }

    @Test fun anInferredVersionMapDoesNotRelaxTheWriterBoundaries() {
        val call = "gen.addProvider(event.includeServer(), meta);"
        val input = inferVersionMap(argumentMetadata()).replace(call,
            "$call } static final String TITLE = \"Stratus\"; static String label() { return TITLE;")
        assertTrue("return TITLE;" in input)
        heldDirectBoundary(input)
    }

    @Test fun anInferredMapCannotHideAnAdditionalOutputRead() {
        val input = inferVersionMap(argumentMetadata())
        blocked(input.replace("PackMetadataGenerator meta =", "Object retained = output;\n        PackMetadataGenerator meta ="))
    }

    @Test fun inferredVersionsStillRequireTheSingleNativeFactoryAndOrdinaryBindings() {
        val input = inferVersionMap(argumentMetadata())
        blocked(input.replace("Map.of(", "java.util.Map.of("))
        blocked(input.replace("var formats =", "@Deprecated var formats ="))
        blocked(input.replace("import java.util.Map;", "import java.util.*;"))
    }

    private fun inlineVersionMap(input: String): String {
        val declaration = input.lines().single { "Map<PackType, Integer> formats =" in it }
        val factory = declaration.substringAfter("formats = ").removeSuffix(";")
        val changed = input.replace("$declaration\n", "").replace(", formats));", ", $factory));")
        assertTrue("formats" !in changed && "PackType.CLIENT_RESOURCES), Map.of(" in changed)
        return changed
    }

    private fun checkInlineVersionMap(input: String) {
        fun migrate(text: String): String {
            val file = java("Register", text)
            val passes = listOf(Forge1192PackMetadata, Forge1192DataProviders)
            val preview = Pipeline(passes, dryRun = true).run(root)
            assertEquals(0, preview.totalErrors, preview.toString())
            assertEquals(listOf(1, 0), preview.passResults.map { it.changeCount })
            assertEquals(text, file.readText())
            assertEquals(preview.passResults, Pipeline(passes).run(root).passResults)
            val result = file.readText()
            val idle = Pipeline(passes, dryRun = true).run(root)
            assertEquals(0, idle.totalChanges)
            assertEquals(0, idle.totalErrors)
            return result
        }
        val reference = migrate(input).lines().toMutableList()
        val index = reference.indexOfFirst { "private final int dataFormat =" in it }
        assertTrue(index >= 0 && "PackType.DATA)" in reference[index])
        assertTrue("packDescription = Component." in reference[index + 1])
        assertTrue("PackType.RESOURCE)" in reference[index + 2])
        val server = reference.removeAt(index)
        reference.add(index + 2, server)
        // Preserve every other byte including the original registration gate.
        assertEquals(reference.joinToString("\n"), migrate(inlineVersionMap(input)))
    }

    @Test fun anInlineMapReadsTheServerVersionAfterTheClientVersion() {
        checkInlineVersionMap(argumentMetadata())
    }

    @Test fun anInlineMapStillReadsBothVersionsBeforeAFalseRegistration() {
        checkInlineVersionMap(directArgument("false"))
    }

    @Test fun aBracedRegistrationDoesNotGuardAnEarlierInlineMap() {
        checkInlineVersionMap(bracketRegistration(guarded()))
    }

    @Test fun aGuardedConstructorReadsItsInlineVersionInsideTheGate() {
        checkInlineVersionMap(guardAll(guarded()).replace("Component.literal", "Component.translatable"))
    }

    @Test fun allThreeLocalOwnersCanBeInferredWithAnInlineMap() {
        checkInlineVersionMap(bracketRegistration(inferredMetadata(inferPackWriter(mixedServer(false)))))
    }

    @Test fun anInlineMapCannotConsumeAPatternBoundFactory() {
        preserveFormatReceiver(inlineVersionMap(guardedFormatLookup(argumentMetadata())))
    }

    @Test fun inlineFormatsMustUseExactlyTheServerKeyAndVersion() {
        val input = inlineVersionMap(argumentMetadata())
        blocked(input.replace("Map.of(PackType.SERVER_DATA,", "Map.of(event.includeClient() ? PackType.CLIENT_RESOURCES : PackType.SERVER_DATA,"))
        blocked(input.replace("getPackVersion(PackType.SERVER_DATA)", "getPackVersion(PackType.CLIENT_RESOURCES)"))
    }

    @Test fun inlineFormatsRequireOneUnqualifiedMapFactory() {
        val input = inlineVersionMap(guarded())
        blocked(input.replace("Map.of(", "java.util.Map.of("))
        blocked(input.replace("Map.of(", "Map.<PackType, Integer>of("))
        blocked(input.replace("import java.util.Map;", "import java.util.*;"))
    }

    @Test fun anInlineWriterCannotSwallowAFollowingMember() {
        val call = "gen.addProvider(event.includeServer(), meta);"
        val input = inlineVersionMap(argumentMetadata()).replace(call,
            "$call } static final String TITLE = \"Bridge\"; static String label() { return TITLE;")
        assertTrue("return TITLE;" in input)
        heldDirectBoundary(input)
    }

    @Test fun anInlineSectionStillRequiresAnExclusiveOutput() {
        val input = inlineVersionMap(argumentMetadata())
        blocked(input.replace("PackMetadataGenerator meta =", "Object retained = output;\n        PackMetadataGenerator meta ="))
    }

    private fun withQualifiedObservation(text: String, observation: String): String {
        val getter = "PackOutput output = gen.getPackOutput();"
        assertTrue(getter in text)
        return text.replace(getter, "$observation\n        $getter")
    }

    private fun heldQualifiedObservation(observation: String, reference: Boolean, importedObjects: Boolean = false) {
        val original = if (importedObjects) argumentMetadata().replace("import java.util.Map;",
            "import java.util.Map;\nimport java.util.Objects;") else argumentMetadata()
        val kind = if (reference) "method reference" else "invocation"
        for (text in listOf(original, inlineVersionMap(original))) {
            val input = withQualifiedObservation(text, observation)
            val file = java("Register", input)
            val dry = Forge1192PackMetadata.analyze(root)
            assertEquals(listOf("Unproved native pack metadata (unmigrated getPackOutput $kind): $file"), dry.errors)
            assertTrue(dry.changes.isEmpty() && dry.refusals.isEmpty() && dry.fallbacks.isEmpty())
            assertEquals(input, file.readText())
            assertEquals(dry, Forge1192PackMetadata.apply(root))
            assertEquals(input, file.readText())
        }
    }

    private val qualifiedGenerator = "Object selected = gen; final var mirror = (net.minecraft.data.DataGenerator) selected;"
    private val qualifiedEvent = "Object selected = event; final var checked = (net.minecraftforge.data.event.GatherDataEvent) selected;"

    @Test fun aQualifiedGeneratorCastSelectsTheSourceOnlyCallInBothMetadataOrders() {
        heldQualifiedObservation("$qualifiedGenerator $aliasRead", false)
    }

    @Test fun aQualifiedGeneratorCastSelectsTheSourceOnlyReferenceInBothMetadataOrders() {
        heldQualifiedObservation("$qualifiedGenerator $aliasRef", true)
    }

    @Test fun anEnclosedQualifiedCastSelectsTheApiThroughAPlainCopy() {
        val prefix = "Object selected = gen; var original = ((net.minecraft.data.DataGenerator) selected);"
        heldQualifiedObservation("$prefix final var mirror = original; $aliasRead", false)
    }

    @Test fun aQualifiedDeclaredGeneratorIsNotLimitedToAnIdentityInitializer() {
        val prefix = "final net.minecraft.data.DataGenerator mirror = java.util.Objects.requireNonNull(gen);"
        heldQualifiedObservation("$prefix $aliasRead", false)
        heldQualifiedObservation("$prefix $aliasRef", true)
    }

    @Test fun aQualifiedEventCastOwnsTheReacquiredGeneratorCall() {
        heldQualifiedObservation("$qualifiedEvent $checkedRead", false)
    }

    @Test fun aQualifiedEventLocalOwnsTheReacquiredGeneratorReference() {
        val prefix = "net.minecraftforge.data.event.GatherDataEvent checked = java.util.Objects.requireNonNull(event);"
        heldQualifiedObservation("$prefix $checkedReference", true)
    }

    @Test fun aQualifiedCastIsStillBoundInsideALambda() {
        val prefix = castLocal.replace("(DataGenerator)", "(net.minecraft.data.DataGenerator)")
        checkTypedGetter(withReference(typedGroup, "$prefix Runnable later = () -> { $aliasRead };"), true)
    }

    @Test fun aQualifiedCastReferenceIsNotLimitedToPackMetadata() {
        chimes()
        val prefix = castLocal.replace("(DataGenerator)", "(net.minecraft.data.DataGenerator)")
        getterHeld(withReference(soundLauncher, "$prefix $aliasRef"), Forge1192SoundDefinitionsDatagen)
    }

    @Test fun aQualifiedProjectGeneratorCanRetainItsOwnGetterAndReference() {
        java("shadow/DataGenerator", """
            package sample.shadow;
            public final class DataGenerator {
                private int reads;
                public Object getPackOutput() { return ++reads; }
            }
        """)
        val peer = "Object selected = new sample.shadow.DataGenerator(); final var mirror = (sample.shadow.DataGenerator) selected;"
        checkInlineVersionMap(withQualifiedObservation(argumentMetadata(), "$peer $aliasRead $aliasRef"))
    }

    @Test fun aQualifiedGeneratorMayStillExposeAnUnrelatedMember() {
        val reads = "$aliasRead $aliasRef".replace("getPackOutput", "toString")
        checkInlineVersionMap(withQualifiedObservation(argumentMetadata(), "$qualifiedGenerator $reads"))
    }

    @Test fun anAnonymousFieldIsNotAnOuterQualifiedCastLocal() {
        val source = typedGroup.replace("static Object getPackOutput()", "Object getPackOutput()")
        val prefix = castLocal.replace("(DataGenerator)", "(net.minecraft.data.DataGenerator)")
        checkTypedGetter(withReference(source, "$prefix Object nested = new Object() { " +
            "Register mirror = new Register(); $aliasRead $aliasRef };"), false)
    }

    @Test fun aQualifiedProjectEventDoesNotIdentifyTheNativeGenerator() {
        val prefix = "Object selected = new Register(); final var checked = (sample.Register) selected;"
        checkTypedGetter(withReference(peerGeneratorGroup, "$prefix $checkedRead $checkedReference"), false)
    }

    private val checkedCopy = "final var mirror = java.util.Objects.requireNonNull(gen);"
    private val importedCopy = checkedCopy.replace("java.util.Objects", "Objects")

    @Test fun anInferredNullCheckedGeneratorRetainsTheNativeCall() {
        heldQualifiedObservation("$checkedCopy $aliasRead", false)
    }

    @Test fun anInferredNullCheckedGeneratorRetainsTheNativeReference() {
        heldQualifiedObservation("$checkedCopy $aliasRef", true)
    }

    @Test fun aJdkSingleTypeImportIdentifiesTheCheckedGeneratorInvocation() {
        heldQualifiedObservation("$importedCopy $aliasRead", false, importedObjects = true)
    }

    @Test fun aJdkSingleTypeImportIdentifiesTheCheckedGeneratorReference() {
        heldQualifiedObservation("$importedCopy $aliasRef", true, importedObjects = true)
    }

    @Test fun aCheckedLocalCanCopyAnEarlierGeneratorInASmallerScope() {
        val prefix = "final var copy = gen; Runnable inspect = () -> {"
        heldQualifiedObservation("$prefix final var mirror = (java.util.Objects.requireNonNull((copy))); $aliasRead };", false)
    }

    @Test fun aCheckedEventCanStillReacquireTheNativeGenerator() {
        val prefix = "var checked = java.util.Objects.requireNonNull(event);"
        heldQualifiedObservation("$prefix $checkedRead", false)
        heldQualifiedObservation("$prefix $checkedReference", true)
    }

    @Test fun checkingALauncherLocalDoesNotHideAReadFromOtherProviders() {
        val prefix = checkedCopy.replace("(gen)", "(producer)")
        checkTypedGetter(withReference(typedGroup, "$prefix $aliasRead"), true)
    }

    @Test fun aSoundLauncherCanStillSeeTheReferenceOnACheckedLocal() {
        chimes()
        val prefix = checkedCopy.replace("(gen)", "(producer)")
        getterHeld(withReference(soundLauncher, "$prefix $aliasRef"), Forge1192SoundDefinitionsDatagen)
    }

    private fun withProjectCheck(text: String): String {
        val member = "static DataGenerator next;"
        assertTrue(member in text)
        return text.replace(member, "$member\n    static final class Checker { " +
            "int calls; Checker requireNonNull(Object input) { ++calls; return this; } " +
            "Object getPackOutput() { return calls; } }")
    }

    @Test fun aFieldCanHideTheImportedJdkClassAndReturnItsOwnObject() {
        val source = withProjectCheck(argumentMetadata()).replace("import java.util.Map;",
            "import java.util.Map;\nimport java.util.Objects;").replace("static DataGenerator next;",
            "static DataGenerator next;\n    static final Checker Objects = new Checker();")
        checkInlineVersionMap(withQualifiedObservation(source, "$importedCopy $aliasRead $aliasRef"))
    }

    @Test fun aLocalCanHideAnImportedObjectsType() {
        val source = withProjectCheck(argumentMetadata()).replace("import java.util.Map;",
            "import java.util.Map;\nimport java.util.Objects;")
        val prefix = "final Checker Objects = new Checker();"
        checkInlineVersionMap(withQualifiedObservation(source, "$prefix $importedCopy $aliasRead $aliasRef"))
    }

    @Test fun aFlowVariableCanSelectAProjectCheckEvenWithTheJdkImport() {
        val source = withProjectCheck(argumentMetadata()).replace("import java.util.Map;",
            "import java.util.Map;\nimport java.util.Objects;")
        val branch = "if ((Object) new Checker() instanceof Checker Objects) { $importedCopy $aliasRead $aliasRef }"
        checkInlineVersionMap(withQualifiedObservation(source, branch))
    }

    @Test fun anExplicitProjectCheckCanReturnItsOwnGeneratorOnTheSameArgument() {
        java("shadow/Objects", """
            package sample.shadow;
            public final class Objects {
                private int reads;
                public static Objects requireNonNull(Object input) { return new Objects(); }
                public Object getPackOutput() { return ++reads; }
            }
        """)
        val source = argumentMetadata().replace("import java.util.Map;", "import java.util.Map;\nimport sample.shadow.Objects;")
        checkInlineVersionMap(withQualifiedObservation(source, "$importedCopy $aliasRead $aliasRef"))
        val project = checkedCopy.replace("java.util.Objects", "sample.shadow.Objects")
        checkInlineVersionMap(withQualifiedObservation(argumentMetadata(), "$project $aliasRead $aliasRef"))
    }

    @Test fun theJdkCheckAlsoPreservesAnUnrelatedProjectType() {
        val source = withProjectCheck(argumentMetadata())
        val copy = "Checker previous = new Checker(); " + checkedCopy.replace("(gen)", "(previous)")
        checkInlineVersionMap(withQualifiedObservation(source, "$copy $aliasRead $aliasRef"))
    }

    @Test fun theJdkCheckDoesNotTurnAnotherMemberIntoAnOutputRead() {
        val other = "$aliasRead $aliasRef".replace("getPackOutput", "toString")
        checkInlineVersionMap(withQualifiedObservation(argumentMetadata(), "$checkedCopy $other"))
    }

    @Test fun aSamePackageJavaRootIsNotAJdkInvocationDiagnostic() {
        java("java", """
            package sample;
            class java {
                static class util {
                    static class Objects {
                        static Objects requireNonNull(Object input) { return new Objects(); }
                        Object getPackOutput() { return this; }
                    }
                }
            }
        """)
        val text = withQualifiedObservation(argumentMetadata(), "$checkedCopy $aliasRead")
        val file = java("Register", text)
        // The generated writer itself would need an unshadowed java root.
        val dry = Forge1192PackMetadata.analyze(root)
        assertEquals(listOf("Unproved native pack metadata (metadata writer type binding): $file"), dry.errors)
        assertTrue(dry.changes.isEmpty())
        assertEquals(dry, Forge1192PackMetadata.apply(root))
        assertEquals(text, file.readText())
    }

    private fun checkedInvocation(receiver: String) = aliasRead.replace("mirror.getPackOutput", "$receiver.getPackOutput")
    private fun checkedBoundReference(receiver: String) = aliasRef.replace("mirror::", "$receiver::")

    @Test fun aJdkCheckMayBeTheImmediateInvocationReceiver() {
        heldQualifiedObservation(checkedInvocation("Objects.requireNonNull(gen)"), false, importedObjects = true)
    }

    @Test fun aJdkCheckMayBeTheImmediateBoundReferenceReceiver() {
        heldQualifiedObservation(checkedBoundReference("java.util.Objects.requireNonNull(gen)"), true)
    }

    @Test fun aCheckedAliasDoesNotLoseItsEagerMessageWhenTheReadIsHeld() {
        val init = checkedCopy.replace("(gen)", "(gen, event.toString())")
        heldQualifiedObservation("$init $aliasRead", false)
    }

    @Test fun aCheckedAliasDoesNotLoseItsSupplierWhenTheReferenceIsHeld() {
        val init = importedCopy.replace("(gen)", "(gen, () -> event.toString())")
        heldQualifiedObservation("$init $aliasRef", true, importedObjects = true)
    }

    @Test fun nestedChecksRetainTheReceiverApiAndOriginalCheckOrder() {
        val receiver = "java.util.Objects.requireNonNull((java.util.Objects.requireNonNull(gen)), event::toString)"
        heldQualifiedObservation(checkedInvocation(receiver), false)
        heldQualifiedObservation(checkedBoundReference(receiver), true)
    }

    @Test fun aCheckedImmediateEventCanStillReacquireTheGenerator() {
        val receiver = "java.util.Objects.requireNonNull(event, gen::toString).getGenerator()"
        heldQualifiedObservation(checkedInvocation(receiver), false)
        heldQualifiedObservation(checkedBoundReference(receiver), true)
    }

    @Test fun aCheckedGeneratorGetterMayBeAnInitializerOrAnImmediateReceiver() {
        val receiver = "java.util.Objects.requireNonNull(event.getGenerator())"
        heldQualifiedObservation("var mirror = $receiver; $aliasRead", false)
        heldQualifiedObservation(checkedBoundReference(receiver), true)
    }

    @Test fun aCheckedQualifiedCastKeepsTheSourceOnlyApi() {
        val init = "Object selected = gen;"
        val receiver = "java.util.Objects.requireNonNull((net.minecraft.data.DataGenerator) selected)"
        heldQualifiedObservation("$init " + checkedInvocation(receiver), false)
    }

    @Test fun aCheckedInvocationCanStopAllWritersInTheSameLauncher() {
        val read = checkedInvocation("java.util.Objects.requireNonNull(producer, request.toString())")
        checkTypedGetter(withReference(typedGroup, "Runnable inspect = () -> { $read };"), true)
    }

    @Test fun theSoundProviderDoesNotIgnoreACheckedMethodReference() {
        chimes()
        val reference = checkedBoundReference("java.util.Objects.requireNonNull(producer, request::toString)")
        getterHeld(withReference(soundLauncher, reference), Forge1192SoundDefinitionsDatagen)
    }

    @Test fun aGeneratorSpellingInAnArgumentRemainsAValueAndNotAnUnboundType() {
        val source = withProjectCheck(argumentMetadata())
        val prefix = "Checker DataGenerator = new Checker();"
        val receiver = "java.util.Objects.requireNonNull(DataGenerator)"
        val observations = "$prefix " + checkedInvocation(receiver) + " " + checkedBoundReference(receiver)
        val input = withQualifiedObservation(source, observations)
        val file = java("Register", input)
        val dry = Forge1192PackMetadata.analyze(root)
        assertEquals(1, dry.changeCount)
        assertTrue(dry.errors.isEmpty())
        assertEquals(input, file.readText())
        assertEquals(dry, Forge1192PackMetadata.apply(root))
        assertTrue(observations in file.readText())
        // The inline map has an independent closed-owner restriction.
        val inline = inlineVersionMap(input)
        file.writeText(inline)
        val withheld = Forge1192PackMetadata.analyze(root)
        assertEquals(listOf("Unproved native pack metadata (direct inferred metadata owners): $file"), withheld.errors)
        assertTrue(withheld.changes.isEmpty())
        assertEquals(withheld, Forge1192PackMetadata.apply(root))
        assertEquals(inline, file.readText())
    }

    @Test fun aProjectMethodCanOwnBothMessageOverloadsAndObserveTheCaller() {
        java("shadow/Objects", """
            package sample.shadow;
            public final class Objects {
                private static int notices;
                public static Objects requireNonNull(Object obj, String text) { ++notices; return new Objects(); }
                public static Objects requireNonNull(Object obj, java.util.function.Supplier<String> text) {
                    notices += text.get().length();
                    return new Objects();
                }
                public Object getPackOutput() { return notices; }
            }
        """)
        val source = argumentMetadata().replace("import java.util.Map;", "import java.util.Map;\nimport sample.shadow.Objects;")
        val eager = checkedInvocation("Objects.requireNonNull(gen, event.toString())")
        val lazy = checkedBoundReference("Objects.requireNonNull(gen, event::toString)")
        checkInlineVersionMap(withQualifiedObservation(source, "$eager $lazy"))
    }

    @Test fun aCheckedProjectGetterBeforeTheGeneratorDeclarationIsNotTheLocal() {
        val source = withProjectCheck(argumentMetadata()).replace("static DataGenerator next;",
            "static DataGenerator next; static final Checker gen = new Checker();")
        val declaration = "DataGenerator gen = event.getGenerator();"
        val receiver = "java.util.Objects.requireNonNull(gen)"
        checkInlineVersionMap(source.replace(declaration,
            checkedInvocation(receiver) + " " + checkedBoundReference(receiver) + "\n        " + declaration))
    }

    @Test fun checkingAnotherMemberDoesNotConsumeTheOutput() {
        val receiver = "java.util.Objects.requireNonNull(gen, event::toString)"
        val observers = checkedInvocation(receiver) + " " + checkedBoundReference(receiver)
        checkInlineVersionMap(withQualifiedObservation(argumentMetadata(), observers.replace("getPackOutput", "toString")))
    }

    private fun withFinalWriter(source: String): String {
        val head = source.lines().single { "meta = new PackMetadataGenerator(output);" in it }.trimStart()
        return source.replace(head, "final $head")
    }

    private fun checkFinalWriter(source: String) {
        fun move(text: String): String {
            val file = java("Register", text)
            val passes = listOf(Forge1192PackMetadata, Forge1192DataProviders)
            val plan = Pipeline(passes, dryRun = true).run(root)
            assertEquals(0, plan.totalErrors, plan.toString())
            assertEquals(listOf(1, 0), plan.passResults.map { it.changeCount })
            assertEquals(text, file.readText())
            assertEquals(plan.passResults, Pipeline(passes).run(root).passResults)
            val result = file.readText()
            val idle = Pipeline(passes, dryRun = true).run(root)
            assertEquals(0, idle.totalErrors, idle.toString())
            assertEquals(0, idle.totalChanges)
            assertEquals(result, file.readText())
            return result
        }
        val regular = move(source)
        val head = "net.minecraft.data.DataProvider meta = new net.minecraft.data.DataProvider()"
        assertTrue(regular.indexOf(head) >= 0 && regular.indexOf(head) == regular.lastIndexOf(head))
        assertEquals(regular.replace(head, "final $head"), move(withFinalWriter(source)))
    }

    @Test fun aFinalInferredWriterStillCallsAddProviderWithFalse() {
        checkFinalWriter(inferPackWriter(directArgument("false")))
    }

    @Test fun aFinalTypedWriterKeepsBothArgumentSelectorsAfterConstruction() {
        for (selector in listOf("event.includeServer()", "event.includeClient()"))
            checkFinalWriter(directArgument(selector))
    }

    @Test fun aFinalInferredWriterKeepsItsInlineVersionReads() {
        checkFinalWriter(inlineVersionMap(inferPackWriter(directArgument("true"))))
    }

    @Test fun aFinalWriterCannotLeaveItsServerArm() {
        checkFinalWriter(inlineVersionMap(guardAll(guarded())))
        checkFinalWriter(inferPackWriter(guardAll(guarded())))
    }

    @Test fun aFinalVarWithInferredRootsKeepsAnOuterWriterAndBracedRegistration() {
        checkFinalWriter(inlineVersionMap(bracketRegistration(inferredMetadata(inferPackWriter(mixedServer(false))))))
    }

    @Test fun aFinalDeclarationMustNotContainOtherInitializersOrAnnotations() {
        val code = withFinalWriter(argumentMetadata())
        blocked(code.replace("final PackMetadataGenerator", "@Deprecated final PackMetadataGenerator"))
        blocked(code.replace("final PackMetadataGenerator", "final /* retain */ PackMetadataGenerator"))
        blocked(code.replace("new PackMetadataGenerator(output);",
            "new PackMetadataGenerator(output), retained[] = new PackMetadataGenerator[1];"))
    }

    @Test fun aFinalMetadataDeclarationCannotConsumeAnotherStatement() {
        val input = withFinalWriter(argumentMetadata())
        blocked(input.replace("final PackMetadataGenerator meta", "touch(); final PackMetadataGenerator meta"))
        blocked(input.replace("gen.addProvider(event.includeServer(), meta);",
            "gen.addProvider(event.includeServer(), meta); } static int reads; static int count() { return ++reads;"))
    }

    @Test fun aFinalWriterMustNotRetireAnotherReadOrReferenceOfItsOutput() {
        val source = withFinalWriter(argumentMetadata())
        for (use in listOf("Object saved = output;", "java.util.function.Supplier<String> saved = output::toString;"))
            blocked(source.replace("final PackMetadataGenerator meta", "$use\n        final PackMetadataGenerator meta"))
    }

    @Test fun aFinalWriterCannotAbsorbAProjectFactoryOrGetter() {
        preserveFormatReceiver(withFinalWriter(inlineVersionMap(guardedFormatLookup(argumentMetadata()))))
        val call = withQualifiedObservation(withFinalWriter(argumentMetadata()), "Object observed = java.util.Objects.requireNonNull(gen).getPackOutput();")
        blocked(call)
    }

    @Test fun aFinalWriterDoesNotProveOwnershipBySpelling() {
        val source = withFinalWriter(argumentMetadata())
        blocked(source.replace("class Register {", "class Register {\n    static class PackMetadataGenerator {}"))
        blocked(source.replace("import java.util.Map;", "import java.util.*;"))
        blocked(source.replace("new PackMetadataGenerator(output)", "new PackMetadataGenerator(output) {}"))
    }

    private val checkedWithType = "java.util.Objects.<net.minecraft.data.DataGenerator>requireNonNull(gen)"

    @Test fun anExplicitGeneratorTypeOnAnImportedCheckRetainsTheInvocation() {
        val call = checkedInvocation("Objects.<DataGenerator>requireNonNull(gen)")
        heldQualifiedObservation(call, false, importedObjects = true)
    }

    @Test fun anExplicitGeneratorTypeOnAQualifiedCheckRetainsTheReference() {
        heldQualifiedObservation(checkedBoundReference(checkedWithType), true)
    }

    @Test fun anExplicitGeneratorTypePersistsThroughCheckedLocalCopies() {
        val init = "Objects.<DataGenerator>requireNonNull(gen, () -> event.toString())"
        heldQualifiedObservation("final var prior = $init; var mirror = prior; $aliasRef", true, importedObjects = true)
    }

    @Test fun nestedChecksDoNotHideAnExplicitGeneratorType() {
        val receiver = "java.util.Objects.requireNonNull(($checkedWithType), event::toString)"
        heldQualifiedObservation(checkedBoundReference(receiver), true)
        heldQualifiedObservation(checkedInvocation(receiver), false)
    }

    @Test fun anExplicitGeneratorTypeDoesNotRequireAnIdentityArgument() {
        val receiver = "java.util.Objects.<DataGenerator>requireNonNull(event.getGenerator(), event.toString())"
        heldQualifiedObservation(checkedInvocation(receiver), false)
        heldQualifiedObservation("var mirror = $receiver; $aliasRef", true)
    }

    @Test fun anExplicitEventTypeSelectsTheReacquiredGeneratorApi() {
        val receiver = "java.util.Objects.<GatherDataEvent>requireNonNull(event)"
        heldQualifiedObservation(checkedBoundReference("$receiver.getGenerator()"), true)
        heldQualifiedObservation("var checked = $receiver; $checkedRead", false)
    }

    @Test fun aFinalWriterCannotRetireAnExplicitlyCheckedMethodReference() {
        for (source in listOf(argumentMetadata(), inferPackWriter(argumentMetadata()))) {
            val observation = checkedBoundReference(checkedWithType)
            val original = withQualifiedObservation(withFinalWriter(source), observation)
            val file = java("Register", original)
            val dry = Forge1192PackMetadata.analyze(root)
            assertEquals(listOf("Unproved native pack metadata (unmigrated getPackOutput method reference): $file"), dry.errors)
            assertTrue(dry.changes.isEmpty())
            assertEquals(original, file.readText())
            assertEquals(dry, Forge1192PackMetadata.apply(root))
            assertEquals(original, file.readText())
        }
    }

    @Test fun anExplicitWitnessCanHoldEveryProviderInTheLauncher() {
        val receiver = checkedWithType.replace("(gen)", "(producer)")
        checkTypedGetter(withReference(typedGroup, checkedInvocation(receiver)), true)
    }

    @Test fun theSoundLauncherSeesAnExplicitCheckedReference() {
        chimes()
        val receiver = checkedWithType.replace("(gen)", "(producer)")
        getterHeld(withReference(soundLauncher, checkedBoundReference(receiver)), Forge1192SoundDefinitionsDatagen)
    }

    @Test fun aGenericProjectCheckCanReturnADifferentTypeFromItsWitness() {
        java("shadow/Objects", """
            package sample.shadow;
            public final class Objects {
                private static int checks;
                public static <T> Objects requireNonNull(T input) { ++checks; return new Objects(); }
                public Object getPackOutput() { return checks; }
            }
        """)
        val source = argumentMetadata().replace("import java.util.Map;", "import java.util.Map;\nimport sample.shadow.Objects;")
        val receiver = "Objects.<DataGenerator>requireNonNull(gen)"
        val uses = checkedInvocation(receiver) + " " + checkedBoundReference(receiver)
        checkInlineVersionMap(withQualifiedObservation(source, uses))
        checkFinalWriter(withQualifiedObservation(source, checkedBoundReference(receiver)))
    }

    @Test fun aShadowingValueCanStillSelectAGenericProjectCheck() {
        val source = withProjectCheck(argumentMetadata()).replace("Checker requireNonNull(Object input)",
            "<T> Checker requireNonNull(T input)").replace("import java.util.Map;", "import java.util.Map;\nimport java.util.Objects;")
        val site = "Checker Objects = new Checker(); final var mirror = Objects.<DataGenerator>requireNonNull(gen);"
        checkInlineVersionMap(withQualifiedObservation(source, "$site $aliasRead $aliasRef"))
    }

    @Test fun anExplicitProjectWitnessDoesNotAdmitTheSdkGetter() {
        java("shadow/DataGenerator", """
            package sample.shadow;
            public final class DataGenerator {
                private int reads;
                public Object getPackOutput() { return ++reads; }
            }
        """)
        val receiver = "java.util.Objects.<sample.shadow.DataGenerator>requireNonNull(new sample.shadow.DataGenerator())"
        checkInlineVersionMap(withQualifiedObservation(argumentMetadata(), "var mirror = $receiver; $aliasRead $aliasRef"))
    }

    @Test fun aGenericCheckDoesNotPreventAnUnrelatedMemberRead() {
        val reads = checkedInvocation(checkedWithType) + " " + checkedBoundReference(checkedWithType)
        checkInlineVersionMap(withQualifiedObservation(argumentMetadata(), reads.replace("getPackOutput", "toString")))
    }

    @Test fun aNestedProjectFieldIsNotAnOuterExplicitlyCheckedLocal() {
        val source = typedGroup.replace("static Object getPackOutput()", "Object getPackOutput()")
        val prefix = "var mirror = " + checkedWithType.replace("(gen)", "(producer);")
        checkTypedGetter(withReference(source, "$prefix Object inner = new Object() { " +
            "Register mirror = new Register(); $aliasRead $aliasRef };"), false)
    }

    private fun finalMetadataOutput(source: String): String {
        val declaration = "PackOutput output ="
        assertEquals(1, source.lines().count { declaration in it })
        return source.replace(declaration, "final $declaration")
    }

    @Test fun aFinalInferredOutputHasTheSameResultAsItsExplicitPair() {
        verifyInferredMetadata(finalMetadataOutput(withFinalWriter(argumentMetadata())))
    }

    @Test fun aFinalOutputDoesNotMoveRegistrationAheadOfConstruction() {
        verifyInferredMetadata(finalMetadataOutput(guarded()))
    }

    @Test fun aFinalOutputDoesNotPullConstructionOutOfItsServerArm() {
        val source = withFinalWriter(inlineVersionMap(guardAll(guarded())))
        verifyInferredMetadata(finalMetadataOutput(source))
    }

    @Test fun finalInferredRootsStillReadTheEventBeforeConditionalRegistration() {
        val inferred = inlineVersionMap(bracketRegistration(inferPackWriter(mixedServer(false))))
        verifyInferredMetadata(finalMetadataOutput(withFinalWriter(inferred)))
    }

    @Test fun aFalseSelectorKeepsTheCallWithAFinalInferredOutput() {
        val source = withFinalWriter(inferPackWriter(directArgument("false")))
        verifyInferredMetadata(finalMetadataOutput(source))
        assertTrue("gen.addProvider(false, meta);" in root.resolve("src/main/java/sample/Register.java").readText())
    }

    @Test fun aFinalOutputCannotDropAnotherReader() {
        val source = inferredMetadata(finalMetadataOutput(guarded()))
        val statement = "final var output = gen.getPackOutput();"
        for (read in listOf("Object seen = output;", "java.util.function.Supplier<String> seen = output::toString;")) {
            blocked(source.replace(statement, "$statement\n        $read"))
        }
    }

    @Test fun aFinalOutputStillNeedsTheExactOriginalGetter() {
        val source = inferredMetadata(finalMetadataOutput(argumentMetadata()))
        blocked(source.replace("gen.getPackOutput()", "next.getPackOutput()"))
        blocked(source.replace("gen.getPackOutput()", "(gen.getPackOutput())"))
        blocked(source.replace("final var output =", "gen = next;\n        final var output ="))
    }

    @Test fun aFinalOutputCannotConsumeAnAdjacentStatementOrComment() {
        val source = inferredMetadata(finalMetadataOutput(argumentMetadata())).replace(
            "static DataGenerator next;", "static DataGenerator next; static int reads;")
        val statement = "final var output = gen.getPackOutput();"
        for (text in listOf("reads++; $statement", "$statement reads++;", "$statement // retain",
            "final /* retain */ var output = gen.getPackOutput();")) {
            blocked(source.replace(statement, text))
        }
    }

    @Test fun aFinalOutputDoesNotOverrideTheProjectSourceRootGuard() {
        val source = inferredMetadata(finalMetadataOutput(withFinalWriter(argumentMetadata())))
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'other/java'\n")
        blocked(source)
    }

    @Test fun aFinalOutputDoesNotOverrideTheGeneratorDispatchGuard() {
        java("MeasuredEvent", measuredLootEvent)
        val source = inferredMetadata(finalMetadataOutput(guarded()))
        clientSelectionHeld(source, Forge1192PackMetadata)
        clientSelectionHeld(guardAll(source), Forge1192PackMetadata)
    }

    private fun staticCheckSource(source: String = argumentMetadata(), owner: String = "java.util.Objects") =
        source.replace("import java.util.Map;", "import java.util.Map;\nimport static $owner.requireNonNull;")

    private fun staticReadHeld(read: String, reference: Boolean, source: String = staticCheckSource()) {
        val input = withQualifiedObservation(source, read)
        val file = java("Register", input)
        val dry = Forge1192PackMetadata.analyze(root)
        val kind = if (reference) "method reference" else "invocation"
        assertEquals(listOf("Unproved native pack metadata (unmigrated getPackOutput $kind): $file"), dry.errors)
        assertTrue(dry.changes.isEmpty() && dry.refusals.isEmpty() && dry.fallbacks.isEmpty())
        assertEquals(input, file.readText())
        assertEquals(dry, Forge1192PackMetadata.apply(root))
        assertEquals(input, file.readText())
    }

    private fun staticReadRetained(source: String, observation: String) {
        val input = withQualifiedObservation(source, observation)
        val file = java("Register", input)
        val dry = Forge1192PackMetadata.analyze(root)
        assertEquals(1, dry.changeCount, dry.toString())
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty() && dry.fallbacks.isEmpty())
        assertEquals(input, file.readText())
        assertEquals(dry, Forge1192PackMetadata.apply(root))
        val after = file.readText()
        val single = input.lines().single { it.startsWith("import static ") }
        assertTrue(single in after && observation in after && "gen.getOutputFolder()" in after)
        assertEquals(0, Forge1192PackMetadata.analyze(root).changeCount)
        assertEquals(after, file.readText())
    }

    @Test fun aSingleStaticCheckKeepsTheGeneratorGetter() {
        staticReadHeld(checkedInvocation("requireNonNull(gen)"), false)
    }

    @Test fun aSingleStaticCheckKeepsTheGeneratorReference() {
        staticReadHeld(checkedBoundReference("requireNonNull(gen)"), true)
    }

    @Test fun anEagerStaticCheckCanInitializeAnInferredRelay() {
        staticReadHeld("final var mirror = requireNonNull(gen, event.toString()); $aliasRead", false)
    }

    @Test fun aStaticCheckCanReacquireTheGeneratorWithoutDroppingTheSupplier() {
        staticReadHeld(checkedBoundReference("requireNonNull(event, () -> gen.toString()).getGenerator()"), true)
    }

    @Test fun aStaticCheckCanWrapAnImportedTypeCheckInALambda() {
        val read = checkedInvocation("requireNonNull(java.util.Objects.requireNonNull(gen))")
        staticReadHeld("Runnable inspect = () -> { $read };", false)
    }

    @Test fun aNestedNamesakeDoesNotShadowTheOuterStaticImport() {
        val member = "static final class Other { static Object requireNonNull(Object o) { return o; } }"
        staticReadHeld(checkedBoundReference("requireNonNull(gen)"), true, staticCheckSource(argumentWithOwner(member)))
    }

    @Test fun anObjectsFieldDoesNotShadowTheStaticMethodImport() {
        val code = staticCheckSource(argumentWithOwner("static int Objects;"))
        staticReadHeld(checkedInvocation("requireNonNull(gen)"), false, code)
    }

    @Test fun aStaticImportOfAProjectCheckCanReturnItsOwnObject() {
        java("shadow/Checks", """
            package sample.shadow;
            public final class Checks {
                private static int reads;
                public static Checks requireNonNull(Object source) { ++reads; return new Checks(); }
                public int getPackOutput() { return reads; }
            }
        """)
        val code = staticCheckSource(owner = "sample.shadow.Checks")
        staticReadRetained(code, checkedInvocation("requireNonNull(gen)"))
        staticReadRetained(code, checkedBoundReference("requireNonNull(gen)"))
    }

    private fun localStaticCheck(): String {
        val code = withProjectCheck(argumentMetadata()).replace("static DataGenerator next;",
            "static DataGenerator next;\n    static Checker requireNonNull(Object o) { return new Checker(); }")
        return staticCheckSource(code)
    }

    @Test fun anEnclosingMethodWinsOverAStaticImportForAnInvocation() {
        staticReadRetained(localStaticCheck(), checkedInvocation("requireNonNull(gen)"))
    }

    @Test fun anEnclosingMethodWinsOverAStaticImportForAReference() {
        staticReadRetained(localStaticCheck(), checkedBoundReference("requireNonNull(gen)"))
    }

    @Test fun aStaticCheckDoesNotChangeTheArgumentTypeToGenerator() {
        val source = staticCheckSource(withProjectCheck(argumentMetadata()))
        val prefix = "Checker item = new Checker(); var mirror = requireNonNull(item);"
        staticReadRetained(source, "$prefix $aliasRead $aliasRef")
    }

    @Test fun aStaticCheckDoesNotProhibitOtherMembers() {
        val read = checkedInvocation("requireNonNull(gen)") + " " + checkedBoundReference("requireNonNull(gen)")
        staticReadRetained(staticCheckSource(), read.replace("getPackOutput", "toString"))
    }

    @Test fun anAnonymousInitializerMayOwnItsOwnCheckMethod() {
        val source = staticCheckSource(withProjectCheck(argumentMetadata()))
        val read = checkedInvocation("requireNonNull(gen)")
        val body = "Checker requireNonNull(Object o) { return new Checker(); }"
        staticReadRetained(source, "Object inner = new Object() { $body $read };")
    }

    @Test fun aStaticImportDoesNotOpenTheInferredWriter() {
        val source = staticCheckSource(inferredMetadata(finalMetadataOutput(argumentMetadata())))
        val file = java("Register", source)
        val dry = Forge1192PackMetadata.analyze(root)
        assertEquals(listOf("Unproved native pack metadata (direct inferred metadata owners): $file"), dry.errors)
        assertTrue(dry.changes.isEmpty())
        assertEquals(dry, Forge1192PackMetadata.apply(root))
        assertEquals(source, file.readText())
    }

    private fun sampledMetadata(
        source: String = argumentMetadata(), type: String = "boolean", flag: String = "selected",
        selector: String = "event.includeServer()", beforeGenerator: Boolean = true
    ): String {
        val generator = source.lines().single { " = event.getGenerator();" in it }.trim()
        val declaration = "$type $flag = $selector;"
        val ordered = if (beforeGenerator) "$declaration\n        $generator" else "$generator\n        $declaration"
        val call = ".addProvider(event.includeServer(), meta);"
        assertTrue(call in source)
        return source.replace(generator, ordered).replace(call, ".addProvider($flag, meta);")
    }

    private fun checkSampledMetadata(
        source: String, type: String, flag: String, selector: String, beforeGenerator: Boolean
    ) {
        fun move(code: String): String {
            val file = java("Register", code)
            val passes = listOf(Forge1192PackMetadata, Forge1192DataProviders)
            val dry = Pipeline(passes, dryRun = true).run(root)
            assertEquals(0, dry.totalErrors, dry.toString())
            assertEquals(0, dry.totalSkipped)
            assertEquals(listOf(1, 0), dry.passResults.map { it.changeCount })
            assertEquals(code, file.readText())
            assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
            val result = file.readText()
            val idle = Pipeline(passes, dryRun = true).run(root)
            assertEquals(0, idle.totalChanges)
            assertEquals(0, idle.totalErrors)
            assertEquals(result, file.readText())
            return result
        }
        // Compare against the complete established writer. Only the retained
        // local and the original argument may differ, never construction.
        val direct = move(source)
        val sampled = sampledMetadata(source, type, flag, selector, beforeGenerator)
        val result = move(sampled)
        assertEquals(sampledMetadata(direct, type, flag, selector, beforeGenerator), result)
        assertTrue("PackOutput" !in result && "new net.minecraft.data.DataProvider()" in result)
        assertTrue(result.indexOf(selector) >= 0 && result.indexOf(selector) == result.lastIndexOf(selector))
        assertEquals(beforeGenerator, result.indexOf(selector) < result.indexOf("event.getGenerator()"))
        assertTrue(result.indexOf("new net.minecraft.data.DataProvider()") < result.indexOf(".addProvider($flag, meta);"))
    }

    @Test fun aPrimitiveServerDecisionCanPrecedeTheGeneratorRead() {
        checkSampledMetadata(finalMetadataOutput(withFinalWriter(argumentMetadata())),
            "final boolean", "enabled", "event.includeServer()", true)
    }

    @Test fun aStoredClientFlagCanFollowTheGeneratorAndPrecedeItsOutput() {
        checkSampledMetadata(inferredMetadata(finalMetadataOutput(withFinalWriter(argumentMetadata()))),
            "var", "emit", "event.includeClient()", false)
    }

    @Test fun aNonFinalPrimitiveLocalDoesNotTurnTheCallIntoAnIf() {
        checkSampledMetadata(argumentMetadata(), "boolean", "registerData", "event.includeServer()", false)
    }

    @Test fun aStoredArgumentDoesNotDependOnExplicitWriterTypesOrGeneratorNames() {
        val source = inferredMetadata(finalMetadataOutput(withFinalWriter(inferPackWriter(argumentMetadata()))))
        checkSampledMetadata(inferMetadataFactory(nativeMetadataFactory(source)),
            "final var", "enabled", "event.includeClient()", true)
    }

    @Test fun aStoredSelectorMustHaveAnExactPrimitiveOrigin() {
        blocked(sampledMetadata(type = "Boolean"))
        for (value in listOf("event.includeServer() || event.includeClient()", "other.includeServer()",
            "!event.includeServer()", "event.includeServer(true)", "(event.includeServer())"))
            blocked(sampledMetadata(selector = value))
    }

    @Test fun aStoredSelectorMayNotAlsoControlAnotherOperation() {
        val text = sampledMetadata()
        for (use in listOf("boolean second = selected;", "selected = true;", "if (selected) return;",
            "Runnable task = () -> observe(selected);"))
            blocked(text.replace("DataGenerator gen =", "$use\n        DataGenerator gen ="))
    }

    @Test fun aLaterSampleCannotBeAdmittedAsAPreOutputDecision() {
        val text = sampledMetadata(beforeGenerator = false)
        val declaration = "boolean selected = event.includeServer();"
        val output = "PackOutput output = gen.getPackOutput();"
        val late = text.replace("$declaration\n        $output", "$output\n        $declaration")
        assertTrue(late != text)
        blocked(late)
        blocked(inferredMetadata(late))
    }

    @Test fun theSelectorStatementCannotShareAnInitializerOrAnAdjacentStatement() {
        val text = sampledMetadata()
        val declaration = "boolean selected = event.includeServer();"
        for (change in listOf("$declaration touch();", "/* keep */ $declaration", "@Deprecated $declaration",
            "boolean selected = event.includeServer(), more = event.includeClient();"))
            blocked(text.replace(declaration, change))
    }

    @Test fun aSampledArgumentIsNotAStoredBranchCondition() {
        val call = "gen.addProvider(selected, meta);"
        val text = sampledMetadata()
        assertTrue(call in text)
        blocked(text.replace(call, "if (selected) gen.addProvider(true, meta);"))
        blocked(text.replace(call, "if (event.includeServer()) $call"))
    }

    @Test fun aSavedSelectorCannotHideAnotherGeneratorOrOutputRead() {
        val code = sampledMetadata()
        blocked(code.replace("DataGenerator gen =", "event = null;\n        DataGenerator gen ="))
        blocked(code.replace("PackOutput output =", "gen = next;\n        PackOutput output ="))
        blocked(code.replace("PackMetadataGenerator meta =", "Object keep = output;\n        PackMetadataGenerator meta ="))
    }

    @Test fun aStoredSelectorStillRequiresAClosedMetadataOwner() {
        val source = sampledMetadata()
        blocked(source.replace("import java.util.Map;", "import java.util.*;"))
        blocked(source.replace("class Register {", "class Register {\n    static class GatherDataEvent {}"))
        blocked(source.replace("class Register {", "class Register {\n    static class PackMetadataGenerator {}"))
    }

    @Test fun sampledMetadataStillChecksActualGetterDispatch() {
        java("MeasuredEvent", measuredLootEvent)
        val input = sampledMetadata()
        clientSelectionHeld(input, Forge1192PackMetadata)
        clientSelectionHeld(inferredMetadata(input), Forge1192PackMetadata)
    }

    private val twoGenerators = "final var left = gen; final var right = event.getGenerator();"
    private val generatorChoice = "(event.includeClient() ? left : right)"
    private val selectedGenerator = "final var mirror = $generatorChoice;"

    @Test fun aSelectedGeneratorKeepsItsStockInvocation() {
        heldQualifiedObservation("$twoGenerators ${checkedInvocation(generatorChoice)}", false)
    }

    @Test fun aSelectedGeneratorKeepsItsStockReference() {
        heldQualifiedObservation("$twoGenerators ${checkedBoundReference(generatorChoice)}", true)
    }

    @Test fun aChoiceMayInitializeAnInferredGenerator() {
        heldQualifiedObservation("$twoGenerators $selectedGenerator $aliasRead", false)
    }

    @Test fun aCopiedChoiceStillSelectsTheOriginalGeneratorApi() {
        heldQualifiedObservation("$twoGenerators var pick = $generatorChoice; var mirror = pick; $aliasRef", true)
    }

    @Test fun aStockReacquisitionDoesNotHaveToReturnTheFirstInstance() {
        val choice = "(event.includeServer() ? event.getGenerator() : (gen))"
        heldQualifiedObservation(checkedInvocation(choice), false)
        heldQualifiedObservation(checkedBoundReference(choice), true)
    }

    @Test fun aCheckedChoiceStillNamesTheSourceOnlyMethod() {
        val wrapper = "java.util.Objects.requireNonNull($generatorChoice)"
        heldQualifiedObservation("$twoGenerators ${checkedInvocation(wrapper)}", false)
        heldQualifiedObservation("$twoGenerators ${checkedBoundReference(wrapper)}", true)
    }

    @Test fun aTypedChoiceCanProveBothArmsWithoutKnowingTheValue() {
        val cast = "(net.minecraft.data.DataGenerator) item"
        val choice = "(event.includeClient() ? $cast : (DataGenerator) item)"
        heldQualifiedObservation("Object item = gen; ${checkedInvocation(choice)}", false)
    }

    @Test fun aConditionalReferenceInsideALambdaStillUsesTheGeneratorApi() {
        val read = checkedBoundReference(generatorChoice)
        heldQualifiedObservation("$twoGenerators Runnable later = () -> { $read };", true)
    }

    private fun savedMetadataObservation(observation: String): String {
        val source = sampledMetadata(beforeGenerator = false)
        val head = "PackMetadataGenerator meta ="
        assertTrue(head in source)
        return source.replace(head, "$observation\n        $head")
    }

    @Test fun aSavedDecisionCannotHideASelectedMethodReference() {
        val input = savedMetadataObservation("$twoGenerators $selectedGenerator $aliasRef")
        val file = java("Register", input)
        val dry = Forge1192PackMetadata.analyze(root)
        assertEquals(listOf("Unproved native pack metadata (unmigrated getPackOutput method reference): $file"), dry.errors)
        assertTrue(dry.changes.isEmpty())
        assertEquals(dry, Forge1192PackMetadata.apply(root))
        assertEquals(input, file.readText())
    }

    @Test fun aSavedDecisionDoesNotRelaxTheSingleGetterProof() {
        val input = savedMetadataObservation("$twoGenerators $selectedGenerator $aliasRead")
        val file = java("Register", input)
        val dry = Forge1192PackMetadata.analyze(root)
        assertEquals(listOf("Unproved native pack metadata (single-use inferred metadata output): $file"), dry.errors)
        assertEquals(dry, Forge1192PackMetadata.apply(root))
        assertEquals(input, file.readText())
    }

    private fun projectGeneratorChoices(): String {
        java("shadow/DataGenerator", """
            package sample.shadow;
            public final class DataGenerator {
                private int calls;
                public Object getPackOutput() { return ++calls; }
            }
        """)
        return "var left = new sample.shadow.DataGenerator(); var right = new sample.shadow.DataGenerator();"
    }

    @Test fun aChoiceOfProjectGeneratorsKeepsBothObservers() {
        val reads = "${checkedInvocation(generatorChoice)} ${checkedBoundReference(generatorChoice)}"
        val observer = "${projectGeneratorChoices()} $reads"
        val input = withQualifiedObservation(argumentMetadata(), observer)
        checkInlineVersionMap(input)
        assertTrue(observer in root.resolve("src/main/java/sample/Register.java").readText())
    }

    @Test fun aSavedDecisionKeepsAProjectRelayReference() {
        val observer = "${projectGeneratorChoices()} $selectedGenerator $aliasRef"
        val input = savedMetadataObservation(observer)
        checkInlineVersionMap(input)
        assertTrue(observer in root.resolve("src/main/java/sample/Register.java").readText())
    }

    @Test fun selectingAReceiverDoesNotBanOtherMethods() {
        val reads = "${checkedInvocation(generatorChoice)} ${checkedBoundReference(generatorChoice)}"
        val observer = "$twoGenerators $reads".replace("getPackOutput", "toString")
        checkInlineVersionMap(withQualifiedObservation(argumentMetadata(), observer))
    }

    @Test fun aProjectMethodCanChooseItsOwnReceivers() {
        val reads = "${checkedInvocation(generatorChoice)} ${checkedBoundReference(generatorChoice)}"
        val body = "void inspect(boolean enabled) { ${projectGeneratorChoices()} $reads }"
            .replace("event.includeClient()", "enabled")
        val source = argumentMetadata().replace("static DataGenerator next;", "static DataGenerator next; $body")
        checkInlineVersionMap(source)
        assertTrue(body in root.resolve("src/main/java/sample/Register.java").readText())
    }

    private fun sampledLoot(
        source: String = lootLauncher, lateGenerator: Boolean = true, head: String = "boolean",
        getter: String = "request.includeServer()"
    ): String {
        val lines = source.replace("addProvider(request.includeServer(),", "addProvider(selected,").lines().toMutableList()
        val input = lines.indexOfFirst { it.endsWith("producer = request.getGenerator();") }
        lines.add(if (lateGenerator) input else input + 1, "        $head selected = $getter;")
        return lines.joinToString("\n")
    }

    @Test fun aStoredLootSelectorBeforeTheGeneratorRemainsAnArgument() {
        val output = moveLoot(sampledLoot())
        val registration = output.getValue(root.resolve("src/main/java/sample/Register.java"))
        assertTrue("boolean selected = request.includeServer();\n        DataGenerator producer" in registration)
        assertTrue("producer.addProvider(selected, new Ledger(producer));" in registration)
        assertTrue("rounds = Math.addExact(rounds, 1);" in output.getValue(root.resolve("src/main/java/sample/Ledger.java")))
    }

    @Test fun samplingTheLootSelectorSecondDoesNotReorderEitherObservation() {
        val source = sampledLoot(lootLauncher, false, "final var", "request.includeClient()")
        val text = moveLoot(source).getValue(root.resolve("src/main/java/sample/Register.java"))
        assertTrue("request.getGenerator();\n        final var selected = request.includeClient();" in text)
        assertTrue("producer.addProvider(selected, new Ledger(producer));" in text)
    }

    @Test fun aStoredLootSelectorHasIdenticalOutputWithVarPack() {
        assertEquals(moveLoot(sampledLoot()), moveLoot(sampledLoot(inferredClient(lootLauncher))))
    }

    @Test fun aStoredLootSelectorKeepsBothInferredInputsInPlace() {
        val source = inferInputs(inferredClient(lootLauncher), true, false)
        moveLoot(sampledLoot(source, false, "final var", "request.includeClient()"))
    }

    @Test fun aBoxedLootSelectorIsNotAStoredPrimitive() {
        ledger()
        inferredBlocked(sampledLoot(head = "Boolean"), Forge1192LootModifierDatagen)
    }

    @Test fun aLateLootSelectorDoesNotCrossTheOutputRead() {
        ledger()
        val text = inferredClient(lootLauncher).replace("producer.addProvider(request.includeServer(),",
            "boolean selected = request.includeServer();\n        producer.addProvider(selected,")
        inferredBlocked(text, Forge1192LootModifierDatagen)
    }

    @Test fun combinedOrForeignLootDecisionsRemainUnsupported() {
        ledger()
        val source = inferInputs(inferredClient(lootLauncher), true, false)
        inferredBlocked(sampledLoot(source, false, "final var", "request.includeServer() && request.includeClient()"),
            Forge1192LootModifierDatagen)
        val other = sampledLoot(getter = "other.includeServer()")
            .replace("static void gather", "static GatherDataEvent other;\n    static void gather")
        inferredBlocked(other, Forge1192LootModifierDatagen)
    }

    @Test fun aLootDecisionCannotBeReadElsewhereOrAssignedAgain() {
        ledger()
        for (statement in listOf("if (selected) System.out.println(\"selected\");", "selected = !selected;")) {
            val source = sampledLoot().replace("producer.addProvider(", "$statement\n        producer.addProvider(")
            inferredBlocked(source, Forge1192LootModifierDatagen)
        }
    }

    @Test fun aStoredFlagDoesNotAuthorizeAnAdditionalOutputConsumer() {
        ledger()
        val retained = "java.util.function.Supplier<String> observer = pack::toString;"
        for (source in listOf(lootLauncher, inferredClient(lootLauncher)))
            inferredBlocked(withReference(sampledLoot(source), retained), Forge1192LootModifierDatagen)
    }

    @Test fun aStoredFlagNeverCertifiesAnOpenLootWriterOrSchedulingOverride() {
        val file = ledger()
        val original = file.readText()
        for (variant in listOf(original.replace("final class", "class"),
            original.replace("private int rounds;", "private int rounds; public String getName() { return \"own\"; }"),
            original.replace("\"sample\"", "\"sample\".trim()"))) {
            file.writeText(variant)
            inferredBlocked(sampledLoot(), Forge1192LootModifierDatagen)
        }
    }

    @Test fun storedLootArgumentsRespectTheOriginalEventDispatch() {
        java("MeasuredEvent", measuredLootEvent)
        ledger()
        for (source in listOf(lootLauncher, inferredClient(lootLauncher)))
            clientSelectionHeld(sampledLoot(source), Forge1192LootModifierDatagen)
    }

    @Test fun aStoredLootSelectorDoesNotRelaxSourceRootsOrImportOwners() {
        ledger()
        val pass = Forge1192LootModifierDatagen
        val bad = sampledLoot().replace("net.minecraftforge.data.event.GatherDataEvent", "sample.other.GatherDataEvent")
        inferredBlocked(bad, pass)
        root.resolve("build.gradle").writeText("sourceSets.main.java.srcDir 'build/generated'\n")
        inferredBlocked(sampledLoot(), pass)
    }

    private fun wholeLoot(source: String = lootLauncher, storedType: String? = null): String {
        val lines = source.lines()
        val first = lines.indexOfFirst { it.endsWith("producer = request.getGenerator();") }
        require(first > 0 && lines[first + 2] == serverCall)
        val selector = storedType?.let { "include" } ?: "request.includeServer()"
        val result = lines.take(first).toMutableList()
        if (storedType != null) result += "        $storedType include = request.includeServer();"
        result += "        if ($selector) {"
        result += "    " + lines[first]
        result += "    " + lines[first + 1]
        result += "    " + serverCall.replace("request.includeServer()", "true")
        result += "        }"
        result += lines.drop(first + 3)
        return result.joinToString("\n")
    }

    @Test fun aWholeLootGuardLeavesTheGeneratorOnTheTrueEdgeOnly() {
        val text = moveLoot(wholeLoot()).getValue(root.resolve("src/main/java/sample/Register.java"))
        assertTrue("if (request.includeServer()) {\n            DataGenerator producer = request.getGenerator();" in text)
        assertTrue("producer.addProvider(true, new Ledger(producer));\n        }" in text)
    }

    @Test fun aWholeLootGuardGivesTheSameTreeForATypedAndInferredRoot() {
        assertEquals(moveLoot(wholeLoot()), moveLoot(wholeLoot(inferredClient(lootLauncher))))
    }

    @Test fun aWholeLootGuardCanKeepTheGeneratorInferred() {
        val launcher = inferInputs(inferredClient(lootLauncher), true, false)
        moveLoot(wholeLoot(launcher))
    }

    @Test fun aStoredLootConditionUsesItsOwnOriginalSample() {
        val text = moveLoot(wholeLoot(storedType = "boolean")).getValue(root.resolve("src/main/java/sample/Register.java"))
        assertTrue("boolean include = request.includeServer();\n        if (include) {" in text)
        assertEquals(1, Regex("request[.]includeServer").findAll(text).count())
    }

    @Test fun aStoredLootGuardPreservesAllThreeVarChoices() {
        val launcher = inferInputs(inferredClient(lootLauncher), true, false)
        moveLoot(wholeLoot(launcher, "final var"))
    }

    @Test fun aWholeLootGuardDoesNotAbsorbAnElseOrAnotherCondition() {
        ledger()
        val pass = Forge1192LootModifierDatagen
        val text = wholeLoot()
        inferredBlocked(text.replace("\n        }\n", "\n        } else { System.out.println(\"other\"); }\n"), pass)
        inferredBlocked(text.replace("request.includeServer()", "request.includeServer() && request.includeClient()"), pass)
        inferredBlocked(text.replace("request.includeServer()", "request.includeClient()"), pass)
        inferredBlocked(text.replace("addProvider(true", "addProvider(false"), pass)
    }

    @Test fun aWholeLootGuardDoesNotConsumeAnAdditionalRead() {
        ledger()
        val source = wholeLoot(inferredClient(lootLauncher))
        val other = "java.util.function.Supplier<String> retained = pack::toString;"
        inferredBlocked(withReference(source, other), Forge1192LootModifierDatagen)
    }

    @Test fun aWholeLootGuardCannotReuseOrBoxItsDecision() {
        ledger()
        val pass = Forge1192LootModifierDatagen
        inferredBlocked(wholeLoot(storedType = "Boolean"), pass)
        val source = wholeLoot(storedType = "var")
        inferredBlocked(source.replace("if (include)", "System.out.println(include);\n        if (include)"), pass)
    }

    @Test fun aWholeLootGuardDoesNotMoveAnOuterGeneratorAcrossTheBranch() {
        ledger()
        val generator = "DataGenerator producer = request.getGenerator();"
        val split = wholeLoot().replace("if (request.includeServer()) {\n            $generator",
            "$generator\n        if (request.includeServer()) {")
        assertTrue(wholeLoot() != split)
        inferredBlocked(split, Forge1192LootModifierDatagen)
    }

    @Test fun aWholeLootGuardChecksVirtualGeneratorDispatchBeforeEdits() {
        java("MeasuredEvent", measuredLootEvent)
        ledger()
        val pass = Forge1192LootModifierDatagen
        clientSelectionHeld(wholeLoot(), pass)
        clientSelectionHeld(wholeLoot(inferredClient(lootLauncher), "final var"), pass)
    }

    @Test fun aWholeLootGuardStillRequiresOneClosedWriter() {
        val file = ledger()
        file.writeText(file.readText().replace("final class Ledger", "class Ledger"))
        inferredBlocked(wholeLoot(), Forge1192LootModifierDatagen)
    }

    @Test fun aWholeLootGuardKeepsTheOriginalSourceRootRestriction() {
        ledger()
        root.resolve("build.gradle").writeText("sourceSets.main.java.srcDir 'build/generated'\n")
        inferredBlocked(wholeLoot(inferredClient(lootLauncher)), Forge1192LootModifierDatagen)
    }

    private fun oneTagPairGate(source: String, saved: String? = null): String {
        val lines = source.lines()
        val start = lines.indexOfFirst { it.endsWith("gather(GatherDataEvent event) {") } + 1
        val rows = lines.subList(start, start + 6)
        require(rows.takeLast(2).all { "gen.addProvider(event.includeServer(), new " in it })
        val inside = rows.map { "    " + it.replace("event.includeServer()", "true") }
        val body = (lines.take(start) + "        if (event.includeServer()) {" +
            inside + "        }" + lines.drop(start + 6)).joinToString("\n")
        return if (saved == null) body else sampledServer(body, saved)
    }

    private fun guardedTagPair(source: String, waterFirst: Boolean, saved: String? = null): Map<Path, String> {
        // Use the established eager constructor mapping for the leaf contents;
        // the original one-sample guard must surround both registrations.
        val control = applyBoth(source, waterFirst)
        fluidWriter()
        java("AmbientTags", ambientWriter)
        val file = java("Register", oneTagPairGate(twoTagRegistrations(source, waterFirst), saved))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192BuiltinTagsDatagen, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(listOf(4, 0), dry.passResults.map { it.changeCount }, dry.toString())
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(0, dry.totalSkipped)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val expected = oneTagPairGate(control.getValue(file), saved)
        assertEquals(1, expected.lines().count { "event.includeServer()" in it })
        assertEquals(2, expected.lines().count { "gen.addProvider(true, new " in it })
        assertTrue(expected.indexOf("if (") < expected.indexOf("event.getGenerator()"))
        assertTrue(expected.indexOf("event.getExistingFileHelper()") < expected.indexOf("gen.addProvider("))
        val after = Forge1192DatagenSourcePass.readSources(root)
        assertEquals(control + (file to expected), after)
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
        return after
    }

    @Test fun aSingleServerConditionCanOwnTwoExplicitTagWriters() {
        val typed = guardedTagPair(typedFluid, false)
        assertEquals(typed, guardedTagPair(shortFluid, false))
        assertEquals(typed, guardedTagPair(inferredPair, false))
    }

    @Test fun theFirstRegistrationInAnEntityFluidPairMayBeWater() {
        assertEquals(guardedTagPair(typedFluid, true), guardedTagPair(inferredPair, true))
    }

    @Test fun theTypedAndInferredWritersCanShareASavedBoolean() {
        assertEquals(guardedTagPair(typedFluid, true, "boolean"), guardedTagPair(inferredPair, true, "boolean"))
    }

    @Test fun aSharedTagArmCanInferAllFourInputsWithoutHoistingAGetter() {
        val direct = guardedTagPair(inferredPair, false, "final var")
        val caller = root.resolve("src/main/java/sample/Register.java")
        assertEquals(direct + (caller to inferRemaining(direct.getValue(caller))),
            guardedTagPair(inferRemaining(inferredPair), false, "final var"))
    }

    private fun holdTagArm(change: (String) -> String) {
        defaultBuild()
        fluidWriter()
        java("AmbientTags", ambientWriter)
        for (input in listOf(typedFluid, inferredPair)) {
            val source = oneTagPairGate(twoTagRegistrations(input))
            val variant = change(source)
            check(variant != source)
            inferredBlocked(variant, Forge1192BuiltinTagsDatagen)
        }
    }

    @Test fun oneRegistrationCannotResampleTheDecisionInASharedTagArm() {
        holdTagArm { it.replace("true, new WaterTags", "event.includeServer(), new WaterTags") }
        holdTagArm { it.replace("true, new AmbientTags", "false, new AmbientTags") }
    }

    @Test fun neitherTagWriterCanBeUnderAnElseOrAlternatePredicate() {
        holdTagArm { it.replace("        }\n    }", "        } else { event.toString(); }\n    }") }
        holdTagArm { it.replace("event.includeServer()", "event.includeClient()") }
    }

    @Test fun theSecondTagWriterCannotResolveADifferentHelper() {
        val call = "gen.addProvider(true, new WaterTags("
        holdTagArm { it.replace(call, "var peer = event.getExistingFileHelper();\n            $call")
            .replace("WaterTags(output, lookup, files)", "WaterTags(output, lookup, peer)") }
    }

    @Test fun aSharedTagPairKeepsAnyOtherOutputOrFutureRead() {
        val call = "gen.addProvider(true, new AmbientTags("
        for (read in listOf("lookup::join", "output::toString")) {
            holdTagArm { it.replace(call, "java.util.function.Supplier<?> saved = $read;\n            $call") }
        }
    }

    @Test fun aGuardedPairHasNoPlaceForAnAdditionalRegistration() {
        holdTagArm { source ->
            val line = source.lines().single { "new WaterTags(" in it }
            source.replace(line, "$line\n$line")
        }
    }

    @Test fun anObservableLookupOverrideAlsoProtectsBothWritersInTheArm() {
        java("AmbientTags", ambientWriter)
        for (source in listOf(typedFluid, inferredPair))
            observedLookup(oneTagPairGate(twoTagRegistrations(source)), measuredEvent)
    }

    @Test fun aSharedTagArmStillRequiresAnOwnedStaticWriterBody() {
        defaultBuild()
        val file = fluidWriter()
        file.writeText(file.readText().replace("Fluids.WATER", "net.minecraft.world.level.material.Fluids.WATER"))
        java("AmbientTags", ambientWriter)
        for (source in listOf(typedFluid, inferredPair))
            inferredBlocked(oneTagPairGate(twoTagRegistrations(source)), Forge1192BuiltinTagsDatagen)
    }

    @Test fun aSavedDecisionCannotBeSharedWithASecondReadOutsideTheTagArm() {
        holdTagArm { sampledServer(it, "var").replace("if (active)", "boolean second = active;\n        if (active)") }
    }

    private fun copiedLookup(
        declaration: String, expression: String, result: String = "Object"
    ): String {
        val line = "LookupSource peer = new LookupSource();"
        return returnLookup(expression, result).replace(line, "$line\n        $declaration")
    }

    @Test fun aTypedEventCopyStillExposesTheLookupInvocation() {
        observeOnWriter(copiedLookup("final GatherDataEvent mirror = source;", "mirror.getLookupProvider()"),
            "retained lookup invocation")
    }

    @Test fun anInferredEventCopyKeepsItsOriginalMethodReference() {
        observeOnWriter(copiedLookup("var mirror = source;", "mirror::getLookupProvider",
            "java.util.function.Supplier<?>"), "retained lookup method reference")
    }

    @Test fun aChainOfCopiesCanBeCapturedWithoutRunningTheLambda() {
        val copies = "var first = (source); final GatherDataEvent mirror = first;"
        observeOnWriter(copiedLookup(copies, "() -> mirror.getLookupProvider()", "java.util.function.Supplier<?>"),
            "retained lookup invocation")
    }

    @Test fun aLocalFutureFromACopyKeepsTheMorePreciseDiagnostic() {
        val copies = "final var mirror = source; var saved = mirror.getLookupProvider();"
        observeOnWriter(copiedLookup(copies, "saved"), "retained lookup future")
    }

    @Test fun aPeerCopyCannotTurnAProjectGetterIntoAnEventGetter() {
        observeOnWriter(copiedLookup("var mirror = peer;", "mirror.getLookupProvider()"), null)
        observeOnWriter(copiedLookup("LookupSource mirror = peer;", "mirror::getLookupProvider",
            "java.util.function.Supplier<?>"), null)
    }

    @Test fun theNameOfALaterEventCopyCanAlreadyReferToAField() {
        val source = copiedLookup("var kept = mirror.getLookupProvider(); var mirror = source;", "kept")
            .replace("static Object inspect", "static LookupSource mirror = new LookupSource();\n    static Object inspect")
        observeOnWriter(source, null)
    }

    @Test fun anInnerReceiverCanShadowAnEventCopy() {
        val expression = "new Object() { final LookupSource mirror = new LookupSource();" +
            " java.util.function.Supplier<?> observe() { return mirror::getLookupProvider; } }"
        observeOnWriter(copiedLookup("var mirror = source;", expression), null)
    }

    @Test fun anAnonymousConstructorArgumentCanStillUseAnOuterEventCopy() {
        val expression = "new java.util.concurrent.atomic.AtomicReference<Object>(mirror.getLookupProvider())" +
            " { private final LookupSource mirror = new LookupSource(); }"
        observeOnWriter(copiedLookup("var mirror = source;", expression), "retained lookup invocation")
    }

    @Test fun theCopyMustReferToTheActualImportedEvent() {
        defaultBuild()
        lookupPeer()
        val source = copiedLookup("var mirror = source;", "mirror.getLookupProvider()")
        observerWithoutStockClaim(source.replace("net.minecraftforge.data.event", "sample.events"))
        observerWithoutStockClaim(source.replace("static Object inspect", "static <GatherDataEvent> Object inspect"))
    }

    @Test fun anEventCopyIsNotACertificateForAnotherSourceRoot() {
        defaultBuild()
        lookupPeer()
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'build/generated'\n")
        observerWithoutStockClaim(copiedLookup("var mirror = source;", "mirror.getLookupProvider()"))
    }

    @Test fun aProjectDefinitionOfTheExactEventOwnerTakesNoStockDiagnostic() {
        defaultBuild()
        lookupPeer()
        val event = root.resolve("src/main/java/net/minecraftforge/data/event/GatherDataEvent.java")
        event.parent.createDirectories()
        event.writeText("package net.minecraftforge.data.event; public class GatherDataEvent {" +
            " public Object getLookupProvider() { return this; } }")
        observerWithoutStockClaim(copiedLookup("var mirror = source;", "mirror.getLookupProvider()"))
    }

    @Test fun anAliasIsScopedToItsOwnHandler() {
        val source = copiedLookup("var mirror = peer;", "mirror.getLookupProvider()")
            .replace("static Object inspect",
                "static Object other(GatherDataEvent source) { var mirror = source; return mirror; }\n    static Object inspect")
        observeOnWriter(source, null)
    }

    @Test fun aLexicallyNestedEventCopyRetainsItsSourceReceiverType() {
        val observation = copiedLookup("var first = source;", "null")
            .replace("return null;", "if (first != null) { var second = first;" +
                " return (second).getLookupProvider(); } return null;")
        observeOnWriter(observation, "retained lookup invocation")
    }

    @Test fun aSiblingBlockMayUseTheSameLocalNameForAProjectGetter() {
        val observation = copiedLookup("if (source != null) { var copy = source; copy.toString(); }",
            "peer.getLookupProvider()")
            .replace("return peer.getLookupProvider();", "{ var copy = peer; return copy.getLookupProvider(); }")
        observeOnWriter(observation, null)
    }

    @Test fun theCastedEventDeclaresTheLookupApiEvenForAnErasedOperand() {
        observeOnWriter(copiedLookup("Object holder = source;", "((GatherDataEvent) holder).getLookupProvider()"),
            "retained lookup invocation")
    }

    @Test fun theCastedEventMethodReferenceIsNotAClaimThatItWasCalled() {
        observeOnWriter(copiedLookup("Object holder = source;", "((GatherDataEvent) holder)::getLookupProvider",
            "java.util.function.Supplier<?>"), "retained lookup method reference")
    }

    @Test fun theJdkExplicitEventWitnessSurvivesTheModelWriter() {
        val checked = "java.util.Objects.<net.minecraftforge.data.event.GatherDataEvent>" +
            "requireNonNull(source, \"provider\")"
        observeOnWriter(returnLookup("$checked.getLookupProvider()"), "retained lookup invocation")
    }

    @Test fun theJdkExplicitEventReferenceSurvivesTheModelWriter() {
        val checked = "java.util.Objects.<net.minecraftforge.data.event.GatherDataEvent>" +
            "requireNonNull(source, \"provider\")"
        observeOnWriter(returnLookup("$checked::getLookupProvider", "java.util.function.Supplier<?>"),
            "retained lookup method reference")
    }

    @Test fun aCastToTheProjectClassPreservesItsOwnGetterAndReference() {
        observeOnWriter(copiedLookup("Object holder = peer;", "((LookupSource) holder).getLookupProvider()"), null)
        observeOnWriter(copiedLookup("Object holder = peer;", "((LookupSource) holder)::getLookupProvider",
            "java.util.function.Supplier<?>"), null)
    }

    @Test fun aJdkWitnessForTheProjectKeepsTheProjectLookupApi() {
        val checked = "java.util.Objects.<sample.LookupSource>requireNonNull(peer, \"provider\")"
        observeOnWriter(returnLookup("$checked.getLookupProvider()"), null)
        observeOnWriter(returnLookup("$checked::getLookupProvider", "java.util.function.Supplier<?>"), null)
    }

    @Test fun aQualifiedEventCastInALambdaIsTrackedWithoutEvaluatingTheLambda() {
        val read = "() -> ((net.minecraftforge.data.event.GatherDataEvent) holder).getLookupProvider()"
        observeOnWriter(copiedLookup("Object holder = source;", read, "java.util.function.Supplier<?>"),
            "retained lookup invocation")
    }

    @Test fun aCheckedEventSavedIntoAnInferredLocalKeepsTheExistingFutureDiagnostic() {
        val saved = "var future = Objects.<GatherDataEvent>requireNonNull(source).getLookupProvider();"
        val text = copiedLookup(saved, "future").replace("package sample;", "package sample;\nimport java.util.Objects;")
        observeOnWriter(text, "retained lookup future")
    }

    @Test fun aProjectHelperWithAnEventTypeArgumentCannotProveItsReturnType() {
        defaultBuild()
        lookupPeer()
        java("Checks", """
            package sample;
            public class Checks {
                public static <T> LookupSource requireNonNull(T input) { return new LookupSource(); }
            }
        """)
        observerWithoutStockClaim(returnLookup("Checks.<GatherDataEvent>requireNonNull(source).getLookupProvider()"))
    }

    @Test fun anObjectsValueCanMaskTheJdkImportAtTheLookupSite() {
        defaultBuild()
        lookupPeer()
        java("Checks", """
            package sample;
            public class Checks {
                public <T> LookupSource requireNonNull(T input) { return new LookupSource(); }
            }
        """)
        val text = copiedLookup("Checks Objects = new Checks();",
            "Objects.<GatherDataEvent>requireNonNull(source)::getLookupProvider", "java.util.function.Supplier<?>")
            .replace("package sample;", "package sample;\nimport java.util.Objects;")
        observerWithoutStockClaim(text)
    }

    @Test fun aForeignEventWithTheSameSimpleNameIsNotTheForgeCastOwner() {
        defaultBuild()
        lookupPeer()
        val local = root.resolve("src/main/java/local/GatherDataEvent.java")
        local.parent.createDirectories()
        local.writeText("package local; public class GatherDataEvent {" +
            " public Object getLookupProvider() { return this; } }")
        observerWithoutStockClaim(copiedLookup("Object holder = new local.GatherDataEvent();",
            "((local.GatherDataEvent) holder).getLookupProvider()"))
    }

    @Test fun theProjectCanSupplyEvenTheExactEventClassNamedInTheWitness() {
        defaultBuild()
        lookupPeer()
        val event = root.resolve("src/main/java/net/minecraftforge/data/event/GatherDataEvent.java")
        event.parent.createDirectories()
        event.writeText("package net.minecraftforge.data.event; public class GatherDataEvent {" +
            " public Object getLookupProvider() { return this; } }")
        observerWithoutStockClaim(returnLookup("java.util.Objects.<GatherDataEvent>requireNonNull(source)" +
            "::getLookupProvider", "java.util.function.Supplier<?>"))
    }

    @Test fun aTypedObserverDoesNotCloseAnUnknownSourceRoot() {
        defaultBuild()
        lookupPeer()
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "sourceSets.main.java.srcDir 'build/generated'\n")
        observerWithoutStockClaim(copiedLookup("Object holder = source;", "((GatherDataEvent) holder).getLookupProvider()"))
    }

    @Test fun explicitTypesDoNotCrossAnAnonymousMemberBoundary() {
        defaultBuild()
        lookupPeer()
        java("Family", """
            package sample;
            public class Family {
                static class GatherDataEvent {
                    Object getLookupProvider() { return this; }
                }
            }
        """)
        val expression = "new Family() { Object extract() { Object item = new GatherDataEvent();" +
            " return ((GatherDataEvent) item).getLookupProvider(); } }"
        observerWithoutStockClaim(returnLookup(expression))
    }

    private val tagInputs = setOf("gen", "files", "lookup", "output")

    private fun finalTagInputs(source: String, names: Set<String> = tagInputs): String =
        withFinalInputs(source, names)

    private fun withFinalInputs(source: String, names: Set<String>): String =
        source.lines().joinToString("\n") { line ->
            if (names.none { " $it = " in line }) line
            else line.takeWhile { it == ' ' } + "final " + line.trimStart()
        }

    private fun finalTagPair(
        source: String, waterFirst: Boolean = false, saved: String? = null, names: Set<String> = tagInputs
    ): Map<Path, String> {
        val prior = guardedTagPair(source, waterFirst, saved)
        fluidWriter()
        java("AmbientTags", ambientWriter)
        val input = finalTagInputs(oneTagPairGate(twoTagRegistrations(source, waterFirst), saved), names)
        val path = java("Register", input)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192BuiltinTagsDatagen, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(listOf(4, 0), dry.passResults.map { it.changeCount }, dry.toString())
        assertEquals(0, dry.totalErrors)
        assertEquals(0, dry.totalSkipped)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val expected = finalTagInputs(prior.getValue(path), names)
        val result = Forge1192DatagenSourcePass.readSources(root)
        assertEquals(prior + (path to expected), result)
        assertEquals(1, expected.lines().count { "event.includeServer()" in it })
        assertEquals(2, expected.lines().count { "gen.addProvider(true, new " in it })
        assertTrue(expected.indexOf("if (") < expected.indexOf("event.getGenerator()"))
        assertTrue("getPackOutput()" !in expected && "getLookupProvider()" !in expected)
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
        return result
    }

    @Test fun finalTypedAndInferredTagInputsGiveTheSameTwoRegistrations() {
        assertEquals(finalTagPair(typedFluid), finalTagPair(inferredPair))
    }

    @Test fun finalTagInputsKeepTheOppositeWriterOrder() {
        assertEquals(finalTagPair(typedFluid, true), finalTagPair(inferredPair, true))
    }

    @Test fun allFourFinalInferencesCanFollowAFinalSavedServerGate() {
        finalTagPair(inferRemaining(inferredPair), saved = "final var")
    }

    @Test fun onlyTheTwoRetiredTagInputsMayBeFinal() {
        assertEquals(guardedTagPair(inferredPair, false),
            finalTagPair(inferredPair, names = setOf("output", "lookup")))
    }

    @Test fun theSurvivingTagLocalsKeepTheirFinalModifiersAfterTheSavedDecision() {
        finalTagPair(typedFluid, true, "boolean", setOf("gen", "files"))
    }

    @Test fun aFinalFutureCanAccompanyAnInferredOutputInTheSameTagPair() {
        finalTagPair(shortFluid, names = setOf("lookup", "gen"))
    }

    @Test fun aFinalTagPairDoesNotConsumeALookupOrOutputWitness() {
        holdTagArm { finalTagInputs(it).replace("gen.addProvider(true, new AmbientTags",
            "java.util.function.Supplier<?> witness = lookup::join;\n            gen.addProvider(true, new AmbientTags") }
        holdTagArm { finalTagInputs(it).replace("gen.addProvider(true, new WaterTags",
            "output.toString();\n            gen.addProvider(true, new WaterTags") }
    }

    @Test fun finalInputsDoNotAdmitAnElseOrASecondDecision() {
        holdTagArm { finalTagInputs(it).replace("        }\n    }", "        } else { event.toString(); }\n    }") }
        holdTagArm { finalTagInputs(it).replace("true, new WaterTags", "event.includeServer(), new WaterTags") }
    }

    @Test fun aFinalTagDeclarationStillRequiresAnUnannotatedSingleInput() {
        holdTagArm { finalTagInputs(it).replace("final DataGenerator", "@Deprecated final DataGenerator") }
        holdTagArm { finalTagInputs(it).replace("event.getExistingFileHelper();",
            "event.getExistingFileHelper(), another = event.getExistingFileHelper();") }
    }

    @Test fun aFinalLookupDeclarationDoesNotEraseAnObservableOverride() {
        for (input in listOf(typedFluid, inferredPair)) {
            java("AmbientTags", ambientWriter)
            observedLookup(finalTagInputs(oneTagPairGate(twoTagRegistrations(input))), measuredEvent)
        }
    }

    @Test fun aPairOfEagerTagWritersCannotBorrowTheFinalArmProof() {
        defaultBuild()
        fluidWriter()
        java("AmbientTags", ambientWriter)
        inferredBlocked(finalTagInputs(twoTagRegistrations(inferredPair)), Forge1192BuiltinTagsDatagen)
    }

    @Test fun aSingleTagWriterCannotBorrowThePairedFinalInputContract() {
        defaultBuild()
        fluidWriter()
        val input = finalTagInputs(wholeServerArm(inferredPair))
        val call = input.lines().single { "gen.addProvider(true," in it }
        inferredBlocked(input.replace(call, "$call\n$call"), Forge1192BuiltinTagsDatagen)
    }

    private val lootInputs = setOf("producer", "pack")

    private fun finalLoot(
        source: String, saved: String? = null, names: Set<String> = lootInputs
    ): Map<Path, String> {
        val original = wholeLoot(source, saved)
        val prior = moveLoot(original)
        ledger()
        val path = java("Register", withFinalInputs(original, names))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192LootModifierDatagen, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount }, dry.toString())
        assertEquals(0, dry.totalErrors)
        assertEquals(0, dry.totalSkipped)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val expected = withFinalInputs(prior.getValue(path), names)
        val result = Forge1192DatagenSourcePass.readSources(root)
        assertEquals(prior + (path to expected), result)
        assertEquals(1, expected.lines().count { "request.includeServer()" in it })
        assertTrue("getPackOutput" !in expected && "PackOutput" !in expected)
        assertTrue("producer.addProvider(true, new Ledger(producer));" in expected)
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
        return result
    }

    @Test fun finalLootInputsKeepTheGeneratorOnTheTrueEdge() {
        val text = finalLoot(lootLauncher).getValue(root.resolve("src/main/java/sample/Register.java"))
        assertTrue("if (request.includeServer()) {\n            final DataGenerator producer = request.getGenerator();" in text)
    }

    @Test fun finalLootRootsAgreeForTypedAndInferredOutputs() {
        assertEquals(finalLoot(lootLauncher), finalLoot(inferredClient(lootLauncher)))
    }

    @Test fun finalLootInputsCanBothBeInferred() {
        val text = finalLoot(inferInputs(inferredClient(lootLauncher), true, false))
        assertTrue("final var producer = request.getGenerator();" in text.getValue(root.resolve("src/main/java/sample/Register.java")))
    }

    @Test fun aFinalLootSampleStaysOutsideTheGuardedInputs() {
        val text = finalLoot(inferInputs(inferredClient(lootLauncher), true, false), "final var")
        assertTrue("final var include = request.includeServer();\n        if (include) {" in
            text.getValue(root.resolve("src/main/java/sample/Register.java")))
    }

    @Test fun removingOnlyAFinalLootOutputDoesNotLeaveADanglingModifier() {
        val launcher = inferredClient(lootLauncher)
        assertEquals(moveLoot(wholeLoot(launcher)), finalLoot(launcher, names = setOf("pack")))
    }

    @Test fun aFinalLootGeneratorDoesNotRequireAFinalOutput() {
        assertEquals(finalLoot(lootLauncher, "boolean"), finalLoot(lootLauncher, "boolean", setOf("producer")))
    }

    @Test fun aFinalLootRootCannotAuthorizeAnotherReader() {
        ledger()
        val source = withFinalInputs(wholeLoot(inferredClient(lootLauncher)), lootInputs)
        inferredBlocked(withReference(source, "java.util.function.Supplier<String> retained = pack::toString;"),
            Forge1192LootModifierDatagen)
    }

    @Test fun finalLootInputsNeverAuthorizeAnElseOrDifferentGate() {
        ledger()
        val source = withFinalInputs(wholeLoot(), lootInputs)
        inferredBlocked(source.replace("\n        }\n", "\n        } else { System.out.println(\"other\"); }\n"),
            Forge1192LootModifierDatagen)
        inferredBlocked(source.replace("request.includeServer()", "request.includeClient()"), Forge1192LootModifierDatagen)
    }

    @Test fun aFinalLootDeclarationRejectsAnnotationsAndExtraVariables() {
        ledger()
        val source = withFinalInputs(wholeLoot(), lootInputs)
        inferredBlocked(source.replace("final PackOutput", "@SuppressWarnings(\"unused\") final PackOutput"),
            Forge1192LootModifierDatagen)
        inferredBlocked(source.replace("getPackOutput();", "getPackOutput(), another = pack;"), Forge1192LootModifierDatagen)
    }

    @Test fun aFinalLootOutputStillNeedsAnExactTokenMatch() {
        ledger()
        val source = withFinalInputs(wholeLoot(inferredClient(lootLauncher)), lootInputs)
        inferredBlocked(source.replace("final var pack =", "final var pack  ="), Forge1192LootModifierDatagen)
    }

    @Test fun anEagerLootRegistrationCannotUseTheGuardedFinalOutputPath() {
        ledger()
        val eager = withFinalInputs(inferredClient(lootLauncher), lootInputs)
        inferredBlocked(eager, Forge1192LootModifierDatagen)
    }

    @Test fun finalLootInputsStillRequireNativeDispatch() {
        java("MeasuredEvent", measuredLootEvent)
        ledger()
        val source = withFinalInputs(wholeLoot(inferredClient(lootLauncher)), lootInputs)
        clientSelectionHeld(source, Forge1192LootModifierDatagen)
    }

    private fun checkedLookup(receiver: String, saved: Boolean, reference: Boolean): String {
        val result = if (reference) "java.util.function.Supplier<?>" else "Object"
        val getter = if (reference) "::getLookupProvider" else ".getLookupProvider()"
        if (saved) return copiedLookup(
            "final var mirror = java.util.Objects.requireNonNull($receiver, () -> \"provider\");",
            "mirror$getter", result)
        return returnLookup("Objects.requireNonNull($receiver, \"provider\")$getter", result)
            .replace("package sample;", "package sample;\nimport java.util.Objects;")
    }

    @Test fun theCheckedEventKeepsItsLookupInvocation() {
        observeOnWriter(checkedLookup("source", false, false), "retained lookup invocation")
    }

    @Test fun theCheckedEventKeepsItsBoundLookupReference() {
        observeOnWriter(checkedLookup("source", false, true), "retained lookup method reference")
    }

    @Test fun aCheckedEventLocalRetainsTheLookupInvocation() {
        observeOnWriter(checkedLookup("source", true, false), "retained lookup invocation")
    }

    @Test fun aCheckedEventLocalRetainsTheBoundReference() {
        observeOnWriter(checkedLookup("source", true, true), "retained lookup method reference")
    }

    @Test fun nestedChecksRetainTheOriginalFutureDiagnostic() {
        val local = "var future = java.util.Objects.requireNonNull(" +
            "java.util.Objects.requireNonNull(source)).getLookupProvider();"
        observeOnWriter(copiedLookup(local, "future"), "retained lookup future")
    }

    @Test fun aCheckedCopyChainCanReachALambda() {
        val text = copiedLookup("var first = (source); var second = java.util.Objects.requireNonNull(first);",
            "() -> java.util.Objects.requireNonNull(second).getLookupProvider()", "java.util.function.Supplier<?>")
        observeOnWriter(text, "retained lookup invocation")
    }

    @Test fun anExplicitEventLocalProvesTheLookupApiNotTheInstance() {
        val copy = "GatherDataEvent saved = java.util.Objects.requireNonNull(source);"
        observeOnWriter(copiedLookup(copy, "saved::getLookupProvider", "java.util.function.Supplier<?>"),
            "retained lookup method reference")
    }

    @Test fun aCheckedProjectObjectKeepsItsOwnGetterAndReference() {
        observeOnWriter(checkedLookup("peer", false, false), null)
        observeOnWriter(checkedLookup("peer", false, true), null)
    }

    @Test fun aCheckedProjectLocalKeepsItsOwnGetterAndReference() {
        observeOnWriter(checkedLookup("peer", true, false), null)
        observeOnWriter(checkedLookup("peer", true, true), null)
    }

    @Test fun aCheckedCastToTheProjectStillSelectsTheProject() {
        val expression = "java.util.Objects.requireNonNull((LookupSource) holder).getLookupProvider()"
        observeOnWriter(copiedLookup("Object holder = peer;", expression), null)
    }

    @Test fun aProjectValueMayLookLikeTheJdkChecker() {
        defaultBuild()
        lookupPeer()
        java("Checks", """
            package sample;
            public class Checks {
                public <T> LookupSource requireNonNull(T input) { return new LookupSource(); }
            }
        """)
        val text = copiedLookup("Checks Objects = new Checks(); var result = Objects.requireNonNull(source);",
            "result.getLookupProvider()").replace("package sample;", "package sample;\nimport java.util.Objects;")
        observerWithoutStockClaim(text)
    }

    @Test fun aLaterCheckedDeclarationDoesNotHideAnEarlierFieldRead() {
        val before = "var result = mirror.getLookupProvider(); var mirror = java.util.Objects.requireNonNull(source);"
        val text = copiedLookup(before, "result").replace("static Object inspect",
            "static LookupSource mirror = new LookupSource();\n    static Object inspect")
        observeOnWriter(text, null)
    }

    @Test fun anAnonymousGetterDoesNotUseTheOuterCheckedLocal() {
        val member = "new Object() { final LookupSource mirror = new LookupSource();" +
            " Object read() { return java.util.Objects.requireNonNull(mirror).getLookupProvider(); } }"
        observeOnWriter(copiedLookup("var mirror = java.util.Objects.requireNonNull(source);", member), null)
    }

    @Test fun theCheckedLookupProofStillRequiresTheActualForgeOwner() {
        defaultBuild()
        lookupPeer()
        val event = root.resolve("src/main/java/net/minecraftforge/data/event/GatherDataEvent.java")
        event.parent.createDirectories()
        event.writeText("package net.minecraftforge.data.event; public class GatherDataEvent {" +
            " public Object getLookupProvider() { return this; } }")
        observerWithoutStockClaim(checkedLookup("source", true, true))
    }

    private fun staticCheckedLookup(receiver: String, saved: Boolean, reference: Boolean): String =
        checkedLookup(receiver, saved, reference)
            .replace("import java.util.Objects;\n", "")
            .replace("java.util.Objects.requireNonNull(", "requireNonNull(")
            .replace("Objects.requireNonNull(", "requireNonNull(")
            .replace("package sample;", "package sample;\nimport static java.util.Objects.requireNonNull;")

    private fun localCheckInsteadOfJdk(reference: Boolean): String {
        val stock = staticCheckedLookup("source", false, reference)
        return stock.substringBeforeLast('}') +
            "    private static LookupSource requireNonNull(GatherDataEvent value, String message) {\n" +
            "        return new LookupSource();\n    }\n}"
    }

    @Test fun theStaticJdkImportCanSupplyTheCheckedEvent() {
        observeOnWriter(staticCheckedLookup("source", false, false), "retained lookup invocation")
    }

    @Test fun theStaticJdkImportCanSupplyABoundLookupReference() {
        observeOnWriter(staticCheckedLookup("source", false, true), "retained lookup method reference")
    }

    @Test fun aStaticCheckSavedWithALazyMessageRetainsTheEvent() {
        observeOnWriter(staticCheckedLookup("source", true, false), "retained lookup invocation")
    }

    @Test fun theCheckedEventReferenceMayUseTheStaticCheckResultLater() {
        observeOnWriter(staticCheckedLookup("source", true, true), "retained lookup method reference")
    }

    @Test fun aStaticCheckDoesNotTurnAPeerIntoAnEvent() {
        observeOnWriter(staticCheckedLookup("peer", false, false), null)
        observeOnWriter(staticCheckedLookup("peer", true, false), null)
    }

    @Test fun aStaticCheckDoesNotChangeAPeerMethodReference() {
        observeOnWriter(staticCheckedLookup("peer", false, true), null)
        observeOnWriter(staticCheckedLookup("peer", true, true), null)
    }

    @Test fun theEnclosingMethodWinsOverTheStaticJdkImport() {
        observeOnWriter(localCheckInsteadOfJdk(false), null)
    }

    @Test fun aBoundReferenceCanUseTheEnclosingCheckerInsteadOfTheJdk() {
        observeOnWriter(localCheckInsteadOfJdk(true), null)
    }

    @Test fun aSingleArgumentStaticCheckCanKeepTheExactFutureReason() {
        val source = copiedLookup("var kept = requireNonNull(source).getLookupProvider();", "kept")
            .replace("package sample;", "package sample;\nimport static java.util.Objects.requireNonNull;")
        observeOnWriter(source, "retained lookup future")
    }

    @Test fun aProjectStaticCheckWithTheSameNameHasNoJdkContract() {
        defaultBuild()
        lookupPeer()
        java("Checks", """
            package sample;
            public final class Checks {
                public static LookupSource requireNonNull(Object input, String message) { return new LookupSource(); }
            }
        """)
        val source = staticCheckedLookup("source", false, false)
        observerWithoutStockClaim(source.replace("java.util.Objects.requireNonNull", "sample.Checks.requireNonNull"))
    }

    @Test fun anInheritedCheckCanTakePrecedenceOverAStaticImport() {
        defaultBuild()
        lookupPeer()
        java("Family", """
            package sample;
            public class Family {
                protected static LookupSource requireNonNull(Object input, String message) { return new LookupSource(); }
            }
        """)
        val source = staticCheckedLookup("source", false, true)
        observerWithoutStockClaim(source.replace("class Observer {", "class Observer extends Family {"))
    }

    @Test fun aStaticCheckDoesNotProveTheOwnerOfASameNamedProjectEvent() {
        defaultBuild()
        lookupPeer()
        val event = root.resolve("src/main/java/net/minecraftforge/data/event/GatherDataEvent.java")
        event.parent.createDirectories()
        event.writeText("package net.minecraftforge.data.event; public class GatherDataEvent {" +
            " public Object getLookupProvider() { return this; } }")
        observerWithoutStockClaim(staticCheckedLookup("source", false, false))
    }

    private val lookupFunction = "java.util.function.Function<GatherDataEvent, ?>"

    @Test fun anUnboundLookupRetainsTheEventApi() {
        observeOnWriter(returnLookup("GatherDataEvent::getLookupProvider", lookupFunction),
            "retained lookup method reference")
    }

    @Test fun anUnboundQualifiedLookupRetainsTheEventApi() {
        observeOnWriter(returnLookup("net.minecraftforge.data.event.GatherDataEvent::getLookupProvider",
            lookupFunction), "retained lookup method reference")
    }

    @Test fun anUnboundLookupCanBeStoredForLater() {
        observeOnWriter(copiedLookup("final $lookupFunction getter = GatherDataEvent::getLookupProvider;",
            "getter"), "retained lookup method reference")
    }

    @Test fun anUnboundLookupCanBeChosenByALambda() {
        observeOnWriter(returnLookup("() -> GatherDataEvent::getLookupProvider",
            "java.util.function.Supplier<$lookupFunction>"), "retained lookup method reference")
    }

    @Test fun discardingTheLookupResultStillNeedsARealTargetMethod() {
        observeOnWriter(returnLookup("GatherDataEvent::getLookupProvider",
            "java.util.function.Consumer<GatherDataEvent>"), "retained lookup method reference")
    }

    @Test fun aPeerReferenceDoesNotNameTheEventType() {
        observeOnWriter(returnLookup("LookupSource::getLookupProvider",
            "java.util.function.Function<LookupSource, ?>"), null)
    }

    @Test fun aQualifiedPeerReferenceDoesNotNameTheEventType() {
        observeOnWriter(returnLookup("sample.LookupSource::getLookupProvider",
            "java.util.function.Function<LookupSource, ?>"), null)
    }

    @Test fun aFieldCanSupplyABoundLookupDespiteTheEventImport() {
        val source = returnLookup("GatherDataEvent::getLookupProvider", "java.util.function.Supplier<?>")
            .replace("class Observer {", "class Observer {\n" +
                "    private static final LookupSource GatherDataEvent = new LookupSource();")
        observeOnWriter(source, null)
    }

    @Test fun aValueCanSupplyABoundLookupDespiteTheEventImport() {
        observeOnWriter(copiedLookup("LookupSource GatherDataEvent = peer;",
            "GatherDataEvent::getLookupProvider", "java.util.function.Supplier<?>"), null)
    }

    @Test fun aFlowVariableCanSupplyABoundLookupDespiteTheEventImport() {
        observeOnWriter(returnLookup("(Object) peer instanceof LookupSource GatherDataEvent" +
            " ? GatherDataEvent::getLookupProvider : peer::getLookupProvider",
            "java.util.function.Supplier<?>"), null)
    }

    @Test fun aLambdaParameterCanSupplyABoundLookupDespiteTheEventImport() {
        observeOnWriter(returnLookup("GatherDataEvent -> GatherDataEvent::getLookupProvider",
            "java.util.function.Function<LookupSource, java.util.function.Supplier<?>>"), null)
    }

    @Test fun evenTheFirstPackageNameCanBeAValueInABoundReference() {
        defaultBuild()
        lookupPeer()
        java("Prefix", """
            package sample;
            final class Prefix {
                final Prefix minecraftforge = this, data = this, event = this;
                final LookupSource GatherDataEvent = new LookupSource();
            }
        """)
        observerWithoutStockClaim(copiedLookup("Prefix net = new Prefix();",
            "net.minecraftforge.data.event.GatherDataEvent::getLookupProvider", "java.util.function.Supplier<?>"))
    }

    @Test fun theProjectCanOwnTheEventTypeNamedInAnUnboundReference() {
        defaultBuild()
        lookupPeer()
        val event = root.resolve("src/main/java/net/minecraftforge/data/event/GatherDataEvent.java")
        event.parent.createDirectories()
        event.writeText("package net.minecraftforge.data.event; public class GatherDataEvent {" +
            " public Object getLookupProvider() { return this; } }")
        observerWithoutStockClaim(returnLookup("GatherDataEvent::getLookupProvider", lookupFunction))
    }

    @Test fun anActualEventValueWithTheTypeNameKeepsItsBoundReference() {
        observeOnWriter(copiedLookup("GatherDataEvent GatherDataEvent = source;",
            "GatherDataEvent::getLookupProvider", "java.util.function.Supplier<?>"),
            "retained lookup method reference")
    }

    private fun oneFinalTagArm(
        source: String, entity: Boolean, keep: Set<String> = setOf("gen", "files"), saved: Boolean = false
    ): Map<Path, String> {
        val prior = moveWholeServerArm(source, entity)
        if (entity) java("AmbientTags", ambientWriter) else fluidWriter()
        fun decorate(text: String): String {
            val marked = finalTagInputs(text, keep)
            return if (saved) marked.replace("if (event.includeServer()) {",
                "final var enabled = event.includeServer();\n        if (enabled) {") else marked
        }
        val launcher = if (entity) ambientLauncher(source) else source
        val file = java("Register", decorate(wholeServerArm(launcher)))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192BuiltinTagsDatagen, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(listOf(2, 0), dry.passResults.map { it.changeCount }, dry.toString())
        assertEquals(0, dry.totalErrors)
        assertEquals(0, dry.totalSkipped)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val expected = decorate(prior.getValue(file))
        val after = Forge1192DatagenSourcePass.readSources(root)
        assertEquals(prior + (file to expected), after)
        assertEquals(1, expected.lines().count { "event.includeServer()" in it })
        assertEquals(1, expected.lines().count { "gen.addProvider(true, new " in it })
        assertTrue(expected.indexOf("if (") < expected.indexOf("event.getGenerator()"))
        assertTrue(expected.indexOf("event.getGenerator()") < expected.indexOf("event.getExistingFileHelper()"))
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
        return after
    }

    @Test fun aSingleEntityWriterKeepsBothFinalSurvivors() {
        assertEquals(oneFinalTagArm(typedFluid, true), oneFinalTagArm(inferredPair, true))
    }

    @Test fun aSingleFluidWriterKeepsBothFinalSurvivors() {
        assertEquals(oneFinalTagArm(typedFluid, false), oneFinalTagArm(inferredPair, false))
    }

    @Test fun anInferredSingleTagWriterCanKeepItsSampledServerDecision() {
        oneFinalTagArm(inferRemaining(inferredPair), false, saved = true)
    }

    @Test fun theFinalRegistrationReceiverAloneCanSurvive() {
        oneFinalTagArm(shortFluid, true, setOf("gen"))
    }

    @Test fun theFinalExistingFileHelperAloneCanSurvive() {
        oneFinalTagArm(shortFluid, false, setOf("files"))
    }

    @Test fun anInferredFinalHelperCanRemainOnTheEntityBranch() {
        oneFinalTagArm(inferRemaining(inferredPair), true, setOf("files"), saved = true)
    }

    @Test fun anInferredFinalReceiverCanRemainOnTheFluidBranch() {
        oneFinalTagArm(inferRemaining(inferredPair), false, setOf("gen"))
    }

    // The exact one-use originals have positive whole-file assertions
    // below. A final local alone cannot authorize a second observer.
    private fun rejectObservedRetirement(names: Set<String>) {
        defaultBuild()
        java("AmbientTags", ambientWriter)
        for (source in listOf(shortFluid, inferredPair, inferRemaining(inferredPair))) {
            val before = wholeServerArm(ambientLauncher(source))
            val marked = finalTagInputs(before, names)
            val observer = if ("output" in names) "output::toString" else "lookup::join"
            val extra = marked.replace("gen.addProvider(true,",
                "java.util.function.Supplier<?> check = $observer;\n            gen.addProvider(true,")
            assertTrue(marked != before && extra != marked)
            inferredBlocked(extra, Forge1192BuiltinTagsDatagen)
        }
    }

    @Test fun finalSurvivorsDoNotAuthorizeAFinalPackOutput() {
        rejectObservedRetirement(setOf("gen", "output"))
    }

    @Test fun finalSurvivorsDoNotAuthorizeAFinalLookup() {
        rejectObservedRetirement(setOf("files", "lookup"))
    }

    @Test fun aFinalReceiverDoesNotPermitAResidualLookupRead() {
        rejectWholeArm { source ->
            listOf(finalTagInputs(source, setOf("gen")).replace("gen.addProvider(true,",
                "java.util.function.Supplier<?> reader = lookup::join;\n            gen.addProvider(true,"))
        }
    }

    @Test fun aFinalHelperDoesNotAuthorizeAnElseOrASecondConditionRead() {
        rejectWholeArm { source ->
            val input = finalTagInputs(source, setOf("files"))
            listOf(input.replace("        }\n    }", "        } else { event.toString(); }\n    }"),
                input.replace("gen.addProvider(true,", "gen.addProvider(event.includeServer(),"))
        }
    }

    @Test fun aSingleTagWriterCannotRetireAnnotatedOrCombinedFinalInputs() {
        rejectWholeArm { source ->
            val input = finalTagInputs(source, setOf("gen", "files"))
            listOf(input.replace("final DataGenerator", "@Deprecated final DataGenerator"),
                input.replace("event.getExistingFileHelper();", "event.getExistingFileHelper(), copy = files;"))
        }
    }

    @Test fun keepingTheFinalHelperStillRequiresItsEventOwner() {
        rejectWholeArm { source ->
            listOf(finalTagInputs(source, setOf("files")).replace("event.getExistingFileHelper();", "null;"))
        }
    }

    @Test fun aSingleFinalTagInputStillRequiresTheServerArm() {
        rejectWholeArm { source ->
            listOf(finalTagInputs(source, setOf("gen")).replace("event.includeServer()", "event.includeClient()"))
        }
    }

    private fun receiverChoice(name: String, stored: Boolean, reference: Boolean): String {
        val choice = "(source.includeServer() ? $name : other)"
        val declaration = "final var other = $name;" + if (stored) "\n        var selected = $choice;" else ""
        val scope = if (stored) "selected" else choice
        return if (reference) copiedLookup(declaration, "$scope::getLookupProvider", "java.util.function.Supplier<?>")
        else copiedLookup(declaration, "$scope.getLookupProvider()")
    }

    @Test fun selectingTheEventStillNamesItsLookupMethod() {
        observeOnWriter(receiverChoice("source", false, false), "retained lookup invocation")
    }

    @Test fun selectingTheEventCanFeedABoundLookupReference() {
        observeOnWriter(receiverChoice("source", false, true), "retained lookup method reference")
    }

    @Test fun anInferredSelectionStillExposesTheEventLookup() {
        observeOnWriter(receiverChoice("source", true, false), "retained lookup invocation")
    }

    @Test fun anInferredSelectionRetainsTheBoundEventGetter() {
        observeOnWriter(receiverChoice("source", true, true), "retained lookup method reference")
    }

    @Test fun bothAlternativesCanComeFromEarlierEventLocals() {
        observeOnWriter(copiedLookup("final GatherDataEvent left = source; var right = left;",
            "(source.includeClient() ? right : left).getLookupProvider()"), "retained lookup invocation")
    }

    @Test fun aCheckedEventAndACastBothProveTheReceiver() {
        observeOnWriter(returnLookup("(source.includeServer() ? java.util.Objects.requireNonNull(source)" +
            " : (GatherDataEvent) (Object) source)::getLookupProvider", "java.util.function.Supplier<?>"),
            "retained lookup method reference")
    }

    @Test fun aCopyOfAnEventSelectionKeepsItsApiInALambda() {
        observeOnWriter(copiedLookup("var event = source; var saved = source.includeServer() ? source : event;" +
            " final var relay = saved;", "() -> relay.getLookupProvider()", "java.util.function.Supplier<?>"),
            "retained lookup invocation")
    }

    @Test fun theEventPredicateDoesNotProveAProjectReceiver() {
        observeOnWriter(receiverChoice("peer", false, false), null)
    }

    @Test fun theEventPredicateDoesNotOwnABoundProjectReference() {
        observeOnWriter(receiverChoice("peer", false, true), null)
    }

    @Test fun theInferredSelectionCanStillHaveAProjectOwner() {
        observeOnWriter(receiverChoice("peer", true, false), null)
    }

    @Test fun aStoredProjectSelectionRetainsItsOwnReference() {
        observeOnWriter(receiverChoice("peer", true, true), null)
    }

    @Test fun aProjectCastInEachAlternativeDoesNotNameTheEventApi() {
        observeOnWriter(returnLookup("(source.includeServer() ? (LookupSource) (Object) peer" +
            " : (LookupSource) (Object) peer).getLookupProvider()"), null)
    }

    @Test fun selectingThroughAFactoryIsNotProofOfAnEventOwner() {
        val source = returnLookup("(source.includeServer() ? copy(source) : copy(source)).getLookupProvider()")
            .replace("static Object inspect", "static LookupSource copy(Object value) { return new LookupSource(); }\n" +
                "    static Object inspect")
        observeOnWriter(source, null)
    }

    @Test fun aProjectDeclaringTheFullEventPathOwnsBothAlternatives() {
        defaultBuild()
        lookupPeer()
        val event = root.resolve("src/main/java/net/minecraftforge/data/event/GatherDataEvent.java")
        event.parent.createDirectories()
        event.writeText("package net.minecraftforge.data.event; public class GatherDataEvent {" +
            " public boolean includeServer() { return true; } public Object getLookupProvider() { return this; } }")
        observerWithoutStockClaim(receiverChoice("source", true, true))
    }

    @Test fun aTypedTagOutputCanBeFinalAlongsideItsGenerator() {
        oneFinalTagArm(typedFluid, true, setOf("gen", "output"))
    }

    @Test fun aTypedTagLookupCanBeFinalAlongsideItsFileHelper() {
        oneFinalTagArm(typedFluid, true, setOf("files", "lookup"))
    }

    @Test fun retiringBothExplicitInputsKeepsTheExactSingleEntityWriter() {
        assertEquals(oneFinalTagArm(typedFluid, true), oneFinalTagArm(typedFluid, true, tagInputs))
    }

    @Test fun retiringBothExplicitInputsKeepsTheSampledFluidWriter() {
        assertEquals(oneFinalTagArm(typedFluid, false, saved = true),
            oneFinalTagArm(typedFluid, false, tagInputs, saved = true))
    }

    @Test fun theSingleFluidWriterCanRetireOnlyAFinalOutput() {
        oneFinalTagArm(typedFluid, false, setOf("output"))
    }

    @Test fun theSingleFluidWriterCanRetireOnlyAFinalLookup() {
        oneFinalTagArm(typedFluid, false, setOf("lookup"))
    }

    @Test fun explicitRetirementDoesNotRequireTheSurvivorsToBeFinal() {
        oneFinalTagArm(typedFluid, true, setOf("lookup", "output"))
    }

    @Test fun aSingleWriterCannotDropAnnotatedTypedSlots() {
        rejectWholeArm { source ->
            listOf(" output = ", " lookup = ").map { name ->
                finalTagInputs(source).lines().joinToString("\n") {
                    if (name in it) it.replace("final ", "@Deprecated final ") else it
                }
            }
        }
    }

    @Test fun typedRetirementStillRejectsCompoundDeclarations() {
        defaultBuild()
        java("AmbientTags", ambientWriter)
        val input = finalTagInputs(wholeServerArm(ambientLauncher(typedFluid)))
        inferredBlocked(input.replace("gen.getPackOutput();", "gen.getPackOutput(), second = output;"),
            Forge1192BuiltinTagsDatagen)
        inferredBlocked(input.replace("event.getLookupProvider();", "event.getLookupProvider(), second = lookup;"),
            Forge1192BuiltinTagsDatagen)
    }

    @Test fun typedRetirementCannotClearASecondLookupRead() {
        rejectWholeArm { source ->
            listOf(finalTagInputs(source).replace("gen.addProvider(true,",
                "java.util.function.Supplier<?> retained = lookup::join;\n            gen.addProvider(true,"))
        }
    }

    @Test fun aTypedFinalSlotCannotBypassTheActualGetter() {
        rejectWholeArm { source ->
            val input = finalTagInputs(source)
            listOf(input.replace("gen.getPackOutput();", "java.util.Objects.requireNonNull(gen).getPackOutput();"),
                input.replace("event.getLookupProvider();", "java.util.Objects.requireNonNull(event).getLookupProvider();"))
        }
    }

    @Test fun finalTypedSlotsDoNotAuthorizeAnAlternativeRegistrationPath() {
        rejectWholeArm { source ->
            val input = finalTagInputs(source)
            listOf(input.replace("        }\n    }", "        } else { event.toString(); }\n    }"),
                input.replace("gen.addProvider(true,", "gen.addProvider(event.includeServer(),"))
        }
    }

    private val eventCopies = "final var left = event; final var right = left;"
    private val acquireSelected = "$generatorChoice.getGenerator()"
    private val saveEvent = "final var branch = $generatorChoice;"
    private val acquireSaved = "branch.getGenerator()"

    @Test fun aGeneratorFromASelectedEventRetainsTheStockInvocation() {
        heldQualifiedObservation("$eventCopies ${checkedInvocation(acquireSelected)}", false)
    }

    @Test fun aGeneratorFromASelectedEventRetainsTheStockReference() {
        heldQualifiedObservation("$eventCopies ${checkedBoundReference(acquireSelected)}", true)
    }

    @Test fun aSelectedEventLocalCannotHideASecondGeneratorRead() {
        heldQualifiedObservation("$eventCopies $saveEvent ${checkedInvocation(acquireSaved)}", false)
    }

    @Test fun aSelectedEventLocalCannotHideABoundGeneratorRead() {
        heldQualifiedObservation("$eventCopies $saveEvent ${checkedBoundReference(acquireSaved)}", true)
    }

    @Test fun aCopyOfASelectedEventStillAcquiresAStockGenerator() {
        val reads = "var chosen = branch; var mirror = chosen.getGenerator(); $aliasRead"
        heldQualifiedObservation("$eventCopies $saveEvent $reads", false)
    }

    @Test fun aCopyOfTheAcquiredGeneratorStillBindsTheStockReference() {
        val reads = "var producer = $acquireSelected; var mirror = producer; $aliasRef"
        heldQualifiedObservation("$eventCopies $reads", true)
    }

    @Test fun aCheckedEventChoiceRetainsTheGeneratorCall() {
        val checked = "java.util.Objects.requireNonNull($generatorChoice).getGenerator()"
        heldQualifiedObservation("$eventCopies ${checkedInvocation(checked)}", false)
    }

    @Test fun checkedEventOperandsRetainTheBoundGeneratorRead() {
        val receiver = "(event.includeServer() ? Objects.requireNonNull(left) : right).getGenerator()"
        heldQualifiedObservation("$eventCopies ${checkedBoundReference(receiver)}", true, importedObjects = true)
    }

    @Test fun typedEventChoicesDoNotHaveToProveTheSameEventIdentity() {
        val cast = "(net.minecraftforge.data.event.GatherDataEvent) candidate"
        val receiver = "(event.includeClient() ? (GatherDataEvent) candidate : $cast).getGenerator()"
        heldQualifiedObservation("Object candidate = event; ${checkedInvocation(receiver)}", false)
    }

    @Test fun aDeferredReadAlsoSeesTheSelectedEventApi() {
        val body = checkedBoundReference(acquireSaved)
        heldQualifiedObservation("$eventCopies $saveEvent Runnable later = () -> { $body };", true)
    }

    private fun observedProjectEvents(): String {
        projectGeneratorChoices()
        java("ObservedEvent", """
            package sample;
            public final class ObservedEvent {
                public int reads;
                public sample.shadow.DataGenerator getGenerator() {
                    reads++;
                    return new sample.shadow.DataGenerator();
                }
            }
        """)
        return "final var left = new ObservedEvent(); final var right = new ObservedEvent();"
    }

    private fun checkSelectedAcquisition(observation: String) {
        checkInlineVersionMap(withQualifiedObservation(argumentMetadata(), observation))
        assertTrue(observation in root.resolve("src/main/java/sample/Register.java").readText())
    }

    @Test fun choosingAProjectEventDoesNotBanItsGeneratorCalls() {
        checkSelectedAcquisition("${observedProjectEvents()} ${checkedInvocation(acquireSelected)}")
    }

    @Test fun choosingAProjectEventDoesNotBanItsBoundGeneratorReads() {
        checkSelectedAcquisition("${observedProjectEvents()} ${checkedBoundReference(acquireSelected)}")
    }

    @Test fun acquiringFromAStoredProjectChoicePreservesBothObservations() {
        val reads = "${checkedInvocation(acquireSaved)} ${checkedBoundReference(acquireSaved)}"
        checkSelectedAcquisition("${observedProjectEvents()} $saveEvent $reads")
    }

    @Test fun selectingAStockEventDoesNotBanOtherGeneratorMembers() {
        val reads = "${checkedInvocation(acquireSelected)} ${checkedBoundReference(acquireSelected)}"
        checkSelectedAcquisition("$eventCopies $reads".replace("getPackOutput", "toString"))
    }

    @Test fun aSingleClosedFluidWriterCanRetireBothFinalInferences() {
        assertEquals(oneFinalTagArm(inferredPair, false), oneFinalTagArm(inferredPair, false, tagInputs))
    }

    @Test fun anEntityWriterCanRetireAnInferredOutputBesideTheFinalGenerator() {
        for (input in listOf(shortFluid, inferredPair, inferRemaining(inferredPair)))
            oneFinalTagArm(input, true, setOf("gen", "output"))
    }

    @Test fun anEntityWriterCanRetireItsFinalFutureBesideTheFinalHelper() {
        for (input in listOf(shortFluid, inferredPair, inferRemaining(inferredPair)))
            oneFinalTagArm(input, true, setOf("files", "lookup"))
    }

    @Test fun inferredRetirementAgreesWithTheExplicitSingleEntityResult() {
        assertEquals(oneFinalTagArm(typedFluid, true, tagInputs),
            oneFinalTagArm(inferredPair, true, tagInputs))
    }

    @Test fun onlyTheInferredOutputCanBeFinalUnderAnExplicitFuture() {
        oneFinalTagArm(shortFluid, false, setOf("output"))
    }

    @Test fun aSingleFluidWriterCanRetireOnlyAFinalInferredFuture() {
        oneFinalTagArm(inferredPair, false, setOf("lookup"))
    }

    @Test fun allInferredFinalInputsStayBehindASingleStoredServerDecision() {
        val input = inferRemaining(inferredPair)
        assertEquals(oneFinalTagArm(input, false, saved = true),
            oneFinalTagArm(input, false, tagInputs, saved = true))
    }

    @Test fun finalInferredTagsRequireTheSameUnambiguousImports() {
        defaultBuild()
        fluidWriter()
        val input = finalTagInputs(wholeServerArm(inferredPair))
        for (owner in listOf("java.util.concurrent.CompletableFuture", "net.minecraft.core.HolderLookup",
            "net.minecraft.data.PackOutput")) {
            inferredBlocked(input.replace("package sample;", "package sample;\nimport $owner;"),
                Forge1192BuiltinTagsDatagen)
        }
    }

    @Test fun neitherInferredFinalDeclarationMayLoseAnAnnotation() {
        defaultBuild()
        fluidWriter()
        val input = finalTagInputs(wholeServerArm(inferredPair))
        for (name in listOf("lookup", "output")) {
            val decorated = input.replace("final var $name", "@Deprecated final var $name")
            assertTrue(decorated != input)
            inferredBlocked(decorated, Forge1192BuiltinTagsDatagen)
        }
    }

    @Test fun retiringAnInferredFinalSlotCannotDiscardAComment() {
        defaultBuild()
        fluidWriter()
        val input = finalTagInputs(wholeServerArm(inferredPair))
        for (name in listOf("lookup", "output")) {
            val decorated = input.replace("final var $name", "final /* retain */ var $name")
            assertTrue(decorated != input)
            inferredBlocked(decorated, Forge1192BuiltinTagsDatagen)
        }
    }

    @Test fun aFinalLookupFromTheInferredArmStillChecksVirtualDispatch() {
        observedLookup(finalTagInputs(wholeServerArm(inferredPair)), measuredEvent)
    }

    @Test fun finalInferredSlotsDoNotAllowAnotherDecisionOrAnElse() {
        defaultBuild()
        fluidWriter()
        val input = finalTagInputs(wholeServerArm(inferredPair))
        inferredBlocked(input.replace("gen.addProvider(true,", "gen.addProvider(event.includeServer(),"),
            Forge1192BuiltinTagsDatagen)
        inferredBlocked(input.replace("        }\n    }", "        } else { event.toString(); }\n    }"),
            Forge1192BuiltinTagsDatagen)
    }

    @Test fun aFinalInferredPairIsNotProofOfAGuardedRegistration() {
        defaultBuild()
        fluidWriter()
        inferredBlocked(finalTagInputs(inferredPair), Forge1192BuiltinTagsDatagen)
    }

    @Test fun finalInferredDeclarationsStillRequireBothOriginalReceivers() {
        defaultBuild()
        fluidWriter()
        val input = finalTagInputs(wholeServerArm(inferredPair))
        inferredBlocked(input.replace("gen.getPackOutput()", "event.getGenerator().getPackOutput()"),
            Forge1192BuiltinTagsDatagen)
        inferredBlocked(input.replace("event.getLookupProvider()", "java.util.Objects.requireNonNull(event).getLookupProvider()"),
            Forge1192BuiltinTagsDatagen)
    }

    private fun comparedServerTag(
        source: String, predicate: String, entity: Boolean, paired: Boolean = false, saved: String? = null
    ) {
        val control = if (paired) guardedTagPair(source, true) else moveWholeServerArm(source, entity)
        if (entity || paired) java("AmbientTags", ambientWriter)
        if (!entity || paired) fluidWriter()
        val launcher = if (paired) oneTagPairGate(twoTagRegistrations(source, true))
            else wholeServerArm(if (entity) ambientLauncher(source) else source)
        fun compared(text: String) = if (saved == null) {
            text.replace("if (event.includeServer())", "if ($predicate)")
        } else {
            sampledServer(text, saved).replace("if (active)", "if ($predicate)")
        }
        val file = java("Register", compared(launcher))
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192BuiltinTagsDatagen, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(listOf(if (paired) 4 else 2, 0), dry.passResults.map { it.changeCount }, dry.toString())
        assertEquals(0, dry.totalErrors)
        assertEquals(0, dry.totalSkipped)
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        val expected = compared(control.getValue(file))
        assertEquals(1, expected.lines().count { "event.includeServer()" in it })
        assertTrue(expected.indexOf("if ($predicate)") in 0 until expected.indexOf("event.getGenerator()"))
        assertEquals(control + (file to expected), Forge1192DatagenSourcePass.readSources(root))
        assertEquals(0, Pipeline(passes, dryRun = true).run(root).totalChanges)
    }

    @Test fun groupedEventConditionKeepsEveryDelimiterInTheEntityArm() {
        comparedServerTag(typedFluid, "(((event.includeServer())))", true)
    }

    @Test fun explicitTrueComparisonStillEvaluatesTheEventOnce() {
        comparedServerTag(inferredPair, "event.includeServer() == true", true)
    }

    @Test fun literalFirstComparisonKeepsTheOriginalFluidGuardComment() {
        comparedServerTag(typedFluid, "true /* server */ == (event.includeServer())", false)
    }

    @Test fun comparisonAgainstFalseKeepsTheEntireFluidArm() {
        comparedServerTag(inferredPair, "event.includeServer()!=false", false)
    }

    @Test fun oneComparedConditionCanControlBothTagWriters() {
        comparedServerTag(inferredPair, "((false) != (event.includeServer()))", true, paired = true)
    }

    @Test fun aComparedLedgerConditionCanStartWithTheFalseLiteral() {
        moveLoot(wholeLoot().replace("request.includeServer()", "(false) != request.includeServer()"))
    }

    @Test fun aComparedLedgerRetainsItsNestedPredicateAndBothVarSlots() {
        val launcher = inferInputs(inferredClient(lootLauncher), true, false)
        moveLoot(wholeLoot(launcher).replace("request.includeServer()", "((request.includeServer()) == (true))"))
    }

    @Test fun invertedComparisonsDoNotAuthorizeAnEntityWriter() {
        rejectWholeArm { text ->
            listOf("false == event.includeServer()", "event.includeServer() != (true)").map {
                text.replace("event.includeServer()", it)
            }
        }
    }

    @Test fun aBooleanFieldIsNotThePrimitiveGuardLiteral() {
        rejectWholeArm { listOf(it.replace("event.includeServer()", "event.includeServer() == Boolean.TRUE")) }
    }

    @Test fun aSecondEventReadIsNotDiscardedAsAConstant() {
        rejectWholeArm { listOf(it.replace("event.includeServer()", "event.includeServer() == event.includeClient()")) }
    }

    @Test fun comparingAnotherEventOrSelectorDoesNotProveTheServerEdge() {
        rejectWholeArm { text ->
            listOf("other.includeServer() == true", "true == event.includeClient()").map {
                text.replace("event.includeServer()", it)
            }
        }
    }

    @Test fun aCompoundLedgerConditionCannotBorrowTheLiteralProof() {
        ledger()
        val old = wholeLoot()
        val condition = "request.includeServer() && request.includeClient()"
        inferredBlocked(old.replace("request.includeServer()", condition), Forge1192LootModifierDatagen)
    }

    @Test fun aComparedGuardStillRejectsAnyAlternateBranch() {
        ledger()
        val input = wholeLoot().replace("request.includeServer()", "true == request.includeServer()")
            .replace("\n        }\n", "\n        } else { System.out.println(\"other\"); }\n")
        inferredBlocked(input, Forge1192LootModifierDatagen)
    }

    @Test fun aComparedArmStillNeedsUnconditionalRegistrations() {
        holdTagArm { text ->
            text.replace("event.includeServer()", "event.includeServer() == true")
                .replaceFirst("gen.addProvider(true,", "gen.addProvider(false,")
        }
    }

    @Test fun aComparedArmCannotConcealAnObservedLookup() {
        val input = wholeServerArm(inferredPair).replace("event.includeServer()", "event.includeServer() == true")
        observedLookup(input, measuredEvent)
    }

    @Test fun literalComparisonCannotConsumeAnAdditionalLedgerOutputReader() {
        ledger()
        val text = wholeLoot(inferredClient(lootLauncher)).replace("request.includeServer()", "false != request.includeServer()")
        val other = "java.util.function.Supplier<String> retained = pack::toString;"
        inferredBlocked(withReference(text, other), Forge1192LootModifierDatagen)
    }

    @Test fun groupedPrimitiveKeepsItsDecisionAheadOfTheTagInputs() {
        comparedServerTag(typedFluid, "((active))", true, saved = "boolean")
    }

    @Test fun comparisonOfASingleSavedReadDoesNotSampleTheEventAgain() {
        comparedServerTag(inferredPair, "(true) == (active)", false, saved = "final var")
    }

    @Test fun anInferredFluidArmCanTestItsSampleAgainstFalse() {
        comparedServerTag(inferRemaining(inferredPair), "((active)) != false", false, saved = "final var")
    }

    @Test fun comparedPrimitiveCanGuardBothTagWritersInOriginalOrder() {
        comparedServerTag(inferredPair, "false != /* keep */ active", true, paired = true, saved = "final boolean")
    }

    private fun comparedLedger(condition: String, slot: String = "final var"): String {
        val input = inferInputs(inferredClient(lootLauncher), true, false)
        return wholeLoot(input, slot).replace("if (include)", "if ($condition)")
    }

    @Test fun aComparedLedgerBooleanIsNotReplacedByAFreshGetter() {
        moveLoot(comparedLedger("include == true", "boolean"))
    }

    @Test fun aLedgerMayTestItsFinalSampleOnTheRight() {
        moveLoot(comparedLedger("false != include"))
    }

    @Test fun ledgerGroupingKeepsTheOriginalSelectorType() {
        moveLoot(comparedLedger("((include))", "var"))
    }

    @Test fun aComparedDecisionStillNeedsAUniqueRead() {
        ledger()
        val pass = Forge1192LootModifierDatagen
        inferredBlocked(comparedLedger("include && include"), pass)
        inferredBlocked(comparedLedger("include == true")
            .replace("addProvider(true,", "addProvider(include,"), pass)
    }

    @Test fun aWrappedSampleMustStillBePrimitive() {
        ledger()
        inferredBlocked(comparedLedger("include == true", "Boolean"), Forge1192LootModifierDatagen)
    }

    @Test fun aComparedSampleMayNotBeNegatedOrCombined() {
        rejectWholeArm { source ->
            listOf("false == active", "active != true", "!active", "active || event.includeClient()").map {
                sampledServer(source).replace("if (active)", "if ($it)")
            }
        }
    }

    @Test fun aComparedLocalNeedsTheExactServerGetter() {
        ledger()
        val input = comparedLedger("(include) == true")
        inferredBlocked(input.replace("request.includeServer()", "request.includeClient()"),
            Forge1192LootModifierDatagen)
    }

    @Test fun aComparedSampleCannotBeReassignedOrReread() {
        rejectWholeArm { source ->
            val saved = sampledServer(source, "boolean")
            listOf("active = false;", "boolean copy = active;").map {
                saved.replace("if (active)", "$it\n        if (active == true)")
            }
        }
    }

    @Test fun aComparedDeclarationDoesNotOverrideTheLookupDispatchProof() {
        val arm = sampledServer(wholeServerArm(inferredPair)).replace("if (active)", "if (true == active)")
        observedLookup(arm, measuredEvent)
    }

    @Test fun aComparedLedgerDecisionCannotConsumeAnElseBranch() {
        ledger()
        val input = comparedLedger("false != (include)")
            .replace("\n        }\n", "\n        } else { System.out.println(\"alternate\"); }\n")
        inferredBlocked(input, Forge1192LootModifierDatagen)
    }

    private val selectedOrNull = "(event != null ? right : (null))"
    private val storedMaybeEvent = "final var branch = (event == null ? null : right);"

    @Test fun aNullLiteralDoesNotHideTheOtherGeneratorsInvocation() {
        heldQualifiedObservation("$twoGenerators ${checkedInvocation(selectedOrNull)}", false)
    }

    @Test fun aGroupedNullDoesNotHideTheBoundGeneratorMethod() {
        heldQualifiedObservation("$twoGenerators ${checkedBoundReference(selectedOrNull)}", true)
    }

    @Test fun aGeneratorMayAlsoFollowTheNullArm() {
        val value = "(event == null ? ((null)) : event.getGenerator())"
        heldQualifiedObservation(checkedInvocation(value), false)
    }

    @Test fun anInferredLocalStillHasTheNonNullOperandType() {
        heldQualifiedObservation("$twoGenerators final var mirror = $selectedOrNull; $aliasRef", true)
    }

    @Test fun theNullTypeCannotEraseAReacquiredGeneratorMethod() {
        heldQualifiedObservation("$eventCopies $storedMaybeEvent ${checkedInvocation(acquireSaved)}", false)
    }

    @Test fun theStoredEventAndNullPairStillBindsAStockReference() {
        heldQualifiedObservation("$eventCopies $storedMaybeEvent ${checkedBoundReference(acquireSaved)}", true)
    }

    @Test fun aCheckedGeneratorAndNullRetainTheObservedMethod() {
        val choice = "(event == null ? null : java.util.Objects.requireNonNull(gen))"
        heldQualifiedObservation(checkedBoundReference(choice), true)
    }

    @Test fun theNullTypeDoesNotTurnAProjectGeneratorIntoAStockOwner() {
        checkSelectedAcquisition("${projectGeneratorChoices()} ${checkedInvocation(selectedOrNull)}")
    }

    @Test fun theProjectGeneratorMayStillSupplyItsOwnBoundReference() {
        checkSelectedAcquisition("${projectGeneratorChoices()} ${checkedBoundReference(selectedOrNull)}")
    }

    @Test fun aNullableProjectEventKeepsTheIndependentGeneratorCall() {
        checkSelectedAcquisition("${observedProjectEvents()} $storedMaybeEvent ${checkedInvocation(acquireSaved)}")
    }

    @Test fun aNullableProjectEventKeepsTheIndependentMethodReference() {
        checkSelectedAcquisition("${observedProjectEvents()} $storedMaybeEvent ${checkedBoundReference(acquireSaved)}")
    }

    @Test fun aNullableStockChoiceDoesNotBanOtherMethods() {
        val read = checkedInvocation(selectedOrNull).replace("getPackOutput", "toString")
        checkSelectedAcquisition("$twoGenerators $read")
    }

    private fun nullableLookupChoice(owner: String, stored: Boolean, reference: Boolean): String {
        val source = receiverChoice(owner, stored, reference)
        val test = if (stored) "(source == null ? null : other)" else "(source != null ? other : (null))"
        return source.replace("(source.includeServer() ? $owner : other)", test)
            .replace("LookupSource peer =", "if (source == null) return null;\n        LookupSource peer =")
    }

    @Test fun theDirectLookupReceiverCanBePairedWithANullLiteral() {
        observeOnWriter(nullableLookupChoice("source", false, false), "retained lookup invocation")
    }

    @Test fun theStoredLookupReferenceRetainsTheNonNullArmType() {
        observeOnWriter(nullableLookupChoice("source", true, true), "retained lookup method reference")
    }

    @Test fun aNullableProjectValueKeepsItsOwnLookupInvocation() {
        observeOnWriter(nullableLookupChoice("peer", false, false), null)
    }

    @Test fun aNullableProjectValueKeepsItsOwnLookupReference() {
        observeOnWriter(nullableLookupChoice("peer", true, true), null)
    }

    @Test fun theFullEventPathMayStillBelongToTheProjectOnANullableEdge() {
        defaultBuild()
        lookupPeer()
        val event = root.resolve("src/main/java/net/minecraftforge/data/event/GatherDataEvent.java")
        event.parent.createDirectories()
        event.writeText("package net.minecraftforge.data.event; public class GatherDataEvent {" +
            " public Object getLookupProvider() { return this; } }")
        observerWithoutStockClaim(nullableLookupChoice("source", true, true))
    }

    @Test fun aProjectFactoryPairedWithNullDoesNotBecomeAnEventGetter() {
        val text = returnLookup("(source != null ? copy(source) : null).getLookupProvider()")
            .replace("static Object inspect", "static LookupSource copy(Object value) { return new LookupSource(); }\n" +
                "    static Object inspect")
        observeOnWriter(text, null)
    }

    @Test fun groupedClientGateKeepsTheOriginalTranslationOrder() {
        scopedClientMoves(true, "((request.includeClient()))")
    }

    @Test fun translationRunsInsideTheUnchangedClientTruthComparison() {
        scopedClientMoves(true, "request.includeClient() == true")
    }

    @Test fun translationRetainsAReversedNegativeComparison() {
        scopedClientMoves(true, "(false) != request.includeClient()")
    }

    @Test fun aGroupedClientComparisonStillPrecedesEverySoundGetter() {
        scopedClientMoves(false, "((request.includeClient()) == (true))")
    }

    @Test fun aLeftHandClientConstantDoesNotMoveASoundConstructor() {
        scopedClientMoves(false, "true == (request.includeClient())")
    }

    @Test fun aClientSoundDecisionAndItsCommentAreNotNormalized() {
        scopedClientMoves(false, "request.includeClient() /* only on clients */ != false")
    }

    private fun holdClientPredicate(language: Boolean, change: (String) -> String) {
        val original = if (language) nativeClientProvider(true).second else {
            chimes()
            soundLauncher
        }
        val pass = if (language) Forge1192ModelProvidersDatagen else Forge1192SoundDefinitionsDatagen
        val block = scopedClient(original)
        val variant = change(block)
        check(variant != block)
        for (text in listOf(variant, inferredClient(variant))) inferredBlocked(text, pass)
    }

    @Test fun aClientSelectorOnTheWrongEdgeKeepsTheWholeTranslation() {
        holdClientPredicate(true) { it.replace("request.includeClient()", "false == request.includeClient()") }
    }

    @Test fun aComparisonIsNotProofOfACompoundSoundCondition() {
        holdClientPredicate(false) {
            it.replace("request.includeClient()", "request.includeClient() == true && request.includeServer()")
        }
    }

    @Test fun aBooleanComparisonCannotSelectAServerArmForLocalizedResources() {
        holdClientPredicate(true) { it.replace("request.includeClient()", "true == request.includeServer()") }
    }

    @Test fun aNonLiteralComparisonDoesNotProveSoundSelection() {
        holdClientPredicate(false) { it.replace("request.includeClient()", "request.includeClient() == Boolean.TRUE") }
    }

    @Test fun aTranslationComparisonCannotHideAnElseBody() {
        holdClientPredicate(true) {
            it.replace("request.includeClient()", "request.includeClient() != false")
                .replace("        }\n", "        } else { request.toString(); }\n")
        }
    }

    @Test fun anExtraPackReferenceKeepsTheEntireComparedSoundArm() {
        holdClientPredicate(false) {
            it.replace("request.includeClient()", "true == request.includeClient()")
                .replace("producer.addProvider", "pack.toString();\n            producer.addProvider")
        }
    }

    @Test fun aComparedClientConditionDoesNotCertifyTheRegistrationFlag() {
        holdClientPredicate(true) {
            it.replace("request.includeClient()", "request.includeClient() == true")
                .replace("addProvider(true,", "addProvider(false,")
        }
    }

    @Test fun soundComparisonDoesNotAuthorizeADifferentHelper() {
        holdClientPredicate(false) {
            it.replace("request.includeClient()", "request.includeClient() != false")
                .replace("Chimes(pack, assets)", "Chimes(pack, request.getExistingFileHelper())")
        }
    }

    private fun legacyClientBuild(extra: String = "", crlf: Boolean = false): Path {
        defaultBuild()
        val build = root.resolve("build.gradle")
        val prefix = """
            buildscript {
                repositories {
                    maven { url = 'https://maven.minecraftforge.net' }
                    mavenCentral()
                }
                dependencies {
                    classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+', changing: true
                }
            }
        """.trimIndent() + "\n\n"
        val source = prefix + build.readText() + extra
        build.writeText(if (crlf) source.replace("\n", "\r\n") else source)
        root.resolve("gradle.properties").writeText("minecraft_version=1.20.1\nforge_version=47.3.0\n" +
            "mapping_channel=official\nmapping_version=1.20.1\n")
        val wrapper = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        wrapper.parent.createDirectories()
        wrapper.writeText("distributionUrl=https\\://services.gradle.org/distributions/gradle-8.1.1-bin.zip\n")
        return build
    }

    private fun compareClientBuild(modelEdits: Int, soundEdits: Int, crlf: Boolean = false) {
        val build = legacyClientBuild(crlf = crlf)
        val inputs = listOf(build, root.resolve("gradle.properties"),
            root.resolve("gradle/wrapper/gradle-wrapper.properties")).associateWith { it.readText() }
        val before = Forge1192DatagenSourcePass.readSources(root)
        val passes = listOf(Forge1192GradlePins, Forge1192ModelProvidersDatagen,
            Forge1192SoundDefinitionsDatagen, Forge1192PackMetadata, Forge1192DataProviders)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(0, dry.totalErrors, dry.toString())
        assertEquals(0, dry.totalSkipped)
        assertEquals(listOf(modelEdits, soundEdits, 0, 0), dry.passResults.drop(1).map { it.changeCount })
        assertEquals(1, dry.passResults.first().changes.count { it.ruleId == "forge1192-gradle-legacy-classpath" })
        assertEquals(inputs, inputs.keys.associateWith { it.readText() })
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        val projected = Forge1192DatagenSourcePass.project(root, before, dry.passResults)
        assertEquals(dry.passResults, Pipeline(passes).run(root).passResults)
        assertTrue(!build.readText().contains("buildscript"))
        assertEquals(projected, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun clientModelSeesTheProvenGradlePlanWithoutWritingIt() {
        model()
        java("Register", launcher)
        compareClientBuild(2, 0)
    }

    @Test fun scopedInferredLanguageCanUseTheProvenBuildAfterimage() {
        java("Register", inferredClient(scopedClient(nativeClientProvider(true).second)))
        compareClientBuild(2, 0, crlf = true)
    }

    @Test fun scopedSoundChecksTheSameBuildEvenWhenModelHasNoChanges() {
        chimes()
        java("Register", scopedClient(soundLauncher))
        compareClientBuild(0, 2)
    }

    @Test fun inferredSoundChecksTheSamePlanForItsOwnLauncher() {
        chimes()
        java("Register", inferredClient(soundLauncher))
        compareClientBuild(0, 2, crlf = true)
    }

    @Test fun scopedPairCanReplayTheModelStageWithItsOriginalBuildPlan() {
        pairedProject(inferredClient(scopedClientPair(true)))
        compareClientBuild(2, 2)
    }

    @Test fun savedGateHandoffCanRecheckTheSameGradleAfterimage() {
        pairedProject(savedPair(false))
        compareClientBuild(2, 2)
    }

    @Test fun theBuildProjectionDoesNotChangeOrdinaryUnplannedStages() {
        model()
        val launch = java("Register", launcher)
        val build = legacyClientBuild()
        val pass = Forge1192ModelProvidersDatagen
        val held = pass.analyze(root)
        assertTrue(held.errors.single().contains("unproved Java source roots"))
        assertEquals(held, pass.analyze(root, emptyList()))
        assertEquals(held, pass.apply(root))
        assertEquals(launcher, launch.readText())
        assertTrue(build.readText().startsWith("buildscript"))
    }

    private fun approvedClientBuild(): com.modporter.core.pipeline.PassResult {
        model()
        java("Register", launcher)
        legacyClientBuild()
        val plan = Forge1192GradlePins.analyze(root)
        assertTrue(Forge1192GradlePins.projectedJavaRoots(root, listOf(plan)))
        assertEquals(2, Forge1192ModelProvidersDatagen.analyze(root, listOf(plan)).changeCount)
        return plan
    }

    @Test fun duplicateOrForeignBuildPlansCannotCertifyTheLayout() {
        val plan = approvedClientBuild()
        val pass = Forge1192ModelProvidersDatagen
        assertEquals(pass.analyze(root), pass.analyze(root, listOf(plan, plan)))
        assertEquals(pass.analyze(root), pass.analyze(root, listOf(plan.copy(passName = "another pass"))))
        val foreign = plan.copy(changes = plan.changes.map { it.copy(file = root.resolve("other").resolve(it.file.fileName)) })
        assertEquals(pass.analyze(root), pass.analyze(root, listOf(foreign)))
    }

    @Test fun partialOrFailedBuildPlansDoNotEnterAnotherPass() {
        val plan = approvedClientBuild()
        val pass = Forge1192ModelProvidersDatagen
        val partial = plan.copy(changes = plan.changes.filter { it.ruleId == "forge1192-gradle-legacy-classpath" })
        for (candidate in listOf(partial, plan.copy(skipped = listOf("unknown")),
            plan.copy(errors = listOf("not proved")), plan.copy(hiddenRuleChanges = mapOf("other" to 1))))
            assertEquals(pass.analyze(root), pass.analyze(root, listOf(candidate)))
    }

    @Test fun exactChangeOrderAndNoOtherBuildWriterAreRequired() {
        val plan = approvedClientBuild()
        val pass = Forge1192ModelProvidersDatagen
        assertEquals(pass.analyze(root), pass.analyze(root, listOf(plan.copy(changes = plan.changes.reversed()))))
        assertEquals(pass.analyze(root), pass.analyze(root, listOf(plan, plan.copy(passName = "other"))))
    }

    @Test fun staleWrapperInvalidatesEvenAnUnchangedBuildHeader() {
        val plan = approvedClientBuild()
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText("distributionUrl=unknown\n")
        val pass = Forge1192ModelProvidersDatagen
        assertEquals(pass.analyze(root), pass.analyze(root, listOf(plan)))
    }

    @Test fun exactLegacyEditsDoNotProveAdditionalJavaRoots() {
        val plan = approvedClientBuild()
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + "\nsourceSets.main.java.srcDir 'extra/java'\n")
        assertEquals(plan, Forge1192GradlePins.analyze(root))
        val pass = Forge1192ModelProvidersDatagen
        assertEquals(pass.analyze(root), pass.analyze(root, listOf(plan)))
        assertTrue(pass.analyze(root).errors.single().contains("unproved Java source roots"))
    }

    @Test fun aKotlinBuildOrSecondModuleIsNotAssumedAwayByTheProjection() {
        val plan = approvedClientBuild()
        val pass = Forge1192ModelProvidersDatagen
        root.resolve("settings.gradle").writeText("include 'other'\n")
        assertEquals(pass.analyze(root), pass.analyze(root, listOf(plan)))
        root.resolve("build.gradle.kts").writeText("plugins { java }\n")
        assertEquals(pass.analyze(root), pass.analyze(root, listOf(plan)))
    }

    @Test fun theResidualReaderCannotReplayAClientWriterWithoutTheSameBuild() {
        val plan = approvedClientBuild()
        val native = Forge1192ModelProvidersDatagen.analyze(root, listOf(plan))
        val raw = Forge1192DatagenSourcePass.readSources(root)
        assertNull(Forge1192DatagenSourcePass.project(root, raw, listOf(native)))
        assertNull(Forge1192DatagenSourcePass.project(root, raw, listOf(plan.copy(changes = emptyList()), native)))
        assertEquals(raw, Forge1192DatagenSourcePass.readSources(root))
    }

    @Test fun standardRootsAloneDoNotProveTheStricterProjectedClientLayout() {
        java("Register", inferredClient(scopedClient(nativeClientProvider(true).second)))
        legacyClientBuild(extra = "\nrepositories {\n    mavenCentral()\n}\n")
        val plan = Forge1192GradlePins.analyze(root)
        assertTrue(Forge1192GradlePins.projectedJavaRoots(root, listOf(plan)))
        val pass = Forge1192ModelProvidersDatagen
        val held = pass.analyze(root, listOf(plan))
        assertTrue(held.errors.single().contains("closed client language registration"))
        assertEquals(plan, Forge1192GradlePins.apply(root))
        assertEquals(held, pass.apply(root))
    }

    @Test fun aProjectedBuildStillRequiresTheFullInferredJavaCensus() {
        java("Register", inferredClient(scopedClient(nativeClientProvider(true).second)))
        legacyClientBuild()
        val plan = Forge1192GradlePins.analyze(root)
        val pass = Forge1192ModelProvidersDatagen
        assertEquals(2, pass.analyze(root, listOf(plan)).changeCount)
        val peer = root.resolve("src/test/java/sample/Witness.java")
        peer.parent.createDirectories()
        peer.writeText("package sample; class Witness {}")
        val held = pass.analyze(root, listOf(plan))
        assertTrue(held.errors.single().contains("closed client language registration"))
        assertEquals(plan, Forge1192GradlePins.apply(root))
        assertEquals(held, pass.apply(root))
    }

    private fun checkLegacyLookup(receiver: String, reference: Boolean, withWriter: Boolean = true) {
        val peer = lookupPeer()
        val observer = java("Observer", receiverChoice(receiver, false, reference))
        if (withWriter) {
            model()
            java("Register", guardedClient(itemLauncher, false))
        }
        val build = legacyClientBuild(crlf = reference)
        val initial = build.readText()
        val before = Forge1192DatagenSourcePass.readSources(root)
        val phases = listOf(Forge1192GradlePins, Forge1192ModelProvidersDatagen, Forge1192DataProviders)
        val dry = Pipeline(phases, dryRun = true).run(root)
        assertEquals(listOf(if (withWriter) 2 else 0, 0), dry.passResults.drop(1).map { it.changeCount })
        assertEquals(listOf(0, 0, if (receiver == "source") 1 else 0), dry.passResults.map { it.errorCount })
        val last = dry.passResults.last()
        assertTrue(last.fallbacks.isEmpty() && last.skipped.isEmpty() && last.acceptedMatches.isEmpty())
        if (receiver == "source") {
            val reason = if (reference) "retained lookup method reference" else "retained lookup invocation"
            assertTrue(last.errors.single().endsWith("; $reason): $observer"))
        }
        assertEquals(initial, build.readText())
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(phases).run(root).passResults)
        assertEquals(before.getValue(observer), observer.readText())
        assertEquals(before.getValue(peer), peer.readText())
        assertEquals(last.errors, Forge1192DataProviders.analyze(root).errors)
    }

    @Test fun theFinalEventReadUsesTheProjectedWriterLayout() {
        checkLegacyLookup("source", false)
    }

    @Test fun theFinalBoundReferenceUsesTheProjectedWriterLayout() {
        checkLegacyLookup("source", true)
    }

    @Test fun aPeerCallRemainsLocalAfterBothProjectionStages() {
        checkLegacyLookup("peer", false)
    }

    @Test fun aPeerReferenceRemainsLocalAfterBothProjectionStages() {
        checkLegacyLookup("peer", true)
    }

    @Test fun evenWithoutAWriterTheRetainedCallUsesTheApprovedBuild() {
        checkLegacyLookup("source", false, withWriter = false)
    }

    @Test fun evenWithoutAWriterTheRetainedReferenceUsesTheApprovedBuild() {
        checkLegacyLookup("source", true, withWriter = false)
    }

    @Test fun anIncompleteBuildCannotCertifyAnOtherwiseNativeObservation() {
        lookupPeer()
        java("Observer", receiverChoice("source", false, false))
        legacyClientBuild()
        val plan = Forge1192GradlePins.analyze(root)
        val pass = Forge1192DataProviders
        assertEquals(1, pass.analyze(root, listOf(plan)).errorCount)
        assertEquals(0, pass.analyze(root).errorCount)
        assertEquals(pass.analyze(root), pass.analyze(root, listOf(plan.copy(changes = plan.changes.drop(1)))))
    }

    @Test fun aProjectedGetterStillRequiresTheOriginalOwnerCensus() {
        lookupPeer()
        java("Observer", receiverChoice("source", false, true))
        legacyClientBuild()
        val plan = Forge1192GradlePins.analyze(root)
        val pass = Forge1192DataProviders
        assertEquals(1, pass.analyze(root, listOf(plan)).errorCount)
        val owner = root.resolve("src/main/java/net/minecraftforge/data/event/GatherDataEvent.java")
        owner.parent.createDirectories()
        owner.writeText("package net.minecraftforge.data.event; public final class GatherDataEvent {" +
            " public boolean includeServer() { return true; } public Object getLookupProvider() { return this; } }")
        assertEquals(0, pass.analyze(root, listOf(plan)).errorCount)
        assertEquals(plan, Forge1192GradlePins.apply(root))
        assertEquals(pass.analyze(root), pass.apply(root))
    }

    // The Gradle pass proves its own afterimage; dry-run must see it without
    // creating or editing the build files, just as later Java passes see it.
    private fun projectedServerBuild(
        owner: Pass, changes: Int, crlf: Boolean = false, secondary: Boolean = false
    ) {
        val build = legacyClientBuild(if (secondary) "\nsourceSets.main.java.srcDir 'extra/java'\n" else "", crlf)
        val files = listOf(build, root.resolve("gradle.properties"), root.resolve("gradle/wrapper/gradle-wrapper.properties"))
        val layout = files.associateWith { it.readText() }
        val before = Forge1192DatagenSourcePass.readSources(root)
        val phases = listOf(Forge1192GradlePins, Forge1192ModelProvidersDatagen, Forge1192SoundDefinitionsDatagen,
            Forge1192BuiltinTagsDatagen, Forge1192LootModifierDatagen, Forge1192PackMetadata, Forge1192DataProviders)
        val dry = Pipeline(phases, dryRun = true).run(root)
        val result = dry.passResults.single { it.passName == owner.name }
        assertEquals(1, dry.passResults.first().changes.count { it.ruleId == "forge1192-gradle-legacy-classpath" })
        if (secondary) {
            assertTrue(result.errorCount > 0)
            assertEquals(0, dry.passResults.drop(1).sumOf { it.changeCount })
        } else {
            assertEquals(0, dry.totalErrors, dry.toString())
            assertEquals(changes, result.changeCount)
            assertEquals(changes, dry.passResults.drop(1).sumOf { it.changeCount })
        }
        assertEquals(0, dry.totalSkipped)
        val projected = Forge1192DatagenSourcePass.project(root, before, dry.passResults)
        assertEquals(layout, files.associateWith { it.readText() })
        assertEquals(before, Forge1192DatagenSourcePass.readSources(root))
        assertEquals(dry.passResults, Pipeline(phases).run(root).passResults)
        assertTrue(!build.readText().contains("buildscript"))
        assertEquals(projected, Forge1192DatagenSourcePass.readSources(root))
        if (secondary) assertEquals(before, projected)
    }

    @Test fun inferredFluidTagsSeeTheValidatedRootAfterAnApprovedBuildEdit() {
        fluidWriter()
        java("Register", shortFluid)
        projectedServerBuild(Forge1192BuiltinTagsDatagen, 2)
    }

    @Test fun typedConditionalTagsSeeTheExactPlannedBuildWithoutMovingTheirGuard() {
        java("AmbientTags", ambientWriter)
        java("Register", wholeServerArm(ambientLauncher(typedFluid)))
        projectedServerBuild(Forge1192BuiltinTagsDatagen, 2, crlf = true)
    }

    @Test fun savedTagDecisionCanReplayThePlannedJavaOutput() {
        fluidWriter()
        java("Register", sampledServer(wholeServerArm(shortFluid)))
        projectedServerBuild(Forge1192BuiltinTagsDatagen, 2)
    }

    @Test fun inferredTagPairCanUseTheSharedSourceProof() {
        fluidWriter()
        java("AmbientTags", ambientWriter)
        java("Register", oneTagPairGate(twoTagRegistrations(inferredPair, true)))
        projectedServerBuild(Forge1192BuiltinTagsDatagen, 4)
    }

    @Test fun lootCanValidateItsPlannedOutputOnTypedRoots() {
        ledger()
        java("Register", lootLauncher)
        projectedServerBuild(Forge1192LootModifierDatagen, 2)
    }

    @Test fun inferredLootCanValidateThePlannedOutputBeforeARealGuard() {
        ledger()
        java("Register", wholeLoot(inferredClient(lootLauncher)))
        projectedServerBuild(Forge1192LootModifierDatagen, 2, crlf = true)
    }

    @Test fun sampledLootSeesTheSameDeclarationBeforeAndAfterApplyingTheBuildPlan() {
        ledger()
        java("Register", sampledLoot(inferredClient(lootLauncher)))
        projectedServerBuild(Forge1192LootModifierDatagen, 2)
    }

    @Test fun guardedMetadataCanValidateTheJavaRootFromAnEarlierPass() {
        java("Register", guarded())
        projectedServerBuild(Forge1192PackMetadata, 1)
    }

    @Test fun inferredMetadataValidatesItsOwnerBeforeAcceptingTheProjectedBuild() {
        java("Register", inferredMetadata(guarded()))
        projectedServerBuild(Forge1192PackMetadata, 1, crlf = true)
    }

    @Test fun savedMetadataKeepsItsReadUnderOneVerifiedBuildPlan() {
        java("Register", sampledMetadata())
        projectedServerBuild(Forge1192PackMetadata, 1)
    }

    @Test fun aSecondSourceRootStillBlocksTagProjection() {
        fluidWriter()
        java("Register", shortFluid)
        projectedServerBuild(Forge1192BuiltinTagsDatagen, 2, secondary = true)
    }

    @Test fun aSecondSourceRootStillBlocksLootProjection() {
        ledger()
        java("Register", lootLauncher)
        projectedServerBuild(Forge1192LootModifierDatagen, 2, secondary = true)
    }

    @Test fun aSecondSourceRootStillBlocksMetadataProjection() {
        java("Register", guarded())
        projectedServerBuild(Forge1192PackMetadata, 1, secondary = true)
    }

    @Test fun duplicateBuildPlansDoNotSatisfyTheTagProof() {
        fluidWriter()
        java("Register", wholeServerArm(shortFluid))
        legacyClientBuild()
        val pass = Forge1192BuiltinTagsDatagen
        val plan = Forge1192GradlePins.analyze(root)
        assertEquals(2, pass.analyze(root, listOf(plan)).changeCount)
        assertTrue(pass.analyze(root).errorCount > 0)
        assertEquals(pass.analyze(root), pass.analyze(root, listOf(plan, plan)))
    }

    @Test fun recheckingLootDoesNotTrustAPlanWithAnOmittedEdit() {
        ledger()
        java("Register", wholeLoot())
        legacyClientBuild()
        val pass = Forge1192LootModifierDatagen
        val plan = Forge1192GradlePins.analyze(root)
        assertEquals(2, pass.analyze(root, listOf(plan)).changeCount)
        assertTrue(pass.analyze(root).errorCount > 0)
        assertEquals(pass.analyze(root), pass.analyze(root, listOf(plan.copy(changes = plan.changes.drop(1)))))
    }

    @Test fun metadataReplayStillChecksTheActualWrapper() {
        java("Register", inferredMetadata(guarded()))
        legacyClientBuild()
        val pass = Forge1192PackMetadata
        val plan = Forge1192GradlePins.analyze(root)
        assertEquals(1, pass.analyze(root, listOf(plan)).changeCount)
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText("notTheDistributionUrl=unknown\n")
        assertTrue(pass.analyze(root).errorCount > 0)
        assertEquals(pass.analyze(root), pass.analyze(root, listOf(plan)))
    }
}
