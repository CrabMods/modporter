package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Preserves distinct runtime Java enum types when a 1.21.1 vanilla enum collapsed into a shared 26.1.2 primary type
 * and two `@Annotation(Foo.class)` declarations in the project would otherwise collide on that shared 26.1.2 class.
 */
internal class Neo2612CollapsedEnumAnnotations(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val types: TypeSolver
) {
    private data class PairSpec(
        val collapsed: String,
        val primary: String,
        val template: String,
        val subPkg: String,
        val allowedMethods: Set<String>,
        val methodRenames: Map<String, String>,
        val enumConstants: Set<String>
    ) {
        val collapsedSimple: String = collapsed.substringAfterLast('.')
    }

    private data class AnnotationClassRef(
        val decl: TypeDeclaration<*>,
        val annotationKey: Pair<String, String>,
        val targetFqn: String
    )

    private val claims = IdentityHashMap<TypeDeclaration<*>, PairSpec>()
    private val usedPairs = LinkedHashSet<PairSpec>()

    init {
        analyzeCollisions()
    }

    private fun helperFqn(spec: PairSpec): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "Collapsed enum annotation transport needs a mod id or Gradle project name"
        }
        return "com.modporter.generated.$owner.v2612.${spec.subPkg}.${spec.template}"
    }

    private fun analyzeCollisions() {
        val refs = mutableListOf<AnnotationClassRef>()
        for (unit in units) {
            for (decl in unit.findAll(TypeDeclaration::class.java)) {
                for (ann in decl.annotations) {
                    val annName = runCatching { ann.resolve().qualifiedName }.getOrNull() ?: ann.nameAsString
                    val memberExprs: List<Pair<String, Expression>> = when (ann) {
                        is SingleMemberAnnotationExpr -> listOf("value" to ann.memberValue)
                        is NormalAnnotationExpr -> ann.pairs.map { it.nameAsString to it.value }
                        else -> emptyList()
                    }
                    for ((memberName, valueExpr) in memberExprs) {
                        for (classExpr in valueExpr.findAll(ClassExpr::class.java)) {
                            val targetFqn = resolveTypeFqn(classExpr.type) ?: continue
                            if (PAIRS.any { it.primary == targetFqn || it.collapsed == targetFqn }) {
                                refs += AnnotationClassRef(decl, annName to memberName, targetFqn)
                            }
                        }
                    }
                }
            }
        }

        for (spec in PAIRS) {
            val withPrimary = refs.filter { it.targetFqn == spec.primary }.mapTo(HashSet()) { it.annotationKey }
            val withCollapsed = refs.filter { it.targetFqn == spec.collapsed }.mapTo(HashSet()) { it.annotationKey }
            val collidingKeys = withPrimary intersect withCollapsed
            if (collidingKeys.isEmpty()) continue
            for (ref in refs) {
                if (ref.targetFqn == spec.collapsed && ref.annotationKey in collidingKeys) {
                    claims[ref.decl] = spec
                    validateClaim(ref.decl, spec)
                }
            }
        }
    }

    private fun validateClaim(decl: TypeDeclaration<*>, spec: PairSpec) {
        for (call in decl.findAll(MethodCallExpr::class.java)) {
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
            val declaring = resolved?.let { runCatching { it.declaringType().qualifiedName }.getOrNull() }
            val scopeFqn = call.scope.orElse(null)?.let(::resolveExprTypeOrStaticType)
            if (declaring != spec.collapsed && scopeFqn != spec.collapsed) continue
            val name = call.nameAsString
            val mapped = spec.methodRenames[name] ?: name
            require(mapped in spec.allowedMethods) {
                "Unsupported method call on collapsed enum ${spec.collapsed} inside ${decl.nameAsString}: $call"
            }
        }
        for (fa in decl.findAll(FieldAccessExpr::class.java)) {
            if (fa.toString() == spec.collapsed) continue
            val parent = fa.parentNode.orElse(null)
            if (parent is MethodCallExpr && parent.scope.orElse(null) === fa) continue
            val scopeType = resolveExprTypeOrStaticType(fa.scope)
            if (scopeType == spec.collapsed && fa.nameAsString != "class") {
                require(fa.nameAsString in spec.enumConstants) {
                    "Unsupported enum constant on ${spec.collapsed} inside ${decl.nameAsString}: $fa"
                }
            }
        }
    }

    private fun resolveTypeFqn(type: com.github.javaparser.ast.type.Type): String? =
        runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()

    private fun resolveExprTypeOrStaticType(expr: Expression): String? {
        runCatching { Neo2612Resolution.type(expr, types).asReferenceType().qualifiedName }.getOrNull()?.let { return it }
        return when (expr) {
            is NameExpr -> runCatching {
                val ctx = JavaParserFactory.getContext(expr, types)
                val sym = ctx.solveType(expr.nameAsString)
                if (sym.isSolved && sym.correspondingDeclaration.isReferenceType) {
                    sym.correspondingDeclaration.asReferenceType().qualifiedName
                } else null
            }.getOrNull()
            is FieldAccessExpr -> runCatching {
                val ctx = JavaParserFactory.getContext(expr, types)
                val sym = ctx.solveType(expr.toString())
                if (sym.isSolved && sym.correspondingDeclaration.isReferenceType) {
                    sym.correspondingDeclaration.asReferenceType().qualifiedName
                } else null
            }.getOrNull()
            else -> null
        }
    }

    private fun claimingPair(node: Node): PairSpec? {
        var cur: Node? = node
        while (cur != null) {
            if (cur is TypeDeclaration<*>) {
                val spec = claims[cur]
                if (spec != null) return spec
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    /** True when [node] lies inside a claimed declaration for its collapsed type and references that collapsed type. */
    fun ownsNode(node: Node): Boolean {
        val spec = claimingPair(node) ?: return false
        return when (node) {
            is ClassOrInterfaceType -> node.nameAsString == spec.collapsedSimple && resolveTypeFqn(node) == spec.collapsed
            is NameExpr -> {
                if (node.nameAsString != spec.collapsedSimple) return false
                val scope = JavaParserFactory.getContext(node, types)
                !scope.solveSymbol(node.nameAsString).isSolved && resolveExprTypeOrStaticType(node) == spec.collapsed
            }
            is FieldAccessExpr -> node.toString() == spec.collapsed && resolveExprTypeOrStaticType(node) == spec.collapsed
            else -> false
        }
    }

    /** True when [node] lies inside a claimed `ItemInteractionResult` type declaration and should be skipped by InteractionResult rules. */
    fun ownsInteractionType(node: Node): Boolean = claimingPair(node) === ITEM_INTERACTION_PAIR

    /** True when an import of a collapsed type belongs exclusively to claimed declarations in [unit]. */
    fun ownsImport(unit: CompilationUnit, imp: ImportDeclaration): Boolean {
        if (imp.isStatic || imp.isAsterisk) return false
        val spec = PAIRS.firstOrNull { it.collapsed == imp.nameAsString } ?: return false
        val unitDecls = unit.findAll(TypeDeclaration::class.java).filter { claims[it] === spec }
        if (unitDecls.isEmpty()) return false
        val hasExternalTypeUse = unit.findAll(ClassOrInterfaceType::class.java).any { t ->
            claimingPair(t) !== spec && t.nameAsString == spec.collapsedSimple && resolveTypeFqn(t) == spec.collapsed
        }
        val hasExternalExprUse = unit.findAll(NameExpr::class.java).any { n ->
            claimingPair(n) !== spec && n.nameAsString == spec.collapsedSimple &&
                !JavaParserFactory.getContext(n, types).solveSymbol(n.nameAsString).isSolved &&
                resolveExprTypeOrStaticType(n) == spec.collapsed
        }
        return !hasExternalTypeUse && !hasExternalExprUse
    }

    fun plan(unit: CompilationUnit, reprintExpressions: MutableList<Expression>): List<() -> Unit> {
        if (claims.isEmpty()) return emptyList()
        val decls = unit.findAll(TypeDeclaration::class.java).filter { it in claims }
        if (decls.isEmpty()) return emptyList()

        val actions = mutableListOf<() -> Unit>()
        for (decl in decls) {
            val spec = claims.getValue(decl)
            usedPairs += spec
            val helper = helperFqn(spec)

            for (call in decl.findAll(MethodCallExpr::class.java)) {
                val renameTo = spec.methodRenames[call.nameAsString] ?: continue
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                val declaring = resolved?.let { runCatching { it.declaringType().qualifiedName }.getOrNull() }
                val scopeFqn = call.scope.orElse(null)?.let(::resolveExprTypeOrStaticType)
                if (declaring == spec.collapsed || scopeFqn == spec.collapsed) {
                    actions += { call.setName(renameTo); Unit }
                }
            }

            for (t in decl.findAll(ClassOrInterfaceType::class.java)) {
                if (t.nameAsString != spec.collapsedSimple || resolveTypeFqn(t) != spec.collapsed) continue
                t.findAncestor(ClassExpr::class.java).orElse(null)?.let { ce ->
                    if (ce.type.findAll(ClassOrInterfaceType::class.java).any { it === t }) {
                        reprintExpressions += ce
                    }
                }
                actions += {
                    check(t.replace(StaticJavaParser.parseClassOrInterfaceType(helper))) {
                        "Cannot replace collapsed enum type $t"
                    }
                }
            }

            for (fa in decl.findAll(FieldAccessExpr::class.java)) {
                if (fa.toString() != spec.collapsed || resolveExprTypeOrStaticType(fa) != spec.collapsed) continue
                actions += {
                    check(fa.replace(StaticJavaParser.parseExpression(helper))) {
                        "Cannot replace qualified collapsed enum receiver $fa"
                    }
                }
            }

            for (n in decl.findAll(NameExpr::class.java)) {
                if (n.nameAsString != spec.collapsedSimple) continue
                val scope = JavaParserFactory.getContext(n, types)
                if (scope.solveSymbol(n.nameAsString).isSolved) continue
                if (resolveExprTypeOrStaticType(n) != spec.collapsed) continue
                actions += {
                    check(n.replace(StaticJavaParser.parseExpression(helper))) {
                        "Cannot replace collapsed enum receiver $n"
                    }
                }
            }
        }

        for (imp in unit.imports) {
            if (ownsImport(unit, imp)) {
                actions += { imp.remove(); Unit }
            }
        }
        return actions
    }

    fun generated(): Map<Path, String> = usedPairs.associate { spec ->
        val fqn = helperFqn(spec)
        val content = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/${spec.template}.java.template")) {
            "Missing template ${spec.template}"
        }.bufferedReader().use { it.readText() }.replace("@PACKAGE@", fqn.substringBeforeLast('.'))
        project.resolve("src/main/java/${fqn.replace('.', '/')}.java") to content
    }

    private companion object {
        val TIERS_PAIR = PairSpec(
            collapsed = "net.minecraft.world.item.Tiers",
            primary = "net.minecraft.world.item.Tier",
            template = "LegacyTiers",
            subPkg = "items",
            allowedMethods = setOf(
                "durability", "speed", "attackDamageBonus", "enchantmentValue",
                "incorrectBlocksForDrops", "repairItems", "toToolMaterial"
            ),
            methodRenames = mapOf(
                "getUses" to "durability",
                "getSpeed" to "speed",
                "getAttackDamageBonus" to "attackDamageBonus",
                "getEnchantmentValue" to "enchantmentValue",
                "getIncorrectBlocksForDrops" to "incorrectBlocksForDrops"
            ),
            enumConstants = setOf("WOOD", "STONE", "IRON", "DIAMOND", "GOLD", "NETHERITE")
        )

        val ITEM_INTERACTION_PAIR = PairSpec(
            collapsed = "net.minecraft.world.ItemInteractionResult",
            primary = "net.minecraft.world.InteractionResult",
            template = "LegacyItemInteractionResult",
            subPkg = "world",
            allowedMethods = setOf("result", "consumesAction", "sidedSuccess"),
            methodRenames = emptyMap(),
            enumConstants = setOf(
                "SUCCESS", "CONSUME", "CONSUME_PARTIAL",
                "PASS_TO_DEFAULT_BLOCK_INTERACTION", "SKIP_DEFAULT_BLOCK_INTERACTION", "FAIL"
            )
        )

        val PAIRS = listOf(TIERS_PAIR, ITEM_INTERACTION_PAIR)
    }
}
