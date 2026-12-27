package com.modporter.rules.fabric262to2612

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Fabric262To2612M10RulesTest {
    @TempDir lateinit var tempDir: Path

    private fun writeProject(dir: Path, javaFiles: Map<String, String>) {
        dir.createDirectories()
        dir.resolve("build.gradle").writeText("plugins { id 'net.fabricmc.fabric-loom' version '1.20.2' }\n")
        dir.resolve("gradle.properties").writeText("minecraft_version=26.2\n")
        for ((rel, content) in javaFiles) {
            val f = dir.resolve("src/main/java").resolve(rel)
            f.parent.createDirectories()
            f.writeText(content)
        }
    }

    private fun writeJar(jarPath: Path, classes: Map<String, ByteArray>): Path {
        JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
            for ((internalName, bytes) in classes) {
                jos.putNextEntry(JarEntry("$internalName.class"))
                jos.write(bytes)
                jos.closeEntry()
            }
        }
        return jarPath
    }

    private fun minimalClassBytes(
        internalName: String,
        fields: List<String> = emptyList(),
        methods: List<Triple<String, String, Int>> = emptyList(),
        methodSigs: Map<String, String> = emptyMap(),
        parentName: String = "java/lang/Object",
        classAccess: Int = 0x0021,
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        val cp = mutableListOf<Pair<Int, Any>>()
        val utf8 = linkedMapOf<String, Int>()
        fun addUtf8(s: String): Int = utf8.getOrPut(s) { cp.add(1 to s); cp.size }
        fun addClass(n: String): Int { val i = addUtf8(n); cp.add(7 to i); return cp.size }

        val thisIdx = addClass(internalName)
        val superIdx = addClass(parentName)
        val sigAttrIdx = if (methodSigs.isNotEmpty()) addUtf8("Signature") else -1
        val fieldDescIdx = addUtf8("I")
        val fIdxs = fields.map { addUtf8(it) }
        val mMeta = methods.map { (name, desc, acc) ->
            listOf(addUtf8(name), addUtf8(desc), acc, methodSigs[name + desc]?.let { addUtf8(it) } ?: -1)
        }

        dos.writeInt(0xCAFEBABE.toInt())
        dos.writeShort(0); dos.writeShort(65)
        dos.writeShort(cp.size + 1)
        for ((tag, payload) in cp) {
            dos.writeByte(tag)
            when (tag) {
                1 -> dos.writeUTF(payload as String)
                7 -> dos.writeShort(payload as Int)
            }
        }
        dos.writeShort(classAccess); dos.writeShort(thisIdx); dos.writeShort(superIdx); dos.writeShort(0)
        dos.writeShort(fIdxs.size)
        for (fi in fIdxs) { dos.writeShort(0x0019); dos.writeShort(fi); dos.writeShort(fieldDescIdx); dos.writeShort(0) }
        dos.writeShort(mMeta.size)
        for (m in mMeta) {
            dos.writeShort(m[2]); dos.writeShort(m[0]); dos.writeShort(m[1])
            if (m[3] >= 0) {
                dos.writeShort(1); dos.writeShort(sigAttrIdx); dos.writeInt(2); dos.writeShort(m[3])
            } else {
                dos.writeShort(0)
            }
        }
        dos.writeShort(0)
        dos.flush()
        return baos.toByteArray()
    }

    private fun tagBuilderSdkJar(name: String, target: Boolean): Path {
        val provider = "net/fabricmc/fabric/api/datagen/v1/provider/FabricTagsProvider"
        val block = "$provider\$BlockTagsProvider"
        val item = "$provider\$ItemTagsProvider"
        val mid = "$provider\$FabricIntrinsicHolderTagsProvider"
        val tag = "Lnet/minecraft/tags/TagKey"
        val app = "net/minecraft/data/tags/TagAppender"
        val key = "Lnet/minecraft/resources/ResourceKey"
        val blk = "Lnet/minecraft/world/level/block/Block;"
        val itm = "Lnet/minecraft/world/item/Item;"
        val special = "Lnet/minecraft/data/tags/BlockItemTagAppender"
        val generic = if (target) "$key<TT;>;TT;" else "TT;"
        val addSingleDesc = if (target) "(Ljava/lang/Object;)L$app;" else "($key;)L$app;"
        val addSingleSig = if (target) "(TE;)L$app<TE;TT;>;" else "($key<TT;>;)L$app<TT;>;"
        val addVarDesc = if (target) "([Ljava/lang/Object;)L$app;" else "([$key;)L$app;"
        val addVarSig = if (target) "([TE;)L$app<TE;TT;>;" else "([$key<TT;>;)L$app<TT;>;"

        val classes = mutableMapOf(
            provider to minimalClassBytes(
                provider,
                methods = listOf(Triple("builder", "($tag;)L$app;", 4)),
                methodSigs = mapOf("builder($tag;)L$app;" to "($tag<TT;>;)L$app<$generic>;"),
            ),
            app to minimalClassBytes(
                app,
                methods = listOf(
                    Triple("add", addSingleDesc, 0x0001),
                    Triple("add", addVarDesc, 0x0081),
                ),
                methodSigs = mapOf(
                    "add$addSingleDesc" to addSingleSig,
                    "add$addVarDesc" to addVarSig,
                ),
            ),
        )
        if (target) {
            classes[mid] = minimalClassBytes(mid, parentName = provider)
            classes[block] = minimalClassBytes(block, parentName = mid)
            classes[item] = minimalClassBytes(item, parentName = mid)
        } else {
            classes[block] = minimalClassBytes(
                block,
                methods = listOf(Triple("builder", "($tag;)$special;", 4)),
                methodSigs = mapOf("builder($tag;)$special;" to "($tag<$blk>;)$special<$blk>;"),
                parentName = provider,
            )
            classes[item] = minimalClassBytes(
                item,
                methods = listOf(Triple("builder", "($tag;)$special;", 4)),
                methodSigs = mapOf("builder($tag;)$special;" to "($tag<$itm>;)$special<$itm>;"),
                parentName = provider,
            )
        }
        return writeJar(tempDir.resolve("$name.jar"), classes)
    }

    @Test
    fun `unwraps chained collection field accessors like Blocks CONCRETE lime asItem while preserving trailing call`() {
        val dir = tempDir.resolve("coll-chain")
        writeProject(
            dir,
            mapOf(
                "com/synth/demo/ConcreteUser.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.level.block.Blocks;
                    public class ConcreteUser {
                        public Object a() { return Blocks.CONCRETE.lime().asItem(); }
                        public Object b() { return Blocks.WOOL.red().defaultBlockState(); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val res = Fabric262To2612ApiPass(Fabric262To2612SdkContext()).apply(dir)
        assertTrue(res.refusals.isEmpty(), "${res.refusals}")
        val out = dir.resolve("src/main/java/com/synth/demo/ConcreteUser.java").readText()
        assertTrue(out.contains("Blocks.LIME_CONCRETE.asItem()"), out)
        assertTrue(out.contains("Blocks.RED_WOOL.defaultBlockState()"), out)
    }

    @Test
    fun `supports paired-SDK varargs TagAppender add and non-escaping local var alias while refusing escapes and non-key args`() {
        val srcJar = tagBuilderSdkJar("src-tags", target = false)
        val dstJar = tagBuilderSdkJar("dst-tags", target = true)
        val sdk = Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)

        val okDir = tempDir.resolve("tags-m10-ok")
        writeProject(
            okDir,
            mapOf(
                "com/synth/demo/GoodTags.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;
                    import net.minecraft.resources.ResourceKey;
                    import net.minecraft.tags.BlockTags;
                    import net.minecraft.tags.ItemTags;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.level.block.Block;
                    public class GoodTags extends FabricTagsProvider.BlockTagsProvider {
                        void work(ResourceKey<Block> k1, ResourceKey<Block> k2, List<ResourceKey<Block>> ks) {
                            builder(BlockTags.DOORS).add(k1, k2);
                            var pick = builder(BlockTags.MINEABLE_WITH_PICKAXE);
                            ks.forEach(k -> pick.add(k));
                            ks.forEach(k -> { pick.add(k); });
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val okRes = Fabric262To2612ApiPass(sdk).apply(okDir)
        assertTrue(okRes.refusals.isEmpty(), "${okRes.refusals}")

        // Negative 1: varargs with a non-ResourceKey argument -> refuses [NON_LOSSLESS_FEATURE]
        val badVarDir = tempDir.resolve("tags-bad-varargs")
        writeProject(
            badVarDir,
            mapOf(
                "com/synth/demo/BadVarargs.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;
                    import net.minecraft.resources.ResourceKey;
                    import net.minecraft.tags.BlockTags;
                    import net.minecraft.world.level.block.Block;
                    public class BadVarargs extends FabricTagsProvider.BlockTagsProvider {
                        void work(ResourceKey<Block> k1, Block rawBlock) {
                            builder(BlockTags.DOORS).add(k1, rawBlock);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val badVarRes = Fabric262To2612ApiPass(sdk).apply(badVarDir)
        assertTrue(badVarRes.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${badVarRes.refusals}")

        // Negative 2: local var alias that escapes by being passed as an argument -> refuses [NON_LOSSLESS_FEATURE]
        val badAliasDir = tempDir.resolve("tags-bad-alias")
        writeProject(
            badAliasDir,
            mapOf(
                "com/synth/demo/BadAlias.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.datagen.v1.provider.FabricTagsProvider;
                    import net.minecraft.tags.BlockTags;
                    public class BadAlias extends FabricTagsProvider.BlockTagsProvider {
                        void helper(Object o) {}
                        void work() {
                            var pick = builder(BlockTags.DOORS);
                            helper(pick);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val badAliasRes = Fabric262To2612ApiPass(sdk).apply(badAliasDir)
        assertTrue(badAliasRes.refusals.any { it.reason.contains("[NON_LOSSLESS_FEATURE]") }, "${badAliasRes.refusals}")
    }

    @Test
    fun `migrates compound minecraft range lt 26_4 and refuses 26_2-only SDK fields in ValidationPass`() {
        // 1. fabric.mod.json minecraft ">=26.2 <26.4" -> ">=26.1.2 <26.2"
        val rangeDir = tempDir.resolve("range-lt-264")
        writeProject(rangeDir, emptyMap())
        val fmj = rangeDir.resolve("src/main/resources/fabric.mod.json")
        fmj.parent.createDirectories()
        fmj.writeText("""{"schemaVersion":1,"id":"tab","version":"1.0","depends":{"minecraft":">=26.2 <26.4"}}""")
        val rangeRes = Fabric262To2612GradleAndResourcePass(Fabric262To2612SdkContext()).apply(rangeDir)
        assertTrue(rangeRes.refusals.isEmpty(), "${rangeRes.refusals}")
        assertTrue(fmj.readText().contains("\">=26.1.2 <26.2\""), fmj.readText())

        // 2. Paired-SDK field validation catches 26.2-only ParticleTypes.NOXIOUS_GAS while allowing FLAME
        val ptInternal = "net/minecraft/core/particles/ParticleTypes"
        val srcPt = writeJar(tempDir.resolve("src-pt.jar"), mapOf(ptInternal to minimalClassBytes(ptInternal, fields = listOf("FLAME", "NOXIOUS_GAS"))))
        val dstPt = writeJar(tempDir.resolve("dst-pt.jar"), mapOf(ptInternal to minimalClassBytes(ptInternal, fields = listOf("FLAME"))))
        val sdk = Fabric262To2612SdkContext(sourceJarOverride = srcPt, targetJarOverride = dstPt)

        val okPtDir = tempDir.resolve("pt-ok")
        writeProject(
            okPtDir,
            mapOf(
                "com/synth/demo/GoodPt.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.particles.ParticleTypes;
                    public class GoodPt { Object p() { return ParticleTypes.FLAME; } }
                """.trimIndent() + "\n",
            ),
        )
        assertTrue(Fabric262To2612ValidationPass(sdk).apply(okPtDir).refusals.isEmpty())

        val badPtDir = tempDir.resolve("pt-bad")
        val badSrc = """
            package com.synth.demo;
            import net.minecraft.core.particles.ParticleTypes;
            import static net.minecraft.core.particles.ParticleTypes.NOXIOUS_GAS;
            public class BadPt {
                Object p1() { return ParticleTypes.NOXIOUS_GAS; }
                Object p2() { return NOXIOUS_GAS; }
            }
        """.trimIndent() + "\n"
        writeProject(badPtDir, mapOf("com/synth/demo/BadPt.java" to badSrc))
        val badPtRes = Fabric262To2612ValidationPass(sdk).apply(badPtDir)
        assertTrue(
            badPtRes.refusals.count {
                it.ruleId == Fabric262To2612ValidationPass.RULE_VALIDATE_NO_262_ONLY_APIS &&
                    it.reason.contains("[MISSING_TARGET_SDK]") &&
                    it.reason.contains("NOXIOUS_GAS")
            } == 2,
            "${badPtRes.refusals}",
        )
        assertEquals(badSrc, badPtDir.resolve("src/main/java/com/synth/demo/BadPt.java").readText())
    }

    @Test
    fun `converts Mixin target that became package-private in 26_1_2 to targets string and refuses extra type references`() {
        val armorSlot = "net/minecraft/world/inventory/ArmorSlot"
        val srcJar = writeJar(
            tempDir.resolve("src-armorslot.jar"),
            mapOf(armorSlot to minimalClassBytes(armorSlot, classAccess = 0x0021)),
        )
        val dstJar = writeJar(
            tempDir.resolve("dst-armorslot.jar"),
            mapOf(armorSlot to minimalClassBytes(armorSlot, classAccess = 0x0020)),
        )
        val sdk = Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)

        val okDir = tempDir.resolve("mixin-pkg-priv-ok")
        writeProject(
            okDir,
            mapOf(
                "com/synth/demo/ArmorSlotMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.inventory.ArmorSlot;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(ArmorSlot.class)
                    public abstract class ArmorSlotMixin {}
                """.trimIndent() + "\n",
            ),
        )
        val okRes = Fabric262To2612ApiPass(sdk).apply(okDir)
        assertTrue(okRes.refusals.isEmpty(), "${okRes.refusals}")
        val okOut = okDir.resolve("src/main/java/com/synth/demo/ArmorSlotMixin.java").readText()
        assertTrue(okOut.contains("@Mixin(targets = \"net.minecraft.world.inventory.ArmorSlot\")"), okOut)
        assertTrue(!okOut.contains("import net.minecraft.world.inventory.ArmorSlot;"), okOut)

        // Negative: package-private target also referenced as a parameter type -> fails closed
        val badDir = tempDir.resolve("mixin-pkg-priv-bad")
        writeProject(
            badDir,
            mapOf(
                "com/synth/demo/BadArmorSlotMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.inventory.ArmorSlot;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(ArmorSlot.class)
                    public abstract class BadArmorSlotMixin {
                        void use(ArmorSlot s) {}
                    }
                """.trimIndent() + "\n",
            ),
        )
        val badRes = Fabric262To2612ApiPass(sdk).apply(badDir)
        assertTrue(
            badRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_MIXIN_NON_PUBLIC_TARGET &&
                    it.reason.contains("[NON_LOSSLESS_FEATURE]")
            },
            "${badRes.refusals}",
        )
    }
}
