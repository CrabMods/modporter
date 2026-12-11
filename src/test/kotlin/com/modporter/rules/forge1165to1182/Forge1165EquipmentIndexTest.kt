package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165EquipmentIndexTest {
    @TempDir lateinit var temp: Path

    private fun rule(old: String = "old", reverse: Boolean = false): Forge1165EquipmentIndexPass {
        val pins = listOf(old, "target").map { System.getProperty("modporter.forgeEquipmentIndex.$it") }
        assumeTrue(pins.all { it != null }, "Pinned native equipment SDKs not configured")
        val paths = pins.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("equipment-proof")
        Files.writeString(marker, (listOf(Forge1165EquipmentIndexPass.profile) +
            (if (reverse) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165EquipmentIndexPass(marker)
    }

    private fun source(array: String = "{13,15,16,11}", extra: String = "", before: String = ""): Path {
        val p = temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p, """import net.minecraft.inventory.EquipmentSlotType;
            |class Proof {
            | $before
            | private static final int[] SLOTS = $array;
            | static int health(){return SLOTS[EquipmentSlotType.HEAD.getIndex()];}
            | static int hand(){return EquipmentSlotType.OFFHAND.getIndex();}
            | $extra
            |}
            |""".trimMargin())
        return p
    }

    @Test fun exactIndexPreservesScalarArrayAndImmutabilityOnAnalyze() {
        val p=source(); val before=Files.readString(p); val pass=rule()
        assertEquals(2,pass.analyze(temp).acceptedMatches.size)
        assertEquals(before,Files.readString(p))
        assertEquals(2,pass.apply(temp).acceptedMatches.size)
        assertTrue("SLOTS[net.minecraft.world.entity.EquipmentSlot.HEAD.getIndex()]" in Files.readString(p))
        assertTrue("return net.minecraft.world.entity.EquipmentSlot.OFFHAND.getIndex()" in Files.readString(p))
    }

    @Test fun officialOldBinaryRebindsSameNativeIndex() {
        val p=source()
        assertEquals(2,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("EquipmentSlotType" !in Files.readString(p))
    }

    @Test fun refuseUnknownIndexReceiverIndependentFlagAndEscapingType() {
        val pass=rule()
        for (extra in listOf(
            "public static int oldApi(EquipmentSlotType slot){return slot.getIndex();}",
            "static int flag(){return EquipmentSlotType.OFFHAND.getSlotIndex();}",
            "static Object publish(){return EquipmentSlotType.HEAD;}",
            "static int broken(){return ((EquipmentSlotType)null).getIndex();}"
        )) {
            val p=source(extra=extra); val before=Files.readString(p)
            val r=pass.apply(temp)
            assertTrue(r.refusals.isNotEmpty())
            assertTrue(r.acceptedMatches.isEmpty())
            assertEquals(before,Files.readString(p))
        }
    }

    @Test fun refuseBoundsInitializationOrderAndWrongPinnedRole() {
        val pass=rule()
        for (p in listOf(source(array="{13,15,16}"))) {
            val before=Files.readString(p)
            assertTrue(pass.apply(temp).refusals.isNotEmpty())
            assertEquals(before,Files.readString(p))
        }
        val p=source(before="static final int EARLY = health();")
        val before=Files.readString(p)
        assertTrue(pass.apply(temp).refusals.isNotEmpty())
        assertTrue(rule(reverse=true).apply(temp).errors.isNotEmpty())
        assertEquals(before,Files.readString(p))
    }
}
