package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedIncrementalArmorIndexPassTest {
    @TempDir lateinit var tmp:Path
    private fun rule():ForgeTypedPartialMathCohortPass {
        val manifest=System.getenv("MODPORTER_FORGE189_ARMOR_COHORT_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return ForgeTypedPartialMathCohortPass(Path.of(requireNotNull(manifest)),armorIndex=true)
    }
    private fun src(root:Path,text:String):Path =
        Files.writeString(Files.createDirectories(root.resolve("src/main/java")).resolve("Armor.java"),text)

    @Test fun retainsTwoIndependentReadsInTheirOwnShortCircuitContexts() {
        val pass=rule()
        val root=Files.createDirectory(tmp.resolve("project"))
        val source="import net.minecraft.item.ItemArmor; class Armor { ItemArmor pick(){throw new IllegalStateException();} int run(boolean yes) { if (yes && 5 + this.pick().armorType > 7) return 5 + this.pick().armorType; return 0; } }"
        val path=src(root,source)
        val apply=pass.apply(root)
        assertEquals(2,apply.acceptedMatches.size,apply.toString())
        val new=Files.readString(path)
        assertEquals(2,Regex("applyAsInt\\(this\\.pick\\(\\)\\.armorType\\)").findAll(new).count())
        assertTrue(new.contains("if (yes && 5 +"))
        assertTrue(new.contains("return 5 +"))
        assertTrue(new.contains("EntityEquipmentSlot.HEAD.getSlotType()"))
    }
    @Test fun standaloneAssignmentIsOutsideTheIncrementalAdditionProfile() {
        val pass=rule()
        val root=Files.createDirectory(tmp.resolve("project"))
        val source="import net.minecraft.item.ItemArmor; class Armor { int take(ItemArmor a) { int i=a.armorType; return i; } }"
        val path=src(root,source)
        val applied=pass.apply(root)
        assertTrue(applied.refusals.single().reason.contains("integer plus operator"))
        assertEquals(source,Files.readString(path))
    }
}
