package com.modporter.rules.backport

import javassist.bytecode.AccessFlag
import javassist.bytecode.Bytecode
import javassist.bytecode.ClassFile
import javassist.bytecode.MethodInfo
import javassist.bytecode.Opcode
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Synthetic reports exercise the consumer; they are deliberately not Gradle receipts. */
class H1JavaOriginTest {
    @TempDir lateinit var temp: Path

    private fun digest(bytes: ByteArray): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun bytes(result: Int, name: String = "demo.Source"): ByteArray {
        val type = ClassFile(false, name, "java.lang.Object")
        type.majorVersion = 65
        type.accessFlags = AccessFlag.PUBLIC
        val code = Bytecode(type.constPool, 1, 0)
        code.addIconst(result)
        code.addOpcode(Opcode.IRETURN)
        type.addMethod(MethodInfo(type.constPool, "value", "()I").apply {
            accessFlags = AccessFlag.PUBLIC or AccessFlag.STATIC
            codeAttribute = code.toCodeAttribute()
        })
        val stream = ByteArrayOutputStream()
        DataOutputStream(stream).use { type.write(it) }
        return stream.toByteArray()
    }

    private inner class Fixture {
        val workspace = Files.createTempDirectory(temp.toRealPath(), "case-")
        val stage = Files.createDirectory(workspace.resolve("project"))
        val evidence = Files.createDirectory(stage.resolve(".modporter"))
        val origin = evidence.resolve("h1-java-origin.tsv")
        val archive = evidence.resolve("h1-java-archive.tsv")
        val dir = "build/other compiled outputs"
        val source = "src/main/java/demo/Source.java"
        val output = "$dir/demo/Source.class"
        val file = "build/libs/result.jar"
        val jar = stage.resolve(file)
        val plan: H1JavaOrigin.Plan
        val digest: String get() = digest(Files.readAllBytes(jar))

        init {
            Files.createDirectories(stage.resolve(source).parent)
            Files.createDirectories(stage.resolve(output).parent)
            Files.createDirectories(jar.parent)
            Files.writeString(stage.resolve(source), "package demo; public class Source { public static int value(){return 3;} }")
            plan = H1JavaOrigin.prepare(stage, workspace)
            Files.write(stage.resolve(output), bytes(3))
            pack()
        }

        fun pack(result: Int = 3, name: String = "demo/Source.class", extra: Boolean = false) {
            JarOutputStream(Files.newOutputStream(jar)).use { out ->
                out.putNextEntry(JarEntry(name))
                out.write(bytes(result))
                out.closeEntry()
                if (extra) {
                    out.putNextEntry(JarEntry("demo/Surprise.class"))
                    out.write(bytes(4,"demo.Surprise"))
                    out.closeEntry()
                }
            }
        }

        fun reports(compile: String = "EXECUTED", pack: String = "EXECUTED", edit: (String) -> String = { it }) {
            val snapshot = "H1-ORIGIN-1\t8.14.4\t:build\t:compileJava\t:jar\t$compile\n" +
                "DIR\t$dir\nJAR\t$file\n" +
                "SRC\t" + plan.sources.getValue(source) + "\t$source\n" +
                "CLS\t" + digest(bytes(3)) + "\t$output\nEND\n"
            val text = edit(snapshot)
            Files.writeString(origin, text)
            Files.writeString(archive, "H1-ARCHIVE-1\t:jar\t$pack\t" + digest(text.toByteArray()) + "\t$digest\t$file\n")
        }

        fun verify() = H1JavaOrigin.verify(plan, jar, digest)
    }

    @Test fun onlyInstrumentsObservationNotProductionOrCacheControls() {
        val fx = Fixture()
        val args = fx.plan.arguments()
        assertEquals(listOf("--init-script", fx.plan.script.toString(), ":build"), args)
        assertFalse(fx.plan.script.startsWith(fx.stage))
        val script = Files.readString(fx.plan.script)
        assertTrue("compiler.destinationDirectory" in script && "pack.archiveFile" in script)
        assertFalse("build/classes/java/main" in script || "dependsOn(" in script)
        assertFalse("compiler.doLast" in script || "pack.doLast" in script)
        assertFalse("outputs.upToDateWhen" in script || "cacheIf(" in script)
    }

    @Test fun stalePreflightRunsOnlyNativeBuildAndCannotConsumeTheOldReports() {
        val fx = Fixture()
        fx.reports()
        fx.verify() // Both reports really match the fixture.
        val origin = Files.readString(fx.origin)
        val archive = Files.readString(fx.archive)
        val unavailable = H1JavaOrigin.observe(fx.stage, fx.workspace)
        assertEquals(listOf(":build"), unavailable.arguments())
        assertContains(unavailable.unavailable.orEmpty(), "already in use")
        assertContains(assertFails { unavailable.verify(fx.jar,fx.digest) }.message.orEmpty(), "UNBOUND")
        assertEquals(origin, Files.readString(fx.origin))
        assertEquals(archive, Files.readString(fx.archive))
    }

    @Test fun observerNamesAreNeverRequestedAndUnknownBuildGraphsCanFinish() {
        val fx = Fixture()
        val fresh = H1JavaOrigin.observe(fx.stage, fx.workspace)
        assertEquals(listOf(":build"), fresh.arguments().filter { it.startsWith(':') })
        val script = Files.readString(requireNotNull(fresh.plan).script)
        assertTrue("findByType(SourceSetContainer)?.findByName" in script)
        assertTrue("root.tasks.names.contains(it)" in script && "if (conflict())" in script)
        assertTrue("compiler.finalizedBy(originTask)" in script && "buildTask.finalizedBy(archiveTask)" in script)
        assertFalse("findByName('modporter" in script)
        assertFails { fresh.verify(fx.jar, fx.digest) }
    }

    @Test fun missingOrReversedEdgesCannotBeMadeMandatoryByTheObserver() {
        val fx = Fixture()
        val code = Files.readString(fx.plan.script)
        val before = code.indexOf("!edge(buildTask,pack,':assemble') || !edge(pack,compiler,':classes')")
        val attach = code.indexOf("compiler.finalizedBy(originTask)")
        assertTrue(before >= 0 && before < attach && before < code.indexOf("root.tasks.register("))
        assertFalse("mustRunAfter" in code)
        assertTrue("pack.shouldRunAfter(originTask)" in code)
        assertTrue("pack.state.executed" in code && "!owns(pack,compiler,graph)" in code)
    }

    @Test fun recordsActualTaskOutcomesWithoutInferringReexecution() {
        val fx = Fixture()
        for (state in listOf("CURRENT", "CACHE", "EXECUTED")) {
            fx.reports(compile = state, pack = "CURRENT")
            val result = fx.verify()
            assertContains(result, "compileJava=$state, jar=CURRENT")
            assertContains(result, "directory=" + fx.dir)
            assertContains(result, "not a launch")
        }
        for (bad in listOf("SKIPPED", "NO-SOURCE", "FAILURE", "UP-TO-DATE!", "")) {
            fx.reports(compile = bad)
            assertFails { fx.verify() }
            fx.reports(pack = bad)
            assertFails { fx.verify() }
        }
    }

    @Test fun ordinaryBuildAloneDoesNotSupplyProducerEvidence() {
        val fx = Fixture()
        assertContains(assertFails { fx.verify() }.message.orEmpty(), "not observed")
        fx.reports()
        Files.delete(fx.archive)
        assertFails { fx.verify() }
        assertFails { H1JavaOrigin.prepare(fx.stage, fx.workspace) }
        fx.reports()
        Files.delete(fx.origin)
        assertFails { fx.verify() }
        assertFails { H1JavaOrigin.prepare(fx.stage, fx.workspace) }
    }

    @Test fun sameClassNameAndUpdatedJarDigestStillDoNotBindChangedMethodCode() {
        val fx = Fixture()
        fx.reports()
        fx.verify()
        fx.pack(4)
        assertContains(assertFails { fx.verify() }.message.orEmpty(), "observed Gradle producer")
        fx.reports()
        assertContains(assertFails { fx.verify() }.message.orEmpty(), "Class bytes differ")
        fx.pack(extra = true)
        fx.reports()
        assertContains(assertFails { fx.verify() }.message.orEmpty(), "unexpected H1 class")
        fx.pack(name = "demo/Other.class")
        fx.reports()
        assertFails { fx.verify() }
    }

    @Test fun everyProducerFileMustStillMatchBeforeArchiveReadback() {
        val fx = Fixture()
        fx.reports()
        Files.write(fx.stage.resolve(fx.output), bytes(4))
        assertContains(assertFails { fx.verify() }.message.orEmpty(), "outputs changed")
        Files.write(fx.stage.resolve(fx.output), bytes(3))
        val extra = fx.stage.resolve(fx.dir).resolve("unbound.class")
        Files.write(extra, bytes(3,"unbound"))
        assertFails { fx.verify() }
        fx.reports { it.replace("END\n", "CLS\t" + digest(Files.readAllBytes(extra)) + "\t" + fx.dir + "/unbound.class\nEND\n") }
        assertContains(assertFails { fx.verify() }.message.orEmpty(), "omitted")
        Files.delete(extra)
        fx.reports()
        Files.writeString(fx.stage.resolve(fx.source), "package demo; class Source {}")
        assertContains(assertFails { fx.verify() }.message.orEmpty(), "inputs differ")
    }

    @Test fun observerOriginAndReceiptMustBelongToOneRun() {
        val fx = Fixture()
        fx.reports()
        val original = Files.readString(fx.origin)
        Files.writeString(fx.origin, original.replace("EXECUTED", "CURRENT"))
        assertFails { fx.verify() }
        Files.writeString(fx.origin, original)
        val receipt = Files.readString(fx.archive)
        for (invalid in listOf(receipt + receipt, receipt.replace(":jar", ":shadowJar"),
            receipt.replace(fx.file, "build/libs/renamed.jar"), receipt.dropLast(1))) {
            Files.writeString(fx.archive, invalid)
            assertFails { fx.verify() }
        }
        Files.writeString(fx.archive, receipt)
        Files.writeString(fx.plan.script, "// not the observer")
        assertFails { fx.verify() }
    }

    @Test fun refuseAmbiguousReboundSnapshotsEvenWithFreshDigest() {
        val fx = Fixture()
        val substitutions = listOf("8.14.4" to "8.14.3", ":compileJava" to ":other", ":jar" to ":shadowJar",
            fx.file to "build/libs/different.jar", fx.dir to "../foreign", fx.output to "build/unowned.class",
            fx.source to "shared/Source.java", fx.source to "src/main/java//demo/Source.java",
            fx.source to "src/main/java/other/../demo/Source.java", "END\n" to "", "END\n" to "END\nEND\n",
            "SRC\t" to "CLS\t", "DIR\t" to "DIR\t\t", "H1-ORIGIN-1" to "H1-ORIGIN-2")
        for ((a,b) in substitutions) {
            fx.reports { it.replace(a,b) }
            assertFails("$a -> $b") { fx.verify() }
        }
        for (prefix in listOf("SRC", "CLS")) {
            fx.reports { text ->
                val row = text.lineSequence().single { it.startsWith("$prefix\t") }
                text.replace(row, row + "\n" + row)
            }
            assertContains(assertFails { fx.verify() }.message.orEmpty(), "Duplicate")
        }
    }
}
