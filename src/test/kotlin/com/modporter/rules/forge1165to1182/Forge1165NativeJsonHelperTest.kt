package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NativeJsonHelperTest {
    @TempDir lateinit var tmp: Path

    private fun put(name:String,source:String):Path {
        val f=tmp.resolve("src/main/java").resolve(name)
        Files.createDirectories(f.parent)
        return Files.writeString(f,source)
    }

    private fun apply(source:String, wrongTarget:Boolean=false, swapRoles:Boolean=false):Pair<com.modporter.core.pipeline.PassResult,String> {
        val fixtures=listOf("old","target","tsrg","moj","gson.old","gson.target")
            .map { System.getProperty("modporter.native.namespace.$it") }.toMutableList()
        assumeTrue(fixtures.all { it!=null },"Supply independently pinned Forge and Mojang Gson binaries")
        if(wrongTarget) {
            val bytes=Files.readAllBytes(Path.of(requireNotNull(fixtures[5])))
            bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte()
            fixtures[5]=Files.write(tmp.resolve("gson-2.8.9.jar"),bytes).toString()
        }
        if(swapRoles) {
            val old=fixtures[0]; fixtures[0]=fixtures[1]; fixtures[1]=old
        }
        val file=put("casework/Exercise.java",source)
        val marker=Files.writeString(tmp.resolve("gson.marker"),
            (listOf(Forge1165NativeNamespacePass.jsonProfile)+fixtures).joinToString("\n",postfix="\n"))
        val pass=requireNotNull(Forge1165NativeNamespacePass.optIn(marker,selectJson=true))
        return pass.apply(tmp) to Files.readString(file)
    }

    @Test fun preservesPublicGsonAndPrimitiveTypesAndRebindsBothOldIntOverloads() {
        val input="""
            package casework;
            import com.google.gson.JsonElement;
            import com.google.gson.JsonObject;
            import net.minecraft.util.JSONUtils;
            public class Exercise {
                public JsonObject read(JsonObject obj, JsonObject fallback){return JSONUtils.getJsonObject(obj,"x",fallback);}
                public int member(JsonObject obj){return JSONUtils.getInt(obj, "x", -2);}
                public int raw(JsonElement elem){return JSONUtils.getInt(elem,"x");}
            }
        """.trimIndent()
        val (result,out)=apply(input)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(1,result.changeCount,result.toString())
        assertEquals(3,result.ruleOutcomes().single { it.ruleId==Forge1165NativeNamespacePass.jsonProfile }.accepted)
        assertTrue("public JsonObject read(JsonObject obj, JsonObject fallback)" in out,out)
        assertTrue("net.minecraft.util.GsonHelper.getAsJsonObject(obj,\"x\",fallback)" in out,out)
        assertTrue("net.minecraft.util.GsonHelper.getAsInt(obj, \"x\", -2)" in out,out)
        assertTrue("net.minecraft.util.GsonHelper.convertToInt(elem,\"x\")" in out,out)
        assertFalse("import net.minecraft.util.JSONUtils" in out,out)
    }

    @Test fun unknownOverloadBlocksSiblingUseRatherThanRemovingRequiredImport() {
        val input="""
            package casework;
            import com.google.gson.JsonObject;
            import net.minecraft.util.JSONUtils;
            public class Exercise {
                int known(JsonObject json){return JSONUtils.getInt(json,"x",2);}
                boolean held(JsonObject json){return JSONUtils.getBoolean(json,"x",false);}
            }
        """.trimIndent()
        val (r,out)=apply(input)
        assertEquals(0,r.changeCount,r.toString())
        assertTrue(r.errors.isEmpty(),r.toString())
        assertEquals(2,r.refusals.size)
        assertEquals(input,out)
    }

    @Test fun wrongOfficialGsonHashRejectsBeforeAnyEdit() {
        val input="""
            package casework;
            import com.google.gson.JsonObject;
            import net.minecraft.util.JSONUtils;
            public class Exercise {
                int known(JsonObject json){return JSONUtils.getInt(json,"x",2);}
            }
        """.trimIndent()
        val (r,out)=apply(input,wrongTarget=true)
        assertEquals(0,r.changeCount)
        assertTrue(r.errors.any { "does not match the independently pinned producer SHA: gson-2.8.9.jar" in it },r.toString())
        assertEquals(input,out)
    }

    @Test fun rejectsSwappingPinnedProducerRoles() {
        val input = "package casework; class Exercise {}"
        val (r,out) = apply(input,swapRoles=true)
        assertEquals(0,r.changeCount)
        assertTrue(r.errors.any { "Not the expected physical named Forge producer artifact:" in it },r.toString())
        assertEquals(input,out)
    }

    @Test fun sameFqnAuthoredJsonObjectFailsClosed() {
        val input="""
            package casework;
            import com.google.gson.JsonObject;
            import net.minecraft.util.JSONUtils;
            public class Exercise {
                int known(JsonObject json){return JSONUtils.getInt(json,"x",2);}
            }
        """.trimIndent()
        put("com/google/gson/JsonObject.java","package com.google.gson; public class JsonObject {}")
        val (r,out)=apply(input)
        assertEquals(0,r.changeCount)
        assertTrue(r.skipped.any { "Source-declared native namespace symbols: com.google.gson.JsonObject" in it },r.toString())
        assertEquals(input,out)
    }
}
