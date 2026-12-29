package com.modporter.rules.fabric1165to1171

import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.registry.PipelineOptions
import com.modporter.report.ReportGenerator
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.platforms.PlatformProfiles
import com.modporter.rules.RulePacks
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Fabric1165MigrationTest {
    @TempDir lateinit var temp: Path
    private val provider = Fabric1165ToFabric1171RulePackProvider()
    private val root get() = temp.resolve("mod")
    private val build = "build.gradle"
    private val props = "gradle.properties"
    private val mod = "src/main/resources/fabric.mod.json"
    private val pack = "src/main/resources/pack.mcmeta"
    private val javaFile = "src/main/java/demo/Example.java"
    private val wrapper = "gradle/wrapper/gradle-wrapper.properties"

    private fun write(name: String, text: String) {
        val path = root.resolve(name)
        path.parent.createDirectories()
        path.writeText(text)
    }

    private fun read(name: String) = root.resolve(name).readText()
    private fun tree() = Files.walk(root).use { stream ->
        stream.filter { Files.isRegularFile(it) }.toList().associate { root.relativize(it) to it.readText() }
    }

    private fun fixture() {
        write("settings.gradle", """
            pluginManagement {
                repositories {
                    maven { url = 'https://maven.fabricmc.net/' }
                    gradlePluginPortal()
                }
            }
            rootProject.name = 'example'
        """.trimIndent())
        write(props, """
            # minecraft_version=ignore
            minecraft_version = 1.16.5
            yarn_mappings=1.16.5+build.10
            loader_version=0.16.14
            fabric_version=0.42.0+1.16.5
            mod_version=1.16.5
        """.trimIndent())
        write(wrapper, "distributionUrl=https\\://services.gradle.org/distributions/gradle-7.2-bin.zip\n")
        write(build, """
            plugins {
                id 'fabric-loom' version '1.7.4'
                id 'maven-publish'
            }
            version = project.mod_version
            sourceCompatibility = JavaVersion.VERSION_1_8
            targetCompatibility = 1.8
            // id 'fabric-loom' version '9.9.9'
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            tasks.withType(JavaCompile).configureEach {
                it.options.encoding = "UTF-8"
                it.options.release = 8
            }
        """.trimIndent())
        write(mod, """{"schemaVersion":1,"id":"example","version":"1.16.5","depends":{"java":">=8","minecraft":"1.16.x","fabric":"*","fabricloader":">=0.16.14"}}""")
        write(pack, """{"pack":{"pack_format":6,"description":"pack_format 6"},"custom":{"pack_format":6}}""")
        write(javaFile, """
            package demo;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.item.ItemStack;
            import net.fabricmc.loader.api.FabricLoader;
            public class Example {
                String text = "net.minecraft.nbt.CompoundTag getTag";
                int count;
                String next() { count++; return "key"; }
                ItemStack stack() { count++; return null; }
                CompoundTag tag() { return stack().getOrCreateSubTag(/*once*/ next()); }
                void set(ItemStack stack) { stack.setTag(new net.minecraft.nbt.CompoundTag()); }
                java.io.File config() { return FabricLoader.getInstance().getConfigDirectory(); }
                // CompoundTag.getTag()
            }
        """.trimIndent())
    }

    private val old = Fabric1165Sdk.Versions("1.16.5+build.10", "0.16.14", "0.42.0+1.16.5", "fabric")
    private val new = Fabric1165Sdk.Versions("1.17.1+build.65", "0.16.14", "0.46.1+1.17", "fabric")
    private val names = mapOf("net.minecraft.nbt.CompoundTag" to "net.minecraft.nbt.NbtCompound")
    private val methods = mapOf("getOrCreateSubTag" to "getOrCreateSubNbt", "setTag" to "setNbt",
        "getTag" to "getNbt", "getConfigDirectory" to "getConfigDir")

    private fun endpoint(target: Boolean): Path {
        val dir = temp.resolve(if (target) "target" else "source").createDirectories()
        val compound = if (target) "NbtCompound" else "CompoundTag"
        val suffix = if (target) "Nbt" else "Tag"
        val stubs = mapOf(
            "net.minecraft.nbt.$compound" to "public class $compound {}",
            "net.minecraft.item.ItemStack" to """
                import net.minecraft.nbt.$compound;
                public class ItemStack {
                    public $compound getOrCreateSub$suffix(String s) { return null; }
                    public $compound get$suffix() { return null; }
                    public void set$suffix($compound t) {}
                    public void set${suffix}(int t) {}
                }
            """,
            "net.fabricmc.loader.api.FabricLoader" to """
                public interface FabricLoader {
                    static FabricLoader getInstance() { return null; }
                    java.io.File getConfigDirectory();
                    java.nio.file.Path getConfigDir();
                }
            """,
            "net.minecraft.block.Block" to "public class Block {}",
            "net.minecraft.entity.Entity" to "public class Entity {}",
            "net.minecraft.client.render.RenderLayer" to "public class RenderLayer {}",
            "org.spongepowered.asm.mixin.Mixin" to "public @interface Mixin { Class<?> value(); }",
        )
        val files = stubs.map { (name, body) ->
            val path = dir.resolve(name.replace('.', '/') + ".java")
            path.parent.createDirectories()
            path.writeText("package " + name.substringBeforeLast('.') + ";\n" + body)
            path.toString()
        }
        val compiler = ToolProvider.getSystemJavaCompiler()
        assertEquals(0, compiler.run(null, null, null, "-proc:none", "--release",
            if (target) "16" else "8", "-d", dir.toString(), *files.toTypedArray()))
        return dir
    }

    private val sdk by lazy { Fabric1165Sdk(listOf(endpoint(false)), listOf(endpoint(true)), old, new, names, methods) }
    private fun pipeline(dry: Boolean = false, input: () -> Fabric1165Sdk = { sdk }) =
        Pipeline(provider.passes(load = input), dryRun = dry)

    private fun refusal(stage: String, pipeline: Pipeline = pipeline()) {
        val before = tree()
        val result = pipeline.run(root)
        assertEquals(1, result.totalErrors, result.summary())
        assertEquals(0, result.totalChanges)
        assertEquals("fabric.1165.$stage", result.passResults.last().refusals.single().ruleId)
        assertEquals(before, tree())
        assertTrue(result.passResults.all { it.fallbacks.isEmpty() && it.skipped.isEmpty() })
    }

    @Test fun renameThenThrowRestoresEveryPreimage() {
        fixture()
        val before = tree()
        var count = 0
        assertFailsWith<IOException> {
            buildPlan().publish { from, to ->
                install(from, to)
                if (++count == 2) throw IOException("after rename")
            }
        }
        assertEquals(2, count)
        assertEquals(before, tree())
    }

    @Test fun staleUneditedSettingsCancelAllInstalls() {
        fixture()
        val before = tree()
        val changed = "include ':late'"
        assertFailsWith<IllegalStateException> {
            buildPlan().publish { from, to ->
                install(from, to)
                write("settings.gradle", changed)
            }
        }
        assertEquals(before + (Path.of("settings.gradle") to changed), tree())
    }

    @Test fun pathsOutsideTheInventoryAndIndirectInputsCannotPublish() {
        fixture()
        val outside = temp.resolve("outside")
        outside.writeText("sentinel")
        val plan = buildPlan()
        for (file in listOf("../outside", outside.toString(), "src/../build.gradle")) {
            assertFailsWith<IllegalArgumentException> { plan.read(file) }
        }
        Files.createSymbolicLink(root.resolve("settings-alias.gradle"), outside)
        refusal("build")
        assertEquals("sentinel", outside.readText())
    }

    @Test fun settingsCannotHideANestedBuildBehindDecoyStrings() {
        fixture()
        write("settings.gradle", read("settings.gradle") +
            "\n// include ':ignored'\npluginManagement { plugins { id 'other' } }")
        refusal("build")
    }

    @Test fun escapedMixinMetadataCannotAuthorizeJavaChanges() {
        fixture()
        write(mod, read(mod).replaceFirst("{", """{"m\u0069xins":["custom.json"],"""))
        refusal("resources")
        refusal("resources", pipeline(dry = true))
    }

    @Test fun rejectIndirectSdkLockBeforeReadingItsPayload() {
        val route = requireNotNull(MigrationRoutes.get("fabric-1.16.5-to-fabric-1.17.1"))
        val context = com.modporter.routes.MigrationContext(route,
            com.modporter.platforms.PlatformProfiles.get(route.source),
            com.modporter.platforms.PlatformProfiles.get(route.target), allowExperimental = true)
        val outside = temp.resolve("outside-lock.json")
        outside.writeText("not a lock")
        val dir = Files.createDirectory(temp.resolve("locks"))
        val link = Files.createSymbolicLink(dir.resolve("sdk.json"), outside)
        for (input in listOf(link, dir.resolve("../outside-lock.json"))) {
            val refusal = assertFailsWith<IllegalArgumentException> {
                com.modporter.registry.SdkPair.resolve(input, context)
            }
            assertEquals("Unsafe SDK lock path", refusal.message)
        }
        assertEquals("not a lock", outside.readText())
    }

    @Test fun reportsRedactCredentialSegmentsAndUntrustedContextEvidence() {
        val route = requireNotNull(MigrationRoutes.get("fabric-1.16.5-to-fabric-1.17.1"))
        val facts = listOf("/private/sdk-canary", "src/main/resources/fabric.mod.json: loader=fabric")
        val context = com.modporter.routes.MigrationContext(route,
            com.modporter.platforms.PlatformProfiles.get(route.source),
            com.modporter.platforms.PlatformProfiles.get(route.target), sourceEvidence = facts, allowExperimental = true)
        val result = com.modporter.core.pipeline.PipelineResult(emptyList(), false, migrationContext = context)
        val markdown = temp.resolve("evidence.md")
        ReportGenerator().generate(result, markdown)
        assertTrue("sdk-canary" !in markdown.readText())
        assertTrue(facts.last() in markdown.readText())
        for (segment in listOf("\$HOMEPATH", "\$HOME", "token=CANARY")) {
            val safe = com.modporter.report.publicPath(Path.of("src", segment, "Bad.java"))
            assertTrue(segment !in safe.toString() && safe.fileName.toString() == "Bad.java")
        }
    }

    @Test fun serviceRegistrationAndMissingPair() {
        val route = requireNotNull(MigrationRoutes.get("fabric-1.16.5-to-fabric-1.17.1"))
        val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target))
        assertEquals(8, context.source.javaRelease)
        assertEquals(16, context.target.javaRelease)
        val passes = RulePacks.create(provider.id, context, PipelineOptions())
        assertEquals(listOf(10, 20, 30), passes.map { it.order })
        assertEquals(listOf("build", "resources", "java").map { setOf("fabric.1165.$it") },
            passes.map { it.registeredRuleIds })
        fixture()
        refusal("build", Pipeline(passes))
    }

    @Test fun onlyFinalPassPublishesAndEveryArgumentIsRetainedOnce() {
        fixture()
        val before = tree()
        val preview = pipeline(dry = true).run(root)
        assertEquals(0, preview.totalErrors, preview.passResults.toString())
        assertTrue(preview.totalChanges >= 6)
        assertEquals(before, tree())
        val passes = provider.passes { sdk }
        passes.forEachIndexed { i, pass ->
            val result = pass.apply(root)
            assertEquals(0, result.errorCount, result.toString())
            if (i < 2) assertEquals(before, tree())
        }
        assertTrue("id 'fabric-loom' version '1.8.13'" in read(build))
        assertTrue("// id 'fabric-loom' version '9.9.9'" in read(build))
        assertEquals(2, Regex("VERSION_16").findAll(read(build)).count())
        assertTrue("it.options.release = 16" in read(build))
        assertTrue("gradle-8.10.2-bin.zip" in read(wrapper) && "distributionSha256Sum=" in read(wrapper))
        assertTrue("minecraft_version = 1.17.1" in read(props) && "mod_version=1.16.5" in read(props))
        assertTrue(new.api!! in read(props) && new.yarn in read(props))
        assertTrue(""""minecraft":">=1.17.1 <1.18"""" in read(mod) && """"java":">=16"""" in read(mod))
        assertEquals("""{"pack":{"pack_format":7,"description":"pack_format 6"},"custom":{"pack_format":6}}""", read(pack))
        val result = read(javaFile)
        assertTrue("import net.minecraft.nbt.NbtCompound;" in result)
        assertTrue("stack.setNbt(new net.minecraft.nbt.NbtCompound())" in result)
        assertTrue("NbtCompound tag() { return stack().getOrCreateSubNbt(/*once*/ next()); }" in result)
        assertTrue("FabricLoader.getInstance().getConfigDir().toFile()" in result)
        assertEquals(2, Regex("""next\(\)""").findAll(result).count())
        assertEquals(2, Regex("""stack\(\)""").findAll(result).count())
        assertTrue("\"net.minecraft.nbt.CompoundTag getTag\"" in result && "// CompoundTag.getTag()" in result)
    }

    @Test fun rejectsAmbiguousBuildInputsWithoutPublishingEarlierPlans() {
        fixture()
        val original = read(build)
        val originalProps = read(props)
        for (bad in listOf(original + "\napply from: 'other.gradle'",
            original.replace("id 'maven-publish'", "id 'unreviewed-plugin'"),
            original.replace("id 'maven-publish'", "alias(libs.plugins.fabric.loom)"),
            original.replace("1.7.4", "1.+"), original.replace("1.8\n", "11\n"),
            original.replace("mappings \"", "mappings loom.officialMojangMappings()\n mappings \""),
            original + "\nsourceCompatibility = 8", original.replace("dependencies {", "if (enabled) {"),
            original.replace("project.minecraft_version", "project.mod_version"))) {
            write(build, bad)
            refusal("build")
        }
        write(build, original)
        for (bad in listOf("\nminecraft_version=1.16.5", "\nloom_version=1.9.0", "\norg.gradle.java.home=elsewhere")) {
            write(props, originalProps + bad)
            refusal("build")
        }
        write(props, originalProps)
        write("gradle/libs.versions.toml", "[versions]")
        refusal("build")
    }

    @Test fun scopedGroovyEditsPreserveCommentsAndRejectUnsupportedSyntax() {
        fixture()
        val original = read(build)
        for (bad in listOf(
            original + "\n}",
            original.replace("plugins {", "plugins { plugin ->"),
            original.replace("id 'fabric-loom'", "id 'fabric-loom' /* gap */"),
            original.replace("1.7.4", "1.7.4' + project.version + '"),
            original.replace("project.yarn_mappings", "project.yarn_mappings.trim()"),
            original.replace("dependencies {", "java { dependencies {") + "\n}",
            original.replace("it.options.release = 8", "it.options.release = 8 + 1"),
        )) {
            write(build, bad)
            refusal("build")
        }
        val comment = "// } plugins { id 'fabric-loom' version '0.0' }"
        val source = original.replace("it.options.release = 8", "it.options.release.set(8) $comment")
            .replace("\n", "\r\n")
        write(build, source)
        val result = pipeline().run(root)
        assertEquals(0, result.totalErrors, result.passResults.toString())
        assertEquals(source.replace("1.7.4", "1.8.13").replace("VERSION_1_8", "VERSION_16")
            .replace("targetCompatibility = 1.8", "targetCompatibility = JavaVersion.VERSION_16")
            .replace("release.set(8)", "release.set(16)"), read(build))
    }

    @Test fun supportsPinBoundedRangeAndMissingJavaFloor() {
        fixture()
        val original = read(mod).replace("\"java\":\">=8\",", "")
        for ((from, to) in mapOf("1.16.5" to "1.17.1", ">=1.16.5 <1.17" to ">=1.17.1 <1.18")) {
            fixture()
            write(mod, original.replace("1.16.x", from))
            val result = pipeline().run(root)
            assertEquals(0, result.totalErrors, result.passResults.toString())
            assertTrue("\"minecraft\":\"$to\"" in read(mod) && "\"java\": \">=16\"" in read(mod))
        }
    }

    @Test fun refusesMixedOrAmbiguousResourcesEvenAfterBuildAcceptance() {
        fixture()
        val original = read(mod)
        for (bad in listOf(original.replace("1.16.x", ">=1.16.5"),
            original.replace("\"1.16.x\"", "[\"1.16.5\",\"1.17.1\"]"),
            original.replace("\"minecraft\":", "\"mine\\u0063raft\":\"1.16.5\",\"minecraft\":"),
            original.replace("\"depends\":", "\"mixins\":[\"custom.json\"],\"depends\":"),
            original.replace("\"depends\":", "\"accessWidener\":\"mod.aw\",\"depends\":"),
            original.replace(">=8", ">=17"), original + "{}")) {
            write(mod, bad)
            refusal("resources")
        }
        write(mod, original)
        for (bad in listOf("5", "\"6\"", "6.0", "6,\"pack_format\":6")) {
            write(pack, """{"pack":{"pack_format":$bad}}""")
            refusal("resources")
        }
    }

    @Test fun resolvesLexicalOwnersPerUseAndPreservesUnrelatedSymbols() {
        fixture()
        val local = """
            package demo;
            class Other {
                static class CompoundTag { int getTag() { return 1; } }
                int value(CompoundTag stack) { return stack.getTag(); }
                String name = "getConfigDirectory";
            }
        """.trimIndent()
        write("src/main/java/demo/Other.java", local)
        val result = pipeline().run(root)
        assertEquals(0, result.totalErrors, result.passResults.toString())
        assertEquals(local, read("src/main/java/demo/Other.java"))
        assertTrue("NbtCompound tag()" in read(javaFile))
    }

    @Test fun rejectsShadowingWrongOverloadLostProofAndReferences() {
        fixture()
        val original = read(javaFile)
        for (bad in listOf(
            original.replace("public class Example {", "public class Example { static class NbtCompound {}"),
            original.replace("stack.setTag(new net.minecraft.nbt.CompoundTag())", "stack.setTag(1)"),
            original.replace("ItemStack stack()", "Unknown stack()"),
            original.replace("net.minecraft.nbt.CompoundTag;", "net.minecraft.nbt.*;"),
            original.replace("FabricLoader.getInstance()", "((FabricLoader) null)"),
            original.replace("int count;", "int count; java.util.function.Supplier<CompoundTag> ref = stack()::getTag;"))) {
            write(javaFile, bad)
            refusal("java")
        }
        write(javaFile, original)
        refusal("java", pipeline { Fabric1165Sdk(sdk.source, sdk.target, old, new, names, emptyMap()) })
        refusal("java", pipeline { Fabric1165Sdk(sdk.source, sdk.source, old, new, names, methods) })
    }

    @Test fun targetLocalTypeCannotSilentlyCaptureASimpleName() {
        fixture()
        // Both units type-check independently. The target local would change the field's owner.
        write(javaFile, """
            package demo;
            import net.minecraft.nbt.CompoundTag;
            class Example {
                static class NbtCompound {}
                CompoundTag value;
            }
        """.trimIndent())
        refusal("java")
    }

    @Test fun receiverAndArgumentMustBeInsideTheirActualScope() {
        fixture()
        write(javaFile, """
            package demo;
            import net.minecraft.item.ItemStack;
            class Example {
                void test() {
                    { ItemStack stack = null; String key = "k"; }
                    stack.getOrCreateSubTag(key);
                }
            }
        """.trimIndent())
        refusal("java")
    }

    @Test fun lateJavaRefusalIsAtomicAndPipelineCanBeReused() {
        fixture()
        val pass = pipeline()
        val file = "src/main/java/demo/Late.java"
        for (body in listOf("class Late { net.minecraft.block.Block b; }",
            "class Late { net.minecraft.entity.Entity e; }", "class Late { net.minecraft.client.render.RenderLayer r; }",
            "class Late { void f(java.lang.reflect.Field f) { f.setAccessible(true); } }",
            "class Late { String s = String.class.getName(); Class<?> f() throws Exception { return Class.forName(s); } }",
            "@org.spongepowered.asm.mixin.Mixin(Example.class) class Late {}",
            "class Late { void f() { int _ = 1; } }")) {
            write(file, "package demo; $body")
            refusal("java", pass)
        }
        write(file, "package demo; class Late {}")
        val result = pass.run(root)
        assertEquals(0, result.totalErrors, result.passResults.toString())
    }

    private fun buildPlan(): Fabric1165Plan = Fabric1165Plan(root, true, sdk).also {
        it.rule = "fabric.1165.build"
        Fabric1165Build(it).plan()
        it.next = 40
    }

    private fun install(from: Path, to: Path) {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    @Test fun cleanupDenialAfterLastMoveIsAWarningAndLeavesTheCommitIntact() {
        fixture()
        val before = tree()
        val attempts = mutableListOf<Path>()
        val passes = provider.passes(cleanup = { path ->
            attempts.add(path)
            if (attempts.size == 1) throw IOException("private ${temp.toAbsolutePath()}")
            Files.deleteIfExists(path)
        }) { sdk }
        val result = Pipeline(passes).run(root)
        assertEquals(0, result.totalErrors)
        assertEquals(result.totalChanges, attempts.size)
        assertTrue(result.totalChanges >= 6)
        assertTrue(new.yarn in read(props) && "NbtCompound" in read(javaFile))
        val warning = result.passResults.last().notes.single()
        assertEquals("Cleanup warnings", warning.section)
        assertTrue("Migration committed" in warning.text && attempts.first().fileName.toString() in warning.text)
        assertTrue(temp.toString() !in warning.text)
        assertEquals(before.getValue(Path.of(props)), attempts.first().readText())
        assertTrue(attempts.drop(1).none { Files.exists(it) })
    }

    @Test fun rollbackPreservesConcurrentWriterAndCleanupCannotMaskPrimaryFailure() {
        fixture()
        val original = read(props)
        val plan = buildPlan()
        val primary = IOException("move denied")
        var moves = 0
        val thrown = assertFailsWith<IOException> {
            plan.publish(cleanup = { throw IOException("cleanup denied") }) { from, to ->
                if (++moves == 2) {
                    write(props, "another writer")
                    throw primary
                }
                install(from, to)
            }
        }
        assertSame(primary, thrown)
        assertEquals("another writer", read(props))
        val note = plan.notes.single { it.section == "Recovery required" }
        val saved = root.resolve(note.text.substringAfter("original at `").substringBefore('`'))
        assertEquals(original, saved.readText())
        assertTrue(plan.notes.count { it.section == "Cleanup warnings" } >= 2)
        assertEquals(plan.notes.size, thrown.suppressed.size)
        assertTrue(plan.notes.none { temp.toString() in it.text })
    }

    @Test fun rechecksLaterDestinationsAndInventoryBetweenMoves() {
        fixture()
        for (file in listOf(build, "src/main/java/demo/Concurrent.java")) {
            val plan = buildPlan()
            var moves = 0
            val before = tree()
            assertFailsWith<IllegalStateException> {
                plan.publish { from, to ->
                    install(from, to)
                    if (++moves == 1) write(file, "concurrent")
                }
            }
            assertEquals(1, moves)
            assertEquals(before + (Path.of(file) to "concurrent"), tree())
            fixture()
        }
    }

    @Test fun rollbackDoesNotClobberAnIdenticalReplacementFromAnotherWriter() {
        fixture()
        val plan = buildPlan()
        val later = root.resolve(build)
        val first = root.resolve(props)
        val replacement = temp.resolve("new-writer")
        var moves = 0
        assertFailsWith<IllegalStateException> {
            plan.publish { from, to ->
                install(from, to)
                if (++moves == 1) {
                    assertEquals(first, to)
                    Files.copy(first, replacement, StandardCopyOption.COPY_ATTRIBUTES)
                    install(replacement, first)
                    later.writeText("conflict")
                }
            }
        }
        assertEquals(1, moves)
        assertTrue(new.yarn in read(props))
        assertEquals("conflict", read(build))
        assertEquals("Recovery required", plan.notes.single().section)
    }

    @Test fun reportsAreIndependentOfProjectAndSdkRoots() {
        fun reports(result: PipelineResult): Pair<String, String> {
            val json = temp.resolve("rules.json")
            val markdown = temp.resolve("report.md")
            ReportGenerator().apply {
                generateRuleReport(result, json)
                generate(result, markdown)
            }
            return json.readText() to markdown.readText()
        }
        fixture()
        val other = temp.resolve("unrelated-project")
        val inputs = tree()
        val outputs = listOf(root, other).map { dir ->
            for ((path, text) in inputs) {
                dir.resolve(path).parent.createDirectories()
                dir.resolve(path).writeText(text)
            }
            val ok = pipeline().run(dir)
            assertEquals(0, ok.totalErrors)
            val files = ok.passResults.flatMap { it.changes }.map { it.file }
            assertTrue(files.all { !it.isAbsolute && '\\' !in it.toString() })
            assertTrue(javaFile in files.map { it.toString() })
            val secret = "DO_NOT_REPORT"
            val failed = pipeline { throw IOException("$dir/$secret C:\\private\\sdk /outside/lock") }.run(dir)
            assertEquals(1, failed.totalErrors)
            for ((path, text) in inputs) dir.resolve(path).writeText(text)
            dir.resolve(mod).writeText("""{"$secret":1,"$secret":2}""")
            val nested = pipeline().run(dir)
            assertEquals(mod, nested.passResults.last().refusals.single().file.toString())
            val rendered = listOf(ok, failed, nested).map { reports(it) }
            for ((json, markdown) in rendered) for (text in listOf(json, markdown)) {
                assertTrue(listOf(temp.fileName.toString(), "unrelated-project", "private", "/outside", secret)
                    .none { it in text })
            }
            assertTrue(mod in rendered.last().first && mod in rendered.last().second)
            rendered
        }
        assertEquals(outputs.first(), outputs.last())
    }

    @Test fun staleInputsAndPartialPublishAreRolledBack() {
        fixture()
        val before = tree()
        val plan = buildPlan()
        var count = 0
        assertFailsWith<IllegalStateException> {
            plan.publish { from, to ->
                check(++count != 2) { "Injected second move failure" }
                Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
        }
        assertEquals(2, count)
        assertEquals(before, tree())
        write(props, read(props) + "\n# concurrent edit")
        val modified = tree()
        assertFailsWith<IllegalStateException> { plan.publish() }
        assertEquals(modified, tree())
    }
}
