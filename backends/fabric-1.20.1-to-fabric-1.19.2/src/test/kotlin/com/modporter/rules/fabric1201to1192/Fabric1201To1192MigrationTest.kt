package com.modporter.rules.fabric1201to1192

import com.modporter.core.pipeline.Pipeline
import com.modporter.report.ReportGenerator
import com.modporter.core.pipeline.ProjectFileJournal.Step
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Fabric1201To1192MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun fixtureMods() = mapOf(
        "fabricloader" to Fabric1201To1192SdkContext.ModInfo("fabricloader", "0.16.10", tempDir.resolve("loader.jar")),
        "fabric-api" to Fabric1201To1192SdkContext.ModInfo("fabric-api", "0.77.0+1.19.2", tempDir.resolve("api.jar")),
    )

    private fun yarnArchive(
        name: String,
        tiny: String = "tiny\t2\t0\tintermediary\tnamed\nc\tnet/minecraft/class_1\tnet/minecraft/Example\n",
    ): Path {
        val jar = Files.createTempDirectory(tempDir, "mappings").resolve(name)
        java.util.jar.JarOutputStream(Files.newOutputStream(jar)).use { out ->
            out.putNextEntry(java.util.jar.JarEntry("mappings/mappings.tiny"))
            out.write(tiny.toByteArray())
            out.closeEntry()
        }
        return jar
    }

    private fun fixtureSdk(
        targetModsOverride: Map<String, Fabric1201To1192SdkContext.ModInfo> = fixtureMods(),
        mappingTableOverride: Fabric1201To1192MappingTable? = null,
        publication: Fabric1201To1192Publication = Fabric1201To1192Publication(),
    ) = Fabric1201To1192SdkContext(
        targetModsOverride = targetModsOverride,
        mappingTableOverride = mappingTableOverride,
        publication = publication,
        yarnClasspathOverride = listOf(yarnArchive("yarn-1.19.2+build.28-v2.jar")),
    )

    private fun writeProject(dir: Path, javaSources: Map<String, String>) {
        Files.createDirectories(dir.resolve("gradle/wrapper"))
        Files.createDirectories(dir.resolve("src/main/resources"))
        dir.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip\n"
        )
        dir.resolve("gradle.properties").writeText(
            "minecraft_version=1.20.1\nyarn_mappings=1.20.1+build.10\nloader_version=0.16.10\nfabric_version=0.92.6+1.20.1\n"
        )
        dir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '1.8.13'
            }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            """.trimIndent() + "\n"
        )
        dir.resolve("src/main/resources/fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "demo1201",
              "version": "1.0.0",
              "depends": {
                "fabricloader": ">=0.16.10",
                "minecraft": "~1.20.1",
                "java": ">=17"
              }
            }
            """.trimIndent() + "\n"
        )
        for ((rel, code) in javaSources) {
            val f = dir.resolve("src/main/java/$rel")
            Files.createDirectories(f.parent)
            f.writeText(code)
        }
    }

    private fun refmapProject(name: String, refmap: String): Path {
        val dir = tempDir.resolve(name)
        writeProject(dir, mapOf("demo/Hook.java" to "package demo; class Hook {}"))
        val resources = dir.resolve("src/main/resources")
        val fmj = resources.resolve("fabric.mod.json")
        fmj.writeText(fmj.readText().replace("\"schemaVersion\"", "\"mixins\": [\"demo.mixins.json\"], \"schemaVersion\""))
        resources.resolve("demo.mixins.json").writeText(
            """{"package":"demo","mixins":["Hook"],"refmap":"$refmap"}"""
        )
        return dir
    }

    @Test
    fun `binds Loom to the literal main refmap while preserving config comments and strings`() {
        val dir = refmapProject("declared", "demo.refmap.json")
        val build = dir.resolve("build.gradle")
        build.writeText(build.readText() + "// mixin { defaultRefmapName = 'ignored' }\ndef note = 'sourceSets'\n")
        val config = dir.resolve("src/main/resources/demo.mixins.json")
        val original = config.readText()
        val ctx = fixtureSdk()
        val pass = Fabric1201To1192GradleBuildPass(ctx).apply(dir)
        assertTrue(pass.refusals.isEmpty(), "${pass.refusals}")
        assertTrue(Fabric1201To1192ValidationPass(ctx).apply(dir).refusals.isEmpty())
        assertTrue("defaultRefmapName.set('demo.refmap.json')" in build.readText())
        assertTrue("// mixin { defaultRefmapName = 'ignored' }" in build.readText())
        assertEquals(original, config.readText())
    }

    @Test
    fun `refuses unsafe ambiguous and pre-owned refmaps before any write`() {
        for (mode in listOf("path", "interpolation", "split", "manual", "resource", "multiple")) {
            val dir = refmapProject(mode, when (mode) {
                "path" -> "../demo.refmap.json"
                "interpolation" -> "\${name}.refmap.json"
                else -> "demo.refmap.json"
            })
            val build = dir.resolve("build.gradle")
            val resources = dir.resolve("src/main/resources")
            when (mode) {
                "manual" -> build.writeText(build.readText() + "loom { mixin { defaultRefmapName.set('other.json') } }")
                "split" -> Files.createDirectories(dir.resolve("src/client/java"))
                "resource" -> resources.resolve("demo.refmap.json").writeText("{}")
                "multiple" -> {
                    val fmj = resources.resolve("fabric.mod.json")
                    fmj.writeText(fmj.readText().replace("[\"demo.mixins.json\"]", "[\"demo.mixins.json\", \"other.mixins.json\"]"))
                    resources.resolve("other.mixins.json").writeText("""{"refmap":"other.refmap.json"}""")
                }
            }
            val prior = build.readText()
            val ctx = fixtureSdk()
            val pass = Fabric1201To1192GradleBuildPass(ctx).apply(dir)
            assertTrue(pass.refusals.any { it.ruleId == "fabric.b1201.loom-refmap" }, mode)
            assertTrue(ctx.stagedWrites.isEmpty())
            assertEquals(prior, build.readText())
            assertFalse(Files.exists(dir.resolve("settings.gradle")))
        }
    }

    private fun snapshot(root: Path): Map<String, List<Byte>?> = Files.walk(root).use { stream ->
        stream.toList().associate { path ->
            root.relativize(path).toString() to if (Files.isDirectory(path)) null else Files.readAllBytes(path).toList()
        }
    }

    @Test
    fun `faults at preparation second install and final delete restore every path in reverse`() {
        for (step in listOf(Step.PREPARE, Step.INSTALL, Step.DELETE)) {
            val root = Files.createDirectory(tempDir.resolve(step.name))
            val first = root.resolve("first").also { it.writeText("original") }
            val created = root.resolve("new/nested/second")
            val removed = root.resolve("removed").also { it.writeText("remove") }
            val last = root.resolve("last").also { it.writeText("last") }
            val original = snapshot(root)
            val restored = mutableListOf<Path>()
            val transaction = Fabric1201To1192Publication { phase, path ->
                if (phase == Step.RESTORE) restored.add(path)
                if (phase == step && path == (if (step == Step.DELETE) last else created)) {
                    if (phase == Step.INSTALL) assertEquals("edited", first.readText())
                    if (phase == Step.DELETE) assertFalse(Files.exists(removed))
                    throw IOException("intentional $step")
                }
            }
            val inputs = transaction.inputs(root)
            listOf(first, removed, last).forEach { inputs.readText(it) }
            inputs.expectAbsent(created)
            assertFailsWith<IOException> {
                transaction.commit(root, linkedMapOf(first to "edited", created to "new", removed to null, last to null))
            }
            assertEquals(when (step) {
                Step.INSTALL -> listOf(first)
                Step.DELETE -> listOf(removed, created, first)
                else -> emptyList()
            }, restored)
            assertEquals(original, snapshot(root))
        }
    }

    @Test
    fun `failed recovery keeps the original bytes and does not obscure the install error`() {
        val first = tempDir.resolve("first").also { it.writeText("original") }
        val last = tempDir.resolve("last").also { it.writeText("last") }
        val transaction = Fabric1201To1192Publication { step, _ ->
            if (step == Step.DELETE || step == Step.RESTORE) throw IOException(step.name)
        }
        val inputs = transaction.inputs(tempDir)
        inputs.readText(first)
        inputs.readText(last)
        val failure = assertFailsWith<IOException> {
            transaction.commit(tempDir, linkedMapOf(first to "new", last to null))
        }
        assertEquals("DELETE", failure.message)
        assertEquals("RESTORE", failure.suppressed.single().message)
        val retained = Files.list(tempDir).use { it.toList().single { p -> p.fileName.toString().startsWith(".modporter-recovery-") } }
        assertEquals("original", retained.readText())
        assertEquals("last", last.readText())
    }

    private fun pipeline(ctx: Fabric1201To1192SdkContext, dryRun: Boolean = false) = Pipeline(
        listOf(Fabric1201To1192GradleBuildPass(ctx), Fabric1201To1192TypedApiPass(ctx), Fabric1201To1192ValidationPass(ctx)),
        dryRun = dryRun,
    )

    @Test
    fun `cleanup fault after commit is a warning and reports installed rule counts`() {
        val root = tempDir.resolve("cleanup")
        writeProject(root, emptyMap())
        val transaction = Fabric1201To1192Publication { step, _ ->
            if (step == Step.CLEANUP) throw IOException("intentional cleanup failure")
        }
        val result = pipeline(fixtureSdk(publication = transaction)).run(root)
        assertEquals(0, result.totalErrors)
        assertTrue(result.totalChanges > 0 && result.passResults.last().notes.any { it.section == "Cleanup warning" })
        assertTrue("minecraft_version=1.19.2" in root.resolve("gradle.properties").readText())
        assertTrue(result.passResults.last().ruleOutcomes().any { it.ruleId == "fabric.b1201.gradle-properties" && it.changes > 0 })
    }

    @Test
    fun `real JSON and Markdown reports omit roots and exception payloads and veto all planned edits`() {
        for (mode in listOf("malformed", "overlay", "missing", "validation", "install", "success", "dry")) {
            val root = tempDir.resolve("private-project-$mode")
            val reports = Files.createDirectory(tempDir.resolve("private-reports-$mode"))
            writeProject(root, mapOf("demo/Example.java" to "package demo; class Example {}"))
            val pack = root.resolve("src/main/resources/pack.mcmeta")
            val canary = "token=PRIVATE_CANARY C:\\Users\\PrivateUser $root $reports"
            when (mode) {
                "malformed" -> pack.writeText("{bad $canary")
                "overlay" -> pack.writeText("""{"overlays":{}}""")
                "missing" -> pack.writeText("{}")
                "validation" -> root.resolve("src/main/java/demo/Block.kt").writeText("// $canary")
            }
            val original = snapshot(root)
            var attempts = 0
            val ctx = fixtureSdk(publication = Fabric1201To1192Publication { step, _ ->
                if (mode == "install" && step == Step.INSTALL && ++attempts == 2) throw IOException(canary)
            })
            val result = pipeline(ctx, dryRun = mode == "dry").run(root)
            val md = reports.resolve("report.md")
            val json = reports.resolve("rules.json")
            ReportGenerator().apply { generate(result, md); generateRuleReport(result, json) }
            for (text in listOf(md.readText(), json.readText())) {
                for (needle in listOf("private-project-", "private-reports-", "PRIVATE_CANARY", "PrivateUser", tempDir.fileName.toString())) {
                    assertFalse(needle in text, "$mode: $needle")
                }
            }
            if (mode != "success") assertEquals(original, snapshot(root), mode)
            assertTrue(ctx.stagedWrites.isEmpty())
            val passes = Json.parseToJsonElement(json.readText()).jsonObject.getValue("passes").jsonArray
            val rules = passes.flatMap { it.jsonObject.getValue("rules").jsonArray }.map { it.jsonObject }
            assertEquals(result.totalChanges, rules.sumOf { it.getValue("changes").jsonPrimitive.content.toInt() })
            if (mode == "success" || mode == "dry") {
                assertTrue(result.totalChanges > 0 && result.totalErrors == 0)
                assertTrue(result.passResults.flatMap { it.changes }.all { !it.file.isAbsolute })
            } else {
                val id = "fabric.b1201." + when (mode) {
                    "install" -> "publish"
                    "validation" -> "validate-no-1201-only-apis"
                    else -> "pack-mcmeta"
                }
                assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == id }, mode)
                assertEquals(0, result.totalChanges)
                assertTrue("**Total changes**: 0" in md.readText() && "[$id]" in md.readText())
                val decisions = passes.flatMap { it.jsonObject.getValue("refusals").jsonArray }.map { it.jsonObject }
                assertTrue(decisions.any { it.getValue("ruleId").jsonPrimitive.content == id })
                assertTrue(rules.all { it.getValue("hiddenChanges").jsonPrimitive.content == "0" })
            }
        }
    }

    private fun valueTable(conflict: Boolean = false): Fabric1201To1192MappingTable {
        fun archive(name: String, entries: Map<String, ByteArray>): Path {
            val jar = tempDir.resolve(name)
            java.util.zip.ZipOutputStream(Files.newOutputStream(jar)).use { zip ->
                for ((entry, bytes) in entries) {
                    zip.putNextEntry(java.util.zip.ZipEntry(entry))
                    zip.write(bytes)
                }
            }
            return jar
        }
        val events = "net/minecraft/sound/SoundEvents"
        val id = "net/minecraft/util/Identifier"
        val sound = "Lnet/minecraft/sound/SoundEvent;"
        val ref = "Lnet/minecraft/registry/entry/RegistryEntry\$Reference"
        fun minecraft(source: Boolean): Path {
            val sounds = javassist.bytecode.ClassFile(false, events.replace('/', '.'), null)
            for (name in listOf("CLICK", "OTHER")) {
                val cp = sounds.constPool
                sounds.addField(javassist.bytecode.FieldInfo(cp, name, if (source) "$ref;" else sound).apply {
                    accessFlags = 0x19 // public static final
                    if (source) {
                        val type = if (name == "CLICK") sound else "Ljava/lang/String;"
                        addAttribute(javassist.bytecode.SignatureAttribute(cp, "$ref<$type>;"))
                    }
                })
            }
            val identifier = javassist.bytecode.ClassFile(false, id.replace('/', '.'), null)
            fun method(name: String, desc: String) {
                identifier.addMethod(javassist.bytecode.MethodInfo(identifier.constPool, name, desc).apply { accessFlags = 1 })
            }
            if (source) method("withPrefixedPath", "(Ljava/lang/String;)L$id;") else {
                method("getPath", "()Ljava/lang/String;")
                method("getNamespace", "()Ljava/lang/String;")
                if (!conflict) method("<init>", "(Ljava/lang/String;Ljava/lang/String;)V")
            }
            fun bytes(cf: javassist.bytecode.ClassFile) = java.io.ByteArrayOutputStream().apply {
                cf.write(java.io.DataOutputStream(this))
            }.toByteArray()
            return archive("value-$source.jar", mapOf("$events.class" to bytes(sounds), "$id.class" to bytes(identifier)))
        }
        fun yarn(version: String, extra: String): Path {
            val data = "tiny\t2\t0\tintermediary\tnamed\nc\tnet/minecraft/class_1\t$events\n" +
                "\tf\tLnet/minecraft/class_2;\tfield_1\tCLICK\n\tf\tLnet/minecraft/class_2;\tfield_2\tOTHER\n$extra"
            return archive("yarn-$version+build.1-v2.jar", mapOf("mappings/mappings.tiny" to data.toByteArray()))
        }
        return Fabric1201To1192MappingTable.load(
            minecraft(true), minecraft(false), listOf(yarn("1.20.1", "")),
            listOf(yarn("1.19.2", if (conflict) "\tf\tI\tfield_9\tCLICK\n" else "")),
        )
    }

    @Test
    fun `backports a joined sound reference and prefixes a local identifier without changing its namespace`() {
        val dir = tempDir.resolve("values")
        val src = """
            package demo;
            import net.minecraft.util.Identifier;
            import net.minecraft.sound.SoundEvents;
            class Demo {
                Object event() { return SoundEvents.CLICK.value(); }
                Identifier path(Identifier id) { return id.withPrefixedPath("blocks/"); }
            }
        """.trimIndent()
        writeProject(dir, mapOf("demo/Demo.java" to src))
        val ctx = Fabric1201To1192SdkContext(mappingTableOverride = valueTable())
        val result = Fabric1201To1192TypedApiPass(ctx).apply(dir)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(setOf("fabric.b1201.sound-entry-value", "fabric.b1201.identifier-prefix"), result.acceptedMatches.toSet())
        assertTrue(result.changes.all { !it.file.isAbsolute })
        val text = ctx.readEffectiveText(dir.resolve("src/main/java/demo/Demo.java"))
        assertTrue("return SoundEvents.CLICK;" in text, text)
        assertTrue("""new net.minecraft.util.Identifier(id.getNamespace(), "blocks/" + id.getPath())""" in text, text)
    }

    @Test
    fun `rejects incomplete field or constructor evidence and unstable reads before flushing Gradle changes`() {
        val table = valueTable()
        val conflict = valueTable(conflict = true)
        val cases = listOf(
            "SoundEvents.OTHER.value()" to table, "SoundEvents.CLICK.value(1)" to table,
            "new Identifier(\"x\").withPrefixedPath(\"a\")" to table, "id.withPrefixedPath(prefix)" to table,
            "field.withPrefixedPath(\"a\")" to table, "SoundEvents.CLICK.value()" to conflict,
            "id.withPrefixedPath(\"a\")" to conflict,
        )
        for ((n, case) in cases.withIndex()) {
            val (expr, evidence) = case
            val dir = tempDir.resolve("bad-value-$n")
            val src = """
                package demo;
                import net.minecraft.util.Identifier;
                import net.minecraft.sound.SoundEvents;
                class Demo {
                    Identifier field;
                    Object check(Identifier id, String prefix) { return $expr; }
                }
            """.trimIndent()
            writeProject(dir, mapOf("demo/Demo.java" to src))
            val file = dir.resolve("src/main/java/demo/Demo.java")
            val props = dir.resolve("gradle.properties")
            val original = props.readText()
            val ctx = fixtureSdk(mappingTableOverride = evidence)
            Fabric1201To1192GradleBuildPass(ctx).apply(dir)
            val result = Fabric1201To1192TypedApiPass(ctx).apply(dir)
            val expected = if (expr.startsWith("SoundEvents")) "fabric.b1201.sound-entry-value" else "fabric.b1201.identifier-prefix"
            assertTrue(result.refusals.any { it.file == dir.relativize(file) && it.ruleId == expected }, "$expr: $result")
            Fabric1201To1192ValidationPass(ctx).apply(dir)
            assertEquals(src, file.readText())
            assertEquals(original, props.readText())
            assertTrue(ctx.stagedWrites.isEmpty())
        }
    }

    @Test
    fun `unrelated value and prefix methods and shadowed sound names remain untouched`() {
        val dir = tempDir.resolve("unrelated-values")
        val src = """
            package demo;
            import net.minecraft.sound.SoundEvents;
            class Demo {
                Demo CLICK;
                Object value() { return null; }
                Object withPrefixedPath(String prefix) { return null; }
                Object check(Demo SoundEvents) { SoundEvents.CLICK.value(); return CLICK.withPrefixedPath("x"); }
            }
        """.trimIndent()
        writeProject(dir, mapOf("demo/Demo.java" to src))
        val ctx = Fabric1201To1192SdkContext(mappingTableOverride = valueTable())
        val result = Fabric1201To1192TypedApiPass(ctx).apply(dir)
        assertTrue(result.changes.isEmpty() && result.refusals.isEmpty(), result.toString())
        assertEquals(src, ctx.readEffectiveText(dir.resolve("src/main/java/demo/Demo.java")))
    }

    private fun injectionTable(
        extraRow: String = "",
        targetDescriptor: String = "()V",
        targetFlags: Int = 0,
        targetBody: Boolean = true,
    ): Fabric1201To1192MappingTable {
        val owner = "net.minecraft.entity.Example"
        fun archive(name: String, entry: String, bytes: ByteArray): Path {
            val jar = tempDir.resolve(name)
            java.util.zip.ZipOutputStream(Files.newOutputStream(jar)).use {
                it.putNextEntry(java.util.zip.ZipEntry(entry))
                it.write(bytes)
            }
            return jar
        }
        fun minecraft(archiveName: String, method: String, descriptor: String, flags: Int): Path {
            val cf = javassist.bytecode.ClassFile(false, owner, null)
            cf.addMethod(javassist.bytecode.MethodInfo(cf.constPool, method, descriptor).apply {
                accessFlags = flags
                // Source has two RETURN sites, target has only one (or lacks a Code attribute).
                if (archiveName == "from.jar" || targetBody) {
                    codeAttribute = javassist.bytecode.Bytecode(cf.constPool, 1, 1).apply {
                        if (archiveName == "from.jar") {
                            addIconst(0)
                            addOpcode(javassist.bytecode.Opcode.IFEQ)
                            addIndex(4)
                            addOpcode(javassist.bytecode.Opcode.RETURN)
                        }
                        addOpcode(javassist.bytecode.Opcode.RETURN)
                    }.toCodeAttribute()
                }
            })
            val bytes = java.io.ByteArrayOutputStream()
            cf.write(java.io.DataOutputStream(bytes))
            return archive(archiveName, "net/minecraft/entity/Example.class", bytes.toByteArray())
        }
        fun yarn(version: String, method: String, extra: String): Path {
            val data = "tiny\t2\t0\tintermediary\tnamed\nc\tnet/minecraft/class_42\tnet/minecraft/entity/Example\n" +
                "\tm\t()V\tmethod_101\t$method\n$extra"
            return archive("yarn-$version+build.1-v2.jar", "mappings/mappings.tiny", data.toByteArray())
        }
        return Fabric1201To1192MappingTable.load(
            minecraft("from.jar", "update", "()V", 0),
            minecraft("to.jar", "step", targetDescriptor, targetFlags),
            listOf(yarn("1.20.1", "update", "")),
            listOf(yarn("1.19.2", "step", extraRow)),
        )
    }

    private fun injectionSource(selector: String = "method_101") = """
        package demo;
        import net.minecraft.entity.Example;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.injection.Inject;
        import org.spongepowered.asm.mixin.injection.At;
        import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
        @Mixin(Example.class)
        class Hook {
            String unrelated = "$selector";
            @Inject(method = "$selector", at = @At("HEAD"))
            private void hook(CallbackInfo ci) {}
        }
    """.trimIndent()

    @Test
    fun `two source returns do not prove a second target return or any modified HEAD point`() {
        val table = injectionTable()
        for ((i, at) in listOf(
            """@At(value = "RETURN", ordinal = 1), require = 1""",
            """@At(value = "HEAD", shift = At.Shift.AFTER)""",
            """@At("HEAD"), slice = @Slice()""",
            """@At("HEAD"), require = 2""",
            """@At("HEAD"), expect = COUNT""",
            """@At("HEAD"), allow = 2""",
            """{@At("HEAD"), @At("RETURN")}""",
            """@other.At("HEAD")""",
        ).withIndex()) {
            val dir = tempDir.resolve("point-$i")
            writeProject(dir, mapOf("demo/Hook.java" to injectionSource().replace("""@At("HEAD")""", at)))
            val before = snapshot(dir)
            val result = pipeline(fixtureSdk(mappingTableOverride = table)).run(dir)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == "fabric.b1201.mixin-intermediary-inject" }, at)
            assertEquals(0, result.totalChanges)
            assertEquals(before, snapshot(dir))
        }
    }

    @Test
    fun `selector and declared refmap commit together only when one HEAD meets the count`() {
        val table = injectionTable()
        for (explicit in listOf(false, true)) {
            val dir = refmapProject("coupled-$explicit", "demo.refmap.json")
            val config = dir.resolve("src/main/resources/demo.mixins.json")
            config.writeText(config.readText().replaceFirst("{", """{"injectors":{"defaultRequire":2},"""))
            val hook = dir.resolve("src/main/java/demo/Hook.java")
            hook.writeText(if (explicit) injectionSource().replace("""@At("HEAD")""",
                """@At(value = "HEAD"), require = 1, allow = 1""") else injectionSource())
            val original = snapshot(dir)
            val result = pipeline(fixtureSdk(mappingTableOverride = table)).run(dir)
            if (explicit) {
                assertEquals(0, result.totalErrors, result.toString())
                assertTrue("defaultRefmapName.set('demo.refmap.json')" in dir.resolve("build.gradle").readText())
                assertTrue("method = \"step()V\"" in hook.readText())
            } else {
                assertTrue(result.totalErrors > 0)
                assertEquals(0, result.totalChanges)
                assertEquals(original, snapshot(dir))
            }
        }
    }

    @Test
    fun `bare Inject joins exact intermediary owner and descriptor in both SDKs and changes only the selector`() {
        val dir = tempDir.resolve("inject")
        writeProject(dir, mapOf("demo/Hook.java" to injectionSource()))
        val ctx = Fabric1201To1192SdkContext(mappingTableOverride = injectionTable())
        val pass = Fabric1201To1192TypedApiPass(ctx).apply(dir)
        assertTrue(pass.refusals.isEmpty(), "${pass.refusals}")
        assertTrue(Fabric1201To1192ValidationPass(ctx).apply(dir).refusals.isEmpty())
        val text = dir.resolve("src/main/java/demo/Hook.java").readText()
        assertTrue("method = \"step()V\"" in text, text)
        assertTrue("unrelated = \"method_101\"" in text, text)
    }

    @Test
    fun `leaves unrelated annotations and explicitly non remapped selectors untouched`() {
        val cases = listOf(
            injectionSource().replace("org.spongepowered.asm.mixin.injection.Inject", "demo.other.Inject"),
            injectionSource().replace("org.spongepowered.asm.mixin.Mixin", "demo.other.Mixin"),
            injectionSource().replace("@Inject(", "@Inject(remap = false, "),
            injectionSource().replace("@Mixin(Example.class)", "@Mixin(value = Example.class, remap = false)"),
            injectionSource().replace("net.minecraft.entity.Example", "demo.other.Example"),
        )
        val table = injectionTable()
        for ((i, source) in cases.withIndex()) {
            val dir = tempDir.resolve("untouched-$i")
            writeProject(dir, mapOf("demo/Hook.java" to source))
            val ctx = Fabric1201To1192SdkContext(mappingTableOverride = table)
            val pass = Fabric1201To1192TypedApiPass(ctx).apply(dir)
            assertTrue(pass.refusals.isEmpty(), "case $i: ${pass.refusals}")
            assertTrue(ctx.stagedWrites.isEmpty())
        }
    }

    @Test
    fun `rejects missing conflicting and non instance intermediary targets without flushing earlier edits`() {
        val cases = listOf(
            injectionSource("method_102") to { injectionTable() },
            injectionSource() to { injectionTable(extraRow = "\tm\t(I)V\tmethod_101\tother\n") },
            injectionSource() to { injectionTable(targetDescriptor = "()I") },
            injectionSource() to { injectionTable(targetFlags = javassist.bytecode.AccessFlag.STATIC) },
            injectionSource() to { injectionTable(targetBody = false) },
            injectionSource().replace("Example.class", "{Example.class, Missing.class}") to { injectionTable() },
            injectionSource().replace("CallbackInfo ci", "int arg, CallbackInfo ci") to { injectionTable() },
        )
        for ((i, case) in cases.withIndex()) {
            val dir = tempDir.resolve("refusal-$i")
            writeProject(dir, mapOf("demo/Hook.java" to case.first))
            val ctx = fixtureSdk(mappingTableOverride = case.second())
            val original = dir.resolve("gradle.properties").readText()
            Fabric1201To1192GradleBuildPass(ctx).apply(dir)
            assertTrue(ctx.stagedWrites.isNotEmpty())
            val pass = Fabric1201To1192TypedApiPass(ctx).apply(dir)
            assertTrue(pass.refusals.any { it.ruleId == "fabric.b1201.mixin-intermediary-inject" }, "case $i")
            assertTrue(ctx.stagedWrites.isEmpty())
            assertEquals(original, dir.resolve("gradle.properties").readText())
            assertEquals(case.first, dir.resolve("src/main/java/demo/Hook.java").readText())
            assertFalse(Files.exists(dir.resolve("settings.gradle")))
        }
    }

    @Test
    fun `backports Registries RegistryKeys SoundEvent BlockPos command feedback class renames and datapack cleanly`() {
        val proj = tempDir.resolve("ok-1201-to-1192")
        writeProject(
            proj,
            mapOf(
                "com/synth/demo1201/DemoMod.java" to """
                    package com.synth.demo1201;
                    import net.fabricmc.api.ModInitializer;
                    import net.minecraft.block.ExperienceDroppingBlock;
                    import net.minecraft.registry.Registries;
                    import net.minecraft.registry.Registry;
                    import net.minecraft.registry.RegistryKey;
                    import net.minecraft.registry.RegistryKeys;
                    import net.minecraft.registry.tag.BlockTags;
                    import net.minecraft.registry.tag.TagKey;
                    import net.minecraft.server.command.ServerCommandSource;
                    import net.minecraft.sound.SoundEvent;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.item.Item;
                    public class DemoMod implements ModInitializer {
                        public static final SoundEvent PING = SoundEvent.of(new Identifier("demo1201", "ping"));
                        public static final TagKey<Item> TAG = TagKey.of(RegistryKeys.ITEM, new Identifier("demo1201", "demo"));
                        public Object lookup(Identifier id) {
                            BlockPos p = BlockPos.ofFloored(1.2, 2.3, 3.4);
                            return Registries.ITEM.get(id).toString() + p + BlockTags.LOGS + ExperienceDroppingBlock.class;
                        }
                        public void notify(ServerCommandSource src) {
                            src.sendFeedback(() -> Text.literal("ok"), false);
                        }
                        @Override public void onInitialize() {
                            Registry.register(Registries.SOUND_EVENT, new Identifier("demo1201", "ping"), PING);
                        }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("src/main/resources/pack.mcmeta").writeText(
            """{"pack":{"pack_format":15,"description":"Demo"}}"""
        )
        val loot = proj.resolve("src/main/resources/data/demo1201/loot_tables/blocks/demo.json")
        Files.createDirectories(loot.parent)
        loot.writeText("""{"pools":[{"conditions":[{"condition":"minecraft:any_of","terms":[]}]}]}""")

        val ctx = fixtureSdk()
        assertEquals(0, Fabric1201To1192GradleBuildPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric1201To1192TypedApiPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric1201To1192ValidationPass(ctx).apply(proj).errorCount)

        val props = proj.resolve("gradle.properties").readText()
        assertTrue(props.contains("minecraft_version=1.19.2"), props)
        assertTrue(props.contains("yarn_mappings=1.19.2+build.28"), props)
        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"~1.19.2\""), fmj)
        val pack = proj.resolve("src/main/resources/pack.mcmeta").readText().replace(Regex("\\s+"), "")
        assertTrue(pack.contains("\"pack_format\":10"), pack)
        assertTrue(loot.readText().contains("\"minecraft:alternative\""), loot.readText())

        val javaOut = proj.resolve("src/main/java/com/synth/demo1201/DemoMod.java").readText()
        assertFalse(javaOut.contains("net.minecraft.registry.Registries"), javaOut)
        assertFalse(javaOut.contains("net.minecraft.registry.RegistryKeys"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.util.registry.Registry;"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.util.registry.RegistryKey;"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.tag.BlockTags;"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.tag.TagKey;"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.block.OreBlock;"), javaOut)
        assertTrue(javaOut.contains("new SoundEvent(new Identifier(\"demo1201\", \"ping\"))"), javaOut)
        assertTrue(javaOut.contains("TagKey.of(Registry.ITEM_KEY"), javaOut)
        assertTrue(javaOut.contains("new BlockPos(1.2, 2.3, 3.4)"), javaOut)
        assertTrue(javaOut.contains("Registry.ITEM.get(id)"), javaOut)
        assertTrue(javaOut.contains("src.sendFeedback(Text.literal(\"ok\"), false);"), javaOut)
        assertTrue(javaOut.contains("Registry.register(Registry.SOUND_EVENT"), javaOut)
    }

    @Test
    fun `preserves unrelated user shadowed symbols comments and strings`() {
        val proj = tempDir.resolve("guard-1201-to-1192")
        writeProject(
            proj,
            mapOf(
                "com/synth/demo1201/ShadowGuard.java" to """
                    package com.synth.demo1201;
                    public class ShadowGuard {
                        static class SoundEvent { static SoundEvent of(String s) { return new SoundEvent(); } }
                        static class Registries { static final String ITEM = "mine"; }
                        // Registries.ITEM and SoundEvent.of("ignored")
                        public String test() {
                            return Registries.ITEM + SoundEvent.of("x") + "BlockPos.ofFloored(1,2,3)";
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1201To1192SdkContext(null)
        assertEquals(0, Fabric1201To1192TypedApiPass(ctx).apply(proj).errorCount)
        val out = proj.resolve("src/main/java/com/synth/demo1201/ShadowGuard.java").readText()
        assertTrue(out.contains("return Registries.ITEM + SoundEvent.of(\"x\") + \"BlockPos.ofFloored(1,2,3)\";"), out)
    }

    @Test
    fun `explicitly refuses non-lossless 1_20_1 APIs block settings create smithing templates missing SDK deps and Kotlin`() {
        val ctx = fixtureSdk()

        // 1. DrawContext, ItemGroupEvents, DamageTypes, AbstractBlock.Settings.create(), SoundEvent.of(id, range), JOML
        val badApi = tempDir.resolve("bad-api-1201")
        writeProject(
            badApi,
            mapOf(
                "com/synth/demo1201/BadApi.java" to """
                    package com.synth.demo1201;
                    import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
                    import net.minecraft.block.AbstractBlock;
                    import net.minecraft.client.gui.DrawContext;
                    import net.minecraft.entity.damage.DamageTypes;
                    import net.minecraft.registry.Registries;
                    import net.minecraft.sound.SoundEvent;
                    import net.minecraft.util.Identifier;
                    import org.joml.Vector3f;
                    public class BadApi {
                        public Object f(DrawContext dc, Vector3f v) {
                            Object s = AbstractBlock.Settings.create();
                            Object g = Registries.ITEM_GROUP;
                            Object snd = SoundEvent.of(new Identifier("a", "b"), 32.0f);
                            return "" + dc + v + s + g + snd + DamageTypes.GENERIC + ItemGroupEvents.class;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val apiRes = Fabric1201To1192TypedApiPass(ctx).apply(badApi)
        assertTrue(apiRes.refusals.any { it.reason.contains("DrawContext") && it.reason.contains("NON_LOSSLESS_FEATURE") }, "${apiRes.refusals}")
        assertTrue(apiRes.refusals.any { it.reason.contains("ItemGroupEvents") }, "${apiRes.refusals}")
        assertTrue(apiRes.refusals.any { it.reason.contains("DamageTypes") }, "${apiRes.refusals}")
        assertTrue(apiRes.refusals.any { it.reason.contains("AbstractBlock.Settings.create()") }, "${apiRes.refusals}")
        assertTrue(apiRes.refusals.any { it.reason.contains("Registries.ITEM_GROUP") }, "${apiRes.refusals}")
        assertTrue(apiRes.refusals.any { it.reason.contains("SoundEvent.of(id, range)") }, "${apiRes.refusals}")
        assertTrue(apiRes.refusals.any { it.reason.contains("org.joml.Vector3f") }, "${apiRes.refusals}")

        // 2. Smithing transform recipe, damage_type datapack, overlays, officialMojangMappings
        val badData = tempDir.resolve("bad-data-1201")
        writeProject(badData, emptyMap())
        badData.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"pack_format":15,"description":"x"},"overlays":{"entries":[]}}""")
        val smith = badData.resolve("src/main/resources/data/demo/recipes/upgrade.json")
        Files.createDirectories(smith.parent)
        smith.writeText("""{"type":"minecraft:smithing_transform"}""")
        val dmg = badData.resolve("src/main/resources/data/demo/damage_type/zap.json")
        Files.createDirectories(dmg.parent)
        dmg.writeText("""{"exhaustion":0.1,"message_id":"zap","scaling":"never"}""")
        val gRes = Fabric1201To1192GradleBuildPass(ctx).apply(badData)
        assertTrue(gRes.refusals.any { it.ruleId == "fabric.b1201.pack-mcmeta" }, "${gRes.refusals}")
        assertTrue(gRes.refusals.any { it.ruleId == "fabric.b1201.refuse-unsupported-1201-datapack" && it.reason.contains("smithing_transform") }, "${gRes.refusals}")
        assertTrue(gRes.refusals.any { it.ruleId == "fabric.b1201.refuse-unsupported-1201-datapack" && it.reason.contains("damage_type") }, "${gRes.refusals}")

        // 3. Missing hardcoded 1.19.2 SDK dependency + opaque maven.modrinth:* refusal
        val badDeps = tempDir.resolve("bad-deps-1201")
        writeProject(badDeps, emptyMap())
        badDeps.resolve("build.gradle").writeText(
            """
            plugins { id 'fabric-loom' version '1.8.13' }
            dependencies {
                minecraft "com.mojang:minecraft:1.20.1"
                mappings "net.fabricmc:yarn:1.20.1+build.10:v2"
                modImplementation "com.terraformersmc:modmenu:7.2.2"
                modImplementation "maven.modrinth:example:1.0.0"
            }
            """.trimIndent() + "\n"
        )
        val sdkCtx = fixtureSdk(
            targetModsOverride = mapOf("fabricloader" to Fabric1201To1192SdkContext.ModInfo("fabricloader", "0.16.10", badDeps.resolve("loader.jar"))),
        )
        val depRes = Fabric1201To1192GradleBuildPass(sdkCtx).apply(badDeps)
        assertTrue(depRes.refusals.any { it.ruleId == "fabric.b1201.dependency-coord" && it.reason.contains("MISSING_TARGET_SDK") && it.reason.contains("modmenu") }, "${depRes.refusals}")
        assertTrue(depRes.refusals.any { it.ruleId == "fabric.b1201.dependency-coord" && it.reason.contains("maven.modrinth:example:1.0.0") }, "${depRes.refusals}")

        // 4. officialMojangMappings + Kotlin .kt refusal
        val badOfficial = tempDir.resolve("bad-official-1201")
        writeProject(badOfficial, emptyMap())
        badOfficial.resolve("build.gradle").writeText("plugins { id 'fabric-loom' version '1.8.13' }\ndependencies { mappings loom.officialMojangMappings() }\n")
        assertTrue(Fabric1201To1192GradleBuildPass(ctx).apply(badOfficial).refusals.any { it.reason.contains("UNSUPPORTED_LOADER_API") })

        val badKt = tempDir.resolve("bad-kt-1201")
        writeProject(badKt, emptyMap())
        val ktFile = badKt.resolve("src/main/kotlin/com/synth/demo1201/Demo.kt")
        Files.createDirectories(ktFile.parent)
        ktFile.writeText("package com.synth.demo1201\nclass Demo\n")
        assertTrue(Fabric1201To1192ValidationPass(ctx).apply(badKt).refusals.any { it.reason.contains("UNSUPPORTED_LOADER_API") && it.reason.contains("Kotlin") })
    }

    @Test
    fun `parses Tiny v2 leading-tab Yarn 1_20_1 to 1_19_2 fields and methods and verifies injective class renames`() {
        val ctx = Fabric1201To1192SdkContext(null)
        assertTrue(ctx.classRenames.size >= 45)
        assertEquals("net.minecraft.util.registry.Registry", ctx.classRenames["net.minecraft.registry.Registry"])
        assertEquals(ctx.classRenames.size, ctx.classRenames.values.toSet().size, "class-renames.tsv must be injective")

        val jarsDir = tempDir.resolve("sdk-1201-1192/jars")
        Files.createDirectories(jarsDir)
        val dummySrc = jarsDir.resolve("minecraft-1.20.1-yarn.jar")
        val dummyTgt = jarsDir.resolve("minecraft-1.19.2-yarn.jar")
        val srcYarn = jarsDir.resolve("yarn-1.20.1+build.10-v2.jar")
        val tgtYarn = jarsDir.resolve("yarn-1.19.2+build.28-v2.jar")
        fun writeZip(p: Path, entries: Map<String, String>) {
            java.util.zip.ZipOutputStream(Files.newOutputStream(p)).use { zos ->
                for ((k, v) in entries) {
                    zos.putNextEntry(java.util.zip.ZipEntry(k))
                    zos.write(v.toByteArray())
                    zos.closeEntry()
                }
            }
        }
        writeZip(dummySrc, emptyMap())
        writeZip(dummyTgt, emptyMap())
        writeZip(srcYarn, mapOf("mappings/mappings.tiny" to "tiny\t2\t0\tintermediary\tnamed\nc\tnet/minecraft/class_100\tnet/minecraft/NewCls\n\tf\tI\tfield_1\tnewF\n\tm\t(I)V\tmethod_1\tnewM\n"))
        writeZip(tgtYarn, mapOf("mappings/mappings.tiny" to "tiny\t2\t0\tintermediary\tnamed\nc\tnet/minecraft/class_100\tnet/minecraft/OldCls\n\tf\tI\tfield_1\toldF\n\tm\t(I)V\tmethod_1\toldM\n"))
        val table = Fabric1201To1192MappingTable.load(dummySrc, dummyTgt, listOf(srcYarn), listOf(tgtYarn))
        assertEquals("net.minecraft.OldCls", table.yarn1201To1192Class["net.minecraft.NewCls"])
        assertEquals(Fabric1201To1192MappingTable.MemberLookup.Renamed("oldF"), table.lookupField("net.minecraft.NewCls", "newF"))
        assertEquals(Fabric1201To1192MappingTable.MemberLookup.Renamed("oldM"), table.lookupMethod("net.minecraft.NewCls", "newM", 1))
    }

    @Test
    fun `backports verified M2 API inverses registry key exceptions static imports weather mcfunction and fabric mod json bounds`() {
        val proj = tempDir.resolve("m2-rules-1201-to-1192")
        writeProject(
            proj,
            mapOf(
                "com/synth/demo1201/M2ApiDemo.java" to """
                    package com.synth.demo1201;
                    import static net.minecraft.registry.Registries.REGISTRIES;
                    import static net.minecraft.registry.RegistryKeys.STATUS_EFFECT;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.client.render.model.json.ModelTransformationMode;
                    import net.minecraft.enchantment.Enchantment;
                    import net.minecraft.entity.LivingEntity;
                    import net.minecraft.item.ItemPlacementContext;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.LootManager;
                    import net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket;
                    import net.minecraft.network.packet.s2c.play.PositionFlag;
                    import net.minecraft.predicate.entity.EntityPredicate;
                    import net.minecraft.predicate.entity.LootContextPredicate;
                    import net.minecraft.registry.RegistryKeys;
                    import net.minecraft.server.network.ServerPlayNetworkHandler;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.util.math.MathHelper;
                    import net.minecraft.world.BlockView;
                    public class M2ApiDemo extends Block {
                        public M2ApiDemo(Settings settings) { super(settings); }
                        @Override
                        public boolean isTransparent(BlockState state, BlockView world, BlockPos pos) {
                            return state.isLiquid() || state.isReplaceable() || state.isTransparent(world, pos);
                        }
                        public Object check(
                            ServerPlayerEntity player,
                            LivingEntity living,
                            ItemStack stack,
                            ItemPlacementContext ctx,
                            EntitySpawnS2CPacket pkt,
                            ServerPlayNetworkHandler net,
                            LootManager loot,
                            Enchantment ench,
                            EntityPredicate pred
                        ) {
                            LootContextPredicate lp = EntityPredicate.asLootContextPredicate(pred);
                            float inv = MathHelper.inverseSqrt(4.0f);
                            double invD = MathHelper.inverseSqrt(4.0);
                            return "" + REGISTRIES + STATUS_EFFECT + RegistryKeys.SCREEN_HANDLER +
                                RegistryKeys.PROCESSOR_LIST + RegistryKeys.TEMPLATE_POOL + RegistryKeys.NOISE_PARAMETERS +
                                player.getServerWorld() + living.getProjectileType(stack) +
                                ctx.getHorizontalPlayerFacing() + pkt.getEntityType() + pkt.entityType +
                                net.getConnectionAddress() + loot.getLootTable(new Identifier("a", "b")) +
                                ench.target + lp + LootContextPredicate.EMPTY + inv + invD +
                                ModelTransformationMode.GUI + PositionFlag.X;
                        }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("settings.gradle").writeText(
            "pluginManagement { plugins { id 'fabric-loom' version '1.7.4' } }\nrootProject.name = 'm2demo'\n"
        )
        proj.resolve("gradle.properties").writeText(
            "minecraft_version=1.20.1\nyarn_mappings=1.20.1+build.10\nloader_version=0.16.10\nfabric_version=0.92.6+1.20.1\nmodmenu_version=7.2.2\n"
        )
        proj.resolve("src/main/resources/fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "demo1201",
              "version": "1.0.0",
              "depends": {
                "fabricloader": ">=0.16.10",
                "fabric-api": ">=0.83.0+1.20.1",
                "minecraft": "~1.20.1",
                "java": ">=17"
              }
            }
            """.trimIndent() + "\n"
        )
        val fn = proj.resolve("src/main/resources/data/demo1201/functions/storm.mcfunction")
        Files.createDirectories(fn.parent)
        fn.writeText("weather rain 120s\n")

        // modmenu_version is NOT referenced in build.gradle -> should NOT cause false refusal!
        val sdkCtx = fixtureSdk(
            targetModsOverride = mapOf(
                "fabricloader" to Fabric1201To1192SdkContext.ModInfo("fabricloader", "0.16.10", proj.resolve("loader.jar")),
                "fabric-api" to Fabric1201To1192SdkContext.ModInfo("fabric-api", "0.77.0+1.19.2", proj.resolve("fapi.jar")),
            ),
        )
        assertEquals(0, Fabric1201To1192GradleBuildPass(sdkCtx).apply(proj).errorCount)
        assertEquals(0, Fabric1201To1192TypedApiPass(sdkCtx).apply(proj).errorCount)
        assertEquals(0, Fabric1201To1192ValidationPass(sdkCtx).apply(proj).errorCount)

        assertTrue(proj.resolve("settings.gradle").readText().contains("1.8.13"))
        assertTrue(proj.resolve("src/main/resources/fabric.mod.json").readText().contains("\">=0.77.0\""))
        assertEquals("weather rain 120\n", fn.readText())

        val out = proj.resolve("src/main/java/com/synth/demo1201/M2ApiDemo.java").readText()
        assertTrue(out.contains("import static net.minecraft.util.registry.Registry.REGISTRIES;"), out)
        assertTrue(out.contains("import static net.minecraft.util.registry.Registry.MOB_EFFECT_KEY;"), out)
        assertTrue(out.contains("MOB_EFFECT_KEY"), out)
        assertTrue(out.contains("Registry.MENU_KEY"), out)
        assertTrue(out.contains("Registry.STRUCTURE_PROCESSOR_LIST_KEY"), out)
        assertTrue(out.contains("Registry.STRUCTURE_POOL_KEY"), out)
        assertTrue(out.contains("Registry.NOISE_KEY"), out)
        assertTrue(out.contains("public boolean isTranslucent(BlockState state, BlockView world, BlockPos pos)"), out)
        assertTrue(out.contains("state.getMaterial().isLiquid()"), out)
        assertTrue(out.contains("state.getMaterial().isReplaceable()"), out)
        assertTrue(out.contains("state.isTranslucent(world, pos)"), out)
        assertTrue(out.contains("player.getWorld()"), out)
        assertTrue(out.contains("living.getArrowType(stack)"), out)
        assertTrue(out.contains("ctx.getPlayerFacing()"), out)
        assertTrue(out.contains("pkt.getEntityTypeId()"), out)
        assertTrue(out.contains("pkt.entityTypeId"), out)
        assertTrue(out.contains("net.connection.getAddress()"), out)
        assertTrue(out.contains("loot.getTable(new Identifier(\"a\", \"b\"))"), out)
        assertTrue(out.contains("ench.type"), out)
        assertTrue(out.contains("EntityPredicate.Extended.ofLegacy(pred)"), out)
        assertTrue(out.contains("MathHelper.fastInverseSqrt(4.0f)"), out)
        assertTrue(out.contains("MathHelper.inverseSqrt(4.0)"), out)
        assertTrue(out.contains("import net.minecraft.client.render.model.json.ModelTransformation.Mode;"), out)
        assertTrue(out.contains("import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket.Flag;"), out)
    }

    @Test
    fun `refuses 1_20_1-only RegistryKeys static imports and missing target Fabric API classes`() {
        val proj = tempDir.resolve("bad-m2-refusals")
        writeProject(
            proj,
            mapOf(
                "com/synth/demo1201/BadStatic.java" to """
                    package com.synth.demo1201;
                    import static net.minecraft.registry.Registries.ITEM_GROUP;
                    import static net.minecraft.registry.RegistryKeys.DAMAGE_TYPE;
                    import net.fabricmc.fabric.api.recipe.v1.ingredient.CustomIngredient;
                    public class BadStatic {
                        public Object f() { return "" + ITEM_GROUP + DAMAGE_TYPE + CustomIngredient.class; }
                    }
                """.trimIndent(),
            ),
        )
        val table = Fabric1201To1192MappingTable(
            yarn1201To1192Class = emptyMap(),
            ambiguousClasses = emptySet(),
            yarn1201To1192Field = emptyMap(),
            unchangedFields = emptySet(),
            ambiguousFields = emptySet(),
            yarn1201To1192Method = emptyMap(),
            unchangedMethods = emptySet(),
            ambiguousMethods = emptySet(),
            sourceHierarchy = emptyMap(),
            sourceFieldTypes = emptyMap(),
            sourceMethodReturnTypes = emptyMap(),
            sourceMinecraftClasses = emptySet(),
            targetClasses = setOf("net.minecraft.util.registry.Registry"),
        )
        val ctx = Fabric1201To1192SdkContext(null, mappingTableOverride = table)
        val apiRes = Fabric1201To1192TypedApiPass(ctx).apply(proj)
        assertTrue(apiRes.refusals.any { it.reason.contains("Registries.ITEM_GROUP") }, "${apiRes.refusals}")
        assertTrue(apiRes.refusals.any { it.reason.contains("RegistryKeys.DAMAGE_TYPE") }, "${apiRes.refusals}")
        val valRes = Fabric1201To1192ValidationPass(ctx).apply(proj)
        assertTrue(valRes.refusals.any { it.ruleId == "fabric.b1201.validate-target-sdk-types" && it.reason.contains("CustomIngredient") }, "${valRes.refusals}")
        assertTrue(valRes.refusals.any { it.ruleId == "fabric.b1201.validate-no-1201-only-apis" && it.reason.contains("static import") }, "${valRes.refusals}")
    }

    @Test
    fun `generates Fabric Maven settings gradle validates Mixin targets resolves Yarn-to-Intermediary and validates mod-local events and fabric mod json bounds`() {
        // 1. Missing settings.gradle -> generated with maven.fabricmc.net for fabric-loom 1.8.13 (flushed via ValidationPass)
        val noSettings = tempDir.resolve("no-settings-1201")
        writeProject(noSettings, emptyMap())
        val noSetCtx = fixtureSdk()
        assertEquals(0, Fabric1201To1192GradleBuildPass(noSetCtx).apply(noSettings).errorCount)
        assertEquals(0, Fabric1201To1192ValidationPass(noSetCtx).apply(noSettings).errorCount)
        val genSettings = noSettings.resolve("settings.gradle")
        assertTrue(Files.isRegularFile(genSettings), "settings.gradle must be generated when absent")
        assertTrue(genSettings.readText().contains("https://maven.fabricmc.net/"), genSettings.readText())

        // 2. Mixin target validation: accepts valid 2-arg AnimalEntity.breed, refuses 1.20.1-only 3-arg AnimalEntity.breed
        val mixinProj = tempDir.resolve("mixin-validate-1201")
        writeProject(
            mixinProj,
            mapOf(
                "com/synth/demo1201/BadAnimalMixin.java" to """
                    package com.synth.demo1201;
                    import net.minecraft.entity.passive.AnimalEntity;
                    import net.minecraft.entity.passive.PassiveEntity;
                    import net.minecraft.server.world.ServerWorld;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(AnimalEntity.class)
                    public class BadAnimalMixin {
                        @Inject(method = "breed(Lnet/minecraft/server/world/ServerWorld;Lnet/minecraft/entity/passive/AnimalEntity;Lnet/minecraft/entity/passive/PassiveEntity;)V", at = @At("HEAD"))
                        private void badExplicit(ServerWorld w, AnimalEntity o, PassiveEntity b, CallbackInfo ci) {}
                        @Inject(method = "breed", at = @At("HEAD"))
                        private void badArity(ServerWorld w, AnimalEntity o, PassiveEntity b, CallbackInfo ci) {}
                        @Inject(method = "breed", at = @At("HEAD"))
                        private void okTwoArg(ServerWorld w, AnimalEntity o, CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val mixinTable = Fabric1201To1192MappingTable(
            yarn1201To1192Class = emptyMap(),
            ambiguousClasses = emptySet(),
            yarn1201To1192Field = emptyMap(),
            unchangedFields = emptySet(),
            ambiguousFields = emptySet(),
            yarn1201To1192Method = emptyMap(),
            unchangedMethods = emptySet(),
            ambiguousMethods = emptySet(),
            sourceHierarchy = emptyMap(),
            sourceFieldTypes = emptyMap(),
            sourceMethodReturnTypes = emptyMap(),
            sourceMinecraftClasses = emptySet(),
            targetClasses = setOf(
                "net.minecraft.entity.passive.AnimalEntity",
                "net.minecraft.entity.passive.PassiveEntity",
                "net.minecraft.server.world.ServerWorld",
            ),
            targetMethodDescriptors = mapOf(
                ("net.minecraft.entity.passive.AnimalEntity" to "breed") to setOf(
                    "(Lnet/minecraft/server/world/ServerWorld;Lnet/minecraft/entity/passive/AnimalEntity;)V"
                ),
            ),
        )
        val mRes = Fabric1201To1192ValidationPass(fixtureSdk(mappingTableOverride = mixinTable)).apply(mixinProj)
        assertEquals(2, mRes.refusals.count { it.ruleId == "fabric.b1201.validate-mixin-targets" }, "${mRes.refusals}")
        assertTrue(mRes.refusals.any { it.reason.contains("breed(Lnet/minecraft/server/world/ServerWorld;") }, "${mRes.refusals}")
        assertTrue(mRes.refusals.any { it.reason.contains("expects 3 target parameter(s)") }, "${mRes.refusals}")

        // 3. Primary deterministic bytecode-verified Yarn-to-Intermediary resolution (when 1.19.2 Yarn left a symbol unmapped)
        val jarsDir = tempDir.resolve("sdk-inter-primary/jars")
        Files.createDirectories(jarsDir)
        val dummySrc = jarsDir.resolve("minecraft-1.20.1-yarn.jar")
        val dummyTgt = jarsDir.resolve("minecraft-1.19.2-yarn.jar")
        val srcYarn = jarsDir.resolve("yarn-1.20.1+build.10-v2.jar")
        val tgtYarn = jarsDir.resolve("yarn-1.19.2+build.28-v2.jar")
        val cf = javassist.bytecode.ClassFile(false, "net.minecraft.structure.SimpleStructurePiece", null)
        cf.addMethod(javassist.bytecode.MethodInfo(cf.constPool, "method_41626", "()Ljava/lang/Object;"))
        val baos = java.io.ByteArrayOutputStream()
        cf.write(java.io.DataOutputStream(baos))
        fun writeZipBytes(p: Path, entries: Map<String, ByteArray>) {
            java.util.zip.ZipOutputStream(Files.newOutputStream(p)).use { zos ->
                for ((k, v) in entries) {
                    zos.putNextEntry(java.util.zip.ZipEntry(k))
                    zos.write(v)
                    zos.closeEntry()
                }
            }
        }
        writeZipBytes(dummySrc, emptyMap())
        writeZipBytes(dummyTgt, mapOf("net/minecraft/structure/SimpleStructurePiece.class" to baos.toByteArray()))
        writeZipBytes(
            srcYarn,
            mapOf("mappings/mappings.tiny" to "tiny\t2\t0\tintermediary\tnamed\nc\tnet/minecraft/class_3470\tnet/minecraft/structure/SimpleStructurePiece\n\tm\t()Ljava/lang/Object;\tmethod_41626\tgetPlacementData\n".toByteArray()),
        )
        writeZipBytes(
            tgtYarn,
            mapOf("mappings/mappings.tiny" to "tiny\t2\t0\tintermediary\tnamed\nc\tnet/minecraft/class_3470\tnet/minecraft/structure/SimpleStructurePiece\n".toByteArray()),
        )
        val interTable = Fabric1201To1192MappingTable.load(dummySrc, dummyTgt, listOf(srcYarn), listOf(tgtYarn))
        assertEquals(
            Fabric1201To1192MappingTable.MemberLookup.Renamed("method_41626"),
            interTable.lookupMethod("net.minecraft.structure.SimpleStructurePiece", "getPlacementData", 0),
        )

        // 4. Refuse 1.20.1-only LootContext.Builder.build(Identifier / null), accept LootContextType,
        //    and refuse missing target 1.19.2 Fabric API static fields (e.g. LootTableEvents.ALL_LOADED)
        val badLoot = tempDir.resolve("bad-loot-1201")
        writeProject(
            badLoot,
            mapOf(
                "com/synth/demo1201/BadLoot.java" to """
                    package com.synth.demo1201;
                    import net.fabricmc.fabric.api.loot.v2.LootTableEvents;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextType;
                    import net.minecraft.util.Identifier;
                    public class BadLoot {
                        public Object f(LootContext.Builder builder, Identifier id, LootContextType okType) {
                            Object ev = LootTableEvents.ALL_LOADED;
                            Object ok = LootTableEvents.MODIFY;
                            return "" + ev + ok + builder.build(id) + builder.build(null) + builder.build(okType);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val lootTable = Fabric1201To1192MappingTable(
            yarn1201To1192Class = emptyMap(),
            ambiguousClasses = emptySet(),
            yarn1201To1192Field = emptyMap(),
            unchangedFields = emptySet(),
            ambiguousFields = emptySet(),
            yarn1201To1192Method = emptyMap(),
            unchangedMethods = emptySet(),
            ambiguousMethods = emptySet(),
            sourceHierarchy = emptyMap(),
            sourceFieldTypes = emptyMap(),
            sourceMethodReturnTypes = emptyMap(),
            sourceMinecraftClasses = emptySet(),
            targetClasses = setOf(
                "net.fabricmc.fabric.api.loot.v2.LootTableEvents",
                "net.minecraft.loot.context.LootContext",
                "net.minecraft.loot.context.LootContext.Builder",
                "net.minecraft.loot.context.LootContextType",
                "net.minecraft.util.Identifier",
            ),
            targetFields = setOf("net.fabricmc.fabric.api.loot.v2.LootTableEvents" to "MODIFY"),
        )
        val lootCtx = fixtureSdk(mappingTableOverride = lootTable)
        val lootApiRes = Fabric1201To1192TypedApiPass(lootCtx).apply(badLoot)
        assertEquals(2, lootApiRes.refusals.count { it.reason.contains("LootContext.Builder.build(") }, "${lootApiRes.refusals}")
        assertTrue(lootApiRes.refusals.any { it.reason.contains("LootContext.Builder.build(net.minecraft.util.Identifier)") }, "${lootApiRes.refusals}")
        assertTrue(lootApiRes.refusals.any { it.reason.contains("LootContext.Builder.build(null/unknown)") }, "${lootApiRes.refusals}")
        val lootValRes = Fabric1201To1192ValidationPass(lootCtx).apply(badLoot)
        assertTrue(lootValRes.refusals.any { it.ruleId == "fabric.b1201.validate-target-sdk-types" && it.reason.contains("LootTableEvents.ALL_LOADED") }, "${lootValRes.refusals}")
        assertFalse(lootValRes.refusals.any { it.reason.contains("LootTableEvents.MODIFY") }, "${lootValRes.refusals}")

        // 5. Mod-local Fabric Event<T> untyped lambda parameter resolution: refuses LootContext.Builder.build(Identifier)
        //    and rewrites ServerPlayerEntity.getServerWorld() -> getWorld() inside mod-local event callbacks
        val badEvProj = tempDir.resolve("mod-local-event-bad-1201")
        writeProject(
            badEvProj,
            mapOf(
                "com/synth/demo1201/CustomDropEvent.java" to """
                    package com.synth.demo1201;
                    import net.fabricmc.fabric.api.event.Event;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.util.Identifier;
                    public interface CustomDropEvent {
                        Event<CustomDropEvent> EVENT = null;
                        boolean onDrop(Identifier id, LootContext.Builder builder);
                    }
                """.trimIndent(),
                "com/synth/demo1201/CustomDropListener.java" to """
                    package com.synth.demo1201;
                    public class CustomDropListener {
                        public void init() {
                            CustomDropEvent.EVENT.register((id, builder) -> {
                                builder.build(id);
                                return true;
                            });
                        }
                    }
                """.trimIndent(),
            ),
        )
        val badEvRes = Fabric1201To1192TypedApiPass(fixtureSdk(mappingTableOverride = lootTable)).apply(badEvProj)
        assertTrue(badEvRes.refusals.any { it.reason.contains("LootContext.Builder.build(net.minecraft.util.Identifier)") }, "${badEvRes.refusals}")

        val okEvProj = tempDir.resolve("mod-local-event-ok-1201")
        writeProject(
            okEvProj,
            mapOf(
                "com/synth/demo1201/CustomPlayerEvent.java" to """
                    package com.synth.demo1201;
                    import net.fabricmc.fabric.api.event.Event;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    public interface CustomPlayerEvent {
                        Event<CustomPlayerEvent> EVENT = null;
                        void onTick(ServerPlayerEntity player);
                    }
                """.trimIndent(),
                "com/synth/demo1201/CustomPlayerListener.java" to """
                    package com.synth.demo1201;
                    public class CustomPlayerListener {
                        public void init() {
                            CustomPlayerEvent.EVENT.register((player) -> {
                                player.getServerWorld();
                            });
                        }
                    }
                """.trimIndent(),
            ),
        )
        val okEvCtx = fixtureSdk()
        assertEquals(0, Fabric1201To1192TypedApiPass(okEvCtx).apply(okEvProj).errorCount)
        assertEquals(0, Fabric1201To1192ValidationPass(okEvCtx).apply(okEvProj).errorCount)
        val playerListenerOut = okEvProj.resolve("src/main/java/com/synth/demo1201/CustomPlayerListener.java").readText()
        assertTrue(playerListenerOut.contains("player.getWorld();"), playerListenerOut)

        // 6. fabric.mod.json depends.minecraft fails closed on non-1.20.1 / non-1.19.2 constraints (e.g. ~1.21, ~1.20.4)
        val badMcFmj = tempDir.resolve("bad-mc-fmj")
        writeProject(badMcFmj, emptyMap())
        badMcFmj.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.15","minecraft":"~1.21","java":">=17"}}"""
        )
        val badFmjRes = Fabric1201To1192GradleBuildPass(fixtureSdk()).apply(badMcFmj)
        assertTrue(badFmjRes.refusals.any { it.ruleId == "fabric.b1201.fabric-mod-json" && it.reason.contains("~1.21") }, "${badFmjRes.refusals}")

        val okRangeFmj = tempDir.resolve("ok-range-fmj")
        writeProject(okRangeFmj, emptyMap())
        okRangeFmj.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.15","minecraft":">=1.19.2","java":">=17"}}"""
        )
        val okFmjCtx = fixtureSdk()
        val okFmjRes = Fabric1201To1192GradleBuildPass(okFmjCtx).apply(okRangeFmj)
        assertEquals(0, okFmjRes.refusals.size, "${okFmjRes.refusals}")
        assertEquals(0, Fabric1201To1192ValidationPass(okFmjCtx).apply(okRangeFmj).refusals.size)
        assertTrue(okRangeFmj.resolve("src/main/resources/fabric.mod.json").readText().contains(">=1.19.2"))
    }

    @Test
    fun `enforces atomic staged writes across all passes and never writes on analyze or any refusal`() {
        // 1. Within-pass refusal in GradleBuildPass leaves gradle.properties untouched on disk
        val withinGradle = tempDir.resolve("atomic-within-gradle")
        writeProject(withinGradle, emptyMap())
        val origProps = withinGradle.resolve("gradle.properties").readText()
        withinGradle.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.15","minecraft":"~1.21","java":">=17"}}"""
        )
        val ctx1 = fixtureSdk()
        assertTrue(Fabric1201To1192GradleBuildPass(ctx1).apply(withinGradle).refusals.isNotEmpty())
        assertTrue(ctx1.hasPriorRefusal)
        Fabric1201To1192ValidationPass(ctx1).apply(withinGradle)
        assertEquals(origProps, withinGradle.resolve("gradle.properties").readText(), "Within-pass Gradle refusal must not mutate gradle.properties")

        // 2. Cross-pass refusal in TypedApiPass aborts GradleBuildPass + clean Java file writes
        val crossTyped = tempDir.resolve("atomic-cross-typed")
        writeProject(
            crossTyped,
            mapOf(
                "com/synth/demo1201/CleanMod.java" to """
                    package com.synth.demo1201;
                    import net.minecraft.registry.Registries;
                    public class CleanMod { public Object f() { return Registries.ITEM; } }
                """.trimIndent(),
                "com/synth/demo1201/BadMod.java" to """
                    package com.synth.demo1201;
                    import net.minecraft.client.gui.DrawContext;
                    public class BadMod { public void render(DrawContext dc) {} }
                """.trimIndent(),
            ),
        )
        val origCrossProps = crossTyped.resolve("gradle.properties").readText()
        val origCleanJava = crossTyped.resolve("src/main/java/com/synth/demo1201/CleanMod.java").readText()
        val ctx2 = fixtureSdk()
        assertEquals(0, Fabric1201To1192GradleBuildPass(ctx2).apply(crossTyped).refusals.size)
        assertTrue(Fabric1201To1192TypedApiPass(ctx2).apply(crossTyped).refusals.isNotEmpty())
        Fabric1201To1192ValidationPass(ctx2).apply(crossTyped)
        assertEquals(origCrossProps, crossTyped.resolve("gradle.properties").readText(), "Cross-pass TypedApi refusal must abort Gradle writes")
        assertEquals(origCleanJava, crossTyped.resolve("src/main/java/com/synth/demo1201/CleanMod.java").readText(), "Cross-pass TypedApi refusal must abort clean sibling Java writes")

        // 3. Cross-pass refusal in ValidationPass aborts GradleBuildPass + TypedApiPass writes
        val crossVal = tempDir.resolve("atomic-cross-val")
        writeProject(
            crossVal,
            mapOf(
                "com/synth/demo1201/CleanMod.java" to """
                    package com.synth.demo1201;
                    import net.minecraft.registry.Registries;
                    public class CleanMod { public Object f() { return Registries.ITEM; } }
                """.trimIndent(),
                "com/synth/demo1201/MissingType.java" to """
                    package com.synth.demo1201;
                    import net.minecraft.server.world.*;
                    public class MissingType { ChunkLevelType lvl; }
                """.trimIndent(),
            ),
        )
        val valTable = Fabric1201To1192MappingTable(
            yarn1201To1192Class = emptyMap(),
            ambiguousClasses = emptySet(),
            yarn1201To1192Field = emptyMap(),
            unchangedFields = emptySet(),
            ambiguousFields = emptySet(),
            yarn1201To1192Method = emptyMap(),
            unchangedMethods = emptySet(),
            ambiguousMethods = emptySet(),
            sourceHierarchy = emptyMap(),
            sourceFieldTypes = emptyMap(),
            sourceMethodReturnTypes = emptyMap(),
            sourceMinecraftClasses = setOf("net.minecraft.server.world.ChunkLevelType"),
            targetClasses = setOf("net.minecraft.util.registry.Registry"),
        )
        val origValProps = crossVal.resolve("gradle.properties").readText()
        val origValClean = crossVal.resolve("src/main/java/com/synth/demo1201/CleanMod.java").readText()
        val ctx3 = fixtureSdk(mappingTableOverride = valTable)
        assertEquals(0, Fabric1201To1192GradleBuildPass(ctx3).apply(crossVal).refusals.size)
        assertEquals(0, Fabric1201To1192TypedApiPass(ctx3).apply(crossVal).refusals.size)
        val v3Res = Fabric1201To1192ValidationPass(ctx3).apply(crossVal)
        assertTrue(v3Res.refusals.any { it.ruleId == "fabric.b1201.validate-target-sdk-types" && it.reason.contains("ChunkLevelType") }, "${v3Res.refusals}")
        assertEquals(origValProps, crossVal.resolve("gradle.properties").readText(), "Validation refusal must abort Gradle writes")
        assertEquals(origValClean, crossVal.resolve("src/main/java/com/synth/demo1201/CleanMod.java").readText(), "Validation refusal must abort TypedApi writes")

        // 4. analyze() never modifies disk even on a 100% clean project
        val dryProj = tempDir.resolve("atomic-analyze-readonly")
        writeProject(
            dryProj,
            mapOf(
                "com/synth/demo1201/CleanMod.java" to """
                    package com.synth.demo1201;
                    import net.minecraft.registry.Registries;
                    public class CleanMod { public Object f() { return Registries.ITEM; } }
                """.trimIndent(),
            ),
        )
        val origDryProps = dryProj.resolve("gradle.properties").readText()
        val origDryJava = dryProj.resolve("src/main/java/com/synth/demo1201/CleanMod.java").readText()
        val ctx4 = fixtureSdk()
        assertEquals(0, Fabric1201To1192GradleBuildPass(ctx4).analyze(dryProj).errorCount)
        assertEquals(0, Fabric1201To1192TypedApiPass(ctx4).analyze(dryProj).errorCount)
        assertEquals(0, Fabric1201To1192ValidationPass(ctx4).analyze(dryProj).errorCount)
        assertEquals(origDryProps, dryProj.resolve("gradle.properties").readText())
        assertEquals(origDryJava, dryProj.resolve("src/main/java/com/synth/demo1201/CleanMod.java").readText())
    }

    @Test
    fun `validates multi-target Mixins Overwrite arity Accessor Shadow MixinExtras At targets wildcard SDK types and external deps`() {
        // 1. Mixin soundness: multi-target, @Overwrite arity, @Accessor, @Shadow, MixinExtras, @At(INVOKE/FIELD)
        val mixinSound = tempDir.resolve("mixin-soundness-1201")
        writeProject(
            mixinSound,
            mapOf(
                "com/synth/demo1201/MultiTargetBadMixin.java" to """
                    package com.synth.demo1201;
                    import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
                    import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
                    import net.minecraft.entity.passive.AnimalEntity;
                    import net.minecraft.entity.passive.WolfEntity;
                    import net.minecraft.server.world.ServerWorld;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Overwrite;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin({AnimalEntity.class, WolfEntity.class})
                    public abstract class MultiTargetBadMixin {
                        @Shadow private int loveTicks;
                        @Shadow private int missingShadowField;
                        @Shadow public abstract void breed(ServerWorld w, AnimalEntity o);
                        @Shadow public abstract void missingShadowMethod(int x);
                        @Accessor("loveTicks") public abstract int getOkLove();
                        @Accessor("missingAccessorField") public abstract int getBadAcc();
                        @Accessor public abstract int getMissingImplicitField();
                        @Overwrite public void tick(int wrongArity) {}
                        @WrapOperation(method = "onlyOnAnimal", at = @At(value = "INVOKE", target = "Lnet/minecraft/entity/passive/AnimalEntity;breed(Lnet/minecraft/server/world/ServerWorld;Lnet/minecraft/entity/passive/AnimalEntity;Lnet/minecraft/entity/passive/PassiveEntity;)V"))
                        private void badWrap() {}
                        @ModifyExpressionValue(method = "tick", at = @At(value = "FIELD", target = "Lnet/minecraft/entity/passive/AnimalEntity;loveTicks:J"))
                        private long badFieldDesc() { return 0L; }
                        @Inject(method = "tick", at = @At(value = "FIELD", target = "Lnet/minecraft/entity/passive/AnimalEntity;missingAtField:I"))
                        private void badAtField(CallbackInfo ci) {}
                        @Inject(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/entity/passive/AnimalEntity;breed(Lnet/minecraft/server/world/ServerWorld;Lnet/minecraft/entity/passive/AnimalEntity;)V"))
                        private void okAtInvoke(CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val soundTable = Fabric1201To1192MappingTable(
            yarn1201To1192Class = emptyMap(),
            ambiguousClasses = emptySet(),
            yarn1201To1192Field = emptyMap(),
            unchangedFields = emptySet(),
            ambiguousFields = emptySet(),
            yarn1201To1192Method = emptyMap(),
            unchangedMethods = emptySet(),
            ambiguousMethods = emptySet(),
            sourceHierarchy = emptyMap(),
            sourceFieldTypes = emptyMap(),
            sourceMethodReturnTypes = emptyMap(),
            sourceMinecraftClasses = emptySet(),
            targetClasses = setOf(
                "net.minecraft.entity.passive.AnimalEntity",
                "net.minecraft.entity.passive.WolfEntity",
                "net.minecraft.server.world.ServerWorld",
            ),
            targetMethodDescriptors = mapOf(
                ("net.minecraft.entity.passive.AnimalEntity" to "tick") to setOf("()V"),
                ("net.minecraft.entity.passive.WolfEntity" to "tick") to setOf("()V"),
                ("net.minecraft.entity.passive.AnimalEntity" to "breed") to setOf("(Lnet/minecraft/server/world/ServerWorld;Lnet/minecraft/entity/passive/AnimalEntity;)V"),
                ("net.minecraft.entity.passive.AnimalEntity" to "onlyOnAnimal") to setOf("()V"),
            ),
            targetFields = setOf(
                "net.minecraft.entity.passive.AnimalEntity" to "loveTicks",
            ),
            targetHierarchy = mapOf(
                "net.minecraft.entity.passive.WolfEntity" to setOf("net.minecraft.entity.passive.AnimalEntity"),
            ),
            targetFieldDescriptors = mapOf(
                ("net.minecraft.entity.passive.AnimalEntity" to "loveTicks") to "I",
            ),
        )
        val soundRes = Fabric1201To1192ValidationPass(fixtureSdk(mappingTableOverride = soundTable)).apply(mixinSound)
        val reasons = soundRes.refusals.map { it.reason }
        assertTrue(reasons.any { it.contains("@Shadow field") && it.contains("missingShadowField") }, "$reasons")
        assertTrue(reasons.any { it.contains("@Shadow method") && it.contains("missingShadowMethod") }, "$reasons")
        assertTrue(reasons.any { it.contains("@Accessor field") && it.contains("missingAccessorField") }, "$reasons")
        assertTrue(reasons.any { it.contains("@Accessor field") && it.contains("missingImplicitField") }, "$reasons")
        assertTrue(reasons.any { it.contains("@Overwrite method 'tick'") && it.contains("1 parameter(s)") }, "$reasons")
        assertTrue(reasons.any { it.contains("@WrapOperation target method 'net.minecraft.entity.passive.WolfEntity.onlyOnAnimal'") }, "$reasons")
        assertTrue(reasons.any { it.contains("@At(INVOKE) target 'net.minecraft.entity.passive.AnimalEntity.breed") }, "$reasons")
        assertTrue(reasons.any { it.contains("@At(FIELD) target 'net.minecraft.entity.passive.AnimalEntity.loveTicks:J'") }, "$reasons")
        assertTrue(reasons.any { it.contains("@At(FIELD) target field 'net.minecraft.entity.passive.AnimalEntity.missingAtField'") }, "$reasons")
        // Valid inherited @Shadow loveTicks / breed and valid @At(INVOKE) 2-arg breed must NOT be refused
        assertFalse(reasons.any { it.contains("loveTicks'") || it.contains("@Accessor field 'net.minecraft.entity.passive.AnimalEntity.loveTicks'") }, "$reasons")
        assertFalse(reasons.any { it.contains("breed(Lnet/minecraft/server/world/ServerWorld;Lnet/minecraft/entity/passive/AnimalEntity;)V'") }, "$reasons")

        // 2. Wildcard import bypass prevention: net.minecraft.server.world.* + ChunkLevelType & ChunkLevels.FULL
        val wildProj = tempDir.resolve("wildcard-sdk-bypass")
        writeProject(
            wildProj,
            mapOf(
                "com/synth/demo1201/WildUse.java" to """
                    package com.synth.demo1201;
                    import net.minecraft.server.world.*;
                    public class WildUse {
                        public Object f(ChunkLevelType t, ServerWorld ok) {
                            return "" + t + ok + ChunkLevels.FULL;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val wildTable = Fabric1201To1192MappingTable(
            yarn1201To1192Class = emptyMap(),
            ambiguousClasses = emptySet(),
            yarn1201To1192Field = emptyMap(),
            unchangedFields = emptySet(),
            ambiguousFields = emptySet(),
            yarn1201To1192Method = emptyMap(),
            unchangedMethods = emptySet(),
            ambiguousMethods = emptySet(),
            sourceHierarchy = emptyMap(),
            sourceFieldTypes = emptyMap(),
            sourceMethodReturnTypes = emptyMap(),
            sourceMinecraftClasses = setOf(
                "net.minecraft.server.world.ChunkLevelType",
                "net.minecraft.server.world.ChunkLevels",
                "net.minecraft.server.world.ServerWorld",
            ),
            targetClasses = setOf("net.minecraft.server.world.ServerWorld"),
        )
        val wildRes = Fabric1201To1192ValidationPass(fixtureSdk(mappingTableOverride = wildTable)).apply(wildProj)
        assertTrue(wildRes.refusals.any { it.ruleId == "fabric.b1201.validate-target-sdk-types" && it.reason.contains("ChunkLevelType") }, "${wildRes.refusals}")
        assertTrue(wildRes.refusals.any { it.ruleId == "fabric.b1201.validate-target-sdk-types" && it.reason.contains("ChunkLevels") }, "${wildRes.refusals}")
        assertFalse(wildRes.refusals.any { it.reason.contains("ServerWorld") }, "${wildRes.refusals}")

        // 3. Unmapped external modImplementation/modApi/include dependencies refused when SDK lock is active; SDK-backed accepted
        val extDeps = tempDir.resolve("unmapped-ext-deps")
        writeProject(extDeps, emptyMap())
        extDeps.resolve("build.gradle").writeText(
            """
            plugins { id 'fabric-loom' version '1.8.13' }
            dependencies {
                minecraft "com.mojang:minecraft:1.20.1"
                mappings "net.fabricmc:yarn:1.20.1+build.10:v2"
                modImplementation "net.fabricmc:fabric-loader:0.16.10"
                modImplementation "net.fabricmc.fabric-api:fabric-api:0.92.6+1.20.1"
                modImplementation "io.wispforest:owo-lib:0.11.2+1.20"
                modApi "curse.maven:foo-123:456"
                include "eu.pb4:placeholder-api:2.1.3+1.20.1"
                include(api(annotationProcessor "com.github.bawnorton.mixinsquared:mixinsquared-fabric:0.1.1"))
            }
            """.trimIndent() + "\n"
        )
        val extCtx = fixtureSdk(
            targetModsOverride = mapOf(
                "fabricloader" to Fabric1201To1192SdkContext.ModInfo("fabricloader", "0.16.10", extDeps.resolve("fabric-loader-0.16.10.jar")),
                "fabric-api" to Fabric1201To1192SdkContext.ModInfo("fabric-api", "0.77.0+1.19.2", extDeps.resolve("fabric-api-0.77.0+1.19.2.jar")),
                "mixinsquared" to Fabric1201To1192SdkContext.ModInfo("mixinsquared", "0.1.1", extDeps.resolve("mixinsquared-fabric-0.1.1.jar")),
            ),
        )
        val extRes = Fabric1201To1192GradleBuildPass(extCtx).apply(extDeps)
        val extReasons = extRes.refusals.map { it.reason }
        assertTrue(extReasons.any { it.contains("io.wispforest:owo-lib:0.11.2+1.20") }, "$extReasons")
        assertTrue(extReasons.any { it.contains("curse.maven:foo-123:456") }, "$extReasons")
        assertTrue(extReasons.any { it.contains("eu.pb4:placeholder-api:2.1.3+1.20.1") }, "$extReasons")
        assertFalse(extReasons.any { it.contains("mixinsquared-fabric") }, "$extReasons")

        // 4. Inner-class Mixin descriptor remapping preserves '$' even when both dot and '$' names exist in targetClasses
        val innerTable = Fabric1201To1192MappingTable(
            yarn1201To1192Class = mapOf("net.minecraft.registry.tag.TagEntry.ValueGetter" to "net.minecraft.tag.TagEntry.ValueGetter"),
            ambiguousClasses = emptySet(),
            yarn1201To1192Field = emptyMap(),
            unchangedFields = emptySet(),
            ambiguousFields = emptySet(),
            yarn1201To1192Method = emptyMap(),
            unchangedMethods = emptySet(),
            ambiguousMethods = emptySet(),
            sourceHierarchy = emptyMap(),
            sourceFieldTypes = emptyMap(),
            sourceMethodReturnTypes = emptyMap(),
            sourceMinecraftClasses = emptySet(),
            targetClasses = setOf(
                "net.minecraft.tag.TagEntry\$ValueGetter",
                "net.minecraft.tag.TagEntry.ValueGetter",
            ),
        )
        assertEquals(
            "resolveAll(Lnet/minecraft/tag/TagEntry\$ValueGetter;Ljava/util/List;)V",
            innerTable.remapDescriptorString("resolveAll(Lnet/minecraft/registry/tag/TagEntry\$ValueGetter;Ljava/util/List;)V"),
        )
    }

    @Test
    fun `backports synthetic Mixin PlayerEntity super ctor refuses non-Mixin PlayerEntity subclass and legacy Loom 0_x shadow DSL`() {
        // 1. Positive: @Mixin extending PlayerEntity with 4-arg dummy super(...) -> 5-arg super(..., null)
        val mixinPlayer = tempDir.resolve("mixin-player-ctor-1201")
        writeProject(
            mixinPlayer,
            mapOf(
                "com/synth/demo1201/ServerPlayerMixin.java" to """
                    package com.synth.demo1201;
                    import com.mojang.authlib.GameProfile;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(ServerPlayerEntity.class)
                    public abstract class ServerPlayerMixin extends PlayerEntity {
                        public ServerPlayerMixin(World world, BlockPos pos, float yaw, GameProfile profile) {
                            super(world, pos, yaw, profile);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val okCtx = fixtureSdk()
        assertEquals(0, Fabric1201To1192GradleBuildPass(okCtx).apply(mixinPlayer).refusals.size)
        assertEquals(0, Fabric1201To1192TypedApiPass(okCtx).apply(mixinPlayer).refusals.size)
        assertEquals(0, Fabric1201To1192ValidationPass(okCtx).apply(mixinPlayer).refusals.size)
        val outMixin = mixinPlayer.resolve("src/main/java/com/synth/demo1201/ServerPlayerMixin.java").readText()
        assertTrue(outMixin.contains("super(world, pos, yaw, profile, null);"), outMixin)

        // 2. Negative: non-Mixin PlayerEntity subclass 4-arg super(...) -> explicit refusal + zero disk writes
        val livePlayer = tempDir.resolve("live-player-ctor-1201")
        writeProject(
            livePlayer,
            mapOf(
                "com/synth/demo1201/CustomPlayer.java" to """
                    package com.synth.demo1201;
                    import com.mojang.authlib.GameProfile;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    public abstract class CustomPlayer extends PlayerEntity {
                        public CustomPlayer(World world, BlockPos pos, float yaw, GameProfile profile) {
                            super(world, pos, yaw, profile);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val origProps = livePlayer.resolve("gradle.properties").readText()
        val badCtx = fixtureSdk()
        assertEquals(0, Fabric1201To1192GradleBuildPass(badCtx).apply(livePlayer).refusals.size)
        val badRes = Fabric1201To1192TypedApiPass(badCtx).apply(livePlayer)
        assertTrue(badRes.refusals.any { it.reason.contains("Non-Mixin PlayerEntity subclass") }, "${badRes.refusals}")
        Fabric1201To1192ValidationPass(badCtx).apply(livePlayer)
        assertEquals(origProps, livePlayer.resolve("gradle.properties").readText())

        // 3. Negative: legacy Gradle 7 Shadow 7.1.2 + Loom 0.x prepareRemapJar -> explicit UNSUPPORTED_LOADER_API refusal
        val legacyGradle = tempDir.resolve("legacy-loom0-shadow7")
        writeProject(legacyGradle, emptyMap())
        legacyGradle.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '0.12-SNAPSHOT'
                id 'com.github.johnrengelman.shadow' version '7.1.2'
            }
            dependencies {
                minecraft "com.mojang:minecraft:1.20.1"
                mappings "net.fabricmc:yarn:1.20.1+build.10:v2"
            }
            prepareRemapJar { dependsOn(shadowJar) }
            """.trimIndent() + "\n"
        )
        val legacyRes = Fabric1201To1192GradleBuildPass(fixtureSdk()).apply(legacyGradle)
        assertTrue(legacyRes.refusals.any { it.ruleId == "fabric.b1201.loom-plugin" && it.reason.contains("Shadow plugin '7.1.2'") }, "${legacyRes.refusals}")
        assertTrue(legacyRes.refusals.any { it.ruleId == "fabric.b1201.loom-plugin" && it.reason.contains("prepareRemapJar") }, "${legacyRes.refusals}")
    }

    @Test
    fun `rewrites Gradle DSL strictly within valid blocks preserving comments strings escapes and non-DSL expressions`() {
        // 1. Groovy build.gradle: exact ChatGPT counterexamples + block comments + single/double/triple-quoted strings + repositories/ext/tasks
        val groovyProj = tempDir.resolve("gradle-dsl-groovy-scope")
        writeProject(groovyProj, emptyMap())
        val groovyBuild = """
            // id 'fabric-loom' version '0.11.0'
            /* id 'fabric-loom' version '0.10.0' */
            /*
            plugins {
                id 'fabric-loom' version '0.9.0'
                id 'com.github.johnrengelman.shadow' version '7.1.2'
            }
            */
            plugins {
                // id 'fabric-loom' version '0.11.1'
                /* id 'fabric-loom' version '0.10.1' */
                id 'fabric-loom' version '1.0.1'
                id 'maven-publish'
            }
            def message = id 'fabric-loom' version '0.12.1'
            def singleEsc = 'escaped \' id \'fabric-loom\' version \'0.8.0\' \''
            def doubleEsc = "escaped \" id 'fabric-loom' version '0.7.0' \" \\"
            def tripleSingle = '''
                plugins { id 'fabric-loom' version '0.6.0' }
                com.mojang:minecraft:1.20.1
                JavaVersion.VERSION_21
            '''
            def tripleDouble = ${"\"\"\""}
                plugins { id 'fabric-loom' version '0.5.0' }
                net.fabricmc:yarn:1.20.1+build.10:v2
                options.release = 21
            ${"\"\"\""}
            ext {
                noteMc = "com.mojang:minecraft:1.20.1"
                noteModrinth = "maven.modrinth:fake:1.0.0"
                noteJava = "JavaVersion.VERSION_21"
            }
            repositories {
                // maven.modrinth:commented:1.0.0
                maven { url = 'https://example.invalid/com.mojang:minecraft:1.20.1' }
            }
            // mappings loom.officialMojangMappings()
            // prepareRemapJar
            // JavaVersion.VERSION_21
            /* options.release = 21 */
            java {
                sourceCompatibility = JavaVersion.VERSION_21
            }
            dependencies {
                // modImplementation "maven.modrinth:commented-dep:1.0.0"
                /* modImplementation "io.wispforest:commented-owo:0.11.2" */
                minecraft "com.mojang:minecraft:1.20.1"
                mappings "net.fabricmc:yarn:1.20.1+build.10:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
        """.trimIndent() + "\n"
        groovyProj.resolve("build.gradle").writeText(groovyBuild)
        groovyProj.resolve("settings.gradle").writeText(
            """
            // id 'fabric-loom' version '0.11.0'
            // maven { url = 'https://maven.fabricmc.net/' }
            pluginManagement {
                plugins {
                    id 'fabric-loom' version '1.3.0'
                }
            }
            def sMsg = id 'fabric-loom' version '0.12.1'
            rootProject.name = 'dsl-scope'
            """.trimIndent() + "\n"
        )
        val groovyCtx = fixtureSdk(
            targetModsOverride = mapOf(
                "fabricloader" to Fabric1201To1192SdkContext.ModInfo("fabricloader", "0.16.10", groovyProj.resolve("loader.jar")),
                "fabric-api" to Fabric1201To1192SdkContext.ModInfo("fabric-api", "0.77.0+1.19.2", groovyProj.resolve("fapi.jar")),
            ),
        )
        val gBuildRes = Fabric1201To1192GradleBuildPass(groovyCtx).apply(groovyProj)
        assertEquals(0, gBuildRes.refusals.size, "Comments/strings/ext must never cause false refusals: ${gBuildRes.refusals}")
        assertEquals(0, Fabric1201To1192ValidationPass(groovyCtx).apply(groovyProj).refusals.size)

        val outBuild = groovyProj.resolve("build.gradle").readText()
        // Positive: ONLY real declarations inside plugins {} / dependencies {} / code were rewritten
        assertTrue(outBuild.contains("id 'fabric-loom' version '1.8.13'"), outBuild)
        assertTrue(outBuild.contains("sourceCompatibility = JavaVersion.VERSION_17"), outBuild)
        assertTrue(outBuild.contains("""minecraft "com.mojang:minecraft:1.19.2""""), outBuild)
        assertTrue(outBuild.contains("""mappings "net.fabricmc:yarn:1.19.2+build.28:v2""""), outBuild)
        // Negative: ALL comments, strings, escapes, triple-quoted strings, ext, repositories, and non-plugins expressions preserved verbatim
        assertTrue(outBuild.contains("// id 'fabric-loom' version '0.11.0'"), outBuild)
        assertTrue(outBuild.contains("// id 'fabric-loom' version '0.11.1'"), outBuild)
        assertTrue(outBuild.contains("/* id 'fabric-loom' version '0.10.1' */"), outBuild)
        assertTrue(outBuild.contains("/* id 'fabric-loom' version '0.10.0' */"), outBuild)
        assertTrue(outBuild.contains("id 'fabric-loom' version '0.9.0'"), outBuild)
        assertTrue(outBuild.contains("def message = id 'fabric-loom' version '0.12.1'"), outBuild)
        assertTrue(outBuild.contains("id \\'fabric-loom\\' version \\'0.8.0\\'"), outBuild)
        assertTrue(outBuild.contains("id 'fabric-loom' version '0.7.0'"), outBuild)
        assertTrue(outBuild.contains("plugins { id 'fabric-loom' version '0.6.0' }"), outBuild)
        assertTrue(outBuild.contains("plugins { id 'fabric-loom' version '0.5.0' }"), outBuild)
        assertTrue(outBuild.contains("""noteMc = "com.mojang:minecraft:1.20.1""""), outBuild)
        assertTrue(outBuild.contains("""noteModrinth = "maven.modrinth:fake:1.0.0""""), outBuild)
        assertTrue(outBuild.contains("""noteJava = "JavaVersion.VERSION_21""""), outBuild)
        assertTrue(outBuild.contains("url = 'https://example.invalid/com.mojang:minecraft:1.20.1'"), outBuild)
        assertTrue(outBuild.contains("// JavaVersion.VERSION_21"), outBuild)
        assertTrue(outBuild.contains("/* options.release = 21 */"), outBuild)
        assertTrue(outBuild.contains("options.release = 21"), outBuild)

        val outSettings = groovyProj.resolve("settings.gradle").readText()
        assertTrue(outSettings.contains("id 'fabric-loom' version '1.8.13'"), outSettings)
        assertTrue(outSettings.contains("https://maven.fabricmc.net/"), outSettings)
        assertEquals(1, Regex("""\bpluginManagement\s*\{""").findAll(outSettings).count(), "Must insert repositories inside existing pluginManagement, never duplicate it: $outSettings")
        assertTrue(outSettings.contains("// id 'fabric-loom' version '0.11.0'"), outSettings)
        assertTrue(outSettings.contains("def sMsg = id 'fabric-loom' version '0.12.1'"), outSettings)

        // 2. Kotlin DSL build.gradle.kts: nested /* /* */ */ block comments, raw """...""" strings, apply false preserved
        val ktsProj = tempDir.resolve("gradle-dsl-kts-scope")
        writeProject(ktsProj, emptyMap())
        Files.delete(ktsProj.resolve("build.gradle"))
        ktsProj.resolve("build.gradle.kts").writeText(
            """
            // id("fabric-loom") version "0.11.0"
            /* outer /* inner */ id("fabric-loom") version "0.10.0" */
            plugins {
                id("net.fabricmc.fabric-loom") version "1.0.1" apply false
                `maven-publish`
            }
            val msg = "id(\"fabric-loom\") version \"0.12.1\""
            val raw = ${"\"\"\""}
                plugins { id("fabric-loom") version "0.9.0" }
            ${"\"\"\""}
            dependencies {
                minecraft("com.mojang:minecraft:1.20.1")
                mappings("net.fabricmc:yarn:1.20.1+build.10:v2")
                modImplementation("net.fabricmc:fabric-loader:${'$'}{project.property("loader_version")}")
            }
            """.trimIndent() + "\n"
        )
        val ktsCtx = fixtureSdk()
        assertEquals(0, Fabric1201To1192GradleBuildPass(ktsCtx).apply(ktsProj).refusals.size)
        assertEquals(0, Fabric1201To1192ValidationPass(ktsCtx).apply(ktsProj).refusals.size)
        val outKts = ktsProj.resolve("build.gradle.kts").readText()
        assertTrue(outKts.contains("""id("fabric-loom") version "1.8.13" apply false"""), outKts)
        assertTrue(outKts.contains("""// id("fabric-loom") version "0.11.0""""), outKts)
        assertTrue(outKts.contains("""/* outer /* inner */ id("fabric-loom") version "0.10.0" */"""), outKts)
        assertTrue(outKts.contains("""val msg = "id(\"fabric-loom\") version \"0.12.1\"" """.trim()), outKts)
        assertTrue(outKts.contains("""plugins { id("fabric-loom") version "0.9.0" }"""), outKts)
        assertTrue(outKts.contains("""minecraft("com.mojang:minecraft:1.19.2")"""), outKts)
        assertTrue(outKts.contains("""mappings("net.fabricmc:yarn:1.19.2+build.28:v2")"""), outKts)

        // 3. Negative: build.gradle with ONLY def message = id 'fabric-loom' version '0.12.1' and comment (no plugins block) -> untouched!
        val noPluginsProj = tempDir.resolve("gradle-dsl-no-plugins-block")
        writeProject(noPluginsProj, emptyMap())
        val noPluginsBuild = """
            def message = id 'fabric-loom' version '0.12.1'
            // id 'fabric-loom' version '0.11.0'
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
            }
        """.trimIndent() + "\n"
        noPluginsProj.resolve("build.gradle").writeText(noPluginsBuild)
        val npCtx = fixtureSdk()
        assertEquals(0, Fabric1201To1192GradleBuildPass(npCtx).apply(noPluginsProj).refusals.size)
        assertEquals(0, Fabric1201To1192ValidationPass(npCtx).apply(noPluginsProj).refusals.size)
        assertEquals(noPluginsBuild, noPluginsProj.resolve("build.gradle").readText())
    }

    @Test
    fun `backports Mixin Shadow methods unused PositionUpdater Inject DamageSource msgId Loom 1_9 datagen and refuses wildcard Settings create MixinExtras expression DamageSource getType and unbacked fmj depends`() {
        // 1. Positive: @Shadow ServerPlayerEntity.getServerWorld() -> getWorld(), unused Entity.PositionUpdater @Inject inverse,
        //    DamageSource.getType().msgId() -> getName(), and fabricApi { configureDataGeneration { client = true } } -> configureDataGeneration()
        val okProj = tempDir.resolve("m9-positive-rules")
        writeProject(
            okProj,
            mapOf(
                "com/synth/demo1201/ServerPlayerShadowMixin.java" to """
                    package com.synth.demo1201;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.server.world.ServerWorld;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(ServerPlayerEntity.class)
                    public abstract class ServerPlayerShadowMixin {
                        @Shadow public abstract ServerWorld getServerWorld();
                        public ServerWorld helper() { return this.getServerWorld(); }
                    }
                """.trimIndent(),
                "com/synth/demo1201/HorseRideMixin.java" to """
                    package com.synth.demo1201;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.passive.AbstractHorseEntity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(AbstractHorseEntity.class)
                    public abstract class HorseRideMixin {
                        @Inject(method = "updatePassengerPosition(Lnet/minecraft/entity/Entity;Lnet/minecraft/entity/Entity${'$'}PositionUpdater;)V", at = @At("TAIL"))
                        private void onPos(Entity passenger, Entity.PositionUpdater unusedUpdater, CallbackInfo ci) {
                            passenger.setPosition(0, 0, 0);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo1201/AnvilCheck.java" to """
                    package com.synth.demo1201;
                    import net.minecraft.entity.damage.DamageSource;
                    public class AnvilCheck {
                        public boolean isAnvil(DamageSource src) {
                            return src.getType().msgId().equals("anvil");
                        }
                    }
                """.trimIndent(),
            ),
        )
        okProj.resolve("build.gradle").writeText(
            """
            plugins { id 'fabric-loom' version '1.9-SNAPSHOT' }
            fabricApi {
                configureDataGeneration {
                    client = true
                }
            }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
            }
            """.trimIndent() + "\n"
        )
        val okCtx = fixtureSdk()
        assertEquals(0, Fabric1201To1192GradleBuildPass(okCtx).apply(okProj).refusals.size)
        assertEquals(0, Fabric1201To1192TypedApiPass(okCtx).apply(okProj).refusals.size)
        assertEquals(0, Fabric1201To1192ValidationPass(okCtx).apply(okProj).refusals.size)
        assertTrue(okProj.resolve("build.gradle").readText().contains("configureDataGeneration()"))
        assertFalse(okProj.resolve("build.gradle").readText().contains("client = true"))
        val spOut = okProj.resolve("src/main/java/com/synth/demo1201/ServerPlayerShadowMixin.java").readText()
        assertTrue(spOut.contains("ServerWorld getWorld();"), spOut)
        assertTrue(spOut.contains("return this.getWorld();"), spOut)
        val hrOut = okProj.resolve("src/main/java/com/synth/demo1201/HorseRideMixin.java").readText()
        assertTrue(hrOut.contains("updatePassengerPosition(Lnet/minecraft/entity/Entity;)V"), hrOut)
        assertTrue(hrOut.contains("private void onPos(Entity passenger, CallbackInfo ci)"), hrOut)
        val acOut = okProj.resolve("src/main/java/com/synth/demo1201/AnvilCheck.java").readText()
        assertTrue(acOut.contains("""src.getName().equals("anvil")"""), acOut)

        // 2. Negative: wildcard `import net.minecraft.block.*; AbstractBlock.Settings.create()`, bare DamageSource.getType(),
        //    used Entity.PositionUpdater, MixinExtras 0.5+ @Expression, FabricDataGenerator.createPack(), and unbacked fmj depends
        val badProj = tempDir.resolve("m9-negative-refusals")
        writeProject(
            badProj,
            mapOf(
                "com/synth/demo1201/WildSettings.java" to """
                    package com.synth.demo1201;
                    import net.minecraft.block.*;
                    import net.minecraft.entity.damage.DamageSource;
                    import net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator;
                    import com.llamalad7.mixinextras.expression.Expression;
                    public class WildSettings {
                        public Object bad(DamageSource s, FabricDataGenerator gen) {
                            return "" + AbstractBlock.Settings.create() + s.getType().toString() + gen.createPack();
                        }
                    }
                """.trimIndent(),
                "com/synth/demo1201/UsedUpdaterMixin.java" to """
                    package com.synth.demo1201;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.passive.AbstractHorseEntity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(AbstractHorseEntity.class)
                    public abstract class UsedUpdaterMixin {
                        @Inject(method = "updatePassengerPosition(Lnet/minecraft/entity/Entity;Lnet/minecraft/entity/Entity${'$'}PositionUpdater;)V", at = @At("TAIL"))
                        private void onPos(Entity passenger, Entity.PositionUpdater updater, CallbackInfo ci) {
                            updater.accept(passenger, 0, 0, 0);
                        }
                    }
                """.trimIndent(),
            ),
        )
        badProj.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.16.10","minecraft":"~1.20.1","origins":">=1.6"}}"""
        )
        val badSdkCtx = fixtureSdk(
            targetModsOverride = mapOf(
                "fabricloader" to Fabric1201To1192SdkContext.ModInfo("fabricloader", "0.16.10", badProj.resolve("loader.jar")),
                "fabric-api" to Fabric1201To1192SdkContext.ModInfo("fabric-api", "0.77.0+1.19.2", badProj.resolve("fapi.jar")),
            ),
        )
        val gBad = Fabric1201To1192GradleBuildPass(badSdkCtx).apply(badProj)
        assertTrue(gBad.refusals.any { it.ruleId == "fabric.b1201.fabric-mod-json" && it.reason.contains("origins") }, "${gBad.refusals}")

        val apiBad = Fabric1201To1192TypedApiPass(fixtureSdk()).apply(badProj)
        val apiReasons = apiBad.refusals.map { it.reason }
        assertTrue(apiReasons.any { it.contains("AbstractBlock.Settings.create()") }, "$apiReasons")
        assertTrue(apiReasons.any { it.contains("DamageSource.getType()") }, "$apiReasons")
        assertTrue(apiReasons.any { it.contains("FabricDataGenerator.createPack()") }, "$apiReasons")
        assertTrue(apiReasons.any { it.contains("com.llamalad7.mixinextras.expression.Expression") }, "$apiReasons")
        // Used PositionUpdater must NOT be stripped (left for validation refusal)
        val origUsed = badProj.resolve("src/main/java/com/synth/demo1201/UsedUpdaterMixin.java").readText()
        assertTrue(origUsed.contains("Entity.PositionUpdater updater"), origUsed)
    }

    @Test
    fun `shared GradleDslParser enforces fail-closed unbalanced script refusal buildscript exclusion and client set datagen`() {
        // 1. Unbalanced build.gradle -> explicit refusal + zero writes across the entire project
        val unbalanced = tempDir.resolve("dsl-unbalanced-build")
        writeProject(unbalanced, mapOf("demo/Ok.java" to "package demo; class Ok {}"))
        unbalanced.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '1.0.1'
            dependencies {
                minecraft "com.mojang:minecraft:1.20.1"
            }
            """.trimIndent() + "\n"
        )
        val beforeUnbalanced = snapshot(unbalanced)
        val unbRes = pipeline(fixtureSdk()).run(unbalanced)
        assertTrue(unbRes.passResults.flatMap { it.refusals }.any { it.ruleId == "fabric.b1201.loom-plugin" && "UNCLOSED_BLOCK" in it.reason }, "$unbRes")
        assertEquals(0, unbRes.totalChanges)
        assertEquals(beforeUnbalanced, snapshot(unbalanced))

        // 2. buildscript { dependencies { ... } } excluded; Kotlin backtick `id` + client.set(true) supported; extra datagen option refused
        val scopedKts = tempDir.resolve("dsl-shared-parser-scoped")
        writeProject(scopedKts, emptyMap())
        Files.delete(scopedKts.resolve("build.gradle"))
        scopedKts.resolve("build.gradle.kts").writeText(
            """
            buildscript {
                dependencies {
                    classpath("maven.modrinth:buildscript-only:1.0.0")
                }
            }
            plugins {
                `id`("net.fabricmc.fabric-loom") version "1.9-SNAPSHOT"
            }
            fabricApi {
                configureDataGeneration {
                    client.set(true)
                }
            }
            dependencies {
                minecraft("com.mojang:minecraft:1.20.1")
                mappings("net.fabricmc:yarn:1.20.1+build.10:v2")
                modImplementation("net.fabricmc:fabric-loader:${'$'}{project.property("loader_version")}")
            }
            """.trimIndent() + "\n"
        )
        val scopedCtx = fixtureSdk(
            targetModsOverride = mapOf(
                "fabricloader" to Fabric1201To1192SdkContext.ModInfo("fabricloader", "0.16.10", scopedKts.resolve("loader.jar")),
            ),
        )
        val scopedRes = pipeline(scopedCtx).run(scopedKts)
        assertEquals(0, scopedRes.totalErrors, "$scopedRes")
        val outScoped = scopedKts.resolve("build.gradle.kts").readText()
        assertTrue("""id("fabric-loom") version "1.8.13"""" in outScoped || """`id`("fabric-loom") version "1.8.13"""" in outScoped, outScoped)
        assertTrue("configureDataGeneration()" in outScoped, outScoped)
        assertTrue("""classpath("maven.modrinth:buildscript-only:1.0.0")""" in outScoped, outScoped)
    }

    @Test
    fun `only proven literal main source additions reach the layout`() {
        val project = Files.createDirectory(tempDir.resolve("source-layout"))
        val build = project.resolve("build.gradle")
        val extra = Files.createDirectories(project.resolve("extra/java"))
        val assets = Files.createDirectories(project.resolve("extra/resources"))
        build.writeText("""
            // sourceSets.main.java.srcDir '../comment'
            def example = "resources.setSrcDirs(['../string'])"
            def srcDir = "unrelated"
            tasks.register("bundle") { from(sourceSets.main.output) }
            sourceSets.main.java.srcDirs += ['extra/java']
            sourceSets.main.resources.srcDirs += 'extra/resources'
        """.trimIndent())
        val info = Fabric1201To1192ProjectLayout.inspect(project)
        assertTrue(extra in info.javaRoots)
        assertTrue(assets in info.resourceRoots)
        for (script in listOf(
            "sourceSets { main { java.srcDir 'other' } }",
            "sourceSets.main.resources.srcDirs = ['other']",
            "sourceSets.main.java.setSrcDirs(['other'])",
            "sourceSets.main.java.srcDirs += computed",
            "sourceSets.main.java.srcDirs += ['extra/java']; sourceSets.client.java.srcDirs += ['other']",
            "sourceSets { main { resources { srcDirs 'other' } } }",
            "sourceSets.main.java.source(other)",
            "sourceSets.create('generated')",
            "configure(project) { java.srcDirs += ['other'] }",
        )) {
            build.writeText(script)
            val sdk = Fabric1201To1192SdkContext()
            val result = Fabric1201To1192GradleBuildPass(sdk).apply(project)
            assertTrue(result.refusals.any { it.ruleId == Fabric1201To1192ProjectLayout.SOURCE_ROOTS }, script)
            assertTrue(sdk.stagedWrites.isEmpty())
            assertEquals(script, build.readText())
        }
        val kts = Files.move(build, project.resolve("build.gradle.kts"))
        kts.writeText("""sourceSets["main"].java.srcDir("other")""")
        assertFailsWith<IllegalArgumentException> { Fabric1201To1192ProjectLayout.inspect(project) }
    }

    @Test
    fun `source set receivers cannot escape through aliases or closures`() {
        val project = Files.createDirectory(tempDir.resolve("source-alias"))
        val build = project.resolve("build.gradle")
        for (script in listOf(
            "def j = sourceSets.main.java; j.source(sourceSets.test.java)",
            "def j = sourceSets.main.java; j.source(other)",
            "def sets = project.sourceSets; sets.main.resources.setFrom(other)",
            "def read = { sourceSets.main.java }; read().source(other)",
            "configure(sourceSets.main.resources) { from(other) }",
            "sourceSets { main { def j = java; later { j.source(other) } } }",
            "def j = project.getSourceSets().main.java",
            "def j = project['sourceSets'].main.java",
            "def j = project.property('sourceSets').main.java",
            "def s = \"\${capture(sourceSets.main.java)}\"",
            "sourceSets.main.java.srcDirs += 'extra'; capture(sourceSets.main.java)",
        )) {
            build.writeText(script)
            val sdk = Fabric1201To1192SdkContext()
            val result = Fabric1201To1192GradleBuildPass(sdk).apply(project)
            assertTrue(result.refusals.any { it.ruleId == Fabric1201To1192ProjectLayout.SOURCE_ROOTS }, script)
            assertTrue(sdk.stagedWrites.isEmpty())
            assertEquals(script, build.readText())
        }
        val kts = Files.move(build, project.resolve("build.gradle.kts"))
        kts.writeText("""val j = sourceSets["main"].java; afterEvaluate { j.source(other) }""")
        assertFailsWith<Fabric1201To1192ProjectLayout.UnsupportedRoots> { Fabric1201To1192ProjectLayout.inspect(project) }
    }

    @Test
    fun `source container lookups require a proven unrelated key even through aliases`() {
        val project = Files.createDirectory(tempDir.resolve("source-lookups"))
        val build = project.resolve("build.gradle")
        val lookups = listOf("findByName", "getByName", "getAt", "property", "getProperty", "findProperty")
        val scripts = lookups.flatMap { method ->
            listOf(
                "def sets = project.extensions.$method('sourceSets')",
                "def e = project.convention; def sets = e?.'$method'(/sourceSets/)",
                "def sets = container.$method(key)",
                "def sets = extensions.$method('source' + suffix)",
            )
        } + listOf("properties", "extensions", "convention").flatMap { container ->
            listOf(
                "get('sourceSets')", "get(key)", "get('source' + suffix)", "getOrDefault('sourceSets', null)",
                "getOrDefault(key, null)", "with { it }", "each { k, v -> capture(v) }", "find { true }",
                "asMap", "values()", "entries", "entrySet()", "collectEntries { it }", "unknownLookup(key)",
            ).map { operation -> "def sets = project.$container.$operation" }
        } + listOf(
            "def sets = project.properties.get('sourceSets'); def j = sets.main.java; afterEvaluate { j.source(sets.test.java) }",
            "def sets = project.getProperties()?.'get'(/sourceSets/)",
            "def sets = project.'properties'.get \"\$key\"",
            "def sets = properties.getOrDefault('source' + suffix, null)",
            "def sets = project.properties.invokeMethod('get', ['sourceSets'])",
            "def sets = project['properties'].values()",
            "def p = project.properties; def sets = p.get(key)",
            "def sets = project.getConvention().plugins.values()",
            "def sets = \"\${project.properties.get('sourceSets')}\"",
            "def deps = project.properties.get('dependencies')",
            "def deps = project.properties.getOrDefault('dependencies', null)",
            "def sets = project.extensions.findByName('sourceSets'); def j = sets.main.java; afterEvaluate { j.source(sets.test.java) }",
            "def sets = extensions.findByName 'sourceSets'",
            "def sets = project.getExtensions()['sourceSets']",
            "def sets = project.'extensions'[key]",
            "def sets = extensions.getByName('\\163ourceSets')",
            "def label = /\$sourceSets/",
            "def sets = project.convention[/sourceSets/]",
            "def e = extensions; def sets = e[key]",
            "def sets = extensions[\"\$prefix\$suffix\"]",
            "def sets = extensions.\"\$key\"",
            "def sets = project.extensions.findByType(org.gradle.api.tasks.SourceSetContainer.class)",
            "def sets = convention.getByType(SourceSetContainer)",
            "def sets = extensions.findByType(typeKey)",
            "def sets = container.getByType('org.gradle.api.tasks.SourceSetContainer')",
            "def sets = extensions.invokeMethod('getByName', ['sourceSets'])",
            "def sets = project.invokeMethod('getSourceSets', null)",
            "def sets = project.invokeMethod(method, args)",
            "def sets = project.'sourceSets'",
            "def sets = project./sourceSets/",
            "def sets = project.extensions.getByName($/sourceSets/$)",
            "def sets = \"\${project.extensions.findByName('sourceSets')}\"",
        )
        for (script in scripts) {
            build.writeText(script)
            val sdk = Fabric1201To1192SdkContext()
            val result = Fabric1201To1192GradleBuildPass(sdk).apply(project)
            assertTrue(result.refusals.any { it.ruleId == Fabric1201To1192ProjectLayout.SOURCE_ROOTS }, script)
            assertTrue(sdk.stagedWrites.isEmpty())
            assertEquals(script, build.readText())
        }
        build.writeText("""
            // extensions.findByName('sourceSets')
            def label = 'sourceSets'
            def other = extensions.findByName('other')
            def labelFromMap = project.properties.get('label')
            def fallback = project.getProperties().getOrDefault('label', 'default')
            def providerValue = providers.gradleProperty('label').get()
            def names = labels.values().find { it }
            labels.each { println it }
            archiveName.convention('example')
            def version = project.property('minecraft_version')
            def value = container['other']
            def first = values[0]
        """.trimIndent())
        Fabric1201To1192ProjectLayout.inspect(project)
        val kts = Files.move(build, project.resolve("build.gradle.kts"))
        for (expr in listOf(
            "extensions.getByType<SourceSetContainer>()", "extensions[key]", "extensions.findByName(\"sourceSets\")",
            "project.properties.get(\"sourceSets\")", "properties.getOrDefault(key, null)", "project.properties.entries",
        )) {
            kts.writeText("val sets = $expr")
            assertFailsWith<Fabric1201To1192ProjectLayout.UnsupportedRoots>(expr) { Fabric1201To1192ProjectLayout.inspect(project) }
        }
    }

    @Test
    fun `source and mixin paths reject traversal absolute names file links and linked ancestors`() {
        val project = Files.createDirectory(tempDir.resolve("project"))
        val resources = Files.createDirectories(project.resolve("src/main/resources"))
        val external = Files.createDirectory(tempDir.resolve("outside"))
        val sentinel = external.resolve("config.json")
        sentinel.writeText("""{"compatibilityLevel":"JAVA_21"}""")
        val original = sentinel.readText()
        val descriptor = resources.resolve("fabric.mod.json")
        val build = project.resolve("build.gradle")
        build.writeText("")
        Files.createSymbolicLink(resources.resolve("linked"), external)
        Files.createSymbolicLink(resources.resolve("alias.json"), sentinel)
        for (name in listOf("../../../../outside/config.json", sentinel.toString(), "linked/config.json", "alias.json")) {
            descriptor.writeText("""{"id":"sample","mixins":[${kotlinx.serialization.json.JsonPrimitive(name)}]}""")
            assertFailsWith<IllegalArgumentException> { Fabric1201To1192ProjectLayout.inspect(project) }
            assertEquals(original, sentinel.readText())
        }
        descriptor.writeText("""{"id":"sample"}""")
        Files.createSymbolicLink(project.resolve("linked"), external)
        for (dir in listOf("../outside", external.toString(), "linked/src")) {
            build.writeText("sourceSets.main.java.srcDirs += ['$dir']")
            assertFailsWith<IllegalArgumentException> { Fabric1201To1192ProjectLayout.inspect(project) }
        }
        build.writeText("// sourceSets.main.java.srcDirs += ['../outside']")
        Fabric1201To1192ProjectLayout.inspect(project)
    }

    @Test
    fun `missing ambiguous and malformed Yarn archives veto all staged edits`() {
        val project = tempDir.resolve("unproven-yarn")
        writeProject(project, emptyMap())
        val before = snapshot(project)
        val name = "yarn-1.19.2+build.28-v2.jar"
        val good = yarnArchive(name)
        val other = yarnArchive("yarn-1.19.2+build.27-v2.jar")
        for (cp in listOf(
            emptyList(), listOf(good, good), listOf(good, other), listOf(other, good),
            listOf(good, yarnArchive(name)), listOf(yarnArchive("yarn-1.19.20+build.28-v2.jar")),
            listOf(yarnArchive("yarn-1.19.2+build.28.jar")), listOf(yarnArchive(name, "invalid")),
            listOf(yarnArchive(name, "tiny\t2\t0\tintermediary\tnamed\n")),
            listOf(yarnArchive(name, "tiny\t2\t0\tnamed\tintermediary\nc\tx\ty\n")),
        )) {
            val ctx = Fabric1201To1192SdkContext(targetModsOverride = fixtureMods(), yarnClasspathOverride = cp)
            val result = Fabric1201To1192GradleBuildPass(ctx).apply(project)
            assertTrue(result.refusals.any { "MISSING_TARGET_SDK" in it.reason && "Yarn" in it.reason }, cp.toString())
            assertTrue(ctx.stagedWrites.isEmpty())
            assertEquals(before, snapshot(project))
        }
    }

    @Test
    fun `the same unique SDK build supplies property and literal Yarn coordinates`() {
        val project = tempDir.resolve("custom-yarn")
        writeProject(project, emptyMap())
        val build = project.resolve("build.gradle")
        build.writeText(build.readText().replace("${'$'}{project.yarn_mappings}", "1.20.1+build.10"))
        val ctx = Fabric1201To1192SdkContext(
            targetModsOverride = fixtureMods(),
            yarnClasspathOverride = listOf(yarnArchive("yarn-1.19.2+build.27-v2.jar")),
        )
        val result = Fabric1201To1192GradleBuildPass(ctx).apply(project)
        assertTrue(result.refusals.isEmpty(), result.toString())
        assertTrue("yarn_mappings=1.19.2+build.27" in ctx.readEffectiveText(project.resolve("gradle.properties")))
        assertTrue("net.fabricmc:yarn:1.19.2+build.27:v2" in ctx.readEffectiveText(build))
    }

    @Test
    fun `loader evidence must be present and target mod IDs unique`() {
        val project = tempDir.resolve("missing-loader")
        writeProject(project, emptyMap())
        val before = snapshot(project)
        val ctx = fixtureSdk(targetModsOverride = fixtureMods() - "fabricloader")
        val result = Fabric1201To1192GradleBuildPass(ctx).apply(project)
        assertTrue(result.refusals.any { it.ruleId == "fabric.b1201.fabric-mod-json" && "fabricloader" in it.reason })
        assertTrue(ctx.stagedWrites.isEmpty())
        assertEquals(before, snapshot(project))
        fun jar(name: String, version: String): Path {
            val file = tempDir.resolve(name)
            java.util.jar.JarOutputStream(Files.newOutputStream(file)).use { stream ->
                stream.putNextEntry(java.util.jar.JarEntry("fabric.mod.json"))
                stream.write("""{"id":"fabricloader","version":"$version"}""".toByteArray())
                stream.closeEntry()
            }
            return file
        }
        val first = jar("a.jar", "0.16.10")
        assertEquals("0.16.10", ctx.indexTargetMods(listOf(first)).getValue("fabricloader").version)
        for (version in listOf("0.16.10", "0.16.11")) {
            val second = jar("b-$version.jar", version)
            assertFailsWith<IllegalArgumentException> { ctx.indexTargetMods(listOf(first, second)) }
        }
    }

    @Test
    fun `between-pass edits replacements and new settings cannot become the publication baseline`() {
        for (mode in listOf("edit", "replace", "create")) {
            val project = tempDir.resolve(mode)
            writeProject(project, emptyMap())
            val ctx = fixtureSdk()
            assertEquals(0, Fabric1201To1192GradleBuildPass(ctx).apply(project).errorCount)
            val properties = project.resolve("gradle.properties")
            when (mode) {
                "edit" -> properties.writeText(properties.readText() + "# changed")
                "replace" -> Files.move(Files.copy(properties, project.resolve("copy")), properties,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                "create" -> project.resolve("settings.gradle").writeText("// user settings")
            }
            val prior = snapshot(project)
            if (mode == "create") {
                // Re-inspection must not read a destination already bound as absent.
                assertFailsWith<IllegalArgumentException> { Fabric1201To1192ValidationPass(ctx).apply(project) }
            } else {
                val result = Fabric1201To1192ValidationPass(ctx).apply(project)
                assertTrue(result.refusals.any { it.ruleId == "fabric.b1201.publish" })
            }
            assertEquals(prior, snapshot(project))
        }
    }
}
