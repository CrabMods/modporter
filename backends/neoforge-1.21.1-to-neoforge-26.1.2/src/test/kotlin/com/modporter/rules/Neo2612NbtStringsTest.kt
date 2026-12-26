package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612NbtStringsTest {
    @TempDir lateinit var temp:Path
    private fun put(root:Path,name:String,text:String)=root.resolve(name).also{it.parent.createDirectories();it.writeText(text.trimIndent())}
    @Test fun `a lost receiver in mixed Gson and NBT code must still bind to a typed overload`() {
        val solver = CombinedTypeSolver(ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        val parser = com.github.javaparser.JavaParser(config)
        put(temp, "gradle.properties", "mod_id=example\n")
        val rule = com.modporter.rules.neoforge1211to2612.Neo2612NbtStrings(temp)
        val body = "class Example { String read() { return missing.get(\"key\").getAsString(); } }"
        assertFailsWith<RuntimeException> { rule.plan(parser.parse(body).result.get(), solver) }
        val unit = parser.parse("import com.google.gson.*; $body").result.get()
        rule.plan(unit, solver).forEach { it() }
        assertContains(unit.toString(), "LegacyTagStrings.getAsString(missing.get(\"key\"))")
        val adapter = rule.generated().values.single()
        assertContains(adapter, "getAsString(com.google.gson.JsonElement element)")
        assertContains(adapter, "return element.getAsString();")
        assertContains(adapter, "getAsString(Tag tag)")
        assertFalse("getAsString(Object " in adapter)
    }

    @Test fun `tag reads use the source text adapter and leave Gson same named methods unchanged`() {
        val root=temp.resolve("source").createDirectories();put(root,"gradle.properties","mod_id=example\n")
        val api=temp.resolve("api")
        put(api,"net/minecraft/nbt/Tag.java","package net.minecraft.nbt; public interface Tag {default String getAsString(){return \"\";}}")
        put(api,"net/minecraft/nbt/StringTag.java","package net.minecraft.nbt; public class StringTag implements Tag {public String getAsString(){return \"\";}}")
        put(api,"com/google/gson/JsonElement.java","package com.google.gson; public class JsonElement {public String getAsString(){return \"\";}}")
        val file=put(root,"src/main/java/example/Reads.java","""
            package example;
            import net.minecraft.nbt.Tag;
            import net.minecraft.nbt.StringTag;
            class Reads {
                Tag next() {return null;}
                String tag(Tag value) {return value.getAsString();}
                String text(StringTag value) {return value.getAsString();}
                String effectful() {return next().getAsString();}
                String json(com.google.gson.JsonElement value) {return value.getAsString();}
            }
        """)
        val solver=CombinedTypeSolver();val config=ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api,config));solver.add(JavaParserTypeSolver(root.resolve("src/main/java"),config));solver.add(ReflectionTypeSolver())
        val context=MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge","1.21.1"),PlatformCoordinate("neoforge","26.1.2")),allowExperimental=true)
        val result=Neo2612ApiTypesPass(context,{config},{solver}).apply(root)
        assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        val text=file.readText()
        assertEquals(3,Regex("LegacyTagStrings\\.getAsString\\(").findAll(text).count(),text)
        assertTrue(text.contains("LegacyTagStrings.getAsString(next())"),text)
        assertTrue(text.contains("String json(com.google.gson.JsonElement value) {return value.getAsString();}"),text)
        val parser=com.github.javaparser.JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        assertTrue(parser.parse(text).isSuccessful)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/nbt/LegacyTagStrings.java").exists())
    }

    @Test fun `provable Gson var receivers in standalone classes are left untouched without generating LegacyTagStrings`() {
        val solver = CombinedTypeSolver(ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        val parser = com.github.javaparser.JavaParser(config)
        put(temp, "gradle.properties", "mod_id=example\n")
        val rule = com.modporter.rules.neoforge1211to2612.Neo2612NbtStrings(temp)
        val unit = parser.parse("""
            package example;
            import com.google.gson.*;
            class StandaloneProjection {
                void read(JsonObject b) {
                    for (var item : b.getAsJsonArray("strings")) {
                        var v = item.getAsJsonObject();
                        String s = v.get("utf16").getAsString();
                    }
                }
            }
        """.trimIndent()).result.get()
        rule.plan(unit, solver).forEach { it() }
        assertFalse(unit.toString().contains("LegacyTagStrings"), unit.toString())
        assertTrue(rule.generated().isEmpty(), "Standalone Gson file must not generate LegacyTagStrings")
    }
}
