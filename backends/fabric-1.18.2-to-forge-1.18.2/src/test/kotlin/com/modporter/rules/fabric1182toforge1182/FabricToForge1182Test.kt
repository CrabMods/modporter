package com.modporter.rules.fabric1182toforge1182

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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.util.jar.JarFile
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import javax.tools.ToolProvider
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FabricToForge1182Test {
    @TempDir lateinit var temp: Path

    private val route = requireNotNull(MigrationRoutes.get("fabric-1.18.2-to-forge-1.18.2"))
    private val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
        allowExperimental = true)
    private val main = "src/main/java/org/example/Bootstrap.java"
    private val entry = "src/main/java/org/example/BootstrapForgeEntry.java"
    private val client = "src/main/java/org/example/ClientHooks.java"
    private val json = "src/main/resources/fabric.mod.json"
    private val toml = "src/main/resources/META-INF/mods.toml"
    private val pack = "src/main/resources/pack.mcmeta"
    private val wrapper = "gradle/wrapper/gradle-wrapper.properties"
    private val journal = ".modporter-1182.transaction"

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

    private fun refuse(root: Path, rule: String, migration: Pass = pass(), file: String? = null) {
        val before = tree(root)
        for (dry in listOf(true, false)) {
            val result = if (dry) migration.analyze(root) else migration.apply(root)
            assertEquals(before, tree(root), "Mutation on $rule refusal")
            assertEquals("f2f.1182.$rule", result.refusals.single().ruleId, result.refusals.toString())
            if (file != null) assertEquals(file, result.refusals.single().file.toString())
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty() && result.fallbacks.isEmpty())
            assertTrue(result.skipped.isEmpty() && result.errors.isEmpty())
        }
    }

    @Test fun rejectsReservedPlatformIdsBeforeInspectingJava() {
        for (id in listOf("minecraft", "forge", "fabric", "fabricloader", "java")) {
            val root = project()
            root.change(json, "\"route_fixture\"", "\"$id\"")
            root.change(main, "\"route_fixture\"", "\"$id\"")
            refuse(root, "metadata")
            assertTrue("Reserved platform id" in pass().analyze(root).refusals.single().reason)
        }
    }

    @Test fun conditionsInDataRequireVerifiedLoaderSemantics() {
        val path = "src/main/resources/data/example/recipes/token.json"
        for (body in listOf(
            """{"fabric:load_conditions":[{"condition":"fabric:all_mods_loaded","values":["other"]}]}""",
            """{"conditions":[{"type":"forge:mod_loaded","modid":"other"}]}""",
            """{"recipes":[{"forge:conditions":[]}]}""",
            """{"type":"forge:conditional","recipes":[]}""",
            """{"nested":[{"fabric:load\u005fconditions":null}]}""",
            """{"result":{},"result":{}}""", """{"result":""", """{} {}""",
        )) {
            val root = project()
            root.put(path, body)
            refuse(root, "metadata")
            assertEquals(path, pass().analyze(root).refusals.single().file.toString())
        }
        val root = project()
        val plain = """{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:stick"}],"result":{"item":"minecraft:torch"}}"""
        val language = "src/main/resources/assets/example/lang/en_us.json"
        val words = """{"conditions":"fabric:load_conditions"}"""
        root.put(path, plain)
        root.put(language, words)
        assertEquals(0, pass().apply(root).errorCount)
        assertEquals(plain, root.read(path))
        assertEquals(words, root.read(language))
    }

    private fun reports(result: PipelineResult): Pair<String, String> {
        val md = temp.resolve("report.md")
        val rules = temp.resolve("rules.json")
        val generator = ReportGenerator()
        generator.generate(result, md)
        generator.generateRuleReport(result, rules)
        return Files.readString(md) to Files.readString(rules)
    }

    @Test fun reportsAreIndependentOfSourceAndPreviewRoots() {
        fun run(root: Path): List<Pair<String, String>> {
            val preview = MigrationEngine.run(root, context, PipelineOptions(sdkPair = sdk), dryRun = true)
            val applied = MigrationEngine.run(root, context, PipelineOptions(sdkPair = sdk))
            assertEquals(0, applied.totalErrors)
            assertEquals(applied.passResults, preview.passResults)
            val pass = applied.passResults.single()
            assertTrue(pass.changes.all { !it.file.isAbsolute && '\\' !in it.file.toString() })
            assertTrue(pass.changes.any { it.file.toString() == json })
            // Production edits are HIGH. Exercise the detailed Markdown location
            // renderer too, which the engine only expands for MEDIUM or LOW.
            val detailed = pass.copy(changes = pass.changes.map { it.copy(confidence = Confidence.MEDIUM) })
            val locations = reports(applied.copy(passResults = listOf(detailed)))
            assertTrue("$main:" in locations.first && "$json:" in locations.first)
            return listOf(reports(preview), reports(applied), locations)
        }
        assertEquals(run(project()), run(project()))
    }

    @Test fun refusalReportsDoNotEchoHostPathsOrInputKeys() {
        fun run(root: Path, io: Boolean): Pair<String, String> {
            if (io) Files.move(root.resolve("gradle"), root.resolve("missing"))
            else root.change(json, "\"schemaVersion\": 1", JsonPrimitive(root.toString()).toString() + ":1, \"schemaVersion\": 1")
            val result = MigrationEngine.run(root, context, PipelineOptions(sdkPair = sdk), dryRun = true)
            val expected = if (io) "gradle" else json
            val (md, rules) = reports(result)
            val step = Json.parseToJsonElement(rules).jsonObject.getValue("passes").jsonArray.single().jsonObject
            val refusal = step.getValue("refusals").jsonArray.single().jsonObject
            assertEquals(expected, refusal.getValue("file").jsonPrimitive.content)
            assertTrue("$expected:1" in md)
            for (value in listOf(root.fileName.toString(), "modporter-preview-", temp.fileName.toString()))
                assertFalse(value in md || value in rules)
            return md to rules
        }
        for (io in listOf(false, true)) assertEquals(run(project(), io), run(project(), io))
    }

    @Test fun cleanupFailureRetainsBackupAndCommittedOutcomes() {
        val root = project()
        val descriptor = root.read(json)
        val expected = pass().analyze(root)
        val migration = FabricToForgeProject(context, sdk, Publication(deleteBackup = { backup ->
            if (Files.readString(backup) == descriptor) throw IOException("locked $backup")
        }))
        val result = migration.apply(root)
        assertEquals(0, result.errorCount)
        assertTrue(expected.changes.isNotEmpty())
        assertEquals(expected, result.copy(notes = emptyList()))
        assertFalse(Files.exists(root.resolve(json)))
        assertTrue(Files.exists(root.resolve(toml)) && Files.exists(root.resolve(entry)))
        val retained = Files.list(root.resolve(journal)).use { it.toList().single() }
        assertEquals(descriptor, Files.readString(retained))
        val note = result.notes.single()
        assertEquals("Cleanup warnings", note.section)
        assertTrue("committed" in note.text && ("$journal/" + retained.fileName) in note.text && json in note.text)
        val (md, rules) = reports(PipelineResult(listOf(result), false, migrationContext = context))
        assertTrue(note.text in md)
        assertFalse(root.fileName.toString() in md + rules)
    }

    @Test fun lateByteDriftAndIdenticalReplacementsRollBackWithoutLosingTheEditorsFile() {
        for (target in listOf(json, main)) for (replace in listOf(false, true)) {
            val root = project()
            val path = root.resolve(target)
            val before = tree(root).mapValues { it.value.first }.toMutableMap()
            val edited = root.read(target) + if (replace) "" else "\n"
            val migration = FabricToForgeProject(context, sdk, Publication(beforePublish = { current ->
                if (current == path) {
                    if (replace) Files.move(path, Files.createTempDirectory(temp, "editor-").resolve("old"))
                    Files.writeString(path, edited)
                }
            }))
            val result = migration.apply(root)
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty())
            assertTrue(target in result.errors.single(), result.errors.toString())
            assertEquals(edited, root.read(target))
            before[target] = Base64.getEncoder().encodeToString(edited.toByteArray())
            assertEquals(before, tree(root).mapValues { it.value.first })
        }
    }

    @Test fun busyJournalAndLateOutputCollisionCannotBeOverwritten() {
        val busy = project()
        busy.put("$journal/owner", "another transaction")
        val before = tree(busy)
        val blocked = pass().apply(busy)
        assertTrue(blocked.errors.isNotEmpty() && blocked.changes.isEmpty())
        assertEquals(before, tree(busy))

        val root = project()
        val original = root.read(json)
        val migration = FabricToForgeProject(context, sdk, Publication(beforePublish = { path ->
            if (path == root.resolve(entry)) Files.writeString(path, "external edit")
        }))
        val result = migration.apply(root)
        assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty())
        assertEquals("external edit", root.read(entry))
        assertEquals(original, root.read(json))
        assertFalse(Files.exists(root.resolve(toml)) || Files.exists(root.resolve(journal)))
    }

    @Test fun dataAddedDuringPublicationVetoesRetirement() {
        val root = project()
        val recipe = "src/main/resources/data/example/recipes/late.json"
        val descriptor = root.read(json)
        val source = root.read(main)
        val migration = FabricToForgeProject(context, sdk, Publication(beforePublish = { path ->
            if (path == root.resolve(json)) root.put(recipe, """{"fabric:load_conditions":[]}""")
        }))
        val result = migration.apply(root)
        assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty())
        assertEquals(descriptor, root.read(json))
        assertEquals(source, root.read(main))
        assertEquals("""{"fabric:load_conditions":[]}""", root.read(recipe))
        for (relative in listOf(toml, pack, entry, journal)) assertFalse(Files.exists(root.resolve(relative)))
    }

    @Test fun failedRetirementDoesNotLeakTheExceptionPathOrLeaveEdits() {
        fun run(root: Path): Pair<String, String> {
            val before = tree(root).mapValues { it.value.first }
            val migration = FabricToForgeProject(context, sdk, Publication(beforePublish = { path ->
                if (path == root.resolve(json)) throw IOException("editor has locked $path")
            }))
            val result = migration.apply(root)
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty())
            assertEquals(before, tree(root).mapValues { it.value.first })
            assertTrue(json in result.errors.single())
            return reports(PipelineResult(listOf(result), false, migrationContext = context))
        }
        assertEquals(run(project()), run(project()))
    }

    @Test fun registeredProviderPreviewsAndAppliesOneCompletePlan() {
        assertEquals(RouteStatus.EXPERIMENTAL, route.status)
        assertEquals("fabric@1.18.2", route.from)
        assertEquals("forge@1.18.2", route.to)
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
        assertEquals(migration.registeredRuleIds - setOf("f2f.1182.scope", "f2f.1182.layout"),
            result.changes.map { it.ruleId }.toSet())
        val build = root.read("build.gradle")
        assertTrue("net.minecraftforge.gradle" in build && "net.minecraftforge:forge:" in build)
        assertTrue("official" in build && "reobfJar" in build && "fabric" !in build)
        assertTrue("maven.minecraftforge.net" in root.read("settings.gradle"))
        val props = root.read("gradle.properties")
        assertTrue("forge_version=40.3.0" in props && "mod_version=1.2.3" in props && "org.gradle.parallel=false" in props)
        assertFalse("loader_version" in props || "fabric_version" in props)
        assertTrue("gradle-8.8-bin.zip" in root.read(wrapper))
        assertTrue("distributionSha256Sum=${context.target.gradleDistributionSha256}" in root.read(wrapper))
        assertFalse(Files.exists(root.resolve(json)))
        val descriptor = root.read(toml)
        assertTrue("displayName=\"Route \\\"Fixture\\\"\"" in descriptor)
        assertTrue("version=\"1.2.3\"" in descriptor && "license=\"MIT\"" in descriptor)
        assertEquals(2, descriptor.lines().count { it == "mandatory=true" })
        assertTrue("versionRange=\"[1.18.2]\"" in descriptor && "versionRange=\"[40.3.0,41)\"" in descriptor)
        val mcmeta = Json.parseToJsonElement(root.read(pack)).jsonObject.getValue("pack").jsonObject
        assertEquals("8", mcmeta.getValue("pack_format").jsonPrimitive.content)
        assertEquals("8", mcmeta.getValue("forge:resource_pack_format").jsonPrimitive.content)
        assertEquals("9", mcmeta.getValue("forge:data_pack_format").jsonPrimitive.content)
        assertEquals("Route \"Fixture\"", mcmeta.getValue("description").jsonPrimitive.content)
    }

    @Test fun commonAndClientUseDistinctBusesSidesAndPayloadDirections() {
        val root = project()
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val common = root.read(main)
        val hooks = root.read(client)
        for (text in listOf(common, hooks)) assertFalse("net.fabricmc" in text)
        assertTrue("@net.minecraftforge.fml.common.Mod(\"route_fixture\")" in root.read(entry))
        assertFalse("@net.minecraftforge.fml.common.Mod" in common || "public Bootstrap()" in common)
        val item = "net.minecraft.world.item.Item"
        val listener = common.indexOf("getModEventBus().addGenericListener($item.class")
        val body = common.indexOf("RegistryEvent.Register<$item> mpEvent) -> { final var mpItem = new $item(")
        assertTrue(common.indexOf("final var mpKey =") in 0 until listener && listener < body, common)
        assertTrue(common.indexOf("new $item(") > body, common)
        assertTrue("mpEvent.getRegistry().register(mpItem.setRegistryName(mpKey))" in common)
        assertTrue("MinecraftForge.EVENT_BUS.addListener" in common && "ServerStartedEvent" in common)
        assertTrue("ServerTickEvent" in common && "Phase.END" in common && "mpEvent.getServer()" in common && "ServerLifecycleHooks.getCurrentServer()" in common)
        assertTrue("CreativeModeTab(\"route_fixture.gadgets\")" in common && "makeIcon()" in common && ".tab(GROUP)" in common && "Items.STICK" in common)
        assertFalse("net.minecraft.client." in common)
        assertTrue("Unpooled.buffer()" in common && "mpPlayer.connection.send(new net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket(mpChannel, mpData))" in common)
        assertTrue("Dist.CLIENT" in hooks && "EventBusSubscriber.Bus.MOD" in hooks && "FMLClientSetupEvent" in hooks)
        assertTrue("ClientRegistry.registerKeyBinding(new net.minecraft.client.KeyMapping" in hooks)
        assertTrue("ClientTickEvent" in hooks && "Phase.START" in hooks && "Minecraft.getInstance()" in hooks)
        assertTrue("ItemTooltipEvent" in hooks && "getItemStack()" in hooks && "getFlags()" in hooks && "getToolTip()" in hooks)
        assertTrue("ServerboundCustomPayloadPacket(mpChannel, mpData)" in hooks)
        for (body in listOf("frames++", "ticks++", "Extra line", "getPort()")) {
            assertEquals(1, Regex(Regex.escape(body)).findAll(common + hooks).count())
        }
    }

    @Test fun frozenRegistryDefersItemConstructionUntilItemDispatchInSourceOrder() {
        val root = project()
        // Exercise the mod bus independently of the game-bus callbacks.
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
            root.resolve(main).toString(), root.resolve(entry).toString()))
        val urls = arrayOf(classes.toUri().toURL(), sdk.target.toUri().toURL())
        URLClassLoader(urls, ClassLoader.getPlatformClassLoader()).use { loader ->
            val event = loader.loadClass("net.minecraftforge.event.RegistryEvent")
            val trace = event.getField("trace").get(null) as List<*>
            val item = loader.loadClass("net.minecraft.world.item.Item")
            val properties = loader.loadClass("net.minecraft.world.item.Item\$Properties")
            fun assertFrozen() {
                val failure = assertFailsWith<InvocationTargetException> {
                    item.getConstructor(properties).newInstance(properties.getConstructor().newInstance())
                }
                assertIs<IllegalStateException>(failure.cause)
            }

            assertFrozen()
            loader.loadClass("org.example.BootstrapForgeEntry").getConstructor().newInstance()
            assertTrue(trace.isEmpty(), "Installing listeners must not construct or register items")
            event.getMethod("postItems").invoke(null)
            assertEquals(listOf(
                "construct:route_fixture.gadgets", "register:route_fixture:token",
                "construct:plain", "register:route_fixture:alpha",
            ), trace)
            assertFrozen()
        }
    }

    @Test fun ordinaryConstructionAndSubclassingCannotReinstallCallbacks() {
        val root = project()
        root.change(main, "public final class Bootstrap", "public class Bootstrap")
        val other = "src/main/java/elsewhere/Helper.java"
        val helper = """
            package elsewhere;
            import org.example.Bootstrap;
            import java.util.function.Supplier;
            class Helper extends Bootstrap {
                Bootstrap make() { return new Bootstrap(); }
                Supplier<Bootstrap> factory = Bootstrap::new;
            }
        """.trimIndent()
        root.put(other, helper)
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(helper, root.read(other))
        assertFalse("Bootstrap()" in root.read(main) || "onInitialize();" in root.read(main))
        assertTrue("public void onInitialize()" in root.read(main))
        val bridge = root.read(entry)
        assertTrue("public BootstrapForgeEntry() { new Bootstrap().onInitialize(); }" in bridge)
        assertEquals(1, bridge.split("onInitialize()").size - 1)
        assertEquals(setOf(main, entry), result.changes.filter { it.ruleId == "f2f.1182.entrypoint" }
            .map { it.file.toString() }.toSet())
    }

    @Test fun generatedEntryCannotDisplaceAnExistingTypeOrFile() {
        val duplicate = project()
        duplicate.put("src/main/java/org/example/Other.java", "package org.example; class BootstrapForgeEntry {}")
        refuse(duplicate, "entrypoint")
        val occupied = project()
        occupied.put(entry, "package org.example; class SomethingElse {}")
        refuse(occupied, "entrypoint")
    }

    @Test fun generatedEntryCannotShadowAPackageOrItsPrefix() {
        val path = "src/main/java/org/example/BootstrapForgeEntry"
        for ((file, source) in listOf(
            "$path/Child.java" to "package org.example.BootstrapForgeEntry; public class Child {}",
            "$path/nested/Child.java" to "package org.example.BootstrapForgeEntry.nested; public class Child {}",
            "$path/package-info.java" to "package org.example.BootstrapForgeEntry;",
        )) {
            val root = project()
            root.put(file, source)
            refuse(root, "entrypoint", file = file)
        }
        val root = project()
        val other = "${path}Helpers/Child.java"
        val source = "package org.example.BootstrapForgeEntryHelpers; public class Child {}"
        root.put(other, source)
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(source, root.read(other))
        assertTrue(Files.exists(root.resolve(entry)))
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
        assertTrue("@net.minecraftforge.fml.common.Mod(\"another_namespace\")" in root.read(entry))
        assertTrue("\"another_namespace\"" in root.read(main) && "\"another_namespace\"" in root.read(client))
    }

    @Test fun yarnSubsetConsumesOnlyProvenSymbols() {
        val root = project()
        root.change("build.gradle", "loom.officialMojangMappings()", "\"net.fabricmc:yarn:\${project.yarn_mappings}:v2\"")
        root.put("gradle.properties", root.read("gradle.properties") + "\nyarn_mappings=1.18.2+build.4\n")
        root.put(main, """
            package org.example;
            import net.fabricmc.api.ModInitializer;
            import net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder;
            import net.minecraft.util.registry.Registry;
            import net.minecraft.util.Identifier;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemGroup;
            import net.minecraft.item.ItemStack;
            import net.minecraft.item.Items;
            public class Bootstrap implements ModInitializer {
                static final ItemGroup TAB = FabricItemGroupBuilder.build(new Identifier("route_fixture", "parts"),
                        () -> new ItemStack(Items.DIAMOND));
                public void onInitialize() {
                    Registry.register(Registry.ITEM, new Identifier("route_fixture", "token"), new Item(new Item.Settings().group(TAB)));
                }
            }
        """.trimIndent())
        root.put(client, """
            package org.example;
            import net.fabricmc.api.ClientModInitializer;
            import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
            import net.minecraft.client.option.KeyBinding;
            import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
            import net.minecraft.text.LiteralText;
            public class ClientHooks implements ClientModInitializer {
                public void onInitializeClient() {
                    KeyBindingHelper.registerKeyBinding(new KeyBinding("key.test", 72, "category.test"));
                    ItemTooltipCallback.EVENT.register((stack, flags, lines) -> lines.add(new LiteralText("Message")));
                }
            }
        """.trimIndent())
        val yarn = FixtureSdks.create(temp.resolve("yarn"), context, yarn = true)
        refuse(root, "scope", pass(sdk))
        refuse(project(), "scope", pass(yarn))
        val result = pass(yarn).apply(root)
        assertTrue("net.minecraft.client.KeyMapping" in root.read(client))
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue("net.minecraft.world.item.Items.DIAMOND" in root.read(main))
        assertTrue("net.minecraft.resources.ResourceLocation" in root.read(main))
        assertTrue("net.minecraft.network.chat.TextComponent" in root.read(client))
        assertFalse("yarn_mappings" in root.read("gradle.properties"))
    }

    @Test fun acceptsOnlyBoundLoomAndSettingsVariants() {
        val root = project()
        root.change("build.gradle", "'1.8.13'", "\"\${loom_version}\"")
        refuse(root, "gradle")
        root.put("gradle.properties", root.read("gradle.properties") + "\nloom_version=1.8.13\n")
        root.change("build.gradle", "expand(version: project.version)", "expand version: project.version")
        val mappings = "mappings loom.officialMojangMappings()"
        root.change("build.gradle", mappings, "")
        root.change("build.gradle", "dependencies {", "dependencies {\n    $mappings")
        root.change("settings.gradle", "url = 'https://maven.fabricmc.net/'",
            "name = \"Fabric\"\nurl = \"https://maven.fabricmc.net\"")
        root.change("settings.gradle", "gradlePluginPortal()", "mavenCentral()\ngradlePluginPortal()")
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertFalse("loom_version" in root.read("gradle.properties"))
        assertTrue("rootProject.name = 'route-fixture'" in root.read("settings.gradle"))

        val minimal = project()
        minimal.put("settings.gradle", "rootProject.name = \"another-root\"\n")
        minimal.change("gradle.properties", "archives_base_name=route-fixture", "")
        minimal.change("build.gradle", "base { archivesName = project.archives_base_name }", "")
        minimal.put("build.gradle", minimal.read("build.gradle").substringBefore("processResources"))
        refuse(minimal, "metadata")
        minimal.change(json, "\${version}", "1.2.3")
        val converted = pass().apply(minimal)
        assertEquals(0, converted.errorCount, converted.refusals.toString())
        assertFalse("archivesName" in minimal.read("build.gradle"))
        assertTrue("rootProject.name = \"another-root\"" in minimal.read("settings.gradle"))
    }

    @Test fun hiddenConditionalOrExtraGradleStatementsVetoTheWholePlan() {
        for ((file, anchor, replacement) in listOf(
            Triple("build.gradle", "plugins {", "if (false) plugins {"),
            Triple("build.gradle", "'1.8.13'", "'1.8.13' apply false"),
            Triple("build.gradle", "dependencies {", "dependencies { ->"),
            Triple("build.gradle", "dependencies {", "dependencies { dep ->"),
            Triple("build.gradle", "dependencies {", "dependencies { implementation 'extra:module:1'\n"),
            Triple("build.gradle", "dependencies {", "dependencies {\n    mappings loom.officialMojangMappings()"),
            Triple("build.gradle", "dependencies {", "dependencies { /* hidden */"),
            Triple("build.gradle", "project.loader_version", "project.loader_version ?: other"),
            Triple("build.gradle", "mappings loom.officialMojangMappings()", "'mappings loom.officialMojangMappings()'"),
            Triple("build.gradle", "processResources {", "processResources { if (false) { runTask() }"),
            Triple("build.gradle", "expand(version: project.version)", "expand(version: project.version).execute()"),
            Triple("build.gradle", "expand(version: project.version)", "expand(version: project.version;)"),
            Triple("build.gradle", "plugins {", "plugins { {"),
            Triple("settings.gradle", "repositories {", "repositories { hidden() ;"),
            Triple("settings.gradle", "repositories {", "repositories { ->"),
            Triple("settings.gradle", "maven {", "if (false) maven {"),
            Triple("settings.gradle", "maven {", "maven { name = 'Fabric'\nname = 'Fabric'\n"),
            Triple("settings.gradle", "gradlePluginPortal()", "gradlePluginPortal()\nincludeBuild('child')"),
            Triple("settings.gradle", "'route-fixture'", "\"\${project.name}\""),
            Triple("settings.gradle", "'route-fixture'", "'route-fixture' /*"),
        )) {
            val root = project()
            root.change(file, anchor, replacement)
            refuse(root, "gradle", file = file)
        }
    }

    @Test fun renderedScriptsRequireBalancedAndCompleteForgeScopes() {
        val root = project()
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val build = root.read("build.gradle")
        val settings = root.read("settings.gradle")
        LoomBuild.verifyForgeBuild(build, context.target, archive = true)
        LoomBuild.verifyForgeSettings(settings, "'route-fixture'")
        for (bad in listOf(
            build + "}",
            build.replace("id 'java'", "id 'java' apply false"),
            build.replace("minecraft {", "other {"),
            build.replace("dependencies {", "dependencies { if (false) { ignored() }"),
            build.replace("project.forge_version", "project.loader_version"),
            build.replace("tasks.named('jar')", "tasks.named('test')"),
            build.replace("finalizedBy 'reobfJar'", "finalizedBy 'reobfJar'\nextra()"),
        )) assertFailsWith<IllegalArgumentException> {
            LoomBuild.verifyForgeBuild(bad, context.target, archive = true)
        }
        for (bad in listOf(
            settings + "/*",
            settings.replace("pluginManagement {", "if (false) pluginManagement {"),
            settings.replace("gradlePluginPortal()", "gradlePluginPortal()\nmavenLocal()"),
            settings.replace("maven.minecraftforge.net", "maven.fabricmc.net"),
            settings.replace("route-fixture", "another-root"),
            settings + "include 'child'\n",
        )) assertFailsWith<IllegalArgumentException> {
            LoomBuild.verifyForgeSettings(bad, "'route-fixture'")
        }
    }

    @Test fun ambiguousBuildsAndConflictingWrapperProofRefuseBeforeWriting() {
        for (extra in listOf("plugins { id 'java' }", "apply plugin: 'shadow'", "loom { splitEnvironmentSourceSets() }",
            "dependencies { modImplementation libs.fabric }", "tasks.register('surprise')", "mappings 'net.fabricmc:yarn:1.18.2'")) {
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
            Triple("build.gradle", "JavaLanguageVersion.of(17)", "JavaLanguageVersion.of(21)"),
            Triple("build.gradle", "JavaLanguageVersion.of(17)", "JavaLanguageVersion.of(version)"),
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
            "\"minecraft\": \"1.18.2\"" to "\"minecraft\": \">=1.18\"", "\"license\":" to "\"other\":",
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
            private static final Item EARLY = Registry.register(Registry.ITEM,
                new ResourceLocation("route_fixture", "early"), new Item(new Item.Properties()));
        """.trimIndent())
        refuse(eager, "registry")
        for ((file, replacement, rule) in listOf(
            Triple(main, "SERVER_STARTED" to "SERVER_UNSUPPORTED", "lifecycle"),
            Triple(main, "server -> System.out.println(server.getPort())" to "this::started", "lifecycle"),
            Triple(main, "register(server -> ticks++)" to "register(phase, server -> ticks++)", "tick"),
            Triple(main, "END_SERVER_TICK" to "END_WORLD_TICK", "tick"),
            Triple(main, "Registry.ITEM" to "Registry.BLOCK", "registry"),
            Triple(main, "\"route_fixture\", \"token\"" to "\"foreign_namespace\", \"token\"", "registry"),
            Triple(main, "Items.STICK" to "Items.UNKNOWN", "item-group"),
            Triple(main, ".tab(GROUP)" to ".tab(dynamicTab())", "item-group"),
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

    @Test fun scopeGuardsCoverShadowingQualifiedOwnersMixinsAndLateFiles() {
        for (member in listOf(
            "Object ServerTickEvents;", "void helper(int Registry) {}", "void helper() { int net = 0; }",
            "static class FabricItemGroupBuilder {}", "void helper() { Object mpEvent = null; }",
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

    @Test fun packetFactoriesAreCapturedExactlyOnceBeforeConnectionAccess() {
        val root = project()
        root.change(main, "private int ticks;", """
            private int ticks;
            private static int sequence;
            private static ServerPlayer recipient() { sequence++; return null; }
            private static ResourceLocation topic() { sequence++; return new ResourceLocation("x", "y"); }
        """.trimIndent())
        root.change(main, "send(player, channel, data)", "send(recipient(), topic(), payload())")
        root.change(client, "send(channel, data)", "send(channel, PacketByteBufs.create())")
        root.change(client, "package org.example;", """
            package org.example;
            import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
        """.trimIndent())
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val body = root.read(main).substringAfter("public static void send(")
        val steps = listOf("mpPlayer = recipient()", "mpChannel = topic()", "mpData = payload()", "mpPlayer.connection.send")
        val offsets = steps.map { body.indexOf(it) }
        assertTrue(offsets.all { it >= 0 } && offsets == offsets.sorted(), body)
        for (call in listOf("recipient()", "topic()", "payload()"))
            assertEquals(1, body.split(call).size - 1)
        val send = root.read(client).substringAfter("public static void send(")
        assertEquals(1, send.split("Unpooled.buffer()").size - 1)
        assertTrue(send.indexOf("Unpooled.buffer()") < send.indexOf("getConnection()"))
    }

    @Test fun anotherMethodsParametersCannotProveAnArgumentOrReceiver() {
        for (variant in listOf(
            "void other(ServerPlayer player, ResourceLocation channel, Object data) { ServerPlayNetworking.send(player, channel, data); }",
            "void other(ServerPlayer player, ResourceLocation channel, FriendlyByteBuf... data) { ServerPlayNetworking.send(player, channel, data); }",
            "void other(ServerPlayer player, ResourceLocation channel) { FriendlyByteBuf data = payload(); ServerPlayNetworking.send(player, channel, data); }",
            "void other(ServerPlayer player, ResourceLocation channel, FriendlyByteBuf data) { if (true) ServerPlayNetworking.send(player, channel, data); }",
            "void other(ServerPlayer player, ResourceLocation channel, FriendlyByteBuf data) { ServerPlayNetworking.send(player, channel, this.payload()); }",
        )) {
            val root = project()
            root.change(main, "private int ticks;", "private int ticks; $variant")
            refuse(root, "networking")
        }
        val overloaded = project()
        overloaded.change(main, "private int ticks;", "private int ticks; static FriendlyByteBuf payload(int x) { return null; }")
        overloaded.change(main, "send(player, channel, data)", "send(player, channel, payload())")
        refuse(overloaded, "networking")
        for (name in listOf("mpPlayer", "mpChannel", "mpData", "mpItem", "mpKey", "mpClientSetup")) {
            val root = project()
            root.change(client, "private int frames;", "private int frames; void other(int $name) {}")
            refuse(root, "scope")
        }
    }

    @Test fun unrelatedFilenamesLiteralAndCommentTokensSurviveOrVetoThePlan() {
        val root = project()
        val helper = "src/main/java/org/example/FabricModInitializer.java"
        val untouched = "package org.example; // ClientPlayNetworking.send(c, d);\nclass FabricModInitializer {}\n"
        root.put(helper, untouched)
        val note = """// ServerTickEvents.END_SERVER_TICK.register(server -> ticks++);"""
        val literal = """String example = "PacketByteBufs.create()";"""
        root.change(main, "private int ticks;", "$note\n    $literal\n    private int ticks;")
        val before = root.read(main)
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(untouched, root.read(helper))
        for (fragment in listOf(note, literal)) {
            assertTrue(fragment in before)
            assertEquals(1, root.read(main).split(fragment).size - 1)
        }
        val split = project()
        split.change(client, "KeyBindingHelper.registerKeyBinding", "KeyBindingHelper./* keep */registerKeyBinding")
        refuse(split, "scope")
        val qualified = project()
        qualified.change(main, "private int ticks;", "private int ticks; void x() { net./* split */fabricmc.loader.api.FabricLoader.getInstance(); }")
        refuse(qualified, "scope")
    }

    @Test fun eachCallbackIsLexicallyIsolatedAndPhasesAreExplicit() {
        val root = project()
        root.change(main, "server -> ticks++);", """server -> ticks++);
            ServerTickEvents.START_SERVER_TICK.register(server -> { ticks += 2; });
            ServerLifecycleEvents.SERVER_STOPPING.register(server -> ticks--);
            ServerLifecycleEvents.SERVER_STARTING.register(server -> ticks++);
            ServerLifecycleEvents.SERVER_STOPPED.register(server -> ticks--);""")
        root.change(client, "START_CLIENT_TICK", "END_CLIENT_TICK")
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val common = root.read(main)
        for (symbol in listOf("Phase.START", "Phase.END", "ServerStartingEvent", "ServerStoppingEvent", "ServerStoppedEvent"))
            assertEquals(1, common.split(symbol).size - 1)
        assertEquals(6, common.split("var server = ").size - 1)
        assertTrue("Phase.END" in root.read(client))
    }

    @Test fun missingBuildAndDescriptorProofDoNotLeakPartiallyPlannedOutputs() {
        for ((path, old, new) in listOf(
            Triple("gradle.properties", "0.77.0+1.18.2", "0.77.0+1.19.2"),
            Triple("build.gradle", "loom.officialMojangMappings()", "libs.yarn"),
            Triple("build.gradle", "id 'fabric-loom'", "id 'java'\n    id 'fabric-loom'"),
        )) {
            val root = project()
            root.change(path, old, new)
            refuse(root, "gradle")
        }
        for ((old, new) in listOf(
            "\"main\":" to "\"main\":[\"org.example.Bootstrap\"],\"main\":",
            "\"fabric-api\": \"*\"" to "\"fabric-api\": \"*\", \"fabric-api\": \"*\"",
            "\"fabric-api\": \"*\"" to "\"fabric-api\": \"0.77.0+1.19.2\"",
            "\"java\": \">=17\"" to "\"java\": \">=21\"",
            "org.example.ClientHooks" to "org.example.Bootstrap",
        )) {
            val root = project()
            root.change(json, old, new)
            refuse(root, "metadata")
        }
    }

    @Test fun ownerSideAndDuplicateKeysRequireIndependentProof() {
        for ((file, old, replacement, rule) in listOf(
            listOf(main, "import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;", "", "tick"),
            listOf(main, "import net.minecraft.core.Registry;", "", "registry"),
            listOf(main, "import net.minecraft.world.item.Items;", "", "item-group"),
            listOf(client, "import net.minecraft.client.KeyMapping;", "", "keybind"),
            listOf(client, "import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;", "", "tooltip"),
            listOf(client, "import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;", "", "networking"),
            listOf(main, "ServerTickEvents.END_SERVER_TICK", "ServerTickEvents.END_CLIENT_TICK", "tick"),
            listOf(client, "ItemTooltipCallback.EVENT", "ItemTooltipCallback.OTHER", "tooltip"),
            listOf(main, "import net.fabricmc.api.ModInitializer;", "", "entrypoint"),
        )) {
            val root = project()
            root.change(file, old, replacement)
            refuse(root, rule)
        }
        for ((file, marker, rule) in listOf(
            Triple(main, "Registry.register(", "registry"),
            Triple(client, "KeyBindingHelper.registerKeyBinding(", "keybind"),
        )) {
            val root = project()
            val registration = root.read(file).lines().single { marker in it }.trim()
            root.change(file, registration, "$registration\n        $registration")
            refuse(root, rule)
        }
    }

    @Test fun loaderOnlyEntrypointsDoNotRequireOrInventAggregateApi() {
        val root = project()
        for (path in listOf("build.gradle", "gradle.properties")) {
            root.put(path, root.read(path).lines().filterNot { "fabric_version" in it }.joinToString("\n"))
        }
        root.put(json, root.read(json).replace(Regex(""",\s*"fabric-api":\s*"\*""""), ""))
        refuse(root, "scope")
        root.put(main, """
            package org.example;
            import net.fabricmc.api.ModInitializer;
            public class Bootstrap implements ModInitializer { public void onInitialize() {} }
        """.trimIndent())
        root.put(client, """
            package org.example;
            import net.fabricmc.api.ClientModInitializer;
            public class ClientHooks implements ClientModInitializer { public void onInitializeClient() {} }
        """.trimIndent())
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertFalse("fabric" in root.read("build.gradle"))
        assertFalse("fabric" in root.read(toml))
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
        val transaction = Publication(beforePublish = { path ->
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
        Files.writeString(pair.lockPath.resolveSibling("yarn-1.18.2+build.4-v2.jar"), "wrong build")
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
        for (relative in listOf(".modporter-1182.transaction", "src/main/java")) {
            val root = project()
            val victim = root.resolve(relative)
            val evidence = sandbox.resolve(victim.fileName)
            val worker = FabricToForgeProject(context, sdk, Publication(beforePublish = {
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

    @Test fun requirePinnedWrapperChecksum() {
        val root = project()
        root.put(wrapper, root.read(wrapper).lines().filterNot { it.startsWith("distributionSha256Sum=") }.joinToString("\n"))
        refuse(root, "wrapper")
    }
}
