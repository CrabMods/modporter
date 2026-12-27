package com.modporter.rules.forge1182to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.CompactConstructorDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SwitchExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.BreakStmt
import com.github.javaparser.ast.stmt.ContinueStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.stmt.SwitchStmt
import com.github.javaparser.ast.stmt.ThrowStmt
import com.github.javaparser.ast.stmt.YieldStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.ReferenceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.VarType
import com.github.javaparser.resolution.types.ResolvedArrayType
import com.github.javaparser.resolution.types.ResolvedReferenceType
import com.github.javaparser.resolution.types.ResolvedType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.Path

/**
 * Strictly provably-lossless Java 10-16 -> Java 8 syntax downleveler.
 * Any non-trivial, ambiguous, or evaluation-order-unsafe construct is explicitly refused
 * with a standardized refusal category ([NON_LOSSLESS_FEATURE] / [EVALUATION_ORDER_UNSAFE]).
 */
internal object Forge1182Java8Downleveler {
    const val RULE_RECORD_DOWNLEVEL = "forge1182-1165.java8.record-downlevel"
    const val RULE_PATTERN_INSTANCEOF = "forge1182-1165.java8.pattern-instanceof"
    const val RULE_SWITCH_DOWNLEVEL = "forge1182-1165.java8.switch-downlevel"
    const val RULE_FOREACH_VAR = "forge1182-1165.java8.foreach-var"

    /**
     * Plan `for (var item : iterable)` types against the intact 1.18.2 AST while symbol solver is active.
     */
    fun planForEachVarEdits(
        cu: CompilationUnit,
        rel: Path,
        mappings: Forge1182ToForge1165Mappings,
        targetIndex: Forge1182BackportSdkIndex,
        neededImports: MutableSet<String>,
        errors: MutableList<String>,
    ): List<Pair<VariableDeclarationExpr, String>> {
        val edits = mutableListOf<Pair<VariableDeclarationExpr, String>>()
        for (fe in cu.findAll(ForEachStmt::class.java)) {
            val vde = fe.variable
            if (vde.elementType !is VarType) continue
            val line = vde.begin.map { it.line }.orElse(1)
            val varName = vde.variables.singleOrNull()?.nameAsString ?: "item"
            val iterType = runCatching { fe.iterable.calculateResolvedType() }.getOrNull()
            val elemType = extractIterableElementType(iterType)
            if (elemType == null) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 10 enhanced-for 'var $varName' element type could not be unambiguously resolved for Java 8"
                continue
            }
            val typeStr = formatResolvedTypeFor1165(elemType, mappings, targetIndex, neededImports)
            if (typeStr == null) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 10 enhanced-for 'var $varName' resolved to non-denotable Java 8 type '${elemType.describe()}'"
                continue
            }
            edits += vde to typeStr
        }
        return edits
    }

    private fun extractIterableElementType(iterType: ResolvedType?): ResolvedType? {
        if (iterType == null) return null
        if (iterType is ResolvedArrayType) return iterType.componentType
        if (iterType is ResolvedReferenceType) {
            if (iterType.qualifiedName == "java.lang.Iterable") {
                return iterType.typeParametersValues().singleOrNull()
            }
            val allAnc = runCatching { iterType.allAncestors }.getOrNull().orEmpty()
            for (anc in allAnc) {
                if (anc.qualifiedName == "java.lang.Iterable") {
                    return anc.typeParametersValues().singleOrNull()
                }
            }
        }
        return null
    }

    internal fun formatResolvedTypeFor1165(
        type: ResolvedType,
        mappings: Forge1182ToForge1165Mappings,
        targetIndex: Forge1182BackportSdkIndex,
        neededImports: MutableSet<String>,
    ): String? {
        if (type.isPrimitive) return type.describe()
        if (type.isWildcard) {
            val wc = type.asWildcard()
            return if (wc.isExtends) {
                formatResolvedTypeFor1165(wc.boundedType, mappings, targetIndex, neededImports)
            } else {
                "Object"
            }
        }
        if (type is ResolvedArrayType) {
            val comp = formatResolvedTypeFor1165(type.componentType, mappings, targetIndex, neededImports) ?: return null
            return "$comp[]"
        }
        if (type is ResolvedReferenceType) {
            val qn = type.qualifiedName
            val mappedRaw = mappings.mapClassName(qn, targetIndex, dotInner = true)
            val finalFqn = mappedRaw ?: qn
            val simple = finalFqn.substringAfterLast('.')
            if (!finalFqn.startsWith("java.lang.") && '.' in finalFqn) {
                neededImports += finalFqn
            }
            val typeArgs = type.typeParametersValues()
            if (typeArgs.isEmpty()) return simple
            val renderedArgs = mutableListOf<String>()
            for (arg in typeArgs) {
                if (arg.isWildcard) {
                    renderedArgs += "?"
                } else {
                    val r = formatResolvedTypeFor1165(arg, mappings, targetIndex, neededImports) ?: return null
                    renderedArgs += r
                }
            }
            return "$simple<${renderedArgs.joinToString(", ")}>"
        }
        return null
    }

    /**
     * Downlevel strictly provably-lossless Java 14-16 syntax (records, pattern instanceof,
     * arrow switches) to Java 8 BEFORE import/type rewriting so generated declarations participate
     * in all 1.18.2 -> 1.16.5 type renames. Any unsupported/unsafe shape produces an explicit refusal.
     */
    fun downlevelJava17Syntax(
        cu: CompilationUnit,
        rel: Path,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        // 1. Sealed / non-sealed classes always refused (no lossless Java 8 equivalent)
        for (mod in cu.findAll(Modifier::class.java)) {
            if (mod.keyword == Modifier.Keyword.SEALED || mod.keyword == Modifier.Keyword.NON_SEALED) {
                val line = mod.begin.map { it.line }.orElse(1)
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 17 sealed class/interface modifier cannot be backported to Java 8"
            }
        }

        // 2. Clean Java 16 record declarations -> semantically equivalent final classes
        downlevelRecords(cu, rel, neededImports, changes, errors)

        // 3. Strictly provably-lossless pattern-matching instanceof -> explicit cast
        downlevelPatternInstanceOf(cu, rel, changes, errors)

        // 4. Clean Java 14 arrow switch statements & return/assign switch expressions
        downlevelSwitches(cu, rel, changes, errors)
    }

    private fun downlevelRecords(
        cu: CompilationUnit,
        rel: Path,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        for (rec in cu.findAll(RecordDeclaration::class.java).toList()) {
            val line = rec.begin.map { it.line }.orElse(1)
            val recName = rec.nameAsString
            if (rec.compactConstructors.isNotEmpty() || rec.findAll(CompactConstructorDeclaration::class.java).isNotEmpty()) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 16+ record '$recName' with compact constructor cannot be losslessly auto-backported to Java 8"
                continue
            }
            if (rec.parameters.any { it.isVarArgs }) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 16+ varargs record '$recName' cannot be losslessly auto-backported to Java 8"
                continue
            }

            val cls = ClassOrInterfaceDeclaration()
            cls.setName(recName)
            cls.setInterface(false)
            val mods = NodeList<Modifier>()
            for (m in rec.modifiers) mods.add(m.clone())
            if (mods.none { it.keyword == Modifier.Keyword.FINAL }) {
                mods.add(Modifier.finalModifier())
            }
            val isNested = rec.parentNode.map { it is TypeDeclaration<*> }.orElse(false)
            if (isNested && mods.none { it.keyword == Modifier.Keyword.STATIC }) {
                mods.add(Modifier.staticModifier())
            }
            cls.modifiers = mods
            for (ann in rec.annotations) cls.addAnnotation(ann.clone())
            for (tp in rec.typeParameters) cls.addTypeParameter(tp.clone())
            for (impl in rec.implementedTypes) cls.addImplementedType(impl.clone())

            val components = rec.parameters.map { it.type.clone() to it.nameAsString }
            // Private final fields for each record component
            for ((type, name) in components) {
                val fd = FieldDeclaration(
                    NodeList(Modifier.privateModifier(), Modifier.finalModifier()),
                    VariableDeclarator(type.clone(), name),
                )
                cls.addMember(fd)
            }

            // Canonical constructor (if not already explicitly declared with same arity)
            val existingCanonical = rec.constructors.any { it.parameters.size == components.size }
            if (!existingCanonical) {
                val ctor = ConstructorDeclaration()
                if (rec.isPublic) ctor.addModifier(Modifier.Keyword.PUBLIC)
                else if (rec.isProtected) ctor.addModifier(Modifier.Keyword.PROTECTED)
                else if (rec.isPrivate) ctor.addModifier(Modifier.Keyword.PRIVATE)
                ctor.setName(recName)
                val body = BlockStmt()
                for ((type, name) in components) {
                    ctor.addParameter(Parameter(type.clone(), name))
                    body.addStatement(StaticJavaParser.parseStatement("this.$name = $name;"))
                }
                ctor.body = body
                cls.addMember(ctor)
            }

            val declaredMethodKeys = rec.methods.map { it.nameAsString to it.parameters.size }.toSet()

            // Accessor methods (0-arg) for each component unless explicitly overridden in record body
            for ((type, name) in components) {
                if ((name to 0) !in declaredMethodKeys) {
                    val acc = MethodDeclaration()
                    acc.addModifier(Modifier.Keyword.PUBLIC)
                    acc.type = type.clone()
                    acc.setName(name)
                    acc.setBody(BlockStmt(NodeList(StaticJavaParser.parseStatement("return this.$name;"))))
                    cls.addMember(acc)
                }
            }

            // Preserve all existing record body members (static methods, helpers, custom ctors, nested types)
            for (member in rec.members) {
                cls.addMember(member.clone())
            }

            // JLS §8.10.3 equals, hashCode, toString unless explicitly declared
            if (("equals" to 1) !in declaredMethodKeys) {
                val eqChecks = if (components.isEmpty()) {
                    "true"
                } else {
                    components.joinToString(" && ") { (type, name) ->
                        when {
                            type is PrimitiveType && type.type == PrimitiveType.Primitive.FLOAT ->
                                "Float.compare(this.$name, other.$name) == 0"
                            type is PrimitiveType && type.type == PrimitiveType.Primitive.DOUBLE ->
                                "Double.compare(this.$name, other.$name) == 0"
                            type is PrimitiveType ->
                                "this.$name == other.$name"
                            else -> {
                                neededImports += "java.util.Objects"
                                "Objects.equals(this.$name, other.$name)"
                            }
                        }
                    }
                }
                val eqBody = BlockStmt()
                eqBody.addStatement(StaticJavaParser.parseStatement("if (this == o) return true;"))
                eqBody.addStatement(StaticJavaParser.parseStatement("if (!(o instanceof $recName)) return false;"))
                if (components.isNotEmpty()) {
                    val castType = if (rec.typeParameters.isEmpty()) recName else "$recName<${rec.typeParameters.joinToString(", ") { "?" }}>"
                    eqBody.addStatement(StaticJavaParser.parseStatement("$castType other = ($castType) o;"))
                }
                eqBody.addStatement(StaticJavaParser.parseStatement("return $eqChecks;"))
                val eqMethod = MethodDeclaration()
                eqMethod.addAnnotation("Override")
                eqMethod.addModifier(Modifier.Keyword.PUBLIC)
                eqMethod.setType("boolean")
                eqMethod.setName("equals")
                eqMethod.addParameter("Object", "o")
                eqMethod.setBody(eqBody)
                cls.addMember(eqMethod)
            }

            if (("hashCode" to 0) !in declaredMethodKeys) {
                val hashExpr = if (components.isEmpty()) {
                    "0"
                } else {
                    neededImports += "java.util.Objects"
                    "Objects.hash(${components.joinToString(", ") { "this.${it.second}" }})"
                }
                val hcMethod = MethodDeclaration()
                hcMethod.addAnnotation("Override")
                hcMethod.addModifier(Modifier.Keyword.PUBLIC)
                hcMethod.setType("int")
                hcMethod.setName("hashCode")
                hcMethod.setBody(BlockStmt(NodeList(StaticJavaParser.parseStatement("return $hashExpr;"))))
                cls.addMember(hcMethod)
            }

            if (("toString" to 0) !in declaredMethodKeys) {
                val tsExpr = if (components.isEmpty()) {
                    "\"$recName[]\""
                } else {
                    "\"$recName[\" + " + components.joinToString(" + \", \" + ") { "\"${it.second}=\" + this.${it.second}" } + " + \"]\""
                }
                val tsMethod = MethodDeclaration()
                tsMethod.addAnnotation("Override")
                tsMethod.addModifier(Modifier.Keyword.PUBLIC)
                tsMethod.setType("String")
                tsMethod.setName("toString")
                tsMethod.setBody(BlockStmt(NodeList(StaticJavaParser.parseStatement("return $tsExpr;"))))
                cls.addMember(tsMethod)
            }

            rec.replace(cls)
            changes += Change(
                rel,
                line,
                "Downlevel Java 16 record '$recName' to semantically equivalent Java 8 final class",
                "record $recName",
                "final class $recName",
                Confidence.HIGH,
                RULE_RECORD_DOWNLEVEL,
            )
        }
    }

    private fun downlevelPatternInstanceOf(
        cu: CompilationUnit,
        rel: Path,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        // Reserve declarations and uses (including inherited fields and names in retained branches).
        val reserved = cu.findAll(com.github.javaparser.ast.expr.SimpleName::class.java)
            .mapTo(mutableSetOf()) { it.identifier }
        var tempCounter = 0
        fun freshName(prefix: String): String {
            while (true) {
                val candidate = prefix + tempCounter++
                if (reserved.add(candidate)) return candidate
            }
        }
        val refusedNodes = java.util.IdentityHashMap<InstanceOfExpr, Boolean>()
        // Re-scan dynamically so chained patterns inside a single `&&` condition are downleveled cleanly in order
        while (true) {
            val inst = cu.findAll(InstanceOfExpr::class.java)
                .firstOrNull { it.pattern.isPresent && it !in refusedNodes }
                ?: break
            val line = inst.begin.map { it.line }.orElse(1)
            val rawPattern = inst.pattern.get()
            val pattern = rawPattern as? TypePatternExpr
            if (pattern == null) {
                refusedNodes[inst] = true
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 16+ pattern-matching instanceof '$rawPattern' cannot be auto-backported to Java 8"
                continue
            }
            val varName = pattern.nameAsString
            val isFinal = pattern.modifiers.any { it.keyword == Modifier.Keyword.FINAL }
            val targetType = pattern.type.clone() as? ReferenceType
            if (targetType == null) {
                refusedNodes[inst] = true
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 16+ pattern-matching instanceof '$pattern' non-reference target type cannot be auto-backported to Java 8"
                continue
            }
            val expr = inst.expression

            // Case 1: direct `if (expr instanceof Type v) { then }` (optional else not using v)
            val parent = inst.parentNode.orElse(null)
            if (parent is IfStmt && parent.condition === inst) {
                val elseUsesVar = parent.elseStmt.map { stmtUsesName(it, varName) }.orElse(false)
                if (elseUsesVar) {
                    refusedNodes[inst] = true
                    errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 16+ pattern-matching instanceof '$pattern' referenced in else branch cannot be safely backported"
                    continue
                }
                if (isSideEffectFreeAccess(expr)) {
                    rewriteDirectIfInstanceOf(parent, expr.clone(), targetType, varName, isFinal)
                    changes += Change(rel, line, "Downlevel Java 16 pattern-matching instanceof '$pattern' to Java 8 cast", "instanceof $pattern", "instanceof ${targetType.asString()}", Confidence.HIGH, RULE_PATTERN_INSTANCEOF)
                    continue
                }
                val enclosingBlock = parent.parentNode.orElse(null) as? BlockStmt
                if (enclosingBlock != null) {
                    val tmpName = freshName("__mpInst")
                    val idx = enclosingBlock.statements.indexOf(parent)
                    val tmpDecl = ExpressionStmt(
                        VariableDeclarationExpr(
                            NodeList(Modifier.finalModifier()),
                            NodeList(VariableDeclarator(ClassOrInterfaceType(null, "Object"), tmpName, expr.clone())),
                        ),
                    )
                    enclosingBlock.statements.add(idx, tmpDecl)
                    rewriteDirectIfInstanceOf(parent, NameExpr(tmpName), targetType, varName, isFinal)
                    changes += Change(rel, line, "Downlevel Java 16 pattern-matching instanceof '$pattern' with single-eval temp '$tmpName'", "instanceof $pattern", "instanceof ${targetType.asString()}", Confidence.HIGH, RULE_PATTERN_INSTANCEOF)
                    continue
                }
                refusedNodes[inst] = true
                errors += "$rel:$line: [EVALUATION_ORDER_UNSAFE] Java 16+ pattern-matching instanceof '$pattern' on non-simple expression outside block statement cannot preserve single evaluation"
                continue
            }

            // Case 2: `if (expr instanceof Type v && restCond) { then } [else { elseStmt }]`
            if (parent is BinaryExpr && parent.operator == BinaryExpr.Operator.AND && parent.left === inst) {
                val grand = parent.parentNode.orElse(null)
                if (grand is IfStmt && grand.condition === parent) {
                    val restCond = parent.right.clone()
                    val elseOpt = grand.elseStmt
                    if (!elseOpt.isPresent) {
                        if (isSideEffectFreeAccess(expr)) {
                            val plainCheck = InstanceOfExpr(expr.clone(), targetType.clone())
                            val castDecl = makeCastDecl(targetType, varName, expr.clone(), isFinal)
                            val innerIf = IfStmt(restCond, grand.thenStmt.clone(), null)
                            grand.condition = plainCheck
                            grand.thenStmt = BlockStmt(NodeList(castDecl, innerIf))
                            changes += Change(rel, line, "Downlevel Java 16 pattern-matching instanceof '$pattern && ...' to nested Java 8 if", "instanceof $pattern", "instanceof ${targetType.asString()}", Confidence.HIGH, RULE_PATTERN_INSTANCEOF)
                            continue
                        }
                        val enclosingBlock = grand.parentNode.orElse(null) as? BlockStmt
                        if (enclosingBlock != null) {
                            val tmpName = freshName("__mpInst")
                            val idx = enclosingBlock.statements.indexOf(grand)
                            val tmpDecl = ExpressionStmt(
                                VariableDeclarationExpr(
                                    NodeList(Modifier.finalModifier()),
                                    NodeList(VariableDeclarator(ClassOrInterfaceType(null, "Object"), tmpName, expr.clone())),
                                ),
                            )
                            enclosingBlock.statements.add(idx, tmpDecl)
                            val plainCheck = InstanceOfExpr(NameExpr(tmpName), targetType.clone())
                            val castDecl = makeCastDecl(targetType, varName, NameExpr(tmpName), isFinal)
                            val innerIf = IfStmt(restCond, grand.thenStmt.clone(), null)
                            grand.condition = plainCheck
                            grand.thenStmt = BlockStmt(NodeList(castDecl, innerIf))
                            changes += Change(rel, line, "Downlevel Java 16 pattern-matching instanceof '$pattern && ...' with single-eval temp '$tmpName'", "instanceof $pattern", "instanceof ${targetType.asString()}", Confidence.HIGH, RULE_PATTERN_INSTANCEOF)
                            continue
                        }
                    } else {
                        // Case 2c: with `else` branch (must not reference v, must reside in BlockStmt)
                        val elseStmt = elseOpt.get()
                        val enclosingBlock = grand.parentNode.orElse(null) as? BlockStmt
                        if (!stmtUsesName(elseStmt, varName) && enclosingBlock != null) {
                            val matchedFlag = freshName("__mpMatched")
                            val idx = enclosingBlock.statements.indexOf(grand)
                            var insertPos = idx
                            val recv: Expression = if (isSideEffectFreeAccess(expr)) {
                                expr.clone()
                            } else {
                                val tmpName = freshName("__mpInst")
                                enclosingBlock.statements.add(
                                    insertPos++,
                                    ExpressionStmt(
                                        VariableDeclarationExpr(
                                            NodeList(Modifier.finalModifier()),
                                            NodeList(VariableDeclarator(ClassOrInterfaceType(null, "Object"), tmpName, expr.clone())),
                                        ),
                                    ),
                                )
                                NameExpr(tmpName)
                            }
                            enclosingBlock.statements.add(
                                insertPos++,
                                ExpressionStmt(
                                    VariableDeclarationExpr(
                                        VariableDeclarator(PrimitiveType.booleanType(), matchedFlag, BooleanLiteralExpr(false)),
                                    ),
                                ),
                            )
                            val setMatched = ExpressionStmt(AssignExpr(NameExpr(matchedFlag), BooleanLiteralExpr(true), AssignExpr.Operator.ASSIGN))
                            val innerThen = wrapThenWithDecl(grand.thenStmt, setMatched)
                            val innerIf = IfStmt(restCond, innerThen, null)
                            val castDecl = makeCastDecl(targetType, varName, recv.clone(), isFinal)
                            grand.condition = InstanceOfExpr(recv.clone(), targetType.clone())
                            grand.thenStmt = BlockStmt(NodeList(castDecl, innerIf))
                            grand.removeElseStmt()
                            val elseGuard = IfStmt(UnaryExpr(NameExpr(matchedFlag), UnaryExpr.Operator.LOGICAL_COMPLEMENT), elseStmt.clone(), null)
                            enclosingBlock.statements.add(insertPos + 1, elseGuard)
                            changes += Change(rel, line, "Downlevel Java 16 pattern-matching 'if ($pattern && ...) ... else ...' to Java 8 with match flag '$matchedFlag'", "instanceof $pattern", "instanceof ${targetType.asString()}", Confidence.HIGH, RULE_PATTERN_INSTANCEOF)
                            continue
                        }
                    }
                }
            }

            // Case 2b: `if (leftCond && expr instanceof Type v) { then }` (NO else branch — preserves short-circuit AND single-eval!)
            if (parent is BinaryExpr && parent.operator == BinaryExpr.Operator.AND && parent.right === inst) {
                val grand = parent.parentNode.orElse(null)
                if (grand is IfStmt && grand.condition === parent && !grand.elseStmt.isPresent) {
                    val leftCond = parent.left.clone()
                    val innerBlock = if (isSideEffectFreeAccess(expr)) {
                        val plainCheck = InstanceOfExpr(expr.clone(), targetType.clone())
                        val castDecl = makeCastDecl(targetType, varName, expr.clone(), isFinal)
                        val body = wrapThenWithDecl(grand.thenStmt, castDecl)
                        BlockStmt(NodeList(IfStmt(plainCheck, body, null)))
                    } else {
                        val tmpName = freshName("__mpInst")
                        val tmpDecl = ExpressionStmt(
                            VariableDeclarationExpr(
                                NodeList(Modifier.finalModifier()),
                                NodeList(VariableDeclarator(ClassOrInterfaceType(null, "Object"), tmpName, expr.clone())),
                            ),
                        )
                        val plainCheck = InstanceOfExpr(NameExpr(tmpName), targetType.clone())
                        val castDecl = makeCastDecl(targetType, varName, NameExpr(tmpName), isFinal)
                        val body = wrapThenWithDecl(grand.thenStmt, castDecl)
                        BlockStmt(NodeList(tmpDecl, IfStmt(plainCheck, body, null)))
                    }
                    grand.condition = leftCond
                    grand.thenStmt = innerBlock
                    changes += Change(rel, line, "Downlevel Java 16 short-circuit pattern-matching instanceof '... && $pattern' to nested Java 8 if", "instanceof $pattern", "instanceof ${targetType.asString()}", Confidence.HIGH, RULE_PATTERN_INSTANCEOF)
                    continue
                }
            }

            // Case 2d: General N-term pure `&&`-chain `if (preCond && expr instanceof [final] Type v && postCond) { then }` (NO else branch)
            val chainIf = findPureAndChainNoElseIf(inst)
            if (chainIf != null) {
                val terms = flattenPureAndTerms(chainIf.condition)
                val pos = terms.indexOfFirst { it === inst }
                if (pos >= 0 && terms.size >= 2) {
                    val preTerms = terms.subList(0, pos)
                    val postTerms = terms.subList(pos + 1, terms.size)
                    if (preTerms.none { exprUsesName(it, varName) }) {
                        val afterCastStmt: Statement = if (postTerms.isNotEmpty()) {
                            IfStmt(joinAndTerms(postTerms), chainIf.thenStmt.clone(), null)
                        } else {
                            chainIf.thenStmt.clone()
                        }
                        if (preTerms.isNotEmpty()) {
                            // Place single-eval temp INSIDE preCond block so short-circuit & single evaluation both hold!
                            val innerBlock = if (isSideEffectFreeAccess(expr)) {
                                val plainCheck = InstanceOfExpr(expr.clone(), targetType.clone())
                                val castDecl = makeCastDecl(targetType, varName, expr.clone(), isFinal)
                                val body = if (postTerms.isNotEmpty()) {
                                    BlockStmt(NodeList(castDecl, afterCastStmt))
                                } else {
                                    wrapThenWithDecl(chainIf.thenStmt, castDecl)
                                }
                                BlockStmt(NodeList(IfStmt(plainCheck, body, null)))
                            } else {
                                val tmpName = freshName("__mpInst")
                                val tmpDecl = ExpressionStmt(
                                    VariableDeclarationExpr(
                                        NodeList(Modifier.finalModifier()),
                                        NodeList(VariableDeclarator(ClassOrInterfaceType(null, "Object"), tmpName, expr.clone())),
                                    ),
                                )
                                val plainCheck = InstanceOfExpr(NameExpr(tmpName), targetType.clone())
                                val castDecl = makeCastDecl(targetType, varName, NameExpr(tmpName), isFinal)
                                val body = if (postTerms.isNotEmpty()) {
                                    BlockStmt(NodeList(castDecl, afterCastStmt))
                                } else {
                                    wrapThenWithDecl(chainIf.thenStmt, castDecl)
                                }
                                BlockStmt(NodeList(tmpDecl, IfStmt(plainCheck, body, null)))
                            }
                            chainIf.condition = joinAndTerms(preTerms)
                            chainIf.thenStmt = innerBlock
                            changes += Change(
                                rel,
                                line,
                                "Downlevel Java 16 short-circuit N-term pattern-matching '... && $pattern && ...' to nested Java 8 if",
                                "instanceof $pattern",
                                "instanceof ${targetType.asString()}",
                                Confidence.HIGH,
                                RULE_PATTERN_INSTANCEOF,
                            )
                            continue
                        } else if (postTerms.isNotEmpty()) {
                            val enclosingBlock = chainIf.parentNode.orElse(null) as? BlockStmt
                            val recv: Expression? = if (isSideEffectFreeAccess(expr)) {
                                expr.clone()
                            } else if (enclosingBlock != null) {
                                val tmpName = freshName("__mpInst")
                                val idx = enclosingBlock.statements.indexOf(chainIf)
                                enclosingBlock.statements.add(
                                    idx,
                                    ExpressionStmt(
                                        VariableDeclarationExpr(
                                            NodeList(Modifier.finalModifier()),
                                            NodeList(VariableDeclarator(ClassOrInterfaceType(null, "Object"), tmpName, expr.clone())),
                                        ),
                                    ),
                                )
                                NameExpr(tmpName)
                            } else {
                                null
                            }
                            if (recv != null) {
                                val castDecl = makeCastDecl(targetType, varName, recv.clone(), isFinal)
                                chainIf.condition = InstanceOfExpr(recv.clone(), targetType.clone())
                                chainIf.thenStmt = BlockStmt(NodeList(castDecl, afterCastStmt))
                                changes += Change(
                                    rel,
                                    line,
                                    "Downlevel Java 16 N-term pattern-matching '$pattern && ...' to nested Java 8 if",
                                    "instanceof $pattern",
                                    "instanceof ${targetType.asString()}",
                                    Confidence.HIGH,
                                    RULE_PATTERN_INSTANCEOF,
                                )
                                continue
                            }
                        }
                    }
                }
            }

            // Case 3: Guard clause `if (!(expr instanceof Type v)) { return/throw/continue/break; } ...`
            val negatedIf = extractNegatedGuardIf(inst)
            if (negatedIf != null && !negatedIf.elseStmt.isPresent && alwaysExitsAbruptly(negatedIf.thenStmt)) {
                val enclosingBlock = negatedIf.parentNode.orElse(null) as? BlockStmt
                if (enclosingBlock != null) {
                    val idx = enclosingBlock.statements.indexOf(negatedIf)
                    if (isSideEffectFreeAccess(expr)) {
                        inst.replace(InstanceOfExpr(expr.clone(), targetType.clone()))
                        enclosingBlock.statements.add(idx + 1, makeCastDecl(targetType, varName, expr.clone(), isFinal))
                        changes += Change(rel, line, "Downlevel Java 16 negated pattern-matching guard '!($pattern)' to Java 8 cast", "instanceof $pattern", "instanceof ${targetType.asString()}", Confidence.HIGH, RULE_PATTERN_INSTANCEOF)
                        continue
                    } else {
                        val tmpName = freshName("__mpInst")
                        val tmpDecl = ExpressionStmt(
                            VariableDeclarationExpr(
                                NodeList(Modifier.finalModifier()),
                                NodeList(VariableDeclarator(ClassOrInterfaceType(null, "Object"), tmpName, expr.clone())),
                            ),
                        )
                        enclosingBlock.statements.add(idx, tmpDecl)
                        inst.replace(InstanceOfExpr(NameExpr(tmpName), targetType.clone()))
                        enclosingBlock.statements.add(idx + 2, makeCastDecl(targetType, varName, NameExpr(tmpName), isFinal))
                        changes += Change(rel, line, "Downlevel Java 16 negated pattern-matching guard '!($pattern)' with single-eval temp '$tmpName'", "instanceof $pattern", "instanceof ${targetType.asString()}", Confidence.HIGH, RULE_PATTERN_INSTANCEOF)
                        continue
                    }
                }
            }

            // Case 3b: Negated compound guard `if (!(expr instanceof [final] Type v && restCond)) { return/throw/continue/break; } ...`
            if (parent is BinaryExpr && parent.operator == BinaryExpr.Operator.AND && parent.left === inst) {
                val negCompoundIf = extractNegatedGuardIf(parent)
                if (negCompoundIf != null && !negCompoundIf.elseStmt.isPresent && alwaysExitsAbruptly(negCompoundIf.thenStmt)) {
                    val enclosingBlock = negCompoundIf.parentNode.orElse(null) as? BlockStmt
                    if (enclosingBlock != null) {
                        val restCond = parent.right.clone()
                        val exitStmt = negCompoundIf.thenStmt.clone()
                        val idx = enclosingBlock.statements.indexOf(negCompoundIf)
                        var insertPos = idx
                        val recv: Expression = if (isSideEffectFreeAccess(expr)) {
                            expr.clone()
                        } else {
                            val tmpName = freshName("__mpInst")
                            enclosingBlock.statements.add(
                                insertPos++,
                                ExpressionStmt(
                                    VariableDeclarationExpr(
                                        NodeList(Modifier.finalModifier()),
                                        NodeList(VariableDeclarator(ClassOrInterfaceType(null, "Object"), tmpName, expr.clone())),
                                    ),
                                ),
                            )
                            NameExpr(tmpName)
                        }
                        negCompoundIf.condition = UnaryExpr(EnclosedExpr(InstanceOfExpr(recv.clone(), targetType.clone())), UnaryExpr.Operator.LOGICAL_COMPLEMENT)
                        enclosingBlock.statements.add(insertPos + 1, makeCastDecl(targetType, varName, recv.clone(), isFinal))
                        val restGuard = IfStmt(UnaryExpr(EnclosedExpr(restCond), UnaryExpr.Operator.LOGICAL_COMPLEMENT), exitStmt, null)
                        enclosingBlock.statements.add(insertPos + 2, restGuard)
                        changes += Change(rel, line, "Downlevel Java 16 negated compound pattern guard '!($pattern && ...)' to sequential Java 8 guards", "instanceof $pattern", "instanceof ${targetType.asString()}", Confidence.HIGH, RULE_PATTERN_INSTANCEOF)
                        continue
                    }
                }
            }

            // Case 4: `return expr instanceof Type v && restCond;` (classic Java 16 equals() idiom)
            val andRestParts = mutableListOf<Expression>()
            var andTop: Expression = inst
            while (true) {
                val p = andTop.parentNode.orElse(null)
                if (p is BinaryExpr && p.operator == BinaryExpr.Operator.AND && p.left === andTop) {
                    andRestParts += p.right.clone()
                    andTop = p
                } else {
                    break
                }
            }
            if (andRestParts.isNotEmpty()) {
                val retStmt = andTop.parentNode.orElse(null) as? ReturnStmt
                val enclosingBlock = retStmt?.parentNode?.orElse(null) as? BlockStmt
                if (retStmt != null && enclosingBlock != null) {
                    val restCond = andRestParts.reduce { acc, rhs -> BinaryExpr(acc, rhs, BinaryExpr.Operator.AND) }
                    val idx = enclosingBlock.statements.indexOf(retStmt)
                    if (isSideEffectFreeAccess(expr)) {
                        val guardCheck = UnaryExpr(EnclosedExpr(InstanceOfExpr(expr.clone(), targetType.clone())), UnaryExpr.Operator.LOGICAL_COMPLEMENT)
                        val guardIf = IfStmt(guardCheck, BlockStmt(NodeList(StaticJavaParser.parseStatement("return false;"))), null)
                        val castDecl = makeCastDecl(targetType, varName, expr.clone(), isFinal)
                        enclosingBlock.statements.add(idx, guardIf)
                        enclosingBlock.statements.add(idx + 1, castDecl)
                        retStmt.setExpression(restCond)
                        changes += Change(rel, line, "Downlevel Java 16 'return $pattern && ...' to Java 8 guard + cast", "return ... instanceof $pattern && ...", "if (!(expr instanceof ${targetType.asString()})) return false; ...", Confidence.HIGH, RULE_PATTERN_INSTANCEOF)
                        continue
                    } else {
                        val tmpName = freshName("__mpInst")
                        val tmpDecl = ExpressionStmt(
                            VariableDeclarationExpr(
                                NodeList(Modifier.finalModifier()),
                                NodeList(VariableDeclarator(ClassOrInterfaceType(null, "Object"), tmpName, expr.clone())),
                            ),
                        )
                        val guardCheck = UnaryExpr(EnclosedExpr(InstanceOfExpr(NameExpr(tmpName), targetType.clone())), UnaryExpr.Operator.LOGICAL_COMPLEMENT)
                        val guardIf = IfStmt(guardCheck, BlockStmt(NodeList(StaticJavaParser.parseStatement("return false;"))), null)
                        val castDecl = makeCastDecl(targetType, varName, NameExpr(tmpName), isFinal)
                        enclosingBlock.statements.add(idx, tmpDecl)
                        enclosingBlock.statements.add(idx + 1, guardIf)
                        enclosingBlock.statements.add(idx + 2, castDecl)
                        retStmt.setExpression(restCond)
                        changes += Change(rel, line, "Downlevel Java 16 'return $pattern && ...' with single-eval temp '$tmpName'", "return ... instanceof $pattern && ...", "if (!($tmpName instanceof ${targetType.asString()})) return false; ...", Confidence.HIGH, RULE_PATTERN_INSTANCEOF)
                        continue
                    }
                }
            }

            // Case 5: Ternary pattern in return position `return expr instanceof [final] Type v ? thenExpr : elseExpr;`
            if (parent is ConditionalExpr && parent.condition === inst) {
                val retStmt = parent.parentNode.orElse(null) as? ReturnStmt
                val enclosingBlock = retStmt?.parentNode?.orElse(null) as? BlockStmt
                if (retStmt != null && enclosingBlock != null && !exprUsesName(parent.elseExpr, varName)) {
                    val idx = enclosingBlock.statements.indexOf(retStmt)
                    val thenRet = ReturnStmt(parent.thenExpr.clone())
                    val elseRet = ReturnStmt(parent.elseExpr.clone())
                    val recv: Expression = if (isSideEffectFreeAccess(expr)) {
                        expr.clone()
                    } else {
                        val tmpName = freshName("__mpInst")
                        enclosingBlock.statements.add(
                            idx,
                            ExpressionStmt(
                                VariableDeclarationExpr(
                                    NodeList(Modifier.finalModifier()),
                                    NodeList(VariableDeclarator(ClassOrInterfaceType(null, "Object"), tmpName, expr.clone())),
                                ),
                            ),
                        )
                        NameExpr(tmpName)
                    }
                    val castDecl = makeCastDecl(targetType, varName, recv.clone(), isFinal)
                    val ifRepl = IfStmt(
                        InstanceOfExpr(recv.clone(), targetType.clone()),
                        BlockStmt(NodeList(castDecl, thenRet)),
                        BlockStmt(NodeList(elseRet)),
                    )
                    retStmt.replace(ifRepl)
                    changes += Change(rel, line, "Downlevel Java 16 ternary pattern-matching 'return $pattern ? ... : ...' to Java 8 if/else", "return ... instanceof $pattern ? ... : ...", "if (... instanceof ${targetType.asString()}) { ... }", Confidence.HIGH, RULE_PATTERN_INSTANCEOF)
                    continue
                }
            }

            refusedNodes[inst] = true
            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 16+ pattern-matching instanceof '$pattern' cannot be auto-backported to Java 8"
        }
    }

    private fun findPureAndChainNoElseIf(inst: InstanceOfExpr): IfStmt? {
        var cur: Node = inst
        while (true) {
            val p = cur.parentNode.orElse(null) ?: return null
            when {
                p is EnclosedExpr -> cur = p
                p is BinaryExpr && p.operator == BinaryExpr.Operator.AND -> cur = p
                p is IfStmt && p.condition === cur && !p.elseStmt.isPresent -> return p
                else -> return null
            }
        }
    }

    private fun flattenPureAndTerms(expr: Expression): List<Expression> = when {
        expr is EnclosedExpr -> flattenPureAndTerms(expr.inner)
        expr is BinaryExpr && expr.operator == BinaryExpr.Operator.AND ->
            flattenPureAndTerms(expr.left) + flattenPureAndTerms(expr.right)
        else -> listOf(expr)
    }

    private fun joinAndTerms(terms: List<Expression>): Expression =
        terms.map { it.clone() }.reduce { acc, rhs -> BinaryExpr(acc, rhs, BinaryExpr.Operator.AND) }

    private fun rewriteDirectIfInstanceOf(
        ifStmt: IfStmt,
        receiver: Expression,
        targetType: ReferenceType,
        varName: String,
        isFinal: Boolean = false,
    ) {
        val plainCheck = InstanceOfExpr(receiver.clone(), targetType.clone())
        val castDecl = makeCastDecl(targetType, varName, receiver.clone(), isFinal)
        ifStmt.condition = plainCheck
        ifStmt.thenStmt = wrapThenWithDecl(ifStmt.thenStmt, castDecl)
    }

    private fun wrapThenWithDecl(thenStmt: Statement, castDecl: Statement): BlockStmt =
        if (thenStmt is BlockStmt) {
            val b = thenStmt.clone()
            b.statements.add(0, castDecl)
            b
        } else {
            BlockStmt(NodeList(castDecl, thenStmt.clone()))
        }

    private fun makeCastDecl(targetType: Type, varName: String, receiver: Expression, isFinal: Boolean = false): Statement {
        val castExpr = CastExpr(targetType.clone(), receiver)
        val vde = if (isFinal) {
            VariableDeclarationExpr(NodeList(Modifier.finalModifier()), NodeList(VariableDeclarator(targetType.clone(), varName, castExpr)))
        } else {
            VariableDeclarationExpr(VariableDeclarator(targetType.clone(), varName, castExpr))
        }
        return ExpressionStmt(vde)
    }

    private fun extractNegatedGuardIf(exprNode: Expression): IfStmt? {
        var cur: Node? = exprNode.parentNode.orElse(null)
        while (cur is EnclosedExpr) cur = cur.parentNode.orElse(null)
        if (cur is UnaryExpr && cur.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
            val p = cur.parentNode.orElse(null)
            if (p is IfStmt && p.condition === cur) return p
        }
        return null
    }

    private fun exprUsesName(expr: Expression, name: String): Boolean =
        expr.findAll(NameExpr::class.java).any { it.nameAsString == name }

    private fun alwaysExitsAbruptly(stmt: Statement): Boolean = when (stmt) {
        is ReturnStmt, is ThrowStmt, is BreakStmt, is ContinueStmt -> true
        is BlockStmt -> stmt.statements.lastOrNull()?.let(::alwaysExitsAbruptly) == true
        else -> false
    }

    private fun isSideEffectFreeAccess(expr: Expression): Boolean = when (expr) {
        is NameExpr, is ThisExpr -> true
        is FieldAccessExpr -> isSideEffectFreeAccess(expr.scope)
        is EnclosedExpr -> isSideEffectFreeAccess(expr.inner)
        else -> false
    }

    private fun stmtUsesName(stmt: Statement, name: String): Boolean =
        stmt.findAll(NameExpr::class.java).any { it.nameAsString == name }

    private fun downlevelSwitches(
        cu: CompilationUnit,
        rel: Path,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        // 1. SwitchExpr in return position or local-var / assignment position
        for (sw in cu.findAll(SwitchExpr::class.java).toList()) {
            if (sw.findAncestor(CompilationUnit::class.java).isEmpty) continue
            val line = sw.begin.map { it.line }.orElse(1)
            val parent = sw.parentNode.orElse(null)

            // Return position: `return switch (sel) { case A -> e1; default -> e2; };`
            if (parent is ReturnStmt && parent.expression.orElse(null) === sw) {
                val converted = convertSwitchExprToStmt(sw, mode = SwitchMode.RETURN)
                if (converted != null) {
                    parent.replace(converted)
                    changes += Change(rel, line, "Downlevel Java 14 return switch expression to Java 8 switch statement", "return switch (...)", "switch (...)", Confidence.HIGH, RULE_SWITCH_DOWNLEVEL)
                    continue
                }
            }

            // Assignment statement: `x = switch (sel) { ... };`
            if (parent is AssignExpr && parent.operator == AssignExpr.Operator.ASSIGN && parent.value === sw) {
                val exprStmt = parent.parentNode.orElse(null) as? ExpressionStmt
                if (exprStmt != null && isSideEffectFreeAccess(parent.target)) {
                    val converted = convertSwitchExprToStmt(sw, mode = SwitchMode.ASSIGN(parent.target.clone()))
                    if (converted != null) {
                        exprStmt.replace(converted)
                        changes += Change(rel, line, "Downlevel Java 14 assigned switch expression to Java 8 switch statement", "= switch (...)", "switch (...)", Confidence.HIGH, RULE_SWITCH_DOWNLEVEL)
                        continue
                    }
                }
            }

            // Local variable initializer: `T x = switch (sel) { ... };` inside a BlockStmt
            if (parent is VariableDeclarator && parent.initializer.orElse(null) === sw) {
                val vde = parent.parentNode.orElse(null) as? VariableDeclarationExpr
                val exprStmt = vde?.parentNode?.orElse(null) as? ExpressionStmt
                val block = exprStmt?.parentNode?.orElse(null) as? BlockStmt
                if (vde != null && vde.variables.size == 1 && block != null && hasDefaultEntry(sw.entries)) {
                    val varName = parent.nameAsString
                    val converted = convertSwitchExprToStmt(sw, mode = SwitchMode.ASSIGN(NameExpr(varName)))
                    if (converted != null) {
                        val idx = block.statements.indexOf(exprStmt)
                        val declOnly = VariableDeclarationExpr(
                            NodeList(vde.modifiers.map { it.clone() }),
                            NodeList(VariableDeclarator(parent.type.clone(), varName)),
                        )
                        block.statements[idx] = ExpressionStmt(declOnly)
                        block.statements.add(idx + 1, converted)
                        changes += Change(rel, line, "Downlevel Java 14 variable-init switch expression to Java 8 switch statement", "$varName = switch (...)", "switch (...)", Confidence.HIGH, RULE_SWITCH_DOWNLEVEL)
                        continue
                    }
                }
            }

            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 14+ switch expression cannot be auto-backported to Java 8"
        }

        // 2. Arrow SwitchStmt entries: `case A, B -> stmt;` -> `case A: case B: { stmt; break; }`
        for (sw in cu.findAll(SwitchStmt::class.java)) {
            val arrowEntries = sw.entries.filter { it.type != SwitchEntry.Type.STATEMENT_GROUP }
            if (arrowEntries.isEmpty()) continue
            val line = sw.begin.map { it.line }.orElse(1)
            val newEntries = NodeList<SwitchEntry>()
            var ok = true
            for (entry in sw.entries) {
                if (entry.type == SwitchEntry.Type.STATEMENT_GROUP) {
                    newEntries.add(entry.clone())
                    continue
                }
                if (entry.findAll(YieldStmt::class.java).isNotEmpty()) {
                    ok = false
                    break
                }
                val bodyStmts = NodeList<Statement>()
                val rawStmts = entry.statements
                if (rawStmts.size == 1 && rawStmts[0] is BlockStmt) {
                    bodyStmts.add(rawStmts[0].clone())
                } else {
                    val blk = BlockStmt()
                    for (s in rawStmts) blk.addStatement(s.clone())
                    bodyStmts.add(blk)
                }
                val lastRaw = rawStmts.lastOrNull()
                if (lastRaw == null || !alwaysExitsAbruptly(lastRaw)) {
                    bodyStmts.add(BreakStmt())
                }
                addClassicEntries(newEntries, entry.labels, bodyStmts)
            }
            if (ok) {
                sw.entries = newEntries
                changes += Change(rel, line, "Downlevel Java 14 arrow switch statement to Java 8 classic switch", "case ... ->", "case ...:", Confidence.HIGH, RULE_SWITCH_DOWNLEVEL)
            } else {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 14+ arrow switch statement with yield cannot be auto-backported to Java 8"
            }
        }

        // 3. Final safety check: any remaining non-classic SwitchEntry fails closed
        for (entry in cu.findAll(SwitchEntry::class.java)) {
            if (entry.type != SwitchEntry.Type.STATEMENT_GROUP) {
                val line = entry.begin.map { it.line }.orElse(1)
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] Java 14+ arrow switch entry cannot be auto-backported to Java 8"
            }
        }
    }

    private sealed class SwitchMode {
        object RETURN : SwitchMode()
        data class ASSIGN(val target: Expression) : SwitchMode()
    }

    private fun hasDefaultEntry(entries: NodeList<SwitchEntry>): Boolean =
        entries.any { it.labels.isEmpty() }

    private fun convertSwitchExprToStmt(sw: SwitchExpr, mode: SwitchMode): SwitchStmt? {
        val outEntries = NodeList<SwitchEntry>()
        for (entry in sw.entries) {
            if (entry.type == SwitchEntry.Type.STATEMENT_GROUP) return null
            val stmts = NodeList<Statement>()
            when (entry.type) {
                SwitchEntry.Type.EXPRESSION -> {
                    val exprStmt = entry.statements.singleOrNull() as? ExpressionStmt ?: return null
                    val valueExpr = exprStmt.expression.clone()
                    when (mode) {
                        is SwitchMode.RETURN -> stmts.add(ReturnStmt(valueExpr))
                        is SwitchMode.ASSIGN -> {
                            stmts.add(ExpressionStmt(AssignExpr(mode.target.clone(), valueExpr, AssignExpr.Operator.ASSIGN)))
                            stmts.add(BreakStmt())
                        }
                    }
                }
                SwitchEntry.Type.THROWS_STATEMENT -> {
                    val throwStmt = entry.statements.singleOrNull() as? ThrowStmt ?: return null
                    stmts.add(throwStmt.clone())
                }
                SwitchEntry.Type.BLOCK -> {
                    val blk = (entry.statements.singleOrNull() as? BlockStmt)?.clone() ?: return null
                    val yields = blk.findAll(YieldStmt::class.java)
                    if (yields.isEmpty() && !alwaysExitsAbruptly(blk)) return null
                    for (ys in yields) {
                        val valExpr = ys.expression.clone()
                        when (mode) {
                            is SwitchMode.RETURN -> ys.replace(ReturnStmt(valExpr))
                            is SwitchMode.ASSIGN -> {
                                val p = ys.parentNode.orElse(null) as? BlockStmt ?: return null
                                val yi = p.statements.indexOf(ys)
                                p.statements[yi] = ExpressionStmt(AssignExpr(mode.target.clone(), valExpr, AssignExpr.Operator.ASSIGN))
                                p.statements.add(yi + 1, BreakStmt())
                            }
                        }
                    }
                    stmts.add(blk)
                }
                else -> return null
            }
            addClassicEntries(outEntries, entry.labels, stmts)
        }
        return SwitchStmt(sw.selector.clone(), outEntries)
    }

    private fun addClassicEntries(
        outEntries: NodeList<SwitchEntry>,
        labels: NodeList<Expression>,
        bodyStmts: NodeList<Statement>,
    ) {
        if (labels.size <= 1) {
            outEntries.add(SwitchEntry(NodeList(labels.map { it.clone() }), SwitchEntry.Type.STATEMENT_GROUP, bodyStmts))
        } else {
            // Java 8 does not support multi-label `case A, B:` — emit stacked `case A: case B:`
            for (i in 0 until labels.size - 1) {
                outEntries.add(SwitchEntry(NodeList(labels[i].clone()), SwitchEntry.Type.STATEMENT_GROUP, NodeList()))
            }
            outEntries.add(SwitchEntry(NodeList(labels.last().clone()), SwitchEntry.Type.STATEMENT_GROUP, bodyStmts))
        }
    }
}
