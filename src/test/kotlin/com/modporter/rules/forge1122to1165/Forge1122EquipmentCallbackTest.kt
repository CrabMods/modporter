package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122EquipmentCallbackTest {
    @TempDir lateinit var root: Path
    private val file get() = root.resolve("src/main/java/local/GearNotice.java")
    private val lang get() = root.resolve("src/main/resources/assets/local/lang/en_us.lang")
    private val json get() = lang.resolveSibling("en_us.json")
    private val body = """
        package local;
        import net.minecraft.item.ItemStack;
        import net.minecraft.inventory.EntityEquipmentSlot;
        import net.minecraft.entity.EntityLivingBase;
        public interface GearNotice {
            // EntityLivingBase and EntityEquipmentSlot are old names.
            void changed(final EntityLivingBase wearer, ItemStack incoming, EntityEquipmentSlot kind);
            void cancelled(EntityLivingBase target, ItemStack current, final EntityEquipmentSlot where);
        }
    """.trimIndent()
    private fun set(path: Path, source: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, source)
    }
    private fun pass() = Forge1122ProjectResourcesPass.combine(listOf(
        Forge1122StableProducerPass(Forge1122StableProducerPass.EQUIPMENT_MODE), Forge1122ProjectLanguagesPass("closed")))

    @BeforeEach fun setup() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null },
            "Stable source and independent stock controls required")
        set(file, body)
        set(lang, "local.gear=Slot\n")
    }

    @Test fun everySignatureRetainsItsMethodNameParametersAndComments() {
        val preview = pass().analyze(root)
        assertTrue(preview.refusals.isEmpty(), preview.refusals.toString())
        assertEquals(7, preview.changes.size)
        assertEquals(body, Files.readString(file))
        assertFalse(Files.exists(json))
        val applied = pass().apply(root)
        assertEquals(6, applied.changes.count { it.file == file })
        val expected = body.lines().joinToString("\n") {
            if (it.trimStart().startsWith("//")) it else it.replace("EntityEquipmentSlot", "EquipmentSlotType")
                .replace("EntityLivingBase", "LivingEntity")
        }
        assertEquals(expected, Files.readString(file))
        assertTrue(Files.exists(json))
        val again = pass().apply(root)
        assertTrue(again.changes.isEmpty() && again.refusals.isEmpty(), again.refusals.toString())
    }

    @Test fun methodBodiesOverloadsAndInheritedContractsHoldTheWholeScope() {
        for (candidate in listOf(
            body.replace("void changed(", "default void changed(").replace("kind);", "kind) {}"),
            body.replace("void changed", "int changed"),
            body.replace("ItemStack incoming, EntityEquipmentSlot kind", "EntityEquipmentSlot kind, ItemStack incoming"),
            body.replace("interface GearNotice", "interface GearNotice extends java.io.Serializable"),
            body.replace("final EntityEquipmentSlot where", "EntityEquipmentSlot... where"),
            body.replace("void cancelled(", "void changed(").replace("ItemStack current", "String current"),
            body.replace("void cancelled(", "int id = 7; void cancelled("),
            body.replace("import net.minecraft.item.ItemStack;", "import net.minecraft.item.*;"),
            body.replace("void cancelled(", "@Deprecated void cancelled("),
        )) {
            set(file, candidate)
            val held = pass().apply(root)
            assertTrue(held.changes.isEmpty() && held.refusals.isNotEmpty(), candidate)
            assertEquals(candidate, Files.readString(file))
            assertFalse(Files.exists(json))
        }
    }

    @Test fun evenUnqualifiedCallsOrAnImplicitImplementerInvalidateTheProjection() {
        for (peer in listOf("abstract class Peer implements GearNotice {}",
            "class Peer { void update(GearNotice n) { n.changed(null, null, null); } }")) {
            set(file.resolveSibling("Peer.java"), "package local; " + peer)
            val held = pass().apply(root)
            assertTrue(held.changes.isEmpty() && held.refusals.isNotEmpty(), held.refusals.toString())
            assertEquals(body, Files.readString(file))
            assertFalse(Files.exists(json))
        }
    }
}
