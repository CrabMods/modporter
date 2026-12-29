package com.modporter.rules.forge189to1710

import com.modporter.core.pipeline.PipelineResult
import com.modporter.report.ReportGenerator
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.FieldInfo
import javassist.bytecode.MethodInfo
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.DataOutputStream
import java.io.IOException
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.test.*

class BackportPassTest {
    @TempDir lateinit var temp: Path
    private val route = requireNotNull(MigrationRoutes.get(ROUTE))
    private val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
        allowExperimental = true)

    // Bytecode fixtures exercise the real lock and member reader, without loading any classes.
    private enum class Defect { WORLD_OVERLOAD, STATIC_OFFSET, NOT_ENUM, WRONG_SUPERCLASS }

    private fun jar(source: Boolean, defect: Defect? = null): String {
        val file = temp.resolve(if (source) "source.jar" else "target.jar")
        JarOutputStream(Files.newOutputStream(file)).use { out ->
            fun owner(name: String, body: ClassFile.() -> Unit) {
                val type = ClassFile(false, name, null)
                type.accessFlags = AccessFlag.PUBLIC
                type.body()
                out.putNextEntry(JarEntry(name.replace('.', '/') + ".class"))
                type.write(DataOutputStream(out))
                out.closeEntry()
            }
            fun ClassFile.method(name: String, desc: String) {
                addMethod(MethodInfo(constPool, name, desc).also { it.accessFlags = AccessFlag.PUBLIC })
            }
            fun ClassFile.field(name: String, desc: String, flags: Int) {
                addField(FieldInfo(constPool, name, desc).also { it.accessFlags = AccessFlag.PUBLIC or AccessFlag.FINAL or flags })
            }
            val block = "Lnet/minecraft/block/Block;"
            val state = "Lnet/minecraft/block/state/IBlockState;"
            val pos = "Lnet/minecraft/util/BlockPos;"
            owner(WORLD) {
                val args = if (source) "($pos)" else "(III)"
                method("getTileEntity", args + "Lnet/minecraft/tileentity/TileEntity;")
                method("isAirBlock", args + "Z")
                method("setBlockToAir", args + "Z")
                method("markBlockForUpdate", args + "V")
                if (source) {
                    method("getBlockState", "($pos)$state")
                    method("setBlockState", "($pos${state}I)Z")
                } else {
                    method("getBlock", "(III)$block")
                    method("setBlock", if (defect == Defect.WORLD_OVERLOAD) "(III${block}I)Z" else "(III${block}II)Z")
                }
            }
            owner(BLOCKS) { field("wool", block, AccessFlag.STATIC) }
            owner(BLOCK) {
                if (source) {
                    method("getStateFromMeta", "(I)$state")
                    method("getMetaFromState", "($state)I")
                }
            }
            if (source) {
                owner(POSITION) { method("<init>", "(III)V") }
                owner(STATE) { method("getBlock", "()$block") }
            }
            owner(if (source) MOD else OLD_MOD) {
                accessFlags = accessFlags or AccessFlag.ANNOTATION
                for (key in listOf("modid", "name", "version", "acceptedMinecraftVersions"))
                    method(key, "()Ljava/lang/String;")
            }
            owner(if (source) FACING else DIRECTION) {
                if (defect != Defect.NOT_ENUM) accessFlags = accessFlags or AccessFlag.ENUM
                if (defect != Defect.WRONG_SUPERCLASS) superclass = "java.lang.Enum"
                for (face in listOf("DOWN", "UP", "NORTH", "SOUTH", "WEST", "EAST"))
                    field(face, "L" + name.replace('.', '/') + ";", AccessFlag.STATIC or AccessFlag.ENUM)
                for (axis in "XYZ")
                    if (source) method("getFrontOffset$axis", "()I")
                    else field("offset$axis", "I", if (defect == Defect.STATIC_OFFSET && axis == 'Y') AccessFlag.STATIC else 0)
            }
        }
        val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))
        return """{"path":"${file.fileName}","sha256":"$sha"}"""
    }

    private fun options(target: Defect? = null, source: Defect? = null): PipelineOptions {
        val lock = temp.resolve("lock.json")
        Files.writeString(lock, """{"schema":"modporter.sdk-pair.v1","route":"$ROUTE",
            "source":${jar(true, source)},"target":${jar(false, target)},"sourceClasspath":[],"targetClasspath":[]}""")
        return PipelineOptions(sdkPair = SdkPair.resolve(lock, context))
    }

    private fun pass(target: Defect? = null, source: Defect? = null) =
        RulePacks.create(PACK, context, options(target, source)).single()

    private fun put(root: Path, path: String, content: String) {
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, content)
    }

    private fun project(name: String = "input"): Path {
        val root = temp.resolve(name)
        put(root, "build.gradle", build189)
        put(root, "gradle/wrapper/gradle-wrapper.properties", wrapper27)
        put(root, "src/main/resources/mcmod.info", info189)
        put(root, "src/main/resources/assets/demo/textures/items/a.png", "unchanged")
        put(root, "src/main/java/Sample.java", java189("world.isAirBlock(new BlockPos(x, y, z));"))
        return root
    }

    private fun snapshot(root: Path) = Files.walk(root).use { files ->
        files.toList().associate { file ->
            root.relativize(file).toString() to (Files.getLastModifiedTime(file) to
                if (Files.isRegularFile(file)) Files.readAllBytes(file).toList() else null)
        }
    }

    private fun faultPass(beforeInstall: (Path) -> Unit): BackportPass {
        return BackportPass(requireNotNull(options().sdkPair), beforeInstall)
    }

    private fun identity(file: Path) =
        requireNotNull(Files.readAttributes(file, BasicFileAttributes::class.java).fileKey())

    @Test fun journalRejectsOccupiedBackupAndWithdrawalNames() {
        for (name in listOf("original-0", "withdrawn-0")) {
            val root = project("input-$name")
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

    @Test fun swappedJournalOrBackupCannotSupplyARestoration() {
        for (attack in listOf("directory", "same-bytes", "edit")) {
            val root = project("input-$attack")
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

    @Test fun cleanupDetachesAndRechecksTheWholeJournal() {
        for (directory in listOf(false, true)) {
            val journal = PublicationJournal(Files.createDirectory(temp.resolve("project-$directory")))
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

    @Test fun finalDeleteBoundaryPreservesSameByteReplacementAndReportsIncompleteCleanup() {
        val root = Files.createDirectory(temp.resolve("project"))
        val journal = PublicationJournal(root)
        val staged = journal.stage(0, "same bytes")
        val owner = fileKey(staged)
        val saved = temp.resolve("saved-stage")
        val replacement = Files.writeString(temp.resolve("replacement"), "same bytes")
        val foreign = fileKey(replacement)
        assertNotEquals(owner, foreign)
        lateinit var victim: Path
        val note = journal.cleanup(beforeDelete = { verified ->
            victim = verified
            assertEquals(owner, fileKey(verified))
            Files.move(verified, saved)
            Files.move(replacement, verified)
        })
        assertEquals(owner, fileKey(saved))
        assertEquals(foreign, fileKey(victim))
        assertEquals("same bytes", Files.readString(victim))
        assertEquals(temp, victim.parent.parent)
        assertContains(note.text, "cleanup incomplete")
        assertContains(note.text, victim.parent.fileName.toString())
    }

    @Test fun occupiedPreimageCannotBeClaimedOrClobbered() {
        val root = project()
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

    @Test fun cleanupCannotClaimFailedStageOrSubstitutedFile() {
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

    private fun runPublication(root: Path, hook: () -> Unit) {
        faultPass { hook() }.apply(root)
    }

    @Test fun faultFixtureResolvesTheRequiredSdkAndConstructsThePass() {
        val fixture = faultPass { fail("Preview must not install") }
        val preview = fixture.analyze(project())
        assertEquals(0, preview.errorCount, preview.refusals.toString())
        assertTrue(preview.changes.isNotEmpty())
    }

    @Test fun secondWriteFaultRestoresOriginalBytesAndIdentity() {
        val root = project()
        val first = root.resolve("build.gradle")
        val original = identity(first)
        val before = snapshot(root).filterKeys { Files.isRegularFile(root.resolve(it)) }
        var calls = 0
        val pass = faultPass {
            if (++calls == 2) {
                assertContains(Files.readString(first), "1.7.10-10.13.4.1614")
                throw IOException("injected second write fault")
            }
        }
        val failure = assertFailsWith<IOException> { pass.apply(root) }
        assertEquals("injected second write fault", failure.cause?.message)
        assertContains(failure.suppressed.single().message.orEmpty(), "cleanup incomplete")
        assertEquals(2, calls)
        assertEquals(original, identity(first))
        assertEquals(before, snapshot(root).filterKeys { Files.isRegularFile(root.resolve(it)) })
        assertTrue(Files.list(root).use { paths -> paths.noneMatch { it.fileName.toString().startsWith(".modporter-") } })
    }

    @Test fun concurrentChangeBeforeInstallIsNeverOverwritten() {
        for (sameBytes in listOf(true, false)) {
            val root = project("race-$sameBytes")
            val first = root.resolve("build.gradle")
            val second = root.resolve("gradle/wrapper/gradle-wrapper.properties")
            val expected = if (sameBytes) Files.readString(second) else "concurrent change"
            var owner: Any? = null
            val pass = faultPass { path ->
                if (path == second) {
                    if (sameBytes) {
                        val replacement = Files.writeString(temp.resolve("concurrent"), expected)
                        Files.move(replacement, path, REPLACE_EXISTING)
                    } else Files.writeString(path, expected)
                    owner = identity(path)
                }
            }
            assertFailsWith<IOException> { pass.apply(root) }
            assertEquals(owner, identity(second))
            assertEquals(expected, Files.readString(second))
            assertEquals(build189, Files.readString(first))
        }
    }

    @Test fun rollbackLeavesChangedOrReplacedOutputAndRetainsTheOriginal() {
        for (sameBytes in listOf(true, false)) {
            val root = project("rollback-$sameBytes")
            val first = root.resolve("build.gradle")
            val original = identity(first)
            var competingOwner: Any? = null
            var expected = "other writer"
            var calls = 0
            val pass = faultPass {
                if (++calls == 2) {
                    if (sameBytes) {
                        expected = Files.readString(first)
                        val replacement = Files.writeString(temp.resolve("competing"), expected)
                        Files.move(replacement, first, REPLACE_EXISTING)
                    } else Files.writeString(first, expected)
                    competingOwner = identity(first)
                    throw IOException("injected rollback fault")
                }
            }
            val error = assertFailsWith<IOException> { pass.apply(root) }
            assertTrue(error.suppressed.any { it.message.orEmpty().contains("Rollback conflict") })
            assertEquals(competingOwner, identity(first))
            assertEquals(expected, Files.readString(first))
            val journal = Files.list(root).use { paths ->
                paths.filter { it.fileName.toString().startsWith(".modporter-") }.toList().single()
            }
            assertEquals(original, identity(journal.resolve("original-0")))
            assertEquals(build189, Files.readString(journal.resolve("original-0")))
        }
    }

    @Test fun enginePreviewPlansOnFilteredCopyWithoutPublishingAJournal() {
        val root = project()
        val options = options()
        val expected = RulePacks.create(PACK, context, options).single().analyze(root)
        assertTrue(expected.changes.isNotEmpty(), expected.refusals.toString())
        // Direct analysis of the unfiltered source would refuse this generated file.
        put(root, "build/generated/Generated.java", "class Generated {}")
        val before = snapshot(temp)

        val preview = MigrationEngine.run(root, context, options, dryRun = true)

        assertTrue(preview.dryRun)
        assertEquals(0, preview.totalErrors)
        assertEquals(expected, preview.passResults.single())
        assertTrue(preview.passResults.single().notes.isEmpty())
        assertEquals(before, snapshot(temp))
    }

    @Test fun serviceLoaderPreviewThenOneAtomicDecision() {
        val pass = pass()
        val root = project()
        val before = snapshot(root)
        val preview = pass.analyze(root)
        assertEquals(0, preview.errorCount, preview.refusals.toString())
        assertTrue(preview.changes.isNotEmpty())
        assertEquals(before, snapshot(root))
        val result = pass.apply(root)
        assertEquals(preview, result.copy(notes = emptyList()))
        val retired = Files.list(temp).use { paths ->
            paths.filter { it.fileName.toString().startsWith(".modporter-retired-") }.toList().single()
        }
        assertContains(result.notes.single().text, "cleanup incomplete")
        assertContains(result.notes.single().text, retired.fileName.toString())
        assertEquals(build189, Files.readString(retired.resolve("preimage-original-0")))
        assertTrue(result.fallbacks.isEmpty())
        assertContains(Files.readString(root.resolve("build.gradle")), "1.7.10-10.13.4.1614")
        assertContains(Files.readString(root.resolve("gradle/wrapper/gradle-wrapper.properties")), "gradle-2.14-bin")
        assertContains(Files.readString(root.resolve("src/main/java/Sample.java")), "world.isAirBlock(x, y, z)")
        assertContains(Files.readString(root.resolve("src/main/resources/mcmod.info")), "1.7.10")
        assertEquals("unchanged", Files.readString(root.resolve("src/main/resources/assets/demo/textures/items/a.png")))
    }

    @Test fun anyRefusalLeavesBytesPathsAndTimestampsAlone() {
        val pass = pass()
        val bad = listOf(
            "build.gradle" to (build189 + "\napply plugin: 'other'"),
            "build.gradle" to (build189 + "\n/* unfinished"),
            "settings.gradle" to "include 'other'",
            "gradle/wrapper/gradle-wrapper.properties" to wrapper27.repeat(2),
            "src/main/java/Z.java" to java189("world.isAirBlock(new BlockPos(next(), y, z));"),
            "src/main/java/Z.java" to "class Z { boolean f(net.minecraft.world.World w) { return (w).isAirBlock(w.getSpawnPoint()); } }",
            "src/main/java/Z.java" to java189("EnumFacing.values();"),
            "src/main/java/Z.java" to java189("IBlockState s = block.getDefaultState();"),
            "src/main/resources/assets/demo/blockstates/a.json" to """{"variants":{"normal":{"model":"demo:a"}}}""",
            "src/main/resources/assets/demo/blockstates/b.json" to """{"multipart":[]}""",
            "src/main/resources/assets/demo/models/item/c.json" to """{"parent":"item/generated"}""",
            "src/main/resources/mcmod.info" to "[{}]",
            "src/main/resources/pack.mcmeta" to """{"pack":{"pack_format":2}}"""
        )
        for ((index, entry) in bad.withIndex()) {
            val root = project("bad$index")
            put(root, entry.first, entry.second)
            val before = snapshot(root)
            val preview = pass.analyze(root)
            assertEquals(before, snapshot(root), "Preview modified ${entry.first}")
            val result = pass.apply(root)
            assertEquals(preview, result)
            assertEquals(entry.first, result.refusals.single().file.joinToString("/"))
            assertTrue(result.changes.isEmpty() && result.fallbacks.isEmpty())
            assertEquals(before, snapshot(root))
        }
    }

    @Test fun wrongTargetOverloadBlocksEvenBuildEdits() {
        val root = project()
        val before = snapshot(root)
        val result = pass(Defect.WORLD_OVERLOAD).apply(root)
        assertEquals(Rule.SDK.id, result.refusals.single().ruleId)
        assertContains(result.refusals.single().reason, "setBlock")
        assertTrue(result.changes.isEmpty())
        assertEquals(before, snapshot(root))
    }

    @Test fun keyInputNeedsItsOwnSdkProofBeforeAnyWrite() {
        val root = project()
        put(root, "src/main/java/Sample.java", """
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLInitializationEvent;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            import net.minecraftforge.fml.common.gameevent.InputEvent;
            @Mod(modid="demo") public class Sample {
                @Mod.EventHandler public void start(FMLInitializationEvent event) {
                    MinecraftForge.EVENT_BUS.register(this);
                }
                @SubscribeEvent public void key(InputEvent.KeyInputEvent event) {}
            }
        """.trimIndent())
        val before = snapshot(root)
        val result = pass().apply(root)
        assertEquals(Rule.SDK.id, result.refusals.single().ruleId)
        assertContains(result.refusals.single().reason, "Missing SDK owners")
        assertTrue(result.changes.isEmpty())
        assertEquals(before, snapshot(root))
    }

    @Test fun clientListenerNeedsClientSdkProofBeforeAnyWrite() {
        val root = project()
        put(root, "src/main/java/Sample.java", """
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.settings.KeyBinding;
            import net.minecraftforge.client.event.RenderGameOverlayEvent;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.fml.client.registry.ClientRegistry;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLInitializationEvent;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            import net.minecraftforge.fml.common.gameevent.InputEvent;
            import net.minecraftforge.fml.common.gameevent.TickEvent;
            import org.lwjgl.input.Keyboard;
            @Mod(modid="demo", clientSideOnly=true) public class Sample {
                private static KeyBinding k;
                @Mod.EventHandler public void start(FMLInitializationEvent event) {
                    k = new KeyBinding("a", Keyboard.KEY_R, "b");
                    ClientRegistry.registerKeyBinding(k);
                    MinecraftForge.EVENT_BUS.register(this);
                }
                @SubscribeEvent public void key(InputEvent.KeyInputEvent event) {}
                @SubscribeEvent public void tick(TickEvent.ClientTickEvent event) {}
                @SubscribeEvent public void hud(RenderGameOverlayEvent.Post event) {
                    Minecraft mc = Minecraft.getMinecraft();
                    mc.fontRendererObj.drawStringWithShadow("x", 1, 1, 0);
                }
            }
        """.trimIndent())
        val before = snapshot(root)
        val result = pass().apply(root)
        assertEquals(Rule.SDK.id, result.refusals.single().ruleId)
        assertContains(result.refusals.single().reason, "Missing SDK owners")
        assertTrue(result.changes.isEmpty())
        assertEquals(before, snapshot(root))
    }

    @Test fun staticDirectionOffsetIsNotAnInstanceField() {
        val root = project()
        val before = snapshot(root)
        val result = pass(Defect.STATIC_OFFSET).apply(root)
        assertEquals(Rule.SDK.id, result.refusals.single().ruleId)
        assertContains(result.refusals.single().reason, "ForgeDirection#offsetY")
        assertTrue(result.changes.isEmpty())
        assertEquals(before, snapshot(root))
    }

    @Test fun bothDirectionOwnersMustBeEnums() {
        val root = project()
        val before = snapshot(root)
        for (defect in listOf(Defect.NOT_ENUM, Defect.WRONG_SUPERCLASS)) {
            for (side in listOf(FACING, DIRECTION)) {
                val pass = if (side == FACING) pass(source = defect) else pass(target = defect)
                val result = pass.apply(root)
                assertEquals(Rule.SDK.id, result.refusals.single().ruleId)
                assertEquals("Expected SDK enum $side", result.refusals.single().reason)
                assertTrue(result.changes.isEmpty())
                assertEquals(before, snapshot(root))
            }
        }
    }

    @Test fun ioRefusalsAreStableAcrossDisjointRootsAndReports() {
        val base = temp
        fun reports(id: String, missing: String?): List<String> {
            val dir = Files.createDirectory(base.resolve(id))
            val fixture = BackportPassTest().also { it.temp = dir }
            val pass = fixture.pass()
            val root = fixture.project()
            val java = "src/main/java/Sample.java"
            if (missing != null) Files.delete(dir.resolve("$missing.jar"))
            else Files.write(root.resolve(java), byteArrayOf(0xC3.toByte()))
            val before = snapshot(root)
            val result = pass.apply(root)
            assertEquals(result, pass.analyze(root))
            assertTrue(result.changes.isEmpty() && result.fallbacks.isEmpty())
            assertEquals(before, snapshot(root))
            val refusal = result.refusals.single()
            assertEquals(if (missing != null) Rule.SDK.id else Rule.JAVA.id, refusal.ruleId)
            assertEquals(if (missing != null) Path.of(".") else Path.of(java), refusal.file)
            assertEquals(if (missing != null) "Cannot read $missing SDK archive" else "Cannot read project input", refusal.reason)
            val pipeline = PipelineResult(listOf(result), false, migrationContext = context)
            val json = dir.resolve("rules.json")
            val markdown = dir.resolve("report.md")
            ReportGenerator().apply {
                generateRuleReport(pipeline, json)
                generate(pipeline, markdown)
            }
            return listOf(json, markdown).map {
                val report = Files.readString(it)
                assertContains(report, refusal.reason)
                assertFalse(id in report || base.toString() in report)
                report
            }
        }
        for (artifact in listOf("source", "target", null))
            assertEquals(reports("left-private-$artifact", artifact), reports("right-private-$artifact", artifact))
    }

    @Test fun providerResolvesWithoutSdkPairAndPassRefusesFailClosed() {
        val root = project()
        val before = snapshot(root)
        for (opts in listOf(PipelineOptions(), PipelineOptions(offline = true))) {
            val passes = RulePacks.create(PACK, context, opts)
            val pass = assertIs<BackportPass>(passes.single())
            for (result in listOf(pass.analyze(root), pass.apply(root))) {
                assertTrue(result.changes.isEmpty() && result.errors.isEmpty() && result.fallbacks.isEmpty())
                val refusal = result.refusals.single()
                assertEquals(Rule.SDK.id, refusal.ruleId)
                assertEquals(Path.of("."), refusal.file)
                assertEquals("$ROUTE requires --sdk-lock", refusal.reason)
                assertEquals(before, snapshot(root))
            }
        }
    }
}
