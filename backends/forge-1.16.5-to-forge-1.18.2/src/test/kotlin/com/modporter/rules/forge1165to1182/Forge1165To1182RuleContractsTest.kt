package com.modporter.rules.forge1165to1182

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

class Forge1165To1182RuleContractsTest {
    companion object {
        // Forge1165SdkContext holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-f1165-contracts-sdk-").also { it.toFile().deleteOnExit() }
    }

    @TempDir lateinit var temp: Path

    @Test fun `rewrites reviewed 1_16_5 to 1_18_2 type contracts with paired synthetic SDK`() {
        val sdkPair = buildSdkPair(sdkTempRoot.resolve("sdk-match"))
        val modDir = temp.resolve("match-mod").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/contract").createDirectories()
        val sample = pkg.resolve("ContractTypes.java")
        sample.writeText(
            """
            package com.example.contract;

            import com.mojang.blaze3d.matrix.MatrixStack;
            import com.mojang.blaze3d.vertex.IVertexBuilder;
            import net.minecraft.inventory.container.Container;
            import net.minecraft.nbt.CompoundNBT;
            import net.minecraft.nbt.ListNBT;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.Direction;
            import net.minecraft.util.Hand;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.util.text.ITextComponent;
            import net.minecraft.world.World;
            import net.minecraft.world.server.ServerWorld;

            public class ContractTypes {
                public World world;
                public ServerWorld serverWorld;
                public TileEntity tile;
                public BlockPos pos;
                public CompoundNBT tag;
                public ListNBT list;
                public ITextComponent text;
                public Container menu;
                public MatrixStack pose;
                public IVertexBuilder consumer;
                public Direction dir;
                public Hand hand;
            }
            """.trimIndent(),
        )

        val ctx = Forge1165SdkContext(sdkPair)
        val result = Forge1165To1182TypedApiPass(ctx).apply(modDir)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val ported = sample.readText()
        assertTrue("import net.minecraft.world.level.Level;" in ported, ported)
        assertTrue("import net.minecraft.server.level.ServerLevel;" in ported, ported)
        assertTrue("import net.minecraft.world.level.block.entity.BlockEntity;" in ported, ported)
        assertTrue("import net.minecraft.core.BlockPos;" in ported, ported)
        assertTrue("import net.minecraft.nbt.CompoundTag;" in ported, ported)
        assertTrue("import net.minecraft.nbt.ListTag;" in ported, ported)
        assertTrue("import net.minecraft.network.chat.Component;" in ported, ported)
        assertTrue("import net.minecraft.world.inventory.AbstractContainerMenu;" in ported, ported)
        assertTrue("import com.mojang.blaze3d.vertex.PoseStack;" in ported, ported)
        assertTrue("import com.mojang.blaze3d.vertex.VertexConsumer;" in ported, ported)
        assertTrue("import net.minecraft.core.Direction;" in ported, ported)
        assertTrue("import net.minecraft.world.InteractionHand;" in ported, ported)
        assertFalse("CompoundNBT" in ported, ported)
        assertFalse("TileEntity" in ported, ported)
        assertFalse("ITextComponent" in ported, ported)
        assertFalse("MatrixStack" in ported, ported)

        val validation = Forge1165To1182FmlValidationPass(ctx).analyze(modDir)
        assertTrue(validation.errors.isEmpty(), "Unexpected validation errors: ${validation.errors}")
    }

    @Test fun `leaves unrelated user symbols untouched and rejects surviving stale 1_16_5 imports`() {
        val sdkPair = buildSdkPair(sdkTempRoot.resolve("sdk-neg"))
        val modDir = temp.resolve("unrelated-mod").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        customPkg.resolve("CompoundNBT.java").writeText("package com.example.custom; public class CompoundNBT {}")
        customPkg.resolve("TileEntity.java").writeText("package com.example.custom; public class TileEntity {}")
        customPkg.resolve("World.java").writeText("package com.example.custom; public class World {}")
        customPkg.resolve("MatrixStack.java").writeText("package com.example.custom; public class MatrixStack {}")

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val useFile = usePkg.resolve("UnrelatedUser.java")
        useFile.writeText(
            """
            package com.example.use;

            import com.example.custom.CompoundNBT;
            import com.example.custom.MatrixStack;
            import com.example.custom.TileEntity;
            import com.example.custom.World;

            public class UnrelatedUser {
                public CompoundNBT tag;
                public TileEntity tile;
                public World world;
                public MatrixStack stack;
            }
            """.trimIndent(),
        )

        val ctx = Forge1165SdkContext(sdkPair)
        val result = Forge1165To1182TypedApiPass(ctx).apply(modDir)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val ported = useFile.readText()
        assertTrue("import com.example.custom.CompoundNBT;" in ported, ported)
        assertTrue("import com.example.custom.TileEntity;" in ported, ported)
        assertTrue("import com.example.custom.World;" in ported, ported)
        assertTrue("import com.example.custom.MatrixStack;" in ported, ported)
        assertFalse("CompoundTag" in ported, ported)
        assertFalse("BlockEntity" in ported, ported)
        assertFalse("PoseStack" in ported, ported)

        // Validation pass must explicitly flag unmigrated stale 1.16.5 imports
        val staleDir = temp.resolve("stale-mod").createDirectories()
        val stalePkg = staleDir.resolve("src/main/java/com/example/stale").createDirectories()
        stalePkg.resolve("Stale.java").writeText(
            """
            package com.example.stale;
            import net.minecraft.nbt.CompoundNBT;
            import net.minecraft.world.World;
            public class Stale {}
            """.trimIndent(),
        )
        val valRes = Forge1165To1182FmlValidationPass(ctx).analyze(staleDir)
        assertTrue(valRes.errors.any { "CompoundNBT" in it }, valRes.errors.toString())
        assertTrue(valRes.errors.any { "net.minecraft.world.World" in it }, valRes.errors.toString())
    }

    private fun buildSdkPair(dir: Path): SdkPair {
        dir.createDirectories()
        val srcJar = compileStubJar(
            dir.resolve("src-1.16.5"),
            dir.resolve("forge-1.16.5.jar"),
            mapOf(
                "com/mojang/blaze3d/matrix/MatrixStack.java" to "package com.mojang.blaze3d.matrix; public class MatrixStack {}",
                "com/mojang/blaze3d/vertex/IVertexBuilder.java" to "package com.mojang.blaze3d.vertex; public interface IVertexBuilder {}",
                "net/minecraft/inventory/container/Container.java" to "package net.minecraft.inventory.container; public abstract class Container {}",
                "net/minecraft/nbt/CompoundNBT.java" to "package net.minecraft.nbt; public class CompoundNBT {}",
                "net/minecraft/nbt/ListNBT.java" to "package net.minecraft.nbt; public class ListNBT {}",
                "net/minecraft/tileentity/TileEntity.java" to "package net.minecraft.tileentity; public class TileEntity {}",
                "net/minecraft/util/Direction.java" to "package net.minecraft.util; public enum Direction { NORTH }",
                "net/minecraft/util/Hand.java" to "package net.minecraft.util; public enum Hand { MAIN_HAND }",
                "net/minecraft/util/math/BlockPos.java" to "package net.minecraft.util.math; public class BlockPos {}",
                "net/minecraft/util/text/ITextComponent.java" to "package net.minecraft.util.text; public interface ITextComponent {}",
                "net/minecraft/world/World.java" to "package net.minecraft.world; public class World {}",
                "net/minecraft/world/server/ServerWorld.java" to "package net.minecraft.world.server; public class ServerWorld extends net.minecraft.world.World {}",
            ),
        )
        val dstJar = compileStubJar(
            dir.resolve("dst-1.18.2"),
            dir.resolve("forge-1.18.2.jar"),
            mapOf(
                "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
                "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}",
                "net/minecraft/world/inventory/AbstractContainerMenu.java" to "package net.minecraft.world.inventory; public abstract class AbstractContainerMenu {}",
                "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag {}",
                "net/minecraft/nbt/ListTag.java" to "package net.minecraft.nbt; public class ListTag {}",
                "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity {}",
                "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { NORTH }",
                "net/minecraft/world/InteractionHand.java" to "package net.minecraft.world; public enum InteractionHand { MAIN_HAND }",
                "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
                "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component {}",
                "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
                "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {}",
            ),
        )
        val lock = dir.resolve("sdk.json")
        lock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.16.5-to-forge-1.18.2",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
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
