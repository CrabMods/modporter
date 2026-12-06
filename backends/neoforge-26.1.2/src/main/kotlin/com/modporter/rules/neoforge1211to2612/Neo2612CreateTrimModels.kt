// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import java.security.MessageDigest
import java.util.IdentityHashMap
import kotlin.io.path.readBytes
import kotlin.io.path.readText

/** Replays the reviewed Registrate armour model callback through the target model provider. */
internal class Neo2612CreateTrimModels(project: Path, units: List<CompilationUnit>, mixins: Neo2612GeneratedMixins,
                                      registeredId: (Expression) -> String?) {
    private val replacements = IdentityHashMap<CompilationUnit, String>()
    private var retiredAccessor: CompilationUnit? = null

    init {
        val byFile = units.mapNotNull { unit -> unit.storage.orElse(null)?.path?.toAbsolutePath()?.normalize()?.let { it to unit } }.toMap()
        val javaRoot = project.resolve("src/main/java/com/simibubi/create")
        val source = INPUTS.mapValues { (path, _) -> byFile[javaRoot.resolve(path).toAbsolutePath().normalize()] }
        if (source.values.none { it == null } && source.all { (path, unit) ->
                val file = requireNotNull(unit).storage.orElseThrow().path
                MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) } == INPUTS.getValue(path)
            }) {
            val registrations = units.flatMap { unit -> unit.findAll(MethodReferenceExpr::class.java) }.filter { reference ->
                reference.identifier == "generate" && reference.scope.toString().substringAfterLast('.') == "TrimmableArmorModelGenerator"
            }.map { reference ->
                // The digest pins the single static generate declaration. Bind its owner without inferring the
                // receiver's entire Registrate chain, whose unrelated registration callback has a nested generic lambda.
                val owner = (reference.scope as? TypeExpr)?.type?.resolve()?.asReferenceType()?.qualifiedName
                require(owner == GENERATOR_TYPE) { "Create armour trim callback has another source owner: $reference" }
                val model = reference.parentNode.orElse(null) as? MethodCallExpr
                require(model != null && model.nameAsString == "model" && model.arguments.size == 1 && model.getArgument(0) === reference) {
                    "Create armour trim callback is outside its source model registration: $reference"
                }
                val item = generateSequence(model) { it.scope.orElse(null) as? MethodCallExpr }.last()
                require(item.nameAsString == "item" && item.arguments.size == 2 && item.getArgument(0).isStringLiteralExpr) {
                    "Create armour trim callback needs a literal Registrate item: $reference"
                }
                val name = item.getArgument(0).asStringLiteralExpr().asString()
                val creation = (item.getArgument(1) as? LambdaExpr)?.expressionBody?.orElse(null) as? ObjectCreationExpr
                require(creation != null && registeredId(creation) == "create:$name") {
                    "Create armour trim callback does not own one verified item factory: $name"
                }
                name
            }
            require(registrations.size == SLOTS.size && registrations.toSet() == SLOTS.keys) {
                "Create armour trim callback does not have its four source-proven cardboard item registrations"
            }
            val models = project.resolve("src/generated/resources/assets/create/models/item")
            SLOTS.forEach { (name, slot) -> proveModels(models, name, slot) }
            replacements[requireNotNull(source[GENERATOR])] = template("CreateTrimGenerator")
                .replace("@TRIMS@", TRIMS.entries.joinToString(",\n") { (trim, index) -> "        new Trim(\"$trim\", ${index}F)" })
                .replace("@SLOTS@", SLOTS.entries.joinToString("\n") { (name, slot) -> "            case \"create:$name\" -> \"$slot\";" })
            replacements[requireNotNull(source[MODEL_BUILDER_ACCESSOR])] = template("CreateRegistrateModelTextures")
            retiredAccessor = requireNotNull(source[OLD_TRIM_ACCESSOR])
            mixins.retire(project, "create.mixins.json", "accessor.ItemModelGeneratorsAccessor")
        }
    }

    fun replacement(unit: CompilationUnit): String? = replacements[unit]
    fun retires(unit: CompilationUnit): Boolean = retiredAccessor === unit

    private fun proveModels(root: Path, item: String, slot: String) {
        val base = Json.parseToJsonElement(root.resolve("$item.json").readText()).jsonObject
        val expectedTexture = "create:item/$item"
        require(base.keys == setOf("parent", "textures", "overrides") &&
            base.getValue("parent").jsonPrimitive.content == "minecraft:item/generated" &&
            base.getValue("textures").jsonObject.mapValues { it.value.jsonPrimitive.content } == mapOf("layer0" to expectedTexture)) {
            "Create armour base model changed: $item"
        }
        val overrides = base.getValue("overrides").jsonArray
        require(overrides.size == TRIMS.size) { "Create armour trim table changed: $item" }
        for ((record, old) in overrides.zip(TRIMS.entries)) {
            val (trim, index) = old
            val model = "${item}_${trim}_trim"
            val override = record.jsonObject
            require(override.keys == setOf("model", "predicate") && override.getValue("model").jsonPrimitive.content == "create:item/$model" &&
                override.getValue("predicate").jsonObject.mapValues { it.value.jsonPrimitive.content.toFloat() } == mapOf("minecraft:trim_type" to index)) {
                "Create armour trim model selection changed: $model"
            }
            val variant = Json.parseToJsonElement(root.resolve("$model.json").readText()).jsonObject
            require(variant.keys == setOf("parent", "textures") && variant.getValue("parent").jsonPrimitive.content == "minecraft:item/generated" &&
                variant.getValue("textures").jsonObject.mapValues { it.value.jsonPrimitive.content } ==
                mapOf("layer0" to expectedTexture, "layer1" to "create:trims/items/card_${slot}_trim_$trim")) {
                "Create armour trim texture layers changed: $model"
            }
        }
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }

    companion object {
        const val REGISTRY_RULE = "neo2612-create-armour-trim-models"
        const val GENERATOR = "content/equipment/armor/TrimmableArmorModelGenerator.java"
        const val OLD_TRIM_ACCESSOR = "foundation/mixin/accessor/ItemModelGeneratorsAccessor.java"
        private const val MODEL_BUILDER_ACCESSOR = "foundation/mixin/modporter/ModPorterModelBuilderAccessor.java"
        private const val GENERATOR_TYPE = "com.simibubi.create.content.equipment.armor.TrimmableArmorModelGenerator"
        private val INPUTS = mapOf(GENERATOR to "1ccea553f30ac762224309a1b960b00664103380e29f83d731502c8d9f7a75b1",
            OLD_TRIM_ACCESSOR to "c825cba3dc20a65164d852deaf05da975fec367766424d1fc3e2a89a09b021a4",
            MODEL_BUILDER_ACCESSOR to "96fb05208ceb19c4375973dd3e8c71a298434e6af7a3f4e18effb79174531c8b")
        private val SLOTS = linkedMapOf("cardboard_helmet" to "helmet", "cardboard_chestplate" to "chestplate",
            "cardboard_leggings" to "leggings", "cardboard_boots" to "boots")
        private val TRIMS = linkedMapOf("quartz" to 0.1F, "iron" to 0.2F, "netherite" to 0.3F, "redstone" to 0.4F,
            "copper" to 0.5F, "gold" to 0.6F, "emerald" to 0.7F, "diamond" to 0.8F, "lapis" to 0.9F, "amethyst" to 1.0F)
    }
}
