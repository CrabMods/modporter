package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EmptySubscriberBoundaryTest {
    @TempDir
    lateinit var root: Path
    private val pass = StructuralRefactorPass()
    private val subscriber = """
        |    @EventBusSubscriber(bus = EventBusSubscriber.Bus.MOD)
        |    public static class Empty {
        |        @SubscribeEvent
        |        public static void setup(FMLClientSetupEvent event) {}
        |    }
    """.trimMargin()
    private val source = """
        |package example;
        |import net.neoforged.fml.common.EventBusSubscriber;
        |import net.neoforged.bus.api.SubscribeEvent;
        |import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
        |class Outer {
        |    // This line belongs to the surrounding source.
        |SUBSCRIBER
        |}
    """.trimMargin().replace("SUBSCRIBER", subscriber)

    private fun file(text: String) = root.resolve("src/main/java/example").createDirectories()
        .resolve("Outer.java").apply { writeText(text) }

    @Test
    fun keepsClosingBraceAndNextDeclarationOutsideLineComment() {
        for (eol in listOf("\n", "\r\n")) for (next in listOf("}", "    int remaining;\n}")) {
            val input = (source.dropLast(1) + next).replace("\n", eol)
            val path = file(input)
            assertEquals(1, pass.removeEmptySubscriberClasses(root, true).size)
            assertEquals(input, path.readText())
            assertEquals(1, pass.removeEmptySubscriberClasses(root, false).size)
            assertEquals(input.replace(subscriber.replace("\n", eol) + eol, ""), path.readText())
            assertTrue(JavaParser().parse(path.readText()).isSuccessful)
            assertTrue(pass.removeEmptySubscriberClasses(root, false).isEmpty())
        }
    }

    @Test
    fun preservesForeignAnnotationsCommentExamplesAndActiveHandlers() {
        for (input in listOf(
            source.replace("net.neoforged.fml.common", "other"),
            source.replace(subscriber, "/*\n$subscriber\n*/"),
            source.replace("event) {}", "event) { register(event); }")
        )) {
            val path = file(input)
            assertTrue(pass.removeEmptySubscriberClasses(root, false).isEmpty())
            assertEquals(input, path.readText())
        }
    }
}
