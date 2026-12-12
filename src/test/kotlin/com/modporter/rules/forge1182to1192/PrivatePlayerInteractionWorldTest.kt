package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PrivatePlayerInteractionWorldTest {
    @TempDir lateinit var work: Path
    private val root get() = work.resolve("src/main/java")
    private val source = """
        package fixture;
        import net.minecraftforge.common.MinecraftForge;
        import net.minecraftforge.eventbus.api.EventPriority;
        import net.minecraftforge.event.entity.player.PlayerInteractEvent;
        final class Delivery {
            static void bind() {
                MinecraftForge.EVENT_BUS.addListener(EventPriority.LOW,true,PlayerInteractEvent.RightClickBlock.class,Delivery::block);
                MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGH,true,PlayerInteractEvent.EntityInteract.class,Delivery::entity);
            }
            private static void block(PlayerInteractEvent.RightClickBlock e) {
                if (e.getClass()!=PlayerInteractEvent.RightClickBlock.class) return;
                var actor = e.getPlayer();
                if (actor != null && e.getHitVec() != null) {
                    var world = e./* original */getWorld /* call */ ();
                }
            }
            private static void entity(PlayerInteractEvent.EntityInteract e) {
                if (e.getClass()!=PlayerInteractEvent.EntityInteract.class) { return; }
                if (e.getTarget()!=null) { var level = e.getWorld(); }
            }
        }
    """.trimIndent()
    private fun write(text: String): Path {
        val file = root.resolve("fixture/Delivery.java")
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }
    private fun sha(file: Path) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))
    private fun sdk(): Pair<Path,Path> {
        val a = System.getProperty("modporter.test.playerInteractionOldManifest")
        val b = System.getProperty("modporter.test.playerInteractionTargetManifest")
        assumeTrue(a != null && b != null, "Supply the two four-role Forge player interaction manifests")
        return Path.of(a) to Path.of(b)
    }
    private fun request(old: Path, target: Path) =
        TypedCraftResultGetterOptIn.Request("forge-typed-private-player-interaction-world",
            TypedCraftResultGetterOptIn(listOf(sha(old),old,sha(target),target).joinToString("\t"),
                TypedCraftResultGetterOptIn.Scope.PLAYER_INTERACTIONS))

    @Test fun defaultLeavesAnUnprovedInteractionAloneEvenForTheExactDeclaredType() {
        val file = write(source)
        val dry = ForgeEventAccessors().analyze(work)
        val run = ForgeEventAccessors().apply(work)
        assertTrue(dry.changes.isEmpty() && run.changes.isEmpty())
        assertEquals(dry.skipped, run.skipped)
        assertTrue(run.skipped.single().contains("unverified PlayerInteractEvent"))
        assertEquals(source, Files.readString(file))
        val delegate = ForgeEventAccessors.withVerifiedCallbackProfiles(false,false,null,false,false,false,false,true)
        assertTrue(delegate.analyze(work).skipped.isEmpty())
        assertTrue(delegate.apply(work).changes.isEmpty())
        assertEquals(source, Files.readString(file))
    }

    @Test fun originalVirtualWorldIsNotTheTargetFieldAndOrderIsChecked() {
        val (old,target) = sdk()
        val file = write(source)
        val graph = HistoricJavaAttribution.freezeAnchored(root)
        val request = request(old,target)
        val inspection = TypedCraftResultGetterOptIn.inspectPeers(root,graph,listOf(request))
        val observations = inspection.plans.getValue(request.rule).observations
        assertTrue(observations.all { it.admitted() })
        assertEquals(listOf(listOf("getPlayer","getWorld"),listOf("getWorld")), observations.map { it.getterKeys() })
        val edits = observations.flatMap { it.edits() }
        assertEquals(3, edits.size)
        val post = StringBuilder(source)
        for (edit in edits.sortedByDescending { it.start() }) {
            assertEquals(edit.before(),post.substring(edit.start(),edit.end()))
            post.replace(edit.start(),edit.end(),edit.after())
        }
        val expected = source.replace("getWorld","getEntity().getCommandSenderWorld").replace("getPlayer","getEntity")
        assertEquals(expected,post.toString())
        fun verify(text: String): Int {
            val first = edits.first()
            val staged = mapOf(first.path() to HistoricJavaAttribution.Postimage(first.sha(),text))
            return TypedCraftResultGetterOptIn.verifyPeers(root,graph,listOf(request),inspection.plans,staged)
        }
        assertEquals(1,verify(expected))
        // All three wrong postimages still type-check. A compiler success is not sufficient.
        for (wrong in listOf(
            expected.replace("getEntity().getCommandSenderWorld", "getLevel"),
            expected.replaceFirst("getEntity().getCommandSenderWorld", "getEntity"),
            expected.replace("var actor = e.getEntity();","var actor = e.getEntity().getCommandSenderWorld();")
        )) assertThrows(IllegalArgumentException::class.java) { verify(wrong) }
        assertEquals(source, Files.readString(file))
    }

    @Test fun aliasesSubtypeReferencesAndForeignMinecraftMembersAreNotEvidence() {
        val (old,_) = sdk()
        val cp = HistoricRegistryAndTickClasspath.admitPlayerInteractions(old,sha(old),true)
        for (bad in listOf(
            source.replace("LOW,true","LOW,false"),
            source.replace("if (e.getClass()!=PlayerInteractEvent.RightClickBlock.class) return;",""),
            source.replace("var world = e.", "var other = e; var world = other."),
            source.replace("var actor = ", "var old = e.getEntity(); var actor = "),
            source.replace("var actor = ", "var side = e.getItemStack(); var actor = "),
            source.replace("var actor = ", "if (e.isCanceled()) return; var actor = "),
            source.replace("var actor = ", "var another = e.getPlayer().getCommandSenderWorld(); var actor = "),
            source.replace("var world = e.", "java.util.function.Supplier<Object> s = () -> e."),
            source + "\nclass Other { java.util.function.Function<PlayerInteractEvent,Object> m=PlayerInteractEvent::getWorld; }",
            source + "\nclass Child extends PlayerInteractEvent.RightClickItem { Child(){super(null,null);} Object leak(){return getWorld();} }"
        )) {
            val file = write(bad)
            val observations = HistoricJavaAttribution.compile(root,cp,HistoricJavaAttribution.freezeAnchored(root),true,
                "The negative must type-check on the real old SDK") { TypedCraftResultGetterReview.inspectPlayerInteractions(it,false) }
            assertTrue(observations.any { !it.admitted() && it.edits().isEmpty() },bad)
            assertEquals(bad, Files.readString(file))
        }
    }

    @Test fun theNamedProjectionHasItsOwnRoleAndCannotBeDroppedSwappedOrExtended() {
        val (old,target) = sdk()
        for ((a,b,isOld) in listOf(Triple(old,target,true),Triple(target,old,false))) {
            val rows = Files.readAllLines(a)
            val other = Files.readAllLines(b)
            assertEquals(4,HistoricRegistryAndTickClasspath.admitPlayerInteractions(a,sha(a),isOld).size)
            assertThrows(IllegalArgumentException::class.java) {
                HistoricRegistryAndTickClasspath.admitPlayerTransitions(a,sha(a),isOld)
            }
            for (bad in listOf(rows.drop(1),listOf(other.first()) + rows.drop(1),rows + other.last(),rows.reversed())) {
                val p = Files.write(work.resolve("bad.tsv"),bad)
                assertThrows(IllegalArgumentException::class.java) {
                    HistoricRegistryAndTickClasspath.admitPlayerInteractions(p,sha(p),isOld)
                }
            }
        }
    }
}

