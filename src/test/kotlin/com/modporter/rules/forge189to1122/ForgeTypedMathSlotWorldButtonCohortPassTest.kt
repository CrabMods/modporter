package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedMathSlotWorldButtonCohortPassTest {
    @TempDir lateinit var tmp:Path
    private fun pass():ForgeTypedPartialMathCohortPass {
        val profile=System.getenv("MODPORTER_FORGE189_BUTTON_COHORT_INPUTS")
        assumeTrue(!profile.isNullOrBlank())
        return ForgeTypedPartialMathCohortPass(Path.of(requireNotNull(profile)),buttons=true)
    }
    private fun put(root:Path,source:String):Path =
        Files.writeString(Files.createDirectories(root.resolve("src/main/java")).resolve("Sample.java"),source)

    @Test fun preservesEvaluatedReceiverAndRhsWithExactIntCompoundWrite() {
        val pass=pass()
        val project=Files.createDirectory(tmp.resolve("project"))
        val source="import net.minecraft.client.gui.GuiButton; class Sample { GuiButton recv(GuiButton b){return b;} int rhs(){return 2;} int run(GuiButton b){ (recv(b).xPosition) += rhs(); recv(b).yPosition -= rhs(); return b.xPosition+b.yPosition; }}";
        val path=put(project,source)
        val wrote=pass.apply(project)
        assertEquals(4,wrote.acceptedMatches.size)
        assertEquals(source.replace("xPosition","x").replace("yPosition","y"),Files.readString(path))
        assertTrue(pass.apply(project).changes.isEmpty())
    }
    @Test fun holdsStockLegacyOverrideEvenWithEligibleQualifiedAccess() {
        val pass=pass()
        val project=Files.createDirectory(tmp.resolve("project"))
        val source="import net.minecraft.client.Minecraft; import net.minecraft.client.gui.GuiButton; class Sample extends GuiButton { Sample(){super(0,0,0,\"x\");} @Override public void drawButton(Minecraft m,int x,int y){} int read(GuiButton other){return other.xPosition;} }"
        val path=put(project,source)
        val wrote=pass.apply(project)
        assertTrue(wrote.refusals.single().reason.contains("requires separate callback"))
        assertEquals(source,Files.readString(path))
    }
    @Test fun floatingNarrowingDoesNotEnterThisProfile() {
        val pass=pass()
        val project=Files.createDirectory(tmp.resolve("project"))
        val source="import net.minecraft.client.gui.GuiButton; class Sample { void run(GuiButton b,float f){ b.xPosition += f; }}";
        val path=put(project,source)
        val wrote=pass.apply(project)
        assertTrue(wrote.refusals.isNotEmpty())
        assertEquals(source,Files.readString(path))
    }
}
