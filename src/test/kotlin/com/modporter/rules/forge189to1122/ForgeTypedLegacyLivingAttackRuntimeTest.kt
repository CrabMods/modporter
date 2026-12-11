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

class ForgeTypedLegacyLivingAttackRuntimeTest {
    @TempDir lateinit var temp: Path

    @Test fun preservesBothSlotsAndTheAuthoredShadow() {
        val (root, pass) = fixture()
        val before = program()
        val f = source(root,before)
        assertEquals(2,pass.analyze(root).acceptedMatches.size)
        assertEquals(before,Files.readString(f))
        val result = pass.apply(root)
        assertEquals(2,result.acceptedMatches.size,result.toString())
        val after = Files.readString(f)
        assertTrue("LegacyLivingAttackSlots.source(\"forge1122-legacy-living-attack-slots/1\", e)" in after)
        assertTrue("LegacyLivingAttackSlots.amount(\"forge1122-legacy-living-attack-slots/1\", once(e))" in after)
        assertTrue("return e.source; }" in after) // Authored shadow does not bind the native declared slot.
        assertTrue("@SubscribeEvent" in after)
        assertTrue("required-after:modporter_legacy_runtime_1122@[1.11.0]" in after)
        assertTrue(Files.exists(root.resolve("modporter-runtime/forge1122-legacy-runtime-1.11.0.jar")))
    }

    @Test fun refusesOpenReceiverAndDirectSuperSlotAccess() {
        val (root, pass)=fixture()
        val open=program().replace("void callback(LivingAttackEvent e){use(e.source,once(e).ammount);}","void callback(Child e){use(null,e.ammount);}")
        val f=source(root,open)
        val result=pass.apply(root)
        assertTrue(result.refusals.any { "exact native LivingAttackEvent receiver" in it.reason },result.toString())
        assertEquals(open,Files.readString(f))
        val fromSuper=program().replace("public final Object source=new Object();","Object own(){return super.source;}")
            .replace("Object shadow(Child e){return e.source; }","")
        source(root,fromSuper)
        val refused=pass.apply(root)
        assertTrue(refused.refusals.any { "exact living attack receiver" in it.reason },refused.toString())
        assertEquals(fromSuper,Files.readString(f))
        assertFalse(Files.exists(root.resolve("modporter-runtime")))
    }

    @Test fun neitherChangesTheNeighboringDeathEventNorPartiallyAppliesAcrossUnits() {
        val (root, pass)=fixture()
        val original=program()
        val f=source(root,original)
        val other=root.resolve("java/Other.java")
        val extra="package verify; class Other { Object read(net.minecraftforge.event.entity.living.LivingAttackEvent e){return e.source;} }"
        Files.writeString(other,extra)
        val mixed=pass.apply(root)
        assertTrue(mixed.errors.any { "one guarded Java unit" in it },mixed.toString())
        assertEquals(original,Files.readString(f))
        assertEquals(extra,Files.readString(other))
        Files.delete(other)
        val oldDeath=original
            .replace("void use(DamageSource source, float amount){}",
                "Object delta(net.minecraftforge.event.entity.living.LivingDeathEvent e){return e.source;} void use(DamageSource source, float amount){}")
        source(root,oldDeath)
        val held=pass.apply(root)
        assertTrue(held.errors.isNotEmpty(),held.toString())
        assertEquals(oldDeath,Files.readString(f))
        assertFalse(Files.exists(root.resolve("build.gradle")))
    }

    private fun program()="""
        package verify;
        import net.minecraft.util.DamageSource;
        import net.minecraftforge.event.entity.living.LivingAttackEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
        import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
        @Mod(modid="ordinary_living_attack_fixture")
        public class Host {
            @Mod.EventHandler public void init(FMLPreInitializationEvent e){}
            static class Child extends LivingAttackEvent {
                public final Object source=new Object();
                Child(DamageSource a, float b){super(null,a,b);}
            }
            LivingAttackEvent once(LivingAttackEvent e){return e;}
            Object shadow(Child e){return e.source; }
            void use(DamageSource source, float amount){}
            @SubscribeEvent
            public void callback(LivingAttackEvent e){use(e.source,once(e).ammount);}
        }
    """.trimIndent()

    private fun source(root:Path,text:String)=root.resolve("java/Host.java").also { Files.writeString(it,text) }
    private fun fixture(): Pair<Path,ForgeBlockPosNativeDifficultyPass> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V111_RUNTIME")
        val receiptEnv=System.getenv("MODPORTER_FORGE1122_LEGACY_V111_RECEIPT")
        assumeTrue(listOf(old,target,jar,receiptEnv).none { it.isNullOrBlank() },"exact compiler and approved runtime needed")
        val receipt=Path.of(receiptEnv)
        val root=temp.resolve("project")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val selector=temp.resolve("selector")
        val capability=ForgeTypedLegacyNbtRuntime.Capability.LIVING_ATTACK
        Files.writeString(selector,"${capability.selector}\n$old\n$target\n")
        val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(receipt)))
        val pin=PortCandidate(Forge189LegacyRuntimePin.module,"forge@1.12.2",Forge189LegacyRuntimePin.livingAttackCoordinate,temp.toString(),
            "518ca9c15854ede92388f4b8c1e428e6286465feb6476abcf3d51cdf492fe840","https://github.com/CrabMods/modporter",
            "1dc7df05bb619157b675a9a9fdcfa32c40452c06","Apache-2.0",
            listOf("com.modporter.runtime.forge1122.legacy."),receipt.toString(),digest)
        return root to ForgeBlockPosNativeDifficultyPass(PinnedPortCandidate(pin,temp,Path.of(jar),receipt),selector,capability)
    }
}

