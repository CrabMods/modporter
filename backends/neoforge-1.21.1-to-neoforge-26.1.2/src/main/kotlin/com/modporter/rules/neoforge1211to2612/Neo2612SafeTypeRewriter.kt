package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.PatternExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.type.ArrayType
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.WildcardType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import java.util.Collections
import java.util.IdentityHashMap

/**
 * LexicalPreservingPrinter-safe helper for rewriting `ClassOrInterfaceType` nodes (including nested member
 * types such as `WeightedEntry.Wrapper<T>`, multi-variable declarators, and types whose enclosing `Type`
 * already received an earlier `setType(...)` projection from `Neo2612ApiTypesPass.variableTypes`).
 */
internal object Neo2612SafeTypeRewriter {
    private sealed interface TypeStep {
        data object Scope : TypeStep
        data class TypeArg(val index: Int) : TypeStep
        data object ArrayComponent : TypeStep
        data object WildcardExtended : TypeStep
        data object WildcardSuper : TypeStep
    }

    private data class PlannedEdit(
        val origCit: ClassOrInterfaceType,
        val steps: List<TypeStep>,
        val transform: (ClassOrInterfaceType) -> Type
    )

    fun canImportSimpleName(unit: CompilationUnit, simpleName: String, fqn: String): Boolean {
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == simpleName }) return false
        return unit.imports.none {
            !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == simpleName && it.nameAsString != fqn
        }
    }

    fun replacePreservingTypeArgs(oldType: ClassOrInterfaceType, replacementTypeName: String): ClassOrInterfaceType {
        val next = StaticJavaParser.parseClassOrInterfaceType(replacementTypeName)
        oldType.typeArguments.ifPresent { args ->
            next.setTypeArguments(args.map { it.clone() }.let { com.github.javaparser.ast.NodeList(it) })
        }
        return next
    }

    fun planTypeReplacements(
        unit: CompilationUnit,
        edits: List<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> Type>>
    ): List<Pair<Node, () -> Unit>> {
        if (edits.isEmpty()) return emptyList()
        val seen = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
        val uniqueEdits = edits.filter { seen.add(it.first) }

        val byTopType = IdentityHashMap<Type, MutableList<PlannedEdit>>()
        for ((cit, transform) in uniqueEdits) {
            var top: Type = cit
            while (top.parentNode.orElse(null).let {
                    it is Type &&
                        it !is com.github.javaparser.ast.type.TypeParameter &&
                        it !is com.github.javaparser.ast.type.IntersectionType &&
                        it !is com.github.javaparser.ast.type.UnionType
                }) {
                top = top.parentNode.get() as Type
            }
            byTopType.getOrPut(top) { mutableListOf() } += PlannedEdit(cit, stepsFromTop(top, cit), transform)
        }

        val sharedVarDecls = IdentityHashMap<VariableDeclarationExpr, MutableList<Pair<VariableDeclarator, List<PlannedEdit>>>>()
        val sharedFieldDecls = IdentityHashMap<FieldDeclaration, MutableList<Pair<VariableDeclarator, List<PlannedEdit>>>>()
        val actions = mutableListOf<Pair<Node, () -> Unit>>()

        for ((top, topEdits) in byTopType) {
            val parent = top.parentNode.orElse(null)
            if (parent is VariableDeclarator && parent.type === top) {
                val declParent = parent.parentNode.orElse(null)
                if (declParent is VariableDeclarationExpr && declParent.variables.size > 1) {
                    sharedVarDecls.getOrPut(declParent) { mutableListOf() } += parent to topEdits
                    continue
                }
                if (declParent is FieldDeclaration && declParent.variables.size > 1) {
                    sharedFieldDecls.getOrPut(declParent) { mutableListOf() } += parent to topEdits
                    continue
                }
                actions += parent to {
                    applyOwnerType(parent.type, top, topEdits) { parent.setType(it) }
                }
                continue
            }

            when {
                parent is Parameter && parent.type === top -> actions += parent to {
                    applyOwnerType(parent.type, top, topEdits) { parent.setType(it) }
                }
                parent is MethodDeclaration && parent.type === top -> actions += parent to {
                    applyOwnerType(parent.type, top, topEdits) { parent.setType(it) }
                }
                parent is CastExpr && parent.type === top -> actions += parent to {
                    applyOwnerType(parent.type, top, topEdits) { parent.setType(it) }
                }
                parent is ClassExpr && parent.type === top -> actions += parent to {
                    applyOwnerType(parent.type, top, topEdits) { parent.setType(it) }
                }
                parent is TypeExpr && parent.type === top -> actions += parent to {
                    applyOwnerType(parent.type, top, topEdits) { parent.setType(it) }
                }
                parent is ObjectCreationExpr && parent.type === top -> actions += parent to {
                    applyOwnerType(parent.type, top, topEdits) { parent.setType(it.asClassOrInterfaceType()) }
                }
                parent is PatternExpr && parent.type === top -> actions += parent to {
                    applyOwnerType(parent.type, top, topEdits) { parent.setType(it) }
                }
                parent is ClassOrInterfaceDeclaration && top is ClassOrInterfaceType -> {
                    val extIdx = parent.extendedTypes.indexOfFirst { it === top }
                    val implIdx = parent.implementedTypes.indexOfFirst { it === top }
                    when {
                        extIdx >= 0 -> actions += parent to {
                            val liveTop = parent.extendedTypes[extIdx]
                            if (liveTop === top) {
                                parent.extendedTypes[extIdx] = projectByOrigRefs(top, topEdits).asClassOrInterfaceType()
                            } else {
                                applyOnReplacedLiveTop(liveTop, topEdits)
                            }
                        }
                        implIdx >= 0 -> actions += parent to {
                            val liveTop = parent.implementedTypes[implIdx]
                            if (liveTop === top) {
                                parent.implementedTypes[implIdx] = projectByOrigRefs(top, topEdits).asClassOrInterfaceType()
                            } else {
                                applyOnReplacedLiveTop(liveTop, topEdits)
                            }
                        }
                        else -> actions += top to {
                            top.replace(projectByOrigRefs(top, topEdits))
                        }
                    }
                }
                parent is RecordDeclaration && top is ClassOrInterfaceType -> {
                    val implIdx = parent.implementedTypes.indexOfFirst { it === top }
                    if (implIdx >= 0) {
                        actions += parent to {
                            val liveTop = parent.implementedTypes[implIdx]
                            if (liveTop === top) {
                                parent.implementedTypes[implIdx] = projectByOrigRefs(top, topEdits).asClassOrInterfaceType()
                            } else {
                                applyOnReplacedLiveTop(liveTop, topEdits)
                            }
                        }
                    } else {
                        actions += top to {
                            top.replace(projectByOrigRefs(top, topEdits))
                        }
                    }
                }
                parent is com.github.javaparser.ast.type.TypeParameter && top is ClassOrInterfaceType -> {
                    val boundIdx = parent.typeBound.indexOfFirst { it === top }
                    if (boundIdx >= 0) {
                        actions += parent to {
                            val liveTop = parent.typeBound[boundIdx]
                            if (liveTop === top) {
                                parent.typeBound[boundIdx] = projectByOrigRefs(top, topEdits).asClassOrInterfaceType()
                            } else {
                                applyOnReplacedLiveTop(liveTop, topEdits)
                            }
                        }
                    } else {
                        actions += top to {
                            top.replace(projectByOrigRefs(top, topEdits))
                        }
                    }
                }
                else -> actions += top to {
                    top.replace(projectByOrigRefs(top, topEdits))
                }
            }
        }

        for ((decl, entries) in sharedVarDecls) {
            actions += decl to {
                val lppActive = runCatching { LexicalPreservingPrinter.print(decl) }.isSuccess
                val copy = decl.clone()
                for ((origVar, topEdits) in entries) {
                    val idx = decl.variables.indexOfFirst { it === origVar }
                    if (idx >= 0) {
                        copy.variables[idx].setType(projectBySteps(origVar.type, topEdits))
                    }
                }
                val parsed = StaticJavaParser.parseVariableDeclarationExpr(copy.toString())
                if (lppActive) LexicalPreservingPrinter.setup(parsed)
                decl.replace(parsed)
            }
        }

        for ((decl, entries) in sharedFieldDecls) {
            actions += decl to {
                val lppActive = runCatching { LexicalPreservingPrinter.print(decl) }.isSuccess
                val copy = decl.clone()
                for ((origVar, topEdits) in entries) {
                    val idx = decl.variables.indexOfFirst { it === origVar }
                    if (idx >= 0) {
                        copy.variables[idx].setType(projectBySteps(origVar.type, topEdits))
                    }
                }
                val parsed = StaticJavaParser.parseBodyDeclaration(copy.toString()).asFieldDeclaration()
                if (lppActive) LexicalPreservingPrinter.setup(parsed)
                decl.replace(parsed)
            }
        }

        return actions
    }

    private inline fun applyOwnerType(
        liveTop: Type,
        capturedTop: Type,
        topEdits: List<PlannedEdit>,
        setter: (Type) -> Unit
    ) {
        if (liveTop === capturedTop) {
            setter(projectByOrigRefs(capturedTop, topEdits))
        } else {
            applyOnReplacedLiveTop(liveTop, topEdits)
        }
    }

    /**
     * Mutates a `liveTop` that ALREADY replaced the original `VariableDeclarator.type` (e.g. when
     * `Neo2612ApiTypesPass.variableTypes` called `setType(...)` earlier in the same pass). Never calls
     * `VariableDeclarator.setType(...)` a second time, avoiding LPP FieldDeclaration/VariableDeclarator token drift.
     */
    private fun applyOnReplacedLiveTop(liveTop: Type, topEdits: List<PlannedEdit>) {
        val resolved = topEdits.mapNotNull { edit ->
            resolveSteps(liveTop, edit.steps)?.let { it to edit.transform }
        }
        if (resolved.isEmpty()) return

        // Climb from each target through enclosing owner scopes / wildcards to get candidate replacement roots.
        val candidates = resolved.map { pair ->
            var root: Type = pair.first
            while (root !== liveTop) {
                val p = root.parentNode.orElse(null)
                val climbScope = p is ClassOrInterfaceType && p.scope.orElse(null) === root
                val climbWildcard = p is WildcardType
                if (climbScope || climbWildcard) {
                    root = p as Type
                } else {
                    break
                }
            }
            root to pair
        }

        // Group into topmost disjoint roots (if one candidate root is an ancestor of another, merge under the outer one).
        val allRoots = candidates.map { it.first }
        fun maximalRoot(start: Type): Type {
            if (start === liveTop) return liveTop
            var best = start
            var cur = start.parentNode.orElse(null)
            while (cur is Type && cur !== liveTop) {
                if (allRoots.any { it === cur }) best = cur
                cur = cur.parentNode.orElse(null)
            }
            return best
        }

        val byMaxRoot = IdentityHashMap<Type, MutableList<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> Type>>>()
        for ((root, pair) in candidates) {
            byMaxRoot.getOrPut(maximalRoot(root)) { mutableListOf() } += pair
        }

        val liveTopPairs = byMaxRoot.remove(liveTop)
        for ((subRoot, subEdits) in byMaxRoot) {
            subRoot.replace(projectPairs(subRoot, subEdits))
        }

        if (liveTopPairs != null) {
            val sorted = liveTopPairs.sortedByDescending { (node, _) -> depth(node) }
            for ((node, transform) in sorted) {
                if (node === liveTop) {
                    val rep = transform(node.clone())
                    val needsNullClear = rep is ClassOrInterfaceType &&
                        ((node.scope.isPresent && rep.scope.isEmpty) || (node.typeArguments.isPresent && rep.typeArguments.isEmpty))
                    val lppObserved = runCatching { LexicalPreservingPrinter.print(node) }.isSuccess
                    if (rep is ClassOrInterfaceType && !(needsNullClear && lppObserved)) {
                        node.setName(rep.nameAsString)
                        if (rep.scope.isPresent) node.setScope(rep.scope.get()) else if (node.scope.isPresent) node.removeScope()
                        if (rep.typeArguments.isPresent) node.setTypeArguments(rep.typeArguments.get()) else if (node.typeArguments.isPresent) node.removeTypeArguments()
                    } else {
                        node.replace(rep)
                    }
                } else {
                    node.replace(transform(node.clone()))
                }
            }
        }
    }

    private fun projectByOrigRefs(top: Type, topEdits: List<PlannedEdit>): Type {
        val origSet = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>()).apply {
            addAll(top.findAll(ClassOrInterfaceType::class.java))
        }
        val pairs = topEdits.mapNotNull { edit ->
            val target = if (edit.origCit in origSet) edit.origCit else resolveSteps(top, edit.steps)
            target?.let { it to edit.transform }
        }
        return if (pairs.isEmpty()) top.clone() else projectPairs(top, pairs)
    }

    private fun projectBySteps(liveTop: Type, topEdits: List<PlannedEdit>): Type {
        val pairs = topEdits.mapNotNull { edit -> resolveSteps(liveTop, edit.steps)?.let { it to edit.transform } }
        return if (pairs.isEmpty()) liveTop.clone() else projectPairs(liveTop, pairs)
    }

    private fun projectPairs(
        root: Type,
        edits: List<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> Type>>
    ): Type {
        val origNodes = root.findAll(ClassOrInterfaceType::class.java)
        var copy = root.clone()
        val copyNodes = copy.findAll(ClassOrInterfaceType::class.java)
        check(origNodes.size == copyNodes.size) { "Type clone node layout mismatch for $root" }

        val map = IdentityHashMap<ClassOrInterfaceType, ClassOrInterfaceType>()
        origNodes.zip(copyNodes).forEach { (orig, cloned) -> map[orig] = cloned }

        val sorted = edits.sortedByDescending { (orig, _) -> depth(orig) }
        for ((orig, transform) in sorted) {
            val cloned = requireNotNull(map[orig])
            val replacement = transform(cloned)
            if (cloned === copy) {
                copy = replacement
            } else {
                cloned.replace(replacement)
            }
        }
        return StaticJavaParser.parseType(copy.toString())
    }

    private fun stepsFromTop(top: Type, target: ClassOrInterfaceType): List<TypeStep> {
        val steps = mutableListOf<TypeStep>()
        var cur: Node = target
        while (cur !== top) {
            val parent = cur.parentNode.orElseThrow()
            when {
                parent is ClassOrInterfaceType && parent.scope.orElse(null) === cur -> steps += TypeStep.Scope
                parent is ClassOrInterfaceType -> {
                    val idx = parent.typeArguments.orElse(null)?.indexOfFirst { it === cur } ?: -1
                    check(idx >= 0) { "ClassOrInterfaceType child not found under $parent: $cur" }
                    steps += TypeStep.TypeArg(idx)
                }
                parent is ArrayType && parent.componentType === cur -> steps += TypeStep.ArrayComponent
                parent is WildcardType && parent.extendedType.orElse(null) === cur -> steps += TypeStep.WildcardExtended
                parent is WildcardType && parent.superType.orElse(null) === cur -> steps += TypeStep.WildcardSuper
                else -> error("Unexpected type parent ${parent::class.simpleName} walking $target -> $top")
            }
            cur = parent
        }
        return steps.reversed()
    }

    private fun resolveSteps(root: Type, steps: List<TypeStep>): ClassOrInterfaceType? {
        var cur: Type = root
        for (step in steps) {
            cur = when (step) {
                TypeStep.Scope -> (cur as? ClassOrInterfaceType)?.scope?.orElse(null) ?: return null
                is TypeStep.TypeArg -> (cur as? ClassOrInterfaceType)?.typeArguments?.orElse(null)?.getOrNull(step.index) ?: return null
                TypeStep.ArrayComponent -> (cur as? ArrayType)?.componentType ?: return null
                TypeStep.WildcardExtended -> (cur as? WildcardType)?.extendedType?.orElse(null) ?: return null
                TypeStep.WildcardSuper -> (cur as? WildcardType)?.superType?.orElse(null) ?: return null
            }
        }
        return cur as? ClassOrInterfaceType
    }

    private fun depth(node: Node): Int =
        generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.count()
}
