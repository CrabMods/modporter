package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192WildcardArraysTest {
    @TempDir lateinit var root: Path
    private val api = "package example; interface Cell<T> {}"
    private val parent = "package example; class Parent<E> {}"
    private val concrete = "package example; class NumberCell implements Cell<Integer> {}"
    private val generic = "package example; class Box<E> extends Parent<E> implements Cell<E> {}"
    private val host = """
        package example;
        class Grid {
            final Cell<?>[] cells;
            final Box<String> key = new Box<>();
            final NumberCell value = new NumberCell();

            Grid() {
                cells = new Cell[]{key, value, key};
            }
        }
    """.trimIndent()

    private fun check(
        text: String = host, target: String = api, base: String = parent,
        box: String = generic, number: String = concrete, after: String = text,
    ) {
        val main = root.resolve("src/main/java/example").createDirectories()
        val file = main.resolve("Grid.java")
        val inputs = mapOf(
            file to text, main.resolve("Cell.java") to target, main.resolve("Parent.java") to base,
            main.resolve("Box.java") to box, main.resolve("NumberCell.java") to number,
        )
        for ((path, body) in inputs) path.writeText(body)
        val rule = Forge1192WildcardArrays
        val preview = rule.analyze(root)
        assertEquals(inputs, inputs.mapValues { it.key.readText() })
        val result = rule.apply(root)
        assertTrue(preview.refusals.isEmpty() && result.refusals.isEmpty())
        assertEquals(preview.changes, result.changes)
        assertEquals(if (text == after) 0 else 1, result.changes.size)
        assertEquals(inputs + (file to after), inputs.mapValues { it.key.readText() })
        assertTrue(rule.analyze(root).changes.isEmpty())
    }

    @Test fun preservesOrderDuplicatesAndAllOtherBytes() {
        check(after = host.replace("new Cell[]", "new Cell<?>[]"))
        val layout = host.replace("new Cell[]", "new\tCell /* keep */ []").replace("\n", "\r\n")
        check(layout, after = layout.replace("Cell /* keep */", "Cell<?> /* keep */"))
    }

    @Test fun explicitConstructorReceiverChangesOnlyTheArrayType() {
        val text = host.replace("cells = new", "this /* here */ .cells = new").replace("\n", "\r\n")
        check(text, after = text.replace("new Cell[]", "new Cell<?>[]"))
    }

    @Test fun rejectsOtherOrQualifiedReceivers() {
        for (field in listOf("Grid.this.cells", "peer.cells", "((Grid) this).cells", "owner().cells"))
            check(host.replace("cells = new", "$field = new"))
    }

    @Test fun explicitReceiverKeepsFieldAndElementProofs() {
        val text = host.replace("cells = new", "this.cells = new")
        check(text.replace("Grid()", "Grid(Box<String> key)"))
        check(text.replace("this.cells =", "NumberCell value = this.value; this.cells ="))
        check(text.replace("this.cells =", "Cell<?>[] cells = null; this.cells ="))
        check(text.replace("{key, value, key}", "{this.key, value, key}"))
        check(text.replace("final Cell<?>[] cells;", "final Cell<?>[] cells = null;"))
        check(text.replace("final Cell", "Cell"))
        check(text.replace("Cell<?>", "Cell<? extends Number>"))
    }

    @Test fun skipsBoundedNonGenericOrConcreteArrays() {
        for (argument in listOf("<? extends Number>", "<? super String>", "<Integer>", "", "<T>"))
            check(host.replace("Cell<?>", "Cell$argument"))
        check(target = api.replace("Cell<T>", "Cell<T extends Number>"))
        check(target = api.replace("Cell<T>", "Cell<K, V>"))
        check(host.replace("new Cell[]", "new Cell<?>[]"))
    }

    @Test fun doesNotRetargetInferredOrOtherInitializers() {
        check(host.replace("cells = new Cell", "var local = new Cell"))
        for (value in listOf("new Box<>()", "factory()", "null", "this.key", "key.get()", "true ? key : key"))
            check(host.replace("{key, value, key}", "{$value, value, key}"))
        check(host.replace("new Cell[]", "new NumberCell[]"))
        check(host.replace("new Cell[]", "new Cell[][]"))
    }

    @Test fun requiresUnshadowedInstanceFields() {
        check(host.replace("Grid()", "Grid(Box<String> key)"))
        check(host.replace("cells = new", "NumberCell value = null; cells = new"))
        check(host.replace("final NumberCell", "NumberCell"))
        check(host.replace("final Box", "static final Box"))
        check(host.replace("final Cell", "Cell"))
        check(host.replace("class Grid {", "class Grid { interface Cell<T> {}"))
        check(host.replace("Grid()", "<Cell> Grid()"))
    }

    @Test fun doesNotAssumeExternalOrImplicitOwnership() {
        check(target = api.replace("example", "other"))
        check(host.replace("package example;", "package example; import other.Cell;"))
        check(host.replace("package example;", "package example; import other.*;"))
        check(box = generic.replace("package example;", "package example; import other.Cell;"))
        check(number = concrete.replace("implements Cell<Integer>", "implements other.Cell<Integer>"))
        check(box = generic.replace("implements Cell<E>", "implements Cell"))
    }

    @Test fun requiresClosedDirectImplementations() {
        check(host.replace("class Grid", "class Grid extends Parent<String>"))
        check(box = generic.replace("Parent<E>", "external.Parent<E>"))
        check(base = parent.replace("Parent<E>", "Parent<E> extends Foreign"))
        check(base = parent.replace("Parent<E>", "Parent<E> implements Other"))
        check(box = generic.replace("implements Cell<E>", ""))
        check(host.replace("Box<String>", "Box"))
    }

    @Test fun peerPackageDeclarationEvenUnderAnotherNameBlocksTheGraph() {
        val other = root.resolve("src/other/java/misplaced/Other.java")
        other.parent.createDirectories()
        other.writeText(api)
        check()
        assertEquals(api, other.readText())
    }

    @Test fun commentsAndLiteralTextRemainData() {
        check(host.replace("cells = new Cell[]{key, value, key};",
            "String note = \"cells = new Cell[]{key, value, key};\"; cells = null;"))
    }
}
