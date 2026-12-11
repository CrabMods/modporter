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

class ForgeTypedLegacyEntityEventRuntimeTest {
    @TempDir lateinit var temp: Path

    @Test fun selectsBothExactDeclaringOwnersAndLeavesTheAuthorShadow() {
        val (root,pass)=fixture()
        val before=program()
        val f=source(root,before)
        val dry=pass.analyze(root)
        assertEquals(2,dry.acceptedMatches.size,dry.toString())
        assertEquals(before,Files.readString(f))
        val result=pass.apply(root)
        assertEquals(2,result.acceptedMatches.size,result.toString())
        val text=Files.readString(f)
        assertTrue(text.contains("LegacyEntityEventSlots.entity(\"forge1122-legacy-entity-event-slots/1\", once(event))"))
        assertTrue(text.contains("LegacyEntityEventSlots.living(\"forge1122-legacy-entity-event-slots/1\", event)"))
        assertTrue(text.contains("Object shadow(Child e) { return e.entityLiving; }"))
        assertTrue(text.contains("required-after:modporter_legacy_runtime_1122@[1.8.0]"))
        assertTrue(Files.isRegularFile(root.resolve("modporter-runtime/forge1122-legacy-runtime-1.8.0.jar")))
    }

    @Test fun neverRewritesImplicitOrSuperReceiver() {
        val (root,pass)=fixture()
        for (spelling in listOf("entityLiving","super.entityLiving")) {
            val before=program().replace("public final Object entityLiving=new Object();","EntityLivingBase inherited(){return $spelling;}")
                .replace("Object shadow(Child e) { return e.entityLiving; }","")
            val f=source(root,before)
            val result=pass.apply(root)
            assertTrue(result.refusals.any { "explicit receiver" in it.reason || "exact entity event receiver" in it.reason },result.toString())
            assertEquals(before,Files.readString(f))
            assertFalse(Files.exists(root.resolve("modporter-runtime")))
        }
    }

    @Test fun keepsSeparateBootstrapAndAuthorFilesUnmodified() {
        val (root,pass)=fixture()
        val before=program()
        val f=source(root,before)
        val other=root.resolve("java/Read.java")
        val extra="package verify; class Read { net.minecraft.entity.Entity f(net.minecraftforge.event.entity.EntityEvent e) { return e.entity; } }"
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
        import net.minecraftforge.event.entity.EntityEvent;
        import net.minecraftforge.event.entity.living.LivingEvent;
        import net.minecraft.entity.Entity;
        import net.minecraft.entity.EntityLivingBase;
        @Mod(modid="ordinary_event_fixture")
        public class Host {
           @Mod.EventHandler public void init(FMLPreInitializationEvent e) {}
           static class Child extends LivingEvent {
               public final Object entityLiving=new Object();
               Child(EntityLivingBase entity){super(entity);}
           }
           EntityEvent once(EntityEvent e){return e;}
           Entity entity(LivingEvent event){return once(event).entity;}
           EntityLivingBase living(LivingEvent event){return event.entityLiving;}
           Object shadow(Child e) { return e.entityLiving; }
        }
    """.trimIndent()

    private fun source(root: Path,text: String)=root.resolve("java/Host.java").also { Files.writeString(it,text) }

    private fun fixture(): Pair<Path,ForgeBlockPosNativeDifficultyPass> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V18_RUNTIME")
        val receiptEnv=System.getenv("MODPORTER_FORGE1122_LEGACY_V18_RECEIPT")
        assumeTrue(listOf(old,target,jar,receiptEnv).none { it.isNullOrBlank() },"exact runtime, receipt and SDKs required")
        val receipt=Path.of(receiptEnv)
        val root=temp.resolve("project")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val m=temp.resolve("selector")
        val cap=ForgeTypedLegacyNbtRuntime.Capability.ENTITY_EVENT
        Files.writeString(m,"${cap.selector}\n$old\n$target\n")
        val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(receipt)))
        val pin=PortCandidate(Forge189LegacyRuntimePin.module,"forge@1.12.2",Forge189LegacyRuntimePin.entityEventCoordinate,temp.toString(),
            "5a55d0a4f4307e0bba6d1b3edba26a72553b52a5c04d80492d6e0cbcec6da249","https://github.com/CrabMods/modporter",
            "76600a5970f8237507fce75ce4c180724605da5a","Apache-2.0",
            listOf("com.modporter.runtime.forge1122.legacy."),receipt.toString(),digest)
        return root to ForgeBlockPosNativeDifficultyPass(PinnedPortCandidate(pin,temp,Path.of(jar),receipt),m,cap)
    }
}
