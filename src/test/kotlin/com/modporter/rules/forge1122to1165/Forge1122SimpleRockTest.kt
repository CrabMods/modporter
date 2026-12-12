package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122SimpleRockTest {
    @TempDir lateinit var root: Path
    private val source get() = root.resolve("src/main/java/stone/Column.java")
    private val brick get() = source.resolveSibling("Tile.java")
    private val peer get() = source.resolveSibling("User.java")
    private val lang get() = root.resolve("src/main/resources/assets/company/lang/en_us.lang")
    private val json get() = lang.resolveSibling("en_us.json")
    private val pillar = """
        package stone;
        import net.minecraft.block.BlockRotatedPillar;
        import net.minecraft.block.SoundType;
        import net.minecraft.block.material.Material;
        public final class Column extends BlockRotatedPillar {
            public Column() {
                // The documentation on BlockRotatedPillar is not an old dependency.
                super(Material.ROCK);
                this.setSoundType(SoundType.STONE);
                this.setHardness(12.5F);
                this.setResistance(0.7F);
            }
        }
    """.trimIndent()
    private val block = pillar.replace("Column", "Tile").replace("BlockRotatedPillar", "Block")
        .replace("0.7F", "7.0F")
    private fun set(file: Path, text: String) {
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }
    private class Late(private val action: () -> Unit) : Forge1122ProjectResourcesPass() {
        override val name = "Late membership check"
        override val order = 180
        override val scopes = listOf(Scope("test.late") {
            Plan(emptyList(), null, { installed, _ -> if (installed) action() }, { it() })
        })
    }
    private fun pass(late: (() -> Unit)? = null) = Forge1122ProjectResourcesPass.combine(listOfNotNull(
        Forge1122StableProducerPass(Forge1122StableProducerPass.ROCK_MODE),
        Forge1122ProjectLanguagesPass("closed"), late?.let(::Late)))

    @BeforeEach fun setup() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null },
            "Stable-39, the prior resource reader and both stock MCP projections are required")
        set(source, pillar)
        set(brick, block)
        set(lang, "tile.column=Column\n")
    }

    @Test fun nativeResistanceUsesTwoRoundingsAndOverwritesTheHardnessFloor() {
        val preview = pass().analyze(root)
        assertTrue(preview.refusals.isEmpty(), preview.refusals.toString())
        assertEquals(5, preview.changes.size)
        assertEquals(pillar, Files.readString(source))
        assertFalse(Files.exists(json))
        val installed = pass().apply(root)
        assertTrue(installed.refusals.isEmpty(), installed.refusals.toString())
        assertEquals(4, installed.changes.count { it.file == source || it.file == brick })
        val after = Files.readString(source)
        assertTrue("extends RotatedPillarBlock" in after)
        assertTrue("documentation on BlockRotatedPillar" in after)
        assertTrue("hardnessAndResistance(12.5F, 0.42F).setRequiresTool()" in after, after)
        assertTrue("RotatedPillarBlock.AXIS, net.minecraft.util.Direction.Axis.X" in after)
        assertTrue("hardnessAndResistance(12.5F, 4.2F).setRequiresTool()" in Files.readString(brick))
        assertFalse("setDefaultState" in Files.readString(brick))
        assertTrue(Files.exists(json))
        val next = pass().apply(root)
        assertTrue(next.refusals.isEmpty() && next.changes.isEmpty(), next.refusals.toString())
    }

    @Test fun differentOrderEvaluatedReceiversOrLostCommentsHoldTheWholeGroup() {
        for (candidate in listOf(
            pillar.replace("this.setHardness(12.5F);\n        this.setResistance(0.7F);",
                "this.setResistance(0.7F);\n        this.setHardness(12.5F);"),
            pillar.replace("0.7F", "-0.0F"), pillar.replace("0.7F", "Math.abs(0.7F)"),
            pillar.replace("0.7F", "2.0E38F"), pillar.replace("Material.ROCK", "Material.WOOD"),
            pillar.replace("SoundType.STONE", "SoundType.WOOD"),
            pillar.replace("this.setResistance", "((Column) null).setResistance"),
            pillar.replace("this.setSoundType", "/* gameplay note */ this.setSoundType"),
            pillar.replace("public Column()", "public Column(int value)"),
        )) {
            assertNotEquals(pillar, candidate)
            set(source, candidate)
            val held = pass().apply(root)
            assertTrue(held.refusals.isNotEmpty() && held.changes.isEmpty(), candidate)
            assertEquals(candidate, Files.readString(source))
            assertEquals(block, Files.readString(brick))
            assertFalse(Files.exists(json))
        }
    }

    @Test fun constructorReferencesAndUnverifiedConsumersCannotEscape() {
        for (body in listOf("Object fresh = new Column();", "java.util.function.Supplier<Tile> make = Tile::new;",
            "Class<?> owner = Tile.class;", "net.minecraft.util.math.Vec3d unmapped;")) {
            set(peer, "package stone; class User { $body }")
            val held = pass().apply(root)
            assertTrue(held.refusals.isNotEmpty() && held.changes.isEmpty(), body)
            assertEquals(pillar, Files.readString(source))
            assertEquals(block, Files.readString(brick))
            assertFalse(Files.exists(json))
        }
    }

    @Test fun aPostimageWithTheModernDefaultAxisIsNotAlreadyMigrated() {
        assertEquals(5, pass().apply(root).changes.size)
        val changed = Files.readString(source).replace("Direction.Axis.X", "Direction.Axis.Y")
        set(source, changed)
        val result = pass().apply(root)
        assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty())
        assertEquals(changed, Files.readString(source))
    }

    @Test fun lateSourceAdditionUnwindsTwoBlockWritesAndLanguageCreation() {
        val externallyAdded = "package stone; class User { Tile tile = new Tile(); }"
        val held = pass {
            assertTrue("Direction.Axis.X" in Files.readString(source))
            assertTrue("hardnessAndResistance" in Files.readString(brick))
            assertTrue(Files.exists(json))
            set(peer, externallyAdded)
        }.apply(root)
        assertTrue(held.refusals.isNotEmpty() && held.changes.isEmpty())
        assertEquals(pillar, Files.readString(source))
        assertEquals(block, Files.readString(brick))
        assertFalse(Files.exists(json))
        assertEquals(externallyAdded, Files.readString(peer))
    }
}
