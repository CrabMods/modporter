package com.modporter.rules.forge1165tofabric1165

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
class ForgeToFabric1165Test {
    private val route = requireNotNull(MigrationRoutes.get("forge-1.16.5-to-fabric-1.16.5"))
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
            requireNotNull(javaClass.getResourceAsStream("/forge1165/$key")).use { Files.copy(it, target) }
        }
        return path
    }

    private fun snapshot(root: Path) = Files.walk(root).use { stream ->
        stream.toList().associate { path ->
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java)
            val data = if (attrs.isDirectory) null else Base64.getEncoder().encodeToString(Files.readAllBytes(path))
            root.relativize(path) to Triple(attrs.fileKey(), attrs.lastModifiedTime(), data)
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
        contains("build.gradle", "id 'fabric-loom' version '1.8.13'", "net.fabricmc:yarn", "fabric-api", "java-library",
            "options.release = 8")
        contains("settings.gradle", "https://maven.fabricmc.net/", "'signal-lamp'")
        contains(WRAPPER, "gradle-8.10.2-bin.zip", requireNotNull(context.target.gradleDistributionSha256))
        contains("gradle.properties", "yarn_mappings=1.16.5+build.10", "loader_version=0.16.10", "fabric_version=0.42.0+1.16")
        assertFalse("forge_version" in Files.readString(path.resolve("gradle.properties")))
        val json = Json.parseToJsonElement(Files.readString(path.resolve(JSON))).jsonObject
        assertEquals("signal_lamp", json.getValue("id").jsonPrimitive.content)
        assertEquals("1.2.3", json.getValue("version").jsonPrimitive.content)
        assertEquals("MIT", json.getValue("license").jsonPrimitive.content)
        val depends = json.getValue("depends").jsonObject.mapValues { it.value.jsonPrimitive.content }
        assertEquals(mapOf("minecraft" to "1.16.5", "java" to ">=8", "fabricloader" to ">=0.16.10",
            "fabric" to "0.42.0+1.16"), depends)
        val entrypoints = json.getValue("entrypoints").jsonObject
        fun entries(key: String) = entrypoints.getValue(key).jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("org.example.Lamp", "org.example.Hooks"), entries("main"))
        assertEquals(listOf("org.example.Display", "org.example.Keys"), entries("client"))
        contains(lamp, "implements net.fabricmc.api.ModInitializer", "onInitialize()", "Registry.register(",
            "Registry.ITEM", "new net.minecraft.util.Identifier(\"signal_lamp\", \"lamp\")", "return LAMP.get()")
        contains(hooks, "ServerLifecycleEvents.SERVER_STARTED", "ServerTickEvents.END_SERVER_TICK",
            "UseBlockCallback.EVENT", "UseItemCallback.EVENT", "return net.minecraft.util.ActionResult.PASS",
            "TypedActionResult.pass", "CommandRegistrationCallback.EVENT", "CommandManager.literal", "\"e.getPlayer()\"")
        contains(keys, "ClientModInitializer", "onInitializeClient()", "KeyBindingHelper.registerKeyBinding(KEY)")
        contains(display, "ItemTooltipCallback.EVENT", "while (Keys.KEY.wasPressed())", "if (Keys.KEY.isPressed())",
            "_mpLines.add(new net.minecraft.text.LiteralText", "ClientTickEvents.START_CLIENT_TICK")
    }

    @Test fun ordinaryMainKeepsConstructorAndRequiresNoClient(@TempDir root: Path) {
        val path = project(root)
        for (name in listOf(hooks, keys, display)) {
            Files.writeString(path.resolve(name),
                "package org.example; public class ${name.substringAfterLast('/').removeSuffix(".java")} {}")
        }
        val source = """
            package org.example;
            import net.minecraftforge.fml.common.Mod;
            @Mod("signal_lamp")
            public class Lamp {
                private final long time;
                public Lamp() { time = System.nanoTime(); }
            }
        """.trimIndent()
        Files.writeString(path.resolve(lamp), source)
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val text = Files.readString(path.resolve(lamp))
        assertTrue("public Lamp() { time = System.nanoTime(); }" in text)
        assertEquals(1, text.split("System.nanoTime()").size - 1)
        val entries = Json.parseToJsonElement(Files.readString(path.resolve(JSON))).jsonObject.getValue("entrypoints")
        assertEquals(setOf("main"), entries.jsonObject.keys)
    }

    @Test fun blockFactoryAndUnrelatedNames(@TempDir root: Path) {
        val path = project(root)
        path.edit(lamp, "import net.minecraft.item.Item;",
            "import net.minecraft.block.Block;\nimport net.minecraft.block.AbstractBlock;\nimport net.minecraft.block.material.Material;")
        path.edit(lamp, "new Item(new Item.Properties())", "new Block(AbstractBlock.Properties.create(Material.ROCK))")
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

    @Test fun refusesClientLeakAndUnresolvedOrConflictingScope(@TempDir root: Path) {
        for (code in listOf("Keys.class", "missing.getPlayer()", "new Object() {}")) {
            val path = project(root)
            path.edit(hooks, "last = e.getPlayer();", "last = $code;")
            refused(path, JavaMigration.SCOPE)
        }
        val called = project(root)
        called.edit(hooks, "private static int ticks;", "private static int ticks; static void dispatch() { started(null); }")
        refused(called, JavaMigration.SCOPE)
        val wrongBus = project(root)
        wrongBus.edit(lamp, "ITEMS.register(bus);", "IEventBus other = bus; ITEMS.register(other);")
        refused(wrongBus, JavaMigration.REGISTRY)
    }

    @Test fun rejectsUnsupportedBuildLogicAndAmbiguity(@TempDir root: Path) {
        for ((file, extra) in listOf(
            "build.gradle" to "apply plugin: 'org.spongepowered.mixin'",
            "build.gradle" to "plugins { id 'other.plugin' }",
            "build.gradle" to "minecraft { accessTransformer = file('extra.cfg') }",
            "build.gradle" to "dependencies { implementation 'some:other:1' }",
            "settings.gradle" to "include ':fabric'",
            "gradle.properties" to "mod_id=second",
            "gradle.properties" to "loader_version=0.16.10",
            "build.gradle" to "mixin { add sourceSets.main, 'refmap.json' }",
            "build.gradle" to "// keep this license",
            "gradle.properties" to "# keep this note",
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
            "license=\"MIT\"" to "license=\"MIT\" # keep this note",
            "signal_lamp" to "another_id", "version=\"1.2.3\"" to "version=\"${'$'}{file.jarVersion}\"")) {
            val path = project(root)
            path.edit(TOML, from, to)
            refused(path, METADATA)
        }
    }

    @Test fun rejectsUnprovenOwnersAndEscapes(@TempDir root: Path) {
        for (owner in listOf("net.minecraftforge.fml.network.simple.SimpleChannel",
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
            listOf(hooks, "last = e.getServer();", "last = e.toString();", SubscriberPass.LIFECYCLE),
            listOf(hooks, "last = e.getPlayer();", "last = e.getPlayer(); if (ticks > 0) return;", SubscriberPass.INTERACTION),
            listOf(hooks, "e.phase ==", "e.phase !=", SubscriberPass.TICK),
            listOf(hooks, "last = e.getPlayer();", "e.setCanceled(true);", SubscriberPass.INTERACTION),
            listOf(hooks, "e.getDispatcher().register", "e.toString(); e.getDispatcher().register", SubscriberPass.COMMAND),
            listOf(keys, "ClientRegistry.registerKeyBinding(KEY);", "e.toString();", SubscriberPass.KEY),
            listOf(display, "e.getToolTip().add", "e.toString(); e.getToolTip().add", SubscriberPass.TOOLTIP),
            listOf(keys, "Bus.MOD", "Bus.FORGE", JavaMigration.API),
            listOf(display, "int frames;", "int frames = (int) System.nanoTime();", JavaMigration.API),
            listOf(display, "@SubscribeEvent", "@SubscribeEvent(receiveCanceled = true)", JavaMigration.API)
        )
        for ((file, from, to, rule) in cases) {
            val path = project(root)
            path.edit(file, from, to)
            refused(path, rule)
        }
    }

    @Test fun leavesLookalikeFilesCommentsAndDifferentReceiversIntact(@TempDir root: Path) {
        val path = project(root)
        val helper = path.resolve(java + "MixinHelper.java")
        val original = """
            package org.example;
            // @Mod, @SubscribeEvent, SimpleChannel, ClientRegistry.registerKeyBinding(KEY)
            public class MixinHelper {
                static String getPlayer() { return "e.getPlayer()"; }
                static void registerKeyBinding(Object key) {}
            }
        """.trimIndent()
        Files.writeString(helper, original)
        val asset = path.resolve("src/main/resources/assets/example/textures/coremod_logo.png")
        Files.createDirectories(asset.parent)
        Files.write(asset, byteArrayOf(0, 1, -1))
        path.edit(hooks, "private static int ticks;", """
            // e.getPlayer() must survive here
            private static int ticks;
            private static Object other(MixinHelper e) { return e.getPlayer(); }
        """.trimIndent())
        path.edit(hooks, "last = e.getPlayer();", "last = e.getPlayer(); MixinHelper.registerKeyBinding(last);")
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(original, Files.readString(helper))
        assertTrue(Files.readAllBytes(asset).contentEquals(byteArrayOf(0, 1, -1)))
        val text = Files.readString(path.resolve(hooks))
        assertTrue("// e.getPlayer() must survive here" in text && "return e.getPlayer();" in text)
        assertTrue("last = _mpPlayer; MixinHelper.registerKeyBinding(last);" in text)
    }

    @Test fun preservesLeftToRightEvaluationAndRegistrationOrder(@TempDir root: Path) {
        val path = project(root)
        path.edit(hooks, "last = e.getPlayer();",
            "last = new Object[] { ++ticks, e.getPlayer(), ticks++, e.getWorld(), e.getHand(), e.getHitVec() };")
        path.edit(lamp, "public Lamp()", """
            public static final RegistryObject<Item> SECOND = ITEMS.register("second", () -> new Item(new Item.Properties()));
            public Lamp()
        """.trimIndent())
        val res = pass().apply(path)
        assertEquals(0, res.errorCount, res.refusals.toString())
        val body = Files.readString(path.resolve(hooks))
        assertTrue("{ ++ticks, _mpPlayer, ticks++, _mpWorld, _mpHand, _mpHit }" in body)
        val output = Files.readString(path.resolve(lamp))
        assertEquals(2, output.split("Registry.register(").size - 1)
        assertEquals(2, output.split("new net.minecraft.item.Item(").size - 1)
        val init = output.indexOf("void onInitialize()")
        val first = output.indexOf("_mpStored_LAMP = ")
        val next = output.indexOf("_mpStored_SECOND = ")
        assertTrue(init >= 0 && init < first && first < next)
    }

    @Test fun keyReadsRequireTheExactRegisteredFieldAndPreserveUnrelatedMethods(@TempDir root: Path) {
        val wrong = project(root)
        wrong.edit(keys, "    @SubscribeEvent", """
            public static final KeyBinding SECOND = new KeyBinding("key.second", 77, "category.lamp");
            @SubscribeEvent
        """.trimIndent())
        wrong.edit(display, "Keys.KEY.isPressed()", "Keys.SECOND.isPressed()")
        refused(wrong, SubscriberPass.KEY)

        val alias = project(root)
        alias.edit(display, "while (Keys.KEY.isPressed())",
            "net.minecraft.client.settings.KeyBinding local = Keys.KEY; while (local.isPressed())")
        refused(alias, SubscriberPass.KEY)

        val different = project(root)
        different.edit(display, "private static int frames;",
            "private static int frames; private static boolean isPressed() { return false; }")
        different.edit(display, "if (Keys.KEY.isKeyDown())", "if (isPressed() || Keys.KEY.isKeyDown())")
        val result = pass().apply(different)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue("if (isPressed() || Keys.KEY.isPressed())" in Files.readString(different.resolve(display)))
    }

    @Test fun refusesLostCommentsAmbiguousScopesAndSideEffects(@TempDir root: Path) {
        val cases = listOf(
            listOf(lamp, "ITEMS.register(bus);", "/* preserve */ ITEMS.register(bus);", JavaMigration.SCOPE),
            listOf(hooks, "e.getPlayer();", "e./* preserve */getPlayer();", JavaMigration.SCOPE),
            listOf(hooks, "e.getPlayer();", "e.getPlayer(); return;", SubscriberPass.INTERACTION),
            listOf(hooks, "last = e.getPlayer();", "java.util.function.Supplier<Object> x = e::getPlayer;", JavaMigration.SCOPE),
            listOf(hooks, "ctx -> ticks", "ctx -> e.hashCode()", JavaMigration.SCOPE),
            listOf(hooks, "last = e.getPlayer();", "last = TickEvent.Phase.START;", JavaMigration.SCOPE),
            listOf(lamp, "return LAMP.get();", "Object leak = LAMP; return LAMP.get();", JavaMigration.REGISTRY),
            listOf(lamp, "new Item(new Item.Properties())", "new Item(properties())", JavaMigration.REGISTRY),
            listOf(lamp, "ForgeRegistries.ITEMS, ID", "ForgeRegistries.ITEMS, probe().ID", JavaMigration.REGISTRY),
            listOf(lamp, "ITEMS.register(bus);", "ITEMS.register(bus); probe();", JavaMigration.REGISTRY),
            listOf(keys, "ClientRegistry.registerKeyBinding(KEY);",
                "ClientRegistry.registerKeyBinding(KEY); ClientRegistry.registerKeyBinding(KEY);", SubscriberPass.KEY),
            listOf(keys, "Dist.CLIENT", "Dist.DEDICATED_SERVER", JavaMigration.API),
            listOf(keys, "ClientRegistry.registerKeyBinding(KEY);", "ClientRegistry.registerKeyBinding(key());", SubscriberPass.KEY)
        )
        for ((file, from, to, rule) in cases) {
            val path = project(root)
            path.edit(lamp, "public Lamp()", """
                static Lamp probe() { System.nanoTime(); return null; }
                static Item.Properties properties() { return new Item.Properties(); }
                public Lamp()
            """.trimIndent())
            path.edit(keys, "    @SubscribeEvent", "    static KeyBinding key() { return KEY; }\n    @SubscribeEvent")
            path.edit(file, from, to)
            refused(path, rule)
        }
    }

    @Test fun rechecksAllInputsAfterPreviewAndRejectsWrongJavaOrMappings(@TempDir root: Path) {
        for ((from, to) in listOf("'1.8'" to "'17'", "20210309-1.16.5" to "20201028-1.16.3",
            "4.1.+" to "5.1.+", "net.minecraftforge.gradle:ForgeGradle" to "org.spongepowered:mixingradle")) {
            val path = project(root)
            path.edit("build.gradle", from, to)
            refused(path, GRADLE)
        }
        val path = project(root)
        val pipeline = pass()
        assertEquals(0, pipeline.analyze(path).errorCount)
        path.edit(keys, "bus = Mod.EventBusSubscriber.Bus.MOD", "bus = Mod.EventBusSubscriber.Bus.FORGE")
        refused(path, JavaMigration.API, pipeline)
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
