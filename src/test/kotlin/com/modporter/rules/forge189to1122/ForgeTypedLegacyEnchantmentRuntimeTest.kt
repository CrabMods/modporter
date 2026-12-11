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

class ForgeTypedLegacyEnchantmentRuntimeTest {
    @TempDir lateinit var temp: Path

    @Test fun onlyTheProvedStockIntIsSubstitutedAndStackEvaluationStaysIntact() {
        val (root,pass)=fixture()
        val file=source(root,program("Enchantment.power.effectId"))
        val before=Files.readString(file)
        assertEquals(1,pass.analyze(root).acceptedMatches.size)
        assertEquals(before,Files.readString(file))
        val result=pass.apply(root)
        assertEquals(1,result.acceptedMatches.size,result.toString())
        val after=Files.readString(file)
        assertTrue("LegacyEnchantmentLevel.read(\"forge1122-legacy-enchantment-level/1\", 48, once(s))" in after)
        assertTrue("required-after:modporter_legacy_runtime_1122@[1.13.0]" in after)
        assertTrue(Files.exists(root.resolve("modporter-runtime/forge1122-legacy-runtime-1.13.0.jar")))
    }

    @Test fun refusesDynamicUnverifiedAndValueQualifiedStockIdWithoutScaffolding() {
        val (root,pass)=fixture()
        for(id in listOf("dynamic","Enchantment.knockback.effectId","choose().power.effectId")) {
            val before=program(id)
            val file=source(root,before)
            val result=pass.apply(root)
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.refusals.isNotEmpty(),result.toString())
            assertEquals(before,Files.readString(file))
            assertFalse(Files.exists(root.resolve("modporter-runtime")))
        }
    }

    private fun program(id:String)="""
        package verify;
        import net.minecraft.enchantment.Enchantment;
        import net.minecraft.enchantment.EnchantmentHelper;
        import net.minecraft.item.ItemStack;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
        @Mod(modid="ordinary_enchantment_fixture")
        public class Host {
            int dynamic;
            @Mod.EventHandler public void init(FMLPreInitializationEvent e){}
            Enchantment choose(){return null;}
            ItemStack once(ItemStack s){return s;}
            int read(ItemStack s){return EnchantmentHelper.getEnchantmentLevel($id, once(s));}
        }
    """.trimIndent()

    private fun source(root:Path,text:String)=root.resolve("java/Host.java").also { Files.writeString(it,text) }

    private fun fixture(): Pair<Path,ForgeBlockPosNativeDifficultyPass> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V113_RUNTIME")
        val receiptEnv=System.getenv("MODPORTER_FORGE1122_LEGACY_V113_RECEIPT")
        assumeTrue(listOf(old,target,jar,receiptEnv).none { it.isNullOrBlank() },"exact compiler and approved runtime needed")
        val receipt=Path.of(receiptEnv)
        val root=temp.resolve("project")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val selector=temp.resolve("selector")
        val capability=ForgeTypedLegacyNbtRuntime.Capability.ENCHANTMENT_LEVEL
        Files.writeString(selector,"${capability.selector}\n$old\n$target\n")
        val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(receipt)))
        val pin=PortCandidate(Forge189LegacyRuntimePin.module,"forge@1.12.2",Forge189LegacyRuntimePin.enchantmentLevelCoordinate,temp.toString(),
            "d7155f8232f23c17fd8a638672d2c4244985e11c2cdcadc84b7b735d319608ae","https://github.com/CrabMods/modporter",
            "5623414daeb1971bd5df4c9379852cb3ad6212b5","Apache-2.0",
            listOf("com.modporter.runtime.forge1122.legacy."),receipt.toString(),digest)
        return root to ForgeBlockPosNativeDifficultyPass(PinnedPortCandidate(pin,temp,Path.of(jar),receipt),selector,capability)
    }
}
