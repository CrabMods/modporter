package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NeoBackportGatherDataTest {
    @TempDir lateinit var root: Path
    private val route = requireNotNull(MigrationRoutes.get("neoforge-26.1.2-to-neoforge-1.21.1"))
    private val src get() = root.resolve("src/main/java")
    private val holder get() = src.resolve("demo/data/Resources.java")
    private val entry get() = src.resolve("demo/Starter.java")
    private val from = "net.neoforged.neoforge.data.event.GatherDataEvent.Client"
    private val reg = "bus.addListener(demo.data.Resources::gather);"
    private val host = """
        package demo;
        import net.neoforged.bus.api.IEventBus;
        import net.neoforged.fml.ModContainer;
        import net.neoforged.fml.common.Mod;
        @Mod(Starter.ID)
        public class Starter {
            public static final String ID = "demo";
            public Starter(IEventBus bus, ModContainer container) {
                $reg
            }
        }
    """.trimIndent() + "\n"
    private val body = """
        package demo.data;
        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.info.BlockListReport;
        import net.minecraft.data.info.ItemListReport;
        import $from;
        public class Resources {
            public static void gather(Client ev) {
                DataGenerator generator = ev.getGenerator();
                var assets = ev.getResourceManager(net.minecraft.server.packs.PackType.CLIENT_RESOURCES);
                var out = generator.getPackOutput();
                // Client is still the intent, even in comments and strings.
                if (true) generator.addProvider(true, new BlockListReport(out, ev.getLookupProvider()));
                generator.addProvider(true, new ItemListReport(out, ev.getLookupProvider()));
            }
        }
    """.trimIndent() + "\n"
    private val guard = "if (!ev.includeClient() || !ev.getMods().contains(ev.getModContainer().getModId())) return;"
    private val script = """
        plugins {
            id("net.neoforged.moddev") version "2.0.148"
        }
        java.toolchain.languageVersion = JavaLanguageVersion.of(25)
        neoForge {
            version = project.neo_forge_version
            runs {
                data {
                    clientData()
                    programArguments.addAll '--mod', project.mod_id, '--all', '--output', file('src/generated/resources/').getAbsolutePath(), '--existing', file('src/main/resources/').getAbsolutePath()
                }
            }
            mods {
                "${'$'}{project.mod_id}" {
                    sourceSet(sourceSets.main)
                }
            }
        }
    """.trimIndent() + "\n"

    private fun init() {
        Files.createDirectories(holder.parent)
        Files.writeString(entry, host)
        Files.writeString(holder, body)
        Files.writeString(root.resolve("build.gradle"), script)
        Files.writeString(root.resolve("gradle.properties"), "minecraft_version=26.1.2\nneo_forge_version=26.1.2.126\nmod_id=demo\n")
        val meta = root.resolve("src/main/resources/META-INF/neoforge.mods.toml")
        Files.createDirectories(meta.parent)
        Files.writeString(meta, """
            license = "MIT"
            [[mods]]
            modId = "demo"
            version = "1"
            [[dependencies.demo]]
            modId = "neoforge"
            type = "required"
            versionRange = "[26.1.2.126,)"
            ordering = "NONE"
            side = "BOTH"
            [[dependencies.demo]]
            modId = "minecraft"
            type = "required"
            versionRange = "[26.1.2]"
            ordering = "NONE"
            side = "BOTH"
        """.trimIndent() + "\n")
    }

    private fun bootstrap() = BackportNeoBuildPass(changeWrapper = false).analyze(root)
    private fun plan(java: PassResult? = null, build: PassResult = bootstrap()): PassResult {
        val meta = BackportMetadataPass(route.source, route.target).analyze(root)
        val projection = java ?: NeoBackportH1Java.plan(root, route.id, BackportIdentifierPass().analyze(root), meta)
        return NeoBackportGatherData.propose(root, meta, projection, build)
    }

    private fun refuse(result: PassResult = plan()) {
        assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
    }

    @Test fun twoProvidersKeepOrderAndArgumentsButNeverRunBeforeSelectedModCheck() {
        init()
        val data = plan()
        assertEquals(emptyList(), data.errors)
        assertEquals(emptyList(), data.skipped)
        val edit = data.changes.single()
        assertEquals(holder, edit.file)
        assertEquals(Confidence.HIGH, edit.confidence)
        val target = from.removeSuffix(".Client")
        assertEquals(body.replace("import $from;", "import $target;")
            .replace("Client ev) {", "GatherDataEvent ev) {\n        $guard"), edit.after)
        assertEquals(body, Files.readString(holder))
        assertEquals(host, Files.readString(entry))
        assertTrue("data()" in bootstrap().changes.single { it.file.fileName.toString() == "build.gradle" }.after)
    }

    @Test fun nativeContainerBusAndCrLfAreSupported() {
        init()
        Files.writeString(entry, host.replace("IEventBus bus, ", "").replace(reg, "IEventBus bus = container.getEventBus(); $reg"))
        Files.writeString(holder, body.replace("\n", "\r\n"))
        val edit = plan().changes.single()
        assertTrue("\r\n        $guard\r\n" in edit.after)
        assertTrue('\n' !in edit.after.replace("\r\n", ""))
    }

    @Test fun foreignAndReassignedAndDeferredRegistrationsAreNotNative() {
        init()
        for (source in listOf(
            host.replace("demo.data.Resources", "other.Resources"),
            host.replace(reg, "bus = foreign(); $reg"),
            host.replace(reg, "(/* hidden */ bus) = foreign(); $reg"),
            host.replace(reg, "Runnable action = () -> $reg"),
            host.replace(reg, "if (enabled) $reg"),
            host.replace(reg, "$reg $reg"),
            host.replace(reg, "other.addListener(demo.data.Resources::gather);"),
            host.replace("net.neoforged.bus.api", "other"),
            host.replace("String ID = \"demo\"", "String ID = \"another\""),
            host.replace("@Mod(Starter.ID)", "@Mod(value = Starter.ID, dist = {Dist.CLIENT})"),
            host.replace(reg, "Object demo = new Object(); $reg"),
            host.replace("IEventBus bus, ", "").replace(reg, "IEventBus bus = foreign(); $reg")
        )) {
            Files.writeString(entry, source)
            refuse()
        }
    }

    @Test fun nonClosingObserversAndEagerClassInitializationAreRefused() {
        init()
        for (source in listOf(
            body.replace("public static void", "static { log(); } public static void"),
            body.replace("public static void", "public static synchronized void"),
            body.replace("public static void", "@Deprecated public static void"),
            body.replace("ev.getGenerator()", "another(ev)"),
            body.replace("var out", "leak(ev); var out"),
            body.replace("DataGenerator generator", "Object net = new Object(); DataGenerator generator"),
            body.replace("var out", "Runnable later = ev::getGenerator; var out"),
            body.replace("var out", "Runnable later = () -> ev.getGenerator(); var out"),
            body.replace("true, new ItemListReport", "flag, new ItemListReport"),
            body.replace("getLookupProvider()", "getModContainer()"),
            body.replace(".CLIENT_RESOURCES", ".SERVER_DATA"),
            body.replace("Client ev", "Client[] ev"),
            body.replace("import $from;", "import $from; import shadow.GatherDataEvent;")
        )) {
            Files.writeString(holder, source)
            refuse()
        }
    }

    @Test fun conditionalOrUnboundOrMixedRunsDoNotMove() {
        init()
        for (source in listOf(
            script.replace("--all", "--server"),
            script.replace("--all", "--client") + "// --all\n",
            script.replace("'--mod', project.mod_id", "'--mod', 'other'"),
            script.replace("clientData()", "serverData()"),
            script.replace("neoForge {", "if (false) {\nneoForge {") + "}\n",
            script.replace("runs {", "elsewhere {"),
            script + "tasks.named('runData') { args('--server') }\n",
            script.replace("sourceSet(sourceSets.main)", "sourceSet(sourceSets.auxiliary)"),
            script.replace("version = project.neo_forge_version", "version = other"),
            script.replace("neoForge {", "if (false)\nneoForge {"),
            script + "neoForge.runs.data.programArguments.add('--mod')\n"
        )) {
            Files.writeString(root.resolve("build.gradle"), source)
            refuse()
        }
    }

    @Test fun extraConsumersAndConstructorDispatchAndForeignTypesAreRefused() {
        init()
        val other = src.resolve("demo/Other.java")
        for (source in listOf(
            "class Other { void receive() { demo.data.Resources.gather(null); } }",
            "class Other { Object ref = demo.data.Resources::gather; }",
            "class Other { Starter main = new Starter(null, null); }",
            "class Other extends Starter {}",
            "class Other { Object callback = \"gather\"; }",
            "class Other { Object token = net.neoforged.neoforge.data.event.GatherDataEvent.Client.class; }",
            "class GatherDataEvent {}",
            "@Mod(\"demo\") class Other {}"
        )) {
            Files.writeString(other, "package demo; $source")
            refuse()
        }
    }

    @Test fun dependencyAndReflectionAndPriorHoldsArePreviewOnly() {
        init()
        fun pending(plan: PassResult) {
            assertEquals(Confidence.MEDIUM, plan.changes.single().confidence)
            assertTrue(plan.skipped.single().contains("callback consumers"))
        }
        pending(plan(PassResult("held", emptyList(), errors = listOf("unknown"))))
        Files.writeString(root.resolve("build.gradle"), script + "dependencies { compileOnly 'vendor:library:1' }\n")
        pending(plan())
        Files.writeString(root.resolve("build.gradle"), script)
        Files.writeString(src.resolve("demo/Other.java"), "package demo; class Other { Object f(Class<?> x) { return x.getDeclaredMethods(); } }")
        pending(plan())
    }

    @Test fun staleInputsAndCompetingEditsCannotAuthorizeChanges() {
        init()
        fun edit(p: Path, before: String, after: String) = Change(p, 1, "test", before, after, Confidence.HIGH, "test")
        refuse(plan(PassResult("stale", listOf(edit(entry, host + " ", host)))))
        refuse(plan(PassResult("conflict", listOf(edit(holder, body, body + " ")))))
        val b = bootstrap()
        Files.writeString(root.resolve("build.gradle"), script + "\n")
        refuse(plan(build = b))
        Files.writeString(root.resolve("build.gradle"), script)
        Files.writeString(root.resolve("gradle.properties"), Files.readString(root.resolve("gradle.properties")) + "mod_id=other\n")
        refuse()
    }

    @Test fun unrelatedHolderOrCommentDoesNotClaimADataGenPass() {
        init()
        Files.writeString(holder, "package demo.data; public class Resources {} // $from")
        val data = plan()
        assertEquals(emptyList(), data.changes)
        assertEquals(emptyList(), data.errors)
    }

    @Test fun additionalExecutionAndMixinsAreNotAClosedClassPath() {
        init()
        val build = root.resolve("build.gradle")
        for (extra in listOf("afterEvaluate { configureSomething() }", "plugins { id 'extra.owner' }")) {
            Files.writeString(build, script + extra + "\n")
            assertEquals(Confidence.MEDIUM, plan().changes.single().confidence)
        }
        Files.writeString(build, script)
        Files.writeString(root.resolve("src/main/resources/demo.mixins.json"), "{}")
        assertEquals(Confidence.MEDIUM, plan().changes.single().confidence)
    }

    @Test fun privateTransactionConsumesTheSamePlanAndNeverWritesOnPreviewOrRejection() {
        val workspace = root
        root = workspace.resolve("source")
        init()
        val wrapper = root.resolve("gradle/wrapper")
        Files.createDirectories(wrapper)
        Files.writeString(wrapper.resolve("gradle-wrapper.properties"), """
            distributionUrl=https\://services.gradle.org/distributions/gradle-9.2.1-bin.zip
            distributionSha256Sum=72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f
        """.trimIndent())
        requireNotNull(javaClass.getResourceAsStream("/modporter/legacy-resolver/gradle/wrapper/gradle-wrapper.payload"))
            .use { Files.copy(it, wrapper.resolve("gradle-wrapper.jar")) }
        Files.writeString(root.resolve("src/main/resources/pack.mcmeta"),
            """{"pack":{"description":"demo","min_format":[84,0],"max_format":[101,1]}}""")
        val output = workspace.resolve("out")
        val request = NeoBackportDeveloper.Request(root, output, null, true)
        val preview = NeoBackportDeveloper.execute(request)
        assertEquals("SOURCE_PREVIEW_NOT_BUILT", preview.status, preview.text())
        assertTrue("backport-native-client-datagen" in preview.text())
        assertTrue(!Files.exists(output))
        assertEquals(body, Files.readString(holder))
        Files.writeString(root.resolve("build.gradle"), script + "dependencies { compileOnly 'demo:external:1' }\n")
        val held = NeoBackportDeveloper.execute(request)
        assertEquals("SOURCE_BLOCKED_NOT_BUILT", held.status, held.text())
        assertTrue("verify external classpath" in held.text())
        assertTrue(!Files.exists(output))
        assertEquals(body, Files.readString(holder))
    }
}
