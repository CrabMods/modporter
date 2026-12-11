package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedArmorInventoryIndexPassTest {
    @TempDir lateinit var temp: Path

    @Test fun bothIntUsagesRetainExactlyOneEvaluationPerOriginalRead() {
        val before="""
            import net.minecraft.item.ItemArmor;
            class Host {
                ItemArmor once() { return null; }
                int initializer() { int x=once().armorType; return x; }
                int addition() { return 5 + once().armorType; }
            }
        """.trimIndent()
        val (root,file)=source("native",before)
        val pass=pass()
        assertEquals(2,pass.analyze(root).acceptedMatches.size)
        assertEquals(before,Files.readString(file))
        assertEquals(2,pass.apply(root).acceptedMatches.size)
        val after=Files.readString(file)
        assertEquals(2,Regex("applyAsInt\\(once\\(\\)\\.armorType\\)").findAll(after).count())
        assertEquals(2,Regex("Type\\.ARMOR").findAll(after).count())
        assertEquals(0,pass.apply(root).changeCount)
    }

    @Test fun uncoveredOrNonNativeFieldsDoNotChange() {
        val unsupported="""
            import net.minecraft.item.ItemArmor;
            class Host { Object f(ItemArmor src) { return src.armorType; } }
        """.trimIndent()
        val (root,file)=source("held",unsupported)
        val result=pass().apply(root)
        assertEquals(0,result.changeCount)
        assertTrue(result.refusals.isNotEmpty())
        assertEquals(unsupported,Files.readString(file))
        val author="class Host { static class ItemArmor { int armorType; } int f(ItemArmor x){int a=x.armorType;return a;} }"
        val (other,authored)=source("unrelated",author)
        assertEquals(0,pass().apply(other).changeCount)
        assertEquals(author,Files.readString(authored))
    }

    private fun source(name:String,text:String):Pair<Path,Path> {
        val root=temp.resolve(name)
        val file=root.resolve("src/main/java/Host.java")
        Files.createDirectories(file.parent)
        Files.writeString(file,text)
        return root to file
    }

    private fun pass():ForgeTypedArmorInventoryIndexPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact named SDKs required")
        val selector=temp.resolve("selector")
        Files.writeString(selector,"${ForgeTypedArmorInventoryIndexPass.profile}\n$old\n$target\n")
        return ForgeTypedArmorInventoryIndexPass(selector)
    }
}
