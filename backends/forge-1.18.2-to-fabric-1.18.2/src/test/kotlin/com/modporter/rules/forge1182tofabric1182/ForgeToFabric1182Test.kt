package com.modporter.rules.forge1182tofabric1182

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PipelineResult
import com.modporter.report.ReportGenerator
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.registry.PhysicalIdentity
import java.security.MessageDigest
import java.util.HexFormat
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import com.modporter.rules.RulePacks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.URLClassLoader
import java.util.jar.JarFile
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.Base64
import kotlin.test.assertEquals
import javax.tools.ToolProvider
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ForgeToFabric1182Test {
    private val route = requireNotNull(MigrationRoutes.get("forge-1.18.2-to-fabric-1.18.2"))
    private val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
        allowExperimental = true)
    private lateinit var sdk: SdkPair
    private val java = "src/main/java/org/example/"
    private val lamp = java + "Lamp.java"
    private val hooks = java + "Hooks.java"
    private val keys = java + "Keys.java"
    private val display = java + "Display.java"

    @BeforeAll
    fun compileFixtures(@TempDir root: Path) {
        sdk = FixtureSdks.create(root, context)
    }

    private fun pass(pair: SdkPair? = sdk): Pass = RulePacks.create(route.rulePacks.single(), context,
        PipelineOptions(sdkPair = pair)).single()

    private fun project(root: Path): Path {
        val path = Files.createTempDirectory(root, "project").toRealPath()
        for (key in listOf("build.gradle", "settings.gradle", "gradle.properties", WRAPPER, TOML, lamp, hooks, keys, display)) {
            val target = path.resolve(key)
            Files.createDirectories(target.parent)
            requireNotNull(javaClass.getResourceAsStream("/forge1182/$key")).use { Files.copy(it, target) }
        }
        return path
    }

    private fun snapshot(root: Path) = Files.walk(root).use { stream ->
        stream.toList().associate { path ->
            val bytes = if (Files.isDirectory(path)) null else Base64.getEncoder().encodeToString(Files.readAllBytes(path))
            root.relativize(path) to (Files.getLastModifiedTime(path) to bytes)
        }
    }

    private fun Path.edit(file: String, from: String, to: String) {
        val path = resolve(file)
        val source = Files.readString(path)
        check(from in source) { "Missing fixture text $from" }
        Files.writeString(path, source.replace(from, to))
    }

    private fun refused(root: Path, rule: String, testPass: Pass = pass()) {
        val original = snapshot(root)
        for (write in listOf(false, true)) {
            val result = if (write) testPass.apply(root) else testPass.analyze(root)
            assertEquals(rule, result.refusals.singleOrNull()?.ruleId, result.toString())
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty() && result.fallbacks.isEmpty())
            assertEquals(original, snapshot(root), "Refusal mutated files or left a temporary directory")
        }
    }

    @Test fun serviceLoaderDryRunAndCompleteApply(@TempDir root: Path) {
        assertEquals(RouteStatus.EXPERIMENTAL, route.status)
        assertTrue(RulePacks.descriptor(route.rulePacks.single()).requiresSdkPair)
        val path = project(root)
        val before = snapshot(path)
        val pipeline = pass()
        val preview = pipeline.analyze(path)
        assertEquals(0, preview.errorCount, preview.refusals.toString())
        assertEquals(before, snapshot(path))
        val res = pipeline.apply(path)
        assertEquals(0, res.errorCount, res.refusals.toString())
        assertEquals(preview.changes, res.changes)
        assertEquals(JavaMigration.RULES - JavaMigration.SCOPE, res.acceptedMatches.toSet())
        assertTrue(res.fallbacks.isEmpty())
        assertFalse(Files.exists(path.resolve(TOML)))
        fun contains(file: String, vararg fragments: String) {
            val text = Files.readString(path.resolve(file))
            fragments.forEach { assertTrue(it in text, "Missing $it in $text") }
            assertFalse("net.minecraftforge" in text, text)
        }
        contains("build.gradle", "id 'fabric-loom' version '1.8.13'", "net.fabricmc:yarn", "fabric-api", "java-library")
        contains("settings.gradle", "https://maven.fabricmc.net/", "'signal-lamp'")
        contains(WRAPPER, "gradle-8.10.2-bin.zip", requireNotNull(context.target.gradleDistributionSha256))
        contains("gradle.properties", "yarn_mappings=1.18.2+build.4", "loader_version=0.16.10", "fabric_version=0.77.0+1.18.2")
        assertFalse("forge_version" in Files.readString(path.resolve("gradle.properties")))
        val json = Json.parseToJsonElement(Files.readString(path.resolve(JSON))).jsonObject
        assertEquals("signal_lamp", json.getValue("id").jsonPrimitive.content)
        assertEquals("1.2.3", json.getValue("version").jsonPrimitive.content)
        assertEquals("MIT", json.getValue("license").jsonPrimitive.content)
        assertEquals("1.18.2", json.getValue("depends").jsonObject.getValue("minecraft").jsonPrimitive.content)
        val entrypoints = json.getValue("entrypoints").jsonObject
        fun entries(key: String) = entrypoints.getValue(key).jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("org.example.Lamp", "org.example.Hooks"), entries("main"))
        assertEquals(listOf("org.example.Display", "org.example.Keys"), entries("client"))
        contains(lamp, "implements net.fabricmc.api.ModInitializer", "onInitialize()", "Registry.register(",
            "Registry.ITEM", "new net.minecraft.util.Identifier(\"signal_lamp\", \"lamp\")", "return LAMP.get()")
        contains(hooks, "ServerLifecycleEvents.SERVER_STARTED", "ServerTickEvents.END_SERVER_TICK",
            "UseBlockCallback.EVENT", "UseItemCallback.EVENT", "return net.minecraft.util.ActionResult.PASS",
            "TypedActionResult.pass(net.minecraft.item.ItemStack.EMPTY)",
            "command.v1.CommandRegistrationCallback.EVENT.register((_mpDispatcher, _mpDedicated)",
            "CommandManager.literal", "\"e.getPlayer()\"")
        contains(keys, "ClientModInitializer", "onInitializeClient()", "KeyBindingHelper.registerKeyBinding(KEY)")
        contains(display, "HudRenderCallback.EVENT", "delta = _mpDelta", "ItemTooltipCallback.EVENT",
            "_mpLines.add(new net.minecraft.text.LiteralText", "ClientTickEvents.START_CLIENT_TICK")
    }

    private fun ordinaryMain(path: Path, members: String) {
        Files.writeString(path.resolve(lamp), """
            package org.example;
            import net.minecraftforge.fml.common.Mod;
            @Mod(Lamp.ID)
            public class Lamp {
                public static final String ID = "signal_lamp";
                $members
            }
        """.trimIndent())
    }

    @Test fun refusesInitializerOverloadCapture(@TempDir root: Path) {
        val main = project(root)
        ordinaryMain(main, "static void onInitialize(Object... args) {} public Lamp() { onInitialize(); }")
        refused(main, JavaMigration.API)
        val subclass = project(root)
        ordinaryMain(subclass, "")
        Files.writeString(subclass.resolve(java + "Derived.java"), """
            package org.example;
            public class Derived extends Lamp {
                void onInitialize(Object... args) {}
                public Derived() { onInitialize(); }
            }
        """.trimIndent())
        refused(subclass, JavaMigration.API)
        subclass.edit(java + "Derived.java", "extends Lamp", "")
        assertEquals(0, pass().analyze(subclass).errorCount)
        for ((file, method) in listOf(hooks to "onInitialize", display to "onInitializeClient")) {
            val path = project(root)
            val member = "static void $method(Object... args) {} void use() { $method(); }"
            val header = "class " + file.substringAfterLast('/').removeSuffix(".java") + " {"
            path.edit(file, header, "$header $member")
            refused(path, JavaMigration.API)
        }
    }

    @Test fun refusesRemovedListenerCallsAndReferencesAcrossUnits(@TempDir root: Path) {
        val overload = "public static void started(Object ignored) {}"
        for (use in listOf("Hooks.started(null);",
            "java.util.function.Consumer<net.minecraftforge.event.server.ServerStartedEvent> ref = Hooks::started;")) {
            val path = project(root)
            path.edit(hooks, "private static int ticks;", "$overload private static int ticks;")
            Files.writeString(path.resolve(java + "Caller.java"),
                "package org.example; public class Caller { void invoke() { $use } }")
            refused(path, JavaMigration.API)
            assertEquals(java + "Caller.java", pass().analyze(path).refusals.single().file.toString())
        }
        val same = project(root)
        same.edit(hooks, "private static int ticks;",
            "$overload static void invoke() { started(null); } private static int ticks;")
        refused(same, JavaMigration.API)

        val unrelated = project(root)
        unrelated.edit(hooks, "private static int ticks;",
            "$overload static void invoke() { started((Object) null); } private static int ticks;")
        val result = pass().apply(unrelated)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue("started((Object) null)" in Files.readString(unrelated.resolve(hooks)))
    }

    @Test fun preservesOrdinaryConstructionEffects(@TempDir root: Path) {
        val path = project(root)
        ordinaryMain(path, "public static int count; public Lamp() { count++; }")
        val helper = Files.writeString(path.resolve(java + "Factory.java"),
            "package org.example; public class Factory { public static Lamp make() { return new Lamp(); } }")
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val classes = Files.createDirectory(root.resolve("classes"))
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0, compiler.run(null, null, null, "--release", "17", "-proc:none", "-classpath",
            sdk.target.toString(), "-d", classes.toString(), path.resolve(lamp).toString(), helper.toString()))
        URLClassLoader(arrayOf(classes.toUri().toURL(), sdk.target.toUri().toURL()), null).use { loader ->
            val type = loader.loadClass("org.example.Lamp")
            val make = loader.loadClass("org.example.Factory").getMethod("make")
            val count = type.getField("count")
            val instance = make.invoke(null)
            assertEquals(1, count.getInt(null))
            type.getMethod("onInitialize").invoke(instance)
            assertEquals(1, count.getInt(null))
            make.invoke(null)
            assertEquals(2, count.getInt(null))
        }
    }

    @Test fun simpleConstructorAndCommonSetupRemainScoped(@TempDir root: Path) {
        val path = project(root)
        Files.writeString(path.resolve(lamp), """
            package org.example;
            import net.minecraftforge.fml.common.Mod;
            @Mod(Lamp.ID)
            public class Lamp {
                public static final String ID = "signal_lamp";
                public static int count;
                public Lamp() {
                    int first = count++, second = count++;
                    count += first + second;
                }
            }
        """.trimIndent())
        val setup = path.resolve(java + "Setup.java")
        Files.writeString(setup, """
            package org.example;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
            @Mod.EventBusSubscriber(modid = Lamp.ID, bus = Mod.EventBusSubscriber.Bus.MOD)
            public class Setup {
                @SubscribeEvent
                public static void ready(FMLCommonSetupEvent e) { Lamp.count++; }
            }
        """.trimIndent())
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val output = Files.readString(path.resolve(lamp))
        assertTrue("int first = count++, second = count++;" in output.substringAfter("public Lamp()").substringBefore("onInitialize()"))
        assertEquals(2, Regex("count\\+\\+").findAll(output).count())
        assertTrue("Lamp.count++;" in Files.readString(setup).substringAfter("private static void _mpBind()"))
        assertTrue("org.example.Setup" in Files.readString(path.resolve(JSON)))
    }

    @Test fun preservesArgumentOrderAndEachEvaluationExactlyOnce(@TempDir root: Path) {
        val path = project(root)
        path.edit(keys, "    @SubscribeEvent", """
            private static int step;
            private static String name(int n) { return "key." + n; }
            @SubscribeEvent
        """.trimIndent())
        val args = "name(step++), step++, name(step++)"
        path.edit(keys, "registerKeyBinding(KEY)", "registerKeyBinding(new KeyMapping($args))")
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val output = Files.readString(path.resolve(keys))
        assertTrue("KeyBindingHelper.registerKeyBinding(new net.minecraft.client.option.KeyBinding($args))" in output)
        assertEquals(3, Regex("step\\+\\+").findAll(output).count())
        assertEquals(1, Regex("getStackInHand").findAll(Files.readString(path.resolve(hooks))).count())
        assertEquals(2, Regex("new net.minecraft.item.Item\\(").findAll(Files.readString(path.resolve(lamp))).count())
    }

    @Test fun keepsSimilarFilenamesCommentsStringsAndSiblingLocalNames(@TempDir root: Path) {
        val path = project(root)
        val helper = path.resolve(java + "ClientRegistryMixin.java")
        val contents = """
            package org.example;
            // @Mod and ClientRegistry.registerKeyBinding(e) are documentation.
            public class ClientRegistryMixin {
                public Object getPlayer() { return "e.getPlayer()"; }
            }
        """.trimIndent()
        Files.writeString(helper, contents)
        val unrelated = "static Object read(ClientRegistryMixin e) { return e.getPlayer(); }"
        path.edit(hooks, "private static int ticks;", "// e.getPlayer() remains here\n    $unrelated\n    private static int ticks;")
        path.edit("gradle.properties", "mod_version=", "# forge_version=comment\nmod_version=")
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val output = Files.readString(path.resolve(hooks))
        assertEquals(contents, Files.readString(helper))
        assertTrue(unrelated in output && "// e.getPlayer() remains here" in output && "\"e.getPlayer()\"" in output)
        assertTrue("last = _mpPlayer;" in output)
        assertTrue("# forge_version=comment" in Files.readString(path.resolve("gradle.properties")))
    }

    @Test fun refusesShadowRebindingAndLostComments(@TempDir root: Path) {
        val shadow = project(root)
        Files.writeString(shadow.resolve(java + "TickEvent.java"), "package org.example; public class TickEvent {}")
        shadow.edit(hooks, "private static int ticks;", "private static Class<?> type = TickEvent.class; private static int ticks;")
        refused(shadow, JavaMigration.SCOPE)
        for ((file, from, to) in listOf(
            Triple(lamp, "@Mod(Lamp.ID)", "@Mod(/* keep */ Lamp.ID)"),
            Triple(hooks, "last = e.getPlayer();", "/* keep */ last = e.getPlayer();"),
            Triple(keys, "registerKeyBinding(KEY)", "registerKeyBinding(/* keep */ KEY)"),
            Triple(hooks, "last = e.getServer();", "last = e.\\u0067etServer();")
        )) {
            val path = project(root)
            path.edit(file, from, to)
            refused(path, JavaMigration.SCOPE)
        }
    }

    @Test fun blockFactoryAndUnrelatedNames(@TempDir root: Path) {
        val path = project(root)
        path.edit(lamp, "import net.minecraft.world.item.Item;",
            "import net.minecraft.world.level.block.Block;\nimport net.minecraft.world.level.block.state.BlockBehaviour;\nimport net.minecraft.world.level.material.Material;")
        path.edit(lamp, "new Item(new Item.Properties())", "new Block(BlockBehaviour.Properties.of(Material.STONE))")
        path.edit(lamp, "Item", "Block")
        path.edit(lamp, "ITEMS", "BLOCKS")
        path.edit(lamp, "signal_lamp", "other_namespace")
        path.edit(TOML, "signal_lamp", "other_namespace")
        path.edit("gradle.properties", "signal_lamp", "other_namespace")
        val helper = path.resolve(java + "Helper.java")
        val text = "package org.example; public class Helper { void register() {} void getDispatcher() {} }"
        Files.writeString(helper, text)
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(text, Files.readString(helper))
        val output = Files.readString(path.resolve(lamp))
        assertTrue("Registry.BLOCK" in output && "AbstractBlock.Settings.of(net.minecraft.block.Material.STONE)" in output &&
            "Identifier(\"other_namespace\"" in output)
    }

    @Test fun rendererRegistrationRequiresTheModBusAndClientScope(@TempDir root: Path) {
        val path = project(root)
        path.edit(keys, "import net.minecraft.client.KeyMapping;", """
            import net.minecraft.client.KeyMapping;
            import net.minecraftforge.client.event.EntityRenderersEvent;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.client.renderer.entity.ThrownItemRenderer;
        """.trimIndent())
        path.edit(keys, "    @SubscribeEvent", """
            @SubscribeEvent
            public static void renderer(EntityRenderersEvent.RegisterRenderers e) {
                e.registerEntityRenderer(EntityType.SNOWBALL, ThrownItemRenderer::new);
            }
            @SubscribeEvent
        """.trimIndent())
        path.edit(keys, "Dist.CLIENT", "Dist.DEDICATED_SERVER")
        refused(path, JavaMigration.API)
        path.edit(keys, "Dist.DEDICATED_SERVER", "Dist.CLIENT")
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val output = Files.readString(path.resolve(keys))
        assertTrue("EntityRendererRegistry.register(net.minecraft.entity.EntityType.SNOWBALL" in output)
        assertTrue("FlyingItemEntityRenderer::new" in output)
    }

    @Test fun refusesClientLeakAndUnresolvedOrConflictingScope(@TempDir root: Path) {
        for (code in listOf("Keys.class", "missing.getPlayer()", "new Object() {}")) {
            val path = project(root)
            path.edit(hooks, "last = e.getPlayer();", "last = $code;")
            refused(path, JavaMigration.SCOPE)
        }
        val wrongBus = project(root)
        wrongBus.edit(lamp, "ITEMS.register(bus);", "IEventBus other = bus; ITEMS.register(other);")
        refused(wrongBus, JavaMigration.REGISTRY)
    }

    @Test fun rejectsForeignReceiversAndDuplicateCallbacks(@TempDir root: Path) {
        val phase = project(root)
        phase.edit(hooks, "private static int ticks;", "private static TickEvent.ServerTickEvent other; private static int ticks;")
        phase.edit(hooks, "e.phase ==", "other.phase ==")
        refused(phase, SubscriberPass.TICK)

        val indirect = project(root)
        indirect.edit(keys, "ClientRegistry.registerKeyBinding(KEY);", "new ClientRegistry().registerKeyBinding(KEY);")
        refused(indirect, SubscriberPass.KEY)

        val duplicate = project(root)
        duplicate.edit(hooks, "private static int ticks;", """
            private static int ticks;
            @SubscribeEvent public static void second(TickEvent.ServerTickEvent event) {
                if (event.phase == TickEvent.Phase.END) { ticks++; }
            }
        """.trimIndent())
        refused(duplicate, SubscriberPass.TICK)
    }

    @Test fun rejectsUnownedOrIncompleteGradleScopes(@TempDir root: Path) {
        for ((file, from, to) in listOf(
            Triple("build.gradle", "plugins {", "if (false)\nplugins {"),
            Triple("build.gradle", "dependencies {", "dependencies { hidden { }"),
            Triple("build.gradle", "dependencies {", "dependencies { if (false)\n"),
            Triple("build.gradle", "}\nversion =", "} version ="),
            Triple("build.gradle", "version = mod_version", "version = mod_version { unsafe() }"),
            Triple("build.gradle", "id 'java-library'", "id 'java-library' /* keep */"),
            Triple("build.gradle", "id 'java-library'", "id'java-library'"),
            Triple("settings.gradle", "repositories {", "repositories { repo ->"),
            Triple("settings.gradle", "gradlePluginPortal()", "gradlePluginPortal() { include ':extra' }"),
            Triple("settings.gradle", "maven {", "if (true) maven {")
        )) {
            val path = project(root)
            path.edit(file, from, to)
            refused(path, GRADLE)
        }
    }

    @Test fun reportsStayRelativeAcrossDisjointRoots(@TempDir root: Path) {
        fun reports(dir: Path, result: PassResult): Pair<String, String> {
            val pipeline = PipelineResult(listOf(result), dryRun = false, migrationContext = context)
            val md = dir.resolve("report.md")
            val json = dir.resolve("report.json")
            ReportGenerator().apply {
                generate(pipeline, md)
                generateRuleReport(pipeline, json)
            }
            return Files.readString(md) to Files.readString(json)
        }
        fun exercise(dir: Path): List<Pair<String, String>> {
            val good = project(dir)
            val applied = pass().apply(good)
            assertEquals(0, applied.errorCount, applied.refusals.toString())
            assertTrue(applied.changes.all { !it.file.isAbsolute && '\\' !in it.file.toString() })
            val ok = reports(dir, applied)
            assertTrue("$hooks:22" in ok.first)

            val bad = project(dir)
            bad.edit(hooks, "e.phase ==", "e.phase !=")
            val rejected = pass().apply(bad)
            assertEquals(hooks, rejected.refusals.single().file.toString())
            val veto = reports(dir, rejected)
            assertTrue(hooks in veto.first && hooks in veto.second)

            val missing = dir.resolve("absent-input")
            val unreadable = pass().apply(missing)
            assertEquals(LAYOUT, unreadable.refusals.single().ruleId)
            val io = reports(dir, unreadable)
            assertFalse("absent-input" in io.first || "absent-input" in io.second)
            return listOf(ok, veto, io).also { pairs ->
                pairs.forEach { (md, json) ->
                    assertFalse(dir.fileName.toString() in md || dir.fileName.toString() in json)
                }
            }
        }
        assertEquals(exercise(Files.createDirectory(root.resolve("private-origin-one"))),
            exercise(Files.createDirectory(root.resolve("private-origin-two"))))
    }

    @Test fun reportsRuleSpecificEditsAndRepeatedMatches(@TempDir root: Path) {
        val path = project(root)
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        fun locations(rule: String) = result.changes.filter { it.ruleId == rule }.map { it.file.toString() to it.line }
        assertEquals(listOf(lamp to 14, lamp to 15, lamp to 16, lamp to 18), locations(JavaMigration.REGISTRY))
        assertEquals(listOf(display to 28, hooks to 22), locations(SubscriberPass.TICK))
        assertEquals(listOf(hooks to 27, hooks to 32), locations(SubscriberPass.INTERACTION))
        assertEquals(listOf(hooks to 17), locations(SubscriberPass.LIFECYCLE))
        assertEquals(listOf(hooks to 37), locations(SubscriberPass.COMMAND))
        assertEquals(listOf(display to 16), locations(SubscriberPass.RENDER))
        assertEquals(listOf(display to 23), locations(SubscriberPass.TOOLTIP))
        assertEquals(listOf(keys to 14), locations(SubscriberPass.KEY))
        assertTrue(result.changes.none { it.file.toString().endsWith(".java") && it.line == 1 })
        val ticks = result.changes.filter { it.ruleId == SubscriberPass.TICK }
        assertTrue(ticks.all { it.before.startsWith("@SubscribeEvent") })
        assertTrue("ClientTickEvents.START_CLIENT_TICK.register((_mpClient) -> { frames++; });" in ticks[0].after)
        assertTrue("ServerTickEvents.END_SERVER_TICK.register((_mpServer) -> { ticks++; });" in ticks[1].after)
        for (change in result.changes.filter { it.before.startsWith("@SubscribeEvent") }) {
            val output = Files.readString(path.resolve(change.file.toString()))
            assertTrue(change.after.isNotBlank() && change.after in output.substringAfter("private static void _mpBind()"))
        }
        val registry = result.changes.filter { it.ruleId == JavaMigration.REGISTRY }
        assertTrue(registry.first().after.isEmpty() && registry.last().after.isEmpty())
        val registrations = listOf("LAMP", "SHADE").mapIndexed { index, name ->
            val handle = registry[index + 1]
            assertTrue("RegistryObject<Item> $name =" in handle.before)
            assertTrue("Supplier<net.minecraft.item.Item> $name =" in handle.after)
            val call = handle.after.lines().single { "Registry.register(" in it }
            assertTrue("_mpStored_$name = " in call && "\", \"${name.lowercase()}\")" in call)
            call
        }
        val output = Files.readString(path.resolve(lamp))
        assertEquals(registrations, output.substringAfter("onInitialize()").lines().filter { "Registry.register(" in it })
        assertTrue(result.changes.filter { it.ruleId == JavaMigration.API }.none {
            "net.fabricmc.fabric.api." in it.after || "Registry.register(" in it.after || "_mpStored_" in it.after
        })
        assertTrue(result.changes.filter { it.file.toString().endsWith(".java") }
            .groupBy { it.file }.values.all { edits -> edits.zipWithNext().all { (a, b) -> a.line <= b.line } })
        val outcomes = result.ruleOutcomes().associateBy { it.ruleId }
        for (rule in listOf(SubscriberPass.INTERACTION, SubscriberPass.TICK)) {
            assertEquals(2, outcomes.getValue(rule).accepted)
            assertEquals(2, outcomes.getValue(rule).changes)
        }
        assertEquals(4, outcomes.getValue(JavaMigration.API).accepted)
        assertEquals(2, outcomes.getValue(JavaMigration.REGISTRY).accepted)
        assertEquals(4, outcomes.getValue(JavaMigration.REGISTRY).changes)
    }

    @Test fun sameFileTickPhasesKeepSeparateBodies(@TempDir root: Path) {
        val path = project(root)
        path.edit(hooks, "    private static int ticks;", """
            private static int ticks;
            @SubscribeEvent public static void early(TickEvent.ServerTickEvent e) {
                if (e.phase == TickEvent.Phase.START) { ticks += 2; }
            }
        """.trimIndent())
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val ticks = result.changes.filter { it.ruleId == SubscriberPass.TICK }
        assertEquals(3, result.acceptedMatches.count { it == SubscriberPass.TICK })
        assertEquals(listOf(display to 28, hooks to 14, hooks to 25), ticks.map { it.file.toString() to it.line })
        assertTrue("early(" in ticks[1].before && "START_SERVER_TICK.register((_mpServer) -> { ticks += 2; });" in ticks[1].after)
        assertTrue("void tick(" in ticks[2].before && "END_SERVER_TICK.register((_mpServer) -> { ticks++; });" in ticks[2].after)
        val output = Files.readString(path.resolve(hooks))
        assertTrue(ticks[1].after in output && ticks[2].after in output.substringAfter(ticks[1].after))
    }

    private fun files(path: Path): Map<String, FileImage> = Files.walk(path).use { entries ->
        entries.filter { Files.isRegularFile(it) }.toList().associate {
            path.relativize(it).joinToString("/") to FileImage.read(it)
        }
    }

    @Test fun neverClobbersConcurrentFabricDescriptor(@TempDir root: Path) {
        val path = project(root)
        val original = files(path)
        val destination = path.resolve(JSON)
        val migration = ForgeToFabricPass(context, sdk) { key ->
            if (key == JSON) Files.writeString(destination, "external", StandardOpenOption.CREATE_NEW)
        }
        assertFailsWith<IOException> { migration.apply(path) }
        assertEquals("external", Files.readString(destination))
        assertEquals(original, files(path) - JSON)
    }

    @Test fun rechecksRetirementIdentityAndBytes(@TempDir root: Path) {
        for (replace in listOf(false, true)) {
            val path = project(root)
            val original = files(path)
            val descriptor = path.resolve(TOML)
            var edited: FileImage? = null
            val migration = ForgeToFabricPass(context, sdk) { key ->
                if (key == TOML) {
                    assertTrue(Files.isRegularFile(path.resolve(JSON)))
                    if (replace) {
                        Files.move(descriptor, root.resolve("saved.toml"))
                        Files.writeString(descriptor, original.getValue(TOML).text, StandardOpenOption.CREATE_NEW)
                    } else {
                        Files.writeString(descriptor, "\n# concurrent edit", StandardOpenOption.APPEND)
                    }
                    edited = FileImage.read(descriptor)
                }
            }
            assertFailsWith<IOException> { migration.apply(path) }
            assertEquals(original + (TOML to requireNotNull(edited)), files(path))
            assertFalse(Files.exists(path.resolve(JSON)))
        }
    }

    @Test fun lateResourceVetoRollsBackOnlyMigrationWrites(@TempDir root: Path) {
        val recipe = "src/main/resources/data/example/recipes/late.json"
        val conditional = """{"fabric:load_conditions":[{"condition":"fabric:all_mods_loaded","values":["optional"]}]}"""
        for ((before, after) in listOf(null to conditional, null to "{}", "{}" to conditional,
            "{}" to """{"group":"changed"}""", "{}" to null, "{}" to "{}")) {
            val path = project(root)
            val target = path.resolve(recipe)
            if (before != null) {
                Files.createDirectories(target.parent)
                Files.writeString(target, before)
            }
            val original = files(path)
            var edited: FileImage? = null
            val migration = ForgeToFabricPass(context, sdk) { key ->
                if (key == TOML) {
                    assertTrue(Files.isRegularFile(path.resolve(JSON)))
                    assertEquals(original.getValue(TOML), FileImage.read(path.resolve(TOML)))
                    Files.createDirectories(target.parent)
                    if (before == after) Files.move(target, root.resolve("previous.json"))
                    if (after == null) Files.delete(target) else {
                        Files.writeString(target, after)
                        edited = FileImage.read(target)
                    }
                }
            }
            val result = migration.apply(path)
            val veto = result.refusals.single()
            assertEquals(LAYOUT, veto.ruleId)
            assertEquals(recipe, veto.file.toString())
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty() && result.fallbacks.isEmpty())
            assertEquals(original.getValue(TOML), FileImage.read(path.resolve(TOML)))
            assertFalse(Files.exists(path.resolve(JSON)))
            val expected = if (after == null) original - recipe else original + (recipe to requireNotNull(edited))
            assertEquals(expected, files(path))
        }
    }

    @Test fun binaryAssetsAreComparedWithoutTextDecoding(@TempDir root: Path) {
        val asset = "src/main/resources/assets/example/textures/late.png"
        val bytes = byteArrayOf(-1, 0, 1)
        val path = project(root)
        val target = path.resolve(asset)
        Files.createDirectories(target.parent)
        Files.write(target, bytes)
        val descriptor = FileImage.read(path.resolve(TOML))
        val migration = ForgeToFabricPass(context, sdk) { key ->
            if (key == TOML) Files.write(target, byteArrayOf(-1, 0, 2))
        }
        val result = migration.apply(path)
        assertEquals(asset, result.refusals.single().file.toString())
        assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(descriptor, FileImage.read(path.resolve(TOML)))
        assertFalse(Files.exists(path.resolve(JSON)))
        assertTrue(Files.readAllBytes(target).contentEquals(byteArrayOf(-1, 0, 2)))
        assertEquals(0, pass().apply(path).errorCount)
    }

    @Test fun protectsEditedSourceDuringPublication(@TempDir root: Path) {
        val path = project(root)
        val original = files(path)
        var edited: FileImage? = null
        val migration = ForgeToFabricPass(context, sdk) { key ->
            if (key == hooks) {
                Files.writeString(path.resolve(hooks), "\n// saved by another editor", StandardOpenOption.APPEND)
                edited = FileImage.read(path.resolve(hooks))
            }
        }
        assertFailsWith<IOException> { migration.apply(path) }
        assertEquals(original + (hooks to requireNotNull(edited)), files(path))
    }

    @Test fun rollbackLeavesForeignReplacementsAlone(@TempDir root: Path) {
        for (replace in listOf(false, true)) {
            val path = project(root)
            val original = files(path)
            val destination = path.resolve(JSON)
            var edited: FileImage? = null
            val migration = ForgeToFabricPass(context, sdk) { key ->
                if (key == TOML) {
                    if (replace) {
                        val text = Files.readString(destination)
                        Files.delete(destination)
                        Files.writeString(destination, text, StandardOpenOption.CREATE_NEW)
                    } else {
                        Files.writeString(destination, "external")
                    }
                    edited = FileImage.read(destination)
                    throw IOException("Injected final retirement failure")
                }
            }
            assertFailsWith<IOException> { migration.apply(path) }
            assertEquals(original + (JSON to requireNotNull(edited)), files(path))
        }
    }

    @Test fun smokeRequiresAppliedVisibleRuleEvidence(@TempDir root: Path) {
        val applied = pass().apply(project(root))
        assertEquals(0, applied.errorCount, applied.refusals.toString())
        val report = root.resolve("rules.json")
        val markdown = root.resolve("report.md")
        fun checkReport(passResult: PassResult, dryRun: Boolean, valid: Boolean) {
            val pipeline = PipelineResult(listOf(passResult), dryRun, migrationContext = context)
            ReportGenerator().apply {
                generateRuleReport(pipeline, report)
                generate(pipeline, markdown)
            }
            val validator = ProcessBuilder("python", "-B", "-c", """
                import sys
                from pathlib import Path
                from smoke_runner import verify_report
                try:
                    verify_report(Path(sys.argv[1]), Path(sys.argv[2]))
                except ValueError as error:
                    print(error)
                    sys.exit(3)
            """.trimIndent(), report.toString(), markdown.toString()).directory(Path.of("backends", route.id, "validation").toFile())
                .redirectErrorStream(true).start()
            val output = validator.inputStream.bufferedReader().use { it.readText() }
            assertEquals(if (valid) 0 else 3, validator.waitFor(), output)
        }
        checkReport(applied, dryRun = false, valid = true)
        checkReport(applied, dryRun = true, valid = false)
        checkReport(applied.copy(skipped = listOf("unconverted")), dryRun = false, valid = false)
        checkReport(applied.copy(hiddenRuleChanges = mapOf(SubscriberPass.TICK to 1)), dryRun = false, valid = false)
        checkReport(applied.copy(changes = applied.changes.filterNot { it.ruleId == SubscriberPass.TICK }),
            dryRun = false, valid = false)
        checkReport(applied.copy(acceptedMatches = applied.acceptedMatches - JavaMigration.REGISTRY),
            dryRun = false, valid = false)
        checkReport(applied.copy(changes = applied.changes.map {
            if (it.ruleId == SubscriberPass.TICK) it.copy(after = "") else it
        }), dryRun = false, valid = false)
        checkReport(applied.copy(changes = applied.changes.map {
            if (it.ruleId == JavaMigration.REGISTRY) it.copy(file = Path.of(hooks)) else it
        }), dryRun = false, valid = false)
    }

    @Test fun refusesLoaderConditionsBeforePublication(@TempDir root: Path) {
        val recipe = "src/main/resources/data/example/recipes/test.json"
        for (text in listOf(
            """{"fabric:load_conditions":[{"condition":"fabric:all_mods_loaded"}]}""",
            """{"conditions":[{"type":"forge:mod_loaded","modid":"optional"}]}""",
            """{"entries":[{"cond\u0069tions":[]}]}""",
            """{"type":"forge:conditional","type":"minecraft:crafting_shaped"}""",
            """{"nested":{"forge:conditions":[]},"nested":{}}""",
            """{"type":"""
        )) {
            val path = project(root)
            Files.createDirectories(path.resolve(recipe).parent)
            Files.writeString(path.resolve(recipe), text)
            refused(path, LAYOUT)
            assertEquals(recipe, pass().analyze(path).refusals.single().file.toString())
        }
        val advancement = "src/main/resources/data/example/advancements/test.json"
        val conditional = project(root)
        Files.createDirectories(conditional.resolve(advancement).parent)
        Files.writeString(conditional.resolve(advancement), """{"conditions":[{"type":"forge:mod_loaded"}]}""")
        refused(conditional, LAYOUT)

        val safe = project(root)
        Files.createDirectories(safe.resolve(advancement).parent)
        Files.writeString(safe.resolve(advancement),
            """{"criteria":{"visit":{"trigger":"minecraft:location","conditions":{}}}}""")
        val loot = safe.resolve("src/main/resources/data/example/loot_tables/test.json")
        Files.createDirectories(loot.parent)
        val text = """{"pools":[{"conditions":[{"condition":"minecraft:survives_explosion"}]}]}"""
        Files.writeString(loot, text)
        Files.createDirectories(safe.resolve(recipe).parent)
        Files.writeString(safe.resolve(recipe), """{"group":"fabric:load_conditions"}""")
        val result = pass().apply(safe)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(text, Files.readString(loot))
    }

    @Test fun rejectsUnsupportedBuildLogicAndAmbiguity(@TempDir root: Path) {
        for ((file, from, to) in listOf(
            Triple("build.gradle", "JavaLanguageVersion.of(17)", "JavaLanguageVersion.of(8)"),
            Triple("build.gradle", "group = mod_group_id", "version = mod_version"),
            Triple("build.gradle", "'official'", "'parchment'"),
            Triple("build.gradle", "id 'java-library'", "id 'org.spongepowered.mixin' version '0.7.+'"),
            Triple("gradle.properties", "1.18.2", "1.18.1"),
            Triple("gradle.properties", "40.3.0", "47.4.0"),
            Triple(WRAPPER, "8.8-bin", "8.7-bin")
        )) {
            val path = project(root)
            path.edit(file, from, to)
            refused(path, GRADLE)
        }
        for ((file, extra) in listOf(
            "build.gradle" to "apply plugin: 'org.spongepowered.mixin'",
            "build.gradle" to "plugins { id 'other.plugin' }",
            "build.gradle" to "minecraft { accessTransformer = file('extra.cfg') }",
            "build.gradle" to "dependencies { implementation 'some:other:1' }",
            "settings.gradle" to "include ':fabric'",
            "gradle.properties" to "mod_id=second",
            WRAPPER to "distributionUrl=https://example.invalid/gradle.zip"
        )) {
            val path = project(root)
            Files.writeString(path.resolve(file), "\n$extra\n", StandardOpenOption.APPEND)
            refused(path, GRADLE)
        }
    }

    @Test fun refusesUnownedResourcesAndMultipleModules(@TempDir root: Path) {
        for (file in listOf(JSON, "common/build.gradle", "build.gradle.kts", "src/main/resources/lamp.mixins.json",
            "src/main/resources/META-INF/accesstransformer.cfg", "src/main/resources/META-INF/coremods.json",
            "src/main/resources/quilt.mod.json", "src/main/resources/META-INF/neoforge.mods.toml")) {
            val path = project(root)
            Files.createDirectories(path.resolve(file).parent)
            Files.writeString(path.resolve(file), "{}")
            refused(path, LAYOUT)
        }
    }

    @Test fun rejectsLossyMetadata(@TempDir root: Path) {
        for ((from, to) in listOf("modId=\"forge\"" to "modId=\"library\"", "mandatory=true" to "mandatory=false",
            "license=\"MIT\"" to "license=\"MIT\" # keep",
            "loaderVersion=\"[40,)\"" to "loaderVersion=\"[47,)\"",
            "ordering=\"NONE\"" to "ordering=\"AFTER\"", "[1.18.2]" to "[1.19.2]",
            "side=\"BOTH\"" to "side=\"CLIENT\"", "displayName" to "mixinConfigs", "[[mods]]" to "[[mods]]\n[[mods]]",
            "signal_lamp" to "another_id", "version=\"1.2.3\"" to "version=\"${'$'}{file.jarVersion}\"")) {
            val path = project(root)
            path.edit(TOML, from, to)
            refused(path, METADATA)
        }
    }

    @Test fun rejectsUnprovenOwnersAndEscapes(@TempDir root: Path) {
        for (owner in listOf("net.minecraftforge.network.simple.SimpleChannel",
            "net.minecraftforge.common.capabilities.Capability", "net.minecraftforge.event.world.WorldEvent")) {
            val path = project(root)
            path.edit(lamp, "package org.example;", "package org.example;\nimport $owner;")
            refused(path, JavaMigration.SCOPE)
        }
        for (replacement in listOf("last = e;", "Runnable r = () -> { last = e.getPlayer(); };",
            "Object _mpPlayer = null;", "Object net = null;")) {
            val path = project(root)
            path.edit(hooks, "last = e.getPlayer();", replacement)
            refused(path, JavaMigration.SCOPE)
        }
    }

    @Test fun refusesEachUnprovenApiWithoutPartialWrites(@TempDir root: Path) {
        val cases = listOf(
            listOf(lamp, "@Mod(Lamp.ID)", "@Mod(\"other_id\")", JavaMigration.API),
            listOf(lamp, "ITEMS.register(bus);", "ITEMS.register(bus); ITEMS.register(bus);", JavaMigration.REGISTRY),
            listOf(lamp, "ForgeRegistries.ITEMS", "ForgeRegistries.BLOCKS", JavaMigration.REGISTRY),
            listOf(lamp, "return LAMP.get();", "Object alias = LAMP; return LAMP.get();", JavaMigration.REGISTRY),
            listOf(lamp, "ITEMS.register(bus);", "if (bus != null) ITEMS.register(bus);", JavaMigration.REGISTRY),
            listOf(lamp, "ITEMS.register(\"lamp\",", "ITEMS.register(ID,", JavaMigration.REGISTRY),
            listOf(lamp, "ITEMS.register(\"shade\",", "ITEMS.register(\"lamp\",", JavaMigration.REGISTRY),
            listOf(hooks, "last = e.getServer();", "last = e.toString();", SubscriberPass.LIFECYCLE),
            listOf(hooks, "e.phase ==", "e.phase !=", SubscriberPass.TICK),
            listOf(hooks, "last = e.getPlayer();", "e.setCanceled(true);", SubscriberPass.INTERACTION),
            listOf(hooks, "last = e.getPlayer();", "return;", SubscriberPass.INTERACTION),
            listOf(hooks, "e.getDispatcher().register", "e.toString(); e.getDispatcher().register", SubscriberPass.COMMAND),
            listOf(keys, "ClientRegistry.registerKeyBinding(KEY);", "e.toString();", SubscriberPass.KEY),
            listOf(display, "delta = e.getPartialTicks();", "e.toString();", SubscriberPass.RENDER),
            listOf(display, "ElementType.ALL", "ElementType.TEXT", SubscriberPass.RENDER),
            listOf(display, "e.getToolTip().add", "e.toString(); e.getToolTip().add", SubscriberPass.TOOLTIP),
            listOf(keys, "Bus.MOD", "Bus.FORGE", JavaMigration.API),
            listOf(display, "@SubscribeEvent", "@SubscribeEvent(receiveCanceled = true)", JavaMigration.API)
        )
        for ((file, from, to, rule) in cases) {
            val path = project(root)
            path.edit(file, from, to)
            refused(path, rule)
        }
    }

    @Test fun missingSdkAndLateTargetFailureAreAtomic(@TempDir root: Path) {
        val path = project(root)
        refused(path, SDK, pass(null))
        val incomplete = FixtureSdks.create(root.resolve("incomplete"), context,
            omit = "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback")
        refused(path, JavaMigration.SCOPE, pass(incomplete))
        val reuse = pass()
        val bad = project(root)
        bad.edit(keys, "Bus.MOD", "Bus.FORGE")
        refused(bad, JavaMigration.API, reuse)
        assertEquals(0, reuse.apply(path).errorCount)
    }

    // PENDING Linux JVM. Exercise the same admission checks through preview and apply.
    @Test fun rejectTraversalAndSymlinkWithoutOpeningAnExternalOutput(@TempDir sandbox: Path) {
        val root = project(sandbox)
        val outside = Files.writeString(sandbox.resolve("external.txt"), "unchanged")
        val before = snapshot(root)
        for (key in listOf("../external.txt", "src/../build.gradle", "src//main", "src\\main", "C:/external.txt",
            outside.toString())) {
            assertFailsWith<IllegalArgumentException> { projectPath(root, key) }
        }
        assertFailsWith<IllegalArgumentException> { checkProjectPath(root, outside) }
        val alias = root.resolve("src/..")
        for (result in listOf(pass().analyze(alias), pass().apply(alias))) {
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        }
        assertEquals(before, snapshot(root))
        val link = root.resolve("src/main/resources/assets/probe/link.txt")
        Files.createDirectories(link.parent)
        Files.createSymbolicLink(link, outside)
        refused(root, LAYOUT)
        assertEquals("unchanged", Files.readString(outside))
    }

    @Test fun vetoUnownedLoaderResourcesAndDatagen(@TempDir sandbox: Path) {
        for (key in listOf("src/main/resources/assets/probe/hidden.refmap.json",
            "src/main/resources/data/probe/access.aw", "src/main/resources/assets/probe/extra.mixins.json",
            "src/main/resources/META-INF/accesstransformer.cfg", "src/generated/resources/data/probe/item.json",
            "common/build.gradle", "settings.gradle.dcl")) {
            val root = project(sandbox)
            val file = root.resolve(key)
            Files.createDirectories(file.parent)
            Files.writeString(file, "{}")
            refused(root, LAYOUT)
        }
    }

    @Test fun rejectJoinedGradleScopesEscapesAndExtraOwners(@TempDir sandbox: Path) {
        for ((file, transform) in listOf<Pair<String, (String) -> String>>(
            "settings.gradle" to { text: String -> text.replace(Regex("""}\s+rootProject"""), "} rootProject") },
            "settings.gradle" to { text: String -> text.replace("rootProject.name", "rootProject.name +") },
            "build.gradle" to { text: String -> text.replace("plugins", "plu\\u0067ins") },
            "build.gradle" to { text: String -> text + "\nsourceSets { datagen { java.srcDir 'src/generated' } }\n" },
            "build.gradle" to { text: String -> text + "\ndependencies { implementation 'unbound:library:1.0' }\n" },
            "build.gradle" to { text: String -> text + "\n/* unterminated { " },
        )) {
            val root = project(sandbox)
            val path = root.resolve(file)
            val original = Files.readString(path)
            val invalid = transform(original)
            assertTrue(invalid != original)
            Files.writeString(path, invalid)
            refused(root, GRADLE)
        }
    }

    @Test fun requireBothBindingsAndUniqueMetadataEntrypoints(@TempDir sandbox: Path) {
        val path = project(sandbox)
        val descriptor = path.resolve(TOML)
        Files.writeString(descriptor, Files.readString(descriptor).substringBeforeLast("[[dependencies."))
        refused(path, METADATA)
        assertFailsWith<IllegalArgumentException> {
            ForgeMetadataPass.render(emptyMap(), listOf("org.example.Main"), listOf("org.example.Main"))
        }
    }

    @Test fun withdrawAllOutputsIfUnattributedJavaAppears(@TempDir sandbox: Path) {
        val path = project(sandbox)
        val late = path.resolve(java + "Late.java")
        val asset = path.resolve("src/main/resources/assets/probe/opaque.png")
        Files.createDirectories(asset.parent)
        Files.write(asset, byteArrayOf(-1, 0, 1))
        fun contents() = Files.walk(path).use { stream ->
            stream.filter { Files.isRegularFile(it) && it != late }.toList().associateWith {
                PhysicalIdentity.key(it) to
                    Base64.getEncoder().encodeToString(Files.readAllBytes(it))
            }
        }
        val before = contents()
        val worker = ForgeToFabricPass(context, sdk, beforePublish = { key ->
            if (key == TOML) Files.writeString(late, "package org.example; class Late {}")
        })
        assertFailsWith<IOException> { worker.apply(path) }
        assertTrue(Files.isRegularFile(late))
        assertEquals(before, contents())
        Files.list(path).use { paths -> assertFalse(paths.anyMatch { it.fileName.toString().startsWith(".modporter-") }) }
    }

    @Test fun presenceOnBothClasspathsDoesNotProveMappingOrDependency(@TempDir sandbox: Path) {
        for (owner in listOf("net.minecraft.unreviewed.SharedName", "unbound.external.Transitive", "javax.unbound.Transitive")) {
            val root = project(sandbox)
            Files.writeString(root.resolve(java + "Extra.java"),
                "package org.example; public class Extra { $owner unproven; }")
            refused(root, JavaMigration.SCOPE)
        }
    }

    @Test fun engineRejectsTraversalAndLinkedAncestorsBeforePreviewOrApply(@TempDir sandbox: Path) {
        val root = project(sandbox)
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

    @Test fun yarnAcceptsUnchangedMojangClassOnlyWithPinnedProof(@TempDir sandbox: Path) {
        val event = "net.minecraft.util.profiling.jfr.event.WorldLoadFinishedEvent"
        val pair = FixtureSdks.create(sandbox, context, extraFabricClass = event)
        val binding = LockedSdk(pair, route.id)
        binding.Snapshot(false).use { snapshot ->
            JarFile(snapshot.classpath(true).first().toFile()).use { jar ->
                assertTrue(jar.getEntry(event.replace('.', '/') + ".class") != null)
            }
        }
        Files.writeString(pair.lockPath.resolveSibling("client.txt"), "wrong build")
        val failure = assertFailsWith<IOException> { binding.Snapshot(false).use { it.classpath(true) } }
        assertEquals("Changed mapping namespace proof", failure.message)
    }

    @Test fun yarnRejectsObfuscatedUnknownAndIntermediaryRenamedClasses(@TempDir sandbox: Path) {
        for (name in listOf("net.minecraft.world.item.Item", "net.minecraft.fake.Unverified",
                            "net.minecraft.example.Renamed")) {
            val pair = FixtureSdks.create(sandbox.resolve(name), context, extraFabricClass = name)
            val binding = LockedSdk(pair, route.id)
            val failure = assertFailsWith<IOException> { binding.Snapshot(false).use { it.classpath(true) } }
            assertEquals("Unverified mapping namespace class: ${name.replace('.', '/')}.class", failure.message)
        }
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
        val pair = FixtureSdks.create(sandbox.resolve("pair"), context)
        val binding = LockedSdk(pair, route.id)
        val snapshot = binding.Snapshot(false)
        snapshot.use { assertTrue(it.classpath(true).isNotEmpty()) }
        Files.writeString(pair.lockPath.resolveSibling("yarn-1.18.2+build.4-v2.jar"), "wrong build")
        assertFailsWith<IOException> { binding.Snapshot(false).use { it.classpath(true) } }
    }

    @Test fun linkedRootAndIntermediateDirectoryAreRejected(@TempDir sandbox: Path) {
        val root = project(sandbox)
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
        for (relative in listOf(".modporter-forge1182-fabric1182", "src/main/java")) {
            val root = project(sandbox)
            val victim = root.resolve(relative)
            val evidence = sandbox.resolve(victim.fileName)
            val worker = ForgeToFabricPass(context, sdk, beforePublish = {
                if (Files.notExists(evidence)) {
                    Files.move(victim, evidence)
                    Files.createDirectory(victim)
                    Files.writeString(victim.resolve("0.tmp"), "foreign")
                }
            })
            assertFailsWith<IOException> { worker.apply(root) }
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
        val root = project(sandbox)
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

    @Test fun inheritedMemberThroughMappedReceiverIsNotUnmapped(@TempDir sandbox: Path) {
        val root = project(sandbox)
        Files.writeString(root.resolve(java + "Extra.java"),
            "package org.example; class Extra { String read(net.minecraft.world.item.Item x) { return x.toString(); } }")
        refused(root, JavaMigration.SCOPE)
    }

    @Test fun swappedSignaturesCannotCancelWithinAUnit() {
        val first = JavaMigration.MemberSite(com.sun.source.tree.Tree.Kind.MEMBER_SELECT, "a:int")
        val second = JavaMigration.MemberSite(com.sun.source.tree.Tree.Kind.MEMBER_SELECT, "b:long")
        JavaMigration.verifySites("Extra.java", listOf(first, second), listOf(first, second))
        assertFailsWith<JavaMigration.Refusal> {
            JavaMigration.verifySites("Extra.java", listOf(first, second), listOf(second, first))
        }
    }

    @Test fun rejectUnreviewedMemberEvenWhenBothMappedOwnersExposeIt(@TempDir sandbox: Path) {
        val root = project(sandbox)
        Files.writeString(root.resolve(java + "Extra.java"),
            "package org.example; class Extra { int x = net.minecraft.world.item.Item.unreviewed(); }")
        refused(root, JavaMigration.SCOPE)
    }

    @Test fun competingBuildInputsVetoCommit(@TempDir sandbox: Path) {
        for (key in listOf("settings.gradle.kts", "build-logic")) {
            val root = project(sandbox)
            val late = root.resolve(key)
            val original = FileImage.read(root.resolve(TOML))
            val worker = ForgeToFabricPass(context, sdk, beforePublish = {
                if (Files.notExists(late)) {
                    if (key == "build-logic") Files.createDirectory(late) else Files.writeString(late, "foreign")
                }
            })
            assertFailsWith<IOException> { worker.apply(root) }
            assertTrue(Files.exists(late))
            assertEquals(original, FileImage.read(root.resolve(TOML)))
            assertTrue(Files.notExists(root.resolve(JSON)))
        }
    }

    @Test fun committedCleanupPreservesReplacedJournalEntry(@TempDir sandbox: Path) {
        val root = project(sandbox)
        val foreign = Files.writeString(sandbox.resolve("foreign"), "editor")
        val worker = ForgeToFabricPass(context, sdk, beforeCleanup = { directory ->
            Files.move(foreign, directory.resolve("new-0"), REPLACE_EXISTING)
        })
        val result = worker.apply(root)
        assertTrue(result.changes.isNotEmpty() && result.notes.single().text.contains("committed"))
        assertTrue(Files.isRegularFile(root.resolve(JSON)) && Files.notExists(root.resolve(TOML)))
        assertEquals("editor", Files.readString(root.resolve(".modporter-forge1182-fabric1182/new-0")))
    }
}
