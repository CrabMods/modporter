package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192EntityRecordScopeTest {
    @TempDir lateinit var root: Path
    private val pass = Forge1192EntityLevelAccess
    private val body = """
        package example;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.server.level.ServerPlayer;
        class Bag {
            private record Observation(long tick) {
                long age(Entity e) { return e.level().getGameTime() - tick; }
                Object check(ServerPlayer p) { return dispatch(p/*keep*/.level()); }
            }
        }
    """.trimIndent()
    private fun file(name: String, code: String = body, set: String = "main") =
        root.resolve("src/$set/java/example/$name.java").also {
            it.parent.createDirectories()
            it.writeText(code)
        }
    private fun rejectUnchanged(vararg files: Path) {
        val before = files.map { it.readText() }
        val dry = pass.analyze(root)
        assertEquals(dry, pass.apply(root))
        assertEquals(0, dry.changeCount)
        assertTrue(dry.refusals.isNotEmpty() || dry.errors.isNotEmpty())
        assertEquals(before, files.map { it.readText() })
    }

    @Test fun nestedPlainRecordWithReadOnlySiblingSourceSet() {
        val text = body.replace("    ", "\t").replace("\n", "\r\n")
        val f = file("Bag", text)
        val p = file("Peer", body.replace("Bag", "Peer"), "extraChecks")
        val expected = text.replace("e.level()", "e.getLevel()")
            .replace("p/*keep*/.level()", "((net.minecraft.world.entity.Entity) p)/*keep*/.getLevel()")
        val dry = pass.analyze(root)
        assertEquals(text, f.readText())
        assertEquals(2, dry.changeCount)
        assertTrue(dry.refusals.isEmpty())
        assertEquals(dry, pass.apply(root))
        assertEquals(expected, f.readText())
        assertEquals(body.replace("Bag", "Peer"), p.readText())
        assertEquals(0, pass.apply(root).changeCount)
    }

    @Test fun recordComponentsImplicitAccessorsAndCompactConstructorsAreNotMethodBindings() {
        val f = file("RecordBoundary", """
            package example;
            import net.minecraft.world.entity.Entity;
            record RecordBoundary(Entity e) {
                RecordBoundary { e.level(); }
                Object read() { return e.level(); }
                Object readAgain() { return e().level(); }
                Object local(Entity tested) { return tested.level(); }
            }
        """.trimIndent())
        val before = f.readText()
        assertEquals(1, pass.apply(root).changeCount)
        assertEquals(before.replace("tested.level()", "tested.getLevel()"), f.readText())
    }

    @Test fun inheritedNestedNamesRejectTheEntireLexicalFileOnly() {
        val checked = file("Bag")
        val held = file("Blocked", body.replace("Bag", "Blocked")
            .replace("private record", "Object earlier(Entity z) { return z.level(); } private record")
            .replace("(long tick)", "(long tick) implements Foreign"))
        val snapshot = held.readText()
        val dry = pass.analyze(root)
        assertEquals(2, dry.changeCount)
        assertEquals(1, dry.refusals.size)
        assertEquals(dry, pass.apply(root))
        assertTrue(checked.readText().contains("e.getLevel()"))
        assertEquals(snapshot, held.readText())
    }

    @Test fun malformedOrMisplacedPeerAndVirtualDispatchBlockAllFiles() {
        val f = file("Bag")
        val p = file("Other", "package example; class Other {}", "checks")
        for (text in listOf(
            "package other; class Other {}",
            "package example; class Other { ",
            "package example; class Other extends Cow { Object getLevel(){return null;} }",
            "package example; class Other extends A {} class Last extends Other { Object level(){return null;} }",
            "package example; class Other { Object e = new Entity() { Object getLevel(){return null;} }; }",
            "package example; class net {}",
            "package example; class java {}",
        )) {
            p.writeText(text)
            rejectUnchanged(f, p)
        }
    }

    @Test fun selectorAndVirtualMixinConflictsCannotHideOutsideTheHierarchy() {
        val f = file("Bag")
        val p = file("Other", "", "checks")
        for (selector in listOf(
            "@Shadow abstract Object getLevel();",
            "@Inject(method=\"level\") void other(){}",
            "@Inject(method=\"Lnet/minecraft/world/entity/Entity;getLevel()Lnet/minecraft/world/level/Level;\") void other(){}",
            "@Inject(method=SELECTOR) void other(){}",
            "@Inject(method={\"other\",\"level\"}) void other(){}",
            "@Inject(method=\"m_9236_\") void other(){}",
            "@Inject(method=\"*\") void other(){}",
            "@Inject(method=\"tick\",at=@At(target=\"getLevel()V\")) void other(){}",
        )) {
            p.writeText("package example; @Mixin(Entity.class) abstract class Other { $selector }")
            rejectUnchanged(f, p)
        }
    }

    @Test fun mixinCallSitesNeedSeparateRemappingProofButDisjointLiteralSelectorsDoNotOverride() {
        val f = file("Bag")
        val held = file("Alt", body.replace("class Bag", "@Mixin(Foreign.class) class Alt")
            .replace("long age", "@Inject(method=\"tick\") long age"))
        val before = held.readText()
        val result = pass.apply(root)
        assertEquals(1, result.refusals.size)
        assertEquals(2, result.changeCount)
        assertEquals(before, held.readText())
        assertTrue(f.readText().contains("e.getLevel()"))
    }

    @Test fun duplicateRecordOwnerAndChangedPeerNeverPublish() {
        val f = file("Bag")
        val p = file("Other", "package example; class Other {}", "test")
        val graph = requireNotNull(Forge1192JavaSources.snapshotWithPeers(root))
        p.writeText("package example; class Other extends Entity { Object getLevel(){return null;} }")
        assertTrue(!Forge1192JavaSources.publishMainWithPeers(root, graph, mapOf(f to "stale")))
        assertEquals(body, f.readText())
        val alias = root.resolve("src/test/java/java/lang/Record.java")
        alias.parent.createDirectories()
        alias.writeText("package java.lang; public class Record {}")
        p.writeText("package example; class Other {}")
        rejectUnchanged(f, p, alias)
        Files.delete(alias)
        val link = alias.parent.resolve("Peer.java")
        Files.createSymbolicLink(link, p)
        rejectUnchanged(f, p)
    }
}
