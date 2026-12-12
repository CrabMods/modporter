package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.mapping.LegacyMembers
import com.modporter.mapping.SrgMemberNames
import com.modporter.mapping.TargetMembers

/**
 * Unwrap already bound vanilla attribute constants only for the raw key slot of a fresh,
 * explicitly typed ImmutableMap builder. Do not change the map/public type or holder APIs.
 */
internal object LegacyRawAttributeMapKeys {
    const val RULE_ID = "struct-native-raw-attribute-map-key"
    private const val ATTRIBUTE = "net.minecraft.world.entity.ai.attributes.Attribute"
    private const val ATTRIBUTES = "net.minecraft.world.entity.ai.attributes.Attributes"
    private const val HOLDER = "net.minecraft.core.Holder"
    private const val IMMUTABLE_MAP = "com.google.common.collect.ImmutableMap"
    private val sourceFields = mapOf(
        "MAX_HEALTH" to "f_22276_", "KNOCKBACK_RESISTANCE" to "f_22278_",
        "MOVEMENT_SPEED" to "f_22279_", "ATTACK_DAMAGE" to "f_22281_",
        "ATTACK_KNOCKBACK" to "f_22282_", "ARMOR" to "f_22284_"
    )
    private val pureName = Regex("""[A-Za-z_$][A-Za-z0-9_$]*(?:[ \t\r\n]*\.[ \t\r\n]*[A-Za-z_$][A-Za-z0-9_$]*)+""")
    private val unicodeEscape = Regex("""\\u+[0-9a-fA-F]{4}""")
    private val implicitBase = setOf("java.lang.Object", "java.lang.Record", "java.lang.Enum")

    private fun sameStockValue(field: String): Boolean {
        val oldField = sourceFields[field] ?: return false
        val attribute = "Lnet/minecraft/world/entity/ai/attributes/Attribute;"
        val holder = "Lnet/minecraft/core/Holder;"
        val value = TargetMembers.inheritedMethod(HOLDER, "value", "()Ljava/lang/Object;")
        return SrgMemberNames.field(ATTRIBUTES, oldField) == field &&
            LegacyMembers.declaresMethod(ATTRIBUTES, "register", "(Ljava/lang/String;$attribute)$attribute") &&
            TargetMembers.fieldDescriptor(ATTRIBUTES, field) == holder &&
            TargetMembers.fieldSignatures(ATTRIBUTES)[field] ==
                "Lnet/minecraft/core/Holder<Lnet/minecraft/world/entity/ai/attributes/Attribute;>;" &&
            TargetMembers.methodDescriptors(ATTRIBUTES, "register").contains("(Ljava/lang/String;$attribute)$holder") &&
            value?.owner == HOLDER && value.access == "public" && value.signature == "()TT;"
    }

    fun migrate(source: String, declarations: ProjectSourceDeclarations = ProjectSourceDeclarations.EMPTY): String {
        if (!source.contains("ImmutableMap") || !source.contains("Attributes") || unicodeEscape.containsMatchIn(source)) return source
        val parser = JavaParser(ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
            .setPreprocessUnicodeEscapes(false).setTabSize(1))
        val parse = parser.parse(source)
        val unit = parse.result.orElse(null) ?: return source
        if (!parse.isSuccessful || unit.imports.any { it.isStatic || it.isAsterisk }) return source

        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        fun inPackage(name: String) = if (pkg.isEmpty()) name else "$pkg.$name"
        val shadowRoots = setOf("net", "com")
        if ((shadowRoots.map(::inPackage) + listOf(ATTRIBUTE, ATTRIBUTES, HOLDER, IMMUTABLE_MAP))
                .any(declarations::declares) ||
            unit.imports.any { it.name.identifier in shadowRoots }) return source

        val semantics = ExactJavaSemantics(unit)
        val names = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString } +
            unit.findAll(EnumConstantDeclaration::class.java).map { it.nameAsString } +
            unit.findAll(TypePatternExpr::class.java).map { it.nameAsString }
        if (shadowRoots.any { it in names || semantics.hasValueDeclaration(it) }) return source

        fun ownerMatches(raw: String, qualified: String, canBeValue: Boolean): Boolean {
            val simple = qualified.substringAfterLast('.')
            if (raw == qualified) return true
            if (raw != simple || simple in names || canBeValue && semantics.hasValueDeclaration(simple)) return false
            return unit.imports.singleOrNull { it.name.identifier == simple }?.nameAsString == qualified
        }

        fun closedScope(site: MethodCallExpr, used: Set<String>): Boolean {
            val ancestors = generateSequence(site.parentNode.orElse(null)) { it.parentNode.orElse(null) }.toList()
            if (ancestors.any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) return false
            val owner = ancestors.filterIsInstance<TypeDeclaration<*>>().singleOrNull() ?: return false
            val queue = ArrayDeque(declarations.supertypes(owner) ?: return false)
            val visited = mutableSetOf<String>()
            while (queue.isNotEmpty()) {
                val type = queue.removeFirst()
                if (!visited.add(type)) continue
                val actual = declarations.type(type)
                if (actual == null) {
                    if (type !in implicitBase) return false
                } else {
                    if (actual.members.any {
                            it is FieldDeclaration && it.variables.any { f -> f.nameAsString in used } ||
                                it is TypeDeclaration<*> && it.nameAsString in used
                        }) return false
                    queue.addAll(declarations.supertypes(actual) ?: return false)
                }
            }
            return true
        }

        val starts = buildList {
            add(0)
            source.forEachIndexed { i, c ->
                if (c == '\n' || c == '\r' && source.getOrNull(i + 1) != '\n') add(i + 1)
            }
        }
        fun offset(p: Position): Int? {
            val begin = starts.getOrNull(p.line - 1) ?: return null
            val end = starts.getOrNull(p.line) ?: source.length
            return (begin + p.column - 1).takeIf { it in begin until end }
        }

        val offsets = mutableSetOf<Int>()
        for (terminal in unit.findAll(MethodCallExpr::class.java)) {
            if (terminal.nameAsString != "build" || terminal.arguments.isNotEmpty() || terminal.typeArguments.isPresent) continue
            var step = terminal.scope.orElse(null) as? MethodCallExpr ?: continue
            val puts = mutableListOf<MethodCallExpr>()
            while (step.nameAsString == "put" && step.arguments.size == 2 && step.typeArguments.isEmpty) {
                puts += step
                step = step.scope.orElse(null) as? MethodCallExpr ?: break
            }
            if (puts.isEmpty() || step.nameAsString != "builder" || step.arguments.isNotEmpty()) continue
            val factoryScope = step.scope.orElse(null)?.toString() ?: continue
            val keyType = step.typeArguments.orElse(null)?.takeIf { it.size == 2 }?.firstOrNull()
                    as? ClassOrInterfaceType ?: continue
            if (keyType.typeArguments.isPresent || !ownerMatches(keyType.nameWithScope, ATTRIBUTE, false) ||
                !ownerMatches(factoryScope, IMMUTABLE_MAP, true)) continue

            for (put in puts) {
                val field = put.arguments[0] as? FieldAccessExpr ?: continue
                val fieldOwner = field.scope.toString()
                if (!ownerMatches(fieldOwner, ATTRIBUTES, true) || !sameStockValue(field.nameAsString)) continue
                val used = shadowRoots + listOf(factoryScope, fieldOwner, keyType.nameWithScope).filterNot { "." in it }
                if (!closedScope(put, used)) continue
                val range = field.range.orElse(null) ?: continue
                val begin = offset(range.begin) ?: continue
                val after = (offset(range.end) ?: continue) + 1
                if (!pureName.matches(source.substring(begin, after))) continue
                offsets += after
            }
        }
        if (offsets.isEmpty()) return source
        var result = source
        for (end in offsets.sortedDescending()) result = result.replaceRange(end, end, ".value()")
        return if (parser.parse(result).isSuccessful) result else source
    }
}
