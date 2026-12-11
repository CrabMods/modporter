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

class Forge189V18CohabitationTest {
    @TempDir lateinit var temp: Path
    private val capable = ForgeTypedLegacyNbtRuntime.Capability.entries.filter { it.requiresV18Cohabitation }

    @Test fun exactV18MigrationSelectsOnlyTheRequestedBootstrapForAllThreeOlderCapabilities() {
        assertEquals(3,capable.size)
        for (cap in capable) {
            val (root,pass,before)=fixture(cap,true)
            val dry=pass.analyze(root)
            assertEquals(1,dry.acceptedMatches.size,dry.toString())
            assertEquals(before,Files.readString(root.resolve("java/Host.java")))
            val out=pass.apply(root)
            assertEquals(1,out.acceptedMatches.size,out.toString())
            val after=Files.readString(root.resolve("java/Host.java"))
            assertTrue(after.contains("${cap.namespace}.${cap.bootstrap}(\"${cap.token}\")"))
            for (other in capable.filter { it != cap })
                assertFalse(after.contains("${other.namespace}.${other.bootstrap}("))
            assertFalse(after.contains("LegacyEntityEventSlots.requireEntityEventSlots("))
            assertTrue(after.contains("required-after:modporter_legacy_runtime_1122@[1.8.0]"))
            assertTrue(Files.isRegularFile(root.resolve("modporter-runtime/forge1122-legacy-runtime-1.8.0.jar")))
        }
    }

    @Test fun recatalogingTheSameRuntimeWithoutFourHostReceiptDoesNotAuthorizeWrites() {
        for (cap in capable) {
            val (root,pass,before)=fixture(cap,false)
            val out=pass.apply(root)
            assertTrue(out.errors.any { "exact four-capability" in it },out.toString())
            assertEquals(before,Files.readString(root.resolve("java/Host.java")))
            assertFalse(Files.exists(root.resolve("modporter-runtime")))
            assertFalse(Files.exists(root.resolve("build.gradle")))
        }
    }

    private fun before(cap: ForgeTypedLegacyNbtRuntime.Capability): String {
        val method=when(cap) {
            ForgeTypedLegacyNbtRuntime.Capability.NBT_ON_V18 ->
                "boolean r(net.minecraft.nbt.NBTBase a,net.minecraft.nbt.NBTBase b){return net.minecraft.nbt.NBTUtil.func_181123_a(a,b,true);}"
            ForgeTypedLegacyNbtRuntime.Capability.HURT_ON_V18 ->
                "float r(net.minecraftforge.event.entity.living.LivingHurtEvent e){return e.ammount;}"
            ForgeTypedLegacyNbtRuntime.Capability.WORLD_EVENT_ON_V18 ->
                "net.minecraft.world.World r(net.minecraftforge.event.world.WorldEvent.Load e){return e.world;}"
            else -> error("Not an explicit co-install selector")
        }
        return """
            package fixture;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            @Mod(modid="cohab_source_fixture")
            public class Host {
              @Mod.EventHandler public void init(FMLPreInitializationEvent event) {}
              $method
            }
        """.trimIndent()
    }

    private fun fixture(cap: ForgeTypedLegacyNbtRuntime.Capability,valid: Boolean):
        Triple<Path,ForgeBlockPosNativeDifficultyPass,String> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V18_RUNTIME")
        val oldReceipt=System.getenv("MODPORTER_FORGE1122_LEGACY_V18_COHAB_RECEIPT")
        assumeTrue(listOf(old,target,jar,oldReceipt).none { it.isNullOrBlank() },"exact shared runtime and co-install receipt required")
        val root=temp.resolve("${cap.name}_$valid")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val manifest=temp.resolve("${cap.name}_$valid.profile")
        Files.writeString(manifest,"${cap.selector}\n$old\n$target\n")
        val receipt=if (valid) Path.of(oldReceipt) else temp.resolve("${cap.name}_short.properties").also {
            Files.writeString(it,Files.readAllLines(Path.of(oldReceipt)).filterNot { row ->
                row.startsWith("nativeV18FourWayCohabitation=")
            }.joinToString("\n",postfix="\n"))
        }
        val pin=PortCandidate(Forge189LegacyRuntimePin.module,"forge@1.12.2",Forge189LegacyRuntimePin.entityEventCoordinate,temp.toString(),
            "5a55d0a4f4307e0bba6d1b3edba26a72553b52a5c04d80492d6e0cbcec6da249","https://github.com/CrabMods/modporter",
            "a55a271fd23fadb1099b3518548de029a7479661","Apache-2.0",
            listOf("com.modporter.runtime.forge1122.legacy."),receipt.toString(),
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(receipt))))
        val program=before(cap)
        Files.writeString(root.resolve("java/Host.java"),program)
        return Triple(root,ForgeBlockPosNativeDifficultyPass(PinnedPortCandidate(pin,temp,Path.of(jar),receipt),manifest,cap),program)
    }
}
