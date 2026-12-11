package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedMouseHitKindPassTest {
    @TempDir lateinit var temp: Path

    @Test fun importedMinecraftSnapshotKeepsOriginalConditionalReadOrder() {
        val (pass, root) = fixture()
        val input = """
            package alpha;
            import net.minecraft.client.Minecraft;
            import net.minecraft.util.MovingObjectPosition;
            final class Sample {
                boolean check(Minecraft mc){
                    MovingObjectPosition mouseOver=mc.objectMouseOver;
                    boolean marker=true;
                    if (mouseOver != null && mouseOver.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK) return marker;
                    return false;
                }
            }
        """.trimIndent()
        val source=write(root,input)
        val result=pass.apply(root)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(1,result.acceptedMatches.size,result.toString())
        assertEquals(input.replace("net.minecraft.util.MovingObjectPosition","net.minecraft.util.math.RayTraceResult")
            .replace("MovingObjectPosition.MovingObjectType","RayTraceResult.Type").replace("MovingObjectPosition mouse","RayTraceResult mouse"),
            Files.readString(source))
        assertEquals(0,pass.apply(root).changeCount)
    }

    @Test fun fullyQualifiedSourceIgnoresAuthorHomonym() {
        val (pass, root) = fixture()
        val input = """
            package beta;
            final class Sample {
                static class MovingObjectPosition{}
                Object own(){return new MovingObjectPosition();}
                boolean check(net.minecraft.client.Minecraft mc){
                    final net.minecraft.util.MovingObjectPosition result=mc.objectMouseOver;
                    return result != null && result.typeOfHit == net.minecraft.util.MovingObjectPosition.MovingObjectType.BLOCK;
                }
            }
        """.trimIndent()
        val source=write(root,input)
        val result=pass.apply(root)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(1,result.acceptedMatches.size,result.toString())
        assertEquals(input.replace("net.minecraft.util.MovingObjectPosition.MovingObjectType","net.minecraft.util.math.RayTraceResult.Type")
            .replace("net.minecraft.util.MovingObjectPosition result","net.minecraft.util.math.RayTraceResult result"),
            Files.readString(source))
    }

    @Test fun refusesNominalAliasStoresAndNonBlockTypes() {
        val (pass, root) = fixture()
        val head="package gamma; import net.minecraft.client.Minecraft; import net.minecraft.util.MovingObjectPosition; final class Sample { "
        val guard="hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK"
        for ((body,reason) in listOf(
            "boolean check(Minecraft mc){MovingObjectPosition hit=mc.objectMouseOver; if($guard){Object leak=hit;return true;} return false;}" to "aliased",
            "boolean check(Minecraft mc){MovingObjectPosition hit=mc.objectMouseOver; if($guard){mc.objectMouseOver=null;return true;} return false;}" to "field write",
            "boolean check(Minecraft mc){MovingObjectPosition hit=mc.objectMouseOver; return hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.ENTITY;}" to "stock BLOCK"
        )) {
            val input=head+body+" }"
            val source=write(root,input)
            val result=pass.apply(root)
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.refusals.any{reason in it.reason},result.toString())
            assertEquals(input,Files.readString(source))
        }
    }

    private fun write(root: Path, input: String): Path = root.resolve("src/main/java/Sample.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,input)
    }

    private fun fixture(): Pair<ForgeTypedMouseHitKindPass,Path> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact old SDK and independent staged authority required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedMouseHitKindPass.profile}\n$old\n$target\n")
        return ForgeTypedMouseHitKindPass(selector) to temp.resolve("project").toAbsolutePath()
    }
}
