package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeLegacyWorldRayClosurePassTest {
    @TempDir lateinit var root: Path

    @Test fun verifiedTypedNamespacesRetainCalculationAndChooseOnlyStockResultReads() {
        val a = fixture("sample.alpha", height = false)
        val b = fixture("external.beta", height = true)
        val plan = ForgeLegacyWorldRayClosurePass(true).plan(root)
        assertTrue(plan.result.errors.isEmpty())
        assertEquals(8, plan.edits.size)
        val targets = plan.edits.groupBy { it.first }
        assertTrue(targets.getValue(a).any { it.third.after.contains("LegacyWorldRayTrace.trace(") })
        assertTrue(targets.getValue(b).any { it.third.after.contains("LegacyWorldRayTrace.traceThenStockHeight(") })
        for ((p, edits) in targets) {
            val old = Files.readString(p)
            var rendered = old
            for ((_,at, change) in edits.sortedByDescending { it.second })
                rendered = rendered.replaceRange(at, at + change.before.length, change.after)
            assertTrue(rendered.contains("begin, end, false, false, true);"))
            assertTrue(rendered.contains("int distance=introduced;"))
            assertTrue(rendered.contains("return bp.getY();"))
            assertTrue(rendered.contains(if (p == b) "w.getHeight(hit.getBlockPos())" else "bp=hit.getBlockPos();"))
            assertEquals(old, Files.readString(p))
        }
    }

    @Test fun candidateRequiresDistinctVerifiedProfileAndExactSupportedFlags() {
        val p = fixture("sample.gamma", height = true)
        assertTrue(ForgeLegacyWorldRayClosurePass(false).plan(root).edits.isEmpty())
        assertTrue(Forge189LegacyRuntimePin.profileFor("com.modporter:forge1122-legacy-runtime:1.3.0")!!.ray.not())
        assertTrue(Forge189LegacyRuntimePin.profileFor(Forge189LegacyRuntimePin.rayCoordinate)!!.ray)
        val old = Files.readString(p)
        for (flags in listOf("true, false, true", "false, true, true", "false, false, false", "false, ignore, true")) {
            val changed = old.replace("false, false, true", flags)
            Files.writeString(p, changed)
            assertTrue(ForgeLegacyWorldRayClosurePass(true).plan(root).edits.isEmpty(), flags)
            assertEquals(changed, Files.readString(p))
        }
    }

    @Test fun unknownReceiverVectorOrResultEscapeStaysOriginal() {
        val p = fixture("elsewhere.delta", height = true)
        val old = Files.readString(p)
        for (next in listOf(old.replace("World w", "Foreign w"),
            old.replace("w.getHeight(hit.getBlockPos())", "external(hit.getBlockPos())"),
            old.replace("return bp.getY();", "escape(bp); return bp.getY();"),
            old.replace("return bp.getY();", "escape(hit); return bp.getY();"),
            old.replace("new Vec3d(player.posX", "external.new Vec3d(player.posX"))) {
            Files.writeString(p, next)
            assertTrue(ForgeLegacyWorldRayClosurePass(true).plan(root).edits.isEmpty(),next)
            assertEquals(next,Files.readString(p))
        }
        Files.writeString(p, old)
        Files.writeString(root.resolve("Competing.java"), "package net.minecraft.util; class MovingObjectPosition {}")
        assertTrue(ForgeLegacyWorldRayClosurePass(true).plan(root).edits.isEmpty())
        assertEquals(old, Files.readString(p))
    }

    private fun fixture(ns: String, height: Boolean): Path {
        val path = root.resolve(ns.replace('.', '/')).resolve("Route.java")
        Files.createDirectories(path.parent)
        val pos = if (height) "w.getHeight(hit.getBlockPos())" else "hit.getBlockPos()"
        return Files.writeString(path, """
            package $ns;
            import net.minecraft.world.World;
            import net.minecraft.entity.player.EntityPlayer;
            import net.minecraft.util.BlockPos;
            import net.minecraft.util.MovingObjectPosition;
            import net.minecraft.util.math.Vec3d;
            public class Route {
                public int route(World w, EntityPlayer player, int introduced) {
                    int distance=introduced;
                    Vec3d begin=new Vec3d(player.posX,player.posY+(double)player.getEyeHeight(),player.posZ);
                    Vec3d look=player.getLook(1.0F);
                    Vec3d end=begin.addVector(look.x*distance,look.y*distance,look.z*distance);
                    MovingObjectPosition hit=w.rayTraceBlocks(begin, end, false, false, true);
                    BlockPos bp=$pos;
                    return bp.getY();
                }
            }
        """.trimIndent().replace("\n", "\r\n") + "\r\n")
    }
}
