package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192ItemRendererContextTest {
    @TempDir lateinit var root: Path
    private val rule = Forge1192ItemRendererContext
    private val body = """
        package palette;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.world.item.ItemDisplayContext;
        import net.minecraft.world.item.ItemStack;

        public final class Icon extends BlockEntityWithoutLevelRenderer {
            private final StringBuilder trace = new StringBuilder();

            public Icon() {
                super(null, null);
            }

            @Override
            public void renderByItem(ItemStack stack, ItemDisplayContext view, PoseStack pose,
                                     MultiBufferSource buffer, int light, int overlay) {
                trace.append(light).append(':').append(overlay).append(':');
                if (view == ItemDisplayContext.GUI) trace.append('C');
                else trace.append('W');
                transform(view, trace);
                trace.append(';');
            }

            private static void transform(ItemDisplayContext mode, StringBuilder log) {
                if (mode == ItemDisplayContext.GUI) log.append("gui");
                else if (mode.firstPerson()) log.append("first");
                else if (mode == ItemDisplayContext.GROUND) log.append("ground");
                else if (ItemDisplayContext.FIXED == mode) log.append("fixed");
                else if (mode == ItemDisplayContext.HEAD) log.append("head");
                else if (mode != ItemDisplayContext.NONE) log.append("third");
                else log.append("none");
            }

            public String drain() {
                String s = trace.toString();
                trace.setLength(0);
                return s;
            }
        }
    """.trimIndent()
    private val target = "net.minecraft.client.renderer.block.model.ItemTransforms.TransformType"

    private fun file(name: String, text: String): Path {
        val p = root.resolve("src/main/java/palette/$name.java")
        p.parent.createDirectories()
        p.writeText(text)
        return p
    }

    private fun refuses(text: String = body) {
        val p = file("Icon", text)
        val second = body.replace("Icon", "Alternate")
        val q = file("Alternate", second)
        val dry = rule.analyze(root)
        assertEquals(1, dry.refusals.size, dry.toString())
        assertEquals(0, dry.changeCount)
        assertEquals(dry, rule.apply(root))
        assertEquals(text, p.readText())
        assertEquals(second, q.readText())
    }

    @Test fun followsOneNativeRendererIntoTheClosedHelperAndPreservesEveryOtherByte() {
        val source = "// original ItemDisplayContext\r\n" + body.replace("\n", "\r\n")
            .replace("trace.append(';');", "trace.append(';'); // keep ItemDisplayContext")
        val p = file("Icon", source)
        val dry = rule.analyze(root)
        assertEquals(9, dry.changeCount, dry.toString())
        assertEquals(source, p.readText())
        assertEquals(dry, rule.apply(root))
        val expected = source.replace("net.minecraft.world.item.ItemDisplayContext", target)
            .replace("ItemDisplayContext ", "TransformType ").replace("ItemDisplayContext.", "TransformType.")
        assertEquals(expected, p.readText())
        assertTrue("mode.firstPerson()" in p.readText())
        assertEquals(0, rule.apply(root).changeCount)
    }

    @Test fun alsoAcceptsAPrivateConstructorAndNoHelper() {
        val v = body.replace("public final class Icon", "public class Icon")
            .replace("public Icon()", "private Icon()")
            .replace("transform(view, trace);", "if (view.firstPerson()) trace.append('H');")
        val source = v.substringBefore("    private static void transform") + "}"
        val p = file("Icon", source)
        assertEquals(3, rule.apply(root).changeCount)
        assertTrue("TransformType.GUI" in p.readText())
        assertTrue("view.firstPerson()" in p.readText())
    }

    @Test fun refusesOpenOrEscapingContextsAndDoesNotWriteAPrecedingValidRenderer() {
        for (bad in listOf(
            body.replace("public final class Icon", "public class Icon"),
            body.replace("extends BlockEntityWithoutLevelRenderer", "extends Widget"),
            body.replace("net.minecraft.world.item.ItemStack;", "other.ItemStack;"),
            body.replace("MultiBufferSource buffer", "Object buffer"),
            body.replace("@Override", ""),
            body.replace("private static void transform", "public static void transform"),
            body.replace("transform(view, trace)", "transform(other, trace)"),
            body.replace("transform(view, trace)", "this.transform(view, trace)"),
            body.replace("transform(view, trace);", "transform(view, trace); transform(view, trace);"),
            body.replace("mode.firstPerson()", "mode.isModded()"),
            body.replace("mode.firstPerson()", "mode.ordinal() == 3"),
            body.replace("mode.firstPerson()", "read(mode)"),
            body.replace("ItemDisplayContext.GROUND", "ItemDisplayContext.CUSTOM"),
            body.replace("view == ItemDisplayContext.GUI", "view == target"),
            body.replace("trace.append(';');", "trace.append(ItemDisplayContext.values());"),
            body.replace("trace.append(';');", "trace.append(view);"),
            body.replace("trace.append(';');", "sink = () -> view.firstPerson();"),
            body.replace("trace.append(';');", "view = null;"),
            body.replace("trace.append(';');", "Object TransformType = null;"),
            body.replace("trace.append(';');", "trace.append(ItemDisplayContext.GUI.getId());"),
            body.replace("class Icon extends", "class Icon<TransformType> extends"),
        )) refuses(bad)
    }

    @Test fun refusesExternalInvocationsAndForeignSdkOwners() {
        for (peer in listOf(
            "package palette; class Other { void render(Icon i) { i.renderByItem(null,null,null,null,0,0); } }",
            "package palette; class Other { Unknown callback = Icon::renderByItem; }",
            "package palette; @interface Override {}",
            "package net.minecraft.world.item; class ItemDisplayContext {}",
            "package net.minecraft.client.renderer; class BlockEntityWithoutLevelRenderer {}",
            "package net.minecraft.client.renderer.block.model; class ItemTransforms {}",
            "package com.mojang.blaze3d.vertex; class PoseStack {}",
            "package com.m\\u006fjang.blaze3d.vertex; class PoseStack {}",
        )) {
            file("Peer", peer)
            refuses()
        }
    }

    @Test fun unrelatedModelDataAndCommonCodeStayUntouched() {
        val d = "package t; import net.minecraft.world.item.ItemDisplayContext; class Data { Object k=ItemDisplayContext.GUI; }"
        val p = file("Data", d)
        val result = rule.apply(root)
        assertEquals(0, result.changeCount)
        assertTrue(result.refusals.isEmpty())
        assertEquals(d, p.readText())
    }
}
