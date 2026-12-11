package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedStockAbsPassTest {
    @TempDir lateinit var temp: Path

    @Test fun bothDescriptorsAndNestedCosineStayExact() {
        val old = """
            import net.minecraft.util.MathHelper;
            class Probe {
                static float f(float x) { return MathHelper.abs(MathHelper.cos(x / 4) * 0.1F); }
                static int i(int x) { return MathHelper.abs_int(x); }
            }
        """.trimIndent()
        val (root,file)=source("positive",old)
        val rule=pass("positive")
        assertEquals(3,rule.analyze(root).acceptedMatches.size)
        assertEquals(old,Files.readString(file))
        assertEquals(3,rule.apply(root).acceptedMatches.size)
        assertEquals(old.replace("net.minecraft.util.MathHelper","net.minecraft.util.math.MathHelper")
            .replace("MathHelper.abs_int(x)","MathHelper.abs(x)"),Files.readString(file))
        assertEquals(0,rule.apply(root).changeCount)
    }

    @Test fun wideningToOldFloatWouldBindDifferentTargetOverload() {
        val old = """
            import net.minecraft.util.MathHelper;
            class Probe { float f(int i){ return MathHelper.abs(i); } }
        """.trimIndent()
        val (root,file)=source("overload",old)
        val result=pass("overload").apply(root)
        assertEquals(0,result.changeCount)
        assertTrue(result.refusals.isNotEmpty())
        assertEquals(old,Files.readString(file))
    }

    private fun source(name:String,text:String):Pair<Path,Path> {
        val root=temp.resolve(name)
        val file=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(file.parent)
        Files.writeString(file,text)
        return root to file
    }

    private fun pass(name:String):ForgeTypedStockAbsPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact SDKs are required")
        val profile=temp.resolve("$name.profile")
        Files.writeString(profile,"${ForgeTypedStockAbsPass.profile}\n$old\n$target\n")
        return ForgeTypedStockAbsPass(profile)
    }
}
