package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedNbtPredicatePassTest {
    @TempDir lateinit var temp: Path

    @Test fun orderedPredicateKeepsArbitraryOperandEvaluation() {
        val pass=pass()
        val original=program("NBTUtil.func_181123_a(side(a),side(b),false)")
        val f=src(original)
        val result=pass.apply(project())
        assertEquals(1,result.acceptedMatches.size,result.toString())
        assertEquals(original.replace("func_181123_a","areNBTEquals"),Files.readString(f))
        assertEquals(0,pass.apply(project()).changeCount)
    }

    @Test fun emptyStockOperandsAndNullCannotReachAnOpenList() {
        val pass=pass()
        val original=program("net.minecraft.nbt.NBTUtil.func_181123_a(new NBTTagCompound(),a,true) || "+
            "NBTUtil.func_181123_a(b,new NBTTagList(),true) || NBTUtil.func_181123_a(a,null,true)")
        val f=src(original)
        val result=pass.apply(project())
        assertEquals(3,result.acceptedMatches.size,result.toString())
        assertEquals(original.replace("func_181123_a","areNBTEquals"),Files.readString(f))
    }

    @Test fun preservesUnprovedUnorderedAndAnonymousListPredicates() {
        val pass=pass()
        for (expr in listOf("NBTUtil.func_181123_a(a,b,true)",
            "NBTUtil.func_181123_a(new NBTTagList(){ @Override public boolean hasNoTags(){return true;} },b,true)")) {
            val original=program(expr)
            val f=src(original)
            val result=pass.apply(project())
            assertEquals(0,result.changeCount,result.toString())
            assertTrue(result.refusals.any { "custom-list emptiness dispatch" in it.reason },result.toString())
            assertEquals(original,Files.readString(f))
        }
    }

    private fun program(expr: String) = """
        package specimen;
        import net.minecraft.nbt.*;
        class Sample {
            NBTBase side(NBTBase n){return n;}
            boolean match(NBTBase a,NBTBase b){return $expr;}
        }
    """.trimIndent()

    private fun project()=temp.resolve("project")
    private fun src(text:String): Path=project().resolve("src/main/java/Sample.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text)
    }
    private fun pass(): ForgeTypedNbtPredicatePass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact old and staged target compiler authority required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedNbtPredicatePass.profile}\n$old\n$target\n")
        return ForgeTypedNbtPredicatePass(selector)
    }
}
