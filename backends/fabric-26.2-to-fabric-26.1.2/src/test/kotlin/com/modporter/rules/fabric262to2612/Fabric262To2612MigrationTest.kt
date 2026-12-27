package com.modporter.rules.fabric262to2612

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

class Fabric262To2612MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun writeProject(
        root: Path,
        kotlinDsl: Boolean = false,
        loomPlugin: String = "net.fabricmc.fabric-loom",
        loomVersionSpec: String = "1.20.2",
        loomPropVersion: String? = null,
        mcRange: String = "~26.2",
        loaderRange: String = ">=0.20.1",
        packMcmeta: String? = null,
        javaFiles: Map<String, String> = emptyMap(),
    ) {
        Files.createDirectories(root.resolve("src/main/resources/assets/demo"))
        Files.createDirectories(root.resolve("src/main/resources/data/demo"))
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.9.4-bin.zip\n" +
                "distributionSha256Sum=b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b\n"
        )
        val propsBody = buildString {
            appendLine("minecraft_version=26.2")
            appendLine("loader_version=0.20.1")
            appendLine("fabric_version=0.161.2+26.2")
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
                    minecraft("com.mojang:minecraft:26.2")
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
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","mixins":["demo.mixins.json"],"depends":{"fabricloader":"$loaderRange","minecraft":"$mcRange","java":">=25"}}"""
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

    private fun minimalClassBytes(
        internalName: String,
        fields: List<String>,
        methods: List<String>,
        methodDescs: Map<String, String> = emptyMap(),
        methodInvokes: Map<String, List<Triple<String, String, String>>> = emptyMap(),
        interfaces: List<String> = emptyList(),
        varargsMethods: Set<String> = emptySet(),
        parentName: String = "java/lang/Object",
        methodSignature: String? = null,
        methodSignatures: Map<String, String> = emptyMap(),
        methodAccess: Int = 1,
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        val cpEntries = mutableListOf<Pair<Int, Any>>()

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
        val superClassIdx = addClass(parentName)
        val hasAnySig = methodSignature != null || methodSignatures.isNotEmpty()
        val signatureName = if (hasAnySig) addUtf8("Signature") else -1
        val ifaceClassIdxs = interfaces.map { addClass(it) }
        val intDescIdx = addUtf8("I")
        val defaultMethodDescIdx = addUtf8("()V")
        val codeAttrUtf8Idx = if (methodInvokes.isNotEmpty()) addUtf8("Code") else -1

        val fieldNameIdxs = fields.map { addUtf8(it) }
        val methodMeta = methods.map { m ->
            val mNameIdx = addUtf8(m)
            val mDescIdx = methodDescs[m]?.let { addUtf8(it) } ?: defaultMethodDescIdx
            val invokeCpIdxs = methodInvokes[m]?.map { (owner, name, desc) -> addMethodRef(owner, name, desc) }
            val sigIdx = (methodSignatures[m] ?: methodSignature)?.let { addUtf8(it) } ?: -1
            val access = if (m in varargsMethods) 0x0081 else methodAccess
            listOf(mNameIdx, access, mDescIdx, invokeCpIdxs, sigIdx)
        }

        dos.writeInt(0xCAFEBABE.toInt())
        dos.writeShort(0)
        dos.writeShort(65)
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

        dos.writeShort(0x0021)
        dos.writeShort(thisClassIdx)
        dos.writeShort(superClassIdx)
        dos.writeShort(ifaceClassIdxs.size)
        for (iIdx in ifaceClassIdxs) {
            dos.writeShort(iIdx)
        }

        dos.writeShort(fields.size)
        for (fIdx in fieldNameIdxs) {
            dos.writeShort(0x0002)
            dos.writeShort(fIdx)
            dos.writeShort(intDescIdx)
            dos.writeShort(0)
        }

        dos.writeShort(methods.size)
        for (meta in methodMeta) {
            val mNameIdx = meta[0] as Int
            val access = meta[1] as Int
            val mDescIdx = meta[2] as Int
            @Suppress("UNCHECKED_CAST")
            val invokeCpIdxs = meta[3] as List<Int>?
            val sigIdx = meta[4] as Int
            dos.writeShort(access)
            dos.writeShort(mNameIdx)
            dos.writeShort(mDescIdx)
            if (invokeCpIdxs != null) {
                val codeBytes = ByteArrayOutputStream()
                for (cpIdx in invokeCpIdxs) {
                    codeBytes.write(182) // invokevirtual
                    codeBytes.write((cpIdx ushr 8) and 0xFF)
                    codeBytes.write(cpIdx and 0xFF)
                }
                codeBytes.write(177) // return
                val code = codeBytes.toByteArray()
                dos.writeShort(1) // 1 attr: Code
                dos.writeShort(codeAttrUtf8Idx)
                dos.writeInt(12 + code.size)
                dos.writeShort(2) // max_stack
                dos.writeShort(2) // max_locals
                dos.writeInt(code.size)
                dos.write(code)
                dos.writeShort(0) // exceptions
                dos.writeShort(0) // sub-attrs
            } else if (sigIdx >= 0) {
                dos.writeShort(1)
                dos.writeShort(signatureName)
                dos.writeInt(2)
                dos.writeShort(sigIdx)
            } else {
                dos.writeShort(0)
            }
        }
        dos.writeShort(0)
        dos.flush()
        return baos.toByteArray()
    }

    private fun writeSyntheticJar(jarPath: Path, classes: Map<String, ByteArray>) {
        JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
            for ((internalName, bytes) in classes) {
                jos.putNextEntry(JarEntry("$internalName.class"))
                jos.write(bytes)
                jos.closeEntry()
            }
        }
    }

    private fun writeSyntheticModJar(jarPath: Path, modId: String, version: String): Path {
        JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
            jos.putNextEntry(JarEntry("fabric.mod.json"))
            jos.write("""{"schemaVersion":1,"id":"$modId","version":"$version"}""".toByteArray())
            jos.closeEntry()
        }
        return jarPath
    }

    private fun builderFixture(
        name: String,
        target: Boolean,
        descriptor: String = "(Lnet/minecraft/tags/TagKey;)Lnet/minecraft/data/tags/TagAppender;",
        badGeneric: Boolean = false,
        access: Int = 4,
    ): Path {
        val provider = "net/fabricmc/fabric/api/datagen/v1/provider/FabricTagsProvider"
        val block = provider + "\$BlockTagsProvider"
        val mid = provider + "\$FabricIntrinsicHolderTagsProvider"
        val tag = "Lnet/minecraft/tags/TagKey"
        val app = "net/minecraft/data/tags/TagAppender"
        val key = "Lnet/minecraft/resources/ResourceKey"
        val b = "Lnet/minecraft/world/level/block/Block;"
        val special = "Lnet/minecraft/data/tags/BlockItemTagAppender"
        val generic = if (target && !badGeneric) "$key<TT;>;TT;" else "TT;"
        val tables = mutableMapOf(
            provider to minimalClassBytes(
                provider, emptyList(), listOf("builder"),
                mapOf("builder" to descriptor),
                methodSignature = "($tag<TT;>;)L$app<$generic>;",
                methodAccess = access,
            ),
            app to minimalClassBytes(
                app, emptyList(), listOf("addOptionalTag", "addAll"),
                mapOf(
                    "addOptionalTag" to "($tag;)L$app;",
                    "addAll" to "(Ljava/util/Collection;)L$app;",
                ),
                methodSignatures = mapOf(
                    "addOptionalTag" to "($tag<TT;>;)L$app<" + (if (target) "TE;TT;" else "TT;") + ">;",
                    "addAll" to "(Ljava/util/Collection<" + (if (target) "TE;" else "$key<TT;>;") + ">;)L$app<" + (if (target) "TE;TT;" else "TT;") + ">;",
                ),
            ),
        )
        if (target) {
            tables[block] = minimalClassBytes(block, emptyList(), emptyList(), parentName = mid)
            tables[mid] = minimalClassBytes(mid, emptyList(), emptyList(), parentName = provider)
        } else {
            tables[block] = minimalClassBytes(
                block, emptyList(), listOf("builder"),
                mapOf("builder" to "($tag;)$special;"),
                parentName = provider,
                methodSignature = "($tag<$b>;)$special<$b>;",
                methodAccess = 4,
            )
        }
        return tempDir.resolve("$name.jar").also { writeSyntheticJar(it, tables) }
    }

    @Test
    fun pairedBuilderRejectsAbsentWrongErasedAndWrongGenericContractsAndEscapes() {
        val validSource = builderFixture("good-source", false)
        val validTarget = builderFixture("good-target", true)
        val call = "builder(BlockTags.MINEABLE_WITH_PICKAXE).addOptionalTag(BlockTags.LEAVES);"
        fun checkCase(name: String, source: Path?, target: Path?, expected: String, body: String = call) {
            val dir = tempDir.resolve("case-$name")
            val file = "com/synth/demo/Provider.java"
            writeProject(
                dir,
                javaFiles = mapOf(
                    file to """
                        package com.synth.demo;
                        import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;
                        import net.minecraft.tags.BlockTags;
                        class Provider extends FabricTagsProvider.BlockTagsProvider {
                            void work() { $body }
                        }
                    """.trimIndent(),
                ),
            )
            val input = dir.resolve("src/main/java/$file")
            val before = input.readText()
            val result = Fabric262To2612ApiPass(
                Fabric262To2612SdkContext(sourceJarOverride = source, targetJarOverride = target)
            ).apply(dir)
            assertTrue(
                result.refusals.any {
                    it.ruleId == Fabric262To2612ApiPass.RULE_UNSUPPORTED_LOADER_REFUSAL &&
                        it.reason.contains(expected)
                },
                "$name " + result.refusals,
            )
            assertEquals(before, input.readText())
        }
        checkCase("empty", null, null, "[MISSING_TARGET_SDK]")
        checkCase("no-source", null, validTarget, "[MISSING_SOURCE_SDK]")
        checkCase("arity", validSource, builderFixture("arity", true, "()V"), "[MISSING_TARGET_SDK]")
        checkCase(
            "parameter", validSource,
            builderFixture("parameter", true, "(Ljava/lang/Object;)Lnet/minecraft/data/tags/TagAppender;"),
            "[MISSING_TARGET_SDK]",
        )
        checkCase(
            "return", validSource,
            builderFixture("return", true, "(Lnet/minecraft/tags/TagKey;)Ljava/lang/Object;"),
            "[MISSING_TARGET_SDK]",
        )
        checkCase("generic", validSource, builderFixture("generic", true, badGeneric = true), "[MISSING_TARGET_SDK]")
        checkCase("static", validSource, builderFixture("static", true, access = 9), "[MISSING_TARGET_SDK]")
        checkCase("private", validSource, builderFixture("private", true, access = 2), "[MISSING_TARGET_SDK]")
        checkCase("wrong-source", builderFixture("wrong-source", false, "()V"), validTarget, "[MISSING_SOURCE_SDK]")
        checkCase("escape", validSource, validTarget, "[NON_LOSSLESS_FEATURE]", "var x = $call")
        checkCase(
            "unsupported", validSource, validTarget, "[NON_LOSSLESS_FEATURE]",
            "builder(BlockTags.LEAVES).add(unknown());",
        )
        checkCase(
            "addAll-non-key-list", validSource, validTarget, "[NON_LOSSLESS_FEATURE]",
            "java.util.List<net.minecraft.world.level.block.Block> bs = null; builder(BlockTags.LEAVES).addAll(bs);",
        )

        // Positive: builder(TagKey).addAll(keys(...)) with List<ResourceKey<Block>> passes paired-SDK verification
        val dirAddAllOk = tempDir.resolve("case-addAll-key-list-ok")
        writeProject(
            dirAddAllOk,
            javaFiles = mapOf(
                "com/synth/demo/AddAllProvider.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;
                    import net.minecraft.resources.ResourceKey;
                    import net.minecraft.tags.BlockTags;
                    import net.minecraft.world.level.block.Block;
                    class AddAllProvider extends FabricTagsProvider.BlockTagsProvider {
                        private static List<ResourceKey<Block>> keys(Block... bs) { return List.of(); }
                        void work(Block a, Block b) {
                            builder(BlockTags.MINEABLE_WITH_PICKAXE).addAll(keys(a, b));
                        }
                    }
                """.trimIndent(),
            ),
        )
        val addAllOkRes = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = validSource, targetJarOverride = validTarget)
        ).apply(dirAddAllOk)
        assertTrue(addAllOkRes.refusals.isEmpty(), "${addAllOkRes.refusals}")
    }

    private fun targetSdkWithLoaderAndFapi(): Fabric262To2612SdkContext {
        val loaderJar = writeSyntheticModJar(tempDir.resolve("fabric-loader-0.19.5.jar"), "fabricloader", "0.19.5")
        val fapiJar = writeSyntheticModJar(tempDir.resolve("fabric-api-0.155.5+26.1.2.jar"), "fabric-api", "0.155.5+26.1.2")
        return Fabric262To2612SdkContext(targetClasspathOverride = listOf(loaderJar, fapiJar))
    }

    @Test
    fun `backports Groovy Fabric 26_2 project metadata, loom_version, 26_2_x range, and pack format to 26_1_2`() {
        val dir = tempDir.resolve("groovy-proj")
        writeProject(
            dir,
            kotlinDsl = false,
            loomVersionSpec = "\${loom_version}",
            loomPropVersion = "1.20.2",
            mcRange = "26.2.x",
            packMcmeta = """{"pack":{"description":"Demo","min_format":[88,0],"max_format":[107,1]}}""",
        )

        val pass = Fabric262To2612GradleAndResourcePass(targetSdkWithLoaderAndFapi())
        val result = pass.apply(dir)

        assertEquals(0, result.errorCount, "Unexpected errors/refusals: ${result.errors} ${result.refusals}")
        assertTrue(result.refusals.isEmpty(), "Unexpected refusals: ${result.refusals}")
        val wrapper = dir.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        assertTrue(wrapper.contains("gradle-9.5.0-bin.zip"), wrapper)
        assertTrue(wrapper.contains("553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746"), wrapper)

        val props = dir.resolve("gradle.properties").readText()
        assertTrue(props.contains("minecraft_version=26.1.2"), props)
        assertTrue(props.contains("loom_version=1.17.21"), props)

        val fmj = dir.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("26.1.x"), fmj)
        assertTrue(fmj.contains(">=0.19.5"), fmj)

        val mixinJson = dir.resolve("src/main/resources/demo.mixins.json").readText()
        assertTrue(mixinJson.contains("\"JAVA_25\""), mixinJson)

        val mcmeta = dir.resolve("src/main/resources/pack.mcmeta").readText()
        assertTrue(mcmeta.contains("84"), mcmeta)
        assertTrue(mcmeta.contains("101"), mcmeta)
    }

    @Test
    fun `backports Kotlin DSL Fabric 26_2 project to Loom 1_17_21 and bounded SemVer ranges`() {
        val dir = tempDir.resolve("kts-proj")
        writeProject(dir, kotlinDsl = true, loomVersionSpec = "1.20.2")
        dir.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":[">=26.2","<26.3"],"java":">=25"}}"""
        )

        val sdk = targetSdkWithLoaderAndFapi()
        val result = Fabric262To2612GradleAndResourcePass(sdk).apply(dir)
        assertEquals(0, result.errorCount, "Unexpected errors/refusals: ${result.errors} ${result.refusals}")
        val kts = dir.resolve("build.gradle.kts").readText()
        assertTrue(kts.contains("""id("net.fabricmc.fabric-loom") version "1.17.21""""), kts)
        assertTrue(kts.contains("""minecraft("com.mojang:minecraft:26.1.2")"""), kts)
        val fmj = dir.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains(">=26.1.2") && fmj.contains("<26.2"), fmj)

        // Open-ended >=26.2 excludes 26.1.2 -> must become >=26.1.2; * stays *
        val dirOpen = tempDir.resolve("open-range")
        writeProject(dirOpen, mcRange = ">=26.2")
        val resOpen = Fabric262To2612GradleAndResourcePass(sdk).apply(dirOpen)
        assertEquals(0, resOpen.errorCount, "${resOpen.refusals}")
        assertTrue(dirOpen.resolve("src/main/resources/fabric.mod.json").readText().contains(">=26.1.2"))

        val dirStar = tempDir.resolve("star-range")
        writeProject(dirStar, mcRange = "*", loaderRange = ">=0.19.0")
        val resStar = Fabric262To2612GradleAndResourcePass(sdk).apply(dirStar)
        assertEquals(0, resStar.errorCount, "${resStar.refusals}")
        assertTrue(dirStar.resolve("src/main/resources/fabric.mod.json").readText().contains("\"minecraft\":\"*\""))
    }

    @Test
    fun `refuses missing fabricloader target SDK for 0_20_x fabric_mod_json and stages zero disk writes on refusal`() {
        val dir = tempDir.resolve("missing-loader-sdk")
        writeProject(dir, mcRange = "~26.2", loaderRange = ">=0.20.1")
        val origWrapper = dir.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        val origProps = dir.resolve("gradle.properties").readText()
        val origBuild = dir.resolve("build.gradle").readText()
        val origFmj = dir.resolve("src/main/resources/fabric.mod.json").readText()
        val origMixin = dir.resolve("src/main/resources/demo.mixins.json").readText()

        val res = Fabric262To2612GradleAndResourcePass(Fabric262To2612SdkContext()).apply(dir)
        assertTrue(
            res.refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_FABRIC_MOD_JSON &&
                    it.reason.contains("[MISSING_TARGET_SDK]") &&
                    it.reason.contains("fabricloader")
            },
            "${res.refusals}"
        )
        // Atomic staged writes: zero files on disk mutated when pass records a refusal
        assertEquals(origWrapper, dir.resolve("gradle/wrapper/gradle-wrapper.properties").readText())
        assertEquals(origProps, dir.resolve("gradle.properties").readText())
        assertEquals(origBuild, dir.resolve("build.gradle").readText())
        assertEquals(origFmj, dir.resolve("src/main/resources/fabric.mod.json").readText())
        assertEquals(origMixin, dir.resolve("src/main/resources/demo.mixins.json").readText())
    }

    @Test
    fun `stages zero Java disk writes when another file in project triggers a refusal`() {
        val dir = tempDir.resolve("atomic-api-stage")
        val goodSrc = """
            package com.synth.demo;
            import net.minecraft.world.entity.EntityTypes;
            public class Good { public Object pig() { return EntityTypes.PIG; } }
        """.trimIndent() + "\n"
        val badSrc = """
            package com.synth.demo;
            import net.minecraft.world.entity.EntityTypes;
            public class Bad { public Object sulfur() { return EntityTypes.SULFUR_CUBE; } }
        """.trimIndent() + "\n"
        writeProject(
            dir,
            javaFiles = mapOf(
                "com/synth/demo/Good.java" to goodSrc,
                "com/synth/demo/Bad.java" to badSrc,
            ),
        )
        val res = Fabric262To2612ApiPass(Fabric262To2612SdkContext()).apply(dir)
        assertTrue(res.refusals.any { it.reason.contains("SULFUR_CUBE") && it.reason.contains("[MISSING_TARGET_SDK]") }, "${res.refusals}")
        assertEquals(goodSrc, dir.resolve("src/main/java/com/synth/demo/Good.java").readText())
        assertEquals(badSrc, dir.resolve("src/main/java/com/synth/demo/Bad.java").readText())
    }

    @Test
    fun `refuses fabric-loom-remap and pack_mcmeta overlays explicitly`() {
        val dirRemap = tempDir.resolve("remap-proj")
        writeProject(dirRemap, loomPlugin = "net.fabricmc.fabric-loom-remap", loomVersionSpec = "1.20.2")
        val resRemap = Fabric262To2612GradleAndResourcePass(Fabric262To2612SdkContext()).apply(dirRemap)
        assertTrue(resRemap.refusals.any { it.reason.contains("[UNSUPPORTED_LOADER_API]") && it.reason.contains("fabric-loom-remap") }, "${resRemap.refusals}")

        val dirOv = tempDir.resolve("overlays-proj")
        writeProject(
            dirOv,
            packMcmeta = """{"pack":{"description":"Demo","min_format":[88,0],"max_format":[107,1]},"overlays":{"entries":[]}}""",
        )
        val resOv = Fabric262To2612GradleAndResourcePass(targetSdkWithLoaderAndFapi()).apply(dirOv)
        assertTrue(resOv.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("overlays") }, "${resOv.refusals}")
    }

    @Test
    fun `backports bijective class renames, static relocations, collection unwrappings, delegations, LightCoords, EntitySpawnRequest, and BlendFunction losslessly`() {
        val dir = tempDir.resolve("api-backport")
        writeProject(
            dir,
            javaFiles = mapOf(
                "com/synth/demo/BackportSample.java" to """
                    package com.synth.demo;

                    import com.mojang.blaze3d.PrimitiveTopology;
                    import com.mojang.blaze3d.pipeline.BlendFunction;
                    import com.mojang.blaze3d.platform.BlendFactor;
                    import net.minecraft.advancements.triggers.CriteriaTriggers;
                    import net.minecraft.advancements.predicates.BlockPredicate;
                    import net.minecraft.advancements.predicates.entity.EntityPredicate;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.client.gui.Gui;
                    import net.minecraft.client.gui.Hud;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.client.renderer.GameRenderer;
                    import net.minecraft.client.renderer.LevelRenderer;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.tags.BlockItemTags;
                    import net.minecraft.tags.BlockTags;
                    import net.minecraft.util.LightCoordsUtil;
                    import net.minecraft.world.entity.EntitySpawnReason;
                    import net.minecraft.world.entity.EntitySpawnRequest;
                    import net.minecraft.world.entity.EntityType;
                    import net.minecraft.world.entity.EntityTypes;
                    import net.minecraft.world.entity.monster.cubemob.Slime;
                    import net.minecraft.world.item.Items;
                    import net.minecraft.world.level.BlockAndLightGetter;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.Blocks;
                    import net.minecraft.world.level.block.entity.BlockEntityTypes;
                    import net.minecraft.world.level.storage.ValueInput;

                    public class BackportSample {
                        public Object exercise(
                            Minecraft mc,
                            Screen s,
                            GameRenderer gr,
                            LevelRenderer lr,
                            BlockAndLightGetter getter,
                            BlockPos pos,
                            ValueInput input,
                            Level level,
                            Slime slime
                        ) {
                            mc.gui.setScreen(s);
                            Screen cur = mc.gui.screen();
                            boolean hidden = mc.gui.hud.isHidden();
                            mc.gui.hud.toggle();
                            int ticks = mc.gui.hud.getGuiTicks();
                            mc.gui.hud.vignetteBrightness = 0.5f;
                            Object ws = mc.gui.hud.getWaypointStyles();
                            Object rt = mc.gameRenderer.mainRenderTarget();
                            Object cam = gr.mainCamera();
                            Object cr = lr.cloudRenderer();
                            int light = LightCoordsUtil.getLightCoords(getter, pos);
                            int packed = LightCoordsUtil.pack(15, 15);
                            Object ent = EntityType.create(input, level, new EntitySpawnRequest(EntitySpawnReason.NATURAL, false));
                            Object pig = EntityTypes.PIG;
                            Object chest = BlockEntityTypes.CHEST;
                            Object nausea = Hud.NAUSEA_LOCATION;
                            Object cp = BlockTags.CONCRETE_POWDERS;
                            Block wool = Blocks.WOOL.red();
                            Block copper = Blocks.COPPER_BLOCK.weathering().exposed();
                            Object dye = Items.DYE.lime();
                            Object logs = BlockItemTags.OAK_LOGS.block();
                            Object doors = BlockItemTags.DOORS.item();
                            BlendFunction bf = new BlendFunction(BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA);
                            PrimitiveTopology topo = PrimitiveTopology.TRIANGLES;
                            Object trig = CriteriaTriggers.TICK;
                            BlockPredicate bp = null;
                            EntityPredicate ep = null;
                            return new Object[] { cur, hidden, ticks, ws, rt, cam, cr, light, packed, ent, pig, chest, nausea, cp, wool, copper, dye, logs, doors, bf, topo, trig, bp, ep, slime };
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )

        val apiResult = Fabric262To2612ApiPass(Fabric262To2612SdkContext()).apply(dir)
        assertEquals(0, apiResult.errorCount, "Unexpected API errors/refusals: ${apiResult.errors} ${apiResult.refusals}")
        assertTrue(apiResult.refusals.isEmpty(), "Unexpected API refusals: ${apiResult.refusals}")

        val valResult = Fabric262To2612ValidationPass(Fabric262To2612SdkContext()).apply(dir)
        assertEquals(0, valResult.errorCount, "Unexpected validation errors/refusals: ${valResult.errors} ${valResult.refusals}")
        assertTrue(valResult.refusals.isEmpty(), "Unexpected validation refusals: ${valResult.refusals}")

        val out = dir.resolve("src/main/java/com/synth/demo/BackportSample.java").readText()
        assertTrue(out.contains("mc.setScreen(s);"), out)
        assertTrue(out.contains("Screen cur = mc.screen;"), out)
        assertTrue(out.contains("boolean hidden = mc.options.hideGui;"), out)
        assertTrue(out.contains("mc.options.hideGui = !mc.options.hideGui;"), out)
        assertTrue(out.contains("int ticks = mc.gui.getGuiTicks();"), out)
        assertTrue(out.contains("mc.gui.vignetteBrightness = 0.5f;"), out)
        assertTrue(out.contains("Object ws = mc.getWaypointStyles();"), out)
        assertTrue(out.contains("Object rt = mc.getMainRenderTarget();"), out)
        assertTrue(out.contains("Object cam = gr.getMainCamera();"), out)
        assertTrue(out.contains("Object cr = lr.getCloudRenderer();"), out)
        assertTrue(out.contains("LevelRenderer.getLightCoords(getter, pos)"), out)
        assertTrue(out.contains("LightCoordsUtil.pack(15, 15)"), out)
        assertTrue(out.contains("EntityType.create(input, level, EntitySpawnReason.NATURAL)"), out)
        assertTrue(out.contains("EntityType.PIG"), out)
        assertTrue(out.contains("BlockEntityType.CHEST"), out)
        assertTrue(out.contains("Gui.NAUSEA_LOCATION"), out)
        assertTrue(out.contains("BlockTags.CONCRETE_POWDER"), out)
        assertTrue(out.contains("Blocks.RED_WOOL"), out)
        assertTrue(out.contains("Blocks.EXPOSED_COPPER"), out)
        assertTrue(out.contains("Items.LIME_DYE"), out)
        assertTrue(out.contains("BlockTags.OAK_LOGS"), out)
        assertTrue(out.contains("ItemTags.DOORS"), out)
        assertTrue(out.contains("new BlendFunction(SourceFactor.SRC_ALPHA, DestFactor.ONE_MINUS_SRC_ALPHA)"), out)
        assertTrue(out.contains("import net.minecraft.advancements.CriteriaTriggers;"), out)
        assertTrue(out.contains("import net.minecraft.advancements.criterion.BlockPredicate;"), out)
        assertTrue(out.contains("import net.minecraft.advancements.criterion.EntityPredicate;"), out)
        assertTrue(out.contains("import net.minecraft.world.entity.monster.Slime;"), out)
        assertFalse(out.contains("EntityTypes"), out)
        assertFalse(out.contains("BlockEntityTypes"), out)
        assertFalse(out.contains("BlockItemTags"), out)
        assertFalse(out.contains("EntitySpawnRequest"), out)
        assertFalse(out.contains("BlendFactor"), out)
        assertFalse(out.contains("import net.minecraft.client.gui.Hud;"), out)
    }

    @Test
    fun `leaves unrelated and lexically shadowed symbols completely untouched`() {
        val dir = tempDir.resolve("shadow-safe")
        writeProject(
            dir,
            javaFiles = mapOf(
                "com/synth/demo/ShadowSafe.java" to """
                    package com.synth.demo;

                    public class ShadowSafe {
                        static class EntityTypes { static final String PIG = "local"; }
                        static class Blocks {
                            static class Wool { String red() { return "local-red"; } }
                            static final Wool WOOL = new Wool();
                        }
                        static class GameRenderer { String mainCamera() { return "local-cam"; } }
                        static class Hud { boolean isHidden() { return false; } }
                        static class Gui { Hud hud = new Hud(); }
                        static class Minecraft { Gui gui = new Gui(); }

                        public String run(Minecraft mc, GameRenderer gr) {
                            return EntityTypes.PIG + Blocks.WOOL.red() + gr.mainCamera() + mc.gui.hud.isHidden();
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )

        val apiResult = Fabric262To2612ApiPass(Fabric262To2612SdkContext()).apply(dir)
        assertEquals(0, apiResult.errorCount, "Unexpected errors/refusals: ${apiResult.errors} ${apiResult.refusals}")
        assertTrue(apiResult.refusals.isEmpty(), "Shadowed symbols must not be refused: ${apiResult.refusals}")
        assertEquals(0, apiResult.changes.size, "Shadowed symbols must not be modified: ${apiResult.changes}")
    }

    @Test
    fun `retargets Mixin Hud to Gui when 26_1_2 SDK verifies all members and refuses 26_2-only Hud members`() {
        val srcJar = tempDir.resolve("mc-26.2.jar")
        val tgtJar = tempDir.resolve("mc-26.1.2.jar")
        writeSyntheticJar(
            srcJar,
            mapOf(
                "net/minecraft/client/gui/Hud" to minimalClassBytes(
                    "net/minecraft/client/gui/Hud",
                    fields = listOf("isHidden", "vignetteBrightness"),
                    methods = listOf("extractFood", "isHidden", "toggle"),
                ),
            ),
        )
        writeSyntheticJar(
            tgtJar,
            mapOf(
                "net/minecraft/client/gui/Gui" to minimalClassBytes(
                    "net/minecraft/client/gui/Gui",
                    fields = listOf("vignetteBrightness"),
                    methods = listOf("extractFood"),
                ),
            ),
        )
        val sdk = Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = tgtJar)

        // Positive: @Mixin(Hud.class) targeting extractFood -> retargets to @Mixin(Gui.class)
        val dirOk = tempDir.resolve("mixin-hud-ok")
        writeProject(
            dirOk,
            javaFiles = mapOf(
                "com/synth/demo/mixin/FoodHudMixin.java" to """
                    package com.synth.demo.mixin;

                    import net.minecraft.client.gui.Hud;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

                    @Mixin(Hud.class)
                    public class FoodHudMixin {
                        @Shadow public float vignetteBrightness;
                        @Inject(method = "extractFood", at = @At("HEAD"))
                        private void onFood(CallbackInfo ci) {}
                    }
                """.trimIndent() + "\n"
            ),
        )
        val okRes = Fabric262To2612ApiPass(sdk).apply(dirOk)
        assertEquals(0, okRes.errorCount, "Unexpected errors/refusals: ${okRes.refusals}")
        val okOut = dirOk.resolve("src/main/java/com/synth/demo/mixin/FoodHudMixin.java").readText()
        assertTrue(okOut.contains("@Mixin(Gui.class)"), okOut)
        assertTrue(okOut.contains("import net.minecraft.client.gui.Gui;"), okOut)
        assertFalse(okOut.contains("import net.minecraft.client.gui.Hud;"), okOut)

        // Negative: @Mixin(Hud.class) targeting 26.2-only Hud.toggle() -> refuses [MISSING_TARGET_SDK]
        val dirBad = tempDir.resolve("mixin-hud-bad")
        writeProject(
            dirBad,
            javaFiles = mapOf(
                "com/synth/demo/mixin/ToggleHudMixin.java" to """
                    package com.synth.demo.mixin;

                    import net.minecraft.client.gui.Hud;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

                    @Mixin(Hud.class)
                    public class ToggleHudMixin {
                        @Inject(method = "toggle", at = @At("HEAD"))
                        private void onToggle(CallbackInfo ci) {}
                    }
                """.trimIndent() + "\n"
            ),
        )
        val badRes = Fabric262To2612ApiPass(sdk).apply(dirBad)
        assertTrue(badRes.refusals.any { it.reason.contains("[MISSING_TARGET_SDK]") && it.reason.contains("method:toggle") }, "${badRes.refusals}")
    }

    @Test
    fun `trims unused 26_2 trailing Inject parameters cleanly and refuses when handler uses trailing parameter`() {
        val srcJar = tempDir.resolve("mc-26.2-inj.jar")
        val tgtJar = tempDir.resolve("mc-26.1.2-inj.jar")
        writeSyntheticJar(
            srcJar,
            mapOf(
                "net/minecraft/client/gui/Gui" to minimalClassBytes(
                    "net/minecraft/client/gui/Gui",
                    fields = emptyList(),
                    methods = listOf("renderBar"),
                    methodDescs = mapOf("renderBar" to "(IFZ)V"),
                ),
            ),
        )
        writeSyntheticJar(
            tgtJar,
            mapOf(
                "net/minecraft/client/gui/Gui" to minimalClassBytes(
                    "net/minecraft/client/gui/Gui",
                    fields = emptyList(),
                    methods = listOf("renderBar"),
                    methodDescs = mapOf("renderBar" to "(IF)V"),
                ),
            ),
        )
        val sdk = Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = tgtJar)

        // Positive: unused trailing param 'extraFlag' trimmed cleanly
        val dirOk = tempDir.resolve("inject-trim-ok")
        writeProject(
            dirOk,
            javaFiles = mapOf(
                "com/synth/demo/mixin/BarOkMixin.java" to """
                    package com.synth.demo.mixin;

                    import net.minecraft.client.gui.Gui;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

                    @Mixin(Gui.class)
                    public class BarOkMixin {
                        @Inject(method = "renderBar(IFZ)V", at = @At("HEAD"))
                        private void onRender(int x, float delta, boolean extraFlag, CallbackInfo ci) {
                            if (x > 0 && delta > 0f) ci.cancel();
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val okRes = Fabric262To2612ApiPass(sdk).apply(dirOk)
        assertEquals(0, okRes.errorCount, "Unexpected errors/refusals: ${okRes.refusals}")
        val okOut = dirOk.resolve("src/main/java/com/synth/demo/mixin/BarOkMixin.java").readText()
        assertTrue(okOut.contains("""method = "renderBar(IF)V""""), okOut)
        assertTrue(okOut.contains("onRender(int x, float delta, CallbackInfo ci)"), okOut)
        assertFalse(okOut.contains("extraFlag"), okOut)

        // Negative: handler uses trailing param 'extraFlag' -> must fail closed!
        val dirBad = tempDir.resolve("inject-trim-used")
        writeProject(
            dirBad,
            javaFiles = mapOf(
                "com/synth/demo/mixin/BarUsedMixin.java" to """
                    package com.synth.demo.mixin;

                    import net.minecraft.client.gui.Gui;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

                    @Mixin(Gui.class)
                    public class BarUsedMixin {
                        @Inject(method = "renderBar(IFZ)V", at = @At("HEAD"))
                        private void onRender(int x, float delta, boolean extraFlag, CallbackInfo ci) {
                            if (extraFlag) ci.cancel();
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val badRes = Fabric262To2612ApiPass(sdk).apply(dirBad)
        assertTrue(badRes.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("extraFlag") }, "${badRes.refusals}")
    }

    @Test
    fun `verifies Mixin At INVOKE targets, renames 1-to-1 target methods, and refuses missing 26_1_2 bytecode targets`() {
        val srcJar = tempDir.resolve("mc-26.2-mix.jar")
        val tgtJar = tempDir.resolve("mc-26.1.2-mix.jar")
        writeSyntheticJar(
            srcJar,
            mapOf(
                "net/minecraft/client/renderer/GameRenderer" to minimalClassBytes(
                    "net/minecraft/client/renderer/GameRenderer",
                    fields = listOf("vulkanDevice"),
                    methods = listOf("nightVisionScale", "renderLevel"),
                    methodDescs = mapOf(
                        "nightVisionScale" to "(Lnet/minecraft/world/entity/LivingEntity;F)F",
                        "renderLevel" to "()V",
                    ),
                    methodInvokes = mapOf(
                        "renderLevel" to listOf(
                            Triple("net/minecraft/client/renderer/GameRenderer", "mainCamera", "()Lnet/minecraft/client/Camera;"),
                            Triple("com/mojang/blaze3d/pipeline/BindGroupLayout", "bind", "()V"),
                        ),
                    ),
                ),
            ),
        )
        writeSyntheticJar(
            tgtJar,
            mapOf(
                "net/minecraft/client/renderer/GameRenderer" to minimalClassBytes(
                    "net/minecraft/client/renderer/GameRenderer",
                    fields = emptyList(),
                    methods = listOf("getNightVisionScale", "renderLevel"),
                    methodDescs = mapOf(
                        "getNightVisionScale" to "(Lnet/minecraft/world/entity/LivingEntity;F)F",
                        "renderLevel" to "()V",
                    ),
                    methodInvokes = mapOf(
                        "renderLevel" to listOf(
                            Triple("net/minecraft/client/renderer/GameRenderer", "getMainCamera", "()Lnet/minecraft/client/Camera;"),
                        ),
                    ),
                ),
            ),
        )
        val sdk = Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = tgtJar)

        // Positive: 1-to-1 method rename nightVisionScale -> getNightVisionScale + @At(INVOKE) mainCamera -> getMainCamera
        val dirOk = tempDir.resolve("mixin-rename-ok")
        writeProject(
            dirOk,
            javaFiles = mapOf(
                "com/synth/demo/mixin/GameRendererOkMixin.java" to """
                    package com.synth.demo.mixin;

                    import net.minecraft.client.renderer.GameRenderer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

                    @Mixin(GameRenderer.class)
                    public class GameRendererOkMixin {
                        @Inject(method = "nightVisionScale", at = @At("HEAD"))
                        private void onNv(CallbackInfo ci) {}

                        @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;mainCamera()Lnet/minecraft/client/Camera;"))
                        private void onRender(CallbackInfo ci) {}
                    }
                """.trimIndent() + "\n"
            ),
        )
        val okRes = Fabric262To2612ApiPass(sdk).apply(dirOk)
        assertEquals(0, okRes.errorCount, "Unexpected errors/refusals: ${okRes.refusals}")
        val okOut = dirOk.resolve("src/main/java/com/synth/demo/mixin/GameRendererOkMixin.java").readText()
        assertTrue(okOut.contains("""method = "getNightVisionScale""""), okOut)
        assertTrue(okOut.contains("Lnet/minecraft/client/renderer/GameRenderer;getMainCamera()Lnet/minecraft/client/Camera;"), okOut)

        // Negative: missing @Shadow field + missing @At(INVOKE) in 26.1.2 bytecode -> refuses [MISSING_TARGET_SDK]
        val dirBad = tempDir.resolve("mixin-missing-bad")
        writeProject(
            dirBad,
            javaFiles = mapOf(
                "com/synth/demo/mixin/GameRendererBadMixin.java" to """
                    package com.synth.demo.mixin;

                    import net.minecraft.client.renderer.GameRenderer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

                    @Mixin(GameRenderer.class)
                    public class GameRendererBadMixin {
                        @Shadow private Object vulkanDevice;

                        @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/pipeline/BindGroupLayout;bind()V"))
                        private void onBind(CallbackInfo ci) {}
                    }
                """.trimIndent() + "\n"
            ),
        )
        val badRes = Fabric262To2612ApiPass(sdk).apply(dirBad)
        assertTrue(badRes.refusals.any { it.reason.contains("[MISSING_TARGET_SDK]") && it.reason.contains("vulkanDevice") }, "${badRes.refusals}")
        assertTrue(badRes.refusals.any { it.reason.contains("[MISSING_TARGET_SDK]") && it.reason.contains("BindGroupLayout;bind()V") }, "${badRes.refusals}")
    }

    @Test
    fun `refuses 26_2-only APIs, EntityTypes SULFUR_CUBE, non-lossless BlendFactor, ignoreChecks true, impure toggle, and FabricTagAppender getBuilder explicitly`() {
        val dir = tempDir.resolve("refusal-suite")
        writeProject(
            dir,
            javaFiles = mapOf(
                "com/synth/demo/RefusalCases.java" to """
                    package com.synth.demo;

                    import com.mojang.blaze3d.pipeline.BlendFunction;
                    import com.mojang.blaze3d.platform.BlendFactor;
                    import com.mojang.blaze3d.textures.GpuFormat;
                    import net.fabricmc.fabric.api.advancement.v1.AdvancementEvents;
                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagAppender;
                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.client.gui.Gui;
                    import net.minecraft.data.tags.BlockItemTagAppender;
                    import net.minecraft.tags.BlockItemTags;
                    import net.minecraft.tags.TagKey;
                    import net.minecraft.world.entity.EntitySpawnReason;
                    import net.minecraft.world.entity.EntitySpawnRequest;
                    import net.minecraft.world.entity.EntityType;
                    import net.minecraft.world.entity.EntityTypes;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.Blocks;
                    import net.minecraft.world.level.block.entity.BlockEntityTypes;
                    import net.minecraft.world.level.storage.ValueInput;

                    public class RefusalCases {
                        public Object bad1() { return EntityTypes.SULFUR_CUBE; }
                        public Object bad2() { return BlockEntityTypes.POTENT_SULFUR; }
                        public Object bad3() { return Blocks.WOOL.stream(); }
                        public Object bad4() { return BlockItemTags.BEE_FOOD.block(); }
                        public BlendFunction bad5() { return new BlendFunction(BlendFactor.ONE, BlendFactor.SRC_ALPHA_SATURATE); }
                        public BlendFactor bad6() { return BlendFactor.ONE; }
                        public Object bad7(ValueInput in, Level lvl) {
                            return EntityType.create(in, lvl, new EntitySpawnRequest(EntitySpawnReason.NATURAL, true));
                        }
                        public void bad8() { Minecraft.getInstance().gui.hud.toggle(); }
                        public Object bad9(Gui detached) { return detached.screen(); }
                        public Object bad10(FabricTagsProvider.BlockTagsProvider p, TagKey<Block> k) { return p.builder(k).getBuilder(); }
                        public Object bad11() { return GpuFormat.class; }
                        public Object bad12() { return AdvancementEvents.class; }
                        public Object bad13() { return BlockItemTags.CONCRETE_POWDERS.item(); }
                        public Object bad14(FabricTagAppender<Block> a) { return a; }
                        public Object bad15(BlockItemTagAppender<Block> b) { return b; }
                    }
                """.trimIndent() + "\n"
            ),
        )

        val res = Fabric262To2612ApiPass(Fabric262To2612SdkContext()).apply(dir)
        assertTrue(res.refusals.any { it.reason.contains("SULFUR_CUBE") && it.reason.contains("[MISSING_TARGET_SDK]") }, "${res.refusals}")
        assertTrue(res.refusals.any { it.reason.contains("POTENT_SULFUR") && it.reason.contains("[MISSING_TARGET_SDK]") }, "${res.refusals}")
        assertTrue(res.refusals.any { it.reason.contains("Blocks.WOOL") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${res.refusals}")
        assertTrue(res.refusals.any { it.reason.contains("BEE_FOOD") && it.reason.contains("[MISSING_TARGET_SDK]") }, "${res.refusals}")
        assertTrue(res.refusals.any { it.reason.contains("SRC_ALPHA_SATURATE") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${res.refusals}")
        assertTrue(res.refusals.any { it.reason.contains("[AMBIGUOUS_TARGET]") && it.reason.contains("BlendFactor") }, "${res.refusals}")
        assertTrue(res.refusals.any { it.reason.contains("ignoreChecks") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${res.refusals}")
        assertTrue(res.refusals.any { it.reason.contains("[EVALUATION_ORDER_UNSAFE]") && it.reason.contains("toggle") }, "${res.refusals}")
        assertTrue(res.refusals.any { it.reason.contains("Detached Gui.screen") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${res.refusals}")
        assertTrue(res.refusals.any { it.reason.contains("[UNSUPPORTED_LOADER_API]") && it.reason.contains("FabricTagAppender.getBuilder()") }, "${res.refusals}")
        assertTrue(res.refusals.any { it.reason.contains("GpuFormat") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${res.refusals}")
        assertTrue(res.refusals.any { it.reason.contains("AdvancementEvents") && it.reason.contains("[UNSUPPORTED_LOADER_API]") }, "${res.refusals}")
        assertTrue(res.refusals.any { it.reason.contains("CONCRETE_POWDERS") && it.reason.contains("[MISSING_TARGET_SDK]") }, "${res.refusals}")
        assertTrue(res.refusals.any { it.reason.contains("FabricTagAppender<T>") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${res.refusals}")
        assertTrue(res.refusals.any { it.reason.contains("BlockItemTagAppender") && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${res.refusals}")
    }

    @Test
    fun `unwraps extended BlockItemTags and inherited Screen minecraft field while honoring local shadowing`() {
        val dir = tempDir.resolve("extended-tags-screen")
        writeProject(
            dir,
            javaFiles = mapOf(
                "com/synth/demo/CustomScreen.java" to """
                    package com.synth.demo;

                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.tags.BlockItemTags;

                    public class CustomScreen extends Screen {
                        public Object test() {
                            minecraft.gui.setScreen(null);
                            return new Object[] {
                                BlockItemTags.PLANKS.block(),
                                BlockItemTags.PLANKS.item(),
                                BlockItemTags.CONCRETE_POWDERS.block(),
                            };
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val res = Fabric262To2612ApiPass(Fabric262To2612SdkContext()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = dir.resolve("src/main/java/com/synth/demo/CustomScreen.java").readText()
        assertTrue(out.contains("minecraft.setScreen(null);"), out)
        assertTrue(out.contains("BlockTags.PLANKS"), out)
        assertTrue(out.contains("ItemTags.PLANKS"), out)
        assertTrue(out.contains("BlockTags.CONCRETE_POWDER"), out)
    }

    @Test
    fun `validation pass catches arbitrary 26_2-only SDK classes via paired SDK index`() {
        val srcJar = tempDir.resolve("mc-26.2-val.jar")
        val tgtJar = tempDir.resolve("mc-26.1.2-val.jar")
        writeSyntheticJar(
            srcJar,
            mapOf(
                "net/minecraft/world/entity/monster/SulfurCube" to minimalClassBytes("net/minecraft/world/entity/monster/SulfurCube", emptyList(), emptyList()),
                "net/minecraft/resources/Identifier" to minimalClassBytes("net/minecraft/resources/Identifier", emptyList(), emptyList()),
            ),
        )
        writeSyntheticJar(
            tgtJar,
            mapOf(
                "net/minecraft/resources/Identifier" to minimalClassBytes("net/minecraft/resources/Identifier", emptyList(), emptyList()),
            ),
        )
        val sdk = Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = tgtJar)

        val dir = tempDir.resolve("val-262-only")
        writeProject(
            dir,
            javaFiles = mapOf(
                "com/synth/demo/UseSulfur.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.entity.monster.SulfurCube;
                    public class UseSulfur { SulfurCube cube; }
                """.trimIndent() + "\n"
            ),
        )
        val res = Fabric262To2612ValidationPass(sdk).apply(dir)
        assertTrue(res.refusals.any { it.reason.contains("[MISSING_TARGET_SDK]") && it.reason.contains("SulfurCube") }, "${res.refusals}")
    }

    @Test
    fun `backports public 26_2 BlockEntityType constructor to FabricBlockEntityTypeBuilder while refusing non-lambda factory and ignoring shadowed class`() {
        val dirOk = tempDir.resolve("be-ctor-ok")
        writeProject(
            dirOk,
            javaFiles = mapOf(
                "com/synth/demo/ModRegistry.java" to """
                    package com.synth.demo;

                    import java.util.Set;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.entity.BlockEntity;
                    import net.minecraft.world.level.block.entity.BlockEntityType;

                    public class ModRegistry {
                        static class MyBE extends BlockEntity { MyBE(Object p, Object s) { super(null, null, null); } }
                        public BlockEntityType<MyBE> make(Block b) {
                            return new BlockEntityType<>(MyBE::new, Set.of(b));
                        }
                        public BlockEntityType<MyBE> makeExplicit(Block b) {
                            return new BlockEntityType<MyBE>((p, s) -> new MyBE(p, s), Set.of(b));
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val okRes = Fabric262To2612ApiPass(Fabric262To2612SdkContext()).apply(dirOk)
        assertEquals(0, okRes.errorCount, "Unexpected refusals: ${okRes.refusals}")
        val out = dirOk.resolve("src/main/java/com/synth/demo/ModRegistry.java").readText()
        assertTrue(out.contains("import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder;"), out)
        assertTrue(out.contains("FabricBlockEntityTypeBuilder.create(MyBE::new).addBlocks(Set.of(b)).build()"), out)
        assertTrue(out.contains("FabricBlockEntityTypeBuilder.<MyBE>create((p, s) -> new MyBE(p, s)).addBlocks(Set.of(b)).build()"), out)

        // Negative: explicit BlockEntitySupplier variable (private in 26.1.2) -> fails closed
        val dirBad = tempDir.resolve("be-ctor-bad")
        writeProject(
            dirBad,
            javaFiles = mapOf(
                "com/synth/demo/BadRegistry.java" to """
                    package com.synth.demo;

                    import java.util.Set;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.entity.BlockEntity;
                    import net.minecraft.world.level.block.entity.BlockEntityType;

                    public class BadRegistry {
                        public BlockEntityType<BlockEntity> make(BlockEntityType.BlockEntitySupplier<BlockEntity> sup, Set<Block> blocks) {
                            return new BlockEntityType<>(sup, blocks);
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val badRes = Fabric262To2612ApiPass(Fabric262To2612SdkContext()).apply(dirBad)
        assertTrue(badRes.refusals.any { it.ruleId == Fabric262To2612ApiPass.RULE_BLOCK_ENTITY_TYPE_CTOR && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${badRes.refusals}")
    }

    @Test
    fun `migrates placeholder-backed fabric_mod_json minecraft and fabricloader ranges in gradle_properties and refuses missing loader SDK`() {
        val dir = tempDir.resolve("placeholder-ranges")
        writeProject(dir, mcRange = "\${custom_mc_range}", loaderRange = "\${custom_loader_range}")
        val propsFile = dir.resolve("gradle.properties")
        propsFile.writeText(
            propsFile.readText() +
                "custom_mc_range=>=26.2\n" +
                "custom_loader_range=>=0.20.1\n"
        )

        val okRes = Fabric262To2612GradleAndResourcePass(targetSdkWithLoaderAndFapi()).apply(dir)
        assertEquals(0, okRes.errorCount, "Unexpected refusals: ${okRes.refusals}")
        val updatedProps = propsFile.readText()
        assertTrue(updatedProps.contains("custom_mc_range=>=26.1.2"), updatedProps)
        assertTrue(updatedProps.contains("custom_loader_range=>=0.19.5"), updatedProps)

        // Negative: placeholder loader range >=0.20.1 without fabricloader target SDK -> fails closed with zero disk writes
        val dirBad = tempDir.resolve("placeholder-ranges-missing-sdk")
        writeProject(dirBad, mcRange = "\${minecraft_version_range}", loaderRange = "\${fabric_loader_version_range}")
        val badProps = dirBad.resolve("gradle.properties")
        badProps.writeText(
            badProps.readText() +
                "minecraft_version_range=>=26.2\n" +
                "fabric_loader_version_range=>=0.20.1\n"
        )
        val origBadProps = badProps.readText()
        val badRes = Fabric262To2612GradleAndResourcePass(Fabric262To2612SdkContext()).apply(dirBad)
        assertTrue(
            badRes.refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_GRADLE_PROPERTIES &&
                    it.reason.contains("[MISSING_TARGET_SDK]") &&
                    it.reason.contains("fabricloader")
            },
            "${badRes.refusals}"
        )
        assertEquals(origBadProps, badProps.readText())
    }

    @Test
    fun `abstains from flushing Gradle writes across passes when ApiPass refuses a 26_2-only SDK class`() {
        val srcJar = tempDir.resolve("mc-26.2-xpass.jar")
        val tgtJar = tempDir.resolve("mc-26.1.2-xpass.jar")
        writeSyntheticJar(
            srcJar,
            mapOf(
                "net/minecraft/world/entity/SulfurCubeArchetype" to minimalClassBytes("net/minecraft/world/entity/SulfurCubeArchetype", emptyList(), emptyList()),
                "net/minecraft/resources/Identifier" to minimalClassBytes("net/minecraft/resources/Identifier", emptyList(), emptyList()),
            ),
        )
        writeSyntheticJar(
            tgtJar,
            mapOf(
                "net/minecraft/resources/Identifier" to minimalClassBytes("net/minecraft/resources/Identifier", emptyList(), emptyList()),
            ),
        )
        val loaderJar = writeSyntheticModJar(tempDir.resolve("loader-xpass.jar"), "fabricloader", "0.19.5")
        val fapiJar = writeSyntheticModJar(tempDir.resolve("fapi-xpass.jar"), "fabric-api", "0.155.5+26.1.2")
        val sharedSdk = Fabric262To2612SdkContext(
            sourceJarOverride = srcJar,
            targetJarOverride = tgtJar,
            targetClasspathOverride = listOf(loaderJar, fapiJar),
        )

        val dir = tempDir.resolve("xpass-atomic")
        val badJava = """
            package com.synth.demo;
            import net.minecraft.world.entity.SulfurCubeArchetype;
            public class UsesArchetype { SulfurCubeArchetype a; }
        """.trimIndent() + "\n"
        writeProject(dir, javaFiles = mapOf("com/synth/demo/UsesArchetype.java" to badJava))
        val origWrapper = dir.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        val origProps = dir.resolve("gradle.properties").readText()

        val apiRes = Fabric262To2612ApiPass(sharedSdk).apply(dir)
        assertTrue(apiRes.refusals.any { it.reason.contains("[MISSING_TARGET_SDK]") && it.reason.contains("SulfurCubeArchetype") }, "${apiRes.refusals}")
        assertTrue(sharedSdk.hasPriorRefusal)

        val gradleRes = Fabric262To2612GradleAndResourcePass(sharedSdk).apply(dir)
        assertTrue(gradleRes.refusals.isEmpty(), "${gradleRes.refusals}")
        assertEquals(origWrapper, dir.resolve("gradle/wrapper/gradle-wrapper.properties").readText())
        assertEquals(origProps, dir.resolve("gradle.properties").readText())
        assertEquals(badJava, dir.resolve("src/main/java/com/synth/demo/UsesArchetype.java").readText())
    }

    @Test
    fun `buffers writes across passes under deferFlush and writes zero files on disk when GradleAndResourcePass or ValidationPass refuses`() {
        val loaderJar = writeSyntheticModJar(tempDir.resolve("loader-defer.jar"), "fabricloader", "0.19.5")
        val fapiJar = writeSyntheticModJar(tempDir.resolve("fapi-defer.jar"), "fabric-api", "0.155.5+26.1.2")

        // Case 1: ApiPass modifies Good.java, then GradleAndResourcePass refuses (fabric-loom-remap) -> ZERO files written!
        val dirGradleRefuse = tempDir.resolve("defer-gradle-refuse")
        val origJava = """
            package com.synth.demo;
            import net.minecraft.world.entity.EntityTypes;
            public class Good { public Object pig() { return EntityTypes.PIG; } }
        """.trimIndent() + "\n"
        writeProject(
            dirGradleRefuse,
            loomPlugin = "net.fabricmc.fabric-loom-remap",
            javaFiles = mapOf("com/synth/demo/Good.java" to origJava),
        )
        val origWrapper1 = dirGradleRefuse.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        val origProps1 = dirGradleRefuse.resolve("gradle.properties").readText()

        val sdk1 = Fabric262To2612SdkContext(targetClasspathOverride = listOf(loaderJar, fapiJar), deferFlush = true)
        val api1 = Fabric262To2612ApiPass(sdk1).apply(dirGradleRefuse)
        assertTrue(api1.refusals.isEmpty() && api1.changes.isNotEmpty(), "${api1.refusals}")
        assertEquals(origJava, dirGradleRefuse.resolve("src/main/java/com/synth/demo/Good.java").readText(), "ApiPass must not flush when deferFlush=true")
        val gradle1 = Fabric262To2612GradleAndResourcePass(sdk1).apply(dirGradleRefuse)
        assertTrue(gradle1.refusals.any { it.reason.contains("fabric-loom-remap") }, "${gradle1.refusals}")
        val val1 = Fabric262To2612ValidationPass(sdk1).apply(dirGradleRefuse)
        assertTrue(sdk1.hasPriorRefusal)
        assertEquals(origJava, dirGradleRefuse.resolve("src/main/java/com/synth/demo/Good.java").readText())
        assertEquals(origWrapper1, dirGradleRefuse.resolve("gradle/wrapper/gradle-wrapper.properties").readText())
        assertEquals(origProps1, dirGradleRefuse.resolve("gradle.properties").readText())
        assertTrue(val1.refusals.isNotEmpty(), "ValidationPass reads untouched original Good.java containing EntityTypes")

        // Case 2: ApiPass modifies Good.java, GradleAndResourcePass succeeds, ValidationPass refuses unmigrated 26.2-only import -> ZERO files written!
        val dirValRefuse = tempDir.resolve("defer-val-refuse")
        val mixedJava = """
            package com.synth.demo;
            import net.minecraft.world.entity.EntityTypes;
            import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
            public class Mixed { public Object pig() { return EntityTypes.PIG; } }
        """.trimIndent() + "\n"
        writeProject(dirValRefuse, javaFiles = mapOf("com/synth/demo/Mixed.java" to mixedJava))
        val origWrapper2 = dirValRefuse.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        val origProps2 = dirValRefuse.resolve("gradle.properties").readText()

        val sdk2 = Fabric262To2612SdkContext(targetClasspathOverride = listOf(loaderJar, fapiJar), deferFlush = true)
        val api2 = Fabric262To2612ApiPass(sdk2).apply(dirValRefuse)
        assertTrue(api2.refusals.isEmpty() && api2.changes.isNotEmpty(), "${api2.refusals}")
        val gradle2 = Fabric262To2612GradleAndResourcePass(sdk2).apply(dirValRefuse)
        assertTrue(gradle2.refusals.isEmpty() && gradle2.changes.isNotEmpty(), "${gradle2.refusals}")
        assertEquals(mixedJava, dirValRefuse.resolve("src/main/java/com/synth/demo/Mixed.java").readText())
        assertEquals(origWrapper2, dirValRefuse.resolve("gradle/wrapper/gradle-wrapper.properties").readText())
        val val2 = Fabric262To2612ValidationPass(sdk2).apply(dirValRefuse)
        assertTrue(val2.refusals.any { it.reason.contains("LevelExtractionEvents") }, "${val2.refusals}")
        assertEquals(mixedJava, dirValRefuse.resolve("src/main/java/com/synth/demo/Mixed.java").readText())
        assertEquals(origWrapper2, dirValRefuse.resolve("gradle/wrapper/gradle-wrapper.properties").readText())
        assertEquals(origProps2, dirValRefuse.resolve("gradle.properties").readText())

        // Case 3: Positive full 3-pass deferFlush=true (analyze writes nothing; apply flushes Java + Gradle once at ValidationPass)
        val dirOk = tempDir.resolve("defer-ok")
        writeProject(dirOk, javaFiles = mapOf("com/synth/demo/Good.java" to origJava))
        val sdkDry = Fabric262To2612SdkContext(targetClasspathOverride = listOf(loaderJar, fapiJar), deferFlush = true)
        assertTrue(Fabric262To2612ApiPass(sdkDry).analyze(dirOk).refusals.isEmpty())
        assertTrue(Fabric262To2612GradleAndResourcePass(sdkDry).analyze(dirOk).refusals.isEmpty())
        assertTrue(Fabric262To2612ValidationPass(sdkDry).analyze(dirOk).refusals.isEmpty())
        assertEquals(origJava, dirOk.resolve("src/main/java/com/synth/demo/Good.java").readText(), "analyze must not mutate disk")

        val sdkApply = Fabric262To2612SdkContext(targetClasspathOverride = listOf(loaderJar, fapiJar), deferFlush = true)
        assertTrue(Fabric262To2612ApiPass(sdkApply).apply(dirOk).refusals.isEmpty())
        assertTrue(Fabric262To2612GradleAndResourcePass(sdkApply).apply(dirOk).refusals.isEmpty())
        assertTrue(Fabric262To2612ValidationPass(sdkApply).apply(dirOk).refusals.isEmpty())
        assertTrue(dirOk.resolve("src/main/java/com/synth/demo/Good.java").readText().contains("EntityType.PIG"))
        assertTrue(dirOk.resolve("gradle.properties").readText().contains("minecraft_version=26.1.2"))
    }

    @Test
    fun `refuses BlockEntityType constructor backport when project lacks fabric-api dependency or target SDK lacks FabricBlockEntityTypeBuilder`() {
        val sampleJava = """
            package com.synth.demo;
            import java.util.Set;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            public class Reg {
                static class MyBE extends BlockEntity { MyBE(Object p, Object s) { super(null, null, null); } }
                public BlockEntityType<MyBE> make(Block b) { return new BlockEntityType<>(MyBE::new, Set.of(b)); }
            }
        """.trimIndent() + "\n"

        // Case 1: Project does NOT declare fabric-api or fabric-object-builder-api-v1 -> refuses [UNSUPPORTED_LOADER_API]
        val dirNoDep = tempDir.resolve("be-no-fapi-dep")
        writeProject(dirNoDep, javaFiles = mapOf("com/synth/demo/Reg.java" to sampleJava))
        dirNoDep.resolve("build.gradle").writeText(
            """
            plugins { id 'net.fabricmc.fabric-loom' version '1.20.2' }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                implementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
            }
            """.trimIndent() + "\n"
        )
        val noDepRes = Fabric262To2612ApiPass(Fabric262To2612SdkContext()).apply(dirNoDep)
        assertTrue(
            noDepRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_BLOCK_ENTITY_TYPE_CTOR &&
                    it.reason.contains("[UNSUPPORTED_LOADER_API]")
            },
            "${noDepRes.refusals}"
        )

        // Case 2: Target SDK populated but lacks FabricBlockEntityTypeBuilder (or missing addBlocks) -> refuses [MISSING_TARGET_SDK]
        val badTargetJar = tempDir.resolve("mc-26.1.2-no-builder.jar")
        writeSyntheticJar(
            badTargetJar,
            mapOf(
                "net/minecraft/resources/Identifier" to minimalClassBytes("net/minecraft/resources/Identifier", emptyList(), emptyList()),
                "net/fabricmc/fabric/api/object/builder/v1/block/entity/FabricBlockEntityTypeBuilder" to minimalClassBytes(
                    "net/fabricmc/fabric/api/object/builder/v1/block/entity/FabricBlockEntityTypeBuilder",
                    fields = emptyList(),
                    methods = listOf("create", "build"), // intentionally missing addBlocks
                ),
            ),
        )
        val dirBadSdk = tempDir.resolve("be-bad-target-sdk")
        writeProject(dirBadSdk, javaFiles = mapOf("com/synth/demo/Reg.java" to sampleJava))
        val badSdkRes = Fabric262To2612ApiPass(Fabric262To2612SdkContext(targetJarOverride = badTargetJar)).apply(dirBadSdk)
        assertTrue(
            badSdkRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_BLOCK_ENTITY_TYPE_CTOR &&
                    it.reason.contains("[MISSING_TARGET_SDK]")
            },
            "${badSdkRes.refusals}"
        )

        // Case 3: Target SDK provides FabricBlockEntityTypeBuilder(create, addBlocks, build) + project depends on fabric-api -> succeeds!
        val goodTargetJar = tempDir.resolve("mc-26.1.2-with-builder.jar")
        writeSyntheticJar(
            goodTargetJar,
            mapOf(
                "net/fabricmc/fabric/api/object/builder/v1/block/entity/FabricBlockEntityTypeBuilder" to minimalClassBytes(
                    "net/fabricmc/fabric/api/object/builder/v1/block/entity/FabricBlockEntityTypeBuilder",
                    fields = emptyList(),
                    methods = listOf("create", "addBlocks", "build"),
                ),
            ),
        )
        val dirGoodSdk = tempDir.resolve("be-good-target-sdk")
        writeProject(dirGoodSdk, javaFiles = mapOf("com/synth/demo/Reg.java" to sampleJava))
        val goodSdkRes = Fabric262To2612ApiPass(Fabric262To2612SdkContext(targetJarOverride = goodTargetJar)).apply(dirGoodSdk)
        assertTrue(goodSdkRes.refusals.isEmpty(), "${goodSdkRes.refusals}")
        assertTrue(dirGoodSdk.resolve("src/main/java/com/synth/demo/Reg.java").readText().contains("FabricBlockEntityTypeBuilder.create(MyBE::new).addBlocks(Set.of(b)).build()"))
    }

    @Test
    fun `refuses third-party dependencies with cached transitive 26_2 POM or explicit 26_2 version tag while allowing 26_1_2 and plain Java libraries`() {
        val fakeGradleHome = tempDir.resolve("fake-gradle-home")
        val badPomDir = fakeGradleHome.resolve("caches/modules-2/files-2.1/com.example.lib/foo-decor/0.1.0/abc123")
        Files.createDirectories(badPomDir)
        badPomDir.resolve("foo-decor-0.1.0.pom").writeText(
            """
            <project>
              <dependencies>
                <dependency>
                  <groupId>net.fabricmc.fabric-api</groupId>
                  <artifactId>fabric-api</artifactId>
                  <version>0.158.0+26.2</version>
                  <scope>runtime</scope>
                </dependency>
              </dependencies>
            </project>
            """.trimIndent()
        )
        val okPomDir = fakeGradleHome.resolve("caches/modules-2/files-2.1/com.example.lib/safe-lib/1.26.2/def456")
        Files.createDirectories(okPomDir)
        okPomDir.resolve("safe-lib-1.26.2.pom").writeText(
            """
            <project>
              <dependencies>
                <dependency>
                  <groupId>net.fabricmc.fabric-api</groupId>
                  <artifactId>fabric-api</artifactId>
                  <version>0.155.5+26.1.2</version>
                  <scope>runtime</scope>
                </dependency>
                <dependency>
                  <groupId>net.fabricmc.fabric-api</groupId>
                  <artifactId>fabric-api</artifactId>
                  <version>0.161.2+26.2</version>
                  <scope>test</scope>
                </dependency>
              </dependencies>
            </project>
            """.trimIndent()
        )
        val loaderJar = writeSyntheticModJar(tempDir.resolve("loader-pom.jar"), "fabricloader", "0.19.5")
        val fapiJar = writeSyntheticModJar(tempDir.resolve("fapi-pom.jar"), "fabric-api", "0.155.5+26.1.2")

        // Negative 1: cached POM transitively requires fabric-api 0.158.0+26.2 -> full 3-pass deferFlush refuses with ZERO disk writes
        val dirBadPom = tempDir.resolve("pom-262-refuse")
        val javaSrc = """
            package com.synth.demo;
            import net.minecraft.world.entity.EntityTypes;
            public class Demo { public Object pig() { return EntityTypes.PIG; } }
        """.trimIndent() + "\n"
        writeProject(dirBadPom, javaFiles = mapOf("com/synth/demo/Demo.java" to javaSrc))
        val fapiLine = """implementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}""""
        dirBadPom.resolve("build.gradle").writeText(
            dirBadPom.resolve("build.gradle").readText().replace(
                fapiLine,
                "$fapiLine\n    compileOnly \"com.example.lib:foo-decor:0.1.0\""
            )
        )
        val origBuild = dirBadPom.resolve("build.gradle").readText()
        val origProps = dirBadPom.resolve("gradle.properties").readText()

        val sdkBadPom = Fabric262To2612SdkContext(
            targetClasspathOverride = listOf(loaderJar, fapiJar),
            deferFlush = true,
            gradleCacheRootOverride = fakeGradleHome,
        )
        assertTrue(Fabric262To2612ApiPass(sdkBadPom).apply(dirBadPom).refusals.isEmpty())
        val gradleBadRes = Fabric262To2612GradleAndResourcePass(sdkBadPom).apply(dirBadPom)
        assertTrue(
            gradleBadRes.refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_TRANSITIVE_262_DEPENDENCY &&
                    it.reason.contains("[MISSING_TARGET_SDK]") &&
                    it.reason.contains("0.158.0+26.2")
            },
            "${gradleBadRes.refusals}"
        )
        Fabric262To2612ValidationPass(sdkBadPom).apply(dirBadPom)
        assertEquals(javaSrc, dirBadPom.resolve("src/main/java/com/synth/demo/Demo.java").readText())
        assertEquals(origBuild, dirBadPom.resolve("build.gradle").readText())
        assertEquals(origProps, dirBadPom.resolve("gradle.properties").readText())

        // Negative 2: explicit +26.2 third-party version tag without any cache -> refuses [MISSING_TARGET_SDK]
        val dirExplicit = tempDir.resolve("explicit-262-dep")
        writeProject(dirExplicit)
        dirExplicit.resolve("build.gradle").writeText(
            dirExplicit.resolve("build.gradle").readText().replace(
                fapiLine,
                "$fapiLine\n    implementation \"com.example.mod:extra-api:2.1.0+26.2\""
            )
        )
        val sdkExplicit = Fabric262To2612SdkContext(targetClasspathOverride = listOf(loaderJar, fapiJar), gradleCacheRootOverride = fakeGradleHome)
        val explicitRes = Fabric262To2612GradleAndResourcePass(sdkExplicit).apply(dirExplicit)
        assertTrue(
            explicitRes.refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_TRANSITIVE_262_DEPENDENCY &&
                    it.reason.contains("[MISSING_TARGET_SDK]") &&
                    it.reason.contains("2.1.0+26.2")
            },
            "${explicitRes.refusals}"
        )

        // Positive: cached 26.1.2 POM (even with version 1.26.2 and a test-scope 26.2 dep) -> accepted cleanly!
        val dirOkPom = tempDir.resolve("pom-2612-ok")
        writeProject(dirOkPom)
        dirOkPom.resolve("build.gradle").writeText(
            dirOkPom.resolve("build.gradle").readText().replace(
                fapiLine,
                "$fapiLine\n    compileOnly \"com.example.lib:safe-lib:1.26.2\""
            )
        )
        val sdkOkPom = Fabric262To2612SdkContext(targetClasspathOverride = listOf(loaderJar, fapiJar), gradleCacheRootOverride = fakeGradleHome)
        val okRes = Fabric262To2612GradleAndResourcePass(sdkOkPom).apply(dirOkPom)
        assertTrue(okRes.refusals.isEmpty(), "Safe 26.1.2/Java library should not be refused: ${okRes.refusals}")
    }

    @Test
    fun `backports prerelease-inclusive tilde 26_2- SemVer range and FabricTagsProvider tag to builder with strict refusals`() {
        val sdk = targetSdkWithLoaderAndFapi()
        val dirTilde = tempDir.resolve("tilde-prerelease")
        writeProject(dirTilde, mcRange = "~26.2-")
        val resTilde = Fabric262To2612GradleAndResourcePass(sdk).apply(dirTilde)
        assertEquals(0, resTilde.errorCount, "${resTilde.refusals}")
        assertTrue(dirTilde.resolve("src/main/resources/fabric.mod.json").readText().contains("\"~26.1.2\""))

        // Positive: FabricTagsProvider.ItemTagsProvider.tag(TagKey) -> builder(TagKey) when target SDK has FabricTagsProvider.builder
        val fapiWithTags = builderFixture("fapi-tags-ok", true)
        val fapiSource = builderFixture("fapi-source", false)
        val dirTagOk = tempDir.resolve("tags-provider-ok")
        writeProject(
            dirTagOk,
            javaFiles = mapOf(
                "com/synth/demo/MyItemTags.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;
                    import net.minecraft.tags.ItemTags;
                    public class MyItemTags extends FabricTagsProvider.ItemTagsProvider {
                        protected void addTags(Object p) {
                            tag(ItemTags.SWORDS).add(null);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val tagOkRes = Fabric262To2612ApiPass(Fabric262To2612SdkContext(targetJarOverride = fapiWithTags)).apply(dirTagOk)
        assertTrue(tagOkRes.refusals.isEmpty(), "${tagOkRes.refusals}")
        val outOk = dirTagOk.resolve("src/main/java/com/synth/demo/MyItemTags.java").readText()
        assertTrue(outOk.contains("builder(ItemTags.SWORDS).add(null);"), outOk)

        // Negative: 2-arg tag(key, true), vanilla TagsProvider.tag(key), and explicit 1-type-arg TagAppender<Item> -> fail closed
        val dirTagBad = tempDir.resolve("tags-provider-bad")
        writeProject(
            dirTagBad,
            javaFiles = mapOf(
                "com/synth/demo/BadTags.java" to """
                    package com.synth.demo;
                    import net.minecraft.data.tags.TagAppender;
                    import net.minecraft.data.tags.TagsProvider;
                    import net.minecraft.tags.ItemTags;
                    import net.minecraft.world.item.Item;
                    public class BadTags extends TagsProvider<Item> {
                        protected void addTags(Object p) {
                            TagAppender<Item> a = tag(ItemTags.SWORDS);
                            tag(ItemTags.AXES, true);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val tagBadRes = Fabric262To2612ApiPass(Fabric262To2612SdkContext()).apply(dirTagBad)
        assertTrue(tagBadRes.refusals.any { it.reason.contains("TagAppender<T>") }, "${tagBadRes.refusals}")
        assertTrue(tagBadRes.refusals.any { it.reason.contains("TagsProvider.tag(TagKey, boolean)") }, "${tagBadRes.refusals}")
        assertTrue(tagBadRes.refusals.any { it.reason.contains("Vanilla TagsProvider.tag(TagKey)") }, "${tagBadRes.refusals}")

        // Negative: target SDK populated without FabricTagsProvider.builder -> refuses [MISSING_TARGET_SDK]
        val fapiNoBuilder = tempDir.resolve("fapi-tags-missing.jar")
        writeSyntheticJar(
            fapiNoBuilder,
            mapOf("net/minecraft/resources/Identifier" to minimalClassBytes("net/minecraft/resources/Identifier", emptyList(), emptyList())),
        )
        val dirTagNoSdk = tempDir.resolve("tags-provider-no-sdk")
        writeProject(
            dirTagNoSdk,
            javaFiles = mapOf(
                "com/synth/demo/MyItemTags2.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;
                    import net.minecraft.tags.ItemTags;
                    public class MyItemTags2 extends FabricTagsProvider.ItemTagsProvider {
                        protected void addTags(Object p) { tag(ItemTags.SWORDS); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val noSdkRes = Fabric262To2612ApiPass(Fabric262To2612SdkContext(targetJarOverride = fapiNoBuilder)).apply(dirTagNoSdk)
        assertTrue(
            noSdkRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_TAGS_PROVIDER_TAG_TO_BUILDER &&
                    it.reason.contains("[MISSING_TARGET_SDK]")
            },
            "${noSdkRes.refusals}"
        )

        // Positive: direct FabricTagsProvider.BlockTagsProvider.builder(TagKey).addOptionalTag(...) passes when paired SDK proves builder
        val dirBuilderOk = tempDir.resolve("tags-builder-direct-ok")
        writeProject(
            dirBuilderOk,
            javaFiles = mapOf(
                "com/synth/demo/MyBlockTags.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;
                    import net.minecraft.tags.BlockTags;
                    public class MyBlockTags extends FabricTagsProvider.BlockTagsProvider {
                        protected void addTags(Object p) {
                            builder(BlockTags.MINEABLE_WITH_PICKAXE).addOptionalTag(BlockTags.LEAVES);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val builderOkRes = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = fapiSource, targetJarOverride = fapiWithTags)
        ).apply(dirBuilderOk)
        assertTrue(builderOkRes.refusals.isEmpty(), "${builderOkRes.refusals}")

        // Negative: direct FabricTagsProvider.builder(TagKey) fails closed when target SDK lacks builder
        val builderNoSdkRes = Fabric262To2612ApiPass(Fabric262To2612SdkContext(targetJarOverride = fapiNoBuilder)).apply(dirBuilderOk)
        assertTrue(
            builderNoSdkRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_UNSUPPORTED_LOADER_REFUSAL &&
                    it.reason.contains("[MISSING_TARGET_SDK]") &&
                    it.reason.contains("FabricTagsProvider.builder")
            },
            "${builderNoSdkRes.refusals}"
        )
    }

    @Test
    fun `backports BlockBehaviour Properties emissiveRendering 1-arg lambda to 3-arg StatePredicate with collision-safety, shadowing, and strict refusals`() {
        val targetPropsJar = tempDir.resolve("mc-26.1.2-props.jar")
        writeSyntheticJar(
            targetPropsJar,
            mapOf(
                "net/minecraft/world/level/block/state/BlockBehaviour\$Properties" to minimalClassBytes(
                    "net/minecraft/world/level/block/state/BlockBehaviour\$Properties",
                    fields = emptyList(),
                    methods = listOf("emissiveRendering"),
                    methodDescs = mapOf(
                        "emissiveRendering" to "(Lnet/minecraft/world/level/block/state/BlockBehaviour\$StatePredicate;)Lnet/minecraft/world/level/block/state/BlockBehaviour\$Properties;",
                    ),
                ),
            ),
        )
        val sdkOk = Fabric262To2612SdkContext(targetJarOverride = targetPropsJar)

        // Positive: untyped fluent lambda (including same-CU Function<BlockBehaviour.Properties, Block> inference), typed BlockState lambda, and lexical collision avoidance
        val dirOk = tempDir.resolve("emissive-ok")
        writeProject(
            dirOk,
            javaFiles = mapOf(
                "com/synth/demo/MyBlocks.java" to """
                    package com.synth.demo;
                    import java.util.function.Function;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.state.BlockBehaviour;
                    import net.minecraft.world.level.block.state.BlockState;
                    public class MyBlocks {
                        public static final Block B1 = register("b1", properties -> new Block(
                            properties.strength(0.5f).requiresCorrectToolForDrops().emissiveRendering(s -> true)
                        ));
                        public static final Block B2 = MyBlocks.register("b2", properties -> new Block(
                            properties.emissiveRendering(s -> false)
                        ));
                        public Block inst() {
                            return this.registerInst("b3", properties -> new Block(properties.emissiveRendering(s -> true)));
                        }
                        public BlockBehaviour.Properties typed(BlockBehaviour.Properties p, int mpLevel) {
                            return p.emissiveRendering((BlockState state) -> state != null && mpLevel > 0);
                        }
                        public BlockBehaviour.Properties already3Arg(BlockBehaviour.Properties p) {
                            return p.emissiveRendering((s, g, pos) -> true);
                        }
                        private static Block register(String n, Function<BlockBehaviour.Properties, Block> fn) { return null; }
                        private Block registerInst(String n, Function<BlockBehaviour.Properties, Block> fn) { return null; }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val okRes = Fabric262To2612ApiPass(sdkOk).apply(dirOk)
        assertTrue(okRes.refusals.isEmpty(), "${okRes.refusals}")
        val outOk = dirOk.resolve("src/main/java/com/synth/demo/MyBlocks.java").readText()
        assertTrue(outOk.contains(".emissiveRendering((s, mpLevel, mpPos) -> true)"), outOk)
        assertTrue(outOk.contains(".emissiveRendering((s, mpLevel, mpPos) -> false)"), outOk)
        assertTrue(outOk.contains("this.registerInst(\"b3\", properties -> new Block(properties.emissiveRendering((s, mpLevel, mpPos) -> true)))"), outOk)
        assertTrue(outOk.contains(".emissiveRendering((BlockState state, BlockGetter mpLevel1, BlockPos mpPos) -> state != null && mpLevel > 0)"), outOk)
        assertTrue(outOk.contains(".emissiveRendering((s, g, pos) -> true)"), outOk)

        // Negative scope/ownership: OtherRegistry.register("id", x -> ...) and shadowed local Function<T, R> must NOT falsely type x as BlockBehaviour.Properties
        val dirForeignScope = tempDir.resolve("emissive-foreign-scope")
        writeProject(
            dirForeignScope,
            javaFiles = mapOf(
                "com/synth/demo/ForeignRegistryTest.java" to """
                    package com.synth.demo;
                    import java.util.function.Function;
                    import java.util.function.Predicate;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.state.BlockBehaviour;
                    public class ForeignRegistryTest {
                        static class CustomProps { CustomProps emissiveRendering(Predicate<String> p) { return this; } }
                        static class OtherRegistry {
                            static Object register(String n, Function<CustomProps, Object> fn) { return null; }
                        }
                        public static final Object X = OtherRegistry.register("id", x -> x.emissiveRendering(s -> true));
                        private static Block register(String n, Function<BlockBehaviour.Properties, Block> fn) { return null; }
                    }
                """.trimIndent() + "\n",
                "com/synth/demo/ShadowFunctionTest.java" to """
                    package com.synth.demo;
                    import java.util.function.Predicate;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.state.BlockBehaviour;
                    public class ShadowFunctionTest {
                        interface Function<A, B> { B apply(A a); }
                        static class CustomProps { CustomProps emissiveRendering(Predicate<String> p) { return this; } }
                        public static final Object Y = register("id", x -> x.emissiveRendering(s -> true));
                        private static Block register(String n, Function<BlockBehaviour.Properties, Block> fn) { return null; }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val foreignRes = Fabric262To2612ApiPass(sdkOk).apply(dirForeignScope)
        assertTrue(foreignRes.refusals.isEmpty() && foreignRes.changes.isEmpty(), "${foreignRes.refusals} ${foreignRes.changes}")

        // Shadowed local Properties class must remain completely untouched
        val dirShadow = tempDir.resolve("emissive-shadow")
        writeProject(
            dirShadow,
            javaFiles = mapOf(
                "com/synth/demo/ShadowProps.java" to """
                    package com.synth.demo;
                    import java.util.function.Predicate;
                    public class ShadowProps {
                        static class Properties { Properties emissiveRendering(Predicate<String> p) { return this; } }
                        public Properties run(Properties p) { return p.emissiveRendering(s -> true); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val shadowRes = Fabric262To2612ApiPass(sdkOk).apply(dirShadow)
        assertTrue(shadowRes.refusals.isEmpty() && shadowRes.changes.isEmpty(), "${shadowRes.refusals} ${shadowRes.changes}")

        // Negative 1: non-lambda / impure expression (variable or method call or method reference) -> refuses [NON_LOSSLESS_FEATURE]
        val dirBadExpr = tempDir.resolve("emissive-bad-expr")
        writeProject(
            dirBadExpr,
            javaFiles = mapOf(
                "com/synth/demo/BadEmissive.java" to """
                    package com.synth.demo;
                    import java.util.function.Predicate;
                    import net.minecraft.world.level.block.state.BlockBehaviour;
                    import net.minecraft.world.level.block.state.BlockState;
                    public class BadEmissive {
                        public BlockBehaviour.Properties badVar(BlockBehaviour.Properties p, Predicate<BlockState> pred) {
                            return p.emissiveRendering(pred);
                        }
                        public BlockBehaviour.Properties badRef(BlockBehaviour.Properties p) {
                            return p.emissiveRendering(BlockState::isAir);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val badExprRes = Fabric262To2612ApiPass(sdkOk).apply(dirBadExpr)
        assertEquals(2, badExprRes.refusals.count { it.ruleId == Fabric262To2612ApiPass.RULE_EMISSIVE_RENDERING_PREDICATE && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${badExprRes.refusals}")

        // Negative 2: target SDK populated without StatePredicate overload -> refuses [MISSING_TARGET_SDK]
        val badPropsJar = tempDir.resolve("mc-26.1.2-props-bad.jar")
        writeSyntheticJar(
            badPropsJar,
            mapOf("net/minecraft/resources/Identifier" to minimalClassBytes("net/minecraft/resources/Identifier", emptyList(), emptyList())),
        )
        val dirNoSdk = tempDir.resolve("emissive-no-sdk")
        writeProject(
            dirNoSdk,
            javaFiles = mapOf(
                "com/synth/demo/NoSdkEmissive.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.level.block.state.BlockBehaviour;
                    public class NoSdkEmissive {
                        public BlockBehaviour.Properties f(BlockBehaviour.Properties p) { return p.emissiveRendering(s -> true); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val noSdkRes = Fabric262To2612ApiPass(Fabric262To2612SdkContext(targetJarOverride = badPropsJar)).apply(dirNoSdk)
        assertTrue(
            noSdkRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_EMISSIVE_RENDERING_PREDICATE &&
                    it.reason.contains("[MISSING_TARGET_SDK]")
            },
            "${noSdkRes.refusals}"
        )
    }

    @Test
    fun `backports target-SDK-backed fabric-api depends ranges and refuses missing target SDK or incompatible bounds atomically`() {
        val sdk = targetSdkWithLoaderAndFapi()

        // Positive 1: >=0.156.0+26.2 -> >=0.155.5+26.1.2 (from target SDK fabric-api JAR)
        val dirPlus262 = tempDir.resolve("fapi-plus262")
        writeProject(dirPlus262)
        dirPlus262.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","fabric-api":">=0.156.0+26.2","java":">=25"}}"""
        )
        val resPlus262 = Fabric262To2612GradleAndResourcePass(sdk).apply(dirPlus262)
        assertTrue(resPlus262.refusals.isEmpty(), "${resPlus262.refusals}")
        assertTrue(dirPlus262.resolve("src/main/resources/fabric.mod.json").readText().contains("\"fabric-api\": \">=0.155.5+26.1.2\""))

        // Positive 2: >=0.161.2 (no +26.2), bounded >=0.156.0+26.2 <1.0.0, wildcard 0.161.x, and placeholder-backed property
        val dirCompound = tempDir.resolve("fapi-compound")
        writeProject(dirCompound)
        dirCompound.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","fabric-api":[">=0.161.2",">=0.156.0+26.2 <1.0.0","0.161.x"],"java":">=25"}}"""
        )
        val resCompound = Fabric262To2612GradleAndResourcePass(sdk).apply(dirCompound)
        assertTrue(resCompound.refusals.isEmpty(), "${resCompound.refusals}")
        val outCompound = dirCompound.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(outCompound.contains("\">=0.155.5+26.1.2\""), outCompound)
        assertTrue(outCompound.contains("\">=0.155.5+26.1.2 <1.0.0\""), outCompound)

        val dirPlaceholder = tempDir.resolve("fapi-placeholder")
        writeProject(dirPlaceholder)
        dirPlaceholder.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","fabric-api":"${'$'}{custom_fapi_range}","java":">=25"}}"""
        )
        val propsPlaceholder = dirPlaceholder.resolve("gradle.properties")
        propsPlaceholder.writeText(propsPlaceholder.readText() + "custom_fapi_range=>=0.156.0+26.2\n")
        val resPlaceholder = Fabric262To2612GradleAndResourcePass(sdk).apply(dirPlaceholder)
        assertTrue(resPlaceholder.refusals.isEmpty(), "${resPlaceholder.refusals}")
        assertTrue(propsPlaceholder.readText().contains("custom_fapi_range=>=0.155.5+26.1.2"), propsPlaceholder.readText())

        // Positive 3: already-satisfied ranges (>=0.145.0, >=0.155.5, *) remain untouched
        val dirSat = tempDir.resolve("fapi-satisfied")
        writeProject(dirSat)
        dirSat.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.19.0","minecraft":">=26.1.2","fabric-api":">=0.145.0","java":">=25"}}"""
        )
        val resSat = Fabric262To2612GradleAndResourcePass(sdk).apply(dirSat)
        assertTrue(resSat.refusals.isEmpty(), "${resSat.refusals}")
        assertTrue(dirSat.resolve("src/main/resources/fabric.mod.json").readText().contains("\">=0.145.0\""))

        // Negative 1: missing target fabric-api SDK JAR -> refuses [MISSING_TARGET_SDK] with ZERO disk writes
        val loaderOnlyJar = writeSyntheticModJar(tempDir.resolve("loader-only-fapi-test.jar"), "fabricloader", "0.19.5")
        val dirMissingSdk = tempDir.resolve("fapi-missing-sdk")
        writeProject(dirMissingSdk)
        val fmjMissing = dirMissingSdk.resolve("src/main/resources/fabric.mod.json")
        fmjMissing.writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","fabric-api":">=0.156.0+26.2","java":">=25"}}"""
        )
        val origFmjMissing = fmjMissing.readText()
        val origPropsMissing = dirMissingSdk.resolve("gradle.properties").readText()
        val resMissing = Fabric262To2612GradleAndResourcePass(
            Fabric262To2612SdkContext(targetClasspathOverride = listOf(loaderOnlyJar))
        ).apply(dirMissingSdk)
        assertTrue(
            resMissing.refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_FABRIC_MOD_JSON &&
                    it.reason.contains("[MISSING_TARGET_SDK]") &&
                    it.reason.contains("fabric-api")
            },
            "${resMissing.refusals}"
        )
        assertEquals(origFmjMissing, fmjMissing.readText())
        assertEquals(origPropsMissing, dirMissingSdk.resolve("gradle.properties").readText())

        // Negative 2: incompatible upper bound (<0.150.0) and incompatible major (>=2.0.0) -> refuses [NON_LOSSLESS_FEATURE] atomically
        val dirUpper = tempDir.resolve("fapi-upper-exclude")
        writeProject(dirUpper)
        dirUpper.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","fabric-api":"<0.150.0","java":">=25"}}"""
        )
        val resUpper = Fabric262To2612GradleAndResourcePass(sdk).apply(dirUpper)
        assertTrue(resUpper.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("upper-bound") }, "${resUpper.refusals}")

        val dirMajor = tempDir.resolve("fapi-major-mismatch")
        writeProject(dirMajor)
        dirMajor.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","fabric-api":">=2.0.0","java":">=25"}}"""
        )
        val resMajor = Fabric262To2612GradleAndResourcePass(sdk).apply(dirMajor)
        assertTrue(resMajor.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("major version") }, "${resMajor.refusals}")
    }

    @Test
    fun `refuses unmapped required third-party or deprecated fabric_mod_json depends while accepting nested JiJ Fabric API modules and provided target mods`() {
        // Build a synthetic Fabric API JAR containing a nested META-INF/jars/fabric-networking-api-v1.jar
        val loaderJar = writeSyntheticModJar(tempDir.resolve("loader-jij.jar"), "fabricloader", "0.19.5")
        val nestedModuleBytes = ByteArrayOutputStream().apply {
            JarOutputStream(this).use { jos ->
                jos.putNextEntry(JarEntry("fabric.mod.json"))
                jos.write("""{"schemaVersion":1,"id":"fabric-networking-api-v1","version":"6.1.0+26.1.2"}""".toByteArray())
                jos.closeEntry()
            }
        }.toByteArray()
        val fapiWithJij = tempDir.resolve("fapi-jij.jar")
        JarOutputStream(Files.newOutputStream(fapiWithJij)).use { jos ->
            jos.putNextEntry(JarEntry("fabric.mod.json"))
            jos.write("""{"schemaVersion":1,"id":"fabric-api","version":"0.155.5+26.1.2"}""".toByteArray())
            jos.closeEntry()
            jos.putNextEntry(JarEntry("META-INF/jars/fabric-networking-api-v1-6.1.0.jar"))
            jos.write(nestedModuleBytes)
            jos.closeEntry()
        }
        val sdkWithJij = Fabric262To2612SdkContext(targetClasspathOverride = listOf(loaderJar, fapiWithJij))

        // Positive: nested Fabric API JiJ sub-module fabric-networking-api-v1 is verified present in target SDK
        val dirJijOk = tempDir.resolve("dep-jij-ok")
        writeProject(dirJijOk)
        dirJijOk.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","fabric-networking-api-v1":"*","java":">=25"}}"""
        )
        val resJijOk = Fabric262To2612GradleAndResourcePass(sdkWithJij).apply(dirJijOk)
        assertTrue(resJijOk.refusals.isEmpty(), "${resJijOk.refusals}")

        // Negative 1: unmapped required 3rd-party mods (techreborn, reborncore, create) -> refuses [MISSING_TARGET_SDK] with zero disk writes
        val dirThirdParty = tempDir.resolve("dep-third-party-missing")
        writeProject(dirThirdParty)
        val fmjThirdParty = dirThirdParty.resolve("src/main/resources/fabric.mod.json")
        fmjThirdParty.writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","fabric-api":"*","techreborn":">=6.1.1","reborncore":">=6.1.1","java":">=25"}}"""
        )
        val origThirdPartyFmj = fmjThirdParty.readText()
        val origThirdPartyProps = dirThirdParty.resolve("gradle.properties").readText()
        val resThirdParty = Fabric262To2612GradleAndResourcePass(sdkWithJij).apply(dirThirdParty)
        assertTrue(resThirdParty.refusals.any { it.reason.contains("[MISSING_TARGET_SDK]") && it.reason.contains("techreborn") }, "${resThirdParty.refusals}")
        assertTrue(resThirdParty.refusals.any { it.reason.contains("[MISSING_TARGET_SDK]") && it.reason.contains("reborncore") }, "${resThirdParty.refusals}")
        assertEquals(origThirdPartyFmj, fmjThirdParty.readText())
        assertEquals(origThirdPartyProps, dirThirdParty.resolve("gradle.properties").readText())

        // Negative 2: deprecated "fabric" mod ID absent from 26.1.2 fabric-api provides -> refuses [MISSING_TARGET_SDK]
        val dirDeprecatedFabric = tempDir.resolve("dep-deprecated-fabric")
        writeProject(dirDeprecatedFabric)
        dirDeprecatedFabric.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","fabric":"*","java":">=25"}}"""
        )
        val resDeprecated = Fabric262To2612GradleAndResourcePass(sdkWithJij).apply(dirDeprecatedFabric)
        assertTrue(resDeprecated.refusals.any { it.reason.contains("[MISSING_TARGET_SDK]") && it.reason.contains("'fabric'") }, "${resDeprecated.refusals}")

        // Negative 3: "fabric-api": "*" when target SDK lacks fabric-api JAR -> refuses [MISSING_TARGET_SDK] atomically!
        val dirStarMissingFapi = tempDir.resolve("dep-star-missing-fapi")
        writeProject(dirStarMissingFapi)
        val fmjStarMissing = dirStarMissingFapi.resolve("src/main/resources/fabric.mod.json")
        fmjStarMissing.writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","fabric-api":"*","java":">=25"}}"""
        )
        val origStarFmj = fmjStarMissing.readText()
        val resStarMissing = Fabric262To2612GradleAndResourcePass(
            Fabric262To2612SdkContext(targetClasspathOverride = listOf(loaderJar))
        ).apply(dirStarMissingFapi)
        assertTrue(
            resStarMissing.refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_FABRIC_MOD_JSON &&
                    it.reason.contains("[MISSING_TARGET_SDK]") &&
                    it.reason.contains("fabric-api")
            },
            "${resStarMissing.refusals}"
        )
        assertEquals(origStarFmj, fmjStarMissing.readText())
    }

    @Test
    fun `enforces strict 0_x and 0_0_x caret SemVer bounds for fabric-api depends`() {
        val sdk = targetSdkWithLoaderAndFapi() // fabric-api = 0.155.5+26.1.2

        // Positive 1: ^0.155.0 is satisfied by 0.155.5 (same minor) -> left untouched
        val dirCaretSat = tempDir.resolve("fapi-caret-sat")
        writeProject(dirCaretSat)
        dirCaretSat.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","fabric-api":"^0.155.0","java":">=25"}}"""
        )
        val resCaretSat = Fabric262To2612GradleAndResourcePass(sdk).apply(dirCaretSat)
        assertTrue(resCaretSat.refusals.isEmpty(), "${resCaretSat.refusals}")
        assertTrue(dirCaretSat.resolve("src/main/resources/fabric.mod.json").readText().contains("\"^0.155.0\""))

        // Positive 2: ^0.161.2 (26.2 lower bound) -> backported to >=0.155.5+26.1.2
        val dirCaret262 = tempDir.resolve("fapi-caret-262")
        writeProject(dirCaret262)
        dirCaret262.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","fabric-api":"^0.161.2","java":">=25"}}"""
        )
        val resCaret262 = Fabric262To2612GradleAndResourcePass(sdk).apply(dirCaret262)
        assertTrue(resCaret262.refusals.isEmpty(), "${resCaret262.refusals}")
        assertTrue(dirCaret262.resolve("src/main/resources/fabric.mod.json").readText().contains("\">=0.155.5+26.1.2\""))

        // Negative 1: ^0.154.0 locks minor (<0.155.0), excluding 0.155.5 -> refuses [NON_LOSSLESS_FEATURE]
        val dirCaretMinorExclude = tempDir.resolve("fapi-caret-minor-exclude")
        writeProject(dirCaretMinorExclude)
        dirCaretMinorExclude.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","fabric-api":"^0.154.0","java":">=25"}}"""
        )
        val resMinorExcl = Fabric262To2612GradleAndResourcePass(sdk).apply(dirCaretMinorExclude)
        assertTrue(resMinorExcl.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("caret") }, "${resMinorExcl.refusals}")

        // Negative 2: ^0.0.3 locks patch (<0.0.4), excluding target 0.0.4+26.1.2 -> refuses [NON_LOSSLESS_FEATURE]
        val loaderJar = writeSyntheticModJar(tempDir.resolve("loader-004.jar"), "fabricloader", "0.19.5")
        val fapi004Jar = writeSyntheticModJar(tempDir.resolve("fapi-004.jar"), "fabric-api", "0.0.4+26.1.2")
        val sdk004 = Fabric262To2612SdkContext(targetClasspathOverride = listOf(loaderJar, fapi004Jar))
        val dirCaretPatchExclude = tempDir.resolve("fapi-caret-patch-exclude")
        writeProject(dirCaretPatchExclude)
        dirCaretPatchExclude.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","fabric-api":"^0.0.3","java":">=25"}}"""
        )
        val resPatchExcl = Fabric262To2612GradleAndResourcePass(sdk004).apply(dirCaretPatchExclude)
        assertTrue(resPatchExcl.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("caret") }, "${resPatchExcl.refusals}")
    }

    @Test
    fun `lowers explicit Java 26 build and property settings to Java 25 and refuses preview or Java 27 plus or Java 26 stdlib APIs`() {
        val sdk = targetSdkWithLoaderAndFapi()

        // Positive: Groovy build.gradle + gradle.properties + fabric.mod.json with explicit Java 26 -> lowered to 25
        val dirOk = tempDir.resolve("java26-lower-ok")
        writeProject(dirOk)
        dirOk.resolve("gradle.properties").writeText(
            dirOk.resolve("gradle.properties").readText() +
                "java_release=26\n" +
                "java_version_min=26\n" +
                "java_version=26\n"
        )
        dirOk.resolve("build.gradle").writeText(
            """
            plugins { id 'net.fabricmc.fabric-loom' version '1.20.2' }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                implementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                implementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            java {
                toolchain { languageVersion = JavaLanguageVersion.of(26) }
                sourceCompatibility = JavaVersion.VERSION_26
                targetCompatibility = JavaVersion.toVersion(26)
            }
            tasks.withType(JavaCompile).configureEach {
                it.options.release = 26
                it.options.release.set(26)
            }
            """.trimIndent() + "\n"
        )
        dirOk.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.20.1","minecraft":"~26.2","java":">=26"}}"""
        )
        val okRes = Fabric262To2612GradleAndResourcePass(sdk).apply(dirOk)
        assertTrue(okRes.refusals.isEmpty(), "${okRes.refusals}")
        val outProps = dirOk.resolve("gradle.properties").readText()
        assertTrue(outProps.contains("java_release=25") && outProps.contains("java_version_min=25") && outProps.contains("java_version=25"), outProps)
        val outBuild = dirOk.resolve("build.gradle").readText()
        assertTrue(outBuild.contains("JavaLanguageVersion.of(25)"), outBuild)
        assertTrue(outBuild.contains("JavaVersion.VERSION_25"), outBuild)
        assertTrue(outBuild.contains("JavaVersion.toVersion(25)"), outBuild)
        assertTrue(outBuild.contains("it.options.release = 25"), outBuild)
        assertTrue(outBuild.contains("it.options.release.set(25)"), outBuild)
        assertTrue(dirOk.resolve("src/main/resources/fabric.mod.json").readText().contains("\"java\": \">=25\""))

        // Negative 1: --enable-preview in build.gradle -> refuses [NON_LOSSLESS_FEATURE] with zero disk writes
        val dirPreview = tempDir.resolve("java26-preview-refuse")
        writeProject(dirPreview)
        val previewBuild = dirPreview.resolve("build.gradle")
        previewBuild.writeText(
            previewBuild.readText() +
                "tasks.withType(JavaCompile).configureEach { it.options.compilerArgs += ['--enable-preview']; it.options.release = 26 }\n"
        )
        val origPreviewBuild = previewBuild.readText()
        val resPreview = Fabric262To2612GradleAndResourcePass(sdk).apply(dirPreview)
        assertTrue(
            resPreview.refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_JAVA_VERSION &&
                    it.reason.contains("[NON_LOSSLESS_FEATURE]") &&
                    it.reason.contains("--enable-preview")
            },
            "${resPreview.refusals}"
        )
        assertEquals(origPreviewBuild, previewBuild.readText())

        // Negative 2: Java 27 in gradle.properties / build.gradle -> refuses [NON_LOSSLESS_FEATURE]
        val dirJava27 = tempDir.resolve("java27-refuse")
        writeProject(dirJava27)
        dirJava27.resolve("gradle.properties").writeText(dirJava27.resolve("gradle.properties").readText() + "java_version=27\n")
        val resJava27 = Fabric262To2612GradleAndResourcePass(sdk).apply(dirJava27)
        assertTrue(resJava27.refusals.any { it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_JAVA_VERSION && it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${resJava27.refusals}")

        // Negative 3: Java 26-only stdlib API (java.lang.StableValue) -> ValidationPass refuses [NON_LOSSLESS_FEATURE]
        val dirStableVal = tempDir.resolve("java26-stablevalue")
        writeProject(
            dirStableVal,
            javaFiles = mapOf(
                "com/synth/demo/UsesStableValue.java" to """
                    package com.synth.demo;
                    import java.lang.StableValue;
                    public class UsesStableValue { StableValue<String> sv; }
                """.trimIndent() + "\n"
            ),
        )
        val resSv = Fabric262To2612ValidationPass(sdk).apply(dirStableVal)
        assertTrue(resSv.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("StableValue") }, "${resSv.refusals}")
    }

    @Test
    fun `backports CollisionContext empty and 1-arg of to Entity overloads with bytecode proof and refuses arbitrary CollisionContext`() {
        val targetJar = tempDir.resolve("mc-26.1.2-collision.jar")
        writeSyntheticJar(
            targetJar,
            mapOf(
                "net/minecraft/world/entity/Entity" to minimalClassBytes(
                    "net/minecraft/world/entity/Entity",
                    fields = emptyList(),
                    methods = listOf("collideBoundingBox"),
                    methodDescs = mapOf(
                        "collideBoundingBox" to "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/world/level/Level;Ljava/util/List;)Lnet/minecraft/world/phys/Vec3;",
                    ),
                ),
                "net/minecraft/world/level/CollisionGetter" to minimalClassBytes(
                    "net/minecraft/world/level/CollisionGetter",
                    fields = emptyList(),
                    methods = listOf("getBlockCollisions"),
                    methodDescs = mapOf(
                        "getBlockCollisions" to "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/lang/Iterable;",
                    ),
                ),
            ),
        )
        val sdkOk = Fabric262To2612SdkContext(targetJarOverride = targetJar)

        // Positive: CollisionContext.empty() -> (Entity) null and CollisionContext.of(player) -> player (plus unused CollisionContext import pruned)
        val dirOk = tempDir.resolve("collision-ok")
        writeProject(
            dirOk,
            javaFiles = mapOf(
                "com/synth/demo/CollisionTest.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.phys.AABB;
                    import net.minecraft.world.phys.Vec3;
                    import net.minecraft.world.phys.shapes.CollisionContext;
                    public class CollisionTest {
                        public Object run(Player player, Vec3 mv, AABB box, Level level) {
                            Vec3 v1 = Entity.collideBoundingBox(CollisionContext.empty(), mv, box, level, List.of());
                            Vec3 v2 = Entity.collideBoundingBox(CollisionContext.of(player), mv, box, level, List.of());
                            Vec3 v3 = Entity.collideBoundingBox(player, mv, box, level, List.of());
                            Iterable<?> c1 = level.getBlockCollisionsFromContext(CollisionContext.empty(), box);
                            Iterable<?> c2 = level.getBlockCollisionsFromContext(CollisionContext.of(player), box);
                            return new Object[] { v1, v2, v3, c1, c2 };
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val okRes = Fabric262To2612ApiPass(sdkOk).apply(dirOk)
        assertTrue(okRes.refusals.isEmpty(), "${okRes.refusals}")
        val outOk = dirOk.resolve("src/main/java/com/synth/demo/CollisionTest.java").readText()
        assertTrue(outOk.contains("Vec3 v1 = Entity.collideBoundingBox((Entity) null, mv, box, level, List.of());"), outOk)
        assertTrue(outOk.contains("Vec3 v2 = Entity.collideBoundingBox(player, mv, box, level, List.of());"), outOk)
        assertTrue(outOk.contains("Vec3 v3 = Entity.collideBoundingBox(player, mv, box, level, List.of());"), outOk)
        assertTrue(outOk.contains("level.getBlockCollisions((Entity) null, box)"), outOk)
        assertTrue(outOk.contains("level.getBlockCollisions(player, box)"), outOk)
        assertFalse(outOk.contains("CollisionContext"), outOk)

        // Shadowed local Entity/CollisionContext must remain completely untouched
        val dirShadow = tempDir.resolve("collision-shadow")
        writeProject(
            dirShadow,
            javaFiles = mapOf(
                "com/synth/demo/ShadowCollision.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    public class ShadowCollision {
                        static class CollisionContext { static CollisionContext empty() { return new CollisionContext(); } }
                        static class Entity { static Object collideBoundingBox(CollisionContext c, Object a, Object b, Object d, List<?> l) { return null; } }
                        public Object run() { return Entity.collideBoundingBox(CollisionContext.empty(), null, null, null, List.of()); }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val shadowRes = Fabric262To2612ApiPass(sdkOk).apply(dirShadow)
        assertTrue(shadowRes.refusals.isEmpty() && shadowRes.changes.isEmpty(), "${shadowRes.refusals} ${shadowRes.changes}")

        // Negative 1: arbitrary CollisionContext expressions (var, 2-arg of, emptyWithFluidCollisions) -> refuse [NON_LOSSLESS_FEATURE]
        val dirBad = tempDir.resolve("collision-bad")
        writeProject(
            dirBad,
            javaFiles = mapOf(
                "com/synth/demo/BadCollision.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.phys.AABB;
                    import net.minecraft.world.phys.Vec3;
                    import net.minecraft.world.phys.shapes.CollisionContext;
                    public class BadCollision {
                        public Object bad(CollisionContext ctx, Player player, Vec3 mv, AABB box, Level level) {
                            Vec3 a = Entity.collideBoundingBox(ctx, mv, box, level, List.of());
                            Vec3 b = Entity.collideBoundingBox(CollisionContext.of(player, true), mv, box, level, List.of());
                            Vec3 c = Entity.collideBoundingBox(CollisionContext.emptyWithFluidCollisions(), mv, box, level, List.of());
                            return new Object[] { a, b, c };
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val badRes = Fabric262To2612ApiPass(sdkOk).apply(dirBad)
        assertEquals(
            3,
            badRes.refusals.count {
                it.ruleId == Fabric262To2612ApiPass.RULE_COLLISION_CONTEXT_OVERLOAD &&
                    it.reason.contains("[NON_LOSSLESS_FEATURE]")
            },
            "${badRes.refusals}"
        )

        // Negative 2: target SDK populated without Entity.collideBoundingBox(Entity, ...) -> refuses [MISSING_TARGET_SDK]
        val badSdkJar = tempDir.resolve("mc-26.1.2-no-collide.jar")
        writeSyntheticJar(
            badSdkJar,
            mapOf("net/minecraft/resources/Identifier" to minimalClassBytes("net/minecraft/resources/Identifier", emptyList(), emptyList())),
        )
        val dirNoSdk = tempDir.resolve("collision-no-sdk")
        writeProject(
            dirNoSdk,
            javaFiles = mapOf(
                "com/synth/demo/NoSdkCollision.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.phys.AABB;
                    import net.minecraft.world.phys.Vec3;
                    import net.minecraft.world.phys.shapes.CollisionContext;
                    public class NoSdkCollision {
                        public Vec3 f(Vec3 mv, AABB box, Level level) {
                            return Entity.collideBoundingBox(CollisionContext.empty(), mv, box, level, List.of());
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val noSdkRes = Fabric262To2612ApiPass(Fabric262To2612SdkContext(targetJarOverride = badSdkJar)).apply(dirNoSdk)
        assertTrue(
            noSdkRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_COLLISION_CONTEXT_OVERLOAD &&
                    it.reason.contains("[MISSING_TARGET_SDK]")
            },
            "${noSdkRes.refusals}"
        )
    }

    @Test
    fun `validation pass catches 26_2-only SDK methods through var and CommandContext chains while accepting methods present in 26_1_2`() {
        val srcJar = tempDir.resolve("mc-26.2-meth.jar")
        val tgtJar = tempDir.resolve("mc-26.1.2-meth.jar")
        val srcClasses = mapOf(
            "net/minecraft/commands/CommandSourceStack" to minimalClassBytes(
                "net/minecraft/commands/CommandSourceStack",
                fields = emptyList(),
                methods = listOf("getServer"),
                methodDescs = mapOf("getServer" to "()Lnet/minecraft/server/MinecraftServer;"),
            ),
            "net/minecraft/server/MinecraftServer" to minimalClassBytes(
                "net/minecraft/server/MinecraftServer",
                fields = emptyList(),
                methods = listOf("getWorldData"),
                methodDescs = mapOf("getWorldData" to "()Lnet/minecraft/world/level/storage/WorldData;"),
            ),
            "net/minecraft/world/level/storage/WorldData" to minimalClassBytes(
                "net/minecraft/world/level/storage/WorldData",
                fields = emptyList(),
                methods = listOf("isAllowCommands", "setAllowCommands"),
                methodDescs = mapOf("isAllowCommands" to "()Z", "setAllowCommands" to "(Z)V"),
            ),
        )
        val tgtClasses = mapOf(
            "net/minecraft/commands/CommandSourceStack" to minimalClassBytes(
                "net/minecraft/commands/CommandSourceStack",
                fields = emptyList(),
                methods = listOf("getServer"),
                methodDescs = mapOf("getServer" to "()Lnet/minecraft/server/MinecraftServer;"),
            ),
            "net/minecraft/server/MinecraftServer" to minimalClassBytes(
                "net/minecraft/server/MinecraftServer",
                fields = emptyList(),
                methods = listOf("getWorldData"),
                methodDescs = mapOf("getWorldData" to "()Lnet/minecraft/world/level/storage/WorldData;"),
            ),
            "net/minecraft/world/level/storage/WorldData" to minimalClassBytes(
                "net/minecraft/world/level/storage/WorldData",
                fields = emptyList(),
                methods = listOf("isAllowCommands"),
                methodDescs = mapOf("isAllowCommands" to "()Z"),
            ),
        )
        writeSyntheticJar(srcJar, srcClasses)
        writeSyntheticJar(tgtJar, tgtClasses)
        val sdk = Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = tgtJar)

        // Negative: 26.2-only WorldData.setAllowCommands via CommandContext<CommandSourceStack> + var -> refuses [MISSING_TARGET_SDK]
        val dirBad = tempDir.resolve("val-262-only-method")
        writeProject(
            dirBad,
            javaFiles = mapOf(
                "com/synth/demo/CmdBad.java" to """
                    package com.synth.demo;
                    import com.mojang.brigadier.context.CommandContext;
                    import net.minecraft.commands.CommandSourceStack;
                    public class CmdBad {
                        public void run(CommandContext<CommandSourceStack> ctx) {
                            var source = ctx.getSource();
                            var server = source.getServer();
                            server.getWorldData().setAllowCommands(true);
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val badRes = Fabric262To2612ValidationPass(sdk).apply(dirBad)
        assertTrue(
            badRes.refusals.any {
                it.reason.contains("[MISSING_TARGET_SDK]") &&
                    it.reason.contains("net.minecraft.world.level.storage.WorldData.setAllowCommands")
            },
            "${badRes.refusals}"
        )

        // Positive: WorldData.isAllowCommands present in both 26.2 and 26.1.2 -> passes cleanly!
        val dirOk = tempDir.resolve("val-2612-method-ok")
        writeProject(
            dirOk,
            javaFiles = mapOf(
                "com/synth/demo/CmdOk.java" to """
                    package com.synth.demo;
                    import com.mojang.brigadier.context.CommandContext;
                    import net.minecraft.commands.CommandSourceStack;
                    public class CmdOk {
                        public boolean run(CommandContext<CommandSourceStack> ctx) {
                            var source = ctx.getSource();
                            var server = source.getServer();
                            return server.getWorldData().isAllowCommands();
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val okRes = Fabric262To2612ValidationPass(sdk).apply(dirOk)
        assertTrue(okRes.refusals.isEmpty(), "${okRes.refusals}")
    }

    @Test
    fun `backports 26_2 TextColor named constants to fromLegacyFormat with bytecode proof and shadowing safety`() {
        val targetJar = tempDir.resolve("mc-26.1.2-tc.jar")
        writeSyntheticJar(
            targetJar,
            mapOf(
                "net/minecraft/network/chat/TextColor" to minimalClassBytes(
                    "net/minecraft/network/chat/TextColor",
                    fields = listOf("CODEC"),
                    methods = listOf("fromLegacyFormat"),
                    methodDescs = mapOf("fromLegacyFormat" to "(Lnet/minecraft/ChatFormatting;)Lnet/minecraft/network/chat/TextColor;"),
                ),
                "net/minecraft/ChatFormatting" to minimalClassBytes(
                    "net/minecraft/ChatFormatting",
                    fields = listOf("DARK_PURPLE", "WHITE", "GOLD"),
                    methods = emptyList(),
                ),
            ),
        )
        val sdkOk = Fabric262To2612SdkContext(targetJarOverride = targetJar)

        // Positive: qualified TextColor.DARK_PURPLE + static-imported TextColor.WHITE, leaving TextColor.CODEC untouched
        val dirOk = tempDir.resolve("tc-ok")
        writeProject(
            dirOk,
            javaFiles = mapOf(
                "com/synth/demo/ColorDemo.java" to """
                    package com.synth.demo;
                    import net.minecraft.network.chat.TextColor;
                    import static net.minecraft.network.chat.TextColor.WHITE;
                    public class ColorDemo {
                        public Object run() {
                            return new Object[] { TextColor.DARK_PURPLE.getValue(), WHITE.getValue(), TextColor.CODEC };
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val okRes = Fabric262To2612ApiPass(sdkOk).apply(dirOk)
        assertTrue(okRes.refusals.isEmpty(), "${okRes.refusals}")
        val outOk = dirOk.resolve("src/main/java/com/synth/demo/ColorDemo.java").readText()
        assertTrue(outOk.contains("import net.minecraft.ChatFormatting;"), outOk)
        assertTrue(outOk.contains("TextColor.fromLegacyFormat(ChatFormatting.DARK_PURPLE).getValue()"), outOk)
        assertTrue(outOk.contains("TextColor.fromLegacyFormat(ChatFormatting.WHITE).getValue()"), outOk)
        assertTrue(outOk.contains("TextColor.CODEC"), outOk)
        assertFalse(outOk.contains("import static net.minecraft.network.chat.TextColor.WHITE;"), outOk)

        // Shadowed local TextColor must remain untouched
        val dirShadow = tempDir.resolve("tc-shadow")
        writeProject(
            dirShadow,
            javaFiles = mapOf(
                "com/synth/demo/ShadowColor.java" to """
                    package com.synth.demo;
                    public class ShadowColor {
                        static class TextColor { static final String WHITE = "#fff"; }
                        public String run() { return TextColor.WHITE; }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val shadowRes = Fabric262To2612ApiPass(sdkOk).apply(dirShadow)
        assertTrue(shadowRes.refusals.isEmpty() && shadowRes.changes.isEmpty(), "${shadowRes.refusals} ${shadowRes.changes}")

        // Negative: target SDK populated without TextColor.fromLegacyFormat -> refuses [MISSING_TARGET_SDK]
        val badJar = tempDir.resolve("mc-26.1.2-no-tc.jar")
        writeSyntheticJar(
            badJar,
            mapOf("net/minecraft/resources/Identifier" to minimalClassBytes("net/minecraft/resources/Identifier", emptyList(), emptyList())),
        )
        val dirBad = tempDir.resolve("tc-no-sdk")
        writeProject(
            dirBad,
            javaFiles = mapOf(
                "com/synth/demo/BadColor.java" to """
                    package com.synth.demo;
                    import net.minecraft.network.chat.TextColor;
                    public class BadColor { public TextColor c() { return TextColor.WHITE; } }
                """.trimIndent() + "\n"
            ),
        )
        val badRes = Fabric262To2612ApiPass(Fabric262To2612SdkContext(targetJarOverride = badJar)).apply(dirBad)
        assertTrue(
            badRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_TEXT_COLOR_CONSTANTS &&
                    it.reason.contains("[MISSING_TARGET_SDK]")
            },
            "${badRes.refusals}"
        )
    }

    @Test
    fun `validation pass catches 26_2 SDK method arity mismatches across interfaces while honoring ACC_VARARGS and matching signatures`() {
        val srcJar = tempDir.resolve("mc-26.2-arity.jar")
        val tgtJar = tempDir.resolve("mc-26.1.2-arity.jar")
        val srcClasses = mapOf(
            "net/minecraft/client/renderer/OrderedSubmitNodeCollector" to minimalClassBytes(
                "net/minecraft/client/renderer/OrderedSubmitNodeCollector",
                fields = emptyList(),
                methods = listOf("submitBreakingBlockModel", "log"),
                methodDescs = mapOf(
                    "submitBreakingBlockModel" to "(Ljava/lang/Object;Ljava/util/List;I)V",
                    "log" to "(Ljava/lang/String;[Ljava/lang/Object;)V",
                ),
                varargsMethods = setOf("log"),
            ),
            "net/minecraft/client/renderer/SubmitNodeCollector" to minimalClassBytes(
                "net/minecraft/client/renderer/SubmitNodeCollector",
                fields = emptyList(),
                methods = emptyList(),
                interfaces = listOf("net/minecraft/client/renderer/OrderedSubmitNodeCollector"),
            ),
        )
        val tgtClasses = mapOf(
            "net/minecraft/client/renderer/OrderedSubmitNodeCollector" to minimalClassBytes(
                "net/minecraft/client/renderer/OrderedSubmitNodeCollector",
                fields = emptyList(),
                methods = listOf("submitBreakingBlockModel", "log"),
                methodDescs = mapOf(
                    "submitBreakingBlockModel" to "(Ljava/lang/Object;Ljava/lang/Object;JI)V",
                    "log" to "(Ljava/lang/String;[Ljava/lang/Object;)V",
                ),
                varargsMethods = setOf("log"),
            ),
            "net/minecraft/client/renderer/SubmitNodeCollector" to minimalClassBytes(
                "net/minecraft/client/renderer/SubmitNodeCollector",
                fields = emptyList(),
                methods = emptyList(),
                interfaces = listOf("net/minecraft/client/renderer/OrderedSubmitNodeCollector"),
            ),
        )
        writeSyntheticJar(srcJar, srcClasses)
        writeSyntheticJar(tgtJar, tgtClasses)
        val sdk = Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = tgtJar)

        // Negative: 3-arg 26.2 submitBreakingBlockModel called on sub-interface SubmitNodeCollector -> refuses [NON_LOSSLESS_FEATURE]
        val dirBad = tempDir.resolve("val-arity-bad")
        writeProject(
            dirBad,
            javaFiles = mapOf(
                "com/synth/demo/ArityBad.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import net.minecraft.client.renderer.SubmitNodeCollector;
                    public class ArityBad {
                        public void run(SubmitNodeCollector collector, Object pose, List<Object> parts) {
                            collector.submitBreakingBlockModel(pose, parts, 3);
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val badRes = Fabric262To2612ValidationPass(sdk).apply(dirBad)
        assertTrue(
            badRes.refusals.any {
                it.reason.contains("[NON_LOSSLESS_FEATURE]") &&
                    it.reason.contains("submitBreakingBlockModel(3 args)")
            },
            "${badRes.refusals}"
        )

        // Positive: matching 4-arg call, varargs with 1/2/3 args, and java.lang.Object.toString() all pass cleanly!
        val dirOk = tempDir.resolve("val-arity-ok")
        writeProject(
            dirOk,
            javaFiles = mapOf(
                "com/synth/demo/ArityOk.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.renderer.SubmitNodeCollector;
                    public class ArityOk {
                        public String run(SubmitNodeCollector collector, Object pose, Object model) {
                            collector.submitBreakingBlockModel(pose, model, 0L, 3);
                            collector.log("a");
                            collector.log("a", 1);
                            collector.log("a", 1, 2);
                            return collector.toString();
                        }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val okRes = Fabric262To2612ValidationPass(sdk).apply(dirOk)
        assertTrue(okRes.refusals.isEmpty(), "${okRes.refusals}")
    }

    @Test
    fun `refuses cached third-party Fabric mod JAR whose fabric_mod_json depends_minecraft excludes 26_1_2 while accepting 26_1_2-compatible JARs`() {
        val fakeGradleHome = tempDir.resolve("fake-gradle-jij-cache")
        // Negative: dev.xpple:clientarguments:1.13.1 whose JAR fabric.mod.json requires minecraft >=26.2-rc.1 <26.3 (empty POM!)
        val badCacheDir = fakeGradleHome.resolve("caches/modules-2/files-2.1/dev.xpple/clientarguments/1.13.1/abc123")
        Files.createDirectories(badCacheDir)
        val badJar = badCacheDir.resolve("clientarguments-1.13.1.jar")
        JarOutputStream(Files.newOutputStream(badJar)).use { jos ->
            jos.putNextEntry(JarEntry("fabric.mod.json"))
            jos.write(
                """{"schemaVersion":1,"id":"clientarguments","version":"1.13.1","environment":"client","depends":{"minecraft":">=26.2-rc.1 <26.3"}}"""
                    .toByteArray()
            )
            jos.closeEntry()
        }

        // Positive: compatible third-party Fabric library whose fabric.mod.json accepts >=26.1 <26.3
        val okCacheDir = fakeGradleHome.resolve("caches/modules-2/files-2.1/com.example/compatlib/1.0.0/def456")
        Files.createDirectories(okCacheDir)
        val okJar = okCacheDir.resolve("compatlib-1.0.0.jar")
        JarOutputStream(Files.newOutputStream(okJar)).use { jos ->
            jos.putNextEntry(JarEntry("fabric.mod.json"))
            jos.write(
                """{"schemaVersion":1,"id":"compatlib","version":"1.0.0","depends":{"minecraft":">=26.1-alpha.8 <26.3"}}"""
                    .toByteArray()
            )
            jos.closeEntry()
        }

        // Positive 2: legacy 26.1 compile-only stub (minecraft=26.1, does NOT target 26.2) -> not misclassified as 26.2 dep
        val stubCacheDir = fakeGradleHome.resolve("caches/modules-2/files-2.1/curse.maven/configured-457570/7820635/ghi789")
        Files.createDirectories(stubCacheDir)
        val stubJar = stubCacheDir.resolve("configured-457570-7820635.jar")
        JarOutputStream(Files.newOutputStream(stubJar)).use { jos ->
            jos.putNextEntry(JarEntry("fabric.mod.json"))
            jos.write("""{"schemaVersion":1,"id":"configured","version":"2.6.0","depends":{"minecraft":"26.1"}}""".toByteArray())
            jos.closeEntry()
        }

        val loaderJar = writeSyntheticModJar(tempDir.resolve("loader-jij-mc.jar"), "fabricloader", "0.19.5")
        val fapiJar = writeSyntheticModJar(tempDir.resolve("fapi-jij-mc.jar"), "fabric-api", "0.155.5+26.1.2")
        val modmenuJar = writeSyntheticModJar(tempDir.resolve("modmenu-jij-mc.jar"), "modmenu", "18.0.0")
        val sdkBad = Fabric262To2612SdkContext(
            targetClasspathOverride = listOf(loaderJar, fapiJar, modmenuJar),
            gradleCacheRootOverride = fakeGradleHome,
        )

        val dirBad = tempDir.resolve("dep-jar-262-mc-bad")
        writeProject(dirBad)
        val buildBad = dirBad.resolve("build.gradle")
        buildBad.writeText(
            """
            plugins { id 'net.fabricmc.fabric-loom' version '1.20.2' }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                implementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                implementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
                implementation "dev.xpple:clientarguments:1.13.1"
                include "dev.xpple:clientarguments:1.13.1"
            }
            """.trimIndent() + "\n"
        )
        val origBuildBad = buildBad.readText()
        val resBad = Fabric262To2612GradleAndResourcePass(sdkBad).apply(dirBad)
        assertTrue(
            resBad.refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_TRANSITIVE_262_DEPENDENCY &&
                    it.reason.contains("[MISSING_TARGET_SDK]") &&
                    it.reason.contains("clientarguments") &&
                    it.reason.contains(">=26.2-rc.1 <26.3")
            },
            "${resBad.refusals}"
        )
        assertEquals(origBuildBad, buildBad.readText())

        val sdkOk = Fabric262To2612SdkContext(
            targetClasspathOverride = listOf(loaderJar, fapiJar, modmenuJar),
            gradleCacheRootOverride = fakeGradleHome,
        )
        val dirOk = tempDir.resolve("dep-jar-2612-mc-ok")
        writeProject(dirOk)
        dirOk.resolve("build.gradle").writeText(
            """
            plugins { id 'net.fabricmc.fabric-loom' version '1.20.2' }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                implementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                implementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
                implementation "com.example:compatlib:1.0.0"
                include "com.example:compatlib:1.0.0"
                modCompileOnly "curse.maven:configured-457570:7820635"
                implementation "maven.modrinth:modmenu:20.0.1"
            }
            """.trimIndent() + "\n"
        )
        val resOk = Fabric262To2612GradleAndResourcePass(sdkOk).apply(dirOk)
        assertTrue(resOk.refusals.isEmpty(), "${resOk.refusals}")
        assertTrue(dirOk.resolve("build.gradle").readText().contains("maven.modrinth:modmenu:18.0.0"))

        val sdkMissingModmenu = Fabric262To2612SdkContext(
            targetClasspathOverride = listOf(loaderJar, fapiJar),
            gradleCacheRootOverride = fakeGradleHome,
        )
        val dirMissingModmenu = tempDir.resolve("dep-jar-missing-modmenu")
        writeProject(dirMissingModmenu)
        val buildMissing = dirMissingModmenu.resolve("build.gradle")
        buildMissing.writeText(
            """
            plugins { id 'net.fabricmc.fabric-loom' version '1.20.2' }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                implementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                implementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
                implementation "maven.modrinth:modmenu:20.0.1"
            }
            """.trimIndent() + "\n"
        )
        val origBuildMissing = buildMissing.readText()
        val resMissing = Fabric262To2612GradleAndResourcePass(sdkMissingModmenu).apply(dirMissingModmenu)
        assertTrue(
            resMissing.refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_DEPENDENCY_COORD &&
                    it.reason.contains("[MISSING_TARGET_SDK]") &&
                    it.reason.contains("modmenu")
            },
            "${resMissing.refusals}"
        )
        assertEquals(origBuildMissing, buildMissing.readText())
    }

    @Test
    fun `refuses unparseable Java source cleanly`() {
        val dir = tempDir.resolve("bad-java")
        writeProject(
            dir,
            javaFiles = mapOf(
                "com/synth/demo/Broken.java" to "package com.synth.demo; public class Broken { void f() { var _ = 1; } }\n"
            ),
        )
        val res = Fabric262To2612ApiPass(Fabric262To2612SdkContext()).apply(dir)
        assertTrue(res.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("Failed to parse Java AST") }, "${res.refusals}")
    }
}
