// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.TypeExpr
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap
import kotlin.io.path.exists
import kotlin.io.path.readText

/** Replays Registrate armour trim model callbacks through the target model provider. */
internal class Neo2612LegacyTrimModels(project: Path, units: List<CompilationUnit>, mixins: Neo2612GeneratedMixins,
                                       registeredId: (Expression) -> String?) {
    private val replacements = IdentityHashMap<CompilationUnit, String>()
    private var retiredAccessor: CompilationUnit? = null

    init {
        val modId = Neo2612ModMetadata.modIdOrNull(project)
        val generatorCandidate = if (modId != null) findGeneratorUnit(units) else null
        val modelAccessor = if (modId != null) findModelBuilderAccessor(units) else null
        val oldTrimAccessor = if (modId != null) findOldTrimAccessor(units) else null

        if (modId != null && generatorCandidate != null && modelAccessor != null && oldTrimAccessor != null) {
            val (generatorUnit, generatorDecl) = generatorCandidate
            val generatorFqn = generatorDecl.fullyQualifiedName.orElseThrow()
            val generatorSimple = generatorDecl.nameAsString
            val (accessorUnit, accessorDecl, accessorMethod) = modelAccessor
            val accessorFqn = accessorDecl.fullyQualifiedName.orElseThrow()
            val accessorSimple = accessorDecl.nameAsString

            val registrations = units.flatMap { unit -> unit.findAll(MethodReferenceExpr::class.java) }.filter { reference ->
                reference.identifier == "generate" && reference.scope.toString().substringAfterLast('.') == generatorSimple &&
                    runCatching { (reference.scope as? TypeExpr)?.type?.resolve()?.asReferenceType()?.qualifiedName == generatorFqn }.getOrDefault(false)
            }.mapNotNull { reference ->
                val model = reference.parentNode.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
                if (model.nameAsString != "model" || model.arguments.size != 1 || model.getArgument(0) !== reference) return@mapNotNull null
                val item = generateSequence(model) { it.scope.orElse(null) as? MethodCallExpr }.last()
                if (item.nameAsString != "item" || item.arguments.size != 2 || !item.getArgument(0).isStringLiteralExpr) return@mapNotNull null
                val name = item.getArgument(0).asStringLiteralExpr().asString()
                val creation = (item.getArgument(1) as? LambdaExpr)?.expressionBody?.orElse(null) as? ObjectCreationExpr ?: return@mapNotNull null
                if (registeredId(creation) != "$modId:$name") return@mapNotNull null
                name
            }.distinct()

            val modelsRoot = project.resolve("src/generated/resources/assets/$modId/models/item")
            if (registrations.isNotEmpty() && modelsRoot.exists()) {
                val trimModels = linkedMapOf<String, Float>()
                val layer1Patterns = linkedMapOf<String, String>()
                for (item in registrations) {
                    val itemJson = modelsRoot.resolve("$item.json")
                    if (!itemJson.exists()) continue
                    val base = Json.parseToJsonElement(itemJson.readText()).jsonObject
                    val overrides = base["overrides"]?.jsonArray ?: continue
                    for (record in overrides) {
                        val obj = record.jsonObject
                        val pred = obj["predicate"]?.jsonObject ?: continue
                        val trimIndex = pred["minecraft:trim_type"]?.jsonPrimitive?.content?.toFloatOrNull() ?: continue
                        val modelRef = obj["model"]?.jsonPrimitive?.content ?: continue
                        val modelPath = modelRef.substringAfter(':')
                        val modelName = modelPath.removePrefix("item/")
                        val trimName = modelName.removePrefix("${item}_").removeSuffix("_trim")
                        trimModels.putIfAbsent(trimName, trimIndex)
                        if ("$modId:$item" !in layer1Patterns) {
                            val variantJson = modelsRoot.resolve("$modelName.json")
                            if (variantJson.exists()) {
                                val variant = Json.parseToJsonElement(variantJson.readText()).jsonObject
                                val layer1 = variant["textures"]?.jsonObject?.get("layer1")?.jsonPrimitive?.content
                                if (layer1 != null && layer1.endsWith("_$trimName")) {
                                    val prefix = layer1.removeSuffix(trimName)
                                    layer1Patterns["$modId:$item"] = "\"$prefix\" + trim"
                                }
                            }
                        }
                    }
                }
                if (trimModels.isNotEmpty() && layer1Patterns.size == registrations.size) {
                    val genPkg = generatorUnit.packageDeclaration.map { it.nameAsString }.orElse("")
                    val accPkg = accessorUnit.packageDeclaration.map { it.nameAsString }.orElse("")
                    replacements[generatorUnit] = template("LegacyTrimGenerator")
                        .replace("@PKG@", genPkg)
                        .replace("@CLASS@", generatorSimple)
                        .replace("@ACCESSOR_FQN@", accessorFqn)
                        .replace("@ACCESSOR_SIMPLE@", accessorSimple)
                        .replace("@ACCESSOR_METHOD@", accessorMethod)
                        .replace("@TRIMS@", trimModels.entries.joinToString(",\n") { (trim, index) ->
                            "        new Trim(\"$trim\", ${index}F)"
                        })
                        .replace("@SLOTS@", layer1Patterns.entries.joinToString("\n") { (id, expr) ->
                            "            case \"$id\" -> $expr;"
                        })
                    replacements[accessorUnit] = template("RegistrateModelTexturesAccessor")
                        .replace("@PKG@", accPkg)
                        .replace("@INTERFACE@", accessorSimple)
                        .replace("@METHOD@", accessorMethod)
                    retiredAccessor = oldTrimAccessor.first
                    retireMixinConfigEntry(project, modId, oldTrimAccessor.second, mixins)
                }
            }
        }
    }

    fun replacement(unit: CompilationUnit): String? = replacements[unit]
    fun retires(unit: CompilationUnit): Boolean = retiredAccessor === unit

    private fun findGeneratorUnit(units: List<CompilationUnit>): Pair<CompilationUnit, ClassOrInterfaceDeclaration>? {
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            val gen = type.getMethodsByName("generate").singleOrNull {
                it.isStatic && it.parameters.size == 2 &&
                    it.getParameter(0).typeAsString.startsWith("DataGenContext") &&
                    it.getParameter(1).typeAsString == "RegistrateItemModelProvider"
            } ?: continue
            if (gen.toString().contains("ItemModelGenerators") || gen.toString().contains("TRIM_MODEL_DATA") ||
                type.methods.any { it.nameAsString == "generate" } && unit.toString().contains("ItemModelGenerators")) {
                return unit to type
            }
        }
        return null
    }

    private fun findModelBuilderAccessor(units: List<CompilationUnit>): Triple<CompilationUnit, ClassOrInterfaceDeclaration, String>? {
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!type.isInterface) continue
            val mixin = type.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: continue
            val targetsItemModelBuilder = mixin.findAll(ClassExpr::class.java).any {
                val simple = it.typeAsString.substringAfterLast('.')
                simple == "ModelBuilder" || simple == "ItemModelBuilder"
            }
            if (!targetsItemModelBuilder) continue
            val accessor = type.methods.singleOrNull { method ->
                method.annotations.any { ann ->
                    ann.nameAsString.substringAfterLast('.') == "Accessor" &&
                        ann.findAll(StringLiteralExpr::class.java).any { it.asString() == "textures" }
                }
            } ?: continue
            return Triple(unit, type, accessor.nameAsString)
        }
        return null
    }

    private fun findOldTrimAccessor(units: List<CompilationUnit>): Pair<CompilationUnit, String>? {
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!type.isInterface) continue
            val mixin = type.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: continue
            val targets = mixin.findAll(ClassExpr::class.java).any {
                it.typeAsString.endsWith("ItemModelGenerators")
            }
            if (!targets) continue
            val fqn = type.fullyQualifiedName.orElse(null) ?: continue
            return unit to fqn
        }
        return null
    }

    private fun retireMixinConfigEntry(project: Path, modId: String, fqn: String, mixins: Neo2612GeneratedMixins) {
        val resourcesDir = project.resolve("src/main/resources")
        if (!resourcesDir.exists()) return
        val mixinConfigs = Files.list(resourcesDir).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".mixins.json") }.toList()
        }
        for (cfg in mixinConfigs) {
            val root = runCatching { Json.parseToJsonElement(cfg.readText()).jsonObject }.getOrNull() ?: continue
            val pkg = root["package"]?.jsonPrimitive?.content ?: continue
            if (!fqn.startsWith("$pkg.")) continue
            val entry = fqn.removePrefix("$pkg.")
            val lists = listOf("mixins", "client", "server").mapNotNull { root[it]?.jsonArray }
            if (lists.any { arr -> arr.any { it.jsonPrimitive.content == entry } }) {
                mixins.retire(project, cfg.fileName.toString(), entry)
                return
            }
        }
        mixins.retire(project, "$modId.mixins.json", fqn.substringAfterLast('.'))
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }

    companion object {
        const val REGISTRY_RULE = "neo2612-legacy-armour-trim-models"
    }
}
