package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.JavaParser
import com.github.javaparser.ast.body.RecordDeclaration
import com.modporter.rules.neoforge1211to2612.Neo2612ItemOverrideModels
import com.modporter.rules.neoforge1211to2612.Neo2612ItemVisuals
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyGeometryResources
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyItemModels
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ItemOverrideModelsTest {
    @TempDir lateinit var temp: Path
    private fun model(id: String) = buildJsonObject { put("type", "minecraft:model"); put("model", id) }
    @Test fun `increasing custom model data thresholds keep their native model precedence`() {
        val overrides = Json.parseToJsonElement("""
            [
              {"predicate":{"custom_model_data":101},"model":"example:item/first"},
              {"predicate":{"minecraft:custom_model_data":102},"model":"example:item/second"}
            ]
        """).jsonArray.map { it.jsonObject }
        val fallback = model("example:item/default")
        val result = assertNotNull(Neo2612ItemOverrideModels.customModelData(overrides, fallback, ::model))
        assertEquals(JsonPrimitive("minecraft:range_dispatch"), result["type"])
        assertEquals(JsonPrimitive(0), result["index"])
        assertEquals(fallback, result["fallback"])
        val entries = result.getValue("entries").jsonArray.map { it.jsonObject }
        assertEquals(listOf(101f, 102f), entries.map { it.getValue("threshold").jsonPrimitive.float })
        assertEquals(listOf(model("example:item/first"), model("example:item/second")), entries.map { it["model"] })
        assertNull(Neo2612ItemOverrideModels.customModelData(overrides.reversed(), fallback, ::model))
    }

    @Test fun `native predicate model and legacy baked overrides retain distinct generated API contracts`() {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        fun type(name: String) = parser.parse(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")!!.bufferedReader()
            .use { it.readText() }.replace("@PACKAGE@", "probe").replace("@MODID@", "example")).result.orElseThrow().getType(0)
        val legacy = type("LegacyItemOverrides").asClassOrInterfaceDeclaration()
        assertEquals("LegacyItemOverrides", legacy.nameAsString)
        assertEquals(5, legacy.getMethodsByName("resolve").single().parameters.size)
        assertTrue(legacy.fields.any { field -> field.variables.any { it.nameAsString == "EMPTY" } })
        val native = type("LegacyPredicateItemModel").asRecordDeclaration()
        assertEquals("LegacyPredicateItemModel", native.nameAsString)
        assertEquals(2, native.getMethodsByName("bake").single().parameters.size)
    }
    @Test fun `a builtin entity override target dispatches the rendered stacks source extension and refuses without its bridge`() {
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        for (supported in listOf(false, true)) {
            val root = temp.resolve("special-$supported").createDirectories()
            root.resolve("gradle.properties").writeText("mod_id=example\n")
            fun put(name: String, text: String) = root.resolve("src/main/resources/assets/example/models/item/$name.json").also {
                it.parent.createDirectories(); it.writeText(text)
            }
            val file = put("sword", """{"parent":"minecraft:item/handheld","overrides":[{"predicate":{"blocking":1},"model":"example:item/z_renderer_variant"}]}""")
            val target = put("z_renderer_variant", """{"parent":"builtin/entity","gui_light":"front"}""")
            val before = file.readText() to target.readText()
            val bridge = Neo2612LegacyItemModels().also { if (supported) it.type = "example:modporter_legacy_item_renderer" }
            val result = Neo2612ResourcesPass(context, Neo2612ItemVisuals(), legacyItemModels = bridge, legacyGeometry = Neo2612LegacyGeometryResources()).apply(root)
            if (!supported) {
                assertTrue(result.errors.any { "source-bound override transport" in it }, result.errors.joinToString())
                assertEquals(before, file.readText() to target.readText())
            } else {
                assertTrue(result.errors.isEmpty(), result.errors.joinToString())
                val definition = legacyItemModelChild(Json.parseToJsonElement(root.resolve("src/main/resources/assets/example/items/sword.json").readText()), "example:sword")
                val selected = definition.getValue("overrides").jsonArray.single().jsonObject.getValue("model").jsonObject
                assertEquals(JsonPrimitive("example:modporter_legacy_item_renderer"), selected["type"])
                assertEquals(JsonPrimitive("example:item/z_renderer_variant"), selected["base"])
                assertEquals(JsonPrimitive(true), selected["custom_renderer_required"])
                assertFalse("parent" in Json.parseToJsonElement(target.readText()).jsonObject)
                assertFalse(bridge.customRendererItems.contains("z_renderer_variant")) // Model target identity is not an item registration identity.
            }
        }
    }
    @Test fun `override selection precedes target display transforms without evaluating the target overrides again`() {
        val root = temp.resolve("composed").createDirectories()
        root.resolve("gradle.properties").writeText("mod_id=example\n")
        fun put(name: String, text: String) = root.resolve("src/main/resources/assets/example/models/item/$name.json").also {
            it.parent.createDirectories(); it.writeText(text)
        }
        val tool = """{"loader":"neoforge:separate_transforms","gui_light":"front","base":{"parent":"example:item/off"},
            "perspectives":{"gui":{"parent":"example:item/icon"}},"overrides":[{"predicate":{"blocking":1},"model":"example:item/tool_on"}]}"""
        put("tool", tool)
        put("tool_on", tool.replace("example:item/off", "example:item/on").replace("example:item/icon", "example:item/icon_on")
            .replace("\"blocking\":1", "\"blocking\":999").replace("\"model\":\"example:item/tool_on\"", "\"model\":\"example:item/never\""))
        put("plain", """{"parent":"minecraft:item/generated","overrides":[{"predicate":{"blocking":1},"model":"example:item/tool_on"}]}""")
        for (name in listOf("off", "on", "never")) put(name, """{"textures":{"all":"example:item/$name"},"elements":[{"from":[0,0,0],"to":[1,1,1],"faces":{"north":{"texture":"#all"}}}]}""")
        for (name in listOf("icon", "icon_on")) put(name, """{"parent":"minecraft:item/generated","textures":{"layer0":"example:item/$name"}}""")
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val pass = Neo2612ResourcesPass(context, Neo2612ItemVisuals(), legacyGeometry = Neo2612LegacyGeometryResources())
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        fun definition(name: String) = legacyItemModelChild(Json.parseToJsonElement(root.resolve("src/main/resources/assets/example/items/$name.json").readText()), "example:$name")
        val selected = definition("tool")
        assertEquals("example:modporter_legacy_overrides", selected.getValue("type").jsonPrimitive.content)
        assertEquals("minecraft:select", selected.getValue("fallback").jsonObject.getValue("type").jsonPrimitive.content)
        val target = selected.getValue("overrides").jsonArray.single().jsonObject.getValue("model").jsonObject
        assertEquals("minecraft:select", target.getValue("type").jsonPrimitive.content)
        assertEquals("example:item/tool_on", target.getValue("fallback").jsonObject.getValue("model").jsonPrimitive.content)
        assertEquals("example:item/icon_on", target.getValue("cases").jsonArray.single().jsonObject.getValue("model").jsonObject.getValue("model").jsonPrimitive.content)
        assertFalse(target.toString().contains("modporter_legacy_overrides"))
        assertEquals(target, definition("plain").getValue("overrides").jsonArray.single().jsonObject.getValue("model"))
        // The target's own definition has its own overrides; a selected target's child above does not recurse into it.
        assertEquals("example:modporter_legacy_overrides", definition("tool_on").getValue("type").jsonPrimitive.content)
        assertEquals(JsonPrimitive("example:item/off"), Json.parseToJsonElement(root.resolve("src/main/resources/assets/example/models/item/tool.json").readText()).jsonObject["parent"])
        assertEquals(0, pass.apply(root).changeCount)
    }
    @Test fun `multiple predicates duplicate and descending thresholds keep authored JSON order`() {
        val source = Json.parseToJsonElement("""[
            {"predicate":{"foodlevel":257,"example:other":0},"model":"example:item/high"},
            {"predicate":{"foodlevel":1},"model":"example:item/low"},
            {"predicate":{"foodlevel":1},"model":"example:item/last"},
            {"predicate":{},"model":"example:item/always"}
        ]""").jsonArray.map { it.jsonObject }
        val result = Neo2612ItemOverrideModels.definition("example", source,
            model("example:item/base"), { it in setOf("minecraft:foodlevel", "example:other") }, ::model, "source")
        assertEquals("example:modporter_legacy_overrides", result.getValue("type").jsonPrimitive.content)
        val entries = result.getValue("overrides").jsonArray.map { it.jsonObject }
        assertEquals(source.map { it.getValue("model") }, entries.map { it.getValue("model").jsonObject.getValue("model") })
        assertEquals(listOf(257f, 1f, 1f), entries.take(3).map { it.getValue("predicates").jsonArray.first().jsonObject.getValue("threshold").jsonPrimitive.float })
        assertEquals(listOf("minecraft:foodlevel", "example:other"), entries.first().getValue("predicates").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        assertTrue(entries.last().getValue("predicates").jsonArray.isEmpty())
        assertFailsWith<IllegalArgumentException> {
            Neo2612ItemOverrideModels.definition("example", source, model("example:item/base"), { false }, ::model, "source")
        }
    }

    @Test fun `printed generated bake update and selection preserve source differential including exceptional float values`() {
        val template = javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyPredicateItemModel.java.template")!!.bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", "probe").replace("@MODID@", "example")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val unit = parser.parse(template).result.orElseThrow()
        val record = unit.getType(0).asRecordDeclaration()
        // Compile the production runtime members, stripping only codecs/loader annotations and replacing native API types.
        val runtime = listOf("Predicate", "Entry", "Baked").map { name ->
            record.members.filterIsInstance<RecordDeclaration>().single { it.nameAsString == name }.clone().also { copy ->
                copy.members.removeIf { it.isFieldDeclaration }
                copy.walk(com.github.javaparser.ast.expr.AnnotationExpr::class.java) { it.remove() }
            }.toString()
        } + listOf("bake", "select").map { name -> record.getMethodsByName(name).single().clone().also { it.annotations.clear() }.toString() }
        val code = """
            import java.util.*;
            public record Probe(List<Entry> overrides, ItemModel.Unbaked fallback) {
                interface ItemModel {
                    void update(ItemStackRenderState out, ItemStack stack, ItemModelResolver resolver, ItemDisplayContext display, ClientLevel level, ItemOwner owner, int seed);
                    record BakingContext() {}
                    interface Unbaked { ItemModel bake(BakingContext context, Matrix4fc transform); }
                }
                interface RangeSelectItemModelProperty { float get(ItemStack stack, ClientLevel level, ItemOwner owner, int seed); }
                record Matrix4fc() {} record ItemStack() {} record ItemModelResolver() {} record ItemDisplayContext() {} record ClientLevel() {} record ItemOwner() {}
                static class ItemStackRenderState { int selected = -2; int identities; void appendModelIdentityElement(Object model) { identities++; } }
                ${runtime.joinToString("\n")}
                static final List<Integer> calls = new ArrayList<>();
                record Property(int id, float value) implements RangeSelectItemModelProperty {
                    public float get(ItemStack stack, ClientLevel level, ItemOwner owner, int seed) { calls.add(id); return value; }
                }
                record Model(int id) implements ItemModel.Unbaked, ItemModel {
                    public ItemModel bake(ItemModel.BakingContext c, Matrix4fc t) { return this; }
                    public void update(ItemStackRenderState out, ItemStack s, ItemModelResolver r, ItemDisplayContext d, ClientLevel l, ItemOwner o, int seed) { out.selected = id; }
                }
                // Independent reference from 1.21.1 ItemOverrides: reverse baked overrides and each matcher's `<` rejection.
                static int source(float[] values, int[][] indices, float[][] thresholds) {
                    for (int reverse = 0; reverse < indices.length; reverse++) {
                        int authored = indices.length - 1 - reverse;
                        boolean matches = true;
                        for (int p = 0; p < indices[authored].length; p++) {
                            if (values[indices[authored][p]] < thresholds[authored][p]) { matches = false; break; }
                        }
                        if (matches) return authored;
                    }
                    return -1;
                }
                public static void run() {
                    float[] values = {Float.NaN, Float.NEGATIVE_INFINITY, -1, -0.0f, 0.0f, Float.MIN_VALUE, 1, 65, 257, Float.POSITIVE_INFINITY};
                    int[][] indices = {{0,1},{1},{0},{0,1}};
                    float[][] thresholds = {{257,-0.0f},{1},{65},{1,1}};
                    for (float a : values) for (float b : values) {
                        var first = new Property(0, a); var second = new Property(1, b);
                        List<Entry> entries = new ArrayList<>();
                        for (int i = 0; i < indices.length; i++) {
                            List<Predicate> predicates = new ArrayList<>();
                            for (int p = 0; p < indices[i].length; p++) predicates.add(new Predicate(indices[i][p] == 0 ? first : second, thresholds[i][p]));
                            entries.add(new Entry(predicates, new Model(i)));
                        }
                        var baked = new Probe(entries, new Model(-1)).bake(new ItemModel.BakingContext(), new Matrix4fc());
                        calls.clear(); var out = new ItemStackRenderState();
                        baked.update(out, new ItemStack(), new ItemModelResolver(), new ItemDisplayContext(), null, null, 42);
                        if (out.selected != source(new float[]{a,b}, indices, thresholds)) throw new AssertionError("selection " + a + "," + b + " -> " + out.selected);
                        if (!calls.equals(List.of(0,1)) || out.identities != 1) throw new AssertionError("property count/order " + calls);
                    }
                    if (select(new float[]{1}, new int[][]{{0},{0}}, new float[][]{{1},{1}}) != 1) throw new AssertionError("duplicate threshold last match");
                    if (select(new float[]{0}, new int[][]{{0},{}}, new float[][]{{1},{}}) != 1) throw new AssertionError("empty predicate always matches");
                    if (select(new float[]{0}, new int[][]{}, new float[][]{}) != -1) throw new AssertionError("empty overrides fallback");
                    if (select(new float[]{-0.0f}, new int[][]{{0}}, new float[][]{{0.0f}}) != 0) throw new AssertionError("signed zero");
                }
            }
        """.trimIndent()
        assertTrue(parser.parse(code).isSuccessful)
        val file = temp.resolve("Probe.java").also { it.writeText(code) }
        val classes = temp.resolve("classes").createDirectories()
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics, "-proc:none", "-d", classes.toString(), file.toString()), diagnostics.toString())
        URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { it.loadClass("Probe").getMethod("run").invoke(null) }
    }
}
