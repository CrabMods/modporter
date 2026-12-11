package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedMouseHitSidePassTest {
    @TempDir lateinit var temp: Path

    @Test fun guardedSideReadKeepsBothOriginalBranches(){
        val old=program("EnumFacing side=snapshot.sideHit; return side;")
        val (root,file)=source(old,"side")
        val pass=pass()
        assertEquals(1,pass.analyze(root).acceptedMatches.size)
        assertEquals(old,Files.readString(file))
        assertEquals(1,pass.apply(root).acceptedMatches.size)
        assertEquals(old.replace("net.minecraft.util.MovingObjectPosition","net.minecraft.util.math.RayTraceResult")
            .replace("MovingObjectPosition.MovingObjectType","RayTraceResult.Type")
            .replace("MovingObjectPosition snapshot","RayTraceResult snapshot"),Files.readString(file))
        assertEquals(0,pass.apply(root).changeCount)
    }

    @Test fun precedingWorkSideAssignmentAndSecondReadAreNotAccepted(){
        val bodies=listOf(
            "before(); return snapshot.sideHit;",
            "snapshot.sideHit=EnumFacing.UP; return snapshot.sideHit;",
            "EnumFacing side=snapshot.sideHit; return snapshot.sideHit;"
        )
        for((i,body) in bodies.withIndex()){
            val old=program(body)
            val (root,file)=source(old,"negative-$i")
            val out=pass("profile-$i").apply(root)
            assertEquals(0,out.changeCount)
            assertTrue(out.refusals.isNotEmpty())
            assertEquals(old,Files.readString(file))
        }
    }

    private fun program(body:String) = """
        import net.minecraft.client.Minecraft;
        import net.minecraft.util.EnumFacing;
        import net.minecraft.util.MovingObjectPosition;
        final class Caller {
            void before(){}
            EnumFacing find(Minecraft mc) {
                MovingObjectPosition snapshot = mc.objectMouseOver;
                if (snapshot!=null && snapshot.typeOfHit==MovingObjectPosition.MovingObjectType.BLOCK) {
                    $body
                }
                return null;
            }
        }
    """.trimIndent()

    private fun source(text:String,name:String):Pair<Path,Path>{
        val root=temp.resolve(name)
        val file=root.resolve("src/main/java/Caller.java")
        Files.createDirectories(file.parent);Files.writeString(file,text)
        return root to file
    }

    private fun pass(filename:String="profile"):ForgeTypedMouseHitSidePass{
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact SDKs are required")
        val selector=temp.resolve(filename)
        Files.writeString(selector,"${ForgeTypedMouseHitSidePass.profile}\n$old\n$target\n")
        return ForgeTypedMouseHitSidePass(selector)
    }
}
