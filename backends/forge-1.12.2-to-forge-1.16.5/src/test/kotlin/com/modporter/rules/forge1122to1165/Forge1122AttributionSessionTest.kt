package com.modporter.rules.forge1122to1165

import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122AttributionSessionTest {
    @TempDir lateinit var root: Path
    private val first get() = root.resolve("First.java")
    private val other get() = root.resolve("Other.java")
    private val units get() = linkedMapOf(
        first to "final class First { int id() { return 3; } }",
        other to "final class Other { int n(First f) { return f.id(); } }",
    )

    @Test fun sharedCompilerNeverSharesRoleOrConsumerDecisions() {
        val tasks = mutableListOf<Any>()
        val inspected = mutableListOf<String>()
        val inspector = StableProjectAttribution.Inspector { unit, _ ->
            tasks.add(unit.task())
            inspected.add(unit.declarations().sourceFile.name)
            StableProjectAttribution.Plan(emptyList(), listOf(unit.source()))
        }
        val session = StableProjectAttribution.Session()
        session.use {
            it.compile(emptyList(), units, setOf(other), true, inspector)
            // The second role is a real dependency of the first role. The exact same
            // attributed graph must still be scanned again under the new role's scope.
            val error = assertThrows(IllegalArgumentException::class.java) {
                session.compile(emptyList(), units, setOf(first), true, inspector)
            }
            assertTrue(error.message.orEmpty().contains("Unverified producer consumer"))
            assertEquals(2, tasks.size)
            assertSame(tasks[0], tasks[1])
            assertTrue(inspected.first().endsWith("Other.java") && inspected.last().endsWith("First.java"))
            var visits = 0
            it.compile(emptyList(), units, setOf(other), true, inspector) { _, _ -> visits++ }
            assertEquals(2, visits)
        }
        assertThrows(IllegalArgumentException::class.java) {
            session.compile(emptyList(), units, setOf(other), true, inspector)
        }
        StableProjectAttribution.Session().use {
            it.compile(emptyList(), units, setOf(other), true, inspector)
        }
        assertNotSame(tasks.first(), tasks.last())
    }

    @Test fun aMutableMapCannotAlterAnExistingCompilerKey() {
        val tasks = mutableListOf<Any>()
        val sources = units
        val inspector = StableProjectAttribution.Inspector { unit, _ ->
            tasks.add(unit.task())
            StableProjectAttribution.Plan(emptyList(), listOf(unit.source()))
        }
        StableProjectAttribution.Session().use { session ->
            fun read() = session.compile(emptyList(), sources, setOf(other), true, inspector)
            val original = read()
            sources[other] = "final class Other { int n() { return 7; } }"
            val changed = read()
            assertNotEquals(original[other], changed[other])
            assertNotSame(tasks[0], tasks[1])
            sources[other] = units.getValue(other)
            assertEquals(original, read())
            assertSame(tasks[0], tasks[2])
            sources[other] = "final class Other { int n() { return missing; } }"
            assertThrows(IllegalArgumentException::class.java) { read() }
            assertEquals(3, tasks.size)
        }
    }

    @Test fun compilerSidesStayIndependentAndEachNativeClassIsBinary() {
        val old = System.getenv(Forge1122StableProducerPass.STABLE)
        val client = System.getenv(Forge1122StockGeometryPass.CLIENT)
        val server = System.getenv(Forge1122StockGeometryPass.SERVER)
        assumeTrue(old != null && client != null && server != null)
        val vectors = mapOf(first to "final class First { net.minecraft.util.math.BlockPos cell; }")
        val tasks = mutableListOf<Any>()
        val inspector = StableProjectAttribution.Inspector { unit, _ ->
            tasks.add(unit.task())
            val owner = unit.binary("net.minecraft.util.math.BlockPos")
            StableProjectAttribution.Plan(emptyList(), listOf(owner.qualifiedName.toString()))
        }
        StableProjectAttribution.Session().use { session ->
            fun read(path: String, legacy: Boolean) =
                session.compile(listOf(Path.of(path)), vectors, setOf(first), legacy, inspector)
            read(requireNotNull(old), true)
            read(requireNotNull(client), false)
            read(requireNotNull(server), false)
            read(client, false)
            assertNotSame(tasks[0], tasks[1])
            assertNotSame(tasks[1], tasks[2])
            assertSame(tasks[1], tasks[3])
            assertThrows(IllegalArgumentException::class.java) { read(client, true) }
        }
    }

    @Test fun inputOrderingAndCompilationModeArePartOfTheProof() {
        val tasks = mutableListOf<Any>()
        val inspector = StableProjectAttribution.Inspector { unit, _ ->
            tasks.add(unit.task())
            StableProjectAttribution.Plan(emptyList(), emptyList())
        }
        StableProjectAttribution.Session().use { session ->
            val reversed = linkedMapOf(other to units.getValue(other), first to units.getValue(first))
            for ((sources, legacy) in listOf(units to true, reversed to true, reversed to false)) {
                session.compile(emptyList(), sources, setOf(other), legacy, inspector)
            }
            assertNotSame(tasks[0], tasks[1])
            assertNotSame(tasks[1], tasks[2])
        }
    }
}
