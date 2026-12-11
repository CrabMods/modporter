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

class ForgeTypedLegacyLivingDropsRuntimeTest {
    @TempDir lateinit var temp: Path

    @Test fun preservesTheLiveListAndAnAuthoredSameNameField() {
        val (root, pass)=fixture()
        val original=program()
        val f=source(root,original)
        val analyze=pass.analyze(root)
        assertEquals(2,analyze.acceptedMatches.size,analyze.toString())
        assertEquals(original,Files.readString(f))
        val result=pass.apply(root)
        assertEquals(2,result.acceptedMatches.size,result.toString())
        val after=Files.readString(f)
        assertTrue("LegacyLivingDropsSlot.read(\"forge1122-legacy-living-drops-slot/1\", e).add(drop)" in after)
        assertTrue("LegacyLivingDropsSlot.read(\"forge1122-legacy-living-drops-slot/1\", once(e))" in after)
        assertTrue("return s.drops;" in after)
        assertTrue("required-after:modporter_legacy_runtime_1122@[1.12.0]" in after)
        assertTrue("@SubscribeEvent" in after)
        assertTrue(Files.exists(root.resolve("modporter-runtime/forge1122-legacy-runtime-1.12.0.jar")))
    }

    @Test fun refusesAnAuthoredSubtypeAsStaticReceiverAndKeepsSourceExact() {
        val (root, pass)=fixture()
        val before=program()
            .replace("final List<EntityItem> drops=new ArrayList<EntityItem>();", "")
            .replace("private static LivingDropsEvent once(LivingDropsEvent e)", "private static Shadow once(Shadow e)")
            .replace("List<EntityItem> shadow(Shadow s){return s.drops;}", "")
            .replace("void mutate(LivingDropsEvent e)", "void mutate(Shadow e)")
            .replace("List<EntityItem> read(LivingDropsEvent e)", "List<EntityItem> read(Shadow e)")
        val f=source(root,before)
        val result=pass.apply(root)
        assertTrue(result.refusals.any { "exact native LivingDropsEvent receiver" in it.reason },result.toString())
        assertEquals(before,Files.readString(f))
        assertFalse(Files.exists(root.resolve("modporter-runtime")))
    }

    private fun program()="""
        package verify;
        import java.util.List;
        import java.util.ArrayList;
        import net.minecraft.entity.item.EntityItem;
        import net.minecraftforge.event.entity.living.LivingDropsEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
        import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
        @Mod(modid="ordinary_drops_fixture")
        public class Host {
            EntityItem drop;
            @Mod.EventHandler public void init(FMLPreInitializationEvent e){}
            static class Shadow extends LivingDropsEvent {
                final List<EntityItem> drops=new ArrayList<EntityItem>();
                Shadow(){super(null,null,null,0,false);}
            }
            private static LivingDropsEvent once(LivingDropsEvent e){return e;}
            List<EntityItem> shadow(Shadow s){return s.drops;}
            List<EntityItem> read(LivingDropsEvent e){return once(e).drops;}
            @SubscribeEvent
            public void mutate(LivingDropsEvent e){e.drops.add(drop);}
        }
    """.trimIndent()

    private fun source(root:Path,text:String)=root.resolve("java/Host.java").also { Files.writeString(it,text) }
    private fun fixture(): Pair<Path,ForgeBlockPosNativeDifficultyPass> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V112_RUNTIME")
        val receiptEnv=System.getenv("MODPORTER_FORGE1122_LEGACY_V112_RECEIPT")
        assumeTrue(listOf(old,target,jar,receiptEnv).none { it.isNullOrBlank() },"exact compiler and approved runtime needed")
        val receipt=Path.of(receiptEnv)
        val root=temp.resolve("project")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val selector=temp.resolve("selector")
        val capability=ForgeTypedLegacyNbtRuntime.Capability.LIVING_DROPS
        Files.writeString(selector,"${capability.selector}\n$old\n$target\n")
        val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(receipt)))
        val pin=PortCandidate(Forge189LegacyRuntimePin.module,"forge@1.12.2",Forge189LegacyRuntimePin.livingDropsCoordinate,temp.toString(),
            "7ced486a1ce02adedda1bbe630b14497b0c79b87c2dd2b97c777f3ec991bd681","https://github.com/CrabMods/modporter",
            "449ad1443911e8f88c4559992f78f424017dced1","Apache-2.0",
            listOf("com.modporter.runtime.forge1122.legacy."),receipt.toString(),digest)
        return root to ForgeBlockPosNativeDifficultyPass(PinnedPortCandidate(pin,temp,Path.of(jar),receipt),selector,capability)
    }
}

