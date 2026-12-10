package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.IfStmt
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/**
 * Vanilla texture resource-path literals of the project's Java (task 3, client round 15), after every other family's
 * edits: a `textures/<path>.png` (or `.png.mcmeta`) path in the minecraft namespace names a file of the client jar,
 * which 26.1.2 loads by that path. When the 1.21.1 client jar had it and the 26.1.2 one lacks it
 * (vanilla-resource-renames.json, both jar hashes recorded) the literal is rewritten to its proven 26.1.2 rename
 * (pixel-identical, equal .png.mcmeta; or, for a bound texture vanilla moved, the file vanilla binds for the same role
 * in both versions: vanilla-texture-path-renames.json, lead decision 2, round 16), unless the project ships that file
 * itself; any other such literal fails closed, since 26.1.2 would draw the missing texture where 1.21.1 drew the vanilla one.
 *
 * A path is in the minecraft namespace when its literal says `minecraft:`, or when it is the path argument of
 * ResourceLocation/Identifier `withDefaultNamespace`, `parse`/`tryParse` without a namespace, or
 * `fromNamespaceAndPath`/`tryBuild` with the literal namespace `minecraft`, directly, through a static final String
 * constant of the unit initialized with the literal, or as the argument of a project method or constructor whose
 * parameter reaches such a call (round 16): every use of the parameter on the paths the literal takes must be that
 * call, a String guard (startsWith/endsWith/equals/contains of a literal) deciding a branch the same way for the 1.21.1
 * and the 26.1.2 path, or lie in the branch such a guard rules out; any other use fails closed. A bare `textures/...png`
 * literal anywhere else has no provable namespace and is not this gate's. Sprite and model ids (no `textures/` prefix)
 * are read through atlases and model APIs whose families own their transports.
 */
class Neo2612VanillaLiterals(private val units: () -> Collection<CompilationUnit> = { emptyList() }) {
    companion object {
        private val PATH = Regex("""^(minecraft:)?textures/([a-z0-9_./-]+)\.png(\.mcmeta)?$""")
        private val DEFAULT_NAMESPACE = setOf("withDefaultNamespace", "parse", "tryParse")
        private val EXPLICIT_NAMESPACE = setOf("fromNamespaceAndPath", "tryBuild")
        private val OWNERS = setOf("ResourceLocation", "Identifier")
        private val GUARDS = setOf("startsWith", "endsWith", "equals", "contains")

        /** A bound vanilla texture 26.1.2 moved: the file vanilla binds for the same role in both versions (lead decision 2, round 16). */
        class PathRename(val target: String, val role: String, val pixels: String, val platform: String?)
        class PathRenames(val renamed: Map<String, PathRename>, val unrenamed: Map<String, String>)

        val PATH_RENAMES: PathRenames by lazy {
            val hash = Regex("[0-9a-f]{64}")
            val json = Json.parseToJsonElement(requireNotNull(Neo2612VanillaLiterals::class.java
                .getResourceAsStream("/rules/neoforge1211to2612/vanilla-texture-path-renames.json")).bufferedReader().use { it.readText() }).jsonObject
            require(json["sourceSha256"]?.jsonPrimitive?.content == Neo2612VanillaResources.sourceSha256 &&
                json["targetSha256"]?.jsonPrimitive?.content == Neo2612VanillaResources.targetSha256) {
                "vanilla-texture-path-renames.json names other client jars than vanilla-resource-renames.json"
            }
            val absent = Neo2612VanillaResources.textures.absent
            val renamed = json.getValue("renamed").jsonObject.mapValues { (id, value) ->
                val record = value.jsonObject
                val target = record.getValue("target").jsonPrimitive.content
                val role = record.getValue("role").jsonObject
                require(id in absent && target.startsWith("minecraft:") && target !in absent) { "Vanilla texture path rename $id -> $target is not a rename of an absent id" }
                require(listOf("1.21.1", "26.1.2").all { role[it]?.jsonPrimitive?.content?.isNotBlank() == true }) { "Vanilla texture path rename $id has no role proof" }
                require(listOf("sourceSha256", "targetSha256").all { record[it]?.jsonPrimitive?.content?.matches(hash) == true } && record["size"]?.jsonArray?.size == 2) {
                    "Vanilla texture path rename $id has no file proof"
                }
                val pixels = record.getValue("pixels").jsonPrimitive.content
                val platform = (record["platform"] as? JsonPrimitive)?.contentOrNull
                // Pixels that differ are an accepted platform difference only with its note: vanilla 26.1.2 draws the new art everywhere.
                require(pixels.startsWith("identical") || !platform.isNullOrBlank()) { "Vanilla texture path rename $id changes pixels without a platform note" }
                PathRename(target, "1.21.1 ${role.getValue("1.21.1").jsonPrimitive.content}; 26.1.2 ${role.getValue("26.1.2").jsonPrimitive.content}", pixels, platform)
            }
            val unrenamed = json.getValue("unrenamed").jsonObject.mapValues { it.value.jsonPrimitive.content }
            PathRenames(renamed, unrenamed)
        }
    }

    private val notes = mutableListOf<ReportNote>()
    fun notes(): List<ReportNote> = notes.toList()

    private fun location(project: Path, node: Node): String = node.findCompilationUnit().flatMap { it.storage }
        .map { runCatching { project.toAbsolutePath().normalize().relativize(it.path.toAbsolutePath().normalize()) }.getOrDefault(it.path).toString().replace('\\', '/') }
        .orElse("<source>") + node.range.map { ":${it.begin.line}" }.orElse("")

    /** Whether [call] is an identifier factory whose path argument [argument] lies in the minecraft namespace. */
    private fun vanillaPath(call: MethodCallExpr, argument: Expression): Boolean {
        val owner = when (val scope = call.scope.orElse(null)) {
            is NameExpr -> scope.nameAsString
            is FieldAccessExpr -> scope.nameAsString
            else -> return false
        }
        if (owner !in OWNERS) return false
        return when (call.nameAsString) {
            in DEFAULT_NAMESPACE -> call.arguments.size == 1 && call.arguments[0] === argument
            in EXPLICIT_NAMESPACE -> call.arguments.size == 2 && call.arguments[1] === argument &&
                (call.arguments[0] as? StringLiteralExpr)?.asString() == "minecraft"
            else -> false
        }
    }

    /** The calls that read [literal] as a minecraft path: directly, or through a static final String constant it initializes. */
    private fun vanillaUse(unit: CompilationUnit, literal: StringLiteralExpr): Boolean {
        val parent = literal.parentNode.orElse(null)
        if (parent is MethodCallExpr && vanillaPath(parent, literal)) return true
        val variable = parent as? VariableDeclarator ?: return false
        val field = variable.parentNode.orElse(null) as? FieldDeclaration ?: return false
        if (!field.isStatic || !field.isFinal || variable.typeAsString != "String") return false
        return unit.findAll(NameExpr::class.java).any { use ->
            use.nameAsString == variable.nameAsString && (use.parentNode.orElse(null) as? MethodCallExpr)?.let { vanillaPath(it, use) } == true
        }
    }

    /** The project callable a literal argument is handed to, and its index; null when it is no argument of a resolvable project callable. */
    private fun argumentOf(literal: StringLiteralExpr): Pair<CallableDeclaration<*>, Int>? {
        val parent = literal.parentNode.orElse(null)
        val arguments = when (parent) {
            is MethodCallExpr -> parent.arguments
            is ObjectCreationExpr -> parent.arguments
            else -> return null
        }
        val index = arguments.indexOfFirst { it === literal }.takeIf { it >= 0 } ?: return null
        val callable: CallableDeclaration<*>? = when (parent) {
            is MethodCallExpr -> runCatching { parent.resolve().toAst().orElse(null) as? MethodDeclaration }.getOrNull()
            is ObjectCreationExpr -> runCatching { parent.resolve().toAst().orElse(null) as? ConstructorDeclaration }.getOrNull()
                // A diamond creation inside a lambda the solver cannot type: the class's only project constructor of that arity.
                ?: units().flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.filter { it.nameAsString == parent.type.nameAsString }
                    .flatMap { it.constructors }.filter { it.parameters.size == arguments.size }.singleOrNull()
            else -> null
        }
        return callable?.let { it to index }
    }

    private fun guard(name: String, value: String, argument: String): Boolean = when (name) {
        "startsWith" -> value.startsWith(argument)
        "endsWith" -> value.endsWith(argument)
        "equals" -> value == argument
        else -> value.contains(argument)
    }

    /**
     * Whether the argument [literal] (1.21.1 value, [rewritten] its 26.1.2 path or null) reaches a minecraft-namespace path
     * factory through the parameter it is handed to: null when it does not, "" when every use on its paths is proven, else
     * the use that cannot be proven.
     */
    private fun parameterFlow(project: Path, literal: StringLiteralExpr, rewritten: String?): String? {
        val (callable, index) = argumentOf(literal) ?: return null
        val parameter = callable.parameters.getOrNull(index)?.takeIf { !it.isVarArgs } ?: return null
        val body: Node = when (callable) {
            is MethodDeclaration -> callable.body.orElse(null)
            is ConstructorDeclaration -> callable.body
            else -> null
        } ?: return null
        val name = parameter.nameAsString
        val uses = body.findAll(NameExpr::class.java).filter { use ->
            use.nameAsString == name && runCatching { use.resolve().toAst().orElse(null) }.getOrNull().let { it == null || it === parameter }
        }
        val where = "`${location(project, parameter)}` parameter $name of ${callable.declarationAsString}"
        // Branches a guard rules out for both values.
        val dead = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>())
        val guards = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>())
        for (use in uses) {
            val call = use.parentNode.orElse(null) as? MethodCallExpr ?: continue
            val argument = call.arguments.singleOrNull() as? StringLiteralExpr
            if (call.scope.orElse(null) !== use || call.nameAsString !in GUARDS || argument == null) continue
            var condition: Expression = call
            var negated = false
            while (true) {
                val up = condition.parentNode.orElse(null)
                if (up is EnclosedExpr) condition = up
                else if (up is UnaryExpr && up.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) { negated = !negated; condition = up }
                else break
            }
            val taken = guard(call.nameAsString, literal.asString(), argument.asString()) != negated
            if (rewritten != null && (guard(call.nameAsString, rewritten, argument.asString()) != negated) != taken) {
                return "$where: the guard `$call` decides differently for the 26.1.2 path \"$rewritten\""
            }
            when (val holder = condition.parentNode.orElse(null)) {
                is IfStmt -> if (holder.condition === condition) (if (taken) holder.elseStmt.orElse(null) else holder.thenStmt)?.let { dead += it }
                is ConditionalExpr -> if (holder.condition === condition) dead += if (taken) holder.elseExpr else holder.thenExpr
            }
            guards += use
        }
        var factory = false
        var other: Node? = null
        for (use in uses) {
            if (use in guards || generateSequence(use as Node) { it.parentNode.orElse(null) }.any { it in dead }) continue
            val call = use.parentNode.orElse(null) as? MethodCallExpr
            if (call != null && vanillaPath(call, use)) factory = true else if (other == null) other = use.parentNode.orElse(use)
        }
        if (body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name }) other = other ?: parameter
        if (!factory) return null
        return other?.let { "$where reads it as a minecraft path and also as `$it`" } ?: ""
    }

    private fun resourceRoots(project: Path) = listOf("src/main/resources", "src/generated/resources").map { project.resolve(it) }

    /** A vanilla texture path literal 26.1.2 lacks: its file, its proven 26.1.2 rename (or null) and why it cannot take it (or null). */
    private class Absent(val literal: StringLiteralExpr, val file: String, val rewritten: String?, val evidence: String, val refusal: String?)

    /** The vanilla texture path literals of [unit] that 26.1.2 lacks. */
    private fun absent(project: Path, unit: CompilationUnit): List<Absent> =
        unit.findAll(StringLiteralExpr::class.java).mapNotNull { literal ->
            val match = PATH.matchEntire(literal.asString()) ?: return@mapNotNull null
            val textures = Neo2612VanillaResources.textures
            val id = "minecraft:${match.groupValues[2]}"
            if (id !in textures.absent) return@mapNotNull null
            val file = "assets/minecraft/textures/${match.groupValues[2]}.png${match.groupValues[3]}"
            // The project's own file under that path is what both versions load.
            if (resourceRoots(project).any { it.resolve(file).isRegularFile() }) return@mapNotNull null
            val atlas = textures.renamed[id]
            val role = if (atlas == null && match.groupValues[3].isEmpty()) PATH_RENAMES.renamed[id] else null
            val rewritten = (atlas ?: role?.target)?.let { target -> match.groupValues[1] + "textures/" + target.removePrefix("minecraft:") + ".png" + match.groupValues[3] }
            var refusal: String? = null
            if (match.groupValues[1].isEmpty() && !vanillaUse(unit, literal)) {
                refusal = parameterFlow(project, literal, rewritten) ?: return@mapNotNull null
            }
            val evidence = when {
                atlas != null -> "vanilla-resource-renames.json: pixel-identical RGBA, equal .png.mcmeta"
                role != null -> "vanilla-texture-path-renames.json: ${role.role}; pixels ${role.pixels}" + (role.platform?.let { "; platform: $it" } ?: "")
                else -> PATH_RENAMES.unrenamed[id] ?: ""
            }
            Absent(literal, file, rewritten, evidence, refusal?.takeIf { it.isNotEmpty() })
        }

    /** The literals with a proven 26.1.2 rename take it, with the other families' source edits. */
    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> = absent(project, unit).mapNotNull { found ->
        val rewritten = found.rewritten ?: return@mapNotNull null
        if (found.refusal != null) return@mapNotNull null
        val literal = found.literal
        notes += ReportNote("Vanilla resources", "`${location(project, literal)}` \"${literal.asString()}\": the 1.21.1 vanilla texture ${found.file} is the 26.1.2 " +
            "client jar's ${rewritten.removePrefix("minecraft:")} (${found.evidence}), so the literal names it")
        // A replaced node is printed; the lexical printer does not observe a literal's value set in place.
        val action: () -> Unit = { check(literal.replace(StringLiteralExpr().setString(rewritten))) { "Vanilla texture literal left its unit: $literal" } }
        action
    }

    /** After every other edit (a family may transport its own literals), any vanilla texture path literal 26.1.2 lacks fails closed. */
    fun lateActions(project: Path, unit: CompilationUnit): List<() -> Unit> {
        absent(project, unit).firstOrNull()?.let { found ->
            throw IllegalArgumentException("`${location(project, found.literal)}` \"${found.literal.asString()}\" names the 1.21.1 vanilla texture ${found.file} (client jar sha256 " +
                "${Neo2612VanillaResources.sourceSha256}), which the 26.1.2 client jar (sha256 ${Neo2612VanillaResources.targetSha256}) lacks, " +
                when {
                    found.refusal != null -> "and the literal's path cannot be proven to reach only that texture (${found.refusal})"
                    found.rewritten != null -> "and its proven rename ${found.rewritten} was not applied"
                    else -> "with no proven 26.1.2 counterpart in vanilla-resource-renames.json or vanilla-texture-path-renames.json" +
                        (if (found.evidence.isNotEmpty()) " (${found.evidence})" else "")
                } + ": 26.1.2 would draw the missing texture where 1.21.1 drew this one")
        }
        return emptyList()
    }
}
