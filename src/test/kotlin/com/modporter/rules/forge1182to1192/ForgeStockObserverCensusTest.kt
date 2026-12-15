package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeStockObserverCensusTest {
    @TempDir lateinit var project: Path
    private val src get() = project.resolve("src")
    private val main get() = src.resolve("main/java")
    private val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
    private val collision = "net.minecraftforge.event.entity.player.PlayerEvent.StopTracking"

    @Test
    fun roleConflictIsNotReusedForAnUnrelatedRole() {
        mod("grovecensus")
        put("net/minecraftforge/event/entity/player/PlayerEvent.java",
            "package net.minecraftforge.event.entity.player; public class PlayerEvent { public static class StopTracking {} }")
        assertNull(inspect(setOf(collision)))
        assertEquals("grovecensus", assertNotNull(inspect(setOf(
            "net.minecraftforge.event.entity.living.LivingEvent.LivingJumpEvent"))).namespace)
    }

    @Test
    fun rescansNamespaceInsteadOfReusingAnEarlierPassResult() {
        mod("grovecensus")
        assertEquals("grovecensus", assertNotNull(inspect(emptySet())).namespace)
        mod("othergrove")
        assertEquals("othergrove", assertNotNull(inspect(emptySet())).namespace)
        put("grove/census/Other.java",
            "package grove.census; import net.minecraftforge.fml.common.Mod; @Mod(\"anothergrove\") public class Other {}")
        assertNull(inspect(emptySet()))
    }

    private fun inspect(roles: Set<String>) =
        ForgeStockObserverCensus.inspect(project, src, main, parser, roles)

    private fun mod(id: String) {
        put("grove/census/Grove.java",
            "package grove.census; import net.minecraftforge.fml.common.Mod; @Mod(\"$id\") public class Grove {}")
    }

    private fun put(relative: String, content: String) {
        val file = main.resolve(relative)
        Files.createDirectories(file.parent)
        Files.writeString(file, content)
    }
}
