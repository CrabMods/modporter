package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122SharedDirectionTest {
    @TempDir lateinit var root: Path
    private val java get() = root.resolve("src/main/java/example")
    private val carrier get() = java.resolve("Catalog.java")
    private val peer get() = java.resolve("Peer.java")
    private val cursor get() = java.resolve("Cursor.java")
    private val resources get() = root.resolve("src/main/resources")
    private val at get() = resources.resolve("META-INF/accesstransformer.cfg")
    private val language get() = resources.resolve("assets/example/lang/en_us.lang")
    private val json get() = language.resolveSibling("en_us.json")
    private val directive = "public net.minecraft.util.Direction field_82609_l\n"
    private val original = """
        package example;
        import net.minecraft.util.EnumFacing;
        public final class Catalog {
            public static final EnumFacing[] ALL = EnumFacing.VALUES;
            public static final EnumFacing[] ONLY = { EnumFacing.SOUTH };
            public static EnumFacing at(int slot) { return EnumFacing.VALUES[slot]; }
        }
    """.trimIndent()
    private val iterator = """
        package example;
        import java.util.Iterator;
        import net.minecraft.util.EnumFacing;
        public final class Catalog {
            private static class Child extends Cursor<EnumFacing> {
                Child(int n) { super(n); }
                @Override protected EnumFacing read(int slot) { return EnumFacing.VALUES[slot]; }
            }
            public static Iterator<EnumFacing> select(int bits) { return new Child(bits & 15); }
        }
    """.trimIndent()
    private val base = """
        package example;
        abstract class Cursor<T> implements java.util.Iterator<T> {
            private int remaining;
            Cursor(int n) { this.remaining = n; }
            protected abstract T read(int slot);
            public boolean hasNext() { return remaining > 0; }
            public T next() { return read(--remaining); }
        }
    """.trimIndent()

    private val client get() = System.getProperty("modporter.test.direction.client")
    private val server get() = System.getProperty("modporter.test.direction.server")
    private fun project(source: String) = source.replace("EnumFacing.VALUES", "Direction.BY_INDEX")
        .replace("EnumFacing", "Direction")
    private fun write(path: Path, text: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
    }
    private fun direction() = Forge1122StockGeometryPass(Forge1122StockGeometryPass.SHARED_MODE,
        atClient = client, atServer = server)

    private class Late(private val action: () -> Unit) : Forge1122ProjectResourcesPass() {
        override val name = "Observe the installed transaction"
        override val order = 180
        override val scopes = listOf(Scope("test.verify-at") {
            Plan(emptyList(), null, { installed, _ -> if (installed) action() }, { it() })
        })
    }

    private fun together(late: (() -> Unit)? = null) =
        Forge1122ProjectResourcesPass.combine(listOfNotNull(direction(),
            Forge1122ProjectLanguagesPass("closed"), late?.let(::Late)))

    @BeforeEach fun setup() {
        val pins = listOf(Forge1122StockGeometryPass.SERVER, Forge1122StockGeometryPass.CLIENT,
            Forge1122StockGeometryPass.GUAVA, Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(client != null && server != null && pins.all { System.getenv(it) != null },
            "Provide the pinned source ABI, original stock controls and both authentic Forge AT projections")
        write(carrier, original)
        write(language, "example.test=Example\n")
    }

    @Test fun aliasIndexAndDirectiveAreOneIdempotentPlan() {
        val roles = together()
        val preview = roles.analyze(root)
        assertEquals(9, preview.changes.size, preview.refusals.toString())
        assertFalse(Files.exists(at.parent))
        assertFalse(Files.exists(json))
        assertEquals(original, Files.readString(carrier))
        val result = roles.apply(root)
        assertTrue(result.refusals.isEmpty())
        assertEquals(7, result.changes.count { it.file == carrier })
        assertEquals(project(original), Files.readString(carrier))
        assertEquals(directive, Files.readString(at))
        assertTrue(Files.exists(json))
        val again = roles.apply(root)
        assertTrue(again.changes.isEmpty() && again.refusals.isEmpty())
    }

    @Test fun sourceGenericConversionIsAForwarderNotAnObserver() {
        write(carrier, iterator)
        write(cursor, base)
        val result = together().apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(project(iterator), Files.readString(carrier))
        assertEquals(base, Files.readString(cursor))
        assertEquals(directive, Files.readString(at))
    }

    @Test fun erasedParentCannotObserveOrCaptureTheNewComponentClass() {
        write(carrier, iterator)
        for (value in listOf(
            "T t = read(--remaining); if (t.getClass().getName().endsWith(\"Direction\")) return null; return t;",
            "java.util.function.IntFunction<T> f = this::read; return f.apply(--remaining);",
            "if (remaining > 9) return null; return read(--remaining);",
            "T t = read(remaining); return read(--remaining);",
        )) {
            val observed = base.replace("return read(--remaining);", value)
            write(cursor, observed)
            val result = together().apply(root)
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty(), value)
            assertEquals(observed, Files.readString(cursor))
            assertEquals(iterator, Files.readString(carrier))
            assertFalse(Files.exists(at))
            assertFalse(Files.exists(json))
        }
    }

    @Test fun alteredStorageIndexOrInferredPeerMustNotEnableTheTransformer() {
        for (bad in listOf(
            original.replace("[slot]", "[slot++]"),
            original.replace("[slot]", "[slot % 6]"),
            original.replace(" = EnumFacing.VALUES;", " = EnumFacing.values();"),
            original.replace("EnumFacing.VALUES[", "EnumFacing.UP.VALUES["),
            original.replace("EnumFacing.VALUES", "EnumFacing.HORIZONTALS"),
        )) {
            write(carrier, bad)
            val result = together().apply(root)
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty(), bad)
            assertEquals(bad, Files.readString(carrier))
            assertFalse(Files.exists(at))
        }
        write(carrier, original)
        write(peer, "package example; class Peer { Object[] visible = Catalog.ALL; }")
        assertTrue(together().apply(root).refusals.isNotEmpty())
        assertEquals(original, Files.readString(carrier))
        assertFalse(Files.exists(json))
        assertFalse(Files.exists(at))
    }

    @Test fun lateFailureRemovesOnlyNewlyOwnedFiles() {
        for (present in listOf(false, true)) {
            if (present) write(at, directive)
            var entered = false
            val result = together {
                assertTrue(Files.exists(json))
                assertEquals(directive, Files.readString(at))
                assertEquals(project(original), Files.readString(carrier))
                entered = true
                error("Injected late refusal")
            }.apply(root)
            assertTrue(entered && result.changes.isEmpty() && result.refusals.isNotEmpty())
            assertEquals(original, Files.readString(carrier))
            assertFalse(Files.exists(json))
            assertEquals(present, Files.exists(at.parent))
            if (present) assertEquals(directive, Files.readString(at))
        }
    }

    @Test fun changedDeclarationIsNeverDeletedByRollback() {
        val changed = directive + "# concurrent edit\n"
        val result = together { write(at, changed) }.apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty())
        assertEquals(changed, Files.readString(at))
        assertEquals(original, Files.readString(carrier))
        assertFalse(Files.exists(json))
    }

    @Test fun exactRoleBindingsAndLegacyDeclarationsFailClosed() {
        val plain = Forge1122StockGeometryPass(Forge1122StockGeometryPass.MODE, atClient = null, atServer = null)
        assertTrue(plain.apply(root).refusals.isNotEmpty())
        val swapped = Forge1122StockGeometryPass(Forge1122StockGeometryPass.SHARED_MODE,
            atClient = server, atServer = client)
        assertTrue(swapped.apply(root).refusals.isNotEmpty())
        val legacy = resources.resolve("old_at.cfg")
        write(legacy, directive)
        assertTrue(together().apply(root).refusals.isNotEmpty())
        assertEquals(directive, Files.readString(legacy))
        assertFalse(Files.exists(at))
        Files.delete(legacy)
        write(at, directive + "# existing declarations require review\n")
        assertTrue(together().apply(root).refusals.isNotEmpty())
        assertEquals(original, Files.readString(carrier))
        assertEquals(directive + "# existing declarations require review\n", Files.readString(at))
        assertFalse(Files.exists(json))
    }
}
