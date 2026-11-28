package com.modporter.core.transforms.shared

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LegacyArmorTextureOverridesTest {
    private val binding = "getPath().endsWith(\"_overlay.png\") ? \"overlay\" : null;"

    @Test
    fun `Create base armor override binds the legacy type and keeps its body`() {
        val source = """
            public class BaseArmorItem extends ArmorItem {
            	@Override
            	public String getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, String type) {
            		return String.format(Locale.ROOT, "%s:textures/models/armor/%s_layer_%d%s.png", textureLoc.getNamespace(), textureLoc.getPath(), slot == EquipmentSlot.LEGS ? 2 : 1, type == null ? "" : String.format(Locale.ROOT, "_%s", type));
            	}
            }
        """.trimIndent()

        val result = LegacyArmorTextureOverrides.rewrite(source)

        assertEquals(
            """
            public class BaseArmorItem extends ArmorItem {
            	@Override
            	public ResourceLocation getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, ArmorMaterial.Layer layer, boolean innerModel) {
            		String type = layer.texture(innerModel).$binding
            		return String.format(Locale.ROOT, "%s:textures/models/armor/%s_layer_%d%s.png", textureLoc.getNamespace(), textureLoc.getPath(), slot == EquipmentSlot.LEGS ? 2 : 1, type == null ? "" : String.format(Locale.ROOT, "_%s", type));
            	}
            }
            """.trimIndent(),
            result.source
        )
        assertEquals(1, result.methods.size)
        assertTrue(result.source.substring(result.methods.single().first).startsWith("public ResourceLocation getArmorTexture("))
        assertTrue(result.source.substring(0, result.methods.single().last + 1).endsWith("}"))
    }

    @Test
    fun `common Forge type shapes keep reading the bound legacy type`() {
        val shapes = listOf(
            "return type == null ? BASE : OVERLAY;",
            "if (\"overlay\".equals(type)) return OVERLAY; return BASE;",
            "return String.format(\"example:textures/models/armor/robe_layer_%d%s.png\", slot == EquipmentSlot.LEGS ? 2 : 1, type == null ? \"\" : \"_\" + type);",
            "return \"example:textures/models/armor/robe_\" + (type != null ? type : \"base\") + \".png\";",
        )
        for (shape in shapes) {
            val source = "class A {\n    public String getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, String type) {\n        $shape\n    }\n}\n"
            val result = LegacyArmorTextureOverrides.rewrite(source).source
            assertEquals(
                "class A {\n    public ResourceLocation getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, ArmorMaterial.Layer layer, boolean innerModel) {\n" +
                    "        String type = layer.texture(innerModel).$binding\n        $shape\n    }\n}\n",
                result
            )
            assertFalse(result.contains("dyeable()"), result)
        }
    }

    @Test
    fun `fresh parameter names never shadow names the override uses`() {
        val source = """
            class A {
                private final String layer = "example:textures/models/armor/";
                public String getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, @Nullable String type) {
                    boolean innerModel = slot == EquipmentSlot.LEGS;
                    return layer + (innerModel ? "2" : "1") + (type == null ? "" : "_" + type) + ".png";
                }
            }
        """.trimIndent()

        val result = LegacyArmorTextureOverrides.rewrite(source).source

        assertTrue(result.contains("public ResourceLocation getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, ArmorMaterial.Layer armorLayer, boolean innerArmorModel) {"), result)
        assertTrue(result.contains("String type = armorLayer.texture(innerArmorModel).$binding"), result)
        assertTrue(result.contains("boolean innerModel = slot == EquipmentSlot.LEGS;"), result)
        assertFalse(result.contains("@Nullable"), result)
    }

    @Test
    fun `a legacy parameter named like the new layer moves the layer to a fresh name`() {
        val source = "class A {\n\tpublic String getArmorTexture(ItemStack itemstack, Entity entity, EquipmentSlot slot, @Nullable String layer) {\n" +
            "\t\treturn PREFIX + (layer == null ? \"_dyed\" : \"_overlay\") + \".png\";\n\t}\n}\n"

        val result = LegacyArmorTextureOverrides.rewrite(source).source

        assertEquals(
            "class A {\n\tpublic ResourceLocation getArmorTexture(ItemStack itemstack, Entity entity, EquipmentSlot slot, ArmorMaterial.Layer armorLayer, boolean innerModel) {\n" +
                "\t\tString layer = armorLayer.texture(innerModel).$binding\n" +
                "\t\treturn PREFIX + (layer == null ? \"_dyed\" : \"_overlay\") + \".png\";\n\t}\n}\n",
            result
        )
    }

    @Test
    fun `an unread legacy parameter keeps its name and gets no binding`() {
        val source = "class A {\n    @Nullable\n    @Override\n    public String getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, String type) {\n" +
            "        return this.type + texture(stack) + type(slot) + Names::type;\n    }\n}\n"

        val structural = LegacyArmorTextureOverrides.rewrite(source).source
        val build = LegacyArmorTextureOverrides.rewrite(source, unusedLayerName = "layer").source

        assertTrue(structural.contains("public ResourceLocation getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, ArmorMaterial.Layer type, boolean innerModel) {"), structural)
        assertTrue(build.contains("public ResourceLocation getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, ArmorMaterial.Layer layer, boolean innerModel) {"), build)
        assertFalse(structural.contains("String type ="), structural)
        assertFalse(build.contains("String layer ="), build)
    }

    @Test
    fun `annotations, final parameters, qualified types and CRLF line endings survive`() {
        val source = "class A {\r\n    public @Nullable String getArmorTexture(final ItemStack stack, Entity entity, net.minecraft.world.entity.EquipmentSlot slot, final String type) {\r\n" +
            "        return \"overlay\".equals(type) ? null : BASE;\r\n    }\r\n}\r\n"

        val result = LegacyArmorTextureOverrides.rewrite(source, unusedLayerName = "layer").source

        assertEquals(
            "class A {\r\n    public @Nullable ResourceLocation getArmorTexture(final ItemStack stack, Entity entity, net.minecraft.world.entity.EquipmentSlot slot, ArmorMaterial.Layer layer, boolean innerModel) {\r\n" +
                "        final String type = layer.texture(innerModel).$binding\r\n" +
                "        return \"overlay\".equals(type) ? null : BASE;\r\n    }\r\n}\r\n",
            result
        )
    }

    @Test
    fun `every override of a file is rewritten and other getArmorTexture methods are left alone`() {
        val source = """
            class Outer {
                public String getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, String type) {
                    return type == null ? "a:b" : "a:c";
                }
                public static String getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, String type, int extra) {
                    return type;
                }
                static class Inner {
                    public String getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, String type) {
                        return "a:d";
                    }
                }
            }
        """.trimIndent()

        val result = LegacyArmorTextureOverrides.rewrite(source)

        assertEquals(2, result.methods.size)
        assertEquals(2, Regex("""public ResourceLocation getArmorTexture\(""").findAll(result.source).count())
        assertTrue(result.source.contains("public static String getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, String type, int extra)"))
        assertEquals(1, Regex("""String type = layer\.texture\(innerModel\)""").findAll(result.source).count(), result.source)
    }

    @Test
    fun `a call of the four-argument legacy hook inside an override fails closed`() {
        val source = """
            class A extends B {
                public String getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, String type) {
                    String inherited = super.getArmorTexture(stack, entity, slot, type);
                    return inherited == null ? "a:b" : inherited;
                }
            }
        """.trimIndent()

        val failure = assertThrows<IllegalStateException> { LegacyArmorTextureOverrides.rewrite(source) }
        assertTrue(failure.message!!.contains("four-argument getArmorTexture"), failure.message)
    }

    @Test
    fun `return values become resource locations and literal nulls stay null`() {
        assertEquals("ResourceLocation.parse(String.format(\"%s\", x))", LegacyArmorTextureOverrides.resourceLocationReturn(" String.format(\"%s\", x) "))
        assertEquals("ResourceLocation.parse(\"a:\" + b)", LegacyArmorTextureOverrides.resourceLocationReturn("\"a:\" + b"))
        assertEquals("null", LegacyArmorTextureOverrides.resourceLocationReturn("null"))
        assertEquals(
            "type == null ? null : ResourceLocation.parse(\"a:b\" + type)",
            LegacyArmorTextureOverrides.resourceLocationReturn("type == null ? null : \"a:b\" + type")
        )
        assertEquals(
            "(\"overlay\".equals(type) ? ResourceLocation.parse(OVERLAY) : null)",
            LegacyArmorTextureOverrides.resourceLocationReturn("(\"overlay\".equals(type) ? OVERLAY : null)")
        )
        assertEquals(
            "ResourceLocation.parse(type == null ? \"a:b\" : \"a:c\")",
            LegacyArmorTextureOverrides.resourceLocationReturn("type == null ? \"a:b\" : \"a:c\"")
        )
        assertEquals(
            "a ? null : b ? ResourceLocation.parse(\"x:y\") : null",
            LegacyArmorTextureOverrides.resourceLocationReturn("a ? null : b ? \"x:y\" : null")
        )
        assertEquals("ResourceLocation.parse((a + b))", LegacyArmorTextureOverrides.resourceLocationReturn("(a + b)"))
    }
}
