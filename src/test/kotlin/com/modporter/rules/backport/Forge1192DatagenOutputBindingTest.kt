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

    private fun inferredBlocked(source: String) {
        java("Register", source)
        val before = Forge1192DatagenSourcePass.readSources(root)
        val pass = Forge1192ModelProvidersDatagen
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
}
