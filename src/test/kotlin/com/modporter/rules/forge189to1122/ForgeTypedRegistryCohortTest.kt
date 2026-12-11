package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ForgeTypedRegistryCohortTest {
    @TempDir lateinit var temp: Path

    @Test fun capturesCompilerBoundPartnerWithoutWritingIt() {
        val (pass, root) = setup()
        val parent = write(root, "proof/link/Partner.java", """
            package proof.link;
            public final class Partner {
                public static Object keep(Object x) { return x; }
            }
        """)
        val candidate = write(root, "proof/use/Candidate.java", """
            package proof.use;
            import proof.link.Partner;
            import net.minecraft.init.Items;
            final class Candidate {
                Object choose() { return Partner.keep(Items.cooked_porkchop); }
            }
        """)
        val before = Files.readString(candidate)
        val helper = Files.readString(parent)
        val preview = pass.analyze(root)
        assertEquals(0, preview.errorCount, preview.toString())
        assertEquals(1, preview.changeCount)
        assertEquals(before, Files.readString(candidate))
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(1, result.changeCount)
        assertEquals(before.replace("cooked_porkchop","COOKED_PORKCHOP"), Files.readString(candidate))
        assertEquals(helper, Files.readString(parent))
        val repeat = pass.apply(root)
        assertEquals(0, repeat.errorCount, repeat.toString())
        assertEquals(0, repeat.changeCount)
    }

    @Test fun refusesTwoTouchedFilesInsteadOfPartiallyCommitting() {
        val (pass, root) = setup()
        val a = write(root, "proof/A.java", "package proof; class A {Object a(){return net.minecraft.init.Items.gold_ingot;}}")
        val b = write(root, "proof/B.java", "package proof; class B {Object b(){return net.minecraft.init.Items.cooked_porkchop;}}")
        val before = listOf(a,b).map(Files::readString)
        val action = pass.apply(root)
        assertTrue(action.errors.any { "one edited Java unit" in it }, action.toString())
        assertEquals(0, action.changeCount)
        assertEquals(before, listOf(a,b).map(Files::readString))
    }

    @Test fun unionsOldAndTargetAttributionIncludingUnchangedPartner() {
        val (pass, root) = setup()
        val a = write(root, "proof/A.java", "package proof; class A {Object a(){return net.minecraft.init.Items.gold_ingot;}}")
        val b = write(root, "proof/B.java", """
            package proof;
            import net.minecraft.world.World;
            class B { void call(World w){ w.getBiomeGenForCoords(w.getSpawnPoint()); } }
        """)
        val before = listOf(a,b).map(Files::readString)
        val result = pass.apply(root)
        assertTrue(result.errors.any { "target javac attribution rejected" in it }, result.toString())
        assertEquals(0, result.changeCount)
        assertEquals(before, listOf(a,b).map(Files::readString))
    }

    @Test fun refusesAlternateSourceRootEvenWhenCompleteOldTypesExist() {
        val (pass, root) = setup()
        val a = write(root, "proof/A.java", "package proof; class A {Object a(){return net.minecraft.init.Items.gold_ingot;}}")
        val elsewhere = root.resolve("src/preview/java/proof/B.java")
        Files.createDirectories(elsewhere.parent)
        Files.writeString(elsewhere, "package proof; class B {}")
        val before = Files.readString(a)
        val result = pass.apply(root)
        assertTrue(result.errors.any { "Alternate Java source root" in it }, result.toString())
        assertEquals(before, Files.readString(a))
    }

    @Test fun recomputesTheGraphAfterAnUnchangedPartnerIsExternallyEdited() {
        val (pass, root) = setup()
        val helper = write(root, "proof/Helper.java", "package proof; class Helper { static Object take(Object x){ return x; } }")
        val candidate = write(root, "proof/A.java", "package proof; class A {Object a(){return Helper.take(net.minecraft.init.Items.gold_ingot);}}")
        val snap = Files.readString(candidate)
        assertEquals(1, pass.analyze(root).changeCount)
        Files.writeString(helper, "package proof; class Helper { static Object take(int x){ return x; } }")
        val result = pass.apply(root)
        assertTrue(result.errors.any { "old javac attribution rejected" in it }, result.toString())
        assertEquals(0, result.changeCount)
        assertEquals(snap, Files.readString(candidate))
    }

    @Test fun atomicWriteGuardChecksExactBytesOfUntouchedPartner() {
        val (pass, root) = setup()
        val helper = write(root, "proof/Helper.java", "package proof; class Helper {}")
        val a = write(root, "proof/A.java", "package proof; class A {Object a(){return net.minecraft.init.Items.gold_ingot;}}")
        val exactPreimage = pass.readCohort(root)
        pass.requireCohortPreimage(root,exactPreimage)
        Files.writeString(helper, Files.readString(helper) + " /* concurrent harmless edit */")
        val failure = assertFailsWith<IllegalArgumentException> {
            pass.requireCohortPreimage(root,exactPreimage)
        }
        assertTrue(failure.message.orEmpty().contains("Java cohort preimage changed"))
        assertEquals(exactPreimage.getValue(a), Files.readString(a))
    }

    private fun setup(): Pair<ForgeTypedItemsFieldPass,Path> {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "exact named SDKs not configured")
        val inputs = temp.resolve("route-inputs")
        Files.writeString(inputs,"${ForgeTypedItemsFieldPass.profile}\n$old\n$target\n")
        return ForgeTypedItemsFieldPass(inputs) to temp.resolve("project").toAbsolutePath()
    }

    private fun write(root: Path, path: String, text: String): Path = root.resolve("src/main/java").resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text.trimIndent())
    }
}
