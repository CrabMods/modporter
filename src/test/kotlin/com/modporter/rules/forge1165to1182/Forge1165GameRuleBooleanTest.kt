package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165GameRuleBooleanTest {
    @TempDir lateinit var temp: Path
    private fun rule(dialect: String = "old", swapped: Boolean = false): Forge1165GameRuleBooleanPass {
        val inputs = listOf(dialect, "target").map { System.getProperty("modporter.forgeGameRuleBoolean.$it") }
        assumeTrue(inputs.all { it != null }, "Pinned native GameRules test SDKs not configured")
        val paths = inputs.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("sdk-proof")
        Files.writeString(marker, (listOf(Forge1165GameRuleBooleanPass.profile) +
            (if (swapped) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165GameRuleBooleanPass(marker)
    }

    private fun source(methods:String):Path {
        val p=temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p,"import net.minecraft.world.GameRules;\nclass Proof { $methods }\n")
        return p
    }

    @Test fun currentBooleanKeysAreReboundOnlyOnFreshRealNativeRules() {
        val p=source("""
            boolean d(){return new GameRules().getBoolean(GameRules.DO_DAYLIGHT_CYCLE);}
            boolean m(boolean on){final GameRules local=new GameRules();
                return on && local.getBoolean(GameRules.DO_MOB_SPAWNING);}
        """)
        val pre=Files.readString(p)
        val pass=rule()
        assertEquals(3,pass.analyze(temp).acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
        assertEquals(3,pass.apply(temp).acceptedMatches.size)
        assertTrue("net.minecraft.world.level.GameRules.RULE_DAYLIGHT" in Files.readString(p))
        assertTrue("net.minecraft.world.level.GameRules.RULE_DOMOBSPAWNING" in Files.readString(p))
    }

    @Test fun officialOldFieldsPreserveTheirExactNativeBinding() {
        val p=source("boolean raw(){return new GameRules().getBoolean(GameRules.RULE_DAYLIGHT);}")
        assertEquals(1,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("net.minecraft.world.level.GameRules.RULE_DAYLIGHT" in Files.readString(p))
    }

    @Test fun unknownReceiversAndTheWholeCatalogNeverAllowAPartialPatch() {
        val p=source("""
            boolean safe(){return new GameRules().getBoolean(GameRules.DO_DAYLIGHT_CYCLE);}
            boolean other(GameRules external){System.out.println(external.write());
                return external.getBoolean(GameRules.DO_DAYLIGHT_CYCLE);}
        """)
        val pre=Files.readString(p)
        val r=rule().apply(temp)
        assertTrue(r.refusals.isNotEmpty())
        assertEquals(0,r.acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun wrongSdkRejectsBeforeAnyWrite() {
        val p=source("boolean raw(){return new GameRules().getBoolean(GameRules.DO_DAYLIGHT_CYCLE);}")
        val pre=Files.readString(p)
        assertTrue(rule(swapped=true).apply(temp).errors.isNotEmpty())
        assertEquals(pre,Files.readString(p))
    }
}

