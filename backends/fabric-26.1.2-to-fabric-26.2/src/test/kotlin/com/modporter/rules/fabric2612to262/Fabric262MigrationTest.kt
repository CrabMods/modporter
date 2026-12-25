package com.modporter.rules.fabric2612to262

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
                    id '$loomPlugin' version '$loomVersionSpec'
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
            val mNameIdx = addUtf8(m)
            val mDescIdx = methodDescs[m]?.let { addUtf8(it) } ?: defaultMethodDescIdx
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
        assertTrue(build.contains("version '\${loom_version}'"))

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
        val res = Fabric262ApiPass(Fabric262SdkContext(targetJarOverride = dstJar)).apply(proj)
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
        val res = Fabric262ApiPass(Fabric262SdkContext(targetJarOverride = dstJar)).apply(proj)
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

        // Case 1: Missing @At(INVOKE), missing target method, missing @Shadow field -> all refused with [MISSING_TARGET_SDK]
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
            resBad.refusals.any { it.ruleId == Fabric262ApiPass.RULE_MIXIN_TARGET_VERIFICATION && it.reason.contains("[MISSING_TARGET_SDK]") && it.reason.contains("isEncrypted") },
            "Expected missing @At(INVOKE) refusal, got: ${resBad.refusals}"
        )
        assertTrue(
            resBad.refusals.any { it.ruleId == Fabric262ApiPass.RULE_MIXIN_TARGET_VERIFICATION && it.reason.contains("[MISSING_TARGET_SDK]") && it.reason.contains("removedHelper") },
            "Expected missing target method refusal, got: ${resBad.refusals}"
        )
        assertTrue(
            resBad.refusals.any { it.ruleId == Fabric262ApiPass.RULE_MIXIN_TARGET_VERIFICATION && it.reason.contains("[MISSING_TARGET_SDK]") && it.reason.contains("gui") },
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
