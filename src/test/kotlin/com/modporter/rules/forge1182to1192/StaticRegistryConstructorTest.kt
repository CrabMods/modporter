package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.ProjectCopy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class StaticRegistryConstructorTest {
    @TempDir lateinit var root: Path
    private val file get() = root.resolve("src/main/java/orchard/Pair.java")
    private val rule = "forge-typed-registry-handle-rename"
    private val invocation = "new Pair<>(ENTITIES, BLOCK_ENTITIES)"
    private val pair = """
        package orchard;

        import static net.minecraftforge.registries.ForgeRegistries.ENTITIES;
        import static net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITIES;

        public class Pair<A, B> {
            public final A first;
            public final B second;

            public Pair(A first, B second) {
                this.first = first;
                this.second = second;
            }

            public static Pair<?, ?> handles() {
                // Keep the import spellings ENTITIES and BLOCK_ENTITIES in comments.
                return new Pair<>(ENTITIES, BLOCK_ENTITIES);
            }
        }
    """.trimIndent() + "\n"

    private fun pass() = ForgeRegistryFieldRenames().withExplicitImports(ProjectCopy.PortOutput())

    private fun accept(source: String, expected: String, edits: Int) {
        Files.createDirectories(file.parent)
        Files.writeString(file, source)
        val pass = pass()
        val preview = pass.analyze(root)
        assertTrue(preview.skipped.isEmpty())
        assertEquals(List(edits) { rule }, preview.acceptedMatches)
        assertEquals(edits, preview.changeCount)
        assertEquals(source, Files.readString(file))
        assertEquals(preview, pass.apply(root))
        assertEquals(expected, Files.readString(file))
        val done = pass.apply(root)
        assertTrue(done.changes.isEmpty() && done.skipped.isEmpty() && done.acceptedMatches.isEmpty())
        assertEquals(expected, Files.readString(file))
    }

    private fun hold(source: String) {
        assertTrue(source != pair)
        Files.createDirectories(file.parent)
        Files.writeString(file, source)
        val pass = pass()
        val preview = pass.analyze(root)
        assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty())
        assertTrue(preview.skipped.single().contains("unproved explicit Forge registry import"))
        assertEquals(source, Files.readString(file))
        assertEquals(preview, pass.apply(root))
        assertEquals(source, Files.readString(file))
    }

    @Test fun directValuesMoveWithBothImportsButNotTheComment() {
        val expected = pair.replace("ForgeRegistries.ENTITIES;", "ForgeRegistries.ENTITY_TYPES;")
            .replace("ForgeRegistries.BLOCK_ENTITIES;", "ForgeRegistries.BLOCK_ENTITY_TYPES;")
            .replace(invocation, "new Pair<>(ENTITY_TYPES, BLOCK_ENTITY_TYPES)")
        accept(pair, expected, 4)
    }

    @Test fun aSingleUnboundedValueAlsoWorks() {
        val source = """
            package orchard;
            import static net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITIES;
            class Pair<V> {
                final V value;
                Pair(V value) { this.value = value; }
                static Pair<?> read() { return new Pair<>(BLOCK_ENTITIES); }
            }
        """.trimIndent()
        accept(source, source.replace("BLOCK_ENTITIES", "BLOCK_ENTITY_TYPES"), 2)
    }

    @Test fun nestedOrNonDirectFormsKeepBothImportsUnchanged() {
        for (expression in listOf(
            "new Pair<>(ENTITIES, (BLOCK_ENTITIES))",
            "new Pair<>(ENTITIES, BLOCK_ENTITIES) {}",
            "new orchard.Pair<>(ENTITIES, BLOCK_ENTITIES)",
            "java.util.Objects.requireNonNull($invocation)",
            "new Pair<Object, Object>(ENTITIES, BLOCK_ENTITIES)",
            "new Pair<>(ENTITIES, BLOCK_ENTITIES == null ? ENTITIES : BLOCK_ENTITIES)",
        )) hold(pair.replace(invocation, expression))
    }

    @Test fun overloadsBoundsAndUncertainInferenceStayOut() {
        hold(pair.replace("    public Pair(", "    public Pair(A first) { this(first, null); }\n    public Pair("))
        hold(pair.replace("class Pair<A, B>", "class Pair<A extends Object, B>"))
        hold(pair.replace("A first, B second", "B second, A first"))
        hold(pair.replace("A first, B second", "A first, B... second").replace("= second;", "= second[0];"))
        hold(pair.replace("public static Pair", "public static <X> Pair"))
        hold(pair.replace("public Pair(", "public <X> Pair("))
    }

    @Test fun aLocalFieldOrADestinationNameBlocksTheCohort() {
        for (name in listOf("ENTITIES", "BLOCK_ENTITIES", "ENTITY_TYPES", "BLOCK_ENTITY_TYPES"))
            hold(pair.replace("public final A first;", "static Object $name;\n    public final A first;"))
    }
}
