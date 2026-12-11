package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165FoodBuilderTest {
    @TempDir lateinit var temp: Path
    private fun rule(dialect: String = "old", swapped: Boolean = false): Forge1165FoodBuilderPass {
        val inputs = listOf(dialect, "target").map { System.getProperty("modporter.forgeFoodBuilder.$it") }
        assumeTrue(inputs.all { it != null }, "Pinned native food builder SDKs not configured")
        val paths = inputs.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("sdk-proof")
        Files.writeString(marker, (listOf(Forge1165FoodBuilderPass.profile) +
            (if (swapped) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165FoodBuilderPass(marker)
    }

    private fun source(methods:String):Path {
        val p=temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p,"import net.minecraft.item.Food;\nclass Proof { $methods }\n")
        return p
    }

    @Test fun nativeBuilderAndScopedPrimitiveGetterRetainEveryFlag() {
        val p=source("""
            String read(){
               final Food f=new Food.Builder().hunger(4).saturation(-0F).meat().setAlwaysEdible().fastToEat().build();
               return f.getHealing()+":"+f.canEatWhenFull()+":"+f.isFastEating();
            }
        """)
        val pre=Files.readString(p);val pass=rule()
        assertEquals(4,pass.analyze(temp).acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
        assertEquals(4,pass.apply(temp).acceptedMatches.size)
        assertTrue("net.minecraft.world.food.FoodProperties.Builder().nutrition(4).saturationMod(-0F).meat().alwaysEat().fast().build()" in Files.readString(p))
    }

    @Test fun authenticOfficialDialectAndParenthesesAreRetained() {
        val p=source("boolean quick(){return (new Food.Builder()).nutrition(3).saturationMod(0.2f).fast().alwaysEat().build().isFastFood();}")
        assertEquals(1,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("(new net.minecraft.world.food.FoodProperties.Builder()).nutrition(3).saturationMod(0.2f)" in Files.readString(p))
    }

    @Test fun configuredEffectsAndPublicValuesAreNeverReducedToPlainFood() {
        val p=source("""
          public static final Food EXPOSED=new Food.Builder().hunger(4).build();
          int n(){return new Food.Builder().hunger(3).effect(()->null,1F).build().getHealing();}
          int m(){return new Food.Builder().hunger(2).build().getHealing();}
        """)
        val pre=Files.readString(p);val r=rule().apply(temp)
        assertTrue(r.refusals.isNotEmpty())
        assertEquals(0,r.acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun incorrectStockRolesNeverWrite() {
        val p=source("int n(){return new Food.Builder().hunger(3).build().getHealing();}")
        val pre=Files.readString(p)
        assertTrue(rule(swapped=true).apply(temp).errors.isNotEmpty())
        assertEquals(pre,Files.readString(p))
    }
}

