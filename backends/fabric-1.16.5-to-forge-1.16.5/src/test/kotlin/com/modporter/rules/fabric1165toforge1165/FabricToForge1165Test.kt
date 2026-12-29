package com.modporter.rules.fabric1165toforge1165

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PipelineResult
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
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
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FabricToForge1165Test {
    @TempDir lateinit var temp: Path

    private val route = requireNotNull(MigrationRoutes.get("fabric-1.16.5-to-forge-1.16.5"))
    private val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
        allowExperimental = true)
    private val main = "src/main/java/org/example/Bootstrap.java"
    private val bridge = "src/main/java/org/example/BootstrapForgeEntry.java"
    private val client = "src/main/java/org/example/ClientHooks.java"
    private val json = "src/main/resources/fabric.mod.json"
    private val toml = "src/main/resources/META-INF/mods.toml"
    private val pack = "src/main/resources/pack.mcmeta"
    private val wrapper = "gradle/wrapper/gradle-wrapper.properties"

    private fun pass(): Pass = RulePacks.create(route.rulePacks.single(), context, PipelineOptions()).single()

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
            assertEquals("f2f.1165.$rule", result.refusals.single().ruleId, result.refusals.toString())
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty() && result.fallbacks.isEmpty())
            assertTrue(result.skipped.isEmpty() && result.errors.isEmpty())
        }
    }

    @Test fun registeredProviderPreviewsAndAppliesOneCompletePlan() {
        assertEquals(RouteStatus.EXPERIMENTAL, route.status)
        assertEquals("fabric@1.16.5", route.from)
        assertEquals("forge@1.16.5", route.to)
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
        assertEquals(migration.registeredRuleIds - setOf("f2f.1165.scope", "f2f.1165.layout"),
            result.changes.map { it.ruleId }.toSet())
        val build = root.read("build.gradle")
        assertTrue("net.minecraftforge.gradle" in build && "net.minecraftforge:forge:" in build)
        assertTrue("20210309-1.16.5" in build && "6.0.54" in build && "JavaLanguageVersion.of(8)" in build && "reobfJar" in build && "fabric" !in build)
        assertTrue("maven.minecraftforge.net" in root.read("settings.gradle"))
        val props = root.read("gradle.properties")
        assertTrue("forge_version=36.2.42" in props && "mod_version=1.2.3" in props && "org.gradle.parallel=false" in props)
        assertFalse("loader_version" in props || "fabric_version" in props || "yarn_mappings" in props)
        assertTrue("gradle-8.4-all.zip" in root.read(wrapper))
        assertTrue("distributionSha256Sum=f2b9ed0faf8472cbe469255ae6c86eddb77076c75191741b4a462f33128dd419" in root.read(wrapper))
        assertFalse(Files.exists(root.resolve(json)))
        val descriptor = root.read(toml)
        assertTrue("displayName=\"Route Fixture\"" in descriptor)
        assertTrue("version=\"1.2.3\"" in descriptor && "license=\"MIT\"" in descriptor)
        assertEquals(2, descriptor.lines().count { it == "mandatory=true" })
        assertTrue("versionRange=\"[1.16.5]\"" in descriptor && "versionRange=\"[36.2.42,37)\"" in descriptor)
        val mcmeta = Json.parseToJsonElement(root.read(pack)).jsonObject.getValue("pack").jsonObject
        assertEquals("6", mcmeta.getValue("pack_format").jsonPrimitive.content)
        assertEquals("Route Fixture", mcmeta.getValue("description").jsonPrimitive.content)
    }

    @Test fun escapedMetadataRequiresLiteralResourcesAndIsEncodedInBothFormats() {
        val root = project()
        root.change(json, "Route Fixture", "Route \\\"Fixture\\\"")
        refuse(root, "metadata")
        root.put("build.gradle", root.read("build.gradle").substringBefore("processResources"))
        root.change(json, "\${version}", "1.2.3")
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue("displayName=\"Route \\\"Fixture\\\"\"" in root.read(toml))
        val mcmeta = Json.parseToJsonElement(root.read(pack)).jsonObject.getValue("pack").jsonObject
        assertEquals("Route \"Fixture\"", mcmeta.getValue("description").jsonPrimitive.content)
    }

    @Test fun commonAndClientUseThe1165RegistriesBusesAndPayloadDirections() {
        val root = project()
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val common = root.read(main)
        val hooks = root.read(client)
        for (text in listOf(common, hooks)) {
            assertFalse("net.fabricmc" in text || "var " in text || "PacketByteBuf" in text)
        }
        assertTrue("@net.minecraftforge.fml.common.Mod(\"route_fixture\")" in root.read(bridge))
        assertTrue("new Bootstrap().onInitialize();" in root.read(bridge))
        assertFalse("public Bootstrap()" in common || "@net.minecraftforge.fml.common.Mod(" in common)
        assertTrue("getModEventBus().addGenericListener(net.minecraft.item.Item.class" in common)
        assertTrue("RegistryEvent.Register<net.minecraft.item.Item>" in common)
        assertTrue("mpEvent.getRegistry().register(mpItem.setRegistryName(mpKey))" in common)
        assertTrue("new net.minecraft.item.ItemGroup(\"route_fixture.tokens\")" in common)
        assertTrue("createIcon()" in common && "net.minecraft.item.Items.DIAMOND" in common)
        assertTrue("new net.minecraft.item.Item.Properties().group(GROUP)" in common)
        assertTrue("MinecraftForge.EVENT_BUS.addListener" in common && "FMLServerStartedEvent" in common)
        assertTrue("ServerTickEvent" in common && "Phase.END" in common && "mpEvent.getServer()" in common)
        assertTrue("net.minecraft.client." !in common && "net.minecraft.entity.player.ServerPlayerEntity" in common)
        assertTrue("Unpooled.buffer()" in common && "mpPlayer.connection.sendPacket(" in common)
        assertTrue("new net.minecraft.network.play.server.SCustomPayloadPlayPacket(mpChannel, mpData)" in common)
        assertTrue("Dist.CLIENT" in hooks && "EventBusSubscriber.Bus.MOD" in hooks && "FMLClientSetupEvent" in hooks)
        assertTrue("enqueueWork(() -> new ClientHooks().onInitializeClient())" in hooks)
        assertTrue("ClientTickEvent" in hooks && "Phase.START" in hooks && "Minecraft.getInstance()" in hooks)
        assertTrue("ItemTooltipEvent" in hooks && "getToolTip().add(new net.minecraft.util.text.StringTextComponent" in hooks)
        assertTrue("ClientRegistry.registerKeyBinding(new net.minecraft.client.settings.KeyBinding(\"key.route_fixture.action\", 71, \"key.categories.misc\"))" in hooks)
        assertTrue("getConnection().sendPacket(new net.minecraft.network.play.client.CCustomPayloadPacket(mpChannel, mpData))" in hooks)
        for (body in listOf("frames++", "ticks++", "Extra line", "System.out.println(server)", "Items.DIAMOND")) {
            assertEquals(1, Regex(Regex.escape(body)).findAll(common + hooks).count(), body)
        }
    }

    @Test fun onlyTheDedicatedForgeEntryInvokesTheCommonInitializer() {
        val root = project()
        root.change(main, "public final class Bootstrap", "public class Bootstrap")
        val other = "src/main/java/org/example/Other.java"
        val helper = """
            package org.example;
            class Other extends Bootstrap {
                Bootstrap create() { return new Bootstrap(); }
            }
        """.trimIndent()
        root.put(other, helper)
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(helper, root.read(other))
        val common = root.read(main)
        assertFalse("Bootstrap()" in common || "onInitialize();" in common || "@net.minecraftforge.fml.common.Mod(" in common)
        val entry = root.read(bridge)
        assertTrue("public final class BootstrapForgeEntry" in entry && "public BootstrapForgeEntry()" in entry)
        assertEquals(1, entry.lines().count { it.trim() == "new Bootstrap().onInitialize();" })
        assertEquals(1, common.lines().count { "ServerTickEvent" in it })
        assertEquals("f2f.1165.entrypoint", result.changes.single { it.file.toString() == bridge }.ruleId)

        val collision = project()
        collision.put(bridge, "package org.example; public class BootstrapForgeEntry {}")
        refuse(collision, "entrypoint")
        val hidden = project()
        hidden.put(other, "package org.example; class BootstrapForgeEntry {}")
        refuse(hidden, "entrypoint")
    }

    @Test fun verifiedSingularKeyOwnerConvertsAndDisputedOrUnprovenFormsRefuse() {
        val plural = project()
        plural.change(client, "import net.minecraft.client.option.KeyBinding;", "import net.minecraft.client.options.KeyBinding;")
        refuse(plural, "keybind")
        assertTrue("net.minecraft.client.option.KeyBinding" in pass().analyze(plural).refusals.single().reason)

        val serverSide = project()
        serverSide.change(main, "package org.example;", """
            package org.example;
            import net.minecraft.client.option.KeyBinding;
            import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
        """.trimIndent())
        refuse(serverSide, "keybind")

        for (badCall in listOf(
            """KeyBindingHelper.registerKeyBinding(new KeyBinding("", 71, "key.categories.misc"));""",
            """KeyBindingHelper.registerKeyBinding(new KeyBinding("key.route_fixture.action", -1, "key.categories.misc"));""",
            """KeyBindingHelper.registerKeyBinding(new KeyBinding("key.route_fixture.action", 71, " "));""",
            """KeyBindingHelper.registerKeyBinding(new KeyBinding(keyName(), 71, "key.categories.misc"));""",
            """KeyBindingHelper.getBoundKeyOf(new KeyBinding("key.route_fixture.action", 71, "key.categories.misc"));""",
        )) {
            val bad = project()
            bad.change(client,
                """KeyBindingHelper.registerKeyBinding(new KeyBinding("key.route_fixture.action", 71, "key.categories.misc"));""",
                badCall)
            refuse(bad, "keybind")
        }
    }

    @Test fun conditionalOrUnreadableDataCannotSurviveLoaderRetirement() {
        val recipe = "src/main/resources/data/example/recipes/conditional.json"
        for (data in listOf(
            """{"type":"minecraft:crafting_shapeless","fabric:load_conditions":[{"condition":"fabric:all_mods_loaded"}]}""",
            """{"conditions":[{"type":"forge:mod_loaded","modid":"example"}]}""",
            """{"type":"forge:conditional","recipes":[]}""",
            """{"entries":[{"forge:conditions":[]}]}""",
            """{"fabric:\u006coad_conditions":[]}""",
            """{"x":{},"x":{}}""", """{"type":""", """{} {}""",
        )) {
            val root = project()
            root.put(recipe, data)
            refuse(root, "layout")
            assertEquals(recipe, pass().analyze(root).refusals.single().file.toString())
        }
        val root = project()
        val data = """{"type":"minecraft:crafting_shapeless","group":"fabric:load_conditions","ingredients":[]}"""
        root.put(recipe, data)
        assertEquals(0, pass().apply(root).errorCount)
        assertEquals(data, root.read(recipe))
    }

    @Test fun reportsAreStableAcrossDisjointRootsAndCopyPreviews() {
        fun render(result: PipelineResult): Pair<String, String> {
            val output = Files.createTempDirectory(temp, "report-")
            val generator = ReportGenerator()
            // Markdown lists file paths for medium/low changes only. Exercise that rendering too.
            generator.generate(result.copy(passResults = result.passResults.map { pass ->
                pass.copy(changes = pass.changes.map { it.copy(confidence = Confidence.MEDIUM) })
            }), output.resolve("report.md"))
            generator.generateRuleReport(result, output.resolve("rules.json"))
            return output.read("report.md") to output.read("rules.json")
        }
        for (dry in listOf(false, true)) {
            for (bad in listOf(false, true)) {
                val reports = List(2) {
                    val root = project()
                    val host = root.toString().replace('\\', '/')
                    if (bad) root.change(json, "\"license\":", "\"$host\":")
                    else root.change(json, "Route Fixture", host)
                    val result = MigrationEngine.run(root, context, PipelineOptions(), dryRun = dry)
                    val step = result.passResults.single()
                    val (markdown, structured) = render(result)
                    assertTrue("Gradle (platform profile): 6.8.3" in markdown)
                    for (text in listOf(markdown, structured)) {
                        assertFalse(root.fileName.toString() in text || "modporter-preview-" in text)
                        assertFalse(temp.toString().replace('\\', '/') in text)
                    }
                    if (bad) {
                        assertFalse("Generated project:" in markdown)
                        val refusal = step.refusals.single()
                        assertEquals(json, refusal.file.toString())
                        assertTrue("$json:1" in markdown)
                        val pass = Json.parseToJsonElement(structured).jsonObject.getValue("passes").jsonArray.single().jsonObject
                        val report = pass.getValue("refusals").jsonArray.single().jsonObject
                        assertEquals(json, report.getValue("file").jsonPrimitive.content)
                    } else {
                        assertEquals(0, result.totalErrors)
                        val toolchain = step.notes.single { it.section == "Build toolchain" }.text
                        assertTrue("Generated project: Gradle 8.4 / ForgeGradle 6.0.54" in toolchain)
                        assertTrue("Shared native profile: Gradle 6.8.3 / ForgeGradle 4.1.+" in toolchain)
                        assertTrue(toolchain in markdown && toolchain in route.note)
                        assertTrue(step.changes.all { !it.file.isAbsolute && '\\' !in it.file.toString() })
                        assertTrue("$main:" in markdown && "$bridge:" in markdown)
                    }
                    markdown to structured
                }
                assertEquals(reports.first(), reports.last())
            }
        }
    }

    @Test fun preflightCannotCreateALockOrAnyDestination() {
        val root = project()
        val lock = root.resolve(".modporter-fabric1165.lock")
        val output = root.resolve(toml)
        Files.setLastModifiedTime(root, FileTime.fromMillis(1000000000000L))
        val before = tree(root)
        val failed = assertFailsWith<IllegalArgumentException> {
            Publication().commit(root, emptyMap(), mapOf(output to "new"), verify = {
                assertTrue(Files.notExists(lock) && Files.notExists(output.parent))
                throw IllegalArgumentException("stale input")
            }, verifyPublishedLayout = { error("published") })
        }
        assertEquals("stale input", failed.message)
        assertEquals(before, tree(root))

        // Even a later occupied parent must be rejected before creating the earlier one.
        val invalid = root.resolve("build.gradle/child")
        assertFailsWith<IllegalArgumentException> {
            Publication().commit(root, emptyMap(), linkedMapOf(output to "new", invalid to "bad"),
                verify = {}, verifyPublishedLayout = { error("published") })
        }
        assertEquals(before, tree(root))
    }

    @Test fun failedRecheckUnderLockDiscardsOnlyStaging() {
        val root = project()
        val lock = root.resolve(".modporter-fabric1165.lock")
        val output = root.resolve(toml)
        val publication = Publication(deleteBackup = { error("committed cleanup during rollback") })
        val failure = assertFailsWith<IOException> {
            publication.commit(root, emptyMap(), mapOf(output to "new"), verify = {
                if (Files.exists(lock)) {
                    assertTrue(Files.notExists(output.parent))
                    throw IOException("late change")
                }
            }, verifyPublishedLayout = { error("published") })
        }
        assertEquals("late change", failure.message)
        assertTrue(failure.suppressed.isEmpty())
        assertTrue(Files.notExists(lock) && Files.notExists(output.parent))
    }

    @Test fun damagedSecondStageStopsBeforeTheFirstClaim() {
        val root = project()
        val input = root.resolve("build.gradle")
        val original = ReviewedFile.read(input)
        val lock = root.resolve(".modporter-fabric1165.lock")
        val output = root.resolve(toml)
        var moved = false
        val publication = Publication(moveOriginal = { path, backup ->
            moved = true
            Files.move(path, backup, ATOMIC_MOVE)
        })
        assertFailsWith<IllegalArgumentException> {
            publication.commit(root, mapOf(input to original), linkedMapOf(input to "first", output to "second"),
                verify = {
                    if (Files.exists(lock)) {
                        val second = Files.list(lock).use { paths ->
                            paths.filter { Files.readString(it) == "second" }.toList().single()
                        }
                        Files.writeString(second, "damaged")
                    }
                }, verifyPublishedLayout = { error("published") })
        }
        assertFalse(moved)
        assertTrue(original.matches(input) && Files.notExists(lock) && Files.notExists(output.parent))
    }

    @Test fun changedBackupAfterCommitIsRetainedWithoutRollingBack() {
        val root = project()
        val input = root.resolve("build.gradle")
        val lock = root.resolve(".modporter-fabric1165.lock")
        val publication = Publication(deleteBackup = { error("must retain changed backup") })
        val warnings = publication.commit(root, mapOf(input to ReviewedFile.read(input)),
            mapOf(input to "published"), verify = {}, verifyPublishedLayout = {
                val backup = Files.list(lock).use { paths ->
                    paths.filter { it.fileName.toString().endsWith(".bak") }.toList().single()
                }
                Files.writeString(backup, "external edit")
            })
        assertEquals("published", Files.readString(input))
        val retained = Files.list(lock).use { it.toList().single() }
        assertEquals("external edit", Files.readString(retained))
        val note = warnings.single()
        assertEquals("Cleanup warnings", note.section)
        assertTrue("committed" in note.text && "IllegalArgumentException" in note.text &&
            retained.fileName.toString() in note.text && root.fileName.toString() !in note.text)
    }

    @Test fun cleanupFailureKeepsTheCommitAndRecoverableDescriptor() {
        val root = project()
        val original = root.read(json)
        val publication = Publication(deleteBackup = { backup ->
            if (Files.readString(backup) == original) throw IOException("Locked $backup")
            Files.delete(backup)
        })
        val migration = FabricToForgeProject(context, publication)
        val planned = migration.analyze(root)
        val result = migration.apply(root)
        assertTrue(result.changes.isNotEmpty())
        assertEquals(planned, result.copy(notes = result.notes.filterNot { it.section == "Cleanup warnings" }))
        assertEquals(0, result.errorCount)
        assertTrue(Files.notExists(root.resolve(json)) && Files.exists(root.resolve(toml)) && Files.exists(root.resolve(bridge)))
        val recovery = root.resolve(".modporter-fabric1165.lock")
        val backup = Files.list(recovery).use { it.toList().single() }
        assertEquals(original, Files.readString(backup))
        val warning = result.notes.single { it.section == "Cleanup warnings" }
        assertEquals("Cleanup warnings", warning.section)
        assertTrue("committed" in warning.text && backup.fileName.toString() in warning.text && json in warning.text)
        assertFalse(root.fileName.toString() in warning.text)
        val markdown = temp.resolve("cleanup.md")
        ReportGenerator().generate(PipelineResult(listOf(result), dryRun = false), markdown)
        assertTrue(warning.text in Files.readString(markdown))
    }

    @Test fun exclusivePublicationCannotStealAnExistingTransaction() {
        val root = project()
        root.put(".modporter-fabric1165.lock/owner", "active")
        val before = tree(root)
        val result = pass().apply(root)
        assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(before, tree(root))
    }

    @Test fun rootBuildInputsAddedDuringPublicationSurviveRollback() {
        for (name in listOf("build.gradle.kts", "settings.gradle.kts", "buildSrc", "build-logic", "gradle.lockfile")) {
            val root = project()
            val before = tree(root).mapValues { it.value.first }
            val directory = name == "buildSrc" || name == "build-logic"
            val added = if (directory) "$name/build.gradle" else name
            val publication = Publication(moveOriginal = { path, backup ->
                Files.move(path, backup, ATOMIC_MOVE)
                if (path == root.resolve(json)) root.put(added, "external edit")
            })
            val result = FabricToForgeProject(context, publication).apply(root)
            assertEquals("external edit", root.read(added))
            assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
            val restored = tree(root) - setOf(name, Path.of(added).toString())
            assertEquals(before, restored.mapValues { it.value.first }, name)
        }
    }

    @Test fun lateConditionalDataAndIoErrorsAbortWithoutLosingUserFiles() {
        val recipe = "src/main/resources/data/example/recipes/late.json"
        val conditional = """{"conditions":[{"type":"forge:mod_loaded"}]}"""
        for (addResource in listOf(false, true)) {
            val root = project()
            val build = root.read("build.gradle")
            val metadata = root.read(json)
            val publication = Publication(moveOriginal = { path, backup ->
                if (path == root.resolve(json)) {
                    if (!addResource) throw IOException("Failed to retire $path using $backup")
                    root.put(recipe, conditional)
                }
                Files.move(path, backup, ATOMIC_MOVE)
            })
            val result = FabricToForgeProject(context, publication).apply(root)
            assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
            assertFalse(root.fileName.toString() in result.errors.joinToString())
            assertEquals(build, root.read("build.gradle"))
            assertEquals(metadata, root.read(json))
            if (addResource) assertEquals(conditional, root.read(recipe))
            for (path in listOf(bridge, toml, pack, ".modporter-fabric1165.lock")) assertTrue(Files.notExists(root.resolve(path)))
        }
    }

    @Test fun driftAtTheFinalRenameRestoresTheEditorsVersionAndRollsBackEarlierEdits() {
        fun key(file: Path) = Files.readAttributes(file, BasicFileAttributes::class.java).fileKey()
        for (target in listOf(json, main)) for (replaceIdentity in listOf(false, true)) {
            val root = project()
            val edited = root.resolve(target)
            val contents = root.read(target) + if (replaceIdentity) "" else "\n "
            val before = tree(root).mapValues { it.value.first }.toMutableMap()
            var editorKey: Any? = null
            val publication = Publication(moveOriginal = { path, backup ->
                if (path == edited) {
                    if (replaceIdentity) {
                        val replacement = Files.createTempFile(root, "editor-", ".tmp")
                        Files.writeString(replacement, contents)
                        Files.move(replacement, path, REPLACE_EXISTING)
                    } else {
                        Files.writeString(path, contents)
                    }
                    editorKey = key(path)
                }
                Files.move(path, backup, ATOMIC_MOVE)
            })
            val result = FabricToForgeProject(context, publication).apply(root)
            assertTrue(editorKey != null && editorKey == key(edited))
            assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
            assertFalse(root.fileName.toString() in result.errors.joinToString())
            before[root.relativize(edited).toString()] = Base64.getEncoder().encodeToString(contents.toByteArray())
            assertEquals(before, tree(root).mapValues { it.value.first })
        }
    }

    @Test fun evaluationPrecedesDeferralAndConnectionLookupExactlyOnce() {
        val root = project()
        root.change(main, "player, Identifier channel, PacketByteBuf data", "player")
        root.change(main, "send(player, channel, data)", """send(player, new Identifier("route_fixture", "sync"), payload())""")
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val common = root.read(main)
        fun onceInOrder(text: String, vararg expressions: String) {
            var previous = -1
            for (expr in expressions) {
                val offset = text.indexOf(expr)
                assertTrue(offset > previous && offset == text.lastIndexOf(expr), "Order or multiplicity of $expr in $text")
                previous = offset
            }
        }
        onceInOrder(common, "mpKey = new ", "mpItem = new ", "addGenericListener(", "setRegistryName(mpKey)")
        onceInOrder(common.substringAfter("void send("), "mpPlayer = player", "mpChannel = new ", "\"sync\"",
            "mpData = payload()", "mpPlayer.connection.sendPacket(", "SCustomPayloadPlayPacket(mpChannel, mpData)")
        onceInOrder(root.read(client), "mpChannel = channel", "mpData = data", "Minecraft.getInstance().getConnection()")
    }

    @Test fun vanillaGroupAndOtherLifecyclePhasesUseReviewed1165Names() {
        for ((from, to) in mapOf("SERVER_STARTING" to "FMLServerAboutToStartEvent",
            "SERVER_STOPPING" to "FMLServerStoppingEvent", "SERVER_STOPPED" to "FMLServerStoppedEvent")) {
            val root = project()
            root.change(main, "SERVER_STARTED", from)
            root.change(main, "new FabricItemSettings().group(GROUP)", "new Item.Settings().group(ItemGroup.MISC)")
            root.change(main, "END_SERVER_TICK.register(server -> ticks++)", "START_SERVER_TICK.register(s -> System.out.println(s))")
            root.change(client, "START_CLIENT_TICK.register(client -> frames++)", "END_CLIENT_TICK.register(c -> System.out.println(c))")
            val result = pass().apply(root)
            assertEquals(0, result.errorCount, result.refusals.toString())
            assertTrue(to in root.read(main) && ".group(net.minecraft.item.ItemGroup.MISC)" in root.read(main))
            assertTrue("Phase.START" in root.read(main) && "ServerLifecycleHooks.getCurrentServer()" in root.read(main))
            assertTrue("Phase.END" in root.read(client) && "Minecraft c = net.minecraft.client.Minecraft.getInstance()" in root.read(client))
        }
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

    @Test fun commonOnlyLoaderProjectNeedsNeitherFabricApiNorAClientBridge() {
        val root = project()
        root.put(main, """
            package org.example;
            import net.fabricmc.api.ModInitializer;
            public final class Bootstrap implements ModInitializer {
                public void onInitialize() {}
            }
        """.trimIndent())
        root.put(client, "package org.example; class ClientHooks {}")
        root.change(json, ",\n    \"client\": [\"org.example.ClientHooks\"]", "")
        root.change(json, ",\n    \"fabric\": \"*\"", "")
        root.put("build.gradle", root.read("build.gradle").lines().filterNot { "fabric-api:" in it }.joinToString("\n"))
        root.put("gradle.properties", root.read("gradle.properties").lines().filterNot { it.startsWith("fabric_version=") }.joinToString("\n"))
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue("new Bootstrap().onInitialize();" in root.read(bridge))
        assertEquals("package org.example; class ClientHooks {}", root.read(client))
    }

    @Test fun scopedLoomRecipeAcceptsPinnedInterpolationOptionalRepositoriesAndReorderedDependencies() {
        val root = project()
        val props = root.read("gradle.properties").lines().filterNot { it.startsWith("archives_base_name=") }
        root.put("gradle.properties", props.joinToString("\n") + "\nloom_version=1.8.13\norg.gradle.jvmargs=-Xmx2G\n")
        val build = root.read("build.gradle").lines().filterNot { it.startsWith("base {") }.toMutableList()
        val mapping = build.single { it.trimStart().startsWith("mappings ") }
        build.remove(mapping)
        build.add(build.indexOf("dependencies {") + 1, mapping)
        root.put("build.gradle", build.joinToString("\r\n").replace("'1.8.13'", "\"\${loom_version}\""))
        root.change("settings.gradle", "maven { url", "maven { name = \"Fabric\"\n            url")
        root.change("settings.gradle", "gradlePluginPortal()", "mavenCentral()\n        gradlePluginPortal()")
        root.change("settings.gradle", "'route-fixture'", "\"another.name-2\"")
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue("rootProject.name = \"another.name-2\"" in root.read("settings.gradle"))
        assertFalse("archivesName" in root.read("build.gradle"))
        assertFalse("loom_version" in root.read("gradle.properties"))
        assertTrue("org.gradle.jvmargs=-Xmx2G" in root.read("gradle.properties"))
    }

    @Test fun onlyDirectCompleteLoomStatementsCanProveTheRecipe() {
        val plugin = "id 'fabric-loom' version '1.8.13'"
        val expand = "expand(version: project.version)"
        for ((from, to) in listOf(
            plugin to "/* $plugin */",
            plugin to "\"$plugin\"",
            plugin to "if (enabled) { $plugin }",
            plugin to "$plugin apply false",
            plugin to "id 'fabric-loom'version '1.8.13'",
            plugin to "$plugin\n    $plugin",
            plugin to "id 'fabric-loom' version '1.8.13",
            "plugins {" to "plugins { ->",
            "dependencies {" to "if (enabled) dependencies {",
            "dependencies {" to "project.dependencies {",
            "dependencies {" to "dependencies { cfg ->",
            "dependencies {" to "dependencies {\n    minecraft \"com.mojang:minecraft:\${project.minecraft_version}\"",
            "project.yarn_mappings" to "project.yarn_mappings.trim()",
            "modImplementation \"" to "if (enabled) modImplementation \"",
            "sourceCompatibility =" to "sourceCompatibility = (",
            expand to "$expand { hidden() }",
            expand to "$expand; hidden()",
            expand to "$expand)",
            expand to "if (enabled) { $expand }",
        )) {
            val root = project()
            root.change("build.gradle", from, to)
            refuse(root, "gradle")
        }
    }

    @Test fun settingsRejectHiddenConditionalExtraAndMalformedResolution() {
        val portal = "gradlePluginPortal()"
        val name = "rootProject.name = 'route-fixture'"
        for ((from, to) in listOf(
            name to "// $name",
            name to "\"$name\"",
            name to "if (enabled) { $name }",
            name to "rootProject.name = \"\${dynamic}\"",
            name to "$name + suffix",
            name to "$name\n$name",
            name to "$name\n/*",
            "repositories {" to "repositories { ->",
            portal to "if (enabled) { $portal }",
            portal to "mavenLocal()\n        $portal",
            portal to "gradlePluginPortal(",
            "https://maven.fabricmc.net/" to "https://unreviewed.invalid/",
        )) {
            val root = project()
            root.change("settings.gradle", from, to)
            refuse(root, "gradle")
        }
    }

    @Test fun renderedScriptsMustStillMatchTheForgeRecipe() {
        val root = project()
        root.put("settings.gradle", "rootProject.name = 'minimal'\n")
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val build = root.read("build.gradle")
        val settings = root.read("settings.gradle")
        LoomBuild.verifyForgeBuild(build, archive = true)
        LoomBuild.verifyForgeSettings(settings, "minimal")
        for (bad in listOf(build + "}", build + "tasks.register('other')", build.replace("reobfJar", "other"),
            build.replace("id 'java'", "id'java'"),
            build.replace("project.forge_version", "project.loader_version"))) {
            assertFailsWith<IllegalArgumentException> { LoomBuild.verifyForgeBuild(bad, archive = true) }
        }
        for (bad in listOf(settings + "/*", settings + "include 'child'", settings.replace("minimal", "changed"),
            settings.replace("maven.minecraftforge.net", "maven.fabricmc.net"))) {
            assertFailsWith<IllegalArgumentException> { LoomBuild.verifyForgeSettings(bad, "minimal") }
        }
    }

    @Test fun propertyValidationKeepsAsciiAndHeapBoundaries() {
        for (extra in listOf("org.gradle.jvmargs=-Xmx0G", "org.gradle.jvmargs=-Xmx2G -ea",
            "org.gradle.jvmargs=-XmxG", "org.gradle.jvmargs=-Xmx10k", "bad key=ok")) {
            val root = project()
            root.put("gradle.properties", root.read("gradle.properties") + "\n$extra\n")
            refuse(root, "properties")
        }
        val badGroup = project()
        badGroup.change("gradle.properties", "maven_group=org.example", "maven_group=+org.example")
        refuse(badGroup, "properties")
    }

    @Test fun ambiguousBuildsAndConflictingWrapperProofRefuseBeforeWriting() {
        for (extra in listOf("plugins { id 'java' }", "apply plugin: 'shadow'", "loom { splitEnvironmentSourceSets() }",
            "dependencies { modImplementation libs.fabric }", "tasks.register('surprise')", "mappings 'net.fabricmc:yarn:1.16.5'")) {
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
            "org.example.ClientHooks" to "org.example.Missing", "\"fabric\":" to "\"fabric-rendering-v1\":",
            "\"minecraft\": \"1.16.5\"" to "\"minecraft\": \">=1.16\"", "\"license\":" to "\"other\":",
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

    @Test fun mismatchedProfilesAndMalformedInputsRefuseAtomically() {
        for ((from, to) in listOf("1.16.5+build.10" to "1.16.4+build.9", "0.42.0+1.16" to "0.42.0+1.17",
            "minecraft_version=1.16.5" to "minecraft_version=1.16.4", "0.16.10" to "0.16.9")) {
            val root = project()
            root.change("gradle.properties", from, to)
            refuse(root, "properties")
        }
        for ((file, from, to) in listOf(
            Triple("build.gradle", "VERSION_1_8", "VERSION_17"),
            Triple("build.gradle", "dependencies {", "dependencies {\n    modImplementation libs.fabric"),
            Triple("settings.gradle", "rootProject.name", "dependencyResolutionManagement { versionCatalogs {} }\nrootProject.name"),
            Triple(wrapper, "8.10.2-bin", "8.10.2-all"),
            Triple(json, "\"java\": \">=8\"", "\"java\": \">=17\""),
            Triple(json, "\"main\":", "\"main\": [\"hidden.Other\"], \"main\":"),
            Triple(json, "\"fabric\":", "\"fabric\": \"*\", \"fabric\":"),
            Triple(json, "\"schemaVersion\": 1", "\"schemaVersion\": \"1\""),
            Triple(json, "\"org.example.Bootstrap\"", "\"org.example.Bootstrap::initialize\""),
            Triple(json, "\"route_fixture\"", "\"minecraft\""),
        )) {
            val root = project()
            root.change(file, from, to)
            refuse(root, when (file) { json -> "metadata"; wrapper -> "wrapper"; else -> "gradle" })
        }
    }

    @Test fun callbackRegistryAndPacketFailuresVetoEarlierPasses() {
        for ((file, replacement, rule) in listOf(
            Triple(main, "SERVER_STARTED" to "SERVER_UNSUPPORTED", "lifecycle"),
            Triple(main, "server -> System.out.println(server)" to "this::started", "lifecycle"),
            Triple(main, "register(server -> ticks++)" to "register(phase, server -> ticks++)", "tick"),
            Triple(main, "server -> ticks++" to "ticks -> ticks++", "tick"),
            Triple(main, "END_SERVER_TICK" to "END_WORLD_TICK", "tick"),
            Triple(main, "Registry.ITEM" to "Registry.BLOCK", "registry"),
            Triple(main, "\"route_fixture\", \"token\"" to "\"foreign_namespace\", \"token\"", "registry"),
            Triple(main, "new FabricItemSettings()" to "settingsFromElsewhere()", "registry"),
            Triple(main, "Items.DIAMOND" to "Items.UNKNOWN", "item-group"),
            Triple(main, ".group(GROUP)" to ".group(unbound)", "item-group"),
            Triple(main, "FabricItemGroupBuilder.build" to "FabricItemGroupBuilder.create", "item-group"),
            Triple(main, "send(player, channel, data)" to "send(player, channel, unknown())", "networking"),
            Triple(main, "PacketByteBufs.create()" to "PacketByteBufs.copy(data)", "networking"),
            Triple(client, "ClientPlayNetworking.send" to "ClientPlayNetworking.registerGlobalReceiver", "networking"),
            Triple(client, "START_CLIENT_TICK" to "END_WORLD_TICK", "tick"),
            Triple(client, "(stack, context, lines)" to "(stack, lines)", "tooltip"),
            Triple(client, "lines.add" to "stack.add", "tooltip"),
            Triple(client, "new LiteralText(\"Extra line\")" to "new LiteralText(compute())", "tooltip"),
            Triple(client, "onInitializeClient()" to "onInitializeClient(int mode)", "client"),
            Triple(main, "public void onInitialize()" to "public void wrongName()", "entrypoint"),
        )) {
            val root = project()
            root.change(file, replacement.first, replacement.second)
            refuse(root, rule)
        }
        val duplicate = project()
        val registration = duplicate.read(main).lines().single { "Registry.register(" in it }
        duplicate.change(main, registration, "$registration\n$registration")
        refuse(duplicate, "registry")
    }

    @Test fun sameSpellingInAnotherMethodLambdaOrFileDoesNotProveBinding() {
        val root = project()
        root.change(main, "private int ticks;", """
            private int ticks;
            void other(Identifier channel, PacketByteBuf data) {}
        """.trimIndent())
        root.change(main, "player, Identifier channel, PacketByteBuf data", "player, Object channel, Object data")
        refuse(root, "networking")

        val nested = project()
        nested.change(client, "ClientPlayNetworking.send(channel, data);",
            "Runnable later = () -> ClientPlayNetworking.send(channel, data);")
        refuse(nested, "networking")

        val tooltip = project()
        tooltip.change(client, "private int frames;", "private int frames; java.util.List<Object> lines;")
        tooltip.change(client, "(stack, context, lines)", "(stack, context, tooltip)")
        refuse(tooltip, "tooltip")

        val alias = project()
        alias.change(main, "import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;", "")
        alias.put("src/main/java/org/example/ServerTickEvents.java", "package org.example; class ServerTickEvents {}")
        refuse(alias, "tick")

        val stray = project()
        stray.change(main, "private int ticks;", "private int ticks; Item unconverted;")
        refuse(stray, "scope")
    }

    @Test fun unrelatedNamesStringsAndResourcesSurviveSuccessfulMigration() {
        val root = project()
        val helper = "src/main/java/org/example/FabricClientInitializer.java"
        val text = """
            package org.example;
            // Fabric API example only. No loader dependency.
            class FabricClientInitializer {
                void send(String channel, String data) { System.out.println(channel + data); }
            }
        """.trimIndent()
        val asset = "src/main/resources/assets/example/fabric-icon.bin"
        root.put(helper, text)
        root.put(asset, "fabric.mod.json")
        Files.write(root.resolve(asset), byteArrayOf(0, 1, -1))
        root.change(main, "private int ticks;", """
            // ServerPlayNetworking.send(player, channel, data);
            private int ticks;
            private String example = "Registry.register(Registry.ITEM)";
        """.trimIndent())
        val result = pass().apply(root)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(text, root.read(helper))
        assertTrue(byteArrayOf(0, 1, -1).contentEquals(Files.readAllBytes(root.resolve(asset))))
        assertTrue("// ServerPlayNetworking.send(player, channel, data);" in root.read(main))
        assertTrue("\"Registry.register(Registry.ITEM)\"" in root.read(main))
    }

    @Test fun commentsInsideDiscardedExpressionsAndUnverifiedSideEffectsRefuse() {
        val root = project()
        root.change(client, "new LiteralText(\"Extra line\")", "new /* retain this */ LiteralText(\"Extra line\")")
        refuse(root, "scope")
        val nested = project()
        nested.change(main, "new Identifier(\"route_fixture\", \"token\")", "new Identifier(namespace(), path())")
        refuse(nested, "registry")
        val deferred = project()
        deferred.change(main, "new ItemStack(Items.DIAMOND)", "iconWithSideEffects()")
        refuse(deferred, "item-group")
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
}
