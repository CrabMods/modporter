package com.modporter.routes

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.rules.legacy.Forge1710To189FmlPass
import com.modporter.rules.legacy.Forge1710To189JavaLayoutPass
import com.modporter.rules.legacy.LegacyGradleLibraries
import com.modporter.rules.legacy.LegacyMcpSourceHook
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Forge1710To189JavaLayoutTest {
    @TempDir
    lateinit var project: Path

    @Test fun hardLinkedDeveloperLibrariesCannotBecomeDistinctBySnapshotting() {
        fun jar(name: String): Path {
            val path = project.resolve(name)
            JarOutputStream(Files.newOutputStream(path)).use {
                it.putNextEntry(JarEntry("org/example/Widget.class"))
                it.write(name.toByteArray())
                it.closeEntry()
            }
            return path
        }
        fun artifact(path: Path): String {
            val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)))
            return """{"path":"${path.fileName}","sha256":"$sha"}"""
        }
        val old = jar("Widgets-1.0-dev.jar")
        val target = Files.createLink(project.resolve("Widgets-2.0.jar"), old)
        val build = "compile 'org.example:Widgets:1.0:dev'"
        assertTrue(Files.isSameFile(old, target))
        assertFailsWith<IllegalArgumentException> { LegacyGradleLibraries.plan(build, listOf(old), listOf(target)) }
        val ctx = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.7.10"), PlatformCoordinate("forge", "1.8.9")
        ), allowExperimental = true)
        val lock = Files.writeString(project.resolve("sdk.json"), """{
            "schema":"modporter.sdk-pair.v1","route":"${ctx.route.id}",
            "source":${artifact(jar("source.jar"))},"target":${artifact(jar("target.jar"))},
            "sourceClasspath":[${artifact(old)}],"targetClasspath":[${artifact(target)}]
        }""")
        val failure = assertFailsWith<IllegalArgumentException> { SdkPair.resolve(lock, ctx) }
        assertTrue(failure.message.orEmpty().contains("physical alias"))
        Files.delete(target)
        Files.copy(old, target)
        val pair = requireNotNull(SdkPair.resolve(lock, ctx))
        pair.withVerifiedSnapshot {
            assertEquals(1, LegacyGradleLibraries.plan(build, it.sourceClasspath, it.targetClasspath).size)
        }
        Files.delete(target)
        Files.createLink(target, old)
        assertFailsWith<IllegalArgumentException> { pair.withVerifiedSnapshot { error("alias reached provider") } }
    }

    @Test fun stagesOnlyVerifiedLibraryPairsAndPreservesTheInput() {
        fun jar(filename: String, member: String): Path {
            val file = project.resolve(filename)
            JarOutputStream(Files.newOutputStream(file)).use { output ->
                output.putNextEntry(JarEntry(member))
                output.write(filename.toByteArray())
                output.closeEntry()
            }
            return file
        }
        val old = jar("Widgets-1.0-dev.jar", "org/example/Widget.class")
        val target = jar("Widgets-2.0.jar", "org/example/Widget.class")
        val unrelated = jar("Widgets-3.0.jar", "org/example/Different.class")
        val build = "dependencies {\n    compile 'org.example:Widgets:1.0:dev'\n}"
        val pair = LegacyGradleLibraries.plan(build, listOf(old), listOf(target))
        assertEquals("    compile files('gradle/modporter-libs/Widgets-2.0.jar')", pair.single().after)
        assertTrue(LegacyGradleLibraries.plan("/*\n$build\n*/", listOf(old), listOf(target)).isEmpty())
        assertFailsWith<IllegalArgumentException> { LegacyGradleLibraries.plan(build, listOf(old), listOf(unrelated)) }
        assertFailsWith<IllegalArgumentException> { LegacyGradleLibraries.plan(build, listOf(old), listOf(target, unrelated)) }
        val copied = project.resolve("gradle/modporter-libs/Widgets-2.0.jar")
        LegacyGradleLibraries.stage(project, pair, false)
        assertTrue(Files.notExists(copied))
        LegacyGradleLibraries.stage(project, pair, true)
        assertEquals(-1L, Files.mismatch(target, copied))
        LegacyGradleLibraries.stage(project, pair, true)
        copied.writeText("different local bytes")
        assertFailsWith<IllegalArgumentException> { LegacyGradleLibraries.stage(project, pair, true) }
        assertEquals("different local bytes", copied.readText())
    }

    @Test fun forwardsMappingArtifactsToTheOriginalSourceProcessor() {
        val build = """
            def recordsPath = cacheRoot + "/caches/minecraft/net/minecraftforge/forge/1.7.10-10.13.2.1291/unpacked/conf"
            sourceMainJava.doLast {
                def sources = 'build/sources/java'
                exec {
                    executable 'python'
                    args 'translate.py', '--conf', recordsPath, '--src', sources
                }
            }
        """.trimIndent()
        val source = "tables = {}\nif not tables.has_key(key):\n    print('tables.has_key(key)')\n"
        val script = project.resolve("translate.py")
        script.writeText(source)
        val migration = assertNotNull(LegacyMcpSourceHook.rewrite(project, build))
        assertTrue("genSrgs.fieldsCsv" in migration.build)
        assertTrue("genSrgs.methodsCsv" in migration.build)
        assertTrue("genSrgs.notchToSrg" in migration.build)
        assertTrue("'translate.py', '--conf', recordsPath, '--src', sourceMainJava.output" in migration.build)
        assertTrue("if not tables.__contains__(key):" in migration.after)
        assertTrue("print('tables.has_key(key)')" in migration.after)
        assertEquals(source, script.readText())
        assertNull(LegacyMcpSourceHook.rewrite(project, migration.build))
        assertFailsWith<IllegalArgumentException> {
            LegacyMcpSourceHook.rewrite(project, build + "\nprintln recordsPath")
        }
        script.writeText(source.replace("tables = {}", "tables = other"))
        assertFailsWith<IllegalArgumentException> { LegacyMcpSourceHook.rewrite(project, build) }
    }

    @Test fun transcodesIsolatedLegacyCommentBytesAndRefusesAmbiguousSource() {
        val root = project.resolve("src/main/java").createDirectories()
        val file = root.resolve("Example.java")
        val text = "/** A coördinate. */\nclass Example {}\n"
        val original = text.toByteArray(Charsets.ISO_8859_1)
        Files.write(file, original)
        val pass = Forge1710To189JavaLayoutPass()
        assertEquals(1, pass.analyze(project).changes.size)
        assertTrue(original.contentEquals(Files.readAllBytes(file)))
        val unsafe = root.resolve("Other.java")
        Files.write(unsafe, "class Other { String value = \"café\"; }".toByteArray(Charsets.ISO_8859_1))
        assertTrue(pass.apply(project).errors.single().contains("Other.java"))
        assertTrue(original.contentEquals(Files.readAllBytes(file)))
        unsafe.writeText("class Other { String value = \"café\"; }")
        assertEquals(1, pass.apply(project).changes.size)
        assertEquals(text, file.readText())
        assertTrue(pass.apply(project).changes.isEmpty())
    }

    @Test fun migratesDeclaredProductionRootsAndIgnoresTheTestRoots() {
        project.resolve("build.gradle").writeText("""
            sourceSets.main {
                java.srcDirs "src/common", "src/loader"
            }
            sourceSets {
                main {
                    java {
                        srcDir "generated/source"
                    }
                }
                test {
                    java {
                        srcDirs "verification"
                    }
                }
            }
        """.trimIndent())
        val input = "import cpw.mods.fml.common.Mod; class Demo {}"
        fun java(directory: String) = project.resolve(directory).createDirectories().resolve("Demo.java")
            .also { it.writeText(input) }
        val production = listOf(java("src/common"), java("src/loader"), java("generated/source"))
        val test = java("verification")
        val result = Forge1710To189FmlPass().apply(project)
        assertEquals(3, result.changes.size)
        assertTrue(result.errors.isEmpty())
        assertTrue(production.all { "import net.minecraftforge.fml.common.Mod" in it.readText() })
        assertEquals(input, test.readText())
        assertEquals((production + listOf(test)).sorted(),
            com.modporter.rules.legacy.Forge1710To189JavaLayout.javaFiles(project, includeTests = true))
    }

    @Test fun stagesOnlyDeclaredScalaRootsWithoutDuplicatingAnExistingCompiler() {
        val helper = com.modporter.rules.legacy.Forge1710To189GradleBuildPass()
        val extras = project.resolve("extras").createDirectories()
        extras.resolve("Part.scala").writeText("trait Part")
        val build = "sourceSets.main {\n  java.srcDirs 'src/base', 'extras'\n}\n"
        assertNull(helper.scalaBuildStep(project, ""))
        val step = assertNotNull(helper.scalaBuildStep(project,build))
        assertTrue("files(['extras']" in step && "compileJava.dependsOn modporterCompileScala" in step)
        assertTrue("sourceSets.main.output.dir" in step)
        assertNull(helper.scalaBuildStep(project,build + step))
        assertNull(helper.scalaBuildStep(project,"apply plugin: 'scala'\n" + build))
        assertFailsWith<IllegalArgumentException> {
            helper.scalaBuildStep(project,build.replace("extras","../extras"))
        }
    }

    @Test fun refusesAnExternalOrUnresolvedProductionSource() {
        val build = project.resolve("build.gradle")
        build.writeText("compileJava {\n    source file(\"../library/src\")\n}\n")
        assertTrue(Forge1710To189JavaLayoutPass().analyze(project).errors.single().contains("inside the project"))
        build.writeText("sourceSets.main {\n    java.srcDir computedFolder\n}\n")
        assertTrue(Forge1710To189JavaLayoutPass().analyze(project).errors.single().contains("Unsupported Java source path"))
    }
}
