package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeObservedClientFieldUnionPassTest {
    @TempDir lateinit var temp: Path

    @Test fun observedInventoryDoesNotGrantMissingCompilerLibrariesOrAllowPort() {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_CLIENT_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "exact named client SDKs not configured")
        val root = Files.createDirectory(temp.resolve("root"))
        // Never evaluated: the caller supplied a compiler-observation receipt.
        val build = root.resolve("build.gradle")
        Files.writeString(build, "throw new GradleException('must not execute')\n")
        val src = root.resolve("src/main/java/sample/Witness.java")
        Files.createDirectories(src.parent)
        val preimage = """
            package sample;
            import org.apache.logging.log4j.Logger;
            import net.minecraft.client.Minecraft;
            import net.minecraft.inventory.Slot;
            final class Witness {
                Object get(Minecraft m, Slot s, Logger l) { return s.xDisplayPosition == 0 ? m.theWorld : l; }
            }
        """.trimIndent()
        Files.writeString(src, preimage)
        val receipt = temp.resolve("receipt.tsv")
        fun digest(file: Path) = ForgeObservedJavaInventory.sha256(Files.readAllBytes(file))
        Files.writeString(receipt, "modporter.observed-java-inputs.v1\nbuild\t${digest(build)}\tbuild.gradle\n" +
            "root\tsrc/main/java\nunit\t${digest(src)}\tsrc/main/java/sample/Witness.java\n")
        val selection = temp.resolve("inputs")
        Files.writeString(selection, "${ForgeTypedClientFieldUnionPass.profile}\n$old\n$target\n$receipt\n${digest(receipt)}\n")
        val pass = ForgeTypedClientFieldUnionPass(selection)
        val thin = pass.analyze(root)
        assertTrue(thin.errors.any { it.startsWith("old javac attribution rejected") }, thin.toString())
        assertEquals(0, thin.changeCount)
        assertEquals(0, pass.apply(root).changeCount)
        assertEquals(preimage, Files.readString(src))
        Files.writeString(src, preimage + "\n")
        val stale = pass.analyze(root)
        assertTrue(stale.errors.any { "preimage changed" in it }, stale.toString())
        assertEquals(0, stale.changeCount)
        assertEquals(preimage + "\n", Files.readString(src))
    }
}
