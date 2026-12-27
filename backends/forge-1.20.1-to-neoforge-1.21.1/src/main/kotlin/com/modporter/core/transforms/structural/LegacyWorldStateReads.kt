package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.TypeParameter

/** Only direct method parameters can supply the owner. Never infer it from a local spelling. */
internal object LegacyWorldStateReads {
    private const val BLOCK_EVENT = "net.neoforged.neoforge.event.level.BlockEvent"
    private const val SNAPSHOT = "net.neoforged.neoforge.common.util.BlockSnapshot"
    private val levels = setOf("net.minecraft.world.level.Level", "net.minecraft.server.level.ServerLevel")
    private val placements = setOf("$BLOCK_EVENT.EntityPlaceEvent", "$BLOCK_EVENT.EntityMultiPlaceEvent")

    fun migrate(source: String): String {
        if ("dimensionTypeId" !in source && "getReplacedBlock" !in source) return source
        if ("\\u" in source || '\r' in source.replace("\r\n", "")) return source
        val parsed = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
            .parse(source)
        if (!parsed.isSuccessful) return source
        val unit = parsed.result.get()
        val starts = buildList { add(0); source.forEachIndexed { i, ch -> if (ch == '\n') add(i + 1) } }
        val edits = mutableListOf<Pair<IntRange, String>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (!call.plainGetter()) continue
            val receiver = call.scope.orElse(null)
            val replacement = when (call.nameAsString) {
                "dimensionTypeId" -> {
                    if (receiver !is NameExpr || parameterType(unit, receiver) !in levels) continue
                    // Level used the registration's key, not the world's dimension() key.
                    "dimensionTypeRegistration().unwrapKey().orElseThrow"
                }
                "getReplacedBlock" -> {
                    when (receiver) {
                        is NameExpr -> if (parameterType(unit, receiver) != SNAPSHOT) continue
                        is MethodCallExpr -> {
                            if (receiver.nameAsString != "getBlockSnapshot" || !receiver.plainGetter()) continue
                            val event = receiver.scope.orElse(null) as? NameExpr ?: continue
                            if (parameterType(unit, event) !in placements) continue
                        }
                        else -> continue
                    }
                    // The snapshot stores the state before placement. getCurrentState reads the live world.
                    "getState"
                }
                else -> continue
            }
            val pos = call.name.begin.get()
            val start = starts[pos.line - 1] + pos.column - 1
            require(source.startsWith(call.nameAsString, start)) { "Unstable world getter source position" }
            edits += (start until start + call.nameAsString.length) to replacement
        }
        return edits.sortedByDescending { it.first.first }.fold(source) { text, (span, name) ->
            text.replaceRange(span, name)
        }
    }

    private fun MethodCallExpr.plainGetter() = arguments.isEmpty() && typeArguments.isEmpty

    private fun parameterType(unit: CompilationUnit, name: NameExpr): String? {
        val method = name.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        // Nested classes may introduce inherited members that hide an enclosing parameter or import.
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (owner.parentNode.orElse(null) !== unit || owner.extendedTypes.isNotEmpty() ||
            owner.implementedTypes.isNotEmpty() ||
            name.findAncestor(ObjectCreationExpr::class.java).filter { it.anonymousClassBody.isPresent }.isPresent ||
            name.findAncestor(TypeDeclaration::class.java).orElse(null) !== owner
        ) return null
        val param = method.parameters.singleOrNull { it.nameAsString == name.nameAsString } ?: return null
        if (param.isVarArgs || !param.type.isClassOrInterfaceType) return null
        val type = param.type.asClassOrInterfaceType()
        if (type.typeArguments.isPresent) return null
        val root = type.nameWithScope.substringBefore('.')
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == root } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString == root }
        ) return null
        val imports = unit.imports.filter { !it.isAsterisk && it.name.identifier == root }
        if (root == "net" && imports.isEmpty() && unit.imports.none { it.isAsterisk }) return type.nameWithScope
        val imported = imports.singleOrNull()?.takeUnless { it.isStatic } ?: return null
        return imported.nameAsString + type.nameWithScope.removePrefix(root)
    }
}
