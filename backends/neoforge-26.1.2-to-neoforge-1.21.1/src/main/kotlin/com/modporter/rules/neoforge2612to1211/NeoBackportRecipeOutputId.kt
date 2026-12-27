package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.TypeParameter
import java.nio.file.Path

/**
 * Both NeoForge RecipeOutput patches forward their three arguments and a fresh empty
 * condition array. 26.1.2.126 takes ResourceKey<Recipe<?>>; 21.1.230 takes ResourceLocation.
 * Retain the actual key factory (including registry evaluation and interning) and read
 * the entry on that key. This is NOT a simplification to the original ID expression.
 */
internal object NeoBackportRecipeOutputId {
    const val SECTION = "backport-recipe-output-id"
    const val POLICY = "Pass the constructed native RECIPE key's location to three-argument RecipeOutput.accept. " +
        "Valid native IDs only; not reference identity, callback declarations, custom dispatch or DataGen validation."
    private const val OUT = "net.minecraft.data.recipes.RecipeOutput"
    private const val KEY = "net.minecraft.resources.ResourceKey"
    private const val REG = "net.minecraft.core.registries.Registries"
    private const val RECIPE = "net.minecraft.world.item.crafting.Recipe"
    private const val ADV = "net.minecraft.advancements.AdvancementHolder"
    private const val ID = "net.minecraft.resources.Identifier"
    private val native = setOf(OUT, KEY, REG, RECIPE, ADV, ID)
    private val reserved = native.map { it.substringAfterLast('.') }.toSet() + setOf("net", "ResourceLocation")

    fun candidate(text: String) = OUT in text && KEY in text && REG in text && ID in text && "accept" in text

    private fun declares(n: SimpleName): Boolean = when (n.parentNode.orElse(null)) {
        is Parameter, is VariableDeclarator, is TypeDeclaration<*>, is TypeParameter,
        is EnumConstantDeclaration, is TypePatternExpr -> true
        else -> false
    }

    private fun unambiguous(unit: CompilationUnit): Boolean =
        unit.imports.none { it.isStatic || it.isAsterisk ||
            it.name.identifier in reserved && it.nameAsString !in native } &&
            unit.imports.map { it.name.identifier }.distinct().size == unit.imports.size &&
            unit.findAll(SimpleName::class.java).none { it.identifier in reserved && declares(it) }

    fun edits(root: Path, file: Path, source: String, unit: CompilationUnit, starts: List<Int>,
              project: () -> Map<Path, CompilationUnit>): List<NeoBackportItemPredicateOwner.Edit> {
        val calls = unit.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "accept" && it.scope.orElse(null) is NameExpr && it.typeArguments.isEmpty &&
                it.arguments.size == 3 && it.getArgument(0) is MethodCallExpr
        }
        if (calls.isEmpty() || !unambiguous(unit) ||
            !unit.imports.map { it.nameAsString }.containsAll(listOf(OUT,ID))) return emptyList()
        val all = project()
        try {
            NeoBackportModelLight.requireModelSources(root, all)
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return emptyList()
        if (all[file]?.tokenRange?.orElseThrow()?.toString() != source || all.values.any { other ->
                val ns = other.packageDeclaration.orElse(null)?.nameAsString.orEmpty()
                ns == "net" || ns == "net.minecraft" || ns.startsWith("net.minecraft.") ||
                    ns == pkg && other.types.any { it.nameAsString in reserved } ||
                    other.tokenRange.orElseThrow().any { t -> "\\u" in t.text ||
                        t.text.any { it.isHighSurrogate() || Character.isIdentifierIgnorable(it) } }
            }) return emptyList()
        return calls.mapNotNull { call ->
            val key = call.getArgument(0).asMethodCallExpr()
            if (key.nameAsString != "create" || key.typeArguments.isPresent || key.arguments.size != 2 ||
                key.scope.orElse(null)?.toString() != KEY || key.getArgument(0).toString() != "$REG.RECIPE" ||
                !supported(call, key.getArgument(1), unit, all.values)) return@mapNotNull null
            val pos = key.end.orElseThrow()
            val after = starts[pos.line - 1] + pos.column
            val token = key.tokenRange.orElseThrow().toString()
            require(token.endsWith(")") && source.startsWith(token, after - token.length)) { "Recipe key token drift" }
            NeoBackportItemPredicateOwner.Edit(after - 1, ")", ").location()")
        }
    }

    private fun supported(call: MethodCallExpr, id: Expression, unit: CompilationUnit,
                          all: Collection<CompilationUnit>): Boolean {
        val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val block = stmt.parentNode.orElse(null) as? BlockStmt ?: return false
        val method = block.parentNode.orElse(null) as? MethodDeclaration ?: return false
        val out = call.scope.orElseThrow().asNameExpr().nameAsString
        val scope = generateSequence<Node>(method) { it.parentNode.orElse(null) }.toList()
        if (scope.any { it is LambdaExpr || it is EnumConstantDeclaration || it is TypeDeclaration<*> &&
                (it !is ClassOrInterfaceDeclaration || it.isInterface || it.extendedTypes.isNotEmpty() ||
                    it.implementedTypes.isNotEmpty() || !it.isTopLevelType && it.parentNode.orElse(null) !is ClassOrInterfaceDeclaration) }) return false
        if (!formal(method, out, "RecipeOutput")) return false
        val anonymous = scope.filterIsInstance<ObjectCreationExpr>().filter { it.anonymousClassBody.isPresent }
        if (id is MethodCallExpr)
            return anonymous.isEmpty() && call.getArgument(2).isNullLiteralExpr &&
                resultCarrier(method, id, call.getArgument(1), unit, all)
        if (id !is NameExpr) return false
        if (anonymous.isEmpty()) {
            if (!formal(method, id.nameAsString, "Identifier")) return false
        } else {
            // A private helper in an exact anonymous RecipeOutput may capture an enclosing ID.
            // Do not turn key-taking overrides on that object into target callback signatures.
            val obj = anonymous.singleOrNull() ?: return false
            val outer = scope.filterIsInstance<MethodDeclaration>().getOrNull(1) ?: return false
            if (!method.isPrivate || method.parentNode.orElse(null) !== obj || obj.typeAsString != "RecipeOutput" ||
                obj.scope.isPresent || obj.arguments.isNotEmpty() || obj.typeArguments.isPresent ||
                scope.filterIsInstance<MethodDeclaration>().size != 2 ||
                !formal(outer,id.nameAsString,"Identifier")) return false
        }
        val payload = call.getArgument(1) as? NameExpr ?: return false
        if (!unit.imports.any { it.nameAsString == RECIPE } || !formal(method,payload.nameAsString,"Recipe<?>"))
            return false
        val last = call.getArgument(2)
        if (last.isNullLiteralExpr) return true
        if (last !is NameExpr || unit.imports.none { it.nameAsString == ADV }) return false
        if (formal(method,last.nameAsString,"AdvancementHolder")) return true
        return block.statements.takeWhile { it !== stmt }.filterIsInstance<ExpressionStmt>().any { s ->
            val decl = s.expression as? VariableDeclarationExpr ?: return@any false
            val v = decl.variables.singleOrNull() ?: return@any false
            v.typeAsString == "AdvancementHolder" && v.nameAsString == last.nameAsString &&
                unique(method, v.nameAsString, v)
        }
    }

    private fun unique(m: MethodDeclaration, name: String, node: Node) =
        m.findAll(SimpleName::class.java).filter { it.identifier == name && declares(it) }
            .singleOrNull()?.parentNode?.orElse(null) === node

    private fun formal(m: MethodDeclaration, name: String, type: String) =
        m.parameters.any { it.nameAsString == name && it.typeAsString == type && !it.isVarArgs &&
            it.annotations.isEmpty() && unique(m,name,it) }

    // Fresh, explicitly typed nested carrier. No method-name, mod/package or file convention.
    private fun resultCarrier(m: MethodDeclaration, getter: MethodCallExpr, value: Expression,
                              unit: CompilationUnit, all: Collection<CompilationUnit>): Boolean {
        val owner = m.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (!owner.isTopLevelType || m.parameters.size != 2 || !m.type.isVoidType ||
            getter.typeArguments.isPresent || getter.arguments.isNotEmpty() || value !is FieldAccessExpr) return false
        val body = m.body.orElseThrow().statements
        if (body.size != 2) return false
        val decl = (body[0] as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return false
        val local = decl.variables.singleOrNull() ?: return false
        val init = local.initializer.orElse(null) as? ObjectCreationExpr ?: return false
        val first = init.arguments.firstOrNull() as? NameExpr ?: return false
        val result = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>().singleOrNull {
            local.typeAsString == owner.nameAsString + "." + it.nameAsString
        } ?: return false
        if (!result.isStatic || result.isInterface || result.isAbstract || result.extendedTypes.isNotEmpty() ||
            result.implementedTypes.isNotEmpty() || result.typeParameters.isNotEmpty() ||
            init.typeAsString != local.typeAsString || init.scope.isPresent || init.anonymousClassBody.isPresent ||
            init.typeArguments.isPresent || !formal(m,first.nameAsString,"Identifier") ||
            getter.scope.orElse(null)?.toString() != local.nameAsString || value.scope.toString() != local.nameAsString ||
            !unique(m,local.nameAsString,local)) return false
        val reader = result.getMethodsByName(getter.nameAsString).singleOrNull() ?: return false
        if (reader.parameters.isNotEmpty() || reader.isStatic || reader.typeAsString != "Identifier" ||
            reader.typeParameters.isNotEmpty()) return false
        val ret = reader.body.orElse(null)?.statements?.singleOrNull() as?
            com.github.javaparser.ast.stmt.ReturnStmt ?: return false
        val access = ret.expression.orElse(null) as? FieldAccessExpr ?: return false
        fun field(name: String) = result.fields.singleOrNull {
            it.isPrivate && it.isFinal && !it.isStatic && it.variables.singleOrNull()?.nameAsString == name
        }?.variables?.single()
        val stored = field(access.nameAsString) ?: return false
        if (access.scope.toString() != "this" || stored.typeAsString != "Identifier" || stored.initializer.isPresent)
            return false
        val constructor = result.constructors.singleOrNull() ?: return false
        val assign = (constructor.body.statements.firstOrNull() as? ExpressionStmt)?.expression as? AssignExpr ?: return false
        if (constructor.parameters.size != init.arguments.size || constructor.parameters.first().typeAsString != "Identifier" ||
            constructor.parameters.any { it.isVarArgs } || assign.operator != AssignExpr.Operator.ASSIGN ||
            assign.target.toString() != access.toString() ||
            assign.value.toString() != constructor.parameters.first().nameAsString) return false
        val recipe = field(value.nameAsString) ?: return false
        val payload = recipe.initializer.orElse(null) as? ObjectCreationExpr ?: return false
        if (recipe.typeAsString != payload.typeAsString || payload.scope.isPresent || payload.typeArguments.isPresent ||
            payload.anonymousClassBody.isPresent || payload.arguments.isNotEmpty()) return false

        // Require a project-owned concrete recipe, directly or via one explicit abstract base.
        fun declared(u: CompilationUnit, name: String): ClassOrInterfaceDeclaration? {
            val path = u.imports.singleOrNull { it.name.identifier == name }?.nameAsString ?: return null
            if (u.findAll(TypeDeclaration::class.java).any { it.nameAsString == name } ||
                u.findAll(TypeParameter::class.java).any { it.nameAsString == name }) return null
            val cls = all.filter { it.packageDeclaration.orElse(null)?.nameAsString == path.substringBeforeLast('.') }
                .flatMap { it.types }.filterIsInstance<ClassOrInterfaceDeclaration>()
                .singleOrNull { it.nameAsString == name } ?: return null
            if (!cls.isPublic || cls.isInterface || cls.typeParameters.isNotEmpty() ||
                !unambiguous(cls.findCompilationUnit().orElseThrow())) return null
            return cls
        }
        val concrete = declared(unit, recipe.typeAsString) ?: return false
        if (concrete.isAbstract) return false
        val base = if (concrete.extendedTypes.isEmpty()) concrete else {
            val parent = concrete.extendedTypes.singleOrNull() ?: return false
            val cls = declared(concrete.findCompilationUnit().orElseThrow(), parent.asString()) ?: return false
            if (!cls.isAbstract || cls.extendedTypes.isNotEmpty()) return false
            cls
        }
        return base.findCompilationUnit().orElseThrow().imports.any { it.nameAsString == RECIPE } &&
            base.implementedTypes.any { it.nameWithScope == "Recipe" && it.typeArguments.orElse(null)?.size == 1 }
    }
}
