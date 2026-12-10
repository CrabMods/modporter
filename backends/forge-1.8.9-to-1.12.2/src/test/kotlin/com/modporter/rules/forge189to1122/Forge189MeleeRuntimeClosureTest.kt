package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge189MeleeRuntimeClosureTest {
    @TempDir lateinit var dir: Path
    private val fixture = """
        package sample;
        import net.minecraft.entity.EntityCreature;
        import net.minecraft.entity.ai.EntityAIAttackOnCollide;
        public abstract class Fighter extends EntityCreature {
            public Fighter() {
                this.tasks.addTask(2, new EntityAIAttackOnCollide(this, /* speed */ 1.25D, false));
            }
        }
    """.trimIndent().replace("\n", "\r\n")

    @Test fun exactOwnerAndSlotAreAtomicAndRepeatable() {
        val f = Files.writeString(dir.resolve("Fighter.java"), fixture)
        val pass = ForgeLegacyMeleeTaskClosurePass(true)
        assertEquals(3, pass.analyze(dir).changes.size)
        assertEquals(fixture, Files.readString(f))
        assertEquals(3, pass.apply(dir).changes.size)
        assertEquals(fixture.replace("net.minecraft.entity.ai.EntityAIAttackOnCollide",
            "com.modporter.runtime.forge1122.legacy.ai.LegacyMeleeAttackGoal")
            .replace("new EntityAIAttackOnCollide(this,","new LegacyMeleeAttackGoal(\"forge1122-legacy-melee-task/1\", this,"),
            Files.readString(f))
        assertTrue(pass.apply(dir).changes.isEmpty())
    }

    @Test fun noVerifiedCapabilityNeverWrites() {
        val f = Files.writeString(dir.resolve("Fighter.java"), fixture)
        val r = ForgeLegacyMeleeTaskClosurePass(false).apply(dir)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.single().contains("Verified shared melee-task runtime"))
        assertEquals(fixture, Files.readString(f))
    }

    @Test fun sameSpellingUnrelatedOwnerAndAuthoredShadowAreHeld() {
        for (variant in listOf(
            fixture.replace("net.minecraft.entity.ai.EntityAIAttackOnCollide","other.EntityAIAttackOnCollide"),
            fixture.replace("public Fighter()", "Object tasks; public Fighter()"),
            fixture.replace("public Fighter()", "public void swingItem() {} public Fighter()"))) {
            val f = Files.writeString(dir.resolve("Fighter.java"), variant)
            val r = ForgeLegacyMeleeTaskClosurePass(true).apply(dir)
            assertTrue(r.changes.isEmpty())
            assertTrue(r.skipped.isNotEmpty())
            assertEquals(variant, Files.readString(f))
        }
    }

    @Test fun runtimeCoordinatesRemainExact() {
        val p = Forge189LegacyRuntimePin
        assertTrue(p.profileFor(p.coordinate)?.melee == false)
        assertTrue(p.profileFor(p.rangedCoordinate)?.melee == false)
        assertTrue(p.profileFor(p.meleeCoordinate)?.melee == true)
        assertEquals(null, p.profileFor(p.module + ":1.2.1"))
    }
}
