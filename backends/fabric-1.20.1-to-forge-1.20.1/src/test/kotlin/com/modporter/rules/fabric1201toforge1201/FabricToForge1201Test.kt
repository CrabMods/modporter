package com.modporter.rules.fabric1201toforge1201

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PipelineResult
import com.modporter.report.ReportGenerator
import java.io.IOException
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.test.assertFailsWith
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import com.modporter.rules.RulePacks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import javax.tools.ToolProvider
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FabricToForge1201Test {
    @TempDir lateinit var temp: Path

    private val route = requireNotNull(MigrationRoutes.get("fabric-1.20.1-to-forge-1.20.1"))
    private val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
        allowExperimental = true)
    private val main = "src/main/java/org/example/Bootstrap.java"
    private val adapter = "src/main/java/org/example/BootstrapForgeEntry.java"
    private val client = "src/main/java/org/example/ClientHooks.java"
    private val json = "src/main/resources/fabric.mod.json"
    private val toml = "src/main/resources/META-INF/mods.toml"
    private val pack = "src/main/resources/pack.mcmeta"
    private val wrapper = "gradle/wrapper/gradle-wrapper.properties"
    private val itemConstruction = "new net.minecraft.world.item.Item(new net.minecraft.world.item.Item.Properties())"
    private val itemRegistration = "Registries.ITEM, mpKey, () -> $itemConstruction"

    private val sdk by lazy { FixtureSdks.create(Files.createTempDirectory(temp, "sdk-"), context) }
    private fun pass(): Pass = RulePacks.create(route.rulePacks.single(), context, PipelineOptions(sdkPair = sdk)).single()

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
            root.relativize(path).toString() to (bytes to Files.getLastModifiedTime(path))
        }
    }

    private fun refuse(root: Path, rule: String, migration: Pass = pass()) {
        val before = tree(root)
        for (dry in listOf(true, false)) {
            val result = if (dry) migration.analyze(root) else migration.apply(root)
            assertEquals(before, tree(root), "Mutation on $rule refusal")
            assertEquals("f2f.1201.$rule", result.refusals.single().ruleId, result.refusals.toString())
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty() && result.fallbacks.isEmpty())
            assertTrue(result.skipped.isEmpty() && result.errors.isEmpty())
        }
    }

    @Test fun registeredProviderPreviewsAndAppliesOneCompletePlan() {
        assertEquals(RouteStatus.EXPERIMENTAL, route.status)
        assertEquals("fabric@1.20.1", route.from)
        assertEquals("forge@1.20.1", route.to)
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
        assertEquals(migration.registeredRuleIds - setOf("f2f.1201.scope", "f2f.1201.layout"),
            result.changes.map { it.ruleId }.toSet())
        val build = root.read("build.gradle")
        assertTrue("net.minecraftforge.gradle" in build && "net.minecraftforge:forge:" in build)
        assertTrue("official" in build && "reobfJar" in build && "fabric" !in build)
        assertTrue("maven.minecraftforge.net" in root.read("settings.gradle"))
        val props = root.read("gradle.properties")
        assertTrue("forge_version=47.4.0" in props && "mod_version=1.2.3" in props && "org.gradle.parallel=false" in props)
        assertFalse("loader_version" in props || "fabric_version" in props)
        assertTrue("gradle-8.8-bin.zip" in root.read(wrapper))
        assertTrue("distributionSha256Sum=${context.target.gradleDistributionSha256}" in root.read(wrapper))
        assertFalse(Files.exists(root.resolve(json)))
        val descriptor = root.read(toml)
        assertTrue("displayName=\"Route \\\"Fixture\\\"\"" in descriptor)
        assertTrue("version=\"1.2.3\"" in descriptor && "license=\"MIT\"" in descriptor)
        assertEquals(2, descriptor.lines().count { it == "mandatory=true" })
        assertTrue("versionRange=\"[1.20.1]\"" in descriptor && "versionRange=\"[47.4.0,48)\"" in descriptor)
        val mcmeta = Json.parseToJsonElement(root.read(pack)).jsonObject.getValue("pack").jsonObject
        assertEquals("15", mcmeta.getValue("pack_format").jsonPrimitive.content)
        assertEquals("Route \"Fixture\"", mcmeta.getValue("description").jsonPrimitive.content)
    }

    @Test fun commonAndClientUseDistinctBusesSidesAndPayloadDirections() {
        val root = project()
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val common = root.read(main)
        val hooks = root.read(client)
        for (text in listOf(common, hooks)) assertFalse("net.fabricmc" in text)
        val forge = root.read(adapter)
        assertTrue("@net.minecraftforge.fml.common.Mod(\"route_fixture\")" in forge)
        assertTrue("public BootstrapForgeEntry(net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext mpContext)" in forge)
        assertTrue("instance.mpModBus = mpContext.getModEventBus();" in forge && "instance.onInitialize();" in forge)
        assertFalse("FMLJavaModLoadingContext.get()" in common + forge)
        assertTrue("ResourceLocation.fromNamespaceAndPath(\"route_fixture\", \"token\")" in common)
        assertTrue("RegisterEvent mpEvent" in common && itemRegistration in common)
        assertFalse("mpItem" in common)
        assertTrue("MinecraftForge.EVENT_BUS.addListener" in common && "ServerStartedEvent" in common)
        assertTrue("ServerTickEvent" in common && "Phase.END" in common && "mpEvent.getServer()" in common)
        assertTrue("BuildCreativeModeTabContentsEvent" in common && "getTabKey()" in common && "Items.STICK" in common)
        assertEquals(2, Regex(Regex.escape("this.mpModBus.addListener")).findAll(common).count())
        assertFalse("net.minecraft.client." in common)
        assertTrue("Unpooled.buffer()" in common && "player.connection.send(new net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket(channel, data))" in common)
        assertTrue("Dist.CLIENT" in hooks && "EventBusSubscriber.Bus.MOD" in hooks && "FMLClientSetupEvent" in hooks)
        assertTrue("RegisterKeyMappingsEvent" in hooks && "mpEvent.register(new net.minecraft.client.KeyMapping" in hooks)
        assertTrue("ClientTickEvent" in hooks && "Phase.START" in hooks && "Minecraft.getInstance()" in hooks)
        assertTrue("ItemTooltipEvent" in hooks && "getItemStack()" in hooks && "getFlags()" in hooks && "getToolTip()" in hooks)
        assertTrue("ServerboundCustomPayloadPacket(channel, data)" in hooks)
        for (body in listOf("frames++", "ticks++", "Extra line", "getPort()")) {
            assertEquals(1, Regex(Regex.escape(body)).findAll(common + hooks).count())
        }
    }

    @Test fun modBusInjectionRequiresARegistrationAndAnUnoccupiedField() {
        val root = project()
        root.change(main, "private int ticks;", "private int ticks; private int mpModBus;")
        refuse(root, "scope")
        root.put(main, root.read(main).lines().filterNot {
            "Registry.register(" in it || "ItemGroupEvents.modifyEntriesEvent(" in it
        }.joinToString("\n"))
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val common = root.read(main)
        assertTrue("public BootstrapForgeEntry()" in root.read(adapter) && "private int mpModBus;" in common)
        assertFalse("public Bootstrap(" in common || "FMLJavaModLoadingContext" in root.read(adapter))
        assertFalse("FMLJavaModLoadingContext" in common)
    }

    @Test fun unrelatedCodeIsByteIdenticalAndIdentityIsReadFromTheProject() {
        val root = project()
        val other = "src/main/java/org/example/Other.java"
        val helper = """
            package org.example;
            // ServerTickEvents.END_SERVER_TICK.register(server -> fake());
            class Other {
                String minecraft = "net.fabricmc.api.ModInitializer";
                static class ItemTooltipCallback { static void register() {} }
                void call() { ItemTooltipCallback.register(); }
            }
        """.trimIndent()
        root.put(other, helper)
        for (file in listOf(json, main)) root.change(file, "route_fixture", "another_namespace")
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(helper, root.read(other))
        assertTrue("[[dependencies.another_namespace]]" in root.read(toml))
        assertTrue("\"another_namespace\"" in root.read(main) && "\"another_namespace\"" in root.read(client))
    }

    @Test fun yarnRequiresExactSdkEvidenceForEveryMappedEntry() {
        val root = project()
        root.change("build.gradle", "loom.officialMojangMappings()", "\"net.fabricmc:yarn:\${project.yarn_mappings}:v2\"")
        root.put("gradle.properties", root.read("gradle.properties") + "\nyarn_mappings=1.20.1+build.10\n")
        root.put(main, """
            package org.example;
            import net.fabricmc.api.ModInitializer;
            import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
            import net.minecraft.registry.Registry;
            import net.minecraft.registry.Registries;
            import net.minecraft.util.Identifier;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemGroups;
            import net.minecraft.item.Items;
            public class Bootstrap implements ModInitializer {
                public void onInitialize() {
                    Registry.register(Registries.ITEM, new Identifier("route_fixture", "token"), new Item(new Item.Settings()));
                    ItemGroupEvents.modifyEntriesEvent(ItemGroups.INGREDIENTS).register(entries -> entries.add(Items.DIAMOND));
                }
            }
        """.trimIndent())
        root.put(client, """
            package org.example;
            import net.fabricmc.api.ClientModInitializer;
            import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
            import net.minecraft.text.Text;
            public class ClientHooks implements ClientModInitializer {
                public void onInitializeClient() {
                    ItemTooltipCallback.EVENT.register((stack, flags, lines) -> lines.add(Text.literal("Message")));
                }
            }
        """.trimIndent())
        refuse(root, "scope", FabricToForgeProject(context))
        fun migration(change: (String) -> String): Pass = FabricToForgeProject(context,
            FixtureSdks.create(Files.createTempDirectory(temp, "sdk-"), context, change))
        refuse(root, "scope", migration { it.replace("DIAMOND", "UNKNOWN") })
        refuse(root, "scope", migration { it + "\nc\tnet/minecraft/text/Text\tnet/minecraft/network/chat/Component" })
        val verified = migration { it }
        root.change(json, "\"entrypoints\":", "\"mixins\":[\"fixture.mixins.json\"], \"entrypoints\":")
        root.put("src/main/resources/fixture.mixins.json",
            """{"required":true,"compatibilityLevel":"JAVA_17","package":"demo","mixins":["Child"]}""")
        val mixin = "src/main/java/demo/Child.java"
        root.put(mixin, """
            package demo;
            import org.spongepowered.asm.mixin.Mixin;
            import net.minecraft.item.Item;
            @Mixin(Item.class) class DifferentName {}
        """.trimIndent())
        refuse(root, "scope", verified)
        assertTrue("binary name" in verified.analyze(root).refusals.single().reason)
        root.change(mixin, "DifferentName", "Child")
        val preview = verified.analyze(root)
        assertEquals(0, preview.errorCount, preview.refusals.toString())
        assertEquals(preview, verified.apply(root))
        assertTrue("net.minecraft.world.item.Items.DIAMOND" in root.read(main))
        assertTrue("net.minecraft.resources.ResourceLocation" in root.read(main))
        assertTrue("import net.minecraft.network.chat.Component;" in root.read(client))
        assertTrue("Component.literal" in root.read(client))
        assertFalse("yarn_mappings" in root.read("gradle.properties"))
    }

    @Test fun ambiguousBuildsAndConflictingWrapperProofRefuseBeforeWriting() {
        for (extra in listOf("plugins { id 'java' }", "apply plugin: 'shadow'", "loom { splitEnvironmentSourceSets() }",
            "dependencies { modImplementation libs.fabric }", "tasks.register('surprise')", "mappings 'net.fabricmc:yarn:1.20.1'")) {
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
            Triple("build.gradle", "fabric-api:fabric-api:", "fabric-api:fabric-renderer-api-v1:"),
            Triple("settings.gradle", "rootProject.name", "include 'child'\nrootProject.name"),
        )) {
            val root = project()
            root.change(path, old, new)
            refuse(root, "gradle")
        }
        val root = project()
        root.change("gradle.properties", "mod_version=", "mod_version=2\nmod_version=")
        refuse(root, "properties")
        val bad = project()
        bad.change(wrapper, "distributionSha256Sum=", "distributionSha256Sum=0")
        refuse(bad, "wrapper")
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
            "\"minecraft\": \"1.20.1\"" to "\"minecraft\": \">=1.20\"", "\"license\":" to "\"other\":",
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
    }

    @Test fun callbackRegistryAndPacketFailuresVetoAllEarlierPasses() {
        val eager = project()
        eager.change(main, "private int ticks;", """
            private int ticks;
            private static final Item EARLY = Registry.register(BuiltInRegistries.ITEM,
                new ResourceLocation("route_fixture", "early"), new Item(new Item.Properties()));
        """.trimIndent())
        refuse(eager, "registry")
        for ((file, replacement, rule) in listOf(
            Triple(main, "SERVER_STARTED" to "SERVER_UNSUPPORTED", "lifecycle"),
            Triple(main, "server -> System.out.println(server.getPort())" to "this::started", "lifecycle"),
            Triple(main, "register(server -> ticks++)" to "register(phase, server -> ticks++)", "tick"),
            Triple(main, "END_SERVER_TICK" to "END_WORLD_TICK", "tick"),
            Triple(main, "BuiltInRegistries.ITEM" to "BuiltInRegistries.BLOCK", "registry"),
            Triple(main, "\"route_fixture\"" to "\"foreign_namespace\"", "registry"),
            Triple(main, "entries.accept" to "entries.addBefore", "item-group"),
            Triple(main, "CreativeModeTabs.INGREDIENTS" to "dynamicTab()", "item-group"),
            Triple(main, "send(player, channel, data)" to "send(player, channel, payload())", "networking"),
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

    @Test fun scopeGuardsCoverShadowingQualifiedOwnersMixinsAndLateFiles() {
        for (member in listOf(
            "Object ServerTickEvents;", "void helper(int Registry) {}", "void helper() { int net = 0; }",
            "static class ItemGroupEvents {}", "void helper() { Object mpEvent = null; }",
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
        val clean = project()
        assertEquals(0, migration.apply(clean).errorCount)
        assertTrue(Files.exists(clean.resolve(toml)))
    }

    @Test fun ordinaryConstructionNeverRunsTheForgeBridge() {
        for (needsBus in listOf(true, false)) {
            val root = project()
            if (!needsBus) root.put(main, root.read(main).lines().filterNot {
                "Registry.register(" in it || "ItemGroupEvents.modifyEntriesEvent(" in it
            }.joinToString("\n"))
            val helper = "package org.example; class Helper { Bootstrap make() { return new Bootstrap(); } }"
            val other = "src/main/java/org/example/Helper.java"
            root.put(other, helper)
            val result = pass().apply(root)
            assertEquals(0, result.errorCount, result.toString())
            assertEquals(helper, root.read(other))
            val common = root.read(main)
            assertFalse("Bootstrap(" in common || "onInitialize();" in common || "@net.minecraftforge.fml.common.Mod" in common)
            val forge = root.read(adapter)
            assertEquals(1, Regex("""new Bootstrap\(\)""").findAll(forge).count())
            assertEquals(1, Regex("""instance\.onInitialize\(\);""").findAll(forge).count())
            assertEquals(needsBus, "getModEventBus()" in forge)
        }
    }

    @Test fun adapterCollisionsIncludeSecondaryTypesAndPackagePrefixes() {
        for ((path, source) in listOf(
            adapter to "package org.example; class BootstrapForgeEntry {}",
            "Odd.java" to "package org.example; class Odd {} class BootstrapForgeEntry {}",
            "Other.java" to "package org.example.BootstrapForgeEntry.sub; class Other {}",
            "org/example/BootstrapForgeEntry/A.java" to "package org.example.BootstrapForgeEntry; class A {}",
            "org/example/BootstrapForgeEntry/sub/B.java" to "package elsewhere; class B {}",
        )) {
            val root = project()
            root.put(if (path == adapter) path else "src/main/java/$path", source)
            refuse(root, "scope")
        }
    }

    private fun twoItemProject(): Path {
        val root = project()
        val first = root.read(main).lines().single { "Registry.register(" in it }.trim()
        root.change(main, first, first + "\n        " + first.replace("token", "second"))
        return root
    }

    @Test fun capturesEachKeyAndConstructsItsItemOnlyInsideTheRegisterEventSupplier() {
        val root = twoItemProject()
        assertEquals(0, pass().apply(root).errorCount)
        val text = root.read(main)
        assertFalse("mpItem" in text)
        val listener = "this.mpModBus.addListener((net.minecraftforge.registries.RegisterEvent mpEvent)"
        var offset = 0
        for (part in listOf("\"token\"", listener, itemRegistration, "\"second\"", listener,
            itemRegistration, "ServerStartedEvent")) {
            val next = text.indexOf(part, offset)
            assertTrue(next >= offset, "Missing or reordered $part in $text")
            offset = next + part.length
        }
        for (part in listOf("fromNamespaceAndPath(", listener, "new net.minecraft.world.item.Item(", itemRegistration))
            assertEquals(2, text.split(part).size - 1)
    }

    @Test fun frozenRegistryOpensOnlyForTheMatchingItemEvent() {
        val root = twoItemProject()
        // This bus dispatches RegisterEvent only. Keep the two real registrations and no other listeners.
        root.put(main, root.read(main).lines().filterNot {
            "ServerLifecycleEvents." in it || "ServerTickEvents." in it || "ItemGroupEvents." in it
        }.joinToString("\n"))
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val probe = Files.writeString(temp.resolve("RegistryProbe.java"), """
            import java.util.ArrayList;
            import java.util.List;
            import java.util.function.Consumer;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.eventbus.api.IEventBus;
            import net.minecraftforge.registries.RegisterEvent;
            import org.example.BootstrapForgeEntry;

            public final class RegistryProbe implements IEventBus {
                private final List<Consumer<RegisterEvent>> listeners = new ArrayList<>();
                private final List<String> registered = new ArrayList<>();
                private int suppliers;

                @Override @SuppressWarnings("unchecked")
                public <T> void addListener(Consumer<T> listener) {
                    listeners.add((Consumer<RegisterEvent>) listener);
                }

                private void dispatch(Object registry) {
                    Item.registryOpen = registry == Registries.ITEM;
                    try {
                        RegisterEvent event = (key, id, supplier) -> {
                            if (key != registry) return;
                            suppliers++;
                            Item item = (Item) supplier.get();
                            registered.add(id + "#" + item.sequence);
                        };
                        listeners.forEach(listener -> listener.accept(event));
                    } finally {
                        Item.registryOpen = false;
                    }
                }

                public static List<String> run() {
                    RegistryProbe bus = new RegistryProbe();
                    new BootstrapForgeEntry(() -> bus);
                    if (bus.listeners.size() != 2 || Item.constructions != 0)
                        throw new AssertionError("Expected two listeners and no items during CONSTRUCT");
                    bus.dispatch(new Object());
                    if (bus.suppliers != 0 || Item.constructions != 0 || !bus.registered.isEmpty())
                        throw new AssertionError("Non-ITEM event created or registered an item");
                    bus.dispatch(Registries.ITEM);
                    if (bus.suppliers != 2 || Item.constructions != 2)
                        throw new AssertionError("Expected exactly two supplier calls and two item constructions");
                    return bus.registered;
                }
            }
        """.trimIndent())
        val classes = Files.createDirectory(temp.resolve("registry-classes"))
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0, compiler.run(null, null, null, "-proc:none", "--release", "17",
            "-classpath", sdk.target.toString(), "-d", classes.toString(),
            root.resolve(main).toString(), root.resolve(adapter).toString(), probe.toString()))
        val urls = arrayOf(classes.toUri().toURL(), sdk.target.toUri().toURL())
        URLClassLoader(urls, ClassLoader.getPlatformClassLoader()).use { loader ->
            val registered = loader.loadClass("RegistryProbe").getMethod("run").invoke(null) as List<*>
            assertEquals(listOf("route_fixture:token#1", "route_fixture:second#2"), registered)
        }
    }

    @Test fun groovyScopesAndRenderedScriptsMustMatchTheWholeContract() {
        for ((file, old, new) in listOf(
            Triple("build.gradle", "dependencies {", "project(':other') { dependencies {"),
            Triple("build.gradle", "plugins {", "plugins { x ->"),
            Triple("build.gradle", "mappings loom.officialMojangMappings()", "other { mappings loom.officialMojangMappings() }"),
            Triple("build.gradle", "expand(version: project.version)", "other.expand(version: project.version)"),
            Triple("build.gradle", "filesMatching(", "filesMatching('other') {} \n filesMatching("),
            Triple("settings.gradle", "repositories {", "nested.repositories {"),
            Triple("settings.gradle", "gradlePluginPortal()", "'gradlePluginPortal()'"),
            Triple("settings.gradle", "rootProject.name", "// rootProject.name"),
        )) {
            val root = project()
            root.change(file, old, new)
            if ("project(':other')" in new) root.put(file, root.read(file) + "\n}")
            refuse(root, "gradle")
        }
        val root = project()
        assertEquals(0, pass().apply(root).errorCount)
        val forge = root.read("build.gradle")
        LoomBuild.verifyForge(forge, context, true)
        for (bad in listOf(forge + "tasks { }\n", forge.replace("dependencies {", "test.dependencies {"),
            forge.replace("reobfJar", "other"), forge.replace("minecraft {", "minecraft { ->"))) {
            assertFailsWith<IllegalArgumentException> { LoomBuild.verifyForge(bad, context, true) }
        }
    }

    @Test fun versionTaskInputAndQuotedMapKeyRequireTheSameProjectVersion() {
        for (quote in listOf("\"", "'")) {
            val root = project()
            root.change("build.gradle", "processResources {",
                "processResources {\n    inputs.property ${quote}version$quote, project.version")
            root.change("build.gradle", "expand(version: project.version)", "expand ${quote}version$quote: project.version")
            val before = tree(root)
            val preview = pass().analyze(root)
            assertEquals(before, tree(root))
            assertEquals(0, preview.errorCount, preview.refusals.toString())
            assertEquals(preview, pass().apply(root))
            assertTrue("version=\"1.2.3\"" in root.read(toml))
            assertFalse("processResources" in root.read("build.gradle"))
        }
    }

    @Test fun foreignInputsAndExtraExpansionBindingsVetoTheWholeProject() {
        val input = "inputs.property \"version\", project.version"
        for (bad in listOf(input.replace("\"version\"", "\"other\""), input.replace("project.", "rootProject."),
            "$input\n    $input", "$input { doLast {} }", "other.$input")) {
            val root = project()
            root.change("build.gradle", "processResources {", "processResources {\n    $bad")
            refuse(root, "gradle")
        }
        for (bad in listOf("expand 'other': project.version", "expand 'version': rootProject.version",
            "expand 'version': project.version, extra: project.group", "expand(\"version\": project.version).other()")) {
            val root = project()
            root.change("build.gradle", "expand(version: project.version)", bad)
            refuse(root, "gradle")
        }
    }

    @Test fun onlyAnEmptyRootRepositoryBlockIsInert() {
        val root = project()
        root.change("build.gradle", "dependencies {", "repositories { }\ndependencies {")
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue("net.minecraftforge:forge:" in root.read("build.gradle"))
        for (block in listOf("repositories { mavenLocal() }", "repositories { mavenCentral() }",
            "other.repositories {}", "repositories {}\nrepositories {}", "repositories { x -> }")) {
            val bad = project()
            bad.change("build.gradle", "dependencies {", "$block\ndependencies {")
            refuse(bad, "gradle")
        }
    }

    @Test fun apiPropertySpellingMustMatchBothTheCoordinateAndTheDescriptor() {
        fun variant() = project().apply {
            change("gradle.properties", "fabric_version", "fabric_api_version")
            change("build.gradle", "project.fabric_version", "project.fabric_api_version")
            change(json, "\"fabric-api\": \"*\"", "\"fabric-api\": \"0.92.2+1.20.1\"")
        }
        val root = variant()
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertFalse("fabric_api_version" in root.read("gradle.properties") + root.read("build.gradle"))
        assertTrue("net.minecraftforge:forge:" in root.read("build.gradle"))
        val duplicate = variant()
        duplicate.put("gradle.properties", duplicate.read("gradle.properties") + "\nfabric_version=0.92.2+1.20.1\n")
        refuse(duplicate, "properties")
        for ((path, old, new) in listOf(
            Triple("build.gradle", "project.fabric_api_version", "project.fabric_version"),
            Triple("gradle.properties", "0.92.2+1.20.1", "0.92.9+1.20.1"),
            Triple(json, "0.92.2+1.20.1", "0.92.9+1.20.1"),
        )) {
            val bad = variant()
            bad.change(path, old, new)
            refuse(bad, if (path == json) "metadata" else "gradle")
        }
    }

    @Test fun identityAliasAndDisabledConfigurationCacheArePreservedWithoutGuessing() {
        fun variant(extra: String) = project().apply {
            put("gradle.properties", read("gradle.properties") + "\n$extra\n")
        }
        val settings = "modid=route_fixture\norg.gradle.configuration-cache=false"
        val root = variant(settings)
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue(settings in root.read("gradle.properties"))
        assertTrue("modId=\"route_fixture\"" in root.read(toml))
        refuse(variant("modid=other"), "metadata")
        refuse(variant("mod_id=route_fixture\nmodid=route_fixture"), "properties")
        for (value in listOf("true", "FALSE", "false # ignored")) {
            refuse(variant("org.gradle.configuration-cache=$value"), "properties")
        }
    }

    @Test fun unreviewedMappingAndApiVersionsDoNotActivateOwners() {
        val api = project()
        api.change("gradle.properties", "0.92.2+1.20.1", "0.999.99+1.20.1")
        refuse(api, "gradle")
        val yarn = project()
        yarn.change("build.gradle", "loom.officialMojangMappings()", "\"net.fabricmc:yarn:\${project.yarn_mappings}:v2\"")
        yarn.put("gradle.properties", yarn.read("gradle.properties") + "\nyarn_mappings=1.20.1+build.999999\n")
        refuse(yarn, "gradle")
    }

    @Test fun targetPlatformIdsAreNeverRenderedAsMods() {
        for (id in listOf("minecraft", "forge", "fabric", "fabricloader", "java", "fml", "javafml", "lowcodefml", "mclanguage")) {
            val root = project()
            root.change(json, "route_fixture", id)
            refuse(root, "metadata")
        }
    }

    private val recipe = "src/main/resources/data/example/recipes/test.json"

    @Test fun resourcePredicatesAreCheckedAtEveryDepthWithoutScanningStrings() {
        for (bad in listOf("""{"fabric:load_conditions":[]}""", """{"x":[{"conditions":null}]}""",
            """{"forge:conditions":{}}""", """{"x":1,"x":2}""", """{"x": """, """{} {}""")) {
            val root = project()
            root.put(recipe, bad)
            refuse(root, "layout")
        }
        val root = project()
        val plain = """{"description":"conditions","nested":[true,1,null]}"""
        root.put(recipe, plain)
        assertEquals(0, pass().apply(root).errorCount)
        assertEquals(plain, root.read(recipe))
    }

    @Test fun vanillaInventoryChangedAdvancementConditionsArePreservedByteIdentically() {
        val advancement = "src/main/resources/data/route_fixture/advancements/sub/gain_item.json"
        val valid = """
            {
              "display": {
                "icon": { "item": "minecraft:nether_star" },
                "title": { "text": "Gain Item" },
                "description": { "text": "Obtain an item" }
              },
              "criteria": {
                "get_star": {
                  "trigger": "minecraft:inventory_changed",
                  "conditions": {
                    "items": [
                      { "items": ["minecraft:nether_star", "route_fixture:token"] }
                    ]
                  }
                },
                "reversed_order": {
                  "conditions": {
                    "items": [
                      { "items": ["minecraft:diamond"] }
                    ]
                  },
                  "trigger": "minecraft:inventory_changed"
                }
              },
              "rewards": { "recipes": ["route_fixture:token"] }
            }
        """.trimIndent()
        val root = project()
        root.put(advancement, valid)
        val before = tree(root)
        val preview = pass().analyze(root)
        assertEquals(before, tree(root))
        assertEquals(0, preview.errorCount, preview.refusals.toString())
        assertEquals(preview, pass().apply(root))
        assertEquals(valid, root.read(advancement))
    }

    @Test fun advancementConditionsRejectUnknownTriggersWrongRootsDuplicatesAndMalformedItems() {
        val advancement = "src/main/resources/data/route_fixture/advancements/test.json"
        val validCriterion = """{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":["minecraft:nether_star"]}]}}"""
        val validDoc = """{"criteria":{"get_star":$validCriterion}}"""

        // Wrong roots / non-advancement paths must still refuse "conditions".
        for (wrongPath in listOf(
            "src/main/resources/data/route_fixture/recipes/test.json",
            "src/main/resources/data/route_fixture/loot_tables/blocks/test.json",
            "src/main/resources/data/route_fixture/advancement/test.json",
            "src/main/resources/data/Route_Fixture/advancements/test.json",
            "src/main/resources/data/route_fixture/Advancements/test.json",
        )) {
            val root = project()
            root.put(wrongPath, validDoc)
            refuse(root, "layout")
        }

        // Unknown triggers, loader predicates, wrong placement, duplicate/ambiguous keys, and malformed items.
        for (bad in listOf(
            """{"criteria":{"c":{"trigger":"minecraft:tick","conditions":{"items":[{"items":["minecraft:nether_star"]}]}}}}""",
            """{"criteria":{"c":{"trigger":"example:custom","conditions":{"items":[{"items":["minecraft:nether_star"]}]}}}}""",
            """{"criteria":{"c":{"trigger":"inventory_changed","conditions":{"items":[{"items":["minecraft:nether_star"]}]}}}}""",
            """{"criteria":{"c":{"conditions":{"items":[{"items":["minecraft:nether_star"]}]}}}}""",
            """{"fabric:load_conditions":[],"criteria":{"c":$validCriterion}}""",
            """{"forge:conditions":[],"criteria":{"c":$validCriterion}}""",
            """{"conditions":[],"criteria":{"c":$validCriterion}}""",
            """{"display":{"conditions":[]},"criteria":{"c":$validCriterion}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","fabric:load_conditions":[],"conditions":{"items":[{"items":["minecraft:nether_star"]}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","forge:conditions":[],"conditions":{"items":[{"items":["minecraft:nether_star"]}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","extra":1,"conditions":{"items":[{"items":["minecraft:nether_star"]}]}}}}""",
            """{"criteria":{"conditions":$validCriterion}}""",
            """{"criteria":{}}""",
            """{"criteria":{"":$validCriterion}}""",
            """{"criteria":{"c":$validCriterion},"criteria":{"d":$validCriterion}}""",
            """{"criteria":{"c":$validCriterion,"c":$validCriterion}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":["minecraft:nether_star"]}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":["minecraft:nether_star"]}]},"conditions":{"items":[{"items":["minecraft:diamond"]}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":null}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[],"player":{}}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":["minecraft:nether_star"]}],"slots":{}}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":["minecraft:nether_star"]}],"items":[{"items":["minecraft:diamond"]}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":["minecraft:nether_star"]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":[]}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":"minecraft:nether_star"}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":[123]}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":["nether_star"]}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":["minecraft:Nether_Star"]}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":["#minecraft:planks"]}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":["minecraft:../nether_star"]}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":["minecraft:nether_star"],"tag":"minecraft:planks"}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":["minecraft:nether_star"],"type":"forge:nbt"}]}}}}""",
            """{"criteria":{"c":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":["minecraft:nether_star"],"items":["minecraft:diamond"]}]}}}}""",
        )) {
            val root = project()
            root.put(advancement, bad)
            refuse(root, "layout")
        }
    }

    @Test fun disjointRootsNeverReachRuleJsonOrMarkdown() {
        val reports = Files.createDirectory(temp.resolve("report-root"))
        for (mode in listOf("apply", "invalid", "missing", "commit")) {
            val root = project()
            if (mode == "invalid") root.put(main, "package example; class Bad {")
            if (mode == "missing") Files.delete(root.resolve("settings.gradle"))
            val migration = FabricToForgeProject(context, sdk) { stage, path ->
                if (mode == "commit" && stage == CommitStep.STAGED) throw IOException("locked $path")
            }
            val result = migration.apply(root)
            assertEquals(mode == "apply", result.errorCount == 0)
            val paths = result.changes.map { it.file } + result.refusals.map { it.file }
            assertTrue(paths.all { !it.isAbsolute && '\\' !in it.toString() })
            if (mode == "invalid") assertEquals(main, paths.single().toString())
            val pipeline = PipelineResult(listOf(result), false, migrationContext = context)
            val generator = ReportGenerator()
            val md = reports.resolve("$mode.md")
            val structured = reports.resolve("$mode.json")
            generator.generate(pipeline, md)
            generator.generateRuleReport(pipeline, structured)
            for (file in listOf(md, structured)) {
                val text = Files.readString(file)
                assertFalse(temp.toString() in text || root.fileName.toString() in text || "report-root" in text)
                if (mode == "invalid") assertTrue(main in text)
            }
        }
    }

    @Test fun cleanupFailureReportsCommittedMigrationAndRetainsTheBackup() {
        val root = project()
        val old = root.read("build.gradle")
        lateinit var retained: Path
        val migration = FabricToForgeProject(context, sdk) { stage, path ->
            if (stage == CommitStep.CLEANUP) {
                retained = path
                throw java.nio.file.AccessDeniedException(path.toString())
            }
        }
        val preview = migration.analyze(root)
        val result = migration.apply(root)
        assertEquals(0, result.errorCount)
        assertEquals(preview.changes, result.changes)
        assertEquals(preview.acceptedMatches, result.acceptedMatches)
        assertTrue(result.notes.single().section.contains("warning"))
        assertFalse(temp.toString() in result.notes.single().text)
        assertEquals(old, Files.readString(retained))
        assertTrue(Files.exists(root.resolve(toml)) && Files.notExists(root.resolve(json)))
    }

    @Test fun officialMappingsStillRequireTheCompleteTargetGraph() {
        val root = project()
        refuse(root, "scope", FabricToForgeProject(context))
        val incomplete = FixtureSdks.create(Files.createTempDirectory(temp, "missing-"), context,
            omit = "net.minecraftforge.event.server.ServerStartedEvent")
        refuse(root, "scope", FabricToForgeProject(context, incomplete))
        root.put("src/main/java/zz/Last.java", "package zz; class Last {}")
        val error = FabricToForgeProject(context, incomplete).analyze(root).refusals.single()
        assertEquals(main, error.file.toString())
        assertTrue(error.line > 1)
    }

    @Test fun occupiedBackupCannotReplaceTheOriginalOrTheOccupant() {
        val root = project()
        val journal = root.resolve(".modporter-fabric-to-forge-1201")
        val backup = journal.resolve("0-build.gradle.bak")
        val original = root.read("build.gradle")
        val result = FabricToForgeProject(context, sdk) { stage, _ ->
            if (stage == CommitStep.STAGED) Files.writeString(backup, "foreign backup")
        }.apply(root)
        assertTrue("Recovery incomplete" in result.errors.single())
        assertEquals("foreign backup", Files.readString(backup))
        assertEquals(original, root.read("build.gradle"))
        assertTrue(Files.exists(root.resolve(json)) && Files.notExists(root.resolve(toml)))
    }

    @Test fun occupiedQuarantineRetainsOutputAndOriginalForRecovery() {
        val root = project()
        val journal = root.resolve(".modporter-fabric-to-forge-1201")
        val held = journal.resolve("0.new.held")
        val original = root.read("build.gradle")
        val result = FabricToForgeProject(context, sdk) { stage, _ ->
            if (stage == CommitStep.RETIRE) {
                Files.writeString(held, "foreign quarantine")
                throw IOException("abort")
            }
        }.apply(root)
        assertTrue("Recovery incomplete" in result.errors.single())
        assertEquals("foreign quarantine", Files.readString(held))
        assertEquals(original, Files.readString(journal.resolve("0-build.gradle.bak")))
        assertTrue("net.minecraftforge.gradle" in root.read("build.gradle"))
    }

    @Test fun rollbackDoesNotTrustModifiedOrReplacedRecoveryCopies() {
        for (swap in listOf(false, true)) {
            val root = project()
            lateinit var backup: Path
            val original = root.read("build.gradle")
            val result = FabricToForgeProject(context, sdk) { stage, _ ->
                if (stage == CommitStep.RETIRE) {
                    backup = Files.list(root.resolve(".modporter-fabric-to-forge-1201")).use { files ->
                        files.toList().single { it.fileName.toString().endsWith("-build.gradle.bak") }
                    }
                    if (swap) Files.move(backup, temp.resolve("saved"))
                    Files.writeString(backup, if (swap) original else "untrusted")
                    throw IOException("abort")
                }
            }.apply(root)
            assertTrue("Recovery incomplete" in result.errors.single())
            assertTrue(Files.exists(backup))
            assertTrue("net.minecraftforge.gradle" in root.read("build.gradle"))
        }
    }

    @Test fun byteDriftAndEqualByteSwapsAreCaughtOnClaimIncludingRetirement() {
        for (relative in listOf(json, "build.gradle", main)) for (swap in listOf(false, true)) {
            val root = project()
            val original = root.read(relative)
            val editor = if (swap) original else "edited during claim"
            var changed = false
            val result = FabricToForgeProject(context, sdk) { stage, path ->
                if (stage == CommitStep.CLAIM && path == root.resolve(relative)) {
                    changed = true
                    if (swap) Files.move(Files.writeString(temp.resolve("save"), original), path, REPLACE_EXISTING)
                    else Files.writeString(path, editor)
                }
            }.apply(root)
            assertTrue(changed && result.errors.isNotEmpty() && result.changes.isEmpty())
            assertEquals(editor, root.read(relative))
            assertTrue(Files.exists(root.resolve(json)) && Files.notExists(root.resolve(toml)))
            assertTrue(Files.notExists(root.resolve(adapter)) && Files.notExists(root.resolve(pack)))
            if (relative != "build.gradle") assertTrue("fabric-loom" in root.read("build.gradle"))
        }
    }

    @Test fun lateSourcesResourcesAndEditsVetoPublicationAndRetirement() {
        for (stage in listOf(CommitStep.STAGED, CommitStep.RETIRE)) {
            for ((relative, text) in listOf(
                "src/main/java/org/example/Late.java" to "package org.example; class Late {}",
                recipe to """{"fabric:load_conditions":[{}]}""",
                "src/main/resources/late.aw" to "unsupported",
                "src/main/resources/data/example/existing.json" to """{"nested":{"conditions":[]}}""",
            )) {
                val root = project()
                root.put("src/main/resources/data/example/existing.json", "{}")
                val before = root.read(main)
                val result = FabricToForgeProject(context, sdk) { event, _ ->
                    if (stage == event) root.put(relative, text)
                }.apply(root)
                assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty())
                assertEquals(text, root.read(relative))
                assertEquals(before, root.read(main))
                assertTrue("fabric-loom" in root.read("build.gradle"))
                assertTrue(Files.exists(root.resolve(json)) && Files.notExists(root.resolve(toml)))
                assertTrue(Files.notExists(root.resolve(adapter)))
            }
        }
    }

    @Test fun rollbackDoesNotDeleteOrOverwriteConcurrentSaves() {
        for (relative in listOf("build.gradle", toml, json)) {
            val root = project()
            val result = FabricToForgeProject(context, sdk) { event, path ->
                if (event == CommitStep.CLAIMED && path == root.resolve(json)) {
                    val save = Files.writeString(temp.resolve("save"), "concurrent save")
                    Files.move(save, root.resolve(relative), REPLACE_EXISTING)
                }
            }.apply(root)
            assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty())
            assertEquals("concurrent save", root.read(relative))
            if (relative != toml) {
                val dir = root.resolve(".modporter-fabric-to-forge-1201")
                assertTrue(Files.list(dir).use { files -> files.anyMatch { it.fileName.toString().endsWith(".bak") } })
                assertTrue("Recovery incomplete" in result.errors.single())
            }
        }
    }

    @Test fun concurrentPublisherCannotEnterDuringStaging() {
        val root = project()
        var excluded = false
        val result = FabricToForgeProject(context, sdk) { event, _ ->
            if (event == CommitStep.STAGED) {
                val second = pass().apply(root)
                excluded = second.errors.isNotEmpty() && second.changes.isEmpty()
            }
        }.apply(root)
        assertTrue(excluded)
        assertEquals(0, result.errorCount)
    }
    @Test fun confinedPlanRejectsAbsolutePathsAliasesAndTraversal() {
        val root = project()
        val plan = ProjectPlan(root)
        plan.inspect()
        for (path in listOf("../escaped", root.resolve(main).toString(), "src/main/../other", "src\\escape")) {
            assertFailsWith<IllegalArgumentException> { plan.edit(path, "write") }
        }
        Files.createLink(root.resolve("src/main/java/Alias.java"), root.resolve(main))
        refuse(root, "layout")
    }

    @Test fun unownedClosureOrMixedGradlePluginVetoesThePlan() {
        for (header in listOf("dependencies { x ->", "dependencies { /* } */", "loom {")) {
            val root = project()
            root.change("build.gradle", "dependencies {", header)
            refuse(root, "gradle")
        }
    }

    @Test fun retirementFaultRollsBackEveryPublishedFile() {
        val root = project()
        val before = tree(root).mapValues { it.value.first }
        val result = FabricToForgeProject(context, sdk) { stage, _ ->
            if (stage == CommitStep.RETIRE) throw IOException("injected")
        }.apply(root)
        assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty())
        assertEquals(before, tree(root).mapValues { it.value.first })
    }
}
