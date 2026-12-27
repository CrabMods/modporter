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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Fabric262To2612M9RulesTest {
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
        fieldDescs: Map<String, String> = emptyMap(),
        methods: List<String> = emptyList(),
        methodDescs: Map<String, String> = emptyMap(),
        methodAccess: Int = 0x0009,
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        val cp = mutableListOf<Pair<Int, Any>>()
        val utf8 = linkedMapOf<String, Int>()
        fun addUtf8(s: String): Int = utf8.getOrPut(s) { cp.add(1 to s); cp.size }
        fun addClass(n: String): Int { val i = addUtf8(n); cp.add(7 to i); return cp.size }

        val thisIdx = addClass(internalName)
        val superIdx = addClass("java/lang/Object")
        val defFieldDescIdx = addUtf8("I")
        val defDescIdx = addUtf8("()V")
        val fIdxs = fields.map { f -> addUtf8(f) to (fieldDescs[f]?.let { addUtf8(it) } ?: defFieldDescIdx) }
        val mIdxs = methods.map { m -> addUtf8(m) to (methodDescs[m]?.let { addUtf8(it) } ?: defDescIdx) }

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
        dos.writeShort(0x0021); dos.writeShort(thisIdx); dos.writeShort(superIdx); dos.writeShort(0)
        dos.writeShort(fIdxs.size)
        for ((fn, fd) in fIdxs) { dos.writeShort(0x0019); dos.writeShort(fn); dos.writeShort(fd); dos.writeShort(0) }
        dos.writeShort(mIdxs.size)
        for ((mn, md) in mIdxs) { dos.writeShort(methodAccess); dos.writeShort(mn); dos.writeShort(md); dos.writeShort(0) }
        dos.writeShort(0)
        dos.flush()
        return baos.toByteArray()
    }

    private fun idsClassBytes(internalName: String, entries: List<Pair<String, String>>): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        val cp = mutableListOf<Pair<Int, Any>>()
        val utf8 = linkedMapOf<String, Int>()
        fun addUtf8(s: String): Int = utf8.getOrPut(s) { cp.add(1 to s); cp.size }
        fun addClass(n: String): Int { val i = addUtf8(n); cp.add(7 to i); return cp.size }
        fun addString(s: String): Int { val i = addUtf8(s); cp.add(8 to i); return cp.size }
        fun addNat(n: String, d: String): Int { val ni = addUtf8(n); val di = addUtf8(d); cp.add(12 to (ni to di)); return cp.size }
        fun addFieldRef(c: Int, n: String, d: String): Int { val nat = addNat(n, d); cp.add(9 to (c to nat)); return cp.size }
        fun addMethodRef(c: Int, n: String, d: String): Int { val nat = addNat(n, d); cp.add(10 to (c to nat)); return cp.size }

        val thisIdx = addClass(internalName)
        val superIdx = addClass("java/lang/Object")
        val rkDesc = "Lnet/minecraft/resources/ResourceKey;"
        val rkDescIdx = addUtf8(rkDesc)
        val clinitNameIdx = addUtf8("<clinit>")
        val voidDescIdx = addUtf8("()V")
        val codeNameIdx = addUtf8("Code")
        val createRef = addMethodRef(thisIdx, "create", "(Ljava/lang/String;)$rkDesc")
        val fieldMeta = entries.map { (fname, idStr) ->
            Triple(addUtf8(fname), addString(idStr), addFieldRef(thisIdx, fname, rkDesc))
        }

        dos.writeInt(0xCAFEBABE.toInt())
        dos.writeShort(0); dos.writeShort(65)
        dos.writeShort(cp.size + 1)
        for ((tag, payload) in cp) {
            dos.writeByte(tag)
            when (tag) {
                1 -> dos.writeUTF(payload as String)
                7, 8 -> dos.writeShort(payload as Int)
                9, 10, 12 -> {
                    @Suppress("UNCHECKED_CAST")
                    val p = payload as Pair<Int, Int>
                    dos.writeShort(p.first); dos.writeShort(p.second)
                }
            }
        }
        dos.writeShort(0x0021); dos.writeShort(thisIdx); dos.writeShort(superIdx); dos.writeShort(0)
        dos.writeShort(fieldMeta.size)
        for ((fnIdx, _, _) in fieldMeta) {
            dos.writeShort(0x0019); dos.writeShort(fnIdx); dos.writeShort(rkDescIdx); dos.writeShort(0)
        }
        val codeBytes = ByteArrayOutputStream()
        for ((_, strCpIdx, fieldRefIdx) in fieldMeta) {
            codeBytes.write(19) // ldc_w
            codeBytes.write((strCpIdx ushr 8) and 0xFF); codeBytes.write(strCpIdx and 0xFF)
            codeBytes.write(184) // invokestatic create
            codeBytes.write((createRef ushr 8) and 0xFF); codeBytes.write(createRef and 0xFF)
            codeBytes.write(179) // putstatic
            codeBytes.write((fieldRefIdx ushr 8) and 0xFF); codeBytes.write(fieldRefIdx and 0xFF)
        }
        codeBytes.write(177) // return
        val code = codeBytes.toByteArray()

        dos.writeShort(1) // <clinit>
        dos.writeShort(0x0008); dos.writeShort(clinitNameIdx); dos.writeShort(voidDescIdx)
        dos.writeShort(1); dos.writeShort(codeNameIdx); dos.writeInt(12 + code.size)
        dos.writeShort(2); dos.writeShort(0); dos.writeInt(code.size); dos.write(code)
        dos.writeShort(0); dos.writeShort(0)
        dos.writeShort(0)
        dos.flush()
        return baos.toByteArray()
    }

    @Test
    fun `accepts valid Java 22 JEP 456 unnamed variables and refuses invalid underscore declarations or references`() {
        val okDir = tempDir.resolve("jep456-ok")
        writeProject(
            okDir,
            mapOf(
                "com/synth/demo/UnnamedOk.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import java.util.function.BiFunction;
                    public class UnnamedOk {
                        public int run(List<String> items, Object obj) {
                            BiFunction<Integer, Integer, Integer> fn = (a, _) -> a + 1;
                            int count = 0;
                            for (var _ : items) { count++; }
                            try {
                                var _ = fn.apply(count, 0);
                            } catch (RuntimeException _) {
                                return -1;
                            }
                            if (obj instanceof String _) { count++; }
                            return count;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric262To2612SdkContext()
        val apiRes = Fabric262To2612ApiPass(sdk).apply(okDir)
        assertTrue(apiRes.refusals.isEmpty(), "${apiRes.refusals}")
        val valRes = Fabric262To2612ValidationPass(sdk).apply(okDir)
        assertTrue(valRes.refusals.isEmpty(), "${valRes.refusals}")

        val badCases = listOf(
            "field" to "public class Bad { int _ = 1; }",
            "method-param" to "public class Bad { void f(int _) {} }",
            "ref" to "public class Bad { void f() { int x = _; } }",
            "method-name" to "public class Bad { void _() {} }",
            "uninit-local" to "public class Bad { void f() { int _; } }",
            "uninit-for" to "public class Bad { void f() { for (int _; ; ) {} } }",
        )
        for ((name, src) in badCases) {
            val badDir = tempDir.resolve("jep456-bad-$name")
            writeProject(badDir, mapOf("com/synth/demo/Bad.java" to "package com.synth.demo;\n$src\n"))
            val res = Fabric262To2612ApiPass(Fabric262To2612SdkContext()).apply(badDir)
            assertTrue(res.refusals.any { it.ruleId == Fabric262To2612ApiPass.RULE_PARSE_CHECK }, "$name: ${res.refusals}")
        }
    }

    @Test
    fun `backports paired-SDK ResourceKey Ids constants and refuses 26_2-only or unproven entries`() {
        val srcJar = writeJar(
            tempDir.resolve("mc-262-ids.jar"),
            mapOf(
                "net/minecraft/world/entity/EntityTypeIds" to idsClassBytes(
                    "net/minecraft/world/entity/EntityTypeIds",
                    listOf("PIG" to "pig", "WOLF" to "wolf", "SULFUR_CUBE" to "sulfur_cube"),
                ),
            ),
        )
        val rkDesc = "Lnet/minecraft/resources/ResourceKey;"
        val etDesc = "Lnet/minecraft/world/entity/EntityType;"
        val rkCreateDesc = "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/resources/ResourceKey;"
        val idWithDefaultDesc = "(Ljava/lang/String;)Lnet/minecraft/resources/Identifier;"
        val dstJar = writeJar(
            tempDir.resolve("mc-2612-ids.jar"),
            mapOf(
                "net/minecraft/world/entity/EntityType" to minimalClassBytes(
                    "net/minecraft/world/entity/EntityType",
                    fields = listOf("PIG", "WOLF"),
                    fieldDescs = mapOf("PIG" to etDesc, "WOLF" to etDesc),
                ),
                "net/minecraft/core/registries/Registries" to minimalClassBytes(
                    "net/minecraft/core/registries/Registries",
                    fields = listOf("ENTITY_TYPE"),
                    fieldDescs = mapOf("ENTITY_TYPE" to rkDesc),
                ),
                "net/minecraft/resources/ResourceKey" to minimalClassBytes(
                    "net/minecraft/resources/ResourceKey",
                    methods = listOf("create"),
                    methodDescs = mapOf("create" to rkCreateDesc),
                ),
                "net/minecraft/resources/Identifier" to minimalClassBytes(
                    "net/minecraft/resources/Identifier",
                    methods = listOf("withDefaultNamespace"),
                    methodDescs = mapOf("withDefaultNamespace" to idWithDefaultDesc),
                ),
            ),
        )
        // Refusal control (07-03): fake int/'()V' descriptors must NOT satisfy ResourceKey proof
        val fakeDescDstJar = writeJar(
            tempDir.resolve("mc-2612-ids-fake-descs.jar"),
            mapOf(
                "net/minecraft/world/entity/EntityType" to minimalClassBytes(
                    "net/minecraft/world/entity/EntityType",
                    fields = listOf("PIG", "WOLF"),
                ),
                "net/minecraft/core/registries/Registries" to minimalClassBytes(
                    "net/minecraft/core/registries/Registries",
                    fields = listOf("ENTITY_TYPE"),
                ),
                "net/minecraft/resources/ResourceKey" to minimalClassBytes(
                    "net/minecraft/resources/ResourceKey",
                    methods = listOf("create"),
                ),
                "net/minecraft/resources/Identifier" to minimalClassBytes(
                    "net/minecraft/resources/Identifier",
                    methods = listOf("withDefaultNamespace"),
                ),
            ),
        )

        val okDir = tempDir.resolve("ids-ok")
        writeProject(
            okDir,
            mapOf(
                "com/synth/demo/Classifier.java" to """
                    package com.synth.demo;
                    import net.minecraft.resources.ResourceKey;
                    import net.minecraft.world.entity.EntityType;
                    import net.minecraft.world.entity.EntityTypeIds;
                    import static net.minecraft.world.entity.EntityTypeIds.WOLF;
                    public class Classifier {
                        public boolean isTarget(ResourceKey<EntityType<?>> k) {
                            return k == EntityTypeIds.PIG || k == WOLF;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)
        val res = Fabric262To2612ApiPass(sdk).apply(okDir)
        assertTrue(res.refusals.isEmpty(), "${res.refusals}")
        val out = okDir.resolve("src/main/java/com/synth/demo/Classifier.java").readText()
        assertTrue(out.contains("ResourceKey.create(Registries.ENTITY_TYPE, Identifier.withDefaultNamespace(\"pig\"))"), out)
        assertTrue(out.contains("ResourceKey.create(Registries.ENTITY_TYPE, Identifier.withDefaultNamespace(\"wolf\"))"), out)
        assertFalse(out.contains("EntityTypeIds"), out)
        val valRes = Fabric262To2612ValidationPass(sdk).apply(okDir)
        assertTrue(valRes.refusals.isEmpty(), "${valRes.refusals}")

        // Negative: 26.2-only SULFUR_CUBE absent from target 26.1.2 EntityType -> fails closed [MISSING_TARGET_SDK]
        val badTargetDir = tempDir.resolve("ids-sulfur-cube")
        writeProject(
            badTargetDir,
            mapOf(
                "com/synth/demo/BadCube.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.entity.EntityTypeIds;
                    public class BadCube {
                        public Object key() { return EntityTypeIds.SULFUR_CUBE; }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val badTargetRes = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)
        ).apply(badTargetDir)
        assertTrue(
            badTargetRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_RESOURCE_KEY_IDS_TO_CREATE &&
                    it.reason.contains("[MISSING_TARGET_SDK]")
            },
            "${badTargetRes.refusals}",
        )

        // Negative (07-03): fake int / ()V target descriptors must fail closed [MISSING_TARGET_SDK]
        val fakeDescDir = tempDir.resolve("ids-fake-descs")
        val fakeDescSrc = """
            package com.synth.demo;
            import net.minecraft.world.entity.EntityTypeIds;
            public class FakeDescCase {
                public Object key() { return EntityTypeIds.PIG; }
            }
        """.trimIndent() + "\n"
        writeProject(fakeDescDir, mapOf("com/synth/demo/FakeDescCase.java" to fakeDescSrc))
        val fakeDescRes = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = fakeDescDstJar)
        ).apply(fakeDescDir)
        assertTrue(
            fakeDescRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_RESOURCE_KEY_IDS_TO_CREATE &&
                    it.reason.contains("[MISSING_TARGET_SDK]")
            },
            "${fakeDescRes.refusals}",
        )
        assertEquals(fakeDescSrc, fakeDescDir.resolve("src/main/java/com/synth/demo/FakeDescCase.java").readText())

        // Negative: no source SDK -> fails closed [MISSING_SOURCE_SDK]
        val noSrcRes = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(targetJarOverride = dstJar)
        ).apply(badTargetDir)
        assertTrue(
            noSrcRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_RESOURCE_KEY_IDS_TO_CREATE &&
                    it.reason.contains("[MISSING_SOURCE_SDK]")
            },
            "${noSrcRes.refusals}",
        )
    }

    @Test
    fun `backports ExtraCodecs optionalAlwaysPresentFieldOf losslessly and refuses impure or unproven calls`() {
        val desc3 = "(Lcom/mojang/serialization/Codec;Ljava/lang/String;Ljava/lang/Object;)Lcom/mojang/serialization/MapCodec;"
        val desc4 = "(Lcom/mojang/serialization/Codec;Ljava/lang/String;Ljava/lang/Object;Z)Lcom/mojang/serialization/MapCodec;"
        val optDesc = "(Ljava/lang/String;Lcom/mojang/serialization/Codec;Z)Lcom/mojang/serialization/MapCodec;"
        val srcJar = writeJar(
            tempDir.resolve("mc-262-codecs.jar"),
            mapOf(
                "net/minecraft/util/ExtraCodecs" to minimalClassBytes(
                    "net/minecraft/util/ExtraCodecs",
                    methods = listOf("optionalAlwaysPresentFieldOf"),
                    methodDescs = mapOf("optionalAlwaysPresentFieldOf" to desc3),
                ),
            ),
        )
        val srcJar4 = writeJar(
            tempDir.resolve("mc-262-codecs4.jar"),
            mapOf(
                "net/minecraft/util/ExtraCodecs" to minimalClassBytes(
                    "net/minecraft/util/ExtraCodecs",
                    methods = listOf("optionalAlwaysPresentFieldOf"),
                    methodDescs = mapOf("optionalAlwaysPresentFieldOf" to desc4),
                ),
            ),
        )
        val dstJar = writeJar(
            tempDir.resolve("mc-2612-codecs.jar"),
            mapOf(
                "net/minecraft/util/ExtraCodecs" to minimalClassBytes("net/minecraft/util/ExtraCodecs"),
                "com/mojang/serialization/Codec" to minimalClassBytes(
                    "com/mojang/serialization/Codec",
                    methods = listOf("optionalField"),
                    methodDescs = mapOf("optionalField" to optDesc),
                ),
            ),
        )

        val okDir = tempDir.resolve("codecs-ok")
        writeProject(
            okDir,
            mapOf(
                "com/synth/demo/MyCodecs.java" to """
                    package com.synth.demo;
                    import net.minecraft.util.ExtraCodecs;
                    public class MyCodecs {
                        public Object build(int opt) {
                            return ExtraCodecs.optionalAlwaysPresentFieldOf(ExtraCodecs.UNSIGNED_BYTE, "Slot", 0);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk3 = Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)
        val res3 = Fabric262To2612ApiPass(sdk3).apply(okDir)
        assertTrue(res3.refusals.isEmpty(), "${res3.refusals}")
        val out3 = okDir.resolve("src/main/java/com/synth/demo/MyCodecs.java").readText()
        assertTrue(out3.contains("Codec.optionalField(\"Slot\", ExtraCodecs.UNSIGNED_BYTE, false).xmap(opt1 -> opt1.orElse(0), Optional::of)"), out3)
        assertTrue(out3.contains("import com.mojang.serialization.Codec;"), out3)
        assertTrue(out3.contains("import java.util.Optional;"), out3)

        // Positive 4-arg
        val okDir4 = tempDir.resolve("codecs-ok4")
        writeProject(
            okDir4,
            mapOf(
                "com/synth/demo/MyCodecs4.java" to """
                    package com.synth.demo;
                    import net.minecraft.util.ExtraCodecs;
                    public class MyCodecs4 {
                        public Object build() {
                            return ExtraCodecs.optionalAlwaysPresentFieldOf(ExtraCodecs.UNSIGNED_BYTE, "count", 1, true);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val res4 = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = srcJar4, targetJarOverride = dstJar)
        ).apply(okDir4)
        assertTrue(res4.refusals.isEmpty(), "${res4.refusals}")
        val out4 = okDir4.resolve("src/main/java/com/synth/demo/MyCodecs4.java").readText()
        assertTrue(out4.contains("Codec.optionalField(\"count\", ExtraCodecs.UNSIGNED_BYTE, true).xmap(opt -> opt.orElse(1), Optional::of)"), out4)

        // Negative 1 (07-08): impure name + literal default -> [EVALUATION_ORDER_UNSAFE], unchanged source
        val badNameDir = tempDir.resolve("codecs-impure-name")
        val badNameSrc = """
            package com.synth.demo;
            import net.minecraft.util.ExtraCodecs;
            public class ImpureNameCodec {
                private String nextName() { return "a"; }
                public Object build() {
                    return ExtraCodecs.optionalAlwaysPresentFieldOf(ExtraCodecs.UNSIGNED_BYTE, nextName(), 0);
                }
            }
        """.trimIndent() + "\n"
        writeProject(badNameDir, mapOf("com/synth/demo/ImpureNameCodec.java" to badNameSrc))
        val badNameRes = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)
        ).apply(badNameDir)
        assertTrue(
            badNameRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT &&
                    it.reason.contains("[EVALUATION_ORDER_UNSAFE]")
            },
            "${badNameRes.refusals}",
        )
        assertEquals(badNameSrc, badNameDir.resolve("src/main/java/com/synth/demo/ImpureNameCodec.java").readText())

        // Negative 2 (07-08): literal name + impure default -> [EVALUATION_ORDER_UNSAFE], unchanged source
        val badDefDir = tempDir.resolve("codecs-impure-default")
        val badDefSrc = """
            package com.synth.demo;
            import net.minecraft.util.ExtraCodecs;
            public class ImpureDefaultCodec {
                public Object build(int x) {
                    return ExtraCodecs.optionalAlwaysPresentFieldOf(ExtraCodecs.UNSIGNED_BYTE, "Slot", x);
                }
            }
        """.trimIndent() + "\n"
        writeProject(badDefDir, mapOf("com/synth/demo/ImpureDefaultCodec.java" to badDefSrc))
        val badDefRes = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)
        ).apply(badDefDir)
        assertTrue(
            badDefRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT &&
                    it.reason.contains("[EVALUATION_ORDER_UNSAFE]")
            },
            "${badDefRes.refusals}",
        )
        assertEquals(badDefSrc, badDefDir.resolve("src/main/java/com/synth/demo/ImpureDefaultCodec.java").readText())

        // Negative 3 (07-08): literal name + literal default + impure leniency flag -> [EVALUATION_ORDER_UNSAFE], unchanged source
        val badLenDir = tempDir.resolve("codecs-impure-lenient")
        val badLenSrc = """
            package com.synth.demo;
            import net.minecraft.util.ExtraCodecs;
            public class ImpureLenientCodec {
                private boolean isLenient() { return true; }
                public Object build() {
                    return ExtraCodecs.optionalAlwaysPresentFieldOf(ExtraCodecs.UNSIGNED_BYTE, "Slot", 0, isLenient());
                }
            }
        """.trimIndent() + "\n"
        writeProject(badLenDir, mapOf("com/synth/demo/ImpureLenientCodec.java" to badLenSrc))
        val badLenRes = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = srcJar4, targetJarOverride = dstJar)
        ).apply(badLenDir)
        assertTrue(
            badLenRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT &&
                    it.reason.contains("[EVALUATION_ORDER_UNSAFE]")
            },
            "${badLenRes.refusals}",
        )
        assertEquals(badLenSrc, badLenDir.resolve("src/main/java/com/synth/demo/ImpureLenientCodec.java").readText())
    }

    @Test
    fun `backports MobEffect isInstantaneous, minecraft range lte 26_3, Font GlyphVisitor acceptRenderable, and refuses 26_2-only SDK overrides`() {
        // 1. MobEffect.isInstantaneous -> isInstantenous (both Holder<MobEffect>.value() and @Override subclass)
        val mobDir = tempDir.resolve("mobeffect-rename")
        writeProject(
            mobDir,
            mapOf(
                "com/synth/demo/EffectHelper.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.Holder;
                    import net.minecraft.world.effect.MobEffect;
                    public class EffectHelper extends MobEffect {
                        public boolean check(Holder<MobEffect> h) { return h.value().isInstantaneous(); }
                        @Override public boolean isInstantaneous() { return true; }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val mobRes = Fabric262To2612ApiPass(Fabric262To2612SdkContext()).apply(mobDir)
        assertTrue(mobRes.refusals.isEmpty(), "${mobRes.refusals}")
        val mobOut = mobDir.resolve("src/main/java/com/synth/demo/EffectHelper.java").readText()
        assertTrue(mobOut.contains("h.value().isInstantenous()"), mobOut)
        assertTrue(mobOut.contains("public boolean isInstantenous()"), mobOut)

        // 1b. BuiltInRegistries.MOB_EFFECT.stream().map(...::wrapAsHolder).filter(effect -> !effect.value().isInstantaneous())
        val regJar = writeJar(
            tempDir.resolve("mc-262-reg.jar"),
            mapOf(
                "net/minecraft/core/registries/BuiltInRegistries" to minimalClassBytesWithFieldSig(
                    "net/minecraft/core/registries/BuiltInRegistries",
                    "MOB_EFFECT",
                    "Lnet/minecraft/core/Registry;",
                    "Lnet/minecraft/core/Registry<Lnet/minecraft/world/effect/MobEffect;>;",
                ),
            ),
        )
        val streamMobDir = tempDir.resolve("mobeffect-stream-rename")
        writeProject(
            streamMobDir,
            mapOf(
                "com/synth/demo/StreamEffects.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    public class StreamEffects {
                        public void init() {
                            BuiltInRegistries.MOB_EFFECT.stream()
                                .map(BuiltInRegistries.MOB_EFFECT::wrapAsHolder)
                                .filter(effect -> !effect.value().isInstantaneous())
                                .forEach(e -> {});
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val streamMobRes = Fabric262To2612ApiPass(Fabric262To2612SdkContext(sourceJarOverride = regJar)).apply(streamMobDir)
        assertTrue(streamMobRes.refusals.isEmpty(), "${streamMobRes.refusals}")
        val streamOut = streamMobDir.resolve("src/main/java/com/synth/demo/StreamEffects.java").readText()
        assertTrue(streamOut.contains("effect.value().isInstantenous()"), streamOut)

        // 2. fabric.mod.json minecraft range ">=26.2 <=26.3" -> ">=26.1.2 <26.2"
        val rangeDir = tempDir.resolve("range-lte-263")
        writeProject(rangeDir, emptyMap())
        val fmj = rangeDir.resolve("src/main/resources/fabric.mod.json")
        fmj.parent.createDirectories()
        fmj.writeText("""{"schemaVersion":1,"id":"demo","version":"1.0","depends":{"minecraft":">=26.2 <=26.3"}}""")
        val rangeRes = Fabric262To2612GradleAndResourcePass(Fabric262To2612SdkContext()).apply(rangeDir)
        assertTrue(rangeRes.refusals.isEmpty(), "${rangeRes.refusals}")
        assertTrue(fmj.readText().contains("\">=26.1.2 <26.2\""), fmj.readText())

        // 3. Font.GlyphVisitor.acceptRenderable(TextRenderable) -> acceptGlyph + acceptEffect delegates (paired-SDK)
        val gvInternal = "net/minecraft/client/gui/Font\$GlyphVisitor"
        val arDesc = "(Lnet/minecraft/client/gui/font/TextRenderable;)V"
        val agDesc = "(Lnet/minecraft/client/gui/font/TextRenderable\$Styled;)V"
        val srcGvJar = writeJar(
            tempDir.resolve("mc-262-gv.jar"),
            mapOf(
                gvInternal to minimalClassBytesWithInvokes(
                    gvInternal,
                    methods = listOf("acceptRenderable", "acceptGlyph", "acceptEffect", "only262Hook"),
                    methodDescs = mapOf(
                        "acceptRenderable" to arDesc,
                        "acceptGlyph" to agDesc,
                        "acceptEffect" to arDesc,
                        "only262Hook" to "()V",
                    ),
                    methodInvokes = mapOf(
                        "acceptGlyph" to listOf(Triple(gvInternal, "acceptRenderable", arDesc)),
                        "acceptEffect" to listOf(Triple(gvInternal, "acceptRenderable", arDesc)),
                    ),
                ),
            ),
        )
        val dstGvJar = writeJar(
            tempDir.resolve("mc-2612-gv.jar"),
            mapOf(
                gvInternal to minimalClassBytes(
                    gvInternal,
                    methods = listOf("acceptGlyph", "acceptEffect"),
                    methodDescs = mapOf("acceptGlyph" to agDesc, "acceptEffect" to arDesc),
                    methodAccess = 0x0001,
                ),
            ),
        )
        val gvDir = tempDir.resolve("gv-ok")
        writeProject(
            gvDir,
            mapOf(
                "com/synth/demo/MyVisitor.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.Font;
                    import net.minecraft.client.gui.font.TextRenderable;
                    public class MyVisitor {
                        public Font.GlyphVisitor make() {
                            return new Font.GlyphVisitor() {
                                @Override
                                public void acceptRenderable(TextRenderable r) { r.hashCode(); }
                            };
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val gvSdk = Fabric262To2612SdkContext(sourceJarOverride = srcGvJar, targetJarOverride = dstGvJar)
        val gvRes = Fabric262To2612ApiPass(gvSdk).apply(gvDir)
        assertTrue(gvRes.refusals.isEmpty(), "${gvRes.refusals}")
        val gvOut = gvDir.resolve("src/main/java/com/synth/demo/MyVisitor.java").readText()
        assertTrue(gvOut.contains("acceptGlyph(TextRenderable.Styled glyph)"), gvOut)
        assertTrue(gvOut.contains("acceptEffect(TextRenderable effect)"), gvOut)
        assertTrue(gvOut.contains("this.acceptRenderable((TextRenderable) glyph)"), gvOut)
        assertTrue(gvOut.contains("this.acceptRenderable((TextRenderable) effect)"), gvOut)
        val gvVal = Fabric262To2612ValidationPass(gvSdk).apply(gvDir)
        assertTrue(gvVal.refusals.isEmpty(), "${gvVal.refusals}")

        // 4. Negative: generic 26.2-only @Override on SDK type fails closed in ValidationPass
        val badOverrideDir = tempDir.resolve("bad-override")
        writeProject(
            badOverrideDir,
            mapOf(
                "com/synth/demo/BadVisitor.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.Font;
                    public class BadVisitor {
                        public Font.GlyphVisitor make() {
                            return new Font.GlyphVisitor() {
                                @Override
                                public void only262Hook() {}
                            };
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val badVal = Fabric262To2612ValidationPass(gvSdk).apply(badOverrideDir)
        assertTrue(
            badVal.refusals.any {
                it.ruleId == Fabric262To2612ValidationPass.RULE_VALIDATE_NO_262_ONLY_APIS &&
                    it.reason.contains("[MISSING_TARGET_SDK]") &&
                    it.reason.contains("only262Hook")
            },
            "${badVal.refusals}",
        )
    }

    private fun minimalClassBytesWithFieldSig(
        internalName: String,
        fieldName: String,
        fieldDesc: String,
        fieldSig: String,
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        val cp = mutableListOf<Pair<Int, Any>>()
        val utf8 = linkedMapOf<String, Int>()
        fun addUtf8(s: String): Int = utf8.getOrPut(s) { cp.add(1 to s); cp.size }
        fun addClass(n: String): Int { val i = addUtf8(n); cp.add(7 to i); return cp.size }
        val thisIdx = addClass(internalName)
        val superIdx = addClass("java/lang/Object")
        val fnIdx = addUtf8(fieldName)
        val fdIdx = addUtf8(fieldDesc)
        val sigAttrIdx = addUtf8("Signature")
        val sigValIdx = addUtf8(fieldSig)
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
        dos.writeShort(0x0021); dos.writeShort(thisIdx); dos.writeShort(superIdx); dos.writeShort(0)
        dos.writeShort(1)
        dos.writeShort(0x0019); dos.writeShort(fnIdx); dos.writeShort(fdIdx)
        dos.writeShort(1); dos.writeShort(sigAttrIdx); dos.writeInt(2); dos.writeShort(sigValIdx)
        dos.writeShort(0)
        dos.writeShort(0)
        dos.flush()
        return baos.toByteArray()
    }

    private fun minimalClassBytesWithInvokes(
        internalName: String,
        methods: List<String>,
        methodDescs: Map<String, String>,
        methodInvokes: Map<String, List<Triple<String, String, String>>>,
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        val cp = mutableListOf<Pair<Int, Any>>()
        val utf8 = linkedMapOf<String, Int>()
        fun addUtf8(s: String): Int = utf8.getOrPut(s) { cp.add(1 to s); cp.size }
        fun addClass(n: String): Int { val i = addUtf8(n); cp.add(7 to i); return cp.size }
        fun addNat(n: String, d: String): Int { val ni = addUtf8(n); val di = addUtf8(d); cp.add(12 to (ni to di)); return cp.size }
        fun addIfaceRef(o: String, n: String, d: String): Int {
            val c = addClass(o); val nat = addNat(n, d); cp.add(11 to (c to nat)); return cp.size
        }

        val thisIdx = addClass(internalName)
        val superIdx = addClass("java/lang/Object")
        val codeIdx = addUtf8("Code")
        val mMeta = methods.map { m ->
            val mn = addUtf8(m)
            val md = addUtf8(methodDescs[m] ?: "()V")
            val invs = methodInvokes[m]?.map { (o, n, d) -> addIfaceRef(o, n, d) }
            Triple(mn, md, invs)
        }
        dos.writeInt(0xCAFEBABE.toInt())
        dos.writeShort(0); dos.writeShort(65)
        dos.writeShort(cp.size + 1)
        for ((tag, payload) in cp) {
            dos.writeByte(tag)
            when (tag) {
                1 -> dos.writeUTF(payload as String)
                7 -> dos.writeShort(payload as Int)
                11, 12 -> {
                    @Suppress("UNCHECKED_CAST")
                    val p = payload as Pair<Int, Int>
                    dos.writeShort(p.first); dos.writeShort(p.second)
                }
            }
        }
        dos.writeShort(0x0601); dos.writeShort(thisIdx); dos.writeShort(superIdx); dos.writeShort(0)
        dos.writeShort(0)
        dos.writeShort(mMeta.size)
        for ((mn, md, invs) in mMeta) {
            dos.writeShort(0x0001); dos.writeShort(mn); dos.writeShort(md)
            if (invs != null) {
                val cb = ByteArrayOutputStream()
                for (cpIdx in invs) {
                    cb.write(185) // invokeinterface
                    cb.write((cpIdx ushr 8) and 0xFF); cb.write(cpIdx and 0xFF)
                    cb.write(2); cb.write(0)
                }
                cb.write(177)
                val code = cb.toByteArray()
                dos.writeShort(1); dos.writeShort(codeIdx); dos.writeInt(12 + code.size)
                dos.writeShort(2); dos.writeShort(2); dos.writeInt(code.size); dos.write(code)
                dos.writeShort(0); dos.writeShort(0)
            } else {
                dos.writeShort(0)
            }
        }
        dos.writeShort(0)
        dos.flush()
        return baos.toByteArray()
    }
}
