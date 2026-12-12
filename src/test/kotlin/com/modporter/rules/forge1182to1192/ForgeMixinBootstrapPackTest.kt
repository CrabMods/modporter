package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.PassResult
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ForgeMixinBootstrapPackTest {
    @TempDir lateinit var area: Path
    private val root get() = area.toRealPath().resolve("fixture")
    private val input get() = root.resolve("src/main/resources")
    private val metadata get() = input.resolve("pack.mcmeta")
    private val owner = "test/bridge/Inspect"
    private val config = "mixins.bridge.json"
    private val refmap = "mixins.bridge.refmap.json"
    private val method = "value()I"
    private val target = "Lnet/minecraft/world/TestBlock;"
    private val formats = ForgePackSurfaceReview.Formats(8, 9, 9, 10)
    private val original = """
        {
          "pack": {
            "_comment": "Keep 8, not 10",
            "description": "Test bridge 雪",
            "pack_format": 8
          }
        }
    """.trimIndent().replace("\n", "\r\n")

    private fun write(name: String, text: String) {
        val path = root.resolve(name)
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
    }

    private fun fixture() {
        write("build.gradle", """
            plugins { id 'java' }
            sourceSets.main.resources { srcDir 'src/generated/resources' }
            mixin {
                add sourceSets.main, '$refmap'
                config '$config'
            }
        """.trimIndent())
        write("src/main/resources/pack.mcmeta", original)
        write("src/main/resources/META-INF/mods.toml", """
            modLoader="javafml"
            loaderVersion="[40,)"
            license="MIT"
            [[mods]]
            modId="bridge"
            version="1"
        """.trimIndent())
        write("src/main/java/$owner.java", "package test.bridge; class Inspect {}")
        write("src/main/resources/$config", """
            {"required":true,"minVersion":"0.8","package":"test.bridge","refmap":"$refmap",
             "compatibilityLevel":"JAVA_17","mixins":[],"client":["Inspect"],"injectors":{"defaultRequire":1}}
        """.trimIndent())
    }

    private fun sha(file: Path) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))

    // Annotation-only fixture, never used on a class path or represented as an author binary.
    private fun bytecode(internal: String, annotationTarget: String, selector: String): ByteArray {
        val w = ClassWriter(0)
        w.visit(Opcodes.V17, Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, internal, null, "java/lang/Object", null)
        val mixin = w.visitAnnotation("Lorg/spongepowered/asm/mixin/Mixin;", false)
        mixin.visitArray("value").apply { visit(null, Type.getType(annotationTarget)); visitEnd() }
        mixin.visitEnd()
        val method = w.visitMethod(Opcodes.ACC_ABSTRACT or Opcodes.ACC_PUBLIC, "test", "()V", null, null)
        method.visitAnnotation("Lorg/spongepowered/asm/mixin/injection/Inject;", true).apply {
            visitArray("method").apply { visit(null, selector); visitEnd() }
            visitEnd()
        }
        method.visitEnd()
        w.visitEnd()
        return w.toByteArray()
    }

    private fun evidence(
        manifest: String = "MixinConfigs: $config",
        classId: String = owner,
        classTarget: String = target,
        selector: String = method,
        dataKey: String = "searge",
        includeMap: Boolean = true,
        stageMap: Boolean = false,
        extra: String? = null,
        append: String = "",
        annotatedClass: ByteArray? = null
    ): String {
        fun archive(name: String, release: Boolean): Path {
            val file = area.toRealPath().resolve(name)
            ZipOutputStream(Files.newOutputStream(file)).use { out ->
                fun entry(path: String, bytes: ByteArray) {
                    out.putNextEntry(ZipEntry(path))
                    out.write(bytes)
                    out.closeEntry()
                }
                val record = if (release) "\r\n$manifest" else ""
                entry("META-INF/MANIFEST.MF", "Manifest-Version: 1.0$record\r\n\r\n".toByteArray())
                for (p in listOf(config, "pack.mcmeta", "META-INF/mods.toml")) {
                    val data = Files.readAllBytes(input.resolve(p))
                    entry(p, if (release && p == config) data + append.toByteArray() else data)
                }
                if (release) entry("$owner.class", annotatedClass ?: bytecode(classId, classTarget, selector))
                if (if (release) includeMap else stageMap) {
                    val table = """{"$owner":{"$method":"${target}m_98765_()I"}}"""
                    entry(refmap, """{"mappings":$table,"data":{"$dataKey":$table}}""".toByteArray())
                }
                if (extra != null && release) entry(extra, byteArrayOf(1))
            }
            return file
        }
        val published = archive("release.jar", true)
        val staged = archive("pristine.jar", false)
        return listOf(sha(published), published, sha(staged), staged, sha(root.resolve("build.gradle")), "-")
            .joinToString("\t")
    }

    private fun rejected(pin: String = evidence(), expected: String = "forge-mixin-bootstrap-typed-pack") {
        val before = Files.readString(metadata)
        val pass = ForgeGeneratedBlockPack(pin, formats, true)
        for (result in listOf(pass.preflight.apply(root), pass.analyze(root), pass.apply(root))) {
            assertTrue(result.changes.isEmpty())
            assertTrue(result.acceptedMatches.isEmpty())
            assertEquals(expected, result.refusals.single().ruleId)
        }
        assertEquals(before, Files.readString(metadata))
    }

    @Test fun splitLastFieldAndPreserveExistingRecord() {
        fixture()
        val pass = ForgeGeneratedBlockPack(evidence(), formats, true)
        assertTrue(pass.preflight.apply(root).refusals.isEmpty())
        val preview = pass.analyze(root)
        assertEquals(1, preview.changeCount)
        assertEquals(original, Files.readString(metadata))
        assertEquals(preview, pass.apply(root))
        val after = original.replace("\"pack_format\": 8",
            "\"pack_format\": 9,\r\n    \"forge:resource_pack_format\": 9,\r\n    \"forge:data_pack_format\": 10")
        assertEquals(after, Files.readString(metadata))
        val next = pass.apply(root)
        assertTrue(next.refusals.isEmpty() && next.changes.isEmpty())
    }

    @Test fun previousSkipStopsPublication() {
        fixture()
        val pass = ForgeGeneratedBlockPack(evidence(), formats, true)
        val prior = PassResult("other", emptyList(), skipped = listOf("unsupported shape"))
        assertTrue(pass.apply(root, listOf(prior)).changes.isEmpty())
        assertEquals(original, Files.readString(metadata))
    }

    @Test fun defaultCannotBecomeABootstrap() {
        fixture()
        assertFalse(ForgeGeneratedBlockPack(evidence(), formats).apply(root).refusals.isEmpty())
        assertEquals(original, Files.readString(metadata))
    }

    @Test fun packageOriginAndGeneratedMapAreNotInterchangeable() {
        fixture()
        rejected(evidence(classId = "outer/Other"))
        rejected(evidence(classTarget = "Lnet/minecraft/world/Another;"))
        rejected(evidence(selector = "test()I"))
        rejected(evidence(includeMap = false))
        rejected(evidence(stageMap = true))
        rejected(evidence(dataKey = "intermediary"))
        rejected(evidence(manifest = "MixinConfigs: mixins.other.json"))
        rejected(evidence(manifest = "MixinConfigs: $config\r\nMixinConfigs: $config"))
        rejected(evidence(append = " "))
        rejected(evidence(extra = "different.json"))
        rejected(evidence(extra = "PACK.mcmeta"))
        rejected(evidence(extra = "data/bridge/example.json"))
    }

    @Test fun noExtraProjectPayload() {
        fixture()
        write("src/main/resources/assets/bridge/model.json", "{}")
        rejected()
    }

    @Test fun noGeneratedOwner() {
        fixture()
        write("src/generated/resources/pack.mcmeta", original)
        rejected()
    }

    @Test fun noOptionalOrExternalPlugin() {
        fixture()
        val p = input.resolve(config)
        Files.writeString(p, Files.readString(p).replace("true", "false"))
        rejected()
        Files.writeString(p, Files.readString(p).replace("\"required\":false", "\"plugin\":\"X\",\"required\":true"))
        rejected()
    }

    @Test fun noChangeToPackScopeOrDuplicateKey() {
        fixture()
        for (field in listOf("\"forge:data_pack_format\": 9", "\"pack_format\": 8", "\"other\": 8")) {
            Files.writeString(metadata, original.replace("\"pack_format\": 8", "$field, \"pack_format\": 8"))
            rejected()
        }
        Files.writeString(metadata, original.replace("\"pack_format\": 8", "\"pack_format\": 3"))
        rejected()
    }

    @Test fun changingBuildOrPayloadInvalidatesPlan() {
        fixture()
        val pin = evidence()
        val snapshot = GeneratedPackArtifacts.review(root, pin, true)
        Files.writeString(input.resolve(config), "{}")
        assertThrows(IllegalArgumentException::class.java) {
            GeneratedPackArtifacts.publish(root, pin, snapshot, true)
        }
        assertEquals(original, Files.readString(metadata))
    }

    @Test fun transformationsNeedSeparateEvidence() {
        fixture()
        val build = root.resolve("build.gradle")
        Files.writeString(build, Files.readString(build) + "\nprocessResources { expand 'other' }\n")
        rejected()
    }

    private val injectorSource = """
        package test.bridge;
        import net.minecraft.world.TestBlock;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.injection.Inject;
        import org.spongepowered.asm.mixin.injection.At;
        import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

        @Mixin(TestBlock.class)
        public class Inspect {
            @Inject(method = "value()I", at = @At("RETURN"), cancellable = true)
            private void adjust(CallbackInfoReturnable<Integer> result) {
                result.setReturnValue(3);
            }
        }
    """.trimIndent()

    // Linkage fixture only. This is never launched or treated as proof that a processor ran.
    private fun annotated(
        callback: String = "adjust", at: String = "RETURN", box: String = "Integer", alias: Boolean = false
    ): ByteArray {
        val w = ClassWriter(0)
        w.visit(Opcodes.V17, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, owner, null, "java/lang/Object", null)
        val mixin = "org/spongepowered/asm/mixin"
        w.visitAnnotation("L$mixin/Mixin;", false).apply {
            visitArray("value").apply { visit(null, Type.getType(target)); visitEnd() }
            visitEnd()
        }
        val argument = "L$mixin/injection/callback/CallbackInfoReturnable"
        val signature = "($argument<Ljava/lang/$box;>;)V"
        val m = w.visitMethod(Opcodes.ACC_PRIVATE, callback, "($argument;)V", signature, null)
        m.visitAnnotation("L$mixin/injection/Inject;", true).apply {
            visitArray("method").apply {
                visit(null, method)
                if (alias) visit(null, "other()I")
                visitEnd()
            }
            visitArray("at").apply {
                visitAnnotation(null, "L$mixin/injection/At;").apply { visit("value", at); visitEnd() }
                visitEnd()
            }
            visit("cancellable", true)
            visitEnd()
        }
        m.visitCode()
        m.visitInsn(Opcodes.RETURN)
        m.visitMaxs(0, 2)
        m.visitEnd()
        w.visitEnd()
        return w.toByteArray()
    }

    private val mapping = "tsrg2 left right\nnet/minecraft/world/TestBlock net/minecraft/world/TestBlock\n" +
        "\tvalue f_456_\n\tvalue ()I m_123_\n\tvalue (I)I m_125_\n"
    private val contract = "forge-mixin-return-typed-pack"

    private fun bound(
        text: String = injectorSource,
        old: ByteArray = annotated(),
        fresh: ByteArray = annotated(),
        srgs: String = mapping,
        id: String = "m_123_",
        env: String = "searge"
    ): String {
        write("src/main/java/$owner.java", text)
        val base = evidence(annotatedClass = old)
        val dir = area.toRealPath().resolve("target")
        val binary = dir.resolve("$owner.class")
        Files.createDirectories(binary.parent)
        Files.write(binary, fresh)
        val graph = Files.writeString(dir.resolve("mapping.tsrg"), srgs)
        val table = """{"$owner":{"$method":"${target}$id()I"}}"""
        val map = Files.writeString(dir.resolve(refmap), """{"mappings":$table,"data":{"$env":$table}}""")
        return listOf("return-v1", base, sha(root.resolve("src/main/java/$owner.java")),
            sha(binary), binary, sha(map), map, sha(graph), graph).joinToString("\t")
    }

    @Test fun returnBindingResolvesTargetInsteadOfCopyingPublishedSrg() {
        fixture()
        val pin = bound()
        val pass = ForgeGeneratedBlockPack(pin, formats, true)
        assertTrue(pass.preflight.apply(root).refusals.isEmpty())
        val preview = pass.analyze(root)
        assertEquals(contract, preview.changes.single().ruleId)
        assertEquals(original, Files.readString(metadata))
        assertEquals(preview, pass.apply(root))
        assertTrue(pass.apply(root).changes.isEmpty())
    }

    @Test fun contractRequiresProvenSourceShape() {
        fixture()
        for (after in listOf(
            injectorSource.replace("value()I", "size()I"),
            injectorSource.replace("Integer", "Long"),
            injectorSource.replace("public class Inspect", "public class Other"),
            injectorSource.replace("import org.spongepowered.asm.mixin.Mixin;", "import another.Mixin;"),
            injectorSource.replace("RETURN", "HEAD"),
            injectorSource.replace("true", "false"),
            injectorSource.replace("private void", "private static void"),
            injectorSource.replace("adjust(", "change(")
        )) rejected(bound(text = after), contract)
    }

    @Test fun bindsBothCompiledAnnotations() {
        fixture()
        for (changed in listOf(annotated(callback = "adjusted"), annotated(at = "HEAD"),
            annotated(box = "Boolean"), annotated(alias = true))) {
            rejected(bound(old = changed), contract)
            rejected(bound(fresh = changed), contract)
        }
    }

    @Test fun originalReferenceMapCannotStandInForTheTarget() {
        fixture()
        rejected(bound(id = "m_98765_"), contract)
        rejected(bound(env = "named"), contract)
        rejected(bound(srgs = mapping.replace("value ()I", "other ()I")), contract)
        rejected(bound(srgs = mapping.replace(" ()I", " ()Z")), contract)
        rejected(bound(srgs = mapping + "\tvalue ()I m_123_\n"), contract)
        rejected(bound(srgs = mapping + mapping.substringAfter('\n')), contract)
    }

    @Test fun bindingIsRecheckedBeforePublication() {
        fixture()
        val pin = bound()
        val plan = GeneratedPackArtifacts.review(root, pin, true)
        Files.writeString(area.toRealPath().resolve("target/$refmap"), "{}")
        assertThrows(IllegalArgumentException::class.java) {
            GeneratedPackArtifacts.publish(root, pin, plan, true)
        }
        rejected(pin, contract)
        rejected(bound().substringBeforeLast('\t'), contract)
        val stale = bound()
        write("src/main/java/$owner.java", injectorSource + "\n")
        rejected(stale, contract)
    }
}
