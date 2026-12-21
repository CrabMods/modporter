package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.PassResult
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122ProjectVariantsTest {
    @TempDir lateinit var project: Path
    private val assets get() = project.resolve("src/main/resources/assets")
    private fun write(relative: String, value: String): Path {
        val path = assets.resolve(relative)
        Files.createDirectories(path.parent)
        return Files.writeString(path, value)
    }
    private fun model(name: String, ns: String = "example") =
        write("$ns/models/block/$name.json", """{"parent":"block/cube_all"}""")
    private fun state(name: String, content: String, ns: String = "example") =
        write("$ns/blockstates/$name.json", content)
    private fun simple(id: String = "example:cube", key: String = "normal") =
        """{"variants":{"$key":{"model":"$id"}}}"""
    private fun parse(source: String) = StockVariantTable.parse(source, "example")

    @Test fun editsOnlySelectorAndModelTokensAndDoesNotDoublePrefix() {
        val text = "{\r\n \"variants\": { \"normal\" : {\"x\":90, \"model\": \"example:base/cube\", " +
            "\"uvlock\":false, \"weight\":1} }\r\n}\n"
        val table = parse(text)
        assertTrue(table.legacy)
        assertEquals(text.replace("\"normal\"", "\"\"").replace("example:base", "example:block/base"), table.text)
        val again = parse(table.text)
        assertFalse(again.legacy)
        assertEquals(table.text, again.text)
        assertEquals(table.models, again.models)
        assertEquals("minecraft:block/cube", parse(simple("cube")).models.single().id)
    }

    @Test fun closedProductPreservesPropertyNamesOrderAndRightAngleRotations() {
        val body = (0..3).flatMap { x ->
            (0..3).map { y ->
                """"a=$x,b=$y":{"y":${y * 90},"x":${x * 90},"model":"example:cube"}"""
            }
        }.joinToString(",")
        val source = """{"variants":{$body}}"""
        val table = parse(source)
        assertEquals(16, table.variants)
        assertEquals(source.replace("example:cube", "example:block/cube"), table.text)
    }

    @Test fun partialOrAmbiguousPropertyTablesStayHeld() {
        val model = """{"model":"example:cube"}"""
        for (keys in listOf(
            listOf("normal", "axis=x"),
            listOf("facing=north"),
            listOf("a=y,b=1", "a=y,b=0", "a=n,b=1"),
            listOf("a=one", "b=two"),
            listOf("b=x,a=2", "b=x,a=1", "b=y,a=2", "b=y,a=1"),
            listOf("a=1,a=2", "a=1,a=3"),
            listOf("a=1|2", "a=3")
        )) {
            val body = keys.joinToString(",") { "\"$it\":$model" }
            assertThrows(IllegalArgumentException::class.java) { parse("""{"variants":{$body}}""") }
        }
    }

    @Test fun duplicatesMarkersCustomLoadersArraysAndUnsafeIdsDoNotBecomeStock() {
        val model = """{"model":"example:cube"}"""
        for (source in listOf(
            """{"variants":{"normal":$model,"normal":$model}}""",
            """{"variants":{"normal":{"model":"example:one","model":"example:cube"}}}""",
            """{"variants":{"normal":{"model":"example:cube","x":90,"x":90}}}""",
            """{"variants":{"normal":$model},"variants":{"normal":$model}}""",
            """{"variants":{"normal":[$model]}}""",
            """{"forge_marker":1,"variants":{"normal":$model}}""",
            """{"multipart":[]}""",
            simple().replace("normal", "nor\\u006dal"),
            simple().replace("\"model\"", "\"loader\":\"example:dynamic\",\"model\""),
            simple().replace("\"model\"", "\"x\":45,\"model\""),
            simple().replace("\"model\"", "\"x\":\"90\",\"model\""),
            simple().replace("\"model\"", "\"uvlock\":true,\"model\""),
            simple().replace("\"model\"", "\"weight\":2,\"model\""),
            simple("other:cube"), simple("x:cube"), simple("example:../cube"), simple("example:Cube"),
            simple("example:a//b"), simple("example:block/cube"), simple("example:cube", "")
        )) {
            assertThrows(IllegalArgumentException::class.java, { parse(source) }, source)
        }
    }

    @Test fun missingModelLinkedFileAndMixedSourceRolesAreRejectedAcrossNamespaces() {
        val first = state("one", simple())
        model("cube")
        val other = state("two", simple("second:cube"), "second")
        assertThrows(IllegalArgumentException::class.java) { StockVariantSnapshot.capture(project) }
        Files.createDirectories(assets.resolve("second/models/block"))
        try {
            val link = Files.createSymbolicLink(assets.resolve("second/models/block/cube.json"),
                assets.resolve("example/models/block/cube.json"))
            try {
                assertThrows(IllegalArgumentException::class.java) { StockVariantSnapshot.capture(project) }
            } finally {
                Files.deleteIfExists(link)
            }
        } catch (_: Exception) {}
        model("cube", "second")
        Files.writeString(other, simple("second:block/cube", ""))
        assertThrows(IllegalArgumentException::class.java) { StockVariantSnapshot.capture(project) }
        assertEquals(simple(), Files.readString(first))
    }

    @Test fun staleStateModelMembershipOrAlternativeLocationInvalidatesTheCompletePlan() {
        val one = state("one", simple())
        val two = state("two", simple())
        val companion = model("cube")
        val plan = StockVariantSnapshot.capture(project)
        Files.writeString(two, simple() + "\n")
        assertThrows(IllegalArgumentException::class.java) { plan.install {} }
        Files.writeString(two, simple())
        Files.writeString(companion, """{"parent":"block/cube"}""")
        assertThrows(IllegalArgumentException::class.java) { plan.install {} }
        model("cube")
        val extra = state("three", simple())
        assertThrows(IllegalArgumentException::class.java) { plan.install {} }
        Files.delete(extra)
        write("example/models/cube.json", "{}")
        assertThrows(IllegalArgumentException::class.java) { plan.install {} }
        assertEquals(simple(), Files.readString(one))
        assertEquals(simple(), Files.readString(two))
    }

    @Test fun postWriteAuthorityFailureRollsBackOnlyOwnedBytes() {
        val first = state("one", simple())
        val last = state("two", simple())
        model("cube")
        val plan = StockVariantSnapshot.capture(project)
        assertThrows(IllegalStateException::class.java) {
            plan.install {
                assertEquals(simple("example:block/cube", ""), Files.readString(last))
                error("authority changed")
            }
        }
        assertEquals(simple(), Files.readString(first))
        assertEquals(simple(), Files.readString(last))
        val refused = assertThrows(IllegalStateException::class.java) {
            plan.install { Files.writeString(last, "external edit") }
        }
        assertTrue(refused.message.orEmpty().contains("rollback incomplete"))
        assertEquals(simple(), Files.readString(first))
        assertEquals("external edit", Files.readString(last))
    }

    @Test fun absentAuthorityAndEarlierSkipsCannotModifyTheModule() {
        val source = state("one", simple())
        model("cube")
        val pass = Forge1122ProjectVariantsPass("closed", null, null, null)
        assertEquals(1, pass.apply(project).refusals.size)
        val skipped = pass.apply(project, listOf(PassResult("earlier", emptyList(), skipped = listOf("held"))))
        assertTrue(skipped.notes.single().text.startsWith("Not run"))
        assertTrue(skipped.acceptedMatches.isEmpty())
        assertEquals(simple(), Files.readString(source))
    }

    @Test fun unrelatedStockTextureTreeDoesNotShadowAStockModel() {
        val source = state("one", simple("cube_all"))
        val unrelated = write("minecraft/textures/entity/example.png.mcmeta", "{}")
        val plan = StockVariantSnapshot.capture(project)
        assertEquals(1, plan.vanilla.size)
        write("minecraft/models/block/cube_all.json", "{}")
        assertThrows(IllegalArgumentException::class.java) { plan.install {} }
        assertEquals(simple("cube_all"), Files.readString(source))
        assertEquals("{}", Files.readString(unrelated))
    }

    @Test fun actualClientRolesKeepAnalysisDryAndSecondPortUnchanged() {
        val old = System.getenv(Forge1122ProjectVariantsPass.OLD_CLIENT)
        val target = System.getenv(Forge1122ProjectVariantsPass.NEW_CLIENT)
        val abi = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(listOf(old, target, abi).all { !it.isNullOrBlank() }, "Needs three authenticated client roles")
        val one = state("one", simple())
        val other = state("two", simple("cube_all"))
        model("cube")
        assertEquals(1, Forge1122ProjectVariantsPass("closed", abi, target, old).apply(project).refusals.size)
        val pass = Forge1122ProjectVariantsPass("closed", abi, old, target)
        val plan = pass.analyze(project)
        assertEquals(2, plan.changeCount)
        assertEquals(simple(), Files.readString(one))
        assertEquals(plan, pass.apply(project))
        assertEquals(simple("example:block/cube", ""), Files.readString(one))
        assertEquals(simple("minecraft:block/cube_all", ""), Files.readString(other))
        val again = pass.apply(project)
        assertEquals(0, again.errorCount)
        assertEquals(0, again.changeCount)
    }
}
