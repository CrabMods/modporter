package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedEntityDistancePassTest {
    @TempDir lateinit var temp: Path

    @Test fun keepsTheReceiverAndLiteralComparison() {
        val pass = pass()
        val old = """
            import net.minecraft.entity.Entity;
            import net.minecraft.entity.player.EntityPlayer;
            final class Host {
                Entity left(Entity a){return a;}
                boolean test(Entity a,EntityPlayer b){return left(a).getDistanceToEntity(b) < 2;}
            }
        """.trimIndent()
        val (root, file) = source(old)
        assertEquals(1, pass.analyze(root).acceptedMatches.size)
        assertEquals(old,Files.readString(file))
        assertEquals(1,pass.apply(root).acceptedMatches.size)
        assertEquals(old.replace("getDistanceToEntity","getDistance"),Files.readString(file))
        assertEquals(0,pass.apply(root).changeCount)
    }

    @Test fun acceptsExactSquaredDistancePrimitiveReturn() {
        val pass = pass()
        val old = """
            final class Host {
                double test(net.minecraft.entity.Entity a,net.minecraft.entity.Entity b){
                    return (a.getDistanceSqToEntity(b));
                }
            }
        """.trimIndent()
        val (root,file) = source(old)
        assertEquals(1,pass.apply(root).acceptedMatches.size)
        assertEquals(old.replace("getDistanceSqToEntity","getDistanceSq"),Files.readString(file))
    }

    @Test fun refusesTheAuthorsFutureVirtualSlot() {
        val pass = pass()
        val old = """
            import net.minecraft.entity.Entity;
            abstract class Host extends Entity {
                Host(){super(null);}
                public float getDistance(Entity other){ return -1f; }
                float test(Entity a,Entity b){ return a.getDistanceToEntity(b); }
            }
        """.trimIndent()
        val (root,file) = source(old)
        val result = pass.apply(root)
        assertEquals(0,result.changeCount)
        assertTrue(result.refusals.single().toString().contains("future distance slot"))
        assertEquals(old,Files.readString(file))
    }

    @Test fun doesNotRenameAThirdPartyMethodWithAnIdenticalSpelling() {
        val pass=pass()
        val old = """
            final class Host {
                float getDistanceToEntity(Host other){return 4;}
                float test(Host a,Host b){return a.getDistanceToEntity(b);}
            }
        """.trimIndent()
        val (root,file)=source(old)
        val result=pass.apply(root)
        assertEquals(0,result.changeCount)
        assertTrue(result.refusals.isEmpty())
        assertEquals(old,Files.readString(file))
    }

    private fun source(text:String):Pair<Path,Path> {
        val root=temp.resolve("scope")
        val file=root.resolve("src/main/java/Host.java")
        Files.createDirectories(file.parent)
        Files.writeString(file,text)
        return root to file
    }

    private fun pass():ForgeTypedEntityDistancePass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact SDKs are required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedEntityDistancePass.profile}\n$old\n$target\n")
        return ForgeTypedEntityDistancePass(selector)
    }
}
