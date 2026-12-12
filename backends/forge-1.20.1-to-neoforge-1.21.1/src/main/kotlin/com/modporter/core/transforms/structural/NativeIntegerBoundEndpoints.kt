package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.mapping.TargetMembers

/**
 * Vanilla MinMaxBounds.Ints changed its boxed nullable endpoints to Optional<Integer>.
 * Preserve the legacy nullable value in each expression, not the surrounding comparison.
 */
internal object NativeIntegerBoundEndpoints {
    const val RULE_ID = "struct-native-integer-bound-endpoints"
    const val OUTER = "net.minecraft.advancements.critereon.MinMaxBounds"
    const val SOURCE_OWNER = "$OUTER.Ints"
    fun platformShimsPresent(declarations: ProjectSourceDeclarations): Boolean =
        declarations.declares(OUTER) || declarations.declares(SOURCE_OWNER)
    private const val BINARY_OWNER = "$OUTER\$Ints"
    private const val OPTIONAL = "()Ljava/util/Optional;"
    private const val BOXED_INT_OPTIONAL = "()Ljava/util/Optional<Ljava/lang/Integer;>;"
    private val calls = mapOf("getMin" to "min", "getMax" to "max")
    private val javaEscape = Regex("""\\u+[0-9a-fA-F]{4}""")
    private data class Edit(val from: Int, val until: Int, val replacement: String)

    fun migrate(source: String, platformShadowed: () -> Boolean = { false }): String {
        if (calls.keys.none(source::contains) || javaEscape.containsMatchIn(source) || platformShadowed()) return source
        if (calls.any { (old,new) ->
            val method=TargetMembers.inheritedMethod(BINARY_OWNER,new,OPTIONAL)
            method?.owner != BINARY_OWNER || method.access != "public" || method.signature != BOXED_INT_OPTIONAL ||
                TargetMembers.declaresInHierarchy(BINARY_OWNER,old,0)
        }) return source
        val parser=JavaParser(ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
            .setPreprocessUnicodeEscapes(false)
            .setTabSize(1))
        val parsed=parser.parse(source)
        if (!parsed.isSuccessful) return source
        val unit=parsed.result.orElse(null) ?: return source
        val semantics=ExactJavaSemantics(unit)
        val declared=unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString }
        fun exactImport(simple: String, fqn: String): Boolean {
            val relevant=unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == simple }
            return relevant.singleOrNull()?.nameAsString == fqn
        }
        fun exactType(type: ClassOrInterfaceType): Boolean {
            if (type.typeArguments.isPresent) return false
            return when(type.nameWithScope) {
                SOURCE_OWNER -> "net" !in declared
                "MinMaxBounds.Ints" -> "MinMaxBounds" !in declared && exactImport("MinMaxBounds",OUTER)
                "Ints" -> "Ints" !in declared && exactImport("Ints",SOURCE_OWNER)
                else -> false
            }
        }
        fun enclosingNamedClass(node: Node): ClassOrInterfaceDeclaration? =
            generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                .filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull()

        fun exactLocal(scope: Expression, site: MethodCallExpr): Boolean {
            if (scope is EnclosedExpr) return exactLocal(scope.inner,site)
            val name=scope as? NameExpr ?: return false
            val declaration=semantics.declarationOf(name) ?: return false
            val type=when(declaration) {
                is Parameter -> declaration.type
                is VariableDeclarator -> {
                    val field=declaration.parentNode.orElse(null) as? FieldDeclaration
                    // Own private fields only. In an inner/anonymous class an inherited field
                    // can otherwise shadow the outer field that the lexical helper recovers.
                    if (field != null &&
                        (!field.isPrivate || field.parentNode.orElse(null) !== enclosingNamedClass(site) ||
                            generateSequence(site.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                                .takeWhile { it !== field.parentNode.orElse(null) }
                                .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent })) return false
                    declaration.type
                }
                else -> return false
            } as? ClassOrInterfaceType ?: return false
            return exactType(type)
        }
        val starts=buildList {
            add(0)
            source.forEachIndexed { index,c ->
                if (c == '\n' || c == '\r' && source.getOrNull(index+1) != '\n') add(index+1)
            }
        }
        fun offset(pos: Position): Int? {
            val begin=starts.getOrNull(pos.line-1) ?: return null
            val end=starts.getOrNull(pos.line) ?: source.length
            return (begin+pos.column-1).takeIf { it in begin until end }
        }
        val edits=mutableListOf<Edit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val next=calls[call.nameAsString] ?: continue
            if (call.arguments.isNotEmpty() || call.typeArguments.isPresent) continue
            if (!exactLocal(call.scope.orElse(null) ?: continue,call)) continue
            val nameRange=call.name.range.orElse(null) ?: continue
            val callRange=call.range.orElse(null) ?: continue
            val nameStart=offset(nameRange.begin) ?: continue
            val nameEnd=(offset(nameRange.end) ?: continue)+1
            val end=(offset(callRange.end) ?: continue)+1
            if (nameStart >= nameEnd || nameEnd >= end || source.substring(nameStart,nameEnd) != call.nameAsString ||
                source[end-1] != ')') continue
            edits += Edit(nameStart,nameEnd,next)
            edits += Edit(end,end,".orElse(null)")
        }
        if (edits.isEmpty()) return source
        val ordered=edits.sortedWith(compareBy(Edit::from, Edit::until))
        if (ordered.zipWithNext().any { (a,b) -> a.until > b.from || a.from == b.from }) return source
        var result=source
        ordered.asReversed().forEach { result=result.replaceRange(it.from,it.until,it.replacement) }
        return if (parser.parse(result).isSuccessful) result else source
    }
}
