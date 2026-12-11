package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeObjectHolderPassTest {
    @TempDir lateinit var root:Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get()=System.getenv(Forge1122NativeObjectHolderPass.TARGET_ENV)
    private val path get()=root.resolve("src/main/java/Carrier.java")
    private val source="""
        import net.minecraft.block.Block;
        import net.minecraft.util.SoundEvent;
        import net.minecraftforge.fml.common.registry.GameRegistry.ObjectHolder;
        final class Carrier {
            @ObjectHolder("native_fixture")
            public static class Refs {
                @ObjectHolder("relative") public static final Block RELATIVE=null;
                @ObjectHolder("native_fixture:absolute.event") public static final SoundEvent SOUND=null;
                public static final Block INFERRED_NAME=null;
            }
        }
    """.trimIndent()
    private fun put(text:String) {
        Files.createDirectories(path.parent);Files.writeString(path,text)
    }

    @Test fun preservesRelativeAbsoluteAndInferredKeysWithoutChangingInitializers() {
        assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank())
        put(source)
        val pass=Forge1122NativeObjectHolderPass(old,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(source,Files.readString(path))
        assertEquals(1,pass.apply(root).changes.size)
        assertEquals(source.replace("net.minecraftforge.fml.common.registry.GameRegistry.ObjectHolder",
            "net.minecraftforge.registries.ObjectHolder"),Files.readString(path))
    }

    @Test fun unknownOwnerDifferentNamespaceInitializedHolderAndMixedSlotDoNotWrite() {
        assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank())
        val pass=Forge1122NativeObjectHolderPass(old,target,null)
        val cases=listOf(
            source.replace("native_fixture:absolute.event","other_namespace:absolute.event"),
            source.replace("native_fixture","x"),
            source.replace("SOUND=null","SOUND=new SoundEvent(new net.minecraft.util.ResourceLocation(\"native_fixture:absolute.event\"))"),
            source.replace("public static final Block INFERRED_NAME","public static final net.minecraft.item.Item INFERRED_NAME"),
            source.replace("public static class Refs","static class Refs"),
            source.replace("INFERRED_NAME=null","RELATIVE_DUP=null").replace("public static final Block RELATIVE_DUP","@ObjectHolder(\"relative\") public static final Block RELATIVE_DUP"),
        )
        for(input in cases){
            put(input);assertTrue(pass.apply(root).changes.isEmpty());assertEquals(input,Files.readString(path))
        }
        put(source)
        assertTrue(Forge1122NativeObjectHolderPass(old,old,null).apply(root).changes.isEmpty())
        assertEquals(source,Files.readString(path))
    }
}
