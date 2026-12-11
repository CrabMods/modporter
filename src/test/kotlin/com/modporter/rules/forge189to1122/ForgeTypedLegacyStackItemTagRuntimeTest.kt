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

class ForgeTypedLegacyStackItemTagRuntimeTest {
    @TempDir lateinit var temp: Path

    @Test fun theAuthoredRawItemAndTagConditionsStayInOriginalOrder() {
        val (root,pass)=fixture()
        val before=program("right != null && left.isItemEqual(right) && ItemStack.areItemStackTagsEqual(left,right)")
        val file=source(root,before)
        assertEquals(2,pass.analyze(root).acceptedMatches.size)
        assertEquals(before,Files.readString(file))
        val result=pass.apply(root)
        assertEquals(2,result.acceptedMatches.size,result.toString())
        val after=Files.readString(file)
        val x="LegacyStackItemTagComparison.sameItem(\"forge1122-legacy-stack-item-tag-comparison/1\", left, right)"
        val y="LegacyStackItemTagComparison.sameTags(\"forge1122-legacy-stack-item-tag-comparison/1\", left,right)"
        assertTrue(after.indexOf("right != null && ") < after.indexOf(x) && after.indexOf(x) < after.indexOf(y))
        assertTrue(x in after && y in after)
        assertTrue("required-after:modporter_legacy_runtime_1122@[1.15.0]" in after)
        assertTrue(Files.exists(root.resolve("modporter-runtime/forge1122-legacy-runtime-1.15.0.jar")))
    }

    @Test fun refusesSwappedOrIndependentComparisonsWithoutScaffolding() {
        val (root,pass)=fixture()
        for(call in listOf("left.isItemEqual(right)",
            "left.isItemEqual(right) && ItemStack.areItemStackTagsEqual(right,left)",
            "once(left).isItemEqual(right) && ItemStack.areItemStackTagsEqual(left,right)",
            "left == null && left.isItemEqual(right) && ItemStack.areItemStackTagsEqual(left,right)")) {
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
        @Mod(modid="ordinary_stack_item_tag_fixture")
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
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V115_RUNTIME")
        val receiptEnv=System.getenv("MODPORTER_FORGE1122_LEGACY_V115_RECEIPT")
        assumeTrue(listOf(old,target,jar,receiptEnv).none { it.isNullOrBlank() },"exact compiler and approved runtime needed")
        val receipt=Path.of(receiptEnv)
        val root=temp.resolve("project")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val selector=temp.resolve("selector")
        val capability=ForgeTypedLegacyNbtRuntime.Capability.STACK_ITEM_TAG_COMPARISON
        Files.writeString(selector,"${capability.selector}\n$old\n$target\n")
        val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(receipt)))
        val pin=PortCandidate(Forge189LegacyRuntimePin.module,"forge@1.12.2",Forge189LegacyRuntimePin.stackItemTagCoordinate,temp.toString(),
            "a4baef375c3f2cb1e15df41a9e000fd87cde5526b188d23c0d8a1f32e631a40e","https://github.com/CrabMods/modporter",
            "e846cb4c1e5c0205500dd5bbae6d938d23fbb711","Apache-2.0",
            listOf("com.modporter.runtime.forge1122.legacy."),receipt.toString(),digest)
        return root to ForgeBlockPosNativeDifficultyPass(PinnedPortCandidate(pin,temp,Path.of(jar),receipt),selector,capability)
    }
}
