package com.modporter.rules.fabric1192toforge1192

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PipelineResult
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.registry.PhysicalIdentity
import java.security.MessageDigest
import java.util.HexFormat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import com.modporter.report.ReportGenerator
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import com.modporter.rules.RulePacks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.URLClassLoader
import java.util.jar.JarFile
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Base64
import javax.tools.ToolProvider
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FabricToForge1192Test {
    @TempDir lateinit var temp: Path

    private val route = requireNotNull(MigrationRoutes.get("fabric-1.19.2-to-forge-1.19.2"))
    private val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
        allowExperimental = true)
    private val main = "src/main/java/org/example/Bootstrap.java"
    private val bridge = "src/main/java/org/example/BootstrapForgeEntrypoint.java"
    private val client = "src/main/java/org/example/ClientHooks.java"
    private val json = "src/main/resources/fabric.mod.json"
    private val toml = "src/main/resources/META-INF/mods.toml"
    private val pack = "src/main/resources/pack.mcmeta"
    private val wrapper = "gradle/wrapper/gradle-wrapper.properties"

    private lateinit var sdk: SdkPair

    @BeforeAll
    fun compileFixtures(@TempDir root: Path) {
        sdk = FixtureSdks.create(root, context)
    }

    private fun pass(pair: SdkPair? = sdk): Pass = RulePacks.create(route.rulePacks.single(), context, PipelineOptions(sdkPair = pair)).single()

    private fun project(): Path {
        val fixture = Path.of(requireNotNull(javaClass.getResource("/loom/build.gradle")).toURI()).parent
        val root = Files.createTempDirectory(temp, "project-")
        Files.walk(fixture).use { files ->
            files.filter { Files.isRegularFile(it) }.forEach { file ->
                val path = root.resolve(fixture.relativize(file))
                Files.createDirectories(path.parent)
                Files.copy(file, path)
            }
        }
        return root
    }

    private fun Path.read(relative: String) = Files.readString(resolve(relative))
    private fun Path.put(relative: String, text: String) {
        Files.createDirectories(resolve(relative).parent)
        Files.writeString(resolve(relative), text)
    }

    private fun Path.change(relative: String, old: String, new: String) {
        val text = read(relative)
        assertTrue(old in text, "Missing test anchor $old in $relative")
        put(relative, text.replace(old, new))
    }

    // Include empty directories, binary bytes and timestamps to catch partial writes,
    // delete/recreate cycles, stale staging files and metadata-only side effects.
    private fun tree(root: Path) = Files.walk(root).use { files ->
        files.toList().associate { path ->
            val bytes = if (Files.isDirectory(path)) "dir" else Base64.getEncoder().encodeToString(Files.readAllBytes(path))
            root.relativize(path).joinToString("/") to (bytes to Files.getLastModifiedTime(path))
        }
    }

    private fun refuse(root: Path, rule: String, migration: Pass = pass()) {
        val before = tree(root)
        for (dry in listOf(true, false)) {
            val result = if (dry) migration.analyze(root) else migration.apply(root)
            assertEquals(before, tree(root), "Mutation on $rule refusal")
            assertEquals("f2f.1192.$rule", result.refusals.single().ruleId, result.refusals.toString())
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty() && result.fallbacks.isEmpty())
            assertTrue(result.skipped.isEmpty() && result.errors.isEmpty())
        }
    }

    @Test fun registeredProviderPreviewsAndAppliesOneCompletePlan() {
        assertEquals(RouteStatus.EXPERIMENTAL, route.status)
        assertEquals("fabric@1.19.2", route.from)
        assertEquals("forge@1.19.2", route.to)
        val root = project()
        val before = tree(root)
        val migration = pass()
        assertTrue(migration.migratesBuildRoot)
        val preview = migration.analyze(root)
        assertEquals(0, preview.errorCount, preview.refusals.toString())
        assertEquals(before, tree(root))
        val result = migration.apply(root)
        assertEquals(preview, result)
        assertTrue(result.fallbacks.isEmpty() && result.skipped.isEmpty())
        assertEquals(migration.registeredRuleIds - setOf("f2f.1192.scope", "f2f.1192.layout"),
            result.changes.map { it.ruleId }.toSet())
        val build = root.read("build.gradle")
        assertTrue("net.minecraftforge.gradle" in build && "net.minecraftforge:forge:" in build)
        assertTrue("official" in build && "reobfJar" in build && "fabric" !in build)
        assertTrue("JavaLanguageVersion.of(17)" in build && "version '[6.0,6.2)'" in build)
        assertTrue("maven.minecraftforge.net" in root.read("settings.gradle"))
        val props = root.read("gradle.properties")
        assertTrue("forge_version=43.5.0" in props && "mod_version=1.2.3" in props && "org.gradle.parallel=false" in props)
        assertFalse("loader_version" in props || "fabric_version" in props)
        assertTrue("gradle-8.8-bin.zip" in root.read(wrapper))
        assertTrue("distributionSha256Sum=${context.target.gradleDistributionSha256}" in root.read(wrapper))
        assertFalse(Files.exists(root.resolve(json)))
        val descriptor = root.read(toml)
        assertTrue("displayName=\"Route \\\"Fixture\\\"\"" in descriptor)
        assertTrue("version=\"1.2.3\"" in descriptor && "license=\"MIT\"" in descriptor)
        assertEquals(2, descriptor.lines().count { it == "mandatory=true" })
        assertTrue("versionRange=\"[1.19.2]\"" in descriptor && "versionRange=\"[43.5.0,44)\"" in descriptor)
        val mcmeta = Json.parseToJsonElement(root.read(pack)).jsonObject.getValue("pack").jsonObject
        assertEquals("9", mcmeta.getValue("pack_format").jsonPrimitive.content)
        assertEquals("Route \"Fixture\"", mcmeta.getValue("description").jsonPrimitive.content)
    }

    @Test fun commonAndClientUseDistinctBusesSidesAndPayloadDirections() {
        val root = project()
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val common = root.read(main)
        val hooks = root.read(client)
        for (text in listOf(common, hooks)) assertFalse("net.fabricmc" in text)
        assertTrue("@net.minecraftforge.fml.common.Mod(\"route_fixture\")" in root.read(bridge))
        assertFalse("public Bootstrap()" in common || "onInitialize();" in common)
        val bus = common.indexOf("getModEventBus()")
        val listener = common.indexOf("RegisterEvent mpEvent")
        val supplier = common.indexOf("ForgeRegistries.Keys.ITEMS, mpItemId, () -> new net.minecraft.world.item.Item(")
        assertTrue(common.indexOf("mpItemId =") in 0 until bus && bus < listener && listener < supplier, common)
        assertTrue(common.indexOf("new net.minecraft.world.item.Item(") > supplier, common)
        assertFalse("mpItemValue" in common)
        assertTrue("MinecraftForge.EVENT_BUS.addListener" in common && "ServerStartedEvent" in common)
        assertTrue("ServerTickEvent" in common && "Phase.END" in common && "mpEvent.getServer()" in common)
        assertTrue("CreativeModeTab(\"route_fixture.samples\")" in common && "makeIcon()" in common)
        assertTrue("Items.STICK" in common && "Properties().tab(GROUP)" in common)
        assertFalse("BuildCreativeModeTabContentsEvent" in common || "BuiltInRegistries" in common)
        assertTrue("getModEventBus().addListener" in common && "net.minecraft.client." !in common)
        assertTrue("Unpooled.buffer()" in common && "mpPlayer.connection.send(" in common)
        assertTrue("ClientboundCustomPayloadPacket(mpChannel, mpData)" in common)
        assertTrue("Dist.CLIENT" in hooks && "EventBusSubscriber.Bus.MOD" in hooks && "FMLClientSetupEvent" in hooks)
        assertTrue("RegisterKeyMappingsEvent" in hooks && "mpEvent.register(new net.minecraft.client.KeyMapping" in hooks)
        assertTrue("ClientTickEvent" in hooks && "Phase.START" in hooks && "Minecraft.getInstance()" in hooks)
        assertTrue("ItemTooltipEvent" in hooks && "getItemStack()" in hooks && "getFlags()" in hooks && "getToolTip()" in hooks)
        assertTrue("ServerboundCustomPayloadPacket(mpChannel, mpData)" in hooks)
        for (body in listOf("frames++", "ticks++", "Extra line", "getPort()")) {
            assertEquals(1, Regex(Regex.escape(body)).findAll(common + hooks).count())
        }
    }

    @Test fun frozenRegistryDefersItemConstructionUntilTheMatchingEventInSourceOrder() {
        val root = project()
        // Keep the custom tab and isolate the mod bus from unrelated game-bus callbacks.
        val source = root.read(main).lines().filterNot {
            "ServerLifecycleEvents.SERVER_STARTED" in it || "ServerTickEvents.END_SERVER_TICK" in it
        }
        val first = source.single { "Registry.register(" in it }
        val second = first.replace("\"token\"", "\"alpha\"").replace(".tab(GROUP)", "")
        root.put(main, source.joinToString("\n").replace(first, "$first\n$second"))
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())

        val classes = Files.createDirectory(temp.resolve("registry-classes"))
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0, compiler.run(null, null, null, "-proc:none", "--release", "17",
            "-classpath", sdk.target.toString(), "-d", classes.toString(),
            root.resolve(main).toString(), root.resolve(bridge).toString()))
        val urls = arrayOf(classes.toUri().toURL(), sdk.target.toUri().toURL())
        URLClassLoader(urls, ClassLoader.getPlatformClassLoader()).use { loader ->
            val event = loader.loadClass("net.minecraftforge.registries.RegisterEvent")
            val post = event.getMethod("post", Any::class.java)
            val trace = event.getField("trace").get(null) as List<*>
            loader.loadClass("org.example.BootstrapForgeEntrypoint").getConstructor().newInstance()
            assertTrue(trace.isEmpty(), "CONSTRUCT must leave the item registry untouched")
            post.invoke(null, Any())
            assertEquals(listOf("skip:token", "skip:alpha"), trace)
            val keys = loader.loadClass("net.minecraftforge.registries.ForgeRegistries\$Keys")
            post.invoke(null, keys.getField("ITEMS").get(null))
            assertEquals(listOf(
                "skip:token", "skip:alpha",
                "construct:tab", "register:route_fixture:token",
                "construct:plain", "register:route_fixture:alpha",
            ), trace)
        }
    }

    @Test fun unrelatedCodeIsByteIdenticalAndIdentityIsReadFromTheProject() {
        val root = project()
        val other = "src/main/java/org/example/FabricMixin.java"
        val helper = """
            package org.example;
            // ServerTickEvents.END_SERVER_TICK.register(server -> fake());
            class FabricMixin {
                String minecraft = "net.fabricmc.api.ModInitializer";
                static class ItemTooltipCallback { static void register() {} }
                void call() { ItemTooltipCallback.register(); }
            }
        """.trimIndent()
        root.put(other, helper)
        val resource = "src/main/resources/assets/example/mixing.json"
        root.put(resource, """{"note":"fabric.mod.json"}""")
        root.change(main, "private int ticks;", """
            // This is a note about Registry.register and ServerTickEvents.
            private int ticks;
            private String example = "ServerPlayNetworking.send(player, channel, data)";
        """.trimIndent())
        for (file in listOf(json, main)) root.change(file, "route_fixture", "another_namespace")
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(helper, root.read(other))
        assertEquals("""{"note":"fabric.mod.json"}""", root.read(resource))
        assertTrue("// This is a note about Registry.register and ServerTickEvents." in root.read(main))
        assertTrue("\"ServerPlayNetworking.send(player, channel, data)\"" in root.read(main))
        assertTrue("[[dependencies.another_namespace]]" in root.read(toml))
        assertTrue("\"another_namespace\"" in root.read(main) && "\"another_namespace\"" in root.read(client))
    }

    @Test fun packetArgumentsAreEvaluatedOnceLeftToRightBeforeResolvingTheConnection() {
        val root = project()
        root.change(main, "private int ticks;", """
            private int ticks;
            static int trace;
            static ServerPlayer peer() { trace = trace * 10 + 1; return null; }
            static ResourceLocation address() { trace = trace * 10 + 2; return null; }
            static FriendlyByteBuf bytes() { trace = trace * 10 + 3; return payload(); }
        """.trimIndent())
        root.change(main, "send(player, channel, data)", "send(peer(), address(), bytes())")
        root.change(client, "import net.fabricmc.api.ClientModInitializer;", """
            import net.fabricmc.api.ClientModInitializer;
            import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
        """.trimIndent())
        root.change(client, "send(channel, data)", "send(channel, PacketByteBufs.create())")
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        fun assertOrder(text: String, vararg tokens: String) {
            var prior = -1
            for (token in tokens) {
                assertEquals(1, Regex(Regex.escape(token)).findAll(text).count(), text)
                assertTrue(text.indexOf(token) > prior, text)
                prior = text.indexOf(token)
            }
        }
        assertOrder(root.read(main).substringAfter("void send("),
            "mpPlayer = peer()", "mpChannel = address()", "mpData = bytes()", "mpPlayer.connection.send(")
        assertOrder(root.read(client).substringAfter("void send("),
            "mpChannel = channel", "Unpooled.buffer()", "getConnection()", "ServerboundCustomPayloadPacket(")
    }

    @Test fun namesFromOtherMethodsCallbacksAndFieldsNeverSupplyArgumentProof() {
        for (other in listOf(
            "private FriendlyByteBuf data;",
            "void elsewhere(FriendlyByteBuf data) {}",
            "void elsewhere() { FriendlyByteBuf data = payload(); }",
        )) {
            val root = project()
            root.change(main, "private int ticks;", "private int ticks; $other")
            root.change(main, "FriendlyByteBuf data)", "FriendlyByteBuf different)")
            refuse(root, "networking")
        }
        val overloaded = project()
        overloaded.change(main, "private int ticks;", "private int ticks; static FriendlyByteBuf payload(int x) { return null; }")
        overloaded.change(main, "send(player, channel, data)", "send(player, channel, payload())")
        refuse(overloaded, "networking")
        val sibling = project()
        sibling.change(main, "server -> ticks++", "other -> System.out.println(server.getPort())")
        refuse(sibling, "tick")
        val shadow = project()
        shadow.change(main, "server -> ticks++", "Registry -> ticks++")
        refuse(shadow, "scope")
        val nested = project()
        nested.change(client, "ClientPlayNetworking.send(channel, data);",
            "if (channel != null) { ClientPlayNetworking.send(channel, data); }")
        refuse(nested, "networking")
    }

    @Test fun commonOnlyProjectNeedsNoAggregateApiAndKeepsAnUnrelatedClientClass() {
        val root = project()
        root.put(json, """
            {"schemaVersion":1, "id":"plain_mod", "version":"1.2.3", "name":"Plain", "license":"MIT",
             "entrypoints":{"main":["org.example.Bootstrap"]},
             "depends":{"minecraft":"1.19.2","fabricloader":"0.16.10","java":">=17"}}
        """.trimIndent())
        root.put(main, """
            package org.example;
            import net.fabricmc.api.ModInitializer;
            public class Bootstrap implements ModInitializer { public void onInitialize() {} }
        """.trimIndent())
        val unrelated = "package org.example; class ClientHooks {}"
        root.put(client, unrelated)
        for ((file, token) in listOf("gradle.properties" to "fabric_version=", "build.gradle" to "fabric-api:")) {
            root.put(file, root.read(file).lines().filterNot { token in it }.joinToString("\n"))
        }
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(unrelated, root.read(client))
        assertTrue("@net.minecraftforge.fml.common.Mod(\"plain_mod\")" in root.read(bridge))
        assertFalse(result.changes.any { it.ruleId == "f2f.1192.client" })
    }

    @Test fun onlyTheForgeEntryConstructsAndInitializesTheCommonMod() {
        val root = project()
        root.change(main, "public final class Bootstrap", "public class Bootstrap")
        val helper = "src/main/java/org/example/Helper.java"
        val code = """
            package org.example;
            class Helper extends Bootstrap {
                Bootstrap make() { return new Bootstrap(); }
            }
        """.trimIndent()
        root.put(helper, code)
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(code, root.read(helper))
        val common = root.read(main)
        assertFalse("Bootstrap()" in common || "@net.minecraftforge.fml.common.Mod" in common)
        assertTrue("public void onInitialize()" in common)
        val entry = root.read(bridge)
        assertTrue("public BootstrapForgeEntrypoint()" in entry)
        assertEquals(1, entry.lines().count { it.trim() == "new Bootstrap().onInitialize();" })
        assertEquals(1, result.changes.count { it.file.toString() == bridge && it.ruleId == "f2f.1192.entrypoint" })
        for (occupied in listOf(bridge, helper)) {
            val collision = project()
            val type = if (occupied == bridge) "Other" else "BootstrapForgeEntrypoint"
            collision.put(occupied, "package org.example; class $type {}")
            refuse(collision, "entrypoint")
        }
    }

    @Test fun yarnSubsetConsumesOnlyProvenSymbols() {
        val root = project()
        root.change("build.gradle", "loom.officialMojangMappings()", "\"net.fabricmc:yarn:\${project.yarn_mappings}:v2\"")
        root.put("gradle.properties", root.read("gradle.properties") + "\nyarn_mappings=1.19.2+build.28\n")
        root.put(main, """
            package org.example;
            import net.fabricmc.api.ModInitializer;
            import net.fabricmc.fabric.api.item.v1.FabricItemSettings;
            import net.minecraft.util.registry.Registry;
            import net.minecraft.util.Identifier;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemGroup;
            public class Bootstrap implements ModInitializer {
                public void onInitialize() {
                    Registry.register(Registry.ITEM, new Identifier("route_fixture", "token"),
                        new Item(new FabricItemSettings().group(ItemGroup.TOOLS)));
                    Registry.register(Registry.ITEM, new Identifier("route_fixture", "plain"), new Item(new Item.Settings()));
                }
            }
        """.trimIndent())
        root.put(client, """
            package org.example;
            import net.fabricmc.api.ClientModInitializer;
            import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
            import net.minecraft.client.option.KeyBinding;
            import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
            import net.minecraft.text.Text;
            public class ClientHooks implements ClientModInitializer {
                public void onInitializeClient() {
                    KeyBindingHelper.registerKeyBinding(new KeyBinding("key.test", 72, "category.test"));
                    ItemTooltipCallback.EVENT.register((stack, flags, lines) -> lines.add(Text.literal("Message")));
                }
            }
        """.trimIndent())
        val yarn = FixtureSdks.create(temp.resolve("yarn"), context, yarn = true)
        refuse(root, "scope", pass(sdk))
        refuse(project(), "scope", pass(yarn))
        val result = pass(yarn).apply(root)
        assertTrue("net.minecraft.client.KeyMapping" in root.read(client))
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue(".tab(net.minecraft.world.item.CreativeModeTab.TAB_TOOLS)" in root.read(main))
        assertEquals(2, result.changes.count { it.ruleId == "f2f.1192.registry" })
        assertTrue("net.minecraft.resources.ResourceLocation" in root.read(main))
        assertTrue("net.minecraft.network.chat.Component.literal" in root.read(client))
        assertFalse("yarn_mappings" in root.read("gradle.properties"))
    }

    @Test fun pinnedLoomPropertyAndScopedRepositoriesSurviveTheGroovyConversion() {
        val root = project()
        root.put("gradle.properties", root.read("gradle.properties") + "\nloom_version=1.8.13\n")
        root.change("build.gradle", "'1.8.13'", "\"\${loom_version}\"")
        root.change("build.gradle", "expand(version: project.version)", "expand version: project.version")
        root.change("settings.gradle", "maven { url", "maven {\n            name = \"Fabric\"\n            url")
        root.change("settings.gradle", "gradlePluginPortal()", "mavenCentral()\n        gradlePluginPortal()")
        root.change("settings.gradle", "'route-fixture'", "\"other-project\"")
        for (path in listOf("build.gradle", "settings.gradle")) {
            root.put(path, root.read(path).replace("\r\n", "\n").replace("\n", "\r\n"))
        }
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertFalse("loom_version" in root.read("gradle.properties"))
        val build = root.read("build.gradle")
        val settings = root.read("settings.gradle")
        LoomBuild.verifyForgeBuild(build, context.target, archive = true)
        LoomBuild.verifyForgeSettings(settings, "other-project")
        for (bad in listOf(build + "}", build.replace("finalizedBy", "doLast { } \nfinalizedBy"))) {
            assertFailsWith<IllegalArgumentException> { LoomBuild.verifyForgeBuild(bad, context.target, archive = true) }
        }
        for (bad in listOf(settings + "/*", settings.replace("gradlePluginPortal()", "mavenCentral()"))) {
            assertFailsWith<IllegalArgumentException> { LoomBuild.verifyForgeSettings(bad, "other-project") }
        }
    }

    @Test fun unbalancedOrMisplacedGradleStatementsVetoTheWholePlan() {
        for (path in listOf("build.gradle", "settings.gradle")) {
            val root = project()
            root.put(path, root.read(path) + "\n}")
            refuse(root, "gradle")
            assertTrue("UNMATCHED_CLOSING_BRACE" in pass().analyze(root).refusals.single().reason)
        }
        for ((path, old, new) in listOf(
            Triple("build.gradle", "plugins {", "plugins { ->"),
            Triple("build.gradle", "id 'fabric-loom'", "id 'fabric-loom' /* hidden */"),
            Triple("build.gradle", "'1.8.13'", "\"\${other}\""),
            Triple("build.gradle", "dependencies {", "dependencies { }\ndependencies {"),
            Triple("build.gradle", "mappings loom.officialMojangMappings()", "other { mappings loom.officialMojangMappings() }"),
            Triple("build.gradle", "expand(version: project.version)", "expand(version: project.version) { }"),
            Triple("settings.gradle", "repositories {", "repositories { ->"),
            Triple("settings.gradle", "gradlePluginPortal()", "gradlePluginPortal();"),
            Triple("settings.gradle", "maven { url", "maven { name = 'Other'\nurl"),
            Triple("settings.gradle", "'route-fixture'", "\"\${project.name}\""),
        )) {
            val root = project()
            root.change(path, old, new)
            refuse(root, "gradle")
        }
    }

    @Test fun ambiguousBuildsAndConflictingWrapperProofRefuseBeforeWriting() {
        for (extra in listOf("plugins { id 'java' }", "apply plugin: 'shadow'", "loom { splitEnvironmentSourceSets() }",
            "dependencies { modImplementation libs.fabric }", "tasks.register('surprise')", "mappings 'net.fabricmc:yarn:1.19.2'")) {
            val root = project()
            root.put("build.gradle", root.read("build.gradle") + "\n$extra\n")
            refuse(root, "gradle")
        }
        for (extra in listOf("settings.gradle.kts", "build.gradle.kts", "gradle/libs.versions.toml")) {
            val root = project()
            root.put(extra, "ambiguous")
            refuse(root, "layout")
        }
        for ((path, old, new) in listOf(
            Triple("build.gradle", "id 'fabric-loom'", "// id 'fabric-loom'"),
            Triple("build.gradle", "id 'fabric-loom'", "id 'shadow'"),
            Triple("build.gradle", "JavaLanguageVersion.of(17)", "JavaLanguageVersion.of(21)"),
            Triple("build.gradle", "JavaLanguageVersion.of(17)", "JavaLanguageVersion.of(release)"),
            Triple("build.gradle", "fabric-api:fabric-api:", "fabric-api:fabric-renderer-api-v1:"),
            Triple("settings.gradle", "rootProject.name", "include 'child'\nrootProject.name"),
        )) {
            val root = project()
            root.change(path, old, new)
            refuse(root, "gradle")
        }
        for ((old, new) in listOf("mod_version=" to "mod_version=2\nmod_version=",
            "minecraft_version=1.19.2" to "minecraft_version=1.19.3", "loader_version=0.16.10" to "loader_version=other")) {
            val root = project()
            root.change("gradle.properties", old, new)
            refuse(root, "properties")
        }
        val bad = project()
        bad.change(wrapper, "distributionSha256Sum=", "distributionSha256Sum=0")
        refuse(bad, "wrapper")
        val unsupportedApi = project()
        unsupportedApi.change("gradle.properties", "0.77.0+1.19.2", "0.92.2+1.20.1")
        refuse(unsupportedApi, "gradle")
    }

    @Test fun descriptorsCannotHideUnsupportedDeclarationsOrMissingProof() {
        for (field in listOf(
            "\"accessWidener\":\"test.aw\"", "\"jars\":[{\"file\":\"nested.jar\"}]",
            "\"mixins\":[\"example.json\"]", "\"languageAdapters\":{}", "\"id\":\"duplicate\"",
            "\"entrypoints\":{\"main\":[\"other.Main\"]}", "\"custom\":{\"loom:injected_interfaces\":{}}",
        )) {
            val root = project()
            root.change(json, "\"schemaVersion\": 1", "$field, \"schemaVersion\": 1")
            refuse(root, "metadata")
        }
        for ((old, new) in listOf(
            "\"client\":" to "\"preLaunch\":", "\"org.example.Bootstrap\"" to """{"adapter":"kotlin","value":"org.example.Bootstrap"}""",
            "\"org.example.Bootstrap\"" to "\"org.example.Bootstrap\",\"org.example.Second\"",
            "org.example.ClientHooks" to "org.example.Missing", "\"fabric-api\":" to "\"fabric-rendering-v1\":",
            "\"fabric-api\": \"*\"" to "\"fabric-api\": \"unsupported\", \"fabric-api\": \"*\"",
            "\"minecraft\": \"1.19.2\"" to "\"minecraft\": \">=1.20\"", "\"license\":" to "\"other\":",
            "\"route_fixture\"" to "\"invalid-id\"", "\"environment\": \"*\"" to "\"environment\": \"client\"",
        )) {
            val root = project()
            root.change(json, old, new)
            refuse(root, "metadata")
        }
        for (path in listOf(pack, toml, "src/main/resources/hidden.accesswidener", "src/main/resources/nested.jar")) {
            val root = project()
            root.put(path, "original")
            refuse(root, "layout")
        }
        val occupied = project()
        Files.createDirectories(occupied.resolve(pack))
        refuse(occupied, "pack")
    }

    @Test fun reservedPlatformIdsRefuseBeforeRenderingDependencies() {
        for (id in listOf("forge", "minecraft", "java", "fabric", "fabricloader")) {
            val root = project()
            for (path in listOf(json, main)) root.change(path, "route_fixture", id)
            refuse(root, "metadata")
            assertEquals("Reserved platform mod id", pass().analyze(root).refusals.single().reason)
        }
    }

    @Test fun unsupportedConditionsAndMalformedDataVetoMetadataRetirement() {
        val recipe = "src/main/resources/data/example/recipes/item.json"
        for (invalid in listOf(
            """{"fabric:load_conditions":[{"condition":"fabric:all_mods_loaded"}]}""",
            """{"conditions":[{"type":"forge:mod_loaded","modid":"other"}]}""",
            """{"type":"forge:conditional","recipes":[]}""",
            """{"recipes":[{"condit\u0069ons":[]}]}""",
            """{"forge:conditions":null}""", """{"item":"one","item":"two"}""", """{"item":""",
        )) {
            val root = project()
            root.put(recipe, invalid)
            refuse(root, "layout")
            assertEquals(recipe, pass().analyze(root).refusals.single().file.toString())
        }
        val root = project()
        val unrelated = """{"name":"fabric:load_conditions","values":["conditions"]}"""
        root.put(recipe, unrelated)
        val asset = "src/main/resources/assets/example/lang/en_us.json"
        root.put(asset, """{"conditions":"description"}""")
        assertEquals(0, pass().apply(root).errorCount)
        assertEquals(unrelated, root.read(recipe))
        assertEquals("""{"conditions":"description"}""", root.read(asset))
    }

    private fun reports(result: PipelineResult): Pair<String, String> {
        val generator = ReportGenerator()
        val md = temp.resolve("report.md")
        val rules = temp.resolve("rules.json")
        generator.generate(result, md)
        generator.generateRuleReport(result, rules)
        return Files.readString(md) to Files.readString(rules)
    }

    @Test fun applyPreviewAndRefusalReportsAreIndependentOfProjectAndScratchRoots() {
        for (dryRun in listOf(false, true)) {
            val copies = List(2) {
                val root = project()
                val run = MigrationEngine.run(root, context, PipelineOptions(sdkPair = sdk), dryRun)
                assertEquals(0, run.totalErrors, run.toString())
                val step = run.passResults.single()
                assertTrue(step.changes.all { !it.file.isAbsolute && '\\' !in it.file.toString() })
                assertTrue(step.changes.any { it.file.toString() == main })
                // High-confidence changes are summarized. Exercise the detailed
                // Markdown path formatter without changing production confidence.
                val detailed = step.copy(changes = step.changes.map { it.copy(confidence = Confidence.MEDIUM) })
                val changes = reports(run.copy(passResults = listOf(detailed)))
                assertTrue(main in changes.first && bridge in changes.first)
                val bad = project()
                val hostileKey = bad.toString().replace('\\', '/')
                bad.change(json, "\"schemaVersion\": 1", "\"$hostileKey\": 1, \"schemaVersion\": 1")
                val rejected = MigrationEngine.run(bad, context, PipelineOptions(sdkPair = sdk), dryRun)
                val refusal = rejected.passResults.single().refusals.single()
                assertEquals(json, refusal.file.toString())
                val errors = reports(rejected)
                assertTrue(json in errors.first)
                val stepJson = Json.parseToJsonElement(errors.second).jsonObject.getValue("passes").jsonArray.single().jsonObject
                val decision = stepJson.getValue("refusals").jsonArray.single().jsonObject
                assertEquals(json, decision.getValue("file").jsonPrimitive.content)
                for (text in listOf(changes.first, changes.second, errors.first, errors.second)) {
                    assertFalse("modporter-preview-" in text || temp.fileName.toString() in text)
                }
                changes to errors
            }
            assertEquals(copies.first(), copies.last())
        }
    }

    @Test fun inspectionErrorsDoNotEchoFilesystemExceptionPaths() {
        val root = project()
        Files.move(root.resolve("gradle"), root.resolve("missing"))
        val step = pass().apply(root)
        val reason = step.refusals.single().reason
        assertTrue("NoSuchFileException" in reason, reason)
        val (markdown, rules) = reports(PipelineResult(listOf(step), false))
        assertFalse(root.fileName.toString() in markdown + rules)
    }

    @Test fun lockedBackupIsACommittedMigrationWithARecoverableWarning() {
        val root = project()
        val descriptor = root.read(json)
        val expected = pass().analyze(root)
        val transaction = ProjectTransaction(deleteBackup = { backup ->
            if (backup.fileName.toString().endsWith("-fabric.mod.json.bak")) throw IOException(backup.toString())
        })
        val result = FabricToForgeProject(context, sdk, transaction).apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertTrue(result.changes.isNotEmpty())
        assertEquals(expected.changes, result.changes)
        assertEquals(expected.acceptedMatches, result.acceptedMatches)
        assertTrue(Files.notExists(root.resolve(json)) && Files.exists(root.resolve(toml)))
        val retained = Files.list(root.resolve(".modporter-f2f-1192")).use { it.toList().single() }
        assertEquals(descriptor, Files.readString(retained))
        val note = result.notes.single()
        assertEquals("Cleanup warnings", note.section)
        assertTrue("committed" in note.text && retained.fileName.toString() in note.text)
        val (markdown, rules) = reports(PipelineResult(listOf(result), false))
        assertTrue(note.text in markdown)
        assertFalse(root.fileName.toString() in markdown + rules)
    }

    @Test fun stagedChangesAbortOnEditedBytesOrSameContentReplacement() {
        for (target in listOf(json, main)) for (replaceIdentity in listOf(false, true)) {
            val root = project()
            val original = root.read(target)
            val before = tree(root).mapValues { it.value.first }
            var edited = false
            val transaction = ProjectTransaction(beforePublish = { path ->
                if (path == root.resolve(target)) {
                    assertTrue(Files.exists(root.resolve(toml)))
                    if (replaceIdentity) {
                        val save = Files.createTempFile(root, "save-", ".tmp")
                        Files.writeString(save, original)
                        Files.move(save, path, REPLACE_EXISTING)
                    } else Files.writeString(path, original + " ")
                    edited = true
                }
            })
            val result = FabricToForgeProject(context, sdk, transaction).apply(root)
            assertTrue(edited)
            assertTrue(result.errors.single().contains(target), result.toString())
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty())
            assertEquals(if (replaceIdentity) original else original + " ", root.read(target))
            val key = target
            assertEquals(before - key, tree(root).mapValues { it.value.first } - key)
        }
    }

    @Test fun retirementRechecksNewRecipesAndEditsToReviewedData() {
        val recipe = "src/main/resources/data/example/recipes/late.json"
        val conditional = """{"fabric:load_conditions":[{"condition":"fabric:all_mods_loaded","values":["optional"]}]}"""
        for (existing in listOf(false, true)) {
            val root = project()
            Files.createDirectories(root.resolve(recipe).parent)
            if (existing) root.put(recipe, """{"type":"example:plain"}""")
            val before = tree(root).mapValues { it.value.first }
            val descriptor = root.read(json)
            val transaction = ProjectTransaction(beforePublish = { path ->
                if (path == root.resolve(json)) {
                    assertTrue(Files.exists(root.resolve(bridge)) && Files.exists(root.resolve(toml)))
                    root.put(recipe, conditional)
                }
            })
            val result = FabricToForgeProject(context, sdk, transaction).apply(root)
            assertTrue(result.errors.single().contains(if (existing) recipe else json), result.toString())
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty())
            assertEquals(descriptor, root.read(json))
            assertEquals(conditional, root.read(recipe))
            val key = recipe
            assertEquals(before - key, tree(root).mapValues { it.value.first } - key)
        }
    }

    @Test fun rollbackReturnsTheEditorsReplacementAndRetainsTheOriginalBackup() {
        for (sameBytes in listOf(false, true)) {
            val root = project()
            val original = root.read(main)
            val descriptor = root.read(json)
            val editor = Files.createTempFile(temp, "editor-", ".java")
            val transaction = ProjectTransaction(
                beforePublish = { path ->
                    if (path == root.resolve(json)) throw IOException("Retirement refused")
                },
                beforeUndo = { path ->
                    if (path == root.resolve(main)) {
                        val published = Files.readString(path)
                        assertTrue(published != original)
                        Files.writeString(editor, if (sameBytes) published else "// saved by editor")
                        val save = Files.createLink(root.resolve("save.tmp"), editor)
                        Files.move(save, path, REPLACE_EXISTING)
                    }
                },
            )
            val result = FabricToForgeProject(context, sdk, transaction).apply(root)
            assertTrue(result.errors.first().contains(json) && result.errors.any { it.contains(main) })
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty())
            assertEquals(descriptor, root.read(json))
            assertTrue(Files.isSameFile(editor, root.resolve(main)))
            assertEquals(Files.readString(editor), root.read(main))
            assertTrue(Files.notExists(root.resolve(bridge)) && Files.notExists(root.resolve(toml)))
            val backup = Files.list(root.resolve(".modporter-f2f-1192")).use { it.toList().single() }
            assertTrue(backup.fileName.toString().endsWith("-Bootstrap.java.bak"))
            assertEquals(original, Files.readString(backup))
            assertTrue(result.errors.any { it.contains(backup.fileName.toString()) })
            assertFalse(result.errors.any { it.contains(root.toString()) })
        }
    }

    @Test fun anotherTransactionsWorkspaceIsNeverReusedOrCleaned() {
        val root = project()
        root.put(".modporter-f2f-1192/owned.bak", "recoverable")
        val before = tree(root)
        val result = pass().apply(root)
        assertTrue(result.errors.single().contains("Cannot acquire"))
        assertTrue(result.changes.isEmpty())
        assertEquals(before, tree(root))
    }

    @Test fun callbackRegistryAndPacketFailuresVetoAllEarlierPasses() {
        val eager = project()
        eager.change(main, "private int ticks;", """
            private int ticks;
            private static final Item EARLY = Registry.register(Registry.ITEM,
                new ResourceLocation("route_fixture", "early"), new Item(new Item.Properties()));
        """.trimIndent())
        refuse(eager, "registry")
        for ((file, replacement, rule) in listOf(
            Triple(main, "import net.minecraft.core.Registry;" to "// import net.minecraft.core.Registry;", "registry"),
            Triple(client, "import net.minecraft.client.KeyMapping;" to "", "keybind"),
            Triple(client, "import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;" to "", "tooltip"),
            Triple(main, "SERVER_STARTED" to "SERVER_UNSUPPORTED", "lifecycle"),
            Triple(main, "server -> System.out.println(server.getPort())" to "this::started", "lifecycle"),
            Triple(main, "register(server -> ticks++)" to "register(phase, server -> ticks++)", "tick"),
            Triple(main, "END_SERVER_TICK" to "END_WORLD_TICK", "tick"),
            Triple(main, "Registry.ITEM" to "Registry.BLOCK", "registry"),
            Triple(main, "\"route_fixture\", \"token\"" to "\"foreign_namespace\", \"token\"", "registry"),
            Triple(main, "new Item.Properties()" to "makeSettings()", "registry"),
            Triple(main, "Items.STICK" to "chooseIcon()", "item-group"),
            Triple(main, ".tab(GROUP)" to ".tab(dynamicTab())", "item-group"),
            Triple(main, ".tab(GROUP)" to ".tab(MISSING)", "item-group"),
            Triple(main, "send(player, channel, data)" to "send(player, channel, unknown())", "networking"),
            Triple(main, "PacketByteBufs.create()" to "PacketByteBufs.copy(data)", "networking"),
            Triple(client, "ClientPlayNetworking.send" to "ClientPlayNetworking.registerGlobalReceiver", "networking"),
            Triple(client, "71," to "readKey(),", "keybind"),
            Triple(client, "START_CLIENT_TICK" to "END_WORLD_TICK", "tick"),
            Triple(client, "(stack, context, lines)" to "(stack, lines)", "tooltip"),
            Triple(client, "onInitializeClient()" to "onInitializeClient(int mode)", "client"),
            Triple(main, "public void onInitialize()" to "public void wrongName()", "entrypoint"),
        )) {
            val root = project()
            root.change(file, replacement.first, replacement.second)
            refuse(root, rule)
        }
    }

    @Test fun lostCommentsAndDuplicateKeysVetoTheWholePlan() {
        val commented = project()
        commented.change(main, "Registry.ITEM,", "Registry./* preserve this owner */ITEM,")
        refuse(commented, "scope")
        val duplicate = project()
        val item = duplicate.read(main).lines().single { "Registry.register(" in it }
        duplicate.change(main, item, "$item\n$item")
        refuse(duplicate, "registry")
    }

    @Test fun scopeGuardsCoverShadowingQualifiedOwnersMixinsAndLateFiles() {
        for (member in listOf(
            "Object ServerTickEvents;", "void helper(int Registry) {}", "void helper() { int net = 0; }",
            "static class FabricItemGroupBuilder {}", "void helper() { Object mpEvent = null; }",
            "void helper() { int mpData = 1; }", "void helper() { Object mpItemId = null; }",
            "void helper() { Object mpItemValue = null; }",
            "void helper() { net.fabricmc.loader.api.FabricLoader.getInstance(); }",
            "void helper() { ServerTickEvents.START_SERVER_TICK.register(s -> ticks++); }",
            "void helper() { method_111(); }",
        )) {
            val root = project()
            root.change(main, "private int ticks;", "private int ticks; $member")
            refuse(root, "scope")
        }
        for (extra in listOf("import org.spongepowered.asm.mixin.Mixin;", "import net.minecraft.client.MinecraftClient;",
            "import static net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.*;",
            "import another.ServerTickEvents;", "import net.fabricmc.fabric.api.unknown.Unmapped;")) {
            val root = project()
            root.change(main, "package org.example;", "package org.example;\n$extra")
            refuse(root, "scope")
        }
        val migration = pass()
        val root = project()
        assertEquals(0, migration.analyze(root).errorCount)
        root.put("src/main/java/zz/Last.java", "package zz; @org.spongepowered.asm.mixin.Mixin(Object.class) class Last {}")
        refuse(root, "scope", migration)
        root.put("src/main/java/zz/Last.java", "package zz; class Last {")
        refuse(root, "scope", migration)
        root.put("src/main/java/zz/Last.java", "package org.example; class Bootstrap {}")
        refuse(root, "scope", migration)
        root.put("src/main/java/zz/Last.java",
            "package zz; class Last { void call() { net./* owner */fabricmc.loader.api.FabricLoader.getInstance(); } }")
        refuse(root, "scope", migration)
        val clean = project()
        assertEquals(0, migration.apply(clean).errorCount)
        assertTrue(Files.exists(clean.resolve(toml)))
    }

    // PENDING Linux JVM. Exercise the same admission checks through preview and apply.
    @Test fun rejectTraversalAndSymlinkWithoutOpeningAnExternalOutput(@TempDir sandbox: Path) {
        val root = project()
        val outside = Files.writeString(sandbox.resolve("external.txt"), "unchanged")
        val before = tree(root)
        for (key in listOf("../external.txt", "src/../build.gradle", "src//main", "src\\main", "C:/external.txt",
            outside.toString())) {
            assertFailsWith<IllegalArgumentException> { projectPath(root, key) }
        }
        assertFailsWith<IllegalArgumentException> { checkProjectPath(root, outside) }
        val alias = root.resolve("src/..")
        for (result in listOf(pass().analyze(alias), pass().apply(alias))) {
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        }
        assertEquals(before, tree(root))
        val link = root.resolve("src/main/resources/assets/probe/link.txt")
        Files.createDirectories(link.parent)
        Files.createSymbolicLink(link, outside)
        refuse(root, "layout")
        assertEquals("unchanged", Files.readString(outside))
    }

    @Test fun vetoUnownedLoaderResourcesAndDatagen() {
        for (key in listOf("src/main/resources/assets/probe/hidden.refmap.json",
            "src/main/resources/data/probe/access.aw", "src/main/resources/assets/probe/extra.mixins.json",
            "src/main/resources/META-INF/accesstransformer.cfg", "src/generated/resources/data/probe/item.json",
            "common/build.gradle", "settings.gradle.dcl")) {
            val root = project()
            val file = root.resolve(key)
            Files.createDirectories(file.parent)
            Files.writeString(file, "{}")
            refuse(root, "layout")
        }
    }

    @Test fun rejectJoinedGradleScopesEscapesAndExtraOwners() {
        for ((file, transform) in listOf<Pair<String, (String) -> String>>(
            "settings.gradle" to { text: String -> text.replace(Regex("""}\s+rootProject"""), "} rootProject") },
            "settings.gradle" to { text: String -> text.replace("rootProject.name", "rootProject.name +") },
            "build.gradle" to { text: String -> text.replace("plugins", "plu\\u0067ins") },
            "build.gradle" to { text: String -> text + "\nsourceSets { datagen { java.srcDir 'src/generated' } }\n" },
            "build.gradle" to { text: String -> text + "\ndependencies { implementation 'unbound:library:1.0' }\n" },
            "build.gradle" to { text: String -> text + "\n/* unterminated { " },
        )) {
            val root = project()
            val path = root.resolve(file)
            val original = Files.readString(path)
            val invalid = transform(original)
            assertTrue(invalid != original)
            Files.writeString(path, invalid)
            refuse(root, "gradle")
        }
    }

    @Test fun missingPairUnboundOverloadsAndTargetLinkageAreAtomic() {
        assertTrue(RulePacks.descriptor(route.rulePacks.single()).requiresSdkPair)
        refuse(project(), "scope", pass(null))
        val broken = FixtureSdks.create(temp.resolve("incomplete"), context, "net.minecraftforge.common.MinecraftForge")
        val target = project()
        refuse(target, "scope", pass(broken))
        assertTrue(pass(broken).analyze(target).refusals.single().reason.contains("Forge target"))
        for (body in listOf("foreign.library.Unknown missing;", "unbound.external.Transitive hidden;", "javax.unbound.Transitive hidden;",
            "void f(String s) {} void f(Integer i) {} void ambiguous() { f(null); }")) {
            val root = project()
            root.put("src/main/java/org/example/Helper.java", "package org.example; class Helper { $body }")
            refuse(root, "scope")
        }
    }

    @Test fun descriptorCannotBindADatagenAdapterOrUndeclaredDependency() {
        for ((key, value) in listOf(
            "\"entrypoints\": {" to "\"entrypoints\": {\"fabric-datagen\":[\"org.example.Data\"],",
            "\"depends\": {" to "\"depends\": {\"unbound\":\"*\",",
            "\"schemaVersion\": 1" to "\"schemaVersion\": 1,\"mixins\":[\"hidden.json\"]",
        )) {
            val root = project()
            root.change(json, key, value)
            refuse(root, "metadata")
        }
    }

    @Test fun newlyIntroducedJavaFileRollsBackPublishedEntries() {
        val root = project()
        val late = "src/main/java/org/example/Late.java"
        val originals = tree(root).mapValues { it.value.first }
        val transaction = ProjectTransaction(beforePublish = { path ->
            if (path == root.resolve(json)) root.put(late, "package org.example; class Late {}")
        })
        val result = FabricToForgeProject(context, sdk, transaction).apply(root)
        assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertTrue(Files.exists(root.resolve(late)))
        assertEquals(originals, (tree(root) - late).mapValues { it.value.first })
    }

    @Test fun engineRejectsTraversalAndLinkedAncestorsBeforePreviewOrApply(@TempDir sandbox: Path) {
        val root = project()
        val alias = Files.createSymbolicLink(sandbox.resolve("alias"), root.parent)
        val original = Files.readString(root.resolve("build.gradle"))
        for (spelling in listOf(root.resolve("src/.."), alias.resolve(root.fileName))) {
            for (preview in listOf(true, false)) {
                assertFailsWith<IllegalArgumentException> {
                    MigrationEngine.run(spelling, context, PipelineOptions(sdkPair = sdk), dryRun = preview)
                }
            }
        }
        assertEquals(original, Files.readString(root.resolve("build.gradle")))
    }

    @Test fun physicalIdentitySurvivesHardLinksButRejectsSameByteReplacement(@TempDir sandbox: Path) {
        val root = sandbox.toRealPath()
        val source = Files.writeString(root.resolve("input"), "abc")
        val alias = Files.createLink(root.resolve("alias"), source)
        val key = PhysicalIdentity.key(source)
        assertEquals(key, PhysicalIdentity.key(alias))
        Files.move(Files.writeString(root.resolve("other"), "abc"), source, REPLACE_EXISTING)
        assertTrue(key != PhysicalIdentity.key(source))
        assertEquals(key, PhysicalIdentity.key(alias))
    }

    @Test fun leaseExcludesDifferentJournalsAcrossPublicationAndCleanup(@TempDir sandbox: Path) {
        val root = sandbox.toRealPath()
        val dir = root.resolve("transaction")
        val rival = root.resolve("rival")
        val live = Files.writeString(root.resolve("live"), "reviewed")
        val id = PhysicalIdentity.key(live)
        fun contend() {
            assertFailsWith<IOException> { Journal(rival, listOf(live)).use { it.verify() } }
            assertTrue(Files.notExists(rival))
        }
        Journal(dir, listOf(live)).use { journal ->
            val backup = dir.resolve("saved")
            journal.claim(live, backup) { contend() }
            journal.link(live, backup)
            assertEquals(id, PhysicalIdentity.key(live))
            journal.remove(backup) { contend() }
            journal.removeDirectory()
            contend()
        }
        Journal(rival, listOf(live)).use { it.removeDirectory() }
    }

    @Test fun collisionInsideFinalReviewDoesNotReplaceEitherName(@TempDir sandbox: Path) {
        val root = sandbox.toRealPath()
        val dir = root.resolve("transaction")
        val live = Files.writeString(root.resolve("live"), "original")
        Journal(dir, listOf(live)).use { journal ->
            val backup = dir.resolve("saved")
            assertFailsWith<IOException> {
                journal.claim(live, backup) { Files.writeString(backup, "late") }
            }
            assertEquals("late", Files.readString(backup))
            assertEquals("original", Files.readString(live))
            val staged = dir.resolve("candidate")
            journal.stage(staged, "candidate")
            assertFailsWith<IOException> { journal.link(live, staged) }
            assertEquals("original", Files.readString(live))
            val other = Files.writeString(root.resolve("editor"), "candidate")
            val key = PhysicalIdentity.key(other)
            assertFailsWith<IllegalStateException> {
                journal.remove(staged) { Files.move(other, it, REPLACE_EXISTING) }
            }
            assertEquals(key, PhysicalIdentity.key(staged))
        }
    }

    @Test fun explicitLockCannotBeReboundToSiblingOrReplacement(@TempDir sandbox: Path) {
        val pair = FixtureSdks.create(sandbox.resolve("pair"), context)
        val named = Files.copy(pair.lockPath, pair.lockPath.resolveSibling("reviewed.json"))
        val resolved = requireNotNull(SdkPair.resolve(named, context))
        Files.writeString(pair.lockPath, "{}")
        LockedSdk(resolved, route.id)
        val replacement = Files.copy(named, named.resolveSibling("replacement.json"))
        Files.move(replacement, named, REPLACE_EXISTING)
        assertFailsWith<IOException> { LockedSdk(resolved, route.id) }
    }

    @Test fun pairedValidArchiveAndLockSwapCannotChangeResolverDecision(@TempDir sandbox: Path) {
        val pair = FixtureSdks.create(sandbox.resolve("pair"), context)
        val replacement = sandbox.resolve("replacement.jar")
        JarFile(pair.source.toFile()).use { archive ->
            JarOutputStream(Files.newOutputStream(replacement)).use { out ->
                for (entry in archive.entries().asSequence()) {
                    out.putNextEntry(JarEntry(entry.name))
                    archive.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
                out.putNextEntry(JarEntry("additional-entry"))
                out.closeEntry()
            }
        }
        val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(replacement)))
        val document = pair.lockDocument.replace(pair.verifiedDigests.getValue(pair.source), hash)
        Files.move(replacement, pair.source, REPLACE_EXISTING)
        Files.move(Files.writeString(sandbox.resolve("new.json"), document), pair.lockPath, REPLACE_EXISTING)
        val fresh = requireNotNull(SdkPair.resolve(pair.lockPath, context))
        LockedSdk(fresh, route.id)
        assertFailsWith<IOException> { LockedSdk(pair, route.id) }
    }

    @Test fun mappingProofRejectsUnlistedClassesAndChangedTable(@TempDir sandbox: Path) {
        val mixed = sandbox.resolve("mixed.jar")
        JarOutputStream(Files.newOutputStream(mixed)).use { out ->
            out.putNextEntry(JarEntry("net/minecraft/world/item/CreativeModeTab.class"))
            out.closeEntry()
        }
        JarFile(mixed.toFile()).use { jar ->
            assertFailsWith<IOException> { LockedSdk.verifyClasses(jar, setOf("net/minecraft/item/Item"), true) }
            assertFailsWith<IOException> {
                LockedSdk.verifyClasses(jar, setOf("net/minecraft/world/item/CreativeModeTab"), false)
            }
        }
        val pair = FixtureSdks.create(sandbox.resolve("pair"), context, yarn = true)
        val binding = LockedSdk(pair, route.id)
        val snapshot = binding.Snapshot(true)
        snapshot.use { assertTrue(it.classpath(true).isNotEmpty()) }
        Files.writeString(pair.lockPath.resolveSibling("yarn-1.19.2+build.28-v2.jar"), "wrong build")
        assertFailsWith<IOException> { binding.Snapshot(true).use { it.classpath(true) } }
    }

    @Test fun linkedRootAndIntermediateDirectoryAreRejected(@TempDir sandbox: Path) {
        val root = project()
        val alias = Files.createSymbolicLink(sandbox.resolve("root-link"), root)
        for (result in listOf(pass().analyze(alias), pass().apply(alias))) {
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty())
        }
        val original = root.resolve("src/main/java")
        val moved = Files.move(original, sandbox.resolve("moved-java"))
        Files.createSymbolicLink(original, moved)
        for (result in listOf(pass().analyze(root), pass().apply(root))) {
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty())
        }
        assertTrue(Files.isSymbolicLink(original))
    }

    @Test fun replacementOfJournalOrParentStopsRecovery(@TempDir sandbox: Path) {
        for (relative in listOf(".modporter-f2f-1192", "src/main/java")) {
            val root = project()
            val victim = root.resolve(relative)
            val evidence = sandbox.resolve(victim.fileName)
            val worker = FabricToForgeProject(context, sdk, ProjectTransaction(beforePublish = {
                if (Files.notExists(evidence)) {
                    Files.move(victim, evidence)
                    Files.createDirectory(victim)
                    Files.writeString(victim.resolve("0.tmp"), "foreign")
                }
            }))
            assertTrue(worker.apply(root).errors.isNotEmpty())
            assertEquals("foreign", Files.readString(victim.resolve("0.tmp")))
            assertTrue(Files.list(evidence).use { it.findAny().isPresent })
        }
    }

    @Test fun journalRejectsOccupiedBackupAndReplacedStagingFile(@TempDir sandbox: Path) {
        val root = sandbox.toRealPath()
        val live = Files.writeString(root.resolve("live"), "original")
        val dir = root.resolve("private")
        Journal(dir, listOf(live)).use { guard ->
            val slot = Files.writeString(dir.resolve("backup"), "foreign")
            assertFailsWith<IOException> { guard.claim(live, slot) {} }
            assertEquals("foreign", Files.readString(slot))
            assertEquals("original", Files.readString(live))
            val staged = dir.resolve("staged")
            guard.stage(staged, "same")
            val other = Files.writeString(root.resolve("other"), "same")
            val identity = PhysicalIdentity.key(other)
            Files.move(other, staged, REPLACE_EXISTING)
            assertFailsWith<IllegalStateException> { guard.remove(staged) }
            assertEquals(identity, PhysicalIdentity.key(staged))
        }
    }

    @Test fun validJarReplacementsRefuseBeforePublication(@TempDir sandbox: Path) {
        val pair = FixtureSdks.create(sandbox.resolve("pair"), context)
        val root = project()
        val worker = pass(pair)
        val copy = Files.copy(pair.source, sandbox.resolve("copy.jar"))
        Files.move(copy, pair.source, REPLACE_EXISTING)
        for (result in listOf(worker.analyze(root), worker.apply(root))) {
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty())
        }
        // Keep every class valid. Only a digest check can detect the extra entry
        // when the pass first sees the already substituted artifact.
        JarFile(pair.source.toFile()).use { archive ->
            JarOutputStream(Files.newOutputStream(copy)).use { output ->
                for (entry in archive.entries().asSequence()) {
                    output.putNextEntry(JarEntry(entry.name))
                    archive.getInputStream(entry).use { it.copyTo(output) }
                    output.closeEntry()
                }
                output.putNextEntry(JarEntry("extra"))
                output.closeEntry()
            }
        }
        Files.move(copy, pair.source, REPLACE_EXISTING)
        JarFile(pair.source.toFile()).use { assertTrue(it.getEntry("extra") != null) }
        for (result in listOf(pass(pair).analyze(root), pass(pair).apply(root))) {
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty())
        }
    }
}
