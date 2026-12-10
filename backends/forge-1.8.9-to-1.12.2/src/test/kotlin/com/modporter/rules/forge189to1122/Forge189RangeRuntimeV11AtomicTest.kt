package com.modporter.rules.forge189to1122

import com.modporter.dependencies.PinnedPortCandidate
import com.modporter.dependencies.PortCandidate
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class Forge189RangeRuntimeV11AtomicTest {
    @TempDir lateinit var dir: Path

    private val typedCallback = """
        package specimen;
        import net.minecraft.entity.IRangedAttackMob;
        import net.minecraft.entity.EntityLivingBase;
        import net.minecraft.entity.ai.EntityAIArrowAttack;
        import net.minecraft.entity.passive.EntityTameable;
        public abstract class Host extends EntityTameable implements IRangedAttackMob {
          Host() { this.tasks.addTask(2, new EntityAIArrowAttack(this, 1.0D, 60, 10.0F)); }
          public void attackEntityWithRangedAttack(EntityLivingBase target, float strength) {}
        }
    """.trimIndent()
    private val bootstrap = """
        package specimen;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
        @Mod(modid="scope", version="1")
        class HostEntry {
          @Mod.EventHandler public void preInit(FMLPreInitializationEvent event) { beforeExisting(); }
          private void beforeExisting() {}
        }
    """.trimIndent()

    private fun pin(v1: Boolean = false): PinnedPortCandidate {
        val artifact = dir.resolve("native-fixture.jar")
        if (!Files.exists(artifact)) Files.writeString(artifact, "test-only isolated fixture")
        val coordinate = if (v1) Forge189LegacyRuntimePin.coordinate else Forge189LegacyRuntimePin.rangedCoordinate
        return PinnedPortCandidate(PortCandidate(Forge189LegacyRuntimePin.module, "forge@1.12.2",
            coordinate,".","a".repeat(64),"https://example.invalid/fixture","a".repeat(40),"Test",
            listOf("com.modporter.runtime.forge1122.legacy."),"native.properties","b".repeat(64)),
            dir,artifact,dir.resolve("native.properties"))
    }

    private fun stage(): Path {
        val p=Files.createDirectory(dir.resolve("project")); val java=Files.createDirectory(p.resolve("java"))
        val res=Files.createDirectory(p.resolve("resources"))
        Files.writeString(res.resolve("mcmod.info"),"[]")
        Files.writeString(java.resolve("Host.java"),typedCallback)
        Files.writeString(java.resolve("HostEntry.java"),bootstrap)
        return p
    }

    @Test fun defaultAndImmutableV1NeverApplyRangedCohort() {
        val p=stage()
        assertEquals(0,ForgeBlockPosNativeDifficultyPass(null).apply(p).changes.size)
        assertEquals(0,ForgeBlockPosNativeDifficultyPass(pin(true)).apply(p).changes.size)
        assertFalse(Files.exists(p.resolve("build.gradle")))
        assertEquals(typedCallback, Files.readString(p.resolve("java/Host.java")))
    }

    @Test fun v11AtomicRangedBootstrapStageAndAuthorization() {
        val p=stage(); val pass=ForgeBlockPosNativeDifficultyPass(pin())
        assertEquals(9,pass.analyze(p).changes.size)
        assertFalse(Files.exists(p.resolve("build.gradle")))
        val result=pass.apply(p)
        assertEquals(9,result.changes.size)
        val source=Files.readString(p.resolve("java/Host.java"))
        val entry=Files.readString(p.resolve("java/HostEntry.java"))
        assertTrue(source.contains("new LegacyRangedAttackGoal(\"forge1122-legacy-ranged-task/1\", this, 1.0D, 60, 10.0F)"))
        assertTrue(entry.contains("required-after:modporter_legacy_runtime_1122@[1.1.0]"))
        assertTrue(entry.indexOf("requireLegacyRangedTask") in 1 until entry.indexOf("beforeExisting();"))
        assertTrue(entry.contains("MODPORTER_ABI_MISMATCH"))
        assertTrue(Files.readString(p.resolve("build.gradle")).contains("forge1122-legacy-runtime-1.1.0.jar"))
        assertFalse(Files.exists(p.resolve("modporter-runtime/forge1122-legacy-runtime-1.0.0.jar")))
        assertEquals(0,pass.apply(p).changes.size)
    }

    @Test fun mixedOrEscapedLegacyCallbackDoesNotPartiallyGenerateBuild() {
        val p=stage()
        Files.writeString(p.resolve("java/Unrelated.java"),"""
            package specimen;
            import net.minecraft.entity.IRangedAttackMob;
            class Unrelated { IRangedAttackMob observed; }
        """.trimIndent())
        assertEquals(0,ForgeBlockPosNativeDifficultyPass(pin()).apply(p).changes.size)
        assertFalse(Files.exists(p.resolve("modporter-runtime")))
        assertEquals(typedCallback, Files.readString(p.resolve("java/Host.java")))
        assertEquals(bootstrap,Files.readString(p.resolve("java/HostEntry.java")))
    }
}
