package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ForgeDirectBlockPathHooksTest {
    @TempDir
    lateinit var root: Path

    private val file = "src/main/java/orchard/OrchardPathBlock.java"
    private val original = """
        package orchard;

        import javax.annotation.Nullable;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.entity.Mob;
        import net.minecraft.world.level.BlockGetter;
        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.block.state.BlockState;
        import net.minecraft.world.level.pathfinder.BlockPathTypes;

        public final class OrchardPathBlock extends Block {
            public OrchardPathBlock(Block.Properties properties) {
                super(properties);
            }

            @Override
            @Nullable
            public BlockPathTypes getAiPathNodeType(BlockState state, BlockGetter level, BlockPos pos, @Nullable Mob visitor) {
                if (visitor == null) {
                    return BlockPathTypes.BLOCKED;
                }
                return super.getAiPathNodeType(state, level, pos, visitor);
            }
        }
    """.trimIndent() + "\n"

    @Test
    fun ordinaryKeepsTheRawNullBranchAndTheIdenticalDefaultFallbackArguments() {
        val p = put(file, original)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(2, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(original, Files.readString(p))
        val b = MigrationEngine.run(root, context(), options, dryRun = false)
        assertEquals(listOf(2, 0, 0), listOf(b.totalChanges, b.totalSkipped, b.totalErrors))
        assertEquals(after(original), Files.readString(p))
    }

    @Test
    fun movesAPureClosedNativeOverrideWithoutInventingASupercall() {
        val start = original.indexOf("        if (visitor == null)")
        val end = original.indexOf("    }\n}", start)
        val before = original.replaceRange(start, end, "        return visitor == null ? BlockPathTypes.BLOCKED : null;\n")
        val p = put(file, before)
        val pass = configured()
        val a = pass.analyze(root)
        assertEquals(1, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(before, Files.readString(p))
        assertEquals(a.changes, pass.apply(root).changes)
        assertEquals(after(before), Files.readString(p))
    }

    @Test
    fun keepsANonWitnessedDefaultFallbackArgument() = hold(original.replace(
        "super.getAiPathNodeType(state, level, pos, visitor)",
        "super.getAiPathNodeType(state, level, pos.above(), visitor)"
    ))

    @Test
    fun keepsACompetingModernDeclaration() = hold(original.dropLast(2) + """
        |    public BlockPathTypes getBlockPathType(BlockState state, BlockGetter level, BlockPos pos, @Nullable Mob visitor) {
        |        return BlockPathTypes.OPEN;
        |    }
        |}
        |""".trimMargin())

    @Test
    fun keepsAnAuthoredBaseRatherThanGuessingItsDispatch() {
        val peer = """
            package orchard;
            import net.minecraft.world.level.block.Block;
            public class TerrainBlock extends Block {
                protected TerrainBlock(Block.Properties properties) { super(properties); }
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/orchard/TerrainBlock.java", peer)
        hold(original.replace("extends Block {", "extends TerrainBlock {"))
        assertEquals(peer, Files.readString(f))
    }

    @Test
    fun keepsADirectLegacyCallInAnotherUnit() = checkPeer(
        "public static BlockPathTypes read(OrchardPathBlock b, BlockState s, BlockGetter l, BlockPos p, Mob m) { return b.getAiPathNodeType(s,l,p,m); }"
    )

    @Test
    fun keepsALegacyReferenceInAnotherUnit() = checkPeer(
        "@FunctionalInterface interface Reader { BlockPathTypes read(BlockState s, BlockGetter l, BlockPos p, Mob m); }\n" +
            "    public static Reader select(OrchardPathBlock b) { return b::getAiPathNodeType; }"
    )

    @Test
    fun doesNotTreatTheSeparateLegacyTwoArgStateCallAsTheOwnedHook() = checkPeer(
        "public static BlockPathTypes read(BlockState s, BlockGetter l, BlockPos p) { return s.getBlockPathType(l,p); }"
    )

    @Test
    fun keepsAProvedSeparateThreeArgBlockStateCallUnchanged() {
        val value = peer("public static BlockPathTypes read(BlockState s, BlockGetter l, BlockPos p, Mob m) { return s.getBlockPathType(l,p,m); }")
        val f = put("src/main/java/orchard/PathInspection.java", value)
        val item = put(file, original)
        val pass = configured()
        val a = pass.analyze(root)
        assertEquals(2, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(original, Files.readString(item))
        assertEquals(a.changes, pass.apply(root).changes)
        assertEquals(value, Files.readString(f))
        assertEquals(after(original), Files.readString(item))
    }

    @Test
    fun refusesAnAuthoredExactStockParameterType() {
        val authored = "package net.minecraft.world.entity;\npublic class Mob {}\n"
        val f = put("src/generated/java/net/minecraft/world/entity/Mob.java", authored)
        hold(original)
        assertEquals(authored, Files.readString(f))
    }

    @Test
    fun ordinarySelectorDoesNotOperateUnderAnEvidenceClaimOrSideRoute() {
        assertNotNull(ForgeDirectBlockPathHooks.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeDirectBlockPathHooks.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeDirectBlockPathHooks.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun peer(body: String) = """
        package orchard;

        import net.minecraft.core.BlockPos;
        import net.minecraft.world.entity.Mob;
        import net.minecraft.world.level.BlockGetter;
        import net.minecraft.world.level.block.state.BlockState;
        import net.minecraft.world.level.pathfinder.BlockPathTypes;

        public final class PathInspection {
            $body
        }
    """.trimIndent() + "\n"

    private fun checkPeer(body: String) {
        val text = peer(body)
        val source = put("src/main/java/orchard/PathInspection.java", text)
        hold(original)
        assertEquals(text, Files.readString(source))
    }

    private fun after(text: String) = text.replace("getAiPathNodeType", "getBlockPathType")

    private fun hold(before: String) {
        val f = put(file, before)
        val p = configured()
        val a = p.analyze(root)
        val b = p.apply(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$file: unproved direct native block path override; declaration left unchanged"), a.skipped)
        assertEquals(a.changes, b.changes)
        assertEquals(a.skipped, b.skipped)
        assertEquals(a.errors, b.errors)
        assertEquals(before, Files.readString(f))
    }

    private fun configured() = assertNotNull(ForgeDirectBlockPathHooks.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
