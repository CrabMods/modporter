package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192SpawnCancellationTest {
    @TempDir lateinit var root: Path
    private val sample = """
        package example;
        import net.minecraftforge.event.entity.living.MobSpawnEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        public final class Listener {
            @SubscribeEvent
            public static void handle(MobSpawnEvent.FinalizeSpawn attempt) {
                attempt.setSpawnCancelled(true);
            }
        }
    """.trimIndent()

    private fun check(source: String, vararg lines: Int) {
        val file = root.resolve("src/main/java/example/Listener.java")
        file.parent.createDirectories()
        file.writeText(source)
        val pass = Forge1192SpawnCancellation
        val preview = pass.analyze(root)
        assertEquals(source, file.readText())
        val applied = pass.apply(root)
        assertEquals(source, file.readText())
        assertTrue(preview.changes.isEmpty() && applied.changes.isEmpty())
        assertEquals(preview.refusals, applied.refusals)
        assertEquals(lines.toList(), applied.refusals.map { it.line })
        applied.refusals.forEach {
            assertEquals(file, it.file)
            assertEquals("forge1192-spawn-cancellation", it.ruleId)
            assertTrue(it.reason.contains("Cannot automatically preserve spawn cancellation"))
        }
    }

    @Test fun diagnosesTheNativeCallWithoutChangingTheHandler() = check(sample, 7)

    @Test fun followsNestedConditionalsAndRetainsEachSourceLine() {
        val call = "attempt.setSpawnCancelled(true);"
        check(sample.replace(call, "if (attempt != null) {\n    if (attempt.getSpawnType() != null) $call\n}\n$call")
            .replace("attempt", "candidate").replace("handle", "checkPopulation"), 8, 10)
    }

    @Test fun matchingSourceTypeInAnotherSourceSetIsNotTheSdk() {
        val other = root.resolve("src/example/java/unrelated/Other.java")
        other.parent.createDirectories()
        val text = "package net.minecraftforge.event.entity.living; class MobSpawnEvent {}"
        other.writeText(text)
        check(sample)
        assertEquals(text, other.readText())
    }

    @Test fun rejectsNestedTypeAndForeignImportsAsProof() {
        check(sample.replace("Listener {", "Listener { static class MobSpawnEvent { static class FinalizeSpawn {} }"))
        check(sample.replace("net.minecraftforge.event.entity.living", "example.events"))
        check(sample.replace("net.minecraftforge.eventbus.api", "example.annotations"))
    }

    @Test fun wildcardsDoNotEstablishTheOwners() {
        check(sample.replace(".MobSpawnEvent;", ".*;"))
        check(sample.replace(".SubscribeEvent;", ".*;"))
    }

    @Test fun independentFinalizationAndOtherArgumentsAreNotTheSpawnFlag() {
        check(sample.replace("setSpawnCancelled(true)", "setCanceled(true)"))
        check(sample.replace("(true)", "(false)"))
        check(sample.replace("(true)", "(attempt != null)"))
    }

    @Test fun ignoresTextAndUnrelatedReceivers() {
        check(sample.replace("attempt.setSpawnCancelled(true);", "String note = \"attempt.setSpawnCancelled(true);\";"))
        check(sample.replace("attempt.setSpawnCancelled", "other.setSpawnCancelled"))
        check(sample.replace("@SubscribeEvent", ""))
    }

    @Test fun doesNotAssumeReceiverIdentityThroughReassignmentOrNestedScope() {
        val call = "attempt.setSpawnCancelled(true);"
        check(sample.replace(call, "attempt = null; $call"))
        check(sample.replace(call, "Runnable later = () -> { $call };"))
        check(sample.replace(call, "class Later { void run() { $call } }"))
        check(sample.replace("class Listener {", "class Listener extends Base {"))
    }
}
