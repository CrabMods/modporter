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

class ForgeTypedLegacyHurtRuntimeTest {
    @TempDir lateinit var temp: Path

    @Test fun retainedValueOfSimpleAssignmentAndReadUseSharedRuntime() {
        val (root,pass)=fixture()
        val original=program("return make(e).ammount = rhs(e.ammount);")
        val source=put(root,original)
        assertEquals(2,pass.analyze(root).acceptedMatches.size)
        assertEquals(original,Files.readString(source))
        val result=pass.apply(root)
        assertEquals(2,result.acceptedMatches.size,result.toString())
        val out=Files.readString(source)
        assertTrue(out.contains("LegacyHurtAmount.assign(\"forge1122-legacy-hurt-amount/1\", make(e), rhs(com.modporter.runtime.forge1122.legacy.LegacyHurtAmount.read("))
        assertTrue(out.contains("required-after:modporter_legacy_runtime_1122@[1.6.0]"))
        assertTrue(Files.isRegularFile(root.resolve("modporter-runtime/forge1122-legacy-runtime-1.6.0.jar")))
    }

    @Test fun compoundIncrementAndWidenedSourceAreHeld() {
        val (root,pass)=fixture()
        for(body in listOf("return e.ammount += rhs(1);","return e.ammount++;","return e.ammount = 1;")) {
            val original=program(body)
            val source=put(root,original)
            val result=pass.apply(root)
            assertEquals(0,result.changeCount,result.toString())
            assertEquals(1,result.refusals.size,result.toString())
            assertEquals(original,Files.readString(source))
            assertFalse(Files.exists(root.resolve("modporter-runtime")))
        }
    }

    @Test fun authoredShadowFieldIsNotNativeHurtField() {
        val (root,pass)=fixture()
        val original=program("return new Own().ammount;").replace("float run(",
            "static class Own { float ammount=1F; }\n    float run(")
        val source=put(root,original)
        val result=pass.apply(root)
        assertEquals(0,result.changeCount,result.toString())
        assertEquals(original,Files.readString(source))
        assertFalse(Files.exists(root.resolve("build.gradle")))
    }

    private fun program(body: String)="""
        package sample;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
        import net.minecraftforge.event.entity.living.LivingHurtEvent;
        @Mod(modid="typed_hurt_fixture")
        public class Host {
            @Mod.EventHandler public void init(FMLPreInitializationEvent ev) {}
            LivingHurtEvent make(LivingHurtEvent e){return e;}
            float rhs(float v){return v;}
            float run(LivingHurtEvent e){ $body }
        }
    """.trimIndent()

    private fun put(root:Path,text:String):Path=root.resolve("java/Host.java").also { Files.writeString(it,text) }

    private fun fixture(): Pair<Path,ForgeBlockPosNativeDifficultyPass> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V16_RUNTIME")
        val receipt=System.getenv("MODPORTER_FORGE1122_LEGACY_V16_RECEIPT")
        assumeTrue(listOf(old,target,jar,receipt).none { it.isNullOrBlank() },"exact runtime, receipt and compiler authorities required")
        val root=temp.resolve("project")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val input=temp.resolve("selector")
        Files.writeString(input,"${ForgeTypedLegacyHurtRuntime.profile}\n$old\n$target\n")
        val bytes=MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(Path.of(receipt)))
        val pin=PortCandidate(
            Forge189LegacyRuntimePin.module,"forge@1.12.2",Forge189LegacyRuntimePin.hurtCoordinate,temp.toString(),
            "2a3feadcdf471b93e95e76056a5a6a761cdad96485e526cc26c45a97e3d8c400","https://github.com/CrabMods/modporter",
            "0b2cabebb66301dff03a6374d91de2edd3786d31","Apache-2.0",
            listOf("com.modporter.runtime.forge1122.legacy."),receipt,HexFormat.of().formatHex(bytes)
        )
        return root to ForgeBlockPosNativeDifficultyPass(PinnedPortCandidate(pin,temp,Path.of(jar),Path.of(receipt)),input)
    }
}
