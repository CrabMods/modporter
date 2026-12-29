package com.modporter.rules.forge1165tofabric1165

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PipelineResult
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.report.ReportGenerator
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import com.modporter.rules.RulePacks
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir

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
        assertTrue(preview.notes.isEmpty())
        assertTrue("Journal cleanup incomplete" in res.notes.single().text)
        assertTrue(journalDir(path).fileName.toString().startsWith(".modporter-retired-"))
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
        contains(keys, "net.minecraft.client.option.KeyBinding", "ClientModInitializer", "onInitializeClient()", "KeyBindingHelper.registerKeyBinding(KEY)")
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
            "build.gradle" to "apply from: 'extra.gradle'",
            "gradle.properties" to "extra=trailing\\",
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
            "license=\"MIT\"" to "license=\"MIT\" extra",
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
        assertEquals(2, res.acceptedMatches.count { it == JavaMigration.REGISTRY })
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
            listOf(hooks, "ctx -> ticks", "ctx -> ctx.hashCode()", JavaMigration.SCOPE),
            listOf(hooks, "ctx -> ticks",
                "(com.mojang.brigadier.context.CommandContext<net.minecraft.command.CommandSource> ctx) -> ticks",
                JavaMigration.SCOPE),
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
            "4.1.+" to "2.3.+", "net.minecraftforge.gradle:ForgeGradle" to "org.spongepowered:mixingradle")) {
            val path = project(root)
            path.edit("build.gradle", from, to)
            refused(path, GRADLE)
        }
        val badHash = project(root)
        badHash.edit(WRAPPER, "distributionSha256Sum=7faa", "distributionSha256Sum=0faa")
        refused(badHash, GRADLE)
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

    @Test fun rejectsInitializerCaptureButLeavesUnrelatedOverloads(@TempDir root: Path) {
        val main = project(root)
        Files.writeString(main.resolve(lamp), """
            package org.example;
            import net.minecraftforge.fml.common.Mod;
            @Mod(Lamp.ID)
            public class Lamp {
                public static final String ID = "signal_lamp";
                public Lamp() { onInitialize(); }
                static void onInitialize(Object... args) {}
            }
        """.trimIndent())
        refused(main, JavaMigration.API)
        val client = project(root)
        client.edit(display, "private static int frames;", """
            private static int frames;
            static void onInitializeClient(Object... args) {}
            void invoke() { onInitializeClient(); }
        """.trimIndent())
        refused(client, JavaMigration.API)
        val helper = project(root)
        Files.writeString(helper.resolve(java + "Other.java"),
            "package org.example; class Other { void onInitialize(Object... args) {} }")
        assertEquals(0, pass().apply(helper).errorCount)
    }

    @Test fun refusesConditionalOrAmbiguousJsonAtAnyDepth(@TempDir root: Path) {
        val recipe = "src/main/resources/data/example/recipes/example.json"
        for (text in listOf("""{"conditions":[]}""", """{"type":"forge:conditional"}""",
            """{"recipes":[{"fabric:load_conditions":[]}]}""", """{"\u0063onditions":[]}""",
            """{"a":1,"a":2}""", """{"type":""")) {
            val path = project(root)
            Files.createDirectories(path.resolve(recipe).parent)
            Files.writeString(path.resolve(recipe), text)
            refused(path, LAYOUT)
        }
        val path = project(root)
        Files.createDirectories(path.resolve(recipe).parent)
        val text = """{"type":"minecraft:crafting_shapeless","group":"conditions"}"""
        Files.writeString(path.resolve(recipe), text)
        assertEquals(0, pass().apply(path).errorCount)
        assertEquals(text, Files.readString(path.resolve(recipe)))
    }

    @Test fun checksGradleOwnershipAndRenderedGroovy(@TempDir root: Path) {
        for ((from, to) in listOf("buildscript {" to "if (false)\nbuildscript {",
            "mavenCentral()" to "if (false) { mavenCentral() }",
            "}\napply plugin:" to "} apply plugin:",
            "dependencies {" to "other.dependencies {", "mappings channel" to "mappings /* keep */ channel",
            "apply plugin: 'java-library'" to "apply plugin: 'java-library';")) {
            val path = project(root)
            path.edit("build.gradle", from, to)
            refused(path, GRADLE)
        }
        val path = project(root)
        path.edit("build.gradle", "apply plugin: 'java-library'", "")
        path.edit("build.gradle", "'1.8'", "JavaVersion.VERSION_1_8")
        assertEquals(0, pass().apply(path).errorCount)
        assertFalse("java-library" in Files.readString(path.resolve("build.gradle")))
    }

    @Test fun reportsRuleSpecificEditsAndStableRelativeDecisions(@TempDir root: Path) {
        fun reports(fail: Boolean): List<String> {
            val path = project(root)
            if (fail) path.edit(hooks, "last = e.getPlayer();", "last = missingSymbol;")
            val result = pass().apply(path)
            if (fail) {
                assertEquals(JavaMigration.SCOPE, result.refusals.single().ruleId)
                assertTrue(result.changes.isEmpty())
            } else {
                assertEquals(0, result.errorCount, result.refusals.toString())
                val edits = result.changes.filter { it.ruleId == SubscriberPass.INTERACTION }
                assertEquals(2, edits.size)
                assertTrue(edits.all { it.file == Path.of(hooks) && it.line > 1 })
                assertTrue(edits.first().line < edits.last().line)
                assertTrue(result.changes.none { it.file.isAbsolute })
                assertTrue(result.changes.any { it.ruleId == JavaMigration.REGISTRY && it.file == Path.of(lamp) })
                assertEquals(2, result.acceptedMatches.count { it == SubscriberPass.TICK })
                assertEquals(2, result.acceptedMatches.count { it == SubscriberPass.INTERACTION })
            }
            val output = PipelineResult(listOf(result), false, migrationContext = context)
            val md = Files.createTempFile(root, "report", ".md")
            val json = Files.createTempFile(root, "rules", ".json")
            ReportGenerator().generate(output, md)
            ReportGenerator().generateRuleReport(output, json)
            return listOf(Files.readString(md), Files.readString(json)).also { texts ->
                assertTrue(texts.none { root.toString() in it || path.fileName.toString() in it })
            }
        }
        for (fail in listOf(false, true)) assertEquals(reports(fail), reports(fail))
    }

    @Test fun journalRejectsOccupiedBackupAndWithdrawalNames(@TempDir temp: Path) {
        for (name in listOf("original-0", "withdraw-0")) {
            val root = publicationProject(temp)
            val first = root.resolve("build.gradle")
            val original = Files.readString(first)
            val owner = fileKey(first)
            var foreign: Any? = null
            var calls = 0
            val error = assertFailsWith<IOException> {
                runPublication(root) {
                    if (++calls == (if (name == "original-0") 1 else 2)) {
                        val collision = journalDir(root).resolve(name)
                        Files.writeString(collision, "other writer", java.nio.file.StandardOpenOption.CREATE_NEW)
                        foreign = fileKey(collision)
                        if (calls == 2) throw IOException("fail second write")
                    }
                }
            }
            val dir = journalDir(root)
            assertEquals("other writer", Files.readString(dir.resolve(name)))
            assertEquals(foreign, fileKey(dir.resolve(name)))
            if (name == "original-0") {
                assertTrue(error.cause is java.nio.file.FileAlreadyExistsException)
                assertEquals(owner, fileKey(first))
                assertEquals(original, Files.readString(first))
            } else {
                assertTrue(error.suppressed.isNotEmpty())
                assertEquals(owner, fileKey(dir.resolve("original-0")))
                assertEquals(original, Files.readString(dir.resolve("original-0")))
                assertTrue(Files.readString(first) != original)
            }
        }
    }

    @Test fun swappedJournalOrBackupCannotSupplyARestoration(@TempDir temp: Path) {
        for (attack in listOf("directory", "same-bytes", "edit")) {
            val root = publicationProject(temp)
            val first = root.resolve("build.gradle")
            val owner = fileKey(first)
            val original = Files.readString(first)
            var installed: Any? = null
            var foreign: Any? = null
            var calls = 0
            val error = assertFailsWith<IOException> {
                runPublication(root) {
                    if (++calls == 2) {
                        installed = fileKey(first)
                        val dir = journalDir(root)
                        val backup = dir.resolve("original-0")
                        when (attack) {
                            "directory" -> {
                                Files.move(dir, root.resolve("saved-journal"))
                                Files.createDirectory(dir)
                                Files.writeString(backup, "foreign")
                            }
                            "same-bytes" -> {
                                Files.move(backup, root.resolve("saved-original"))
                                Files.writeString(backup, original)
                            }
                            else -> Files.writeString(backup, "foreign")
                        }
                        foreign = fileKey(backup)
                        throw IOException("fail after substitution")
                    }
                }
            }
            assertTrue(error.suppressed.any { "Rollback conflict" in it.message.orEmpty() })
            assertEquals(installed, fileKey(first))
            val backup = journalDir(root).resolve("original-0")
            assertEquals(foreign, fileKey(backup))
            assertEquals(if (attack == "same-bytes") original else "foreign", Files.readString(backup))
            if (attack == "edit") {
                val preimage = backup.resolveSibling("preimage-original-0")
                assertTrue(fileKey(preimage) != fileKey(backup))
                assertTrue(Files.readAllBytes(preimage).contentEquals(original.toByteArray()))
            } else {
                val saved = root.resolve(if (attack == "directory") "saved-journal/original-0" else "saved-original")
                assertEquals(owner, fileKey(saved))
                assertEquals(original, Files.readString(saved))
            }
        }
    }

    @Test fun cleanupRejectsSubstitutionBeforeDetachingTheJournal(@TempDir temp: Path) {
        for (directory in listOf(false, true)) {
            val journal = PublicationJournal(temp)
            val staged = journal.stage(0, "same bytes")
            var foreign: Any? = null
            assertFailsWith<Exception> {
                journal.cleanup {
                    if (directory) {
                        Files.move(journal.dir, temp.resolve("saved-dir"))
                        Files.createDirectory(journal.dir)
                    } else {
                        Files.move(staged, temp.resolve("saved-stage"))
                    }
                    Files.writeString(staged, "same bytes")
                    foreign = fileKey(staged)
                }
            }
            assertEquals(foreign, fileKey(staged))
            assertEquals("same bytes", Files.readString(staged))
        }
    }

    @Test fun finalDeleteCannotRemoveASameBytesReplacement(@TempDir temp: Path) {
        val root = publicationProject(temp)
        val journal = PublicationJournal(root)
        val first = root.resolve("build.gradle")
        val original = review(first)
        journal.capture(first, "original-0", original)
        val saved = root.resolve("saved-original")
        var foreign: Any? = null
        val failure = assertFailsWith<IllegalStateException> {
            journal.cleanup(beforeDelete = { retired ->
                assertTrue(retired != journal.dir && Files.notExists(journal.dir))
                val victim = retired.resolve("original-0")
                assertEquals(original, review(victim))
                Files.move(victim, saved)
                Files.writeString(victim, original.text, StandardOpenOption.CREATE_NEW)
                foreign = fileKey(victim)
            })
        }
        assertEquals("Journal occupant changed", failure.message)
        assertTrue(journal.retain)
        assertEquals(original, review(saved))
        val replacement = journal.retainedAt.resolve("original-0")
        assertEquals(foreign, fileKey(replacement))
        assertEquals(original.text, Files.readString(replacement))
        assertEquals(original.text, Files.readString(journal.retainedAt.resolve("preimage-original-0")))
    }

    @Test fun occupiedPreimageCannotBeClaimedOrClobbered(@TempDir temp: Path) {
        val root = publicationProject(temp)
        val first = root.resolve("build.gradle")
        val owner = fileKey(first)
        val failure = assertFailsWith<IOException> {
            runPublication(root) {
                Files.writeString(journalDir(root).resolve("preimage-original-0"), "other writer")
            }
        }
        assertTrue(failure.cause is java.nio.file.FileAlreadyExistsException)
        assertEquals(owner, fileKey(first))
        assertEquals("other writer", Files.readString(journalDir(root).resolve("preimage-original-0")))
    }

    @Test fun cleanupErrorsAreVisibleWithoutMaskingPublication(@TempDir temp: Path) {
        for (abort in listOf(false, true)) {
            val root = publicationProject(temp)
            val error = assertFailsWith<IOException> {
                runPublication(root) {
                    Files.writeString(journalDir(root).resolve("unowned"), "external")
                    if (abort) throw IOException("primary failure")
                }
            }
            if (abort) {
                assertEquals("primary failure", error.cause?.message)
                assertTrue(error.suppressed.any { "clean journal" in it.message.orEmpty() })
            } else {
                assertTrue("Published but could not clean journal" in error.message.orEmpty())
                assertEquals("changed", Files.readString(root.resolve("build.gradle")))
            }
            assertEquals("external", Files.readString(journalDir(root).resolve("unowned")))
        }
    }

    @Test fun sharedSpansDistinguishEscapesAdjacentPropertiesAndComputedExpressions() {
        val props = mapOf("a" to "first", "b" to "second")
        fun expand(text: String) = ForgeGradlePass.expandDoubleQuoted("\"$text\"", props)
        assertEquals("firstsecond", expand("\${a}\${project.b}"))
        assertEquals("\${a}-second", expand("\\\${a}-\${b}"))
        for (bad in listOf("\$a", "\${a", "\${a + { b }}", "\${missing}", "\${project.a.b}", "\${a}\$")) {
            kotlin.test.assertFails(bad) { expand(bad) }
        }
    }

    @Test fun cleanupCannotClaimFailedStageOrSubstitutedFile(@TempDir temp: Path) {
        for (substitute in listOf(false, true)) {
            val journal = PublicationJournal(temp)
            val path = journal.dir.resolve("new-0")
            if (substitute) {
                journal.stage(0, "external")
                Files.move(path, journal.dir.resolve("saved"))
            }
            Files.writeString(path, "external")
            val owner = fileKey(path)
            if (!substitute) assertFailsWith<java.nio.file.FileAlreadyExistsException> {
                journal.stage(0, "replacement")
            }
            assertFailsWith<Exception> { journal.cleanup() }
            assertEquals(owner, fileKey(path))
            assertEquals("external", Files.readString(path))
        }
    }

    private fun journalDir(root: Path): Path = Files.list(root).use { paths ->
        paths.filter { it.fileName.toString().startsWith(".modporter-") }.toList().single()
    }

    private fun fileKey(path: Path): Any =
        requireNotNull(Files.readAttributes(path, BasicFileAttributes::class.java).fileKey())

    private fun publicationProject(temp: Path): Path {
        val root = Files.createTempDirectory(temp, "project-").toRealPath()
        for (name in listOf("build.gradle", "settings.gradle")) Files.writeString(root.resolve(name), "original")
        return root
    }

    private fun runPublication(root: Path, hook: () -> Unit) {
        val edits = linkedMapOf("build.gradle" to "changed", "settings.gradle" to "changed")
        publish(root, edits.keys.associateWith { review(root.resolve(it)) }, edits) { hook() }
    }

    @Test fun concurrentCreationEditAndReplacementPreserveForeignFiles(@TempDir root: Path) {
        for (key in listOf(JSON, TOML, lamp, "settings.gradle")) {
            val path = project(root)
            val original = snapshot(path)
            val file = path.resolve(key)
            var identity: Any? = null
            val pipeline = ForgeToFabricPass(context, sdk) { target ->
                if (target == key) {
                    if (key == lamp) {
                        val copy = Files.copy(file, root.resolve("replacement.java"))
                        Files.move(copy, file, REPLACE_EXISTING)
                    } else Files.writeString(file, "external edit")
                    identity = Files.readAttributes(file, BasicFileAttributes::class.java).fileKey()
                }
            }
            val failure = assertFailsWith<IOException> { pipeline.apply(path) }
            val retired = journalDir(path)
            assertTrue(retired.fileName.toString().startsWith(".modporter-retired-"))
            assertTrue(failure.suppressed.any { "Journal cleanup incomplete" in it.message.orEmpty() &&
                retired.fileName.toString() in it.message.orEmpty() })
            assertEquals(identity, Files.readAttributes(file, BasicFileAttributes::class.java).fileKey())
            if (key != lamp) assertEquals("external edit", Files.readString(file))
            fun unchanged(tree: Map<Path, Triple<Any?, FileTime, String?>>) =
                tree.filterKeys { it != Path.of(key) && !it.startsWith(retired.fileName) && !Files.isDirectory(path.resolve(it)) }
            assertEquals(unchanged(original), unchanged(snapshot(path)))
        }
    }

    @Test fun rollbackNeverDeletesAReplacedOutput(@TempDir root: Path) {
        val path = project(root)
        val pipeline = ForgeToFabricPass(context, sdk) { target ->
            if (target == TOML) {
                Files.writeString(path.resolve(JSON), "external edit")
                throw IOException("Injected final retirement failure")
            }
        }
        assertFailsWith<IOException> { pipeline.apply(path) }
        assertEquals("external edit", Files.readString(path.resolve(JSON)))
        assertTrue(Files.isRegularFile(path.resolve(TOML)))
        assertTrue("ForgeGradle" in Files.readString(path.resolve("build.gradle")))
    }

    @Test fun preservesCommentsAndAcceptsOfficialForgeMdkWithProvenExpansions(@TempDir root: Path) {
        val path = project(root)
        Files.delete(path.resolve("settings.gradle"))
        Files.writeString(path.resolve("build.gradle"), """
            // keep this license
            buildscript {
                repositories {
                    maven { url = 'https://maven.minecraftforge.net' }
                    mavenCentral()
                }
                dependencies {
                    classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+', changing: true
                }
            }
            apply plugin: 'net.minecraftforge.gradle'
            archivesBaseName = "${'$'}{mod_id}-Forge-${'$'}{minecraft_version}"
            java.toolchain.languageVersion = JavaLanguageVersion.of(8)
            minecraft {
                mappings channel: 'snapshot', version: '20210309-1.16.5'
                runs {
                    client {
                        workingDirectory project.file('run')
                        mods {
                            signal_lamp {
                                source sourceSets.main
                            }
                        }
                    }
                }
            }
            dependencies {
                minecraft "net.minecraftforge:forge:${'$'}{minecraft_version}-${'$'}{forge_version}"
            }
            jar {
                manifest {
                    attributes([
                        "Implementation-Version": "${'$'}{version}"
                    ])
                }
            }
            processResources {
                def buildProps = project.properties.clone()
                buildProps.put('file', [jarVersion: project.version])
                filesMatching(['META-INF/mods.toml', 'pack.mcmeta']) {
                    expand buildProps
                }
            }
            jar.finalizedBy('reobfJar')
        """.trimIndent())
        Files.writeString(path.resolve("gradle.properties"), """
            # keep this note
            org.gradle.jvmargs=-Xmx2G
            org.gradle.daemon=false
            group=org.example
            version=1.2.3
            mod_id=signal_lamp
            minecraft_version=1.16.5
            forge_version=36.2.39
        """.trimIndent())
        Files.writeString(path.resolve(WRAPPER), """
            distributionBase=GRADLE_USER_HOME
            distributionPath=wrapper/dists
            distributionUrl=https\://services.gradle.org/distributions/gradle-7.3.3-bin.zip
            zipStoreBase=GRADLE_USER_HOME
            zipStorePath=wrapper/dists
        """.trimIndent())
        val logo = path.resolve("src/main/resources/lamp.png")
        Files.write(logo, byteArrayOf(1, 2, 3))
        Files.writeString(path.resolve(TOML), """
            modLoader="javafml"
            loaderVersion="[36,]"
            issueTrackerURL="https://example.invalid/issues"
            license="MIT" # keep this note
            [[mods]]
            modId="signal_lamp"
            version="${'$'}{file.jarVersion}"
            displayName="Signal Lamp"
            displayURL="https://example.invalid/home"
            logoFile="lamp.png"
            credits="Lamp Credits"
            authors="Fixture Author"
            description='''
            A multiline lamp description.
            '''
            [[dependencies.signal_lamp]]
            modId="forge"
            mandatory=true
            versionRange="[36,]"
            ordering="NONE"
            side="BOTH"
            [[dependencies.signal_lamp]]
            modId="minecraft"
            mandatory=true
            versionRange="[1.16.5]"
            ordering="NONE"
            side="BOTH"
        """.trimIndent())

        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue("// keep this license" in Files.readString(path.resolve("build.gradle")))
        assertTrue("# keep this note" in Files.readString(path.resolve("gradle.properties")))
        assertTrue(Files.isRegularFile(path.resolve("settings.gradle")))
        val json = Json.parseToJsonElement(Files.readString(path.resolve(JSON))).jsonObject
        assertEquals("1.2.3", json.getValue("version").jsonPrimitive.content)
        assertEquals("lamp.png", json.getValue("icon").jsonPrimitive.content)
        assertEquals("https://example.invalid/issues", json.getValue("contact").jsonObject.getValue("issues").jsonPrimitive.content)
        assertEquals(listOf("# keep this note"),
            json.getValue("custom").jsonObject.getValue("modporter:source_comments").jsonArray.map { it.jsonPrimitive.content })

        val strayPng = project(root)
        Files.write(strayPng.resolve("src/main/resources/stray.png"), byteArrayOf(1))
        refused(strayPng, LAYOUT)

        val computedVersion = project(root)
        computedVersion.edit("build.gradle", "version = project.mod_version", "version = \"${'$'}{System.env.VERSION}\"")
        refused(computedVersion, GRADLE)

        val mixinRun = project(root)
        mixinRun.edit("build.gradle", "mappings channel: 'snapshot', version: '20210309-1.16.5'", """
            mappings channel: 'snapshot', version: '20210309-1.16.5'
            runs { client { property 'mixin.env.remapRefMap', 'true' } }
        """.trimIndent())
        refused(mixinRun, GRADLE)
    }

    private fun clientProject(root: Path, body: String): Path {
        val path = project(root)
        Files.delete(path.resolve(hooks))
        path.edit(TOML, "side=\"BOTH\"", "side=\"CLIENT\"")
        Files.writeString(path.resolve(lamp), """
            package org.example;
            import net.minecraftforge.fml.common.Mod;
            @Mod("signal_lamp")
            public class Lamp {
                public static final String ID = "signal_lamp";
                public Lamp() { $body }
            }
        """.trimIndent())
        return path
    }

    @Test fun clientDependenciesCannotSuppressCommonEffects(@TempDir root: Path) {
        refused(clientProject(root, "System.setProperty(\"example.enabled\", \"yes\");"), METADATA)
        val registry = project(root)
        Files.delete(registry.resolve(hooks))
        registry.edit(TOML, "side=\"BOTH\"", "side=\"CLIENT\"")
        refused(registry, METADATA)
        val data = clientProject(root, "")
        val resource = data.resolve("src/main/resources/data/signal_lamp/loot_tables/lamp.json")
        Files.createDirectories(resource.parent)
        Files.writeString(resource, "{}")
        refused(data, METADATA)
    }

    @Test fun requiresExactSourceVersionsInsideEveryRange(@TempDir root: Path) {
        for ((from, to) in listOf(
            "[1.16.5]" to "[1.16.4]", "[1.16.5]" to "[1.16.6,1.16.4]",
            "[1.16.5]" to "[1.16,1.16.5)", "[1.16.5]" to "(1.16.5,1.17)",
            "[1.16.5]" to "[1.16.5],[1.17]", "[1.16.5]" to "[1.16.5x]",
            "versionRange=\"[36,)\"" to "versionRange=\"[36.2.43,)\"",
            "versionRange=\"[36,)\"" to "versionRange=\"[36,36.2.42)\"",
            "loaderVersion=\"[36,)\"" to "loaderVersion=\"[36.2.43,)\""
        )) {
            val path = project(root)
            path.edit(TOML, from, to)
            refused(path, METADATA)
        }
        for (range in listOf("[36.2.40,)", "[36,36.2.41]")) {
            val path = project(root)
            path.edit("gradle.properties", "36.2.42", "36.2.39")
            path.edit(TOML, "versionRange=\"[36,)\"", "versionRange=\"$range\"")
            refused(path, METADATA)
        }
        val ok = project(root)
        ok.edit(TOML, "[1.16.5]", "[1.16,1.17)")
        ok.edit(TOML, "[36,)", "[36.2.9,36.2.42]")
        val result = pass().apply(ok)
        assertEquals(0, result.errorCount, result.refusals.toString())
    }

    @Test fun preservesIndependentArchiveAndProjectNames(@TempDir root: Path) {
        val path = project(root)
        Files.writeString(path.resolve("build.gradle"), "\narchivesBaseName = 'lamp-artifact'\n",
            StandardOpenOption.APPEND)
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue("base { archivesName = 'lamp-artifact' }" in Files.readString(path.resolve("build.gradle")))
        assertTrue("rootProject.name = 'signal-lamp'" in Files.readString(path.resolve("settings.gradle")))
        val duplicate = project(root)
        Files.writeString(duplicate.resolve("build.gradle"), "\narchivesBaseName = 'a'\nbase { archivesName = 'b' }\n",
            StandardOpenOption.APPEND)
        refused(duplicate, GRADLE)
    }

    @Test fun mapsClientOnlyEnvironmentAndGuardsOfficialMappings(@TempDir root: Path) {
        fun zeroMcProject(sideForge: String, sideMc: String): Path {
            val path = project(root)
            for (name in listOf(hooks, keys, display)) {
                Files.writeString(path.resolve(name),
                    "package org.example; public class ${name.substringAfterLast('/').removeSuffix(".java")} {}")
            }
            Files.writeString(path.resolve(lamp), """
                package org.example;
                import net.minecraftforge.fml.common.Mod;
                @Mod("signal_lamp")
                public class Lamp { public Lamp() {} }
            """.trimIndent())
            path.edit("build.gradle", "mappings channel: 'snapshot', version: '20210309-1.16.5'",
                "mappings channel: 'official', version: '1.16.5'")
            val toml = Files.readString(path.resolve(TOML))
                .replaceFirst("side=\"BOTH\"", "side=\"$sideForge\"")
                .replaceFirst("side=\"BOTH\"", "side=\"$sideMc\"")
            Files.writeString(path.resolve(TOML), toml)
            return path
        }

        refused(zeroMcProject("CLIENT", "CLIENT"), METADATA)
        val clientOnly = clientProject(root, "")
        val res = pass().apply(clientOnly)
        assertEquals(0, res.errorCount, res.refusals.toString())
        val json = Json.parseToJsonElement(Files.readString(clientOnly.resolve(JSON))).jsonObject
        assertEquals("client", json.getValue("environment").jsonPrimitive.content)

        refused(zeroMcProject("CLIENT", "BOTH"), METADATA)

        val officialWithMc = project(root)
        officialWithMc.edit("build.gradle", "mappings channel: 'snapshot', version: '20210309-1.16.5'",
            "mappings channel: 'official', version: '1.16.5'")
        refused(officialWithMc, JavaMigration.SCOPE)
    }

    @Test fun convertsUnusedCommonSetupListenerAndRefusesUsedEventOrWrongSignature(@TempDir root: Path) {
        fun setupProject(body: String, extra: String = ""): Path {
            val path = project(root)
            for (name in listOf(hooks, keys, display)) {
                Files.writeString(path.resolve(name),
                    "package org.example; public class ${name.substringAfterLast('/').removeSuffix(".java")} {}")
            }
            Files.writeString(path.resolve(lamp), """
                package org.example;
                import net.minecraftforge.fml.common.Mod;
                import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
                import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
                @Mod("signal_lamp")
                public class Lamp {
                    public Lamp() {
                        FMLJavaModLoadingContext.get().getModEventBus().addListener(this::setup);
                    }
                    private void setup(final FMLCommonSetupEvent event) { $body }
                    $extra
                }
            """.trimIndent())
            return path
        }

        val ok = setupProject("System.getProperty(\"user.dir\");")
        val res = pass().apply(ok)
        assertEquals(0, res.errorCount, res.refusals.toString())
        val out = Files.readString(ok.resolve(lamp))
        assertTrue("private void setup()" in out && "this.setup();" in out && "FMLCommonSetupEvent" !in out, out)
        assertTrue(SubscriberPass.LIFECYCLE in res.acceptedMatches)

        refused(setupProject("event.enqueueWork(() -> {});"), SubscriberPass.LIFECYCLE)
        val wrongEvent = setupProject("")
        wrongEvent.edit(lamp, "FMLCommonSetupEvent", "FMLClientSetupEvent")
        refused(wrongEvent, SubscriberPass.LIFECYCLE)
        refused(setupProject("", "private void setup() {}"), JavaMigration.SCOPE)
    }

    @Test fun allowsVanillaLootAndAdvancementConditionsWhileRefusingForgeConditions(@TempDir root: Path) {
        val ok = project(root)
        val loot = ok.resolve("src/main/resources/data/signal_lamp/loot_tables/blocks/lamp.json")
        val adv = ok.resolve("src/main/resources/data/signal_lamp/advancements/recipes/lamp.json")
        Files.createDirectories(loot.parent)
        Files.createDirectories(adv.parent)
        val lootText = """{"type":"minecraft:block","pools":[{"rolls":1,"entries":[{"type":"minecraft:item","name":"signal_lamp:lamp"}],"conditions":[{"condition":"minecraft:survives_explosion"}]}]}"""
        val advText = """{"criteria":{"has_lamp":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"item":"signal_lamp:lamp"}]}}}}"""
        Files.writeString(loot, lootText)
        Files.writeString(adv, advText)
        assertEquals(0, pass().apply(ok).errorCount)
        assertEquals(lootText, Files.readString(loot))
        assertEquals(advText, Files.readString(adv))

        val rootLootCond = project(root)
        val badLoot = rootLootCond.resolve("src/main/resources/data/signal_lamp/loot_tables/blocks/lamp.json")
        Files.createDirectories(badLoot.parent)
        Files.writeString(badLoot, """{"conditions":[],"type":"minecraft:block"}""")
        refused(rootLootCond, LAYOUT)

        val forgeLootCond = project(root)
        val badForgeLoot = forgeLootCond.resolve("src/main/resources/data/signal_lamp/loot_tables/blocks/lamp.json")
        Files.createDirectories(badForgeLoot.parent)
        Files.writeString(badForgeLoot, """{"type":"minecraft:block","pools":[{"forge:conditions":[]}]}""")
        refused(forgeLootCond, LAYOUT)
    }
}
