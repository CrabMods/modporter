package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.mapping.TargetMembers

/** The stock iron golem's enum moved. Preserve the inherited getter and stock constants. */
internal object NativeGolemCrackinessLevel {
    const val RULE_ID = "struct-native-iron-golem-crackiness-level"
    const val OLD_OWNER = "net.minecraft.world.entity.animal.IronGolem"
    const val TARGET_OWNER = "net.minecraft.world.entity.Crackiness"
    private const val OLD_TYPE = "$OLD_OWNER.Crackiness"
    private const val TARGET_TYPE = "$TARGET_OWNER.Level"
    private const val DESCRIPTOR = "Lnet/minecraft/world/entity/Crackiness\$Level;"
    private const val TARGET_BINARY = "net.minecraft.world.entity.Crackiness\$Level"
    // Exact stock, unpatched scopes in both route endpoints. Open custom inheritance is refused.
    const val STOCK_RENDER_LAYER = "net.minecraft.client.renderer.entity.layers.RenderLayer"
    private val levels = setOf("NONE", "LOW", "MEDIUM", "HIGH")
    private val unicodeEscape = Regex("""\\u+[0-9a-fA-F]{4}""")
    private data class Span(val start: Int, val end: Int)

    fun migrate(source: String, projectShadowsPlatform: () -> Boolean = { false }): String {
        if (!source.contains("Crackiness") || !source.contains("IronGolem") ||
            unicodeEscape.containsMatchIn(source) || projectShadowsPlatform()) return source
        if (TargetMembers.hasClass(OLD_OWNER + "\$Crackiness") ||
            !TargetMembers.inheritsFrom(TARGET_BINARY, "java.lang.Enum") ||
            levels.any { TargetMembers.fieldDescriptor(TARGET_BINARY, it) != DESCRIPTOR } ||
            TargetMembers.inheritedMethod(OLD_OWNER, "getCrackiness", "()$DESCRIPTOR")?.let {
                it.owner == OLD_OWNER && it.access == "public"
            } != true) return source

        val parser = JavaParser(ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
            .setPreprocessUnicodeEscapes(false)
            .setTabSize(1))
        val parsed = parser.parse(source)
        if (!parsed.isSuccessful) return source
        val cu = parsed.result.orElse(null) ?: return source
        val typing = ExactJavaSemantics(cu)
        val typeParams = cu.findAll(TypeParameter::class.java).map { it.nameAsString }.toSet()
        // Do not mix import and owner rewrites; obsolete direct/static nested imports stay for review.
        if (cu.imports.any {
                it.nameAsString == OLD_TYPE || it.nameAsString.startsWith("$OLD_TYPE.") ||
                    it.isStatic && it.isAsterisk && it.nameAsString == OLD_OWNER
            }) return source
        val packageRoot = "net"
        if (typing.hasDeclaredType(packageRoot) || typing.hasValueDeclaration(packageRoot) ||
            packageRoot in typeParams || cu.imports.any { !it.isAsterisk && it.name.identifier == packageRoot }) return source
        val exactIronImport = typing.hasExactImport(OLD_OWNER) &&
            cu.imports.count { !it.isStatic && !it.isAsterisk && it.name.identifier == "IronGolem" } == 1 &&
            !typing.hasDeclaredType("IronGolem") && "IronGolem" !in typeParams

        fun scopeClosed(site: Node): Boolean = generateSequence(site.parentNode.orElse(null)) {
            it.parentNode.orElse(null)
        }.none { ancestor ->
            when (ancestor) {
                is ClassOrInterfaceDeclaration -> ancestor.implementedTypes.isNotEmpty() ||
                    ancestor.extendedTypes.any { base ->
                        val name = base.nameWithScope
                        !(name == STOCK_RENDER_LAYER || name == "RenderLayer" &&
                            typing.hasExactImport(STOCK_RENDER_LAYER) &&
                            cu.imports.count { !it.isStatic && !it.isAsterisk && it.name.identifier == "RenderLayer" } == 1 &&
                            !typing.hasDeclaredType("RenderLayer") && "RenderLayer" !in typeParams)
                    }
                is EnumDeclaration -> ancestor.implementedTypes.isNotEmpty()
                is RecordDeclaration -> ancestor.implementedTypes.isNotEmpty()
                is ObjectCreationExpr -> ancestor.anonymousClassBody.isPresent
                else -> false
            }
        }
        val starts = buildList {
            add(0)
            source.forEachIndexed { i, ch ->
                if (ch == '\n' || ch == '\r' && source.getOrNull(i + 1) != '\n') add(i + 1)
            }
        }
        fun offset(position: Position): Int? {
            val begin = starts.getOrNull(position.line - 1) ?: return null
            val end = starts.getOrNull(position.line) ?: source.length
            return (begin + position.column - 1).takeIf { it in begin until end }
        }
        val edits = linkedSetOf<Span>()
        fun add(node: Node, spelled: String): Boolean {
            if (!scopeClosed(node)) return false
            val r = node.range.orElse(null) ?: return false
            val start = offset(r.begin) ?: return false
            val end = (offset(r.end) ?: return false) + 1
            if (source.substring(start, end) != spelled) return false
            edits += Span(start, end)
            return true
        }
        fun matches(spelled: String): Boolean = spelled == OLD_TYPE ||
            spelled == "IronGolem.Crackiness" && exactIronImport

        for (type in cu.findAll(ClassOrInterfaceType::class.java)) {
            val spelled = type.nameWithScope
            if (!matches(spelled)) continue
            val parent = type.parentNode.orElse(null)
            val validPosition = when (parent) {
                is VariableDeclarator -> parent.type === type
                is ClassOrInterfaceType -> parent.typeArguments.map { args -> args.any { it === type } }.orElse(false)
                else -> false
            }
            if (!validPosition || type.annotations.isNotEmpty() || type.typeArguments.isPresent) return source
            if (!add(type, spelled)) return source
        }
        for (field in cu.findAll(FieldAccessExpr::class.java)) {
            val spelled = field.toString()
            if (!matches(spelled)) continue
            if (spelled.startsWith("IronGolem.") && typing.hasValueDeclaration("IronGolem")) return source
            val parent = field.parentNode.orElse(null)
            val supported = parent is FieldAccessExpr && parent.scope === field && parent.nameAsString in levels
            if (!supported || !add(field, spelled)) return source
        }
        if (edits.isEmpty()) return source
        val result = StringBuilder(source)
        var previous = source.length
        for (edit in edits.sortedByDescending { it.start }) {
            if (edit.end > previous) return source
            result.replace(edit.start, edit.end, TARGET_TYPE)
            previous = edit.start
        }
        val output = result.toString()
        return if (parser.parse(output).isSuccessful) output else source
    }
}
