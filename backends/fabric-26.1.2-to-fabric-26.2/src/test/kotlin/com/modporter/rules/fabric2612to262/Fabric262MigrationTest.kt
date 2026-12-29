package com.modporter.rules.fabric2612to262

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.StagedPass
import com.modporter.core.pipeline.StagedProject
import com.modporter.report.ReportGenerator
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationPlan
import com.modporter.routes.MigrationRoutes
import java.security.MessageDigest
import java.util.HexFormat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Fabric262MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun writeProject(
        root: Path,
        kotlinDsl: Boolean = false,
        loomPlugin: String = "net.fabricmc.fabric-loom",
        loomVersionSpec: String = "1.17.21",
        loomPropVersion: String? = null,
        mcRange: String = "~26.1.2",
        packMcmeta: String? = null,
        javaFiles: Map<String, String> = emptyMap(),
    ) {
        Files.createDirectories(root.resolve("src/main/resources/assets/demo"))
        Files.createDirectories(root.resolve("src/main/resources/data/demo"))
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.5.0-bin.zip\n" +
                "distributionSha256Sum=553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746\n"
        )
        val propsBody = buildString {
            appendLine("minecraft_version=26.1.2")
            appendLine("loader_version=0.19.5")
            appendLine("fabric_version=0.155.5+26.1.2")
            if (loomPropVersion != null) appendLine("loom_version=$loomPropVersion")
        }
        root.resolve("gradle.properties").writeText(propsBody)
        if (kotlinDsl) {
            root.resolve("build.gradle.kts").writeText(
                """
                plugins {
                    id("$loomPlugin") version "$loomVersionSpec"
                }
                dependencies {
                    minecraft("com.mojang:minecraft:26.1.2")
                    implementation("net.fabricmc:fabric-loader:${'$'}{project.property("loader_version")}")
                    implementation("net.fabricmc.fabric-api:fabric-api:${'$'}{project.property("fabric_version")}")
                }
                """.trimIndent() + "\n"
            )
        } else {
            root.resolve("build.gradle").writeText(
                """
                plugins {
                    id '$loomPlugin' version "$loomVersionSpec"
                }
                dependencies {
                    minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                    implementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                    implementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
                }
                """.trimIndent() + "\n"
            )
        }
        root.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","mixins":["demo.mixins.json"],"depends":{"fabricloader":">=0.19.0","minecraft":"$mcRange","java":">=21"}}"""
        )
        root.resolve("src/main/resources/demo.mixins.json").writeText(
            """{"required":true,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_21","mixins":[]}"""
        )
        if (packMcmeta != null) {
            root.resolve("src/main/resources/pack.mcmeta").writeText(packMcmeta)
        }
        for ((rel, body) in javaFiles) {
            val target = root.resolve("src/main/java/$rel")
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
    }

    private fun migrate(root: Path, output: Path? = null, preview: Boolean = false, injected: StagedPass? = null): PipelineResult {
        if (injected == null) {
            val route = requireNotNull(MigrationRoutes.get("fabric-26.1.2-to-fabric-26.2"))
            val context = MigrationEngine.context(MigrationPlan(route.source, route.target, listOf(route)),
                allowExperimental = true)
            return MigrationEngine.runTo(root, output, context, PipelineOptions(offline = true), dryRun = preview)
        }
        val sdk = Fabric262SdkContext(null)
        return Pipeline(listOfNotNull(Fabric262ApiPass(sdk), Fabric262GradleAndResourcePass(sdk), injected,
            Fabric262ValidationPass(sdk)), dryRun = preview).runStaged(root, output)
    }

    // Snapshot the entire isolated case (input, output, external sentinels) BEFORE cleanup.
    // Missing/extra paths, empty directories, link destinations and file bytes all count.
    private fun snapshot(case: Path): Map<String, String> = Files.walk(case).use { paths ->
        paths.toList().associate { path ->
            case.relativize(path).toString() to when {
                Files.isSymbolicLink(path) -> "link:" + Files.readSymbolicLink(path)
                Files.isDirectory(path) -> "directory"
                else -> HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)))
            }
        }
    }

    private fun refused(case: Path, root: Path, output: Path?, preview: Boolean, injected: StagedPass? = null): PipelineResult {
        val before = snapshot(case)
        val result = migrate(root, output, preview, injected)
        assertEquals(before, snapshot(case))
        assertTrue(result.totalErrors > 0, result.summary())
        assertEquals(0, result.totalChanges)
        assertTrue("0 applied" in result.summary())
        assertTrue(result.passResults.flatMap { it.ruleOutcomes() }.all { it.changes == 0 && it.hiddenChanges == 0 })
        return result
    }

    private val convertible = """
        import net.minecraft.core.BlockPos;
        class Good { Object get(BlockPos pos) { return pos.getCenter(); } }
    """.trimIndent()

    @Test
    fun `rejects rooted drive relative and escaping metadata and Gradle roots before preview or apply`() {
        for (kind in listOf("mixin", "object", "java", "resources")) {
            for (index in 0..5) {
                val case = tempDir.resolve("escape-$kind-$index")
                val root = case.resolve("input")
                writeProject(root, javaFiles = mapOf("Good.java" to convertible))
                val outside = Files.createDirectory(case.resolve("outside"))
                val sentinel = outside.resolve("external.json")
                sentinel.writeText("""{"compatibilityLevel":"JAVA_21"}""")
                outside.resolve("Good.java").writeText(convertible)
                val mixin = kind == "mixin" || kind == "object"
                val path = listOf(
                    (if (mixin) sentinel else outside).toAbsolutePath().toString().replace('\\', '/'),
                    if (mixin) "../../../../outside/external.json" else "../outside",
                    "C:drive-relative", "C:/absolute", "//server/share", "\\rooted"
                )[index]
                if (mixin) {
                    val file = root.resolve("src/main/resources/fabric.mod.json")
                    val cfg = JsonPrimitive(path).toString()
                    val entry = if (kind == "mixin") cfg else """{"config":$cfg,"environment":"client"}"""
                    file.writeText(file.readText().replace("\"demo.mixins.json\"", entry))
                } else {
                    val file = root.resolve("build.gradle")
                    file.writeText(file.readText() + "sourceSets.main.$kind.srcDirs += ['$path']\n")
                }
                refused(case, root, null, true)
                refused(case, root, null, false)
                refused(case, root, case.resolve("new-output"), false)
            }
        }
    }

    @Test
    fun `rejects linked leaf and parent while preserving external sentinels and link targets`() {
        for (leaf in listOf(true, false)) {
            val case = tempDir.resolve("linked-$leaf")
            val root = case.resolve("input")
            writeProject(root)
            val outside = Files.createDirectory(case.resolve("external"))
            val sentinel = outside.resolve("config.json")
            sentinel.writeText("""{"compatibilityLevel":"JAVA_21"}""")
            val resources = root.resolve("src/main/resources")
            Files.createSymbolicLink(resources.resolve("linked"), if (leaf) sentinel else outside)
            val file = resources.resolve("fabric.mod.json")
            file.writeText(file.readText().replace("demo.mixins.json", if (leaf) "linked" else "linked/config.json"))
            refused(case, root, null, true)
            refused(case, root, null, false)
            refused(case, root, case.resolve("output"), false)
        }
    }

    @Test
    fun `rejects linked Java roots and files before solving or staging`() {
        for (leaf in listOf(true, false)) {
            val case = tempDir.resolve("java-link-$leaf")
            val root = case.resolve("input")
            writeProject(root)
            val outside = Files.createDirectory(case.resolve("external"))
            val sentinel = outside.resolve("Good.java")
            sentinel.writeText(convertible)
            if (leaf) {
                val source = Files.createDirectories(root.resolve("src/main/java"))
                Files.createSymbolicLink(source.resolve("Good.java"), sentinel)
            } else {
                Files.createSymbolicLink(root.resolve("extra"), outside)
                val build = root.resolve("build.gradle")
                build.writeText(build.readText() + "sourceSets.main.java.srcDirs += ['extra']\n")
            }
            refused(case, root, null, true)
            refused(case, root, null, false)
            refused(case, root, case.resolve("output"), false)
        }
    }

    @Test
    fun `early and late veto keep whole trees unchanged in both orders and output modes`() {
        for (badFirst in listOf(true, false)) for (veto in listOf("api", "loom", "pack", "validation")) {
            for (mode in listOf("in-place", "new", "empty", "populated")) {
                val case = tempDir.resolve("$veto-$mode-$badFirst")
                val root = case.resolve("input")
                val bad = when (veto) {
                    "api" -> """
                        import net.minecraft.client.Minecraft;
                        import net.minecraft.core.BlockPos;
                        class Bad { Object use(Minecraft mc, BlockPos pos) { mc.screen = null; return pos.getCenter(); } }
                    """.trimIndent()
                    else -> "class Bad {}"
                }
                val names = if (badFirst) "A.java" to "Z.java" else "Z.java" to "A.java"
                writeProject(root, javaFiles = mapOf(names.first to bad, names.second to convertible),
                    loomPlugin = if (veto == "loom") "net.fabricmc.fabric-loom-remap" else "net.fabricmc.fabric-loom",
                    packMcmeta = if (veto == "pack") """{"pack":{},"overlays":{}}""" else null)
                case.resolve("sentinel").writeText("untouched")
                val output = case.resolve("output").takeUnless { mode == "in-place" }
                if (mode == "empty" || mode == "populated") Files.createDirectory(requireNotNull(output))
                if (mode == "populated") output!!.resolve("prior").writeText("preserve")
                // Introduce an invalid import ONLY in the overlay after the build pass.
                val injected = if (veto != "validation") null else object : StagedPass {
                    override val name = "Validation negative control"
                    override val order = 35
                    override fun stage(project: StagedProject): PassResult {
                        val path = project.root.resolve("src/main/java/${names.first}")
                        val early = project.root.resolve("src/main/java/${names.second}")
                        assertTrue("Vec3.atCenterOf(pos)" in project.text(early))
                        assertTrue("pos.getCenter()" in early.readText())
                        assertTrue("9.9.4" in project.text(project.root.resolve("gradle/wrapper/gradle-wrapper.properties")))
                        project.replace(path, "import net.minecraft.util.Tuple; class Bad {}")
                        return PassResult(name, emptyList())
                    }
                }
                val result = refused(case, root, output, false, injected)
                val ids = result.passResults.flatMap { it.refusals }.map { it.ruleId }
                val expected = when (veto) {
                    "api" -> Fabric262ApiPass.RULE_NON_LOSSLESS_REFUSAL
                    "loom" -> Fabric262GradleAndResourcePass.RULE_REMAP_REFUSAL
                    "pack" -> Fabric262GradleAndResourcePass.RULE_PACK_MCMETA
                    else -> Fabric262ValidationPass.RULE_VALIDATE_NO_DELETED_APIS
                }
                assertTrue(expected in ids, "$veto $ids")
                if (veto == "pack") {
                    val report = case.resolve("refused.md")
                    ReportGenerator().generate(result, report)
                    assertTrue("REFUSED (0 applied)" in report.readText())
                    assertTrue("**Total changes**: 0" in report.readText())
                    val json = case.resolve("refused.json")
                    ReportGenerator().generateRuleReport(result, json)
                    assertEquals("0", Json.parseToJsonElement(json.readText()).jsonObject.getValue("applied").toString())
                }
            }
        }
    }

    @Test
    fun `preview is read only and successful publication includes Java build and owned mixin edits`() {
        for (mode in listOf("in-place", "new", "empty")) {
            val case = tempDir.resolve("success-$mode")
            val root = case.resolve("input")
            writeProject(root, javaFiles = mapOf("Good.java" to convertible, "Other.java" to "class Other {}"))
            val build = root.resolve("build.gradle")
            build.writeText(build.readText() + "sourceSets.main.java.srcDirs += ['extra/java']\n")
            val extra = Files.createDirectories(root.resolve("extra/java"))
            extra.resolve("More.java").writeText(convertible.replace("Good", "More"))
            val output = case.resolve("output").takeUnless { mode == "in-place" }
            if (mode == "empty") Files.createDirectory(requireNotNull(output))
            val before = snapshot(case)
            val preview = migrate(root, output, true)
            assertEquals(0, preview.totalErrors, preview.toString())
            assertTrue(preview.totalChanges > 0)
            assertEquals(before, snapshot(case))
            val original = snapshot(root)
            val applied = migrate(root, output)
            assertEquals(0, applied.totalErrors, applied.toString())
            assertEquals(preview.totalChanges, applied.totalChanges)
            if (output != null) assertEquals(original, snapshot(root))
            val target = output ?: root
            assertTrue("Vec3.atCenterOf(pos)" in target.resolve("src/main/java/Good.java").readText())
            assertTrue("Vec3.atCenterOf(pos)" in target.resolve("extra/java/More.java").readText())
            assertTrue("JAVA_25" in target.resolve("src/main/resources/demo.mixins.json").readText())
            assertTrue("9.9.4" in target.resolve("gradle/wrapper/gradle-wrapper.properties").readText())
            assertEquals(original.keys, snapshot(target).keys)
        }
    }

    /**
     * Builds a minimal valid JVM .class byte array declaring exact field/method names, descriptors,
     * and optional `invokevirtual` bytecode instructions inside a method's `Code` attribute.
     */
    private fun minimalClassBytes(
        internalName: String,
        fields: List<String>,
        methods: List<String>,
        methodDescs: Map<String, String> = emptyMap(),
        methodInvokes: Map<String, List<Triple<String, String, String>>> = emptyMap(),
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        val cpEntries = mutableListOf<Pair<Int, Any>>() // 1-indexed via index+1

        val utf8Map = linkedMapOf<String, Int>()
        fun addUtf8(s: String): Int = utf8Map.getOrPut(s) {
            cpEntries.add(1 to s)
            cpEntries.size
        }

        val classMap = linkedMapOf<String, Int>()
        fun addClass(name: String): Int = classMap.getOrPut(name) {
            val nIdx = addUtf8(name)
            cpEntries.add(7 to nIdx)
            cpEntries.size
        }

        fun addNameAndType(name: String, desc: String): Int {
            val nIdx = addUtf8(name)
            val dIdx = addUtf8(desc)
            cpEntries.add(12 to (nIdx to dIdx))
            return cpEntries.size
        }

        fun addMethodRef(owner: String, name: String, desc: String): Int {
            val cIdx = addClass(owner)
            val natIdx = addNameAndType(name, desc)
            cpEntries.add(10 to (cIdx to natIdx))
            return cpEntries.size
        }

        val thisClassIdx = addClass(internalName)
        val superClassIdx = addClass("java/lang/Object")
        val intDescIdx = addUtf8("I")
        val defaultMethodDescIdx = addUtf8("()V")
        val codeAttrUtf8Idx = if (methodInvokes.isNotEmpty()) addUtf8("Code") else -1

        val fieldNameIdxs = fields.map { addUtf8(it) }
        val methodMeta = methods.map { m ->
            // An inline descriptor lets overloaded methods have distinct instruction lists.
            val mNameIdx = addUtf8(m.substringBefore('('))
            val mDescIdx = if ('(' in m) addUtf8(m.substring(m.indexOf('(')))
                else methodDescs[m]?.let { addUtf8(it) } ?: defaultMethodDescIdx
            val invokeCpIdxs = methodInvokes[m]?.map { (owner, name, desc) -> addMethodRef(owner, name, desc) }
            Triple(mNameIdx, mDescIdx, invokeCpIdxs)
        }

        dos.writeInt(0xCAFEBABE.toInt())
        dos.writeShort(0)
        dos.writeShort(65) // Java 21 bytecode
        dos.writeShort(cpEntries.size + 1)
        for ((tag, payload) in cpEntries) {
            dos.writeByte(tag)
            when (tag) {
                1 -> dos.writeUTF(payload as String)
                7 -> dos.writeShort(payload as Int)
                10, 12 -> {
                    @Suppress("UNCHECKED_CAST")
                    val p = payload as Pair<Int, Int>
                    dos.writeShort(p.first)
                    dos.writeShort(p.second)
                }
            }
        }

        dos.writeShort(0x0021) // public super
        dos.writeShort(thisClassIdx)
        dos.writeShort(superClassIdx)
        dos.writeShort(0) // interfaces

        dos.writeShort(fields.size)
        for (fIdx in fieldNameIdxs) {
            dos.writeShort(0x0002) // private
            dos.writeShort(fIdx)
            dos.writeShort(intDescIdx)
            dos.writeShort(0)
        }

        dos.writeShort(methods.size)
        for ((mNameIdx, mDescIdx, invokeCpIdxs) in methodMeta) {
            dos.writeShort(0x0002) // private
            dos.writeShort(mNameIdx)
            dos.writeShort(mDescIdx)
            if (invokeCpIdxs != null) {
                dos.writeShort(1) // Code attribute
                val codeBytes = ByteArray(invokeCpIdxs.size * 3 + 1)
                var pos = 0
                for (cpIdx in invokeCpIdxs) {
                    codeBytes[pos++] = 182.toByte() // invokevirtual
                    codeBytes[pos++] = ((cpIdx ushr 8) and 0xFF).toByte()
                    codeBytes[pos++] = (cpIdx and 0xFF).toByte()
                }
                codeBytes[pos] = 177.toByte() // return
                dos.writeShort(codeAttrUtf8Idx)
                dos.writeInt(12 + codeBytes.size)
                dos.writeShort(4) // max_stack
                dos.writeShort(4) // max_locals
                dos.writeInt(codeBytes.size)
                dos.write(codeBytes)
                dos.writeShort(0) // exception_table_length
                dos.writeShort(0) // attributes_count
            } else {
                dos.writeShort(0)
            }
        }
        dos.writeShort(0) // class attributes
        dos.flush()
        return baos.toByteArray()
    }

    private fun writeSyntheticTargetJar(dir: Path): Path {
        val dstJar = dir.resolve("dst-mc-26.2.jar")
        JarOutputStream(Files.newOutputStream(dstJar)).use { jos ->
            jos.putNextEntry(JarEntry("net/minecraft/client/gui/Gui.class"))
            jos.write(minimalClassBytes("net/minecraft/client/gui/Gui", listOf("hud"), listOf("screen", "setScreen", "overlay")))
            jos.closeEntry()
            jos.putNextEntry(JarEntry("net/minecraft/client/gui/Hud.class"))
            jos.write(minimalClassBytes("net/minecraft/client/gui/Hud", listOf("vignetteBrightness"), listOf("extractFood", "extractHearts", "getGuiTicks")))
            jos.closeEntry()
        }
        return dstJar
    }

    @Test
    fun `migrates Groovy Fabric 26_1_2 project metadata, loom_version, 26_1_x range, and pack format to 26_2`() {
        val proj = tempDir.resolve("groovy-2612")
        writeProject(
            proj,
            kotlinDsl = false,
            loomVersionSpec = "\${loom_version}",
            loomPropVersion = "1.15-SNAPSHOT",
            mcRange = "26.1.x",
            packMcmeta = """{"pack":{"description":"Demo","min_format":[84,0],"max_format":[101,1]}}""",
            javaFiles = mapOf(
                "com/synth/demo/DemoMod.java" to """
                    package com.synth.demo;
                    public class DemoMod {
                        public String label() { return "26.1.2"; }
                    }
                """.trimIndent()
            ),
        )
        val ctx = Fabric262SdkContext(null)
        assertEquals(0, Fabric262ApiPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric262GradleAndResourcePass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric262ValidationPass(ctx).apply(proj).errorCount)

        val wrapper = proj.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        assertTrue(wrapper.contains("gradle-9.9.4-bin.zip"))
        assertTrue(wrapper.contains(Fabric262GradleAndResourcePass.TARGET_GRADLE_SHA256))

        val props = proj.resolve("gradle.properties").readText()
        assertTrue(props.contains("minecraft_version=26.2"))
        assertTrue(props.contains("loom_version=1.20.2"))

        // Property-driven loom version interpolation must remain intact
        val build = proj.resolve("build.gradle").readText()
        assertTrue(build.contains("version \"\${loom_version}\""))

        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains(""""minecraft": "26.2.x""""))
        assertTrue(fmj.contains(""""java": ">=25""""))

        val mixins = proj.resolve("src/main/resources/demo.mixins.json").readText()
        assertTrue(mixins.contains(""""compatibilityLevel": "JAVA_25""""))

        val mcmeta = proj.resolve("src/main/resources/pack.mcmeta").readText()
        assertTrue(mcmeta.contains("88"))
        assertTrue(mcmeta.contains("107"))

        // Literal user string must never be rewritten
        val java = proj.resolve("src/main/java/com/synth/demo/DemoMod.java").readText()
        assertTrue(java.contains("""return "26.1.2";"""))
    }

    @Test
    fun `migrates Kotlin DSL Fabric 26_1_2 project to Loom 1_20_2`() {
        val proj = tempDir.resolve("kts-2612")
        writeProject(proj, kotlinDsl = true)
        val ctx = Fabric262SdkContext(null)
        assertEquals(0, Fabric262GradleAndResourcePass(ctx).apply(proj).errorCount)
        val build = proj.resolve("build.gradle.kts").readText()
        assertTrue(build.contains("""id("net.fabricmc.fabric-loom") version "1.20.2""""))
        assertTrue(build.contains("""minecraft("com.mojang:minecraft:26.2")"""))
    }

    @Test
    fun `migrates advancements, entity, block, tag, client HUD, Blaze3D, and Fabric API rules losslessly`() {
        val proj = tempDir.resolve("api-rules")
        writeProject(
            proj,
            javaFiles = mapOf(
                "com/synth/demo/ApiShowcase.java" to """
                    package com.synth.demo;

                    import com.mojang.blaze3d.platform.DestFactor;
                    import com.mojang.blaze3d.platform.SourceFactor;
                    import com.mojang.blaze3d.vertex.VertexFormat;
                    import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
                    import net.minecraft.advancements.CriteriaTriggers;
                    import net.minecraft.advancements.Criterion;
                    import net.minecraft.advancements.criterion.EntityPredicate;
                    import net.minecraft.advancements.criterion.ItemPredicate;
                    import net.minecraft.advancements.criterion.PlayerTrigger;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.client.gui.Gui;
                    import net.minecraft.client.gui.contextualbar.ExperienceBarRenderer;
                    import net.minecraft.client.renderer.GameRenderer;
                    import net.minecraft.client.renderer.LevelRenderer;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.tags.BlockTags;
                    import net.minecraft.tags.ItemTags;
                    import net.minecraft.world.effect.InstantenousMobEffect;
                    import net.minecraft.world.entity.EntityType;
                    import net.minecraft.world.entity.animal.Bucketable;
                    import net.minecraft.world.entity.monster.Slime;
                    import net.minecraft.world.item.Items;
                    import net.minecraft.world.level.BlockAndLightGetter;
                    import net.minecraft.world.level.block.Blocks;
                    import net.minecraft.world.level.block.entity.BlockEntityType;

                    public class ApiShowcase {
                        public void demo(Minecraft mc, GameRenderer gr, BlockAndLightGetter level, BlockPos pos) {
                            Object e = EntityType.ZOMBIE;
                            Object be = BlockEntityType.CHEST;
                            Object wool = Blocks.RED_WOOL;
                            Object copper = Blocks.WAXED_OXIDIZED_CUT_COPPER_SLAB;
                            Object dye = Items.LIGHT_BLUE_DYE;
                            Object bt = BlockTags.OAK_LOGS;
                            Object it = ItemTags.BARS;
                            int ticks = mc.gui.getGuiTicks();
                            Object screen = mc.screen;
                            mc.setScreen(null);
                            Object rt = mc.getMainRenderTarget();
                            Object cam = gr.getMainCamera();
                            int light = LevelRenderer.getLightCoords(level, pos);
                            Object mode = VertexFormat.Mode.QUADS;
                            Object src = SourceFactor.SRC_ALPHA;
                            Object dst = DestFactor.ONE_MINUS_SRC_ALPHA;
                            Object nausea = Gui.NAUSEA_LOCATION;
                            Gui.HeartType ht = null;
                            ExperienceBarRenderer bar = null;
                            InstantenousMobEffect eff = null;
                            Bucketable bucket = null;
                            Slime slime = null;
                            Criterion<?> crit = null;
                            ItemPredicate ip = null;
                            EntityPredicate ep = null;
                            PlayerTrigger pt = null;
                            Object trig = CriteriaTriggers.TICK;
                            LevelRenderEvents.EndExtraction endExt = null;
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val ctx = Fabric262SdkContext(null)
        val apiRes = Fabric262ApiPass(ctx).apply(proj)
        assertEquals(0, apiRes.refusals.size, "Unexpected refusals: ${apiRes.refusals}")
        val valRes = Fabric262ValidationPass(ctx).apply(proj)
        assertEquals(0, valRes.refusals.size, "Unexpected validation refusals: ${valRes.refusals}")

        val out = proj.resolve("src/main/java/com/synth/demo/ApiShowcase.java").readText()
        assertTrue(out.contains("EntityTypes.ZOMBIE"))
        assertTrue(out.contains("BlockEntityTypes.CHEST"))
        assertTrue(out.contains("Blocks.WOOL.red()"))
        assertTrue(out.contains("Blocks.CUT_COPPER_SLAB.waxed().oxidized()"))
        assertTrue(out.contains("Items.DYE.lightBlue()"))
        assertTrue(out.contains("BlockItemTags.OAK_LOGS.block()"))
        assertTrue(out.contains("BlockItemTags.BARS.item()"))
        assertTrue(out.contains("mc.gui.hud.getGuiTicks()"))
        assertTrue(out.contains("mc.gui.screen()"))
        assertTrue(out.contains("mc.gui.setScreen(null)"))
        assertTrue(out.contains("mc.gameRenderer.mainRenderTarget()"))
        assertTrue(out.contains("gr.mainCamera()"))
        assertTrue(out.contains("LightCoordsUtil.getLightCoords(level, pos)"))
        assertTrue(out.contains("PrimitiveTopology.QUADS"))
        assertTrue(out.contains("BlendFactor.SRC_ALPHA"))
        assertTrue(out.contains("BlendFactor.ONE_MINUS_SRC_ALPHA"))
        assertTrue(out.contains("Hud.NAUSEA_LOCATION"))
        assertTrue(out.contains("import net.minecraft.client.gui.Hud;"))
        assertTrue(out.contains("import net.minecraft.client.gui.contextualbar.ExperienceBar;"))
        assertTrue(out.contains("import net.minecraft.world.effect.InstantaneousMobEffect;"))
        assertTrue(out.contains("import net.minecraft.world.entity.Bucketable;"))
        assertTrue(out.contains("import net.minecraft.world.entity.monster.cubemob.Slime;"))
        assertTrue(out.contains("import net.minecraft.advancements.triggers.CriteriaTriggers;"))
        assertTrue(out.contains("import net.minecraft.advancements.triggers.Criterion;"))
        assertTrue(out.contains("import net.minecraft.advancements.triggers.PlayerTrigger;"))
        assertTrue(out.contains("import net.minecraft.advancements.predicates.ItemPredicate;"))
        assertTrue(out.contains("import net.minecraft.advancements.predicates.entity.EntityPredicate;"))
        assertTrue(out.contains("LevelExtractionEvents.EndExtraction"))
        assertFalse(out.contains("import net.minecraft.world.entity.EntityType;"))
        assertFalse(out.contains("import com.mojang.blaze3d.platform.DestFactor;"))
        assertFalse(out.contains("import com.mojang.blaze3d.platform.SourceFactor;"))
    }

    @Test
    fun `retargets Mixin Gui to Hud when SDK proves all target methods moved to Hud`() {
        val proj = tempDir.resolve("mixin-hud")
        val sdkDir = tempDir.resolve("sdk")
        Files.createDirectories(sdkDir)
        val dstJar = writeSyntheticTargetJar(sdkDir)
        val srcJar = sdkDir.resolve("src.jar")
        JarOutputStream(Files.newOutputStream(srcJar)).use { jar ->
            jar.putNextEntry(JarEntry("net/minecraft/client/gui/Gui.class"))
            jar.write(minimalClassBytes("net/minecraft/client/gui/Gui", emptyList(), listOf("extractFood", "extractHearts", "setScreen")))
            jar.closeEntry()
        }
        writeProject(
            proj,
            javaFiles = mapOf(
                "com/synth/demo/mixin/GuiMixin.java" to """
                    package com.synth.demo.mixin;

                    import net.minecraft.client.gui.Gui;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;

                    @Mixin(Gui.class)
                    public class GuiMixin {
                        @Inject(at = @At("HEAD"), method = "extractFood")
                        private void onFood() {}

                        @Inject(at = @At("RETURN"), method = "extractHearts")
                        private void onHearts() {}
                    }
                """.trimIndent() + "\n"
            ),
        )
        val sdk = Fabric262SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)
        val info = Fabric262ProjectLayout.inspect(proj)
        kotlin.test.assertNull(sdk.createSourceSolver(info))
        kotlin.test.assertNull(sdk.createTargetSolver(info))
        val res = Fabric262ApiPass(sdk).apply(proj)
        assertEquals(0, res.refusals.size, "Unexpected refusals: ${res.refusals}")
        val out = proj.resolve("src/main/java/com/synth/demo/mixin/GuiMixin.java").readText()
        assertTrue(out.contains("@Mixin(Hud.class)"))
        assertTrue(out.contains("import net.minecraft.client.gui.Hud;"))
        assertFalse(out.contains("import net.minecraft.client.gui.Gui;"))
    }

    @Test
    fun `refuses mixed Gui and Hud Mixin explicitly with NON_LOSSLESS_FEATURE`() {
        val proj = tempDir.resolve("mixin-mixed")
        val sdkDir = tempDir.resolve("sdk-mixed")
        Files.createDirectories(sdkDir)
        val dstJar = writeSyntheticTargetJar(sdkDir)
        val srcJar = sdkDir.resolve("src.jar")
        JarOutputStream(Files.newOutputStream(srcJar)).use { jar ->
            jar.putNextEntry(JarEntry("net/minecraft/client/gui/Gui.class"))
            jar.write(minimalClassBytes("net/minecraft/client/gui/Gui", emptyList(), listOf("extractFood", "extractHearts", "setScreen")))
            jar.closeEntry()
        }
        writeProject(
            proj,
            javaFiles = mapOf(
                "com/synth/demo/mixin/MixedGuiMixin.java" to """
                    package com.synth.demo.mixin;

                    import net.minecraft.client.gui.Gui;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;

                    @Mixin(Gui.class)
                    public class MixedGuiMixin {
                        @Inject(at = @At("HEAD"), method = "extractFood")
                        private void onFood() {}

                        @Inject(at = @At("HEAD"), method = "setScreen")
                        private void onScreen() {}
                    }
                """.trimIndent() + "\n"
            ),
        )
        val res = Fabric262ApiPass(Fabric262SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)).apply(proj)
        assertTrue(
            res.refusals.any {
                it.ruleId == Fabric262ApiPass.RULE_MIXIN_GUI_TO_HUD &&
                    it.reason.contains("[NON_LOSSLESS_FEATURE]")
            }
        )
    }

    @Test
    fun `leaves unrelated and lexically shadowed symbols completely untouched`() {
        val proj = tempDir.resolve("shadow-safe")
        writeProject(
            proj,
            javaFiles = mapOf(
                "com/synth/demo/EntityType.java" to """
                    package com.synth.demo;
                    public class EntityType {
                        public static final String ZOMBIE = "custom";
                    }
                """.trimIndent() + "\n",
                "com/synth/demo/Blocks.java" to """
                    package com.synth.demo;
                    public class Blocks {
                        public static final String RED_WOOL = "custom";
                    }
                """.trimIndent() + "\n",
                "com/synth/demo/Tesselator.java" to """
                    package com.synth.demo;
                    public class Tesselator {}
                """.trimIndent() + "\n",
                "com/synth/demo/ShadowUser.java" to """
                    package com.synth.demo;
                    public class ShadowUser {
                        public void run() {
                            String a = EntityType.ZOMBIE;
                            String b = Blocks.RED_WOOL;
                            Tesselator t = new Tesselator();
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val ctx = Fabric262SdkContext(null)
        val res = Fabric262ApiPass(ctx).apply(proj)
        assertEquals(0, res.refusals.size, "Shadowed user symbols must never be refused: ${res.refusals}")
        assertEquals(0, res.changes.size, "Shadowed user symbols must never be rewritten: ${res.changes}")
        val out = proj.resolve("src/main/java/com/synth/demo/ShadowUser.java").readText()
        assertTrue(out.contains("EntityType.ZOMBIE"))
        assertTrue(out.contains("Blocks.RED_WOOL"))
    }

    @Test
    fun `refuses fabric-loom-remap project explicitly with UNSUPPORTED_LOADER_API`() {
        val proj = tempDir.resolve("remap-proj")
        writeProject(proj, loomPlugin = "net.fabricmc.fabric-loom-remap", loomVersionSpec = "1.15-SNAPSHOT")
        val res = Fabric262GradleAndResourcePass(Fabric262SdkContext(null)).apply(proj)
        assertTrue(
            res.refusals.any {
                it.ruleId == Fabric262GradleAndResourcePass.RULE_REMAP_REFUSAL &&
                    it.reason.contains("[UNSUPPORTED_LOADER_API]")
            }
        )
    }

    @Test
    fun `refuses non-lossless 26_1_2 APIs and removed Fabric APIs explicitly`() {
        val proj = tempDir.resolve("refusals-api")
        writeProject(
            proj,
            javaFiles = mapOf(
                "com/synth/demo/BadApis.java" to """
                    package com.synth.demo;

                    import com.mojang.blaze3d.vertex.Tesselator;
                    import net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder;
                    import net.minecraft.ChatFormatting;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.level.block.entity.BlockEntityType;

                    public class BadApis {
                        public void bad(Minecraft mc, LivingEntity e, ChatFormatting fmt) {
                            Object t = Tesselator.getInstance();
                            Object b = FabricEntityTypeBuilder.create();
                            Object bed = BlockEntityType.BED;
                            mc.screen = null;
                            ChatFormatting parsed = ChatFormatting.getByName("red");
                            Integer col = fmt.getColor();
                            e.knockback(1.0, 0.0, 0.0);
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val res = Fabric262ApiPass(Fabric262SdkContext(null)).apply(proj)
        assertTrue(res.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("Tesselator") })
        assertTrue(res.refusals.any { it.reason.contains("[UNSUPPORTED_LOADER_API]") && it.reason.contains("FabricEntityTypeBuilder") })
        assertTrue(res.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("BlockEntityType.BED") })
        assertTrue(res.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("Minecraft.screen") })
        assertTrue(res.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("ChatFormatting.getByName") })
        assertTrue(res.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("ChatFormatting.getColor") })
        assertTrue(res.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("LivingEntity.knockback") })
    }

    @Test
    fun `migrates BlockTags CONCRETE_POWDER, EntitySpawnRequest, EntityType byString, I18n exists, and ChatFormatting helpers`() {
        val proj = tempDir.resolve("m3-rules")
        writeProject(
            proj,
            javaFiles = mapOf(
                "com/synth/demo/M3Showcase.java" to """
                    package com.synth.demo;

                    import java.util.Optional;
                    import net.minecraft.ChatFormatting;
                    import net.minecraft.client.resources.language.I18n;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.tags.BlockTags;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.EntityProcessor;
                    import net.minecraft.world.entity.EntitySpawnReason;
                    import net.minecraft.world.entity.EntityType;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.storage.ValueInput;

                    public class M3Showcase {
                        public void demo(ValueInput input, CompoundTag tag, Level level, EntityProcessor proc) {
                            Object powder = BlockTags.CONCRETE_POWDER;
                            Optional<Entity> e1 = EntityType.create(input, level, EntitySpawnReason.LOAD);
                            Entity e2 = EntityType.loadEntityRecursive(tag, level, EntitySpawnReason.COMMAND, proc);
                            Entity e3 = EntityType.loadEntityRecursive(input, level, EntitySpawnReason.LOAD, proc);
                            Optional<EntityType<?>> et = EntityType.byString("minecraft:pig");
                            boolean hasKey = I18n.exists("demo.key");
                            for (var fmt : ChatFormatting.values()) {
                                String n1 = fmt.getName();
                                String n2 = fmt.getSerializedName();
                                boolean c = !fmt.isColor();
                                boolean f = fmt.isFormat();
                                char ch = fmt.getChar();
                            }
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val ctx = Fabric262SdkContext(null)
        val apiRes = Fabric262ApiPass(ctx).apply(proj)
        assertEquals(0, apiRes.refusals.size, "Unexpected refusals: ${apiRes.refusals}")
        val valRes = Fabric262ValidationPass(ctx).apply(proj)
        assertEquals(0, valRes.refusals.size, "Unexpected validation refusals: ${valRes.refusals}")

        val out = proj.resolve("src/main/java/com/synth/demo/M3Showcase.java").readText()
        assertTrue(out.contains("BlockTags.CONCRETE_POWDERS"))
        assertTrue(out.contains("EntityType.create(input, level, new EntitySpawnRequest(EntitySpawnReason.LOAD, false))"))
        assertTrue(out.contains("EntityType.loadEntityRecursive(tag, level, new EntitySpawnRequest(EntitySpawnReason.COMMAND, false), proc)"))
        // ValueInput overload still takes EntitySpawnReason directly in 26.2 and must NOT be wrapped
        assertTrue(out.contains("EntityType.loadEntityRecursive(input, level, EntitySpawnReason.LOAD, proc)"))
        assertTrue(out.contains("BuiltInRegistries.ENTITY_TYPE.getOptional(Identifier.tryParse(\"minecraft:pig\"))"))
        assertTrue(out.contains("Language.getInstance().has(\"demo.key\")"))
        assertTrue(out.contains("fmt.name().toLowerCase(Locale.ROOT)"))
        assertTrue(out.contains("!(fmt.ordinal() < 16)"))
        assertTrue(out.contains("(fmt.ordinal() >= 16 && fmt.ordinal() < 21)"))
        assertTrue(out.contains("fmt.toString().charAt(1)"))
        assertTrue(out.contains("import net.minecraft.world.entity.EntitySpawnRequest;"))
        assertTrue(out.contains("import net.minecraft.locale.Language;"))
        assertTrue(out.contains("import java.util.Locale;"))
        assertFalse(out.contains("import net.minecraft.client.resources.language.I18n;"))
    }

    @Test
    fun `refuses impure ChatFormatting isFormat with EVALUATION_ORDER_UNSAFE and incomplete WorldData implementer`() {
        val proj = tempDir.resolve("m3-refusals")
        writeProject(
            proj,
            javaFiles = mapOf(
                "com/synth/demo/ImpureAndWorldData.java" to """
                    package com.synth.demo;

                    import net.minecraft.ChatFormatting;
                    import net.minecraft.world.level.storage.WorldData;

                    public abstract class ImpureAndWorldData {
                        abstract ChatFormatting nextFmt();
                        boolean check() {
                            return nextFmt().isFormat();
                        }
                    }

                    class DummyData implements WorldData {
                        public boolean isAllowCommands() { return false; }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val res = Fabric262ApiPass(Fabric262SdkContext(null)).apply(proj)
        assertTrue(
            res.refusals.any {
                it.ruleId == Fabric262ApiPass.RULE_CHAT_FORMATTING_HELPERS &&
                    it.reason.contains("[EVALUATION_ORDER_UNSAFE]")
            },
            "Expected EVALUATION_ORDER_UNSAFE refusal, got: ${res.refusals}"
        )
        assertTrue(
            res.refusals.any {
                it.ruleId == Fabric262ApiPass.RULE_NON_LOSSLESS_REFUSAL &&
                    it.reason.contains("setAllowCommands")
            },
            "Expected WorldData.setAllowCommands refusal, got: ${res.refusals}"
        )
    }

    @Test
    fun `refuses pack_mcmeta with overlays explicitly`() {
        val proj = tempDir.resolve("overlay-2612")
        writeProject(
            proj,
            packMcmeta = """{"pack":{"description":"Demo","min_format":[84,0],"max_format":[101,1]},"overlays":{"entries":[]}}""",
        )
        val res = Fabric262GradleAndResourcePass(Fabric262SdkContext(null)).apply(proj)
        assertTrue(
            res.refusals.any {
                it.ruleId == Fabric262GradleAndResourcePass.RULE_PACK_MCMETA &&
                    it.reason.contains("[NON_LOSSLESS_FEATURE]")
            }
        )
    }

    @Test
    fun `migrates Inject handler when target method uniquely appends trailing parameters in 26_2 SDK and refuses incompatible changes`() {
        val sdkDir = tempDir.resolve("sdk-inject")
        Files.createDirectories(sdkDir)
        val srcJar = sdkDir.resolve("src-26.1.2.jar")
        val dstJar = sdkDir.resolve("dst-26.2.jar")
        JarOutputStream(Files.newOutputStream(srcJar)).use { jos ->
            jos.putNextEntry(JarEntry("net/minecraft/server/dedicated/DedicatedServer.class"))
            jos.write(
                minimalClassBytes(
                    "net/minecraft/server/dedicated/DedicatedServer",
                    emptyList(),
                    listOf("<init>", "incompatibleMethod"),
                    mapOf(
                        "<init>" to "(Ljava/lang/Thread;Ljava/lang/String;)V",
                        "incompatibleMethod" to "(Ljava/lang/String;I)V",
                    ),
                )
            )
            jos.closeEntry()
        }
        JarOutputStream(Files.newOutputStream(dstJar)).use { jos ->
            jos.putNextEntry(JarEntry("net/minecraft/server/dedicated/DedicatedServer.class"))
            jos.write(
                minimalClassBytes(
                    "net/minecraft/server/dedicated/DedicatedServer",
                    emptyList(),
                    listOf("<init>", "incompatibleMethod"),
                    mapOf(
                        "<init>" to "(Ljava/lang/Thread;Ljava/lang/String;Lnet/minecraft/server/jsonrpc/ManagementServer;Lnet/minecraft/server/notifications/NotificationManager;)V",
                        "incompatibleMethod" to "(I)V",
                    ),
                )
            )
            jos.closeEntry()
        }

        val projOk = tempDir.resolve("inject-append-ok")
        writeProject(
            projOk,
            javaFiles = mapOf(
                "com/synth/demo/mixin/ServerMixin.java" to """
                    package com.synth.demo.mixin;

                    import net.minecraft.server.dedicated.DedicatedServer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

                    @Mixin(DedicatedServer.class)
                    public class ServerMixin {
                        @Inject(method = "<init>", at = @At("TAIL"))
                        private void onInit(Thread t, String name, CallbackInfo ci) {}
                    }
                """.trimIndent() + "\n"
            ),
        )
        val ctx = Fabric262SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)
        val resOk = Fabric262ApiPass(ctx).apply(projOk)
        assertEquals(0, resOk.refusals.size, "Unexpected refusals: ${resOk.refusals}")
        val outOk = projOk.resolve("src/main/java/com/synth/demo/mixin/ServerMixin.java").readText()
        assertTrue(outOk.contains("import net.minecraft.server.jsonrpc.ManagementServer;"))
        assertTrue(outOk.contains("import net.minecraft.server.notifications.NotificationManager;"))
        assertTrue(outOk.contains("ManagementServer mpAppendedArg0, NotificationManager mpAppendedArg1, CallbackInfo ci"))

        val collision = tempDir.resolve("inject-collisions")
        val path = "com/synth/demo/mixin/ServerMixin.java"
        writeProject(collision, javaFiles = mapOf(path to """
            package com.synth.demo.mixin;
            import net.minecraft.server.dedicated.DedicatedServer;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(DedicatedServer.class)
            class ServerMixin {
                @Inject(method = "<init>", at = @At("TAIL"))
                private void onInit(Thread t, String name, CallbackInfo ci) {
                    int mpAppendedArg0 = 7;
                    java.util.function.IntUnaryOperator op = mpAppendedArg1 -> mpAppendedArg1 + mpAppendedArg0;
                    if ((Object) name instanceof String mpAppendedArg2) System.out.println(mpAppendedArg2);
                }
            }
        """.trimIndent()))
        assertEquals(0, Fabric262ApiPass(ctx).apply(collision).errorCount)
        val handler = collision.resolve("src/main/java/$path").readText()
        assertTrue("ManagementServer mpAppendedArg3, NotificationManager mpAppendedArg4, CallbackInfo ci" in handler)

        val projBad = tempDir.resolve("inject-incompat")
        writeProject(
            projBad,
            javaFiles = mapOf(
                "com/synth/demo/mixin/BadServerMixin.java" to """
                    package com.synth.demo.mixin;

                    import net.minecraft.server.dedicated.DedicatedServer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

                    @Mixin(DedicatedServer.class)
                    public class BadServerMixin {
                        @Inject(method = "incompatibleMethod", at = @At("HEAD"))
                        private void onBad(String s, int n, CallbackInfo ci) {}
                    }
                """.trimIndent() + "\n"
            ),
        )
        val resBad = Fabric262ApiPass(ctx).apply(projBad)
        assertTrue(
            resBad.refusals.any {
                it.ruleId == Fabric262ApiPass.RULE_MIXIN_INJECT_APPENDED_PARAMS &&
                    it.reason.contains("[NON_LOSSLESS_FEATURE]")
            },
            "Expected incompatible @Inject refusal, got: ${resBad.refusals}"
        )
    }

    @Test
    fun `refuses FabricTagsProvider valueLookupBuilder explicitly while ignoring unrelated or locally overridden methods`() {
        val proj = tempDir.resolve("tags-provider-m4")
        writeProject(
            proj,
            javaFiles = mapOf(
                "com/synth/demo/MyBlockTags.java" to """
                    package com.synth.demo;

                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;

                    public class MyBlockTags extends FabricTagsProvider.BlockTagsProvider {
                        public void addTags(Object lookup) {
                            valueLookupBuilder("demo:tag");
                            this.valueLookupBuilder("demo:tag2");
                        }
                    }
                """.trimIndent() + "\n",
                "com/synth/demo/ShadowedBlockTags.java" to """
                    package com.synth.demo;

                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;

                    public class ShadowedBlockTags extends FabricTagsProvider.BlockTagsProvider {
                        Object valueLookupBuilder(Object key) { return key; }
                        public void addTags(Object lookup) {
                            valueLookupBuilder("local");
                        }
                    }
                """.trimIndent() + "\n",
                "com/synth/demo/UnrelatedTags.java" to """
                    package com.synth.demo;

                    public class UnrelatedTags {
                        Object valueLookupBuilder(Object key) { return key; }
                        public void run() {
                            valueLookupBuilder("keep");
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val ctx = Fabric262SdkContext(null)
        val res = Fabric262ApiPass(ctx).apply(proj)
        assertEquals(2, res.refusals.size, "Expected exactly 2 FabricTagsProvider.valueLookupBuilder refusals, got: ${res.refusals}")
        assertTrue(res.refusals.all { it.reason.contains("[UNSUPPORTED_LOADER_API]") && it.reason.contains("valueLookupBuilder") })
        assertTrue(res.refusals.all { it.file.fileName.toString() == "MyBlockTags.java" })
        val outOther = proj.resolve("src/main/java/com/synth/demo/UnrelatedTags.java").readText()
        assertTrue(outOther.contains("""valueLookupBuilder("keep");"""))
    }

    @Test
    fun `verifies Mixin At INVOKE targets, missing methods, missing Shadow fields, optional require 0, and renamed At targets against paired SDK bytecode`() {
        val sdkDir = tempDir.resolve("sdk-mixin-verify")
        Files.createDirectories(sdkDir)
        val srcJar = sdkDir.resolve("src-26.1.2.jar")
        val dstJar = sdkDir.resolve("dst-26.2.jar")

        JarOutputStream(Files.newOutputStream(srcJar)).use { jos ->
            jos.putNextEntry(JarEntry("net/minecraft/client/gui/components/PlayerTabOverlay.class"))
            jos.write(
                minimalClassBytes(
                    "net/minecraft/client/gui/components/PlayerTabOverlay",
                    listOf("gui", "header"),
                    listOf("extractRenderState", "removedHelper"),
                    mapOf("extractRenderState" to "()V", "removedHelper" to "()V"),
                    mapOf(
                        "extractRenderState" to listOf(
                            Triple("net/minecraft/network/Connection", "isEncrypted", "()Z"),
                            Triple("net/minecraft/client/multiplayer/PlayerInfo", "getProfile", "()Ljava/lang/Object;"),
                            Triple("net/minecraft/world/entity/monster/Slime", "getSize", "()I"),
                        )
                    ),
                )
            )
            jos.closeEntry()
        }
        JarOutputStream(Files.newOutputStream(dstJar)).use { jos ->
            jos.putNextEntry(JarEntry("net/minecraft/client/gui/components/PlayerTabOverlay.class"))
            jos.write(
                minimalClassBytes(
                    "net/minecraft/client/gui/components/PlayerTabOverlay",
                    listOf("hud", "header"),
                    listOf("extractRenderState"),
                    mapOf("extractRenderState" to "()V"),
                    mapOf(
                        "extractRenderState" to listOf(
                            Triple("net/minecraft/client/multiplayer/PlayerInfo", "getProfile", "()Ljava/lang/Object;"),
                            Triple("net/minecraft/world/entity/monster/cubemob/Slime", "getSize", "()I"),
                        )
                    ),
                )
            )
            jos.closeEntry()
        }

        val ctx = Fabric262SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)

        // Case 1: Missing @At(INVOKE), missing target method, missing @Shadow field -> all refused with [NON_LOSSLESS_FEATURE]
        val projBad = tempDir.resolve("mixin-verify-bad")
        writeProject(
            projBad,
            javaFiles = mapOf(
                "com/synth/demo/mixin/TabBadMixin.java" to """
                    package com.synth.demo.mixin;

                    import net.minecraft.client.gui.components.PlayerTabOverlay;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.Redirect;

                    @Mixin(PlayerTabOverlay.class)
                    public class TabBadMixin {
                        @Shadow private Object gui;

                        @Redirect(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/Connection;isEncrypted()Z"))
                        private boolean isEnc(Object c) { return true; }

                        @Inject(method = "removedHelper", at = @At("HEAD"))
                        private void onRemoved() {}
                    }
                """.trimIndent() + "\n"
            ),
        )
        val resBad = Fabric262ApiPass(ctx).apply(projBad)
        assertTrue(
            resBad.refusals.any { it.ruleId == Fabric262ApiPass.RULE_MIXIN_TARGET_VERIFICATION && it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("isEncrypted") },
            "Expected missing @At(INVOKE) refusal, got: ${resBad.refusals}"
        )
        assertTrue(
            resBad.refusals.any { it.ruleId == Fabric262ApiPass.RULE_MIXIN_TARGET_VERIFICATION && it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("removedHelper") },
            "Expected missing target method refusal, got: ${resBad.refusals}"
        )
        assertTrue(
            resBad.refusals.any { it.ruleId == Fabric262ApiPass.RULE_MIXIN_TARGET_VERIFICATION && it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("gui") },
            "Expected missing @Shadow field refusal, got: ${resBad.refusals}"
        )

        // Case 2: Surviving @At(INVOKE), optional require=0 missing @At, and 1-to-1 class-renamed @At(INVOKE) -> 0 refusals + lossless rewrite
        val projOk = tempDir.resolve("mixin-verify-ok")
        writeProject(
            projOk,
            javaFiles = mapOf(
                "com/synth/demo/mixin/TabOkMixin.java" to """
                    package com.synth.demo.mixin;

                    import net.minecraft.client.gui.components.PlayerTabOverlay;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Redirect;

                    @Mixin(PlayerTabOverlay.class)
                    public class TabOkMixin {
                        @Shadow private Object header;

                        @Redirect(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/PlayerInfo;getProfile()Ljava/lang/Object;"))
                        private Object onProfile(Object p) { return p; }

                        @Redirect(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/Connection;isEncrypted()Z"), require = 0)
                        private boolean optEnc(Object c) { return true; }

                        @Redirect(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/monster/Slime;getSize()I"))
                        private int onSlimeSize(Object s) { return 1; }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val resOk = Fabric262ApiPass(ctx).apply(projOk)
        assertEquals(0, resOk.refusals.size, "Unexpected refusals: ${resOk.refusals}")
        val outOk = projOk.resolve("src/main/java/com/synth/demo/mixin/TabOkMixin.java").readText()
        assertTrue(outOk.contains("Lnet/minecraft/world/entity/monster/cubemob/Slime;getSize()I"))
    }

    @Test
    fun `migrates Minecraft options hideGui reads to gui hud isHidden while refusing writes and detached Options reads and leaving shadowed classes untouched`() {
        val projOk = tempDir.resolve("options-hide-gui-ok")
        writeProject(
            projOk,
            javaFiles = mapOf(
                "com/synth/demo/HudHelper.java" to """
                    package com.synth.demo;

                    import net.minecraft.client.Minecraft;

                    public class HudHelper {
                        public boolean hidden(Minecraft mc) {
                            return mc.options.hideGui || Minecraft.getInstance().options.hideGui;
                        }
                    }
                """.trimIndent() + "\n",
                "com/synth/demo/Options.java" to """
                    package com.synth.demo;
                    public class Options {
                        public boolean hideGui;
                    }
                """.trimIndent() + "\n",
                "com/synth/demo/ShadowOptionsUser.java" to """
                    package com.synth.demo;
                    public class ShadowOptionsUser {
                        public boolean check(Options opts) {
                            opts.hideGui = false;
                            return opts.hideGui;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val ctx = Fabric262SdkContext(null)
        val resOk = Fabric262ApiPass(ctx).apply(projOk)
        assertEquals(0, resOk.refusals.size, "Unexpected refusals: ${resOk.refusals}")
        val outHud = projOk.resolve("src/main/java/com/synth/demo/HudHelper.java").readText()
        assertTrue(outHud.contains("mc.gui.hud.isHidden()"))
        assertTrue(outHud.contains("Minecraft.getInstance().gui.hud.isHidden()"))
        val outShadow = projOk.resolve("src/main/java/com/synth/demo/ShadowOptionsUser.java").readText()
        assertTrue(outShadow.contains("opts.hideGui = false;"))
        assertTrue(outShadow.contains("return opts.hideGui;"))

        val projBad = tempDir.resolve("options-hide-gui-bad")
        writeProject(
            projBad,
            javaFiles = mapOf(
                "com/synth/demo/BadHideGui.java" to """
                    package com.synth.demo;

                    import net.minecraft.client.Minecraft;
                    import net.minecraft.client.Options;

                    public class BadHideGui {
                        public boolean bad(Minecraft mc, Options opts) {
                            mc.options.hideGui = true;
                            return opts.hideGui;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val resBad = Fabric262ApiPass(ctx).apply(projBad)
        assertEquals(2, resBad.refusals.size, "Expected 2 refusals (write + detached read), got: ${resBad.refusals}")
        assertTrue(resBad.refusals.all { it.ruleId == Fabric262ApiPass.RULE_OPTIONS_HIDE_GUI && it.reason.contains("[NON_LOSSLESS_FEATURE]") })
    }

    @Test
    fun `migrates Mixin target method and At INVOKE names when method-renames table and paired SDK bytecode prove 1-to-1 rename`() {
        val sdkDir = tempDir.resolve("sdk-mixin-method-rename")
        Files.createDirectories(sdkDir)
        val srcJar = sdkDir.resolve("src-26.1.2.jar")
        val dstJar = sdkDir.resolve("dst-26.2.jar")

        JarOutputStream(Files.newOutputStream(srcJar)).use { jos ->
            jos.putNextEntry(JarEntry("net/minecraft/client/renderer/GameRenderer.class"))
            jos.write(
                minimalClassBytes(
                    "net/minecraft/client/renderer/GameRenderer",
                    emptyList(),
                    listOf("getNightVisionScale", "renderLevel"),
                    mapOf(
                        "getNightVisionScale" to "(Ljava/lang/Object;F)F",
                        "renderLevel" to "()V",
                    ),
                    mapOf(
                        "renderLevel" to listOf(
                            Triple("net/minecraft/client/renderer/GameRenderer", "getMainCamera", "()Ljava/lang/Object;"),
                        )
                    ),
                )
            )
            jos.closeEntry()
        }
        JarOutputStream(Files.newOutputStream(dstJar)).use { jos ->
            jos.putNextEntry(JarEntry("net/minecraft/client/renderer/GameRenderer.class"))
            jos.write(
                minimalClassBytes(
                    "net/minecraft/client/renderer/GameRenderer",
                    emptyList(),
                    listOf("nightVisionScale", "renderLevel"),
                    mapOf(
                        "nightVisionScale" to "(Ljava/lang/Object;F)F",
                        "renderLevel" to "()V",
                    ),
                    mapOf(
                        "renderLevel" to listOf(
                            Triple("net/minecraft/client/renderer/GameRenderer", "mainCamera", "()Ljava/lang/Object;"),
                        )
                    ),
                )
            )
            jos.closeEntry()
        }

        val proj = tempDir.resolve("mixin-method-rename-ok")
        writeProject(
            proj,
            javaFiles = mapOf(
                "com/synth/demo/mixin/GameRendererMixin.java" to """
                    package com.synth.demo.mixin;

                    import net.minecraft.client.renderer.GameRenderer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.Redirect;

                    @Mixin(GameRenderer.class)
                    public class GameRendererMixin {
                        @Inject(method = "getNightVisionScale", at = @At("HEAD"))
                        private void onNightVision() {}

                        @Redirect(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;getMainCamera()Ljava/lang/Object;"))
                        private Object onCam(GameRenderer self) { return null; }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val ctx = Fabric262SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)
        val res = Fabric262ApiPass(ctx).apply(proj)
        assertEquals(0, res.refusals.size, "Unexpected refusals: ${res.refusals}")
        val out = proj.resolve("src/main/java/com/synth/demo/mixin/GameRendererMixin.java").readText()
        assertTrue(out.contains("""method = "nightVisionScale""""))
        assertTrue(out.contains("Lnet/minecraft/client/renderer/GameRenderer;mainCamera()Ljava/lang/Object;"))
    }

    @Test
    fun `resolves inherited Screen minecraft field on subclasses while honoring local field shadowing`() {
        val proj = tempDir.resolve("screen-inherited-mc")
        writeProject(
            proj,
            javaFiles = mapOf(
                "com/synth/demo/MyScreen.java" to """
                    package com.synth.demo;

                    import net.minecraft.client.gui.screens.Screen;

                    public class MyScreen extends Screen {
                        public void closeAndOpen() {
                            minecraft.setScreen(null);
                            boolean h = minecraft.options.hideGui;
                        }
                    }
                """.trimIndent() + "\n",
                "com/synth/demo/ShadowedScreen.java" to """
                    package com.synth.demo;

                    import net.minecraft.client.gui.screens.Screen;

                    public class ShadowedScreen extends Screen {
                        static class FakeMc { void setScreen(Object o) {} }
                        private FakeMc minecraft;
                        public void run() {
                            minecraft.setScreen(null);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val res = Fabric262ApiPass(Fabric262SdkContext(null)).apply(proj)
        assertEquals(0, res.refusals.size, "Unexpected refusals: ${res.refusals}")
        val outMine = proj.resolve("src/main/java/com/synth/demo/MyScreen.java").readText()
        assertTrue(outMine.contains("minecraft.gui.setScreen(null);"))
        assertTrue(outMine.contains("minecraft.gui.hud.isHidden();"))
        val outShadow = proj.resolve("src/main/java/com/synth/demo/ShadowedScreen.java").readText()
        assertTrue(outShadow.contains("minecraft.setScreen(null);"))
        assertFalse(outShadow.contains("minecraft.gui.setScreen"))
    }

    @Test
    fun `migrates BlockPos getCenter and getBottomCenter to Vec3 atCenterOf and atBottomCenterOf while ignoring unrelated types`() {
        val proj = tempDir.resolve("blockpos-center")
        writeProject(
            proj,
            javaFiles = mapOf(
                "com/synth/demo/PosHelper.java" to """
                    package com.synth.demo;

                    import net.minecraft.core.BlockPos;

                    public class PosHelper {
                        public Object demo(BlockPos pos, BlockPos.MutableBlockPos mut) {
                            Object a = pos.getCenter();
                            Object b = mut.getBottomCenter();
                            return a != null ? a : b;
                        }
                    }
                """.trimIndent() + "\n",
                "com/synth/demo/UnrelatedBox.java" to """
                    package com.synth.demo;
                    public class UnrelatedBox {
                        public Object getCenter() { return this; }
                        public Object use(UnrelatedBox b) { return b.getCenter(); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val res = Fabric262ApiPass(Fabric262SdkContext(null)).apply(proj)
        assertEquals(0, res.refusals.size, "Unexpected refusals: ${res.refusals}")
        val outPos = proj.resolve("src/main/java/com/synth/demo/PosHelper.java").readText()
        assertTrue(outPos.contains("import net.minecraft.world.phys.Vec3;"))
        assertTrue(outPos.contains("Vec3.atCenterOf(pos)"))
        assertTrue(outPos.contains("Vec3.atBottomCenterOf(mut)"))
        val outBox = proj.resolve("src/main/java/com/synth/demo/UnrelatedBox.java").readText()
        assertTrue(outBox.contains("b.getCenter()"))
        assertFalse(outBox.contains("Vec3.atCenterOf"))
    }

    @Test
    fun `refuses redesigned StructureProcessorType generic and StructureProcessor getType explicitly`() {
        val proj = tempDir.resolve("spt-refusal")
        writeProject(
            proj,
            javaFiles = mapOf(
                "com/synth/demo/MyProcessor.java" to """
                    package com.synth.demo;

                    import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
                    import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType;

                    public class MyProcessor extends StructureProcessor {
                        public static final StructureProcessorType<MyProcessor> TYPE = StructureProcessorType.register("demo", null);
                        @Override
                        protected StructureProcessorType<?> getType() { return TYPE; }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val res = Fabric262ApiPass(Fabric262SdkContext(null)).apply(proj)
        assertTrue(res.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("StructureProcessorType") })
        assertTrue(res.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("StructureProcessor.getType()") })
    }

    @Test
    fun `migrates bounded 26_1 minecraft SemVer ranges in fabric_mod_json while preserving open-ended ranges`() {
        val projBounded = tempDir.resolve("bounded-range")
        writeProject(projBounded, mcRange = ">=26.1.2 <26.2")
        val ctx = Fabric262SdkContext(null)
        assertEquals(0, Fabric262GradleAndResourcePass(ctx).apply(projBounded).errorCount)
        val fmjBounded = projBounded.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmjBounded.contains(""""minecraft": ">=26.2 <26.3""""))

        val projBounded2 = tempDir.resolve("bounded-range-261")
        writeProject(projBounded2, mcRange = ">=26.1 <26.2")
        assertEquals(0, Fabric262GradleAndResourcePass(ctx).apply(projBounded2).errorCount)
        val fmjBounded2 = projBounded2.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmjBounded2.contains(""""minecraft": ">=26.2 <26.3""""))

        val projOpen = tempDir.resolve("open-range")
        writeProject(projOpen, mcRange = ">=26.1.2")
        assertEquals(0, Fabric262GradleAndResourcePass(ctx).apply(projOpen).errorCount)
        val fmjOpen = projOpen.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmjOpen.contains(""""minecraft":">=26.1.2"""") || fmjOpen.contains(""""minecraft": ">=26.1.2""""))
    }

    @Test
    fun `explicit subtype overloads and overrides retain project dispatch`() {
        val root = tempDir.resolve("dispatch")
        writeProject(root, javaFiles = mapOf("Calls.java" to """
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.phys.Vec3;
            import net.minecraft.client.renderer.GameRenderer;
            class Renderer extends GameRenderer {
                int getNightVisionScale(String text, int i) { return i; }
                int check() { return this.getNightVisionScale("debug", 1); }
            }
            class Local extends BlockPos {
                @Override public Vec3 getCenter() { return null; }
                Object use() { return this.getCenter(); }
            }
            class Child extends Local {}
            class Calls {
                Object local(Child child) { return child.getCenter(); }
                Object direct(BlockPos pos) { return pos.getCenter(); }
                Object camera(GameRenderer renderer) { return renderer.getMainCamera(); }
            }
        """.trimIndent()))
        assertEquals(0, migrate(root).totalErrors)
        val output = root.resolve("src/main/java/Calls.java").readText()
        assertTrue("""this.getNightVisionScale("debug", 1)""" in output)
        assertTrue("this.getCenter()" in output && "child.getCenter()" in output)
        assertTrue("Vec3.atCenterOf(pos)" in output && "renderer.mainCamera()" in output)
    }

    @Test
    fun `refuses shared or opaque property consumers independent of order`() {
        val loader = """implementation "net.fabricmc:fabric-loader:${'$'}{shared}""""
        for ((index, other) in listOf(
            """implementation "other:library:${'$'}{shared}"""",
            """implementation "net.fabricmc.fabric-api:fabric-api:${'$'}{shared}"""",
            """implementation "other:library:${'$'}{project.property("shared")}"""",
            """implementation "other:library:${'$'}{project.property(key)}""""
        ).withIndex()) for (reverse in listOf(false, true)) {
            val case = tempDir.resolve("consumer-$index-$reverse")
            val root = case.resolve("input")
            writeProject(root)
            val props = root.resolve("gradle.properties")
            props.writeText(props.readText() + "shared=0.19.5\n")
            val build = root.resolve("build.gradle")
            val calls = if (reverse) "$other\n$loader" else "$loader\n$other"
            build.writeText(build.readText() + "dependencies {\n$calls\n}\n")
            val result = refused(case, root, null, false)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES
            })
        }
    }

    @Test
    fun `two consumers of one proven version key migrate together`() {
        val root = tempDir.resolve("one-owner")
        writeProject(root)
        val props = root.resolve("gradle.properties")
        props.writeText(props.readText().replace("minecraft_version", "shared"))
        val build = root.resolve("build.gradle")
        build.writeText(build.readText().replace("minecraft_version", "shared") +
            "dependencies { minecraft \"com.mojang:minecraft:\${shared}\" }\n")
        val result = migrate(root)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue("shared=26.2\n" in props.readText())
    }

    @Test
    fun `only the active dependency statement changes even for identical fixture literals`() {
        val root = tempDir.resolve("fixture-literal")
        writeProject(root, kotlinDsl = true)
        val build = root.resolve("build.gradle.kts")
        val fixture = """
            // minecraft("com.mojang:minecraft:26.1.2")
            tasks.register("example") { println("com.mojang:minecraft:26.1.2") }
        """.trimIndent()
        build.writeText(build.readText() + fixture)
        assertEquals(0, migrate(root).totalErrors)
        assertTrue("""minecraft("com.mojang:minecraft:26.2")""" in build.readText())
        assertTrue(build.readText().endsWith(fixture))
    }

    @Test
    fun `range alternatives remain disjunctive and empty or incompatible sources veto publication`() {
        val root = tempDir.resolve("alternatives")
        writeProject(root)
        val file = root.resolve("src/main/resources/fabric.mod.json")
        file.writeText(file.readText().replace("\"~26.1.2\"", """["26.0.1",">=26.1.2 <26.1.9"]"""))
        assertEquals(0, migrate(root).totalErrors)
        val deps = Json.parseToJsonElement(file.readText()).jsonObject.getValue("depends").jsonObject
        assertEquals("""["26.0.1",">=26.2 <26.3"]""", deps.getValue("minecraft").toString())
        val split = tempDir.resolve("split-or")
        val splitInput = split.resolve("input")
        writeProject(splitInput)
        val metadata = splitInput.resolve("src/main/resources/fabric.mod.json")
        metadata.writeText(metadata.readText().replace("\"~26.1.2\"", """[">=26.1.2","<26.2"]"""))
        refused(split, splitInput, null, false)
        for ((i, range) in listOf(">26.1.9 <=26.1.1", ">26.1.2 <26.2", ">=26.1.2 <26.1.2", "nonsense").withIndex()) {
            val case = tempDir.resolve("bad-range-$i")
            val input = case.resolve("input")
            writeProject(input, mcRange = range, javaFiles = mapOf("Good.java" to convertible))
            refused(case, input, null, false)
        }
    }

    @Test
    fun `allows proven minecraft_version in mod version and base archivesName metadata while refusing non-minecraft keys and opaque calls`() {
        val rootOk = tempDir.resolve("mc-metadata-ok")
        writeProject(rootOk)
        val buildOk = rootOk.resolve("build.gradle")
        buildOk.writeText(
            buildOk.readText() + """
                version = "v1.0.0+mc-${'$'}{project.minecraft_version}"
                base {
                    archivesName = "demo-${'$'}{project.minecraft_version}"
                }
            """.trimIndent() + "\n"
        )
        val resOk = migrate(rootOk)
        assertEquals(0, resOk.totalErrors, resOk.toString())
        assertTrue("minecraft_version=26.2" in rootOk.resolve("gradle.properties").readText())

        // Negative control 1: non-minecraft migrated key (loader_version) in version metadata must still refuse
        val caseBadKey = tempDir.resolve("mc-metadata-bad-key")
        val rootBadKey = caseBadKey.resolve("input")
        writeProject(rootBadKey)
        val buildBadKey = rootBadKey.resolve("build.gradle")
        buildBadKey.writeText(
            buildBadKey.readText() + """version = "v1.0.0+loader-${'$'}{project.loader_version}"""" + "\n"
        )
        val resBadKey = refused(caseBadKey, rootBadKey, null, false)
        assertTrue(resBadKey.passResults.flatMap { it.refusals }.any {
            it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES
        })

        // Negative control 2: opaque function call consuming minecraft_version must still refuse
        val caseBadCall = tempDir.resolve("mc-metadata-bad-call")
        val rootBadCall = caseBadCall.resolve("input")
        writeProject(rootBadCall)
        val buildBadCall = rootBadCall.resolve("build.gradle")
        buildBadCall.writeText(
            buildBadCall.readText() + """version = computeVersion(project.minecraft_version)""" + "\n"
        )
        val resBadCall = refused(caseBadCall, rootBadCall, null, false)
        assertTrue(resBadCall.passResults.flatMap { it.refusals }.any {
            it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES
        })
    }

    @Test
    fun `allows Gradle task inputs properties expansion while still refusing project properties access`() {
        val rootOk = tempDir.resolve("inputs-properties-ok")
        writeProject(rootOk)
        val buildOk = rootOk.resolve("build.gradle")
        buildOk.writeText(
            buildOk.readText() + """
                processResources {
                    inputs.property "version", project.version
                    filesMatching("fabric.mod.json") {
                        expand "version": inputs.properties.version
                    }
                }
            """.trimIndent() + "\n"
        )
        val resOk = migrate(rootOk)
        assertEquals(0, resOk.totalErrors, resOk.toString())

        val caseBad = tempDir.resolve("project-properties-bad")
        val rootBad = caseBad.resolve("input")
        writeProject(rootBad)
        val buildBad = rootBad.resolve("build.gradle")
        buildBad.writeText(buildBad.readText() + """def m = project.properties""" + "\n")
        val resBad = refused(caseBad, rootBad, null, false)
        assertTrue(resBad.passResults.flatMap { it.refusals }.any {
            it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES
        })
    }

    @Test
    fun java25UnnamedVariablesPassBothParsers() {
        val root = tempDir.resolve("java25")
        writeProject(root, javaFiles = mapOf("Sample.java" to """
            class Sample {
                void run(java.util.List<String> list) {
                    list.forEach(_ -> {});
                    try { int _ = list.size(); } catch (RuntimeException _) {}
                }
            }
        """.trimIndent()))
        val result = migrate(root)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue(result.passResults.any { it.passName.endsWith("Validation") })
    }

    @Test
    fun missingBindingsForeignReceiversAndShadowedInputsVetoTheWholePort() {
        val edits = listOf<(String) -> String>(
            { it.replace(Regex("(?m)^ +minecraft .*"), "    minecraft(libs.minecraft)") },
            { it.replace(Regex("(?m)^ +id .*"), "    alias(libs.plugins.loom)") },
            { it.replace("minecraft \"com.mojang", "implementation \"com.mojang") },
            { it.replace("dependencies {", "other.dependencies {") },
            { it.replace("dependencies {", "def minecraft = { ignored -> }\ndependencies {") },
            { it.replace("dependencies {", "dependencies {\n    def minecraft = { ignored -> }") },
            { it.replace("dependencies {", "Closure minecraft = { ignored -> }\ndependencies {") },
            { it.replace("dependencies {", "def n = 0, minecraft = { ignored -> }\ndependencies {") },
            { it.replace("dependencies {", "dependencies {\n    def n = [1, 2], m = 0,\n        minecraft = { ignored -> }") },
            { it.replace("dependencies {", "def n = { -> 0 }, dependencies = { ignored -> }\ndependencies {") },
            { it + """rootProject.dependencies.add("minecraft", "com.mojang:minecraft:1.21.1")""" },
            { it + """getRootProject().getDependencies().add("minecraft", "com.mojang:minecraft:1.21.1")""" },
            { it + """project.dependencies.add("minecraft", "com.mojang:minecraft:1.21.1")""" },
            { it + "dependencies.add('minecraft', libs.minecraft)\n" },
            { it + "dependencies.add('minecraft', 'other:game:26.1.2')\n" },
            { it + "dependencies.add(config, 'com.mojang:minecraft:26.1.2')\n" },
            { it + "dependencies.add('mine' + 'craft', libs.minecraft)\n" },
            { it + "def dep = dependencies.add('minecraft', libs.minecraft)\n" },
            { it + "def extra = (dependencies.add\n    ('minecraft', 'com.mojang:minecraft:1.21.1'))\n" },
            { it + "version = other.minecraft_version\n" },
            { it + "version = other.project.minecraft_version\n" },
            { it + "def inputs = other\nprocessResources { expand inputs.properties }\n" },
            { it + "processResources { def inputs = other; expand inputs.properties }\n" },
            { it + "other.processResources { expand inputs.properties }\n" },
            { it + "processResources { expand other.inputs.properties }\n" },
        )
        for ((i, mutate) in edits.withIndex()) {
            val case = tempDir.resolve("binding-$i")
            val root = case.resolve("input")
            writeProject(root)
            val file = root.resolve("build.gradle")
            val before = file.readText()
            val changed = mutate(before)
            assertTrue(before != changed)
            file.writeText(changed)
            val result = refused(case, root, case.resolve("output"), false)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES
            }, result.toString())
        }
    }

    @Test
    fun rejectsUnprovenAdditionReceiversEvenAlongsideValidMinecraftBindings() {
        for (kotlin in listOf(false, true)) {
            val alias = if (kotlin) "val" else "def"
            val args = """("minecraft", "com.mojang:minecraft:26.1.2")"""
            for ((i, addition) in listOf(
                """(rootProject.dependencies).add("minecraft", "com.mojang:minecraft:1.21.1")""",
                "(dependencies).add$args",
                "((rootProject.dependencies))?.add$args",
                "(getDependencies()).add$args",
                "$alias deps = dependencies\ndeps.add(config, libs.game)",
                "handler().add$args",
                "dependencies { add$args }",
                "add(config, libs.game)",
                "dependencies.add(\"implementation\", handler.add$args)",
            ).withIndex()) {
                val case = tempDir.resolve("receiver-$kotlin-$i")
                val root = case.resolve("input")
                writeProject(root, kotlinDsl = kotlin)
                val build = root.resolve(if (kotlin) "build.gradle.kts" else "build.gradle")
                build.writeText(build.readText() + addition + "\n")
                val result = refused(case, root, case.resolve("output"), false)
                assertTrue(result.passResults.flatMap { it.refusals }.any {
                    it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES &&
                        "addition" in it.reason
                }, "$addition $result")
            }
        }
    }

    @Test
    fun rejectsCallableReferencesAndDynamicDependencyDispatch() {
        for ((i, script) in listOf(
            """def put = dependencies.&add; put("minecraft", "com.mojang:minecraft:1.21.1")""",
            "def put = (handler).&other",
            "val put = dependencies::add",
            "val put = ::other",
            "dependencies.invokeMethod('add', args)",
            "def put = dependencies.metaClass.getMetaMethod('add', types)",
            "dependencies.metaClass.'invokeMethod'(dependencies, 'add', ['minecraft', 'com.mojang:minecraft:1.21.1'] as Object[])",
            "dependencies.'invokeMethod'('add', args)",
            "dependencies?.\"getMetaMethod\"('add', types)",
            "def mc = dependencies.'metaClass'",
            "def mc = dependencies?.'getMetaClass'()",
            "def mc = dependencies.metaClass",
            "def mc = dependencies.getMetaClass()",
            "dependencies.\"meta\${'Class'}\".\"invoke\${'Method'}\"(\n" +
                "    dependencies, 'add',\n" +
                "    ['minecraft', 'com.mojang:minecraft:1.21.1'] as Object[])",
            "dependencies?.\"\"\"put\$name\"\"\"(args)",
            "dependencies*./put\$name/(args)",
            "dependencies./put\${'Name'}/(args)",
            "dependencies.('a' + 'dd')(args)",
            "dependencies?.(name)(args)",
            "dependencies*.(name)(args)",
            "dependencies*.'getMetaMethod'('add', types)",
            "dependencies.\"add\"('minecraft', libs.game)",
            "dependencies./add/('minecraft', libs.game)",
            "invokeMethod('add', args)",
            "getMetaClass { handler }",
            "def put = project.dependencies /* lookup */\n['add']",
            "def put = (dependencies)['add']",
            "def put = { return (dependencies)?['add'] }",
            "def put = (Object) (dependencies)['add']",
            "assert (dependencies)?['add']",
            "if (true) (dependencies)?['add']",
            // Avoid shadowing 'extra' so only the hidden invocation can trigger this refusal.
            "def result = (dependencies.add\n    ('minecraft', 'com.mojang:minecraft:1.21.1'))",
            "[dependencies.add\n    ('minecraft', 'com.mojang:minecraft:1.21.1')]",
            "def nested = [(dependencies.add\r\n    ('minecraft', 'com.mojang:minecraft:1.21.1'))]",
            "helper.try(dependencies.add\n    ('minecraft', libs.game))",
            "try (def a = (dependencies.add\n    ('minecraft', libs.game))) {}",
            "handler.add { config }",
            "handler.add 'minecraft', libs.game",
            "dependencies.add \\\n    'minecraft', 'com.mojang:minecraft:1.21.1'",
            "dependencies.add \\\r\n    'minecraft', 'com.mojang:minecraft:1.21.1'",
            "dependencies.add \\\n    /* continued\n       argument */ 'minecraft', 'com.mojang:minecraft:1.21.1'",
            "dependencies.add \\\r\n    /* continued\r\n       argument */ 'minecraft', 'com.mojang:minecraft:1.21.1'",
            "def text = /prefix \${dependencies.add('minecraft', 'com.mojang:minecraft:1.21.1')}/",
            "def ratio = total / dependencies.add('minecraft', libs.game) / scale",
        ).withIndex()) {
            val case = tempDir.resolve("dispatch-$i")
            val root = case.resolve("input")
            val kotlin = script.startsWith("val ")
            writeProject(root, kotlinDsl = kotlin)
            val build = root.resolve(if (kotlin) "build.gradle.kts" else "build.gradle")
            build.writeText(build.readText() + script + "\n")
            val result = refused(case, root, case.resolve("output"), false)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES && "addition" in it.reason
            }, "$script $result")
        }
    }

    @Test
    fun rejectsExecutableGroovyMembersAndInterpolationsBeforeMetadataConsumption() {
        val dispatch = "dependencies.('a' + 'dd')('minecraft', 'com.mojang:minecraft:1.21.1')"
        val cases = buildList {
            add("def suffix = 'dd'\ndependencies.$/a\$suffix/$('minecraft', 'com.mojang:minecraft:1.21.1')")
            add("dependencies.'\\141dd'('minecraft', 'com.mojang:minecraft:1.21.1')")
            add("dependencies.<Object>'\\141dd'('minecraft', 'com.mojang:minecraft:1.21.1')")
            add("dependencies.<Map<String, Object>>\"add\"('minecraft', 'com.mojang:minecraft:1.21.1')")
            add("dependencies.<Object>metaClass")
            add("dependencies?.<Map<String, List<Object>>>metaClass")
            add("def put = dependencies?['add']")
            add("def put = ((dependencies))?['add']")
            add("def text = \"\${dependencies.('a' + 'dd')('minecraft', 'com.mojang:minecraft:1.21.1')}\"")
            add("def text = \"\${\"\${$dispatch}\"}\"")
            add("def text = \"\"\"\${ { -> /* } */ [x: '}']; \"\${$dispatch}\" }() }\"\"\"")
            add("def text = \"\${/} \${$dispatch}/}\"")
            add("def text = \"\${$/} \${$dispatch}/$}\"")
            add("def text = $/prefix \${\"\"\"\${dependencies.add('minecraft', libs.game)}\"\"\"}/$")
            add("def text = \"\$ok\$dependencies.metaClass\"")
            add("def text = /prefix \$dependencies.getMetaMethod/")
            add("def text = $/prefix \$dependencies.invokeMethod/$")
            add("def text = \"\${dependencies['add']('minecraft', libs.game)}\"")
            add("def text = \"\${dependencies.&add}\"")
            add("def text = \"\${dependencies.invokeMethod('add', args)}\"")
            for (operator in listOf(".", "?.", "*.", ".&")) {
                for (member in listOf("$/title/$", "'\\u0074itle'", "\"\\164itle\"", "(name)", "\"a\$suffix\"")) {
                    add("def value = obj$operator$member")
                }
            }
        }
        val consumers = listOf(
            "version = minecraft_version + /\$project.properties/",
            "version = minecraft_version + /\${project.properties}/",
            "version = minecraft_version + $/\$project.properties/$",
            "version = minecraft_version + \"\$project.properties\"",
            "version = minecraft_version + \"\${\"\"\"\$project.properties\"\"\"}\"",
            "version = minecraft_version + /\$project.loader_version/",
            "def text = \"\${project.property('mine\\143raft_version')}\"",
            "def text = \"\${project.property(key)}\"",
            "def text = \"\${(project)['minecraft_version']}\"",
            "project?['minecraft_version']",
            "(project)?['minecraft_version']",
            "((project))['minecraft_version']",
            "foo(a, (project)['minecraft_version'])",
            "def read = { return (project)['minecraft_version'] }",
            "def v = switch (1) { case 1: yield (project)['minecraft_version']; default: yield null }",
            "def v = (String) (project)['minecraft_version']",
            "def v = (Map<String, Object>) (project)['minecraft_version']",
            "def v = fn(a, (String) (project)['minecraft_version'])",
            "def v = fn()\n(String) (project)['minecraft_version']",
            "assert (project)['minecraft_version']",
            "if (true) (project)['minecraft_version'].toString()",
            "if (ready(check())) ((project))['minecraft_version']",
            "while (false) (project)['minecraft_version']",
            "synchronized (lock) (project)['minecraft_version']",
            "foo(); (project)['minecraft_version']",
            "foo()\n    (project)['minecraft_version']",
            "{ foo()\n    (project)['minecraft_version'] }",
            "def nested = ({ foo()\r\n    (project)['minecraft_version'] })",
            "def text = project??.<Object>getAt('minecraft_version')",
            "project??.getAt('minecraft_version')",
            "project??.'getAt'('minecraft_version')",
            "(project)??.<Object>getAt('minecraft_version')",
            "project.getAt('minecraft_version')",
            "((project))?.getAt('minecraft_version')",
            "project.'getAt'('minecraft_version')",
            "def text = project.<Object>getAt('minecraft_version')",
            "project.<Map<String, Object>>'getAt'('minecraft_version')",
            "project?.<Object>getAt('minecraft_version')",
            "project?.<Map<String, Object>>getAt('minecraft_version')",
            "project*.<Object>getAt('minecraft_version')",
            "((project))*.<Map<String, List<Object>>>'getAt'('minecraft_version')",
            "def label = flag ? properties : 'ok'",
            "def props = project.properties",
        )
        for ((i, snippet) in (cases + consumers).withIndex()) {
            val case = tempDir.resolve("groovy-expression-$i")
            val root = case.resolve("input")
            writeProject(root)
            val build = root.resolve("build.gradle")
            build.writeText(build.readText() + snippet + "\n")
            val result = refused(case, root, case.resolve("output"), false)
            val reason = if (i < cases.size) "addition" else "property consumer"
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES && reason in it.reason
            }, "$snippet $result")
        }
    }

    @Test
    fun preservesGroovyTernaryListsAndIndexingOfCallResults() {
        val root = tempDir.resolve("groovy-receiver-boundaries")
        writeProject(root)
        val build = root.resolve("build.gradle")
        val extra = listOf(
            "def labels = project ? ['ok'] : []",
            "def configs = dependencies ? ['ok'] : []",
            "def first = Collections.singletonList(project)[0]",
            "def second = Collections.singletonList((project)).<Object>getAt(0)",
            "def item = labels.<Object>getAt(0)",
        ).joinToString("\n", postfix = "\n")
        build.writeText(build.readText() + extra)
        val result = migrate(root)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue(build.readText().endsWith(extra))
    }

    @Test
    fun preservesGroovyKeywordMemberCallsAndCallsAcrossHiddenNewlines() {
        val root = tempDir.resolve("groovy-call-boundaries")
        writeProject(root)
        val build = root.resolve("build.gradle")
        val extra = listOf(
            "def result = helper.return(project)[0]",
            "def yielded = helper.yield(project)[0]",
            "def first = (Collections.singletonList\n    (project)[0])",
            "def items = [Collections.singletonList\n    (project)[0]]",
            "def nested = { (Collections.singletonList\n    (project)[0]) }",
            "def labels = project ? ['ok'] : []",
            "def label = project ? 'a' : 'b'",
        ).joinToString("\n", postfix = "\n")
        build.writeText(build.readText() + extra)
        val result = migrate(root)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue(build.readText().endsWith(extra))
    }

    @Test
    fun preservesGroovyIdentifierCallsAndIndexedCallResults() {
        val root = tempDir.resolve("groovy-indexed-calls")
        writeProject(root)
        val build = root.resolve("build.gradle")
        val calls = listOf(
            "def when = { x -> [x] }; def first = when(project)[0]",
            "def val = { x -> [x] }; def second = val(project)[0]",
            "def var = { x -> [x] }; def third = var(project)[0]",
            "val(project)[0]",
            "var(dependencies)[0]",
            "def is = { x -> [x] }; def fourth = is(project)[0]",
            "def yield = { x -> [x] }; def fifth = yield(project)[0]",
            "def item = fn()(project)[0]",
            "def chained = fn(nested())()(project)[0]",
            "def member = helper.if(true)(project)[0]",
        ).joinToString("\n", postfix = "\n")
        build.writeText(build.readText() + calls)
        val result = migrate(root)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue(build.readText().endsWith(calls))
    }

    @Test
    fun preservesGroupedGroovyArgumentsAndSeparateTryResources() {
        val root = tempDir.resolve("groovy-grouped-arguments")
        writeProject(root)
        val build = root.resolve("build.gradle")
        val extra = listOf(
            "def val = { x -> [x] }; def first = val((project))[0]",
            "def var = { x -> [x] }; def second = var((project))[0]",
            "val(((dependencies)))[0]",
            "var((project))[0]",
            "def streams = [add: new StringReader('a')]",
            "try (def a = streams.add\n     def b = new StringReader('b')) {}",
        ).joinToString("\n", postfix = "\n")
        build.writeText(build.readText() + extra)
        val result = migrate(root)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue(build.readText().endsWith(extra))
    }

    @Test
    fun rejectsGroupedReceiverAfterKotlinControlHeaders() {
        for ((i, prefix) in listOf("if (true)", "when", "when (value)", "catch (e: Exception)").withIndex()) {
            val case = tempDir.resolve("kotlin-grouped-receiver-$i")
            val root = case.resolve("input")
            writeProject(root, kotlinDsl = true)
            val build = root.resolve("build.gradle.kts")
            build.writeText(build.readText() + """$prefix (project)["loader_version"]""" + "\n")
            val result = refused(case, root, case.resolve("output"), false)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES && "property consumer" in it.reason
            }, "$prefix $result")
        }
    }

    @Test
    fun rejectsSubscriptsOnCastOrAssertedReceiversAndAfterLabeledJumps() {
        val groovy = listOf(
            "def v = ((org.gradle.api.Project) project)['minecraft_version']",
            "def v = ((java.util.Map<String, Object>) (project))['minecraft_version']",
            "def v = ((Object[]) project)['minecraft_version']",
            "def v = (project as org.gradle.api.Project)['minecraft_version']",
            "def v = (project as Map<String, List<Object>>)['minecraft_version']",
        )
        val kotlin = listOf(
            """val v = (project as? org.gradle.api.Project)["loader_version"]""",
            """val v = (project as Map<String, List<*>>?)!!["loader_version"]""",
            """val v = (project!!)["loader_version"]""",
            """val v = ((project))!!["loader_version"]""",
            """val v = run { return@run (project)["loader_version"] }""",
            """loop@ while (true) { break@loop (project)["loader_version"] }""",
            """loop@ while (true) { continue@loop (project)["loader_version"] }""",
        )
        for ((i, snippet) in (groovy + kotlin).withIndex()) {
            val case = tempDir.resolve("wrapped-receiver-$i")
            val root = case.resolve("input")
            val kotlinDsl = i >= groovy.size
            writeProject(root, kotlinDsl = kotlinDsl)
            val build = root.resolve(if (kotlinDsl) "build.gradle.kts" else "build.gradle")
            build.writeText(build.readText() + snippet + "\n")
            val result = refused(case, root, case.resolve("output"), false)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES && "property consumer" in it.reason
            }, "$snippet $result")
        }
    }

    @Test
    fun preservesIndexedCallResultsWithCastArgumentsAndLabeledReturns() {
        for ((file, snippet) in listOf(
            "build.gradle" to "def v = fn((org.gradle.api.Project) project)[0]",
            "build.gradle.kts" to "val v = run { return@run fn(project)[0] }",
        )) {
            val root = tempDir.resolve("indexed-call-$file")
            writeProject(root, kotlinDsl = file.endsWith(".kts"))
            val build = root.resolve(file)
            build.writeText(build.readText() + snippet + "\n")
            val result = migrate(root)
            assertEquals(0, result.totalErrors, result.toString())
            assertTrue(build.readText().endsWith(snippet + "\n"))
        }
    }

    @Test
    fun rejectsLookupsThroughQualifiedProjectsGettersAndParenthesizedTypes() {
        val groovy = listOf(
            "def v = (project.project as Project)['minecraft_version']",
            "def v = (this.project)['minecraft_version']",
            "def v = (rootProject?.project).getAt('minecraft_version')",
            "def v = (project.rootProject)['minecraft_version']",
            "def v = (project.getProject())['minecraft_version']",
            "def v = (getProject().project)['minecraft_version']",
            "def v = rootProject['minecraft_version']",
            "def v = (rootProject as Project)['minecraft_version']",
            "def v = rootProject.getAt('minecraft_version')",
            "def v = (rootProject.getProject())['minecraft_version']",
            "def v = getProject()['minecraft_version']",
            "def v = getRootProject().getAt('minecraft_version')",
            "def v = ((this.rootProject).getRootProject())['minecraft_version']",
        )
        val kotlin = listOf(
            """val v = (project as (org.gradle.api.Project))["loader_version"]""",
            """val v = (project as? ((Project)?))!!["loader_version"]""",
            """val v = (rootProject as (Map<String, List<(Project)?>>))["loader_version"]""",
        )
        for ((i, snippet) in (groovy + kotlin).withIndex()) {
            val case = tempDir.resolve("project-lookup-$i")
            val root = case.resolve("input")
            val kotlinDsl = i >= groovy.size
            writeProject(root, kotlinDsl = kotlinDsl)
            val build = root.resolve(if (kotlinDsl) "build.gradle.kts" else "build.gradle")
            build.writeText(build.readText() + snippet + "\n")
            val result = refused(case, root, case.resolve("output"), false)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES && "property consumer" in it.reason
            }, "$snippet $result")
        }
    }

    @Test
    fun preservesIndexedCallsWithQualifiedProjectsGettersAndParenthesizedCasts() {
        val groovy = listOf(
            "def first = fn(project.project)[0]",
            "def grouped = fn((project.project))[0]",
            "def second = fn(rootProject)[0]",
            "def getter = fn((rootProject.getProject()))[0]",
            "def member = fn(getRootProject()).getAt(0)",
            "def unrelated = helper.getProject('label')[0]",
        )
        val kotlin = listOf(
            "val first = fn(project as (org.gradle.api.Project))[0]",
            "val second = fn((project as? ((Project)?))!!)[0]",
        )
        for ((file, calls) in listOf("build.gradle" to groovy, "build.gradle.kts" to kotlin)) {
            val root = tempDir.resolve("project-arguments-$file")
            writeProject(root, kotlinDsl = file.endsWith(".kts"))
            val build = root.resolve(file)
            val extra = calls.joinToString("\n", postfix = "\n")
            build.writeText(build.readText() + extra)
            val result = migrate(root)
            assertEquals(0, result.totalErrors, result.toString())
            assertTrue(build.readText().endsWith(extra))
        }
    }

    @Test
    fun rejectsProjectIndexingButPreservesIndexingOfTheEnclosingCall() {
        val groovy = listOf(
            "(project??.project)",
            "(project*.project)",
            "project(':')",
            "(project(':') as Project)",
            "findProject(':')",
            "(rootProject.findProject(pathFor(':')))",
        )
        val kotlin = listOf(
            "(project!!.project)",
            "(getProject()!!.project)",
            "(projects[0]!!.project)",
            "(project as (@JvmSuppressWildcards Project))",
            "(project as @JvmSuppressWildcards Project)",
            "(project as @JvmSuppressWildcards org.gradle.api.Project)",
            "(project as @JvmSuppressWildcards (Project))",
            "(project as suspend @Ann (Project))",
            """(project as (@Ann("x") (Project)))""",
            """(project as @pkg.Ann<String>("x") Project)""",
            "(project as @[Ann1 Ann2] Project)",
            """(project as Map<@Ann("x") String, List<@JvmSuppressWildcards Project>>)""",
            """(findProject(":")!! as @pkg.Ann("x") Project)""",
        )
        for ((i, receiver) in (groovy + kotlin).withIndex()) {
            val case = tempDir.resolve("project-receiver-$i")
            val root = case.resolve("input")
            val kotlinDsl = i >= groovy.size
            writeProject(root, kotlinDsl = kotlinDsl)
            val build = root.resolve(if (kotlinDsl) "build.gradle.kts" else "build.gradle")
            val original = build.readText()
            val declaration = if (kotlinDsl) "val v = " else "def v = "
            val index = if (kotlinDsl) """["loader_version"]""" else "['minecraft_version']"
            build.writeText(original + declaration + receiver + index + "\n")
            val result = refused(case, root, case.resolve("output"), false)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES && "property consumer" in it.reason
            }, "$receiver $result")

            val safe = declaration + "fn($receiver)[0]\n"
            build.writeText(original + safe)
            val accepted = migrate(root)
            assertEquals(0, accepted.totalErrors, "$safe $accepted")
            assertTrue(build.readText().endsWith(safe))
        }
    }

    @Test
    fun preservesGroovyProjectConfigurationAndUnwrappedSelectorArguments() {
        val root = tempDir.resolve("project-configuration")
        writeProject(root)
        val build = root.resolve("build.gradle")
        val extra = """
            project(':sub') { description = 'subproject' }
            def first = fn(project??.project)[0]
            def second = fn(project*.project)[0]
            def third = fn(findProject(':')).getAt(0)
            def separate = findProject
            (other)[0]
        """.trimIndent() + "\n"
        build.writeText(build.readText() + extra)
        val result = migrate(root)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue(build.readText().endsWith(extra))
    }

    @Test
    fun preservesInertTextAndBalancedSafeGroovyInterpolations() {
        val root = tempDir.resolve("balanced-interpolation")
        writeProject(root)
        val build = root.resolve("build.gradle")
        val extra = listOf(
            "def labels = [properties: 'ok']",
            "def more = [a: 1, properties: 'ok']",
            "def named = describe(properties: 'ok')",
            "def keys = [metaClass: 'ok']",
            "def shifted = count >> 1",
            "def greater = count > 'add'",
            "def item = (labels)?['properties']",
            "def value = labels.getAt('properties')",
            "def text = /project.properties/",
            "def plain = 'project.properties'",
            "def example = \"project.properties \\\$project.properties\"",
            "def inert = $/don't /* } */ \$\$project.properties /$",
            "def nested = \"\${[key: /}/, other: $/{/$, name: \"\$project.name\"]}\"",
            "version = minecraft_version + /\$project.name/",
            "dependencies.add('\\155ine\\u0063raft', 'com.mojang:minecraft:26.1.2')",
        ).joinToString("\n", postfix = "\n")
        build.writeText(build.readText() + extra)
        val result = migrate(root)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue(build.readText().endsWith(extra.replace("26.1.2", "26.2")))
    }

    @Test
    fun separatesNestedExpressionSpansBeforeTokenizingDollarSlashyStrings() {
        val nested = "[v: /} \$inside/, w: \"\${value}\"]"
        val literal = "$/\$\$ignored \$first.name \${$nested} \$last/$"
        val source = Fabric262GradleSource.scan("obj.$literal + other", GradleDslDialect.GROOVY)
        assertEquals(listOf("obj", ".", literal, "+", "other"), source.code.map { it.span.slice(source.original) })
        val expressions = source.expressionsIn(source.code[2])
        assertEquals(listOf("first.name", nested, "last"), expressions.map { it.body.original })
        assertEquals(listOf("\$first.name", "\${$nested}", "\$last"), expressions.map { it.span.slice(source.original) })
        val child = expressions[1].body
        assertEquals(listOf("inside", "value"), child.expressions.map { it.body.original })
        assertEquals(listOf("\$inside", "\${value}"), child.expressions.map { it.span.slice(child.original) })
    }

    @Test
    fun decodesGroovyEscapesOnceWithOctalDigitLimits() {
        assertEquals("add", decodeGroovy("\\141\\u0064d"))
        assertEquals("\u0000\u0007?7\u00ff 0", decodeGroovy("\\0\\7\\777\\377\\400"))
        assertEquals("\\141", decodeGroovy("\\\\141"))
        assertEquals((0..255).map { it.toChar() }.joinToString(""),
            decodeGroovy((0..255).joinToString("") { "\\" + it.toString(8).padStart(3, '0') }))
    }

    @Test
    fun preservesGroovySubscriptsSlashyStringsAndOffsetsAcrossStagedEdits() {
        val root = tempDir.resolve("groovy-literals")
        writeProject(root)
        val build = root.resolve("build.gradle")
        val reads = """
            def first = [add: 'ok'].add [0]
            def labels = [metaClass: 'ok']
            def keys = [getMetaClass: 1, invokeMethod: 2, getMetaMethod: 3]
            def text = /project.properties/
            def dispatch = /dependencies.&add/
            def title = obj."title"
            def escaped = /don't \/ invokeMethod project = {/
            def label = 'metaClass'
            def pattern = { return /getMetaMethod ::add/ }
        """.trimIndent() + "\n"
        root.resolve("extra.gradle").writeText("def text = /project.properties/\n")
        val extra = "dependencies.add(\\\r\n    'minecraft', 'com.mojang:minecraft:26.1.2')\n"
        val before = build.readText().replace("dependencies {", reads + "dependencies {") + extra
        build.writeText(before)
        val result = migrate(root)
        assertEquals(0, result.totalErrors, result.toString())
        val after = build.readText()
        assertTrue(reads in after)
        assertTrue(after.endsWith(extra.replace("26.1.2", "26.2")))
        assertTrue("minecraft_version=26.2" in root.resolve("gradle.properties").readText())
    }

    @Test
    fun rejectsSlashyPropertyInterpolationInBuildAndSiblingScripts() {
        val expressions = listOf("\${project.properties}", "\$project.properties", "\$minecraft_version")
        for (file in listOf("build.gradle", "extra.gradle")) {
            for ((i, expression) in expressions.withIndex()) {
                val case = tempDir.resolve("slashy-consumer-$file-$i")
                val root = case.resolve("input")
                writeProject(root)
                val build = root.resolve(file)
                val before = if (file == "build.gradle") build.readText() else ""
                build.writeText(before + "def text = /prefix $expression suffix/\n")
                val result = refused(case, root, case.resolve("output"), false)
                assertTrue(result.passResults.flatMap { it.refusals }.any {
                    it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES &&
                        ("slashy interpolation" in it.reason || "property consumer" in it.reason)
                }, "$file $expression $result")
            }
        }
    }

    @Test
    fun groovyNormalizationRespectsValueEndingsAndLiteralBoundaries() {
        val division = " / dependencies.metaClass / divisor"
        for (value in listOf("n++", "n--", "this", "{ 1 }", "a[0]", "f()", "\"\$n\"", "null",
                "'x'", "true", "42", "1.5", "name", "Name", "(name\n", "[name\n", "name /*x*/")) {
            val source = value + division
            assertEquals(source, Fabric262GradleSource.scan(source, GradleDslDialect.GROOVY).text)
        }
        val inert = "// comment \\\n/* block \\\r\n */\ndef s = '''string \\\ncontinued'''\n"
        val source = inert + "obj.add \\\n 'x' \\\r\n + y"
        assertEquals(inert + "obj.add    'x'     + y", Fabric262GradleSource.scan(source, GradleDslDialect.GROOVY).text)
        assertEquals(source, Fabric262GradleSource.scan(source, GradleDslDialect.KOTLIN).text)
    }

    @Test
    fun preservesAddPropertyReadsQualifiedWritesAndInertDispatchText() {
        val root = tempDir.resolve("property-reads")
        writeProject(root)
        val build = root.resolve("build.gradle")
        val reads = """
            def label = [add: 'ok'].add
            def another = obj.add; println(obj.add)
            def converted = obj.add as String
            def first = obj.add[0]
            def pair = [obj.add, obj?.add]
            def read = { obj.add }
            def separate = obj.add
            (label)
            def closure = ({ obj.add
                (label) })
            def split = ({ obj.add; (label) })
            other.project = label
            other?.dependencies = label
            def comparisons = [project == other, rootProject != other, ext <= other, extra >= other]
            // dependencies.&add project = value
            /* ::other invokeMethod getMetaMethod dependencies['add'] */
            def text = 'dependencies.&add ::add invokeMethod getMetaMethod dependencies[0] project = x'
        """.trimIndent()
        build.writeText(build.readText() + reads + "\n")
        val result = migrate(root)
        assertEquals(0, result.totalErrors, result.toString())
        assertTrue(reads in build.readText())
        assertTrue("minecraft_version=26.2" in root.resolve("gradle.properties").readText())
    }

    @Test
    fun rejectsPropertyReadsOnConfiguredProjectsAndExtraPropertyReceivers() {
        val groovy = listOf(
            "def v = (project(':') { })['minecraft_version']",
            "def v = project(':') { }['minecraft_version']",
            "def v = (project(':') { }).getAt('minecraft_version')",
            "def v = (project(':') { } as Project)['minecraft_version']",
            "def v = (project(':') { }.extra)['minecraft_version']",
            "def v = (project(':') { tasks.withType(Jar) { } }.project)['minecraft_version']",
            "def v = project.extensions.extraProperties.get('minecraft_version')",
            "def v = ext['minecraft_version']",
            "def v = project.ext.has('minecraft_version')",
            "def v = (project.ext as ExtraPropertiesExtension)['minecraft_version']",
            "def v = (project.extensions.getExtraProperties())['minecraft_version']",
            "def v = project.extensions.getByName('ext')['minecraft_version']",
            "def v = project.extensions['ext']['minecraft_version']",
            "def v = getExtensions().findByName('ext')",
            "def v = extensions.getAt('ext')",
            "def v = project.ext?.get('minecraft_version')",
            "def v = project.ext??.get('minecraft_version')",
            "def v = project.ext*.get('minecraft_version')",
            "def v = ext.getAt('minecraft_version')",
            "ext.get 'minecraft_version'",
            "ext { get('minecraft_version') }",
            "project.ext { get('minecraft_version') }",
            "ext({ get('minecraft_version') })",
            "extensions.configure('ext') { get('minecraft_version') }",
            "extensions.configure org.gradle.api.plugins.ExtraPropertiesExtension, { }",
        )
        val kotlin = listOf(
            """val v = (project(":") { })["fabric_version"]""",
            """val v = project(":") { }["fabric_version"]""",
            """val v = (project(":") { }).getAt("fabric_version")""",
            """val v = (project(":") { }.extra)["fabric_version"]""",
            """val v = (project(":") { }.project)["fabric_version"]""",
            """val v = project.extra["fabric_version"]""",
            """val v = (project.extra)["fabric_version"]""",
            """val v = project.extensions.extraProperties["fabric_version"]""",
            """val v = project.extensions.getExtraProperties().get("fabric_version")""",
            """val v = extra.getValue("fabric_version")""",
            """val v = extra("fabric_version")""",
            """val v = (project.getExtensions())["ext"]""",
            """val v = extensions.getByType<ExtraPropertiesExtension>()""",
            """val v = extensions.findByType<ExtraPropertiesExtension>()""",
            """extraProperties { get("fabric_version") }""",
            """extensions.configure("ext") { get("fabric_version") }""",
            """extensions.configure<ExtraPropertiesExtension> { get("fabric_version") }""",
            """extensions.configure<org.gradle.api.plugins.ExtraPropertiesExtension> { }""",
        )
        for ((i, snippet) in (groovy + kotlin).withIndex()) {
            val case = tempDir.resolve("configured-property-$i")
            val root = case.resolve("input")
            val kotlinDsl = i >= groovy.size
            writeProject(root, kotlinDsl = kotlinDsl)
            val build = root.resolve(if (kotlinDsl) "build.gradle.kts" else "build.gradle")
            build.writeText(build.readText() + snippet + "\n")
            val result = refused(case, root, case.resolve("output"), false)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES && "property consumer" in it.reason
            }, "$snippet $result")
        }
    }

    @Test
    fun preservesProjectConfigurationExtraArgumentsAndUnrelatedExtensions() {
        val groovy = """
            project(':sub') { description = 'subproject' }
            def configured = fn(project(':') { })[0]
            def nested = fn(project(':') { tasks.withType(Jar) { } }.extra)[0]
            def argument = fn(project.extra)[0]
            def comparisons = [ext <= other, extra >= other]
            def unrelated = ext.unrelated_prop
            def getter = helper.getExtraProperties('other')[0]
            def container = helper.getExtensions('other')[0]
            extensions.configure('java') { }
        """.trimIndent()
        val kotlin = """
            project(":sub") { description = "subproject" }
            val configured = fn(project(":") { })[0]
            val argument = fn(project.extra)[0]
            val grouped = fn((project.extensions.getExtraProperties()))[0]
            val unrelated = extra.unrelated_prop
            extensions.configure<JavaPluginExtension> { }
        """.trimIndent()
        for ((file, snippet) in listOf("build.gradle" to groovy, "build.gradle.kts" to kotlin)) {
            val root = tempDir.resolve("safe-configuration-$file")
            writeProject(root, kotlinDsl = file.endsWith(".kts"))
            val build = root.resolve(file)
            build.writeText(build.readText() + snippet + "\n")
            val result = migrate(root)
            assertEquals(0, result.totalErrors, "$file $result")
            assertTrue(build.readText().endsWith(snippet + "\n"))
        }
    }

    @Test
    fun rejectsExtraAccessorsDynamicConfigurationAndForwardedReceivers() {
        val common = listOf(
            """extraProperties.getProperty("other")""",
            """getExtraProperties().hasProperty("other")""",
            """project.extra.getProperties()""",
            "extensions.configure(\"\$name\") { }",
            """extensions.configure(name) { }""",
            """extensions.configure(("e") + "xt") { }""",
            """getExtensions().get("ext")""",
            """project.extensions.getExtraProperties()""",
            """extra.let { it.get("fabric_version") }""",
            """extraProperties.apply { get("fabric_version") }""",
            """getExtraProperties().also { it.get("fabric_version") }""",
            """extensions.with { get("ext") }""",
            """getExtensions().use { it.get("ext") }""",
            """project.tap { getAt("fabric_version") }""",
            """rootProject.run { getAt("fabric_version") }""",
            """getProject().let { it.getAt("fabric_version") }""",
            """getRootProject().apply { getAt("fabric_version") }""",
            """findProject(":")?.also { it.getAt("fabric_version") }""",
            """with(project.extra) { get("fabric_version") }""",
            """with(ext) { get("fabric_version") }""",
            """with(project.extensions) { get("ext") }""",
            """with((project.getExtensions()), { get("ext") })""",
            """with((project.extensions.getExtraProperties())) { get("fabric_version") }""",
        )
        val groovy = listOf(
            "def v = project.ext.getProperty('minecraft_version')",
            "extensions.configure(/ext/) { e -> e.get('minecraft_version') }",
            "extensions.configure(/\$name/) { }",
            "extensions.configure(\$/ext/\$) { }",
            "def v = project.extensions.get('ext').get('minecraft_version')",
            "project.ext.tap { get('minecraft_version') }",
        )
        val kotlin = listOf(
            """val v = project.extra.getProperty("fabric_version")""",
            "extensions.configure(\"\${name}\") { get(\"fabric_version\") }",
            """val v = (project.extensions.get("ext") as
                org.gradle.api.plugins.ExtraPropertiesExtension).get("fabric_version")""",
            """val v = project.extra.run { get("fabric_version") }""",
            """with(receiver = project.extra) { get("fabric_version") }""",
            """kotlin.with<ExtraPropertiesExtension, Any>(project.extra) { get("fabric_version") }""",
        )
        for ((file, specific) in listOf("build.gradle" to groovy, "build.gradle.kts" to kotlin)) {
            for ((i, snippet) in (common + specific).withIndex()) {
                val case = tempDir.resolve("forwarded-property-$file-$i")
                val root = case.resolve("input")
                writeProject(root, kotlinDsl = file.endsWith(".kts"))
                val build = root.resolve(file)
                build.writeText(build.readText() + snippet + "\n")
                val result = refused(case, root, case.resolve("output"), false)
                assertTrue(result.passResults.flatMap { it.refusals }.any {
                    it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES && "property consumer" in it.reason
                }, "$file $snippet $result")
            }
        }
    }

    @Test
    fun preservesLiteralNonExtraConfigurationAndOrdinaryReceiverArguments() {
        val common = """
            other.getProperty("fabric_version")
            other.hasProperty("other")
            other.get("ext")
            other.getExtraProperties()
            other.run { get("fabric_version") }
            with(other) { get("fabric_version") }
            other.with(project.extra) { }
            with(fn(project.extra)) { }
            fn(project.extra)[0]
            fn((project.extensions.getExtraProperties()))[0]
            extensions.configure("java") { }
        """.trimIndent()
        val groovy = """
            def comparisons = [ext <= other, extra >= other]
            extensions.configure(/java/) { }
        """.trimIndent()
        val kotlin = """
            val comparisons = listOf(ext <= other, extra >= other)
            extensions.configure<JavaPluginExtension> { }
        """.trimIndent()
        for ((file, specific) in listOf("build.gradle" to groovy, "build.gradle.kts" to kotlin)) {
            val root = tempDir.resolve("safe-forwarding-$file")
            writeProject(root, kotlinDsl = file.endsWith(".kts"))
            val build = root.resolve(file)
            val snippet = "$common\n$specific\n"
            build.writeText(build.readText() + snippet)
            val result = migrate(root)
            assertEquals(0, result.totalErrors, "$file $result")
            assertTrue(build.readText().endsWith(snippet))
        }
    }

    @Test
    fun rejectsGradleReceiverShadowsInLaterGroovyDeclarators() {
        for ((i, declaration) in listOf(
            "java.lang.Object n = 0, project\n= [:].withDefault { '1.21.1' }",
            "java.lang.Object n = 0, project \\\n= [:].withDefault { '1.21.1' }",
            "java.lang.Object n = 0, project \\\r\n= [:].withDefault { '1.21.1' }",
            "java.lang.Object n = 0, rootProject",
            "java.lang.Object extra, n = 1",
            "dependencies /* assignment */\n= handler",
            "(n,\n ext)\n= values",
            "def (project, x) = values",
            "def val = { x -> [x] }; val(project)[0]; def (project, n) = values",
            "for (java.lang.Object project\n in values) { println project }",
            "for (Object dependencies : handlers) { println dependencies }",
            "values.each { rootProject,\n n -> println n }",
            "def fn = (n, java.lang.Object extra) -> n",
            "def n = 0, project = [:].withDefault { '1.21.1' }",
            "def n = [1, 2], m = 0,\n    rootProject = [:]",
            "def n = { -> 0 }, ext = [:]",
            "def n = 0, extra, m = 1",
            "def n = 0, m = 1, project = [:], other = 2",
        ).withIndex()) {
            val case = tempDir.resolve("receiver-shadow-$i")
            val root = case.resolve("input")
            writeProject(root)
            val build = root.resolve("build.gradle")
            build.writeText(build.readText().replace("dependencies {", "$declaration\ndependencies {"))
            val result = refused(case, root, case.resolve("output"), false)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES &&
                    "Shadowed Gradle receiver" in it.reason
            }, "$declaration $result")
        }
    }

    @Test
    fun rejectsMultilineKotlinReceiverBindings() {
        for ((i, declaration) in listOf(
            "val (n,\n `project`) = pair",
            "val (project, x) = pair",
            "var (project, x) = pair",
            "for ((project, x) in list) { println(x) }",
            "var (project) = pair",
            "for ((n, extra) in pairs) { println(n) }",
            "for ((n: Int, extra: Any) in pairs) { println(n) }",
            "pairs.forEach { (dependencies, n) -> println(n) }",
            "values.forEach { rootProject: Any,\n n: Any -> println(n) }",
            "`ext`\n= other",
        ).withIndex()) {
            val case = tempDir.resolve("kotlin-shadow-$i")
            val root = case.resolve("input")
            writeProject(root, kotlinDsl = true)
            val build = root.resolve("build.gradle.kts")
            build.writeText(build.readText() + declaration + "\n")
            val result = refused(case, root, case.resolve("output"), false)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == Fabric262GradleAndResourcePass.RULE_GRADLE_PROPERTIES &&
                    "Shadowed Gradle receiver" in it.reason
            }, "$declaration $result")
        }
    }

    @Test
    fun verifiesEveryTopLevelMinecraftAdditionAlongsideBlockDependencies() {
        for (kotlin in listOf(false, true)) {
            val case = tempDir.resolve("add-$kotlin")
            val root = case.resolve("input")
            writeProject(root, kotlinDsl = kotlin)
            val file = root.resolve(if (kotlin) "build.gradle.kts" else "build.gradle")
            val original = file.readText()
            val extra = """dependencies.add("minecraft", "com.mojang:minecraft:26.1.2")"""
            file.writeText(original + extra.replace("26.1.2", "1.21.1"))
            refused(case, root, case.resolve("output"), false)
            file.writeText(original + extra + "\n")
            val result = migrate(root)
            assertEquals(0, result.totalErrors, result.toString())
            assertTrue(extra.replace("26.1.2", "26.2") in file.readText())
            assertFalse("com.mojang:minecraft:26.1.2" in file.readText())
        }
    }

    @Test
    fun multilinePropertyBelongsToGradlePhase() {
        val root = tempDir.resolve("input")
        writeProject(root)
        val props = root.resolve("gradle.properties")
        props.writeText(props.readText() + "value=one\\\ntwo\n")
        val pass = refused(tempDir, root, null, false).passResults.last()
        assertTrue(pass.passName.endsWith("Gradle & Resources"))
        assertEquals(Path.of("gradle.properties"), pass.refusals.single().file)
        assertTrue(pass.refusals.single().reason.contains("multiline Gradle property"))
    }

    @Test
    fun parsedSourceRootsRespectReplacementAdditionAndClientScope() {
        val root = tempDir.resolve("roots")
        writeProject(root, javaFiles = mapOf("Excluded.java" to "class Excluded {"))
        for (dir in listOf("src/client/java", "old", "alternate", "additional", "more")) {
            Files.createDirectories(root.resolve(dir))
        }
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + """
            loom { mods { demo { sourceSet sourceSets.main } } }
            sourceSets.main.java.srcDirs = [file('old')]
            sourceSets { main { java { setSrcDirs(['alternate']) } } }
            sourceSets.main.java.srcDir file('additional')
            sourceSets.main.java.srcDirs('more')
        """.trimIndent())
        assertEquals(listOf("alternate", "additional", "more", "src/client/java").map { root.resolve(it) },
            Fabric262ProjectLayout.inspect(root).javaRoots)
        root.resolve("alternate/Good.java").writeText(convertible)
        assertEquals(0, migrate(root).totalErrors)
        assertTrue("Vec3.atCenterOf(pos)" in root.resolve("alternate/Good.java").readText())
        assertEquals("class Excluded {", root.resolve("src/main/java/Excluded.java").readText())
        build.writeText(build.readText() + "\nsourceSets.main.java.srcDirs = ['missing']\n")
        assertEquals(listOf(root.resolve("src/client/java")), Fabric262ProjectLayout.inspect(root).javaRoots)
    }

    @Test
    fun rejectsShadowedFileAndProjectDirAcrossTheBuild() {
        for ((i, declaration) in listOf(
            "def file = { ignored -> new File('redirected') }",
            "Closure file = { ignored -> new File('redirected') }",
            "ext { file = { ignored -> new File('redirected') } }",
            "def file(String path) { new File('redirected') }",
            "def n = 0, file = { ignored -> new File(projectDir, 'redirected') }",
            "groovy.lang.Closure<?> n = null, file = { ignored -> new File('redirected') }",
            "def n = { -> 0 }, m = [1, 2], file = { ignored -> new File('redirected') }",
            "def n = 0, m = 1, projectDir = new File('redirected')",
            "afterEvaluate { def n = 0, file = { ignored -> new File('redirected') } }",
            "afterEvaluate { projectDir -> println projectDir }",
            "ext { projectDir = new File('redirected') }",
            "val file: (String) -> File = { File(\"redirected\") }",
        ).withIndex()) {
            val case = tempDir.resolve("file-shadow-$i")
            val root = case.resolve("input")
            val kotlinDsl = declaration.startsWith("val ")
            writeProject(root, kotlinDsl = kotlinDsl)
            val file = root.resolve(if (kotlinDsl) "build.gradle.kts" else "build.gradle")
            val script = file.readText() + declaration + "\n"
            Files.createDirectories(root.resolve("extra"))
            file.writeText(script + """sourceSets.main.java.srcDir(file("extra"))""")
            kotlin.test.assertFailsWith<IllegalArgumentException> { Fabric262ProjectLayout.inspect(root) }
            refused(case, root, case.resolve("output"), false)
            file.writeText(script + """sourceSets.main.java.srcDir("extra")""")
            kotlin.test.assertFailsWith<IllegalArgumentException> { Fabric262ProjectLayout.inspect(root) }
        }
    }

    @Test
    fun commasInsideInitializersAndQuotedCallsDoNotDeclareGradleBindings() {
        val root = tempDir.resolve("ordinary-declarators")
        writeProject(root)
        Files.createDirectories(root.resolve("extra"))
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + """
            def n = [1, projectDir], other = new File(projectDir, 'foo'), more = file('bar')
            def receivers = [project, rootProject, ext], nested = Arrays.asList(1, project)
            def example = 'rootProject.dependencies.add("minecraft", "com.mojang:minecraft:1.21.1")'
            sourceSets.main.java.srcDir(file('extra'))
        """.trimIndent())
        assertTrue(root.resolve("extra") in Fabric262ProjectLayout.inspect(root).javaRoots)
        assertEquals(0, migrate(root).totalErrors)
    }

    @Test
    fun rejectsForeignAndDynamicSourceSets() {
        for ((i, declaration) in listOf(
            "other.sourceSets.main.java.srcDir('extra')",
            "subprojects { sourceSets { main { java.srcDirs = ['extra'] } } }",
            "sourceSets[which].java.setSrcDirs(['extra'])",
            "sourceSets { main { java.srcDir(file(variable)) } }",
            "sourceSets.main.resources.srcDirs = generated",
            "sourceSets.main.java.srcDir('valid' + suffix)",
            "sourceSets { configureEach { java.srcDir('extra') } }",
        ).withIndex()) {
            val case = tempDir.resolve("roots-$i")
            val root = case.resolve("input")
            writeProject(root)
            val build = root.resolve("build.gradle")
            build.writeText(build.readText() + declaration)
            refused(case, root, null, false)
        }
    }

    @Test
    fun requiredMixinSelectorsMustBeEntirelyLiteralEvenWithSyntheticJars() {
        val jar = writeSyntheticTargetJar(Files.createDirectory(tempDir.resolve("selectors-sdk")))
        val sdk = Fabric262SdkContext(sourceJarOverride = jar, targetJarOverride = jar)
        val selectors = listOf(
            """@Inject(method = NAME, at = @At("HEAD"))""",
            """@Inject(method = {"setScreen", NAME}, at = @At("HEAD"))""",
            """@Inject(method = "set" + "Screen", at = @At("HEAD"))""",
            """@Inject(method = {}, at = @At("HEAD"))""",
            """@Redirect(method = "setScreen", at = @At(value = "INVOKE", target = NAME))""",
            """@Inject(method = "setScreen", at = @At(value = "INVOKE", desc = @Desc(value = NAME)))""",
            """@Inject(method = "setScreen", at = @At(value = "INVOKE", desc = @Desc(NAME)))""",
            """@Inject(method = "setScreen", at = @At(value = "INVOKE", desc = @Desc(value = "call", owner = OWNER)))""",
            """@Inject(method = "setScreen", at = @At(value = "INVOKE", desc = @Desc(value = "call", args = {int.class, ARG})))""",
            """@Inject(method = "setScreen", at = @At(value = "FIELD", desc = @Desc(value = "field", ret = RET)))""",
            """@Inject(method = "setScreen", at = @At(value = "INVOKE", desc = @Desc(value = "call", id = NAME)))""",
            """@Inject(method = "setScreen", at = @At(value = "INVOKE", desc = DYNAMIC))""",
            """@Inject(method = "setScreen", at = @At(value = "INVOKE", desc = @Desc("tick")))""",
            """@Inject(method = "setScreen", at = {@At("HEAD"), @At(value = "INVOKE", desc = @Desc("a" + "b"))})""",
            """@Inject(method = "setScreen", at = @At(value = "INVOKE", desc = @Desc(NAME)), require = 0)""",
            """@Invoker(NAME)""",
            """@Accessor(value = NAME)""",
            """@Inject(method = NAME, at = @At("HEAD"), require = 0)""",
        )
        for ((i, selector) in selectors.withIndex()) {
            val root = tempDir.resolve("selector-$i")
            writeProject(root, javaFiles = mapOf("M.java" to """
                import net.minecraft.client.gui.Gui;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.injection.*;
                import org.spongepowered.asm.mixin.gen.*;
                @Mixin(Gui.class) class M {
                    static final String NAME = "setScreen";
                    $selector void onScreen() {}
                }
            """.trimIndent()))
            val before = snapshot(root)
            val result = Fabric262ApiPass(sdk).apply(root)
            assertEquals(before, snapshot(root))
            if ("require = 0" in selector) assertTrue(result.refusals.isEmpty(), result.toString())
            else assertTrue(result.refusals.any {
                it.ruleId == Fabric262ApiPass.RULE_MIXIN_TARGET_VERIFICATION &&
                    "[AMBIGUOUS_TARGET]" in it.reason && "selector" in it.reason
            }, "$selector $result")
        }
    }

    @Test
    fun verifiesAtDescOnTheOriginalAndAppendedInjectOverloads() {
        val owner = "net/minecraft/client/gui/components/PlayerTabOverlay"
        val original = "render(I)V"
        val extended = "render(II)V"
        fun jar(name: String, calls: Map<String, String>): Path {
            val jar = tempDir.resolve("$name.jar")
            JarOutputStream(Files.newOutputStream(jar)).use { out ->
                out.putNextEntry(JarEntry("$owner.class"))
                out.write(minimalClassBytes(owner, emptyList(), calls.keys.toList(),
                    methodInvokes = calls.mapValues { (_, method) -> listOf(Triple(owner, method, "()V")) }))
                out.closeEntry()
            }
            return jar
        }
        val source = jar("source", mapOf(original to "tick"))
        val target = jar("target", mapOf(extended to "tick"))
        val wrongSource = jar("wrong-source", mapOf(original to "other", extended to "tick"))
        val wrongTarget = jar("wrong-target", mapOf(extended to "other", "render(J)V" to "tick"))
        for ((i, scenario) in listOf(
            Triple(source, target, null),
            Triple(wrongSource, target, "[AMBIGUOUS_TARGET]"),
            Triple(source, wrongTarget, "[NON_LOSSLESS_FEATURE]"),
        ).withIndex()) {
            val (src, dst, reason) = scenario
            val root = tempDir.resolve("appended-desc-$i")
            writeProject(root, javaFiles = mapOf("M.java" to """
                import net.minecraft.client.gui.components.PlayerTabOverlay;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.injection.*;
                import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                @Mixin(PlayerTabOverlay.class) class M {
                    @Inject(method = "$original", at = @At(value = "INVOKE", desc = @Desc("tick")))
                    void onRender(int first, CallbackInfo ci) {}
                    @Inject(method = "$original", at = @At(value = "INVOKE", desc = @Desc("tick")))
                    void onRenderAgain(int second, CallbackInfo ci) {}
                }
            """.trimIndent()))
            val before = snapshot(root)
            val sdk = Fabric262SdkContext(sourceJarOverride = src, targetJarOverride = dst)
            val result = Fabric262ApiPass(sdk).apply(root)
            if (reason == null) {
                assertTrue(result.refusals.isEmpty(), result.toString())
                val output = root.resolve("src/main/java/M.java").readText()
                assertTrue("\"$extended\"" in output && "\"$original\"" !in output, output)
                assertTrue("int first, int mpAppendedArg0, CallbackInfo ci" in output, output)
                assertTrue("int second, int mpAppendedArg0, CallbackInfo ci" in output, output)
            } else {
                assertEquals(before, snapshot(root))
                assertTrue(result.refusals.any {
                    it.ruleId == Fabric262ApiPass.RULE_MIXIN_TARGET_VERIFICATION &&
                        reason in it.reason && "@Desc" in it.reason
                }, result.toString())
            }
        }
    }

    @Test
    fun checksLiteralAtDescriptorsAgainstBothSdkInstructionTables() {
        val owner = "net/minecraft/client/gui/components/PlayerTabOverlay"
        fun makeJar(name: String, includeRemoved: Boolean): Path {
            val jar = tempDir.resolve(name)
            val calls = buildList {
                add(Triple(owner, "tick", "()V"))
                add(Triple("java/lang/String", "indexOf", "(Ljava/lang/String;I)I"))
                add(Triple(owner, "read", "([I)Ljava/lang/Object;"))
                if (includeRemoved) add(Triple(owner, "removed", "()V"))
            }
            JarOutputStream(Files.newOutputStream(jar)).use { out ->
                out.putNextEntry(JarEntry("$owner.class"))
                out.write(minimalClassBytes(owner, emptyList(), listOf("render"),
                    methodInvokes = mapOf("render" to calls)))
                out.closeEntry()
            }
            return jar
        }
        val sdk = Fabric262SdkContext(sourceJarOverride = makeJar("source.jar", true),
            targetJarOverride = makeJar("target.jar", false))
        val cases = listOf(
            """@Desc("tick")""" to null,
            """@Desc(value = "read", args = int[].class, ret = Object.class)""" to null,
            """@Desc(value = "indexOf", owner = String.class, args = {String.class, int.class}, ret = int.class)""" to null,
            """@Desc(value = "tick", owner = String.class)""" to "[AMBIGUOUS_TARGET]",
            """@Desc(value = "tick", args = int.class)""" to "[AMBIGUOUS_TARGET]",
            """@Desc(value = "tick", ret = boolean.class)""" to "[AMBIGUOUS_TARGET]",
            """@Desc(value = "tick", min = COUNT)""" to "[AMBIGUOUS_TARGET]",
            """@Desc(value = "tick", next = @Next(value = NAME))""" to "[AMBIGUOUS_TARGET]",
            """@Desc("removed")""" to "[NON_LOSSLESS_FEATURE]",
        )
        for ((i, pair) in cases.withIndex()) {
            val (desc, reason) = pair
            val root = tempDir.resolve("descriptor-$i")
            writeProject(root, javaFiles = mapOf("M.java" to """
                import net.minecraft.client.gui.components.PlayerTabOverlay;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.injection.*;
                @Mixin(PlayerTabOverlay.class) class M {
                    static final int COUNT = 1;
                    static final String NAME = "tick";
                    @Inject(method = "render", at = @At(value = "INVOKE", desc = $desc))
                    void onRender() {}
                }
            """.trimIndent()))
            val before = snapshot(root)
            val result = Fabric262ApiPass(sdk).apply(root)
            assertEquals(before, snapshot(root))
            if (reason == null) assertTrue(result.refusals.isEmpty(), "$desc $result")
            else assertTrue(result.refusals.any {
                it.ruleId == Fabric262ApiPass.RULE_MIXIN_TARGET_VERIFICATION && reason in it.reason
            }, "$desc $result")
        }
    }

    @Test
    fun requiredMixinTargetsNeedUniqueResolutionAndBothMemberTables() {
        val prefix = "import org.spongepowered.asm.mixin.Mixin;\n"
        for ((i, annotation) in listOf("@Mixin(Unknown.class)", "@Mixin(targets = name)",
            """@Mixin(targets = {"demo.A", "demo.B"})""", """@Mixin(targets = "demo.Absent")""").withIndex()) {
            val case = tempDir.resolve("mixin-proof-$i")
            val root = case.resolve("input")
            writeProject(root, javaFiles = mapOf("M.java" to "$prefix$annotation class M {}"))
            val result = refused(case, root, null, false)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == Fabric262ApiPass.RULE_MIXIN_TARGET_VERIFICATION &&
                    it.reason.contains(if (i == 3) "[MISSING_SDK_TABLE]" else "[AMBIGUOUS_TARGET]")
            })
        }
        val root = tempDir.resolve("optional-mixin")
        writeProject(root, javaFiles = mapOf(
            "Foreign.java" to "import other.Mixin; @Mixin(Unknown.class) class Foreign {}",
            "Soft.java" to prefix + """@org.spongepowered.asm.mixin.Pseudo @Mixin(targets = "other.Soft") class Soft {}""",
            "Optional.java" to "package com.synth.demo.mixin;\n" + prefix + "@Mixin(Unknown.class) class Optional {}",
        ))
        root.resolve("src/main/resources/demo.mixins.json").writeText(
            """{"required":false,"package":"com.synth.demo.mixin","mixins":["Optional"]}""")
        val result = migrate(root)
        assertEquals(0, result.totalErrors, result.toString())
    }

    @Test
    fun duplicateSdkIdsAreRejectedEvenAtTheSameVersion() {
        val jars = (1..2).map { i ->
            val path = tempDir.resolve("library-$i.jar")
            JarOutputStream(Files.newOutputStream(path)).use { jar ->
                jar.putNextEntry(JarEntry("fabric.mod.json"))
                jar.write("""{"id":"library","version":"1.0"}""".toByteArray())
                jar.closeEntry()
            }
            path
        }
        val sdk = Fabric262SdkContext()
        assertEquals("1.0", sdk.indexMods(jars.take(1)).getValue("library").version)
        kotlin.test.assertFailsWith<IllegalArgumentException> { sdk.indexMods(jars) }
    }

    @Test
    fun `refuses unparseable Java source cleanly`() {
        val proj = tempDir.resolve("broken-java")
        writeProject(
            proj,
            javaFiles = mapOf("com/synth/demo/Broken.java" to "public class Broken { void x( {"),
        )
        val res = Fabric262ApiPass(Fabric262SdkContext(null)).apply(proj)
        assertTrue(res.refusals.any { it.ruleId == Fabric262ApiPass.RULE_PARSE_CHECK })
    }
}
