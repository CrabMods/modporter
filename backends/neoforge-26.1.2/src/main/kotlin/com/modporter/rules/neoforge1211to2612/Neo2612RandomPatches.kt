package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import kotlinx.serialization.json.*
import java.nio.file.Path
import kotlin.io.path.*

/** Removed vanilla random-patch types and registry entries, shared by Java and worldgen resources. */
internal class Neo2612RandomPatches {
    private var used = false
    private val nitrogenMethods = java.util.IdentityHashMap<TypeSolver, Result<Set<String>>>()
    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        for (type in unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString in setOf("RandomPatchConfiguration", "RandomPatchFeature", "NitrogenConfiguredFeatureBuilders") }) {
            val source = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (source in SOURCE_TYPES) used = true
        }
        if (unit.imports.any { !it.isAsterisk && it.nameAsString in SOURCE_TYPES }) {
            used = true
        }
        if (!used) {
            val methods = nitrogenMethods.getOrPut(types) {
                runCatching {
                    val owner = types.tryToSolveType(NITROGEN_BUILDERS)
                    if (!owner.isSolved) emptySet()
                    else owner.correspondingDeclaration.declaredMethods.mapTo(mutableSetOf()) { it.name }
                }
            }.getOrNull()
            if (methods == null || methods.isNotEmpty()) {
                used = unit.findAll(MethodCallExpr::class.java).any { call ->
                    (methods == null || call.nameAsString in methods) &&
                        runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == NITROGEN_BUILDERS
                }
            }
        }
        fun replace(node: Expression, field: com.github.javaparser.resolution.declarations.ResolvedValueDeclaration, scope: Expression?) {
            if (!field.isField || field.name !in FIELDS || field.asField().declaringType().qualifiedName != FEATURE) return
            require(!JavaParserFactory.getContext(node, types).solveSymbol("com").isSolved) { "Random-patch helper package is shadowed by a source value: $node" }
            val target = "${pkg(project)}.LegacyRandomPatchFeature"
            val evaluated = scope?.takeUnless { typeScope(it, types) }
            actions += node to {
                val replacement: Expression = if (evaluated == null) StaticJavaParser.parseExpression("$target.${field.name}")
                    else MethodCallExpr(StaticJavaParser.parseExpression(target), if (field.name == "FLOWER") "flower" else "randomPatch").addArgument(evaluated.clone())
                check(node.replace(replacement))
            }
            used = true
        }
        for (field in unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString in FIELDS }) {
            replace(field, Neo2612Resolution.field(field, types), field.scope)
        }
        for (name in unit.findAll(NameExpr::class.java).filter { it.nameAsString in FIELDS }) {
            val resolved = runCatching { name.resolve() }.getOrNull() ?: continue
            replace(name, resolved, null)
        }
        if (actions.isNotEmpty()) for (imported in unit.imports.filter { it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') in FIELDS }) {
            val owner = runCatching { types.solveType(imported.nameAsString.substringBeforeLast('.')) }.getOrNull() ?: continue
            if (owner.qualifiedName == FEATURE || owner.allAncestors.any { it.qualifiedName == FEATURE }) actions += imported to { imported.remove() }
        }
        if (used) support(project)
        return actions
    }

    private fun typeScope(scope: Expression, types: TypeSolver): Boolean {
        if (scope !is NameExpr && scope !is FieldAccessExpr && scope !is TypeExpr) return false
        val text = scope.toString()
        val context = JavaParserFactory.getContext(scope, types)
        return !context.solveSymbol(text.substringBefore('.')).isSolved && context.solveType(text).isSolved
    }
    fun generated(project: Path): Map<Path, String> = if (used) support(project) else emptyMap()

    companion object {
        private const val FEATURE = "net.minecraft.world.level.levelgen.feature.Feature"
        private val FIELDS = setOf("FLOWER", "RANDOM_PATCH")
        private const val NITROGEN_BUILDERS = "com.aetherteam.nitrogen.data.resources.builders.NitrogenConfiguredFeatureBuilders"
        private val SOURCE_TYPES = setOf("net.minecraft.world.level.levelgen.feature.RandomPatchFeature",
            "net.minecraft.world.level.levelgen.feature.configurations.RandomPatchConfiguration",
            NITROGEN_BUILDERS)
        val names = SOURCE_TYPES.toList() + FEATURE
        private fun mod(project: Path) = Neo2612Datagen().modId(project)
        private fun pkg(project: Path) = "com.modporter.generated.${mod(project)}.v2612.worldgen"
        fun support(project: Path): Map<Path, String> = listOf("LegacyRandomPatchConfiguration", "LegacyRandomPatchFeature").associate { name ->
            val source = requireNotNull(Neo2612RandomPatches::class.java.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg(project)).replace("@MODID@", mod(project))
            val file = project.resolve("src/main/java/${pkg(project).replace('.', '/')}/$name.java")
            require(!file.exists() || file.readText().replace("\r\n", "\n") == source.replace("\r\n", "\n")) { "Random-patch support conflicts with an existing source: $file" }
            file to source
        }

        /** Only configured/placed feature trees call this; other resource families can use a `type` field differently. */
        fun resource(project: Path, element: JsonElement): Pair<JsonElement, Boolean> {
            var used = false
            val owner by lazy { mod(project) }
            fun walk(value: JsonElement): JsonElement = when (value) {
                is JsonArray -> JsonArray(value.map(::walk))
                is JsonObject -> {
                    val type = (value["type"] as? JsonPrimitive)?.contentOrNull
                    val target = when (type) {
                        "flower", "minecraft:flower" -> "$owner:modporter_legacy_flower"
                        "random_patch", "minecraft:random_patch" -> "$owner:modporter_legacy_random_patch"
                        else -> null
                    }
                    val ownTarget = type?.substringAfter(':') in setOf("modporter_legacy_flower", "modporter_legacy_random_patch") && type?.substringBefore(':') == owner
                    if (target != null || ownTarget) {
                        require(value["config"] is JsonObject && "feature" in value.getValue("config").jsonObject) { "Legacy random-patch resource needs its configured-feature config and child feature" }
                        used = true
                    }
                    JsonObject(value.mapValues { (key, child) -> if (key == "type" && target != null) JsonPrimitive(target) else walk(child) })
                }
                else -> value
            }
            val after = walk(element)
            return after to used
        }
    }
}
