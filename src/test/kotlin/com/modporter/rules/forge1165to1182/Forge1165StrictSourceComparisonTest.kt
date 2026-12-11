package com.modporter.rules.forge1165to1182

import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165StrictSourceComparisonTest {
    @TempDir lateinit var root: Path

    @Test fun comparesWholeFileWithoutUnicodeOrNewlineNormalization() {
        val file = root.resolve("Original.java")
        val comparator = Forge1165StrictSourceComparison()
        val expected = "x".repeat(8191) + "\uD83D\uDE00\r\né\u0000" + "z".repeat(8193)
        val bytes = expected.encodeToByteArray()
        Files.write(file, bytes)
        assertTrue(comparator.matches(file, expected, bytes.size))
        assertFalse(comparator.matches(file, expected.replace("\r\n", "\n"), bytes.size))
        assertFalse(comparator.matches(file, expected.replace("é", "e\u0301"), bytes.size))
        assertFalse(comparator.matches(file, expected.dropLast(1), bytes.size))
        assertFalse(comparator.matches(file, expected + "a", bytes.size))
        assertFalse(comparator.matches(file, "q" + expected.drop(1), bytes.size))
        assertTrue(comparator.matches(Files.createFile(root.resolve("Empty.java")), "", 0))
    }

    @Test fun mismatchCannotHideMalformedTailOrByteLimit() {
        val file = root.resolve("Invalid.java")
        val comparator = Forge1165StrictSourceComparison()
        val bad = "q".repeat(8192).encodeToByteArray() + byteArrayOf(0xe2.toByte(), 0x82.toByte())
        Files.write(file, bad)
        assertThrows(CharacterCodingException::class.java) { comparator.matches(file, "different", bad.size) }
        assertEquals("Physical source input exceeds byte limit",
            assertThrows(IllegalArgumentException::class.java) { comparator.matches(file, "", bad.size - 1) }.message)
        val malformedFirst = byteArrayOf(0xff.toByte()) + "q".repeat(16_384).encodeToByteArray()
        Files.write(file, malformedFirst)
        assertEquals("Physical source input exceeds byte limit",
            assertThrows(IllegalArgumentException::class.java) { comparator.matches(file, "", malformedFirst.size - 1) }.message)
    }

    @Test fun replacementAndRedirectedFileStillReject() {
        val file = Files.writeString(root.resolve("Source.java"), "class A {}")
        val comparator = Forge1165StrictSourceComparison()
        assertTrue(comparator.matches(file, "class A {}", 64))
        Files.writeString(file, "class B {}")
        assertFalse(comparator.matches(file, "class A {}", 64))
        val redirect = Files.createSymbolicLink(root.resolve("Alias.java"), file)
        assertThrows(IOException::class.java) { comparator.matches(redirect, "class B {}", 64) }
    }

    @Test fun strictlyMatchesReferenceOnDeterministicValidAndInvalidInputs() {
        val file = root.resolve("Corpus.java")
        val comparator = Forge1165StrictSourceComparison()
        val random = Random(116_5182)
        repeat(128) { i ->
            val data = if (i % 2 == 0) random.nextBytes(random.nextInt(200))
                else buildString {
                    repeat(random.nextInt(4096)) {
                        val codePoint = random.nextInt(0x110000)
                        if (codePoint !in 0xd800..0xdfff) appendCodePoint(codePoint)
                    }
                }.encodeToByteArray()
            Files.write(file, data)
            val reference = runCatching { data.decodeToString(throwOnInvalidSequence = true) }
            reference.onSuccess {
                assertTrue(comparator.matches(file, it, data.size))
                assertFalse(comparator.matches(file, it + "changed", data.size))
            }.onFailure {
                assertThrows(CharacterCodingException::class.java) { comparator.matches(file, "", data.size) }
            }
        }
    }
    @Test fun nativeApplyRefusesDriftInAlongsideUneditedSource() {
        nativeUnchangedApply("Native Java source changed") { root ->
            Files.writeString(root.resolve("Before.java"), "final class Before {}\n")
        }
    }

    @Test fun nativeApplyRefusesAChangedSourceInventory() {
        nativeUnchangedApply("Native namespace source cohort changed") { root ->
            Files.writeString(root.resolve("Additional.java"), "final class Additional {}\n")
        }
    }

    private fun nativeUnchangedApply(diagnostic: String, drift: (Path) -> Unit) {
        val pins = listOf("old", "target", "tsrg", "moj")
            .map { System.getProperty("modporter.native.namespace.$it") }
        org.junit.jupiter.api.Assumptions.assumeTrue(pins.all { it != null }, "Supply four independently pinned Forge native inputs")
        val project = root.resolve("project")
        val source = Files.createDirectories(project.resolve("src/main/java"))
        val expected = "/** 😀 旧版 */\r\nimport net.minecraft.util.math.MathHelper;\r\n" +
            "final class Original { int value(float f) { return MathHelper.floor(f); } }\r\n"
        val original = Files.writeString(source.resolve("Original.java"), expected)
        val untilDrift = "final class Before {} /* original € */\n"
        Files.writeString(source.resolve("Before.java"), untilDrift)
        val marker = Files.writeString(root.resolve("selected.marker"),
            (listOf(Forge1165NativeNamespacePass.scalarProfile) + pins).joinToString("\n", postfix = "\n"))
        var changes = 0
        val pass = requireNotNull(Forge1165NativeNamespacePass.optInObserved(marker, selectScalars = true,
            observeProof = {
                if (it == Forge1165NamespaceProofWork.TARGET_SOURCE_BINDING && changes++ == 0) drift(source)
            }))
        val result = pass.apply(project)
        assertEquals(1, changes)
        assertEquals(0, result.changeCount, result.toString())
        assertEquals(1, result.errorCount, result.toString())
        assertEquals(diagnostic, result.errors.single())
        assertEquals(expected, Files.readString(original))
        Files.list(source).use { paths ->
            assertTrue(paths.noneMatch { it.fileName.toString().startsWith(".modporter-namespace-") })
        }
    }

}
