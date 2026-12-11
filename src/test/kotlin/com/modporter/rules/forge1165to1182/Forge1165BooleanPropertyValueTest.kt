package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165BooleanPropertyValueTest {
    @TempDir lateinit var temp: Path

    private fun rule(dialect: String = "old", swapped: Boolean = false): Forge1165BooleanPropertyValuePass {
        val inputs = listOf(dialect, "target").map { System.getProperty("modporter.forgeBooleanProperty.$it") }
        assumeTrue(inputs.all { it != null }, "Pinned native BooleanProperty test SDKs not configured")
        val paths = inputs.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("sdk-proof")
        Files.writeString(marker, (listOf(Forge1165BooleanPropertyValuePass.profile) +
            (if (swapped) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165BooleanPropertyValuePass(marker)
    }

    private fun source(methods: String): Path {
        val p = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p, """import net.minecraft.state.BooleanProperty;
            |class Proof {
            |   private static final BooleanProperty ACTIVE = BooleanProperty.create("active");
            |   $methods
            |}
            |""".trimMargin())
        return p
    }

    @Test fun closedFactoryAndPrivateFinalPropertyRetainNativeObservations() {
        val p=source("""
            boolean test(String v) { return ACTIVE.parseValue(v).isPresent(); }
            int count() { return BooleanProperty.create("flag").getAllowedValues().size(); }
            String name() { return ACTIVE.getName(Boolean.TRUE); }
        """)
        val before=Files.readString(p)
        val pass=rule()
        assertEquals(4,pass.analyze(temp).acceptedMatches.size)
        assertEquals(before,Files.readString(p))
        assertEquals(4,pass.apply(temp).acceptedMatches.size)
        assertTrue("ACTIVE.getValue(v).isPresent()" in Files.readString(p))
        assertTrue(".getPossibleValues().size()" in Files.readString(p))
    }

    @Test fun officialOldDialectAlreadyUsesNewMethodNames() {
        val p=source("boolean parse(String x) { return ACTIVE.getValue(x).isPresent(); }")
        assertEquals(2,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("ACTIVE.getValue(x).isPresent()" in Files.readString(p))
    }

    @Test fun dynamicReceiverOrFragmentEscapeHoldsAllObservations() {
        val p=source("""
            boolean parse(String x) { return ACTIVE.parseValue(x).isPresent(); }
            boolean other(BooleanProperty raw, String x) { return raw.parseValue(x).isPresent(); }
            Object escape() { return ACTIVE.getAllowedValues(); }
        """)
        val before=Files.readString(p)
        val r=rule().apply(temp)
        assertTrue(r.refusals.isNotEmpty())
        assertEquals(0,r.acceptedMatches.size)
        assertEquals(before,Files.readString(p))
    }

    @Test fun boxedNullFormatAndIncorrectSdkAreRefused() {
        val p=source("String unknown() { return ACTIVE.getName((Boolean)null); }")
        val before=Files.readString(p)
        assertTrue(rule().apply(temp).refusals.isNotEmpty())
        assertTrue(rule(swapped=true).apply(temp).errors.isNotEmpty())
        assertEquals(before,Files.readString(p))
    }
}

