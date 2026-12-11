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
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeEnchantmentLevelOnV115Test {
    @TempDir lateinit var temp: Path

    @Test fun explicitCoInstallKeepsEnchantAbiAndPinsVersion() {
        val old=env("MODPORTER_FORGE189_NAMED_SDK")
        val target=env("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        val jar=env("MODPORTER_FORGE1122_LEGACY_V115_RUNTIME")
        val receipt=env("MODPORTER_FORGE1122_LEGACY_V115_ENCHANT_RECEIPT")
        val root=temp.resolve("project")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val selector=temp.resolve("selector")
        val cap=ForgeTypedLegacyNbtRuntime.Capability.ENCHANTMENT_LEVEL_ON_V115
        Files.writeString(selector,"${cap.selector}\n$old\n$target\n")
        val approved=pin(jar,receipt)
        Forge189LegacyRuntimePin.verifyEnchantmentOnV115(approved)
        val pass=ForgeBlockPosNativeDifficultyPass(approved,selector,cap)
        val file=root.resolve("java/Host.java")
        val before="""
            package verify;
            import net.minecraft.enchantment.Enchantment;
            import net.minecraft.enchantment.EnchantmentHelper;
            import net.minecraft.item.ItemStack;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            @Mod(modid="ordinary_enchant_fixture")
            public final class Host {
                @Mod.EventHandler public void init(FMLPreInitializationEvent event){}
                int level(ItemStack bow){return EnchantmentHelper.getEnchantmentLevel(Enchantment.power.effectId,bow);}
            }
        """.trimIndent()
        Files.writeString(file,before)
        assertEquals(1,pass.analyze(root).acceptedMatches.size)
        assertEquals(before,Files.readString(file))
        assertEquals(1,pass.apply(root).acceptedMatches.size)
        val after=Files.readString(file)
        assertTrue("LegacyEnchantmentLevel.read(\"forge1122-legacy-enchantment-level/1\", 48, bow)" in after)
        assertTrue("LegacyEnchantmentLevel.requireEnchantmentLevel" in after)
        assertFalse("LegacyStackItemTagComparison.requireStackItemTagComparison" in after)
        assertFalse("LegacyStackTagEquality.requireStackTagEquality" in after)
        assertTrue("required-after:modporter_legacy_runtime_1122@[1.15.0]" in after)
        assertTrue(Files.mismatch(jar,root.resolve("modporter-runtime/forge1122-legacy-runtime-1.15.0.jar")) == -1L)
    }

    @Test fun existingV115ReceiptAloneCannotAuthorizeEnchantmentCoInstall() {
        val jar=env("MODPORTER_FORGE1122_LEGACY_V115_RUNTIME")
        val prior=env("MODPORTER_FORGE1122_LEGACY_V115_ENCHANT_BASE_RECEIPT")
        assertFailsWith<IllegalArgumentException> { Forge189LegacyRuntimePin.verifyEnchantmentOnV115(pin(jar,prior)) }
    }

    private fun env(name:String):Path {
        val value=System.getenv(name)
        assumeTrue(!value.isNullOrBlank(),"Exact authority required: $name")
        return Path.of(value)
    }

    private fun pin(jar:Path,receipt:Path):PinnedPortCandidate {
        val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(receipt)))
        val entry=PortCandidate(Forge189LegacyRuntimePin.module,"forge@1.12.2",Forge189LegacyRuntimePin.stackItemTagCoordinate,temp.toString(),
            "a4baef375c3f2cb1e15df41a9e000fd87cde5526b188d23c0d8a1f32e631a40e","https://github.com/CrabMods/modporter",
            "e846cb4c1e5c0205500dd5bbae6d938d23fbb711","Apache-2.0",
            listOf("com.modporter.runtime.forge1122.legacy."),receipt.toString(),digest)
        return PinnedPortCandidate(entry,temp,jar,receipt)
    }
}
