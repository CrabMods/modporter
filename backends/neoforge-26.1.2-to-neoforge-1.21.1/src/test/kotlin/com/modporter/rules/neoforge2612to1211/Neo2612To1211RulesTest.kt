package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Pipeline
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612To1211RulesTest {
    @TempDir
    lateinit var temp: Path

    private val route = MigrationRoute(
        id = "neoforge-26.1.2-to-neoforge-1.21.1",
        from = "neoforge@26.1.2",
        to = "neoforge@1.21.1",
        rulePacks = listOf("neoforge2612-neoforge1211"),
        validationProfile = "neoforge-1.21.1-backport-strict",
        status = RouteStatus.EXPERIMENTAL
    )

    private fun context() = MigrationContext(
        route,
        PlatformProfiles.get(PlatformCoordinate("neoforge", "26.1.2")),
        PlatformProfiles.get(PlatformCoordinate("neoforge", "1.21.1")),
        allowExperimental = true
    )

    private fun runPipeline(files: Map<String, String>): Pair<Path, com.modporter.core.pipeline.PipelineResult> {
        val project = temp.resolve("mod-${System.nanoTime()}").createDirectories()
        for ((rel, text) in files) {
            val f = project.resolve(rel)
            f.parent.createDirectories()
            f.writeText(text)
        }
        val passes = Neo2612To1211RulePackProvider().create(context(), PipelineOptions(offline = true))
        val result = Pipeline(passes, dryRun = false, migrationContext = context()).run(project)
        return project to result
    }

    @Test
    fun `Java 21 build uses one verified CurseForge plugin and upload Java tag`() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\n"
        val plugin = "id 'net.darkhax.curseforgegradle' version '1.2.30'"
        val script = """
            plugins {
                id 'net.neoforged.moddev' version '2.0.140'
                $plugin
            }
            neoForge { version = project.neo_version }
            java.toolchain.languageVersion = JavaLanguageVersion.of(25)
            task publishMod(type: net.darkhax.curseforgegradle.TaskPublishCurseForge) {
                def artifact = upload(project.id, jar)
                artifact.addJavaVersion("Java 25")
            }
            // $plugin
        """.trimIndent()
        fun run(text: String) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to text))
        for (version in listOf("1.2.30", "1.3.33")) {
            val (project, result) = run(script.replaceFirst("1.2.30", version))
            assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
            assertEquals(script.replaceFirst("1.2.30", "1.1.28").replace("of(25)", "of(21)")
                .replace("Java 25", "Java 21"), project.resolve("build.gradle").readText())
        }
        for (bad in listOf(script.replaceFirst(plugin, "$plugin\n    $plugin"),
            script.replaceFirst(plugin, "$plugin apply false"), script.replace("artifact.add", "other.add"),
            script.replace("Java 25", "Java 24"))) {
            val (root, failed) = run(bad)
            assertTrue(failed.totalErrors > 0)
            assertEquals(bad, root.resolve("build.gradle").readText())
            assertEquals(pins, root.resolve("gradle.properties").readText())
        }
        val comment = script.replaceFirst(plugin, "// $plugin").substringBefore("task publishMod")
        assertEquals(comment.replace("of(25)", "of(21)"), run(comment).first.resolve("build.gradle").readText())
    }

    @Test
    fun `only an exact embedded library pair supplies the exploded development runtime`() {
        val props = "minecraft_version=26.1.2\nneo_version=26.1.2.29-beta\nsqljet_version=1.1.15\n"
        val pin = "${'$'}{sqljet_version}"
        val build = """
            plugins {
                id 'net.neoforged.moddev' version '2.0.140'
            }
            neoForge { version = project.neo_version }
            dependencies {
                implementation("org.tmatesoft.sqljet:sqljet:$pin") {
                }
                jarJar(group: 'org.tmatesoft.sqljet', name: 'sqljet', version: "$pin") {
                    version { strictly "$pin" }
                }
                jarJar(group: 'org.antlr', name: 'antlr-runtime', version: "3.4") {
                    version { strictly "3.4" }
                    transitive(false)
                }
            }
        """.trimIndent()
        fun run(text: String, properties: String = props) =
            runPipeline(mapOf("gradle.properties" to properties, "build.gradle" to text))
        val (project, result) = run(build)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        val updated = project.resolve("build.gradle").readText()
        for (lib in listOf("org.tmatesoft.sqljet:sqljet:1.1.15", "org.antlr:antlr-runtime:3.4")) {
            assertTrue("add('additionalRuntimeClasspath', '$lib') { transitive = false }" in updated)
        }
        assertEquals(build, updated.lines().filterNot { "additionalRuntimeClasspath" in it }.joinToString("\n"))
        val publishing = "\npublishing {\n    dependencies {\n    }\n}"
        assertEquals(updated + publishing, run(build + publishing).first.resolve("build.gradle").readText())
        val other = build.replace("org.tmatesoft.sqljet", "example.other")
        assertEquals(other, run(other).first.resolve("build.gradle").readText())
        for ((bad, pins) in listOf(build.replace("3.4", "3.5") to props, build to props.replace("1.1.15", "1.1.16"),
            build to (props + "sqljet_version=1.1.15\n"), (build + "\nadditionalRuntimeClasspath 'other:lib:1'") to props,
            (build + "\ndependencies {}") to props, build.replace("dependencies {", "other.dependencies {") to props,
            build.replace("    jarJar(group: 'org.antlr'", "}\nother {\n    jarJar(group: 'org.antlr'") to props,
            build.replace("jarJar(group: 'org.antlr'", "if (false)\n    jarJar(group: 'org.antlr'") to props,
            build.replace("jarJar(group: 'org.tmatesoft", "while (enabled)\n    jarJar(group: 'org.tmatesoft") to props,
            build.replace("dependencies {", "if (false)\ndependencies {") to props,
            build.replace("transitive(false)", "transitive(false)\n        version { prefer '3.5' }") to props,
            build.replace("strictly \"$pin\"", "strictly \"1.1.14\"") to props,
            build.replace("dependencies {", "def sqljet_version = '1.1.14'\ndependencies {") to props)) {
            val (root, failed) = run(bad, pins)
            assertTrue(failed.totalErrors > 0)
            assertEquals(0, failed.totalChanges)
            assertEquals(pins, root.resolve("gradle.properties").readText())
            assertEquals(bad, root.resolve("build.gradle").readText())
        }
    }

    @Test
    fun `only a resolved direct loot codec may retain default priority`() {
        val fixture = LootCodecFixture(temp)
        val config = fixture.config
        val data = temp.resolve("src/main/resources/data/sample/loot_modifiers/entry.json")
        data.parent.createDirectories()
        val source = fixture.source
        assertTrue(fixture.compiles(source, target = false))
        fun rewrite(text: String, resolved: Boolean = true): String {
            val unit = JavaParser(config).parse(text).result.orElseThrow()
            val starts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
            val edits = NeoBackportLootPriority.edits(temp, text, unit, starts, resolved)
            val result = edits.sortedByDescending { it.offset() }
                .fold(text) { s, e -> s.replaceRange(e.offset(), e.offset() + e.before().length, e.after()) }
            if (edits.isNotEmpty()) NeoBackportLootPriority.verifyGenerated(
                JavaParser(config).parse(result).result.orElseThrow(), 1
            )
            return result
        }
        data.writeText("""{"conditions":[]}""")
        val after = rewrite(source)
        assertTrue(fixture.compiles(after, target = true))
        assertFalse(fixture.compiles(after.replace(".and(", ".unknown("), target = true))
        assertFalse(fixture.compiles(after.replace("<Extra>forGetter", "<String>forGetter"), target = true))
        assertTrue("super(tests); if (rank != 1000)" in after)
        assertTrue("""Codec.intRange(1000, 1000).optionalFieldOf("priority", 1000)""" in after)
        data.writeText("""{"conditions":[], "priority":1000}""")
        assertEquals(after, rewrite(source))
        val field = "static final MapCodec"
        fun member(declaration: String) = source.replace(field, "$declaration\n    $field")
        fun factory(rank: String) = member("static Extra make(LootItemCondition[] xs, int n) { return new Extra(xs, $rank); }")
        assertTrue(fixture.compiles(rewrite(factory("1000")), target = true))
        for (bad in listOf(member("static final int com = 1;"), factory("7"), factory("n"), factory("500 + 500"),
            member("static java.util.function.BiFunction<LootItemCondition[],Integer,Extra> make = Extra::new;"))) {
            assertTrue(fixture.compiles(bad, target = false))
            assertFailsWith<IllegalArgumentException> { rewrite(bad) }
        }
        val foreign = source.replace("net.neoforged.neoforge.common.loot", "other")
        assertEquals(foreign, rewrite(foreign))
        assertFailsWith<IllegalArgumentException> {
            rewrite(source.replace("com.mojang.serialization.codecs", "other"))
        }
        assertFailsWith<IllegalArgumentException> { rewrite(source, false) }
        for (bad in listOf(source.replace("tests, rank", "tests, rank + 1"),
            source.replace("Extra::new", "Extra::factory"), source.replace("int rank", "long rank"),
            source.replace("super(tests", "super(/* retain */tests"))) {
            assertFailsWith<IllegalArgumentException> { rewrite(bad) }
        }
        for (priority in listOf("0", "1001", "null", "\"1000\"", "1000.5", "1,\"priority\":1000")) {
            data.writeText("""{"conditions":[], "priority":$priority}""")
            assertFailsWith<IllegalArgumentException> { rewrite(source) }
        }
    }

    @Test
    fun mixedLootAndIdentifierKeepIndividualSpansAndRejectExternalCallers() {
        val fixture = LootCodecFixture(temp)
        val folder = temp.resolve("src/main/java/example").createDirectories()
        val file = folder.resolve("Extra.java")
        val source = fixture.source.replace("package example;", "package example;\nimport net.minecraft.resources.Identifier;")
            .replace("static final MapCodec", "Identifier id;\n    static final MapCodec")
        file.writeText(source)
        val cp = Neo2612SourceClasspath(context().source, true)
        for ((key, value) in mapOf("resolved" to true, "solver" to fixture.solver)) {
            cp.javaClass.getDeclaredField(key).apply { isAccessible = true }.set(cp, value)
        }
        val pass = Neo2612To1211ApiPass(context(), cp, "/rules/neoforge2612to1211/target-members-1.21.1.tsv.gz",
            "/rules/neoforge2612to1211/api-types.json")
        val result = pass.analyze(temp)
        assertEquals(0, result.errorCount, result.errors.toString())
        val loot = result.changes.filter { it.ruleId == NeoBackportLootPriority.SECTION }
        assertEquals(2, loot.size)
        assertTrue(loot.all { "Identifier" !in it.before && it.line > 1 })
        val ids = result.changes.filter { it.ruleId == "backport-identifier" }
        assertEquals(2, ids.size)
        assertTrue(ids.all { it.before == "Identifier" && it.after == "ResourceLocation" })
        folder.resolve("Other.java").writeText("package example; class Other { Extra bad() { return new Extra(null, 7); } }")
        assertTrue(pass.apply(temp).errorCount > 0)
        assertEquals(source, file.readText())
    }

    @Test
    fun reportAndRegistrationSurviveInactiveAndRefusedProjects() {
        val passes = Neo2612To1211RulePackProvider().create(context(), PipelineOptions(offline = true))
        assertTrue(passes.all { it.registeredRuleIds.isNotEmpty() })
        assertTrue(passes.any { NeoBackportLootPriority.SECTION in it.registeredRuleIds })
        assertTrue(passes.any { NeoBackportCommitGatePass.RULE in it.registeredRuleIds })
        val (_, stopped) = runPipeline(mapOf("src/main/java/Bad.java" to "class Bad {"))
        assertTrue(stopped.unrunPasses.any { NeoBackportLootPriority.SECTION in it.registeredRuleIds })
        val props = "minecraft_version=26.1.2\nneo_version=26.1.2.76\npassword=CANARY_SECRET\norg.gradle.java.home=$temp\n"
        val (root, ok) = runPipeline(mapOf("gradle.properties" to props))
        assertTrue(ok.totalChanges > 0)
        assertTrue(ok.passResults.flatMap { it.changes }.all { !it.file.isAbsolute && "CANARY" !in it.before })
        val raw = com.modporter.core.pipeline.PassResult("test", emptyList(),
            errors = listOf("failed: C:\\CANARY_PATH\\sdk", "failed: /home/CANARY_PATH", "token=CANARY_SECRET"),
            refusals = listOf(com.modporter.core.pipeline.RuleRefusal("rule", root.resolve("src/Example.java"), 2,
                "caught: $root/CANARY_PATH")))
        val result = ok.copy(passResults = ok.passResults + raw.report(root))
        val generator = com.modporter.report.ReportGenerator()
        val md = temp.resolve("report.md")
        val json = temp.resolve("report.json")
        generator.generate(result, md)
        generator.generateRuleReport(result, json)
        for (report in listOf(md.readText(), json.readText())) {
            assertTrue("src/Example.java" in report.replace("\\\\", "/").replace('\\', '/'))
            assertFalse("CANARY" in report || temp.toString() in report)
        }
    }

    @Test
    fun failedPayloadAttributionIsTerminal() {
        val text = "package example;\nclass Send { void send(){ ${NeoBackportClientPayload.SOURCE}.sendToServer(new Unknown()); } }"
        val file = temp.resolve("src/main/java/example/Send.java")
        file.parent.createDirectories()
        file.writeText(text)
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(ReflectionTypeSolver())))
        val unit = parser.parse(text).result.orElseThrow()
        val payload = NeoBackportClientPayload(temp, mapOf(file to unit))
        val failure = assertFailsWith<IllegalArgumentException> { payload.edits(file, text, listOf(0, 17), true) }
        assertTrue(failure.message.orEmpty().contains("attribution failed"), failure.message)
        assertTrue(failure.cause != null)
    }

    @Test
    fun realBuildCannotSkipVersionBindingsWhenPropertiesAreMissing() {
        val script = "plugins {\n    id 'net.neoforged.moddev' version '2.0.140'\n}\n" +
            "neoForge { version = '26.1.2.76' }\njava.toolchain.languageVersion = JavaLanguageVersion.of(25)\n"
        for (path in listOf("build.gradle", "build.gradle.kts", "module/build.gradle")) {
            val (project, result) = runPipeline(mapOf(path to script))
            assertTrue(result.totalErrors > 0, path)
            assertEquals(script, project.resolve(path).readText())
        }
        assertEquals(0, runPipeline(mapOf("src/main/java/Empty.java" to "class Empty {}")).second.totalErrors)
    }

    @Test
    fun validPropertiesCannotMaskAnUnboundOrConflictingModDevLoader() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\n"
        val header = "plugins {\n    id 'net.neoforged.moddev' version '2.0.140'\n}\n" +
            "java.toolchain.languageVersion = JavaLanguageVersion.of(25)\n"
        val binding = "neoForge { version = project.neo_version }"
        for (body in listOf(
            "", "neoForge { version = '26.1.2.77' }", "neoForge { version = other.neo_version }",
            "neoForge { version('26.1.2.77') }", "neoForge { version(neo_version); version = neo_version }",
            "neoForge { version(\"\${neo_version}\") }",
            "neoForge { version = neoForgeVersion }", "neoForge { version = neo_version + '-dev' }",
            "neoForge { version = neo_version; version = '26.1.2.76' }",
            "neoForge { version = neo_version; setVersion('26.1.2.76') }",
            "neoForge { version = neo_version; delegate./setVersion/('26.1.2.76') }",
            "neoForge { version = neo_version; delegate.\"set\${'Version'}\"('26.1.2.76') }",
            "neoForge { version = neo_version; def s = \"\${delegate.setVersion('26.1.2.76')}\" }",
            "neoForge { version = neo_version; def s = \"\"\"\${ -> this.setNeoFormVersion('x') }\"\"\" }",
            "neoForge { version = neo_version; def s = /\${other.call()}/ }",
            "neoForge { version = neo_version; def sample = delegate.\"\$key\"[0] }",
            "neoForge { version = neo_version; def s = \"\${other.anyMethod()}\" }",
            "neoForge { version = neo_version; def s = \"\${delegate.label = 'x'}\" }",
            "neoForge { version = neo_version; def s = \$/\${other}/\$ }",
            "neoForge { version = \"\${neo_version}\" }",
            "neoForge { version = \"\$neo_version\" }",
            "neoForge { version = neo_version; def action = { x -> x.anyMethod() } }",
            "neoForge { version = neo_version; def action = { delegate.label = 'x' } }",
            "neoForge { version = neo_version; def action = { other.change 'x' } }",
            "neoForge { version = neo_version; configure({ other.change() }) }",
            "neoForge { version = neo_version; def sample = { delegate.label } }",
            "neoForge { version = neo_version; def literal = '\${other.call()}' }",
            "neoForge { version = neo_version; this?.\"\$method\" '26.1.2.76' }",
            "neoForge { version = neo_version; \"\$method\"('26.1.2.76') }",
            "neoForge { version = neo_version; runs { other./\$method/('26.1.2.76') } }",
            "neoForge { version = neo_version; other.('set' + suffix) '26.1.2.76' }",
            "neoForge { version = neo_version; delegate.setProperty(key, '26.1.2.76') }",
            "neoForge { version = neo_version; this['version'] = '26.1.2.76' }",
            "neoForge { version = neo_version; def target = (delegate); target[key] = '26.1.2.76' }",
            "$binding\nproject.'neoForge'.\"version\" = '26.1.2.76'",
            "def neo_version = '26.1.2.76'\nneoForge { version = neo_version }",
            "$binding\nneoForge.version = '26.1.2.76'", "$binding\n$binding",
            "$binding\nneoForge.ideSyncTask generateModMetadata",
            "$binding\nneoForge.ideSyncTask(setVersion('26.1.2.76'))",
            "// $binding\nneoForge { runs { version = neo_version } }"
        )) {
            val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to header + body))
            assertTrue(result.totalErrors > 0, body)
            assertEquals(pins, root.resolve("gradle.properties").readText())
            assertEquals(header + body, root.resolve("build.gradle").readText())
        }
        val delimiters = listOf("'" to "'", "\"" to "\"", "/" to "/", "\$/" to "/\$",
            "'''" to "'''", "\"\"\"" to "\"\"\"")
        val quotedWrites = delimiters.flatMap { (left, right) ->
            fun quoted(name: String) = "$left$name$right"
            listOf(
                "project.${quoted("ext")}.${quoted("neo_version")} = '26.1.2.76'",
                "ext.${quoted("neo_version")}='26.1.2.76'",
                "project.${quoted("extra")}[key] = '26.1.2'",
                "project.${quoted("properties")}.${quoted("put")}(key, '26.1.2')",
                "project.${quoted("ext")} { set(key, '26.1.2') }",
            )
        }
        for (write in quotedWrites + listOf(
            "project.'ext'.'neo_version' = '26.1.2.76'",
            "ext./neo_version/ = '26.1.2.76'",
            "this./project/?.\"ext\".'''minecraft_version''' += 'x'",
            "project.\$/ext/\$./set/(\$/minecraft_version/\$, '26.1.2')",
            "project.'properties'.\"putAt\" /neo_version/, '26.1.2.76'",
            "project.'extra'[/minecraft_version/] = '26.1.2'",
            "ext./\$pin/ = '26.1.2.76'",
            "extra.\$/\${pin}/\$ = '26.1.2.76'",
            "properties.\"\$method\"(pin, '26.1.2')",
            "project.'ext'.\"\$method\" pin, '26.1.2'",
            "def bag = project.'ext'\nbag[pin] = '26.1.2'",
            "def key = 'neo_version'\ndef bag = (project.'ext')\nbag.'set'(key, '26.1.2.76')",
            "def key = 'neo_version'\ndef bag = (project.ext).tap {}\nbag.set(key, '26.1.2.76')",
            "def bag = ((project.extra))\nbag?.with { it }",
            "project.properties.each { item -> item }",
            "project.getProperties().collect { it }",
            "project['ext'].identity()",
            "project.ext.unrecognized *args",
            "project.extra.custom\n{ it }",
            "def meta = (project.ext).metaClass",
            "project.ext.&set",
            "def key = 'neo_version'\ndef give = project.extensions.&getExtraProperties\ngive().set(key, '26.1.2.76')",
            "def ref = unrelated.&run",
            "def text = \"\${unrelated.&run}\"",
            "def ok = (true && /'\${project.ext.set(\"neo_version\",\"26.1.2.76\")}'/)",
            "project.extra['custom'] { it }",
            "def leak = identity((project.ext))",
            "def leak = other.\"\$method\"(project.ext).label",
            "def leak = \"\$project.ext\"",
            "def leak = [project.properties]",
            "def leak = { return project.ext }",
            "def key = 'neo_version'\ndef give = { def local = project.ext }\ngive().set(key, '26.1.2.76')",
            "def bag = project.ext\ndef give = { def local = (bag) }",
            "def bag = project.ext\ndef read = { bag.label }",
            "def give() { def local = project.getProperties() }",
            "def read = { project['extra']['label'] }",
            "def read = { \"\${project.ext.label}\" }",
            "def read = { /'\${project.ext.label}'/ }",
            "def read = { println /'\${project.ext.label}'/ }",
            "def read = { \$/\"\${project.ext.label}\"/\$ }",
            "ext { nested = { project.ext.label } }",
            "other { ext { label = 'ok' } }",
            "other { inputs.properties replaceProperties }",
            "var generateModMetadata = tasks.register(\"generateModMetadata\", ProcessResources) { project.properties replaceProperties }",
            "var generateModMetadata = tasks.register(\"generateModMetadata\", ProcessResources) { inputs.properties project.ext }",
            "def bag = project.ext\nconsume(bag)",
            "def bag = project.ext\nbag {}",
            "def bag = project.ext\nbag.get(key)",
            "def bag = project.ext\ndef alias = (bag)\nalias.tap {}",
            "def bag = project.ext\nbag.has(key)",
            "properties.get(keys[0])",
            "ext.set('label', 'ok')",
            "project.\$/properties/\$.'''put'''(/label/, 'ok')",
            "project.ext.\$/\${key}/\$ [0]",
            "project.ext.\$/\${key}/\$[0] = 'x'",
            "def bag = ((project?.\"extra\"))\ndef copy = (bag)\ncopy[pin] += 'x'",
            "def bag = (project.properties)\nbag.put('neo_' + suffix, '26.1.2.76')",
            "def bag = (project.getProperties())\nbag.clear()",
            "def bag = (project.properties)\nbag.removeAll { it.key == pin }",
            "def bag = (project.properties)\nbag.get(key, '26.1.2')",
            "def bag = (project.ext)\nbag.customWrite(pin, '26.1.2')",
            "(project.properties) << values",
            "def bag = (project['ext'])\nbag.\"\$pin\" = '26.1.2'",
            "def bag = (project.ext)\ndef changed = \"\${bag.set(pin, '26.1.2')}\"",
            "def bag = (project.ext)\nbag.\"\$method\" [pin, '26.1.2']",
            "project.ext.\"\$key\"[0] = '26.1.2'",
            "def changed = \"\${ext.set(pin, '26.1.2')}\"",
            "project.'extra'.with { delegate.set(pin, '26.1.2') }",
            "++properties[pin]",
            "project.\"\$owner\".set(pin, '26.1.2')",
            "project.'e\\170t'.'set'(pin, '26.1.2')",
            "project['ext'].putAt(pin, '26.1.2')",
            "(project.'ext')[pin] = '26.1.2'",
            "project.getProperties().put(pin, '26.1.2')",
            "extra?.(pin) = '26.1.2'",
            "properties.putAll(values)",
            "properties << values",
            "setProperty(pin, '26.1.2')",
            "project.ext.'neo_version' = '26.1.2.76'",
            "ext.\"neo_version\" = '26.1.2.76'",
            "ext.'minecraft_version' = '26.1.2'",
            "project.ext['neo_version'] = '26.1.2.76'",
            "ext.set('neo_version', '26.1.2.76')",
            "ext.'neo\\u005fversion' = '26.1.2.76'",
            "project.ext[\"minecraft\\u005fversion\"] = '26.1.2'",
            "ext.set('neo\\137version', '26.1.2.76')",
            "ext.\"\$pin\" = '26.1.2.76'",
            "ext['neo_' + 'version'] = '26.1.2.76'",
            "project.ext[keys[0]] = '26.1.2'",
            "ext.set(pin, '26.1.2.76')",
            "ext { set(pin, '26.1.2.76') }",
            "project.ext.(pin) = '26.1.2.76'",
            "ext.neo\\u005fversion = '26.1.2.76'",
            "project.ext.set /* key */ ('minecraft_' + 'version', '26.1.2')",
        )) {
            val script = header + write + "\n" + binding
            val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to script))
            assertTrue(result.passResults.flatMap { it.errors }.any { "Shadowed NeoForge version binding" in it }, write)
            assertEquals(pins, root.resolve("gradle.properties").readText())
            assertEquals(script, root.resolve("build.gradle").readText())
        }
        for (path in listOf("settings.gradle", "module/build.gradle", "module/build.gradle.kts")) {
            val script = header + binding
            val write = if (path.endsWith(".kts")) "rootProject.extra[key] = \"26.1.2\""
                else "rootProject.'ext'./set/(key, '26.1.2')"
            val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to script, path to write))
            assertTrue(result.passResults.flatMap { it.errors }.any { "Shadowed NeoForge version binding" in it }, path)
            assertEquals(pins, root.resolve("gradle.properties").readText())
            assertEquals(script, root.resolve("build.gradle").readText())
            assertEquals(write, root.resolve(path).readText())
        }
        val dollarRead = "def first = project.ext.\$/\${key}/\$[0]"
        for (rhs in listOf("neo_version", "project.neo_version")) {
            val script = header + "// project.ext.'neo_version' = 'ignored'\n" +
                "ext.'unrelated' = 'ok'\next['other'] = 'ok'\n" +
                "project.'ext'./label/ = 'ok'\nproject./extra/[\$/other/\$] = 'ok'\n" +
                "def key = 'neo_version'\ndef read = project.\"ext\"./neo_version/\ndef dynamicRead = extra[key]\n" +
                "$dollarRead\ndef upper = first.toUpperCase()\ndef quoted = project.ext.\"\$key\"[0]\n" +
                "def bag = ((project.'ext'))\ndef indexed = bag.\"\${key}\"[0]\n" +
                "def dir = project.file('src')\ndef other = dir.tap {}\ndef summary = \"\${dir.name}\"\n" +
                "def label = (project.ext).label\nlabel.replace(key, 'ok')\n" +
                "def value = properties[key]\ndef nested = properties[keys[0]]\ndef methodName = ext.'set'\n" +
                "def text = 'old'.replace('neo_version', 'new')\n" +
                "def example = \"ext./neo_version/ = 'ignored'\"\ndef ratio = 8 / 4 / 2\n" +
                "def seen = ext['neo_version']\n// neoForge.version = 'ignored'\n" +
                "ext { label = 'ok' }\nneoForge { version = $rhs }"
            val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to script))
            assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
            assertTrue("neo_version=21.1.230" in root.resolve("gradle.properties").readText())
            assertTrue(dollarRead in root.resolve("build.gradle").readText())
            assertTrue("def quoted = project.ext.\"\$key\"[0]" in root.resolve("build.gradle").readText())
        }
    }

    @Test
    fun slashyInterpolationIsExecutableAfterOperatorsKeywordsAndNewlines() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\n"
        val header = "plugins {\n    id 'net.neoforged.moddev' version '2.0.140'\n}\n"
        val slashy = "/'\${project.ext.set(\"neo_version\",\"26.1.2.76\")}'/"
        for (expression in listOf(
            "false || $slashy", "x ?: $slashy", "!$slashy", "{ x -> $slashy }", "def x = $slashy",
            "($slashy)", "[$slashy]", "{ $slashy }", "[0, $slashy]", "x(); $slashy",
            "x ? $slashy : y", "x ? y : $slashy", "return $slashy", "x in $slashy",
            "x as $slashy", "x instanceof $slashy", "assert $slashy", "throw $slashy",
            "switch (x) { case $slashy: break }", "x\n$slashy", "x && /* comment */ $slashy",
            "consume({ x\n$slashy })", "[{ x\n$slashy }]", "x // comment \\\n$slashy"
        )) {
            val script = header + expression + "\nneoForge { version = project.neo_version }"
            val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to script))
            assertTrue(result.passResults.flatMap { it.errors }.any { "Shadowed NeoForge version binding" in it }, expression)
            assertEquals(pins, root.resolve("gradle.properties").readText())
            assertEquals(script, root.resolve("build.gradle").readText())
        }
    }

    @Test
    fun adjacentTemplatesCannotHideReferencesOrVersionWrites() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\n"
        val header = "plugins {\n    id 'net.neoforged.moddev' version '2.0.140'\n}\n"
        val binding = "\nneoForge { version = project.neo_version }"
        val delimiters = listOf("\"" to "\"", "\"\"\"" to "\"\"\"", "/" to "/", "\$/" to "/\$")
        val expressions = listOf(
            "\$name\${project.extensions.&getExtraProperties}",
            "\$name\${safe}\$next\${project.ext.set('neo_version', '26.1.2.76')}",
            "\$name.label\${extra['label']}", "\$name\${project.properties.label}",
            "\$name\${project.extensions.getExtraProperties()}", "\$name\${delegate.setVersion('x')}",
            "\$name\${[1].collect { it -> it }.join('}')}\$name\${other.&run}",
            "\${\"\$name\${other.&run}\"}"
        )
        for ((left, right) in delimiters) {
            for (expression in expressions) {
                val script = header + "def s = $left$expression$right" + binding
                val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to script))
                assertTrue(result.passResults.flatMap { it.errors }.any { "Shadowed NeoForge version binding" in it }, script)
                assertEquals(script, root.resolve("build.gradle").readText())
                assertEquals(pins, root.resolve("gradle.properties").readText())
            }
        }
        val kotlinHeader = "plugins {\n    id(\"net.neoforged.moddev\") version \"2.0.140\"\n}\n"
        for (quote in listOf("\"", "\"\"\"")) {
            val script = kotlinHeader + "val s = $quote\$name\${String::length}$quote\n" +
                "neoForge { version = project.property(\"neo_version\") as String }"
            val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle.kts" to script))
            assertTrue(result.passResults.flatMap { it.errors }.any { "Shadowed NeoForge version binding" in it }, script)
            assertEquals(script, root.resolve("build.gradle.kts").readText())
            assertEquals(pins, root.resolve("gradle.properties").readText())
        }
    }

    @Test
    fun hiddenGroovyNewlinesCannotTurnDivisionIntoSlashyText() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\n"
        val header = "plugins {\n    id 'net.neoforged.moddev' version '2.0.140'\n}\n"
        val divisor = "(project.ext.set('neo_version', '26.1.2.76') ?: 1)"
        val continued = listOf("\n", "\r\n", "\r").flatMap { newline ->
            listOf("(8 \\$newline    / $divisor / 2)", "8 \\$newline    / $divisor / 2",
                "(/text/ \\$newline    / $divisor / 2)")
        }
        for (expression in continued + listOf(
            "(8\n    / $divisor / 2)", "[8\r\n    / $divisor / 2]",
            "([8][0] /* hidden */\n / $divisor / 2)", "[(/text/)\n / $divisor / 2]"
        )) {
            val script = header + "def n = $expression\nneoForge { version = project.neo_version }"
            val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to script))
            assertTrue(result.passResults.flatMap { it.errors }.any { "Shadowed NeoForge version binding" in it }, script)
            assertEquals(pins, root.resolve("gradle.properties").readText())
            assertEquals(script, root.resolve("build.gradle").readText())
        }
    }

    @Test
    fun localDeclarationsCannotOwnModDevCallsOrDatagenRewrites() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\nmod_version=1.0.0\n"
        val header = "plugins {\n    id 'net.neoforged.moddev' version '2.0.140'\n}\n"
        val names = listOf("neoForge", "version", "runs", "client", "server", "clientData", "serverData",
            "data", "gameTestServer", "configureEach", "mods", "parchment", "unitTest", "accessTransformers",
            "interfaceInjectionData", "addModdingDependenciesTo", "ideSyncTask")
        val compounds = listOf("+=", "-=", "*=", "/=", "%=", "**=", "<<=", ">>=", ">>>=", "&=", "|=", "^=", "?=")
        val declarations = names.flatMap {
            listOf("def $it = other", "$it = action", "groovy.lang.Closure other = null, $it = action",
                "groovy.lang.Closure other = { 0 }, $it", "$it ?= action", "$it ?=~1")
        } + listOf(
            "version **= 2", "version = ~1", "version =!flag", "version =+1", "version =-1",
            "version =++n", "version =--n",
            "def copy = [n, version]", "version ?= mod_version", "other { clientData += action }",
            "clientData \\\n    ?= action",
            "groovy.lang.Closure other, clientData", "@Deprecated groovy.lang.Closure<Void> other, clientData",
            "groovy.lang.Closure<Void> other = null, clientData = action",
            "@Deprecated groovy.lang.Closure<Void> other = null,\n /* local */ clientData = action",
            "groovy.lang.Closure other = null, version = '1.0.0'",
            "groovy.lang.Closure other = null, version = mod_version",
            "version = computeVersion()", "version = mod_version + '-dev'", "other { version = '1.0.0' }",
            "version = missing_property", "def s = \"\${version = mod_version}\"",
            "def clientData = { println 'custom' }", "def other, version", "Object other, clientData = action",
            "Closure version = { v -> println(v) }", "Object clientData = { println 'custom' }",
            "Object clientData = action", "Closure version = action",
            "groovy.lang.Closure<Void> version = { v -> println(v) }", "final runs = value",
            "String[] mods", "var data = value", "def version(v) { println(v) }",
            "void clientData() {}", "def (other, version) = pair", "(clientData, other) = pair",
            "version = { v -> println(v) }", "clientData = /* local */\n{ println 'custom' }",
            "version = ({ it })", "items.each { clientData -> println(clientData) }"
        ) + compounds.flatMap { op ->
            listOf("clientData $op action") +
                listOf("~1", "!flag", "+1", "-1", "++n", "--n").map { rhs -> "version $op$rhs" }
        }
        for (declaration in declarations) {
            val script = header + declaration + "\nneoForge { version(project.neo_version); runs { data { clientData() } } }"
            val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to script))
            assertTrue(result.passResults.flatMap { it.errors }.any { "Shadowed NeoForge version binding" in it }, declaration)
            assertEquals(script, root.resolve("build.gradle").readText())
            assertEquals(pins, root.resolve("gradle.properties").readText())
        }
    }

    @Test
    fun closureInitializerAndElvisAssignmentPreventDatagenRewrite() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\n"
        val script = """
            plugins {
                id 'net.neoforged.moddev' version '2.0.140'
            }
            groovy.lang.Closure other = { 0 }, clientData
            clientData ?= { println 'custom' }
            neoForge {
                version = project.neo_version
                runs { data { clientData() } }
            }
        """.trimIndent()
        val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to script))
        assertTrue(result.passResults.flatMap { it.errors }.any { "Shadowed NeoForge version binding" in it })
        assertEquals(script, root.resolve("build.gradle").readText())
        assertEquals(pins, root.resolve("gradle.properties").readText())
    }

    @Test
    fun qualifiedClosureDeclaratorPreventsDatagenRewrite() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\n"
        val script = """
            plugins {
                id 'net.neoforged.moddev' version '2.0.140'
            }
            def action = { println 'custom' }
            groovy.lang.Closure other = null, clientData = action
            neoForge {
                version = project.neo_version
                runs { data { clientData() } }
            }
        """.trimIndent()
        val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to script))
        assertTrue(result.passResults.flatMap { it.errors }.any { "Shadowed NeoForge version binding" in it })
        assertEquals(script, root.resolve("build.gradle").readText())
        assertEquals(pins, root.resolve("gradle.properties").readText())
    }

    @Test
    fun projectVersionDivisionAndInertReferencesRemainUnchanged() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\nmod_version=1.0.0\n"
        val script = """
            plugins {
                id 'net.neoforged.moddev' version '2.0.140'
            }
            version = '1.0.0'
            // project.extensions.&getExtraProperties
            /* def clientData = { other::run } */
            def example = 'Closure version = { it }; other.&run; other::run'
            def inert = '${'$'}name${'$'}{other.&run}'
            def escaped = "\${'$'}{other.&run}"
            def escapedDollar = ${'$'}/${'$'}${'$'}{other.&run}/${'$'}
            def adjacent = "${'$'}name${'$'}{project.name}${'$'}{mod_version}"
            other.clientData = action
            other?.runs = action
            other.clientData ?= action
            other?.runs += action
            def text = true && /other.&run other::run/
            def n = 8
            def compared = version == n || version != n || version <= n || version >= n
            def found = version =~ '1'
            def matched = version ==~ '1.*'
            def copy = [version, n]
            def continued = 8 \
                / 4 / 2
            def ratios = [n / 2, 8 / 2, (8) / 2, [8][0] / 2, n++ / 2, n-- / 2]
            def multiline = [(8
                / 4 / 2), 8
                / 4 / 2]
            def paths = ['a' / 'b', /a/ / 'b', n /'2'/ 2]
            neoForge { version = project.neo_version; runs { data { clientData() } } }
        """.trimIndent()
        val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to script))
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        assertEquals(script.replace("clientData()", "data()"), root.resolve("build.gradle").readText())
        assertTrue("neo_version=21.1.230" in root.resolve("gradle.properties").readText())
    }

    @Test
    fun loadedModsAcceptsIndexedReferencesAfterCommas() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\n"
        val script = """
            plugins {
                id 'net.neoforged.moddev' version '2.0.140'
            }
            neoForge {
                version = project.neo_version
                unitTest { loadedMods = [mods.example, mods['other']] }
                runs { data { clientData() } }
            }
        """.trimIndent()
        val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to script))
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        assertEquals(script.replace("clientData()", "data()"), root.resolve("build.gradle").readText())
        assertTrue("neo_version=21.1.230" in root.resolve("gradle.properties").readText())
    }

    @Test
    fun canonicalModDevDeclarationsMigrateOnlyTheBoundDataCall() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\nmod_id=example\nmod_version=1.0.0\n"
        val script = """
            plugins {
                id 'net.neoforged.moddev' version '2.0.152'
            }
            version = mod_version
            java.toolchain.languageVersion = JavaLanguageVersion.of(25)
            neoForge {
                version = project.neo_version
                parchment {
                    mappingsVersion = project.parchment_mappings_version
                    minecraftVersion = "1.21.1"
                }
                runs {
                    client {
                        client()
                        systemProperty 'neoforge.enabledGameTestNamespaces', project.mod_id
                    }
                    server {
                        server()
                        programArgument '--nogui'
                    }
                    gameTestServer { type = "gameTestServer" }
                    data {
                        clientData()
                        programArguments.addAll '--mod', project.mod_id, '--all', '--output', file('src/generated/resources/').getAbsolutePath(), '--existing', file('src/main/resources/').getAbsolutePath()
                        gameDirectory = project.file('run-data')
                    }
                    configureEach {
                        ideName = "${'$'}{mod_id} clientData()"
                        systemProperty('forge.logging.markers', 'REGISTRIES')
                        logLevel = org.slf4j.event.Level.DEBUG
                    }
                }
                mods {
                    "${'$'}{mod_id}" { sourceSet(sourceSets.main) }
                    create("other") { sourceSet(sourceSets.other) }
                }
                unitTest { enable(); testedMod = mods.example; loadedMods = [mods.example, mods.other] }
                accessTransformers = project.files('src/main/resources/META-INF/accesstransformer.cfg')
                interfaceInjectionData.from("interfaces.json")
                addModdingDependenciesTo(sourceSets.other)
                ideSyncTask(tasks.named("generateMetadata"))
            }
            var generateModMetadata = tasks.register("generateModMetadata", ProcessResources) {
                var replaceProperties = [neo_version: neo_version, mod_id: mod_id]
                inputs.properties replaceProperties
                expand replaceProperties
                from "src/main/templates"
                into "build/generated/sources/modMetadata"
            }
            sourceSets.main.resources.srcDir generateModMetadata
            neoForge.ideSyncTask generateModMetadata
            unrelated {
                data {
                    clientData()
                }
            }
        """.trimIndent()
        val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to script))
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        assertEquals(script.replace("2.0.152", "2.0.140").replace("of(25)", "of(21)")
            .replaceFirst("clientData()", "data()"), root.resolve("build.gradle").readText())
        assertTrue("neo_version=21.1.230" in root.resolve("gradle.properties").readText())
    }

    @Test
    fun directVersionCallsAndLiteralsMustMigrateWithTheProperty() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\n"
        val header = "plugins {\n    id 'net.neoforged.moddev' version '2.0.140'\n}\n"
        for (binding in listOf("version(neo_version)", "version(project.neo_version)",
            "version = '26.1.2.76'", "version(\"26.1.2.76\")")) {
            val script = header + "neoForge { $binding; runs { data { clientData() } } }"
            val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to script))
            assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
            assertEquals(script.replace("26.1.2.76", "21.1.230").replace("clientData()", "data()"),
                root.resolve("build.gradle").readText())
            assertTrue("neo_version=21.1.230" in root.resolve("gradle.properties").readText())
        }
    }

    @Test
    fun slashiesAndExecutableExpressionsFailEvenInCanonicalDeclarations() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\n"
        val header = "plugins {\n    id 'net.neoforged.moddev' version '2.0.148'\n}\n"
        val setter = "\${delegate.setVersion(\"26.1.2.76\")}"
        for (line in listOf(
            "def s = /'$setter'/", "def s = \$/\"$setter\"/\$",
            "runs { client { ideName = /'$setter'/ } }",
            "runs { client { ideName = /plain/ } }",
            "runs { client { ideName = \$/plain/\$ } }",
            "runs { client { ideName = /a\"b/ } }",
            "mods { /example/ { sourceSet(sourceSets.main) } }",
            "mods { \"$setter\" { sourceSet(sourceSets.main) } }",
            "mods { create(\"\${mod_id = 'other'}\") { sourceSet(sourceSets.main) } }",
            "mods { create(mod_id) { sourceSet(sourceSets.main); change() } }",
            "runs { client { systemProperty('key', mutate()) } }",
            "runs { configureEach { programArguments.addAll('--all', other.run()) } }",
            "runs { client { client() { setVersion('x') } } }",
            "runs { client { server() } }",
            "parchment { mappingsVersion = getVersion() }",
            "unitTest { enable(); other() }", "accessTransformers.from(file(change()))",
            "interfaceInjectionData { from(setVersion('x')) }", "ideSyncTask(unknown())",
            "addModdingDependenciesTo(sourceSets.main).run()", "runs { other { client() } }",
            "runs { client { -> client() } }", "unknown { }"
        )) {
            val script = header + "neoForge { version = neo_version; $line }"
            val (root, result) = runPipeline(mapOf("gradle.properties" to pins, "build.gradle" to script))
            assertTrue(result.totalErrors > 0, line)
            assertEquals(script, root.resolve("build.gradle").readText())
            assertEquals(pins, root.resolve("gradle.properties").readText())
        }
    }

    @Test
    fun kotlinInfixCallsAndBagCapturesFailWithAnOtherwiseProvenBinding() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\nmod_version=1.0.0\n"
        val header = "plugins {\n    id(\"net.neoforged.moddev\") version \"2.0.140\"\n}\n" +
            "infix fun net.neoforged.moddevgradle.dsl.NeoForgeExtension.pin(v: String) = setVersion(v)\n"
        val binding = "version = project.property(\"neo_version\") as String"
        val valid = header + "version = project.property(\"mod_version\") as String\n" +
            "extra.apply { this[\"label\"] = \"ok\" }\nneoForge { $binding\n" +
            "runs { client { client(); programArguments.addAll(\"--all\", \"--verbose\") } }\n" +
            "mods { create(\"example\") { sourceSet(sourceSets.main) } } }"
        val path = "build.gradle.kts"
        val (project, ok) = runPipeline(mapOf("gradle.properties" to pins, path to valid))
        assertEquals(0, ok.totalErrors, ok.passResults.flatMap { it.errors }.joinToString())
        assertEquals(valid, project.resolve(path).readText())
        assertTrue("neo_version=21.1.230" in project.resolve("gradle.properties").readText())
        val infix = "this pin \"26.1.2.76\""
        val invalid = listOf("this.run { $infix }", infix, "runs { client { $infix } }",
            "runs { client { ideName = $infix } }", "mods { create(\"example\") { $infix } }")
            .map { "neoForge { $binding\n$it }" } + listOf(
            "val give = project.extensions::getExtraProperties",
            "val ref = ::println",
            "val ref = String?::isNullOrEmpty",
            "version = project.property(\"missing\") as String",
            "version = { \"1.0.0\" }", "clientData = action", "other { version = \"1.0.0\" }",
            "val clientData = { println(\"custom\") }",
            "var (other, runs) = pair",
            "fun version(v: String) = println(v)",
            "fun Target.clientData() = Unit",
            "val `version`: String = \"custom\"",
            "fun read() = project.extra[\"label\"]",
            "fun read() = bag[\"label\"]\nval bag = project.extra",
            "extra.apply { this[\"neo_version\"] = \"26.1.2.76\" }",
            "extra.apply { this[\"other\"] = this }",
            "extra.apply { }[key] = \"26.1.2.76\"",
            "val bag = extra\nval read = { bag[\"label\"] }",
            "fun read() { val local = project.properties }",
            "val read = { project.extra[\"label\"] }",
            "val read = { \"\${project.extra[\"label\"]}\" }"
        ).map { "$it\nneoForge { $binding }" }
        for (body in invalid) {
            val (root, result) = runPipeline(mapOf("gradle.properties" to pins, path to header + body))
            assertTrue(result.totalErrors > 0, body)
            assertEquals(pins, root.resolve("gradle.properties").readText())
            assertEquals(header + body, root.resolve(path).readText())
        }
    }

    @Test
    fun mandatoryPinsRejectDecodedDuplicatesAndHiddenAssignments() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\n"
        for (extra in listOf("neo_version:26.1.2.76", "neo\\u005fversion 26.1.2.76",
            "neoForgeVersion=26.1.2.77", "minecraftVersion:26.1.2", "mc\\u005fversion 26.1.2")) {
            val source = pins + extra
            val (project, result) = runPipeline(mapOf("gradle.properties" to source))
            assertTrue(result.totalErrors > 0, extra)
            assertEquals(source, project.resolve("gradle.properties").readText())
        }
        val hidden = "other=joined\\\n" + pins + "minecraftVersion:26.1.2"
        val (project, result) = runPipeline(mapOf("gradle.properties" to hidden))
        assertTrue(result.totalErrors > 0)
        assertEquals(hidden, project.resolve("gradle.properties").readText())
    }

    @Test
    fun minecraftRangeUsesDecodedPropertyAndUniqueLiteral() {
        val path = "gradle.properties"
        val pins = "minecraft_version=26.1.2\r\nneo_version=26.1.2.55-beta\r\n"
        val key = "minecraft_version_range"
        val escaped = "minecraft\\u005fversion_range"
        val closed = "[26.1,26.1.2]"
        for (prefix in listOf("$key: ", "$key \t", "$escaped=", "$escaped :\t")) {
            for ((value, target) in listOf(closed to "[1.21.1]", "[26.1.2,27)" to "[1.21.1]",
                "[26.1.2,26.2)" to "[1.21.1,1.22)", "26.1.2" to "1.21.1")) {
                val comment = "# $key=$value\r\nother=$value\r\n"
                val (project, result) = runPipeline(mapOf(path to pins + comment + prefix + value + "  \r\n"))
                assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
                assertTrue(project.resolve(path).readText().endsWith(comment + prefix + target + "  \r\n"))
            }
        }
        for (bad in listOf("$key: [26.1,26.1.1]", "$escaped [26.1,26.1.2)",
            "$key=$closed\n$escaped: $closed", "$key: [26.1,\\\n 26.1.2]",
            "other=continued\\\n$key=$closed\n$escaped: [26.1,\\\n26.1.2]")) {
            val (project, result) = runPipeline(mapOf(path to pins + bad))
            assertTrue(result.totalErrors > 0, bad)
            assertEquals(pins + bad, project.resolve(path).readText())
        }
    }

    @Test
    fun `closed Minecraft patch range pins the tested target and rejects conflicting bounds`() {
        val path = "gradle.properties"
        val pins = "minecraft_version=26.1.2\r\nneo_version=26.1.2.55-beta\r\n"
        val source = "minecraft_version_range = [26.1,26.1.2]  \r\n"
        val (project, result) = runPipeline(mapOf(path to pins + source))
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        assertTrue(project.resolve(path).readText().endsWith("minecraft_version_range = [1.21.1]  \r\n"))
        for (bad in listOf(
            source.replace("26.1.2]", "26.1.1]"),
            source.replace("26.1.2]", "26.1.2)"),
            source + source,
            source + "minecraft_version_range: [26.1,26.1.2]\n"
        )) {
            val (failed, report) = runPipeline(mapOf(path to pins + bad))
            assertTrue(report.totalErrors > 0, bad)
            assertEquals(pins + bad, failed.resolve(path).readText())
        }
    }

    @Test
    fun `a single applied Groovy plugin can bind an exact ModDevGradle property`() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\nmoddev_version=2.0.141\n"
        val build = """
            plugins {
                id 'java'
                id 'net.neoforged.moddev' version "${'$'}{moddev_version}"
            }
            neoForge { version = project.neo_version }
        """.trimIndent()
        fun run(properties: String, script: String) = runPipeline(mapOf(
            "gradle.properties" to properties, "build.gradle" to script
        ))
        val (project, result) = run(pins, build)
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        assertTrue(project.resolve("gradle.properties").readText().endsWith("moddev_version=2.0.140\n"))
        assertEquals(build, project.resolve("build.gradle").readText())
        for ((properties, script) in listOf(
            pins + "moddev_version: 2.0.141\n" to build,
            pins.replace("2.0.141", "2.0.+") to build,
            pins to build.replace("version \"", "version \"prefix"),
            pins to build.replace("\"\n}", "\" apply false\n}"),
            pins to build + "\nprintln moddev_version",
            pins to build.replace("plugins {", "subprojects {")
        )) {
            val (failed, report) = run(properties, script)
            assertTrue(report.totalErrors > 0, script)
            assertEquals(properties, failed.resolve("gradle.properties").readText())
            assertEquals(script, failed.resolve("build.gradle").readText())
        }
    }

    @Test
    fun `calendar year Minecraft bound narrows to the tested patch without accepting adjacent ranges`() {
        val path = "gradle.properties"
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\n"
        val year = "minecraft_version_range=[26.1.2,27)\n"
        val (project, report) = runPipeline(mapOf(path to pins + year))
        assertEquals(0, report.totalErrors)
        assertTrue(project.resolve(path).readText().endsWith("minecraft_version_range=[1.21.1]\n"))
        for (unproved in listOf(year.replace("27)", "27]"), year.replace("27)", "27.1)"),
            year + "minecraft_version_range: [26.1.2]\n")) {
            val (failed, result) = runPipeline(mapOf(path to pins + unproved))
            assertTrue(result.totalErrors > 0)
            assertEquals(pins + unproved, failed.resolve(path).readText())
        }
    }

    @Test
    fun `entity climate variants block nested loot conditions atomically`() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.126\n"
        for (key in listOf("minecraft:cow/variant", "pig/variant", "minecraft:chicken/var\\u0069ant")) {
            val path = "src/main/resources/data/demo/loot_table/entities/sample.json"
            val text = """{"pools":[{"conditions":[{"condition":"minecraft:entity_properties",
                "entity":"this","predicate":{"components":{"$key":"minecraft:warm"}}}]}]}"""
            val (project, report) = runPipeline(mapOf("gradle.properties" to pins, path to text))
            assertTrue(report.passResults.flatMap { it.errors }.any { "Entity variant component" in it })
            assertEquals(text, project.resolve(path).readText())
            assertEquals(pins, project.resolve("gradle.properties").readText())
        }
    }

    @Test
    fun nestedEntityVariantsRespectPredicateOwners() {
        val path = "src/main/resources/data/demo/predicate/vehicle.json"
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.126\n"
        val pig = """{"components":{"minecraft:pig/variant":"minecraft:warm"}}"""
        fun condition(predicate: String) =
            """{"condition":"minecraft:entity_properties","entity":"this","predicate":$predicate}"""
        for (predicate in listOf(
            """{"vehicle":$pig}""", """{"passenger":$pig}""",
            """{"vehicle":{"passenger":{"targeted_entity":$pig}}}""",
            """{"type_specific":{"type":"minecraft:player","looking_at":$pig}}""",
            """{"type_specific":{"type":"lightning","entity_struck":$pig}}"""
        )) {
            val text = condition(predicate)
            val (root, failed) = runPipeline(mapOf(path to text, "gradle.properties" to pins))
            assertTrue(failed.passResults.flatMap { it.errors }.any { "Entity variant component minecraft:pig/variant" in it })
            assertEquals(text, root.resolve(path).readText())
            assertEquals(pins, root.resolve("gradle.properties").readText())
        }
        for (text in listOf(
            condition("""{"vehicle":$pig}""").replace("minecraft:pig/", "example:pig/"),
            condition("""{"passenger":$pig}""").replace("minecraft:entity_properties", "example:entity_properties"),
            condition("""{"type_specific":{"type":"example:player","looking_at":$pig}}"""),
            condition("""{"equipment":{"head":$pig}}""")
        )) {
            val (root, result) = runPipeline(mapOf(path to text))
            assertEquals(0, result.totalErrors, text)
            assertEquals(text, root.resolve(path).readText())
        }
    }

    @Test
    fun `independent variant names and unrelated loot conditions remain intact`() {
        val path = "src/generated/resources/data/demo/predicate/check.json"
        val text = """[{"condition":"entity_properties","predicate":{"components":{"example:pig/variant":1}}},
            {"condition":"demo:entity_properties","predicate":{"components":{"minecraft:pig/variant":1}}}]"""
        val (project, result) = runPipeline(mapOf(path to text))
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        assertEquals(text, project.resolve(path).readText())
        val (_, bad) = runPipeline(mapOf(path to text.replace("example:", "minecraft:")))
        assertTrue(bad.totalErrors > 0)
    }

    private val lootingPath = "src/main/resources/data/minecraft/enchantment/looting.json"
    private val looting = """
        {
          "description":{"translate":"enchantment.minecraft.looting"},
          "supported_items":"#minecraft:enchantable/melee_weapon",
          "effects":{"minecraft:equipment_drops":[{
            "effect":{"type":"minecraft:add","value":{"type":"minecraft:linear","base":0.125,"per_level_above_first":0.25}},
            "enchanted":"attacker",
            "requirements":{"condition":"minecraft:entity_properties","entity":"attacker","predicate":{"type":"minecraft:player"}}
          }]},
          "max_cost":{"base":65,"per_level_above_first":9}, "max_level":3,
          "min_cost":{"base":15,"per_level_above_first":9}, "slots":["mainhand"],
          "anvil_cost":4, "weight":2
        }
    """.trimIndent()

    @Test
    fun `only stock Looting eligibility moves and the exact drop rate tokens survive`() {
        val other = lootingPath.replace("minecraft/", "example/")
        val foreign = looting.replace("#minecraft:", "#example:")
        val (project, result) = runPipeline(mapOf(lootingPath to looting, other to foreign))
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        assertEquals(looting.replace("melee_weapon", "sword"), project.resolve(lootingPath).readText())
        assertEquals(foreign, project.resolve(other).readText())
    }

    @Test
    fun `custom eligibility duplicate keys and competing resources refuse before any write`() {
        val pins = "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.55-beta\n"
        for (case in listOf(
            mapOf(lootingPath.replace("minecraft/", "example/") to looting),
            mapOf(lootingPath to looting.replace("mainhand", "offhand")),
            mapOf(lootingPath to looting.replace("\"#minecraft:enchantable/melee_weapon\"", "[\"#minecraft:enchantable/melee_weapon\"]")),
            mapOf(lootingPath to looting.replace("0.125", "\"0.125\"")),
            mapOf(lootingPath to looting.replace("\"weight\":2", "\"weight\":7,\"weight\":2")),
            mapOf(lootingPath to looting, lootingPath.replace("/main/", "/generated/") to looting),
            mapOf(lootingPath to looting,
                "src/generated/resources/data/minecraft/tags/item/spears.json" to """{"values":["example:pike"]}""")
        )) {
            val files = case + pins
            val (project, result) = runPipeline(files)
            assertTrue(result.passResults.flatMap { it.errors }.any { "enchantments:" in it })
            for ((path, text) in files) assertEquals(text, project.resolve(path).readText())
        }
    }

    @Test
    fun `resolved reader bounds retain the inclusive upper limit and reject unsafe contexts`() {
        val dir = temp.resolve("net/minecraft/world/level").createDirectories()
        dir.resolve("LevelHeightAccessor.java").writeText("""
            package net.minecraft.world.level;
            public interface LevelHeightAccessor { int getMinY(); int getMaxY(); }
        """)
        dir.resolve("LevelReader.java").writeText("""
            package net.minecraft.world.level;
            public interface LevelReader extends LevelHeightAccessor { int getMinY(); }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setTabSize(1).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(temp, config))
        solver.add(ReflectionTypeSolver())
        fun rewrite(text: String): String {
            val unit = JavaParser(config).parse(text).result.orElseThrow()
            val starts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
            return NeoBackportWorldCalls.edits(text, unit, starts, true).sortedByDescending { it.offset() }
                .fold(text) { s, e -> s.replaceRange(e.offset(), e.offset() + e.before().length, e.after()) }
        }
        val source = """
            import net.minecraft.world.level.LevelReader;
            class Bounds {
                int getMaxY() { return 7; }
                int size(LevelReader level, Bounds other) {
                    other.getMaxY();
                    return 2 * level.getMaxY() - level.getMinY();
                }
            }
        """.trimIndent()
        assertEquals(source.replace("level.getMaxY()", "(level.getMaxBuildHeight() - 1)")
            .replace("level.getMinY()", "level.getMinBuildHeight()"), rewrite(source))
        assertFailsWith<IllegalArgumentException> { rewrite(source.replace("other.getMaxY();", "level.getMaxY();")) }
        assertFailsWith<IllegalArgumentException> { rewrite(source.replace("level.getMaxY()", "level.getMaxY(/* keep */)")) }
        val file = "src/main/java/Bounds.java"
        val (project, result) = runPipeline(mapOf(file to source))
        assertTrue(result.passResults.flatMap { it.errors }.any { "Source classpath required" in it })
        assertEquals(source, project.resolve(file).readText())
    }

    @Test
    fun inferredHeightReceiverResolvesAcrossSourceFiles() {
        val sdk = temp.resolve("net/minecraft/world/level").createDirectories()
        sdk.resolve("LevelHeightAccessor.java").writeText(
            "package net.minecraft.world.level; public interface LevelHeightAccessor { int getMaxY(); int getMinY(); }"
        )
        sdk.resolve("LevelReader.java").writeText(
            "package net.minecraft.world.level; public interface LevelReader extends LevelHeightAccessor {}"
        )
        val dir = temp.resolve("demo").createDirectories()
        val provider = """
            package demo;
            import net.minecraft.world.level.LevelReader;
            public interface Provider { LevelReader reader(); Other other(); }
        """.trimIndent()
        dir.resolve("Provider.java").writeText(provider)
        dir.resolve("Other.java").writeText("package demo; public interface Other { int getMaxY(); }")
        val consumer = """
            package demo;
            class Consumer {
                int top(Provider provider) { var r = provider.reader(); return r.getMaxY() + 1; }
                int bottom(Provider provider) { var r = provider.reader(); return r.getMinY(); }
                int other(Provider provider) { var local = provider.other(); return local.getMaxY(); }
            }
        """.trimIndent()
        dir.resolve("Consumer.java").writeText(consumer)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(temp, config))
        solver.add(ReflectionTypeSolver())
        val unit = JavaParser(config).parse(dir.resolve("Consumer.java")).result.orElseThrow()
        val starts = listOf(0) + consumer.indices.filter { consumer[it] == '\n' }.map { it + 1 }
        val edits = NeoBackportWorldCalls.edits(consumer, unit, starts, true)
        val actual = edits.sortedByDescending { it.offset() }.fold(consumer) { s, e ->
            s.replaceRange(e.offset(), e.offset() + e.before().length, e.after())
        }
        assertEquals(consumer.replace("r.getMaxY()", "(r.getMaxBuildHeight() - 1)")
            .replace("r.getMinY()", "r.getMinBuildHeight()"), actual)

        // The full pass must also reach this file without a classpath, then refuse atomically.
        val files = mapOf("src/main/java/demo/Provider.java" to provider, "src/main/java/demo/Consumer.java" to consumer,
            "src/main/java/demo/Other.java" to dir.resolve("Other.java").readText())
        val (root, report) = runPipeline(files)
        assertTrue(report.passResults.flatMap { it.errors }.any { "Source classpath required for getMaxY" in it })
        for ((name, original) in files) assertEquals(original, root.resolve(name).readText())
    }

    @Test
    fun `only a resolved Creeper ModifyArgs invocation can change receiver and discarded result`() {
        fun sdk(type: String, declaration: String) {
            val path = temp.resolve(type.replace('.', '/') + ".java")
            path.parent.createDirectories()
            path.writeText("package ${type.substringBeforeLast('.')}; public $declaration")
        }
        val mixin = "org.spongepowered.asm.mixin"
        sdk("$mixin.Mixin", "@interface Mixin { Class<?> value(); }")
        sdk("$mixin.injection.At", "@interface At { String value(); String target(); }")
        sdk("$mixin.injection.ModifyArgs", "@interface ModifyArgs { String method(); At at(); }")
        sdk("$mixin.injection.Redirect", "@interface Redirect { String method(); At at(); }")
        sdk("$mixin.injection.invoke.arg.Args", "class Args {}")
        sdk("net.minecraft.world.entity.monster.Creeper", "class Creeper {}")
        val args = "(Lnet/minecraft/world/entity/Entity;DDDFLnet/minecraft/world/level/Level\$ExplosionInteraction;)"
        val input = "Lnet/minecraft/server/level/ServerLevel;explode${args}V"
        val output = "Lnet/minecraft/world/level/Level;explode${args}Lnet/minecraft/world/level/Explosion;"
        val source = """
            import $mixin.Mixin;
            import $mixin.injection.At;
            import $mixin.injection.ModifyArgs;
            import $mixin.injection.invoke.arg.Args;
            @Mixin(net.minecraft.world.entity.monster.Creeper.class)
            class Demo {
                String untouched = "$input";
                @ModifyArgs(method = "explodeCreeper", at = @At(value = "INVOKE", target = "$input"))
                private void change(Args args) {}
            }
        """.trimIndent()
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setTabSize(1).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(temp, config))
        solver.add(ReflectionTypeSolver())
        fun rewrite(text: String): String {
            val unit = JavaParser(config).parse(text).result.orElseThrow()
            val starts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
            val edit = NeoBackportExplosionInjection.edits(text, unit, starts, true).single()
            return text.replaceRange(edit.offset(), edit.offset() + edit.before().length, edit.after())
        }
        assertEquals(source.replace("target = \"$input\"", "target = \"$output\""), rewrite(source))
        for (bad in listOf(
            source.replace("ModifyArgs", "Redirect"), source.replace("explodeCreeper", "tick"),
            source.replace("INVOKE", "INVOKE_ASSIGN"), source.replace("Args args", "Object args"),
            source.replace("net.minecraft.world.entity.monster.Creeper.class", "String.class")
        )) assertFailsWith<IllegalArgumentException> { rewrite(bad) }
        val path = "src/main/java/Demo.java"
        val (project, result) = runPipeline(mapOf(path to source))
        assertTrue(result.passResults.flatMap { it.errors }.any { "Source classpath required for explosion injection" in it })
        assertEquals(source, project.resolve(path).readText())
    }

    @Test
    fun `only the resolved gamemaster command permission lowers to level two`() {
        fun sdk(type: String, declaration: String) {
            val path = temp.resolve(type.replace('.', '/') + ".java")
            path.parent.createDirectories()
            path.writeText("package ${type.substringBeforeLast('.')}; public $declaration")
        }
        val perms = "net.minecraft.server.permissions"
        sdk("$perms.Permission", "interface Permission {}")
        sdk("$perms.Permissions", "class Permissions { public static final Permission COMMANDS_GAMEMASTER = null; }")
        sdk("$perms.PermissionSet", "interface PermissionSet { boolean hasPermission(Permission rule); }")
        sdk("net.minecraft.commands.CommandSourceStack", """
            class CommandSourceStack { public $perms.PermissionSet permissions() { return null; } }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setTabSize(1).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(temp, config))
        solver.add(ReflectionTypeSolver())
        fun rewrite(text: String): String {
            val unit = JavaParser(config).parse(text).result.orElseThrow()
            val starts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
            return NeoBackportItemApis.edits(text, unit, starts, true) { _, _ -> false }
                .sortedByDescending { it.offset() }.fold(text) { s, e ->
                    s.replaceRange(e.offset(), e.offset() + e.before().length, e.after())
                }
        }
        val source = """
            import net.minecraft.commands.CommandSourceStack;
            import $perms.Permissions;
            class Access {
                boolean allowed(CommandSourceStack src) {
                    return src.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
                }
            }
        """.trimIndent()
        assertEquals(source.replace("import $perms.Permissions;", "")
            .replace("permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)", "hasPermission(2)"), rewrite(source))
        val other = source.replace("COMMANDS_GAMEMASTER", "COMMANDS_ENTITY_SELECTORS")
        assertEquals(other, rewrite(other))
        val mixed = source.replace("return src", "Object p = Permissions.COMMANDS_GAMEMASTER; return src")
        assertEquals(mixed, rewrite(mixed))
        assertFailsWith<IllegalArgumentException> { rewrite(source.replace(".permissions()", ".permissions(/* keep */)")) }
        val path = "src/main/java/Access.java"
        val (project, result) = runPipeline(mapOf(path to source))
        assertTrue(result.totalErrors > 0)
        assertEquals(source, project.resolve(path).readText())
    }

    @Test
    fun `bounded NeoForge interval admits only the verified target and refuses ambiguity`() {
        val path = "gradle.properties"
        val pins = "minecraft_version=26.1.2\r\nneo_version=26.1.2.22-beta\r\n"
        val line = "neo_version_range = [26.1,26.2)  \r\n"
        val (project, result) = runPipeline(mapOf(path to pins + line))
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        assertTrue(project.resolve(path).readText().endsWith("neo_version_range = [21.1.230]  \r\n"))
        for (bad in listOf(line + line, line + "neoforge_version_range: [26,)\n",
            line.replace("26.2)", "26.1.2)"), line.replace("26.2)", "26.2]"))) {
            val (failed, report) = runPipeline(mapOf(path to pins + bad))
            assertTrue(report.totalErrors > 0, bad)
            assertEquals(pins + bad, failed.resolve(path).readText())
        }
    }

    @Test
    fun `indirect Groovy toolchain migrates one bound property and rejects duplicate or shadowed pins`() {
        val path = "gradle.properties"
        val build = "build.gradle"
        val source = "minecraft_version=26.1.2\nneo_version=26.1.2.130\nmod_java_version=25\n"
        val script = """
            plugins {
                id 'net.neoforged.moddev' version '2.0.148'
            }
            neoForge { version = project.neo_version }
            java.toolchain.languageVersion = JavaLanguageVersion.of(mod_java_version as int)
        """.trimIndent()
        val (project, result) = runPipeline(mapOf(path to source, build to script))
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        assertTrue(project.resolve(path).readText().endsWith("mod_java_version=21\n"))
        assertTrue("JavaLanguageVersion.of(mod_java_version as int)" in project.resolve(build).readText())
        for ((props, gradle) in listOf(
            source + "mod_java_version: 25\n" to script,
            source + "javaVersion=25\n" to script,
            source.replace("=25", "=24") to script,
            source to "def mod_java_version = 25\n$script"
        )) {
            val (failed, report) = runPipeline(mapOf(path to props, build to gradle))
            assertTrue(report.totalErrors > 0)
            assertEquals(props, failed.resolve(path).readText())
            assertEquals(gradle, failed.resolve(build).readText())
        }
        val commented = script.replace("java.toolchain", "// java.toolchain")
        val (unchanged, ignored) = runPipeline(mapOf(path to source, build to commented))
        assertEquals(0, ignored.totalErrors)
        assertTrue(unchanged.resolve(path).readText().endsWith("mod_java_version=25\n"))
    }

    @Test
    fun `native leash flags and nullable loot calls preserve their resolved operation`() {
        fun sdk(name: String, body: String) {
            val path = temp.resolve(name.replace('.', '/') + ".java")
            path.parent.createDirectories()
            path.writeText("package ${name.substringBeforeLast('.')}; $body")
        }
        sdk("net.minecraft.world.entity.Leashable", """
            public interface Leashable {
                default void dropLeash() {}
                default void removeLeash() {}
            }
        """)
        sdk("net.minecraft.world.entity.Mob", "public class Mob implements Leashable {}")
        sdk("net.minecraft.util.context.ContextKey", "public class ContextKey<T> {}")
        sdk("net.minecraft.world.level.storage.loot.LootContext", """
            public class LootContext {
                public <T> T getOptionalParameter(net.minecraft.util.context.ContextKey<T> key) { return null; }
            }
        """)
        sdk("net.minecraft.world.level.storage.loot.parameters.LootContextParams", """
            public class LootContextParams {
                public static net.minecraft.util.context.ContextKey<Object> ATTACKING_ENTITY, THIS_ENTITY, OTHER;
            }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setTabSize(1).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(temp, config))
        solver.add(ReflectionTypeSolver())
        fun rewrite(text: String): String {
            val unit = JavaParser(config).parse(text).result.orElseThrow()
            val starts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
            val changes = NeoBackportWorldCalls.edits(text, unit, starts, true)
            return changes.sortedByDescending { it.offset() }.fold(text) { s, e ->
                s.replaceRange(e.offset(), e.offset() + e.before().length, e.after())
            }
        }
        val source = """
            package demo;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.level.storage.loot.LootContext;
            import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
            class Example {
                void dropLeash() {}
                Object read(Mob mob, LootContext context, Example foreign) {
                    foreign.dropLeash();
                    mob.dropLeash();
                    mob.removeLeash();
                    return context.getOptionalParameter(LootContextParams.ATTACKING_ENTITY);
                }
            }
        """.trimIndent()
        assertEquals(source.replace("mob.dropLeash()", "mob.dropLeash(true, true)")
            .replace("mob.removeLeash()", "mob.dropLeash(true, false)")
            .replace("getOptionalParameter", "getParamOrNull"), rewrite(source))
        val self = source.replace("ATTACKING_ENTITY", "THIS_ENTITY")
        assertTrue("context.getParamOrNull(LootContextParams.THIS_ENTITY)" in rewrite(self))
        val foreign = self.replace("class Example {", """
            class Example {
                static class Other {
                    static net.minecraft.util.context.ContextKey<Object> THIS_ENTITY;
                }
        """).replace("LootContextParams.THIS_ENTITY", "Other.THIS_ENTITY")
        assertFailsWith<IllegalArgumentException> { rewrite(foreign) }
        assertFailsWith<IllegalArgumentException> { rewrite(source.replace("ATTACKING_ENTITY", "OTHER")) }
        assertFailsWith<IllegalArgumentException> { rewrite(source.replace("mob.dropLeash()", "mob.dropLeash(/* keep */)")) }
    }

    @Test
    fun `native leash call without classpath refuses before writes`() {
        val path = "src/main/java/demo/Leash.java"
        val source = """
            package demo;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.resources.Identifier;
            class Leash {
                Identifier id;
                void release(Mob mob) { mob.dropLeash(); }
            }
        """.trimIndent()
        val (project, result) = runPipeline(mapOf(path to source))
        assertTrue(result.passResults.flatMap { it.errors }.any { "Source classpath required for dropLeash" in it })
        assertEquals(source, project.resolve(path).readText())
    }

    @Test
    fun `only resolved stack membership keeps the spears resource key on the target`() {
        fun sdk(name: String, body: String) {
            val path = temp.resolve(name.replace('.', '/') + ".java")
            path.parent.createDirectories()
            path.writeText("package ${name.substringBeforeLast('.')}; $body")
        }
        sdk("net.minecraft.tags.TagKey", "public class TagKey<T> {}")
        sdk("net.minecraft.world.item.Item", "public class Item {}")
        sdk("net.minecraft.tags.ItemTags", """
            public class ItemTags {
                public static final TagKey<net.minecraft.world.item.Item> SPEARS = new TagKey<>();
            }
        """)
        sdk("net.minecraft.core.TypedInstance", """
            public interface TypedInstance<T> {
                default boolean is(net.minecraft.tags.TagKey<T> tag) { return false; }
            }
        """)
        sdk("net.minecraft.world.item.ItemStack", """
            public class ItemStack implements net.minecraft.core.TypedInstance<Item> {
                public boolean is(java.util.function.Predicate<Item> predicate) { return false; }
            }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setTabSize(1).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(temp, config))
        solver.add(ReflectionTypeSolver())
        fun rewrite(text: String): String {
            val unit = JavaParser(config).parse(text).result.orElseThrow()
            val starts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
            val changes = NeoBackportItemTagQueries.edits(text, unit, starts) { listOf(unit) }
            return changes.sortedByDescending { it.offset() }.fold(text) { s, e ->
                s.replaceRange(e.offset(), e.offset() + e.before().length, e.after())
            }
        }
        val source = """
            package demo;
            import net.minecraft.tags.ItemTags;
            import net.minecraft.world.item.*;
            enum Check {
                ANY;
                static boolean test(ItemStack s) {
                    return s.is(ItemTags./* key */SPEARS) || s.is(ItemTags.SPEARS);
                }
            }
        """.trimIndent()
        val expected = source.replace("SPEARS", "create(net.minecraft.resources.ResourceLocation.withDefaultNamespace(\"spears\"))")
        assertEquals(expected, rewrite(source))
        val foreign = source.replace("net.minecraft.tags.ItemTags", "example.ItemTags")
        assertEquals(foreign, rewrite(foreign))
        val escape = source.replace("return s.is(ItemTags./* key */SPEARS) || s.is(ItemTags.SPEARS);",
            "Object key = ItemTags.SPEARS; return key != null;")
        assertEquals(escape, rewrite(escape))
        assertFailsWith<IllegalArgumentException> { rewrite(source.replace("ANY;", "ANY; static Object net;")) }
        assertFailsWith<IllegalArgumentException> { rewrite(source.replace("ItemStack s", "Object s")) }
    }

    @Test
    fun `unresolved spears membership refuses atomically even beside a known rewrite`() {
        val path = "src/main/java/demo/Query.java"
        val source = """
            package demo;
            import net.minecraft.tags.ItemTags;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.resources.Identifier;
            class Query {
                Identifier key;
                boolean test(ItemStack stack) { return stack.is(ItemTags.SPEARS); }
            }
        """.trimIndent()
        val (project, result) = runPipeline(mapOf(path to source))
        assertTrue(result.passResults.flatMap { it.errors }.any { "ItemTags#SPEARS" in it })
        assertEquals(source, project.resolve(path).readText())
    }

    @Test
    fun `inline item factories preserve the function and remove only the matching registry identity`() {
        fun sdk(name: String, body: String) {
            val path = temp.resolve(name.replace('.', '/') + ".java")
            path.parent.createDirectories()
            path.writeText("package ${name.substringBeforeLast('.')}; $body")
        }
        sdk("net.minecraft.world.item.Item", """
            public class Item {
                public Item(Properties props) {}
                public static class Properties {
                    public Properties setId(Object key) { return this; }
                    public Properties stacksTo(int count) { return this; }
                }
            }
        """)
        sdk("net.minecraft.core.registries.Registries", "public class Registries { public static final Object ITEM = new Object(); }")
        sdk("net.minecraft.resources.ResourceKey", "public class ResourceKey { public static Object create(Object registry, Object id) { return id; } }")
        sdk("net.neoforged.neoforge.registries.DeferredRegister", """
            public class DeferredRegister {
                public static Items createItems(String name) { return new Items(); }
                public static class Items {
                    public Object register(String key, java.util.function.Function<String, Object> f) { return f.apply(key); }
                }
            }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setTabSize(1).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(temp, config))
        solver.add(ReflectionTypeSolver())
        fun rewrite(source: String): String {
            val unit = JavaParser(config).parse(source).result.orElseThrow()
            val edits = NeoBackportStaticItemFactories.inlineItemIds(source, unit, true)
            return edits.sortedByDescending { it.offset() }.fold(source) { result, edit ->
                assertEquals(edit.before(), source.substring(edit.offset(), edit.offset() + edit.before().length))
                result.replaceRange(edit.offset(), edit.offset() + edit.before().length, edit.after())
            }
        }
        val suffix = ".setId(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ITEM, entry))"
        val source = """
            package demo;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import net.minecraft.world.item.Item;
            class Catalog {
                static final DeferredRegister.Items REG = DeferredRegister.createItems("demo");
                static final Object A = REG.register("a", entry -> new Item(new Item.Properties()$suffix));
                static final Object B = REG.register("b", entry -> new Item(new Item.Properties().stacksTo(1)$suffix));
                String hint = "setId";
            }
        """.trimIndent().replace("\n", "\r\n")
        assertEquals(source.replace(suffix, ""), rewrite(source))
        val foreign = source.replace("net.minecraft.world.item.Item", "other.Item")
        assertEquals(foreign, rewrite(foreign))
        for ((from, to) in listOf(
            "ITEM, entry" to "ITEM, different",
            "ITEM, entry" to "ITEM, compute(entry)",
            "Registries.ITEM" to "Registries.BLOCK",
            "ResourceKey.create" to "ResourceKey.other",
            "net.minecraft.resources.ResourceKey.create" to "foreign.ResourceKey.create",
            "static final Object B" to "static Object B",
            "new Item.Properties()" to "shared",
            ".setId(" to ".setId(/* preserve */",
            "createItems" to "createBlocks",
            "class Catalog {" to "class Catalog { static Object net;"
        )) {
            assertFailsWith<IllegalArgumentException>(to) { rewrite(source.replaceFirst(from, to)) }
        }
    }

    @Test
    fun `unresolved inline item registration refuses before applying unrelated edits`() {
        val path = "src/main/java/demo/Catalog.java"
        val source = """
            package demo;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredRegister;
            class Catalog {
                static final DeferredRegister.Items REG = DeferredRegister.createItems("demo");
                static final Object A = REG.register("a", id -> new Item(new Item.Properties().setId(
                    net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ITEM, id))));
            }
        """.trimIndent()
        val inputs = mapOf(path to source, "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\n")
        val (project, result) = runPipeline(inputs)
        assertTrue(result.passResults.flatMap { it.errors }.any { "Inline Item.Properties.setId requires" in it })
        inputs.forEach { (file, before) -> assertEquals(before, project.resolve(file).readText()) }
    }

    @Test
    fun `provider rejects wrong endpoints`() {
        val wrong = route.copy(
            id = "neoforge-1.21.1-to-neoforge-26.1.2",
            from = "neoforge@1.21.1",
            to = "neoforge@26.1.2"
        )
        val ctx = MigrationContext(
            wrong,
            PlatformProfiles.get(PlatformCoordinate("neoforge", "1.21.1")),
            PlatformProfiles.get(PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        assertFailsWith<IllegalArgumentException> {
            Neo2612To1211RulePackProvider().create(ctx, PipelineOptions(offline = true))
        }
    }

    @Test
    fun `identifier contract rewrites native type and leaves unrelated Identifier untouched`() {
        val (project, result) = runPipeline(
            mapOf(
                "src/main/java/com/example/NativeId.java" to """
                    package com.example;
                    import net.minecraft.resources.Identifier;
                    public class NativeId {
                        public Identifier make(String ns, String p) {
                            return Identifier.fromNamespaceAndPath(ns, p);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/example/UnrelatedId.java" to """
                    package com.example;
                    import org.example.custom.Identifier;
                    public class UnrelatedId {
                        public Identifier make() { return new Identifier(); }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString())
        val native = project.resolve("src/main/java/com/example/NativeId.java").readText()
        assertTrue("import net.minecraft.resources.ResourceLocation;" in native)
        assertTrue("ResourceLocation.fromNamespaceAndPath(ns, p)" in native)
        assertFalse("Identifier" in native)

        val unrelated = project.resolve("src/main/java/com/example/UnrelatedId.java").readText()
        assertTrue("import org.example.custom.Identifier;" in unrelated)
        assertFalse("ResourceLocation" in unrelated)
    }

    @Test
    fun `identifier contract rejects wildcard import ambiguity`() {
        val (_, result) = runPipeline(
            mapOf(
                "src/main/java/com/example/Wild.java" to """
                    package com.example;
                    import net.minecraft.resources.*;
                    public class Wild {
                        public Identifier id;
                    }
                """.trimIndent()
            )
        )
        assertTrue(result.totalErrors > 0, "Wildcard Identifier import must be rejected without resolved classpath")
    }

    @Test
    fun `compound tag getStringOr contract rewrites empty literal and rejects nonempty or computed defaults`() {
        val (project, okResult) = runPipeline(
            mapOf(
                "src/main/java/com/example/NbtOk.java" to """
                    package com.example;
                    import net.minecraft.nbt.CompoundTag;
                    public class NbtOk {
                        public String read(CompoundTag tag, String key) {
                            return tag.getStringOr(key, "");
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okResult.totalErrors, okResult.passResults.flatMap { it.errors }.joinToString())
        val edits = okResult.passResults.flatMap { it.changes }
        assertEquals(listOf("getStringOr", ", \"\""), edits.map { it.before })
        assertTrue(edits.all { it.ruleId == "backport-compound-string" && it.line == 5 })
        val edited = project.resolve("src/main/java/com/example/NbtOk.java").readText()
        assertTrue("tag.getString(key)" in edited, edited)

        val (_, nonemptyResult) = runPipeline(
            mapOf(
                "src/main/java/com/example/NbtNonEmpty.java" to """
                    package com.example;
                    import net.minecraft.nbt.CompoundTag;
                    public class NbtNonEmpty {
                        public String read(CompoundTag tag, String key) {
                            return tag.getStringOr(key, "Alex");
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(nonemptyResult.totalErrors > 0, "Non-empty default must be rejected")

        val (_, computedResult) = runPipeline(
            mapOf(
                "src/main/java/com/example/NbtComputed.java" to """
                    package com.example;
                    import net.minecraft.nbt.CompoundTag;
                    public class NbtComputed {
                        public String read(CompoundTag tag, String key) {
                            return tag.getStringOr(key, fallback());
                        }
                        private String fallback() { return ""; }
                    }
                """.trimIndent()
            )
        )
        assertTrue(computedResult.totalErrors > 0, "Computed default must be rejected")

        val (_, unrelatedResult) = runPipeline(
            mapOf(
                "src/main/java/com/example/CustomTag.java" to """
                    package com.example;
                    public class CustomTag {
                        public String getStringOr(String k, String d) { return d; }
                        public String read(CustomTag t) { return t.getStringOr("a", "b"); }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, unrelatedResult.totalErrors, "Unrelated getStringOr must be untouched")
        assertTrue(unrelatedResult.passResults.flatMap { it.changes }.isEmpty())
    }

    @Test
    fun `tool material rejects ambiguous reverse type inference while allowing proven stock durability scalar`() {
        val (_, ambiguousResult) = runPipeline(
            mapOf(
                "src/main/java/com/example/AmbiguousTool.java" to """
                    package com.example;
                    import net.minecraft.world.item.ToolMaterial;
                    public class AmbiguousTool {
                        public ToolMaterial material() { return ToolMaterial.IRON; }
                    }
                """.trimIndent()
            )
        )
        assertTrue(ambiguousResult.totalErrors > 0, "Ambiguous ToolMaterial type must be rejected")
        assertTrue(
            ambiguousResult.passResults.flatMap { it.errors }.any { "minecraft.tool-material" in it || "ToolMaterial" in it },
            ambiguousResult.passResults.flatMap { it.errors }.joinToString()
        )

        val (project, scalarResult) = runPipeline(
            mapOf(
                "src/main/java/com/example/StockDurability.java" to """
                    package com.example;
                    import net.minecraft.world.item.ToolMaterial;
                    public class StockDurability {
                        public int uses() { return ToolMaterial.IRON.durability(); }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, scalarResult.totalErrors, scalarResult.passResults.flatMap { it.errors }.joinToString())
        val text = project.resolve("src/main/java/com/example/StockDurability.java").readText()
        assertTrue("net.minecraft.world.item.Tiers.IRON.getUses()" in text, text)
    }

    @Test
    fun `tag appender ambiguity is rejected loudly`() {
        val (_, result) = runPipeline(
            mapOf(
                "src/main/java/com/example/Tags.java" to """
                    package com.example;
                    import net.minecraft.data.tags.TagAppender;
                    public class Tags {
                        public TagAppender<?, ?> appender;
                    }
                """.trimIndent()
            )
        )
        assertTrue(result.totalErrors > 0, "Ambiguous TagAppender must be rejected")
    }

    @Test
    fun `native 26_1_2 project migrates build metadata pack and unnamed lambda without forward traces`() {
        val (project, result) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\nminecraft_version_range=[26.1.2]\nneo_version_range=[26.1.2.126,)\n",
                "gradle/wrapper/gradle-wrapper.properties" to
                    "distributionBase=GRADLE_USER_HOME\ndistributionPath=wrapper/dists\n" +
                    "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.2.1-bin.zip\n" +
                    "zipStoreBase=GRADLE_USER_HOME\nzipStorePath=wrapper/dists\n" +
                    "distributionSha256Sum=72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f\n",
                "build.gradle" to """
                    plugins {
                        id 'net.neoforged.moddev' version '2.0.148'
                    }
                    java.toolchain.languageVersion = JavaLanguageVersion.of(25)
                    neoForge {
                        version = project.neo_version
                        runs {
                            data {
                                clientData()
                            }
                        }
                    }
                """.trimIndent(),
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    modLoader = "javafml"
                    loaderVersion = "[1,)"
                    license = "MIT"
                    [[mods]]
                    modId = "examplemod"
                    version = "1.0.0"
                    displayName = "Example"
                    [[dependencies.examplemod]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26.1.2.126,)"
                    ordering = "NONE"
                    side = "BOTH"
                    [[dependencies.examplemod]]
                    modId = "minecraft"
                    type = "required"
                    versionRange = "[26.1.2]"
                    ordering = "NONE"
                    side = "BOTH"
                """.trimIndent(),
                "src/main/resources/pack.mcmeta" to """
                    {
                      "pack": {
                        "description": "example",
                        "min_format": [84, 0],
                        "max_format": [84, 0]
                      }
                    }
                """.trimIndent(),
                "src/main/java/com/example/ModEntry.java" to """
                    package com.example;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.world.entity.EntitySpawnReason;
                    import java.util.function.BiConsumer;
                    public class ModEntry {
                        public static final Identifier ID = Identifier.fromNamespaceAndPath("examplemod", "test");
                        public EntitySpawnReason reason = EntitySpawnReason.NATURAL;
                        public BiConsumer<String, Integer> fn = (_, v) -> {};
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))
        assertTrue("minecraft_version=1.21.1" in project.resolve("gradle.properties").readText())
        assertTrue("neo_version=21.1.230" in project.resolve("gradle.properties").readText())
        assertTrue("gradle-8.14.4-bin.zip" in project.resolve("gradle/wrapper/gradle-wrapper.properties").readText())
        assertTrue("2.0.140" in project.resolve("build.gradle").readText())
        assertTrue("JavaLanguageVersion.of(21)" in project.resolve("build.gradle").readText())
        assertTrue("version = project.neo_version" in project.resolve("build.gradle").readText())
        assertTrue("data()" in project.resolve("build.gradle").readText())
        assertFalse("clientData()" in project.resolve("build.gradle").readText())
        assertTrue("[21.1,)" in project.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText())
        assertTrue("[1.21.1,1.22)" in project.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText())
        assertTrue("34" in project.resolve("src/main/resources/pack.mcmeta").readText())
        val java = project.resolve("src/main/java/com/example/ModEntry.java").readText()
        assertTrue("ResourceLocation" in java && "Identifier" !in java, java)
        assertTrue("MobSpawnType" in java && "EntitySpawnReason" !in java, java)
        assertFalse("(_, v)" in java, java)
    }

    @Test
    fun `reverse type rewrites scopes in field access method calls and method references and respects shadowing`() {
        val (project, result) = runPipeline(
            mapOf(
                "src/main/java/com/example/Scopes.java" to """
                    package com.example;
                    import net.minecraft.world.entity.EntitySpawnReason;
                    import java.util.function.Supplier;
                    public class Scopes {
                        public EntitySpawnReason f = EntitySpawnReason.NATURAL;
                        public EntitySpawnReason[] all() { return EntitySpawnReason.values(); }
                        public Supplier<EntitySpawnReason[]> ref() { return EntitySpawnReason::values; }
                    }
                """.trimIndent(),
                "src/main/java/com/example/Shadowed.java" to """
                    package com.example;
                    import net.minecraft.world.entity.EntitySpawnReason;
                    public class Shadowed {
                        public static class Helper {
                            public int get() { return 1; }
                        }
                        public int read(Helper EntitySpawnReason) {
                            return EntitySpawnReason.get();
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))
        val scopes = project.resolve("src/main/java/com/example/Scopes.java").readText()
        assertTrue("import net.minecraft.world.entity.MobSpawnType;" in scopes, scopes)
        assertTrue("MobSpawnType.NATURAL" in scopes, scopes)
        assertTrue("MobSpawnType.values()" in scopes, scopes)
        assertTrue("MobSpawnType::values" in scopes, scopes)
        assertFalse("EntitySpawnReason" in scopes, scopes)

        val shadowed = project.resolve("src/main/java/com/example/Shadowed.java").readText()
        assertTrue("return EntitySpawnReason.get();" in shadowed, shadowed)
    }

    @Test
    fun `loaded dist backports FMLLoader getCurrent getDist inside mod constructor`() {
        val (project, result) = runPipeline(
            mapOf(
                "src/main/java/com/example/SampleMod.java" to """
                    package com.example;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    @Mod("samplemod")
                    public class SampleMod {
                        public SampleMod(IEventBus modBus) {
                            if (net.neoforged.fml.loading.FMLLoader.getCurrent().getDist() == net.neoforged.api.distmarker.Dist.CLIENT) {
                                modBus.addListener(SampleMod::onClient);
                            }
                        }
                        private static void onClient(net.neoforged.fml.event.lifecycle.FMLClientSetupEvent e) {}
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))
        val text = project.resolve("src/main/java/com/example/SampleMod.java").readText()
        assertTrue("FMLLoader.getDist()" in text && "getCurrent()" !in text, text)

        val (_, unboundResult) = runPipeline(
            mapOf(
                "src/main/java/com/example/UnboundMod.java" to """
                    package com.example;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    @Mod("samplemod")
                    public class UnboundMod {
                        public UnboundMod(IEventBus modBus) {
                            if (net.neoforged.fml.loading.FMLLoader.getCurrent().getDist() == Dist.CLIENT) {
                                modBus.addListener(UnboundMod::onClient);
                            }
                        }
                        private static void onClient(net.neoforged.fml.event.lifecycle.FMLClientSetupEvent e) {}
                    }
                """.trimIndent()
            )
        )
        assertTrue(unboundResult.totalErrors > 0, "Unqualified Dist.CLIENT must be rejected as unbound")
    }

    @Test
    fun `jspecify annotations stage jarjar dependency and Apache license while unrelated Nullable is untouched`() {
        val (project, result) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\n",
                "build.gradle" to """
                    plugins {
                        id 'net.neoforged.moddev' version '2.0.148'
                    }
                    neoForge { version = project.neo_version }
                    java.toolchain.languageVersion = JavaLanguageVersion.of(25)
                    dependencies {
                    }
                """.trimIndent(),
                "src/main/java/com/example/NullMarkedApi.java" to """
                    package com.example;
                    import org.jspecify.annotations.Nullable;
                    public class NullMarkedApi {
                        public @Nullable String value() { return null; }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))
        val buildText = project.resolve("build.gradle").readText()
        assertTrue("org.jspecify:jspecify:1.0.0" in buildText, buildText)
        assertTrue(project.resolve("src/main/resources/META-INF/modporter/jspecify-1.0.0/Apache-2.0.txt").toFile().isFile)

        val (unrelated, unrelatedRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\n",
                "build.gradle" to """
                    plugins {
                        id 'net.neoforged.moddev' version '2.0.148'
                    }
                    neoForge { version = project.neo_version }
                    java.toolchain.languageVersion = JavaLanguageVersion.of(25)
                """.trimIndent(),
                "src/main/java/com/example/JetBrainsNull.java" to """
                    package com.example;
                    import org.jetbrains.annotations.Nullable;
                    public class JetBrainsNull {
                        public @Nullable String value() { return null; }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, unrelatedRes.totalErrors, unrelatedRes.passResults.flatMap { it.errors }.joinToString("\n"))
        assertFalse("jspecify" in unrelated.resolve("build.gradle").readText())
    }

    @Test
    fun `list tag getStringOr and getCompoundOrEmpty rewrite proven native calls and reject non-empty defaults`() {
        val (project, result) = runPipeline(
            mapOf(
                "src/main/java/com/example/ListOk.java" to """
                    package com.example;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.nbt.ListTag;
                    public class ListOk {
                        public String readStr(ListTag list, int i) {
                            return list.getStringOr(i, "");
                        }
                        public CompoundTag readObj(ListTag list, int i) {
                            return list.getCompoundOrEmpty(i);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/example/ForeignList.java" to """
                    package com.example;
                    public class ForeignList {
                        public String getStringOr(int i, String d) { return d; }
                        public String read(ForeignList list, int i) { return list.getStringOr(i, "x"); }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))
        val ok = project.resolve("src/main/java/com/example/ListOk.java").readText()
        assertTrue("return list.getString(i);" in ok, ok)
        assertTrue("return list.getCompound(i);" in ok, ok)
        assertFalse("getStringOr" in ok, ok)
        assertFalse("getCompoundOrEmpty" in ok, ok)

        val foreign = project.resolve("src/main/java/com/example/ForeignList.java").readText()
        assertTrue("list.getStringOr(i, \"x\")" in foreign, foreign)

        val (_, badResult) = runPipeline(
            mapOf(
                "src/main/java/com/example/ListBad.java" to """
                    package com.example;
                    import net.minecraft.nbt.ListTag;
                    public class ListBad {
                        public String read(ListTag list, int i) {
                            return list.getStringOr(i, "fallback");
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badResult.totalErrors > 0, "Non-empty ListTag.getStringOr default must be rejected")
    }

    @Test
    fun `metadata pass handles templates directory interpolated dependencies and patch version range and rejects mismatch`() {
        val (project, result) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.98\nmod_id=itemmod\n",
                "src/main/templates/META-INF/neoforge.mods.toml" to """
                    license = "MIT"
                    [[mods]]
                    modId = "itemmod"
                    version = "1.0.0"
                    displayName = "Item Mod"
                    [[dependencies.${'$'}{mod_id}]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26.1.2.90,)"
                    ordering = "AFTER"
                    side = "BOTH"
                    [[dependencies.${'$'}{mod_id}]]
                    modId = "minecraft"
                    type = "required"
                    versionRange = "[26.1.2]"
                    ordering = "AFTER"
                    side = "BOTH"
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))
        val toml = project.resolve("src/main/templates/META-INF/neoforge.mods.toml").readText()
        assertTrue("versionRange = \"[21.1,)\"" in toml, toml)
        assertTrue("versionRange = \"[1.21.1,1.22)\"" in toml, toml)

        val (_, badProp) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.98\nmod_id=other\n",
                "src/main/templates/META-INF/neoforge.mods.toml" to """
                    license = "MIT"
                    [[mods]]
                    modId = "itemmod"
                    version = "1.0.0"
                    displayName = "Item Mod"
                    [[dependencies.${'$'}{mod_id}]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26.1.2.90,)"
                    ordering = "AFTER"
                    side = "BOTH"
                    [[dependencies.${'$'}{mod_id}]]
                    modId = "minecraft"
                    type = "required"
                    versionRange = "[26.1.2]"
                    ordering = "AFTER"
                    side = "BOTH"
                """.trimIndent()
            )
        )
        assertTrue(badProp.totalErrors > 0, "Mismatched template dependency owner must be rejected")
    }

    @Test
    fun `break block event listener rewrites to BlockEvent BreakEvent and leaves foreign BreakBlockEvent untouched`() {
        val (project, result) = runPipeline(
            mapOf(
                "src/main/java/com/example/Listener.java" to """
                    package com.example;
                    import net.neoforged.neoforge.event.level.block.BreakBlockEvent;
                    public class Listener {
                        public static void onBreak(BreakBlockEvent event) {
                            event.getPlayer();
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/example/ForeignEvent.java" to """
                    package com.example;
                    public class ForeignEvent {
                        public static class BreakBlockEvent {}
                        public void handle(BreakBlockEvent e) {}
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))
        val listener = project.resolve("src/main/java/com/example/Listener.java").readText()
        assertTrue("import net.neoforged.neoforge.event.level.BlockEvent.BreakEvent;" in listener, listener)
        assertTrue("public static void onBreak(BreakEvent event)" in listener, listener)
        val foreign = project.resolve("src/main/java/com/example/ForeignEvent.java").readText()
        assertTrue("public static class BreakBlockEvent {}" in foreign, foreign)
        assertTrue("BlockEvent.BreakEvent" !in foreign && "import " !in foreign, foreign)
    }

    @Test
    fun `jspecify adds dependency inside commented NeoForge MDK dependencies block`() {
        val (project, result) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.98\n",
                "build.gradle" to """
                    plugins {
                        id 'net.neoforged.moddev' version '2.0.146'
                    }
                    neoForge { version = project.neo_version }
                    java.toolchain.languageVersion = JavaLanguageVersion.of(25)
                    dependencies {
                        // Example comment
                    }
                """.trimIndent(),
                "src/main/java/com/example/Api.java" to """
                    package com.example;
                    import org.jspecify.annotations.NonNull;
                    public class Api {
                        public @NonNull String ok() { return "x"; }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))
        val buildText = project.resolve("build.gradle").readText()
        assertTrue("implementation(jarJar(\"org.jspecify:jspecify:1.0.0\")" in buildText, buildText)
    }

    @Test
    fun `item apis backport boat tooltipDisplay and Tool true while rejecting Tool false and tooltipDisplay read`() {
        val (project, result) = runPipeline(
            mapOf(
                "src/main/java/com/example/MyItem.java" to """
                    package com.example;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.world.entity.vehicle.boat.Boat;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.TooltipFlag;
                    import net.minecraft.world.item.component.Tool;
                    import net.minecraft.world.item.component.TooltipDisplay;
                    import java.util.List;
                    import java.util.function.Consumer;
                    public class MyItem extends Item {
                        public MyItem(Properties props) {
                            super(props.component(null, new Tool(List.of(), 1.0F, 1, true)));
                        }
                        @Override
                        public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, TooltipDisplay display, Consumer<Component> out, TooltipFlag flag) {
                            super.appendHoverText(stack, ctx, display, out, flag);
                            out.accept(Component.literal("hi"));
                        }
                        public boolean isBoat(Object o) { return o instanceof Boat; }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))
        val code = project.resolve("src/main/java/com/example/MyItem.java").readText()
        assertTrue("import net.minecraft.world.entity.vehicle.Boat;" in code, code)
        assertTrue("new Tool(List.of(), 1.0F, 1)" in code, code)
        assertTrue("java.util.List<net.minecraft.network.chat.Component> out" in code, code)
        assertTrue("super.appendHoverText(stack, ctx, out, flag);" in code, code)
        assertTrue("out.add(Component.literal(\"hi\"));" in code, code)
        assertFalse("TooltipDisplay" in code, code)

        val (_, badTool) = runPipeline(
            mapOf(
                "src/main/java/com/example/BadTool.java" to """
                    package com.example;
                    import net.minecraft.world.item.component.Tool;
                    import java.util.List;
                    public class BadTool {
                        public Tool make() { return new Tool(List.of(), 1.0F, 1, false); }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badTool.totalErrors > 0, "Tool(..., false) must be rejected")

        val (_, badTooltip) = runPipeline(
            mapOf(
                "src/main/java/com/example/BadTooltip.java" to """
                    package com.example;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.TooltipFlag;
                    import net.minecraft.world.item.component.TooltipDisplay;
                    import java.util.function.Consumer;
                    public class BadTooltip extends Item {
                        public BadTooltip(Properties p) { super(p); }
                        @Override
                        public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, TooltipDisplay display, Consumer<Component> out, TooltipFlag flag) {
                            if (display.hideTooltip()) return;
                            out.accept(Component.literal("x"));
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badTooltip.totalErrors > 0, "Reading TooltipDisplay must be rejected")
    }

    @Test
    fun `relocated same-simple-name import rewrites Minecart without self-collision`() {
        val (project, result) = runPipeline(
            mapOf(
                "src/main/java/com/example/VehicleCheck.java" to """
                    package com.example;
                    import net.minecraft.world.entity.vehicle.minecart.Minecart;
                    public class VehicleCheck {
                        public boolean check(Object o) { return o instanceof Minecart; }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))
        val code = project.resolve("src/main/java/com/example/VehicleCheck.java").readText()
        assertTrue("import net.minecraft.world.entity.vehicle.Minecart;" in code, code)
        assertFalse("vehicle.minecart.Minecart" in code, code)
    }

    @Test
    fun `unrelated name and id methods remain untouched without GameProfile receiver`() {
        val (project, result) = runPipeline(
            mapOf(
                "src/main/java/com/example/Person.java" to """
                    package com.example;
                    public record Person(String name, String id) {
                        public String label(Person p) { return p.name() + ":" + p.id(); }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))
        val code = project.resolve("src/main/java/com/example/Person.java").readText()
        assertTrue("p.name() + \":\" + p.id()" in code, code)
    }

    @Test
    fun `recipe ingredients admit proven mod-owned items compound alternatives and safe counts while rejecting foreign and tags`() {
        val (project, okResult) = runPipeline(
            mapOf(
                "src/main/java/com/example/mymod/MyMod.java" to """
                    package com.example.mymod;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.minecraft.world.item.Item;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    @Mod(MyMod.MODID)
                    public class MyMod {
                        public static final String MODID = "mymod";
                        public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(BuiltInRegistries.ITEM, MODID);
                        static {
                            ITEMS.register("spell", () -> new Item(new Item.Properties()));
                            ITEMS.register("book", () -> new Item(new Item.Properties().stacksTo(1)));
                        }
                    }
                """.trimIndent(),
                "src/main/resources/data/mymod/recipe/spell.json" to """
                    {"type":"minecraft:crafting_shapeless","category":"misc","ingredients":["minecraft:paper","minecraft:ink_sac"],"result":{"id":"mymod:spell","count":3}}
                """.trimIndent(),
                "src/main/resources/data/mymod/recipe/book.json" to """
                    {"type":"minecraft:crafting_shapeless","category":"misc","ingredients":["mymod:spell",{"neoforge:ingredient_type":"neoforge:compound","children":["minecraft:pumpkin","minecraft:carved_pumpkin"]}],"result":{"id":"mymod:book"}}
                """.trimIndent()
            )
        )
        assertEquals(0, okResult.totalErrors, okResult.passResults.flatMap { it.errors }.joinToString("\n"))
        val spellJson = project.resolve("src/main/resources/data/mymod/recipe/spell.json").readText()
        assertTrue("\"item\": \"minecraft:paper\"" in spellJson, spellJson)
        assertTrue("\"count\": 3" in spellJson, spellJson)
        val bookJson = project.resolve("src/main/resources/data/mymod/recipe/book.json").readText()
        assertTrue("\"item\": \"mymod:spell\"" in bookJson, bookJson)
        assertTrue("\"item\": \"minecraft:pumpkin\"" in bookJson && "\"item\": \"minecraft:carved_pumpkin\"" in bookJson, bookJson)

        val (_, badForeign) = runPipeline(
            mapOf(
                "src/main/resources/data/mymod/recipe/bad.json" to """
                    {"type":"minecraft:crafting_shapeless","category":"misc","ingredients":["othermod:unknown"],"result":{"id":"minecraft:torch"}}
                """.trimIndent()
            )
        )
        assertTrue(badForeign.totalErrors > 0, "Foreign unproven item must be rejected")

        val (_, badTag) = runPipeline(
            mapOf(
                "src/main/resources/data/mymod/recipe/badtag.json" to """
                    {"type":"minecraft:crafting_shapeless","category":"misc","ingredients":["#minecraft:planks"],"result":{"id":"minecraft:torch"}}
                """.trimIndent()
            )
        )
        assertTrue(badTag.totalErrors > 0, "Tag ingredient without membership proof must be rejected")
    }

    @Test
    fun `metadata pass resolves mixins from sibling resources when toml lives in templates and rejects missing`() {
        val (_, okResult) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\nmod_id=mixmod\n",
                "src/main/resources/mixmod.mixins.json" to """{"required":true,"package":"com.example.mixin","mixins":[]}""",
                "src/main/templates/META-INF/neoforge.mods.toml" to """
                    license = "MIT"
                    [[mods]]
                    modId = "mixmod"
                    version = "1.0.0"
                    displayName = "Mix Mod"
                    [[mixins]]
                    config = "mixmod.mixins.json"
                    [[dependencies.mixmod]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26.1.2.90,)"
                    ordering = "AFTER"
                    side = "BOTH"
                    [[dependencies.mixmod]]
                    modId = "minecraft"
                    type = "required"
                    versionRange = "[26.1.2]"
                    ordering = "AFTER"
                    side = "BOTH"
                """.trimIndent()
            )
        )
        assertEquals(0, okResult.totalErrors, okResult.passResults.flatMap { it.errors }.joinToString("\n"))

        val (_, badMissing) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\nmod_id=mixmod\n",
                "src/main/templates/META-INF/neoforge.mods.toml" to """
                    license = "MIT"
                    [[mods]]
                    modId = "mixmod"
                    version = "1.0.0"
                    displayName = "Mix Mod"
                    [[mixins]]
                    config = "absent.mixins.json"
                    [[dependencies.mixmod]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26.1.2.90,)"
                    ordering = "AFTER"
                    side = "BOTH"
                    [[dependencies.mixmod]]
                    modId = "minecraft"
                    type = "required"
                    versionRange = "[26.1.2]"
                    ordering = "AFTER"
                    side = "BOTH"
                """.trimIndent()
            )
        )
        assertTrue(badMissing.totalErrors > 0, "Missing mixin JSON must still be rejected")
    }

    @Test
    fun `appendHoverText rewrites same-file static bridge helper pass-through and rejects helper reading TooltipDisplay`() {
        val (project, okResult) = runPipeline(
            mapOf(
                "src/main/java/com/example/BridgeItem.java" to """
                    package com.example;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.TooltipFlag;
                    import net.minecraft.world.item.component.TooltipDisplay;
                    import java.util.function.Consumer;
                    public class BridgeItem extends Item {
                        public BridgeItem(Properties p) { super(p); }
                        @Override
                        public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, TooltipDisplay display, Consumer<Component> out, TooltipFlag flag) {
                            ClientBridge.appendHover(stack, ctx, display, out, flag);
                        }
                        private static final class ClientBridge {
                            private static void appendHover(ItemStack stack, Item.TooltipContext ctx, TooltipDisplay display, Consumer<Component> out, TooltipFlag flag) {
                                out.accept(Component.literal("bridge"));
                            }
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okResult.totalErrors, okResult.passResults.flatMap { it.errors }.joinToString("\n"))
        val code = project.resolve("src/main/java/com/example/BridgeItem.java").readText()
        assertFalse("TooltipDisplay" in code, code)
        assertTrue("ClientBridge.appendHover(stack, ctx, out, flag);" in code, code)
        assertTrue("out.add(Component.literal(\"bridge\"));" in code, code)

        val (_, badHelper) = runPipeline(
            mapOf(
                "src/main/java/com/example/BadBridgeItem.java" to """
                    package com.example;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.TooltipFlag;
                    import net.minecraft.world.item.component.TooltipDisplay;
                    import java.util.function.Consumer;
                    public class BadBridgeItem extends Item {
                        public BadBridgeItem(Properties p) { super(p); }
                        @Override
                        public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, TooltipDisplay display, Consumer<Component> out, TooltipFlag flag) {
                            ClientBridge.appendHover(stack, ctx, display, out, flag);
                        }
                        private static final class ClientBridge {
                            private static void appendHover(ItemStack stack, Item.TooltipContext ctx, TooltipDisplay display, Consumer<Component> out, TooltipFlag flag) {
                                if (display.hideTooltip()) return;
                                out.accept(Component.literal("bridge"));
                            }
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badHelper.totalErrors > 0, "Bridge helper reading TooltipDisplay must be rejected")
    }

    @Test
    fun `post-rewrite target owner check passes valid 1_21_1 imports and refuses 26_1_2-only imports`() {
        val (_, okResult) = runPipeline(
            mapOf(
                "src/main/java/com/example/Valid1211.java" to """
                    package com.example;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.world.entity.SpawnGroupData;
                    import net.minecraft.world.item.Item;
                    public class Valid1211 extends Item {
                        public Valid1211(Properties p) { super(p); }
                        public ResourceLocation id() { return ResourceLocation.fromNamespaceAndPath("ex", "ok"); }
                        public SpawnGroupData data(SpawnGroupData d) { return d; }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okResult.totalErrors, okResult.passResults.flatMap { it.errors }.joinToString("\n"))

        val (_, badRender) = runPipeline(
            mapOf(
                "src/main/java/com/example/BadRender2612.java" to """
                    package com.example;
                    import net.minecraft.client.renderer.SubmitNodeCollector;
                    public class BadRender2612 {
                        public Object ref(SubmitNodeCollector c) { return c; }
                    }
                """.trimIndent()
            )
        )
        val renderErrs = badRender.passResults.flatMap { it.errors }
        assertTrue(renderErrs.any { "SubmitNodeCollector" in it && "Unsupported 26.1.2 API" in it }, renderErrs.joinToString("\n"))

        val (_, badStorage) = runPipeline(
            mapOf(
                "src/main/java/com/example/BadStorage2612.java" to """
                    package com.example;
                    import net.minecraft.world.level.storage.ValueInput;
                    public class BadStorage2612 {
                        public Object ref(ValueInput v) { return v; }
                    }
                """.trimIndent()
            )
        )
        val storageErrs = badStorage.passResults.flatMap { it.errors }
        assertTrue(storageErrs.any { "ValueInput" in it && "Unsupported 26.1.2 API" in it }, storageErrs.joinToString("\n"))
    }

    @Test
    fun `verified forward-generated shims restore under independent artifact contract without promoting native 26_1_2 APIs`() {
        val spdx = "// SPDX-License-Identifier: Apache-2.0\n"
        val (okProj, okRes) = runPipeline(
            mapOf(
                "src/main/java/com/modporter/generated/ex/v2612/inventory/LegacyInventoryLists.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.inventory;
                    import net.minecraft.core.NonNullList;
                    import net.minecraft.world.entity.player.Inventory;
                    import net.minecraft.world.item.ItemStack;
                    public final class LegacyInventoryLists {
                        public static NonNullList<ItemStack> armor(Inventory inventory) { return view(inventory, Inventory.INVENTORY_SIZE, 4); }
                        public static NonNullList<ItemStack> offhand(Inventory inventory) { return view(inventory, Inventory.SLOT_OFFHAND, 1); }
                        private static NonNullList<ItemStack> view(Inventory inventory, int f, int s) { return null; }
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/recipes/LegacyRecipeSerializers.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.recipes;
                    public final class LegacyRecipeSerializers {
                        public static <T extends net.minecraft.world.item.crafting.CraftingRecipe> net.minecraft.world.item.crafting.RecipeSerializer<T> simple(java.util.function.Function<net.minecraft.world.item.crafting.CraftingBookCategory, T> factory) {
                            return CraftingBookCategory.CODEC.fieldOf("category") != null ? CraftingBookCategory.STREAM_CODEC : null;
                        }
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/transfer/LegacyItemHandler.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.transfer;
                    import net.minecraft.world.item.ItemStack;
                    import net.neoforged.neoforge.transfer.ResourceHandler;
                    import net.neoforged.neoforge.transfer.access.ItemAccess;
                    import net.neoforged.neoforge.transfer.item.ItemResource;
                    public interface LegacyItemHandler extends net.neoforged.neoforge.items.IItemHandler, ResourceHandler<ItemResource> {
                        static LegacyItemHandler of(ItemStack stack) {
                            if (stack.isEmpty()) return null;
                            var h = ItemAccess.forStack(stack).getCapability(Capabilities.Item.ITEM);
                            return null;
                        }
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/block/LegacyBlockPropertyCopies.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.block;
                    import net.minecraft.world.level.block.state.BlockBehaviour;
                    public final class LegacyBlockPropertyCopies {
                        public static BlockBehaviour.Properties ofFullCopy(BlockBehaviour block) { return BlockBehaviour.Properties.ofFullCopy(block); }
                        public static BlockBehaviour.Properties ofLegacyCopy(BlockBehaviour block) { return BlockBehaviour.Properties.ofLegacyCopy(block); }
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/entity/LegacyWaterQueries.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.entity;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.level.block.Blocks;
                    public final class LegacyWaterQueries {
                        public static boolean isInWaterOrBubble(Entity entity) { return entity.isInWater() || entity.getInBlockState().is(Blocks.BUBBLE_COLUMN); }
                        public static boolean isInWaterRainOrBubble(Entity entity) { return entity.isInWater(); }
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/nbt/LegacyNbt.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.nbt;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.nbt.ListTag;
                    public final class LegacyNbt {
                        public static final int ANY_NUMERIC_TAG = 99;
                        public static void putIntArray(CompoundTag tag, String key, java.util.List<Integer> values) {}
                        public static boolean contains(CompoundTag tag, String key, int requestedType) { return false; }
                        public static ListTag getList(CompoundTag tag, String key, int elementType) { return new ListTag(); }
                    }
                """.trimIndent()),
                "src/main/java/com/ex/UseShims.java" to """
                    package com.ex;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.player.Inventory;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.level.block.Block;
                    public class UseShims {
                        public void demo(Inventory inv, ItemStack st, Block b, Entity e, CompoundTag tag) {
                            var a = com.modporter.generated.ex.v2612.inventory.LegacyInventoryLists.offhand(inv);
                            var s = com.modporter.generated.ex.v2612.recipes.LegacyRecipeSerializers.simple(cat -> null);
                            var h = com.modporter.generated.ex.v2612.transfer.LegacyItemHandler.of(st);
                            var p = com.modporter.generated.ex.v2612.block.LegacyBlockPropertyCopies.ofFullCopy(b);
                            boolean w = com.modporter.generated.ex.v2612.entity.LegacyWaterQueries.isInWaterRainOrBubble(e);
                            boolean c = com.modporter.generated.ex.v2612.nbt.LegacyNbt.contains(tag, "k", 1);
                            var l = com.modporter.generated.ex.v2612.nbt.LegacyNbt.getList(tag, "k", 10);
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val out = okProj.resolve("src/main/java/com/ex/UseShims.java").readText()
        assertTrue("(inv).offhand" in out, out)
        assertTrue("SimpleCraftingRecipeSerializer<>(cat -> null)" in out, out)
        assertTrue("Capabilities.ItemHandler.ITEM" in out, out)
        assertTrue("BlockBehaviour.Properties.ofFullCopy(b)" in out, out)
        assertTrue("(e).isInWaterRainOrBubble()" in out, out)
        assertTrue("(tag).contains(\"k\", 1)" in out && "(tag).getList(\"k\", 10)" in out, out)
        assertTrue(!java.nio.file.Files.exists(okProj.resolve("src/main/java/com/modporter/generated/ex/v2612/transfer/LegacyItemHandler.java")))

        // Negative 1: tampered shim is refused untouched
        val (_, badTampered) = runPipeline(
            mapOf(
                "src/main/java/com/modporter/generated/ex/v2612/inventory/LegacyInventoryLists.java" to """
                    package com.modporter.generated.ex.v2612.inventory;
                    public final class LegacyInventoryLists { public static Object offhand(Object i) { return null; } }
                """.trimIndent()
            )
        )
        assertTrue(badTampered.passResults.flatMap { it.errors }.any { "Tampered or unrecognized" in it })

        // Negative 2: unproven method on valid LegacyNbt keeps shim & refuses
        val (_, badPartialNbt) = runPipeline(
            mapOf(
                "src/main/java/com/modporter/generated/ex/v2612/nbt/LegacyNbt.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.nbt;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.nbt.ListTag;
                    import net.minecraft.world.level.storage.ValueInput;
                    public final class LegacyNbt {
                        public static final int ANY_NUMERIC_TAG = 99;
                        public static void putIntArray(CompoundTag tag, String key, java.util.List<Integer> values) {}
                        public static boolean contains(CompoundTag tag, String key, int requestedType) { return false; }
                        public static ListTag getList(CompoundTag tag, String key, int elementType) { return new ListTag(); }
                        public static Object parseOptionalItem(ValueInput in) { return in; }
                    }
                """.trimIndent()),
                "src/main/java/com/ex/UsePartial.java" to """
                    package com.ex;
                    public class UsePartial {
                        public Object x() { return com.modporter.generated.ex.v2612.nbt.LegacyNbt.parseOptionalItem(null); }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badPartialNbt.passResults.flatMap { it.errors }.any { "ValueInput" in it && "Unsupported 26.1.2 API" in it })

        // Negative 3: direct native 26.1.2 transfer API import is NOT promoted and remains refused
        val (_, badNative) = runPipeline(
            mapOf(
                "src/main/java/com/ex/DirectTransfer.java" to """
                    package com.ex;
                    import net.neoforged.neoforge.transfer.ResourceHandler;
                    public class DirectTransfer { public Object ref(ResourceHandler<?> h) { return h; } }
                """.trimIndent()
            )
        )
        assertTrue(badNative.passResults.flatMap { it.errors }.any { "ResourceHandler" in it && "Unsupported 26.1.2 API" in it })

        // Negative 4: 2-arg LegacyBlockPropertyCopies.ofFullCopy(sideEffect(), b) must not drop qualifier
        val (twoArgProj, badTwoArg) = runPipeline(
            mapOf(
                "src/main/java/com/modporter/generated/ex/v2612/block/LegacyBlockPropertyCopies.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.block;
                    import net.minecraft.world.level.block.state.BlockBehaviour;
                    public final class LegacyBlockPropertyCopies {
                        public static BlockBehaviour.Properties ofFullCopy(BlockBehaviour block) { return BlockBehaviour.Properties.ofFullCopy(block); }
                        public static BlockBehaviour.Properties ofLegacyCopy(BlockBehaviour block) { return BlockBehaviour.Properties.ofLegacyCopy(block); }
                        public static BlockBehaviour.Properties ofFullCopy(Object evaluatedQualifier, BlockBehaviour block) { return ofFullCopy(block); }
                    }
                """.trimIndent()),
                "src/main/java/com/ex/UseTwoArg.java" to """
                    package com.ex;
                    import net.minecraft.world.level.block.Block;
                    public class UseTwoArg {
                        private Object sideEffect() { return null; }
                        public Object copy(Block b) { return com.modporter.generated.ex.v2612.block.LegacyBlockPropertyCopies.ofFullCopy(sideEffect(), b); }
                    }
                """.trimIndent()
            )
        )
        assertTrue(
            "LegacyBlockPropertyCopies.ofFullCopy(sideEffect(), b)" in twoArgProj.resolve("src/main/java/com/ex/UseTwoArg.java").readText()
        )
        assertTrue(badTwoArg.passResults.flatMap { it.errors }.any { "still has unprovable/unrestored references" in it })

        // Negative 5: certified LegacyNbt with only 1.21.1-valid imports and an unprovable call still fails loudly
        val (_, badBodyOnlyNbt) = runPipeline(
            mapOf(
                "src/main/java/com/modporter/generated/ex/v2612/nbt/LegacyNbt.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.nbt;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.nbt.ListTag;
                    public final class LegacyNbt {
                        public static final int ANY_NUMERIC_TAG = 99;
                        public static void putIntArray(CompoundTag tag, String key, java.util.List<Integer> values) {}
                        public static boolean contains(CompoundTag tag, String key, int requestedType) { return false; }
                        public static ListTag getList(CompoundTag tag, String key, int elementType) { return new ListTag(); }
                        public static Object parseOptionalItem(CompoundTag tag) { return tag; }
                    }
                """.trimIndent()),
                "src/main/java/com/ex/UseBodyOnlyNbt.java" to """
                    package com.ex;
                    import net.minecraft.nbt.CompoundTag;
                    public class UseBodyOnlyNbt {
                        public Object x(CompoundTag tag) { return com.modporter.generated.ex.v2612.nbt.LegacyNbt.parseOptionalItem(tag); }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badBodyOnlyNbt.passResults.flatMap { it.errors }.any { "still has unprovable/unrestored references" in it })
    }

    @Test
    fun `expanded shim clusters A through F restore cleanly under contract while refusing tampered and native 26_1_2 APIs`() {
        val spdx = "// SPDX-License-Identifier: Apache-2.0\n"
        val (proj, res) = runPipeline(
            mapOf(
                // Cluster A: LegacyNbt nested calls
                "src/main/java/com/modporter/generated/ex/v2612/nbt/LegacyNbt.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.nbt;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.nbt.ListTag;
                    import net.minecraft.world.level.storage.ValueInput;
                    public final class LegacyNbt {
                        public static final int ANY_NUMERIC_TAG = 99;
                        public static void putIntArray(CompoundTag tag, String key, java.util.List<Integer> values) {}
                        public static boolean contains(CompoundTag tag, String key, int requestedType) { return false; }
                        public static ListTag getList(CompoundTag tag, String key, int elementType) { return new ListTag(); }
                        public static Object blockEntityTag(Object stack) { return ValueInput.class; }
                    }
                """.trimIndent()),
                // Cluster B: Attachments + INBTSerializable
                "src/main/java/com/modporter/generated/ex/v2612/attachment/INBTSerializable.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.attachment;
                    import net.minecraft.core.HolderLookup;
                    import net.minecraft.nbt.Tag;
                    public interface INBTSerializable<T extends Tag> {
                        T serializeNBT(HolderLookup.Provider provider);
                        void deserializeNBT(HolderLookup.Provider provider, T nbt);
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/attachment/LegacyAttachments.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.attachment;
                    import net.minecraft.world.level.storage.ValueInput;
                    import net.neoforged.neoforge.attachment.AttachmentType;
                    import net.neoforged.neoforge.attachment.IAttachmentSerializer;
                    import java.util.function.Supplier;
                    public final class LegacyAttachments {
                        public static <T extends INBTSerializable<net.minecraft.nbt.CompoundTag>> AttachmentType.Builder<T> serializable(Supplier<T> s) { return null; }
                        private static <T> IAttachmentSerializer<T> ser() { return null; }
                        private static final Class<?> Y = ValueInput.class;
                    }
                """.trimIndent()),
                // Cluster C: LegacyItemVisuals + LegacyPredicateItemModel + LegacyRegisteredItemModel + items/*.json
                "src/main/java/com/modporter/generated/ex/v2612/client/LegacyItemVisuals.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.client;
                    import net.minecraft.client.color.item.ItemTintSource;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.level.ItemLike;
                    import net.minecraft.resources.Identifier;
                    public final class LegacyItemVisuals {
                        public interface PropertyFunction {}
                        public interface ColorFunction {}
                        public static void registerProperty(Item item, Identifier property, PropertyFunction function) {}
                        public static void registerColor(ColorFunction function, ItemLike... items) {}
                        private static final String P = "modporter_legacy_property";
                        private static final String T = "modporter_legacy_tint";
                        private static final Class<?> X = ItemTintSource.class;
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/models/LegacyPredicateItemModel.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.models;
                    import net.minecraft.client.renderer.item.ItemModel;
                    public record LegacyPredicateItemModel(Object a) {
                        private static final String K = "modporter_legacy_overrides";
                        private static final Class<?> X = ItemModel.class;
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/models/LegacyRegisteredItemModel.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.models;
                    import net.minecraft.client.renderer.item.ItemModel;
                    public record LegacyRegisteredItemModel(Object a) {
                        private static final String K = "modporter_legacy_registered_item";
                        private static final Class<?> X = ItemModel.class;
                    }
                """.trimIndent()),
                "src/generated/resources/assets/ex/models/item/wand.json" to """{"parent":"minecraft:item/handheld","textures":{"layer0":"ex:item/wand"}}""",
                "src/generated/resources/assets/ex/items/wand.json" to """{"model":{"type":"ex:modporter_legacy_registered_item","item":"ex:wand","model":{"type":"ex:modporter_legacy_overrides","fallback":{"type":"minecraft:model","model":"ex:item/wand","tints":[{"type":"ex:modporter_legacy_tint","layer":0}]},"overrides":[{"predicates":[{"property":"ex:modporter_legacy_property","id":"ex:on","threshold":1.0}],"model":{"type":"minecraft:model","model":"ex:item/wand_on"}}]}}}""",
                // Cluster D: LegacyBlockOutline
                "src/main/java/com/modporter/generated/ex/v2612/render/LegacyBlockOutline.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.render;
                    import net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent;
                    public final class LegacyBlockOutline {
                        public LegacyBlockOutline(ExtractBlockOutlineRenderStateEvent event) {}
                        public void lineBox(Object b, float r, float g, float bl, float a) {}
                        public void submit() {}
                    }
                """.trimIndent()),
                // Cluster E: static helpers + Cluster F: dead shims (SnbtGrammar, WorldGeometry, ArrowRenderer)
                "src/main/java/com/modporter/generated/ex/v2612/PackedRgb.java" to (spdx + """
                    package com.modporter.generated.ex.v2612;
                    import net.minecraft.world.phys.Vec3;
                    public final class PackedRgb { public static Vec3 fromRGB24(int packed) { return null; } }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/client/entity/LegacyModelParts.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.client.entity;
                    import java.util.stream.Stream;
                    import net.minecraft.client.model.geom.ModelPart;
                    public final class LegacyModelParts {
                        public static void copyFrom(ModelPart target, ModelPart source) {}
                        public static Stream<ModelPart> allParts(ModelPart root) { return null; }
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/nbt/LegacySnbtGrammar.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.nbt;
                    public final class LegacySnbtGrammar<T, C extends T> {
                        public interface Tags<T, C extends T> {}
                        public static <T, C extends T> C parseCompound(String text, Tags<T, C> tags) { return null; }
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/nbt/LegacyRecipeSnbt.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.nbt;
                    public final class LegacyRecipeSnbt {
                        private static final LegacySnbtGrammar.Tags<Tag, CompoundTag> T = null;
                        public static CompoundTag parseTag(String s) { return null; }
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/nbt/LegacyPersistence.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.nbt;
                    import java.util.Optional;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.EntitySpawnReason;
                    import net.minecraft.world.level.Level;
                    public final class LegacyPersistence {
                        public static Optional<Entity> createEntity(CompoundTag tag, Level level) { return Optional.ofNullable(EntitySpawnReason.LOAD).map(x -> null); }
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/entityai/LegacyNearbyEntities.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.entityai;
                    import java.util.List;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.level.EntityGetter;
                    public final class LegacyNearbyEntities {
                        public static <T extends LivingEntity> List<T> find(EntityGetter world, Class<T> type, Object c, Object o, Object b) { return server.getNearbyEntities(type, conditions, origin, bounds); }
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/server/LegacyServerApis.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.server;
                    import net.minecraft.server.permissions.PermissionLevel;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.level.Level;
                    public final class LegacyServerApis {
                        public static long getDayTime(Level level) { return 0; }
                        public static boolean hasPermissions(Player player, int required) { return PermissionLevel.ALL != null; }
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/server/LegacyServerCompat.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.server;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.world.DifficultyInstance;
                    import net.minecraft.world.level.LevelReader;
                    public final class LegacyServerCompat {
                        public static java.nio.file.Path findModResource(Object f, String... p) { return null; }
                        public static DifficultyInstance getCurrentDifficultyAt(LevelReader level, BlockPos pos) { return null; }
                        public static <T> net.minecraft.core.HolderSet<T> getOrCreateTag(Object r, Object t) { return null; }
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/world/LegacyItemDescriptions.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.world;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    public final class LegacyItemDescriptions {
                        public static String getDescriptionId(ItemStack stack) { return ""; }
                        public static String describe(Item item, ItemStack stack) { return ""; }
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/client/LegacyWorldGeometry.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.client;
                    import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
                    public final class LegacyWorldGeometry {
                        private static final String P = "modporter_legacy_after_particles_quads";
                        private static final Class<?> E = RegisterRenderPipelinesEvent.class;
                    }
                """.trimIndent()),
                "src/main/java/com/modporter/generated/ex/v2612/client/entity/LegacyArrowRenderer.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.client.entity;
                    import net.minecraft.client.renderer.entity.state.ArrowRenderState;
                    public abstract class LegacyArrowRenderer<T extends AbstractArrow> extends LegacyEntityRenderer<T> {
                        private static final Class<?> S = ArrowRenderState.class;
                    }
                """.trimIndent()),
                // Mod callers exercising every cluster
                "src/main/java/com/ex/ClusterUsers.java" to """
                    package com.ex;
                    import com.modporter.generated.ex.v2612.attachment.INBTSerializable;
                    import net.minecraft.client.renderer.rendertype.RenderType;
                    import net.minecraft.core.NonNullList;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.phys.AABB;
                    import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
                    public class ClusterUsers implements INBTSerializable<CompoundTag> {
                        public CompoundTag serializeNBT(net.minecraft.core.HolderLookup.Provider p) { return null; }
                        public void deserializeNBT(net.minecraft.core.HolderLookup.Provider p, CompoundTag t) {}
                        public void nbtAndAttach(ItemStack stack, NonNullList<ItemStack> items, net.minecraft.core.HolderLookup.Provider reg) {
                            com.modporter.generated.ex.v2612.nbt.LegacyNbt.saveAllItems(
                                com.modporter.generated.ex.v2612.nbt.LegacyNbt.blockEntityTag(stack), items, reg);
                            com.modporter.generated.ex.v2612.nbt.LegacyNbt.loadAllItems(
                                com.modporter.generated.ex.v2612.nbt.LegacyNbt.blockEntityTag(stack), items, reg,
                                com.modporter.generated.ex.v2612.nbt.LegacyNbt.blockEntityDataVersion(stack));
                            var att = com.modporter.generated.ex.v2612.attachment.LegacyAttachments.serializable(() -> null);
                            var rgb = com.modporter.generated.ex.v2612.PackedRgb.fromRGB24(0x112233);
                            var tag = com.modporter.generated.ex.v2612.nbt.LegacyRecipeSnbt.parseTag("{}");
                            var ent = com.modporter.generated.ex.v2612.nbt.LegacyPersistence.createEntity(new CompoundTag(), null);
                            var near = com.modporter.generated.ex.v2612.entityai.LegacyNearbyEntities.find(null, LivingEntity.class, null, null, null);
                            var dt = com.modporter.generated.ex.v2612.server.LegacyServerApis.getDayTime(null);
                            var hp = com.modporter.generated.ex.v2612.server.LegacyServerApis.hasPermissions(null, 2);
                            var rp = com.modporter.generated.ex.v2612.server.LegacyServerCompat.findModResource(null, "a");
                            var df = com.modporter.generated.ex.v2612.server.LegacyServerCompat.getCurrentDifficultyAt(null, null);
                            var tg = com.modporter.generated.ex.v2612.server.LegacyServerCompat.getOrCreateTag(null, null);
                            var ds = com.modporter.generated.ex.v2612.world.LegacyItemDescriptions.describe(null, stack);
                            com.modporter.generated.ex.v2612.client.entity.LegacyModelParts.copyFrom(null, null);
                            com.modporter.generated.ex.v2612.client.LegacyItemVisuals.registerProperty(null, Identifier.parse("ex:p"), null);
                        }
                        public static void registerItemColors(FMLClientSetupEvent event) {
                            if (false) throw new NoSuchMethodError("Client-only method: net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item");
                            ModporterClientOnly.reg(event);
                        }
                        private static final class ModporterClientOnly {
                            static void reg(FMLClientSetupEvent event) {
                                com.modporter.generated.ex.v2612.client.LegacyItemVisuals.registerColor((s, l) -> -1, (Item) null);
                            }
                        }
                        public void onOutline(net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent event) {
                            com.modporter.generated.ex.v2612.render.LegacyBlockOutline out = new com.modporter.generated.ex.v2612.render.LegacyBlockOutline(event);
                            if (event.getHitResult() == null) { out.submit(); return; }
                            var e = event.getCamera().entity();
                            out.lineBox(new AABB(0,0,0,1,1,1), 0, 0, 0, 1);
                            out.cancel(true);
                            out.submit();
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val code = proj.resolve("src/main/java/com/ex/ClusterUsers.java").readText()
        assertTrue("net.neoforged.neoforge.common.util.INBTSerializable" in code, code)
        val compactCode = code.replace(Regex("\\s+"), "")
        assertTrue("net.minecraft.world.ContainerHelper.saveAllItems((stack).getOrDefault(" in compactCode, code)
        assertTrue("net.minecraft.world.ContainerHelper.loadAllItems((stack).getOrDefault(" in compactCode, code)
        assertTrue("net.neoforged.neoforge.attachment.AttachmentType.serializable(" in code, code)
        assertTrue("net.minecraft.client.renderer.item.ItemProperties.register(" in code, code)
        assertTrue("RegisterColorHandlersEvent.Item" in code && "(event).register(" in code, code)
        assertTrue("RenderHighlightEvent.Block" in code && "event.getTarget()" in code && "event.getCamera().getEntity()" in code && "LevelRenderer.renderLineBox(" in code && "event.setCanceled(true)" in code, code)
        assertTrue("net.minecraft.world.phys.Vec3.fromRGB24(" in code, code)
        assertTrue("net.minecraft.nbt.TagParser.parseTag(" in code, code)
        assertTrue("net.minecraft.world.entity.EntityType.create(" in code, code)
        assertTrue("(null).getNearbyEntities(" in code && "(null).getDayTime()" in code && "(null).hasPermissions(2)" in code, code)
        assertTrue("(null).findResource(\"a\")" in code && "(null).getCurrentDifficultyAt(null)" in code && "(null).getOrCreateTag(null)" in code, code)
        assertTrue("(null).getDescriptionId(stack)" in code && "(null).copyFrom(null)" in code, code)
        assertFalse("com.modporter.generated." in code, code)
        assertFalse(java.nio.file.Files.exists(proj.resolve("src/generated/resources/assets/ex/items/wand.json")))
        val restoredModel = proj.resolve("src/generated/resources/assets/ex/models/item/wand.json").readText()
        assertTrue("\"overrides\"" in restoredModel && "\"ex:on\": 1.0" in restoredModel && "\"ex:item/wand_on\"" in restoredModel, restoredModel)
        assertFalse(java.nio.file.Files.exists(proj.resolve("src/main/java/com/modporter/generated/ex/v2612/nbt/LegacySnbtGrammar.java")))
        assertFalse(java.nio.file.Files.exists(proj.resolve("src/main/java/com/modporter/generated/ex/v2612/client/LegacyWorldGeometry.java")))
        assertFalse(java.nio.file.Files.exists(proj.resolve("src/main/java/com/modporter/generated/ex/v2612/client/entity/LegacyArrowRenderer.java")))
        assertFalse(java.nio.file.Files.exists(proj.resolve("src/main/java/com/modporter/generated/ex/v2612/attachment/INBTSerializable.java")))
        assertFalse(java.nio.file.Files.exists(proj.resolve("src/main/java/com/modporter/generated/ex/v2612/attachment/LegacyAttachments.java")))

        // Negative: non-restorable native 26.1.2 items/*.json keeps LegacyRegisteredItemModel and fails loudly
        val (_, badNativeItem) = runPipeline(
            mapOf(
                "src/main/java/com/modporter/generated/ex/v2612/models/LegacyRegisteredItemModel.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.models;
                    import net.minecraft.client.renderer.item.ItemModel;
                    public record LegacyRegisteredItemModel(Object a) {
                        private static final String K = "modporter_legacy_registered_item";
                        private static final Class<?> X = ItemModel.class;
                    }
                """.trimIndent()),
                "src/main/resources/assets/ex/items/custom.json" to """{"model":{"type":"minecraft:select","property":"minecraft:trim_material","cases":[]}}"""
            )
        )
        assertTrue(badNativeItem.passResults.flatMap { it.errors }.any { "Unsupported 26.1.2 item model definition" in it })

        // Negative: LegacyBlockOutline.transformedShape must NOT be restored and must fail loudly
        val (_, badOutline) = runPipeline(
            mapOf(
                "src/main/java/com/modporter/generated/ex/v2612/render/LegacyBlockOutline.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.render;
                    import net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent;
                    public final class LegacyBlockOutline {
                        public LegacyBlockOutline(ExtractBlockOutlineRenderStateEvent event) {}
                        public void lineBox(Object b, float r, float g, float bl, float a) {}
                        public void transformedShape(Object p, Object s, int c) {}
                        public void submit() {}
                    }
                """.trimIndent()),
                "src/main/java/com/ex/BadOutline.java" to """
                    package com.ex;
                    public class BadOutline {
                        public void on(net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent event) {
                            com.modporter.generated.ex.v2612.render.LegacyBlockOutline out = new com.modporter.generated.ex.v2612.render.LegacyBlockOutline(event);
                            out.transformedShape(null, null, 0);
                            out.submit();
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badOutline.passResults.flatMap { it.errors }.any { "ExtractBlockOutlineRenderStateEvent" in it })

        // Negative: LegacyBlockOutline.shape must NOT be restored (LevelRenderer.renderShape is private in 1.21.1)
        val (_, badShapeOutline) = runPipeline(
            mapOf(
                "src/main/java/com/modporter/generated/ex/v2612/render/LegacyBlockOutline.java" to (spdx + """
                    package com.modporter.generated.ex.v2612.render;
                    import net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent;
                    public final class LegacyBlockOutline {
                        public LegacyBlockOutline(ExtractBlockOutlineRenderStateEvent event) {}
                        public void lineBox(Object b, float r, float g, float bl, float a) {}
                        public void shape(Object s, double x, double y, double z, float r, float g, float bl, float a) {}
                        public void submit() {}
                    }
                """.trimIndent()),
                "src/main/java/com/ex/BadShapeOutline.java" to """
                    package com.ex;
                    public class BadShapeOutline {
                        public void on(net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent event) {
                            com.modporter.generated.ex.v2612.render.LegacyBlockOutline out = new com.modporter.generated.ex.v2612.render.LegacyBlockOutline(event);
                            out.shape(null, 0, 0, 0, 0, 0, 0, 1);
                            out.submit();
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badShapeOutline.passResults.flatMap { it.errors }.any { "ExtractBlockOutlineRenderStateEvent" in it })

        // Negative: direct native 26.1.2 imports remain refused
        for (fqn in listOf(
            "net.minecraft.world.level.storage.ValueInput",
            "net.minecraft.client.color.item.ItemTintSource",
            "net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent",
            "net.minecraft.client.renderer.RenderPipelines",
            "net.neoforged.neoforge.transfer.ResourceHandler",
            "net.minecraft.server.permissions.PermissionLevel"
        )) {
            val simple = fqn.substringAfterLast('.')
            val (_, bad) = runPipeline(
                mapOf("src/main/java/com/ex/Direct_$simple.java" to "package com.ex; import $fqn; public class Direct_$simple { public Class<?> c() { return $simple.class; } }")
            )
            assertTrue(bad.passResults.flatMap { it.errors }.any { fqn in it && "Unsupported 26.1.2 API" in it }, "Expected refusal for $fqn")
        }
    }

    @Test
    fun `native 26_1_2 plain model and display_context select backport strictly and refuse invalid shapes`() {
        val (okProj, okRes) = runPipeline(
            mapOf(
                "src/main/resources/assets/ex/items/plain.json" to """{"model":{"type":"minecraft:model","model":"ex:item/plain"}}""",
                "src/main/resources/assets/ex/models/item/plain.json" to """{"parent":"minecraft:item/generated","textures":{"layer0":"ex:item/plain"}}""",
                "src/main/resources/assets/ex/items/alias.json" to """{"model":{"type":"minecraft:model","model":"ex:item/plain"}}""",
                "src/main/resources/assets/ex/items/held.json" to """
                    {
                      "model": {
                        "type": "minecraft:select",
                        "property": "minecraft:display_context",
                        "cases": [
                          {
                            "when": ["thirdperson_righthand", "thirdperson_lefthand", "firstperson_righthand", "firstperson_lefthand"],
                            "model": {"type": "minecraft:model", "model": "ex:item/held_in_hand"}
                          }
                        ],
                        "fallback": {"type": "minecraft:model", "model": "ex:item/held"}
                      }
                    }
                """.trimIndent(),
                "src/main/resources/assets/ex/models/item/held.json" to """{"parent":"minecraft:item/generated","textures":{"layer0":"ex:item/held"}}""",
                "src/main/resources/assets/ex/models/item/held_in_hand.json" to """{"parent":"item/generated","textures":{"layer0":"ex:item/held_big"}}"""
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        assertFalse(java.nio.file.Files.exists(okProj.resolve("src/main/resources/assets/ex/items/plain.json")))
        assertFalse(java.nio.file.Files.exists(okProj.resolve("src/main/resources/assets/ex/items/alias.json")))
        assertFalse(java.nio.file.Files.exists(okProj.resolve("src/main/resources/assets/ex/items/held.json")))
        val aliasModel = okProj.resolve("src/main/resources/assets/ex/models/item/alias.json").readText()
        assertTrue("\"parent\": \"ex:item/plain\"" in aliasModel, aliasModel)
        val heldModel = okProj.resolve("src/main/resources/assets/ex/models/item/held.json").readText()
        assertTrue("\"loader\": \"neoforge:separate_transforms\"" in heldModel, heldModel)
        assertTrue("\"gui_light\": \"front\"" in heldModel, heldModel)
        assertTrue("\"base\":" in heldModel && "\"layer0\": \"ex:item/held\"" in heldModel, heldModel)
        assertTrue("\"thirdperson_righthand\":" in heldModel && "\"firstperson_lefthand\":" in heldModel, heldModel)
        assertTrue("\"parent\": \"ex:item/held_in_hand\"" in heldModel, heldModel)

        // Negatives: component property, tints, duplicate when, unknown context, missing fallback, missing referenced model
        val badCases = listOf(
            "component_prop" to """{"model":{"type":"minecraft:select","property":"minecraft:component","cases":[],"fallback":{"type":"minecraft:model","model":"ex:item/x"}}}""",
            "with_tints" to """{"model":{"type":"minecraft:select","property":"minecraft:display_context","cases":[{"when":"gui","model":{"type":"minecraft:model","model":"ex:item/other","tints":[]}}],"fallback":{"type":"minecraft:model","model":"ex:item/x"}}}""",
            "dup_context" to """{"model":{"type":"minecraft:select","property":"minecraft:display_context","cases":[{"when":["gui","gui"],"model":{"type":"minecraft:model","model":"ex:item/other"}}],"fallback":{"type":"minecraft:model","model":"ex:item/x"}}}""",
            "bad_context" to """{"model":{"type":"minecraft:select","property":"minecraft:display_context","cases":[{"when":"unknown_ctx","model":{"type":"minecraft:model","model":"ex:item/other"}}],"fallback":{"type":"minecraft:model","model":"ex:item/x"}}}""",
            "missing_fallback" to """{"model":{"type":"minecraft:select","property":"minecraft:display_context","cases":[{"when":"gui","model":{"type":"minecraft:model","model":"ex:item/other"}}]}}""",
            "missing_target" to """{"model":{"type":"minecraft:select","property":"minecraft:display_context","cases":[{"when":"gui","model":{"type":"minecraft:model","model":"ex:item/nope"}}],"fallback":{"type":"minecraft:model","model":"ex:item/x"}}}"""
        )
        for ((label, json) in badCases) {
            val (_, badRes) = runPipeline(
                mapOf(
                    "src/main/resources/assets/ex/items/x.json" to json,
                    "src/main/resources/assets/ex/models/item/x.json" to """{"parent":"item/generated"}""",
                    "src/main/resources/assets/ex/models/item/other.json" to """{"parent":"item/generated"}"""
                )
            )
            assertTrue(
                badRes.passResults.flatMap { it.errors }.any { "Unsupported 26.1.2 item model definition" in it },
                "Expected refusal for $label"
            )
        }
    }

    @Test
    fun `javadoc mentions between certified shims do not create phantom reference cycles while live code refs still refuse`() {
        val spdx = "// SPDX-License-Identifier: Apache-2.0\n"
        val inbt = spdx + """
            package com.modporter.generated.ex.v2612.attachment;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.Tag;
            /**
             * Reached through {@code LegacyAttachments} with 1.21.1 compound and registries.
             */
            public interface INBTSerializable<T extends Tag> {
                T serializeNBT(HolderLookup.Provider provider);
                void deserializeNBT(HolderLookup.Provider provider, T nbt);
            }
        """.trimIndent()
        val legacyAttachments = spdx + """
            package com.modporter.generated.ex.v2612.attachment;
            import net.minecraft.world.level.storage.ValueInput;
            import net.neoforged.neoforge.attachment.AttachmentType;
            import net.neoforged.neoforge.attachment.IAttachmentSerializer;
            import java.util.function.Supplier;
            public final class LegacyAttachments {
                public static <T extends INBTSerializable<net.minecraft.nbt.CompoundTag>> AttachmentType.Builder<T> serializable(Supplier<T> s) { return null; }
                private static <T> IAttachmentSerializer<T> ser() { return null; }
                private static final Class<?> Y = ValueInput.class;
            }
        """.trimIndent()

        // Positive: Javadoc mention inside INBTSerializable does not pin LegacyAttachments after IBehaviorData is restored.
        val (okProj, okRes) = runPipeline(
            mapOf(
                "src/main/java/com/modporter/generated/ex/v2612/attachment/INBTSerializable.java" to inbt,
                "src/main/java/com/modporter/generated/ex/v2612/attachment/LegacyAttachments.java" to legacyAttachments,
                "src/main/java/com/ex/IBehaviorData.java" to """
                    package com.ex;
                    import net.minecraft.nbt.CompoundTag;
                    import com.modporter.generated.ex.v2612.attachment.INBTSerializable;
                    public interface IBehaviorData extends INBTSerializable<CompoundTag> {}
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val restored = okProj.resolve("src/main/java/com/ex/IBehaviorData.java").readText()
        assertTrue("net.neoforged.neoforge.common.util.INBTSerializable" in restored, restored)
        assertFalse(java.nio.file.Files.exists(okProj.resolve("src/main/java/com/modporter/generated/ex/v2612/attachment/INBTSerializable.java")))
        assertFalse(java.nio.file.Files.exists(okProj.resolve("src/main/java/com/modporter/generated/ex/v2612/attachment/LegacyAttachments.java")))

        // Negative: real live reference in code still keeps the shim and refuses cleanly.
        val (badProj, badRes) = runPipeline(
            mapOf(
                "src/main/java/com/modporter/generated/ex/v2612/attachment/INBTSerializable.java" to inbt,
                "src/main/java/com/modporter/generated/ex/v2612/attachment/LegacyAttachments.java" to legacyAttachments,
                "src/main/java/com/ex/LiveUser.java" to """
                    package com.ex;
                    import com.modporter.generated.ex.v2612.attachment.LegacyAttachments;
                    public final class LiveUser {
                        public static final Object REF = LegacyAttachments.class;
                    }
                """.trimIndent()
            )
        )
        assertTrue(badRes.totalErrors > 0, "Expected refusal when live code references LegacyAttachments")
        assertTrue(java.nio.file.Files.exists(badProj.resolve("src/main/java/com/modporter/generated/ex/v2612/attachment/LegacyAttachments.java")))
    }

    private fun snapshotTree(root: Path): Map<String, ByteArray> {
        val out = sortedMapOf<String, ByteArray>()
        java.nio.file.Files.walk(root).use { stream ->
            stream.filter { java.nio.file.Files.isRegularFile(it) }.sorted().forEach { f ->
                out[root.relativize(f).toString().replace('\\', '/')] = java.nio.file.Files.readAllBytes(f)
            }
        }
        return out
    }

    private fun assertTreeUnchanged(expected: Map<String, ByteArray>, root: Path, label: String) {
        val actual = snapshotTree(root)
        assertEquals(expected.keys, actual.keys, "$label: file set mutated on refusal (expected=${expected.keys}, actual=${actual.keys})")
        for ((k, beforeBytes) in expected) {
            assertTrue(
                beforeBytes.contentEquals(actual.getValue(k)),
                "$label: file '$k' was mutated on disk despite pipeline refusal"
            )
        }
    }

    @Test
    fun `atomic staging leaves zero disk mutations when ApiPass refuses after BuildPass JSpecify and ResourcesPass`() {
        val inputs = mapOf(
            "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\nmod_id=atomicmod\n",
            "build.gradle" to """
                plugins {
                    id 'net.neoforged.moddev' version '2.0.146'
                }
                neoForge { version = project.neo_version }
                java.toolchain.languageVersion = JavaLanguageVersion.of(25)
                dependencies {
                }
            """.trimIndent(),
            "gradle/wrapper/gradle-wrapper.properties" to
                "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.2.1-bin.zip\n" +
                "distributionSha256Sum=72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f\n",
            "src/main/resources/pack.mcmeta" to """{"pack":{"description":"x","min_format":[84,0],"max_format":[84,0]}}""",
            "src/main/resources/META-INF/neoforge.mods.toml" to """
                license = "MIT"
                [[mods]]
                modId = "atomicmod"
                version = "1.0.0"
                displayName = "Atomic Mod"
                [[dependencies.atomicmod]]
                modId = "neoforge"
                type = "required"
                versionRange = "[26.1.2,)"
                ordering = "AFTER"
                side = "BOTH"
                [[dependencies.atomicmod]]
                modId = "minecraft"
                type = "required"
                versionRange = "[26.1.2]"
                ordering = "AFTER"
                side = "BOTH"
            """.trimIndent(),
            "src/main/java/com/ex/GoodId.java" to """
                package com.ex;
                import net.minecraft.resources.Identifier;
                import org.jspecify.annotations.NonNull;
                public class GoodId {
                    public @NonNull Identifier make() { return Identifier.fromNamespaceAndPath("atomicmod", "ok"); }
                }
            """.trimIndent(),
            "src/main/java/com/ex/BadTool.java" to """
                package com.ex;
                import net.minecraft.world.item.ToolMaterial;
                public class BadTool {
                    public ToolMaterial pick() { return ToolMaterial.DIAMOND; }
                }
            """.trimIndent()
        )
        val project = temp.resolve("atomic-api-${System.nanoTime()}").createDirectories()
        for ((rel, text) in inputs) {
            val f = project.resolve(rel)
            f.parent.createDirectories()
            f.writeText(text)
        }
        val beforeSnap = snapshotTree(project)
        val passes = Neo2612To1211RulePackProvider().create(context(), PipelineOptions(offline = true))
        val result = Pipeline(passes, dryRun = false, migrationContext = context()).run(project)

        assertTrue(result.totalErrors > 0, "Expected ApiPass refusal on ToolMaterial")
        assertTrue(
            result.passResults.flatMap { it.notes }.any { it.section == "Atomic staging" && "zero files modified on disk" in it.text },
            "Expected atomic staging abort note"
        )
        assertEquals(0, result.totalChanges)
        assertTrue(result.passResults.all { it.hiddenRuleChanges.isEmpty() })
        assertTreeUnchanged(beforeSnap, project, "ApiPass refusal")
    }

    @Test
    fun `atomic staging leaves zero disk mutations when ResourcesPass or MetadataPass refuses`() {
        val baseInputs = mapOf(
            "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\nmod_id=atomicmod\n",
            "build.gradle" to """
                plugins {
                    id 'net.neoforged.moddev' version '2.0.146'
                }
                neoForge { version = project.neo_version }
                java.toolchain.languageVersion = JavaLanguageVersion.of(25)
            """.trimIndent(),
            "src/main/resources/pack.mcmeta" to """{"pack":{"description":"x","min_format":[84,0],"max_format":[84,0]}}""",
            "src/main/java/com/ex/GoodId.java" to """
                package com.ex;
                import net.minecraft.resources.Identifier;
                public class GoodId {
                    public Identifier make() { return Identifier.fromNamespaceAndPath("atomicmod", "ok"); }
                }
            """.trimIndent()
        )

        // Case 1: ResourcesPass refuses an unrestorable item model while pack.mcmeta, BuildPass, ApiPass, and MetadataPass succeed.
        val resInputs = baseInputs + mapOf(
            "src/main/resources/META-INF/neoforge.mods.toml" to """
                license = "MIT"
                [[mods]]
                modId = "atomicmod"
                version = "1.0.0"
                displayName = "Atomic Mod"
                [[dependencies.atomicmod]]
                modId = "neoforge"
                type = "required"
                versionRange = "[26.1.2,)"
                ordering = "AFTER"
                side = "BOTH"
                [[dependencies.atomicmod]]
                modId = "minecraft"
                type = "required"
                versionRange = "[26.1.2]"
                ordering = "AFTER"
                side = "BOTH"
            """.trimIndent(),
            "src/main/resources/assets/atomicmod/items/good.json" to """{"model":{"type":"minecraft:model","model":"atomicmod:item/good"}}""",
            "src/main/resources/assets/atomicmod/models/item/good.json" to """{"parent":"item/generated"}""",
            "src/main/resources/assets/atomicmod/items/bad.json" to """{"model":{"type":"minecraft:select","property":"minecraft:component","cases":[],"fallback":{"type":"minecraft:model","model":"atomicmod:item/good"}}}"""
        )
        val resProj = temp.resolve("atomic-res-${System.nanoTime()}").createDirectories()
        for ((rel, text) in resInputs) {
            val f = resProj.resolve(rel)
            f.parent.createDirectories()
            f.writeText(text)
        }
        val resBefore = snapshotTree(resProj)
        val resResult = Pipeline(
            Neo2612To1211RulePackProvider().create(context(), PipelineOptions(offline = true)),
            dryRun = false,
            migrationContext = context()
        ).run(resProj)
        assertTrue(resResult.totalErrors > 0, "Expected ResourcesPass refusal")
        assertTreeUnchanged(resBefore, resProj, "ResourcesPass refusal")

        // Case 2: MetadataPass refuses missing mixin JSON while BuildPass, ApiPass, and ResourcesPass succeed.
        val metaInputs = baseInputs + mapOf(
            "src/main/resources/META-INF/neoforge.mods.toml" to """
                license = "MIT"
                [[mods]]
                modId = "atomicmod"
                version = "1.0.0"
                displayName = "Atomic Mod"
                [[mixins]]
                config = "missing.mixins.json"
                [[dependencies.atomicmod]]
                modId = "neoforge"
                type = "required"
                versionRange = "[26.1.2,)"
                ordering = "AFTER"
                side = "BOTH"
                [[dependencies.atomicmod]]
                modId = "minecraft"
                type = "required"
                versionRange = "[26.1.2]"
                ordering = "AFTER"
                side = "BOTH"
            """.trimIndent()
        )
        val metaProj = temp.resolve("atomic-meta-${System.nanoTime()}").createDirectories()
        for ((rel, text) in metaInputs) {
            val f = metaProj.resolve(rel)
            f.parent.createDirectories()
            f.writeText(text)
        }
        val metaBefore = snapshotTree(metaProj)
        val metaResult = Pipeline(
            Neo2612To1211RulePackProvider().create(context(), PipelineOptions(offline = true)),
            dryRun = false,
            migrationContext = context()
        ).run(metaProj)
        assertTrue(metaResult.totalErrors > 0, "Expected MetadataPass refusal")
        assertTreeUnchanged(metaBefore, metaProj, "MetadataPass refusal")
    }

    @Test
    fun `source classpath preserves inherited JAVA_TOOL_OPTIONS when appending locale flags`() {
        assertEquals(
            "-Duser.language=en -Duser.country=US",
            Neo2612SourceClasspath.mergeJavaToolOptions(null)
        )
        assertEquals(
            "-Duser.language=en -Duser.country=US",
            Neo2612SourceClasspath.mergeJavaToolOptions("   ")
        )
        assertEquals(
            "-Duser.home=cold-home -Duser.language=en -Duser.country=US",
            Neo2612SourceClasspath.mergeJavaToolOptions("-Duser.home=cold-home")
        )
        assertEquals(
            "-Duser.home=cold-home -Duser.language=en -Duser.country=US",
            Neo2612SourceClasspath.mergeJavaToolOptions("-Duser.home=cold-home -Duser.language=en -Duser.country=US")
        )
    }

    @Test
    fun `build pass supports settings moddev repositories plugin and range pins while rejecting orphan repositories plugin`() {
        val (okProj, okRes) = runPipeline(
            mapOf(
                "gradle.properties" to """
                    minecraft_version=26.1.2
                    minecraft_version_range=26.1.2
                    neoforge_version=26.1.2.78
                    neoforge_version_range=[26.1.1.0-alpha,)
                    loader_version_range=[2,)
                """.trimIndent() + "\n",
                "settings.gradle" to """
                    plugins {
                        id 'net.neoforged.moddev.repositories' version '2.0.134'
                    }
                """.trimIndent(),
                "build.gradle" to """
                    plugins {
                        id 'net.neoforged.moddev'
                    }
                    neoForge { version = project.neoforge_version }
                    java.toolchain.languageVersion = JavaLanguageVersion.of(25)
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val props = okProj.resolve("gradle.properties").readText()
        assertTrue("minecraft_version=1.21.1" in props, props)
        assertTrue("minecraft_version_range=1.21.1" in props, props)
        assertTrue("neoforge_version_range=[21.1,)" in props, props)
        assertTrue("loader_version_range=[1,)" in props, props)
        assertTrue("2.0.134" in okProj.resolve("settings.gradle").readText())
        assertTrue("JavaLanguageVersion.of(21)" in okProj.resolve("build.gradle").readText())

        // Higher version 2.0.146 in settings.gradle downgrades cleanly to 2.0.140
        val (downProj, downRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\n",
                "settings.gradle" to "plugins {\n    id 'net.neoforged.moddev.repositories' version '2.0.146'\n}\n",
                "build.gradle" to "plugins {\n    id 'net.neoforged.moddev'\n}\nneoForge { version = project.neo_version }\n"
            )
        )
        assertEquals(0, downRes.totalErrors, downRes.passResults.flatMap { it.errors }.joinToString("\n"))
        assertTrue("2.0.140" in downProj.resolve("settings.gradle").readText())

        // Negative: settings repositories plugin without build.gradle net.neoforged.moddev must fail closed
        val (_, badRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\n",
                "settings.gradle" to "plugins {\n    id 'net.neoforged.moddev.repositories' version '2.0.134'\n}\n",
                "build.gradle" to "plugins {\n    id 'java'\n}\n"
            )
        )
        assertTrue(badRes.totalErrors > 0, "Orphan settings moddev.repositories plugin must be refused")
    }

    @Test
    fun `metadata pass handles quoted and spaced dependency interpolations trailing comments and interpolated mixin paths`() {
        val (okProj, okRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\nmod_id=coolmod\n",
                "src/main/resources/coolmod.mixins.json" to """{"required":true,"package":"com.ex","mixins":[]}""",
                "src/main/templates/META-INF/neoforge.mods.toml" to """
                    license = "MIT"
                    [[mods]]
                    modId = "${'$'}{mod_id}" #mandatory
                    version = "1.0.0" #mandatory
                    displayName = "Cool Mod"
                    [[mixins]]
                    config = "${'$'}{mod_id}.mixins.json" #optional
                    [[dependencies."${'$'}{mod_id}"]]
                    modId = "neoforge" #mandatory
                    type = "required"
                    versionRange = "[26.1.1.0-alpha,)"
                    ordering = "NONE"
                    side = "BOTH"
                    [[dependencies.${'$'}{ mod_id }]]
                    modId = "minecraft" #mandatory
                    type = "required"
                    versionRange = "[26.1.2,)"
                    ordering = "NONE"
                    side = "BOTH"
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val toml = okProj.resolve("src/main/templates/META-INF/neoforge.mods.toml").readText()
        assertTrue("versionRange = \"[21.1,)\"" in toml, toml)
        assertTrue("versionRange = \"[1.21.1,1.22)\"" in toml, toml)

        // Negative: unresolved interpolation in mixin path refuses cleanly
        val (_, badMixin) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\nmod_id=coolmod\n",
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    license = "MIT"
                    [[mods]]
                    modId = "coolmod"
                    version = "1.0.0"
                    displayName = "Cool Mod"
                    [[mixins]]
                    config = "${'$'}{unknown_prop}.mixins.json"
                    [[dependencies.coolmod]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26.1.2,)"
                    ordering = "NONE"
                    side = "BOTH"
                    [[dependencies.coolmod]]
                    modId = "minecraft"
                    type = "required"
                    versionRange = "[26.1.2]"
                    ordering = "NONE"
                    side = "BOTH"
                """.trimIndent()
            )
        )
        assertTrue(badMixin.totalErrors > 0, "Unresolved mixin template interpolation must be refused")
    }

    @Test
    fun `resources pass handles scalar pack format numbers and refuses mismatched format envelopes`() {
        val (okResProj, okRes) = runPipeline(
            mapOf("src/main/resources/pack.mcmeta" to """{"pack":{"description":"x","min_format":101.1,"max_format":101.1}}""")
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        assertTrue("\"pack_format\": 48" in okResProj.resolve("src/main/resources/pack.mcmeta").readText())

        val (_, badPack) = runPipeline(
            mapOf("src/main/resources/pack.mcmeta" to """{"pack":{"description":"x","min_format":84,"max_format":99}}""")
        )
        assertTrue(badPack.totalErrors > 0, "Mismatched pack format range must be refused")
    }

    @Test
    fun `api pass refuses 26_1_2 only ItemTags SPEARS while allowing 1_21_1 ItemTags SWORDS and foreign ItemTags`() {
        val (_, okRes) = runPipeline(
            mapOf(
                "src/main/java/com/ex/ValidTags.java" to """
                    package com.ex;
                    import net.minecraft.tags.ItemTags;
                    public class ValidTags {
                        public Object ok() { return ItemTags.SWORDS; }
                    }
                """.trimIndent(),
                "src/main/java/com/ex/ForeignTags.java" to """
                    package com.ex;
                    import org.other.ItemTags;
                    public class ForeignTags {
                        public Object ok() { return ItemTags.SPEARS; }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))

        val (badProj, badRes) = runPipeline(
            mapOf(
                "src/main/java/com/ex/NewTag.java" to """
                    package com.ex;
                    import net.minecraft.tags.ItemTags;
                    public class NewTag {
                        public Object bad() { return ItemTags.SPEARS; }
                    }
                """.trimIndent()
            )
        )
        assertTrue(
            badRes.passResults.flatMap { it.errors }.any { "net.minecraft.tags.ItemTags#SPEARS" in it },
            "Expected explicit refusal for 26.1.2-only ItemTags.SPEARS; got: ${badRes.passResults.flatMap { it.errors }}"
        )
        assertTrue("ItemTags.SPEARS" in badProj.resolve("src/main/java/com/ex/NewTag.java").readText())
    }

    @Test
    fun `sdk verified entity subpackage relocations rewrite Evoker and SpellcasterIllager while leaving foreign Evoker untouched`() {
        val (project, result) = runPipeline(
            mapOf(
                "src/main/java/com/ex/IllagerGoal.java" to """
                    package com.ex;
                    import net.minecraft.world.entity.monster.illager.Evoker;
                    import net.minecraft.world.entity.monster.illager.SpellcasterIllager;
                    public class IllagerGoal {
                        public boolean check(Object o) { return o instanceof Evoker || o instanceof SpellcasterIllager; }
                    }
                """.trimIndent(),
                "src/main/java/com/ex/ForeignEvoker.java" to """
                    package com.ex;
                    import org.other.Evoker;
                    public class ForeignEvoker {
                        public boolean check(Object o) { return o instanceof Evoker; }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))
        val code = project.resolve("src/main/java/com/ex/IllagerGoal.java").readText()
        assertTrue("import net.minecraft.world.entity.monster.Evoker;" in code, code)
        assertTrue("import net.minecraft.world.entity.monster.SpellcasterIllager;" in code, code)
        assertFalse("monster.illager." in code, code)
        val foreign = project.resolve("src/main/java/com/ex/ForeignEvoker.java").readText()
        assertTrue("import org.other.Evoker;" in foreign, foreign)
    }

    @Test
    fun `authlib 6 GameProfile 3-arg and PropertyMap 1-arg constructors backport to 1_21_1 while leaving foreign classes untouched`() {
        val (project, result) = runPipeline(
            mapOf(
                "src/main/java/com/ex/ProxyAuth.java" to """
                    package com.ex;
                    import com.google.common.collect.ImmutableMultimap;
                    import com.mojang.authlib.GameProfile;
                    import com.mojang.authlib.properties.Property;
                    import com.mojang.authlib.properties.PropertyMap;
                    import java.util.UUID;
                    public class ProxyAuth {
                        public GameProfile make(UUID id, String name, PropertyMap props) {
                            return new GameProfile(id, name, props);
                        }
                        public PropertyMap wrap(ImmutableMultimap<String, Property> m) {
                            return new PropertyMap(m);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/ex/ForeignAuth.java" to """
                    package com.ex;
                    import org.other.GameProfile;
                    import org.other.PropertyMap;
                    public class ForeignAuth {
                        public Object make(Object a, Object b, Object c) { return new GameProfile(a, b, c); }
                        public Object wrap(Object m) { return new PropertyMap(m); }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))
        val code = project.resolve("src/main/java/com/ex/ProxyAuth.java").readText()
        assertTrue("__gp.getProperties().putAll(__pm)" in code, code)
        assertTrue("new com.mojang.authlib.GameProfile(id, name)" in code, code)
        assertTrue("__pm.putAll(__src)" in code, code)
        val foreign = project.resolve("src/main/java/com/ex/ForeignAuth.java").readText()
        assertTrue("new GameProfile(a, b, c)" in foreign, foreign)
        assertTrue("new PropertyMap(m)" in foreign, foreign)
        assertFalse("__gp.getProperties()" in foreign, foreign)
    }

    @Test
    fun `access transformer rewrites relocated 26_1_2 entity types and Mth sin cos unwraps double cast`() {
        val (project, result) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\nmod_id=atmod\n",
                "src/main/resources/META-INF/accesstransformer.cfg" to """
                    # Keep comments intact
                    public net.minecraft.world.entity.monster.illager.SpellcasterIllager${'$'}IllagerSpell
                    public net.minecraft.world.entity.monster.illager.Evoker${'$'}EvokerAttackSpellGoal
                    public net.minecraft.world.entity.monster.illager.SpellcasterIllager spellCastingTickCount
                    public org.other.Evoker someField
                """.trimIndent() + "\n",
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    license = "MIT"
                    [[mods]]
                    modId = "atmod"
                    version = "1.0.0"
                    displayName = "AT Mod"
                    [[accessTransformers]]
                    file = "META-INF/accesstransformer.cfg"
                    [[dependencies.atmod]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26.1.2,)"
                    ordering = "NONE"
                    side = "BOTH"
                    [[dependencies.atmod]]
                    modId = "minecraft"
                    type = "required"
                    versionRange = "[26.1.1,)"
                    ordering = "NONE"
                    side = "BOTH"
                """.trimIndent(),
                "src/main/java/com/ex/Trig.java" to """
                    package com.ex;
                    import net.minecraft.util.Mth;
                    public class Trig {
                        public float eval(float angle) { return Mth.cos((double) angle) + Mth.sin((double) angle); }
                    }
                """.trimIndent(),
                "src/main/java/com/ex/ForeignTrig.java" to """
                    package com.ex;
                    import org.other.Mth;
                    public class ForeignTrig {
                        public float eval(float angle) { return Mth.cos((double) angle); }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, result.totalErrors, result.passResults.flatMap { it.errors }.joinToString("\n"))
        val at = project.resolve("src/main/resources/META-INF/accesstransformer.cfg").readText()
        assertTrue("public net.minecraft.world.entity.monster.SpellcasterIllager\$IllagerSpell" in at, at)
        assertTrue("public net.minecraft.world.entity.monster.Evoker\$EvokerAttackSpellGoal" in at, at)
        assertTrue("public net.minecraft.world.entity.monster.SpellcasterIllager spellCastingTickCount" in at, at)
        assertTrue("public org.other.Evoker someField" in at, at)
        assertFalse("monster.illager." in at, at)
        val trig = project.resolve("src/main/java/com/ex/Trig.java").readText()
        assertTrue("Mth.cos(angle) + Mth.sin(angle)" in trig, trig)
        val foreignTrig = project.resolve("src/main/java/com/ex/ForeignTrig.java").readText()
        assertTrue("Mth.cos((double) angle)" in foreignTrig, foreignTrig)
    }

    @Test
    fun `metadata pass downgrades Mixin compatibilityLevel JAVA_25 to JAVA_21 and refuses unsupported future levels`() {
        val (okProj, okRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\nmod_id=mixmod\n",
                "src/main/resources/mixmod.mixins.json" to """
                    {
                      "required": true,
                      "package": "com.ex.mixin",
                      "compatibilityLevel": "JAVA_25",
                      "mixins": ["SampleMixin"]
                    }
                """.trimIndent() + "\n",
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    license = "MIT"
                    [[mods]]
                    modId = "mixmod"
                    version = "1.0.0"
                    displayName = "Mix Mod"
                    [[mixins]]
                    config = "mixmod.mixins.json"
                    [[dependencies.mixmod]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26.1.2,)"
                    ordering = "NONE"
                    side = "BOTH"
                    [[dependencies.mixmod]]
                    modId = "minecraft"
                    type = "required"
                    versionRange = "[26.1.2,)"
                    ordering = "NONE"
                    side = "BOTH"
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val mixinJson = okProj.resolve("src/main/resources/mixmod.mixins.json").readText()
        assertTrue("\"compatibilityLevel\": \"JAVA_21\"" in mixinJson, mixinJson)
        assertFalse("JAVA_25" in mixinJson, mixinJson)

        // Negative: unsupported future JAVA_26 level fails closed with zero disk mutation
        val (badProj, badRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\nmod_id=mixmod\n",
                "src/main/resources/mixmod.mixins.json" to """{"required":true,"compatibilityLevel":"JAVA_26","mixins":[]}""",
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    license = "MIT"
                    [[mods]]
                    modId = "mixmod"
                    version = "1.0.0"
                    displayName = "Mix Mod"
                    [[mixins]]
                    config = "mixmod.mixins.json"
                    [[dependencies.mixmod]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26.1.2,)"
                    ordering = "NONE"
                    side = "BOTH"
                """.trimIndent()
            )
        )
        assertTrue(badRes.passResults.flatMap { it.errors }.any { "JAVA_26" in it }, "Expected refusal for JAVA_26")
        assertTrue("JAVA_26" in badProj.resolve("src/main/resources/mixmod.mixins.json").readText())
    }

    @Test
    fun `wildcard import rewrites EntitySpawnReason to MobSpawnType while leaving unrelated wildcard types untouched`() {
        val (proj, res) = runPipeline(
            mapOf(
                "src/main/java/com/ex/MobEvents.java" to """
                    package com.ex;
                    import net.minecraft.world.entity.*;
                    public class MobEvents {
                        public boolean forced(EntitySpawnReason reason) {
                            return reason == EntitySpawnReason.SPAWNER || reason == EntitySpawnReason.TRIAL_SPAWNER;
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/ex/ForeignWildcard.java" to """
                    package com.ex;
                    import org.other.*;
                    public class ForeignWildcard {
                        public boolean forced(EntitySpawnReason reason) {
                            return reason == EntitySpawnReason.SPAWNER;
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val code = proj.resolve("src/main/java/com/ex/MobEvents.java").readText()
        assertTrue("forced(MobSpawnType reason)" in code, code)
        assertTrue("reason == MobSpawnType.SPAWNER || reason == MobSpawnType.TRIAL_SPAWNER" in code, code)
        assertFalse("EntitySpawnReason" in code, code)
        val foreign = proj.resolve("src/main/java/com/ex/ForeignWildcard.java").readText()
        assertTrue("EntitySpawnReason.SPAWNER" in foreign, foreign)
    }

    @Test
    fun `commands permissions chat events event loop FML dist singleplayer owner and CompoundTag default orElse backport cleanly`() {
        val (proj, res) = runPipeline(
            mapOf(
                "src/main/java/com/ex/ServerRules.java" to """
                    package com.ex;
                    import net.minecraft.commands.CommandSourceStack;
                    import net.minecraft.commands.Commands;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.network.chat.ClickEvent;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.network.chat.HoverEvent;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.server.TickTask;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.component.CustomData;
                    import net.neoforged.fml.loading.FMLEnvironment;
                    public class ServerRules {
                        public boolean check(CommandSourceStack source, ServerPlayer player, MinecraftServer server) {
                            if (FMLEnvironment.getDist().isDedicatedServer()) {
                                server.schedule(new TickTask(0, () -> {}));
                            }
                            if (Commands.LEVEL_GAMEMASTERS.check(source.permissions())) return true;
                            return server.isSingleplayerOwner(player.nameAndId());
                        }
                        public Object chat(Component text, ItemStack stack) {
                            Object a = new ClickEvent.RunCommand("/help");
                            Object b = new ClickEvent.SuggestCommand("/say ");
                            Object c = new ClickEvent.ChangePage(2);
                            Object d = new HoverEvent.ShowText(text);
                            Object e = new HoverEvent.ShowItem(stack);
                            return a.toString() + b + c + d + e;
                        }
                        public long tags(CompoundTag tag, CustomData data) {
                            boolean clear = data.copyTag().getBoolean("clear").orElse(false);
                            int agg = tag.getInt("agg").orElse(0);
                            long ts = tag.getLong("ts").orElse(0L);
                            int keepCustomDefault = tag.getInt("custom").orElse(42);
                            return (clear ? 1L : 0L) + agg + ts + keepCustomDefault;
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/ex/ForeignControls.java" to """
                    package com.ex;
                    import org.other.Commands;
                    import org.other.ClickEvent;
                    import org.other.FMLEnvironment;
                    import org.other.CompoundTag;
                    public class ForeignControls {
                        public Object untouched(CompoundTag tag) {
                            Object a = FMLEnvironment.getDist();
                            Object b = new ClickEvent.RunCommand("/x");
                            Object c = tag.getInt("k").orElse(0);
                            return a.toString() + b + c + Commands.LEVEL_ALL;
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val code = proj.resolve("src/main/java/com/ex/ServerRules.java").readText()
        assertTrue("FMLEnvironment.dist.isDedicatedServer()" in code, code)
        assertTrue("server.tell(new TickTask(0, () -> {}))" in code, code)
        assertTrue("source.hasPermission(Commands.LEVEL_GAMEMASTERS)" in code, code)
        assertTrue("server.isSingleplayerOwner(player.getGameProfile())" in code, code)
        assertTrue("new ClickEvent(ClickEvent.Action.RUN_COMMAND, \"/help\")" in code, code)
        assertTrue("new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, \"/say \")" in code, code)
        assertTrue("new ClickEvent(ClickEvent.Action.CHANGE_PAGE, Integer.toString(2))" in code, code)
        assertTrue("new HoverEvent(HoverEvent.Action.SHOW_TEXT, text)" in code, code)
        assertTrue("new HoverEvent(HoverEvent.Action.SHOW_ITEM, new HoverEvent.ItemStackInfo(stack))" in code, code)
        assertTrue("boolean clear = data.copyTag().getBoolean(\"clear\");" in code, code)
        assertTrue("int agg = tag.getInt(\"agg\");" in code, code)
        assertTrue("long ts = tag.getLong(\"ts\");" in code, code)
        // Non-zero default MUST NOT be silently stripped!
        assertTrue("int keepCustomDefault = tag.getInt(\"custom\").orElse(42);" in code, code)

        // Foreign imports MUST remain completely untouched
        val foreign = proj.resolve("src/main/java/com/ex/ForeignControls.java").readText()
        assertTrue("FMLEnvironment.getDist()" in foreign, foreign)
        assertTrue("new ClickEvent.RunCommand(\"/x\")" in foreign, foreign)
        assertTrue("tag.getInt(\"k\").orElse(0)" in foreign, foreign)
    }

    @Test
    fun `build and metadata passes downgrade nested Java 25 toolchain props and javafml 11 loader ranges while refusing unknown loader ranges`() {
        val (okProj, okRes) = runPipeline(
            mapOf(
                "gradle.properties" to """
                    minecraft_version=26.1.2
                    neo_version=26.1.2.126
                    java_version=25
                    loader_version_range=[11,)
                    mod_id=rgdemo
                """.trimIndent() + "\n",
                "build.gradle" to """
                    plugins {
                        id 'net.neoforged.moddev' version '2.0.140'
                    }
                    neoForge { version = project.neo_version }
                    java {
                        toolchain {
                            languageVersion = JavaLanguageVersion.of(25)
                        }
                        sourceCompatibility = JavaVersion.VERSION_25
                        targetCompatibility = JavaVersion.VERSION_25
                    }
                """.trimIndent(),
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    modLoader = "javafml"
                    loaderVersion = "[11,)"
                    license = "LGPL-3.0-only"
                    [[mods]]
                    modId = "rgdemo"
                    version = "1.0.0"
                    displayName = "RG Demo"
                    [[dependencies.rgdemo]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26.1.2,)"
                    ordering = "NONE"
                    side = "BOTH"
                    [[dependencies.rgdemo]]
                    modId = "minecraft"
                    type = "required"
                    versionRange = "[26.1.2,)"
                    ordering = "NONE"
                    side = "BOTH"
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val props = okProj.resolve("gradle.properties").readText()
        assertTrue("java_version=21" in props, props)
        assertTrue("loader_version_range=[1,)" in props, props)
        val build = okProj.resolve("build.gradle").readText()
        assertTrue("JavaLanguageVersion.of(21)" in build, build)
        assertTrue("JavaVersion.VERSION_21" in build, build)
        assertFalse("25" in build, build)
        val toml = okProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()
        assertTrue("loaderVersion = \"[1,)\"" in toml, toml)

        // Negative: unverified future loaderVersion "[99,)" fails closed with zero mutation
        val (badProj, badRes) = runPipeline(
            mapOf(
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    modLoader = "javafml"
                    loaderVersion = "[99,)"
                    license = "MIT"
                    [[mods]]
                    modId = "rgdemo"
                    version = "1.0.0"
                    displayName = "RG Demo"
                    [[dependencies.rgdemo]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26.1.2,)"
                    ordering = "NONE"
                    side = "BOTH"
                """.trimIndent()
            )
        )
        assertTrue(badRes.passResults.flatMap { it.errors }.any { "[99,)" in it }, "Expected refusal for [99,)")
        assertTrue("[99,)" in badProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText())

        // Closed right-bracket minecraft range [26.1.2,26.2], open [26.1,26.2), major-only neoforge [26,),
        // external wildcard versionRange="*", and PlayerTabOverlay.extractRenderState -> render
        val (extProj, extRes) = runPipeline(
            mapOf(
                "gradle.properties" to """
                    minecraft_version=26.1.2
                    minecraft_version_range=[26.1.2,26.2]
                    neo_version=26.1.2.126
                    neo_version_range=[26,)
                    mod_id=rangetest
                """.trimIndent() + "\n",
                "build.gradle" to "plugins {\n    id 'net.neoforged.moddev' version '2.0.140'\n}\nneoForge { version = project.neo_version }\n",
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    license = "MIT"
                    [[mods]]
                    modId = "rangetest"
                    version = "1.0.0"
                    displayName = "Range Test"
                    [[dependencies.rangetest]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26,)"
                    ordering = "NONE"
                    side = "BOTH"
                    [[dependencies.rangetest]]
                    modId = "minecraft"
                    type = "required"
                    versionRange = "[26.1,26.2]"
                    ordering = "NONE"
                    side = "BOTH"
                    [[dependencies.rangetest]]
                    modId = "voicechat"
                    type = "optional"
                    versionRange = "*"
                    ordering = "AFTER"
                    side = "SERVER"
                """.trimIndent(),
                "src/main/java/com/ex/TabDraw.java" to """
                    package com.ex;
                    import net.minecraft.client.gui.GuiGraphicsExtractor;
                    import net.minecraft.client.gui.components.PlayerTabOverlay;
                    import net.minecraft.world.scores.Objective;
                    import net.minecraft.world.scores.Scoreboard;
                    public class TabDraw {
                        private PlayerTabOverlay tabList;
                        public void draw(GuiGraphicsExtractor g, Scoreboard s, Objective o) {
                            this.tabList.extractRenderState(g, g.guiWidth(), s, o);
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, extRes.totalErrors, extRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val extProps = extProj.resolve("gradle.properties").readText()
        assertTrue("minecraft_version_range=[1.21.1,1.22)" in extProps, extProps)
        assertTrue("neo_version_range=[21.1,)" in extProps, extProps)
        val extToml = extProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()
        assertTrue("versionRange = \"[21.1,)\"" in extToml, extToml)
        assertTrue("versionRange = \"[1.21.1,1.22)\"" in extToml, extToml)
        assertTrue("versionRange = \"*\"" in extToml, extToml)
        val tabCode = extProj.resolve("src/main/java/com/ex/TabDraw.java").readText()
        assertTrue("this.tabList.render(g, g.guiWidth(), s, o);" in tabCode, tabCode)
    }

    @Test
    fun `common Mod IConfigScreenFactory registration is dist-isolated and unbacked Mojang-mapped refmap is cleaned while preserving real refmaps`() {
        val (proj, res) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=26.1.2\nneo_version=26.1.2.126\nmod_id=cfgmod\n",
                "build.gradle" to "plugins {\n    id 'net.neoforged.moddev' version '2.0.140'\n}\nneoForge { version = project.neo_version }\n",
                "src/main/resources/cfgmod.mixins.json" to """
                    {
                      "required": true,
                      "package": "com.ex.mixin",
                      "compatibilityLevel": "JAVA_25",
                      "refmap": "cfgmod.refmap.json",
                      "mixins": []
                    }
                """.trimIndent() + "\n",
                "src/main/resources/keep.mixins.json" to """
                    {
                      "required": true,
                      "package": "com.ex.mixin2",
                      "compatibilityLevel": "JAVA_21",
                      "refmap": "existing.refmap.json",
                      "mixins": []
                    }
                """.trimIndent() + "\n",
                "src/main/resources/existing.refmap.json" to """{"mappings":{}}""",
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    license = "MIT"
                    [[mods]]
                    modId = "cfgmod"
                    version = "1.0.0"
                    displayName = "Cfg Mod"
                    [[mixins]]
                    config = "cfgmod.mixins.json"
                    [[mixins]]
                    config = "keep.mixins.json"
                    [[dependencies.cfgmod]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26.1.2,)"
                    ordering = "NONE"
                    side = "BOTH"
                """.trimIndent(),
                "src/main/java/com/ex/CommonMod.java" to """
                    package com.ex;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.client.gui.ConfigurationScreen;
                    import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
                    @Mod("cfgmod")
                    public class CommonMod {
                        public CommonMod(ModContainer modContainer) {
                            modContainer.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/ex/ClientOnlyMod.java" to """
                    package com.ex;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.client.gui.ConfigurationScreen;
                    import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
                    @Mod(value = "cfgmod", dist = Dist.CLIENT)
                    public class ClientOnlyMod {
                        public ClientOnlyMod(ModContainer modContainer) {
                            modContainer.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val commonCode = proj.resolve("src/main/java/com/ex/CommonMod.java").readText()
        assertTrue("FMLEnvironment.dist.isClient()" in commonCode, commonCode)
        assertTrue("new Runnable()" in commonCode, commonCode)
        assertTrue("__mpMc.registerExtensionPoint(" in commonCode, commonCode)
        // Client-only @Mod must remain untouched
        val clientCode = proj.resolve("src/main/java/com/ex/ClientOnlyMod.java").readText()
        assertFalse("FMLEnvironment.dist.isClient()" in clientCode, clientCode)
        // Unbacked refmap cleaned, backed refmap preserved!
        val cleanedMixin = proj.resolve("src/main/resources/cfgmod.mixins.json").readText()
        assertFalse("cfgmod.refmap.json" in cleanedMixin, cleanedMixin)
        assertTrue("\"compatibilityLevel\": \"JAVA_21\"" in cleanedMixin, cleanedMixin)
        val keptMixin = proj.resolve("src/main/resources/keep.mixins.json").readText()
        assertTrue("\"refmap\": \"existing.refmap.json\"" in keptMixin, keptMixin)
    }

    @Test
    fun `EventBusSubscriber removes empty no-op annotation adds Bus MOD for IModBusEvent and refuses mixed-bus classes`() {
        val (okProj, okRes) = runPipeline(
            mapOf(
                "src/main/java/com/ex/EmptyConfig.java" to """
                    package com.ex;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    @EventBusSubscriber
                    public class EmptyConfig {
                        public static final int X = 1;
                    }
                """.trimIndent(),
                "src/main/java/com/ex/ModBusOnly.java" to """
                    package com.ex;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
                    @EventBusSubscriber(modid = "demo")
                    public class ModBusOnly {
                        @SubscribeEvent
                        public static void onSetup(FMLCommonSetupEvent event) {}
                    }
                """.trimIndent(),
                "src/main/java/com/ex/GameBusOnly.java" to """
                    package com.ex;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.event.server.ServerStartingEvent;
                    @EventBusSubscriber(modid = "demo")
                    public class GameBusOnly {
                        @SubscribeEvent
                        public static void onStart(ServerStartingEvent event) {}
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val emptyCode = okProj.resolve("src/main/java/com/ex/EmptyConfig.java").readText()
        assertFalse("@EventBusSubscriber" in emptyCode, emptyCode)
        assertFalse("EventBusSubscriber" in emptyCode, emptyCode)
        val modBusCode = okProj.resolve("src/main/java/com/ex/ModBusOnly.java").readText()
        assertTrue("bus = net.neoforged.fml.common.EventBusSubscriber.Bus.MOD" in modBusCode, modBusCode)
        val gameBusCode = okProj.resolve("src/main/java/com/ex/GameBusOnly.java").readText()
        assertFalse("Bus.MOD" in gameBusCode, gameBusCode)

        // Negative: mixed IModBusEvent + game-bus @SubscribeEvent in one @EventBusSubscriber class must fail closed
        val (badProj, badRes) = runPipeline(
            mapOf(
                "src/main/java/com/ex/MixedBus.java" to """
                    package com.ex;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
                    import net.neoforged.neoforge.event.server.ServerStartingEvent;
                    @EventBusSubscriber(modid = "demo")
                    public class MixedBus {
                        @SubscribeEvent public static void onSetup(FMLCommonSetupEvent e) {}
                        @SubscribeEvent public static void onStart(ServerStartingEvent e) {}
                    }
                """.trimIndent()
            )
        )
        assertTrue(badRes.passResults.flatMap { it.errors }.any { "mixes IModBusEvent and game-bus" in it })
        assertFalse("Bus.MOD" in badProj.resolve("src/main/java/com/ex/MixedBus.java").readText())

        // Built-in lowcodefml is accepted; third-party kotlinforforge is still refused loudly
        val (lowProj, lowRes) = runPipeline(
            mapOf(
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    modLoader = "lowcodefml"
                    loaderVersion = "[4,)"
                    license = "MIT"
                    [[mods]]
                    modId = "lowmod"
                    version = "1.0.0"
                    displayName = "Lowcode Mod"
                    [[dependencies.lowmod]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26.1.2,)"
                    ordering = "NONE"
                    side = "BOTH"
                """.trimIndent()
            )
        )
        assertEquals(0, lowRes.totalErrors, lowRes.passResults.flatMap { it.errors }.joinToString("\n"))
        assertTrue("modLoader = \"lowcodefml\"" in lowProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText())
        assertTrue("loaderVersion = \"[1,)\"" in lowProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText())

        val (_, badLoader) = runPipeline(
            mapOf(
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    modLoader = "kotlinforforge"
                    loaderVersion = "[5,)"
                    license = "MIT"
                    [[mods]]
                    modId = "ktmod"
                    version = "1.0.0"
                    displayName = "KT Mod"
                    [[dependencies.ktmod]]
                    modId = "neoforge"
                    type = "required"
                    versionRange = "[26.1.2,)"
                    ordering = "NONE"
                    side = "BOTH"
                """.trimIndent()
            )
        )
        assertTrue(badLoader.totalErrors > 0, "Third-party kotlinforforge loader must be refused")
    }

    @Test
    fun `missing or blank target loader version refuses before editing pins`() {
        val pins = "minecraft_version=26.1.2\nneo_version=26.1.2.76\n"
        val file = temp.resolve("gradle.properties")
        file.writeText(pins)
        val original = context()
        for (version in listOf(null, "", "  ")) {
            val ctx = original.copy(target = original.target.copy(loaderVersion = version))
            val result = Neo2612To1211BuildPass(ctx, PipelineOptions(offline = true).portCandidates).apply(temp)
            assertTrue(result.errors.any { "loaderVersion" in it })
            assertTrue(result.changes.isEmpty())
            assertEquals(pins, file.readText())
        }
    }

    @Test
    fun `offline source classpath pins valid cached launcher manifest and refuses missing corrupt duplicate or symlinked manifests`() {
        val validSha1 = "0123456789abcdef0123456789abcdef01234567"
        val validEntry = """{"id":"26.1.2","type":"release","url":"https://piston-meta.mojang.com/v1/packages/$validSha1/26.1.2.json","sha1":"$validSha1"}"""

        // Trigger positive: valid cached launcher manifest with unique 26.1.2 entry resolves to canonical file:// URI
        val goodHome = temp.resolve("nfrt-offline-good")
        val goodManifest = goodHome.resolve("caches/neoformruntime/artifacts/minecraft_launcher_manifest.json")
        goodManifest.parent.createDirectories()
        goodManifest.writeText("""{"versions":[$validEntry]}""")
        val uri = Neo2612SourceClasspath.resolveOfflineLauncherManifestUri(goodHome, "26.1.2")
        assertTrue(uri.startsWith("file:/"), uri)
        assertEquals(goodManifest.toRealPath().toUri().toString(), uri)
        assertTrue("modporter.offlineLauncherManifestUri" in Neo2612SourceClasspath.OFFLINE_MANIFEST_INIT_SNIPPET)
        assertTrue("launcherManifestUrl.set(uri)" in Neo2612SourceClasspath.OFFLINE_MANIFEST_INIT_SNIPPET)

        // Refusal counterexample 1: missing cached manifest fails closed
        val emptyHome = temp.resolve("nfrt-offline-empty").apply { createDirectories() }
        val missingEx = assertFailsWith<IllegalArgumentException> {
            Neo2612SourceClasspath.resolveOfflineLauncherManifestUri(emptyHome, "26.1.2")
        }
        assertTrue("cached NeoFormRuntime launcher manifest" in (missingEx.message ?: ""), missingEx.message)

        // Refusal counterexample 2: manifest missing target 26.1.2 entry fails closed
        val missingVerHome = temp.resolve("nfrt-offline-missing-ver")
        val missingVerManifest = missingVerHome.resolve("caches/neoformruntime/artifacts/minecraft_launcher_manifest.json")
        missingVerManifest.parent.createDirectories()
        missingVerManifest.writeText("""{"versions":[{"id":"1.21.1","url":"https://piston-meta.mojang.com/v1/packages/$validSha1/1.21.1.json","sha1":"$validSha1"}]}""")
        val missingVerEx = assertFailsWith<IllegalArgumentException> {
            Neo2612SourceClasspath.resolveOfflineLauncherManifestUri(missingVerHome, "26.1.2")
        }
        assertTrue("does not contain Minecraft version '26.1.2'" in (missingVerEx.message ?: ""), missingVerEx.message)

        // Refusal counterexample 3a: corrupt JSON fails closed
        val corruptJsonHome = temp.resolve("nfrt-offline-corrupt-json")
        val corruptJsonManifest = corruptJsonHome.resolve("caches/neoformruntime/artifacts/minecraft_launcher_manifest.json")
        corruptJsonManifest.parent.createDirectories()
        corruptJsonManifest.writeText("{not valid json")
        assertFailsWith<IllegalArgumentException> {
            Neo2612SourceClasspath.resolveOfflineLauncherManifestUri(corruptJsonHome, "26.1.2")
        }

        // Refusal counterexample 3b: corrupt 26.1.2 entry (non-HTTPS URL or invalid sha1) fails closed
        val badUrlHome = temp.resolve("nfrt-offline-bad-url")
        val badUrlManifest = badUrlHome.resolve("caches/neoformruntime/artifacts/minecraft_launcher_manifest.json")
        badUrlManifest.parent.createDirectories()
        badUrlManifest.writeText("""{"versions":[{"id":"26.1.2","url":"http://insecure.example/26.1.2.json","sha1":"$validSha1"}]}""")
        assertFailsWith<IllegalArgumentException> {
            Neo2612SourceClasspath.resolveOfflineLauncherManifestUri(badUrlHome, "26.1.2")
        }
        badUrlManifest.writeText("""{"versions":[{"id":"26.1.2","url":"https://piston-meta.mojang.com/v1/packages/$validSha1/26.1.2.json","sha1":"not-hex"}]}""")
        assertFailsWith<IllegalArgumentException> {
            Neo2612SourceClasspath.resolveOfflineLauncherManifestUri(badUrlHome, "26.1.2")
        }

        // Refusal counterexample 4: duplicate 26.1.2 entries fail closed
        val dupHome = temp.resolve("nfrt-offline-dup")
        val dupManifest = dupHome.resolve("caches/neoformruntime/artifacts/minecraft_launcher_manifest.json")
        dupManifest.parent.createDirectories()
        dupManifest.writeText("""{"versions":[$validEntry,$validEntry]}""")
        val dupEx = assertFailsWith<IllegalArgumentException> {
            Neo2612SourceClasspath.resolveOfflineLauncherManifestUri(dupHome, "26.1.2")
        }
        assertTrue("duplicate entries (2)" in (dupEx.message ?: ""), dupEx.message)

        // Refusal counterexample 5: symlinked manifest file fails closed
        val linkHome = temp.resolve("nfrt-offline-link").apply { createDirectories() }
        val outside = linkHome.resolve("outside.json")
        outside.writeText("""{"versions":[$validEntry]}""")
        val linkedManifest = linkHome.resolve("caches/neoformruntime/artifacts/minecraft_launcher_manifest.json")
        linkedManifest.parent.createDirectories()
        val created = runCatching { java.nio.file.Files.createSymbolicLink(linkedManifest, outside) }.isSuccess
        if (created) {
            assertFailsWith<IllegalArgumentException> {
                Neo2612SourceClasspath.resolveOfflineLauncherManifestUri(linkHome, "26.1.2")
            }
        }
    }
}
