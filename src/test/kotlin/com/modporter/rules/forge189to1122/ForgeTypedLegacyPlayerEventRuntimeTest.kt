package com.modporter.rules.forge189to1122

import com.modporter.dependencies.PinnedPortCandidate
import com.modporter.dependencies.PortCandidate
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedLegacyPlayerEventRuntimeTest {
    @TempDir lateinit var temp: Path

    @Test fun migratesOnlyTheDeclaredPlayerSlotAndRetainsSubscription() {
        val (root, pass) = fixture()
        val before = program()
        val f = source(root,before)
        assertEquals(2,pass.analyze(root).acceptedMatches.size)
        assertEquals(before,Files.readString(f))
        val r = pass.apply(root)
        assertEquals(2,r.acceptedMatches.size,r.toString())
        val after=Files.readString(f)
        assertTrue("LegacyPlayerEventSlot.player(\"forge1122-legacy-player-event-slot/1\", once(e))" in after)
        assertTrue("LegacyPlayerEventSlot.player(\"forge1122-legacy-player-event-slot/1\", e)" in after)
        assertTrue("return e.entityPlayer; }" in after) // The authored same-name shadow.
        assertTrue("@SubscribeEvent(priority=EventPriority.HIGHEST, receiveCanceled=true)" in after)
        assertTrue("required-after:modporter_legacy_runtime_1122@[1.9.0]" in after)
        assertTrue(Files.isRegularFile(root.resolve("modporter-runtime/forge1122-legacy-runtime-1.9.0.jar")))
    }

    @Test fun refusesImplicitAndExplicitSuperReadWithoutScaffold() {
        val (root, pass) = fixture()
        for (spelling in listOf("entityPlayer","super.entityPlayer")) {
            val before=program().replace("public final Object entityPlayer = new Object();","EntityPlayer read(){ return $spelling; }")
                .replace("Object shadow(Child e){ return e.entityPlayer; }","")
            val f=source(root,before)
            val r=pass.apply(root)
            assertTrue(r.refusals.any { "explicit receiver" in it.reason || "exact player event receiver" in it.reason },r.toString())
            assertEquals(before,Files.readString(f))
            assertFalse(Files.exists(root.resolve("modporter-runtime")))
        }
    }

    @Test fun holdsSeparateEditedUnitAndUnmigratedNeighboringTargetSlot() {
        val (root, pass) = fixture()
        val before=program()
        val f=source(root,before)
        val other=root.resolve("java/Other.java")
        val extra="package verify; class Other { Object get(net.minecraftforge.event.entity.player.PlayerEvent e){return e.entityPlayer;} }"
        Files.writeString(other,extra)
        val r=pass.apply(root)
        assertTrue(r.errors.any { "one guarded Java unit" in it },r.toString())
        assertEquals(before,Files.readString(f))
        Files.delete(other)
        val neighboring=before.replace("consume(e.entityPlayer);","consume(e.entityPlayer); Object oldTarget=e.target;")
        source(root,neighboring)
        val refused=pass.apply(root)
        assertTrue(refused.errors.isNotEmpty(),refused.toString())
        assertEquals(neighboring,Files.readString(f))
        assertFalse(Files.exists(root.resolve("build.gradle")))
    }

    private fun program()="""
        package verify;
        import net.minecraft.entity.Entity;
        import net.minecraft.entity.player.EntityPlayer;
        import net.minecraftforge.event.entity.player.AttackEntityEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
        import net.minecraftforge.fml.common.eventhandler.EventPriority;
        import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
        @Mod(modid="ordinary_event_fixture")
        public class Host {
            @Mod.EventHandler public void init(FMLPreInitializationEvent e){}
            static class Child extends AttackEntityEvent {
                public final Object entityPlayer = new Object();
                Child(EntityPlayer a,Entity b){super(a,b);}
            }
            AttackEntityEvent once(AttackEntityEvent e){return e;}
            public EntityPlayer read(AttackEntityEvent e){return once(e).entityPlayer;}
            Object shadow(Child e){ return e.entityPlayer; }
            void consume(EntityPlayer actor){}
            @SubscribeEvent(priority=EventPriority.HIGHEST, receiveCanceled=true)
            public void callback(AttackEntityEvent e){consume(e.entityPlayer);}
        }
    """.trimIndent()

    private fun source(root:Path, text:String)=root.resolve("java/Host.java").also { Files.writeString(it,text) }

    private fun fixture(): Pair<Path,ForgeBlockPosNativeDifficultyPass> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V19_RUNTIME")
        val receiptEnv=System.getenv("MODPORTER_FORGE1122_LEGACY_V19_RECEIPT")
        assumeTrue(listOf(old,target,jar,receiptEnv).none { it.isNullOrBlank() },"exact runtime, receipt and SDKs required")
        val receipt=Path.of(receiptEnv)
        val root=temp.resolve("project")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val m=temp.resolve("selector")
        val cap=ForgeTypedLegacyNbtRuntime.Capability.PLAYER_EVENT
        Files.writeString(m,"${cap.selector}\n$old\n$target\n")
        val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(receipt)))
        val pin=PortCandidate(Forge189LegacyRuntimePin.module,"forge@1.12.2",Forge189LegacyRuntimePin.playerEventCoordinate,temp.toString(),
            "85c635f46a58a945e151efe1adbe532dba1ac786ce5614c7947cedc5699cf402","https://github.com/CrabMods/modporter",
            "56ff3caedac4a4d494ca9190e63dce1509d7cde2","Apache-2.0",
            listOf("com.modporter.runtime.forge1122.legacy."),receipt.toString(),digest)
        return root to ForgeBlockPosNativeDifficultyPass(PinnedPortCandidate(pin,temp,Path.of(jar),receipt),m,cap)
    }
}

