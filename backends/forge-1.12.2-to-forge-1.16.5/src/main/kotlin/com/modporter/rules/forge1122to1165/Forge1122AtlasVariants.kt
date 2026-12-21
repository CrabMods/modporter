package com.modporter.rules.forge1122to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.*
import kotlinx.serialization.json.*
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/** Recover an indexed 16x16 font material from the source model and its stack selector.
 * Each native override gets the original geometry and its own UV window, including tint. */
internal object Forge1122AtlasVariants {
    data class Indexed(val owner: String, val field: String, val fallback: String, val hidden: String, val selector: String)
    data class Models(val item: String, val bindings: Indexed, val files: Map<Path, String>)

    private fun selector(unit: CompilationUnit, token: String): Indexed? {
        val declaration = unit.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).singleOrNull { v ->
            v.typeAsString.substringAfterLast('.') == "ResourceLocation" &&
                v.initializer.orElse(null)?.findAll(StringLiteralExpr::class.java)?.any { it.value == token } == true
        } ?: return null
        val patch = unit.findAll(ConditionalExpr::class.java).singleOrNull { expr ->
            val cmp = expr.condition as? MethodCallExpr
            cmp?.nameAsString == "equals" && cmp.scope.orElse(null)?.toString() == declaration.nameAsString &&
                expr.thenExpr.isNameExpr && expr.elseExpr.isMethodCallExpr
        } ?: return null
        val icon = unit.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
            .singleOrNull { it.nameAsString == patch.thenExpr.toString() }?.initializer?.orElse(null) as? ObjectCreationExpr ?: return null
        val sprite = unit.findAll(ClassOrInterfaceDeclaration::class.java).singleOrNull { it.nameAsString == icon.type.nameAsString } ?: return null
        val constructor = sprite.constructors.singleOrNull() ?: return null
        if (constructor.parameters.size != 2 || constructor.getParameter(1).typeAsString != "int") return null
        val index = constructor.getParameter(1).nameAsString
        val operations = constructor.findAll(BinaryExpr::class.java).map { it.toString() }
        if ("$index % 16" !in operations || "$index / 16" !in operations) return null
        val loop = icon.findAncestor(com.github.javaparser.ast.stmt.ForStmt::class.java).orElse(null) ?: return null
        val array = loop.findAll(ArrayAccessExpr::class.java).firstOrNull { it.name.isFieldAccessExpr }?.name as? FieldAccessExpr ?: return null
        val owner = array.scope.toString()
        val skip = loop.findAll(com.github.javaparser.ast.stmt.IfStmt::class.java).singleOrNull {
            it.thenStmt.isContinueStmt && it.condition.isMethodCallExpr
        }?.condition as? MethodCallExpr ?: return null
        if (skip.scope.orElse(null)?.toString() != owner) return null
        val resolver = unit.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java).singleOrNull { method ->
            method.parameters.size == 1 && method.getParameter(0).typeAsString.substringAfterLast('.') == "ItemStack" &&
                method.findAll(ArrayAccessExpr::class.java).any { it.index.isFieldAccessExpr && it.index.asFieldAccessExpr().scope.toString() == owner }
        } ?: return null
        val fallback = resolver.findAll(ArrayAccessExpr::class.java).singleOrNull { it.index.isFieldAccessExpr }?.index as? FieldAccessExpr ?: return null
        val lookup = resolver.findAll(MethodCallExpr::class.java).singleOrNull {
            it.scope.orElse(null)?.toString() == owner && it.arguments.singleOrNull()?.toString() == resolver.getParameter(0).nameAsString
        } ?: return null
        val fqn = unit.imports.singleOrNull { !it.isStatic && it.name.identifier == owner }?.nameAsString ?: return null
        return Indexed(fqn, array.nameAsString, fallback.nameAsString, skip.nameAsString, lookup.nameAsString)
    }

    fun plan(ns: String, id: String, spec: JsonObject, assets: Path, javaRoot: Path): Models? {
        val base = (spec["custom"] as? JsonObject)?.get("base")?.jsonPrimitive?.contentOrNull ?: return null
        val font = (spec["textures"] as? JsonObject)?.get("font")?.jsonPrimitive?.contentOrNull ?: return null
        if (!base.startsWith("$ns:item/") || font != "minecraft:font/ascii" || ".." in base ||
            !id.matches(Regex("[a-z0-9_]+"))) return null
        val template = assets.resolve("$ns/models/" + base.substringAfter(':') + ".json")
        if (!template.isRegularFile()) return null
        val body = Json.parseToJsonElement(template.readText()).jsonObject
        val tex = body["textures"] as? JsonObject ?: return null
        val binding = tex.entries.singleOrNull {
            val path = it.value.jsonPrimitive.content
            path.startsWith("$ns:") && '/' !in path &&
                !assets.resolve("$ns/textures/${path.substringAfter(':')}.png").isRegularFile()
        } ?: return null
        val token = binding.value.jsonPrimitive.content.substringAfter(':')
        val indexed = Forge1122ProjectMetadata.javaFiles(javaRoot.parent.parent.parent).mapNotNull { file ->
            val text = file.readText()
            if (!text.contains("\"$token\"") || !text.contains("TextureAtlasSprite")) null
            else selector(StaticJavaParser.parse(text), token)
        }.singleOrNull() ?: return null
        val accessor = javaRoot.resolve(indexed.owner.replace('.', '/') + ".java")
        if (!accessor.isRegularFile()) return null
        val cls = StaticJavaParser.parse(accessor).getClassByName(indexed.owner.substringAfterLast('.')).orElse(null) ?: return null
        if (cls.fields.none { f -> f.isStatic && f.isPublic && f.variables.any { it.nameAsString == indexed.field && it.typeAsString == "char[]" } } ||
            cls.fields.none { f -> f.isStatic && f.isPublic && f.variables.any { it.nameAsString == indexed.fallback && it.typeAsString == "int" } } ||
            cls.methods.none { it.isStatic && it.isPublic && it.nameAsString == indexed.hidden && it.typeAsString == "boolean" } ||
            cls.methods.none { it.isStatic && it.isPublic && it.nameAsString == indexed.selector && it.typeAsString == "int" }) return null
        val layers = (body["elements"] as? JsonArray)?.map { it.jsonObject } ?: return null
        val faces = layers.flatMap { (it["faces"] as? JsonObject)?.values.orEmpty() }.map { it.jsonObject }
            .filter { it["texture"]?.jsonPrimitive?.contentOrNull == "#${binding.key}" }
        if (faces.isEmpty() || faces.any { it["uv"]?.jsonArray?.map { v -> v.jsonPrimitive.double } != listOf(0.0, 0.0, 16.0, 16.0) }) return null
        val files = linkedMapOf<Path,String>()
        val folder = assets.resolve("$ns/models/item")
        val property = "$ns:modporter/font_index"
        val variants = buildJsonArray {
            for (slot in 0 until 256) {
                val path = "${id}_modporter_slot_$slot"
                val x = slot % 16
                val y = slot / 16
                val uv = buildJsonArray { add(x); add(y); add(x + 1); add(y + 1) }
                val geometry = JsonArray(layers.map { layer ->
                    val sides = layer.getValue("faces").jsonObject.mapValues { (_, value) ->
                        if (value.jsonObject in faces) JsonObject(value.jsonObject + ("uv" to uv)) else value
                    }
                    JsonObject(layer + ("faces" to JsonObject(sides)))
                })
                val variant = JsonObject(body + ("textures" to JsonObject(tex + (binding.key to JsonPrimitive(font)))) +
                    ("elements" to geometry))
                files[folder.resolve("$path.json")] = variant.toString() + "\n"
                add(buildJsonObject {
                    put("predicate", buildJsonObject { put(property, slot) })
                    put("model", "$ns:item/$path")
                })
            }
        }
        files[folder.resolve("$id.json")] = buildJsonObject {
            put("parent", "$ns:item/${id}_modporter_slot_0")
            put("overrides", variants)
        }.toString() + "\n"
        return Models(id, indexed, files)
    }

    fun render(pkg: String, ns: String, plans: List<Models>): String {
        val bindings = plans.joinToString("\n") { model ->
            val (owner, field, fallback, hidden, selector) = model.bindings
            """
            net.minecraft.item.ItemModelsProperties.registerProperty(
                java.util.Objects.requireNonNull(net.minecraftforge.registries.ForgeRegistries.ITEMS.getValue(
                    new net.minecraft.util.ResourceLocation("$ns", "${model.item}"))),
                new net.minecraft.util.ResourceLocation("$ns", "modporter/font_index"), (stack, world, entity) -> {
                    int slot = $owner.$selector(stack);
                    if (slot < 0 || slot >= $owner.$field.length || $owner.$hidden($owner.$field[slot])) return $owner.$fallback;
                    return slot;
                });
"""
        }
        return """package $pkg;

@net.minecraftforge.fml.common.Mod.EventBusSubscriber(modid = "$ns", value = net.minecraftforge.api.distmarker.Dist.CLIENT,
    bus = net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.MOD)
public final class ModporterAtlasModels {
    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void register(net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
$bindings
        });
    }
}
"""
    }
}
