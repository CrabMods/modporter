package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeByteBufStackBoundaryPassTest {
    @TempDir lateinit var temp: Path

    @Test fun recognizedNativeCuesHoldOnDefaultAnalyzeAndPortWithoutWriting() {
        val text="""
            import net.minecraftforge.fml.common.network.ByteBufUtils;
            import static net.minecraftforge.fml.common.network.ByteBufUtils.readItemStack;
            class Host {
                Object direct(io.netty.buffer.ByteBuf in){return ByteBufUtils.readItemStack(in);}
                Object staticImport(io.netty.buffer.ByteBuf in){return readItemStack(in);}
                void write(io.netty.buffer.ByteBuf out,net.minecraft.item.ItemStack s){
                    net.minecraftforge.fml.common.network.ByteBufUtils.writeItemStack(out,s);
                }
                java.util.function.Function<io.netty.buffer.ByteBuf,net.minecraft.item.ItemStack> ref(){
                    return ByteBufUtils::readItemStack;
                }
            }
        """.trimIndent()
        val (root,file)=source("native",text)
        val pass=ForgeByteBufStackBoundaryPass()
        assertEquals(4,pass.analyze(root).refusals.size)
        val result=pass.apply(root)
        assertEquals(4,result.refusals.size)
        assertEquals(0,result.changeCount)
        assertEquals(text,Files.readString(file))
    }

    @Test fun foreignSameNameAndUnrelatedTagCallsDoNotCreateNewHolds() {
        val cases=listOf("""
            import elsewhere.ByteBufUtils;
            class Host { Object p(Object b){return ByteBufUtils.readItemStack(b);} }
        ""","""
            import net.minecraftforge.fml.common.network.ByteBufUtils;
            class Host {
                static class Other { Object readItemStack(Object b){return b;} }
                Object p(Other ByteBufUtils,Object b){return ByteBufUtils.readItemStack(b);}
            }
        ""","""
            import net.minecraftforge.fml.common.network.ByteBufUtils;
            class Host { Object p(io.netty.buffer.ByteBuf b){return ByteBufUtils.readTag(b);} }
        """)
        for ((i,text) in cases.withIndex()) {
            val (root,file)=source("other-$i",text)
            val result=ForgeByteBufStackBoundaryPass().apply(root)
            assertEquals(0,result.refusals.size)
            assertEquals(0,result.changeCount)
            assertEquals(text,Files.readString(file))
        }
    }

    private fun source(name:String,text:String):Pair<Path,Path> {
        val root=temp.resolve(name)
        val file=root.resolve("src/main/java/Host.java")
        Files.createDirectories(file.parent)
        Files.writeString(file,text)
        return root to file
    }
}
