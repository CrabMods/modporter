package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165LocalAttributeTest {
    @TempDir lateinit var temp: Path
    private fun rule(dialect: String = "old", swapped: Boolean = false): Forge1165LocalAttributePass {
        val inputs = listOf(dialect, "target").map { System.getProperty("modporter.forgeLocalAttribute.$it") }
        assumeTrue(inputs.all { it != null }, "Pinned native attribute test profiles not configured")
        val paths = inputs.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("sdk-proof")
        Files.writeString(marker, (listOf(Forge1165LocalAttributePass.profile) +
            (if (swapped) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165LocalAttributePass(marker)
    }

    private fun source(body:String,callback:String="value -> {}"):Path {
        val p=temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p,"""import java.util.UUID;
            |import net.minecraft.entity.ai.attributes.AttributeModifier;
            |import net.minecraft.entity.ai.attributes.ModifiableAttributeInstance;
            |import net.minecraft.entity.ai.attributes.RangedAttribute;
            |class Proof {
            | double math(){
            |  final ModifiableAttributeInstance a=new ModifiableAttributeInstance(new RangedAttribute("probe",9D,0D,100D),$callback);
            |  $body
            | }
            |}
            |""".trimMargin())
        return p
    }
    private fun modifier(op:String,id:String="10000000-0000-0000-0000-000000000000")=
        """new AttributeModifier(UUID.fromString("$id"),"fixture",3D,AttributeModifier.Operation.$op)"""

    @Test fun scopedPermanentAndTransientRetainTheirDifferentOperations() {
        val p=source("""
          a.applyPersistentModifier(${modifier("ADDITION")});
          a.applyNonPersistentModifier(${modifier("MULTIPLY_TOTAL","20000000-0000-0000-0000-000000000000")});
          return a.getValue();
        """)
        val before=Files.readString(p)
        val pass=rule()
        assertEquals(4,pass.analyze(temp).acceptedMatches.size)
        assertEquals(before,Files.readString(p))
        assertEquals(4,pass.apply(temp).acceptedMatches.size)
        assertTrue("a.addPermanentModifier(" in Files.readString(p))
        assertTrue("a.addTransientModifier(" in Files.readString(p))
    }

    @Test fun oldOfficialSpellingIsAlreadyTheOneUsedByTheTarget() {
        val p=source("""a.addPermanentModifier(${modifier("MULTIPLY_BASE")});return a.getValue();""")
        assertEquals(3,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("a.addPermanentModifier(" in Files.readString(p))
    }

    @Test fun competingModifiersOfSameOperationDoNotAuthorizePartialWrite() {
        val p=source("""
          a.applyPersistentModifier(${modifier("ADDITION")});
          a.applyPersistentModifier(${modifier("ADDITION","20000000-0000-0000-0000-000000000000")});
          return a.getValue();
        """)
        val pre=Files.readString(p)
        val r=rule().apply(temp)
        assertTrue(r.refusals.isNotEmpty())
        assertEquals(0,r.acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
    }

    @Test fun dirtyCallbackAndWrongRolesAreNotSilentlyRemoved() {
        val p=source("return a.getValue();","v -> System.out.println(v)")
        val pre=Files.readString(p)
        assertTrue(rule().apply(temp).refusals.isNotEmpty())
        assertTrue(rule(swapped=true).apply(temp).errors.isNotEmpty())
        assertEquals(pre,Files.readString(p))
    }
}

