package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeSharedAttributeNamePassTest {
    @TempDir lateinit var dir: Path
    @Test fun sharedReceiverBothTokensAndIdempotence() {
        val src = Files.writeString(dir.resolve("Example.java"),
            "import net.minecraft.entity.SharedMonsterAttributes;\r\n" +
            "class Example { String f() { return SharedMonsterAttributes./*field*/attackDamage./*method*/getAttributeUnlocalizedName(); } }\r\n")
        val pass = ForgeSharedAttributeNamePass()
        assertEquals(2, pass.analyze(dir).changes.size)
        assertTrue(Files.readString(src).contains("getAttributeUnlocalizedName"))
        assertEquals(2, pass.apply(dir).changes.size)
        assertTrue(Files.readString(src).contains("SharedMonsterAttributes./*field*/ATTACK_DAMAGE./*method*/getName(); } }\r\n"))
        assertEquals(0, pass.apply(dir).changes.size)
    }

    @Test fun unknownReceiverAndMethodReferencesStay() {
        val src = Files.writeString(dir.resolve("Unknown.java"),
            "import net.minecraft.entity.SharedMonsterAttributes;\n" +
            "class Unknown { java.util.function.Supplier<String> ref = SharedMonsterAttributes.attackDamage::getAttributeUnlocalizedName;\n" +
            "String f(IAttribute a) { return a.getAttributeUnlocalizedName(); }\n" +
            "String g() { return SharedMonsterAttributes.maxHealth.getAttributeUnlocalizedName(); }\n" +
            "String h() { return SharedMonsterAttributes.followRange.getAttributeUnlocalizedName(1); } }\n")
        unchanged(src)
    }

    @Test fun wildcardForeignAndShadowedOwnersStay() {
        val src = Files.writeString(dir.resolve("Foreign.java"),
            "import example.SharedMonsterAttributes;\n" +
            "class Foreign { String f() { return SharedMonsterAttributes.attackDamage.getAttributeUnlocalizedName(); } }\n")
        unchanged(src)
        Files.writeString(src, Files.readString(src).replace("example.SharedMonsterAttributes", "net.minecraft.entity.*"))
        unchanged(src)
        Files.writeString(src, "import net.minecraft.entity.SharedMonsterAttributes;\n" +
            "class Foreign extends Parent { String f() { return SharedMonsterAttributes.attackDamage.getAttributeUnlocalizedName(); } }\n")
        Files.writeString(dir.resolve("Parent.java"), "class Parent { Object SharedMonsterAttributes; }")
        unchanged(src)
    }

    private fun unchanged(src: Path) {
        val before = Files.readString(src)
        assertEquals(0, ForgeSharedAttributeNamePass().apply(dir).changes.size)
        assertEquals(before, Files.readString(src))
    }
}
