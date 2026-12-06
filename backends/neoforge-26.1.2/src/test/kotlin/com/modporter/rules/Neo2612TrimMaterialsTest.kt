package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612TrimMaterials
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** 1.21.1 trim materials in 26.1.2 (Neo2612TrimMaterials). */
class Neo2612TrimMaterialsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, value: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun material(root: Path, name: String, ingredient: String, index: Double) = put(root, "data/aether/trim_material/$name.json", """
        {
          "asset_name": "$name",
          "description": { "color": "#7A36E0", "translate": "trim_material.aether.$name" },
          "ingredient": "$ingredient",
          "item_model_index": $index
        }
    """)

    private fun reference(id: String) = buildJsonObject { put("type", "minecraft:model"); put("model", id) }

    @Test fun `trim_type overrides select the model 1_21_1 picked for each material index`() {
        val root = temp.resolve("resources")
        material(root, "zanite", "aether:zanite_gemstone", 1.0)
        material(root, "gravitite", "aether:enchanted_gravitite", 1.0)
        material(root, "golden_amber", "aether:golden_amber", 0.6)
        val trims = Neo2612TrimMaterials()
        val materials = trims.materials(listOf(root))
        assertEquals(listOf("aether:golden_amber", "aether:gravitite", "aether:zanite"), materials.keys.toList())
        val vanilla = listOf("quartz" to 0.1, "iron" to 0.2, "netherite" to 0.3, "redstone" to 0.4, "copper" to 0.5, "gold" to 0.6, "emerald" to 0.7,
            "diamond" to 0.8, "lapis" to 0.9, "amethyst" to 1.0)
        val overrides = vanilla.map { (name, threshold) -> buildJsonObject {
            put("model", "aether:item/zanite_helmet_${name}_trim"); putJsonObject("predicate") { put("minecraft:trim_type", threshold) }
        } }
        val base = reference("aether:item/zanite_helmet")
        val selected = assertNotNull(trims.select("aether:item/zanite_helmet", temp.resolve("zanite_helmet.json"), overrides, base, materials, ::reference))
        assertEquals("minecraft:select", selected["type"]!!.jsonPrimitive.content)
        assertEquals("minecraft:trim_material", selected["property"]!!.jsonPrimitive.content)
        assertEquals(base, selected["fallback"])
        val cases = selected["cases"]!!.jsonArray.map { it.jsonObject }
        fun whens(model: String) = cases.single { it["model"]!!.jsonObject["model"]!!.jsonPrimitive.content == model }["when"]!!.let { value ->
            if (value is JsonArray) value.map { it.jsonPrimitive.content } else listOf(value.jsonPrimitive.content)
        }
        // zanite 1.0 and gravitite 1.0 -> amethyst, golden_amber 0.6 -> gold (the last override whose threshold the index reaches).
        assertEquals(listOf("minecraft:amethyst", "aether:gravitite", "aether:zanite"), whens("aether:item/zanite_helmet_amethyst_trim"))
        assertEquals(listOf("minecraft:gold", "aether:golden_amber"), whens("aether:item/zanite_helmet_gold_trim"))
        assertEquals(listOf("minecraft:quartz"), whens("aether:item/zanite_helmet_quartz_trim"))
        assertEquals(10, cases.size)
        // Other predicates are not this contract.
        val other = listOf(buildJsonObject { put("model", "a:item/b"); putJsonObject("predicate") { put("minecraft:pull", 0.5) } })
        assertNull(trims.select("a:item/c", temp.resolve("c.json"), other, reference("a:item/c"), materials, ::reference))
        assertTrue(trims.notes().any { "aether:item/zanite_helmet" in it.text && "platform-wide" in it.text })
    }

    @Test fun `an override at threshold zero is the untrimmed fallback`() {
        val trims = Neo2612TrimMaterials()
        val overrides = listOf(0.0 to "a:item/zero", 0.5 to "a:item/half").map { (threshold, model) -> buildJsonObject {
            put("model", model); putJsonObject("predicate") { put("trim_type", threshold) }
        } }
        val selected = assertNotNull(trims.select("a:item/base", temp.resolve("base.json"), overrides, reference("a:item/base"), emptyMap(), ::reference))
        assertEquals(reference("a:item/zero"), selected["fallback"])
    }

    @Test fun `trim material JSON keeps its asset name and description and fails closed on what 26_1_2 cannot hold`() {
        val root = temp.resolve("data-root")
        val file = material(root, "zanite", "aether:zanite_gemstone", 1.0)
        val trims = Neo2612TrimMaterials()
        val migrated = trims.migrated(file)
        assertEquals(setOf("asset_name", "description"), migrated.keys)
        // A vanilla ingredient, a shared ingredient and armour material overrides have no exact 26.1.2 form.
        material(root, "gravitite", "minecraft:diamond", 1.0)
        assertFailsWith<IllegalArgumentException> { trims.materials(listOf(root)) }.also { assertTrue("vanilla item" in it.message!!, it.message) }
        material(root, "gravitite", "aether:zanite_gemstone", 1.0)
        assertFailsWith<IllegalArgumentException> { trims.materials(listOf(root)) }.also { assertTrue("share the ingredient" in it.message!!, it.message) }
        put(root, "data/aether/trim_material/gravitite.json", """
            { "asset_name": "gravitite", "description": "x", "ingredient": "aether:g", "item_model_index": 1.0, "override_armor_materials": { "minecraft:iron": "d" } }
        """)
        assertFailsWith<IllegalArgumentException> { trims.materials(listOf(root)) }.also { assertTrue("overrides armour materials" in it.message!!, it.message) }
    }

    @Test fun `armour trim atlas sources name the 26_1_2 pattern sprites`() {
        val root = temp.resolve("atlas")
        val file = put(root, "assets/minecraft/atlases/armor_trims.json", """
            { "sources": [ { "type": "paletted_permutations", "textures": ["trims/models/armor/coast", "trims/models/armor/coast_leggings", "minecraft:trims/models/armor/host"],
              "palette_key": "trims/color_palettes/trim_palette", "permutations": { "zanite": "aether:trims/color_palettes/zanite" } } ] }
        """)
        val trims = Neo2612TrimMaterials()
        val read: (Path) -> String = { it.readText() }
        val (migrated, copies) = assertNotNull(trims.atlas(file, read))
        val source = migrated["sources"]!!.jsonArray.single().jsonObject
        assertEquals(listOf("trims/entity/humanoid/coast", "trims/entity/humanoid_leggings/coast", "minecraft:trims/entity/humanoid/host"),
            source["textures"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("aether:trims/color_palettes/zanite", source["permutations"]!!.jsonObject["zanite"]!!.jsonPrimitive.content)
        assertTrue(copies.isEmpty())
        // The project's own pattern (smc's mimic patterns): its 1.21.1 entry stays and the 26.1.2 one draws a byte copy of the texture.
        put(root, "assets/smc/textures/trims/models/armor/mimic.png", "mimic-pixels")
        put(root, "assets/smc/textures/trims/models/armor/mimic_leggings.png", "mimic-leggings-pixels")
        put(root, "assets/create/textures/trims/models/armor/card_coast.png", "card")
        file.writeText(file.readText().replace("\"minecraft:trims/models/armor/host\"",
            "\"smc:trims/models/armor/mimic\", \"smc:trims/models/armor/mimic_leggings\", \"create:trims/models/armor/card_coast\""))
        val (own, ownCopies) = assertNotNull(trims.atlas(file, read, listOf(root), setOf("smc:mimic"), setOf("smc", "create")))
        assertEquals(listOf("trims/entity/humanoid/coast", "trims/entity/humanoid_leggings/coast", "smc:trims/models/armor/mimic", "smc:trims/entity/humanoid/mimic",
            "smc:trims/models/armor/mimic_leggings", "smc:trims/entity/humanoid_leggings/mimic", "create:trims/models/armor/card_coast"),
            own["sources"]!!.jsonArray.single().jsonObject["textures"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(mapOf(root.resolve("assets/smc/textures/trims/entity/humanoid/mimic.png") to "mimic-pixels",
            root.resolve("assets/smc/textures/trims/entity/humanoid_leggings/mimic.png") to "mimic-leggings-pixels"), ownCopies.mapValues { String(it.value) })
        // A pattern sprite of a namespace this project does not ship fails closed.
        assertFailsWith<IllegalArgumentException> { trims.atlas(file, read, listOf(root), setOf("smc:mimic"), setOf("smc")) }
        file.writeText("""{ "sources": [ { "type": "directory", "source": "trims/models/armor", "prefix": "x/" } ] }""")
        assertNull(trims.atlas(file, read))
    }

    @Test fun `paletted item sprites of the blocks atlas that only item models draw move to the items atlas`() {
        val root = temp.resolve("item-atlas")
        val atlas = put(root, "assets/minecraft/atlases/blocks.json", """
            { "sources": [ { "type": "directory", "source": "gui/slots", "prefix": "gui/slots/" },
              { "type": "paletted_permutations", "textures": ["aether:trims/items/gloves_trim"], "palette_key": "trims/color_palettes/trim_palette",
                "permutations": { "quartz": "trims/color_palettes/quartz", "gold_darker": "trims/color_palettes/gold_darker" } } ] }
        """)
        put(root, "assets/aether/textures/trims/items/gloves_trim.png", "png")
        put(root, "assets/aether/models/item/zanite_gloves.json", """{ "parent": "minecraft:item/generated", "textures": { "layer0": "aether:item/zanite_gloves" } }""")
        val trimmed = put(root, "assets/aether/models/item/zanite_gloves_quartz_trim.json",
            """{ "parent": "minecraft:item/generated", "textures": { "layer0": "aether:item/zanite_gloves", "layer1": "aether:trims/items/gloves_trim_quartz" } }""")
        val trims = Neo2612TrimMaterials()
        val written = trims.itemAtlas(root, listOf(root)) { it.readText() }
        val blocks = Json.parseToJsonElement(written.getValue(atlas)).jsonObject["sources"]!!.jsonArray
        assertEquals(listOf("directory"), blocks.map { it.jsonObject["type"]!!.jsonPrimitive.content })
        val items = Json.parseToJsonElement(written.getValue(root.resolve("assets/minecraft/atlases/items.json"))).jsonObject["sources"]!!.jsonArray
        assertEquals(listOf("aether:trims/items/gloves_trim"), items.single().jsonObject["textures"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertTrue(trims.notes().any { "items.json" in it.text && "platform-wide" in it.text })
        // A sprite also drawn beside a block texture has no single 26.1.2 placement.
        trimmed.writeText("""{ "textures": { "layer0": "aether:block/holystone", "layer1": "aether:trims/items/gloves_trim_quartz" } }""")
        assertFailsWith<IllegalArgumentException> { Neo2612TrimMaterials().itemAtlas(root, listOf(root)) { it.readText() } }
        // Sprites no project model draws keep their 1.21.1 atlas.
        trimmed.writeText("""{ "textures": { "layer0": "aether:item/zanite_gloves" } }""")
        assertTrue(Neo2612TrimMaterials().itemAtlas(root, listOf(root)) { it.readText() }.isEmpty())
        // A filter source of the blocks atlas could remove the moved sprites: fail closed.
        trimmed.writeText("""{ "textures": { "layer0": "aether:item/zanite_gloves", "layer1": "aether:trims/items/gloves_trim_quartz" } }""")
        atlas.writeText(atlas.readText().replace("""{ "type": "directory", "source": "gui/slots", "prefix": "gui/slots/" },""",
            """{ "type": "filter", "pattern": { "path": "gloves" } },"""))
        assertFailsWith<IllegalArgumentException> { Neo2612TrimMaterials().itemAtlas(root, listOf(root)) { it.readText() } }
    }

    @Test fun `trim materials and patterns keep 1_21_1 record equality only with distinct asset names`() {
        val root = temp.resolve("equality")
        material(root, "zanite", "aether:zanite_gemstone", 1.0)
        put(root, "data/aether/trim_material/other.json", """
            { "asset_name": "zanite", "description": "x", "ingredient": "aether:other", "item_model_index": 0.5 }
        """)
        assertFailsWith<IllegalArgumentException> { Neo2612TrimMaterials().materials(listOf(root)) }.also { assertTrue("asset name" in it.message!!, it.message) }
        put(root, "data/aether/trim_material/other.json", """{ "asset_name": "gold", "description": "x", "ingredient": "aether:other", "item_model_index": 0.5 }""")
        assertFailsWith<IllegalArgumentException> { Neo2612TrimMaterials().materials(listOf(root)) }
        put(root, "data/smc/trim_pattern/a.json", """{ "asset_id": "smc:a", "description": "a", "template_item": "smc:a" }""")
        Neo2612TrimMaterials().checkPatterns(listOf(root))
        put(root, "data/smc/trim_pattern/b.json", """{ "asset_id": "smc:a", "description": "a", "template_item": "smc:b" }""")
        assertFailsWith<IllegalArgumentException> { Neo2612TrimMaterials().checkPatterns(listOf(root)) }
        put(root, "data/smc/trim_pattern/b.json", """{ "asset_id": "minecraft:coast", "description": "b", "template_item": "smc:b" }""")
        assertFailsWith<IllegalArgumentException> { Neo2612TrimMaterials().checkPatterns(listOf(root)) }
    }

    @Test fun `ArmorTrim moves to the 26_1_2 package and its changed codec fails closed`() {
        val source = temp.resolve("armor-trim").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = api("armor-trim-api")
        put(api, "net/minecraft/world/item/armortrim/ArmorTrim.java", """
            package net.minecraft.world.item.armortrim;
            public class ArmorTrim {
                public static final Object CODEC = null;
                public net.minecraft.core.Holder<TrimMaterial> material() { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/armortrim/TrimMaterials.java",
            "package net.minecraft.world.item.armortrim; public class TrimMaterials { public static void bootstrap(Object context) {} }")
        val file = put(source, "src/main/java/example/Uses.java", """
            package example;
            import net.minecraft.world.item.armortrim.ArmorTrim;
            public class Uses { static Object material(ArmorTrim trim) { return trim.material(); } }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertTrue("import net.minecraft.world.item.equipment.trim.ArmorTrim;" in file.readText(), file.readText())
        for (body in listOf("static Object codec() { return ArmorTrim.CODEC; }",
                "static java.util.function.Consumer<Object> boot() { return net.minecraft.world.item.armortrim.TrimMaterials::bootstrap; }")) {
            put(source, "src/main/java/example/Uses.java", """
                package example;
                import net.minecraft.world.item.armortrim.ArmorTrim;
                public class Uses { $body }
            """)
            val refused = run(source, api)
            assertTrue(refused.errors.any { "another 26.1.2 meaning" in it }, refused.errors.joinToString("\n"))
        }
    }

    @Test fun `vanilla armour selects get this mod's materials through the generated client mixin`() {
        val root = temp.resolve("cases")
        material(root, "zanite", "aether:zanite_gemstone", 1.0)
        material(root, "golden_amber", "aether:golden_amber", 0.6)
        val trims = Neo2612TrimMaterials()
        val mixin = assertNotNull(trims.casesMixin(trims.materials(listOf(root))))
        assertEquals("LegacyTrimMaterialCasesMixin", mixin.name)
        assertEquals(com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins.Side.CLIENT, mixin.side)
        assertEquals("net/minecraft/client/renderer/item/SelectItemModel.java", mixin.targetSource)
        assertTrue("Identifier.parse(\"aether:zanite\"), 1.0F" in mixin.source && "Identifier.parse(\"aether:golden_amber\"), 0.6F" in mixin.source, mixin.source)
        assertFalse("@" + "ENTRIES@" in mixin.source)
        assertNull(trims.casesMixin(emptyMap()))
        assertTrue(trims.notes().any { "vanilla armour icons" in it.text })
    }

    @Test fun `the ingredient listener names each ingredient and material`() {
        val project = temp.resolve("listener")
        put(project, "gradle.properties", "mod_id=aether\n")
        material(project.resolve("src/main/resources"), "zanite", "aether:zanite_gemstone", 1.0)
        val trims = Neo2612TrimMaterials()
        val (file, content) = assertNotNull(trims.generated(project, trims.materials(listOf(project.resolve("src/main/resources")))))
        assertTrue(file.endsWith("com/modporter/generated/aether/v2612/item/LegacyTrimMaterialIngredients.java"), file.toString())
        assertTrue("Identifier.parse(\"aether:zanite_gemstone\"), material(\"aether:zanite\")" in content, content)
        assertTrue("package com.modporter.generated.aether.v2612.item;" in content && "@EventBusSubscriber(modid = \"aether\")" in content, content)
        assertFalse("@" + "ENTRIES@" in content)
    }

    private fun run(source: Path, api: Path): PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    private fun api(name: String): Path {
        val api = temp.resolve(name)
        put(api, "net/minecraft/core/Holder.java", "package net.minecraft.core; public interface Holder<T> { T value(); }")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item {}")
        put(api, "net/minecraft/world/item/ArmorMaterial.java", "package net.minecraft.world.item; public record ArmorMaterial(int durability) {}")
        put(api, "net/minecraft/world/item/ArmorMaterials.java", "package net.minecraft.world.item; public class ArmorMaterials {}")
        put(api, "net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public interface Component { static Component literal(String s) { return null; } }")
        put(api, "net/minecraft/world/item/armortrim/TrimMaterial.java", """
            package net.minecraft.world.item.armortrim;
            public record TrimMaterial(String assetName, net.minecraft.core.Holder<net.minecraft.world.item.Item> ingredient, float itemModelIndex,
                    java.util.Map<net.minecraft.core.Holder<net.minecraft.world.item.ArmorMaterial>, String> overrideArmorMaterials,
                    net.minecraft.network.chat.Component description) {
                public static TrimMaterial create(String name, net.minecraft.world.item.Item ingredient, float index, net.minecraft.network.chat.Component description,
                        java.util.Map<net.minecraft.core.Holder<net.minecraft.world.item.ArmorMaterial>, String> overrides) { return null; }
            }
        """)
        return api
    }

    private val materials = """
        package example;
        import java.util.Map;
        import net.minecraft.core.Holder;
        import net.minecraft.network.chat.Component;
        import net.minecraft.world.item.ArmorMaterial;
        import net.minecraft.world.item.ArmorMaterials;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.armortrim.TrimMaterial;
        public class Trims {
            public static TrimMaterial zanite(Item gem) { return register("zanite", gem, 1.0F); }
            private static TrimMaterial register(String name, Item ingredient, float index) { return register(name, ingredient, index, Map.of()); }
            %s
        }
    """
    private val overrideRegister = "private static TrimMaterial register(String name, Item ingredient, float index, Map<Holder<ArmorMaterial>, String> overrides) " +
        "{ return TrimMaterial.create(name, ingredient, index, Component.literal(name), overrides); }"

    @Test fun `TrimMaterial create becomes the 26_1_2 record with an empty equipment asset override map`() {
        val source = temp.resolve("source").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = api("source-api")
        val file = put(source, "src/main/java/example/Trims.java", materials.format(overrideRegister))
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val text = file.readText()
        assertTrue("return new net.minecraft.world.item.equipment.trim.TrimMaterial(net.minecraft.world.item.equipment.trim.MaterialAssetGroup.create(name, overrides), " +
            "Component.literal(name));" in text, text)
        assertTrue("java.util.Map<net.minecraft.resources.ResourceKey<net.minecraft.world.item.equipment.EquipmentAsset>, String> overrides" in text, text)
        assertFalse("import net.minecraft.world.item.ArmorMaterial;" in text || "import net.minecraft.world.item.ArmorMaterials;" in text ||
            "import net.minecraft.core.Holder;" in text, text)
        assertTrue("import net.minecraft.world.item.equipment.trim.TrimMaterial;" in text, text)
        // The canonical record constructor with an inline Map.of() (Twilight Forest's shape) becomes the same 26.1.2 record.
        put(source, "src/main/java/example/Trims.java", materials.format("") .replace("return register(name, ingredient, index, Map.of());",
            "return new TrimMaterial(name, null, index, Map.of(), Component.literal(name));"))
        val canonical = run(source, api)
        assertTrue(canonical.errors.isEmpty(), canonical.errors.joinToString("\n"))
        assertTrue("return new net.minecraft.world.item.equipment.trim.TrimMaterial(net.minecraft.world.item.equipment.trim.MaterialAssetGroup.create(name, Map.of()), " +
            "Component.literal(name));" in source.resolve("src/main/java/example/Trims.java").readText(), source.resolve("src/main/java/example/Trims.java").readText())
        // A caller passing anything but Map.of(), or a non-private override parameter, keeps failing closed.
        for (variant in listOf(
            overrideRegister.replace("private static TrimMaterial register(String name, Item ingredient, float index, Map", "public static TrimMaterial register(String name, Item ingredient, float index, Map"),
            "$overrideRegister static TrimMaterial other(Map<Holder<ArmorMaterial>, String> m) { return register(\"x\", null, 0.5F, m); }")) {
            put(source, "src/main/java/example/Trims.java", materials.format(variant))
            val refused = run(source, api)
            assertTrue(refused.errors.any { "Cannot prove trim material transport" in it || "armour material" in it }, refused.errors.joinToString("\n"))
        }
    }
}
