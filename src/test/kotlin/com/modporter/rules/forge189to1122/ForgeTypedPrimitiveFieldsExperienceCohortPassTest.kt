package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedPrimitiveFieldsExperienceCohortPassTest {
    @TempDir lateinit var tmp: Path
    private fun rule(): ForgeTypedPartialMathCohortPass {
        val manifest = System.getenv("MODPORTER_FORGE189_EXPERIENCE_COHORT_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return ForgeTypedPartialMathCohortPass(Path.of(requireNotNull(manifest)), experience = true)
    }
    private fun put(project: Path, name: String, source: String): Path =
        Files.writeString(Files.createDirectories(project.resolve("src/main/java")).resolve("$name.java"), source)
    @Test fun combinesClosedPacketAndExactConnectionWithAnIndependentField() {
        val rule = rule()
        val project = Files.createDirectory(tmp.resolve("project"))
        val left = "import net.minecraft.entity.player.EntityPlayerMP; import net.minecraft.network.play.server.S1FPacketSetExperience; class Xp { void send(EntityPlayerMP p, float f, int a, int b) { p.playerNetServerHandler.sendPacket(new S1FPacketSetExperience(f,a,b)); } }"
        val right = "import net.minecraft.inventory.Slot; class Position { int x(Slot s) { return s.xDisplayPosition; } }"
        val a = put(project, "Xp", left)
        val b = put(project, "Position", right)
        val actual = rule.apply(project)
        assertEquals(2, actual.changes.size)
        assertEquals(4, actual.acceptedMatches.size)
        assertEquals(left.replace("S1FPacketSetExperience", "SPacketSetExperience")
            .replace("playerNetServerHandler", "connection"), Files.readString(a))
        assertEquals(right.replace("xDisplayPosition", "xPos"), Files.readString(b))
    }
    @Test fun authorConsumerAndEscapedPacketNeverMigrate() {
        val rule = rule()
        val project = Files.createDirectory(tmp.resolve("project"))
        val left = "import net.minecraft.network.play.server.S1FPacketSetExperience; class Xp { Object own(Object o) { return o; } Object x(){ return own(new S1FPacketSetExperience(0.4f,2,3)); } }"
        val right = "import net.minecraft.inventory.Slot; class Position { int x(Slot s) { return s.xDisplayPosition; } }"
        val a = put(project, "Xp", left)
        val b = put(project, "Position", right)
        val actual = rule.apply(project)
        assertTrue(actual.refusals.single().reason.contains("native player connection"))
        assertEquals(left, Files.readString(a))
        assertEquals(right, Files.readString(b))
    }
}
