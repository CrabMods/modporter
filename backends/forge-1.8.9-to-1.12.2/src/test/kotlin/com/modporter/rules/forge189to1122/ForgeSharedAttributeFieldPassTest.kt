package com.modporter.rules.forge189to1122
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir
class ForgeSharedAttributeFieldPassTest {
    @TempDir lateinit var dir: Path
    @Test fun verifiedLookupRenamesButCounterexampleAndRegistrationStay() {
        val file = Files.writeString(dir.resolve("Example.java"),
            "import net.minecraft.entity.SharedMonsterAttributes;\r\n" +
            "class Example { void f() {\r\n" +
            "a.getEntityAttribute(SharedMonsterAttributes.attackDamage);\r\n" +
            "b.getAttributeInstance(SharedMonsterAttributes.knockbackResistance);\r\n" +
            "a.getEntityAttribute(SharedMonsterAttributes.maxHealth);\r\n" +
            "b.registerAttribute(SharedMonsterAttributes.attackDamage);\r\n} }\r\n")
        val pass = ForgeSharedAttributeFieldPass()
        assertEquals(2, pass.analyze(dir).changes.size)
        assertTrue(Files.readString(file).contains("SharedMonsterAttributes.knockbackResistance"))
        assertEquals(2, pass.apply(dir).changes.size)
        val after = Files.readString(file)
        assertTrue(after.contains("SharedMonsterAttributes.ATTACK_DAMAGE);\r\n"))
        assertTrue(after.contains("SharedMonsterAttributes.KNOCKBACK_RESISTANCE);\r\n"))
        assertTrue(after.contains("getEntityAttribute(SharedMonsterAttributes.maxHealth);\r\n"))
        assertTrue(after.contains("registerAttribute(SharedMonsterAttributes.attackDamage);\r\n"))
        assertEquals(0, pass.apply(dir).changes.size)
    }
    @Test fun foreignImportsStay() {
        val file = Files.writeString(dir.resolve("Foreign.java"), "import custom.SharedMonsterAttributes;\n" +
            "class Foreign { void a() { b.getAttributeInstance(SharedMonsterAttributes.attackDamage); } }\n")
        val before = Files.readString(file)
        assertEquals(0, ForgeSharedAttributeFieldPass().apply(dir).changes.size)
        assertEquals(before, Files.readString(file))
    }
    @Test fun inheritedShadowAndUnknownAncestryStay() {
        Files.writeString(dir.resolve("Parent.java"), "class Parent { static Object SharedMonsterAttributes; }")
        Files.writeString(dir.resolve("Child.java"), "import net.minecraft.entity.SharedMonsterAttributes;\n" +
            "class Child extends Parent { void a() { b.getEntityAttribute(SharedMonsterAttributes.attackDamage); } }\n" +
            "class Other extends Unknown { void a() { b.getEntityAttribute(SharedMonsterAttributes.followRange); } }\n")
        assertEquals(0, ForgeSharedAttributeFieldPass().apply(dir).changes.size)
    }
}
