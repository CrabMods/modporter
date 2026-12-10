package com.modporter.rules.forge189to1122
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeDamageSourceSingletonFieldPassTest {
    @TempDir lateinit var dir: Path
    @Test fun exactNativeArgumentReadsOnlyAndIdempotent() {
        val src = Files.writeString(dir.resolve("Sample.java"),
            "package unrelated;\r\nimport net.minecraft.util.DamageSource;\r\n" +
            "class Sample { void attack() {\r\n" +
            "target.attackEntityFrom(DamageSource./*x*/generic, amount());\r\n" +
            "target.attackEntityFrom(DamageSource.onFire, 2.0f);\r\n" +
            "target.attackEntityFrom(DamageSource.magic, 1.0f);\r\n" +
            "register(DamageSource.generic);\r\n} }\r\n")
        val pass = ForgeDamageSourceSingletonFieldPass()
        assertEquals(2, pass.analyze(dir).changes.size)
        assertTrue(Files.readString(src).contains("DamageSource.onFire"))
        assertEquals(2, pass.apply(dir).changes.size)
        val after = Files.readString(src)
        assertTrue(after.contains("target.attackEntityFrom(DamageSource./*x*/GENERIC, amount());\r\n"))
        assertTrue(after.contains("target.attackEntityFrom(DamageSource.ON_FIRE, 2.0f);\r\n"))
        assertTrue(after.contains("target.attackEntityFrom(DamageSource.magic, 1.0f);\r\n"))
        assertTrue(after.contains("register(DamageSource.generic);"))
        assertEquals(0, pass.apply(dir).changes.size)
    }
    @Test fun foreignAndWildcardOwnersHeld() {
        val src = dir.resolve("Sample.java")
        for (owner in listOf("alien.DamageSource", "net.minecraft.util.*")) {
            Files.writeString(src, "import $owner;\nclass Sample { void attack() { this.attackEntityFrom(DamageSource.generic, 1); } }\n")
            unchanged(src)
        }
    }
    @Test fun inheritedShadowAndUnknownAncestryHeld() {
        Files.writeString(dir.resolve("Parent.java"), "class Parent { static Object DamageSource; }\n")
        val src = Files.writeString(dir.resolve("Candidate.java"), "import net.minecraft.util.DamageSource;\n" +
            "class Candidate extends Parent { void f() { target.attackEntityFrom(DamageSource.onFire, 1); } }\n" +
            "class Other extends Unopened { void f() { target.attackEntityFrom(DamageSource.generic, 1); } }\n")
        unchanged(src)
    }
    @Test fun localShadowAndUnqualifiedAttackHeld() {
        val src = Files.writeString(dir.resolve("Candidate.java"), "import net.minecraft.util.DamageSource;\n" +
            "class Candidate { void f() { Object DamageSource = obj; target.attackEntityFrom(DamageSource.generic, 1); } }\n")
        unchanged(src)
        Files.writeString(src, "import net.minecraft.util.DamageSource;\n" +
            "class Candidate { void f() { attackEntityFrom(DamageSource.generic, 1); } }\n")
        unchanged(src)
    }
    private fun unchanged(src: Path) {
        val before = Files.readString(src)
        assertEquals(0, ForgeDamageSourceSingletonFieldPass().apply(dir).changes.size)
        assertEquals(before, Files.readString(src))
    }
}
