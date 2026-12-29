package com.modporter.rules.forge1192tofabric1192

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PipelineResult
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.registry.PhysicalIdentity
import java.security.MessageDigest
import java.util.HexFormat
import com.modporter.routes.MigrationEngine
import com.modporter.report.ReportGenerator
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import com.modporter.rules.RulePacks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.util.jar.JarFile
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
            if (Files.isSymbolicLink(path)) {
                val link = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                return@associate root.relativize(path) to Triple(Files.readSymbolicLink(path), link.lastModifiedTime(), null)
            }
            val attributes = Files.readAttributes(path, BasicFileAttributes::class.java)
            val bytes = if (attributes.isDirectory) null else Base64.getEncoder().encodeToString(Files.readAllBytes(path))
            root.relativize(path) to Triple(PhysicalIdentity.key(path), attributes.lastModifiedTime(), bytes)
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
        assertEquals(JavaMigration.RULES + setOf(GRADLE, METADATA), res.acceptedMatches.toSet())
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

    @Test fun constructorCannotBeCapturedByInitializer(@TempDir root: Path) {
        val path = project(root)
        Files.writeString(path.resolve(lamp), """
            package org.example;
            @net.minecraftforge.fml.common.Mod(Lamp.ID)
            public class Lamp {
                public static final String ID = "signal_lamp";
                static int calls;
                static void onInitialize(Object... args) { calls++; }
                public Lamp() { onInitialize(); }
            }
        """.trimIndent())
        refused(path, JavaMigration.API)
        path.edit(lamp, "Object... args", "Object arg")
        path.edit(lamp, "onInitialize();", "onInitialize(this);")
        val helper = java + "Child.java"
        Files.writeString(path.resolve(helper), """
            package org.example;
            public class Child extends Lamp {
                static void onInitialize(Object... args) {}
                void test() { onInitialize(); }
            }
        """.trimIndent())
        refused(path, JavaMigration.API)
        path.edit(helper, "Child extends Lamp", "Child")
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue("onInitialize(this);" in Files.readString(path.resolve(lamp)))
    }

    @Test fun setupCannotRecurseThroughVarargs(@TempDir root: Path) {
        for (client in listOf(false, true)) {
            val path = project(root)
            val name = if (client) "onInitializeClient" else "onInitialize"
            val event = if (client) "FMLClientSetupEvent" else "FMLCommonSetupEvent"
            val side = if (client) ", value = net.minecraftforge.api.distmarker.Dist.CLIENT" else ""
            Files.writeString(path.resolve(java + "Setup.java"), """
                package org.example;
                import net.minecraftforge.fml.common.Mod;
                import net.minecraftforge.fml.event.lifecycle.$event;
                import net.minecraftforge.eventbus.api.SubscribeEvent;
                @Mod.EventBusSubscriber(modid = Lamp.ID, bus = Mod.EventBusSubscriber.Bus.MOD$side)
                public class Setup {
                    private static int calls;
                    private static void $name(Object... args) { calls++; }
                    @SubscribeEvent public static void setup($event e) { $name(); }
                }
            """.trimIndent())
            refused(path, JavaMigration.API)
        }
    }

    @Test fun scopedGroovyRejectsHiddenOrConditionalStatements(@TempDir root: Path) {
        for ((file, from, to) in listOf(
            Triple("settings.gradle", "pluginManagement {", "if (false)\npluginManagement {"),
            Triple("settings.gradle", "repositories {", "repositories { ignored ->"),
            Triple("build.gradle", "minecraft {", "if (false)\nminecraft {"),
            Triple("build.gradle", "dependencies {", "dependencies { extra()\n"),
            Triple("build.gradle", "id 'java-library'", "id\n'java-library'"),
            Triple("build.gradle", "mappings channel", "mappings /* hidden */ channel"),
            Triple("build.gradle", "of(17)", "of(17))"),
            Triple("build.gradle", "mappings channel", "other { mappings channel")
        )) {
            val path = project(root)
            path.edit(file, from, to)
            refused(path, GRADLE)
        }
        val path = project(root)
        path.edit("build.gradle", "id 'java-library'", "id 'java'")
        path.edit("build.gradle", "version = mod_version", "version = project.mod_version")
        path.edit("settings.gradle", "gradlePluginPortal()", "mavenCentral()\ngradlePluginPortal()")
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertFalse("java-library" in Files.readString(path.resolve("build.gradle")))
    }

    @Test fun reportsAreIndependentOfProjectAndSdkRoots(@TempDir root: Path) {
        fun reports(result: PassResult, dryRun: Boolean): Pair<String, String> {
            val pipeline = PipelineResult(listOf(result), dryRun, migrationContext = context)
            val markdown = root.resolve("report.md")
            val json = root.resolve("rules.json")
            ReportGenerator().apply {
                generate(pipeline, markdown)
                generateRuleReport(pipeline, json)
            }
            val texts = Files.readString(markdown) to Files.readString(json)
            for (text in texts.toList()) {
                for (host in listOf(root, sdk.source.parent, sdk.target.parent)) {
                    for (prefix in setOf(host.toString(), host.joinToString("/"), host.toString().replace("\\", "\\\\"))) {
                        assertFalse(prefix in text, text)
                    }
                }
            }
            return texts
        }
        fun exercise(path: Path): List<Pair<String, String>> {
            val worker = pass()
            val preview = worker.analyze(path)
            assertEquals(0, preview.errorCount, preview.refusals.toString())
            val proposed = reports(preview, true)
            val applied = reports(worker.apply(path), false)
            assertTrue("**$hooks:22**" in applied.first)
            val bad = project(path.parent)
            bad.edit(hooks, "e.phase ==", "e.phase !=")
            val rejected = reports(worker.apply(bad), false)
            assertTrue("$hooks:" in rejected.first && "\"file\": \"$hooks\"" in rejected.second)
            val unreadable = worker.analyze(path.parent.resolve("absent"))
            assertEquals("Could not read project input", unreadable.refusals.single().reason)
            val broken = FixtureSdks.create(path.parent.resolve("broken-sdk"), context)
            Files.writeString(broken.source, "invalid archive")
            val failed = pass(broken).analyze(project(path.parent))
            assertEquals(JavaMigration.SCOPE, failed.refusals.single().ruleId)
            return listOf(proposed, applied, rejected, reports(unreadable, true), reports(failed, true))
        }
        assertEquals(exercise(project(Files.createDirectory(root.resolve("left")))),
            exercise(project(Files.createDirectory(root.resolve("right")))))
    }

    @Test fun perRuleEditsPreserveRepeatedHandlersAndRegistryMatches(@TempDir root: Path) {
        val path = project(root)
        path.edit(hooks, "    private static int ticks;", """
            private static int ticks;
            @SubscribeEvent public static void early(TickEvent.ServerTickEvent e) {
                if (e.phase == TickEvent.Phase.START) { ticks++; }
            }
        """.trimIndent())
        path.edit(lamp, "    public Lamp() {", """
            public static final RegistryObject<Item> SECOND = ITEMS.register("second", () -> new Item(new Item.Properties()));
            public Lamp() {
        """.trimIndent())
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val ticks = result.changes.filter { it.ruleId == SubscriberPass.TICK }
        assertEquals(3, result.acceptedMatches.count { it == SubscriberPass.TICK })
        assertEquals(listOf(display, hooks, hooks), ticks.map { it.file.toString() })
        assertTrue(ticks.all { it.line > 1 && "@SubscribeEvent" in it.before && "TickEvents." in it.after })
        assertTrue("START_SERVER_TICK" in ticks[1].after && "END_SERVER_TICK" in ticks[2].after)
        val registry = result.changes.filter { it.ruleId == JavaMigration.REGISTRY }
        assertEquals(2, result.acceptedMatches.count { it == JavaMigration.REGISTRY })
        assertEquals(4, registry.size)
        assertTrue(registry.all { it.file.toString() == lamp && it.line > 1 })
        assertTrue("Registry.register(" in registry.last().after)
        assertTrue(result.changes.filter { it.file.toString().endsWith(".java") }
            .groupBy { it.file }.values.all { edits -> edits.zipWithNext().all { (a, b) -> a.line <= b.line } })
    }

    @Test fun conditionalOrAmbiguousResourcesRefuseBeforePublication(@TempDir root: Path) {
        val recipe = "src/main/resources/data/example/recipes/conditional.json"
        for (text in listOf(
            """{"conditions":[{"type":"forge:mod_loaded","modid":"library"}]}""",
            """{"fabric:load_conditions":[{"condition":"fabric:all_mods_loaded"}]}""",
            """{"recipes":[{"\u0063onditions":[]}]}""",
            """{"type":"forge:conditional","recipes":[]}""",
            """{"child":{"fabric:load_conditions":[]},"child":{}}""",
            """{"ingredient":{},"ingredient":{}}""",
            """{"conditions":""",
            """{"type":true} {}"""
        )) {
            val path = project(root)
            val file = path.resolve(recipe)
            Files.createDirectories(file.parent)
            Files.writeString(file, text)
            refused(path, LAYOUT)
            assertEquals(recipe, pass().analyze(path).refusals.single().file.toString())
        }
        for ((name, content) in mapOf(
            "data/example/loot_tables/drop.json" to
                """{"pools":[{"conditions":[{"type":"forge:mod_loaded"}]}]}""",
            "data/example/advancements/start.json" to """{"other":{"conditions":[]}}""",
            "assets/example/models/test.json" to """{"fabric:load_conditions":[]}"""
        )) {
            val path = project(root)
            val resource = path.resolve("src/main/resources").resolve(name)
            Files.createDirectories(resource.parent)
            Files.writeString(resource, content)
            refused(path, LAYOUT)
        }
        val path = project(root)
        val resources = mapOf(
            "data/example/recipes/conditional.json" to """{"type":"minecraft:crafting_shapeless","group":"fabric:load_conditions"}""",
            "data/example/loot_tables/drop.json" to
                """{"pools":[{"conditions":[{"condition":"minecraft:survives_explosion"}]}]}""",
            "data/example/advancements/start.json" to """{"criteria":{"start":{"conditions":{}}}}""",
            "assets/example/lang/en_us.json" to """{"conditions":"conditions"}"""
        )
        val files = resources.mapKeys { (key, _) -> path.resolve("src/main/resources").resolve(key) }
        files.forEach { (file, text) ->
            Files.createDirectories(file.parent)
            Files.writeString(file, text)
        }
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        files.forEach { (file, text) -> assertEquals(text, Files.readString(file)) }
    }

    private fun assertPublicationVeto(result: PassResult, key: String) {
        val refusal = result.refusals.single()
        assertEquals(LAYOUT, refusal.ruleId)
        assertEquals(key, refusal.file.toString())
        assertEquals(1, result.errorCount)
        assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty() && result.fallbacks.isEmpty())
        assertTrue(result.ruleOutcomes().all { it.changes == 0 && it.hiddenChanges == 0 })
    }

    // Directory mtimes can change on recovery. All other names, identities and bytes must survive.
    private fun unaffected(path: Path, edited: String) = snapshot(path)
        .filterKeys { it != Path.of(edited) }.mapValues { (_, details) -> details.first to details.third }

    private fun lateRecipe(root: Path, existing: Boolean) {
        val path = project(root)
        val key = "src/main/resources/data/example/recipes/late.json"
        val recipe = path.resolve(key)
        Files.createDirectories(recipe.parent)
        if (existing) Files.writeString(recipe, """{"type":"minecraft:crafting_shapeless"}""")
        val conditional = """{"fabric:load_conditions":[{"condition":"fabric:all_mods_loaded","values":["optional"]}]}"""
        val before = unaffected(path, key)
        val descriptor = snapshot(path).getValue(Path.of(TOML))
        var editorIdentity: Any? = null
        val worker = ForgeToFabricPass(context, sdk) { file ->
            if (file.fileName.toString() == "mods.toml") {
                assertTrue(editorIdentity == null)
                assertFalse(Files.exists(path.resolve(TOML)))
                assertTrue(Files.exists(path.resolve(JSON)))
                if (existing) Files.writeString(recipe, conditional, StandardOpenOption.TRUNCATE_EXISTING)
                else Files.writeString(recipe, conditional, StandardOpenOption.CREATE_NEW)
                editorIdentity = PhysicalIdentity.key(recipe)
            }
        }
        assertPublicationVeto(worker.apply(path), key)
        assertEquals(requireNotNull(editorIdentity), PhysicalIdentity.key(recipe))
        assertEquals(conditional, Files.readString(recipe))
        assertEquals(descriptor, snapshot(path).getValue(Path.of(TOML)))
        assertFalse(Files.exists(path.resolve(JSON)))
        assertEquals(before, unaffected(path, key))
    }

    @Test fun recipeAddedInsideRetirementVetoesPublication(@TempDir root: Path) = lateRecipe(root, existing = false)

    @Test fun recipeEditedInPlaceInsideRetirementVetoesPublication(@TempDir root: Path) = lateRecipe(root, existing = true)

    @Test fun sameByteEditorSwapsCannotPassAsReviewedFiles(@TempDir root: Path) {
        val asset = "src/main/resources/assets/example/textures/opaque.png"
        for (key in listOf(TOML, lamp, asset)) {
            val path = project(root)
            val file = path.resolve(key)
            if (key == asset) {
                Files.createDirectories(file.parent)
                Files.write(file, byteArrayOf(-1, 0, 7))
            }
            val before = unaffected(path, key)
            val replacement = Files.copy(file, root.resolve("editor-save"))
            val editor = PhysicalIdentity.key(replacement)
            assertTrue(editor != PhysicalIdentity.key(file))
            val original = Files.readAllBytes(file)
            fun swap() {
                Files.move(replacement, file, ATOMIC_MOVE, REPLACE_EXISTING)
            }
            val worker = ForgeToFabricPass(context, sdk, beforeMove = { live ->
                if (live == file) swap()
            }) { privateFile ->
                if (key == asset && privateFile.fileName.toString() == "mods.toml") swap()
            }
            assertPublicationVeto(worker.apply(path), key)
            assertEquals(editor, PhysicalIdentity.key(file))
            assertTrue(original.contentEquals(Files.readAllBytes(file)))
            assertEquals(before, unaffected(path, key))
        }
    }

    @Test fun inPlaceWriteToClaimedTomlIsRecovered(@TempDir root: Path) {
        val path = project(root)
        val before = unaffected(path, TOML)
        val original = snapshot(path).getValue(Path.of(TOML))
        val worker = ForgeToFabricPass(context, sdk) { file ->
            if (file.fileName.toString() == "mods.toml") Files.writeString(file, "editor save")
        }
        assertPublicationVeto(worker.apply(path), TOML)
        assertEquals("editor save", Files.readString(path.resolve(TOML)))
        assertEquals(original.first, snapshot(path).getValue(Path.of(TOML)).first)
        assertEquals(before, unaffected(path, TOML))
    }

    @Test fun occupiedNameBlocksInstallAndRecoveryWithoutClobberingEitherFile(@TempDir root: Path) {
        occupiedName(root, "settings.gradle")
    }

    @Test fun recreatedLiveTomlSurvivesRetirementAndRecovery(@TempDir root: Path) {
        occupiedName(root, TOML)
    }

    private fun occupiedName(root: Path, name: String) {
        val path = project(root)
        val original = snapshot(path)
        val key = Path.of(name)
        val target = path.resolve(key)
        fun save() {
            Files.writeString(target, "editor save", StandardOpenOption.CREATE_NEW)
        }
        val worker = ForgeToFabricPass(context, sdk, beforeLink = { file ->
            if (file == target) save()
        }) { file ->
            if (name == TOML && file.fileName.toString() == "mods.toml") save()
        }
        val error = assertFailsWith<IOException> { worker.apply(path) }
        if (name == TOML) assertTrue(error.cause is PublicationConflict)
        else assertTrue(error.cause is FileAlreadyExistsException)
        assertEquals("editor save", Files.readString(target))
        val after = snapshot(path)
        val retained = after.entries.single { it.value == original.getValue(key) }.key
        assertEquals(2, retained.nameCount)
        assertTrue(retained.getName(0).toString().startsWith(".modporter-"))
        val recovery = requireNotNull(error.suppressed.single().message)
        assertTrue(retained.joinToString("/") in recovery && path.toString() !in recovery)
        assertFalse(Files.exists(path.resolve(JSON)))
        original.filter { (file, details) -> file != key && details.third != null }.forEach { (file, details) ->
            assertEquals(details, after.getValue(file))
        }
    }

    @Test fun rollbackRestoresForeignDescriptorSwappedAtWithdrawal(@TempDir root: Path) {
        val path = project(root)
        val before = unaffected(path, JSON)
        val target = path.resolve(JSON)
        val editor = Files.writeString(root.resolve("editor-json"), "editor save")
        val identity = PhysicalIdentity.key(editor)
        val worker = ForgeToFabricPass(context, sdk, beforeMove = { file ->
            if (file == target) Files.move(editor, file, ATOMIC_MOVE, REPLACE_EXISTING)
        }) { file ->
            if (file.fileName.toString() == "mods.toml") throw IOException("retirement failed")
        }
        val error = assertFailsWith<IOException> { worker.apply(path) }
        assertEquals("retirement failed", error.cause?.message)
        assertTrue(error.suppressed.isEmpty())
        assertEquals(identity, PhysicalIdentity.key(target))
        assertEquals("editor save", Files.readString(target))
        assertEquals(before, unaffected(path, JSON))
    }

    @Test fun expandedRuleIdsAreDisjointFrom1201() {
        val names = listOf("layout", "sdk", "gradle", "metadata", "scope", "entrypoint", "registry",
            "lifecycle", "tick", "interaction", "command", "keybinding", "render", "tooltip")
        val older = names.map { "forge2fabric.$it" }.toSet()
        val registered = pass().registeredRuleIds
        assertEquals(names.map { "forge1192-fabric1192.$it" }.toSet(), registered)
        assertEquals(28, (older + registered).size)
    }

    @Test fun failedStagingUnlinkKeepsCommittedEdits(@TempDir root: Path) {
        val path = project(root)
        val control = project(root)
        val expected = pass().apply(control)
        lateinit var leftover: Path
        val worker = ForgeToFabricPass(context, sdk) { file ->
            if (file.fileName.toString().endsWith(".json")) {
                leftover = file
                throw IOException("locked staging link $file")
            }
        }
        val result = worker.apply(path)
        assertEquals(0, result.errorCount)
        assertTrue(result.changes.isNotEmpty())
        assertEquals(expected.changes, result.changes)
        assertEquals(expected.acceptedMatches, result.acceptedMatches)
        assertFalse(Files.exists(path.resolve(TOML)))
        assertTrue(Files.isSameFile(path.resolve(JSON), leftover))
        assertEquals(snapshot(control).mapValues { it.value.third },
            snapshot(path).filterKeys { !it.startsWith(path.relativize(leftover.parent)) }.mapValues { it.value.third })
        assertEquals(listOf(leftover), Files.list(leftover.parent).use { it.toList() })
        assertTrue("onInitialize()" in Files.readString(path.resolve(lamp)))
        val note = result.notes.single()
        assertEquals("Publication cleanup", note.section)
        assertTrue(leftover.fileName.toString() in note.text && path.toString() !in note.text)
    }

    @Test fun cleanupCannotMaskRetirementFailure(@TempDir root: Path) {
        val path = project(root)
        val before = snapshot(path)
        val worker = ForgeToFabricPass(context, sdk) { file ->
            when {
                file.fileName.toString() == "mods.toml" -> throw IOException("retirement failed")
                file.fileName.toString().endsWith(".json") -> throw IOException("cleanup failed")
                else -> Unit
            }
        }
        val failure = assertFailsWith<IOException> { worker.apply(path) }
        assertEquals("retirement failed", failure.cause?.message)
        assertEquals("cleanup failed", failure.suppressed.single().message)
        assertFalse(Files.exists(path.resolve(JSON)))
        val after = snapshot(path)
        before.forEach { (file, details) -> assertEquals(details.third, after.getValue(file).third, file.toString()) }
    }

    private fun verifyFixtureOutcomes(result: PassResult) {
        val expected = requireNotNull(javaClass.getResourceAsStream("/forge1192-outcomes.json")).use {
            Json.parseToJsonElement(it.bufferedReader().readText()).jsonObject
        }
        assertEquals(expected.keys, result.registeredRuleIds)
        for (outcome in result.ruleOutcomes()) {
            val spec = expected.getValue(outcome.ruleId).jsonObject
            val edits = spec.getValue("edits").jsonObject.mapValues { (_, lines) ->
                lines.jsonArray.map { it.jsonPrimitive.int }
            }
            assertEquals(spec.getValue("accepted").jsonPrimitive.int, outcome.accepted, outcome.ruleId)
            assertEquals(edits.values.sumOf { it.size }, outcome.changes, outcome.ruleId)
            assertEquals(edits, result.changes.filter { it.ruleId == outcome.ruleId }
                .groupBy({ it.file.toString() }, { it.line }), outcome.ruleId)
        }
    }

    @Test fun smokeRequiresEditsEvenWithPositiveMatches(@TempDir root: Path) {
        val result = pass().apply(project(root))
        verifyFixtureOutcomes(result)
        val missing = result.copy(changes = result.changes.filterNot { it.ruleId == SubscriberPass.TICK })
        assertTrue(SubscriberPass.TICK in missing.acceptedMatches)
        assertFailsWith<AssertionError> { verifyFixtureOutcomes(missing) }
        val wrongFile = result.copy(changes = result.changes.map {
            if (it.ruleId == SubscriberPass.TICK) it.copy(file = Path.of(lamp)) else it
        })
        assertFailsWith<AssertionError> { verifyFixtureOutcomes(wrongFile) }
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
        fun contents() = snapshot(path).filterKeys { it != path.relativize(late) }
            .mapValues { it.value.first to it.value.third }
        val before = contents()
        val worker = ForgeToFabricPass(context, sdk, beforeLink = { file ->
            if (file == path.resolve(JSON)) Files.writeString(late, "package org.example; class Late {}")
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

    @Test fun yarnOnlyAdmitsProvenUnmappedIdentityClasses(@TempDir sandbox: Path) {
        fun binding(name: String): LockedSdk {
            val pair = FixtureSdks.create(sandbox.resolve(name), context, extraFabricClass = name)
            return LockedSdk(pair, route.id)
        }
        val event = "net.minecraft.client.telemetry.events.WorldLoadFinishedEvent"
        val accepted = binding(event)
        accepted.Snapshot(false).use { snapshot ->
            JarFile(snapshot.classpath(true).first().toFile()).use { jar ->
                assertTrue(jar.getEntry(event.replace('.', '/') + ".class") != null)
            }
        }
        Files.writeString(sandbox.resolve(event).resolve("client.txt"), "changed")
        val changed = assertFailsWith<IOException> { accepted.Snapshot(false).use { it.classpath(true) } }
        assertEquals("Changed mapping namespace proof", changed.message)

        for (name in listOf("net.minecraft.world.item.Item", "net.minecraft.fake.Unverified")) {
            val rejected = binding(name)
            val error = assertFailsWith<IOException> { rejected.Snapshot(false).use { it.classpath(true) } }
            assertEquals("Unverified mapping namespace class: ${name.replace('.', '/')}.class", error.message)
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
        Files.writeString(pair.lockPath.resolveSibling("yarn-1.19.2+build.28-v2.jar"), "wrong build")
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
        for (relative in listOf(".modporter-forge1192-fabric1192", "src/main/java")) {
            val root = project(sandbox)
            val victim = root.resolve(relative)
            val evidence = sandbox.resolve(victim.fileName)
            val worker = ForgeToFabricPass(context, sdk, beforeMove = {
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
            val worker = ForgeToFabricPass(context, sdk, beforeMove = {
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
}
