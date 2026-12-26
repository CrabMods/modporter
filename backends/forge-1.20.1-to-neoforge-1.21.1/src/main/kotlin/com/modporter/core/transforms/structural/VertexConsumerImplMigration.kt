package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ContinueStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.stmt.ThrowStmt
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/**
 * Migrates direct 1.20.1 `VertexConsumer` delegating implementations to the 1.21.1 interface.
 */
internal fun StructuralRefactorPass.migrateLegacyVertexConsumerImplementations(source: String): String {
    if (!source.contains("VertexConsumer")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val typing = SourceValueTypes(this, source)
    LexicalPreservingPrinter.setup(unit)
    var changed = false

    val paramKinds: (MethodDeclaration) -> List<String> = { m ->
        m.parameters.map { it.typeAsString }
    }
    for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
        val implementsVertexConsumer = decl.implementedTypes.any {
            typing.isTypeName(it.nameWithScope, "com.mojang.blaze3d.vertex.VertexConsumer")
        }
        if (!implementsVertexConsumer) continue
        var classChanged = false
        for (method in decl.methods.toList()) {
            val params = paramKinds(method)
            when {
                method.nameAsString == "vertex" && params == listOf("double", "double", "double") -> {
                    method.setName("addVertex")
                    method.parameters.forEach { it.setType(PrimitiveType.floatType()) }
                    classChanged = true
                }
                method.nameAsString == "color" && (params == listOf("int", "int", "int", "int") || params == listOf("float", "float", "float", "float")) -> {
                    method.setName("setColor")
                    classChanged = true
                }
                method.nameAsString == "uv" && params == listOf("float", "float") -> {
                    method.setName("setUv")
                    classChanged = true
                }
                method.nameAsString == "overlayCoords" && params == listOf("int", "int") -> {
                    method.setName("setUv1")
                    classChanged = true
                }
                method.nameAsString == "uv2" && params == listOf("int", "int") -> {
                    method.setName("setUv2")
                    classChanged = true
                }
                method.nameAsString == "normal" && params == listOf("float", "float", "float") -> {
                    method.setName("setNormal")
                    classChanged = true
                }
                method.nameAsString == "endVertex" && params.isEmpty() && method.type.isVoidType -> {
                    method.remove()
                    classChanged = true
                }
                method.nameAsString == "defaultColor" && params == listOf("int", "int", "int", "int") && method.type.isVoidType -> {
                    method.remove()
                    classChanged = true
                }
                method.nameAsString == "unsetDefaultColor" && params.isEmpty() && method.type.isVoidType -> {
                    method.remove()
                    classChanged = true
                }
            }
        }
        if (classChanged) {
            for (call in decl.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "overlayCoords" && call.arguments.size == 2) {
                    call.setName("setUv1")
                }
            }
            changed = true
        }
    }
    return if (changed) LexicalPreservingPrinter.print(unit) else source
}

/**
 * Rewrites `selectionList.setLeftPos(x)` -> `selectionList.setX(x)` when the receiver type is a
 * subclass of `AbstractSelectionList` / `ObjectSelectionList` / `ContainerObjectSelectionList`.
 */
internal fun StructuralRefactorPass.migrateSelectionListSetLeftPosCalls(
    source: String,
    javaInheritanceIndex: JavaInheritanceIndex = JavaInheritanceIndex.EMPTY
): String {
    if (!source.contains(".setLeftPos(")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val typing = SourceValueTypes(this, source)
    val selectionListBases = setOf(
        "AbstractSelectionList",
        "ObjectSelectionList",
        "ContainerObjectSelectionList",
        "net.minecraft.client.gui.components.AbstractSelectionList",
        "net.minecraft.client.gui.components.ObjectSelectionList",
        "net.minecraft.client.gui.components.ContainerObjectSelectionList"
    )
    val lineStarts = buildList {
        add(0)
        source.forEachIndexed { index, ch -> if (ch == '\n') add(index + 1) }
    }
    fun offsetOf(node: com.github.javaparser.ast.Node): Int =
        node.range.map { lineStarts[it.begin.line - 1] + it.begin.column - 1 }.orElse(0)

    fun isSelectionListType(rawType: String): Boolean {
        val clean = rawType.substringBefore('<').trim()
        if (clean in selectionListBases || clean.substringAfterLast('.') in selectionListBases) return true
        return javaInheritanceIndex.inherits(clean, setOf("AbstractSelectionList", "ObjectSelectionList", "ContainerObjectSelectionList")) ||
            javaInheritanceIndex.inherits(clean.substringAfterLast('.'), setOf("AbstractSelectionList", "ObjectSelectionList", "ContainerObjectSelectionList"))
    }

    val nestedSelectionLists = unit.findAll(ClassOrInterfaceDeclaration::class.java)
        .filter { cls -> cls.extendedTypes.any { isSelectionListType(it.nameWithScope) } }
        .map { it.nameAsString }
        .toSet()

    var changed = false
    LexicalPreservingPrinter.setup(unit)
    for (call in unit.findAll(MethodCallExpr::class.java)) {
        if (call.nameAsString != "setLeftPos" || call.arguments.size != 1) continue
        val receiver = call.scope.orElse(null) ?: continue
        val rawType = typing.typeOf(receiver.toString(), offsetOf(receiver)) ?: continue
        val simple = rawType.substringBefore('<').substringAfterLast('.').trim()
        if (isSelectionListType(rawType) || simple in nestedSelectionLists) {
            call.setName("setX")
            changed = true
        }
    }
    return if (changed) LexicalPreservingPrinter.print(unit) else source
}

/**
 * Rewrites `varName.isCorrectToolForDrops(state)` to `varName.isCorrectToolForDrops(stack, state)`
 * after a negated `instanceof` guard `if (... || !(stack.getItem() instanceof Subtype varName)) return;`.
 */
internal fun StructuralRefactorPass.migrateNegatedInstanceOfIsCorrectToolForDrops(source: String): String {
    if (!source.contains("isCorrectToolForDrops(") || !source.contains("instanceof")) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val itemSubtypes = setOf(
        "DiggerItem", "TieredItem", "PickaxeItem", "AxeItem", "ShovelItem", "HoeItem", "SwordItem", "ShearsItem",
        "net.minecraft.world.item.DiggerItem", "net.minecraft.world.item.TieredItem",
        "net.minecraft.world.item.PickaxeItem", "net.minecraft.world.item.AxeItem",
        "net.minecraft.world.item.ShovelItem", "net.minecraft.world.item.HoeItem",
        "net.minecraft.world.item.SwordItem", "net.minecraft.world.item.ShearsItem"
    )
    fun exits(statement: Statement): Boolean = when (statement) {
        is ReturnStmt, is ThrowStmt, is ContinueStmt -> true
        is BlockStmt -> statement.statements.size == 1 && exits(statement.statements.single())
        else -> false
    }
    fun collectNegatedItemGuards(expr: Expression, out: MutableList<Pair<String, Expression>>) {
        var cur = expr
        while (cur is EnclosedExpr) cur = cur.inner
        when (cur) {
            is UnaryExpr -> if (cur.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
                var inner = cur.expression
                while (inner is EnclosedExpr) inner = inner.inner
                val test = inner as? InstanceOfExpr ?: return
                val pattern = test.pattern.orElse(null) as? TypePatternExpr ?: return
                val typeName = pattern.type.asString()
                if (typeName !in itemSubtypes && typeName.substringAfterLast('.') !in itemSubtypes) return
                val getItemCall = test.expression as? MethodCallExpr ?: return
                if (getItemCall.nameAsString != "getItem" || getItemCall.arguments.isNotEmpty()) return
                val stackExpr = getItemCall.scope.orElse(null) ?: return
                out += pattern.nameAsString to stackExpr
            }
            is BinaryExpr -> if (cur.operator == BinaryExpr.Operator.OR) {
                collectNegatedItemGuards(cur.left, out)
                collectNegatedItemGuards(cur.right, out)
            }
        }
    }

    var changed = false
    LexicalPreservingPrinter.setup(unit)
    for (ifStmt in unit.findAll(IfStmt::class.java)) {
        if (ifStmt.elseStmt.isPresent || !exits(ifStmt.thenStmt)) continue
        val block = ifStmt.parentNode.orElse(null) as? BlockStmt ?: continue
        val guards = mutableListOf<Pair<String, Expression>>()
        collectNegatedItemGuards(ifStmt.condition, guards)
        if (guards.isEmpty()) continue
        val guardIndex = block.statements.indexOf(ifStmt)
        if (guardIndex < 0) continue
        val guardMap = guards.toMap()
        for (idx in (guardIndex + 1) until block.statements.size) {
            for (call in block.statements[idx].findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "isCorrectToolForDrops" || call.arguments.size != 1) continue
                val receiver = call.scope.orElse(null) as? NameExpr ?: continue
                val stackExpr = guardMap[receiver.nameAsString] ?: continue
                val stateArg = call.arguments[0].clone()
                call.arguments.clear()
                call.addArgument(stackExpr.clone())
                call.addArgument(stateArg)
                changed = true
            }
        }
    }
    return if (changed) LexicalPreservingPrinter.print(unit) else source
}
