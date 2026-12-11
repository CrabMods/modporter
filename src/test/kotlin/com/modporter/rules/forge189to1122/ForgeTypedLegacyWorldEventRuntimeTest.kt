package com.modporter.rules.forge189to1122

import com.modporter.dependencies.PinnedPortCandidate
import com.modporter.dependencies.PortCandidate
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ForgeTypedLegacyWorldEventRuntimeTest {
    @TempDir lateinit var temp: Path

    @Test fun keepsAuthorShadowAndRewritesOnlyTheNativeFinalSlot() {
        val (root,pass)=fixture()
        val f=source(root,program())
        val dry=pass.analyze(root)
        assertEquals(2,dry.acceptedMatches.size,dry.toString())
        assertEquals(program(),Files.readString(f))
        val result=pass.apply(root)
        assertEquals(2,result.acceptedMatches.size,result.toString())
        val text=Files.readString(f)
        assertTrue(text.contains("LegacyWorldEventSlot.read(\"forge1122-legacy-world-event-slot/1\", once(event))"))
        assertTrue(text.contains("Object shadow(Child e) { return e.world; }"))
        assertTrue(text.contains("required-after:modporter_legacy_runtime_1122@[1.7.0]"))
        assertTrue(Files.isRegularFile(root.resolve("modporter-runtime/forge1122-legacy-runtime-1.7.0.jar")))
    }

    @Test fun neverInventsAnImplicitOrSuperReceiver() {
        val (root,pass)=fixture()
        for (spelling in listOf("world","super.world")) {
            val before=program().replace("public final Object world=new Object();","World inherited(){return $spelling;}")
                .replace("Object shadow(Child e) { return e.world; }","")
            val f=source(root,before)
            val result=pass.apply(root)
            assertTrue(result.refusals.any { "explicit receiver" in it.reason || "exact WorldEvent receiver" in it.reason },result.toString())
            assertEquals(before,Files.readString(f))
            assertFalse(Files.exists(root.resolve("modporter-runtime")))
        }
    }

    @Test fun keepsSeparateBootstrapAndAuthoredEventFilesUnmodified() {
        val (root,pass)=fixture()
        val before=program()
        val f=source(root,before)
        val other=root.resolve("java/Read.java")
        val extra="package verify; class Read { net.minecraft.world.World f(net.minecraftforge.event.world.WorldEvent e) { return e.world; } }"
        Files.writeString(other,extra)
        val result=pass.apply(root)
        assertTrue(result.errors.any { "one guarded Java unit" in it },result.toString())
        assertEquals(before,Files.readString(f))
        assertEquals(extra,Files.readString(other))
        assertFalse(Files.exists(root.resolve("build.gradle")))
    }

    private fun program()="""
        package verify;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
        import net.minecraftforge.event.world.WorldEvent;
        import net.minecraft.world.World;
        @Mod(modid="ordinary_event_fixture")
        public class Host {
           @Mod.EventHandler public void init(FMLPreInitializationEvent e) {}
           static class Child extends WorldEvent.Load {
               public final Object world=new Object();
               Child(World w){super(w);}
           }
           WorldEvent once(WorldEvent e){return e;}
           World world(WorldEvent.Load event){ return once(event).world; }
           boolean server(WorldEvent.Save event){ return !event.world.isRemote; }
           Object shadow(Child e) { return e.world; }
        }
    """.trimIndent()

    private fun source(root: Path,text: String)=root.resolve("java/Host.java").also { Files.writeString(it,text) }

    private fun fixture(): Pair<Path,ForgeBlockPosNativeDifficultyPass> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V17_RUNTIME")
        val receiptEnv=System.getenv("MODPORTER_FORGE1122_LEGACY_V17_RECEIPT")
        assumeTrue(listOf(old,target,jar,receiptEnv).none { it.isNullOrBlank() },"exact world runtime, receipt and SDKs required")
        val receipt=Path.of(receiptEnv)
        val root=temp.resolve("project")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val m=temp.resolve("selector")
        val cap=ForgeTypedLegacyNbtRuntime.Capability.WORLD_EVENT
        Files.writeString(m,"${cap.selector}\n$old\n$target\n")
        val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(receipt)))
        val pin=PortCandidate(Forge189LegacyRuntimePin.module,"forge@1.12.2",Forge189LegacyRuntimePin.worldEventCoordinate,temp.toString(),
            "8d9a41687b05902e820c3b90f3797ec1b81c1ceca3f48a70de82138fe058a50c","https://github.com/CrabMods/modporter",
            "d77a8813e68dbc5cc83727ade0860116686a554b","Apache-2.0",
            listOf("com.modporter.runtime.forge1122.legacy."),receipt.toString(),digest)
        return root to ForgeBlockPosNativeDifficultyPass(PinnedPortCandidate(pin,temp,Path.of(jar),receipt),m,cap)
    }
}
