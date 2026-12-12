package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PrivatePlayerTransitionActorTest {
    @TempDir lateinit var work: Path
    private val graphRoot get() = work.resolve("src/main/java")
    private val original = """
        package probe;
        import net.minecraftforge.common.MinecraftForge;
        import net.minecraftforge.event.entity.player.PlayerEvent;
        import net.minecraftforge.event.entity.player.PlayerEvent.PlayerRespawnEvent;
        import net.minecraftforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent;
        import net.minecraftforge.eventbus.api.EventPriority;
        final class Callbacks {
            static void register() {
                MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGH,true,PlayerEvent.PlayerLoggedInEvent.class,Callbacks::login);
                MinecraftForge.EVENT_BUS.addListener(EventPriority.LOW,true,PlayerRespawnEvent.class,Callbacks::spawn);
                MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST,true,PlayerChangedDimensionEvent.class,Callbacks::travel);
            }
            private static void login(PlayerEvent.PlayerLoggedInEvent e) {
                if (e.getClass()!=PlayerEvent.PlayerLoggedInEvent.class) return;
                var player = e./* actor */getPlayer();
            }
            private static void spawn(PlayerRespawnEvent e) {
                if (e.getClass()!=PlayerRespawnEvent.class) { return; }
                if (e.isEndConquered()) { var actor = e.getPlayer(); }
            }
            private static void travel(PlayerChangedDimensionEvent e) {
                if (e.getClass()!=PlayerChangedDimensionEvent.class) return;
                if (e.getFrom()!=e.getTo()) { var actor = e.getPlayer(); }
            }
        }
    """.trimIndent()
    private fun write(path: String, text: String): Path {
        val file = graphRoot.resolve(path)
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }
    private fun sha(file: Path) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))
    private fun sdk(): Pair<Path, Path> {
        val before = System.getProperty("modporter.test.playerTransitionOldManifest")
        val after = System.getProperty("modporter.test.playerTransitionTargetManifest")
        assumeTrue(before != null && after != null, "Supply the verified Forge 40.3.0 and 43.5.0 manifests")
        return Path.of(before) to Path.of(after)
    }
    private fun request(old: Path, target: Path) =
        TypedCraftResultGetterOptIn.Request("forge-typed-private-player-transition-actor",
            TypedCraftResultGetterOptIn(listOf(sha(old), old, sha(target), target).joinToString("\t"),
                TypedCraftResultGetterOptIn.Scope.PLAYER_TRANSITIONS))

    @Test fun aManifestHashAloneDoesNotAdmitAnSdk() {
        val empty = Files.write(work.resolve("empty.tsv"), byteArrayOf())
        for (old in listOf(true, false)) {
            assertThrows(IllegalArgumentException::class.java) {
                HistoricRegistryAndTickClasspath.admitPlayerTransitions(empty, sha(empty), old)
            }
        }
    }

    @Test fun defaultAndOptInOwnOnlyTheirRespectivePlayerCases() {
        val file = write("probe/Callbacks.java", original)
        assertTrue(ForgeEventAccessors().apply(work).skipped.any { "unverified PlayerEvent" in it })
        val selected = ForgeEventAccessors.withVerifiedCallbackProfiles(false, false, null, false, false, false, true)
        assertTrue(selected.analyze(work).skipped.isEmpty())
        assertTrue(selected.apply(work).changes.isEmpty())
        assertEquals(original, Files.readString(file))
        write("probe/Tracker.java", """
            package probe;
            import net.minecraftforge.event.entity.player.PlayerEvent;
            class Tracker { Object track(PlayerEvent.StartTracking x) { return x.getPlayer(); } }
        """.trimIndent())
        assertTrue(selected.apply(work).skipped.single().contains("unverified PlayerEvent"))
    }

    @Test fun threeTypedCallbacksMustRebindOnTheSameFrozenGraph() {
        val (old, target) = sdk()
        val file = write("probe/Callbacks.java", original)
        val request = request(old, target)
        val graph = HistoricJavaAttribution.freezeAnchored(graphRoot)
        val audit = TypedCraftResultGetterOptIn.inspectPeers(graphRoot, graph, listOf(request))
        val observations = audit.plans.getValue(request.rule).observations
        assertEquals(3, observations.size)
        assertTrue(observations.all { it.admitted() && it.getterKeys() == listOf("getPlayer") })
        val post = StringBuilder(original)
        val edits = observations.flatMap { it.edits() }
        for (edit in edits.sortedByDescending { it.start() }) {
            assertEquals(edit.before(), post.substring(edit.start(), edit.end()))
            post.replace(edit.start(), edit.end(), edit.after())
        }
        assertEquals(original.replace("getPlayer()", "getEntity()"), post.toString())
        val staged = mapOf(edits.first().path() to HistoricJavaAttribution.Postimage(edits.first().sha(), post.toString()))
        assertEquals(1, TypedCraftResultGetterOptIn.verifyPeers(graphRoot, graph, listOf(request), audit.plans, staged))
        assertEquals(original, Files.readString(file))
        val changed = post.toString().replace("HIGH,true", "HIGH,false")
        val wrong = mapOf(edits.first().path() to HistoricJavaAttribution.Postimage(edits.first().sha(), changed))
        assertThrows(IllegalArgumentException::class.java) {
            TypedCraftResultGetterOptIn.verifyPeers(graphRoot, graph, listOf(request), audit.plans, wrong)
        }
        write("other/Extra.java", "package other; class Extra {}")
        assertThrows(IllegalArgumentException::class.java) {
            TypedCraftResultGetterOptIn.verifyPeers(graphRoot, graph, listOf(request), audit.plans, staged)
        }
        assertEquals(original, Files.readString(file))
    }

    @Test fun noUnverifiedReceiverCancellationOrDeferredRead() {
        val (old, _) = sdk()
        val cp = HistoricRegistryAndTickClasspath.admitPlayerTransitions(old, sha(old), true)
        for (bad in listOf(
            original.replace("HIGH,true", "HIGH,false"),
            original.replace("private static void login", "public static void login"),
            original.replace("if (e.getClass()!=PlayerEvent.PlayerLoggedInEvent.class) return;", ""),
            original.replace("var player = e.", "var other = e; var player = other."),
            original.replace("var player = e.", "var oldOverload = e.getEntity(); var player = e."),
            original.replace("var player = e.", "java.util.function.Supplier<Object> later = () -> e."),
            original.replace("var player = e.", "if(e.isCanceled()) return; var player = e."),
            original.replace("var player = e.", "e=null; var player = e."),
            original.replace("var player = e.", "int value = net.minecraft.world.entity.player.Player.f_150082_; var player = e."),
            original + "\nclass Other { java.util.function.Function<PlayerRespawnEvent,Object> read=PlayerRespawnEvent::getPlayer; }"
        )) {
            val file = write("probe/Callbacks.java", bad)
            val findings = HistoricJavaAttribution.compile(graphRoot, cp, HistoricJavaAttribution.freezeAnchored(graphRoot),
                true, "Historical negative must attribute") { TypedCraftResultGetterReview.inspectPlayerTransitions(it, false) }
            assertTrue(findings.any { !it.admitted() && it.edits().isEmpty() }, bad)
            assertEquals(bad, Files.readString(file))
        }
    }

    @Test fun originalAndTargetArtifactsCannotBeSwappedOrExtended() {
        val (old, target) = sdk()
        assertThrows(IllegalArgumentException::class.java) {
            HistoricRegistryAndTickClasspath.admitPlayerTransitions(target, sha(target), true)
        }
        val extra = Files.writeString(work.resolve("extra.tsv"),
            Files.readString(old).trimEnd() + "\n" + Files.readAllLines(target).first() + "\n")
        assertThrows(IllegalArgumentException::class.java) {
            HistoricRegistryAndTickClasspath.admitPlayerTransitions(extra, sha(extra), true)
        }
        val source = write("probe/Callbacks.java", original)
        val graph = HistoricJavaAttribution.freezeAnchored(graphRoot)
        Files.createDirectories(work.resolve("src/generated/java"))
        assertThrows(IllegalArgumentException::class.java) {
            TypedCraftResultGetterOptIn.inspectPeers(graphRoot, graph, listOf(request(old, target)))
        }
        assertEquals(original, Files.readString(source))
    }
}

