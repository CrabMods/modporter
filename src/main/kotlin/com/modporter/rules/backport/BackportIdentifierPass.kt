package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Canonical first-hop Java token edits, not similarly named user types or string literals. */
internal class BackportIdentifierPass : Pass {
    override val name = "Backport proven native Java types and member tokens"
    override val order = 5
    override val migratesBuildRoot = true
    private val pkg = "net.minecraft.resources"
    private val old = "$pkg.Identifier"
    private val replacement = "$pkg.ResourceLocation"
    private val parser = JavaParser(ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))

    private data class Projection(val file: Path, val before: String, val after: String, val description: String)

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(project: Path, apply: Boolean): PassResult {
        val edits = mutableListOf<Projection>()
        val errors = mutableListOf<String>()
        Files.walk(project).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".java") }.sorted().forEach { file ->
                val parts = project.relativize(file).map { it.toString() }
                val src = parts.indices.firstOrNull { parts[it] == "src" && parts.getOrNull(it + 2) == "java" }
                if (src == null || parts.take(src).any { it in setOf(".git", ".gradle", "build", "out", "run") }) return@forEach
                try {
                    require(!Files.isSymbolicLink(file)) { "Linked Java input" }
                    val before = file.readText()
                    val mayMoveIdentifier = pkg in before && "Identifier" in before
                    val mayMovePredicate = "ItemPredicate" in before &&
                        ("advancements" in before || "criterion" in before)
                    val mayMoveLookup = "BuiltInRegistries" in before && "getValue" in before
                    val mayMoveDirection = "getUnitVec3i" in before
                    val mayMoveKeys = "InputConstants" in before && ("isKeyDown" in before || "getKey" in before)
                    val mayMoveInventory = "getNonEquipmentItems" in before
                    val mayMoveCompound = "getStringOr" in before && ("CompoundTag" in before || "net.minecraft.nbt." in before)
                    if (!mayMoveIdentifier && !mayMovePredicate && !mayMoveLookup && !mayMoveDirection && !mayMoveKeys &&
                        !mayMoveInventory && !mayMoveCompound) return@forEach
                    val result = parser.parse(before)
                    require(result.isSuccessful) { "Java parser could not certify the source shape: ${result.problems}" }
                    val unit = result.result.orElseThrow()
                    val direct = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == old }
                    val wildcard = unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == pkg }
                    val allTypes = unit.findAll(ClassOrInterfaceType::class.java)
                    val allCalls = unit.findAll(MethodCallExpr::class.java)
                    val allFields = unit.findAll(FieldAccessExpr::class.java)
                    val allRefs = unit.findAll(MethodReferenceExpr::class.java)
                    if (wildcard && direct == null) require(allTypes.none { it.nameWithScope == "Identifier" } &&
                        allCalls.none { it.scope.map { s -> s.toString() == "Identifier" }.orElse(false) } &&
                        allFields.none { it.scope.toString() == "Identifier" } && allRefs.none { it.scope.toString() == "Identifier" }) {
                        "Wildcard Identifier binding requires the resolved source classpath"
                    }
                    val nameCollision = unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in setOf("Identifier", "ResourceLocation") } ||
                        unit.findAll(TypeParameter::class.java).any { it.nameAsString in setOf("Identifier", "ResourceLocation") } ||
                        unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == "ResourceLocation" && it.nameAsString != replacement }
                    if (direct != null) require(!nameCollision) { "Conflicting Identifier/ResourceLocation type binding" }
                    val valueShadow = direct != null && unit.findAll(SimpleName::class.java).any {
                        it.asString() in setOf("Identifier", "ResourceLocation") && it.parentNode.orElse(null).let { p ->
                            p is com.github.javaparser.ast.body.VariableDeclarator || p is com.github.javaparser.ast.body.Parameter ||
                                p is com.github.javaparser.ast.body.EnumConstantDeclaration
                        }
                    }
                    val lineStarts = mutableListOf(0)
                    // Keep original CRLF and infer offsets in UTF-16 code units as the Java reader does.
                    for (i in before.indices) if (before[i] == '\n' ||
                        (before[i] == '\r' && before.getOrNull(i + 1) != '\n')) lineStarts += i + 1
                    val offsets = sortedSetOf<Int>()
                    fun appendIdentifierToken(node: Node) {
                        val end = node.range.orElseThrow().end
                        val finish = lineStarts[end.line - 1] + end.column
                        val start = finish - "Identifier".length
                        require(start >= 0 && finish <= before.length && before.substring(start, finish) == "Identifier") {
                            "Identifier token did not match its source position"
                        }
                        offsets += start
                    }
                    fun recordOwner(expr: Expression) {
                        when (expr.toString()) {
                            old -> appendIdentifierToken(expr)
                            "Identifier" -> if (direct != null) {
                                require(!valueShadow) { "Identifier/ResourceLocation can be value names" }
                                appendIdentifierToken(expr)
                            }
                        }
                    }
                    for (type in allTypes) if (type.nameWithScope == old || (direct != null && type.nameWithScope == "Identifier")) appendIdentifierToken(type.name)
                    for (call in allCalls) call.scope.orElse(null)?.let(::recordOwner)
                    for (field in allFields) recordOwner(field.scope)
                    for (ref in allRefs) recordOwner(ref.scope)
                    direct?.name?.let(::appendIdentifierToken)
                    for (declaration in unit.imports.filter { it.isStatic }) {
                        var at: Name? = declaration.name
                        while (at != null) {
                            if (at.asString() == old) { appendIdentifierToken(at); break }
                            at = at.qualifier.orElse(null)
                        }
                    }
                    val predicates = if (mayMovePredicate) NeoBackportItemPredicateOwner.edits(before, unit) else emptyList()
                    val stockLookup = if (mayMoveLookup) NeoBackportStockItemLookup.edits(before, unit) else emptyList()
                    val direction = if (mayMoveDirection) NeoBackportDirectionVector.edits(before, unit) else emptyList()
                    val keyQuery = if (mayMoveKeys) NeoBackportLocalKeyQueries.edits(before, unit) else emptyList()
                    val inventory = if (mayMoveInventory) NeoBackportMainInventoryList.edits(before, unit) else emptyList()
                    val compound = if (mayMoveCompound) NeoBackportCompoundString.edits(before, unit) else emptyList()
                    val tokens = offsets.map { NeoBackportItemPredicateOwner.Edit(it, "Identifier", "ResourceLocation") } +
                        predicates + stockLookup.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) } +
                        direction.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) } +
                        keyQuery.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) } +
                        inventory.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) } +
                        compound.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) }
                    val after = StringBuilder(before).also { b ->
                        var preceding = before.length
                        for (token in tokens.sortedByDescending { it.offset() }) {
                            val end = token.offset() + token.before().length
                            require(token.offset() >= 0 && end <= preceding && before.startsWith(token.before(), token.offset())) {
                                "Java type token drift or overlapping source ownership"
                            }
                            b.replace(token.offset(), end, token.after())
                            preceding = token.offset()
                        }
                    }.toString()
                    if (before != after) {
                        val description = listOfNotNull(
                            "Retain resource identifier type on 1.21.1".takeIf { offsets.isNotEmpty() },
                            "Retain the native ItemPredicate type in its 1.21.1 package".takeIf { predicates.isNotEmpty() },
                            "Bind the equivalent 1.21.1 ITEM registry key lookup".takeIf { stockLookup.isNotEmpty() },
                            "Use the identical native 1.21.1 Direction integer-vector accessor".takeIf { direction.isNotEmpty() },
                            "Use the original native 1.21.1 local key query argument carriers".takeIf { keyQuery.isNotEmpty() },
                            "Keep the same native 1.21.1 player main inventory list carrier".takeIf { inventory.isNotEmpty() },
                            "Preserve the documented empty default of the native 1.21.1 CompoundTag string getter".takeIf { compound.isNotEmpty() }
                        ).joinToString("; ")
                        edits += Projection(file, before, after, description)
                    }
                } catch (err: RuntimeException) { errors += "${project.relativize(file)}: ${err.message}" }
            }
        }
        if (apply && errors.isEmpty()) edits.forEach { it.file.writeText(it.after) }
        // Keep the existing canonical Java-token rule id consumed by the H1 source transaction.
        return PassResult(name, edits.map { Change(it.file, 1, it.description, it.before, it.after,
            Confidence.HIGH, "backport-identifier") }, errors)
    }
}
