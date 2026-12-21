package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeNamedBlockRegistryPassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeNamedBlockRegistryPass.TARGET_ENV)
    private val header="import net.minecraft.block.Block;\nclass Carrier {"
    private fun write(body:String):Pair<Path,String> {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        val raw=header+body+"}"
        return Files.writeString(f,raw) to raw
    }
    @Test fun preservesNullableExplicitNamespacedLookups() {
        assumeTrue(source!=null&&target!=null)
        val (file,raw)=write("""
            Block named(){return Block.getBlockFromName("minecraft:stone");}
            boolean optional(){Block b=Block.getBlockFromName("author_mod:optional_block");return b!=null;}
        """.trimIndent())
        val pass=Forge1122NativeNamedBlockRegistryPass(source,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(file))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(file)
        assertTrue(after.contains("lookupNamedBlock(\"author_mod:optional_block\")"))
        assertTrue(after.contains("BLOCKS.containsKey(key) ? net.minecraftforge.registries.ForgeRegistries.BLOCKS.getValue(key) : null"))
    }
    @Test fun numericMixedRuntimeTextAndInitializationStayHeld() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeNamedBlockRegistryPass(source,target,null)
        for(body in listOf(
            "Block f(){Block r=Block.getBlockFromName(\"minecraft:air\");return r==null?Block.getBlockFromName(\"1\"):r;}",
            "Block f(String s){return Block.getBlockFromName(s);}",
            "static final Block early=Block.getBlockFromName(\"minecraft:stone\");",
            "Block f(){return ((Block)null).getBlockFromName(\"minecraft:stone\");}",
            "Block f(){return Block.getBlockFromName(\"minecraft:Stone\");}"
        )){
            val (f,raw)=write(body)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun wrongAndAbsentAbiDoNotWrite() {
        val (f,raw)=write("Block f(){return Block.getBlockFromName(\"minecraft:stone\");}")
        assertTrue(Forge1122NativeNamedBlockRegistryPass(source,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeNamedBlockRegistryPass(source,source,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
