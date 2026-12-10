package com.modporter.rules.forge189to1122
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals

class ForgeImmutableMeshVariantLocationsPassTest {
    @TempDir lateinit var dir: Path

    private val original = "package fixture.mesh;\r\n" +
        "import fixture.data.Keys;\r\n" +
        "import net.minecraft.client.renderer.ItemMeshDefinition;\r\n" +
        "import net.minecraft.client.resources.model.ModelResourceLocation; // keep\r\n" +
        "import net.minecraft.item.ItemStack;\r\n" +
        "public class TwinModel implements ItemMeshDefinition {\r\n" +
        " public final ModelResourceLocation near = new ModelResourceLocation(Keys.ROOT + \":near\", \"inventory\");\r\n" +
        " public final ModelResourceLocation far = new ModelResourceLocation(Keys.ROOT + \":far\", \"normal\");\r\n" +
        " @Override public ModelResourceLocation getModelLocation(ItemStack stack) { return stack.getItemDamage() == 6 ? near : far; }\r\n" +
        "}\r\n"

    private val usage = "package fixture.wiring;\r\nimport fixture.mesh.TwinModel;\r\nimport fixture.data.Keys;\r\n" +
        "import net.minecraftforge.client.model.ModelLoader;\r\n" +
        "import net.minecraft.client.renderer.block.model.ModelBakery;\r\n" +
        "class Registry { void f() { TwinModel m = new TwinModel(); " +
        "ModelLoader.setCustomMeshDefinition(Keys.IT, m); ModelBakery.registerItemVariants(Keys.IT, m.near, m.far); } }\r\n"

    private fun setup(mesh: String = original, caller: String = usage, root: String = "\"domain\""): Path {
        Files.writeString(dir.resolve("Keys.java"), "package fixture.data;\nimport net.minecraft.item.Item;\n" +
            "public class Keys { public static final String ROOT = $root; public static final Item IT = null; }\n")
        Files.writeString(dir.resolve("Registry.java"), caller)
        return Files.writeString(dir.resolve("TwinModel.java"), mesh)
    }

    @Test fun importsOnlyWithCompleteClosedNativeConsumerAndIdempotence() {
        val file = setup()
        val pass = ForgeImmutableMeshVariantLocationsPass()
        assertEquals(1, pass.analyze(dir).changes.size)
        assertEquals(original, Files.readString(file))
        assertEquals(1, pass.apply(dir).changes.size)
        assertEquals(original.replace("client.resources.model.ModelResourceLocation", "client.renderer.block.model.ModelResourceLocation"),
            Files.readString(file))
        assertEquals(usage, Files.readString(dir.resolve("Registry.java")))
        assertEquals(0, pass.apply(dir).changes.size)
    }

    @Test fun uppercaseAndUnknownPathsStay() {
        held(setup(mesh = original.replace(":near", ":Near")))
        held(setup(root = "dynamic()"))
        held(setup(mesh = original.replace("Keys.ROOT + \":near\"", "other.resource()")))
    }

    @Test fun modelAndFieldEscapesStay() {
        held(setup(caller = usage.replace("ModelLoader.set", "unverified(m); ModelLoader.set")))
        held(setup(caller = usage.replace("ModelBakery.register", "inspect(m.near); ModelBakery.register")))
        held(setup(mesh = original.replace("? near : far", "? external() : far")))
        val f = setup()
        Files.writeString(dir.resolve("External.java"), "import fixture.mesh.TwinModel;\nclass External { TwinModel stored; }\n")
        held(f)
    }

    @Test fun foreignRegistryOrShadowedKeysStay() {
        held(setup(caller = usage.replace("net.minecraftforge.client.model.ModelLoader", "foreign.ModelLoader")))
        held(setup(caller = usage.replace("void f() {", "void f() { Object Keys = foreign;")))
    }

    private fun held(file: Path) {
        val before = Files.readString(file)
        assertEquals(0, ForgeImmutableMeshVariantLocationsPass().apply(dir).changes.size)
        assertEquals(before, Files.readString(file))
    }
}
