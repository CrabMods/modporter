package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFileAttributeView
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.assertThrows

class Forge1122SubscriptionCohortTest {
    @TempDir lateinit var root: Path
    private val java get() = root.resolve("src/main/java")
    private val lang get() = root.resolve("src/main/resources/assets/sample/lang")
    private val old = "net.minecraftforge.fml.common.eventhandler"
    private val target = "net.minecraftforge.eventbus.api"
    private val code = "import $old.SubscribeEvent; import $old.EventPriority; " +
        "class A { @SubscribeEvent(priority=EventPriority.HIGH) void listen(Object item) {} }"
    private val other = "import $old.SubscribeEvent; class B { @SubscribeEvent void listen(Object item) {} }"

    private fun file(path: Path, source: String): Path {
        Files.createDirectories(path.parent)
        return Files.writeString(path, source)
    }

    private fun pass(): Forge1122NativeEventAnnotationPass {
        val sdk = System.getProperty("modporter.test.forge1122.namedJar")
        val eventBus = System.getProperty("modporter.test.forge1165.eventBusJar")
        assumeTrue(sdk != null && eventBus != null, "The exact source ABI and EventBus 4.0.0 are required")
        return Forge1122NativeEventAnnotationPass(sdk, eventBus)
    }

    private class Checkpoint(private val action: () -> Unit) : Forge1122ProjectResourcesPass() {
        override val name = "Source checkpoint"
        override val order = 112
        override val scopes = listOf(Scope("test.source") {
            Plan(emptyList(), null, { installed, _ -> if (installed) action() }, { it() })
        })
    }

    private fun joint(late: (() -> Unit)? = null): Forge1122ProjectResourcesPass {
        val sdk = System.getProperty("modporter.test.forge1122.namedJar")
        return Forge1122ProjectResourcesPass.combine(listOfNotNull(
            SubscriptionProjectRole(pass()), Forge1122ProjectLanguagesPass("closed", sdk), late?.let(::Checkpoint)
        ))
    }

    @Test fun heldSourceRefusesTheWholeGraphWithoutPartialEdits() {
        val a = file(java.resolve("A.java"), code)
        val visitor = pass()
        val invalid = listOf(
            other.replace("$old.SubscribeEvent;", "$old.*;"),
            other.replace("@SubscribeEvent", "@SubscribeEvent(priority=$old.EventPriority.LOW)"),
            other.replace("class B", "import static $old.EventPriority.LOW; class B"),
            other.replace("class B", "import $target.SubscribeEvent; class B"),
            other.replace("class B {", "class B { Object token = SubscribeEvent.class;"),
            other.replace("$old.SubscribeEvent;", "$old.Subs\\u0063ribeEvent;")
        )
        for (text in invalid) {
            val b = file(java.resolve("B.java"), text)
            val result = visitor.apply(root)
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty(), text)
            assertEquals(Forge1122NativeEventAnnotationPass.RULE, result.refusals.single().ruleId)
            assertEquals(code, Files.readString(a))
            assertEquals(text, Files.readString(b))
        }
    }

    @Test fun aSourceChangedBeforeItsFirstAttributionReadCannotBecomeItsOwnWitness() {
        val a = file(java.resolve("A.java"), code)
        val snapshot = NativeSubscriptionCohort(java.toRealPath()) {}
        Files.writeString(a, code.replace("HIGH", "LOW"))
        assertThrows<IllegalArgumentException> { snapshot.read(a) }
        assertEquals(code.replace("HIGH", "LOW"), Files.readString(a))
    }

    @Test fun sourceMembershipOrUneditedDependencyDriftBlocksInstall() {
        val a = file(java.resolve("A.java"), code)
        val helper = file(java.resolve("Local.java"), "class Local {}")
        val visitor = pass()
        val first = visitor.prepare(root)
        Files.writeString(helper, "class Local { int changed; }")
        assertThrows<IllegalArgumentException> { first.install {} }
        assertEquals(code, Files.readString(a))
        val second = visitor.prepare(root)
        file(java.resolve("B.java"), other)
        assertThrows<IllegalArgumentException> { second.install {} }
        assertEquals(code, Files.readString(a))
    }

    @Test fun ordinarySubscriptionAndLanguageRolesCommitTogetherOnlyOnce() {
        val a = file(java.resolve("A.java"), code)
        val before = Files.getFileAttributeView(a, PosixFileAttributeView::class.java)?.readAttributes()?.permissions()
        val b = file(java.resolve("B.java"), other)
        file(lang.resolve("en_us.lang"), "demo.key=ready\n")
        val visitor = joint()
        val preview = visitor.analyze(root)
        assertEquals(4, preview.changes.size, preview.toString())
        assertEquals(code, Files.readString(a))
        val result = visitor.apply(root)
        assertEquals(2, result.acceptedMatches.size)
        assertEquals(4, result.changes.size)
        assertEquals(code.replace(old, target), Files.readString(a))
        assertEquals(other.replace(old, target), Files.readString(b))
        assertTrue(Files.readString(lang.resolve("en_us.json")).contains("ready"))
        if (before != null) assertEquals(before, Files.getPosixFilePermissions(a))
        assertTrue(visitor.apply(root).changes.isEmpty())
    }

    @Test fun conflictingTranslationAndEarlierSourceSkipLeaveJavaUnmodified() {
        val a = file(java.resolve("A.java"), code)
        file(lang.resolve("en_us.lang"), "demo.key=ready\n")
        val authored = file(lang.resolve("en_us.json"), "{\"demo.key\":\"authored\"}")
        val visitor = joint()
        val skip = visitor.apply(root, listOf(PassResult("prior", emptyList(), skipped = listOf("unbound"))))
        assertTrue(skip.changes.isEmpty() && skip.acceptedMatches.isEmpty())
        val result = visitor.apply(root)
        assertEquals(setOf(Forge1122NativeEventAnnotationPass.RULE, Forge1122ProjectLanguagesPass.RULE),
            result.refusals.map { it.ruleId }.toSet())
        assertTrue(result.acceptedMatches.isEmpty() && result.changes.isEmpty())
        assertEquals(code, Files.readString(a))
        assertEquals("{\"demo.key\":\"authored\"}", Files.readString(authored))
    }

    @Test fun lateLanguageFailureUnwindsJavaAndTheNewLanguageFile() {
        val a = file(java.resolve("A.java"), code)
        val langFile = file(lang.resolve("en_us.lang"), "demo.key=ready\n")
        val generated = lang.resolve("en_us.json")
        var entered = false
        val result = joint {
            assertEquals(code.replace(old, target), Files.readString(a))
            assertTrue(Files.isRegularFile(generated))
            entered = true
            Files.writeString(langFile, "demo.key=external\n")
            error("late role refused")
        }.apply(root)
        assertTrue(entered && result.refusals.isNotEmpty())
        assertEquals(code, Files.readString(a))
        assertEquals("demo.key=external\n", Files.readString(langFile))
        assertFalse(Files.exists(generated))
    }

    @Test fun interveningJavaEditIsNotClobberedByUndo() {
        val a = file(java.resolve("A.java"), code)
        val b = file(java.resolve("B.java"), other)
        val batch = pass().prepare(root)
        val failure = assertThrows<IllegalStateException> {
            batch.install {
                Files.writeString(a, "class A { int external; }")
                error("late refusal")
            }
        }
        assertTrue(failure.message.orEmpty().contains("rollback incomplete"))
        assertEquals("class A { int external; }", Files.readString(a))
        assertEquals(other, Files.readString(b))
    }
}
