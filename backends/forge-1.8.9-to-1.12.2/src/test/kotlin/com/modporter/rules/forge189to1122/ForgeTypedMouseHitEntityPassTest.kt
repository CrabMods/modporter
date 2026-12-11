package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedMouseHitEntityPassTest {
    @TempDir lateinit var temp: Path

    @Test fun migratesClosedNativeEntityIdentityAndCheckedInstanceof() {
        val pass=pass()
        for ((i,expr) in listOf("hit.entityHit == entity","hit.entityHit != null",
                                 "hit.entityHit instanceof EntityLivingBase").withIndex()) {
            val root=temp.resolve("valid-$i")
            val text=program("return hit != null && $expr;")
            val source=put(root,text)
            assertEquals(1,pass.analyze(root).acceptedMatches.size)
            assertEquals(text,Files.readString(source))
            assertEquals(1,pass.apply(root).acceptedMatches.size)
            val expected=text.replace("net.minecraft.util.MovingObjectPosition","net.minecraft.util.math.RayTraceResult")
                .replace("MovingObjectPosition","RayTraceResult")
            assertEquals(expected,Files.readString(source))
            assertEquals(0,pass.apply(root).changeCount)
        }
    }

    @Test fun leavesAliasObservableReceiverMutationAndOpenComparisonUntouched() {
        val pass=pass()
        val cases=listOf(
            "Object alias=hit; return hit!=null && hit.entityHit==entity;",
            "hit=null; return hit!=null && hit.entityHit==entity;",
            "return hit!=null && hit.entityHit==observe(entity);",
            "return hit!=null && hit.entityHit instanceof Object;",
            "if(hit!=null && hit.entityHit==entity){ return hit.entityHit!=null; } return false;"
        )
        for((i,body) in cases.withIndex()){
            val root=temp.resolve("held-$i")
            val text=program(body)
            val source=put(root,text)
            val result=pass.apply(root)
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.refusals.isNotEmpty(),result.toString())
            assertEquals(text,Files.readString(source))
        }
    }

    private fun put(root:Path,text:String)=root.resolve("src/main/java/Host.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }

    private fun pass():ForgeTypedMouseHitEntityPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact Forge compilers are required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedMouseHitEntityPass.profile}\n$old\n$target\n")
        return ForgeTypedMouseHitEntityPass(selector)
    }

    private fun program(body:String)="""
        import net.minecraft.client.Minecraft;
        import net.minecraft.util.MovingObjectPosition;
        import net.minecraft.entity.Entity;
        import net.minecraft.entity.EntityLivingBase;
        final class Host {
            Entity observe(Entity e){return e;}
            boolean detect(Minecraft mc,Entity entity) {
                MovingObjectPosition hit=mc.objectMouseOver;
                $body
            }
        }
    """.trimIndent()
}
