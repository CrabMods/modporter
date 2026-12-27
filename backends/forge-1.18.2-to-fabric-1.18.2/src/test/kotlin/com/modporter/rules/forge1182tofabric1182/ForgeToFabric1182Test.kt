package com.modporter.rules.forge1182tofabric1182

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
import java.util.Base64
import kotlin.test.assertEquals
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
        assertTrue("int first = count++, second = count++;" in output.substringAfter("onInitialize()"))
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
        assertEquals(1, Regex("new net.minecraft.item.Item\\(").findAll(Files.readString(path.resolve(lamp))).count())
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
}
