package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedFreshEntityItemPayloadPassTest {
    @TempDir lateinit var temp: Path

    @Test fun oneStockConstructorPayloadKeepsItsExactReferenceRead() {
        val text=sourceText("new EntityItem(Objects.requireNonNull(w),1.0,2.0,3.0,new ItemStack(Item.getByNameOrId(\"minecraft:bow\"),2,3)).getEntityItem()")
        val (root,file)=source(text,"closed")
        val pass=pass()
        assertEquals(1,pass.analyze(root).acceptedMatches.size)
        assertEquals(text,Files.readString(file))
        assertEquals(1,pass.apply(root).acceptedMatches.size)
        assertEquals(text.replace("getEntityItem()","getItem()"),Files.readString(file))
        assertEquals(0,pass.apply(root).changeCount)
    }

    @Test fun openReceiverZeroCountAndUnprovedItemRemainsHeld(){
        val invocations=listOf(
            "existing.getEntityItem()",
            "new EntityItem(Objects.requireNonNull(w),1.0,2.0,3.0,new ItemStack(Item.getByNameOrId(\"minecraft:bow\"),0,0)).getEntityItem()",
            "new EntityItem(Objects.requireNonNull(w),1.0,2.0,3.0,new ItemStack(unknown,1,0)).getEntityItem()"
        )
        for((i,expr) in invocations.withIndex()){
            val text=sourceText(expr)
            val (root,file)=source(text,"held-$i")
            val out=pass("profile-$i").apply(root)
            assertEquals(0,out.changeCount)
            assertTrue(out.refusals.isNotEmpty())
            assertEquals(text,Files.readString(file))
        }
    }

    private fun sourceText(invoke:String) = """
        import net.minecraft.entity.item.EntityItem;
        import net.minecraft.item.ItemStack;
        import net.minecraft.item.Item;
        import net.minecraft.world.WorldServer;
        import java.util.Objects;
        final class Host {ItemStack read(WorldServer w,EntityItem existing, Item unknown){return $invoke;}}
    """.trimIndent()

    private fun source(text:String,name:String):Pair<Path,Path>{
        val root=temp.resolve(name)
        val file=root.resolve("src/main/java/Host.java")
        Files.createDirectories(file.parent);Files.writeString(file,text)
        return root to file
    }

    private fun pass(filename:String="profile"):ForgeTypedFreshEntityItemPayloadPass{
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"Exact SDKs are required")
        val selector=temp.resolve(filename)
        Files.writeString(selector,"${ForgeTypedFreshEntityItemPayloadPass.profile}\n$old\n$target\n")
        return ForgeTypedFreshEntityItemPayloadPass(selector)
    }
}
