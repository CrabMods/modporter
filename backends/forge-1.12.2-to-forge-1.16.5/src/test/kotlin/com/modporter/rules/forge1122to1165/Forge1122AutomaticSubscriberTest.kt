package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.assertThrows

class Forge1122AutomaticSubscriberTest {
    @TempDir lateinit var project: Path
    private val sources get() = project.resolve("src/main/java")
    private val old get() = System.getProperty("modporter.test.forge1122.namedJar")
    private val bus get() = System.getProperty("modporter.test.forge1165.eventBusJar")
    private val original = "net.minecraftforge.fml.common.eventhandler"
    private val target = "net.minecraftforge.eventbus.api"

    private fun pass(abi: String? = null, markers: String? = null): Forge1122NativeEventAnnotationPass {
        assumeTrue(old != null && bus != null, "Pinned source and EventBus are required")
        return Forge1122NativeEventAnnotationPass(old, bus, abi, markers)
    }

    private fun write(className: String, code: String): Path {
        Files.createDirectories(sources)
        return Files.writeString(sources.resolve("$className.java"), code)
    }

    private fun fixture(name: String, event: String, side: String? = null) = buildString {
        append("import net.minecraftforge.fml.common.Mod.EventBusSubscriber;\n")
        append("import $original.SubscribeEvent;\n")
        if (side != null) append("import net.minecraftforge.fml.relauncher.Side;\n")
        val type = event.substringAfterLast(".event.").substringAfter("sound.").substringBefore('.')
        val owner = event.substringBefore(".$type") + ".$type"
        append("import $owner;\n")
        append("@EventBusSubscriber(modid = \"sample\"")
        if (side != null) append(", value = Side.$side")
        append(")\npublic class $name {\n")
        append("    @SubscribeEvent public static void onEvent($type${event.removePrefix(owner)} event) {\n")
        append("        java.util.Objects.requireNonNull(event);\n")
        append("    }\n}\n")
    }

    private val color = "net.minecraftforge.client.event.ColorHandlerEvent.Item"
    private val gui = "net.minecraftforge.client.event.GuiScreenEvent.InitGuiEvent.Post"

    private fun held(code: String, reason: String, visitor: Forge1122NativeEventAnnotationPass = pass()) {
        val path = write("Example", code)
        val dry = visitor.analyze(project)
        assertEquals(code, Files.readString(path))
        val result = visitor.apply(project)
        assertEquals(dry.skipped, result.skipped)
        assertTrue(result.errors.isEmpty(), result.toString())
        assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(Forge1122NativeEventAnnotationPass.RULE, result.refusals.single().ruleId)
        assertTrue(result.skipped.any { reason in it }, result.toString())
        assertEquals(code, Files.readString(path))
    }

    @Test fun anAnnotationImportCannotConsumeARegistryOwner() {
        val input = fixture("Example", "net.minecraftforge.event.RegistryEvent.Register")
        held(input, "dedicated registration proof")
        held(input.replace("import net.minecraftforge.event.RegistryEvent;", "import net.minecraftforge.event.*;"),
            "dedicated registration proof")
        held(input.replace("import net.minecraftforge.event.RegistryEvent;", "import net.minecraftforge.event.RegistryEvent.Register;")
            .replace("RegistryEvent.Register event", "Register event"), "dedicated registration proof")
    }

    @Test fun changedFamiliesCannotFallBackToAnUnverifiedDefaultBus() {
        for (type in listOf(color, "net.minecraftforge.client.event.ModelBakeEvent",
            "net.minecraftforge.client.event.ModelRegistryEvent", "net.minecraftforge.client.event.TextureStitchEvent.Pre",
            "net.minecraftforge.client.event.sound.SoundLoadEvent")) {
            held(fixture("Example", type), "explicit automatic owner and side")
        }
    }

    @Test fun missingTargetDoesNotLeaveARewriteInAnotherUnit() {
        val peer = "import $original.SubscribeEvent; class Plain { @SubscribeEvent void listen(Object e) {} }"
        val path = write("Plain", peer)
        held(fixture("Example", color, "CLIENT"), "36.2.42")
        held(fixture("Example", gui, "CLIENT"), "36.2.42")
        assertEquals(peer, Files.readString(path))
    }

    @Test fun noUnverifiedMarkerAliasSideOnlyOrEscapedSideReference() {
        val good = fixture("Example", color, "CLIENT")
        held(good.replace("@EventBusSubscriber", "import another.api.Dist;\n@EventBusSubscriber"), "Conflicting")
        held(good.replace("public class", "@Deprecated public class"), "Additional type markers")
        held(good.replace("public class Example {", "public class Example { Side extra;"), "escapes")
        held(good.replace("Side.CLIENT", "Side.SERVER"), "dedicated-server")
        held(good.replace("Side.CLIENT", "{ Side.CLIENT }"), "exactly one")
    }

    @Test fun unrelatedAuthorEventIsNotDiagnosedAsNativeRegistration() {
        val local = "package example; public class RegistryEvent { public static class Register {} }"
        val parent = Files.createDirectories(sources.resolve("example"))
        Files.writeString(parent.resolve("RegistryEvent.java"), local)
        val code = fixture("Example", "net.minecraftforge.event.RegistryEvent.Register")
            .replace("import net.minecraftforge.event.RegistryEvent;", "import example.RegistryEvent;")
        val file = write("Example", code)
        val result = pass().apply(project)
        assertEquals(1, result.changes.size, result.toString())
        assertEquals(code.replace(original, target), Files.readString(file))
        assertEquals(local, Files.readString(parent.resolve("RegistryEvent.java")))
    }

    @Test fun aPreviouslyUnclaimedListenerCannotWriteWhileResourcesAreHeld() {
        val code = fixture("Example", gui, "CLIENT")
        val source = write("Example", code)
        val file = project.resolve("src/main/resources/assets/demo/lang/en_us.lang")
        Files.createDirectories(file.parent)
        Files.writeString(file, "owner=ready\n")
        val joint = Forge1122ProjectResourcesPass.combine(listOf(
            Forge1122ProjectLanguagesPass("closed", old), SubscriptionProjectRole(pass())))
        val result = joint.apply(project)
        assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty())
        assertEquals(code, Files.readString(source))
        assertFalse(Files.exists(file.resolveSibling("en_us.json")))
    }

    @Test fun declarationEvidenceCannotSelectTheProductionTarget() {
        val reference = System.getProperty("modporter.test.forge1165.subscriberComparison")
        val api = System.getProperty("modporter.test.forge1165.distApi")
        assumeTrue(reference != null && api != null && old != null)
        val source = Path.of(old)
        val comparison = Path.of(reference)
        val marker = Path.of(api)
        val mod = "net.minecraftforge.client.event.ColorHandlerEvent\$Item"
        val forge = "net.minecraftforge.client.event.GuiScreenEvent\$InitGuiEvent\$Post"
        assertEquals(NativeSubscriberRouteAbi.Bus.MOD, NativeSubscriberRouteAbi.inspect(source, comparison, marker, setOf(mod)))
        assertEquals(NativeSubscriberRouteAbi.Bus.FORGE, NativeSubscriberRouteAbi.inspect(source, comparison, marker, setOf(forge)))
        assertThrows<IllegalStateException> {
            NativeSubscriberRouteAbi.inspect(source, comparison, marker, setOf(mod, forge))
        }
        held(fixture("Example", color, "CLIENT"), "36.2.42", pass(reference, api))
    }

    @Test fun authenticTargetBindsTwoDifferentBusesAndCompilesTheirDeclarations() {
        val abi = System.getenv(AutomaticSubscriberRoutes.TARGET)
        val markers = System.getenv(AutomaticSubscriberRoutes.MARKERS)
        assumeTrue(abi != null && markers != null, "Only the genuine named 36.2.42 and distribution marker APIs")
        val files = listOf("Palette" to color, "Screen" to gui).map { (name, event) ->
            write(name, fixture(name, event, "CLIENT"))
        }
        val visitor = pass(abi, markers)
        val dry = visitor.analyze(project)
        val result = visitor.apply(project)
        assertTrue(result.refusals.isEmpty() && result.errors.isEmpty(), result.toString())
        assertEquals(dry.changes, result.changes)
        assertEquals(6, result.changes.size)
        files.zip(listOf("MOD", "FORGE")).forEach { (file, route) ->
            val text = Files.readString(file)
            assertTrue("value = Dist.CLIENT, bus = EventBusSubscriber.Bus.$route" in text)
            assertTrue("import $target.SubscribeEvent;" in text)
        }
        val cp = listOf(abi, markers, bus).joinToString(java.io.File.pathSeparator)
        val compiler = javax.tools.ToolProvider.getSystemJavaCompiler()
        val out = Files.createDirectory(project.resolve("classes"))
        assertEquals(0, compiler.run(null, null, null, "--release", "8", "-proc:none", "-Werror",
            "-classpath", cp, "-d", out.toString(), *files.map { it.toString() }.toTypedArray()))
        assertTrue(visitor.apply(project).changes.isEmpty())
    }
}
