package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider

class Forge1122NativeJsonUtilsPassTest {
    @TempDir lateinit var project: Path

    private data class Pins(val old:String,val historical:String?,val canonical:String?,val gson:String) {
        fun jsonPass()=Forge1122NativeJsonUtilsPass(old,historical,gson,null,canonical)
    }

    private fun pins(): Pins {
        val old=System.getenv("MODPORTER_FORGE1122_SOURCE_ABI")
        val legacy=System.getenv("MODPORTER_FORGE1165_TARGET_ABI")
        val fresh=System.getenv(Forge1122NativeJsonUtilsPass.CANONICAL_JSON_TARGET_ABI_ENV)
        val gson=System.getenv("MODPORTER_FORGE1122_GSON_ABI")
        assumeTrue(old!=null && (legacy!=null || fresh!=null) && gson!=null,"actual native compile pins are required")
        return Pins(requireNotNull(old),legacy,fresh,requireNotNull(gson))
    }

    private fun write(body:String,name:String="Probe"):Path =
        Files.writeString(Files.createDirectories(project.resolve("src/main/java")).resolve("$name.java"),body)
    private val imports = "import net.minecraft.util.JsonUtils; import com.google.gson.Gson;"
    private val source = """
        $imports
        public class Probe {
            String a(Gson g,String s){return JsonUtils.gsonDeserialize(g,s,String.class);}
            String b(Gson g,java.io.Reader r){return JsonUtils.gsonDeserialize(g,r,String.class,true);}
            String c(Gson g,String s){return JsonUtils.gsonDeserialize(g,s,String.class,false);}
        }
    """.trimIndent()

    @Test fun absentGsonAuthorityIsAnExplicitHold() {
        val file=write(source)
        val result=Forge1122NativeJsonUtilsPass(null,null,null,null,null).apply(project)
        assertEquals(source,Files.readString(file))
        assertTrue(result.changes.isEmpty(),result.toString())
        assertTrue(result.refusals.any {"Gson" in it.reason},result.toString())
    }

    @Test fun canonicalNativeSubsetCompilesAndChangesOnlySpelling() {
        val inputs=pins()
        val file=write(source)
        val pass=inputs.jsonPass()
        val dry=pass.analyze(project)
        assertEquals(1,dry.changes.size,dry.toString())
        assertEquals(source,Files.readString(file))
        val result=pass.apply(project)
        assertEquals(1,result.acceptedMatches.size,result.toString())
        assertTrue(result.errors.isEmpty() && result.refusals.isEmpty(),result.toString())
        assertEquals(source.replace("JsonUtils","JSONUtils").replace("gsonDeserialize","fromJson"),Files.readString(file))
        assertTrue(pass.apply(project).changes.isEmpty())
    }

    @Test fun nullOverloadAndMixedImportsHoldWithoutChangingAnyByte() {
        val pins=pins()
        val cases=mapOf(
            "NullInput" to "$imports class NullInput {String f(Gson g){return JsonUtils.gsonDeserialize(g,null,String.class);}}",
            "ReflectiveType" to "$imports class ReflectiveType {String f(Gson g,String json,java.lang.reflect.Type type){"+
                "return JsonUtils.gsonDeserialize(g,json,type);}}",
            "Other" to "$imports class Other {String f(Gson g,String json){return JsonUtils.gsonDeserialize(g,json,String.class);}" +
                "Class<?> other(){return JsonUtils.class;}}",
            "Local" to "$imports class Local {static class JsonUtils {static String gsonDeserialize(Gson g,String s,Class<?> c){return s;}}" +
                "String f(Gson g,String s){return JsonUtils.gsonDeserialize(g,s,String.class);}}"
        )
        val inputs=cases.map { (name,text) -> write(text,name) to text }
        val out=Files.createDirectory(project.resolve("unchanged-old-classes"))
        val javac=requireNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0,javac.run(null,null,null,"--release","8","-proc:none","-classpath",
            listOf(pins.old,pins.gson).joinToString(java.io.File.pathSeparator),"-d",out.toString(),*inputs.map {it.first.toString()}.toTypedArray()))
        val result=pins.jsonPass().apply(project)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(),result.toString())
        assertEquals(4,result.refusals.size,result.toString())
        inputs.forEach { (file,expected) -> assertEquals(expected,Files.readString(file)) }
    }
}
