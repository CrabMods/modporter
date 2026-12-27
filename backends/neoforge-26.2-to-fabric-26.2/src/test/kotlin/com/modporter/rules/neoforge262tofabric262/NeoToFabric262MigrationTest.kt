package com.modporter.rules.neoforge262tofabric262

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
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
        override fun source(owner: String) {
            require(owner.startsWith("net.neoforged.") && owner != missing) { "Missing source $owner" }
        }
        override fun target(owner: String, member: String, descriptor: String, static: Boolean) {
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
        assertThrows(IllegalArgumentException::class.java) { provider.create(context, PipelineOptions()) }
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
}
