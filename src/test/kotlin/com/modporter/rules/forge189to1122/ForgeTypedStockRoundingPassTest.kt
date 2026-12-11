package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedStockRoundingPassTest {
    @TempDir lateinit var temp: Path

    @Test fun keepsFourExactPrimitiveDispatchesAndExpressions() {
        val p=pass()
        val original="""
            import net.minecraft.util.MathHelper;
            class Fixture {
                int grid(float f,double d){
                    return MathHelper.floor_float(f + 1F) + MathHelper.floor_double(d)
                        - MathHelper.ceiling_float_int(f) - MathHelper.ceiling_double_int(d);
                }
            }
        """.trimIndent()
        val f=source(original)
        val result=p.apply(project())
        assertEquals(4,result.acceptedMatches.size,result.toString())
        val after=original.replace("net.minecraft.util.MathHelper","net.minecraft.util.math.MathHelper")
            .replace(Regex("floor_(float|double)"),"floor").replace(Regex("ceiling_(float|double)_int"),"ceil")
        assertEquals(after,Files.readString(f))
        assertEquals(0,p.apply(project()).changeCount)
    }

    @Test fun implicitIntegralConversionAndUnknownOwnerUseStayUntouched() {
        val p=pass()
        for ((body,reason) in listOf(
            "int grid(int n){return MathHelper.ceiling_double_int(n);}" to "implicit conversion",
            "int grid(float n){return MathHelper.floor_float(n)+(int)MathHelper.sin(n);}" to "Other native MathHelper",
            "java.util.function.DoubleToIntFunction pick(){return MathHelper::floor_double;}" to "method reference"
        )) {
            val original="import net.minecraft.util.MathHelper; class Fixture { $body }"
            val f=source(original)
            val result=p.apply(project())
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.refusals.any { reason in it.reason },result.toString())
            assertEquals(original,Files.readString(f))
        }
    }

    @Test fun fullyQualifiedStockCallDoesNotAffectAuthorHomonym() {
        val p=pass()
        val original="""
            class Fixture {
                static class MathHelper { static int floor(double d){ return -1; } }
                int grid(double d){return net.minecraft.util.MathHelper.floor_double(d)+MathHelper.floor(d);}
            }
        """.trimIndent()
        val f=source(original)
        val result=p.apply(project())
        assertEquals(1,result.acceptedMatches.size,result.toString())
        assertEquals(original.replace("net.minecraft.util.MathHelper.floor_double","net.minecraft.util.math.MathHelper.floor"),
            Files.readString(f))
    }

    private fun project()=temp.resolve("project")
    private fun source(text: String): Path = project().resolve("src/main/java/Fixture.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }
    private fun pass(): ForgeTypedStockRoundingPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact old and independent staged target SDKs required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedStockRoundingPass.profile}\n$old\n$target\n")
        return ForgeTypedStockRoundingPass(selector)
    }
}
