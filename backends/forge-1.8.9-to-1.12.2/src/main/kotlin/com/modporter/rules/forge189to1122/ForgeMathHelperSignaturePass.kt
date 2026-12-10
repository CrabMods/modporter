package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Exact Forge 1.8.9 MCP owner + descriptor transit; not a simple-name text rename. */
internal class ForgeMathHelperSignaturePass : Pass {
    override val name = "Forge MathHelper signatures"
    override val order = 2

    override fun analyze(projectDir: Path): PassResult = process(projectDir, false)
    override fun apply(projectDir: Path): PassResult = process(projectDir, true)

    private data class Source(val file: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()
        fun span(range: Range): Pair<Int, Int>? {
            val start = starts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            val end = starts.getOrNull(range.end.line - 1)?.plus(range.end.column) ?: return null
            return if (start >= 0 && end >= start && end <= text.length) start to end else null
        }
    }
    private data class Ctx(val source: Source, val type: ClassOrInterfaceDeclaration)
    private data class Spec(val target: String, val oldDescriptor: String, val arity: Int, val lock: Map<Int, String> = emptyMap())
    private data class Edit(val start: Int, val end: Int, val replacement: String)
    private data class Plan(val edits: List<Edit>, val changes: List<Change>)

    private fun process(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val sourceFiles = mutableListOf<Source>()
        val skipped = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val applied = mutableListOf<Change>()
        try {
            Files.walk(project).use { stream ->
                stream.filter { p ->
                    Files.isRegularFile(p, NOFOLLOW_LINKS) && p.fileName.toString().endsWith(".java") &&
                        project.relativize(p).none { it.toString() in ignored }
                }.sorted().forEach { p ->
                    val text = Files.readString(p)
                    val parsed = parser.parse(text)
                    val unit = parsed.result.orElse(null)
                    if (parsed.isSuccessful && unit != null) sourceFiles += Source(p, text, unit)
                    else skipped += "Unparsed Java prevents safely resolving MathHelper owner: $p"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)

        val byName = sourceFiles.flatMap { source ->
            source.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { Ctx(source, it) }
        }.groupBy { qualify(it.source.pkg, it.type.nameAsString) }
        // Reject even an exact package spelling if the project itself declares these vendor classes.
        if (byName.containsKey(oldOwner) || byName.containsKey(newOwner)) {
            return PassResult(name, emptyList(), skipped = listOf("Source declares a competing Minecraft MathHelper type"))
        }

        for (source in sourceFiles) {
            val imports = source.unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == shortName }
            if (imports.size != 1 || imports.single().nameAsString != oldOwner) continue
            val built = plan(source, byName)
            if (built == null) {
                skipped += "Could not prove every legacy MathHelper reference and descriptor in ${source.file}; kept original"
                continue
            }
            if (write) {
                try {
                    var next = source.text
                    for (edit in built.edits.sortedWith(compareByDescending<Edit> { it.start }.thenByDescending { it.end })) {
                        next = next.replaceRange(edit.start, edit.end, edit.replacement)
                    }
                    Files.writeString(source.file, next)
                } catch (failure: Exception) {
                    errors += "Could not update ${source.file}: ${failure.message}"
                    continue
                }
            }
            applied += built.changes
        }
        return PassResult(name, applied, errors, skipped)
    }

    private fun plan(source: Source, classes: Map<String, List<Ctx>>): Plan? {
        val unit = source.unit
        if (unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier == shortName) }) return null
        val owners = unit.findAll(MethodCallExpr::class.java).mapNotNull { call ->
            val scope = call.scope.orElse(null) as? NameExpr ?: return@mapNotNull null
            if (scope.nameAsString != shortName) null else call to scope.name
        }
        if (owners.isEmpty()) return null
        // All old simple-name tokens must be the precise scope node of a guarded call.
        // A use as a local/field/type, a method reference, or passing an old type leaves the whole unit unchanged.
        if (unit.findAll(SimpleName::class.java).filter { it.identifier == shortName }
                .any { seen -> owners.none { it.second === seen } }) return null

        val import = unit.imports.single { !it.isStatic && !it.isAsterisk && it.nameAsString == oldOwner }
        val impRange = import.name.range.orElse(null) ?: return null
        val (iStart, iEnd) = source.span(impRange) ?: return null
        if (source.text.substring(iStart, iEnd) != oldOwner) return null
        val edits = mutableListOf(Edit(iStart, iEnd, newOwner))
        val changes = mutableListOf(change(source.file, impRange.begin.line, oldOwner, newOwner, "Move exact imported Minecraft MathHelper owner"))
        for ((call, _) in owners) {
            val type = call.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration ?: return null
            if (type.parentNode.orElse(null) !== unit ||
                generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent } ||
                !safeHierarchy(Ctx(source, type), classes, mutableSetOf())) return null
            val spec = signatures[call.nameAsString] ?: return null
            if (call.typeArguments.isPresent || call.arguments.size != spec.arity) return null
            val range = call.name.range.orElse(null) ?: return null
            val (start, end) = source.span(range) ?: return null
            if (source.text.substring(start, end) != call.nameAsString) return null

            for ((index, typeName) in spec.lock) {
                val arg = call.arguments[index]
                if (contradictsLegacyConversion(arg, typeName)) return null
                if (exactSyntax(arg, typeName)) continue
                if (!standalone(arg)) return null
                val (left, right) = source.span(arg.range.orElse(null) ?: return null) ?: return null
                // Add parentheses around the existing lexical bytes, not around a pretty-printed argument.
                edits += Edit(left, left, "($typeName)(")
                edits += Edit(right, right, ")")
            }
            if (call.nameAsString != spec.target) {
                edits += Edit(start, end, spec.target)
                changes += change(source.file, range.begin.line, call.nameAsString, spec.target,
                    "Migrate MathHelper member while retaining old invocation descriptor ${spec.oldDescriptor}")
            }
        }
        if (edits.groupBy { it.start }.values.any { it.size > 1 }) return null
        return Plan(edits, changes)
    }

    private fun safeHierarchy(ctx: Ctx, classes: Map<String, List<Ctx>>, chain: MutableSet<String>): Boolean {
        val name = qualify(ctx.source.pkg, ctx.type.nameAsString)
        if (!chain.add(name)) return false
        val result = ctx.type.findAll(SimpleName::class.java).none {
            it.identifier == shortName && (it.parentNode.orElse(null) !is NameExpr)
        } && (ctx.type.extendedTypes + ctx.type.implementedTypes).all { superType ->
            val fq = boundParent(ctx.source, superType, classes) ?: return@all false
            val local = classes[fq]
            if (local != null) local.size == 1 && safeHierarchy(local.single(), classes, chain)
            else fq in knownRoots
        }
        chain.remove(name)
        return result
    }

    private fun boundParent(source: Source, type: ClassOrInterfaceType, classes: Map<String, List<Ctx>>): String? {
        val n = type.nameWithScope
        if (source.unit.findAll(TypeDeclaration::class.java).any {
        it.nameAsString == n && it.parentNode.orElse(null) !== source.unit
    }) return null
        if (n.contains('.')) return n.takeIf { it in classes || it in knownRoots }
        // No incomplete wildcard-based hierarchy resolution. Explicit imports and unique local same-package declarations only.
        val found = source.unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == n }
        if (found.size == 1) return found.single().nameAsString
        if (found.isNotEmpty()) return null
        val local = qualify(source.pkg, n)
        if (classes.containsKey(local)) return local
        return if (n == "Object" && source.unit.imports.none { it.isAsterisk }) "java.lang.Object" else null
    }

    private fun contradictsLegacyConversion(arg: Expression, type: String): Boolean = when (arg) {
        is EnclosedExpr -> contradictsLegacyConversion(arg.inner, type)
        is NullLiteralExpr -> type != "java.util.Random"
        is BooleanLiteralExpr, is StringLiteralExpr -> true
        is IntegerLiteralExpr, is CharLiteralExpr -> type == "java.util.Random"
        is LongLiteralExpr, is DoubleLiteralExpr -> type != "double"
        is CastExpr -> arg.type.isPrimitiveType && when (type) {
            "java.util.Random" -> true
            "int" -> arg.type.asString() !in setOf("byte", "short", "char", "int")
            else -> arg.type.asString() == "boolean"
        }
        else -> false
    }

    private fun exactSyntax(arg: Expression, type: String): Boolean = when (arg) {
        is EnclosedExpr -> exactSyntax(arg.inner, type)
        is CastExpr -> arg.type.asString() == type
        is IntegerLiteralExpr -> type == "int"
        is DoubleLiteralExpr -> type == "double" && !arg.value.endsWith("f", ignoreCase = true)
        else -> false
    }

    private fun standalone(arg: Expression): Boolean = when (arg) {
        is EnclosedExpr -> standalone(arg.inner)
        is NameExpr, is FieldAccessExpr, is ArrayAccessExpr, is CastExpr, is NullLiteralExpr,
        is IntegerLiteralExpr, is LongLiteralExpr, is DoubleLiteralExpr, is CharLiteralExpr -> true
        is UnaryExpr -> arg.operator in numericUnary
        is BinaryExpr -> arg.operator in numericBinary
        // A direct generic invocation, method reference or conditional may be target-typed and cannot safely be recast here.
        else -> false
    }

    private fun qualify(pkg: String, name: String) = if (pkg.isEmpty()) name else "$pkg.$name"

    private fun change(file: Path, line: Int, before: String, after: String, description: String) =
        Change(file, line, description, before, after, Confidence.HIGH, "forge189-mathhelper-signature")

    private companion object {
        const val shortName = "MathHelper"
        const val oldOwner = "net.minecraft.util.MathHelper"
        const val newOwner = "net.minecraft.util.math.MathHelper"
        val ignored = setOf(".git", ".gradle", "build")
        val signatures = mapOf(
            "floor_double" to Spec("floor", "(D)I", 1, mapOf(0 to "double")),
            "ceiling_double_int" to Spec("ceil", "(D)I", 1, mapOf(0 to "double")),
            "sqrt_double" to Spec("sqrt", "(D)F", 1, mapOf(0 to "double")),
            "clamp_int" to Spec("clamp", "(III)I", 3, mapOf(0 to "int", 1 to "int", 2 to "int")),
            "getRandomIntegerInRange" to Spec("getInt", "(Ljava/util/Random;II)I", 3, mapOf(0 to "java.util.Random")),
            "sin" to Spec("sin", "(F)F", 1),
            "cos" to Spec("cos", "(F)F", 1)
        )
        // Exact platform API ancestor names, not project roots or namespaces. Their old MCP 1.8.9
        // inherited member surface has no field/member type named MathHelper.
        val knownRoots = setOf(
            "java.lang.Object",
            "net.minecraft.block.Block", "net.minecraft.client.gui.Gui", "net.minecraft.client.model.ModelBase",
            "net.minecraft.entity.IRangedAttackMob", "net.minecraft.entity.passive.EntityTameable",
            "net.minecraft.world.gen.feature.WorldGenerator", "net.minecraftforge.common.IExtendedEntityProperties"
        )
        val numericUnary = setOf(UnaryExpr.Operator.PLUS, UnaryExpr.Operator.MINUS, UnaryExpr.Operator.BITWISE_COMPLEMENT,
            UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
            UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)
        val numericBinary = setOf(BinaryExpr.Operator.PLUS, BinaryExpr.Operator.MINUS, BinaryExpr.Operator.MULTIPLY,
            BinaryExpr.Operator.DIVIDE, BinaryExpr.Operator.REMAINDER, BinaryExpr.Operator.LEFT_SHIFT,
            BinaryExpr.Operator.SIGNED_RIGHT_SHIFT, BinaryExpr.Operator.UNSIGNED_RIGHT_SHIFT,
            BinaryExpr.Operator.BINARY_AND, BinaryExpr.Operator.BINARY_OR, BinaryExpr.Operator.XOR)
    }
}
