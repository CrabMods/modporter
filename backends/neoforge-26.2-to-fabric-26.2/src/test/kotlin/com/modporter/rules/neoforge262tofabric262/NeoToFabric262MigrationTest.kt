package com.modporter.rules.neoforge262tofabric262

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PipelineResult
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.report.ReportGenerator
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePackProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.ServiceLoader
import kotlin.io.path.readText
import kotlin.io.path.writeText

class NeoToFabric262MigrationTest {
    @TempDir lateinit var temp: Path

    private val main = "${JAVA}demo/Main.java"
    private val events = "${JAVA}demo/Handlers.java"
    private val client = "${JAVA}demo/Client.java"
    private val wrapper = "gradle/wrapper/gradle-wrapper.properties"
    private val toml = """
        modLoader="javafml"
        loaderVersion="[1,)"
        license="MIT"
        [[mods]]
        modId="${'$'}{mod_id}"
        version="${'$'}{mod_version}"
        displayName="A # test" # outside the string
        [[dependencies.${'$'}{mod_id}]]
        modId="neoforge"
        type="required"
        versionRange="[26.2.0.95,)"
        [[dependencies.port_test]]
        modId="minecraft"
        type="required"
        versionRange="[26.2]"
    """.trimIndent() + "\n"

    private val mod = """
        package demo;
        import net.neoforged.fml.common.Mod;
        import net.neoforged.neoforge.common.NeoForge;
        import net.neoforged.neoforge.event.server.ServerStartedEvent;
        @Mod(Main.ID)
        public final class Main {
            public static final String ID = "port_test";
            public Main() { NeoForge.EVENT_BUS.addListener(this::started); }
            private void started(ServerStartedEvent e) {
                // e.getServer() in a comment
                if (((e)).getServer() == null) throw new AssertionError("e.getServer()");
            }
        }
    """.trimIndent()

    private val commands = """
        package demo;
        import net.neoforged.bus.api.SubscribeEvent;
        import net.neoforged.fml.common.EventBusSubscriber;
        import net.neoforged.neoforge.event.RegisterCommandsEvent;
        @EventBusSubscriber(modid = "port_test")
        public class Handlers {
            public Handlers() { throw new AssertionError(); }
            @SubscribeEvent
            public static void commands(RegisterCommandsEvent e) {
                System.out.println(e.getDispatcher());
                System.out.println(e.getBuildContext());
                System.out.println(e.getCommandSelection());
            }
        }
    """.trimIndent()

    private val clientHook = """
        package demo;
        import net.neoforged.api.distmarker.Dist;
        import net.neoforged.bus.api.SubscribeEvent;
        import net.neoforged.fml.common.EventBusSubscriber;
        import net.neoforged.neoforge.client.event.ClientTickEvent;
        @EventBusSubscriber(modid = "port_test", value = Dist.CLIENT)
        public final class Client {
            public Client() { throw new AssertionError("never construct"); }
            @SubscribeEvent public static void tick(ClientTickEvent.Post event) {}
        }
    """.trimIndent()

    private val items = """
        package demo;
        import net.minecraft.world.item.Item;
        import net.neoforged.fml.common.Mod;
        import net.neoforged.bus.api.IEventBus;
        import net.neoforged.neoforge.registries.DeferredItem;
        import net.neoforged.neoforge.registries.DeferredRegister;
        @Mod("port_test")
        public class Main {
            private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("port_test");
            private static final DeferredItem<Item> FIRST = ITEMS.registerSimpleItem("first");
            private static final DeferredItem<Item> SECOND = ITEMS.registerSimpleItem("second");
            public Main(IEventBus bus) { ITEMS.register(bus); }
            public Item item() { return FIRST.get(); }
        }
    """.trimIndent()

    // Unit controls supply symbols explicitly. The standalone smoke uses actual locked SDKs.
    private class FixtureSymbols(private val missing: String? = null) : Symbols {
        override fun callback(api: String, field: String, listener: String, method: String,
                              descriptor: String, signature: String?) {
            require(listener != missing && method != missing && descriptor.endsWith(")V"))
        }
        override fun source(owner: String) {
            require(owner.startsWith("net.neoforged.") && owner != missing) { "Missing source $owner" }
        }
        override fun genericSubinterface(owner: String, base: String) {
            require(owner != missing && base != missing)
        }
        override fun getter(owner: String, name: String, descriptor: String) {
            source(owner)
            require(name != missing && descriptor.startsWith("()L"))
        }
        override fun target(owner: String, member: String, descriptor: String, static: Boolean, signature: String?) {
            require((owner.startsWith("net.fabricmc.") || owner.startsWith("net.minecraft.")) &&
                member != missing && owner != missing) { "Missing target $owner.$member" }
        }
    }

    private fun write(root: Path, path: String, text: String) {
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        file.writeText(text)
    }

    private fun project(kts: Boolean = false): Path {
        val root = Files.createTempDirectory(temp, "case-").toRealPath()
        val ext = if (kts) ".gradle.kts" else ".gradle"
        write(root, "settings$ext", """
            pluginManagement {
                repositories {
                    maven { url = uri("https://maven.neoforged.net/releases") }
                    gradlePluginPortal()
                }
            }
            rootProject.name = "port_test"
        """.trimIndent())
        write(root, "build$ext", if (kts) """
            plugins {
                java
                id("net.neoforged.moddev") version "2.0.151"
            }
            version = "1.2.3"
            neoForge { version = "26.2.0.95" }
        """.trimIndent() else """
            plugins {
                id 'java-library'
                id 'net.neoforged.moddev' version '2.0.151'
            }
            group = project.mod_group_id
            version = project.mod_version
            java.toolchain.languageVersion = JavaLanguageVersion.of(25)
            neoForge {
                version = project.neo_version
                mods { port_test { sourceSet(sourceSets.main) } }
            }
        """.trimIndent())
        write(root, "gradle.properties", """
            # keep me
            org.gradle.jvmargs=-Xmx2G
            minecraft_version=26.2
            neo_version=26.2.0.95
            mod_id=port_test
            mod_group_id=demo
            mod_version=1.2.3
        """.trimIndent())
        write(root, wrapper, "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.2.1-bin.zip\n")
        write(root, TOML, toml)
        write(root, main, mod)
        return root
    }

    private fun snapshot(root: Path) = Files.walk(root).use { paths ->
        paths.toList().associate { root.relativize(it).toString() to
            if (Files.isDirectory(it)) null else Files.readAllBytes(it).toList() }
    }

    private fun refuse(root: Path, rule: Rule? = null, sdk: Symbols = FixtureSymbols()) {
        val before = snapshot(root)
        val pass = AtomicMigration(sdk)
        for (preview in listOf(true, false)) {
            val result = if (preview) pass.analyze(root) else pass.apply(root)
            assertEquals(before, snapshot(root), "A refused migration touched the input tree")
            assertEquals(1, result.refusals.size, result.toString())
            if (rule != null) assertEquals(rule.id, result.refusals.single().ruleId, result.refusals.toString())
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty() &&
                result.fallbacks.isEmpty() && result.skipped.isEmpty())
        }
    }

    private fun accept(root: Path) {
        val pass = AtomicMigration(FixtureSymbols())
        val before = snapshot(root)
        val preview = pass.analyze(root)
        assertEquals(before, snapshot(root))
        assertEquals(0, preview.errorCount, preview.refusals.toString())
        val result = pass.apply(root)
        assertEquals(preview, result)
        assertTrue(result.changes.isNotEmpty() && result.fallbacks.isEmpty() && result.skipped.isEmpty())
        assertTrue(result.changes.all { it.ruleId in result.registeredRuleIds })
    }

    @Test fun serviceAndSdkAreMandatory() {
        val edge = requireNotNull(MigrationRoutes.get("neoforge-26.2-to-fabric-26.2"))
        val context = MigrationContext(edge, PlatformProfiles.get(edge.source), PlatformProfiles.get(edge.target))
        val provider = ServiceLoader.load(RulePackProvider::class.java).single { it.id == edge.rulePacks.single() }
        assertTrue(provider is NeoToFabric262RulePackProvider)
        val pass = provider.create(context, PipelineOptions(offline = true)).single()
        val root = project()
        val before = snapshot(root)
        for (preview in listOf(true, false)) {
            val result = if (preview) pass.analyze(root) else pass.apply(root)
            assertEquals(before, snapshot(root), "Missing SDK refusal touched the input tree")
            assertEquals(1, result.refusals.size, result.toString())
            assertEquals(Rule.SDK.id, result.refusals.single().ruleId, result.toString())
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty() &&
                result.fallbacks.isEmpty() && result.skipped.isEmpty())
        }
    }

    @Test fun groovyBuildMetadataAndListener() {
        val root = project()
        accept(root)
        val build = root.resolve("build.gradle").readText()
        assertTrue(build.contains("net.fabricmc.fabric-loom") && build.contains("0.161.0+26.2") &&
            build.contains("java-library") && build.contains("group = \"demo\"") && !build.contains("mappings"))
        val props = root.resolve("gradle.properties").readText()
        assertTrue(props.contains("# keep me") && props.contains("loader_version=0.19.5") && !props.contains("neo_version"))
        assertTrue(root.resolve(wrapper).readText().contains("gradle-9.5.0-bin.zip"))
        assertTrue(root.resolve("settings.gradle").readText().contains("https://maven.fabricmc.net/"))
        val json = Json.parseToJsonElement(root.resolve("${RES}fabric.mod.json").readText()).jsonObject
        assertEquals("A # test", json.getValue("name").jsonPrimitive.content)
        assertEquals("1.2.3", json.getValue("version").jsonPrimitive.content)
        assertEquals("26.2", json.getValue("depends").jsonObject.getValue("minecraft").jsonPrimitive.content)
        assertFalse(Files.exists(root.resolve(TOML)))
        val code = root.resolve(main).readText()
        assertTrue(code.contains("SERVER_STARTED.register(this::started)") && code.contains("if (e == null)"))
        assertTrue(code.contains("// e.getServer() in a comment") && code.contains("\"e.getServer()\""))
        assertFalse(code.contains("net.neoforged"))
        assertTrue(root.resolve("${JAVA}demo/MainFabricModInitializer.java").readText().contains("new Main();"))
    }

    @Test fun kotlinDslAndUnrelatedNamesStayIndependent() {
        val root = project(true)
        val code = "package demo; class User { static class NeoForge {} String s = \"Class.forName(foo)\"; }"
        write(root, "${JAVA}demo/User.java", code)
        accept(root)
        assertEquals(code, root.resolve("${JAVA}demo/User.java").readText())
        assertTrue(root.resolve("build.gradle.kts").readText().contains("JavaLanguageVersion.of(25)"))
        assertTrue(root.resolve("settings.gradle.kts").readText().contains("maven.fabricmc.net"))
    }

    @Test fun staticSubscribersAreNeverConstructedAndClientIsIsolated() {
        val root = project()
        write(root, events, commands)
        write(root, client, clientHook)
        accept(root)
        val common = root.resolve("${JAVA}demo/HandlersFabricSubscriber.java").readText()
        assertTrue(common.contains("CommandRegistrationCallback.EVENT.register(Handlers::commands)"))
        assertFalse(common.contains("new Handlers") || common.contains("ClientTickEvents"))
        val hook = root.resolve("${JAVA}demo/ClientFabricSubscriber.java").readText()
        assertTrue(hook.contains("onInitializeClient()") && hook.contains("END_CLIENT_TICK.register(Client::tick)"))
        assertFalse(hook.contains("new Client"))
        assertTrue(root.resolve(client).readText().contains("throw new AssertionError"))
        val body = root.resolve(events).readText()
        assertTrue(body.contains("println(e);") && body.contains("println(mpBuildContext);") && body.contains("println(mpSelection);"))
        val json = Json.parseToJsonElement(root.resolve("${RES}fabric.mod.json").readText()).jsonObject
        val entries = json.getValue("entrypoints").jsonObject
        assertEquals(listOf("demo.MainFabricModInitializer", "demo.HandlersFabricSubscriber"),
            entries.getValue("main").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("demo.ClientFabricSubscriber", entries.getValue("client").jsonArray.single().jsonPrimitive.content)
    }

    @Test fun itemRegistrationRetainsOrderAndKeyIdentity() {
        val root = project()
        write(root, main, items)
        accept(root)
        val code = root.resolve(main).readText()
        assertTrue(code.contains("public Main()") && code.contains("return FIRST;"))
        assertTrue(code.indexOf("public Main()") < code.indexOf("mpKey_FIRST") &&
            code.indexOf("mpKey_FIRST") < code.indexOf("mpKey_SECOND"))
        assertTrue(code.contains("setId(mpKey_FIRST)") && code.contains("ITEM, mpKey_FIRST,"))
        assertEquals(2, Regex("Registry[.]register").findAll(code).count())
        assertFalse(code.contains("Deferred"))
    }

    @Test fun rejectHolderReadsReachableBeforeTheRegistrationEvent() {
        val field = items.replace("public Main(", "Item observed; public Main(")
        for (code in listOf(
            field.replace("ITEMS.register(bus);", "ITEMS.register(bus); observed = item();"),
            field.replace("ITEMS.register(bus);", "ITEMS.register(bus); try { observed = item(); } catch (RuntimeException ignored) {}"),
            field.replace("public Main(", "void helper() { observed = item(); } public Main(")
                .replace("ITEMS.register(bus);", "ITEMS.register(bus); helper();"),
            field.replace("ITEMS.register(bus);", "ITEMS.register(bus); observed = ((java.util.function.Supplier<Item>) this::item).get();"),
            field.replace("Item observed;", "Item observed = item();"),
            field.replace("Item observed;", "Item observed; { observed = item(); }"),
            field.replace("public Item item()", "static { item(); } public static Item item()"),
            field.replace("ITEMS.register(bus);", "ITEMS.register(bus); observed = FIRST.get();")
        )) {
            val root = project()
            write(root, main, code)
            refuse(root, Rule.REGISTRY)
        }
    }

    @Test fun allowHolderReadsFromRegisteredServerListener() {
        val root = project()
        write(root, main, items.replace("package demo;", """
            package demo;
            import net.neoforged.neoforge.common.NeoForge;
            import net.neoforged.neoforge.event.server.ServerStartedEvent;
        """.trimIndent()).replace("ITEMS.register(bus);", "ITEMS.register(bus); NeoForge.EVENT_BUS.addListener(this::started);")
            .replace("public Item item() { return FIRST.get(); }",
                "private void started(ServerStartedEvent e) { if (FIRST.get() == null) throw new AssertionError(); }"))
        accept(root)
        val code = root.resolve(main).readText()
        assertTrue(code.contains("SERVER_STARTED.register(this::started)") && code.contains("if (FIRST == null)"))
    }

    @Test fun refuseAmbiguousDslAndUnsupportedPlugins() {
        for (addition in listOf("\nneoForge { version = project.neo_version }", "\napply from: 'other.gradle'",
            "\nrepositories { mavenLocal() }", "\ndependencies { implementation 'a:b:c' }",
            "\n/* unterminated", "\nplugins { id 'example' }")) {
            val root = project()
            Files.writeString(root.resolve("build.gradle"), addition, java.nio.file.StandardOpenOption.APPEND)
            refuse(root, Rule.BUILD)
        }
        val root = project()
        val script = root.resolve("build.gradle")
        script.writeText(script.readText().replace("id 'java-library'", "id 'unreviewed'"))
        refuse(root, Rule.BUILD)
        val mixed = project()
        write(mixed, "settings.gradle.kts", "")
        refuse(mixed, Rule.BUILD)
        val policy = project()
        write(policy, "settings.gradle", "dependencyResolutionManagement { repositoriesMode.set(FAIL_ON_PROJECT_REPOS) }")
        refuse(policy, Rule.BUILD)
    }

    @Test fun sharedParserKeepsCommentsAndRejectsWrongOwnersAndTemplates() {
        for (kts in listOf(false, true)) {
            val suffix = if (kts) ".gradle.kts" else ".gradle"
            val root = project(kts)
            val script = root.resolve("build$suffix")
            val comment = "// neoForge { version = wrong }"
            val inline = "/* plugins { } */"
            script.writeText(comment + "\n" + script.readText().replace("neoForge {", "neoForge $inline {"))
            accept(root)
            assertTrue(script.readText().startsWith("$comment\n$inline\n"))

            for (transform in listOf<(String) -> String>(
                { it.replace("neoForge {", "outer { neoForge {") + "\n}" },
                { it.replace("2.0.151", "${'$'}{pluginVersion}") },
                { it.replace("neoForge {", "neoForge { ignored ->") },
                { it.replace("plugins {", "plugins { id(\"extra\")\n") },
            )) {
                val bad = project(kts)
                val build = bad.resolve("build$suffix")
                build.writeText(transform(build.readText()))
                refuse(bad, Rule.BUILD)
            }
        }
    }

    @Test fun refuseDuplicateEscapedPropertiesAndUnknownWrapper() {
        for (line in listOf("neo_version=26.2.0.95", "neo\\u005fversion=bad", "loader_version=0.1", "custom=x\\")) {
            val root = project()
            Files.writeString(root.resolve("gradle.properties"), "\n$line", java.nio.file.StandardOpenOption.APPEND)
            refuse(root, Rule.PROPERTIES)
        }
        val root = project()
        write(root, wrapper, "distributionUrl=https://example.org/gradle-9.2.1-bin.zip")
        refuse(root, Rule.WRAPPER)
    }

    @Test fun refuseMissingAmbiguousAndUnsupportedMetadata() {
        for (text in listOf(toml.replace("license=\"MIT\"", ""), toml.replace("MIT", " "),
            toml.replace("required", "optional"), toml.replace("minecraft", "unbound"),
            toml.replace("[26.2]", "[26.1,26.3)"), toml.replace("mod_id", "unknown"),
            toml + "side=\"CLIENT\"", toml + "type=\"required\"", toml + "[[mods]]",
            toml + "[[mixins]]\nconfig=\"hooks.json\"", toml + "[[accessTransformers]]\nfile=\"rules.cfg\"")) {
            val root = project()
            write(root, TOML, text)
            refuse(root, Rule.METADATA)
        }
    }

    @Test fun refuseAccessTransformersMixinsCoremodsAndOutputCollisions() {
        for (name in listOf("META-INF/accesstransformer.cfg", "META-INF/coremods.json", "META-INF/services/example",
            "port_test.mixins.json", "other.accesswidener", "fabric.mod.json", "hooks.json")) {
            val root = project()
            write(root, RES + name, """{"mixins":["Hook"]}""")
            refuse(root, Rule.METADATA)
        }
        val root = project()
        write(root, "${JAVA}demo/MainFabricModInitializer.java", "package demo; class MainFabricModInitializer {}")
        refuse(root, Rule.ENTRY)
    }

    @Test fun rejectEscapedRegistryAndBusBeforeWriting() {
        for (code in listOf(items.replace("second", "first"), items.replace("return FIRST.get()", "return FIRST"),
            items.replace("ITEMS.register(bus);", "ITEMS.register(bus); use(bus);"),
            items.replace("private static final DeferredItem", "public static final DeferredItem"),
            items.replace("createItems(\"port_test\")", "createItems(\"elsewhere\")"),
            items.replace("ITEMS.register(bus);", "if (true) ITEMS.register(bus);"))) {
            val root = project()
            write(root, main, code)
            refuse(root)
        }
    }

    @Test fun refuseLexicalShadowingAndPreserveOtherMethodScopes() {
        for (code in listOf(mod.replace("public Main()", "Object NeoForge; public Main()"),
            mod.replace("public Main() {", "public Main() { Object NeoForge = null;"),
            mod.replace("void started", "<ServerStartedEvent> void started"),
            mod.replace("public Main()", "static class NeoForge {} public Main()"),
            mod.replace("public Main() {", "public Main() { class NeoForge {}"),
            mod.replace("public Main() {", "public Main() { java.util.function.Consumer<String> c = NeoForge -> {};"))) {
            val root = project()
            write(root, main, code)
            refuse(root)
        }
        val root = project()
        write(root, main, mod.replace("public Main()", "void unrelated(int NeoForge) {} public Main()"))
        accept(root)
        assertTrue(root.resolve(main).readText().contains("unrelated(int NeoForge)"))
    }

    @Test fun refuseParenthesizedLookupConcatenationAndDynamicOwners() {
        for (expr in listOf("Class.forName(((\"net.neoforged.fml.common.Mod\")))",
            "(ClassLoader.getSystemClassLoader()).loadClass((\"net.\" + \"neoforged.fml.ModList\"))",
            "Class.forName((name))", "(Main.class).getDeclaredMethod(((\"started\")))",
            "Main.class.getConstructor()", "Class.forName((\"net/neoforged/fml/ModList\"))")) {
            val root = project()
            write(root, "${JAVA}demo/Lookup.java",
                "package demo; class Lookup { Object lookup(String name) throws Exception { return $expr; } }")
            refuse(root, Rule.REFLECTION)
        }
        val root = project()
        write(root, "${JAVA}demo/Lookup.java",
            """package demo; class Lookup { Object lookup() throws Exception { return Class.forName((("java.lang.String"))); } }""")
        accept(root)
    }

    @Test fun rejectUnprovenEntrypointsAndResidualOwners() {
        for (code in listOf(mod.replace("public Main()", "private Main()"),
            mod.replace("public Main()", "public Main(int unsupported)"),
            mod.replace("@Mod(Main.ID)", "@Mod(\"conflicting\")"),
            mod.replace("import net.neoforged.fml.common.Mod;", "import net.neoforged.fml.common.*;"),
            mod.replace("public Main()", "public Main(String arg) {} public Main()"),
            mod.replace("public Main()", "net.minecraft.client.Minecraft client; public Main()"))) {
            val root = project()
            write(root, main, code)
            refuse(root)
        }
        val unresolved = project()
        write(unresolved, "${JAVA}demo/Lost.java", """package demo; @EventBusSubscriber(modid="port_test") class Lost {}""")
        refuse(unresolved, Rule.SCOPE)
        val root = project()
        write(root, "${JAVA}demo/Call.java", "package demo; class Call { void run() { Handlers.commands(null); } }")
        write(root, events, commands)
        refuse(root, Rule.SCOPE)
    }

    @Test fun staticServerTickRequiresAProvenVoidHandler() {
        val root = project()
        val tick = commands.replace("net.neoforged.neoforge.event.RegisterCommandsEvent",
            "net.neoforged.neoforge.event.tick.ServerTickEvent")
            .replace("RegisterCommandsEvent e", "ServerTickEvent.Pre e")
            .replace("e.getDispatcher()", "e.getServer()")
            .replace("e.getBuildContext()", "e.getServer()")
            .replace("e.getCommandSelection()", "e.getServer()")
        write(root, events, tick)
        accept(root)
        assertTrue(root.resolve("${JAVA}demo/HandlersFabricSubscriber.java").readText()
            .contains("START_SERVER_TICK.register(Handlers::commands)"))
        val bad = project()
        write(bad, events, tick.replace("void commands", "int commands"))
        refuse(bad, Rule.EVENT)
    }

    @Test fun refuseEventEscapeWrongSideAndCommandCapture() {
        for (code in listOf(commands.replace("e.getDispatcher()", "e"), commands.replace("e.getBuildContext()", "e.other()"),
            commands.replace("e.getCommandSelection()", "e.getCommandSelection(1)"),
            commands.replace("System.out.println(e.getDispatcher());", "int mpSelection = 0;"),
            commands.replace("public static void", "public void"),
            commands.replace("@SubscribeEvent", "@SubscribeEvent(receiveCanceled = true)"))) {
            val root = project()
            write(root, events, code)
            refuse(root)
        }
        val root = project()
        write(root, client, clientHook.replace(", value = Dist.CLIENT", ""))
        refuse(root, Rule.CLIENT)
    }

    @Test fun lateFailureDiscardsAllEditsAndStateIsNotReused() {
        val root = project()
        write(root, client, clientHook)
        val stray = "${JAVA}demo/Z.java"
        write(root, stray, "package demo; class Z { Object x = net.neoforged.fml.ModList.get(); }")
        refuse(root, Rule.VALIDATE)
        write(root, stray, "package demo; class Z {}")
        accept(root)
    }

    @Test fun missingSdkProofRefusesEvenAfterEarlierPlanning() {
        for (name in listOf(MOD, "SERVER_STARTED", "onInitialize", "onInitializeClient")) {
            val root = project()
            write(root, client, clientHook)
            refuse(root, Rule.SDK, FixtureSymbols(name))
        }
    }

    @Test fun reportsAreIndependentOfHostPathsAndExceptionPayloads() {
        val roots = listOf(project(), project())
        val reports = roots.map { root ->
            val good = AtomicMigration(FixtureSymbols()).analyze(root)
            assertEquals(0, good.errorCount)
            assertTrue(good.changes.any { it.file.toString() == main })
            assertTrue(good.changes.all { !it.file.isAbsolute && '\\' !in it.file.toString() })
            val sdk = object : Symbols by FixtureSymbols() {
                override fun source(owner: String) {
                    throw IllegalArgumentException("secret-canary ${root.resolve(main)} ${temp.resolve("private.jar")}")
                }
            }
            val bad = AtomicMigration(sdk).analyze(root)
            assertEquals(main, bad.refusals.single().file.toString())
            assertEquals(Rule.SDK.id, bad.refusals.single().ruleId)
            // The shared Markdown writer lists individual edits only below HIGH.
            val visible = good.copy(changes = good.changes.map { it.copy(confidence = Confidence.MEDIUM) })
            val result = PipelineResult(listOf(visible, bad), dryRun = true)
            val json = Files.createTempFile(temp, "report-", ".json")
            val markdown = Files.createTempFile(temp, "report-", ".md")
            val writer = ReportGenerator()
            writer.generateRuleReport(result, json)
            writer.generate(result, markdown)
            val decision = Json.parseToJsonElement(json.readText()).jsonObject.getValue("passes").jsonArray
                .last().jsonObject.getValue("refusals").jsonArray.single().jsonObject
            assertEquals(main, decision.getValue("file").jsonPrimitive.content)
            assertTrue(markdown.readText().contains("**$main:"))
            listOf(json.readText(), markdown.readText()).also { texts ->
                for (text in texts) for (canary in listOf("secret-canary", "private.jar",
                    temp.fileName.toString(), root.fileName.toString())) assertFalse(text.contains(canary))
            }
        }
        assertEquals(reports.first(), reports.last())
    }

    private val generated = "${RES}fabric.mod.json"

    private fun publication(root: Path) = Plan(root, FixtureSymbols()).also { plan ->
        plan.inspect()
        plan.read("gradle.properties")
        plan.stage(main, "rewritten", Rule.ENTRY, "Replace source")
        plan.stage(generated, "complete", Rule.METADATA, "Create descriptor", create = true)
        plan.stage(TOML, null, Rule.METADATA, "Retire descriptor")
        plan.verify()
    }

    @Test fun lateEditsAndSameByteReplacementsAreNeverRetired() {
        for (path in listOf(main, TOML)) for (replace in listOf(false, true)) {
            val root = project()
            val file = root.resolve(path)
            val before = snapshot(root)
            val plan = publication(root)
            val saved = temp.resolve(root.fileName.toString() + ".saved")
            val error = assertThrows(IOException::class.java) {
                plan.commit { target ->
                    if (target == file) {
                        if (path == TOML) {
                            assertEquals("rewritten", root.resolve(main).readText())
                            assertEquals("complete", root.resolve(generated).readText())
                        }
                        if (replace) {
                            Files.move(file, saved)
                            Files.copy(saved, file)
                        } else file.writeText("concurrent edit")
                    }
                }
            }
            assertTrue(error.suppressed.isEmpty())
            if (!replace) assertEquals("concurrent edit", file.readText())
            else assertFalse(Files.isSameFile(file, saved))
            val key = root.relativize(file).toString()
            assertEquals(before - key, snapshot(root) - key)
        }
    }

    @Test fun neverPublishOverCompetingCreatorOrReplacedParent() {
        val root = project()
        val plan = publication(root)
        assertThrows(IOException::class.java) {
            plan.commit { path -> if (path == root.resolve(generated)) path.writeText("competing file") }
        }
        assertEquals("competing file", root.resolve(generated).readText())
        assertEquals(mod, root.resolve(main).readText())
        assertEquals(toml, root.resolve(TOML).readText())

        val other = project()
        val transaction = publication(other)
        val file = other.resolve(TOML)
        val prior = temp.resolve("previous-parent")
        assertThrows(IOException::class.java) {
            transaction.commit { path ->
                if (path == file) {
                    Files.move(file.parent, prior)
                    Files.createDirectory(file.parent)
                    // Preserve both the file key and content, changing only the parent.
                    Files.move(prior.resolve(file.fileName), file)
                }
            }
        }
        assertEquals(toml, file.readText())
        assertEquals(mod, other.resolve(main).readText())
        assertFalse(Files.exists(other.resolve(generated)))
    }

    @Test fun rollbackLeavesInterveningEditsAndReplacementsAlone() {
        for (path in listOf(main, generated)) for (replace in listOf(false, true)) {
            val root = project()
            val plan = publication(root)
            val file = root.resolve(path)
            val error = assertThrows(IOException::class.java) {
                plan.commit { target ->
                    if (target == root.resolve(TOML)) {
                        if (replace) {
                            val saved = Files.move(file, temp.resolve(root.fileName.toString() + ".saved"))
                            Files.copy(saved, file)
                        } else file.writeText("later work")
                        throw IOException("injected failure at $target")
                    }
                }
            }
            assertEquals(1, error.suppressed.size)
            assertFalse(error.stackTraceToString().contains(root.toString()))
            assertEquals(if (!replace) "later work" else if (path == main) "rewritten" else "complete", file.readText())
            if (path != main) assertEquals(mod, root.resolve(main).readText())
            if (path != generated) assertFalse(Files.exists(root.resolve(generated)))
            assertEquals(toml, root.resolve(TOML).readText())
        }
    }

    @Test fun finalValidationFailureRestoresRetiredInputAndRemovesNewOutput() {
        val root = project()
        val plan = publication(root)
        val before = snapshot(root)
        assertThrows(IOException::class.java) {
            plan.commit { path ->
                if (path == root.resolve(TOML)) root.resolve("gradle.properties").writeText("later work")
            }
        }
        assertEquals("later work", root.resolve("gradle.properties").readText())
        assertEquals(before - "gradle.properties", snapshot(root) - "gradle.properties")
    }

    private fun recoverySlot(file: Path) = Files.list(file.parent).use { paths ->
        paths.toList().single { it.fileName.toString().startsWith(".modporter-") }
    }

    @Test fun occupiedOriginalPreservesBothEntries() {
        val root = project()
        val file = root.resolve(main)
        val prior = Files.createLink(temp.resolve("prior"), file)
        val foreign = Files.writeString(temp.resolve("foreign"), "other work")
        val plan = publication(root)
        val error = assertThrows(IOException::class.java) {
            plan.commit { target ->
                if (target == file) Files.createLink(recoverySlot(file).resolve(file.fileName), foreign)
            }
        }
        assertEquals(1, error.suppressed.size)
        assertTrue(Files.isSameFile(file, prior))
        assertEquals(mod, file.readText())
        assertTrue(Files.isSameFile(recoverySlot(file).resolve(file.fileName), foreign))
        assertEquals("other work", foreign.readText())
        assertFalse(Files.exists(root.resolve(generated)))
        assertEquals(toml, root.resolve(TOML).readText())
    }

    @Test fun occupiedWithdrawalPreservesOutputAndOriginal() {
        val root = project()
        val file = root.resolve(main)
        val prior = Files.createLink(temp.resolve("prior"), file)
        val foreign = Files.writeString(temp.resolve("foreign"), "other work")
        val plan = publication(root)
        val error = assertThrows(IOException::class.java) {
            plan.commit { target ->
                if (target == root.resolve(generated)) {
                    Files.createLink(recoverySlot(file).resolve("withdrawn.tmp"), foreign)
                    throw IOException("stop after first install")
                }
            }
        }
        assertEquals(1, error.suppressed.size)
        val slot = recoverySlot(file)
        assertTrue(Files.isSameFile(slot.resolve("withdrawn.tmp"), foreign))
        assertEquals("other work", foreign.readText())
        assertTrue(Files.isSameFile(slot.resolve(file.fileName), prior))
        assertEquals(mod, prior.readText())
        assertTrue(Files.isSameFile(file, slot.resolve("staged.tmp")))
        assertEquals("rewritten", file.readText())
        assertFalse(Files.exists(root.resolve(generated)))
        assertEquals(toml, root.resolve(TOML).readText())
    }

    @Test fun changedRecoveryCopyCannotReplaceTheInstalledFile() {
        val root = project()
        val file = root.resolve(main)
        val plan = publication(root)
        val error = assertThrows(IOException::class.java) {
            plan.commit { target ->
                if (target == root.resolve(generated)) {
                    recoverySlot(file).resolve(file.fileName).writeText("untrusted replacement")
                    throw IOException("stop after first install")
                }
            }
        }
        assertEquals(1, error.suppressed.size)
        assertEquals("rewritten", file.readText())
        assertFalse(Files.exists(root.resolve(generated)))
    }

    @Test fun publicationExposesCompleteNewFilesAndCleansPrivateSlots() {
        val root = project()
        val order = mutableListOf<Path>()
        publication(root).commit { target ->
            order.add(target)
            if (target == root.resolve(generated)) assertFalse(Files.exists(target))
            if (target == root.resolve(TOML)) assertEquals("complete", root.resolve(generated).readText())
        }
        assertEquals(listOf(main, generated, TOML).map { root.resolve(it) }, order)
        assertEquals("rewritten", root.resolve(main).readText())
        assertFalse(Files.exists(root.resolve(TOML)))
        assertTrue(Files.walk(root).use { paths -> paths.noneMatch { it.fileName.toString().startsWith(".modporter-") } })
    }
    @Test fun getterRewritesCannotLeaveBareStatementsOrVoidLambdas() {
        for (statement in listOf("e.getServer();", "Runnable probe = () -> e.getServer();",
            "for (; false; e.getServer()) {}", "Runnable probe = () -> { e.getServer(); };")) {
            val root = project()
            write(root, main, mod.replace("// e.getServer() in a comment", statement))
            refuse(root, Rule.EVENT)
        }
    }

    @Test fun unrelatedCallsAndReferencesDoNotVetoTheCallback() {
        val root = project()
        write(root, client, clientHook)
        write(root, "${JAVA}demo/Clock.java", """
            package demo;
            class Clock { void tick() {} void tick(int n) {} }
        """.trimIndent())
        write(root, "${JAVA}demo/Use.java", """
            package demo;
            class Use { void run(Clock clock) {
                clock.tick(); clock.tick(1); Runnable r = clock::tick;
            } }
        """.trimIndent())
        accept(root)
        val other = project()
        write(other, client, clientHook)
        write(other, "${JAVA}demo/Use.java", "package demo; class Use { void run() { unknown.tick(null); } }")
        refuse(other, Rule.SCOPE)
    }

    @Test fun methodReferenceScopesRespectLexicalShadowingAndUnknownOwners() {
        val root = project()
        write(root, client, clientHook)
        write(root, "${JAVA}demo/Clock.java", "package demo; class Clock { void tick() {} }")
        write(root, "${JAVA}demo/Use.java", """
            package demo;
            class Use {
                void run(Clock Client) { Runnable first = Client::tick; }
                void again() { Clock clock = new Clock(); Runnable second = clock::tick; }
            }
        """.trimIndent())
        accept(root)
        for (body in listOf("void run() { Object r = unknown::tick; }",
            "void run(Client Clock) { Object r = Clock::tick; }",
            "void run() { Object r = Client::tick; }",
            "void run(Clock clock) { { Clock clock2 = clock; } Object r = clock2::tick; }")) {
            val other = project()
            write(other, client, clientHook)
            write(other, "${JAVA}demo/Clock.java", "package demo; class Clock { void tick() {} }")
            write(other, "${JAVA}demo/Use.java", "package demo; class Use { $body }")
            refuse(other, Rule.SCOPE)
        }
    }

    @Test fun deferredReadsMustRemainValueExpressions() {
        for (statement in listOf("Runnable probe = () -> FIRST.get();", "FIRST.get();",
            "Runnable probe = () -> { FIRST.get(); };", "for (FIRST.get(); ; ) break;",
            "for (int n = 0; n++ < 1; FIRST.get()) {}")) {
            val root = project()
            write(root, main, items.replace("public Item item()", "public void inspect() { $statement } public Item item()"))
            refuse(root, Rule.REGISTRY)
        }
    }

    @Test fun bothRegistryFieldsAreMandatory() {
        for (field in listOf("Registries", "BuiltInRegistries")) {
            val root = project()
            write(root, main, items)
            refuse(root, Rule.SDK, FixtureSymbols("net.minecraft.core.registries.$field"))
        }
    }

    private fun compileSymbols(dir: Path, vararg sources: Path): SdkSymbols {
        val compiler = requireNotNull(javax.tools.ToolProvider.getSystemJavaCompiler())
        assertEquals(0, compiler.run(null, null, null, "--release", "17", "-proc:none",
            "-d", dir.toString(), *sources.map { it.toString() }.toTypedArray()))
        val jar = dir.resolve("fixture.jar")
        java.util.jar.JarOutputStream(Files.newOutputStream(jar)).use { out ->
            Files.walk(dir).use { paths ->
                paths.filter { it.toString().endsWith(".class") }.forEach {
                    out.putNextEntry(java.util.jar.JarEntry(dir.relativize(it).joinToString("/")))
                    Files.copy(it, out)
                    out.closeEntry()
                }
            }
        }
        return SdkSymbols(emptyList(), listOf(jar))
    }

    @Test fun itemRegistrationRequiresMatchingClassFileSignatures() {
        fun registrySymbols(wrong: String): Symbols {
            val dir = Files.createTempDirectory(temp, "registries")
            fun source(pkg: String, name: String, body: String) =
                Files.writeString(dir.resolve("$name.java"), """
                    package net.minecraft.$pkg;
                    import net.minecraft.core.*;
                    import net.minecraft.resources.*;
                    import net.minecraft.world.item.*;
                    public $body
                """.trimIndent())
            fun type(position: String) = if (position == wrong) "Block" else "Item"
            val sdk = compileSymbols(dir,
                source("world.item", "Block", "class Block {}"),
                source("resources", "Identifier", "class Identifier {}"),
                source("core", "DefaultedRegistry", if (wrong == "superinterface")
                    "interface DefaultedRegistry<T> extends Registry<Block> {}"
                else "interface DefaultedRegistry<T> extends Registry<T> {}"),
                source("core", "Registry", """
                    interface Registry<V> {
                        static <V, T extends V> T register(Registry<V> r, ResourceKey<${if (wrong == "register") "Block" else "V"}> k, T v) { return v; }
                    }"""),
                source("resources", "ResourceKey", """
                    class ResourceKey<T> {
                        public static <T> ResourceKey<${if (wrong == "create") "Block" else "T"}> create(
                            ResourceKey<? extends Registry<T>> r, Identifier id) { return null; }
                    }"""),
                source("world.item", "Item", """
                    class Item {
                        public static class Properties {
                            public Properties setId(ResourceKey<${type("setId")}> key) { return this; }
                        }
                    }"""),
                source("core.registries", "Registries",
                    "class Registries { public static ResourceKey<Registry<${type("key")}>> ITEM; }"),
                source("core.registries", "BuiltInRegistries",
                    "class BuiltInRegistries { public static DefaultedRegistry${if (wrong == "raw") "" else "<${type("registry")}>"} ITEM; }"))
            return object : Symbols by FixtureSymbols() {
                override fun genericSubinterface(owner: String, base: String) = sdk.genericSubinterface(owner, base)
                override fun target(owner: String, member: String, descriptor: String, static: Boolean, signature: String?) {
                    if (member in setOf("ITEM", "create", "register", "setId")) {
                        requireNotNull(signature)
                        sdk.target(owner, member, descriptor, static, signature)
                    }
                }
            }
        }
        val root = project()
        write(root, main, items)
        val valid = AtomicMigration(registrySymbols("")).analyze(root)
        assertEquals(0, valid.errorCount, valid.refusals.toString())
        for (wrong in listOf("superinterface", "registry", "key", "raw", "setId", "create", "register")) {
            refuse(root, Rule.SDK, registrySymbols(wrong))
        }
    }

    @Test fun realClassFilesRequireTheGenericEventAndExactSingleAbstractMethod() {
        fun symbols(listener: String, body: String, register: String = "T"): SdkSymbols {
            val dir = Files.createTempDirectory(temp, "events")
            val base = Files.writeString(dir.resolve("Event.java"), """
                package net.fabricmc.fabric.api.event;
                public abstract class Event<T> { public abstract void register($register listener); }
            """.trimIndent())
            val api = Files.writeString(dir.resolve("Events.java"), """
                package sample;
                import net.fabricmc.fabric.api.event.Event;
                public class Events {
                    public static Event<$listener> START;
                    public interface Start { $body }
                }
            """.trimIndent())
            return compileSymbols(dir, base, api)
        }
        fun verify(sdk: Symbols) = sdk.callback("sample.Events", "START", "sample.Events\$Start",
            "run", "(Ljava/util/List;)V", "(Ljava/util/List<Ljava/lang/String;>;)V")
        val correct = "void run(java.util.List<String> value);"
        verify(symbols("Start", correct))
        for (sdk in listOf(symbols("String", correct), symbols("Start", "void run();"),
            symbols("Start", correct.replace("String", "Integer")), symbols("Start", "$correct void extra();"),
            symbols("Start", correct, "Object"))) {
            assertThrows(RuntimeException::class.java) { verify(sdk) }
        }
    }

    @Test fun postCommitCleanupFailurePreservesTheCommittedResult() {
        val root = project()
        var retained: Path? = null
        val pass = AtomicMigration(FixtureSymbols()) { slot ->
            if (retained == null) {
                retained = slot
                throw IOException("busy")
            }
        }
        val preview = pass.analyze(root)
        val result = pass.apply(root)
        assertEquals(0, result.errorCount)
        assertEquals(preview.changes, result.changes)
        val slot = requireNotNull(retained)
        assertTrue(Files.isDirectory(slot))
        assertTrue(slot.fileName.toString() in result.notes.single().text)
        assertFalse(root.toString() in result.notes.single().text)
        assertTrue(Files.notExists(root.resolve(TOML)) && Files.exists(root.resolve("${RES}fabric.mod.json")))
    }

    @Test fun eventGettersNeedSourceProofAndDistinctSignatures() {
        for (name in listOf("getDispatcher", "getBuildContext", "getCommandSelection", "getServer")) {
            val root = project()
            write(root, events, commands)
            refuse(root, Rule.SDK, FixtureSymbols(name))
        }
        val root = project()
        write(root, events, commands.replace("public static void", "public static synchronized void"))
        refuse(root, Rule.EVENT)
    }

    @Test fun rejectUnownedGradlePluginsGeneratorsAndMixinAliases() {
        for (id in listOf("net.neoforged.gradle.userdev", "net.fabricmc.fabric-loom", "fabric-loom")) {
            val root = project()
            val script = root.resolve("build.gradle")
            script.writeText(script.readText().replace("net.neoforged.moddev", id))
            refuse(root, Rule.BUILD)
        }
        for (path in listOf("gradle/init.gradle", "src/datagen/java/demo/Data.java", "src/generated/resources/data/a.json")) {
            val root = project()
            write(root, path, "{}")
            refuse(root, Rule.LAYOUT)
        }
        for (owner in listOf("net.minecraft.data.DataGenerator", "com.llamalad7.mixinextras.injector.WrapMethod")) {
            val root = project()
            write(root, main, mod.replace("package demo;", "package demo; import $owner;"))
            refuse(root, Rule.SCOPE)
        }
        val root = project()
        write(root, RES + "hooks.json", """{"m\u0069xins":[]}""")
        refuse(root, Rule.METADATA)
    }

    @Test fun lateUnplannedFilesRestoreTheWholeProject() {
        for (extra in listOf("gradle/new.gradle", "${JAVA}demo/Added.java", "${RES}new.bin")) {
            val root = project()
            val plan = publication(root)
            val before = snapshot(root)
            assertThrows(IOException::class.java) {
                plan.commit { if (it == root.resolve(TOML)) write(root, extra, "foreign") }
            }
            assertEquals(before, snapshot(root) - root.relativize(root.resolve(extra)).toString())
            assertEquals("foreign", root.resolve(extra).readText())
        }
    }

    @Test fun refuseLinkedResourceAndAbsoluteInput() {
        val root = project()
        val plan = Plan(root, FixtureSymbols())
        plan.inspect()
        assertThrows(IllegalArgumentException::class.java) { plan.read(root.resolve(main).toString()) }
        Files.createSymbolicLink(root.resolve(RES + "outside"), root.resolve(main))
        refuse(root, Rule.LAYOUT)
    }
}
