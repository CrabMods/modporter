package com.modporter.rules.fabric262to2612

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Fabric262To2612WaveA6SoundnessTest {
    @TempDir lateinit var tempDir: Path

    private fun writeProject(
        dir: Path,
        javaFiles: Map<String, String> = emptyMap(),
        buildGradle: String = "plugins { id 'net.fabricmc.fabric-loom' version '1.20.2' }\n",
    ) {
        dir.createDirectories()
        dir.resolve("build.gradle").writeText(buildGradle)
        dir.resolve("gradle.properties").writeText("minecraft_version=26.2\n")
        for ((rel, content) in javaFiles) {
            val f = dir.resolve("src/main/java").resolve(rel)
            f.parent.createDirectories()
            f.writeText(content)
        }
    }

    private fun writeJar(jarPath: Path, entries: Map<String, ByteArray>): Path {
        jarPath.parent?.createDirectories()
        JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
            for ((name, bytes) in entries) {
                jos.putNextEntry(JarEntry(name))
                jos.write(bytes)
                jos.closeEntry()
            }
        }
        return jarPath
    }

    private fun writeClassJar(jarPath: Path, classes: Map<String, ByteArray>): Path =
        writeJar(jarPath, classes.mapKeys { "${it.key}.class" })

    private fun classBytes(
        internalName: String,
        superName: String = "java/lang/Object",
        classAccess: Int = 0x0021,
        fields: List<Triple<String, String, Int>> = emptyList(),
        methods: List<Triple<String, String, Int>> = emptyList(),
        methodInvokes: Map<String, List<Triple<String, String, String>>> = emptyMap(),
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
        val superIdx = addClass(superName)
        val codeIdx = if (methodInvokes.isNotEmpty()) addUtf8("Code") else -1
        val fMeta = fields.map { (n, d, acc) -> Triple(addUtf8(n), addUtf8(d), acc) }
        val mMeta = methods.map { (n, d, acc) ->
            val invs = methodInvokes[n + d]?.map { (o, mn, md) -> addIfaceRef(o, mn, md) }
            listOf(addUtf8(n), addUtf8(d), acc, invs ?: emptyList<Int>())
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
        dos.writeShort(classAccess); dos.writeShort(thisIdx); dos.writeShort(superIdx); dos.writeShort(0)
        dos.writeShort(fMeta.size)
        for ((fn, fd, acc) in fMeta) {
            dos.writeShort(acc); dos.writeShort(fn); dos.writeShort(fd); dos.writeShort(0)
        }
        dos.writeShort(mMeta.size)
        for (m in mMeta) {
            dos.writeShort(m[2] as Int); dos.writeShort(m[0] as Int); dos.writeShort(m[1] as Int)
            @Suppress("UNCHECKED_CAST")
            val invs = m[3] as List<Int>
            if (invs.isNotEmpty()) {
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
            codeBytes.write(19)
            codeBytes.write((strCpIdx ushr 8) and 0xFF); codeBytes.write(strCpIdx and 0xFF)
            codeBytes.write(184)
            codeBytes.write((createRef ushr 8) and 0xFF); codeBytes.write(createRef and 0xFF)
            codeBytes.write(179)
            codeBytes.write((fieldRefIdx ushr 8) and 0xFF); codeBytes.write(fieldRefIdx and 0xFF)
        }
        codeBytes.write(177)
        val code = codeBytes.toByteArray()

        dos.writeShort(1)
        dos.writeShort(0x0008); dos.writeShort(clinitNameIdx); dos.writeShort(voidDescIdx)
        dos.writeShort(1); dos.writeShort(codeNameIdx); dos.writeInt(12 + code.size)
        dos.writeShort(2); dos.writeShort(0); dos.writeInt(code.size); dos.write(code)
        dos.writeShort(0); dos.writeShort(0)
        dos.writeShort(0)
        dos.flush()
        return baos.toByteArray()
    }

    private fun codecSdkJars(): Pair<Path, Path> {
        val desc3 = "(Lcom/mojang/serialization/Codec;Ljava/lang/String;Ljava/lang/Object;)Lcom/mojang/serialization/MapCodec;"
        val optDesc = "(Ljava/lang/String;Lcom/mojang/serialization/Codec;Z)Lcom/mojang/serialization/MapCodec;"
        val srcJar = writeClassJar(
            tempDir.resolve("a6-codec-src.jar"),
            mapOf(
                "net/minecraft/util/ExtraCodecs" to classBytes(
                    "net/minecraft/util/ExtraCodecs",
                    methods = listOf(Triple("optionalAlwaysPresentFieldOf", desc3, 0x0009)),
                ),
            ),
        )
        val dstJar = writeClassJar(
            tempDir.resolve("a6-codec-dst.jar"),
            mapOf(
                "net/minecraft/util/ExtraCodecs" to classBytes("net/minecraft/util/ExtraCodecs"),
                "com/mojang/serialization/Codec" to classBytes(
                    "com/mojang/serialization/Codec",
                    methods = listOf(Triple("optionalField", optDesc, 0x0009)),
                ),
            ),
        )
        return srcJar to dstJar
    }

    @Test
    fun `07-01 refuses mutable field default and codec factory mutating field name while allowing static final constants`() {
        val (srcJar, dstJar) = codecSdkJars()

        // 1. Mutable instance field default (config.defaultSlot mutated between construction & decode) -> REFUSED
        val mutDefDir = tempDir.resolve("a6-0701-mut-default")
        val mutDefSrc = """
            package com.synth.demo;
            import net.minecraft.util.ExtraCodecs;
            public class MutableDefaultCodec {
                static class Config { int defaultSlot = 1; }
                public Object build(Config config) {
                    return ExtraCodecs.optionalAlwaysPresentFieldOf(ExtraCodecs.UNSIGNED_BYTE, "Slot", config.defaultSlot);
                }
            }
        """.trimIndent() + "\n"
        writeProject(mutDefDir, mapOf("com/synth/demo/MutableDefaultCodec.java" to mutDefSrc))
        val mutDefRes = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)
        ).apply(mutDefDir)
        assertTrue(
            mutDefRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT &&
                    it.reason.contains("[EVALUATION_ORDER_UNSAFE]")
            },
            "${mutDefRes.refusals}",
        )
        assertEquals(mutDefSrc, mutDefDir.resolve("src/main/java/com/synth/demo/MutableDefaultCodec.java").readText())

        // 2. Codec factory mutating field name (this.fieldName) -> REFUSED
        val mutNameDir = tempDir.resolve("a6-0701-mut-name")
        val mutNameSrc = """
            package com.synth.demo;
            import net.minecraft.util.ExtraCodecs;
            public class FactoryMutatingNameCodec {
                private String fieldName = "old";
                private Object makeCodecAndMutate() { this.fieldName = "new"; return ExtraCodecs.UNSIGNED_BYTE; }
                public Object build() {
                    return ExtraCodecs.optionalAlwaysPresentFieldOf(makeCodecAndMutate(), this.fieldName, 0);
                }
            }
        """.trimIndent() + "\n"
        writeProject(mutNameDir, mapOf("com/synth/demo/FactoryMutatingNameCodec.java" to mutNameSrc))
        val mutNameRes = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)
        ).apply(mutNameDir)
        assertTrue(
            mutNameRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT &&
                    it.reason.contains("[EVALUATION_ORDER_UNSAFE]")
            },
            "${mutNameRes.refusals}",
        )
        assertEquals(mutNameSrc, mutNameDir.resolve("src/main/java/com/synth/demo/FactoryMutatingNameCodec.java").readText())

        // 3. Positive: same-CU static final immutable constants are proven safe
        val constDir = tempDir.resolve("a6-0701-static-final")
        writeProject(
            constDir,
            mapOf(
                "com/synth/demo/ConstCodec.java" to """
                    package com.synth.demo;
                    import net.minecraft.util.ExtraCodecs;
                    public class ConstCodec {
                        private static final String SLOT_KEY = "Slot";
                        private static final int DEFAULT_SLOT = 7;
                        public Object build() {
                            return ExtraCodecs.optionalAlwaysPresentFieldOf(ExtraCodecs.UNSIGNED_BYTE, SLOT_KEY, DEFAULT_SLOT);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val constRes = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)
        ).apply(constDir)
        assertTrue(constRes.refusals.isEmpty(), "${constRes.refusals}")
        val constOut = constDir.resolve("src/main/java/com/synth/demo/ConstCodec.java").readText()
        assertTrue(constOut.contains("Codec.optionalField(SLOT_KEY, ExtraCodecs.UNSIGNED_BYTE, false).xmap(opt -> opt.orElse(DEFAULT_SLOT), Optional::of)"), constOut)
    }

    @Test
    fun `07-02 binds glyph bridge with explicit TextRenderable cast and matches existing acceptGlyph overrides by descriptor`() {
        val gvInternal = "net/minecraft/client/gui/Font\$GlyphVisitor"
        val arDesc = "(Lnet/minecraft/client/gui/font/TextRenderable;)V"
        val agDesc = "(Lnet/minecraft/client/gui/font/TextRenderable\$Styled;)V"
        val srcGvJar = writeClassJar(
            tempDir.resolve("a6-0702-src.jar"),
            mapOf(
                gvInternal to classBytes(
                    gvInternal,
                    classAccess = 0x0601,
                    methods = listOf(
                        Triple("acceptRenderable", arDesc, 0x0001),
                        Triple("acceptGlyph", agDesc, 0x0001),
                        Triple("acceptEffect", arDesc, 0x0001),
                    ),
                    methodInvokes = mapOf(
                        "acceptGlyph$agDesc" to listOf(Triple(gvInternal, "acceptRenderable", arDesc)),
                        "acceptEffect$arDesc" to listOf(Triple(gvInternal, "acceptRenderable", arDesc)),
                    ),
                ),
            ),
        )
        val dstGvJar = writeClassJar(
            tempDir.resolve("a6-0702-dst.jar"),
            mapOf(
                gvInternal to classBytes(
                    gvInternal,
                    classAccess = 0x0601,
                    methods = listOf(
                        Triple("acceptGlyph", agDesc, 0x0001),
                        Triple("acceptEffect", arDesc, 0x0001),
                    ),
                ),
            ),
        )

        val dir = tempDir.resolve("a6-0702-overloads")
        writeProject(
            dir,
            mapOf(
                "com/synth/demo/OverloadedVisitor.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.Font;
                    import net.minecraft.client.gui.font.TextRenderable;
                    public class OverloadedVisitor implements Font.GlyphVisitor {
                        public int baseCount = 0;
                        public int styledOverloadCount = 0;
                        public int intGlyphCount = 0;
                        public int strEffectCount = 0;
                        @Override
                        public void acceptRenderable(TextRenderable r) { baseCount++; }
                        public void acceptRenderable(TextRenderable.Styled s) { styledOverloadCount++; }
                        public void acceptGlyph(int x) { intGlyphCount += x; }
                        public void acceptEffect(String s) { strEffectCount += s.length(); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric262To2612SdkContext(sourceJarOverride = srcGvJar, targetJarOverride = dstGvJar)
        val res = Fabric262To2612ApiPass(sdk).apply(dir)
        assertTrue(res.refusals.isEmpty(), "${res.refusals}")
        val migrated = dir.resolve("src/main/java/com/synth/demo/OverloadedVisitor.java").readText()
        assertTrue(migrated.contains("public void acceptGlyph(TextRenderable.Styled glyph)"), migrated)
        assertTrue(migrated.contains("public void acceptEffect(TextRenderable effect)"), migrated)
        assertTrue(migrated.contains("this.acceptRenderable((TextRenderable) glyph);"), migrated)
        assertTrue(migrated.contains("this.acceptRenderable((TextRenderable) effect);"), migrated)

        // Compile and run against 26.1.2-shaped stubs to prove acceptGlyph(Styled) dispatches to base acceptRenderable(TextRenderable), NOT acceptRenderable(Styled)
        val javac = ToolProvider.getSystemJavaCompiler()
        assertNotNull(javac, "System Java compiler must be available on JDK test runtime")
        val stubRoot = tempDir.resolve("a6-0702-compile")
        val trFile = stubRoot.resolve("net/minecraft/client/gui/font/TextRenderable.java")
        trFile.parent.createDirectories()
        trFile.writeText(
            """
            package net.minecraft.client.gui.font;
            public interface TextRenderable {
                interface Styled extends TextRenderable {}
            }
            """.trimIndent() + "\n"
        )
        val fontFile = stubRoot.resolve("net/minecraft/client/gui/Font.java")
        fontFile.parent.createDirectories()
        fontFile.writeText(
            """
            package net.minecraft.client.gui;
            import net.minecraft.client.gui.font.TextRenderable;
            public class Font {
                public interface GlyphVisitor {
                    void acceptGlyph(TextRenderable.Styled glyph);
                    void acceptEffect(TextRenderable effect);
                }
            }
            """.trimIndent() + "\n"
        )
        val visFile = stubRoot.resolve("com/synth/demo/OverloadedVisitor.java")
        visFile.parent.createDirectories()
        visFile.writeText(migrated)

        val outClasses = tempDir.resolve("a6-0702-classes").createDirectories()
        val rc = javac.run(null, null, null, "-d", outClasses.toString(), trFile.toString(), fontFile.toString(), visFile.toString())
        assertEquals(0, rc, "Migrated OverloadedVisitor must compile cleanly against 26.1.2 stubs")

        URLClassLoader(arrayOf(outClasses.toUri().toURL())).use { cl ->
            val styledIface = cl.loadClass("net.minecraft.client.gui.font.TextRenderable\$Styled")
            val trIface = cl.loadClass("net.minecraft.client.gui.font.TextRenderable")
            val proxy = java.lang.reflect.Proxy.newProxyInstance(cl, arrayOf(styledIface)) { _, _, _ -> null }
            val visCls = cl.loadClass("com.synth.demo.OverloadedVisitor")
            val inst = visCls.getDeclaredConstructor().newInstance()
            visCls.getMethod("acceptGlyph", styledIface).invoke(inst, proxy)
            visCls.getMethod("acceptEffect", trIface).invoke(inst, proxy)
            assertEquals(2, visCls.getField("baseCount").getInt(inst))
            assertEquals(0, visCls.getField("styledOverloadCount").getInt(inst))
        }
    }

    @Test
    fun `07-03 refuses non-static or wrong-descriptor ResourceKey helper methods and registry fields`() {
        val srcJar = writeClassJar(
            tempDir.resolve("a6-0703-src.jar"),
            mapOf("net/minecraft/world/entity/EntityTypeIds" to idsClassBytes("net/minecraft/world/entity/EntityTypeIds", listOf("PIG" to "pig"))),
        )
        val rkDesc = "Lnet/minecraft/resources/ResourceKey;"
        val etDesc = "Lnet/minecraft/world/entity/EntityType;"
        val rkCreateDesc = "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/resources/ResourceKey;"
        val idWithDefaultDesc = "(Ljava/lang/String;)Lnet/minecraft/resources/Identifier;"

        // Non-static ResourceKey.create (ACC_PUBLIC=0x0001, missing ACC_STATIC=0x0008)
        val nonStaticDst = writeClassJar(
            tempDir.resolve("a6-0703-nonstatic-dst.jar"),
            mapOf(
                "net/minecraft/world/entity/EntityType" to classBytes("net/minecraft/world/entity/EntityType", fields = listOf(Triple("PIG", etDesc, 0x0019))),
                "net/minecraft/core/registries/Registries" to classBytes("net/minecraft/core/registries/Registries", fields = listOf(Triple("ENTITY_TYPE", rkDesc, 0x0019))),
                "net/minecraft/resources/ResourceKey" to classBytes("net/minecraft/resources/ResourceKey", methods = listOf(Triple("create", rkCreateDesc, 0x0001))),
                "net/minecraft/resources/Identifier" to classBytes("net/minecraft/resources/Identifier", methods = listOf(Triple("withDefaultNamespace", idWithDefaultDesc, 0x0009))),
            ),
        )
        val dir = tempDir.resolve("a6-0703-case")
        val src = """
            package com.synth.demo;
            import net.minecraft.world.entity.EntityTypeIds;
            public class PigKey { Object k() { return EntityTypeIds.PIG; } }
        """.trimIndent() + "\n"
        writeProject(dir, mapOf("com/synth/demo/PigKey.java" to src))
        val res = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = nonStaticDst)
        ).apply(dir)
        assertTrue(
            res.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_RESOURCE_KEY_IDS_TO_CREATE &&
                    it.reason.contains("[MISSING_TARGET_SDK]")
            },
            "${res.refusals}",
        )
        assertEquals(src, dir.resolve("src/main/java/com/synth/demo/PigKey.java").readText())
    }

    @Test
    fun `07-04 fails loudly on malformed JSON, corrupt archives, unsupported minecraft ranges, and unreadable nested JARs`() {
        fun testDepCacheCase(name: String, populateCache: (Path) -> Unit, expectPass: Boolean) {
            val cache = tempDir.resolve("a6-0704-cache-$name").createDirectories()
            val modDir = cache.resolve("caches/modules-2/files-2.1/com.example/dep/$name/hash1").createDirectories()
            populateCache(modDir)
            val proj = tempDir.resolve("a6-0704-proj-$name")
            writeProject(
                proj,
                buildGradle = """
                    plugins { id 'net.fabricmc.fabric-loom' version '1.20.2' }
                    dependencies { modImplementation 'com.example:dep:$name' }
                """.trimIndent() + "\n",
            )
            val sdk = Fabric262To2612SdkContext(gradleCacheRootOverride = cache)
            val res = Fabric262To2612GradleAndResourcePass(sdk).apply(proj)
            if (expectPass) {
                assertTrue(res.refusals.isEmpty(), "$name expected pass, got ${res.refusals}")
            } else {
                assertTrue(
                    res.refusals.any { it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_TRANSITIVE_262_DEPENDENCY },
                    "$name expected refusal, got ${res.refusals}",
                )
            }
        }

        // 1. Unsupported predicate array ["26.2", "bad-range"] -> MUST NOT treat unknown as compatible!
        testDepCacheCase("bad-range", { dir ->
            writeJar(
                dir.resolve("dep-bad-range.jar"),
                mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"dep","version":"1.0","depends":{"minecraft":["26.2","bad-range"]}}""".toByteArray()),
            )
        }, expectPass = false)

        // 2. Malformed fabric.mod.json -> MUST fail loudly
        testDepCacheCase("malformed-fmj", { dir ->
            writeJar(dir.resolve("dep-malformed.jar"), mapOf("fabric.mod.json" to "{not valid json".toByteArray()))
        }, expectPass = false)

        // 3. Corrupt outer JAR bytes -> MUST fail loudly
        testDepCacheCase("corrupt-jar", { dir ->
            dir.resolve("dep-corrupt.jar").writeBytes("definitely-not-a-zip".toByteArray())
        }, expectPass = false)

        // 4. Corrupt nested META-INF/jars/*.jar -> MUST fail loudly
        testDepCacheCase("corrupt-jij", { dir ->
            writeJar(
                dir.resolve("dep-corrupt-jij.jar"),
                mapOf(
                    "fabric.mod.json" to """{"schemaVersion":1,"id":"dep","version":"1.0","depends":{"minecraft":">=26.1.2"}}""".toByteArray(),
                    "META-INF/jars/broken-nested.jar" to "corrupt-nested-bytes".toByteArray(),
                ),
            )
        }, expectPass = false)

        // 5. Malformed Gradle .module JSON -> MUST fail loudly
        testDepCacheCase("malformed-module", { dir ->
            dir.resolve("dep-malformed.module").writeText("{broken-json")
        }, expectPass = false)

        // 6. Clean compatible dependency (>=26.1.2) -> PASSES
        testDepCacheCase("clean-compat", { dir ->
            writeJar(
                dir.resolve("dep-clean.jar"),
                mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"dep","version":"1.0","depends":{"minecraft":">=26.1.2"}}""".toByteArray()),
            )
        }, expectPass = true)
    }

    @Test
    fun `07-05 validates override descriptor and accessibility across supertypes even with unrelated non-SDK marker interface`() {
        val baseInternal = "net/minecraft/world/level/block/SdkBase"
        val srcJar = writeClassJar(
            tempDir.resolve("a6-0705-src.jar"),
            mapOf(
                baseInternal to classBytes(
                    baseInternal,
                    methods = listOf(
                        Triple("hook", "(I)V", 0x0001),
                        Triple("only262", "()V", 0x0001),
                        Triple("becameFinal", "()V", 0x0001),
                    ),
                ),
            ),
        )
        val dstJar = writeClassJar(
            tempDir.resolve("a6-0705-dst.jar"),
            mapOf(
                baseInternal to classBytes(
                    baseInternal,
                    methods = listOf(
                        Triple("hook", "(Ljava/lang/String;)V", 0x0001),
                        Triple("becameFinal", "()V", 0x0011), // public final
                    ),
                ),
            ),
        )
        val sdk = Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = dstJar)

        // 1. Descriptor mismatch hook(int) -> hook(String) MUST fail closed
        val descDir = tempDir.resolve("a6-0705-desc")
        writeProject(
            descDir,
            mapOf(
                "com/synth/demo/DescChild.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.level.block.SdkBase;
                    public class DescChild extends SdkBase {
                        @Override
                        public void hook(int x) {}
                    }
                """.trimIndent() + "\n",
            ),
        )
        val descRes = Fabric262To2612ValidationPass(sdk).apply(descDir)
        assertTrue(
            descRes.refusals.any {
                it.ruleId == Fabric262To2612ValidationPass.RULE_VALIDATE_NO_262_ONLY_APIS &&
                    it.reason.contains("hook(int)")
            },
            "${descRes.refusals}",
        )

        // 2. Unrelated non-SDK marker interface MUST NOT bypass SDK @Override verification
        val markerDir = tempDir.resolve("a6-0705-marker")
        writeProject(
            markerDir,
            mapOf(
                "com/synth/demo/LocalMarker.java" to "package com.synth.demo;\npublic interface LocalMarker {}\n",
                "com/synth/demo/MarkerChild.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.level.block.SdkBase;
                    public class MarkerChild extends SdkBase implements LocalMarker {
                        @Override
                        public void only262() {}
                    }
                """.trimIndent() + "\n",
            ),
        )
        val markerRes = Fabric262To2612ValidationPass(sdk).apply(markerDir)
        assertTrue(
            markerRes.refusals.any {
                it.ruleId == Fabric262To2612ValidationPass.RULE_VALIDATE_NO_262_ONLY_APIS &&
                    it.reason.contains("only262()")
            },
            "${markerRes.refusals}",
        )

        // 3. Target method became final -> non-overridable -> MUST fail closed
        val finalDir = tempDir.resolve("a6-0705-final")
        writeProject(
            finalDir,
            mapOf(
                "com/synth/demo/FinalChild.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.level.block.SdkBase;
                    public class FinalChild extends SdkBase {
                        @Override
                        public void becameFinal() {}
                    }
                """.trimIndent() + "\n",
            ),
        )
        val finalRes = Fabric262To2612ValidationPass(sdk).apply(finalDir)
        assertTrue(
            finalRes.refusals.any {
                it.ruleId == Fabric262To2612ValidationPass.RULE_VALIDATE_NO_262_ONLY_APIS &&
                    it.reason.contains("becameFinal()")
            },
            "${finalRes.refusals}",
        )

        // 4. Positive: local interface actually declares only262() -> override is valid
        val okIfaceDir = tempDir.resolve("a6-0705-local-provider")
        writeProject(
            okIfaceDir,
            mapOf(
                "com/synth/demo/LocalProvider.java" to "package com.synth.demo;\npublic interface LocalProvider { void only262(); }\n",
                "com/synth/demo/ValidChild.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.level.block.SdkBase;
                    public class ValidChild extends SdkBase implements LocalProvider {
                        @Override
                        public void only262() {}
                    }
                """.trimIndent() + "\n",
            ),
        )
        val okRes = Fabric262To2612ValidationPass(sdk).apply(okIfaceDir)
        assertTrue(okRes.refusals.isEmpty(), "${okRes.refusals}")
    }

    @Test
    fun `07-07 refuses empty target SDK index, missing Codec class, and non-static Codec optionalField separately`() {
        val (srcJar, _) = codecSdkJars()
        val optDesc = "(Ljava/lang/String;Lcom/mojang/serialization/Codec;Z)Lcom/mojang/serialization/MapCodec;"
        val srcCode = """
            package com.synth.demo;
            import net.minecraft.util.ExtraCodecs;
            public class CodecTargetProof {
                public Object build() {
                    return ExtraCodecs.optionalAlwaysPresentFieldOf(ExtraCodecs.UNSIGNED_BYTE, "Slot", 0);
                }
            }
        """.trimIndent() + "\n"

        // 1. Empty target SDK index -> MUST refuse [MISSING_TARGET_SDK] (no empty-index bypass!)
        val emptyIdxDir = tempDir.resolve("a6-0707-empty-target")
        writeProject(emptyIdxDir, mapOf("com/synth/demo/CodecTargetProof.java" to srcCode))
        val emptyIdxRes = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = null)
        ).apply(emptyIdxDir)
        assertTrue(
            emptyIdxRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT &&
                    it.reason.contains("[MISSING_TARGET_SDK]")
            },
            "${emptyIdxRes.refusals}",
        )
        assertEquals(srcCode, emptyIdxDir.resolve("src/main/java/com/synth/demo/CodecTargetProof.java").readText())

        // 2. Non-empty target SDK index missing com.mojang.serialization.Codec -> MUST refuse [MISSING_TARGET_SDK] (no targetCodec != null bypass!)
        val noCodecJar = writeClassJar(
            tempDir.resolve("a6-0707-no-codec.jar"),
            mapOf("net/minecraft/util/ExtraCodecs" to classBytes("net/minecraft/util/ExtraCodecs")),
        )
        val noCodecDir = tempDir.resolve("a6-0707-missing-codec")
        writeProject(noCodecDir, mapOf("com/synth/demo/CodecTargetProof.java" to srcCode))
        val noCodecRes = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = noCodecJar)
        ).apply(noCodecDir)
        assertTrue(
            noCodecRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT &&
                    it.reason.contains("[MISSING_TARGET_SDK]")
            },
            "${noCodecRes.refusals}",
        )
        assertEquals(srcCode, noCodecDir.resolve("src/main/java/com/synth/demo/CodecTargetProof.java").readText())

        // 3. Target Codec exists with matching descriptor but non-static optionalField -> MUST refuse [MISSING_TARGET_SDK]
        val nonStaticCodecJar = writeClassJar(
            tempDir.resolve("a6-0707-nonstatic-codec.jar"),
            mapOf(
                "net/minecraft/util/ExtraCodecs" to classBytes("net/minecraft/util/ExtraCodecs"),
                "com/mojang/serialization/Codec" to classBytes(
                    "com/mojang/serialization/Codec",
                    methods = listOf(Triple("optionalField", optDesc, 0x0001)), // missing ACC_STATIC
                ),
            ),
        )
        val nonStaticDir = tempDir.resolve("a6-0707-nonstatic")
        writeProject(nonStaticDir, mapOf("com/synth/demo/CodecTargetProof.java" to srcCode))
        val nonStaticRes = Fabric262To2612ApiPass(
            Fabric262To2612SdkContext(sourceJarOverride = srcJar, targetJarOverride = nonStaticCodecJar)
        ).apply(nonStaticDir)
        assertTrue(
            nonStaticRes.refusals.any {
                it.ruleId == Fabric262To2612ApiPass.RULE_EXTRA_CODECS_OPTIONAL_ALWAYS_PRESENT &&
                    it.reason.contains("[MISSING_TARGET_SDK]")
            },
            "${nonStaticRes.refusals}",
        )
        assertEquals(srcCode, nonStaticDir.resolve("src/main/java/com/synth/demo/CodecTargetProof.java").readText())
    }
}
