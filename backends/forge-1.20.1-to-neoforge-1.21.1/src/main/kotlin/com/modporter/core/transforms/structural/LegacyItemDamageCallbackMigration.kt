package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.transforms.util.JavaProjectIndex
import com.modporter.core.transforms.util.JavaSourceText
import com.modporter.mapping.TargetMembers
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Forge 1.20.1 `IForgeItem#damageItem(ItemStack, int, T, Consumer<T>)` changed its callback
 * parameter to `Consumer<Item>` on NeoForge 1.21.1 `IItemExtension#damageItem`
 * (`<T extends LivingEntity> int damageItem(ItemStack, int, T, Consumer<Item>)`).
 *
 * When the override ignores the callback, forwards it only to `super.damageItem(...)`, or
 * invokes `onBroken.accept(entity)` on the 3rd parameter (rewritten to `stack.getItem()`), the
 * migration is lossless. Any other use of the `Consumer<T>` parameter (such as passing it to a
 * helper expecting `Consumer<T>` or calling it on another value) is refused explicitly so no
 * silent semantic break is introduced.
 */
internal object LegacyItemDamageCallbackMigration {
    const val RULE_ID = "forge-1.20.1-to-neoforge-1.21.1.structural.item-damage-callback"
    private const val ITEM = "net.minecraft.world.item.Item"
    private const val ITEM_EXTENSION = "net.neoforged.neoforge.common.extensions.IItemExtension"
    private const val FORGE_ITEM = "net.minecraftforge.common.extensions.IForgeItem"
    private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"

    data class Result(val changes: List<Change>, val errors: List<String>) {
        companion object {
            val EMPTY = Result(emptyList(), emptyList())
        }
    }

    fun migrate(pass: StructuralRefactorPass, projectDir: Path, dryRun: Boolean): Result {
        val srcDir = projectDir.resolve("src/main/java")
        if (!Files.isDirectory(srcDir)) return Result.EMPTY
        val files = JavaSourceText.walkJavaSourceRoots(srcDir).use { paths ->
            paths.filter { it.extension == "java" }.toList()
        }
        if (files.isEmpty()) return Result.EMPTY
        val index = JavaProjectIndex.build(files)
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        for (file in files) {
            val source = runCatching { file.readText() }.getOrNull() ?: continue
            if (!source.contains("damageItem") || !source.contains("Consumer<")) continue
            val unit = parser.parse(source).result.orElse(null) ?: continue
            val typing = SourceValueTypes(pass, source)
            val namespace = unit.packageDeclaration.map { it.nameAsString }.orElse("")
            LexicalPreservingPrinter.setup(unit)

            var changed = false
            var needsItemImport = false
            var firstLine = Int.MAX_VALUE

            for (method in unit.findAll(MethodDeclaration::class.java)) {
                if (method.nameAsString != "damageItem" || method.isStatic || method.parameters.size != 4) continue
                val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                if (!inheritsItemOrExtension(owner, unit, namespace, typing, pass, index)) continue

                val stackParam = method.parameters[0]
                val amountParam = method.parameters[1]
                val entityParam = method.parameters[2]
                val callbackParam = method.parameters[3]

                if (!typing.isTypeName(stackParam.type.asString(), "net.minecraft.world.item.ItemStack")) continue
                if (amountParam.type.asString() != "int") continue

                val typeParamName = matchingLivingEntityTypeParam(method, owner, unit, namespace, typing) ?: continue
                if (entityParam.type.asString() != typeParamName) continue

                val callbackType = callbackParam.type as? ClassOrInterfaceType ?: continue
                if (!isConsumerOf(callbackType, typeParamName, typing)) continue

                val body = method.body.orElse(null)
                if (body == null) {
                    // Abstract override signature on an Item/IItemExtension subtype: update signature cleanly.
                    callbackType.setTypeArguments(parser.parseClassOrInterfaceType("Item").result.orElseThrow())
                    changed = true
                    needsItemImport = true
                    firstLine = minOf(firstLine, method.begin.map { it.line }.orElse(1))
                    continue
                }

                val callbackName = callbackParam.nameAsString
                val entityName = entityParam.nameAsString
                val stackName = stackParam.nameAsString
                val references = unshadowedNameReferences(body, callbackName)

                val acceptCallsToRewrite = mutableListOf<MethodCallExpr>()
                var lossless = true
                for (ref in references) {
                    val parent = ref.parentNode.orElse(null)
                    if (parent is MethodCallExpr) {
                        val isSuperForward = parent.nameAsString == "damageItem" &&
                            parent.scope.orElse(null) is SuperExpr &&
                            parent.arguments.size == 4 &&
                            parent.arguments[3] === ref
                        val isAcceptEntity = parent.nameAsString == "accept" &&
                            parent.scope.orElse(null) === ref &&
                            parent.arguments.size == 1 &&
                            (parent.arguments[0] as? NameExpr)?.nameAsString == entityName
                        if (isSuperForward) {
                            continue
                        } else if (isAcceptEntity) {
                            acceptCallsToRewrite += parent
                            continue
                        }
                    }
                    lossless = false
                    break
                }

                if (!lossless) {
                    val rel = projectDir.relativize(file).invariantSeparatorsPathString
                    errors += "[NON_LOSSLESS_FEATURE] Cannot losslessly migrate IItemExtension#damageItem callback in $rel: " +
                        "parameter '$callbackName' of type Consumer<$typeParamName> is used beyond super forwarding or $callbackName.accept($entityName)"
                    continue
                }

                callbackType.setTypeArguments(parser.parseClassOrInterfaceType("Item").result.orElseThrow())
                for (acceptCall in acceptCallsToRewrite) {
                    acceptCall.setArgument(0, parser.parseExpression<com.github.javaparser.ast.expr.Expression>("$stackName.getItem()").result.orElseThrow())
                }
                changed = true
                needsItemImport = true
                firstLine = minOf(firstLine, method.begin.map { it.line }.orElse(1))
            }

            if (!changed) continue
            var printed = LexicalPreservingPrinter.print(unit)
            if (needsItemImport) {
                printed = JavaSourceText.addImport(printed, ITEM)
            }
            check(parser.parse(printed).isSuccessful) { "LegacyItemDamageCallbackMigration emitted invalid Java: $file" }
            if (!dryRun) file.writeText(printed)
            changes += Change(
                file = file,
                line = if (firstLine == Int.MAX_VALUE) 1 else firstLine,
                description = "Migrate IItemExtension#damageItem callback parameter from Consumer<T> to Consumer<Item>",
                before = "damageItem(ItemStack, int, T, Consumer<T>)",
                after = "damageItem(ItemStack, int, T, Consumer<Item>)",
                confidence = Confidence.HIGH,
                ruleId = RULE_ID
            )
        }

        return Result(changes, errors)
    }

    private fun resolveTypeFqn(
        raw: String,
        unit: com.github.javaparser.ast.CompilationUnit,
        namespace: String
    ): String? {
        val clean = raw.substringBefore('<').trim()
        if (clean.contains('.')) return clean
        unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == clean }
            ?.let { return it.nameAsString }
        for (imp in unit.imports) {
            if (!imp.isStatic && imp.isAsterisk) {
                val candidate = "${imp.nameAsString}.$clean"
                if (TargetMembers.hasClass(candidate)) return candidate
            }
        }
        if (namespace.isNotBlank()) {
            val samePkg = "$namespace.$clean"
            if (TargetMembers.hasClass(samePkg)) return samePkg
        }
        return null
    }

    private fun inheritsItemOrExtension(
        owner: ClassOrInterfaceDeclaration,
        unit: com.github.javaparser.ast.CompilationUnit,
        namespace: String,
        typing: SourceValueTypes,
        pass: StructuralRefactorPass,
        index: JavaProjectIndex
    ): Boolean {
        val owners = mutableListOf(owner.nameAsString)
        var parentNode = owner.parentNode.orElse(null)
        while (parentNode != null) {
            if (parentNode is TypeDeclaration<*>) owners += parentNode.nameAsString
            parentNode = parentNode.parentNode.orElse(null)
        }
        val fqn = (listOf(namespace) + owners.asReversed()).filter { it.isNotBlank() }.joinToString(".")
        var ancestor: String? = fqn
        val seen = mutableSetOf<String>()
        while (ancestor != null && seen.add(ancestor) && !TargetMembers.hasClass(ancestor)) {
            ancestor = pass.projectValueFacts.parents[ancestor] ?: pass.projectParents[ancestor]
        }
        if (ancestor != null && (TargetMembers.inheritsFrom(ancestor, ITEM) || TargetMembers.inheritsFrom(ancestor, ITEM_EXTENSION))) {
            return true
        }

        // Fallback to direct extends/implements + JavaProjectIndex hierarchy walk (for standalone pass tests).
        var currentSimple: String? = owner.nameAsString
        val seenSimple = mutableSetOf<String>()
        while (currentSimple != null && seenSimple.add(currentSimple)) {
            val decl = index.declaration(currentSimple)
            val extNames = if (currentSimple == owner.nameAsString) {
                owner.extendedTypes.map { it.nameWithScope } + owner.implementedTypes.map { it.nameWithScope }
            } else {
                listOfNotNull(decl?.directSuper) + decl?.interfaces.orEmpty()
            }
            for (raw in extNames) {
                if (typing.isTypeName(raw, ITEM) ||
                    typing.isTypeName(raw, ITEM_EXTENSION) ||
                    typing.isTypeName(raw, FORGE_ITEM)
                ) {
                    return true
                }
                val resolved = resolveTypeFqn(raw, unit, namespace)
                if (resolved != null && TargetMembers.hasClass(resolved) &&
                    (TargetMembers.inheritsFrom(resolved, ITEM) || TargetMembers.inheritsFrom(resolved, ITEM_EXTENSION))
                ) {
                    return true
                }
            }
            currentSimple = if (currentSimple == owner.nameAsString) {
                owner.extendedTypes.firstOrNull()?.nameAsString
            } else {
                decl?.directSuper
            }
        }
        return false
    }

    private fun matchingLivingEntityTypeParam(
        method: MethodDeclaration,
        owner: ClassOrInterfaceDeclaration,
        unit: com.github.javaparser.ast.CompilationUnit,
        namespace: String,
        typing: SourceValueTypes
    ): String? {
        val candidates = method.typeParameters + owner.typeParameters
        for (tp in candidates) {
            val bounds = tp.typeBound
            if (bounds.any { bound ->
                    val raw = bound.nameWithScope
                    typing.isTypeName(raw, LIVING_ENTITY) ||
                        (resolveTypeFqn(raw, unit, namespace)?.let { TargetMembers.hasClass(it) && TargetMembers.inheritsFrom(it, LIVING_ENTITY) } == true)
                }) {
                return tp.nameAsString
            }
        }
        return null
    }

    private fun isConsumerOf(
        type: ClassOrInterfaceType,
        typeArgName: String,
        typing: SourceValueTypes
    ): Boolean {
        val raw = type.nameWithScope
        val isConsumer = raw == "Consumer" ||
            raw == "java.util.function.Consumer" ||
            typing.isTypeName(raw, "java.util.function.Consumer")
        if (!isConsumer) return false
        val args = type.typeArguments.orElse(null) ?: return false
        return args.size == 1 && args[0].asString() == typeArgName
    }

    private fun unshadowedNameReferences(root: Node, name: String): List<NameExpr> {
        return root.findAll(NameExpr::class.java).filter { expr ->
            expr.nameAsString == name && !isShadowed(expr, root, name)
        }
    }

    private fun isShadowed(expr: NameExpr, boundary: Node, name: String): Boolean {
        var current: Node? = expr.parentNode.orElse(null)
        while (current != null && current !== boundary) {
            when (current) {
                is LambdaExpr -> if (current.parameters.any { it.nameAsString == name }) return true
                is CatchClause -> if (current.parameter.nameAsString == name) return true
                is MethodDeclaration -> if (current.parameters.any { it.nameAsString == name }) return true
            }
            if (current is com.github.javaparser.ast.stmt.BlockStmt) {
                val exprStart = expr.begin.orElse(null)
                val declaresBefore = current.statements.any { stmt ->
                    val stmtStart = stmt.begin.orElse(null)
                    stmtStart != null && exprStart != null && stmtStart.isBefore(exprStart) &&
                        stmt.findAll(VariableDeclarator::class.java).any { it.nameAsString == name && it.findAncestor(com.github.javaparser.ast.stmt.BlockStmt::class.java).orElse(null) === current }
                }
                if (declaresBefore) return true
            }
            current = current.parentNode.orElse(null)
        }
        return false
    }
}
