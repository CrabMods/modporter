package com.modporter.rules.fabric262to2612

import com.modporter.core.pipeline.ProjectFileJournal
import java.nio.file.Files
import kotlin.test.assertFailsWith
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Fabric262To2612ManagedLoomTest {
    @TempDir lateinit var root: Path

    private val id = "net.fabricmc.fabric-loom"
    private val pass get() = Fabric262To2612GradleAndResourcePass(Fabric262To2612SdkContext())

    @Test
    fun `pin a root request with a managed version without editing shared settings or comments`() {
        val file = root.resolve("build.gradle")
        val settings = root.resolve("settings.gradle")
        val before = """
            // id '$id' version '9.0'
            plugins {
                id '$id' // supplied by settings
                id 'maven-publish'
            }
        """.trimIndent()
        val shared = """
            pluginManagement {
                apply from: 'shared.gradle'
                repositories { mavenCentral() }
                plugins {
                    id "$id" version chosenVersion
                }
            }
        """.trimIndent()
        settings.writeText(shared)
        file.writeText(before)
        assertTrue(pass.analyze(root).refusals.isEmpty())
        assertEquals(before, file.readText())
        val result = pass.apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(before.replace(" // supplied", " version '1.17.21' // supplied"), file.readText())
        assertEquals(shared, settings.readText())
        assertTrue(pass.apply(root).changes.isEmpty())
    }

    @Test
    fun `Kotlin DSL managed request retains the unrelated plugin`() {
        root.resolve("settings.gradle.kts").writeText("""pluginManagement { plugins { id("$id") version "1.20.2" } }""")
        val file = root.resolve("build.gradle.kts")
        file.writeText("""plugins { id("$id"); id("another") }""")
        assertTrue(pass.apply(root).refusals.isEmpty())
        assertEquals("""plugins { id("$id") version "1.17.21"; id("another") }""", file.readText())
    }

    @Test
    fun `Kotlin DSL managed request supports providers gradleProperty default`() {
        val settings = root.resolve("settings.gradle.kts")
        val file = root.resolve("build.gradle.kts")
        for (expr in listOf("""providers.gradleProperty("loom_version")""", """providers.gradleProperty("loom_version").get()""")) {
            settings.writeText("""pluginManagement { plugins { id("$id") version $expr } }""")
            file.writeText("""plugins { id("$id"); `maven-publish` }""")
            val res = pass.apply(root)
            assertTrue(res.refusals.isEmpty(), "$expr -> ${res.refusals}")
            assertEquals("""plugins { id("$id") version "1.17.21"; `maven-publish` }""", file.readText())
        }
    }

    @Test
    fun `missing competing or overridden defaults refuse atomically`() {
        val file = root.resolve("build.gradle")
        val props = root.resolve("gradle.properties")
        val build = "plugins { id '$id' }"
        val declared = "id '$id' version chosenVersion"
        file.writeText(build)
        props.writeText("minecraft_version=26.2\n")
        for (body in listOf("/* plugins { $declared } */", "plugins { $declared; $declared }",
                "plugins { $declared }; resolutionStrategy { }", "plugins { $declared() }",
                "plugins { id 'unrelated' version '1.20.2' }")) {
            root.resolve("settings.gradle").writeText("pluginManagement { $body }")
            val result = pass.apply(root)
            assertTrue(result.refusals.any { "pluginManagement" in it.reason }, body)
            assertEquals(build, file.readText())
            assertEquals("minecraft_version=26.2\n", props.readText())
        }
    }

    @Test
    fun `ignore examples and nested closures unrelated to the root plugins block`() {
        val file = root.resolve("build.gradle")
        val example = "plugins { id '$id' version '1.20.2' }"
        val text = "/* $example */\ndef sample = \"$example\"\nsubprojects { $example }\n"
        file.writeText(text)
        val result = pass.apply(root)
        assertTrue(result.refusals.isEmpty())
        assertEquals(text, file.readText())
    }

    @Test
    fun `only retarget a referenced game version label mirroring the source`() {
        val file = root.resolve("build.gradle")
        val properties = root.resolve("gradle.properties")
        fun run(label: String, query: String, expected: String) {
            file.writeText("plugins { id '$id' version '1.20.2' }\n$query\n")
            properties.writeText("minecraft_version = 26.2\nminecraft_version_name = $label\n")
            assertTrue(pass.apply(root).refusals.isEmpty())
            assertEquals("minecraft_version = 26.1.2\nminecraft_version_name = $expected\n", properties.readText())
        }
        run("26.2", "def nameKey = 'minecraft_version_name'; project.hasProperty(nameKey)", "26.1.2")
        run("26.2", "version = project.minecraft_version_name", "26.1.2")
        run("26.2 Release", "version = project.minecraft_version_name", "26.2 Release")
        run("26.2", "// version = project.minecraft_version_name", "26.2")
        run("26.2", "version = project.property('other_name')", "26.2")
    }

    @Test
    fun `shared GradleDslParser ignores commented remap or Java preview and handles Kotlin chained version`() {
        val kts = root.resolve("build.gradle.kts")
        val before = """
            // Do not use net.fabricmc.fabric-loom-remap or --enable-preview here
            /* options.release = 27; implementation("com.mojang:minecraft:26.2") */
            plugins {
                id("$id").version("1.20.2")
            }
            dependencies {
                minecraft("com.mojang:minecraft:26.2")
            }
        """.trimIndent() + "\n"
        kts.writeText(before)
        val res = pass.apply(root)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())
        val after = kts.readText()
        assertTrue(after.contains("""id("$id").version("1.17.21")"""), after)
        assertTrue(after.contains("""minecraft("com.mojang:minecraft:26.1.2")"""), after)
        assertTrue(after.contains("""/* options.release = 27; implementation("com.mojang:minecraft:26.2") */"""), after)
    }

    @Test
    fun `only proven literal main source additions reach the layout`() {
        val project = Files.createDirectory(root.resolve("source-layout"))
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
        val info = Fabric262To2612ProjectLayout.inspect(project)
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
            val sdk = Fabric262To2612SdkContext()
            val result = Fabric262To2612GradleAndResourcePass(sdk).apply(project)
            assertTrue(result.refusals.any { it.ruleId == Fabric262To2612ProjectLayout.SOURCE_ROOTS }, script)
            assertTrue(sdk.stagedWrites.isEmpty())
            assertEquals(script, build.readText())
        }
        val kts = Files.move(build, project.resolve("build.gradle.kts"))
        kts.writeText("""sourceSets["main"].java.srcDir("other")""")
        assertFailsWith<IllegalArgumentException> { Fabric262To2612ProjectLayout.inspect(project) }
    }

    @Test
    fun `source set receivers cannot escape through aliases or closures`() {
        val project = Files.createDirectory(root.resolve("source-alias"))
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
            val sdk = Fabric262To2612SdkContext()
            val result = Fabric262To2612GradleAndResourcePass(sdk).apply(project)
            assertTrue(result.refusals.any { it.ruleId == Fabric262To2612ProjectLayout.SOURCE_ROOTS }, script)
            assertTrue(sdk.stagedWrites.isEmpty())
            assertEquals(script, build.readText())
        }
        val kts = Files.move(build, project.resolve("build.gradle.kts"))
        kts.writeText("""val j = sourceSets["main"].java; afterEvaluate { j.source(other) }""")
        assertFailsWith<Fabric262To2612ProjectLayout.UnsupportedRoots> { Fabric262To2612ProjectLayout.inspect(project) }
    }

    @Test
    fun `source container lookups require a proven unrelated key even through aliases`() {
        val project = Files.createDirectory(root.resolve("source-lookups"))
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
            val sdk = Fabric262To2612SdkContext()
            val result = Fabric262To2612GradleAndResourcePass(sdk).apply(project)
            assertTrue(result.refusals.any { it.ruleId == Fabric262To2612ProjectLayout.SOURCE_ROOTS }, script)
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
        Fabric262To2612ProjectLayout.inspect(project)
        val kts = Files.move(build, project.resolve("build.gradle.kts"))
        for (expr in listOf(
            "extensions.getByType<SourceSetContainer>()", "extensions[key]", "extensions.findByName(\"sourceSets\")",
            "project.properties.get(\"sourceSets\")", "properties.getOrDefault(key, null)", "project.properties.entries",
        )) {
            kts.writeText("val sets = $expr")
            assertFailsWith<Fabric262To2612ProjectLayout.UnsupportedRoots>(expr) { Fabric262To2612ProjectLayout.inspect(project) }
        }
    }

    @Test
    fun `source and mixin paths reject traversal absolute names file links and linked ancestors`() {
        val project = Files.createDirectory(root.resolve("project"))
        val resources = Files.createDirectories(project.resolve("src/main/resources"))
        val external = Files.createDirectory(root.resolve("outside"))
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
            assertFailsWith<IllegalArgumentException> { Fabric262To2612ProjectLayout.inspect(project) }
            assertEquals(original, sentinel.readText())
        }
        descriptor.writeText("""{"id":"sample"}""")
        Files.createSymbolicLink(project.resolve("linked"), external)
        for (dir in listOf("../outside", external.toString(), "linked/src")) {
            build.writeText("sourceSets.main.java.srcDirs += ['$dir']")
            assertFailsWith<IllegalArgumentException> { Fabric262To2612ProjectLayout.inspect(project) }
        }
        build.writeText("// sourceSets.main.java.srcDirs += ['../outside']")
        Fabric262To2612ProjectLayout.inspect(project)
    }

    @Test
    fun `add custom and unsupported declarations cannot hide incompatible dependencies`() {
        val build = root.resolve("build.gradle")
        val props = root.resolve("gradle.properties")
        val bad = "example:unmapped:2.0+26.2"
        val original = "minecraft_version=26.2\n"
        props.writeText(original)
        for (declaration in listOf(
            "dependencies { add('implementation', '$bad') }",
            "dependencies { add 'implementation', '$bad' }",
            "dependencies { customRuntime '$bad' }",
            "dependencies { implementation platform('$bad') }",
            "dependencies { implementation group: 'example', name: 'unmapped', version: '2.0+26.2' }",
            "dependencies { implementation('example:ok:1', '$bad') }",
            "dependencies { implementation libs.unverified }",
            "dependencies { constraints { implementation '$bad' } }",
            "dependencies { handler -> handler.add('implementation', '$bad') }",
            "dependencies.add('implementation', '$bad')",
            "afterEvaluate { dependencies { implementation '$bad' } }",
            "def dep = dependencies.add('implementation', '$bad')",
            "dependencies { implementation('example:ok:1') { version { strictly '2.0+26.2' } } }",
        )) {
            val script = "dependencies { minecraft 'com.mojang:minecraft:26.2' }\n$declaration"
            build.writeText(script)
            val result = pass.apply(root)
            assertTrue(result.refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_TRANSITIVE_262_DEPENDENCY
            }, declaration)
            assertEquals(script, build.readText())
            assertEquals(original, props.readText())
        }
    }

    @Test
    fun `dependency getter calls cannot escape through chained calls or aliases`() {
        val build = root.resolve("build.gradle")
        val props = root.resolve("gradle.properties")
        val original = "minecraft_version=26.2\n"
        props.writeText(original)
        val bad = "'implementation', 'example:bad:1.0+26.2'"
        for (declaration in listOf(
            "project.getDependencies().add($bad)",
            "def deps = getDependencies /* handler */ (); deps.add($bad)",
            "afterEvaluate { project?.getDependencies()?.add($bad) }",
            "def dep = project.'getDependencies'().add($bad)",
            "def s = \"\${project.getDependencies().add($bad)}\"",
        )) {
            val script = "dependencies { minecraft 'com.mojang:minecraft:26.2' }\n$declaration"
            build.writeText(script)
            val result = pass.apply(root)
            assertTrue(result.refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_TRANSITIVE_262_DEPENDENCY && it.line == 2
            }, declaration)
            assertEquals(script, build.readText())
            assertEquals(original, props.readText())
        }
        build.writeText("// project.getDependencies().add($bad)\ndef label = 'getDependencies()'\n")
        assertTrue(pass.apply(root).refusals.isEmpty())
        assertEquals("minecraft_version=26.1.2\n", props.readText())
    }

    @Test
    fun `only direct dependency blocks and verified add calls may own the handler`() {
        val build = root.resolve("build.gradle")
        val props = root.resolve("gradle.properties")
        val original = "minecraft_version=26.2\n"
        props.writeText(original)
        for (declaration in listOf(
            "def deps = project.dependencies; deps.add('minecraft', \"com.mojang:minecraft:\${project.missing}\")",
            "def deps = dependencies",
            "def deps = project?.'dependencies'",
            "def deps = project['dependencies']",
            "def deps = project.getProperty(/dependencies/)",
            "def deps = project.properties.get('dependencies'); deps.add('minecraft', \"com.mojang:minecraft:\${project.missing}\")",
            "def deps = project.getProperties().getOrDefault('dependencies', null)",
            "def deps = properties?.'get'('dependencies')",
            "def deps = project.invokeMethod('getProperty', ['dependencies'])",
            "def getter = project.&getDependencies",
            "def ref = { project.dependencies }",
            "def deps = [handler: dependencies]",
            "capture(project.dependencies)",
            "def label = \"\${capture(project.dependencies)}\"",
            "def label = \"\$project.dependencies\"",
            "org.gradle.api.artifacts.dsl.DependencyHandler handler",
            "def run = { DependencyHandler handler -> handler.add('minecraft', value) }",
            "tasks.register('other') { dependencies { minecraft 'com.mojang:minecraft:26.2' } }",
            "project.dependencies.add('minecraft', \"com.mojang:minecraft:\${project.missing}\")",
            "dependencies.add('minecraft', computed)",
            "dependencies.add('minecraft', 'com.mojang:minecraft:latest.release')",
            "def dep = dependencies.add('implementation', 'example:ok:1')",
        )) {
            val script = "dependencies { minecraft 'com.mojang:minecraft:26.2' }\n$declaration"
            build.writeText(script)
            val sdk = Fabric262To2612SdkContext()
            val result = Fabric262To2612GradleAndResourcePass(sdk).apply(root)
            assertTrue(result.refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_TRANSITIVE_262_DEPENDENCY && it.line == 2
            }, declaration)
            assertTrue(sdk.stagedWrites.isEmpty())
            assertEquals(script, build.readText())
            assertEquals(original, props.readText())
        }
        val allowed = """
            // def deps = project.dependencies
            def label = 'dependencies'
            project.dependencies { implementation 'sample:lib:1' }
            dependencies.add('minecraft', 'com.mojang:minecraft:26.2')
            project.dependencies.add('implementation', 'sample:other:1')
        """.trimIndent()
        build.writeText(allowed)
        assertTrue(pass.apply(root).refusals.isEmpty())
        assertEquals(allowed.replace("26.2", "26.1.2"), build.readText())
        val kts = Files.move(build, root.resolve("build.gradle.kts"))
        for (declaration in listOf("val deps = project.dependencies", "val ref = project::getDependencies", "val deps: DependencyHandler = handler")) {
            kts.writeText(declaration)
            assertTrue(pass.apply(root).refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_TRANSITIVE_262_DEPENDENCY
            }, declaration)
            assertEquals(declaration, kts.readText())
        }
    }

    @Test
    fun `destructuring and local bindings cannot prove dependency versions`() {
        val build = root.resolve("build.gradle")
        val props = root.resolve("gradle.properties")
        val original = "minecraft_version=26.2\ncustom=26.1.2\nloader_version=0.20.1\n"
        props.writeText(original)
        val mc = "dependencies { minecraft \"com.mojang:minecraft:\$minecraft_version\" }"
        for (script in listOf(
            "def (minecraft_version) = ['26.2']\n$mc",
            "def ( /* one */\n minecraft_version\n) = ['26.2']\n$mc",
            "def (custom) = ['26.2']\n" + mc.replace("minecraft_version", "custom"),
            "def (minecraft_version, unused) = ['26.2', 0]\n$mc",
            "(unused, minecraft_version) = [0, '26.2']\n$mc",
            "def (String unused,\n String minecraft_version, int n) = ['x', '26.2', 0]\n$mc",
            "(a, b) = pair\n$mc",
            "def unused, minecraft_version\n$mc",
            "String minecraft_version\n$mc",
            "final String minecraft_version = '26.2'\n$mc",
            "def read = { minecraft_version, unused -> unused }\n$mc",
            "def read = { minecraft_version, unused = fallback() -> unused }\n$mc",
            "def read = { String unused,\n String minecraft_version, int n -> n }\n$mc",
            "def read(minecraft_version, other) { other }\n$mc",
            "for (minecraft_version in versions) { println 1 }\n$mc",
            "def read = { project, unused -> unused }\n" + mc.replace("\$minecraft_version", "\${project.minecraft_version}"),
            "def read = { custom, other -> other }\n" + mc.replace("minecraft_version", "custom"),
            "def custom = '26.2'\ndependencies { implementation \"example:other:\$custom\" }",
            "def read = { loader_version, other -> other }\ndependencies { implementation \"net.fabricmc:fabric-loader:\$loader_version\" }",
        )) {
            build.writeText(script)
            val sdk = Fabric262To2612SdkContext()
            val result = Fabric262To2612GradleAndResourcePass(sdk).apply(root)
            assertTrue(result.refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_TRANSITIVE_262_DEPENDENCY
            }, script)
            assertTrue(sdk.stagedWrites.isEmpty())
            assertEquals(script, build.readText())
            assertEquals(original, props.readText())
        }
        val allowed = "// (minecraft_version, b) = pair\ndef read = { a, b = project.minecraft_version -> a }\nprintln project.minecraft_version\n$mc"
        build.writeText(allowed)
        assertTrue(pass.apply(root).refusals.isEmpty())
        assertEquals(allowed, build.readText())
        assertEquals(original.replace("minecraft_version=26.2", "minecraft_version=26.1.2"), props.readText())
    }

    @Test
    fun `interpolated Minecraft must prove the exact effective target before any writes`() {
        val build = root.resolve("build.gradle")
        val props = root.resolve("gradle.properties")
        val original = "minecraft_version=26.2\nstale=26.2\nshadow=26.1.2\n"
        props.writeText(original)
        for (version in listOf(
            "\${project.missing}", "\$unknown", "\${project.stale}", "\${project.pickVersion()}",
            "\${project.minecraft_version}-preview", "\${project.minecraft_version}\$suffix", "\$shadow",
        )) {
            val script = "def shadow = '26.2'\ndependencies { add('minecraft', \"com.mojang:minecraft:$version\") }"
            build.writeText(script)
            val result = pass.apply(root)
            assertTrue(result.refusals.any {
                it.ruleId == Fabric262To2612GradleAndResourcePass.RULE_TRANSITIVE_262_DEPENDENCY
            }, version)
            assertEquals(script, build.readText())
            assertEquals(original, props.readText())
        }
        val script = "println project.minecraft_version\ndependencies { minecraft \"com.mojang:minecraft:\${project.minecraft_version}\" }"
        build.writeText(script)
        assertTrue(pass.apply(root).refusals.isEmpty())
        assertEquals(script, build.readText())
        assertEquals(original.replace("minecraft_version=26.2", "minecraft_version=26.1.2"), props.readText())
        val kts = Files.move(build, root.resolve("build.gradle.kts"))
        val kotlin = """dependencies { minecraft("com.mojang:minecraft:${'$'}{project.property("minecraft_version")}") }"""
        kts.writeText(kotlin)
        assertTrue(pass.apply(root).refusals.isEmpty())
        val unresolved = kotlin.replace("minecraft_version", "missing")
        kts.writeText(unresolved)
        assertTrue(pass.apply(root).refusals.any { "AMBIGUOUS_OWNERSHIP" in it.reason })
        assertEquals(unresolved, kts.readText())
    }

    @Test
    fun `Kotlin add retargets only proven coordinates and checks third party versions`() {
        val build = root.resolve("build.gradle.kts")
        val original = """dependencies { add("minecraft", "com.mojang:minecraft:26.2"); add("implementation", "example:ok:1.0") }"""
        build.writeText(original)
        assertTrue(pass.apply(root).refusals.isEmpty())
        assertEquals(original.replace("26.2", "26.1.2"), build.readText())
        val bad = original.replace("example:ok:1.0", "example:bad:1.0+26.2")
        build.writeText(bad)
        assertTrue(pass.apply(root).refusals.any { "MISSING_TARGET_SDK" in it.reason })
        assertEquals(bad, build.readText())
    }

    @Test
    fun `only direct dependency arguments own coordinates`() {
        val file = root.resolve("build.gradle")
        val mc = "com.mojang:minecraft:26.2"
        val script = """
            def message = '$mc'
            dependencies {
                println '$mc'
                def sample = '$mc'
                minecraft '$mc'
                implementation('com.example:stable:1.0') { because '$mc' }
            }
            tasks.register('other') { println '$mc' }
        """.trimIndent()
        file.writeText(script)
        val result = pass.apply(root)
        assertTrue(result.refusals.isEmpty(), result.toString())
        assertEquals(script.replaceFirst("minecraft '$mc'", "minecraft 'com.mojang:minecraft:26.1.2'"), file.readText())
    }

    @Test
    fun `late failure restores earlier edits and never overwrites a foreign occupant`() {
        for (swap in listOf(false, true)) {
            val dir = Files.createDirectory(root.resolve("swap-$swap"))
            val first = dir.resolve("first").also { it.writeText("original") }
            val last = dir.resolve("last").also { it.writeText("last") }
            val inputs = ProjectFileJournal(dir)
            inputs.readText(first)
            inputs.readText(last)
            val failure = assertFailsWith<java.io.IOException> {
                inputs.commit(linkedMapOf(first to "edited".toByteArray(), last to "end".toByteArray()),
                    before = { step, path ->
                        if (step == ProjectFileJournal.Step.INSTALL && path == last) {
                            assertEquals("edited", first.readText())
                            if (swap) Files.move(Files.copy(first, dir.resolve("other")), first,
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                            throw java.io.IOException("fault")
                        }
                    })
            }
            assertEquals("last", last.readText())
            assertEquals(if (swap) "edited" else "original", first.readText())
            assertEquals(if (swap) 1 else 0, failure.suppressed.size)
            if (swap) {
                val recovery = Files.list(dir).use { paths ->
                    paths.toList().single { it.fileName.toString().startsWith(".modporter-recovery-") }
                }
                assertEquals("original", recovery.readText())
            }
        }
    }

    @Test
    fun `validation refuses an unowned staged path and a stale analysed build`() {
        val project = Files.createDirectory(root.resolve("staging"))
        val build = project.resolve("build.gradle")
        val outside = root.resolve("outside").also { it.writeText("original") }
        for (external in listOf(true, false)) {
            build.writeText("dependencies { minecraft 'com.mojang:minecraft:26.2' }")
            val sdk = Fabric262To2612SdkContext(deferFlush = true)
            assertEquals(0, Fabric262To2612GradleAndResourcePass(sdk).apply(project).errorCount)
            assertTrue(build in sdk.stagedWrites)
            if (external) sdk.stagedWrites[outside] = "changed" else build.writeText("// concurrent edit")
            val prior = build.readText()
            assertFailsWith<IllegalArgumentException> { Fabric262To2612ValidationPass(sdk).apply(project) }
            assertEquals(prior, build.readText())
            assertEquals("original", outside.readText())
            assertTrue(sdk.stagedWrites.isEmpty())
        }
    }
}
