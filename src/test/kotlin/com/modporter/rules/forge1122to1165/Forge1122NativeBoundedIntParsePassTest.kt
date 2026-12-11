package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativeBoundedIntParsePassTest {
    @TempDir lateinit var root: Path
    private val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeBoundedIntParsePass.TARGET_ENV)
    private val header="import net.minecraft.util.math.MathHelper;\n"
    private fun pins()=assumeTrue(old!=null && target!=null)
    private fun put(raw:String):Path {
        val file=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(file.parent)
        return Files.writeString(file,raw)
    }

    @Test fun exactThreeArgRuleLeavesTwoArgNativeAlone() {
        pins()
        val raw=header+"class Carrier { int a(String s){return MathHelper.getInt(s,9);} int b(String s){return MathHelper.getInt(s,9,-4);} }"
        val file=put(raw)
        val pass=Forge1122NativeBoundedIntParsePass(old,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(file))
        assertEquals(1,pass.apply(root).changes.size)
        val text=Files.readString(file)
        assertTrue(text.contains("MathHelper.getInt(s,9)"))
        assertTrue(text.contains("modporter\$legacyBoundedInt(s,9,-4)"))
        assertTrue(text.contains("Integer.parseInt(text)"))
        assertTrue(text.contains("catch (java.lang.Throwable ignored)"))
        assertTrue(text.contains("Math.max(minimum, parsed)"))
    }

    @Test fun unrelatedRandomAndLocalShadowAreNotReported() {
        pins()
        val pass=Forge1122NativeBoundedIntParsePass(old,target,null)
        for (body in listOf(
            "class Carrier {int f(java.util.Random r){return MathHelper.getInt(r,9,11);}}",
            "class Carrier {static class MathHelper {static int getInt(String s,int f,int m){return f;}} int f(String s){return MathHelper.getInt(s,9,7);}}"
        )){
            val raw=header+body
            val file=put(raw)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(file))
        }
    }

    @Test fun qualifierReferenceAndWrongPinCannotWrite() {
        pins()
        val pass=Forge1122NativeBoundedIntParsePass(old,target,null)
        for (body in listOf(
            "class Carrier {MathHelper owner(){return null;} int f(String s){return owner().getInt(s,9,11);}}",
            "class Carrier {interface Parse {int parse(String s,int f,int m);} Parse p=MathHelper::getInt;}"
        )){
            val raw=header+body
            val file=put(raw)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(file))
        }
        val raw=header+"class Carrier {int f(String s){return MathHelper.getInt(s,3,1);}}"
        val file=put(raw)
        assertTrue(Forge1122NativeBoundedIntParsePass(old,old,null).apply(root).changes.isEmpty())
        assertTrue(Forge1122NativeBoundedIntParsePass(old,null,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(file))
    }
}
