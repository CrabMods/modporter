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
}
