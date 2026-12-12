package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122VectorTransformTest {
    @TempDir lateinit var root: Path
    private val unit get() = root.resolve("src/main/java/region/Plane.java")
    private val lang get() = root.resolve("src/main/resources/assets/region/lang/en_us.lang")
    private val json get() = lang.resolveSibling("en_us.json")
    private val source = """
        package region;
        import net.minecraft.util.math.Vec3d;
        import net.minecraft.nbt.NBTTagCompound;
        public class Plane {
            public static Vec3d turn(Vec3d input, float radians) {
                return input.rotateYaw(radians);
            }
            public static NBTTagCompound put(Vec3d coordinate) {
                NBTTagCompound tag = new NBTTagCompound();
                tag.setDouble("East", coordinate.x);
                tag.setDouble("Height", coordinate.y);
                tag.setDouble("South", coordinate.z);
                return tag;
            }
            public static Vec3d get(NBTTagCompound tag) {
                return new Vec3d(tag.getDouble("East"), tag.getDouble("Height"), tag.getDouble("South"));
            }
        }
    """.trimIndent()
    private fun pass() = Forge1122ProjectResourcesPass.combine(listOf(
        Forge1122StableProducerPass(Forge1122StableProducerPass.TRANSFORM_MODE),
        Forge1122ProjectLanguagesPass("closed")))

    @Test fun genericGuardOnlyDefersToProvenCoordinateWrites() {
        val mode = Forge1122StableProducerPass(Forge1122StableProducerPass.TRANSFORM_MODE)
        val unselected = Forge1122NbtCompoundPass().analyze(root)
        assertTrue(unselected.skipped.any { "native floating NBT setter held" in it })
        val prior = Forge1122NbtCompoundPass(stableProducers = mode).apply(root)
        assertTrue(prior.skipped.isEmpty() && prior.errors.isEmpty() && prior.changes.isEmpty(), prior.toString())
        assertEquals(source, Files.readString(unit))
        val extra = source.replace("return input.rotateYaw",
            "new NBTTagCompound().setDouble(\"Outside\", -0.0D); return input.rotateYaw")
        Files.writeString(unit, extra)
        val held = Forge1122NbtCompoundPass(stableProducers = mode).apply(root)
        assertTrue(held.skipped.any { "native floating NBT setter held" in it })
        assertFalse(mode.ownsVectorCompound(root, unit, extra))
        assertTrue(pass().apply(root).refusals.isNotEmpty())
        assertEquals(extra, Files.readString(unit))
        assertFalse(Files.exists(json))
    }

    @BeforeEach fun setup() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null })
        Files.createDirectories(unit.parent)
        Files.createDirectories(lang.parent)
        Files.writeString(unit, source)
        Files.writeString(lang, "region.title=Geometry\n")
    }

    @Test fun preserveCoordinateKeysAndNormalizeOnlyLegacyAllocationSites() {
        val before = pass().analyze(root)
        assertTrue(before.refusals.isEmpty(), before.refusals.toString())
        assertEquals(source, Files.readString(unit))
        assertFalse(Files.exists(json))
        val staged = pass().apply(root)
        assertTrue(staged.refusals.isEmpty(), staged.refusals.toString())
        assertTrue(Files.exists(json))
        val target = Files.readString(unit)
        assertTrue("modporter\$yaw(input, radians)" in target)
        assertTrue("tag.putDouble(\"East\", coordinate.x)" in target)
        assertTrue("modporter\$vector(tag.getDouble(\"East\")" in target)
        assertTrue("return new Vector3d(x == 0.0D ? 0.0D : x" in target)
        val next = pass().apply(root)
        assertTrue(next.changes.isEmpty() && next.refusals.isEmpty(), next.refusals.toString())
    }

    @Test fun wrongAxisModifiedKeyAndEscapedTransformsMustNotPublishResources() {
        for (candidate in listOf(
            source.replace("coordinate.x", "coordinate.y"),
            source.replace("tag.getDouble(\"South\")", "tag.getDouble(\"West\")"),
            source.replace("coordinate.x", "coordinate.x + 1"),
            source.replace("coordinate.z", "coordinate.normalize().z"),
            source.replace("return tag;", "return tag.copy();"),
            source.replace("input.rotateYaw(radians)", "input.rotateYaw(radians).normalize()"),
            source.replace("new Vec3d(", "new /* keep */ Vec3d("),
            source.replace("float radians", "float radians, Object other"),
            source.replace("class Plane {", "class Plane { static int counter;"),
        )) {
            Files.writeString(unit, candidate)
            val held = pass().apply(root)
            assertTrue(held.changes.isEmpty() && held.refusals.isNotEmpty(), candidate)
            assertFalse(Files.exists(json))
            assertEquals(candidate, Files.readString(unit))
        }
    }

    @Test fun subtypeDispatchAndUnverifiedHelpersCannotSilentlyEnterTheProfile() {
        Files.writeString(unit.resolveSibling("Probe.java"),
            "package region; class Probe { Object read() { return Plane.turn(null, 1F); } }")
        val held = pass().apply(root)
        assertTrue(held.changes.isEmpty() && held.refusals.isNotEmpty(), held.refusals.toString())
        assertFalse(Files.exists(json))
        Files.delete(unit.resolveSibling("Probe.java"))
        assertTrue(pass().apply(root).refusals.isEmpty())
        val edited = Files.readString(unit).replace("x == 0.0D ? 0.0D : x", "x")
        Files.writeString(unit, edited)
        Files.delete(json)
        val again = pass().apply(root)
        assertTrue(again.changes.isEmpty() && again.refusals.isNotEmpty(), again.refusals.toString())
        assertFalse(Files.exists(json))
    }
}
