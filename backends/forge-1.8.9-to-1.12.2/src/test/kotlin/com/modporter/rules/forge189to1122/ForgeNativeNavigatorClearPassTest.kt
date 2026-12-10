package com.modporter.rules.forge189to1122
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeNativeNavigatorClearPassTest {
    @TempDir lateinit var dir: Path
    @Test fun inheritedNativeClearAndIdempotence() {
        val src = Files.writeString(dir.resolve("Child.java"),
            "package unrelated;\r\nimport net.minecraft.entity.passive.EntityTameable;\r\n" +
            "abstract class Parent extends EntityTameable {}\r\n" +
            "abstract class Child extends Parent { void f() { this.navigator./*still*/clearPathEntity(); } }\r\n")
        val pass = ForgeNativeNavigatorClearPass()
        assertEquals(1, pass.analyze(dir).changes.size)
        assertTrue(Files.readString(src).contains("clearPathEntity"))
        assertEquals(1, pass.apply(dir).changes.size)
        assertTrue(Files.readString(src).contains("this.navigator./*still*/clearPath(); } }\r\n"))
        assertEquals(0, pass.apply(dir).changes.size)
    }
    @Test fun foreignAndUnknownBindingsRemainUntouched() {
        val src = Files.writeString(dir.resolve("Child.java"),
            "import foreign.EntityTameable;\n" +
            "abstract class Child extends EntityTameable { void f() { this.navigator.clearPathEntity(); } }\n")
        unchanged(src)
    }
    @Test fun factoryFieldAndWriteHoldWholeReceiver() {
        val src = dir.resolve("Child.java")
        for (extras in listOf("Object navigator;", "Object getNewNavigator(Object w) { return null; }",
            "void setter() { this.navigator = null; }")) {
            Files.writeString(src, "import net.minecraft.entity.passive.EntityTameable;\n" +
                "abstract class Child extends EntityTameable { $extras void f() { this.navigator.clearPathEntity(); } }\n")
            unchanged(src)
        }
    }
    @Test fun unknownDispatchAndReferencesRemainUntouched() {
        val src = Files.writeString(dir.resolve("Child.java"),
            "import net.minecraft.entity.passive.EntityTameable;\n" +
            "abstract class Child extends EntityTameable {\n" +
            "Runnable launch = this.navigator::clearPathEntity;\n" +
            "void f() { typedNavigator.clearPathEntity(); this.navigator.clearPathEntity(4); }\n}\n")
        unchanged(src)
    }
    private fun unchanged(src: Path) {
        val before = Files.readString(src)
        assertEquals(0, ForgeNativeNavigatorClearPass().apply(dir).changes.size)
        assertEquals(before, Files.readString(src))
    }
}
