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

class ForgeTypedLegacyPlayerCloneRuntimeTest {
    @TempDir lateinit var temp: Path

    @Test fun preservesBothRolesAndTheAuthoredShadow() {
        val (root, pass) = fixture()
        val before = program()
        val f = source(root,before)
        assertEquals(2,pass.analyze(root).acceptedMatches.size)
        assertEquals(before,Files.readString(f))
        val result = pass.apply(root)
        assertEquals(2,result.acceptedMatches.size,result.toString())
        val after = Files.readString(f)
        assertTrue("LegacyPlayerCloneSlot.player(\"forge1122-legacy-player-clone-slot/1\", e)" in after)
        assertTrue("LegacyPlayerCloneSlot.original(\"forge1122-legacy-player-clone-slot/1\", once(e))" in after)
        assertTrue("return e.original; }" in after) // Authored shadow does not bind the native declared slot.
        assertTrue("@SubscribeEvent" in after)
        assertTrue("required-after:modporter_legacy_runtime_1122@[1.10.0]" in after)
        assertTrue(Files.exists(root.resolve("modporter-runtime/forge1122-legacy-runtime-1.10.0.jar")))
    }

    @Test fun refusesOpenPlayerReceiverAndDirectSuperSlotAccess() {
        val (root, pass)=fixture()
        val open=program().replace("void callback(PlayerEvent.Clone e){copy(e.entityPlayer,once(e).original);}","void callback(PlayerEvent e){copy(e.entityPlayer,null);}")
        val f=source(root,open)
        val result=pass.apply(root)
        assertTrue(result.refusals.any { "exact native Clone receiver" in it.reason },result.toString())
        assertEquals(open,Files.readString(f))
        val fromSuper=program().replace("public final Object original=new Object();","Object own(){return super.original;}")
            .replace("Object shadow(Child e){return e.original; }","")
        source(root,fromSuper)
        val refused=pass.apply(root)
        assertTrue(refused.refusals.any { "exact player clone receiver" in it.reason },refused.toString())
        assertEquals(fromSuper,Files.readString(f))
        assertFalse(Files.exists(root.resolve("modporter-runtime")))
    }

    @Test fun neitherChangesTheNeighboringDeathSlotNorPartiallyAppliesAcrossUnits() {
        val (root, pass)=fixture()
        val original=program()
        val f=source(root,original)
        val other=root.resolve("java/Other.java")
        val extra="package verify; class Other { Object read(net.minecraftforge.event.entity.player.PlayerEvent.Clone e){return e.original;} }"
        Files.writeString(other,extra)
        val mixed=pass.apply(root)
        assertTrue(mixed.errors.any { "one guarded Java unit" in it },mixed.toString())
        assertEquals(original,Files.readString(f))
        assertEquals(extra,Files.readString(other))
        Files.delete(other)
        val oldDeath=original.replace("copy(e.entityPlayer,once(e).original);","if(e.wasDeath) copy(e.entityPlayer,once(e).original);")
        source(root,oldDeath)
        val held=pass.apply(root)
        assertTrue(held.errors.isNotEmpty(),held.toString())
        assertEquals(oldDeath,Files.readString(f))
        assertFalse(Files.exists(root.resolve("build.gradle")))
    }

    @Test fun coinstallUsesV111WithItsOwnCloneCapability() {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V111_RUNTIME")
        val receiptEnv=System.getenv("MODPORTER_FORGE1122_LEGACY_V111_MIXED_RECEIPT")
        assumeTrue(listOf(old,target,jar,receiptEnv).none { it.isNullOrBlank() },"exact mixed runtime evidence needed")
        val root=temp.resolve("mixed-project")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val selector=temp.resolve("mixed-selector")
        val cap=ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE_ON_V111
        Files.writeString(selector,"${cap.selector}\n$old\n$target\n")
        val source=source(root,program())
        val approved=Path.of(receiptEnv)
        val wrong=temp.resolve("wrong-receipt")
        Files.writeString(wrong, Files.readString(approved).replace("nativeLivingAttackCloneMixedLoad=", "wrong="))
        fun candidate(receipt: Path): PinnedPortCandidate {
            val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(receipt)))
            val pin=PortCandidate(Forge189LegacyRuntimePin.module,"forge@1.12.2",Forge189LegacyRuntimePin.livingAttackCoordinate,temp.toString(),
                "518ca9c15854ede92388f4b8c1e428e6286465feb6476abcf3d51cdf492fe840","https://github.com/CrabMods/modporter",
                "781777373efa8e2c61cbda94d2ffae1f24fe1546","Apache-2.0",
                listOf("com.modporter.runtime.forge1122.legacy."),receipt.toString(),digest)
            return PinnedPortCandidate(pin,temp,Path.of(jar),receipt)
        }
        val refused=ForgeBlockPosNativeDifficultyPass(candidate(wrong),selector,cap).apply(root)
        assertTrue(refused.errors.any { "mixed load and conflicting-version receipts" in it },refused.toString())
        assertEquals(program(),Files.readString(source))
        assertFalse(Files.exists(root.resolve("modporter-runtime")))
        val positive=ForgeBlockPosNativeDifficultyPass(candidate(approved),selector,cap).apply(root)
        assertEquals(2,positive.acceptedMatches.size,positive.toString())
        val text=Files.readString(source)
        assertTrue("required-after:modporter_legacy_runtime_1122@[1.11.0]" in text)
        assertTrue("LegacyPlayerCloneSlot.requirePlayerCloneSlot" in text)
        assertFalse("LegacyLivingAttackSlots.requireLivingAttackSlots" in text)
        assertTrue(Files.mismatch(Path.of(jar),root.resolve("modporter-runtime/forge1122-legacy-runtime-1.11.0.jar")) < 0)
    }

    private fun program()="""
        package verify;
        import net.minecraft.entity.player.EntityPlayer;
        import net.minecraftforge.event.entity.player.PlayerEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
        import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
        @Mod(modid="ordinary_clone_fixture")
        public class Host {
            @Mod.EventHandler public void init(FMLPreInitializationEvent e){}
            static class Child extends PlayerEvent.Clone {
                public final Object original=new Object();
                Child(EntityPlayer a, EntityPlayer b){super(a,b,true);}
            }
            PlayerEvent.Clone once(PlayerEvent.Clone e){return e;}
            Object shadow(Child e){return e.original; }
            void copy(EntityPlayer dst, EntityPlayer src){}
            @SubscribeEvent
            public void callback(PlayerEvent.Clone e){copy(e.entityPlayer,once(e).original);}
        }
    """.trimIndent()

    private fun source(root:Path,text:String)=root.resolve("java/Host.java").also { Files.writeString(it,text) }
    private fun fixture(): Pair<Path,ForgeBlockPosNativeDifficultyPass> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V110_RUNTIME")
        val receiptEnv=System.getenv("MODPORTER_FORGE1122_LEGACY_V110_RECEIPT")
        assumeTrue(listOf(old,target,jar,receiptEnv).none { it.isNullOrBlank() },"exact compiler and approved runtime needed")
        val receipt=Path.of(receiptEnv)
        val root=temp.resolve("project")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val selector=temp.resolve("selector")
        val capability=ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE
        Files.writeString(selector,"${capability.selector}\n$old\n$target\n")
        val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(receipt)))
        val pin=PortCandidate(Forge189LegacyRuntimePin.module,"forge@1.12.2",Forge189LegacyRuntimePin.playerCloneCoordinate,temp.toString(),
            "2d8e60cc6b758e7b26bacdbb1cdc876f5b1b6ff84e7c0d09a4e8db4a5855322b","https://github.com/CrabMods/modporter",
            "d298a5520a62ae2daa39b2422749c92ad9e730cc","Apache-2.0",
            listOf("com.modporter.runtime.forge1122.legacy."),receipt.toString(),digest)
        return root to ForgeBlockPosNativeDifficultyPass(PinnedPortCandidate(pin,temp,Path.of(jar),receipt),selector,capability)
    }
}

