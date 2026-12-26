package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612BuildLogic
import com.modporter.rules.neoforge1211to2612.Neo2612BuildPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** Gradle 9 build logic of a multi-project build with buildSrc (the shape of WorldEdit's 1.21.1 build). */
class Neo2612BuildLogicTest {
    @TempDir lateinit var temp: Path
    private fun context() = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent() + "\n") }

    @Test fun `bare datagen targets the declared mod without overriding authored run arguments`() {
        val script = """
            plugins { id 'net.neoforged.moddev' }
            neoForge {
                runs {
                    configureEach { systemProperty 'enabled', mod_id }
                    data { data() }
                }
                mods { "${'$'}{mod_id}" { sourceSet sourceSets.main } }
            }
        """.trimIndent()
        val pass = Neo2612BuildPass(context())
        fun migrate(name: String, input: String, id: String = "sample"): String {
            val root = temp.resolve(name).createDirectories()
            put(root, "gradle.properties", "mod_id=$id")
            val file = put(root, "build.gradle", input)
            assertEquals(emptyList(), pass.apply(root).errors)
            assertEquals(0, pass.apply(root).changeCount)
            return file.readText()
        }
        val args = "programArguments.addAll '--mod', mod_id, '--all', '--output', file('src/generated/resources').absolutePath"
        assertContains(migrate("bare", script), "clientData(); $args")
        assertFalse(args in migrate("custom", script.replace("data()", "data(); programArguments.add '--all'")))
        assertFalse(args in migrate("shared", script.replace("configureEach {", "configureEach { programArguments.add '--flat';")))
        assertFalse(args in migrate("unknown", script.replace("sourceSets.main", "sourceSets.test")))
        assertFalse(args in migrate("invalid", script, "bad.id"))
    }

    @Test fun `only compiled shared Java projects use target game classes and generated helpers`() {
        val root = temp.resolve("joined").createDirectories()
        put(root, "settings.gradle", "include 'shared', 'loader', 'unrelated'")
        put(root, "build.gradle", "plugins { id 'java' }")
        put(root, "loader/build.gradle", "plugins { id 'net.neoforged.moddev' }")
        put(root, "loader/src/main/java/mod/Main.java", "package mod; class Main {}")
        put(root, "loader/src/main/resources/META-INF/neoforge.mods.toml", "[[mods]]\nmodId=\"example\"")
        val script = """
            plugins { id 'net.neoforged.moddev' }
            neoForge {
                neoFormVersion = neo_form_version
                parchment { mappingsVersion = pinned }
                accessTransformers.from(file('access.cfg'))
            }
            artifacts { commonJava sourceSets.main.java.sourceDirectories.singleFile }
        """
        val shared = put(root, "shared/build.gradle", script)
        val unrelated = put(root, "unrelated/build.gradle", script)
        val java = root.resolve("shared/src/main/java")
        put(java, "lib/Shared.java", "package lib; class Shared {}")
        val pass = Neo2612BuildPass(context(), sourceJavaRoots = { listOf(java) })
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val target = shared.readText()
        assertContains(target, "version = '${context().target.loaderVersion}'")
        assertContains(target, "source(rootProject.fileTree('loader/src/main/java')")
        assertContains(target, "include 'com/modporter/generated/**/*.java'")
        assertContains(target, "exclude 'com/modporter/generated/**/loader/**/*.java'")
        assertContains(target, "accessTransformers.from(file('access.cfg'))")
        assertContains(target, "commonJava sourceSets.main.java.sourceDirectories.singleFile")
        assertFalse("parchment {" in target)
        assertContains(unrelated.readText(), "neoFormVersion = neo_form_version")
        assertFalse("modporter-shared-compile-inputs" in unrelated.readText())
        assertEquals(0, pass.apply(root).changeCount)
    }

    @Test fun `shared loader convention selects the target Java release only for the toolchain`() {
        val root = temp.resolve("convention").createDirectories()
        put(root, "build.gradle", "plugins { id 'java' }")
        val properties = put(root, "gradle.properties", "java_version=21")
        val read = "toolchain.languageVersion = JavaLanguageVersion.of(java_version)"
        val script = put(root, "buildSrc/src/main/groovy/multiloader-common.gradle",
            "java { $read }\n// $read\nprintln(java_version)")
        val local = put(root, "buildSrc/src/main/groovy/local.gradle", "def java_version = 21\njava { $read }")
        val pass = Neo2612BuildPass(context(), sourceLoaderVersion = { "21.1.230" })
        assertEquals(emptyList(), pass.apply(root).errors)
        assertTrue("JavaLanguageVersion.of(25)" in script.readText(), script.readText())
        assertTrue("// $read" in script.readText() && "println(java_version)" in script.readText())
        assertTrue(read in local.readText() && "java_version=21" in properties.readText())
        assertEquals(0, pass.apply(root).changeCount)
    }

    @Test fun `Xaero compiler support coexists with the generated archive contract on repeated migration`() {
        for (name in listOf("build.gradle", "build.gradle.kts")) {
            val root = temp.resolve(name).createDirectories()
            val script = put(root, name, """
                plugins { id("java") }
                dependencies {
                    compileOnly("curse.maven:xaeros-world-map-317780:6212636")
                }
            """)
            val pass = Neo2612BuildPass(context(), sourceLoaderVersion = { "21.1.230" })
            val first = pass.apply(root)
            assertEquals(emptyList(), first.errors)
            val migrated = script.readText()
            val xaero = migrated.indexOf("gradle/modporter-xaero-compile.gradle")
            assertTrue(xaero >= 0 && xaero < migrated.indexOf("// modporter-neo2612-packaging-v1"), migrated)
            val second = pass.apply(root)
            assertEquals(emptyList(), second.errors)
            assertEquals(0, second.changeCount)
            assertEquals(migrated, script.readText())
        }
    }

    @Test fun `build plugins move to Gradle 9 successors and platform literals and release parameters follow the target`() {
        val root = temp.resolve("build").createDirectories()
        put(root, "settings.gradle.kts", """rootProject.name = "example"""")
        put(root, "build.gradle.kts", """println("root")""")
        val buildSrc = put(root, "buildSrc/build.gradle.kts", """
            dependencies {
                implementation("gradle.plugin.org.cadixdev.gradle:licenser:0.6.1")
                implementation("com.github.johnrengelman:shadow:8.1.1")
                implementation("org.jfrog.buildinfo:build-info-extractor-gradle:4.32.0")
                implementation("net.neoforged:moddev-gradle:2.0.140")
            }
        """)
        val config = put(root, "buildSrc/src/main/kotlin/Config.kt", """
            import org.cadixdev.gradle.licenser.LicenseExtension
            import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

            fun Project.applyCommonJavaConfiguration(sourcesJar: Boolean, javaRelease: Int = 8) {
                apply(plugin = "org.cadixdev.licenser")
                tasks.withType<JavaCompile>().configureEach {
                    options.release.set(javaRelease)
                }
            }

            fun Project.applyPlatformConfiguration(javaRelease: Int = 8) {
                applyCommonJavaConfiguration(sourcesJar = true, javaRelease = javaRelease)
                apply(plugin = "com.github.johnrengelman.shadow")
                tasks.register<ShadowJar>("jar") {
                    configurations = listOf(project.configurations["shade"])
                }
            }

            fun Project.unrelated(count: Int) {
                println(count)
            }
        """)
        val module = put(root, "example-neoforge/build.gradle.kts", """
            plugins {
                id("net.neoforged.moddev")
            }
            applyPlatformConfiguration(javaRelease = 21)
            unrelated(count = 21)
            val minecraftVersion = "1.21.1"
            val forgeVersion = "21.1.230"
            neoForge {
                version = "21.1.230"
            }
        """)
        val tool = put(root, "example-core/doctools/build.gradle.kts", """
            plugins {
                kotlin("jvm") version "1.8.20"
            }
            tasks.withType<KotlinCompile> {
                kotlinOptions.jvmTarget = "17"
            }
        """)

        val result = Neo2612BuildPass(context(), sourceLoaderVersion = { "21.1.230" }).apply(root)

        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val buildLogic = buildSrc.readText()
        assertTrue(buildLogic.contains("net.minecraftforge:licenser:1.2.0"), buildLogic)
        assertTrue(buildLogic.contains("com.gradleup.shadow:shadow-gradle-plugin:9.2.2"), buildLogic)
        assertTrue(buildLogic.contains("org.jfrog.buildinfo:build-info-extractor-gradle:6.0.5"), buildLogic)
        assertTrue(buildLogic.contains("net.neoforged:moddev-gradle:2.0.148"), buildLogic)
        val code = config.readText()
        assertTrue(code.contains("import net.minecraftforge.licenser.LicenseExtension"), code)
        assertTrue(code.contains("""apply(plugin = "net.minecraftforge.licenser")"""), code)
        assertTrue(code.contains("""apply(plugin = "com.gradleup.shadow")"""), code)
        assertTrue(code.contains("""configurations.set(listOf(project.configurations["shade"]))"""), code)
        val script = module.readText()
        assertTrue(script.contains("applyPlatformConfiguration(javaRelease = 25)"), script)
        assertTrue(script.contains("unrelated(count = 21)"), script)
        assertTrue(script.contains("""val minecraftVersion = "26.1.2""""), script)
        assertTrue(script.contains("""val forgeVersion = "26.1.2.126""""), script)
        assertTrue(script.contains("""version = "26.1.2.126""""), script)
        val doctools = tool.readText()
        assertTrue(doctools.contains("""kotlin("jvm") version "2.2.20""""), doctools)
        assertTrue(doctools.contains("compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)"), doctools)
    }

    private val logic = Neo2612BuildLogic("net.neoforged.moddev", "2.0.148")
    private val shadowExclusion = "task.includedDependencies.convention(task.dependencyFilter.zip(task.configurations) { filter, shaded -> filter.resolve(shaded).minus(platform) })"

    @Test fun `WorldEdit's packaging leaves out the game ModDevGradle declares and its JUnit tests get the Gradle 9 launcher`() {
        val root = temp.resolve("worldedit").createDirectories()
        put(root, "settings.gradle.kts", """rootProject.name = "worldedit"""")
        put(root, "build.gradle.kts", """println("root")""")
        put(root, "buildSrc/build.gradle.kts", """
            plugins {
                `kotlin-dsl`
            }
            dependencies {
                implementation("com.github.johnrengelman:shadow:8.1.1")
                implementation("net.neoforged:moddev-gradle:2.0.140")
            }
        """)
        put(root, "buildSrc/src/main/kotlin/Versions.kt", """
            object Versions {
                const val JUNIT = "5.8.1"
            }
        """)
        val common = put(root, "buildSrc/src/main/kotlin/CommonJavaConfig.kt", """
            fun Project.applyCommonJavaConfiguration() {
                tasks.withType<Test>().configureEach {
                    useJUnitPlatform()
                }
                dependencies {
                    "compileOnly"("com.google.code.findbugs:jsr305:3.0.2")
                    "testImplementation"("org.junit.jupiter:junit-jupiter-api:${'$'}{Versions.JUNIT}")
                    "testImplementation"("org.junit.jupiter:junit-jupiter-params:${'$'}{Versions.JUNIT}")
                    "testRuntimeOnly"("org.junit.jupiter:junit-jupiter-engine:${'$'}{Versions.JUNIT}")
                }
            }
        """)
        val platform = put(root, "buildSrc/src/main/kotlin/PlatformConfig.kt", """
            import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

            fun Project.applyShadowConfiguration() {
                apply(plugin = "com.github.johnrengelman.shadow")
                tasks.named<ShadowJar>("shadowJar") {
                    archiveClassifier.set("dist")
                    dependencies {
                        include(project(":worldedit-core"))
                    }
                    minimize()
                }
            }
        """)
        put(root, "worldedit-neoforge/build.gradle.kts", """
            plugins {
                id("net.neoforged.moddev")
            }
            applyCommonJavaConfiguration()
            applyShadowConfiguration()
            neoForge {
                version = "21.1.230"
            }
        """)

        val result = Neo2612BuildPass(context(), sourceLoaderVersion = { "21.1.230" }).apply(root)

        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val shadow = platform.readText()
        val applied = """    apply(plugin = "com.gradleup.shadow")""" + "\n"
        assertTrue(shadow.contains(applied + "    // ModPorter: ModDevGradle declares the game as file dependencies"), shadow)
        assertTrue(shadow.contains("    tasks.withType(com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar::class.java).configureEach("), shadow)
        assertTrue(shadow.contains("""listOf("modDevRuntimeDependencies", "modDevCompileDependencies")"""), shadow)
        assertTrue(shadow.contains(shadowExclusion), shadow)
        assertTrue(shadow.contains("""include(project(":worldedit-core"))"""), shadow) // the module filter stays as written
        val tests = common.readText()
        assertTrue(tests.contains("""
            |        "testRuntimeOnly"("org.junit.jupiter:junit-jupiter-engine:${'$'}{Versions.JUNIT}")
            |        "testRuntimeOnly"(platform("org.junit:junit-bom:${'$'}{Versions.JUNIT}"))
            |        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
            |    }
        """.trimMargin()), tests)
        assertEquals(1, Regex("junit-platform-launcher").findAll(tests).count(), tests)
        val rules = result.changes.map { it.ruleId }
        assertTrue(Neo2612BuildLogic.SHADOW_PLATFORM_RULE in rules && Neo2612BuildLogic.JUNIT_LAUNCHER_RULE in rules, rules.toString())
        val notes = result.notes.filter { it.section == "Gradle 9 build logic" }.map { it.text }
        assertTrue(notes.any { it.startsWith("buildSrc/src/main/kotlin/PlatformConfig.kt: ShadowJar tasks leave out") }, notes.toString())
        assertTrue(notes.any { it.startsWith("buildSrc/src/main/kotlin/CommonJavaConfig.kt: testRuntimeOnly declares org.junit.platform:junit-platform-launcher, " +
            "aligned by platform org.junit:junit-bom:${'$'}{Versions.JUNIT} (= 5.8.1)") && "test_framework_implementation_dependencies" in it }, notes.toString())
    }

    @Test fun `Shadow applied by a Groovy plugins block or apply statement leaves out the game, once`() {
        val root = temp.resolve("groovy").createDirectories()
        val rootScript = root.resolve("build.gradle")
        val mod = root.resolve("mod/build.gradle")
        val texts = mapOf(
            rootScript to "plugins {\n    id 'com.gradleup.shadow' version '9.2.2' apply false\n}\n",
            mod to "plugins {\n    id 'net.neoforged.moddev'\n    id 'com.gradleup.shadow' version '9.2.2'\n}\n\nshadowJar {\n    archiveClassifier = ''\n}\n",
            root.resolve("other/build.gradle") to "subprojects {\n    apply plugin: 'com.gradleup.shadow'\n}",
        )

        val first = logic.shadowPlatformFiles(root, texts)

        assertFalse(rootScript in first.texts) // `apply false` declares the plugin without applying it
        val script = first.texts.getValue(mod)
        assertTrue(script.startsWith("plugins {\n    id 'net.neoforged.moddev'\n    id 'com.gradleup.shadow' version '9.2.2'\n}\n// ModPorter: ModDevGradle declares"), script)
        assertTrue(script.contains("tasks.withType(com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar).configureEach { task ->"), script)
        assertTrue(script.contains("['modDevRuntimeDependencies', 'modDevCompileDependencies']"), script)
        assertTrue(script.contains(shadowExclusion), script)
        assertTrue(script.endsWith("shadowJar {\n    archiveClassifier = ''\n}\n"), script)
        val nested = first.texts.getValue(root.resolve("other/build.gradle"))
        assertTrue(nested.startsWith("subprojects {\n    apply plugin: 'com.gradleup.shadow'\n    // ModPorter: ModDevGradle declares"), nested)
        assertTrue(nested.trimEnd().endsWith("    }\n}"), nested)
        assertEquals(emptyMap(), logic.shadowPlatformFiles(root, texts + first.texts).texts) // already migrated
        assertEquals(emptyMap(), Neo2612BuildLogic("net.neoforged.gradle.userdev", "7.1.25").shadowPlatformFiles(root, texts).texts)
    }

    @Test fun `Shadow configured where its application cannot be located fails closed`() {
        val root = temp.resolve("unlocated").createDirectories()
        val error = assertFailsWith<IllegalArgumentException> {
            logic.shadowPlatformFiles(root, mapOf(root.resolve("build.gradle.kts") to "plugins {\n    alias(libs.plugins.shadow)\n}\ntasks.shadowJar {\n    minimize()\n}\n"))
        }
        assertTrue(error.message!!.contains("where it applies the Shadow plugin could not be located"), error.message)
    }

    @Test fun `the JUnit Platform launcher follows each declaration style and its version source`() {
        val root = temp.resolve("junit").createDirectories()
        put(root, "gradle.properties", "junit_version=5.9.3")
        val groovy = root.resolve("a/build.gradle")
        val property = root.resolve("b/build.gradle")
        val bom = root.resolve("c/build.gradle.kts")
        val named = root.resolve("d/build.gradle")
        val texts = mapOf(
            groovy to "test {\n    useJUnitPlatform()\n}\ndependencies {\n    testImplementation 'org.junit.jupiter:junit-jupiter:5.10.2'\n}\n",
            property to "dependencies {\n  testImplementation \"org.junit.jupiter:junit-jupiter-api:${'$'}{junit_version}\"\n  testRuntimeOnly(\"org.junit.jupiter:junit-jupiter-engine:${'$'}junit_version\")\n}",
            bom to "dependencies {\n    testImplementation(platform(\"org.junit:junit-bom:5.11.4\"))\n    testImplementation(\"org.junit.jupiter:junit-jupiter\")\n}\n",
            named to "dependencies {\n    testImplementation group: 'org.junit.jupiter', name: 'junit-jupiter', version: '5.10.3'\n}\n",
        )

        val rewrite = logic.junitPlatformLauncher(root, texts)

        assertEquals("test {\n    useJUnitPlatform()\n}\ndependencies {\n    testImplementation 'org.junit.jupiter:junit-jupiter:5.10.2'\n" +
            "    testRuntimeOnly platform('org.junit:junit-bom:5.10.2')\n    testRuntimeOnly 'org.junit.platform:junit-platform-launcher'\n}\n", rewrite.texts[groovy])
        assertEquals("dependencies {\n  testImplementation \"org.junit.jupiter:junit-jupiter-api:${'$'}{junit_version}\"\n" +
            "  testRuntimeOnly(\"org.junit.jupiter:junit-jupiter-engine:${'$'}junit_version\")\n" +
            "  testRuntimeOnly(platform(\"org.junit:junit-bom:${'$'}junit_version\"))\n  testRuntimeOnly(\"org.junit.platform:junit-platform-launcher\")\n}",
            rewrite.texts[property])
        assertEquals("dependencies {\n    testImplementation(platform(\"org.junit:junit-bom:5.11.4\"))\n    testImplementation(\"org.junit.jupiter:junit-jupiter\")\n" +
            "    testRuntimeOnly(\"org.junit.platform:junit-platform-launcher\")\n}\n", rewrite.texts[bom])
        assertEquals("dependencies {\n    testImplementation group: 'org.junit.jupiter', name: 'junit-jupiter', version: '5.10.3'\n" +
            "    testRuntimeOnly platform('org.junit:junit-bom:5.10.3')\n    testRuntimeOnly 'org.junit.platform:junit-platform-launcher'\n}\n", rewrite.texts[named])
        assertTrue(rewrite.notes.any { it.startsWith("b/build.gradle: testRuntimeOnly declares") && "(= 5.9.3)" in it }, rewrite.notes.toString())
        assertEquals(emptyMap(), logic.junitPlatformLauncher(root, texts + rewrite.texts).texts) // the launcher is declared now
    }

    @Test fun `the JUnit Platform launcher is left alone without the JUnit Platform or with its own declaration`() {
        val root = temp.resolve("junit-none").createDirectories()
        val script = root.resolve("build.gradle")
        val declared = "test { useJUnitPlatform() }\ndependencies {\n    testImplementation 'org.junit.jupiter:junit-jupiter:5.10.2'\n    testRuntimeOnly 'org.junit.platform:junit-platform-launcher:1.10.2'\n}\n"
        assertEquals(emptyMap(), logic.junitPlatformLauncher(root, mapOf(script to declared)).texts)
        assertEquals(emptyMap(), logic.junitPlatformLauncher(root, mapOf(script to "dependencies {\n    testImplementation 'org.junit.jupiter:junit-jupiter:5.10.2'\n}\n")).texts)
        // A JUnit Platform convention without JUnit declarations or test sources runs no test.
        assertEquals(emptyMap(), logic.junitPlatformLauncher(root, mapOf(script to "test { useJUnitPlatform() }\n")).texts)
    }

    @Test fun `a JUnit version the launcher cannot be aligned with fails closed`() {
        val root = temp.resolve("junit-closed").createDirectories()
        val script = root.resolve("build.gradle")
        fun error(text: String) = assertFailsWith<IllegalArgumentException> { logic.junitPlatformLauncher(root, mapOf(script to text)) }.message!!
        assertTrue(error("test { useJUnitPlatform() }\ndependencies { testImplementation 'org.junit.jupiter:junit-jupiter-engine:5.1.0' }\n")
            .contains("JUnit 5.1.0 has no junit-bom"))
        assertTrue(error("test { useJUnitPlatform() }\ndependencies { testImplementation \"org.junit.jupiter:junit-jupiter-engine:${'$'}{junitVersion}\" }\n")
            .contains("does not resolve to a single value"))
        assertTrue(error("test { useJUnitPlatform() }\ndependencies { testImplementation 'org.junit.jupiter:junit-jupiter-engine' }\n")
            .contains("without a version and no junit-bom platform"))
        put(root, "src/test/java/ExampleTest.java", "class ExampleTest {}")
        assertTrue(error("test { useJUnitPlatform() }\n").contains("declares no JUnit Jupiter or Vintage dependency"))
    }

    @Test fun `ModDevGradle modules with test sources extend main compile and runtime classpaths idempotently`() {
        val root = temp.resolve("moddev-test-cp").createDirectories()
        val groovyModule = root.resolve("groovy-mod").createDirectories()
        val groovyBuild = put(groovyModule, "build.gradle", "plugins { id 'net.neoforged.moddev' version '2.0.140' }\nneoForge {}\n")
        put(groovyModule, "src/test/java/example/SampleTest.java", "class SampleTest {}")

        val ktsModule = root.resolve("kts-mod").createDirectories()
        val ktsBuild = put(ktsModule, "build.gradle.kts", "plugins { id(\"net.neoforged.moddev\") version \"2.0.140\" }\nneoForge {}\n")
        put(ktsModule, "src/test/java/example/SampleTest.java", "class SampleTest {}")

        val libModule = root.resolve("lib-mod").createDirectories()
        val libBuild = put(libModule, "build.gradle", "plugins { id 'net.neoforged.moddev' version '2.0.140' }\nneoForge {}\n")
        put(libModule, "src/test/java/example/LibTestMod.java", "class LibTestMod {}")
        put(libModule, "src/test/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n")

        val texts = mapOf(
            groovyBuild to groovyBuild.readText(),
            ktsBuild to ktsBuild.readText(),
            libBuild to libBuild.readText(),
        )
        val first = logic.modDevTestClasspath(root, texts)
        assertTrue("sourceSets.named('test')" in first.texts.getValue(groovyBuild))
        assertTrue("compileClasspath += sourceSets.main.compileClasspath" in first.texts.getValue(groovyBuild))
        assertTrue("SourceSetContainer>().named(\"test\")" in first.texts.getValue(ktsBuild))
        assertFalse(libBuild in first.texts)

        val second = logic.modDevTestClasspath(root, texts + first.texts)
        assertEquals(emptyMap(), second.texts)
    }

    @Test fun `migrated build scripts drop -Werror while preserving Xlint flags`() {
        val pass = Neo2612BuildPass(context(), sourceLoaderVersion = { "21.1.230" })
        val chainedGroovy = """compileJava.options.compilerArgs << "-Xlint:all,-classfile,-processing,-deprecation" << "-Werror""""
        assertEquals(
            """compileJava.options.compilerArgs << "-Xlint:all,-classfile,-processing,-deprecation"""",
            pass.relaxMigratedCompilerWarnings(chainedGroovy)
        )
        val listed = """options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))"""
        assertEquals("""options.compilerArgs.addAll(listOf("-Xlint:all"))""", pass.relaxMigratedCompilerWarnings(listed))
        val standaloneAdd = "options.compilerArgs.add(\"-Xlint:all\")\noptions.compilerArgs.add(\"-Werror\")\n"
        assertEquals("options.compilerArgs.add(\"-Xlint:all\")\n", pass.relaxMigratedCompilerWarnings(standaloneAdd))
        val standaloneAppend = "compileJava.options.compilerArgs << '-Werror'\ncompileJava.options.encoding = 'UTF-8'\n"
        assertEquals("compileJava.options.encoding = 'UTF-8'\n", pass.relaxMigratedCompilerWarnings(standaloneAppend))
    }

    @Test fun `ModDevGradle 2 DataFileCollection migrates accessTransformers and interfaceInjectionData add calls only inside neoForge`() {
        val kts = """
            val accessTransformers = mutableListOf<String>()
            accessTransformers.add("outside.cfg")
            neoForge {
                version = "21.1.230"
                accessTransformers.add(project(":common").file("src/main/resources/META-INF/accesstransformer.cfg").absolutePath)
                interfaceInjectionData.addAll(listOf("a.json", "b.json"))
            }
            neoForge.accessTransformers.add(file("extra.cfg"))
        """.trimIndent()
        val migratedKts = logic.migrate(kts)
        assertContains(migratedKts, """accessTransformers.add("outside.cfg")""")
        assertContains(migratedKts, """accessTransformers.from(project(":common").file("src/main/resources/META-INF/accesstransformer.cfg").absolutePath)""")
        assertContains(migratedKts, """interfaceInjectionData.from(listOf("a.json", "b.json"))""")
        assertContains(migratedKts, """neoForge.accessTransformers.from(file("extra.cfg"))""")
        assertEquals(migratedKts, logic.migrate(migratedKts))

        val groovy = """
            neoForge {
                accessTransformers.add file('src/main/resources/META-INF/accesstransformer.cfg')
                // accessTransformers.add('commented.cfg')
            }
        """.trimIndent()
        val migratedGroovy = logic.migrate(groovy)
        assertContains(migratedGroovy, "accessTransformers.from file('src/main/resources/META-INF/accesstransformer.cfg')")
        assertContains(migratedGroovy, "// accessTransformers.add('commented.cfg')")

        val shadowed = """
            neoForge {
                val accessTransformers = mutableListOf<String>()
                accessTransformers.add("local.cfg")
            }
        """.trimIndent()
        assertEquals(shadowed, logic.migrate(shadowed))
        assertEquals(kts, Neo2612BuildLogic("net.neoforged.gradle.userdev", "7.1.25").migrate(kts))
    }

    @Test fun `gradle-mod-utils upgrades named dependencies and migrates smallChangelog to GitChangelogValue`() {
        val buildSrc = """
            dependencies {
                implementation(group = "com.blamejared", name = "gradle-mod-utils", version = "1.0.3")
                implementation group: 'com.github.johnrengelman', name: 'shadow', version: '8.1.1'
            }
        """.trimIndent()
        val migratedDeps = logic.migrate(buildSrc)
        assertContains(migratedDeps, """implementation(group = "com.blamejared", name = "gradle-mod-utils", version = "1.0.6")""")
        assertContains(migratedDeps, "implementation group: 'com.gradleup.shadow', name: 'shadow-gradle-plugin', version: '9.2.2'")

        val kts = """
            import com.blamejared.gradle.mod.utils.GMUtils
            val text = GMUtils.smallChangelog(project, "https://example.org/repo").take(1000)
        """.trimIndent()
        val migratedKts = logic.migrate(kts, kotlinDsl = true)
        assertContains(migratedKts, "com.blamejared.gradle.mod.utils.values.GitChangelogValue::class.java")
        assertContains(migratedKts, """parameters.repository.set("https://example.org/repo")""")
        assertContains(migratedKts, ") }.get() }.getOrDefault(\"\").take(1000)")
        assertEquals(migratedKts, logic.migrate(migratedKts, kotlinDsl = true))

        val groovy = """
            import com.blamejared.gradle.mod.utils.GMUtils
            def text = GMUtils.smallChangelog(project, 'https://example.org/repo')
        """.trimIndent()
        val migratedGroovy = logic.migrate(groovy, kotlinDsl = false)
        assertContains(migratedGroovy, "providers.of(com.blamejared.gradle.mod.utils.values.GitChangelogValue)")
        assertContains(migratedGroovy, "it.parameters.repository.set('https://example.org/repo')")

        val unimported = """val text = GMUtils.smallChangelog(project, "https://example.org/repo")"""
        assertEquals(unimported, logic.migrate(unimported, kotlinDsl = true))

        val capability = """
            dependencies {
                compileOnly(project(":common")) {
                    capabilities {
                        requireCapability("${'$'}group:sample")
                        requireCapability("${'$'}{group}:other")
                        requireCapability("${'$'}{project.group}:already")
                        // requireCapability("${'$'}group:commented")
                    }
                }
            }
        """.trimIndent()
        val migratedCap = logic.migrate(capability, kotlinDsl = true)
        assertContains(migratedCap, """requireCapability("${'$'}{project.group}:sample")""")
        assertContains(migratedCap, """requireCapability("${'$'}{project.group}:other")""")
        assertContains(migratedCap, """requireCapability("${'$'}{project.group}:already")""")
        assertContains(migratedCap, """// requireCapability("${'$'}group:commented")""")
        assertEquals(migratedCap, logic.migrate(migratedCap, kotlinDsl = true))

        val apKts = """
            dependencies {
                annotationProcessor("org.example:processor:1.0.0")
            }
        """.trimIndent()
        val migratedApKts = logic.migrate(apKts, kotlinDsl = true)
        assertContains(migratedApKts, "// modporter-gradle9-ap-fork-v1")
        assertContains(migratedApKts, "options.isFork = true")
        assertContains(migratedApKts, "options.forkOptions.executable")
        assertEquals(migratedApKts, logic.migrate(migratedApKts, kotlinDsl = true))

        val apGroovy = """
            dependencies {
                annotationProcessor 'org.example:processor:1.0.0'
            }
        """.trimIndent()
        val migratedApGroovy = logic.migrate(apGroovy, kotlinDsl = false)
        assertContains(migratedApGroovy, "// modporter-gradle9-ap-fork-v1")
        assertContains(migratedApGroovy, "t.options.fork = true")
        assertEquals(migratedApGroovy, logic.migrate(migratedApGroovy, kotlinDsl = false))

        val noAp = """
            dependencies {
                implementation("org.example:lib:1.0.0")
            }
        """.trimIndent()
        assertEquals(noAp, logic.migrate(noAp, kotlinDsl = true))
    }

    @Test fun `ModDevGradle 2 rewrites additionalRuntimeClasspath dependencies to runtimeOnly inside dependencies blocks only`() {
        val groovy = """
            neoForge.runs.configureEach {
                additionalRuntimeClasspathConfiguration.extendsFrom(extraRuntime)
            }
            dependencies {
                implementation project(':core')
                if (providers.gradleProperty('packaged').getOrElse('false') != 'true') additionalRuntimeClasspath(project(':core')) { transitive = false }
                additionalRuntimeClasspath 'org.example:extra:1.0.0'
                add('additionalRuntimeClasspath', 'org.example:other:2.0.0')
                // additionalRuntimeClasspath('org.example:commented:1.0.0')
            }
        """.trimIndent()
        val migratedGroovy = logic.migrate(groovy, kotlinDsl = false)
        assertContains(migratedGroovy, "additionalRuntimeClasspathConfiguration.extendsFrom(extraRuntime)")
        assertContains(migratedGroovy, "if (providers.gradleProperty('packaged').getOrElse('false') != 'true') runtimeOnly(project(':core')) { transitive = false }")
        assertContains(migratedGroovy, "runtimeOnly 'org.example:extra:1.0.0'")
        assertContains(migratedGroovy, "add('runtimeOnly', 'org.example:other:2.0.0')")
        assertContains(migratedGroovy, "// additionalRuntimeClasspath('org.example:commented:1.0.0')")
        assertEquals(migratedGroovy, logic.migrate(migratedGroovy, kotlinDsl = false))

        val kts = """
            dependencies {
                "additionalRuntimeClasspath"(project(":sub"))
                add("additionalRuntimeClasspath", "org.example:lib:1.0.0")
            }
        """.trimIndent()
        val migratedKts = logic.migrate(kts, kotlinDsl = true)
        assertContains(migratedKts, "\"runtimeOnly\"(project(\":sub\"))")
        assertContains(migratedKts, "add(\"runtimeOnly\", \"org.example:lib:1.0.0\")")
        assertEquals(migratedKts, logic.migrate(migratedKts, kotlinDsl = true))

        val shadowed = """
            dependencies {
                val additionalRuntimeClasspath = "custom"
                println(additionalRuntimeClasspath)
            }
        """.trimIndent()
        assertEquals(shadowed, logic.migrate(shadowed, kotlinDsl = true))
        assertEquals(groovy, Neo2612BuildLogic("net.neoforged.gradle.userdev", "7.1.25").migrate(groovy, kotlinDsl = false))
    }
}
