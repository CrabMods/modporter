package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1122NbtFloatingDefaultSafetyTest {
    @TempDir lateinit var root:Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private fun write(code:String): Pair<Path,String> {
        val file=root.resolve("src/main/java/Carrier.java")
        val text="import net.minecraft.nbt.NBTTagCompound;\nclass Carrier { $code }\n"
        Files.createDirectories(file.parent)
        Files.writeString(file,text)
        return file to text
    }

    @Test fun floatingNativeSetterRefusesTheEntireMixedScalarFile() {
        assumeTrue(!old.isNullOrBlank())
        val pass=Forge1122NbtCompoundPass(sdk=old,targetAbi=null)
        for ((method,value) in listOf("setFloat" to "-0.0F","setDouble" to "-0.0D","setFloat" to "f","setDouble" to "d")) {
            val (file,before)=write("""
                void run(float f,double d) {
                    NBTTagCompound nbt=new NBTTagCompound();
                    nbt.setInteger("unchanged",1);
                    nbt.$method("rotation",$value);
                }
            """.trimIndent())
            val result=pass.apply(root)
            assertTrue(result.changes.isEmpty())
            assertTrue(result.skipped.any { it.contains("native floating NBT setter held") })
            assertEquals(before,Files.readString(file))
        }
    }

    @Test fun identicalAuthorSpellingDoesNotSuppressTheValidIntegralOutput() {
        assumeTrue(!old.isNullOrBlank())
        val (file,_)=write("""
            void setFloat(String k,float f) {}
            static class Author {void setDouble(String k,double d) {}}
            void run(Author author) {
                setFloat("f",-0.0F);
                author.setDouble("d",-0.0D);
                NBTTagCompound nbt=new NBTTagCompound();
                nbt.setInteger("x",1);
            }
        """.trimIndent())
        val result=Forge1122NbtCompoundPass(sdk=old,targetAbi=null).apply(root)
        assertFalse(result.skipped.any { it.contains("native floating NBT setter held") })
        val text=Files.readString(file)
        assertTrue("""nbt.putInt("x",1)""" in text)
        assertTrue("""setFloat("f",-0.0F)""" in text)
        assertTrue("""author.setDouble("d",-0.0D)""" in text)
    }
}
