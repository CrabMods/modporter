package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Recognizes exact native entropy graphs, but does not rewrite exported Java callback descriptors. */
internal class ForgeOreFeatureRandomGraph : Pass {
    override val name = "Forge native ore placement RandomSource graph"
    override val order = 24
    private val feature = "net.minecraft.world.level.levelgen.feature"
    private val target = "net.minecraft.util.RandomSource"
    private val importsNeeded = listOf(
        "java.util.Random", "java.util.function.Function", "net.minecraft.core.BlockPos",
        "net.minecraft.world.level.WorldGenLevel", "net.minecraft.world.level.block.state.BlockState",
        "$feature.OreFeature", "$feature.FeaturePlaceContext", "$feature.configurations.OreConfiguration",
    )
    private data class Api(val method: String, val parameters: List<String>, val position: Int, val static: Boolean)
    private val APIs = listOf(
        Api("place", listOf("FeaturePlaceContext<OreConfiguration>"), -1, false),
        Api("doPlace", listOf("WorldGenLevel", "Random", "OreConfiguration") + List(6) { "double" } + List(5) { "int" }, 1, false),
        Api("canPlaceOre", listOf("BlockState", "Function<BlockPos,BlockState>", "Random", "OreConfiguration",
            "OreConfiguration.TargetBlockState", "BlockPos.MutableBlockPos"), 2, true),
        Api("shouldSkipAirCheck", listOf("Random", "float"), 0, true),
    )
    private data class Edit(val begin: Int, val end: Int, val change: Change)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val parts = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val root = parts.last()
        if (parts.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        Files.walk(root).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if ("$feature.OreFeature" !in text || "java.util.Random" !in text ||
                    Regex("\\r(?!\\n)").containsMatchIn(text)) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful) continue
                val unit = parsed.result.orElseThrow()
                if (unit.imports.any { it.isStatic || it.isAsterisk }) continue
                val imports = unit.imports.groupBy { it.name.identifier }
                val names = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
                    unit.findAll(TypeParameter::class.java).map { it.nameAsString }
                if ("net" in names || importsNeeded.any {
                        it.substringAfterLast('.') in names || imports[it.substringAfterLast('.')]?.singleOrNull()?.nameAsString != it
                    }) continue
                val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
                if (type.isInterface || type.implementedTypes.isNotEmpty() ||
                    type.extendedTypes.singleOrNull()?.nameWithScope != "OreFeature") continue
                val methods = APIs.map { api ->
                    type.methods.singleOrNull { it.nameAsString == api.method && it.isStatic == api.static &&
                        it.typeAsString == "boolean" && (it.isPublic || it.isProtected) &&
                        it.parameters.map { p -> p.typeAsString.replace(" ", "") } == api.parameters &&
                        it.parameters.none { p -> p.isVarArgs } }
                }
                if (methods.any { it == null } || APIs.any { api ->
                        type.methods.count { it.nameAsString == api.method } != 1 ||
                            type.findAll(MethodReferenceExpr::class.java).any { it.identifier == api.method }
                    }) continue
                val verified = methods.filterNotNull()
                if (!verified[0].isPublic || !verified[2].isPublic) continue
                val bodies = verified.map { it.body.orElse(null) }
                if (bodies.any { it == null }) continue
                val owned = bodies.filterNotNull()
                val place = verified[0]
                val context = place.parameters[0].nameAsString
                val local = owned[0].findAll(VariableDeclarator::class.java).singleOrNull { it.typeAsString == "Random" }
                    ?: continue
                val localDeclaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: continue
                val statement = localDeclaration.parentNode.orElse(null) as? ExpressionStmt ?: continue
                if (statement.parentNode.orElse(null) !== owned[0] || localDeclaration.variables.size != 1 ||
                    localDeclaration.annotations.isNotEmpty()) continue
                val init = local.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (init.nameAsString != "random" || init.arguments.isNotEmpty() || init.typeArguments.isPresent ||
                    (init.scope.orElse(null) as? NameExpr)?.nameAsString != context ||
                    owned[0].findAll(VariableDeclarator::class.java).any { it.nameAsString == context } ||
                    owned[0].findAll(Parameter::class.java).any { it.nameAsString == context }) continue
                val randomNames = listOf(local.nameAsString) + verified.drop(1).mapIndexed { index, method ->
                    method.parameters[APIs[index + 1].position].nameAsString
                }
                if (!verified.indices.all { index ->
                        val body = owned[index]
                        val rnd = randomNames[index]
                        body.findAll(Parameter::class.java).none { it.nameAsString == rnd } &&
                            body.findAll(VariableDeclarator::class.java).none { it !== local && it.nameAsString == rnd } &&
                            boundUses(verified[index], body, rnd, APIs.getOrNull(index + 1), index)
                    }) continue
                val randomTypes = listOf<Node>(local.type) + verified.drop(1).mapIndexed { index, method ->
                    method.parameters[APIs[index + 1].position].type
                }
                fun offset(line: Int, col: Int): Int {
                    var start = 0
                    repeat(line - 1) { start = text.indexOf('\n', start) + 1 }
                    return start + col - 1
                }
                val edits = randomTypes.mapNotNull { old ->
                    val range = old.range.orElseThrow()
                    val begin = offset(range.begin.line, range.begin.column)
                    val end = offset(range.end.line, range.end.column) + 1
                    if (text.substring(begin, end) != "Random") null
                    else Edit(begin, end, Change(file, range.begin.line, "Retain the same native ore placement random graph",
                        "Random", target, Confidence.MEDIUM, "forge-native-ore-feature-random-graph"))
                }
                if (edits.size != randomTypes.size) continue
                // Every currently recognized graph exports at least one changed Java method.
                // Internal stable entropy flow does not establish a complete set of callers.
                if (verified.drop(1).any { it.isPublic || it.isProtected }) {
                    skipped += "${project.relativize(file)}:${place.begin.orElseThrow().line}: " +
                        "exported OreFeature Random callback may have external Java callers; descriptor left unchanged"
                    continue
                }
                if (apply) Files.writeString(file, edits.sortedByDescending(Edit::begin).fold(text) { source, edit ->
                    source.replaceRange(edit.begin, edit.end, target)
                })
                changes += edits.map(Edit::change)
            }
        }
        return PassResult(name, changes, skipped = skipped)
    }

    private fun boundUses(method: MethodDeclaration, body: Node, rnd: String, next: Api?, index: Int): Boolean {
        val references = body.findAll(NameExpr::class.java).filter { it.nameAsString == rnd }
        var forwarded = false
        var ruleTest = false
        if (references.isEmpty()) return false
        val allowed = references.all { reference ->
            val call = reference.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
            if (call.findAncestor(MethodDeclaration::class.java).orElse(null) !== method || call.typeArguments.isPresent)
                return@all false
            val scope = call.scope.orElse(null)
            if (scope === reference) return@all when (call.nameAsString) {
                "nextFloat", "nextDouble" -> call.arguments.isEmpty()
                "nextInt" -> call.arguments.size == 1
                else -> false
            }
            if (next != null && call.nameAsString == next.method && call.arguments.size == next.parameters.size &&
                call.arguments[next.position] === reference &&
                (scope == null || scope is ThisExpr && scope.typeName.isEmpty && !next.static)) {
                forwarded = true
                return@all true
            }
            if (index == 2 && call.nameAsString == "test" && call.arguments.size == 2 && call.arguments[1] === reference) {
                val field = scope as? FieldAccessExpr ?: return@all false
                if (field.nameAsString == "target" && (field.scope as? NameExpr)?.nameAsString == method.parameters[4].nameAsString) {
                    ruleTest = true
                    return@all true
                }
            }
            false
        }
        return allowed && (next == null || forwarded) && (index != 2 || ruleTest)
    }
}
