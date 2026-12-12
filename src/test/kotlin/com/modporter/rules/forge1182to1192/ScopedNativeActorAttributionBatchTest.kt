package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ScopedNativeActorAttributionBatchTest {
    @TempDir
    lateinit var root: Path

    private fun sha(p: Path): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))

    private fun sdk(): Pair<Path, Path> {
        val old = System.getProperty("modporter.test.craftedResultOldManifest")
        val target = System.getProperty("modporter.test.craftedResultTargetManifest")
        assumeTrue(old != null && target != null, "verified stock Forge compiler manifests were not supplied")
        return Path.of(old) to Path.of(target)
    }

    private fun req(scope: TypedCraftResultGetterOptIn.Scope, old: Path, target: Path, targetSha: String = sha(target)) =
        TypedCraftResultGetterOptIn.Request(scope.label,
            TypedCraftResultGetterOptIn(listOf(sha(old), old.toString(), targetSha, target.toString()).joinToString("\t"), scope))

    // The stock server manifest is shared by these four scopes only. Joined transition
    // operands are independently pinned and must never be accepted as that server SDK.
    private val serverScopes = listOf(TypedCraftResultGetterOptIn.Scope.CRAFT,
        TypedCraftResultGetterOptIn.Scope.DAMAGE, TypedCraftResultGetterOptIn.Scope.FINAL_DAMAGE,
        TypedCraftResultGetterOptIn.Scope.ANVIL)

    private fun source(): Path {
        val src = root.resolve("src/main/java/fixture/Callbacks.java")
        Files.createDirectories(src.parent)
        Files.writeString(src, """
            package fixture;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.eventbus.api.EventPriority;
            import net.minecraftforge.event.entity.player.PlayerEvent.ItemCraftedEvent;
            import net.minecraftforge.event.entity.living.LivingAttackEvent;
            import net.minecraftforge.event.entity.living.LivingDamageEvent;
            import net.minecraftforge.event.entity.player.AnvilRepairEvent;
            final class Callbacks {
              private static void install() {
                MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGH,true,ItemCraftedEvent.class,Callbacks::craft);
                MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL,false,LivingAttackEvent.class,Callbacks::damage);
                MinecraftForge.EVENT_BUS.addListener(EventPriority.LOW,true,AnvilRepairEvent.class,Callbacks::anvil);
                MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL,true,LivingDamageEvent.class,Callbacks::finalDamage);
              }
              private static void craft(ItemCraftedEvent e) {
                if (e.getClass() != ItemCraftedEvent.class) return;
                var player=e.getPlayer();
              }
              private static void damage(LivingAttackEvent e) {
                if (e.getClass() != LivingAttackEvent.class) return;
                var actor=e.getEntityLiving();
              }
              private static void finalDamage(LivingDamageEvent e) {
                if (e.getClass() != LivingDamageEvent.class) return;
                var actor=e.getEntityLiving();
              }
              private static void anvil(AnvilRepairEvent e) {
                if (e.getClass() != AnvilRepairEvent.class) return;
                var left=e.getItemInput();
              }
            }
        """.trimIndent())
        return src
    }

    private fun post(src: Path, inspection: TypedCraftResultGetterOptIn.Inspection):
        Map<String, HistoricJavaAttribution.Postimage> {
        val edits = inspection.plans.values.flatMap { p -> p.observations.flatMap { it.edits() } }
        assertEquals(4, edits.size)
        val document = StringBuilder(Files.readString(src))
        for (edit in edits.sortedByDescending { it.start() }) {
            assertEquals(edit.before(), document.substring(edit.start(), edit.end()))
            document.replace(edit.start(), edit.end(), edit.after())
        }
        return mapOf(edits.first().path() to HistoricJavaAttribution.Postimage(edits.first().sha(), document.toString()))
    }

    @Test
    fun `immutable exact authority shares only the compiler not per-scope eligibility`() {
        val (old, target) = sdk()
        val src = source()
        val original = Files.readString(src)
        val graph = HistoricJavaAttribution.freezeAnchored(root)
        val scopes = serverScopes
        val matching = scopes.map { req(it, old, target) }
        val shared = TypedCraftResultGetterOptIn.inspectPeers(root, graph, matching)
        assertEquals(1, shared.originalCompilations)
        val output = post(src, shared)
        assertEquals(1, TypedCraftResultGetterOptIn.verifyPeers(root, graph, matching, shared.plans, output))

        val copyOld = Files.copy(old, root.resolve("copy-old.tsv"))
        val copyTarget = Files.copy(target, root.resolve("copy-target.tsv"))
        val split = listOf(req(scopes[0], old, target), req(scopes[1], copyOld, target), req(scopes[2], old, copyTarget),
            req(scopes[3], old, target))
        val alone = TypedCraftResultGetterOptIn.inspectPeers(root, graph, split)
        assertEquals(3, alone.originalCompilations)
        assertEquals(shared.plans.mapValues { it.value.observations }, alone.plans.mapValues { it.value.observations })
        assertEquals(output, post(src, alone))
        assertEquals(3, TypedCraftResultGetterOptIn.verifyPeers(root, graph, split, alone.plans, output))
        assertEquals(original, Files.readString(src))
    }

    @Test
    fun `late authority refusal and edition drift fail before committing any file`() {
        val (old, target) = sdk()
        val src = source()
        val original = Files.readString(src)
        val graph = HistoricJavaAttribution.freezeAnchored(root)
        val scopes = serverScopes
        val wrong = scopes.map { req(it, old, target, if (it == scopes.last()) "0".repeat(64) else sha(target)) }
        val refusal = assertThrows(IllegalArgumentException::class.java) {
            TypedCraftResultGetterOptIn.inspectPeers(root, graph, wrong)
        }
        assertTrue(refusal.message.orEmpty().contains("anvil-repair") && refusal.message.orEmpty().contains("digest"))
        assertEquals(original, Files.readString(src))
        val valid = scopes.map { req(it, old, target) }
        val inspection = TypedCraftResultGetterOptIn.inspectPeers(root, graph, valid)
        val planned = post(src, inspection)
        Files.writeString(src, original + "\n// a concurrent benign source edit")
        assertThrows(IllegalArgumentException::class.java) {
            TypedCraftResultGetterOptIn.verifyPeers(root, graph, valid, inspection.plans, planned)
        }
        assertEquals(original + "\n// a concurrent benign source edit", Files.readString(src))
    }
}
