package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.mapping.TargetMembers

/**
 * Forge's stock item/block registry wrappers return their stored root key. On the target that
 * key is the public, strongly typed Registries constant; Registry.key() has a wildcard return.
 * Apply only to the two proved stock owners, not custom registries or old callback methods.
 */
internal object LegacyBuiltinRegistryKey {
    const val RULE_ID = "struct-native-stock-registry-key"
    private const val FORGE = "net.minecraftforge.registries.ForgeRegistries"
    private const val BUILT_INS = "net.minecraft.core.registries.BuiltInRegistries"
    private const val REGISTRIES = "net.minecraft.core.registries.Registries"
    private const val REGISTRY = "net.minecraft.core.Registry"
    private const val DEFAULTED = "net.minecraft.core.DefaultedRegistry"
    private const val KEY = "net.minecraft.resources.ResourceKey"
    private val unicodeEscape = Regex("""\\u+[0-9a-fA-F]{4}""")
    private val spelling = Regex(
        """[A-Za-z_$][A-Za-z0-9_$]*(?:[ \t\r\n]*\.[ \t\r\n]*[A-Za-z_$][A-Za-z0-9_$]*)+[ \t\r\n]*\([ \t\r\n]*\)"""
    )
    private val rootOwners = setOf(FORGE, BUILT_INS, REGISTRIES, REGISTRY, DEFAULTED, KEY)
    private val safeBases = setOf("java.lang.Object", "java.lang.Record", "java.lang.Enum")
    private val fieldKinds = mapOf(
        FORGE to mapOf("ITEMS" to "ITEM", "BLOCKS" to "BLOCK"),
        BUILT_INS to mapOf("ITEM" to "ITEM", "BLOCK" to "BLOCK")
    )
    private data class Edit(val start: Int, val end: Int, val replacement: String)

    private fun targetProvesKey(field: String): Boolean {
        val kind = when (field) {
            "ITEM" -> "net/minecraft/world/item/Item"
            "BLOCK" -> "net/minecraft/world/level/block/Block"
            else -> return false
        }
        val keyDescriptor = "Lnet/minecraft/resources/ResourceKey;"
        val current = TargetMembers.inheritedMethod(REGISTRY, "key", "()$keyDescriptor")
        return TargetMembers.fieldDescriptor(BUILT_INS, field) == "Lnet/minecraft/core/DefaultedRegistry;" &&
            TargetMembers.fieldSignatures(BUILT_INS)[field] == "Lnet/minecraft/core/DefaultedRegistry<L$kind;>;" &&
            TargetMembers.fieldDescriptor(REGISTRIES, field) == keyDescriptor &&
            TargetMembers.fieldSignatures(REGISTRIES)[field] ==
                "Lnet/minecraft/resources/ResourceKey<Lnet/minecraft/core/Registry<L$kind;>;>;" &&
            current?.owner == REGISTRY && current.access == "public" &&
            !TargetMembers.hasMethod(REGISTRY, "getRegistryKey") &&
            !TargetMembers.hasMethod(DEFAULTED, "getRegistryKey")
    }

    fun migrate(source: String, declarations: ProjectSourceDeclarations = ProjectSourceDeclarations.EMPTY): String {
        if (!source.contains("getRegistryKey") || !source.contains("Registries") || unicodeEscape.containsMatchIn(source)) return source
        val parser = JavaParser(ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
            .setPreprocessUnicodeEscapes(false).setTabSize(1))
        val parsed = parser.parse(source)
        val unit = parsed.result.orElse(null) ?: return source
        if (!parsed.isSuccessful) return source

        // Don't let receiver or new fully qualified expression bind to an unknown imported value
        // or type. This refusal is local to this rule and leaves other route passes intact.
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val projectRoots = if (pkg.isEmpty()) "net" else "$pkg.net"
        if (unit.imports.any { it.isStatic || it.isAsterisk || it.name.identifier == "net" } ||
            (rootOwners + projectRoots).any(declarations::declares)) return source

        val names = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString } +
            unit.findAll(EnumConstantDeclaration::class.java).map { it.nameAsString } +
            unit.findAll(TypePatternExpr::class.java).map { it.nameAsString }
        val semantics = ExactJavaSemantics(unit)
        if ("net" in names || semantics.hasValueDeclaration("net")) return source

        val lineStarts = buildList {
            add(0)
            source.forEachIndexed { i, c ->
                if (c == '\n' || c == '\r' && source.getOrNull(i + 1) != '\n') add(i + 1)
            }
        }
        fun offset(pos: Position): Int? {
            val first = lineStarts.getOrNull(pos.line - 1) ?: return null
            val end = lineStarts.getOrNull(pos.line) ?: source.length
            return (first + pos.column - 1).takeIf { it in first until end }
        }

        fun closedScope(call: MethodCallExpr, simple: String): Boolean {
            val ancestors = generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }.toList()
            val owner = ancestors.filterIsInstance<TypeDeclaration<*>>().singleOrNull() ?: return false
            if (ancestors.any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) return false
            val queue = ArrayDeque(declarations.supertypes(owner) ?: return false)
            val visited = mutableSetOf<String>()
            while (queue.isNotEmpty()) {
                val type = queue.removeFirst()
                if (!visited.add(type)) continue
                val known = declarations.type(type)
                if (known == null) {
                    if (type !in safeBases) return false
                } else {
                    val bound = setOf(simple, "net")
                    if (known.members.any {
                            it is FieldDeclaration && it.variables.any { value -> value.nameAsString in bound } ||
                                it is TypeDeclaration<*> && it.nameAsString in bound
                        }) return false
                    queue.addAll(declarations.supertypes(known) ?: return false)
                }
            }
            return true
        }

        val edits = mutableListOf<Edit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getRegistryKey" || call.arguments.isNotEmpty() || call.typeArguments.isPresent) continue
            // A method invocation can be a statement expression but a field access cannot.
            // JavaParser places a directly expression-bodied lambda in an ExpressionStmt.
            val parent = call.parentNode.orElse(null)
            if (parent is ExpressionStmt && parent.expression === call ||
                parent is ForStmt && (parent.initialization.any { it === call } || parent.update.any { it === call }) ||
                parent is LambdaExpr && parent.expressionBody.orElse(null) === call) continue
            val field = call.scope.orElse(null) as? FieldAccessExpr ?: continue
            val owner = fieldKinds.keys.singleOrNull { name ->
                val simple = name.substringAfterLast('.')
                if (simple in names || semantics.hasValueDeclaration(simple)) return@singleOrNull false
                val scope = field.scope.toString()
                if (scope == name) return@singleOrNull true
                scope == simple && unit.imports.singleOrNull {
                    !it.isStatic && !it.isAsterisk && it.name.identifier == simple
                }?.nameAsString == name
            } ?: continue
            val key = fieldKinds.getValue(owner)[field.nameAsString] ?: continue
            if (!targetProvesKey(key) || !closedScope(call, owner.substringAfterLast('.'))) continue
            val range = call.range.orElse(null) ?: continue
            val begin = offset(range.begin) ?: continue
            val end = (offset(range.end) ?: continue) + 1
            // Preserve comment/trivia wholesale if present within the replaced expression.
            if (begin >= end || !spelling.matches(source.substring(begin, end))) continue
            edits += Edit(begin, end, "$REGISTRIES.$key")
        }
        val ordered = edits.sortedBy { it.start }
        if (ordered.isEmpty() || ordered.zipWithNext().any { (left, right) -> left.end > right.start }) return source
        var result = source
        ordered.asReversed().forEach { result = result.replaceRange(it.start, it.end, it.replacement) }
        return if (parser.parse(result).isSuccessful) result else source
    }
}
