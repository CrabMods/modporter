package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge189To1122RuleContractsTest {
    companion object {
        // Forge189TypedEngine holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-f189-contracts-sdk-").also { it.toFile().deleteOnExit() }
    }

    @TempDir lateinit var temp: Path

    @Test fun `rewrites reviewed class-moves and api-rules contracts with paired synthetic SDK`() {
        val sdkPair = buildSdkPair(sdkTempRoot.resolve("sdk-match"))
        val modDir = temp.resolve("match-mod").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/contract").createDirectories()
        val sample = pkg.resolve("ContractTypes.java")
        sample.writeText(
            """
            package com.example.contract;

            import net.minecraft.block.Block;
            import net.minecraft.client.renderer.WorldRenderer;
            import net.minecraft.util.AxisAlignedBB;
            import net.minecraft.util.BlockPos;
            import net.minecraft.util.IChatComponent;
            import net.minecraft.util.MovingObjectPosition;
            import net.minecraft.util.Vec3;
            import net.minecraft.world.biome.BiomeGenBase;
            import net.minecraftforge.client.model.TRSRTransformation;
            import net.minecraftforge.event.entity.player.PlayerUseItemEvent;

            public class ContractTypes {
                public BlockPos pos;
                public AxisAlignedBB box;
                public Vec3 vec;
                public MovingObjectPosition hit;
                public BiomeGenBase biome;
                public IChatComponent chat;
                public WorldRenderer renderer;
                public Block.SoundType sound;
                public PlayerUseItemEvent useEvent;
                public TRSRTransformation transform;
            }
            """.trimIndent(),
        )

        val result = Forge189To1122TypedApiPass(sdkPair).apply(modDir)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val ported = sample.readText()
        assertTrue("net.minecraft.util.math.BlockPos" in ported, ported)
        assertTrue("net.minecraft.util.math.AxisAlignedBB" in ported, ported)
        assertTrue("net.minecraft.util.math.Vec3d" in ported, ported)
        assertTrue("net.minecraft.util.math.RayTraceResult" in ported, ported)
        assertTrue("net.minecraft.world.biome.Biome" in ported, ported)
        assertTrue("net.minecraft.util.text.ITextComponent" in ported, ported)
        assertTrue("net.minecraft.client.renderer.BufferBuilder" in ported, ported)
        assertTrue("net.minecraft.block.SoundType" in ported, ported)
        assertTrue("net.minecraftforge.event.entity.living.LivingEntityUseItemEvent" in ported, ported)
        assertTrue("net.minecraftforge.common.model.TRSRTransformation" in ported, ported)
        assertFalse("BiomeGenBase" in ported, ported)
        assertFalse("MovingObjectPosition" in ported, ported)
        assertFalse("WorldRenderer" in ported, ported)
        assertFalse("PlayerUseItemEvent" in ported, ported)
    }

    @Test fun `leaves unrelated user symbols with identical simple names untouched`() {
        val sdkPair = buildSdkPair(sdkTempRoot.resolve("sdk-unrelated"))
        val modDir = temp.resolve("unrelated-mod").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        customPkg.resolve("BlockPos.java").writeText("package com.example.custom; public class BlockPos {}")
        customPkg.resolve("BiomeGenBase.java").writeText("package com.example.custom; public class BiomeGenBase {}")
        customPkg.resolve("WorldRenderer.java").writeText("package com.example.custom; public class WorldRenderer {}")
        customPkg.resolve("PlayerUseItemEvent.java").writeText("package com.example.custom; public class PlayerUseItemEvent {}")

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val useFile = usePkg.resolve("UnrelatedUser.java")
        useFile.writeText(
            """
            package com.example.use;

            import com.example.custom.BiomeGenBase;
            import com.example.custom.BlockPos;
            import com.example.custom.PlayerUseItemEvent;
            import com.example.custom.WorldRenderer;

            public class UnrelatedUser {
                public BlockPos pos;
                public BiomeGenBase biome;
                public WorldRenderer renderer;
                public PlayerUseItemEvent event;
            }
            """.trimIndent(),
        )

        val result = Forge189To1122TypedApiPass(sdkPair).apply(modDir)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val ported = useFile.readText()
        assertTrue("import com.example.custom.BlockPos;" in ported, ported)
        assertTrue("import com.example.custom.BiomeGenBase;" in ported, ported)
        assertTrue("import com.example.custom.WorldRenderer;" in ported, ported)
        assertTrue("import com.example.custom.PlayerUseItemEvent;" in ported, ported)
        assertFalse("net.minecraft.util.math.BlockPos" in ported, ported)
        assertFalse("BufferBuilder" in ported, ported)
        assertFalse("LivingEntityUseItemEvent" in ported, ported)
    }

    @Test fun `rejects migration cleanly when paired SDK jars are missing`() {
        val modDir = temp.resolve("missing-sdk-mod").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/missing").createDirectories()
        val file = pkg.resolve("Sample.java")
        val before = """
            package com.example.missing;
            import net.minecraft.util.BlockPos;
            public class Sample { public BlockPos pos; }
        """.trimIndent()
        file.writeText(before)

        val result = Forge189To1122TypedApiPass(null).apply(modDir)
        assertTrue(result.errors.isNotEmpty(), "Expected explicit error when SDK pair is absent")
        assertTrue(file.readText() == before)
    }

    private fun buildSdkPair(dir: Path): SdkPair {
        dir.createDirectories()
        val srcJar = compileStubJar(
            dir.resolve("src-1.8.9"),
            dir.resolve("forge-1.8.9.jar"),
            mapOf(
                "net/minecraft/block/Block.java" to "package net.minecraft.block; public class Block { public static class SoundType {} }",
                "net/minecraft/client/renderer/WorldRenderer.java" to "package net.minecraft.client.renderer; public class WorldRenderer {}",
                "net/minecraft/util/AxisAlignedBB.java" to "package net.minecraft.util; public class AxisAlignedBB {}",
                "net/minecraft/util/BlockPos.java" to "package net.minecraft.util; public class BlockPos {}",
                "net/minecraft/util/IChatComponent.java" to "package net.minecraft.util; public interface IChatComponent {}",
                "net/minecraft/util/MovingObjectPosition.java" to "package net.minecraft.util; public class MovingObjectPosition {}",
                "net/minecraft/util/Vec3.java" to "package net.minecraft.util; public class Vec3 {}",
                "net/minecraft/world/biome/BiomeGenBase.java" to "package net.minecraft.world.biome; public class BiomeGenBase {}",
                "net/minecraftforge/client/model/TRSRTransformation.java" to "package net.minecraftforge.client.model; public class TRSRTransformation {}",
                "net/minecraftforge/event/entity/player/PlayerUseItemEvent.java" to "package net.minecraftforge.event.entity.player; public class PlayerUseItemEvent {}",
            ),
        )
        val dstJar = compileStubJar(
            dir.resolve("dst-1.12.2"),
            dir.resolve("forge-1.12.2.jar"),
            mapOf(
                "net/minecraft/block/Block.java" to "package net.minecraft.block; public class Block {}",
                "net/minecraft/block/SoundType.java" to "package net.minecraft.block; public class SoundType {}",
                "net/minecraft/client/renderer/BufferBuilder.java" to "package net.minecraft.client.renderer; public class BufferBuilder {}",
                "net/minecraft/util/math/AxisAlignedBB.java" to "package net.minecraft.util.math; public class AxisAlignedBB {}",
                "net/minecraft/util/math/BlockPos.java" to "package net.minecraft.util.math; public class BlockPos {}",
                "net/minecraft/util/text/ITextComponent.java" to "package net.minecraft.util.text; public interface ITextComponent {}",
                "net/minecraft/util/math/RayTraceResult.java" to "package net.minecraft.util.math; public class RayTraceResult {}",
                "net/minecraft/util/math/Vec3d.java" to "package net.minecraft.util.math; public class Vec3d {}",
                "net/minecraft/world/biome/Biome.java" to "package net.minecraft.world.biome; public class Biome {}",
                "net/minecraftforge/common/model/TRSRTransformation.java" to "package net.minecraftforge.common.model; public class TRSRTransformation {}",
                "net/minecraftforge/event/entity/living/LivingEntityUseItemEvent.java" to "package net.minecraftforge.event.entity.living; public class LivingEntityUseItemEvent {}",
            ),
        )
        val lock = dir.resolve("sdk.json")
        lock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.8.9-to-forge-1.12.2",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.8.9"), PlatformCoordinate("forge", "1.12.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        return requireNotNull(SdkPair.resolve(lock, ctx))
    }

    private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>): Path {
        val classesDir = srcRoot.resolve("classes").createDirectories()
        val javaFiles = sources.map { (rel, body) ->
            val p = srcRoot.resolve("src/$rel")
            p.parent.createDirectories()
            p.writeText(body)
            p
        }
        val javac = ToolProvider.getSystemJavaCompiler()
        val fm = javac.getStandardFileManager(null, null, null)
        val ok = javac.getTask(null, fm, null, listOf("-d", classesDir.toString()), null, fm.getJavaFileObjectsFromPaths(javaFiles)).call()
        fm.close()
        assertTrue(ok, "Synthetic SDK stub compilation failed for $outJar")
        JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
            Files.walk(classesDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                    jar.putNextEntry(JarEntry(classesDir.relativize(cls).toString().replace('\\', '/')))
                    jar.write(Files.readAllBytes(cls))
                    jar.closeEntry()
                }
            }
        }
        return outJar
    }

    private fun sha256(path: Path): String =
        MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
            .joinToString("") { "%02x".format(it) }
}
