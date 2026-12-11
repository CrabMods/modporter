package com.modporter.rules.forge189to1122

import com.modporter.dependencies.PinnedPortCandidate
import com.modporter.dependencies.PortCandidate
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ForgeTypedLegacyNbtRuntimeTest {
    @TempDir lateinit var temp: Path

    @Test fun preservesDynamicOperandAndEmitsExactSharedRuntime() {
        val (root,pass)=fixture()
        val old=source(root,program())
        val dry=pass.analyze(root)
        assertEquals(1,dry.acceptedMatches.size,dry.toString())
        assertEquals(program(),Files.readString(old))
        assertFalse(Files.exists(root.resolve("modporter-runtime")))
        val result=pass.apply(root)
        assertEquals(1,result.acceptedMatches.size,result.toString())
        assertTrue(Files.readString(old).contains("LegacyNbtPredicate.matches(\"forge1122-legacy-nbt-predicate/1\", a,b,mode)"))
        assertTrue(Files.readString(old).contains("required-after:modporter_legacy_runtime_1122@[1.5.0]"))
        assertTrue(Files.readString(root.resolve("build.gradle")).contains("ContainedDeps"))
        assertTrue(Files.isRegularFile(root.resolve("modporter-runtime/forge1122-legacy-runtime-1.5.0.jar")))
    }

    @Test fun explicitlyEmitsOnlyNbtCapabilityOnExactSharedHurtRuntime() {
        val (root,pass)=fixture(ForgeTypedLegacyNbtRuntime.Capability.NBT_ON_HURT)
        val old=source(root,program())
        val result=pass.apply(root)
        assertEquals(1,result.acceptedMatches.size,result.toString())
        val after=Files.readString(old)
        assertTrue(after.contains("LegacyNbtPredicate.requirePredicate("))
        assertFalse(after.contains("LegacyHurtAmount"))
        assertTrue(after.contains("required-after:modporter_legacy_runtime_1122@[1.6.0]"))
        assertTrue(Files.isRegularFile(root.resolve("modporter-runtime/forge1122-legacy-runtime-1.6.0.jar")))
    }

    @Test fun refusesMixedRuntimeWithoutTheBoundNativeReceipt() {
        val (root,pass)=fixture(ForgeTypedLegacyNbtRuntime.Capability.NBT_ON_HURT, validReceipt=false)
        val old=source(root,program())
        val result=pass.apply(root)
        assertTrue(result.errors.any { "exact mixed NBT and hurt co-install receipts" in it },result.toString())
        assertEquals(program(),Files.readString(old))
        assertFalse(Files.exists(root.resolve("modporter-runtime")))
    }

    @Test fun keepsEverySourceWhenNativeBootstrapAndCallAreInDifferentUnits() {
        val (root,pass)=fixture()
        val boot=program().replace("return NBTUtil.func_181123_a(a,b,mode);","return false;")
        val file=source(root,boot)
        val escaped=root.resolve("java/Other.java")
        Files.writeString(escaped,"package sample; import net.minecraft.nbt.NBTUtil; import net.minecraft.nbt.NBTBase; "+
            "class Other { boolean read(NBTBase a,NBTBase b){return NBTUtil.func_181123_a(a,b,true);} }")
        val before=Files.readString(escaped)
        val result=pass.apply(root)
        assertTrue(result.errors.any { "one guarded Java unit" in it },result.toString())
        assertEquals(boot,Files.readString(file))
        assertEquals(before,Files.readString(escaped))
        assertFalse(Files.exists(root.resolve("modporter-runtime")))
    }

    @Test fun ignoresNoForeignJvmSourcesWhenAnActualJavaProofIsRequired() {
        val (root,pass)=fixture()
        val f=source(root,program())
        Files.writeString(root.resolve("java/Other.kt"),"package sample\nclass Other")
        val result=pass.apply(root)
        assertTrue(result.errors.any { "foreign JVM input" in it },result.toString())
        assertEquals(program(),Files.readString(f))
        assertFalse(Files.exists(root.resolve("build.gradle")))
    }

    private fun source(root: Path, text: String): Path=root.resolve("java/Host.java").also { Files.writeString(it,text) }

    private fun program()="""
        package sample;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
        import net.minecraft.nbt.NBTUtil;
        import net.minecraft.nbt.NBTBase;
        @Mod(modid="legacy_nbt_fixture")
        public class Host {
            @Mod.EventHandler public void init(FMLPreInitializationEvent ev) {}
            boolean match(NBTBase a,NBTBase b,boolean mode) { return NBTUtil.func_181123_a(a,b,mode); }
        }
    """.trimIndent()

    private fun fixture(cap: ForgeTypedLegacyNbtRuntime.Capability = ForgeTypedLegacyNbtRuntime.Capability.NBT,
                        validReceipt: Boolean = true): Pair<Path,ForgeBlockPosNativeDifficultyPass> {
        val mixed=cap==ForgeTypedLegacyNbtRuntime.Capability.NBT_ON_HURT
        val version=if (mixed) "16" else "15"
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        val jar=System.getenv("MODPORTER_FORGE1122_LEGACY_V${version}_RUNTIME")
        val receiptEnv=System.getenv("MODPORTER_FORGE1122_LEGACY_V${version}_RECEIPT")
        assumeTrue(listOf(old,target,jar,receiptEnv).none { it.isNullOrBlank() },"exact runtime, receipt and compiler authorities required")
        val receipt = if (validReceipt) Path.of(receiptEnv) else temp.resolve("wrong.properties").also {
            Files.writeString(it,Files.readAllLines(Path.of(receiptEnv)).filterNot { row ->
                row.startsWith("nativeNbtHurtGeneratedNestedLoad=")
            }.joinToString("\n",postfix="\n"))
        }
        val root=temp.resolve("project")
        Files.createDirectories(root.resolve("java"))
        Files.createDirectories(root.resolve("resources"))
        Files.writeString(root.resolve("resources/mcmod.info"),"[]")
        val m=temp.resolve("selector")
        Files.writeString(m,"${cap.selector}\n$old\n$target\n")
        val bytes=java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(receipt))
        val pin=PortCandidate(
            Forge189LegacyRuntimePin.module,"forge@1.12.2",if (mixed) Forge189LegacyRuntimePin.hurtCoordinate else Forge189LegacyRuntimePin.nbtCoordinate,
            temp.toString(),if (mixed) "2a3feadcdf471b93e95e76056a5a6a761cdad96485e526cc26c45a97e3d8c400" else "9e44e47e41ce75080589947a835d5bb38823751cbd6c5523d4072002f0d9d1a0",
            "https://github.com/CrabMods/modporter","7c702fe6ab8e7e2927287fa1b867ffe11dadc889",
            "Apache-2.0",listOf("com.modporter.runtime.forge1122.legacy."),receipt.toString(),java.util.HexFormat.of().formatHex(bytes)
        )
        return root to ForgeBlockPosNativeDifficultyPass(PinnedPortCandidate(pin,temp,Path.of(jar),receipt),m,cap)
    }
}
