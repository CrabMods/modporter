package com.modporter.rules.backport

import com.modporter.core.pipeline.Confidence
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NeoBackportJSpecifyTest {
    @TempDir lateinit var root: Path
    private val script = """
        plugins {
            id("net.neoforged.moddev") version "2.0.148"
        }
        java.toolchain.languageVersion = JavaLanguageVersion.of(25)
        neoForge { version = project.neo_forge_version }
    """.trimIndent()
    private val pins = "minecraft_version=26.1.2\nneo_forge_version=26.1.2.126\n"
    private val java = """
        package demo;
        import org.jspecify.annotations.Nullable;
        interface Api { @Nullable String value(@org.jspecify.annotations.NonNull String x); }
    """.trimIndent()

    private fun put(name: String, text: String) {
        val path = root.resolve(name)
        Files.createDirectories(path.parent)
        path.writeText(text)
    }
    private fun plan(build: String = script, source: String = java, props: String = pins): NeoBackportDependencies.Proposal {
        put("src/main/java/demo/Api.java", source)
        put("build.gradle", build)
        put("gradle.properties", props)
        val plan = NeoBackportDependencies.propose(root, BackportNeoBuildPass(changeWrapper = false).analyze(root))
        assertEquals(source, root.resolve("src/main/java/demo/Api.java").readText())
        assertEquals(build, root.resolve("build.gradle").readText())
        return plan
    }

    @Test fun addsNativeRuntimeCarrierOnlyToOneOwner() {
        for (build in listOf(script, "$script\nrepositories { mavenCentral() }\ndependencies { }",
            ("$script\ndependencies {\n}\n").replace("\n", "\r\n"))) {
            val p = plan(build)
            assertTrue(p.carriesJSpecify)
            assertTrue(p.build.skipped.isEmpty() && p.build.errors.isEmpty())
            val edit = p.build.changes.single { it.file.fileName.toString() == "build.gradle" }
            assertEquals(Confidence.HIGH, edit.confidence)
            assertEquals(1, Regex("""dependencies\s*\{""").findAll(edit.after).count())
            assertTrue("""implementation(jarJar("org.jspecify:jspecify:1.0.0")""" in edit.after)
            assertTrue("""strictly("[1.0.0]"); prefer("1.0.0")""" in edit.after)
            assertTrue("2.0.140" in edit.after && "of(21)" in edit.after)
            assertFalse("compileOnly" in edit.after)
            if ("\r\n" in build) assertFalse('\n' in edit.after.replace("\r\n", ""))
        }
    }

    @Test fun explicitQualifiedAndRelocatedConsumers() {
        for (annotation in listOf("NullMarked", "NullUnmarked", "NonNull", "Nullable")) {
            val target = if (annotation.startsWith("NullM") || annotation == "NullUnmarked") "class X {}"
                else "interface X { String text(); }"
            val node = "@org.jspecify.annotations.$annotation"
            val code = if (target.startsWith("class")) "$node $target" else target.replace("String", "$node String")
            assertTrue(plan(source = "package other; $code").carriesJSpecify)
        }
    }

    @Test fun noTriggerForStringsCommentsOtherPackagesAndUnusedImports() {
        for (source in listOf(
            "class X { String text = \"@org.jspecify.annotations.NonNull\"; }",
            "/* import org.jspecify.annotations.Nullable; */ class X {}",
            "import org.jspecify.annotations.Nullable; class X {}",
            "import other.Nullable; class X { @Nullable String x; }"
        )) {
            val p = plan(source = source)
            assertFalse(p.carriesJSpecify)
            assertTrue(p.build.skipped.isEmpty())
        }
    }

    @Test fun unresolvedAliasesAndShadowingNeverAdvance() {
        for (source in listOf(
            java.replace("annotations.Nullable;", "annotations.*;"),
            java.replace("interface Api {", "interface Api { @interface Nullable {}"),
            java.replace("@Nullable", "@Nullable(value = 1)"),
            java.replace("annotations.NonNull", "annotations.NotNull"),
            java.replace("interface Api", "interface Api<org>")
        )) {
            val p = plan(source = source)
            assertFalse(p.carriesJSpecify)
            assertTrue(p.build.skipped.any { "JSpecify" in it })
        }
        put("src/main/java/library/Other.java", "package org.jspecify.annotations; @interface Nullable {}")
        assertFalse(plan().carriesJSpecify)
    }

    @Test fun refusesAmbiguousPluginsDependenciesOrInterposition() {
        for (s in listOf(
            "$script\ndependencies { implementation 'other:other:1' }",
            "$script\ndependencies { compileOnly 'org.jspecify:jspecify:1.0.0' }",
            "$script\njar { exclude('META-INF/**') }",
            script.replace("plugins {", "plugins {\n    id 'other'"),
            script.replace("project.neo_forge_version", "findProperty('neo_forge_version')"),
            script.replace("project.neo_forge_version", "project.neo_forge_version + '1'")
        )) {
            val p = plan(s)
            assertFalse(p.carriesJSpecify)
            assertTrue(p.build.skipped.isNotEmpty())
        }
        assertFalse(plan(props = pins + "systemProp.other=x\n").carriesJSpecify)
        put("settings.gradle", "dependencyResolutionManagement {}")
        assertFalse(plan().carriesJSpecify)
    }

    @Test fun pendingExternalEdgesStayPendingAndComposeWithOneScript() {
        val build = script + "\n" + """
            repositories {
                maven { url = "https://maven.blamejared.com" }
            }
            dependencies {
                compileOnly "mezz.jei:jei-26.1.2-common-api:29.53.0.115"
                compileOnly "mezz.jei:jei-26.1.2-neoforge:29.53.0.115"
                runtimeOnly("mezz.jei:jei-26.1.2-neoforge:29.53.0.115") { exclude(group: "net.mezzdev.config", module: "mezz_config-26.1.2-neoforge") }
            }
        """.trimIndent()
        val p = plan(build)
        assertTrue(p.carriesJSpecify)
        assertEquals(3, p.reportedLines.size)
        assertEquals(3, p.build.skipped.size)
        val edit = p.build.changes.single { it.file.fileName.toString() == "build.gradle" }
        assertEquals(Confidence.MEDIUM, edit.confidence)
        assertTrue("19.21.2.313" in edit.after && "org.jspecify:jspecify:1.0.0" in edit.after)
        assertEquals(1, Regex("""dependencies\s*\{""").findAll(edit.after).count())
    }

    @Test fun inheritedMemberAliasesAndSecondaryBinaryProvidersAreNotOwned() {
        val sources = listOf(java.replace("interface Api", "interface Api extends External"),
            java.replace("interface Api", "import other.Nullable; interface Api"),
            java.replace("interface Api", "import static other.Types.*; interface Api"))
        for (sample in sources) {
            val p = plan(source = sample)
            assertFalse(p.carriesJSpecify)
            assertEquals(1, p.build.skipped.size)
        }
        put("src/main/resources/META-INF/jarjar/metadata.json", "{}")
        assertFalse(plan().carriesJSpecify)
    }

    @Test fun keepsTokensAtomicInOfficialSingleEntryMetadata() {
        val canonical = """{"jars":[{"identifier":{"group":"org.jspecify","artifact":"jspecify"},"version":{"range":"[1.0.0]","artifactVersion":"1.0.0"},"path":"META-INF/jarjar/jspecify-1.0.0.jar","isObfuscated":false}]}"""
        assertTrue(NeoBackportJSpecify.metadataMatches(canonical))
        assertTrue(NeoBackportJSpecify.metadataMatches("\t" + canonical.replace(":", " :\r\n ") + "\n"))
        for (bad in listOf("f alse", "fa\tlse", "fal\rse", "fals\ne", "False", "true", "\"false\"", "false,", "false false")) {
            assertFalse(NeoBackportJSpecify.metadataMatches(canonical.replace("false", bad)), bad)
        }
        for (bad in listOf(canonical + "{}", canonical.replace("org.jspecify", "org. jspecify"),
                canonical.replace("\"jars\"", "\"jars\":[],\"jars\""), canonical.replace("[1.0.0]", "[1.0.0,)"))) {
            assertFalse(NeoBackportJSpecify.metadataMatches(bad))
        }
    }

    @Test fun reservesExactNativeCarrierPathsIncludingImplicitParents() {
        val leaves = listOf("META-INF/jarjar/metadata.json", "META-INF/jarjar/jspecify-1.0.0.jar",
            "META-INF/modporter/jspecify-1.0.0/Apache-2.0.txt")
        val parents = listOf("META-INF", "META-INF/jarjar", "META-INF/modporter", "META-INF/modporter/jspecify-1.0.0")
        assertTrue(NeoBackportJSpecify.carrierLayout(leaves))
        assertTrue(NeoBackportJSpecify.carrierLayout(leaves + parents.map { "$it/" } +
            listOf("META-INF/MANIFEST.MF", "META-INF/modporter/jspecify-1.0.0/README.txt", "a/b/C.class")))
        for (leaf in leaves) {
            assertFalse(NeoBackportJSpecify.carrierLayout(leaves - leaf))
            for (bad in listOf(leaf, leaf.uppercase(), "$leaf/", "$leaf/child", leaf.uppercase() + "/child")) {
                assertFalse(NeoBackportJSpecify.carrierLayout(leaves + bad), bad)
            }
        }
        for (bad in parents + parents.map { it.lowercase() } + listOf("META-INF/versions/9/p/C.class",
                "org/jspecify/annotations/Nullable.class", "META-INF/jarjar/another.jar", "META-INF/JarJar/",
                "META-INF/jarjar/../metadata.json", "META-INF\\jarjar\\metadata.json", "/META-INF/jarjar/metadata.json")) {
            assertFalse(NeoBackportJSpecify.carrierLayout(leaves + bad), bad)
        }
    }

    @Test fun protectsLicenseAndRejectsUnverifiedJars() {
        val file = "META-INF/modporter/jspecify-1.0.0/Apache-2.0.txt"
        NeoBackportJSpecify.stage(root)
        val text = root.resolve("src/main/resources/$file").readText()
        assertTrue("Apache License" in text)
        assertFails { NeoBackportJSpecify.stage(root) }
        assertFalse(plan().carriesJSpecify)
        val jar = root.resolve("wrong.jar")
        JarOutputStream(Files.newOutputStream(jar)).use { out ->
            for ((name, content) in mapOf(file to text, "META-INF/jarjar/jspecify-1.0.0.jar" to "not the original",
                "META-INF/jarjar/metadata.json" to """{"jars":[]}""")) {
                out.putNextEntry(JarEntry(name))
                out.write(content.toByteArray())
                out.closeEntry()
            }
        }
        assertFalse(NeoBackportJSpecify.verified(jar))
    }
}
