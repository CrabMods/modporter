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

    private val direct = sample
        .replace("living.MobSpawnEvent;", "living.MobSpawnEvent.FinalizeSpawn;")
        .replace("handle(MobSpawnEvent.FinalizeSpawn", "handle(FinalizeSpawn")

    @Test fun theImportedNestedEventHasTheSameCancellationContract() {
        check(direct, 7)
        check(direct.replace("setSpawnCancelled(true)", "setCanceled(true)"))
    }

    @Test fun aMemberOrTypeParameterCanHideTheImportedEvent() {
        check(direct.replace("class Listener {", """
            class Listener {
                static class FinalizeSpawn { void setSpawnCancelled(boolean value) {} }
        """.trimIndent()))
        check(direct.replace("class Listener {",
            "class Listener { interface Flag { void setSpawnCancelled(boolean value); }")
            .replace("static void handle", "static <FinalizeSpawn extends Flag> void handle"))
    }

    @Test fun theSpellingMustFollowItsOwnUnambiguousImport() {
        check(direct.replace("living.MobSpawnEvent.FinalizeSpawn;", "living.MobSpawnEvent.*;"))
        check(direct.replace("import net.minecraftforge.event.entity", "import static net.minecraftforge.event.entity"))
        check(direct.replace("living.MobSpawnEvent.FinalizeSpawn;", "living.Other.FinalizeSpawn;"))
        check(direct.replace("handle(FinalizeSpawn", "handle(MobSpawnEvent.FinalizeSpawn"))
        check(sample.replace("handle(MobSpawnEvent.FinalizeSpawn", "handle(FinalizeSpawn"))
    }

    @Test fun aDirectImportStillRequiresTheWholeOwnerGraph() {
        val peer = nestedProject().resolve("src/test/java/other/Event.java")
        check(direct, 7)
        peer.parent.createDirectories()
        peer.writeText("package net.minecraftforge.event.entity.living; class MobSpawnEvent {}")
        check(direct)
    }

    private fun nestedProject(): Path {
        val project = root.resolve("src/support/unit")
        val file = project.resolve("src/main/java/example/Peer.java")
        file.parent.createDirectories()
        project.resolve("settings.gradle").writeText("rootProject.name = 'support'")
        project.resolve("build.gradle").writeText("// witness")
        file.writeText(sample.replace("class Listener", "class Peer"))
        return project
    }

    @Test fun nestedHandlersDoNotContributeDiagnostics() {
        val peer = nestedProject().resolve("src/main/java/example/Peer.java")
        val before = peer.readText()
        check(sample, 7)
        check(sample.replace("setSpawnCancelled", "setCanceled"))
        assertEquals(before, peer.readText())
    }

    @Test fun nestedTestsCanInvalidateTheEventOrSubscriberOwner() {
        val peer = nestedProject().resolve("src/test/java/unrelated/Other.java")
        peer.parent.createDirectories()
        for (text in listOf(
            "package net.minecraftforge.event.entity.living; class MobSpawnEvent {}",
            "package net.minecraftforge.eventbus.api; @interface SubscribeEvent {}",
            "package example; class net {}",
        )) {
            peer.writeText(text)
            check(sample)
            assertEquals(text, peer.readText())
        }
        peer.writeText("package nearby; class MobSpawnEvent {}")
        check(sample, 7)
    }

    @Test fun aNestedOwnerWitnessCannotContainAnotherLanguage() {
        val peer = nestedProject().resolve("src/test/kotlin/Other.kt")
        peer.parent.createDirectories()
        peer.writeText("class Other")
        check(sample)
    }

    @Test fun overlappingBuildsAreNotProofOfAnOwner() {
        val child = nestedProject().resolve("src/support")
        child.resolve("src/main/java").createDirectories()
        child.resolve("src/main/java/Stub.java").writeText("class Stub {}")
        child.resolve("settings.gradle").writeText("rootProject.name = 'overlap'")
        child.resolve("build.gradle").writeText("// witness")
        check(sample)
    }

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
