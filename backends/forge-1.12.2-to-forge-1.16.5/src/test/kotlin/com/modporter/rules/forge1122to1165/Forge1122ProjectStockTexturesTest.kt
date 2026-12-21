package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122ProjectStockTexturesTest {
    @TempDir lateinit var project: Path
    private val assets get() = project.resolve("src/main/resources/assets")
    private val model get() = assets.resolve("example/models/block/shapes/slab.json")
    private val state get() = assets.resolve("example/blockstates/slab.json")
    private val original get() = assets.resolve("example/lang/en_us.lang")
    private val translation get() = assets.resolve("example/lang/en_us.json")
    private val sourceModel = simple("blocks/planks_big_oak")
    private val targetModel = simple("minecraft:block/dark_oak_planks")
    private val oldState = """{"variants":{"normal":{"model":"example:shapes/slab"}}}"""
    private val newState = """{"variants":{"":{"model":"example:block/shapes/slab"}}}"""
    private val inputs = listOf(Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
        Forge1122ProjectVariantsPass.OLD_CLIENT, Forge1122ProjectVariantsPass.NEW_CLIENT,
        Forge1122ProjectStockTexturesPass.ART_ENV).map { System.getenv(it) }
    private fun pinned() = assumeTrue(inputs.all { !it.isNullOrBlank() }, "Requires the three clients and original art")
    private fun atlas(): StockTextureAtlas {
        pinned()
        return StockTextureAtlas.load(StockClientArchives(inputs[0], inputs[1], inputs[2]), inputs[3])
    }

    private fun simple(id: String) = """{"parent":"block/cube_all","textures":{"all":"$id"}}"""
    private fun write(file: Path, body: String) {
        Files.createDirectories(file.parent)
        Files.writeString(file, body)
    }

    private fun prepare() {
        write(model, sourceModel)
        write(state, oldState)
        write(original, "title=Start")
    }

    private class LateCheck(private val action: () -> Unit) : Forge1122ProjectResourcesPass() {
        override val order = 100
        override val name = "Test final check"
        override val scopes = listOf(Scope("test.before-check") {
            Plan(emptyList(), null, { installed, _ -> if (installed) action() }, { it() })
        })
    }

    private fun combined(observer: (() -> Unit)? = null): Forge1122ProjectResourcesPass {
        pinned()
        return Forge1122ProjectResourcesPass.combine(listOfNotNull(Forge1122ProjectLanguagesPass("closed"),
            Forge1122ProjectStockTexturesPass("closed"), Forge1122ProjectVariantsPass("closed"),
            observer?.let { LateCheck(it) }))
    }

    @Test fun uniqueStaticPairsIncludeNonLexicalChangesButNotAnimatedAndDuplicateSprites() {
        val atlas = atlas()
        assertEquals(421, atlas.bindings.size)
        assertEquals(421, atlas.targets.size)
        assertEquals("block/dark_oak_planks", atlas.bindings["blocks/planks_big_oak"])
        assertEquals("block/end_stone_bricks", atlas.bindings["blocks/end_bricks"])
        assertEquals("block/light_gray_wool", atlas.bindings["blocks/wool_colored_silver"])
        for (name in listOf("blocks/lava_still", "blocks/water_flow", "blocks/carrots_stage_0",
            "blocks/potatoes_stage_0", "blocks/leaves_oak", "blocks/magma")) {
            assertFalse(name in atlas.bindings)
        }
        val old = java.util.zip.ZipFile(Path.of(inputs[1]).toFile()).use { pack ->
            pack.entries().asSequence().map { it.name }
                .filter { it.startsWith("assets/minecraft/textures/blocks/") && it.endsWith(".png") }
                .map { it.removePrefix("assets/minecraft/textures/").removeSuffix(".png") }.toSet()
        }
        val excluded = old - atlas.bindings.keys
        assertEquals(57, excluded.size)
        for (name in excluded) {
            assertThrows(IllegalArgumentException::class.java, {
                StockModelTextures.parse(simple(name), "example", atlas)
            }, name)
        }
    }

    @Test fun directSlotOwnershipPreservesCommentsAliasesGeometryAndLocalNames() {
        val atlas = atlas()
        val text = ("{\r\n\"credit\":\"blocks/planks_big_oak\", \"parent\":\"block/block\",\r\n" +
            "\"textures\":{\"direct\":\"blocks/planks_big_oak\",\"particle\":\"#direct\"," +
            "\"own\":\"example:blocks/planks_big_oak\"},\"elements\":[{\"from\":[0,0,0]," +
            "\"to\":[16,16,16],\"faces\":{\"up\":{\"texture\":\"#direct\"}}}]}\n")
        val result = StockModelTextures.parse(text, "example", atlas)
        assertEquals(1, result.slots)
        assertEquals(text.replace("\"direct\":\"blocks/planks_big_oak\"",
            "\"direct\":\"minecraft:block/dark_oak_planks\""), result.text)
        val replay = StockModelTextures.parse(result.text, "example", atlas)
        assertEquals(false, replay.legacy)
        assertEquals(result.text, replay.text)
        val local = simple("example:blocks/obsidian")
        assertEquals(null, StockModelTextures.parse(local, "example", atlas).legacy)
    }

    @Test fun mixedRolesDuplicateKeysInvalidOwnersAndCustomLoadersFailClosed() {
        val atlas = atlas()
        for (bad in listOf(
            simple("blocks/not_real"), simple("blocks/lava_flow"), simple("example:../hidden"),
            simple("external:blocks/planks_big_oak"), simple("minecraft:block/planks_big_oak"),
            simple("blocks/obsidian.png"), simple("blocks/obsi\\u0064ian"), simple("#all"),
            simple("#unknown"), sourceModel.replace("block/cube_all", "example:block/custom"),
            sourceModel.replace("\"parent\":", "\"loader\":\"example:custom\",\"parent\":"),
            sourceModel.replace("\"all\":", "\"all\":\"blocks/obsidian\",\"all\":"),
            sourceModel.replace("\"textures\":", "\"textures\":{},\"textures\":"),
            sourceModel.replace("\"all\":", "\"particle\":\"minecraft:block/obsidian\",\"all\":"),
            sourceModel.replace("\"all\":", "\"a\":\"#b\",\"b\":\"#a\",\"all\":"),
            sourceModel.replace("\"textures\":", "\"elements\":[{\"faces\":{\"up\":{\"texture\":\"#bad\"}}}],\"textures\":")
        )) assertThrows(IllegalArgumentException::class.java, { StockModelTextures.parse(bad, "example", atlas) }, bad)
    }

    @Test fun selectionRequiresTheExactPackAndClientRoles() {
        pinned()
        prepare()
        val wrong = StockClientArchives(inputs[0], inputs[2], inputs[1])
        for (pass in listOf(
            Forge1122ProjectStockTexturesPass("guess"),
            Forge1122ProjectStockTexturesPass("closed", null),
            Forge1122ProjectStockTexturesPass("closed", inputs[2]),
            Forge1122ProjectStockTexturesPass("closed", inputs[3], wrong)
        )) {
            val result = pass.apply(project)
            assertEquals(1, result.refusals.size)
            assertEquals(0, result.changeCount)
            assertTrue(result.acceptedMatches.isEmpty())
            assertEquals(sourceModel, Files.readString(model))
        }
    }

    @Test fun threeRolesUseTheAuthorizedCompanionPostimageAndReplayWithNoWrites() {
        prepare()
        write(assets.resolve("minecraft/textures/entity/cap.png.mcmeta"), "{}")
        val pass = combined()
        val dry = pass.analyze(project)
        assertEquals(3, dry.changeCount)
        assertEquals(3, dry.acceptedMatches.size)
        assertEquals(oldState, Files.readString(state))
        assertEquals(sourceModel, Files.readString(model))
        assertFalse(Files.exists(translation))
        assertEquals(dry, pass.apply(project))
        assertEquals(newState, Files.readString(state))
        assertEquals(targetModel, Files.readString(model))
        assertTrue(Files.isRegularFile(translation))
        val replay = pass.apply(project)
        assertEquals(0, replay.errorCount)
        assertEquals(0, replay.changeCount)
        assertEquals(dry.acceptedMatches, replay.acceptedMatches)
    }

    @Test fun modelTreeMembershipOverrideAndSymlinkChangesInvalidatePreflight() {
        val atlas = atlas()
        prepare()
        val snapshot = StockTextureSnapshot.capture(project) { atlas }
        val extra = model.resolveSibling("other.json")
        write(extra, sourceModel)
        assertThrows(IllegalArgumentException::class.java) { snapshot.install {} }
        Files.delete(extra)
        Files.createSymbolicLink(extra, model)
        assertThrows(IllegalArgumentException::class.java) { snapshot.install {} }
        Files.delete(extra)
        write(assets.resolve("minecraft/textures/block/dark_oak_planks.png.mcmeta"), "{}")
        assertThrows(IllegalArgumentException::class.java) { snapshot.install {} }
        assertEquals(sourceModel, Files.readString(model))
    }

    @Test fun laterUnverifiedModelCannotLeaveEditsToEitherOtherRole() {
        prepare()
        write(model.resolveSibling("unknown.json"), simple("blocks/lava_still"))
        val result = combined().apply(project)
        assertEquals(0, result.changeCount)
        assertTrue(result.acceptedMatches.isEmpty())
        assertTrue(result.refusals.any { it.ruleId == Forge1122ProjectStockTexturesPass.RULE })
        assertEquals(oldState, Files.readString(state))
        assertEquals(sourceModel, Files.readString(model))
        assertFalse(Files.exists(translation))
    }

    @Test fun finalInputFailureUnwindsAllThreeWriters() {
        prepare()
        val result = combined {
            assertEquals(targetModel, Files.readString(model))
            assertEquals(newState, Files.readString(state))
            assertTrue(Files.exists(translation))
            write(original, "title=changed by author")
        }.apply(project)
        assertEquals(3, result.refusals.size)
        assertEquals(0, result.changeCount)
        assertEquals("title=changed by author", Files.readString(original))
        assertEquals(sourceModel, Files.readString(model))
        assertEquals(oldState, Files.readString(state))
        assertFalse(Files.exists(translation))
    }

    @Test fun externalCompanionMutationIsNotAnAuthorizedPostimage() {
        prepare()
        val other = model.resolveSibling("second.json")
        write(other, sourceModel)
        val result = combined {
            assertEquals(targetModel, Files.readString(model))
            write(model, "external edit")
        }.apply(project)
        assertEquals(3, result.refusals.size)
        assertTrue(result.refusals.any { it.reason.contains("Block model rollback incomplete") })
        assertEquals("external edit", Files.readString(model))
        assertEquals(sourceModel, Files.readString(other))
        assertEquals(oldState, Files.readString(state))
        assertFalse(Files.exists(translation))
    }
}
