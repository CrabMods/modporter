package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Nested-type synthetic-SDK positive and negative contract suite covering all 96 Wave 9
 * declarative rule contracts (58 structure piece inner types, 18 ScreenEvent Pre/Post inner types,
 * and 20 Forge event and helper inner types) on `forge-1.18.2-to-forge-1.19.2`.
 *
 * Keeps compiled synthetic SDK JARs in a process-scoped temp directory (never `@TempDir`) so
 * Windows cleanup never collides with open ZIP file handles.
 */
class Forge1182ToForge1192NestedContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `binds all 96 Wave 9 nested structure and Forge event contracts to injective class-renames rows`() {
        val raw = requireNotNull(
            Forge1182ToForge1192Mappings::class.java.getResourceAsStream("/routes/forge1182to1192/class-renames.tsv"),
        ).bufferedReader().use { it.readLines() }
        val rows = raw.filter { it.isNotBlank() }.map { line ->
            val cols = line.split('\t')
            cols[0] to cols[1]
        }
        val byFrom = rows.toMap()
        val targets = rows.map { it.second }

        assertEquals(96, ALL_WAVE9_PAIRS.size)
        for ((from, to) in ALL_WAVE9_PAIRS) {
            val actual = assertNotNull(byFrom[from], "Missing class-renames.tsv row for $from")
            assertEquals(to, actual, "Target mismatch in class-renames.tsv for $from")
            assertEquals(1, targets.count { it == to }, "Expected 1:1 injective target $to for $from")
        }
    }

    @Test
    fun `rewrites all 96 Wave 9 nested structure piece, ScreenEvent, and world event contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("wave9-nested-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/nested").createDirectories()

        val structureFile = pkg.resolve("NestedStructureContracts.java")
        structureFile.writeText(
            buildString {
                appendLine("package com.example.nested;")
                appendLine()
                for ((from, _) in STRUCTURE_INNER_PAIRS) {
                    appendLine("import ${from.replace('$', '.')};")
                }
                appendLine()
                appendLine("public class NestedStructureContracts {")
                STRUCTURE_INNER_PAIRS.forEachIndexed { idx, (from, _) ->
                    val simple = from.substringAfterLast('$')
                    appendLine("    public $simple piece$idx;")
                }
                appendLine("}")
            },
        )

        val screenFiles = SCREEN_EVENT_GROUPS.map { (name, pairList) ->
            val f = pkg.resolve("Screen$name.java")
            f.writeText(
                buildString {
                    appendLine("package com.example.nested;")
                    appendLine()
                    for ((from, _) in pairList) {
                        appendLine("import ${from.replace('$', '.')};")
                    }
                    appendLine()
                    appendLine("public class Screen$name {")
                    pairList.forEachIndexed { idx, (from, _) ->
                        val simple = from.substringAfterLast('$')
                        appendLine("    public $simple ev$idx;")
                    }
                    appendLine("}")
                },
            )
            f to pairList
        }

        val forgeEventsA = pkg.resolve("ForgeNestedEventsA.java")
        forgeEventsA.writeText(
            buildString {
                appendLine("package com.example.nested;")
                appendLine()
                for ((from, _) in FORGE_INNER_PAIRS_A) {
                    appendLine("import ${from.replace('$', '.')};")
                }
                appendLine()
                appendLine("public class ForgeNestedEventsA {")
                FORGE_INNER_PAIRS_A.forEachIndexed { idx, (from, _) ->
                    val simple = from.substringAfterLast('$')
                    appendLine("    public $simple ev$idx;")
                }
                appendLine("}")
            },
        )

        val forgeEventsB = pkg.resolve("ForgeNestedPistonEvents.java")
        forgeEventsB.writeText(
            buildString {
                appendLine("package com.example.nested;")
                appendLine()
                for ((from, _) in FORGE_INNER_PAIRS_B) {
                    appendLine("import ${from.replace('$', '.')};")
                }
                appendLine()
                appendLine("public class ForgeNestedPistonEvents {")
                FORGE_INNER_PAIRS_B.forEachIndexed { idx, (from, _) ->
                    val simple = from.substringAfterLast('$')
                    appendLine("    public $simple piston$idx;")
                }
                appendLine("}")
            },
        )

        val ctx = Forge1182SdkContext(syntheticSdkPair)
        val result = Forge1182ToForge1192TypedApiPass(ctx).apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val structureOut = structureFile.readText()
        for ((from, to) in STRUCTURE_INNER_PAIRS) {
            val fromDot = from.replace('$', '.')
            val toDot = to.replace('$', '.')
            assertTrue("import $toDot;" in structureOut, "Missing rewritten structure import $toDot")
            assertFalse("import $fromDot;" in structureOut, "Stale structure import remained: $fromDot")
        }

        for ((file, pairList) in screenFiles) {
            val out = file.readText()
            for ((from, to) in pairList) {
                val fromDot = from.replace('$', '.')
                val toDot = to.replace('$', '.')
                assertTrue("import $toDot;" in out, "Missing rewritten screen import $toDot in ${file.fileName}")
                assertFalse("import $fromDot;" in out, "Stale screen import $fromDot in ${file.fileName}")
            }
        }

        val forgeAOut = forgeEventsA.readText()
        for ((from, to) in FORGE_INNER_PAIRS_A) {
            val fromDot = from.replace('$', '.')
            val toDot = to.replace('$', '.')
            assertTrue("import $toDot;" in forgeAOut, "Missing rewritten Forge import $toDot")
            assertFalse("import $fromDot;" in forgeAOut, "Stale Forge import remained: $fromDot")
        }

        val forgeBOut = forgeEventsB.readText()
        for ((from, to) in FORGE_INNER_PAIRS_B) {
            val fromDot = from.replace('$', '.')
            val toDot = to.replace('$', '.')
            assertTrue("import $toDot;" in forgeBOut, "Missing rewritten Piston import $toDot")
            assertFalse("import $fromDot;" in forgeBOut, "Stale Piston import remained: $fromDot")
        }

        val valRes = Forge1182ToForge1192ValidationPass(ctx).analyze(modDir)
        assertEquals(0, valRes.errors.size, valRes.errors.joinToString("\n"))
    }

    @Test
    fun `leaves custom same-name nested classes untouched and guards local shadowed nested symbols`() {
        val modDir = temp.resolve("wave9-nested-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        val customNames = listOf(
            "BuriedTreasurePiece",
            "EndCityPiece",
            "OceanMonumentPiece",
            "PortalRoom",
            "CreateFluidSourceEvent",
            "PistonMoveType",
            "DataGeneratorConfig",
            "Deserializer",
            "CreateSpawnPosition",
        )
        for (name in customNames) {
            customPkg.resolve("$name.java").writeText("package com.example.custom; public class $name {}\n")
        }

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("CustomNestedSymbols.java")
        unrelatedFile.writeText(
            buildString {
                appendLine("package com.example.use;")
                appendLine()
                for (name in customNames) {
                    appendLine("import com.example.custom.$name;")
                }
                appendLine()
                appendLine("public class CustomNestedSymbols {")
                customNames.forEachIndexed { idx, name ->
                    appendLine("    public $name local$idx;")
                }
                appendLine("}")
            },
        )

        val shadowedFile = usePkg.resolve("ShadowedNestedSymbols.java")
        shadowedFile.writeText(
            """
            package com.example.use;

            public class ShadowedNestedSymbols {
                public static class BuriedTreasurePiece {
                    public final int marker = 1;
                }
                public static class LevelEvent {
                    public final int marker = 2;
                }

                public BuriedTreasurePiece ownPiece;
                public LevelEvent ownLevelEvent;
                public net.minecraft.world.level.levelgen.structure.BuriedTreasurePieces.BuriedTreasurePiece vanillaPiece;
                public net.minecraftforge.event.world.WorldEvent.CreateSpawnPosition forgeSpawn;
            }
            """.trimIndent() + "\n",
        )

        val ctx = Forge1182SdkContext(syntheticSdkPair)
        val result = Forge1182ToForge1192TypedApiPass(ctx).apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val unrelatedOut = unrelatedFile.readText()
        for (name in customNames) {
            assertTrue("import com.example.custom.$name;" in unrelatedOut, unrelatedOut)
        }
        assertFalse("net.minecraft.world.level.levelgen.structure.structures." in unrelatedOut, unrelatedOut)
        assertFalse("net.minecraftforge.event.level." in unrelatedOut, unrelatedOut)

        val shadowedOut = shadowedFile.readText()
        assertTrue("public static class BuriedTreasurePiece" in shadowedOut, shadowedOut)
        assertTrue("public static class LevelEvent" in shadowedOut, shadowedOut)
        assertTrue("public BuriedTreasurePiece ownPiece;" in shadowedOut, shadowedOut)
        assertTrue("public LevelEvent ownLevelEvent;" in shadowedOut, shadowedOut)
        assertTrue("import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces;" in shadowedOut, shadowedOut)
        assertTrue("public BuriedTreasurePieces.BuriedTreasurePiece vanillaPiece;" in shadowedOut, shadowedOut)
        assertTrue("public net.minecraftforge.event.level.LevelEvent.CreateSpawnPosition forgeSpawn;" in shadowedOut, shadowedOut)
    }

    companion object {
        private val STRUCTURE_INNER_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.world.level.levelgen.structure.BuriedTreasurePieces\$BuriedTreasurePiece" to "net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces\$BuriedTreasurePiece",
            "net.minecraft.world.level.levelgen.structure.EndCityPieces\$EndCityPiece" to "net.minecraft.world.level.levelgen.structure.structures.EndCityPieces\$EndCityPiece",
            "net.minecraft.world.level.levelgen.structure.EndCityPieces\$SectionGenerator" to "net.minecraft.world.level.levelgen.structure.structures.EndCityPieces\$SectionGenerator",
            "net.minecraft.world.level.levelgen.structure.IglooPieces\$IglooPiece" to "net.minecraft.world.level.levelgen.structure.structures.IglooPieces\$IglooPiece",
            "net.minecraft.world.level.levelgen.structure.NetherFossilPieces\$NetherFossilPiece" to "net.minecraft.world.level.levelgen.structure.structures.NetherFossilPieces\$NetherFossilPiece",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$FitDoubleXRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$FitDoubleXRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$FitDoubleXYRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$FitDoubleXYRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$FitDoubleYRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$FitDoubleYRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$FitDoubleYZRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$FitDoubleYZRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$FitDoubleZRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$FitDoubleZRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$FitSimpleRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$FitSimpleRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$FitSimpleTopRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$FitSimpleTopRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$MonumentBuilding" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$MonumentBuilding",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$MonumentRoomFitter" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$MonumentRoomFitter",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$OceanMonumentCoreRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$OceanMonumentCoreRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$OceanMonumentDoubleXRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$OceanMonumentDoubleXRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$OceanMonumentDoubleXYRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$OceanMonumentDoubleXYRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$OceanMonumentDoubleYRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$OceanMonumentDoubleYRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$OceanMonumentDoubleYZRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$OceanMonumentDoubleYZRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$OceanMonumentDoubleZRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$OceanMonumentDoubleZRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$OceanMonumentEntryRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$OceanMonumentEntryRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$OceanMonumentPenthouse" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$OceanMonumentPenthouse",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$OceanMonumentPiece" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$OceanMonumentPiece",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$OceanMonumentSimpleRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$OceanMonumentSimpleRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$OceanMonumentSimpleTopRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$OceanMonumentSimpleTopRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$OceanMonumentWingRoom" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$OceanMonumentWingRoom",
            "net.minecraft.world.level.levelgen.structure.OceanMonumentPieces\$RoomDefinition" to "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces\$RoomDefinition",
            "net.minecraft.world.level.levelgen.structure.OceanRuinPieces\$OceanRuinPiece" to "net.minecraft.world.level.levelgen.structure.structures.OceanRuinPieces\$OceanRuinPiece",
            "net.minecraft.world.level.levelgen.structure.RuinedPortalPiece\$Properties" to "net.minecraft.world.level.levelgen.structure.structures.RuinedPortalPiece\$Properties",
            "net.minecraft.world.level.levelgen.structure.RuinedPortalPiece\$VerticalPlacement" to "net.minecraft.world.level.levelgen.structure.structures.RuinedPortalPiece\$VerticalPlacement",
            "net.minecraft.world.level.levelgen.structure.ShipwreckPieces\$ShipwreckPiece" to "net.minecraft.world.level.levelgen.structure.structures.ShipwreckPieces\$ShipwreckPiece",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$ChestCorridor" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$ChestCorridor",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$FillerCorridor" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$FillerCorridor",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$FiveCrossing" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$FiveCrossing",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$LeftTurn" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$LeftTurn",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$Library" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$Library",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$PieceWeight" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$PieceWeight",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$PortalRoom" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$PortalRoom",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$PrisonHall" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$PrisonHall",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$RightTurn" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$RightTurn",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$RoomCrossing" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$RoomCrossing",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$SmoothStoneSelector" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$SmoothStoneSelector",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$StairsDown" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$StairsDown",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$StartPiece" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$StartPiece",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$Straight" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$Straight",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$StraightStairsDown" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$StraightStairsDown",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$StrongholdPiece" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$StrongholdPiece",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$StrongholdPiece\$SmallDoorType" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$StrongholdPiece\$SmallDoorType",
            "net.minecraft.world.level.levelgen.structure.StrongholdPieces\$Turn" to "net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces\$Turn",
            "net.minecraft.world.level.levelgen.structure.WoodlandMansionPieces\$FirstFloorRoomCollection" to "net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionPieces\$FirstFloorRoomCollection",
            "net.minecraft.world.level.levelgen.structure.WoodlandMansionPieces\$FloorRoomCollection" to "net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionPieces\$FloorRoomCollection",
            "net.minecraft.world.level.levelgen.structure.WoodlandMansionPieces\$MansionGrid" to "net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionPieces\$MansionGrid",
            "net.minecraft.world.level.levelgen.structure.WoodlandMansionPieces\$MansionPiecePlacer" to "net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionPieces\$MansionPiecePlacer",
            "net.minecraft.world.level.levelgen.structure.WoodlandMansionPieces\$PlacementData" to "net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionPieces\$PlacementData",
            "net.minecraft.world.level.levelgen.structure.WoodlandMansionPieces\$SecondFloorRoomCollection" to "net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionPieces\$SecondFloorRoomCollection",
            "net.minecraft.world.level.levelgen.structure.WoodlandMansionPieces\$SimpleGrid" to "net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionPieces\$SimpleGrid",
            "net.minecraft.world.level.levelgen.structure.WoodlandMansionPieces\$ThirdFloorRoomCollection" to "net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionPieces\$ThirdFloorRoomCollection",
            "net.minecraft.world.level.levelgen.structure.WoodlandMansionPieces\$WoodlandMansionPiece" to "net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionPieces\$WoodlandMansionPiece",
        )

        private val SCREEN_EVENT_GROUPS: List<Pair<String, List<Pair<String, String>>>> = listOf(
            "RenderEvents" to listOf(
                "net.minecraftforge.client.event.ScreenEvent\$DrawScreenEvent\$Post" to "net.minecraftforge.client.event.ScreenEvent\$Render\$Post",
                "net.minecraftforge.client.event.ScreenEvent\$DrawScreenEvent\$Pre" to "net.minecraftforge.client.event.ScreenEvent\$Render\$Pre",
            ),
            "InitEvents" to listOf(
                "net.minecraftforge.client.event.ScreenEvent\$InitScreenEvent\$Post" to "net.minecraftforge.client.event.ScreenEvent\$Init\$Post",
                "net.minecraftforge.client.event.ScreenEvent\$InitScreenEvent\$Pre" to "net.minecraftforge.client.event.ScreenEvent\$Init\$Pre",
            ),
            "CharTypedEvents" to listOf(
                "net.minecraftforge.client.event.ScreenEvent\$KeyboardCharTypedEvent\$Post" to "net.minecraftforge.client.event.ScreenEvent\$CharacterTyped\$Post",
                "net.minecraftforge.client.event.ScreenEvent\$KeyboardCharTypedEvent\$Pre" to "net.minecraftforge.client.event.ScreenEvent\$CharacterTyped\$Pre",
            ),
            "KeyPressedEvents" to listOf(
                "net.minecraftforge.client.event.ScreenEvent\$KeyboardKeyPressedEvent\$Post" to "net.minecraftforge.client.event.ScreenEvent\$KeyPressed\$Post",
                "net.minecraftforge.client.event.ScreenEvent\$KeyboardKeyPressedEvent\$Pre" to "net.minecraftforge.client.event.ScreenEvent\$KeyPressed\$Pre",
            ),
            "KeyReleasedEvents" to listOf(
                "net.minecraftforge.client.event.ScreenEvent\$KeyboardKeyReleasedEvent\$Post" to "net.minecraftforge.client.event.ScreenEvent\$KeyReleased\$Post",
                "net.minecraftforge.client.event.ScreenEvent\$KeyboardKeyReleasedEvent\$Pre" to "net.minecraftforge.client.event.ScreenEvent\$KeyReleased\$Pre",
            ),
            "MouseClickedEvents" to listOf(
                "net.minecraftforge.client.event.ScreenEvent\$MouseClickedEvent\$Post" to "net.minecraftforge.client.event.ScreenEvent\$MouseButtonPressed\$Post",
                "net.minecraftforge.client.event.ScreenEvent\$MouseClickedEvent\$Pre" to "net.minecraftforge.client.event.ScreenEvent\$MouseButtonPressed\$Pre",
            ),
            "MouseDragEvents" to listOf(
                "net.minecraftforge.client.event.ScreenEvent\$MouseDragEvent\$Post" to "net.minecraftforge.client.event.ScreenEvent\$MouseDragged\$Post",
                "net.minecraftforge.client.event.ScreenEvent\$MouseDragEvent\$Pre" to "net.minecraftforge.client.event.ScreenEvent\$MouseDragged\$Pre",
            ),
            "MouseReleasedEvents" to listOf(
                "net.minecraftforge.client.event.ScreenEvent\$MouseReleasedEvent\$Post" to "net.minecraftforge.client.event.ScreenEvent\$MouseButtonReleased\$Post",
                "net.minecraftforge.client.event.ScreenEvent\$MouseReleasedEvent\$Pre" to "net.minecraftforge.client.event.ScreenEvent\$MouseButtonReleased\$Pre",
            ),
            "MouseScrollEvents" to listOf(
                "net.minecraftforge.client.event.ScreenEvent\$MouseScrollEvent\$Post" to "net.minecraftforge.client.event.ScreenEvent\$MouseScrolled\$Post",
                "net.minecraftforge.client.event.ScreenEvent\$MouseScrollEvent\$Pre" to "net.minecraftforge.client.event.ScreenEvent\$MouseScrolled\$Pre",
            ),
        )

        private val FORGE_INNER_PAIRS_A: List<Pair<String, String>> = listOf(
            "net.minecraftforge.common.model.TransformationHelper\$Deserializer" to "net.minecraftforge.common.util.TransformationHelper\$Deserializer",
            "net.minecraftforge.event.world.BlockEvent\$CreateFluidSourceEvent" to "net.minecraftforge.event.level.BlockEvent\$CreateFluidSourceEvent",
            "net.minecraftforge.event.world.BlockEvent\$CropGrowEvent\$Post" to "net.minecraftforge.event.level.BlockEvent\$CropGrowEvent\$Post",
            "net.minecraftforge.event.world.BlockEvent\$CropGrowEvent\$Pre" to "net.minecraftforge.event.level.BlockEvent\$CropGrowEvent\$Pre",
            "net.minecraftforge.event.world.BlockEvent\$EntityMultiPlaceEvent" to "net.minecraftforge.event.level.BlockEvent\$EntityMultiPlaceEvent",
            "net.minecraftforge.event.world.BlockEvent\$FarmlandTrampleEvent" to "net.minecraftforge.event.level.BlockEvent\$FarmlandTrampleEvent",
            "net.minecraftforge.event.world.BlockEvent\$FluidPlaceBlockEvent" to "net.minecraftforge.event.level.BlockEvent\$FluidPlaceBlockEvent",
            "net.minecraftforge.event.world.ChunkDataEvent\$Load" to "net.minecraftforge.event.level.ChunkDataEvent\$Load",
            "net.minecraftforge.event.world.ChunkDataEvent\$Save" to "net.minecraftforge.event.level.ChunkDataEvent\$Save",
            "net.minecraftforge.event.world.ChunkWatchEvent\$UnWatch" to "net.minecraftforge.event.level.ChunkWatchEvent\$UnWatch",
            "net.minecraftforge.event.world.ChunkWatchEvent\$Watch" to "net.minecraftforge.event.level.ChunkWatchEvent\$Watch",
            "net.minecraftforge.event.world.NoteBlockEvent\$Change" to "net.minecraftforge.event.level.NoteBlockEvent\$Change",
            "net.minecraftforge.event.world.NoteBlockEvent\$Note" to "net.minecraftforge.event.level.NoteBlockEvent\$Note",
            "net.minecraftforge.event.world.NoteBlockEvent\$Octave" to "net.minecraftforge.event.level.NoteBlockEvent\$Octave",
            "net.minecraftforge.event.world.NoteBlockEvent\$Play" to "net.minecraftforge.event.level.NoteBlockEvent\$Play",
            "net.minecraftforge.event.world.PistonEvent\$PistonMoveType" to "net.minecraftforge.event.level.PistonEvent\$PistonMoveType",
            "net.minecraftforge.event.world.WorldEvent\$CreateSpawnPosition" to "net.minecraftforge.event.level.LevelEvent\$CreateSpawnPosition",
            "net.minecraftforge.forge.event.lifecycle.GatherDataEvent\$DataGeneratorConfig" to "net.minecraftforge.data.event.GatherDataEvent\$DataGeneratorConfig",
        )

        private val FORGE_INNER_PAIRS_B: List<Pair<String, String>> = listOf(
            "net.minecraftforge.event.world.PistonEvent\$Post" to "net.minecraftforge.event.level.PistonEvent\$Post",
            "net.minecraftforge.event.world.PistonEvent\$Pre" to "net.minecraftforge.event.level.PistonEvent\$Pre",
        )

        private val ALL_WAVE9_PAIRS: List<Pair<String, String>> =
            STRUCTURE_INNER_PAIRS + SCREEN_EVENT_GROUPS.flatMap { it.second } + FORGE_INNER_PAIRS_A + FORGE_INNER_PAIRS_B

        // Keep compiled SDK JARs outside @TempDir for Windows file-handle safety.
        private val sdkTempRoot: Path = Files.createTempDirectory("modporter-forge1182-nested-sdk-").also {
            it.toFile().deleteOnExit()
        }

        private fun structureStubs(pkg: String): Map<String, String> {
            val dir = pkg.replace('.', '/')
            return mapOf(
                "$dir/BuriedTreasurePieces.java" to "package $pkg; public class BuriedTreasurePieces { public static class BuriedTreasurePiece {} }",
                "$dir/EndCityPieces.java" to "package $pkg; public class EndCityPieces { public static class EndCityPiece {} public interface SectionGenerator {} }",
                "$dir/IglooPieces.java" to "package $pkg; public class IglooPieces { public static class IglooPiece {} }",
                "$dir/NetherFossilPieces.java" to "package $pkg; public class NetherFossilPieces { public static class NetherFossilPiece {} }",
                "$dir/OceanMonumentPieces.java" to """
                    package $pkg;
                    public class OceanMonumentPieces {
                        public static class FitDoubleXRoom {}
                        public static class FitDoubleXYRoom {}
                        public static class FitDoubleYRoom {}
                        public static class FitDoubleYZRoom {}
                        public static class FitDoubleZRoom {}
                        public static class FitSimpleRoom {}
                        public static class FitSimpleTopRoom {}
                        public static class MonumentBuilding {}
                        public interface MonumentRoomFitter {}
                        public static class OceanMonumentCoreRoom {}
                        public static class OceanMonumentDoubleXRoom {}
                        public static class OceanMonumentDoubleXYRoom {}
                        public static class OceanMonumentDoubleYRoom {}
                        public static class OceanMonumentDoubleYZRoom {}
                        public static class OceanMonumentDoubleZRoom {}
                        public static class OceanMonumentEntryRoom {}
                        public static class OceanMonumentPenthouse {}
                        public abstract static class OceanMonumentPiece {}
                        public static class OceanMonumentSimpleRoom {}
                        public static class OceanMonumentSimpleTopRoom {}
                        public static class OceanMonumentWingRoom {}
                        public static class RoomDefinition {}
                    }
                """.trimIndent(),
                "$dir/OceanRuinPieces.java" to "package $pkg; public class OceanRuinPieces { public static class OceanRuinPiece {} }",
                "$dir/RuinedPortalPiece.java" to "package $pkg; public class RuinedPortalPiece { public static class Properties {} public enum VerticalPlacement { ON_LAND_SURFACE } }",
                "$dir/ShipwreckPieces.java" to "package $pkg; public class ShipwreckPieces { public static class ShipwreckPiece {} }",
                "$dir/StrongholdPieces.java" to """
                    package $pkg;
                    public class StrongholdPieces {
                        public static class ChestCorridor {}
                        public static class FillerCorridor {}
                        public static class FiveCrossing {}
                        public static class LeftTurn {}
                        public static class Library {}
                        public static class PieceWeight {}
                        public static class PortalRoom {}
                        public static class PrisonHall {}
                        public static class RightTurn {}
                        public static class RoomCrossing {}
                        public static class SmoothStoneSelector {}
                        public static class StairsDown {}
                        public static class StartPiece {}
                        public static class Straight {}
                        public static class StraightStairsDown {}
                        public abstract static class StrongholdPiece {
                            public enum SmallDoorType { OPENING }
                        }
                        public abstract static class Turn {}
                    }
                """.trimIndent(),
                "$dir/WoodlandMansionPieces.java" to """
                    package $pkg;
                    public class WoodlandMansionPieces {
                        public static class FirstFloorRoomCollection {}
                        public abstract static class FloorRoomCollection {}
                        public static class MansionGrid {}
                        public static class MansionPiecePlacer {}
                        public static class PlacementData {}
                        public static class SecondFloorRoomCollection {}
                        public static class SimpleGrid {}
                        public static class ThirdFloorRoomCollection {}
                        public static class WoodlandMansionPiece {}
                    }
                """.trimIndent(),
            )
        }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("pair").createDirectories()
            val srcJar = compileStubJar(
                dir.resolve("src-1.18.2"),
                dir.resolve("forge-1.18.2-nested.jar"),
                structureStubs("net.minecraft.world.level.levelgen.structure") + mapOf(
                    "net/minecraftforge/client/event/ScreenEvent.java" to """
                        package net.minecraftforge.client.event;
                        public class ScreenEvent {
                            public static class DrawScreenEvent { public static class Pre {} public static class Post {} }
                            public static class InitScreenEvent { public static class Pre {} public static class Post {} }
                            public static class KeyboardCharTypedEvent { public static class Pre {} public static class Post {} }
                            public static class KeyboardKeyPressedEvent { public static class Pre {} public static class Post {} }
                            public static class KeyboardKeyReleasedEvent { public static class Pre {} public static class Post {} }
                            public static class MouseClickedEvent { public static class Pre {} public static class Post {} }
                            public static class MouseDragEvent { public static class Pre {} public static class Post {} }
                            public static class MouseReleasedEvent { public static class Pre {} public static class Post {} }
                            public static class MouseScrollEvent { public static class Pre {} public static class Post {} }
                        }
                    """.trimIndent(),
                    "net/minecraftforge/common/model/TransformationHelper.java" to "package net.minecraftforge.common.model; public class TransformationHelper { public static class Deserializer {} }",
                    "net/minecraftforge/event/world/BlockEvent.java" to """
                        package net.minecraftforge.event.world;
                        public class BlockEvent {
                            public static class CreateFluidSourceEvent {}
                            public static class CropGrowEvent { public static class Pre {} public static class Post {} }
                            public static class EntityMultiPlaceEvent {}
                            public static class FarmlandTrampleEvent {}
                            public static class FluidPlaceBlockEvent {}
                        }
                    """.trimIndent(),
                    "net/minecraftforge/event/world/ChunkDataEvent.java" to "package net.minecraftforge.event.world; public class ChunkDataEvent { public static class Load {} public static class Save {} }",
                    "net/minecraftforge/event/world/ChunkWatchEvent.java" to "package net.minecraftforge.event.world; public class ChunkWatchEvent { public static class Watch {} public static class UnWatch {} }",
                    "net/minecraftforge/event/world/NoteBlockEvent.java" to "package net.minecraftforge.event.world; public class NoteBlockEvent { public static class Change {} public enum Note { C } public enum Octave { LOW } public static class Play {} }",
                    "net/minecraftforge/event/world/PistonEvent.java" to "package net.minecraftforge.event.world; public class PistonEvent { public enum PistonMoveType { EXTEND } public static class Pre {} public static class Post {} }",
                    "net/minecraftforge/event/world/WorldEvent.java" to "package net.minecraftforge.event.world; public class WorldEvent { public static class CreateSpawnPosition {} }",
                    "net/minecraftforge/forge/event/lifecycle/GatherDataEvent.java" to "package net.minecraftforge.forge.event.lifecycle; public class GatherDataEvent { public static class DataGeneratorConfig {} }",
                ),
            )
            val dstJar = compileStubJar(
                dir.resolve("dst-1.19.2"),
                dir.resolve("forge-1.19.2-nested.jar"),
                structureStubs("net.minecraft.world.level.levelgen.structure.structures") + mapOf(
                    "net/minecraftforge/client/event/ScreenEvent.java" to """
                        package net.minecraftforge.client.event;
                        public class ScreenEvent {
                            public static class Render { public static class Pre {} public static class Post {} }
                            public static class Init { public static class Pre {} public static class Post {} }
                            public static class CharacterTyped { public static class Pre {} public static class Post {} }
                            public static class KeyPressed { public static class Pre {} public static class Post {} }
                            public static class KeyReleased { public static class Pre {} public static class Post {} }
                            public static class MouseButtonPressed { public static class Pre {} public static class Post {} }
                            public static class MouseDragged { public static class Pre {} public static class Post {} }
                            public static class MouseButtonReleased { public static class Pre {} public static class Post {} }
                            public static class MouseScrolled { public static class Pre {} public static class Post {} }
                        }
                    """.trimIndent(),
                    "net/minecraftforge/common/util/TransformationHelper.java" to "package net.minecraftforge.common.util; public class TransformationHelper { public static class Deserializer {} }",
                    "net/minecraftforge/event/level/BlockEvent.java" to """
                        package net.minecraftforge.event.level;
                        public class BlockEvent {
                            public static class CreateFluidSourceEvent {}
                            public static class CropGrowEvent { public static class Pre {} public static class Post {} }
                            public static class EntityMultiPlaceEvent {}
                            public static class FarmlandTrampleEvent {}
                            public static class FluidPlaceBlockEvent {}
                        }
                    """.trimIndent(),
                    "net/minecraftforge/event/level/ChunkDataEvent.java" to "package net.minecraftforge.event.level; public class ChunkDataEvent { public static class Load {} public static class Save {} }",
                    "net/minecraftforge/event/level/ChunkWatchEvent.java" to "package net.minecraftforge.event.level; public class ChunkWatchEvent { public static class Watch {} public static class UnWatch {} }",
                    "net/minecraftforge/event/level/NoteBlockEvent.java" to "package net.minecraftforge.event.level; public class NoteBlockEvent { public static class Change {} public enum Note { C } public enum Octave { LOW } public static class Play {} }",
                    "net/minecraftforge/event/level/PistonEvent.java" to "package net.minecraftforge.event.level; public class PistonEvent { public enum PistonMoveType { EXTEND } public static class Pre {} public static class Post {} }",
                    "net/minecraftforge/event/level/LevelEvent.java" to "package net.minecraftforge.event.level; public class LevelEvent { public static class CreateSpawnPosition {} }",
                    "net/minecraftforge/data/event/GatherDataEvent.java" to "package net.minecraftforge.data.event; public class GatherDataEvent { public static class DataGeneratorConfig {} }",
                ),
            )
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.18.2-to-forge-1.19.2",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent(),
            )
            val plan = MigrationRoutes.planner.plan(
                PlatformCoordinate("forge", "1.18.2"),
                PlatformCoordinate("forge", "1.19.2"),
            )
            val ctx = MigrationEngine.context(plan, allowExperimental = true)
            requireNotNull(SdkPair.resolve(lock, ctx))
        }

        private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>): Path {
            val classesDir = srcRoot.resolve("classes").createDirectories()
            val javaFiles = sources.map { (rel, body) ->
                val p = srcRoot.resolve("src/$rel")
                p.parent.createDirectories()
                p.writeText(body)
                p
            }
            val javac = ToolProvider.getSystemJavaCompiler()
            val fm = javac.getStandardFileManager(null, null, null)
            val ok = javac.getTask(
                null,
                fm,
                null,
                listOf("-d", classesDir.toString()),
                null,
                fm.getJavaFileObjectsFromPaths(javaFiles),
            ).call()
            fm.close()
            assertTrue(ok, "Synthetic Forge 1.18.2/1.19.2 Wave 9 SDK stub compilation failed for $outJar")
            JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
                Files.walk(classesDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                        jar.putNextEntry(JarEntry(classesDir.relativize(cls).toString().replace('\\', '/')))
                        jar.write(Files.readAllBytes(cls))
                        jar.closeEntry()
                    }
                }
            }
            return outJar
        }

        private fun sha256(path: Path): String =
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
                .joinToString("") { "%02x".format(it) }
    }
}
