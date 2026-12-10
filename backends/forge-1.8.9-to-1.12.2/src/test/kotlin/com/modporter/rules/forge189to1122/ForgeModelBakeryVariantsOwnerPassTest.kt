package com.modporter.rules.forge189to1122
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals

class ForgeModelBakeryVariantsOwnerPassTest {
    @TempDir lateinit var dir: Path
    private val head = "package unrelated;\r\nimport net.minecraft.client.resources.model.ModelBakery; // retained\r\n"
    private fun file(body: String) = head + "class Example { void bind() { $body } }\r\n"

    @Test fun exactVariantRegistryChangesImportOnlyAndIdempotent() {
        val before = file("ModelBakery.registerItemVariants(owner.item, local, modelHolder.template); " +
            "ModelBakery.registerItemVariants(owner.item, loc);")
        val src = Files.writeString(dir.resolve("Example.java"), before)
        val pass = ForgeModelBakeryVariantsOwnerPass()
        assertEquals(1, pass.analyze(dir).changes.size)
        assertEquals(before, Files.readString(src))
        assertEquals(1, pass.apply(dir).changes.size)
        assertEquals(before.replace("client.resources.model.ModelBakery", "client.renderer.block.model.ModelBakery"), Files.readString(src))
        assertEquals(0, pass.apply(dir).changes.size)
    }

    @Test fun alternateMembersAndConcreteClassObservationAreHeld() {
        held(file("ModelBakery.registerItemVariants(owner.item, loc); ModelBakery.other();"))
        held(file("ModelBakery.registerItemVariants(owner.item, loc); Object t = ModelBakery.class;"))
        held(file("ModelBakery.registerItemVariants(owner.item, loc); Action t = ModelBakery::registerItemVariants;"))
    }

    @Test fun uncertainTypingAndArrayConstructionAreHeld() {
        held(file("ModelBakery.<ResourceLocation>registerItemVariants(owner.item, loc);"))
        held(file("ModelBakery.registerItemVariants(owner.item, null);"))
        held(file("ModelBakery.registerItemVariants(getItem(), loc);"))
        held(file("ModelBakery.registerItemVariants(owner.item, new ResourceLocation[]{loc});"))
    }

    @Test fun ambiguityAndUnknownHierarchyAreHeld() {
        held(file("Object ModelBakery = custom; ModelBakery.registerItemVariants(owner.item, loc);"))
        held(file("ModelBakery.registerItemVariants(owner.item, loc);").replace("class Example {", "class Example extends Unknown {"))
        held(file("ModelBakery.registerItemVariants(owner.item, loc);").replace("net.minecraft.client.resources.model.ModelBakery", "custom.ModelBakery"))
    }
    private fun held(before: String) {
        val src = Files.writeString(dir.resolve("Example.java"), before)
        val pass = ForgeModelBakeryVariantsOwnerPass()
        assertEquals(0, pass.apply(dir).changes.size)
        assertEquals(before, Files.readString(src))
    }
}
