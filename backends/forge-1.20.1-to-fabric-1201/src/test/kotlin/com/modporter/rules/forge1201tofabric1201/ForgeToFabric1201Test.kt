package com.modporter.rules.forge1201tofabric1201

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PipelineResult
import com.modporter.report.ReportGenerator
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
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.Base64
import java.util.zip.CRC32
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ForgeToFabric1201Test {
    private val route = requireNotNull(MigrationRoutes.get("forge-1.20.1-to-fabric-1.20.1"))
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
            requireNotNull(javaClass.getResourceAsStream("/forge1201/$key")).use { Files.copy(it, target) }
        }
        return path
    }

    private fun snapshot(root: Path) = Files.walk(root).use { stream ->
        stream.toList().associate { path ->
            root.relativize(path) to if (Files.isDirectory(path)) null else Base64.getEncoder().encodeToString(Files.readAllBytes(path))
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

    private fun refusedAt(
        root: Path,
        rule: String,
        expectedFile: String,
        expectedLine: Int,
        expectedReason: String,
        testPass: Pass = pass()
    ) {
        val original = snapshot(root)
        for (write in listOf(false, true)) {
            val result = if (write) testPass.apply(root) else testPass.analyze(root)
            val refusal = result.refusals.singleOrNull()
            assertEquals(rule, refusal?.ruleId, result.toString())
            assertEquals(expectedFile, refusal?.file.toString(), result.toString())
            assertEquals(expectedLine, refusal?.line, result.toString())
            assertEquals(expectedReason, refusal?.reason, result.toString())
            assertFalse(refusal!!.reason in setOf("Failed requirement.", "List has more than one element.", "List is empty."))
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
        contains("gradle.properties", "yarn_mappings=1.20.1+build.10", "loader_version=0.16.10", "fabric_version=0.92.6+1.20.1")
        assertFalse("forge_version" in Files.readString(path.resolve("gradle.properties")))
        val json = Json.parseToJsonElement(Files.readString(path.resolve(JSON))).jsonObject
        assertEquals("signal_lamp", json.getValue("id").jsonPrimitive.content)
        assertEquals("1.2.3", json.getValue("version").jsonPrimitive.content)
        assertEquals("MIT", json.getValue("license").jsonPrimitive.content)
        assertEquals("1.20.1", json.getValue("depends").jsonObject.getValue("minecraft").jsonPrimitive.content)
        val entrypoints = json.getValue("entrypoints").jsonObject
        fun entries(key: String) = entrypoints.getValue(key).jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("org.example.Lamp", "org.example.Hooks"), entries("main"))
        assertEquals(listOf("org.example.Display", "org.example.Keys"), entries("client"))
        contains(lamp, "implements net.fabricmc.api.ModInitializer", "onInitialize()", "Registry.register(",
            "Registries.ITEM", "new net.minecraft.util.Identifier(\"signal_lamp\", \"lamp\")", "return LAMP.get()")
        contains(hooks, "ServerLifecycleEvents.SERVER_STARTED", "ServerTickEvents.END_SERVER_TICK",
            "UseBlockCallback.EVENT", "UseItemCallback.EVENT", "return net.minecraft.util.ActionResult.PASS",
            "TypedActionResult.pass", "CommandRegistrationCallback.EVENT", "CommandManager.literal", "\"e.getEntity()\"")
        contains(keys, "ClientModInitializer", "onInitializeClient()", "KeyBindingHelper.registerKeyBinding(KEY)")
        contains(display, "HudRenderCallback.EVENT", "delta = _mpDelta", "ItemTooltipCallback.EVENT",
            "_mpLines.add(net.minecraft.text.Text.literal", "ClientTickEvents.START_CLIENT_TICK")
    }

    @Test fun blockFactoryAndUnrelatedNames(@TempDir root: Path) {
        val path = project(root)
        path.edit(lamp, "import net.minecraft.world.item.Item;",
            "import net.minecraft.world.level.block.Block;\nimport net.minecraft.world.level.block.state.BlockBehaviour;")
        path.edit(lamp, "new Item(new Item.Properties())", "new Block(BlockBehaviour.Properties.of())")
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
        assertTrue("Registries.BLOCK" in output && "AbstractBlock.Settings.create()" in output &&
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

    @Test fun reportsExactSettingsLocationsAndTypedReasons(@TempDir root: Path) {
        val multiMaven = project(root)
        Files.writeString(multiMaven.resolve("settings.gradle"), """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    maven {
                        name = 'MinecraftForge'
                        url = 'https://maven.minecraftforge.net/'
                    }
                }
            }
            rootProject.name = 'signal-lamp'
        """.trimIndent() + "\n")
        refusedAt(
            multiMaven, GRADLE, "settings.gradle", 6,
            "Expected a single statement in pluginManagement.repositories.maven block, found 2"
        )

        val extraRepo = project(root)
        Files.writeString(extraRepo.resolve("settings.gradle"), """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    maven { url = 'https://maven.minecraftforge.net/' }
                    maven { url = 'https://maven.parchmentmc.org' }
                }
            }
            rootProject.name = 'signal-lamp'
        """.trimIndent() + "\n")
        refusedAt(
            extraRepo, GRADLE, "settings.gradle", 5,
            "Unsupported additional repository in pluginManagement.repositories"
        )

        val fourRepos = project(root)
        Files.writeString(fourRepos.resolve("settings.gradle"), """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    maven { url = 'https://maven.minecraftforge.net/' }
                    maven { url = 'https://repo.spongepowered.org/repository/maven-public/' }
                    mavenCentral()
                }
            }
            rootProject.name = 'signal-lamp'
        """.trimIndent() + "\n")
        refusedAt(
            fourRepos, GRADLE, "settings.gradle", 6,
            "Expected 2 or 3 repositories in pluginManagement.repositories, found 4"
        )

        val extraTop = project(root)
        Files.writeString(extraTop.resolve("settings.gradle"), """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    maven { url = 'https://maven.minecraftforge.net/' }
                }
            }
            plugins {
                id 'org.gradle.toolchains.foojay-resolver-convention' version '0.7.0'
            }
            rootProject.name = 'signal-lamp'
        """.trimIndent() + "\n")
        refusedAt(
            extraTop, GRADLE, "settings.gradle", 7,
            "Unsupported top-level statement in settings.gradle (expected 2 statements, found 3)"
        )

        val blockInsteadOfName = project(root)
        Files.writeString(blockInsteadOfName.resolve("settings.gradle"), """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    maven { url = 'https://maven.minecraftforge.net/' }
                }
            }
            plugins {
                id 'org.gradle.toolchains.foojay-resolver-convention' version '0.7.0'
            }
        """.trimIndent() + "\n")
        refusedAt(
            blockInsteadOfName, GRADLE, "settings.gradle", 7,
            "Expected rootProject.name assignment, found block statement"
        )

        val comment = project(root)
        Files.writeString(comment.resolve("settings.gradle"), """
            pluginManagement {
                repositories {
                    // comment on line 3
                    gradlePluginPortal()
                    maven { url = 'https://maven.minecraftforge.net/' }
                }
            }
            rootProject.name = 'signal-lamp'
        """.trimIndent() + "\n")
        refusedAt(comment, GRADLE, "settings.gradle", 3, "Unsupported Gradle comment")

        val malformed = project(root)
        Files.writeString(malformed.resolve("settings.gradle"), "rootProject.name = 'signal-lamp'\npluginManagement {\n")
        refusedAt(malformed, GRADLE, "settings.gradle", 2, "Malformed Gradle DSL syntax (unclosed block)")

        // Counterexample: valid 3-repository Forge layout (mavenCentral + gradlePluginPortal + Forge maven) succeeds.
        val validThreeRepos = project(root)
        Files.writeString(validThreeRepos.resolve("settings.gradle"), """
            pluginManagement {
                repositories {
                    mavenCentral()
                    gradlePluginPortal()
                    maven { url = 'https://maven.minecraftforge.net' }
                }
            }
            rootProject.name = 'signal-lamp'
        """.trimIndent() + "\n")
        assertEquals(0, pass().apply(validThreeRepos).errorCount)
    }

    @Test fun reportsExactBuildPropertiesAndWrapperLocationsAndReasons(@TempDir root: Path) {
        val extraBuildStmt = project(root)
        Files.writeString(extraBuildStmt.resolve("build.gradle"), "\napply plugin: 'org.spongepowered.mixin'\n",
            StandardOpenOption.APPEND)
        refusedAt(
            extraBuildStmt, GRADLE, "build.gradle", 15,
            "Unsupported top-level statement in build.gradle (expected 6 statements, found 7)"
        )

        val extraDep = project(root)
        extraDep.edit(
            "build.gradle",
            "minecraft \"net.minecraftforge:forge:\${minecraft_version}-\${forge_version}\"",
            "minecraft \"net.minecraftforge:forge:\${minecraft_version}-\${forge_version}\"\n    implementation 'org.example:extra:1.0'"
        )
        refusedAt(
            extraDep, GRADLE, "build.gradle", 13,
            "Expected a single statement in dependencies block, found 2"
        )

        val badForgeVersion = project(root)
        badForgeVersion.edit("gradle.properties", "forge_version=47.4.0", "forge_version=47.2.20")
        refusedAt(badForgeVersion, GRADLE, "gradle.properties", 6, "Expected forge_version=47.4.0")

        val extraProp = project(root)
        Files.writeString(extraProp.resolve("gradle.properties"), "\nmapping_channel=parchment\n",
            StandardOpenOption.APPEND)
        refusedAt(extraProp, GRADLE, "gradle.properties", 8, "Unsupported property mapping_channel in gradle.properties")

        val dupProp = project(root)
        Files.writeString(dupProp.resolve("gradle.properties"), "\nmod_id=second\n", StandardOpenOption.APPEND)
        refusedAt(dupProp, GRADLE, "gradle.properties", 8, "Duplicate property mod_id")

        // Sensitive / arbitrary literal values must never be echoed in refusal diagnostics.
        val badModId = project(root)
        badModId.edit("gradle.properties", "mod_id=signal_lamp", "mod_id=BAD_SECRET_TOKEN_999")
        refusedAt(badModId, GRADLE, "gradle.properties", 2, "Unsupported mod_id property value")

        val badWrapperUrl = project(root)
        badWrapperUrl.edit(WRAPPER, "gradle-8.8-bin.zip", "gradle-8.14-bin.zip")
        refusedAt(
            badWrapperUrl, GRADLE, WRAPPER, 3,
            "Expected Gradle 8.8 distributionUrl in gradle-wrapper.properties"
        )

        val extraWrapperProp = project(root)
        Files.writeString(extraWrapperProp.resolve(WRAPPER), "\ncustomKey=value\n", StandardOpenOption.APPEND)
        refusedAt(
            extraWrapperProp, GRADLE, WRAPPER, 7,
            "Unsupported property customKey in gradle-wrapper.properties"
        )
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

    private fun png(width: Int = 2, type: Int = BufferedImage.TYPE_INT_ARGB): ByteArray {
        val bytes = ByteArrayOutputStream()
        check(ImageIO.write(BufferedImage(width, 2, type), "png", bytes))
        return bytes.toByteArray()
    }

    private fun Path.declareLogo(name: String) = edit(TOML, "[[mods]]", "[[mods]]\nlogoFile = \"$name\"")

    @Test fun keepsExactRootLogoThroughPublication(@TempDir root: Path) {
        for (type in listOf(BufferedImage.TYPE_INT_RGB, BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_BYTE_INDEXED)) {
            val path = project(root)
            val name = "Signal-lamp_2.png"
            path.declareLogo(name)
            val file = Files.write(path.resolve("src/main/resources/$name"), png(type = type))
            val original = snapshot(path)
            val preview = pass().analyze(path)
            assertEquals(original, snapshot(path))
            val result = pass().apply(path)
            assertEquals(0, result.errorCount, result.refusals.toString())
            assertEquals(preview.changes, result.changes)
            assertEquals(original[path.relativize(file)], snapshot(path)[path.relativize(file)])
            val json = Json.parseToJsonElement(Files.readString(path.resolve(JSON))).jsonObject
            assertEquals(name, json.getValue("icon").jsonPrimitive.content)
        }
    }

    @Test fun refusesMissingEscapingDynamicOrUnownedLogos(@TempDir root: Path) {
        for (name in listOf("missing.png", "../logo.png", "/logo.png", "C:/logo.png", "file:logo.png",
            "./logo.png", "assets/signal_lamp/logo.png", "Logo.png", "${'$'}{mod_id}.png", "logo.gif", "logo\\.png", "")) {
            val path = project(root)
            path.declareLogo(name)
            if (name != "missing.png") Files.write(path.resolve("src/main/resources/logo.png"), png())
            refused(path, METADATA)
        }
        for (line in listOf("", "logoFile=\"logo.png\"\nlogoBlur=false", "logoFile=\"logo.png\"\nlogoFile=\"logo.png\"")) {
            val path = project(root)
            Files.write(path.resolve("src/main/resources/logo.png"), png())
            path.edit(TOML, "[[mods]]", "[[mods]]\n$line")
            refused(path, METADATA)
        }
    }

    private fun chunk(type: String, payload: ByteArray): ByteArray {
        val body = type.toByteArray() + payload
        val crc = CRC32().apply { update(body) }.value.toInt()
        return ByteBuffer.allocate(payload.size + 12).putInt(payload.size).put(body).putInt(crc).array()
    }

    @Test fun acceptsOnlyMatchingSrgbGammaBeforePalette(@TempDir root: Path) {
        val good = png(type = BufferedImage.TYPE_BYTE_INDEXED)
        val srgb = chunk("sRGB", byteArrayOf(0))
        fun gamma(value: Int) = chunk("gAMA", ByteBuffer.allocate(4).putInt(value).array())
        fun withChunks(extra: ByteArray) = good.copyOfRange(0, 33) + extra + good.copyOfRange(33, good.size)
        val path = project(root)
        path.declareLogo("icon.png")
        val file = path.resolve("src/main/resources/icon.png")
        for (bad in listOf(gamma(45455), srgb + gamma(0), srgb + gamma(45454), srgb + gamma(45455) + gamma(45455))) {
            Files.write(file, withChunks(bad))
            refused(path, LAYOUT)
        }
        val bytes = withChunks(srgb + gamma(45455))
        Files.write(file, bytes)
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue(bytes.contentEquals(Files.readAllBytes(file)))
    }

    @Test fun refusesAnimatedDamagedOrNonSquareLogos(@TempDir root: Path) {
        val good = png()
        val corrupt = good.clone().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        val animated = listOf("acTL", "fcTL", "fdAT").map {
            good.copyOfRange(0, 33) + chunk(it, ByteBuffer.allocate(8).putInt(2).putInt(0).array()) +
                good.copyOfRange(33, good.size)
        }
        for (bytes in animated + listOf(png(3), corrupt, good.copyOf(33), good + 0.toByte(), "GIF89a".toByteArray())) {
            val path = project(root)
            path.declareLogo("logo.png")
            Files.write(path.resolve("src/main/resources/logo.png"), bytes)
            refused(path, LAYOUT)
        }
    }

    @Test fun refusesExtraLogoSidecarAndIndirectLogo(@TempDir root: Path) {
        for (extra in listOf("other.png", "logo.png.mcmeta", "logo.mixins.json")) {
            val path = project(root)
            path.declareLogo("logo.png")
            Files.write(path.resolve("src/main/resources/logo.png"), png())
            Files.write(path.resolve("src/main/resources/$extra"), png())
            refused(path, LAYOUT)
        }
        val path = project(root)
        path.declareLogo("logo.png")
        val external = Files.write(root.resolve("external.png"), png())
        Files.createSymbolicLink(path.resolve("src/main/resources/logo.png"), external)
        refused(path, LAYOUT)
        assertTrue(Files.readAllBytes(external).contentEquals(png()))
    }

    @Test fun rollsBackWhenLogoChangesDuringPublication(@TempDir root: Path) {
        val path = project(root)
        path.declareLogo("logo.png")
        val file = Files.write(path.resolve("src/main/resources/logo.png"), png())
        val before = snapshot(path)
        val replacement = png(type = BufferedImage.TYPE_INT_RGB)
        val pipeline = ForgeToFabricPass(context, sdk) { if (it == TOML) Files.write(file, replacement) }
        assertFailsWith<IOException> { pipeline.apply(path) }
        assertEquals(before + (path.relativize(file) to Base64.getEncoder().encodeToString(replacement)), snapshot(path))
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

    private fun ordinary(root: Path, extra: String = "", body: String = "count++;"): Path {
        val path = project(root)
        Files.writeString(path.resolve(lamp), """
            package org.example;
            import net.minecraftforge.fml.common.Mod;
            @Mod(Lamp.ID)
            public class Lamp {
                public static final String ID = "signal_lamp";
                static int count;
                public Lamp() { $body }
                static Lamp again() { return new Lamp(); }
                $extra
            }
        """.trimIndent())
        return path
    }

    @Test fun rejectsInitializerOverloadsIncludingSubclassesAndClient(@TempDir root: Path) {
        val overload = "static void onInitialize(Object... args) { count++; }"
        refused(ordinary(root, overload, "onInitialize();"), JavaMigration.API)
        val child = ordinary(root)
        Files.writeString(child.resolve(java + "Child.java"),
            "package org.example; class Child extends Lamp { $overload void init() { onInitialize(); } }")
        refused(child, JavaMigration.API)
        val client = project(root)
        client.edit(display, "private static int frames;", """
            private static int frames;
            static void onInitializeClient(Object... args) { frames++; }
            void init() { onInitializeClient(); }
        """.trimIndent())
        refused(client, JavaMigration.API)
        val unrelated = ordinary(root)
        Files.writeString(unrelated.resolve(java + "Other.java"),
            "package org.example; class Other { void onInitialize(Object... args) {} }")
        assertEquals(0, pass().apply(unrelated).errorCount)
    }

    @Test fun preservesOrdinaryConstructorAndEmitsEmptyShell(@TempDir root: Path) {
        val path = ordinary(root)
        val result = pass().apply(path)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val text = Files.readString(path.resolve(lamp))
        assertTrue("public Lamp() { count++; }" in text && "return new Lamp();" in text)
        assertTrue(Regex("""void onInitialize\(\) \{\s*}""").containsMatchIn(text))
        assertTrue(result.changes.none { it.ruleId == JavaMigration.REGISTRY })
    }

    @Test fun rejectsComputedNamespaceAndEnumReceivers(@TempDir root: Path) {
        val registry = project(root)
        registry.edit(lamp, "public Lamp()", "static Lamp touch() { throw new Error(); } public Lamp()")
        registry.edit(lamp, "ForgeRegistries.ITEMS, ID", "ForgeRegistries.ITEMS, touch().ID")
        refused(registry, JavaMigration.REGISTRY)
        val tick = project(root)
        tick.edit(hooks, "private static int ticks;", """
            private static int ticks;
            static TickEvent.Phase touch() { ticks++; return null; }
        """.trimIndent())
        tick.edit(hooks, "TickEvent.Phase.END", "touch().END")
        refused(tick, JavaMigration.SCOPE)
        val qualified = project(root)
        qualified.edit(lamp, "ForgeRegistries.ITEMS, ID", "ForgeRegistries.ITEMS, org.example.Lamp.ID")
        assertEquals(0, pass().apply(qualified).errorCount)
    }

    @Test fun refusesRebindingOfRemovedListenersAcrossCompilationUnits(@TempDir root: Path) {
        for (use in listOf("void use() { Hooks.started(null); }",
            "java.util.function.Consumer<net.minecraftforge.event.server.ServerStartedEvent> use = Hooks::started;")) {
            val path = project(root)
            path.edit(hooks, "private static int ticks;", "static void started(Object o) {} private static int ticks;")
            Files.writeString(path.resolve(java + "Earlier.java"), "package org.example; class Earlier { $use }")
            refused(path, JavaMigration.SCOPE)
            val refusal = pass().analyze(path).refusals.single()
            assertEquals(java + "Earlier.java", refusal.file.toString())
            assertTrue("removed subscriber" in refusal.reason)
        }
        val local = project(root)
        local.edit(hooks, "private static int ticks;",
            "static void started(Object o) {} static void use() { started(null); } private static int ticks;")
        refused(local, JavaMigration.SCOPE)
        local.edit(hooks, "started(null)", "started(new Object())")
        assertEquals(0, pass().apply(local).errorCount)
    }

    @Test fun staticSubscribersCannotAcquireInstanceEffects(@TempDir root: Path) {
        for (member in listOf("{ ticks++; }", "int count = ++ticks;")) {
            val path = project(root)
            path.edit(hooks, "private static int ticks;", "private static int ticks; $member")
            refused(path, JavaMigration.API)
        }
        val path = project(root)
        path.edit(hooks, "private static int ticks;", "private static int ticks; static { ticks++; }")
        assertEquals(0, pass().apply(path).errorCount)
    }

    @Test fun locksAllFourteenLegacyRuleIds() {
        val ids = setOf("layout", "sdk", "gradle", "metadata", "entrypoint", "scope", "registry", "lifecycle",
            "tick", "interaction", "command", "keybinding", "render", "tooltip").map { "forge2fabric.$it" }.toSet()
        assertEquals(14, ids.size)
        assertEquals(ids, pass().registeredRuleIds)
    }

    @Test fun reportsOrderedSourceEditsPerHandlerAndHandle(@TempDir root: Path) {
        val path = project(root)
        path.edit(lamp, "public Lamp()", """
            public static final RegistryObject<Item> OTHER = ITEMS.register("other", () -> new Item(new Item.Properties()));
            public Lamp()
        """.trimIndent())
        val sources = listOf(display, hooks, keys, lamp).associateWith { Files.readString(path.resolve(it)) }
        val result = JavaMigration.migrate(sources, "signal_lamp", listOf(sdk.source) + sdk.sourceClasspath,
            listOf(sdk.target) + sdk.targetClasspath)
        for ((file, edits) in result.edits().groupBy { it.path() }) {
            val original = sources.getValue(file)
            var cursor = 0
            val rebuilt = buildString {
                for (edit in edits) {
                    assertTrue(edit.start() >= cursor)
                    assertEquals(original.substring(edit.start(), edit.end()), edit.before())
                    assertEquals(original.substring(0, edit.start()).count { it == '\n' } + 1, edit.line())
                    append(original.substring(cursor, edit.start())).append(edit.after())
                    cursor = edit.end()
                }
                append(original.substring(cursor))
            }
            assertEquals(result.sources().getValue(file), rebuilt)
        }
        val applied = pass().apply(path)
        assertEquals(result.matches(), applied.acceptedMatches)
        val counts = applied.ruleOutcomes().associateBy { it.ruleId }
        assertEquals(4, counts.getValue(JavaMigration.API).accepted)
        assertEquals(2, counts.getValue(JavaMigration.REGISTRY).accepted)
        assertEquals(2, counts.getValue(SubscriberPass.INTERACTION).accepted)
        assertEquals(2, counts.getValue(SubscriberPass.TICK).accepted)
        val javaChanges = applied.changes.filter { it.file.toString().endsWith(".java") }
        assertEquals(result.edits().map { it.rule() to it.line() }, javaChanges.map { it.ruleId to it.line })
        assertTrue(javaChanges.filter { it.ruleId == JavaMigration.API }.none { ".register(" in it.after })
        assertTrue(javaChanges.any { it.ruleId == SubscriberPass.TICK && "void tick(" in it.before && it.line > 1 })
        assertEquals(2, javaChanges.count { it.ruleId == JavaMigration.REGISTRY && "Registry.register(" in it.after })
    }

    @Test fun rejectsSpoofedGroovyScopesAndRechecksRenderedScripts(@TempDir root: Path) {
        for ((from, to) in listOf("dependencies {" to "dependencies { ignored ->",
            "minecraft {" to "project.minecraft {", "mod_version" to "mod_group_id",
            "id 'java-library'" to "/* id 'java-library' */", "minecraft_version}" to "minecraft_version.toString()}",
            "mappings channel" to "mappings; channel")) {
            val path = project(root)
            path.edit("build.gradle", from, to)
            refused(path, GRADLE)
        }
        val path = project(root)
        val build = ForgeGradlePass.plan(ProjectInventory.inspect(path).inputs, context)
        val settings = build.files.getValue("settings.gradle")
        val script = build.files.getValue("build.gradle")
        for ((s, b) in listOf(settings + "\ninclude ':other'" to script,
            settings to script.replace("modImplementation", "implementation"),
            settings to script.replace("fabric-loom", "other-plugin"), settings to "$script\n}")) {
            assertFailsWith<IllegalArgumentException> { ForgeGradlePass.verifyRendered(s, b, "signal-lamp", true) }
        }
    }

    @Test fun reportsAreRelativeAndIdenticalAcrossDisjointRoots(@TempDir root: Path) {
        fun reports(dirname: String, bad: Boolean): List<String> {
            val folder = Files.createDirectories(root.resolve(dirname))
            val project = project(folder)
            if (bad) project.edit(hooks, "last = e.getEntity();", "last = e;")
            val result = pass().apply(project)
            assertEquals(if (bad) 1 else 0, result.errorCount)
            for (file in result.changes.map { it.file } + result.refusals.map { it.file }) {
                assertFalse(file.isAbsolute || '\\' in file.toString())
            }
            val pipeline = PipelineResult(listOf(result), false, migrationContext = context)
            val generator = ReportGenerator()
            generator.generateRuleReport(pipeline, folder.resolve("report.json"))
            generator.generate(pipeline, folder.resolve("report.md"))
            return listOf("report.json", "report.md").map {
                val text = Files.readString(folder.resolve(it))
                assertFalse(dirname in text || root.toString() in text)
                if (bad) assertTrue(hooks in text)
                text
            }
        }
        for (bad in listOf(false, true)) {
            assertEquals(reports("private-first-$bad", bad), reports("private-second-$bad", bad))
        }
        val path = project(root)
        path.edit(TOML, "modId=\"forge\"", "modId=\"/private/sdk/missing\"")
        val refusal = pass().apply(path).refusals.single()
        assertFalse("/private" in refusal.reason)
    }

    private val recipe = "src/main/resources/data/sample/recipes/test.json"

    @Test fun conditionalAndAmbiguousResourcesAreAtomicRefusals(@TempDir root: Path) {
        for (json in listOf("""{"fabric:load_conditions":[]}""", """{"nested":[{"conditions":[]}]}""",
            """{"cond\u0069tions":[]}""", """{"outer":{"conditions":[]},"outer":{}}""", """{"unfinished":""")) {
            val path = project(root)
            Files.createDirectories(path.resolve(recipe).parent)
            Files.writeString(path.resolve(recipe), json)
            refused(path, LAYOUT)
        }
        val path = project(root)
        Files.createDirectories(path.resolve(recipe).parent)
        Files.writeString(path.resolve(recipe), """{"text":"conditions","part":[{"type":"plain"}]}""")
        assertEquals(0, pass().apply(path).errorCount)
    }

    @Test fun competingDescriptorAndUnpublishedSourceAreNeverOverwritten(@TempDir root: Path) {
        for (key in listOf(JSON, lamp)) {
            val path = project(root)
            val expected = snapshot(path).toMutableMap()
            val pipeline = ForgeToFabricPass(context, sdk) {
                if (it == key) Files.writeString(path.resolve(key), "foreign save")
            }
            assertFailsWith<IOException> { pipeline.apply(path) }
            expected[Path.of(key)] = Base64.getEncoder().encodeToString("foreign save".toByteArray())
            assertEquals(expected, snapshot(path))
        }
    }

    @Test fun verifiesTomlIdentityAndBytesAtRetirement(@TempDir root: Path) {
        for (sameBytes in listOf(false, true)) {
            val path = project(root)
            val toml = path.resolve(TOML)
            val expected = snapshot(path).toMutableMap()
            val replacement = if (sameBytes) Files.readString(toml) else "edited in place"
            var identity: Any? = null
            val pipeline = ForgeToFabricPass(context, sdk) {
                if (it == TOML) {
                    if (sameBytes) Files.move(toml, root.resolve("saved.toml"))
                    Files.writeString(toml, replacement)
                    identity = Files.readAttributes(toml, BasicFileAttributes::class.java).fileKey()
                }
            }
            assertFailsWith<IOException> { pipeline.apply(path) }
            assertEquals(identity, Files.readAttributes(toml, BasicFileAttributes::class.java).fileKey())
            expected[Path.of(TOML)] = Base64.getEncoder().encodeToString(replacement.toByteArray())
            assertEquals(expected, snapshot(path))
        }
    }

    @Test fun rollbackPreservesReplacedAndEditedOutputs(@TempDir root: Path) {
        for (key in listOf(JSON, hooks)) {
            val path = project(root)
            val expected = snapshot(path).toMutableMap()
            val pipeline = ForgeToFabricPass(context, sdk) {
                if (it == TOML) {
                    val published = path.resolve(key)
                    if (key == JSON) Files.move(published, root.resolve("previous.json"))
                    Files.writeString(published, "editor saved")
                    throw IOException("injected late failure")
                }
            }
            val failure = assertFailsWith<IOException> { pipeline.apply(path) }
            if (key == hooks) {
                val journal = journal(path)
                val backup = Files.list(journal).use { it.toList().single() }
                assertTrue(journal.fileName.toString() in failure.message.orEmpty())
                assertTrue(failure.suppressed.isNotEmpty())
                expected[path.relativize(journal)] = null
                expected[path.relativize(backup)] = expected.getValue(Path.of(key))
            }
            expected[Path.of(key)] = Base64.getEncoder().encodeToString("editor saved".toByteArray())
            assertEquals(expected, snapshot(path))
        }
    }

    private fun journal(path: Path) = Files.list(path).use { files ->
        files.toList().single { it.fileName.toString().startsWith(".modporter-") }
    }

    @Test fun occupiedBackupLeavesBothFilesUntouched(@TempDir root: Path) {
        val path = project(root)
        val before = ProjectInventory.inspect(path)
        val publication = ProjectPublication(path, before) { key ->
            if (key == hooks) Files.writeString(journal(path).resolve("original-0"), "foreign backup")
        }
        val failure = assertFailsWith<IOException> { publication.publish(mapOf(hooks to "new")) {} }
        assertTrue(failure.suppressed.isNotEmpty())
        assertEquals("foreign backup", Files.readString(journal(path).resolve("original-0")))
        assertEquals(before, ProjectInventory.inspect(path, journal(path)))
    }

    @Test fun occupiedWithdrawalPreservesOutputAndBackup(@TempDir root: Path) {
        val path = project(root)
        val before = ProjectInventory.inspect(path)
        val publication = ProjectPublication(path, before) { key ->
            if (key == TOML) {
                Files.writeString(journal(path).resolve("withdrawn-0"), "foreign quarantine")
                throw IOException("abort")
            }
        }
        val failure = assertFailsWith<IOException> { publication.publish(mapOf(hooks to "new")) {} }
        assertTrue(failure.suppressed.isNotEmpty())
        assertEquals("foreign quarantine", Files.readString(journal(path).resolve("withdrawn-0")))
        assertEquals(before.inputs.getValue(hooks), Files.readString(journal(path).resolve("original-0")))
        assertEquals("new", Files.readString(path.resolve(hooks)))
    }

    @Test fun rollbackRejectsModifiedAndSameByteReplacedBackups(@TempDir root: Path) {
        for (swap in listOf(false, true)) {
            val path = project(root)
            val original = Files.readString(path.resolve(hooks))
            lateinit var backup: Path
            val pipeline = ForgeToFabricPass(context, sdk) {
                if (it == TOML) {
                    backup = Files.list(journal(path)).use { files -> files.toList().single { p -> Files.readString(p) == original } }
                    if (swap) Files.move(backup, root.resolve("displaced"))
                    Files.writeString(backup, if (swap) original else "modified recovery")
                    throw IOException("abort")
                }
            }
            val failure = assertFailsWith<IOException> { pipeline.apply(path) }
            assertTrue(failure.suppressed.isNotEmpty())
            assertTrue(Files.exists(backup))
            assertTrue("onInitialize" in Files.readString(path.resolve(hooks)))
        }
    }

    @Test fun replacementJournalIsNeverUsedOrRemoved(@TempDir root: Path) {
        val path = project(root)
        val saved = root.resolve("saved")
        val pipeline = ForgeToFabricPass(context, sdk) {
            if (it == TOML) {
                val dir = journal(path)
                Files.move(dir, saved)
                Files.createDirectory(dir)
                throw IOException("abort")
            }
        }
        assertTrue(assertFailsWith<IOException> { pipeline.apply(path) }.suppressed.isNotEmpty())
        assertTrue(Files.isDirectory(journal(path)))
        assertTrue(Files.list(saved).use { it.findAny().isPresent })
    }

    @Test fun cleanupFailureIsACommittedWarning(@TempDir root: Path) {
        val path = project(root)
        val migration = ForgeToFabricPass(context, sdk, beforeCleanup = { throw IOException("busy") })
        val preview = migration.analyze(path)
        val result = migration.apply(path)
        assertEquals(0, result.errorCount)
        assertEquals(preview.changes, result.changes)
        assertTrue(journal(path).fileName.toString() in result.notes.single().text)
        assertTrue(Files.exists(path.resolve(JSON)) && Files.notExists(path.resolve(TOML)))
    }

    @Test fun onlyDirectHandleReadsSurviveAcrossFiles(@TempDir root: Path) {
        for (value in listOf("Lamp.LAMP", "java.util.List.of(Lamp.LAMP)", "Lamp.LAMP == null",
                "(java.util.function.Supplier<Object>) Lamp.LAMP::get", "Lamp.LAMP.get()")) {
            val path = project(root)
            Files.writeString(path.resolve(java + "Helper.java"),
                "package org.example; class Helper { Object expose() { return $value; } }")
            if (value.endsWith(".get()")) assertEquals(0, pass().apply(path).errorCount)
            else refused(path, JavaMigration.REGISTRY)
        }
        val path = project(root)
        path.edit(lamp, "Item item()", "Object item()")
        path.edit(lamp, "return LAMP.get()", "return LAMP")
        refused(path, JavaMigration.REGISTRY)
    }

    @Test fun rechecksEntireInventoryBeforeRetiringToml(@TempDir root: Path) {
        for (key in listOf(recipe, "src/main/resources/extra.mixins.json", "notes.txt")) {
            val path = project(root)
            Files.createDirectories(path.resolve(key).parent)
            if (key == recipe) Files.writeString(path.resolve(key), "{}")
            val expected = snapshot(path).toMutableMap()
            val value = if (key == recipe) """{"conditions":[]}""" else "new file"
            val pipeline = ForgeToFabricPass(context, sdk) {
                if (it == TOML) Files.writeString(path.resolve(key), value)
            }
            assertFailsWith<IOException> { pipeline.apply(path) }
            expected[Path.of(key)] = Base64.getEncoder().encodeToString(value.toByteArray())
            assertEquals(expected, snapshot(path))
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
    @Test fun missingAndAmbiguousNamesNeverPublish(@TempDir root: Path) {
        val path = project(root)
        for ((index, edit) in listOf<(String) -> String>(
            { it.replace("literal\tliteral", "other\tother") },
            { it + "\nc\tnet/minecraft/item/Item\tnet/minecraft/world/item/Item" },
            { it.replace("yarn\tmojang", "mojang\tyarn") }
        ).withIndex()) {
            val altered = FixtureSdks.create(root.resolve("bad-$index"), context, mappingEdit = edit)
            refused(path, SDK, pass(altered))
        }
    }

    @Test fun indirectInputsAndUnownedClosuresVetoPublication(@TempDir root: Path) {
        val path = project(root)
        Files.createLink(path.resolve("alias.txt"), path.resolve(lamp))
        refused(path, LAYOUT)
        val other = project(root)
        other.edit("build.gradle", "dependencies {", "dependencies { ignored ->")
        refused(other, GRADLE)
    }

    @Test fun rollbackAfterLastJavaWriteRestoresAllBytes(@TempDir root: Path) {
        val path = project(root)
        val before = snapshot(path)
        val migration = ForgeToFabricPass(context, sdk) { if (it == JSON) throw IOException("injected") }
        assertFailsWith<IOException> { migration.apply(path) }
        assertEquals(before, snapshot(path))
    }
}
