package com.modporter.rules.forge1192tofabric1192

import com.modporter.core.pipeline.Pass
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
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
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ForgeToFabric1192Test {
    private val route = requireNotNull(MigrationRoutes.get("forge-1.19.2-to-fabric-1.19.2"))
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
            requireNotNull(javaClass.getResourceAsStream("/forge1192/$key")).use { Files.copy(it, target) }
        }
        return path
    }

    private fun snapshot(root: Path) = Files.walk(root).use { stream ->
        stream.toList().associate { path ->
            val attributes = Files.readAttributes(path, BasicFileAttributes::class.java)
            val bytes = if (attributes.isDirectory) null else Base64.getEncoder().encodeToString(Files.readAllBytes(path))
            root.relativize(path) to Triple(attributes.fileKey(), attributes.lastModifiedTime(), bytes)
        }
    }

    private fun Path.edit(file: String, from: String, to: String) {
        val path = resolve(file)
        val source = Files.readString(path)
        check(from in source) { "Missing fixture text $from" }
        Files.writeString(path, source.replace(from, to))
    }

    // Include timestamps and file identities so a write-and-restore cannot masquerade as no publication.
    private fun refused(root: Path, rule: String, testPass: Pass = pass()) {
        val original = snapshot(root)
        for (write in listOf(false, true)) {
            val result = if (write) testPass.apply(root) else testPass.analyze(root)
            assertEquals(rule, result.refusals.singleOrNull()?.ruleId, result.toString())
            assertEquals(1, result.errorCount)
            assertTrue(result.refusals.single().reason.isNotBlank())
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
        assertEquals(JavaMigration.RULES - JavaMigration.SCOPE + setOf(GRADLE, METADATA), res.acceptedMatches.toSet())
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
        contains("gradle.properties", "yarn_mappings=1.19.2+build.28", "loader_version=0.16.10", "fabric_version=0.77.0+1.19.2")
        assertFalse("forge_version" in Files.readString(path.resolve("gradle.properties")))
        val json = Json.parseToJsonElement(Files.readString(path.resolve(JSON))).jsonObject
        assertEquals("signal_lamp", json.getValue("id").jsonPrimitive.content)
        assertEquals("1.2.3", json.getValue("version").jsonPrimitive.content)
        assertEquals("MIT", json.getValue("license").jsonPrimitive.content)
        assertEquals("1.19.2", json.getValue("depends").jsonObject.getValue("minecraft").jsonPrimitive.content)
        val entrypoints = json.getValue("entrypoints").jsonObject
        fun entries(key: String) = entrypoints.getValue(key).jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("org.example.Lamp", "org.example.Hooks"), entries("main"))
        assertEquals(listOf("org.example.Display", "org.example.Keys"), entries("client"))
        contains(lamp, "implements net.fabricmc.api.ModInitializer", "onInitialize()", "Registry.register(",
            "net.minecraft.util.registry.Registry.ITEM", "new net.minecraft.util.Identifier(\"signal_lamp\", \"lamp\")", "return LAMP.get()")
        contains(hooks, "ServerLifecycleEvents.SERVER_STARTED", "ServerTickEvents.END_SERVER_TICK",
            "UseBlockCallback.EVENT", "UseItemCallback.EVENT", "return net.minecraft.util.ActionResult.PASS",
            "TypedActionResult.pass", "CommandRegistrationCallback.EVENT", "CommandManager.literal", "\"e.getEntity()\"")
        val hooksCode = Files.readString(path.resolve(hooks))
        assertEquals(1, Regex("getStackInHand").findAll(hooksCode).count())
        assertTrue("last = _mpStack;" in hooksCode && "TypedActionResult.pass(_mpStack)" in hooksCode)
        contains(keys, "ClientModInitializer", "onInitializeClient()", "KeyBindingHelper.registerKeyBinding(KEY)")
        contains(display, "net.minecraft.client.util.math.MatrixStack matrices = _mpMatrices",
            "HudRenderCallback.EVENT", "delta = _mpDelta", "ItemTooltipCallback.EVENT",
            "_mpLines.add(net.minecraft.text.Text.literal", "ClientTickEvents.START_CLIENT_TICK")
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
        assertTrue("net.minecraft.util.registry.Registry.BLOCK" in output &&
            "AbstractBlock.Settings.of(net.minecraft.block.Material.STONE)" in output &&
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
        for (code in listOf("Keys.class", "missing.getEntity()", "new Object() {}")) {
            val path = project(root)
            path.edit(hooks, "last = e.getEntity();", "last = $code;")
            refused(path, JavaMigration.SCOPE)
        }
        val wrongBus = project(root)
        wrongBus.edit(lamp, "ITEMS.register(bus);", "IEventBus other = bus; ITEMS.register(other);")
        refused(wrongBus, JavaMigration.REGISTRY)
    }

    @Test fun rejectsUnsupportedBuildLogicAndAmbiguity(@TempDir root: Path) {
        for ((file, extra) in listOf(
            "build.gradle" to "apply plugin: 'org.spongepowered.mixin'",
            "build.gradle" to "mixin { add sourceSets.main, 'test.refmap.json' }",
            "build.gradle" to "jar { manifest { attributes('MixinConfigs': 'hooks.json') } }",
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
            "side=\"BOTH\"" to "side=\"CLIENT\"", "displayName" to "mixinConfigs", "[[mods]]" to "[[mods]]\n[[mods]]",
            "signal_lamp" to "another_id", "version=\"1.2.3\"" to "version=\"${'$'}{file.jarVersion}\"")) {
            val path = project(root)
            path.edit(TOML, from, to)
            refused(path, METADATA)
        }
    }

    @Test fun rejectsUnprovenOwnersAndEscapes(@TempDir root: Path) {
        for (owner in listOf("net.minecraftforge.network.simple.SimpleChannel",
            "net.minecraftforge.common.capabilities.Capability", "net.minecraftforge.event.level.LevelEvent")) {
            val path = project(root)
            path.edit(lamp, "package org.example;", "package org.example;\nimport $owner;")
            refused(path, JavaMigration.SCOPE)
        }
        for (replacement in listOf("last = e;", "Runnable r = () -> { last = e.getEntity(); };",
            "Object _mpPlayer = null;", "Object net = null;")) {
            val path = project(root)
            path.edit(hooks, "last = e.getEntity();", replacement)
            refused(path, JavaMigration.SCOPE)
        }
    }

    @Test fun refusesEachUnprovenApiWithoutPartialWrites(@TempDir root: Path) {
        val cases = listOf(
            listOf(lamp, "@Mod(Lamp.ID)", "@Mod(\"other_id\")", JavaMigration.API),
            listOf(lamp, "ITEMS.register(bus);", "ITEMS.register(bus); ITEMS.register(bus);", JavaMigration.REGISTRY),
            listOf(lamp, "ForgeRegistries.ITEMS", "ForgeRegistries.BLOCKS", JavaMigration.REGISTRY),
            listOf(hooks, "last = e.getServer();", "last = e.toString();", SubscriberPass.LIFECYCLE),
            listOf(hooks, "e.phase ==", "e.phase !=", SubscriberPass.TICK),
            listOf(hooks, "last = e.getEntity();", "e.setCanceled(true);", SubscriberPass.INTERACTION),
            listOf(hooks, "e.getDispatcher().register", "e.toString(); e.getDispatcher().register", SubscriberPass.COMMAND),
            listOf(keys, "e.register(KEY);", "e.toString();", SubscriberPass.KEY),
            listOf(display, "delta = e.getPartialTick();", "e.toString();", SubscriberPass.RENDER),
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
        val lateFailure = pass(incomplete)
        val reason = lateFailure.analyze(path).refusals.single().reason
        assertTrue("Fabric target" in reason && "ItemTooltipCallback" in reason, reason)
        refused(path, JavaMigration.SCOPE, lateFailure)
        val reuse = pass()
        val bad = project(root)
        bad.edit(keys, "Bus.MOD", "Bus.FORGE")
        refused(bad, JavaMigration.API, reuse)
        assertEquals(0, reuse.apply(path).errorCount)
    }

    @Test fun directRegistrationsKeepArgumentOrderAndEvaluationCount(@TempDir root: Path) {
        val path = project(root)
        path.edit(keys, "    @SubscribeEvent", """
            private static int calls;
            private static KeyMapping nextKey(int a, int b) { return KEY; }
            private static int first() { return calls++; }
            private static int second() { return ++calls; }

            @SubscribeEvent
        """.trimIndent())
        path.edit(keys, "e.register(KEY);", "e.register(nextKey(first(), second())); e.register(KEY);")
        path.edit(hooks, "last = e.getEntity();",
            "last = java.util.List.of(e.getHand(), ticks++, e.getLevel(), e.getHitVec());")
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val client = Files.readString(path.resolve(keys)).substringAfter("void onInitializeClient()")
        assertTrue("registerKeyBinding(nextKey(first(), second()));" in client)
        assertEquals(1, Regex("""first\(\)""").findAll(client).count())
        assertEquals(1, Regex("""second\(\)""").findAll(client).count())
        assertTrue(client.indexOf("second()") < client.indexOf("registerKeyBinding(KEY)"))
        val common = Files.readString(path.resolve(hooks))
        assertTrue("java.util.List.of(_mpHand, ticks++, _mpWorld, _mpHit)" in common)
    }

    @Test fun identifiersAreBoundPerMethodAndFile(@TempDir root: Path) {
        val path = project(root)
        val helper = path.resolve(java + "DeferredRegister.java")
        val source = """
            package org.example;
            // @SubscribeEvent and e.getEntity() here are prose.
            public final class DeferredRegister {
                static DeferredRegister e;
                Object getEntity() { return "e.getEntity()"; }
                Object read() { return e.getEntity(); }
            }
        """.trimIndent()
        Files.writeString(helper, source)
        path.edit(hooks, "    private static int ticks;", """
            // Keep e.getEntity() in this comment.
            private static Object unrelated(DeferredRegister e) { Object _mpPlayer = e; return e.getEntity(); }
            private static int ticks;
        """.trimIndent())
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(source, Files.readString(helper))
        val output = Files.readString(path.resolve(hooks))
        assertTrue("return e.getEntity();" in output && "last = _mpPlayer;" in output)
        assertTrue("// Keep e.getEntity() in this comment." in output && "\"e.getEntity()\"" in output)
    }

    @Test fun escapesUnownedCallsAndEffectfulQualifiersRefuse(@TempDir root: Path) {
        val cases = listOf(
            listOf(lamp, "return LAMP.get();", "Object alias = LAMP; return LAMP.get();", JavaMigration.REGISTRY),
            listOf(lamp, "ForgeRegistries.ITEMS, ID", "ForgeRegistries.ITEMS, new Lamp().ID", JavaMigration.REGISTRY),
            listOf(lamp, "ITEMS.register(bus);", "if (bus != null) ITEMS.register(bus);", JavaMigration.REGISTRY),
            listOf(lamp, "ITEMS.register(\"lamp\"", "ITEMS.register(ID", JavaMigration.REGISTRY),
            listOf(hooks, "TickEvent.Phase.END", "e.phase.END", JavaMigration.SCOPE),
            listOf(hooks, "last = e.getEntity();", "last = ((Object)e);", JavaMigration.SCOPE),
            listOf(hooks, "last = e.getEntity();", "return;", SubscriberPass.INTERACTION),
            listOf(hooks, "last = e.getItemStack();", "ticks++; last = e.getItemStack();", SubscriberPass.INTERACTION),
            listOf(hooks, "last = e.getServer();", "started(e);", JavaMigration.SCOPE),
            listOf(keys, "e.register(KEY);", "if (KEY != null) e.register(KEY);", SubscriberPass.KEY),
            listOf(keys, "e.register(KEY);", "Runnable r = () -> e.register(KEY);", JavaMigration.SCOPE),
            listOf(display, "private static float delta;", "private float captured; private static float delta;", JavaMigration.API)
        )
        for ((file, from, to, rule) in cases) {
            val path = project(root)
            path.edit(file, from, to)
            refused(path, rule)
        }
        val path = project(root)
        Files.writeString(path.resolve(java + "Alias.java"),
            "package org.example; public class Alias { Object leak() { return Lamp.LAMP; } }")
        refused(path, JavaMigration.REGISTRY)
    }

    @Test fun refusesCommentLossAndNeverRetiresOtherFiles(@TempDir root: Path) {
        for ((file, from, to, rule) in listOf(
            listOf(hooks, "last = e.getEntity();", "last = e./* retain */getEntity();", JavaMigration.SCOPE),
            listOf(lamp, "ITEMS.register(bus);", "/* binding */ ITEMS.register(bus);", JavaMigration.SCOPE),
            listOf(TOML, "license=\"MIT\"", "license=\"MIT\" # attribution", METADATA),
            listOf("gradle.properties", "mod_version=", "# release notes\nmod_version=", GRADLE),
            listOf("build.gradle", "plugins {", "// project plugins\nplugins {", GRADLE)
        )) {
            val path = project(root)
            path.edit(file, from, to)
            refused(path, rule)
        }
        val path = project(root)
        Files.writeString(path.resolve("mods.toml.backup"), "archive")
        Files.writeString(path.resolve(java + "MinecraftForge.java"),
            "package org.example; public final class MinecraftForge { /* documentation */ }")
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals("archive", Files.readString(path.resolve("mods.toml.backup")))
        assertTrue("/* documentation */" in Files.readString(path.resolve(java + "MinecraftForge.java")))
    }

    @Test fun onlyBoundSetupMethodsAndDistinctPhasesAreAdmitted(@TempDir root: Path) {
        val path = project(root)
        val setup = java + "Setup.java"
        Files.writeString(path.resolve(setup), """
            package org.example;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            @Mod.EventBusSubscriber(modid = Lamp.ID, bus = Mod.EventBusSubscriber.Bus.MOD)
            public class Setup {
                private static int calls;
                private static void init() { calls++; }
                @SubscribeEvent public static void common(FMLCommonSetupEvent e) { init(); }
            }
        """.trimIndent())
        path.edit(keys, "    @SubscribeEvent", """
            private static void setup() {}
            @SubscribeEvent public static void start(net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent e) { setup(); }
            @SubscribeEvent
        """.trimIndent())
        path.edit(hooks, "    private static int ticks;", """
            private static int ticks;
            @SubscribeEvent public static void early(TickEvent.ServerTickEvent e) {
                if (e.phase == TickEvent.Phase.START) { last = e.getServer(); }
            }
        """.trimIndent())
        path.edit(setup, "{ init(); }", "{ e.toString(); }")
        refused(path, SubscriberPass.LIFECYCLE)
        path.edit(setup, "{ e.toString(); }", "{ init(); }")
        val distinctPhases = Files.readString(path.resolve(hooks))
        path.edit(hooks, "Phase.START", "Phase.END")
        refused(path, SubscriberPass.TICK)
        Files.writeString(path.resolve(hooks), distinctPhases)
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue("init();" in Files.readString(path.resolve(setup)).substringAfter("void onInitialize()"))
        assertTrue("setup();" in Files.readString(path.resolve(keys)).substringAfter("void onInitializeClient()"))
        assertTrue("ServerTickEvents.START_SERVER_TICK" in Files.readString(path.resolve(hooks)))
    }

    @Test fun buildAndMetadataAreBoundToTheExactSource(@TempDir root: Path) {
        for ((file, from, to, rule) in listOf(
            listOf("build.gradle", "of(17)", "of(21)", GRADLE),
            listOf("build.gradle", "'official'", "'parchment'", GRADLE),
            listOf("build.gradle", "id 'java-library'", "id 'org.spongepowered.mixin'", GRADLE),
            listOf("build.gradle", "group = mod_group_id", "version = mod_version", GRADLE),
            listOf("gradle.properties", "43.5.0", "47.4.0", GRADLE),
            listOf("gradle.properties", "1.19.2", "1.20.1", GRADLE),
            listOf(WRAPPER, "gradle-8.8", "gradle-8.9", GRADLE),
            listOf(TOML, "[43,)", "[47,)", METADATA),
            listOf(TOML, "modId=\"minecraft\"", "modId=\"forge\"", METADATA),
            listOf(TOML, "ordering=\"NONE\"", "ordering=\"AFTER\"", METADATA)
        )) {
            val path = project(root)
            path.edit(file, from, to)
            refused(path, rule)
        }
    }

    @Test fun applyReplansAfterPositivePreview(@TempDir root: Path) {
        val path = project(root)
        val worker = pass()
        val before = snapshot(path)
        val preview = worker.analyze(path)
        assertEquals(0, preview.errorCount, preview.refusals.toString())
        assertEquals(before, snapshot(path))
        path.edit(keys, "e.register(KEY);", "e.register(KEY); e.toString();")
        refused(path, SubscriberPass.KEY, worker)
    }

    @Test fun plainConstructorAndNoClientHaveNoSyntheticDependencies(@TempDir root: Path) {
        val path = project(root)
        Files.writeString(path.resolve(lamp), """
            package org.example;
            import net.minecraftforge.fml.common.Mod;
            @Mod(Lamp.ID)
            public final class Lamp {
                public static final String ID = "signal_lamp";
                private final int value;
                public Lamp() { value = 42; }
            }
        """.trimIndent())
        for (name in listOf("Hooks", "Keys", "Display")) {
            Files.writeString(path.resolve(java + name + ".java"), "package org.example; public class $name {}")
        }
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val output = Files.readString(path.resolve(lamp))
        assertTrue("public Lamp() { value = 42; }" in output && "void onInitialize()" in output)
        assertFalse("Registry.register" in output)
        val entries = Json.parseToJsonElement(Files.readString(path.resolve(JSON))).jsonObject
            .getValue("entrypoints").jsonObject
        assertEquals(setOf("main"), entries.keys)
        assertEquals("org.example.Lamp", entries.getValue("main").jsonArray.single().jsonPrimitive.content)
    }

    @Test fun duplicateModAndUnboundSubscriptionFailBeforePublication(@TempDir root: Path) {
        val path = project(root)
        val other = path.resolve(java + "Second.java")
        Files.writeString(other, """
            package org.example;
            @net.minecraftforge.fml.common.Mod(Lamp.ID)
            public class Second {}
        """.trimIndent())
        refused(path, JavaMigration.API)
        Files.writeString(other, """
            package org.example;
            public class Second {
                @net.minecraftforge.eventbus.api.SubscribeEvent
                public static void extra(net.minecraftforge.event.server.ServerStartedEvent e) {}
            }
        """.trimIndent())
        refused(path, JavaMigration.SCOPE)
    }
}
