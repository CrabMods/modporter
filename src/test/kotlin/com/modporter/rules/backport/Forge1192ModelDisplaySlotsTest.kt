package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192ModelDisplaySlotsTest {
    @TempDir lateinit var root: Path
    private val source get() = root.resolve("src/main/java/example/TypedModel.java")
    private val body = """
        package example;
        import com.google.gson.JsonObject;
        import net.minecraft.world.item.ItemDisplayContext;
        import net.minecraftforge.client.model.generators.ItemModelBuilder;
        public final class TypedModel {
           public static JsonObject payload(ItemModelBuilder builder) {
              return builder.transforms()
                  .transform(ItemDisplayContext.NONE).rotation(1.0F,-2.0F,3.0F).translation(0.25F,0.5F,1.0F).scale(0.75F).end()
                  .transform(ItemDisplayContext.THIRD_PERSON_LEFT_HAND).rotation(2.0F,-2.0F,3.0F).translation(0.25F,0.5F,1.0F).scale(0.75F).end()
                  .transform(ItemDisplayContext.THIRD_PERSON_RIGHT_HAND).rotation(3.0F,-2.0F,3.0F).translation(0.25F,0.5F,1.0F).scale(0.75F).end()
                  .transform(ItemDisplayContext.FIRST_PERSON_LEFT_HAND).rotation(4.0F,-2.0F,3.0F).translation(0.25F,0.5F,1.0F).scale(0.75F).end()
                  .transform(ItemDisplayContext.FIRST_PERSON_RIGHT_HAND).rotation(5.0F,-2.0F,3.0F).translation(0.25F,0.5F,1.0F).scale(0.75F).end()
                  .transform(ItemDisplayContext.HEAD).rotation(6.0F,-2.0F,3.0F).translation(0.25F,0.5F,1.0F).scale(0.75F).end()
                  .transform(ItemDisplayContext.GUI).rotation(7.0F,-2.0F,3.0F).translation(0.25F,0.5F,1.0F).scale(0.75F).end()
                  .transform(ItemDisplayContext.GROUND).rotation(8.0F,-2.0F,3.0F).translation(0.25F,0.5F,1.0F).scale(0.75F).end()
                  .transform(ItemDisplayContext.FIXED).rotation(9.0F,-2.0F,3.0F).translation(0.25F,0.5F,1.0F).scale(0.75F).end()
                  .end().toJson();
           }
        }
    """.trimIndent()

    @Test fun `verified Forge model preserves nine slots and vector arguments`() {
        source.parent.createDirectories()
        source.writeText(body)
        val dry = Forge1192ModelDisplaySlots.analyze(root)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(9, dry.changes.size)
        assertEquals(body,source.readText())
        assertEquals(dry,Forge1192ModelDisplaySlots.apply(root))
        assertEquals(body.replace("net.minecraft.world.item.ItemDisplayContext", "net.minecraft.client.renderer.block.model.ItemTransforms.TransformType")
            .replace("ItemDisplayContext.", "TransformType."), source.readText())
        assertTrue(Forge1192ModelDisplaySlots.apply(root).changes.isEmpty())
    }

    @Test fun `unknown slot and shadowed target never partially rewrite a file`() {
        source.parent.createDirectories()
        for(bad in listOf(body.replace("ItemDisplayContext.FIXED","ItemDisplayContext.UNKNOWN_MODDED"),
            body.replace("public final class TypedModel {","public final class TypedModel { static Object TransformType;"))) {
            source.writeText(bad)
            val result=Forge1192ModelDisplaySlots.apply(root)
            assertTrue(result.errors.size==1 && result.changes.isEmpty(),result.toString())
            assertEquals(bad,source.readText())
        }
    }
}
