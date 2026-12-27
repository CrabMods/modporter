package com.modporter.rules.forge189to1710

import com.modporter.core.pipeline.PipelineResult
import com.modporter.report.ReportGenerator
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.FieldInfo
import javassist.bytecode.MethodInfo
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.DataOutputStream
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

    private fun pass(target: Defect? = null, source: Defect? = null): com.modporter.core.pipeline.Pass {
        val lock = temp.resolve("lock.json")
        Files.writeString(lock, """{"schema":"modporter.sdk-pair.v1","route":"$ROUTE",
            "source":${jar(true, source)},"target":${jar(false, target)},"sourceClasspath":[],"targetClasspath":[]}""")
        val options = PipelineOptions(sdkPair = SdkPair.resolve(lock, context))
        return RulePacks.create(PACK, context, options).single()
    }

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

    @Test fun serviceLoaderPreviewThenOneAtomicDecision() {
        assertFails { RulePacks.create(PACK, context, PipelineOptions()) }
        val pass = pass()
        val root = project()
        val before = snapshot(root)
        val preview = pass.analyze(root)
        assertEquals(0, preview.errorCount, preview.refusals.toString())
        assertTrue(preview.changes.isNotEmpty())
        assertEquals(before, snapshot(root))
        val result = pass.apply(root)
        assertEquals(preview, result)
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
}
