package com.modporter.rules.forge189to1122
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedMathSlotWorldCohortPassTest {
    @TempDir lateinit var tmp:Path
    private fun rule():ForgeTypedPartialMathCohortPass {
        val profile=System.getenv("MODPORTER_FORGE189_WORLD_COHORT_INPUTS")
        assumeTrue(!profile.isNullOrBlank())
        return ForgeTypedPartialMathCohortPass(Path.of(requireNotNull(profile)),worlds=true)
    }
    private fun put(root:Path,name:String,source:String):Path =
        Files.writeString(Files.createDirectories(root.resolve("src/main/java")).resolve("$name.java"),source)
    @Test fun verifiesTwoStockReceiversWithoutReplacingCustomFields() {
        val pass=rule()
        val root=Files.createDirectory(tmp.resolve("project"))
        val left="import net.minecraft.client.Minecraft; class A { Object p(Minecraft m){return m.thePlayer;} Object w(Minecraft m){return m.theWorld;} }"
        val right="import net.minecraft.entity.item.EntityItem; class B { Object w(EntityItem i){return i.worldObj;} }"
        val fake="class Shadow { Object worldObj; Object old(){return this.worldObj;} }"
        val a=put(root,"A",left); val b=put(root,"B",right); val c=put(root,"Shadow",fake)
        val actual=pass.apply(root)
        assertEquals(3,actual.acceptedMatches.size)
        assertEquals(2,actual.changes.size)
        assertEquals(left.replace("m.thePlayer","m.player").replace("m.theWorld","m.world"),Files.readString(a))
        assertEquals(right.replace("i.worldObj","i.world"),Files.readString(b))
        assertEquals(fake,Files.readString(c))
        val repeat=pass.apply(root)
        assertTrue(repeat.errors.isEmpty())
        assertTrue(repeat.changes.isEmpty())
    }
    @Test fun refusesLateFieldHidingBeforeUpdatingOtherFiles() {
        val pass=rule()
        val root=Files.createDirectory(tmp.resolve("project"))
        val left="import net.minecraft.client.Minecraft; class A { Object good(Minecraft m){return m.thePlayer;} }"
        val right="import net.minecraft.entity.item.EntityItem; import net.minecraft.world.World; class B extends EntityItem { B(World w){super(w);} public World world; World read(){return this.worldObj;} }"
        val a=put(root,"A",left); val b=put(root,"B",right)
        val actual=pass.apply(root)
        assertEquals(1,actual.refusals.size)
        assertTrue(actual.changes.isEmpty())
        assertEquals(left,Files.readString(a))
        assertEquals(right,Files.readString(b))
    }
    @Test fun holdsInaccessibleProducerButUpdatesIndependentStockField() {
        val pass=rule()
        val root=Files.createDirectory(tmp.resolve("project"))
        val left="import net.minecraft.client.Minecraft; class A { Object good(Minecraft m){return m.thePlayer;} }"
        val right="import net.minecraftforge.event.entity.living.LivingEvent.LivingUpdateEvent; class B { Object read(LivingUpdateEvent e){return e.entityLiving.worldObj;} }"
        val a=put(root,"A",left); val b=put(root,"B",right)
        val actual=pass.apply(root)
        assertEquals(1,actual.refusals.size)
        assertTrue(actual.refusals.single().reason.contains("not accessible"))
        assertEquals(1,actual.changes.size)
        assertEquals(left.replace("thePlayer","player"),Files.readString(a))
        assertEquals(right,Files.readString(b))
    }

}
