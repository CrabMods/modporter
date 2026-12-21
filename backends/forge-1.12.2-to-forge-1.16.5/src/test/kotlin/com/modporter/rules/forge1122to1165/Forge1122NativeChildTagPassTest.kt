package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeChildTagPassTest {
    @TempDir lateinit var tmp:Path
    private val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeChildTagPass.TARGET_ENV)
    private fun pins()=assumeTrue(old!=null&&target!=null)
    private val source="""
        package fixture;
        import net.minecraft.item.ItemStack;
        import net.minecraft.nbt.NBTTagCompound;
        public class TagReader {
         public static int read(ItemStack stack,String key) {
          NBTTagCompound root=stack.getTagCompound();
          if(root==null||root.getClass()!=NBTTagCompound.class)return -1;
          NBTTagCompound child=stack.getSubCompound(key);
          if(child==null||child.getClass()!=NBTTagCompound.class)return -1;
          return child.getInteger("charges");
         }
        }
    """.trimIndent()
    private fun put(root:Path,s:String):Path {
        val file=root.resolve("src/main/java/fixture/TagReader.java")
        Files.createDirectories(file.parent); Files.writeString(file,s);return file
    }

    @Test fun `native type class identity and existing null guards survive projection`() {
        pins()
        val file=put(tmp,source)
        val pass=Forge1122NativeChildTagPass(old,target,null)
        assertEquals(1,pass.analyze(tmp).changes.size)
        assertEquals(source,Files.readString(file))
        assertEquals(1,pass.apply(tmp).changes.size)
        assertEquals(source.replace("NBTTagCompound","CompoundNBT").replace("getTagCompound","getTag")
            .replace("getSubCompound","getChildTag").replace("getInteger","getInt"),Files.readString(file))
    }
    @Test fun `missing guards and mutation and target mismatch remain no writes`() {
        pins()
        val pass=Forge1122NativeChildTagPass(old,target,null)
        val denied=listOf(source.replace("||root.getClass()!=NBTTagCompound.class",""),
            source.replace("||child.getClass()!=NBTTagCompound.class",""),
            source.replace("return child.getInteger","child.setInteger(\"charges\",0); return child.getInteger"))
        denied.forEachIndexed { i,s ->
            val dir=tmp.resolve("case"+i);val file=put(dir,s)
            assertTrue(pass.apply(dir).changes.isEmpty());assertEquals(s,Files.readString(file))
        }
        val file=put(tmp,source)
        assertTrue(Forge1122NativeChildTagPass(old,old,null).apply(tmp).changes.isEmpty())
        assertTrue(Forge1122NativeChildTagPass(old,null,null).apply(tmp).changes.isEmpty())
        assertEquals(source,Files.readString(file))
    }
}
