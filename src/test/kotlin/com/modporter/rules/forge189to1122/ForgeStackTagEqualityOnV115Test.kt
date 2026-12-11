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

class ForgeStackTagEqualityOnV115Test {
    @TempDir lateinit var temp: Path

    @Test fun explicitCoInstallKeepsTheTagOnlyABIAndAssertsTheNewVersion() {
        val (root,pass)=fixture()
        val before=program("ItemStack.areItemStackTagsEqual(once(left), once(right))")
        val file=source(root,before)
        assertEquals(1,pass.analyze(root).acceptedMatches.size)
        assertEquals(before,Files.readString(file))
        assertEquals(1,pass.apply(root).acceptedMatches.size)
        val after=Files.readString(file)
        assertTrue("LegacyStackTagEquality.same(\"forge1122-legacy-stack-tag-equality/1\", once(left), once(right))" in after)
        assertTrue("LegacyStackTagEquality.requireStackTagEquality" in after)
        assertFalse("LegacyStackItemTagComparison.requireStackItemTagComparison" in after)
        assertTrue("required-after:modporter_legacy_runtime_1122@[1.15.0]" in after)
        assertTrue(Files.exists(root.resolve("modporter-runtime/forge1122-legacy-runtime-1.15.0.jar")))
    }

    @Test fun exactMixedReceiptCannotBeOmitted() {
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V115_RUNTIME")
        val receiptEnv=System.getenv("MODPORTER_FORGE1122_LEGACY_V115_BASE_RECEIPT")
        assumeTrue(listOf(jar,receiptEnv).none { it.isNullOrBlank() },"exact runtime and pre-mixed receipt needed")
        val p=pin(Path.of(jar),Path.of(receiptEnv))
        kotlin.test.assertFailsWith<IllegalArgumentException>{
            Forge189LegacyRuntimePin.verifyStackTagsOnV115(p)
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
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V115_RUNTIME")
        val receiptEnv=System.getenv("MODPORTER_FORGE1122_LEGACY_V115_RECEIPT")
        assumeTrue(listOf(old,target,jar,receiptEnv).none { it.isNullOrBlank() },"exact compiler and approved runtime needed")
        val receipt=Path.of(receiptEnv)
        val root=temp.resolve("project")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val selector=temp.resolve("selector")
        val capability=ForgeTypedLegacyNbtRuntime.Capability.STACK_TAG_EQUALITY_ON_V115
        Files.writeString(selector,"${capability.selector}\n$old\n$target\n")
        val approved=pin(Path.of(jar),receipt)
        Forge189LegacyRuntimePin.verifyStackTagsOnV115(approved)
        return root to ForgeBlockPosNativeDifficultyPass(approved,selector,capability)
    }

    private fun pin(jar:Path,receipt:Path):PinnedPortCandidate {
        val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(receipt)))
        val pin=PortCandidate(Forge189LegacyRuntimePin.module,"forge@1.12.2",Forge189LegacyRuntimePin.stackItemTagCoordinate,temp.toString(),
            "a4baef375c3f2cb1e15df41a9e000fd87cde5526b188d23c0d8a1f32e631a40e","https://github.com/CrabMods/modporter",
            "e846cb4c1e5c0205500dd5bbae6d938d23fbb711","Apache-2.0",
            listOf("com.modporter.runtime.forge1122.legacy."),receipt.toString(),digest)
        return PinnedPortCandidate(pin,temp,jar,receipt)
    }
}
