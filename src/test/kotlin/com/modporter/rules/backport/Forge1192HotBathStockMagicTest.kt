package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192HotBathStockMagicTest {
    @TempDir lateinit var dir: Path
    private val pass = Forge1192HotBathStockMagic

    private fun source(path: String, body: String) = dir.resolve("src/main/java/$path.java").also {
        it.parent.createDirectories()
        it.writeText(body)
    }

    @Test fun doesNotGuessArbitraryDamageRegistriesOrThirdPartySources() {
        val file = source("example/Other", "class Other { void f(Entity e) { e.hurt(e.level().damageSources().magic(),1); } }")
        val before = file.readText()
        val r = pass.apply(dir)
        assertTrue(r.changes.isEmpty() && r.errors.isEmpty(), r.toString())
        assertEquals(before, file.readText())
    }

    @Test fun changedAuthoredBodyFailsClosedEvenWithTheSameDamageCall() {
        val file = source("com/crabmod/hotbath/api/HotBathApi",
            "class HotBathApi { void f(Entity e) { e.hurt(e.getLevel().damageSources().magic(),2); } }")
        val before = file.readText()
        val result = pass.apply(dir)
        assertTrue(result.changes.isEmpty() && result.errors.size == 1, result.toString())
        assertContains(result.errors.single(), "Unproved HotBath stock magic author source")
        assertEquals(before, file.readText())
    }
}
