package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedFreshNormalizedVectorPassTest {
    @TempDir lateinit var temp: Path

    @Test fun checksFreshNativeVectorAndEveryClosedScalarRead() {
        val pass=profile()
        val root=temp.resolve("project")
        val original=program("""
            double next(double x){return x;}
            double normalized(double x,double y,double z) {
                Vec3 v=new Vec3(next(x),next(y),next(z)).normalize();
                return (v).xCoord - v.yCoord + v.zCoord;
            }
        """.trimIndent())
        val file=put(root,original)
        val analyzed=pass.analyze(root)
        assertEquals(1,analyzed.acceptedMatches.size,analyzed.toString())
        assertEquals(original,Files.readString(file))
        val result=pass.apply(root)
        assertEquals(1,result.acceptedMatches.size,result.toString())
        val expected=original.replace("net.minecraft.util.Vec3","net.minecraft.util.math.Vec3d")
            .replace("Vec3 v","Vec3d v").replace("new Vec3(","new Vec3d(")
            .replace(".xCoord",".x").replace(".yCoord",".y").replace(".zCoord",".z")
        assertEquals(expected,Files.readString(file))
        assertEquals(0,pass.apply(root).changeCount)
    }

    @Test fun refusesNativeZeroIdentityAndObjectEscape() {
        val pass=profile()
        val cases=listOf(
            "boolean identity(){return new Vec3(0,0,0).normalize()==new Vec3(0,0,0).normalize();}" to "expose identity",
            "Object escape(){ Vec3 v=new Vec3(1,2,3).normalize(); return v; }" to "identity, reassignment or anonymous capture",
            "java.util.function.DoubleSupplier capture(){ Vec3 v=new Vec3(1,2,3).normalize(); return ()->v.xCoord; }" to "anonymous capture"
        )
        cases.forEachIndexed { i,(body,reason) ->
            val root=temp.resolve("refuse-$i")
            val before=program(body)
            val file=put(root,before)
            val result=pass.apply(root)
            assertEquals(0,result.changeCount)
            assertTrue(result.refusals.any { reason in it.reason },result.toString())
            assertEquals(before,Files.readString(file))
        }
    }

    @Test fun refusesOpenVirtualReceiverWithoutPerturbingExistingLocals() {
        val pass=profile()
        val root=temp.resolve("open")
        val original=program("double unsafe(Vec3 possiblyAuthored){ Vec3 v=possiblyAuthored.normalize(); return v.xCoord; }")
        val file=put(root,original)
        val result=pass.apply(root)
        assertTrue(result.refusals.any { "fresh stock" in it.reason },result.toString())
        assertEquals(original,Files.readString(file))
    }

    private fun profile(): ForgeTypedFreshNormalizedVectorPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank(),"both pinned named Forge SDKs are required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedFreshNormalizedVectorPass.profile}\n$old\n$target\n")
        return ForgeTypedFreshNormalizedVectorPass(selector)
    }

    private fun program(body:String)="""
        package verify;
        import net.minecraft.util.Vec3;
        final class Host {
            $body
        }
    """.trimIndent()
    private fun put(root:Path,source:String)=root.resolve("src/main/java/Host.java").also {
        Files.createDirectories(it.parent);Files.writeString(it,source)
    }
}
