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

class ForgeTypedLegacyStackTagEqualityRuntimeTest {
    @TempDir lateinit var temp: Path

    @Test fun keepsBothArgumentsAndInstallsTheVerifiedCapability() {
        val (root,pass)=fixture()
        val before=program("ItemStack.areItemStackTagsEqual(once(left), once(right))")
        val file=source(root,before)
        assertEquals(1,pass.analyze(root).acceptedMatches.size)
        assertEquals(before,Files.readString(file))
        val result=pass.apply(root)
        assertEquals(1,result.acceptedMatches.size,result.toString())
        val after=Files.readString(file)
        assertTrue("LegacyStackTagEquality.same(\"forge1122-legacy-stack-tag-equality/1\", once(left), once(right))" in after)
        assertTrue("required-after:modporter_legacy_runtime_1122@[1.14.0]" in after)
        assertTrue(Files.exists(root.resolve("modporter-runtime/forge1122-legacy-runtime-1.14.0.jar")))
    }

    @Test fun refusesEvaluatedQualifiersAndTheDivergentFullItemConjunction() {
        val (root,pass)=fixture()
        for(call in listOf("once(left).areItemStackTagsEqual(left,right)",
            "right != null && left.isItemEqual(right) && ItemStack.areItemStackTagsEqual(left,right)")) {
            val before=program(call)
            val file=source(root,before)
            val result=pass.apply(root)
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.refusals.isNotEmpty(),result.toString())
            assertEquals(before,Files.readString(file))
            assertFalse(Files.exists(root.resolve("modporter-runtime")))
        }
    }

    private fun program(call:String)="""
        package verify;
        import net.minecraft.item.ItemStack;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
        @Mod(modid="ordinary_stack_tag_fixture")
        public class Host {
            @Mod.EventHandler public void init(FMLPreInitializationEvent e){}
            ItemStack once(ItemStack s){return s;}
            boolean compare(ItemStack left,ItemStack right){return $call;}
        }
    """.trimIndent()

    private fun source(root:Path,text:String)=root.resolve("java/Host.java").also { Files.writeString(it,text) }

    private fun fixture(): Pair<Path,ForgeBlockPosNativeDifficultyPass> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V114_RUNTIME")
        val receiptEnv=System.getenv("MODPORTER_FORGE1122_LEGACY_V114_RECEIPT")
        assumeTrue(listOf(old,target,jar,receiptEnv).none { it.isNullOrBlank() },"exact compiler and approved runtime needed")
        val receipt=Path.of(receiptEnv)
        val root=temp.resolve("project")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val selector=temp.resolve("selector")
        val capability=ForgeTypedLegacyNbtRuntime.Capability.STACK_TAG_EQUALITY
        Files.writeString(selector,"${capability.selector}\n$old\n$target\n")
        val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(receipt)))
        val pin=PortCandidate(Forge189LegacyRuntimePin.module,"forge@1.12.2",Forge189LegacyRuntimePin.stackTagEqualityCoordinate,temp.toString(),
            "2e0694d9bffa2c3b86cd677e748337148d53ec2c568199230d849735c87e758f","https://github.com/CrabMods/modporter",
            "67b24da72be28cb794207b0072e5ee7f8da2b7a0","Apache-2.0",
            listOf("com.modporter.runtime.forge1122.legacy."),receipt.toString(),digest)
        return root to ForgeBlockPosNativeDifficultyPass(PinnedPortCandidate(pin,temp,Path.of(jar),receipt),selector,capability)
    }
}
