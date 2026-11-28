package com.modporter.core.transforms.structural

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Differential check of the migrated `getArmorTexture` overrides: each fixture runs as its Forge 1.20.1 source under the
 * 1.20.1 armor layer (`HumanoidArmorLayer#getArmorResource` + `ForgeHooksClient#getArmorTexture`: passes `null`, and
 * `"overlay"` for a dyeable item) and as its migrated source under the 1.21.1 armor layer (`ClientHooks#getArmorTexture`
 * over the material's layers: `Layer(id)`, or `Layer(id, "", true)` + `Layer(id, "_overlay", false)` for a dyeable
 * material, as vanilla leather and the porter's materials build them). Stubs copy the members those paths execute:
 * `ArmorMaterial.Layer#resolveTexture` and the `ResourceLocation` split and character checks.
 */
class LegacyArmorTextureOverridesRuntimeTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `migrated overrides return the 1_20_1 texture of every armor render pass`() {
        val fixtures = fixtures()
        val pass = StructuralRefactorPass()
        val migrated = fixtures.mapValues { (_, source) -> pass.migrateLegacyItemExtensionAndProjectileApis(source) }
        val legacyClasses = compile("legacy", legacyStubs() + fixtures.mapKeys { "fixture/${it.key}.java" })
        val currentClasses = compile("current", currentStubs() + migrated.mapKeys { "fixture/${it.key}.java" })

        for (fixture in fixtures.keys) {
            for ((material, dyeable) in listOf("create:copper_diving" to false, "example:straw" to true, "minecraft:leather" to true)) {
                val legacy = run(legacyClasses, "fixture.$fixture", material, dyeable)
                val current = run(currentClasses, "fixture.$fixture", material, dyeable)
                assertEquals(legacy, current, "$fixture on $material (dyeable=$dyeable)\n${migrated.getValue(fixture)}")
                assertTrue(legacy.lines().none { it.endsWith("!") }, "$fixture renders without exception on 1.20.1:\n$legacy")
            }
        }
        assertEquals(
            "HEAD#0=create:textures/models/armor/copper_diving_layer_1.png\n" +
                "CHEST#0=create:textures/models/armor/copper_diving_layer_1.png\n" +
                "LEGS#0=create:textures/models/armor/copper_diving_layer_2.png\n" +
                "FEET#0=create:textures/models/armor/copper_diving_layer_1.png\n",
            run(currentClasses, "fixture.CreateBaseArmor", "create:copper_diving", false)
        )
    }

    @Test
    fun `the 0_4_0 Create output threw on every 1_21_1 armor render pass`() {
        val released = mapOf(
            "fixture/CreateBaseArmor.java" to """
                package fixture;

                import java.util.Locale;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.world.entity.Entity;
                import net.minecraft.world.entity.EquipmentSlot;
                import net.minecraft.world.item.ArmorMaterial;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.ItemStack;

                public class CreateBaseArmor extends Item {
                	protected final ResourceLocation textureLoc = ResourceLocation.fromNamespaceAndPath("create", "copper_diving");

                	@Override
                	public ResourceLocation getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, ArmorMaterial.Layer type, boolean innerModel) {
                		return ResourceLocation.parse(String.format(Locale.ROOT, "%s:textures/models/armor/%s_layer_%d%s.png", textureLoc.getNamespace(), textureLoc.getPath(), slot == EquipmentSlot.LEGS ? 2 : 1, type.dyeable() ? "" : String.format(Locale.ROOT, "_%s", type)));
                	}
                }
            """.trimIndent()
        )
        val classes = compile("released", currentStubs() + released)
        assertEquals("HEAD#0=!\nCHEST#0=!\nLEGS#0=!\nFEET#0=!\n", run(classes, "fixture.CreateBaseArmor", "create:copper_diving", false))
    }

    private fun run(classes: Path, fixture: String, material: String, dyeable: Boolean): String =
        URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("probe.ArmorLayerProbe")
                .getMethod("render", String::class.java, String::class.java, Boolean::class.javaPrimitiveType)
                .invoke(null, fixture, material, dyeable) as String
        }

    private fun compile(name: String, sources: Map<String, String>): Path {
        val root = tempDir.resolve(name)
        val sourceRoot = root.resolve("src").createDirectories()
        for ((relative, source) in sources) {
            val file = sourceRoot.resolve(relative)
            file.parent.createDirectories()
            file.writeText(source)
        }
        val classes = root.resolve("classes").createDirectories()
        val compiler = ToolProvider.getSystemJavaCompiler() ?: error("JDK compiler is required for the armor texture differential test")
        val diagnostics = ByteArrayOutputStream()
        val javaFiles = Files.walk(sourceRoot).use { stream -> stream.filter { it.extension == "java" }.map { it.toString() }.toList() }
        val result = compiler.run(null, diagnostics, diagnostics, *(listOf("-d", classes.toString()) + javaFiles).toTypedArray())
        assertEquals(0, result, diagnostics.toString() + sources.filterKeys { it.startsWith("fixture/") }.values.joinToString("\n"))
        return classes
    }

    /** Forge 1.20.1 overrides: Create's BaseArmorItem body verbatim, and the common Forge uses of `type`. */
    private fun fixtures(): Map<String, String> {
        fun fixture(name: String, parameter: String, body: String) = """
            package fixture;

            import java.util.Locale;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import org.jetbrains.annotations.Nullable;

            public class NAME extends Item {
            	protected final ResourceLocation textureLoc = ResourceLocation.fromNamespaceAndPath("create", "copper_diving");

            	@Override
            	public String getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, PARAMETER) {
            BODY
            	}
            }
        """.trimIndent().replace("NAME", name).replace("PARAMETER", parameter).replace("BODY", body)
        return mapOf(
            "CreateBaseArmor" to fixture(
                "CreateBaseArmor", "String type",
                "\t\treturn String.format(Locale.ROOT, \"%s:textures/models/armor/%s_layer_%d%s.png\", textureLoc.getNamespace(), textureLoc.getPath(), slot == EquipmentSlot.LEGS ? 2 : 1, type == null ? \"\" : String.format(Locale.ROOT, \"_%s\", type));"
            ),
            "NullCheckConcatenation" to fixture(
                "NullCheckConcatenation", "@Nullable String layer",
                "\t\treturn \"example:textures/models/armor/arctic_\" + (slot == EquipmentSlot.LEGS ? \"2\" : \"1\") + (layer == null ? \"_dyed\" : \"_overlay\") + \".png\";"
            ),
            "OverlayEquals" to fixture(
                "OverlayEquals", "String type",
                "\t\tif (\"overlay\".equals(type)) {\n\t\t\treturn \"example:textures/models/armor/cloak_overlay.png\";\n\t\t}\n\t\treturn \"example:textures/models/armor/cloak.png\";"
            ),
            "FormatSuffix" to fixture(
                "FormatSuffix", "String type",
                "\t\treturn String.format(\"example:textures/models/armor/robe_layer_%d%s.png\", slot == EquipmentSlot.LEGS ? 2 : 1, type == null ? \"\" : \"_\" + type);"
            ),
            "RawConcatenation" to fixture(
                "RawConcatenation", "String type",
                "\t\treturn \"example:textures/models/armor/plain_\" + type + \".png\";"
            ),
            "NotNullCheck" to fixture(
                "NotNullCheck", "String type",
                "\t\tString suffix = \"\";\n\t\tif (type != null) {\n\t\t\tsuffix = \"_\" + type;\n\t\t}\n\t\treturn \"example:textures/models/armor/kimono\" + suffix + \".png\";"
            ),
            "DefaultForBase" to fixture(
                "DefaultForBase", "String type",
                "\t\treturn type == null ? null : \"example:textures/models/armor/glow_\" + type + \".png\";"
            ),
            "UnusedType" to fixture(
                "UnusedType", "String type",
                "\t\treturn String.format(\"%s:textures/models/armor/%s_layer_%s.png\", textureLoc.getNamespace(), textureLoc.getPath(), slot == EquipmentSlot.LEGS ? 2 : 1);"
            ),
        )
    }

    private fun legacyStubs(): Map<String, String> = commonStubs() + mapOf(
        "net/minecraft/resources/ResourceLocation.java" to resourceLocation(legacy = true),
        "net/minecraft/world/item/Item.java" to """
            package net.minecraft.world.item;

            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EquipmentSlot;

            public class Item {
                public String getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, String type) {
                    return null;
                }
            }
        """.trimIndent(),
        // HumanoidArmorLayer#renderArmorPiece/getArmorResource and ForgeHooksClient#getArmorTexture (Forge 47.3.0)
        "probe/ArmorLayerProbe.java" to """
            package probe;

            import java.util.Locale;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;

            public final class ArmorLayerProbe {
                public static String render(String fixture, String material, boolean dyeable) throws Exception {
                    Item item = (Item) Class.forName(fixture).getDeclaredConstructor().newInstance();
                    StringBuilder out = new StringBuilder();
                    for (EquipmentSlot slot : new EquipmentSlot[] { EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET }) {
                        String[] passes = dyeable ? new String[] { null, "overlay" } : new String[] { null };
                        for (int pass = 0; pass < passes.length; pass++) {
                            String type = passes[pass];
                            out.append(slot).append('#').append(pass).append('=');
                            try {
                                String texture = material;
                                String domain = "minecraft";
                                int idx = texture.indexOf(':');
                                if (idx != -1) {
                                    domain = texture.substring(0, idx);
                                    texture = texture.substring(idx + 1);
                                }
                                String s1 = String.format(Locale.ROOT, "%s:textures/models/armor/%s_layer_%d%s.png", domain, texture, (slot == EquipmentSlot.LEGS ? 2 : 1), type == null ? "" : String.format(Locale.ROOT, "_%s", type));
                                String result = item.getArmorTexture(new ItemStack(), new Entity(), slot, type);
                                s1 = result != null ? result : s1;
                                out.append(new ResourceLocation(s1));
                            } catch (RuntimeException failure) {
                                out.append('!');
                            }
                            out.append('\n');
                        }
                    }
                    return out.toString();
                }
            }
        """.trimIndent(),
    )

    private fun currentStubs(): Map<String, String> = commonStubs() + mapOf(
        "net/minecraft/resources/ResourceLocation.java" to resourceLocation(legacy = false),
        "net/minecraft/world/item/Item.java" to """
            package net.minecraft.world.item;

            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EquipmentSlot;

            public class Item {
                public ResourceLocation getArmorTexture(ItemStack stack, Entity entity, EquipmentSlot slot, ArmorMaterial.Layer layer, boolean innerModel) {
                    return null;
                }
            }
        """.trimIndent(),
        // ArmorMaterial.Layer as in Minecraft 1.21.1
        "net/minecraft/world/item/ArmorMaterial.java" to """
            package net.minecraft.world.item;

            import net.minecraft.resources.ResourceLocation;

            public final class ArmorMaterial {
                public static final class Layer {
                    private final ResourceLocation assetName;
                    private final String suffix;
                    private final boolean dyeable;
                    private final ResourceLocation innerTexture;
                    private final ResourceLocation outerTexture;

                    public Layer(ResourceLocation assetName, String suffix, boolean dyeable) {
                        this.assetName = assetName;
                        this.suffix = suffix;
                        this.dyeable = dyeable;
                        this.innerTexture = this.resolveTexture(true);
                        this.outerTexture = this.resolveTexture(false);
                    }

                    public Layer(ResourceLocation assetName) {
                        this(assetName, "", false);
                    }

                    private ResourceLocation resolveTexture(boolean innerTexture) {
                        return this.assetName.withPath(p -> "textures/models/armor/" + this.assetName.getPath() + "_layer_" + (innerTexture ? 2 : 1) + this.suffix + ".png");
                    }

                    public ResourceLocation texture(boolean innerTexture) {
                        return innerTexture ? this.innerTexture : this.outerTexture;
                    }

                    public boolean dyeable() {
                        return this.dyeable;
                    }
                }
            }
        """.trimIndent(),
        // HumanoidArmorLayer#renderArmorPiece and ClientHooks#getArmorTexture (NeoForge 21.1.230)
        "probe/ArmorLayerProbe.java" to """
            package probe;

            import java.util.List;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.item.ArmorMaterial;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;

            public final class ArmorLayerProbe {
                public static String render(String fixture, String material, boolean dyeable) throws Exception {
                    Item item = (Item) Class.forName(fixture).getDeclaredConstructor().newInstance();
                    ResourceLocation id = ResourceLocation.parse(material);
                    List<ArmorMaterial.Layer> layers = dyeable
                        ? List.of(new ArmorMaterial.Layer(id, "", true), new ArmorMaterial.Layer(id, "_overlay", false))
                        : List.of(new ArmorMaterial.Layer(id));
                    StringBuilder out = new StringBuilder();
                    for (EquipmentSlot slot : new EquipmentSlot[] { EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET }) {
                        boolean innerModel = slot == EquipmentSlot.LEGS;
                        for (int pass = 0; pass < layers.size(); pass++) {
                            ArmorMaterial.Layer layer = layers.get(pass);
                            out.append(slot).append('#').append(pass).append('=');
                            try {
                                ResourceLocation result = item.getArmorTexture(new ItemStack(), new Entity(), slot, layer, innerModel);
                                out.append(result != null ? result : layer.texture(innerModel));
                            } catch (RuntimeException failure) {
                                out.append('!');
                            }
                            out.append('\n');
                        }
                    }
                    return out.toString();
                }
            }
        """.trimIndent(),
    )

    private fun commonStubs(): Map<String, String> = mapOf(
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item;\n\npublic class ItemStack {\n}\n",
        "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity;\n\npublic class Entity {\n}\n",
        "net/minecraft/world/entity/EquipmentSlot.java" to "package net.minecraft.world.entity;\n\npublic enum EquipmentSlot { MAINHAND, OFFHAND, FEET, LEGS, CHEST, HEAD }\n",
        "org/jetbrains/annotations/Nullable.java" to "package org.jetbrains.annotations;\n\npublic @interface Nullable {\n}\n",
    )

    /** `ResourceLocation`'s `namespace:path` split (default namespace `minecraft`) and character checks, shared by 1.20.1 and 1.21.1. */
    private fun resourceLocation(legacy: Boolean): String {
        val entryPoints = if (legacy) """
                public ResourceLocation(String location) {
                    this(decompose(location));
                }

                private ResourceLocation(String[] parts) {
                    this(parts[0], parts[1]);
                }

                private static String[] decompose(String location) {
                    String[] parts = new String[] { "minecraft", location };
                    int i = location.indexOf(':');
                    if (i >= 0) {
                        parts[1] = location.substring(i + 1);
                        if (i >= 1) {
                            parts[0] = location.substring(0, i);
                        }
                    }
                    return parts;
                }
        """ else """
                public static ResourceLocation parse(String location) {
                    int i = location.indexOf(':');
                    if (i >= 0) {
                        String path = location.substring(i + 1);
                        return i != 0 ? new ResourceLocation(location.substring(0, i), path) : new ResourceLocation("minecraft", path);
                    }
                    return new ResourceLocation("minecraft", location);
                }

                public ResourceLocation withPath(java.util.function.UnaryOperator<String> operator) {
                    return new ResourceLocation(this.namespace, operator.apply(this.path));
                }
        """
        return """
            package net.minecraft.resources;

            public final class ResourceLocation {
                private final String namespace;
                private final String path;

                private ResourceLocation(String namespace, String path, boolean checked) {
                    this.namespace = namespace;
                    this.path = path;
                }

                ${if (legacy) "public" else "private"} ResourceLocation(String namespace, String path) {
                    this(check(namespace, "[a-z0-9_.-]+"), check(path, "[a-z0-9/._-]+"), true);
                }

                public static ResourceLocation fromNamespaceAndPath(String namespace, String path) {
                    return new ResourceLocation(namespace, path);
                }

                private static String check(String value, String characters) {
                    if (!value.matches(characters)) {
                        throw new IllegalArgumentException("Non [a-z0-9/._-] character in resource location: " + value);
                    }
                    return value;
                }
            $entryPoints
                public String getNamespace() {
                    return this.namespace;
                }

                public String getPath() {
                    return this.path;
                }

                @Override
                public String toString() {
                    return this.namespace + ":" + this.path;
                }
            }
        """.trimIndent()
    }
}
