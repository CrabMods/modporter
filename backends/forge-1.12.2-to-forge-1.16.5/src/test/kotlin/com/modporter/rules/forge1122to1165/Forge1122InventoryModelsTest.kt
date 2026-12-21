package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122InventoryModelsTest {
    @TempDir lateinit var module: Path
    private val root get() = module.resolve("src/main/resources")
    private val pack get() = root.resolve("pack.mcmeta")
    private val item get() = root.resolve("assets/probe/models/item/group/sample.json")
    private val sprite get() = root.resolve("assets/probe/textures/items/sheet.png")
    private val format = """{"pack":{"description":"item probe","pack_format":3}}"""
    private val changed = format.replace(":3", ":6")
    private val layer = """{"parent":"item/generated","textures":{"layer0":"probe:items/sheet"}}"""
    private val metadata = Forge1122ProjectPackMetadataPass("closed")

    private fun create(text: String = layer, texture: Boolean = true) {
        assumeTrue(listOf(Forge1122StatePropertiesPass.SOURCE_ABI_ENV, Forge1122ProjectVariantsPass.OLD_CLIENT,
            Forge1122ProjectVariantsPass.NEW_CLIENT).all { !System.getenv(it).isNullOrBlank() })
        Files.createDirectories(item.parent)
        Files.writeString(pack, format)
        Files.writeString(item, text)
        if (texture) {
            Files.createDirectories(sprite.parent)
            ZipFile(System.getenv(Forge1122ProjectVariantsPass.OLD_CLIENT)).use { jar ->
                jar.getInputStream(jar.getEntry("assets/minecraft/textures/items/cake.png")).use {
                    Files.copy(it, sprite)
                }
            }
        }
    }

    private fun held(pass: Forge1122ProjectResourcesPass = metadata) {
        val result = pass.apply(module)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(format, Files.readString(pack))
    }

    @Test fun layerOrderBelongsToTheSlotNotJsonOrder() {
        val text = layer.replace("generated", "handheld_rod").replace("\"layer0\"", "\"layer1\":\"probe:items/sheet\",\"layer0\"")
        create(text)
        val before = Files.readAllBytes(sprite)
        assertEquals(1, metadata.analyze(module).changes.size)
        assertEquals(format, Files.readString(pack))
        val first = metadata.apply(module)
        assertEquals(1, first.changes.size, first.toString())
        assertEquals(changed, Files.readString(pack))
        assertEquals(text, Files.readString(item))
        assertArrayEquals(before, Files.readAllBytes(sprite))
        val second = metadata.apply(module)
        assertTrue(second.refusals.isEmpty() && second.changes.isEmpty())
    }

    @Test fun missingLayerOrUnownedParentCannotBorrowAnUnrelatedFile() {
        create(texture = false)
        held()
        Files.writeString(item, """{"parent":"probe:block/a"}""")
        val block = root.resolve("assets/probe/models/block/a.json")
        Files.createDirectories(block.parent)
        Files.writeString(block, """{"parent":"block/cube_all","textures":{"all":"probe:items/sheet"}}""")
        held()
    }

    @Test fun noTextureGapsSubstitutionEscapesOrCustomInputs() {
        create()
        val bad = listOf(
            layer.replace("layer0", "layer1"), layer.replace("layer0", "layer5"),
            layer.replace("layer0", """layer0":"probe:items/sheet","layer0"""),
            layer.replace("items/sheet", "../items/sheet"), layer.replace("probe:", "minecraft:"),
            layer.replace("probe:", "neighbor:"), layer.replace("probe:items/sheet", "#layer0"),
            layer.replace("generated", "diamond_sword"), layer.replace("item/generated", "builtin/generated"),
            layer.replace("item/generated", "probe:item/base"), layer.replace("item/generated", "block/cube_all"),
            layer.replace("items/", "items\\u002f"), layer.replace("items/sheet", "items/sheet.png"),
            layer.replaceFirst("{", """{"overrides":[],"""), layer.replaceFirst("{", """{"loader":"custom:mesh","""),
            layer.replaceFirst("{", """{"display":{"gui":{"scale":[1,1,5]}},"""),
            layer.replaceFirst("{", """{"display":{"gui":{"scale":[1,1,"1"]}},"""),
        )
        for (source in bad) {
            Files.writeString(item, source)
            held()
            assertEquals(source, Files.readString(item))
        }
    }

    @Test fun onlyTheClosedStockGeometryOwnsItsDirectInventoryParent() {
        assumeTrue(!System.getenv(Forge1122ProjectStockTexturesPass.ART_ENV).isNullOrBlank())
        val model = """{"parent":"block/item_frame_map","display":{"gui":{"rotation":[0,45,0]}}}"""
        create(model, texture = false)
        Files.writeString(item, model.replace("item_frame_map", "cube_all"))
        held()
        Files.writeString(item, model)
        val result = metadata.apply(module)
        assertEquals(1, result.changes.size, result.toString())
        assertEquals(changed, Files.readString(pack))
        assertEquals(model, Files.readString(item))
    }

    private class Drift(private val change: () -> Unit) : Forge1122ProjectResourcesPass() {
        override val order = 113
        override val name = "Concurrent inventory edit"
        override val scopes = listOf(Scope("test.inventory") {
            Plan(emptyList(), null, { installed, _ -> if (installed) change() }, { it() })
        })
    }

    private fun drift(change: () -> Unit) {
        create()
        var reached = false
        held(Forge1122ProjectResourcesPass.combine(listOf(metadata, Drift {
            assertEquals(changed, Files.readString(pack))
            change()
            reached = true
        })))
        assertTrue(reached)
    }

    @Test fun anExternalItemEditUnwindsTheHeaderOnly() {
        drift { Files.writeString(item, "external") }
        assertEquals("external", Files.readString(item))
    }

    @Test fun anExternalSpriteEditUnwindsTheHeaderOnly() {
        drift { Files.writeString(sprite, "external") }
        assertEquals("external", Files.readString(sprite))
    }

    @Test fun anAdditionalModelCannotSlipThroughInstallation() {
        val late = item.resolveSibling("second.json")
        drift { Files.writeString(late, layer) }
        assertEquals(layer, Files.readString(late))
    }
}
