package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import java.nio.file.Path

/** Additional lexical owners for built-in registry reads. Never resolve
 * arbitrary parents or change the order of buffer/registry/argument reads.
 * Records supply their own fields but inherit no member types from Record.
 * The resource and recipe hierarchies are separately pinned SDK surfaces. */
internal object Forge1192RegistryReadContext {
    private const val PACK = "net.minecraft.server.packs.resources"
    private const val CRAFT = "net.minecraft.world.item.crafting"
    private const val LISTENER = "$PACK.SimpleJsonResourceReloadListener"
    private const val RECIPE = "$CRAFT.CraftingRecipe"
    private const val SERIALIZER = "$CRAFT.RecipeSerializer"
    private const val BUF = "net.minecraft.network.FriendlyByteBuf"
    private const val MOB = "net.minecraft.world.effect.MobEffect"
    private const val ITEM = "net.minecraft.world.item.Item"

    private const val GUI = "net.minecraft.client.gui"
    private const val SCREEN = "$GUI.screens.inventory.AbstractContainerScreen"
    private const val BLOCK_ITEM = "net.minecraft.world.item.BlockItem"
    private const val LOCATION = "net.minecraft.resources.ResourceLocation"

    // Concrete class and interface paths on both SDKs. The 1.19.2 listener
    // graph includes GuiComponent/Widget; 1.20.1 exposes TabOrderedElement
    // and Renderable. None declares a field or member type called net.
    private val screenFamilies = setOf(
        SCREEN, "$GUI.screens.Screen", "$GUI.screens.inventory.MenuAccess",
        "$GUI.components.events.AbstractContainerEventHandler", "$GUI.components.events.ContainerEventHandler",
        "$GUI.components.events.GuiEventListener", "$GUI.components.TabOrderedElement",
        "$GUI.components.Renderable", "$GUI.GuiComponent", "$GUI.components.Widget", "java.lang.Object",
        BLOCK_ITEM, "net.minecraft.world.level.block.Block", "net.minecraft.core.DefaultedRegistry", LOCATION,
    )

    private const val MENU = "net.minecraft.world.inventory.AbstractContainerMenu"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val BUILT_INS = "net.minecraft.core.registries.BuiltInRegistries"
    private val menuFamilies = setOf(
        MENU, STACK, ITEM, BLOCK_ITEM, "net.minecraft.world.level.block.Block", LOCATION,
        "net.minecraft.core.DefaultedRegistry", "java.lang.Object",
    )

    private val scopes = setOf(LISTENER, RECIPE, SERIALIZER, BUF)
    private val aliases = scopes.map { it.substringAfterLast('.') }.toSet()
    private val resourceFamilies = setOf(
        LISTENER, "$PACK.SimplePreparableReloadListener", "$PACK.PreparableReloadListener",
    )
    private val craftFamilies = setOf(
        RECIPE, SERIALIZER, "$CRAFT.Recipe", "net.minecraftforge.common.extensions.IForgeRecipeSerializer",
        BUF, "net.minecraftforge.common.extensions.IForgeFriendlyByteBuf", "net.minecraft.core.IdMap",
        "net.minecraft.core.DefaultedRegistry", ITEM,
    )
    private val recordFamilies = setOf("java.lang.Record", "java.lang.Object")

    // The only extra on-demand packages considered are the pinned JDK and
    // Gson packages, checked to have none of the admitted lexical names.
    private fun nativeType(unit: CompilationUnit, type: ClassOrInterfaceType, owner: String): Boolean {
        val brief = owner.substringAfterLast('.')
        if (type.nameWithScope != brief) return false
        val exact = unit.imports.filter { !it.isAsterisk && it.name.identifier == brief }
        if (exact.isNotEmpty()) return exact.size == 1 && !exact.single().isStatic && exact.single().nameAsString == owner
        val pkg = owner.substringBeforeLast('.')
        if (pkg != PACK && pkg != CRAFT) return false
        val stars = unit.imports.filter { it.isAsterisk }
        return stars.count { it.nameAsString == pkg } == 1 &&
            stars.all { !it.isStatic && it.nameAsString in setOf(pkg, "java.util", "com.google.gson") }
    }

    private fun registryQuery(call: MethodCallExpr, field: FieldAccessExpr): Boolean =
        call.scope.orElse(null) === field && call.arguments.size == 1 &&
            !call.arguments[0].isNullLiteralExpr && call.nameAsString in setOf("get", "containsKey")

    private fun bufferCall(
        unit: CompilationUnit, method: MethodDeclaration, call: MethodCallExpr, field: FieldAccessExpr,
    ): Boolean {
        val arity = when (call.nameAsString) {
            "readById" -> 1
            "writeId" -> 2
            else -> return false
        }
        if (call.arguments.size != arity || call.arguments.first() !== field) return false
        val arg = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return false
        val param = method.parameters.singleOrNull { it.nameAsString == arg } ?: return false
        if (param.isVarArgs || method.findAll(Parameter::class.java).any { it !== param && it.nameAsString == arg } ||
            method.findAll(VariableDeclarator::class.java).any { it.nameAsString == arg } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == arg }) return false
        val declared = param.type as? ClassOrInterfaceType ?: return false
        return !declared.typeArguments.isPresent && nativeType(unit, declared, BUF)
    }

    private fun concrete(type: ClassOrInterfaceDeclaration): Boolean =
        !type.isInterface && type.typeParameters.isEmpty()

    private fun codecOwners(
        unit: CompilationUnit, inner: ClassOrInterfaceDeclaration, outer: ClassOrInterfaceDeclaration,
    ): Boolean {
        if (!concrete(inner) || !inner.isStatic || inner.extendedTypes.isNotEmpty() ||
            !concrete(outer) || outer.extendedTypes.isNotEmpty() || outer.parentNode.orElse(null) !== unit) return false
        val codec = inner.implementedTypes.singleOrNull() ?: return false
        val result = codec.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return false
        val recipe = outer.implementedTypes.singleOrNull() ?: return false
        return result.nameWithScope == outer.nameAsString && !result.typeArguments.isPresent &&
            nativeType(unit, codec, SERIALIZER) && !recipe.typeArguments.isPresent &&
            nativeType(unit, recipe, RECIPE)
    }

    /** Keep the precise registry read, including its position before the
     * (possibly virtual) getBlock invocation. No conversion of the getter,
     * no substitute lookup and no assumption that its result is non-null. */
    private fun screenKey(unit: CompilationUnit, field: FieldAccessExpr): Set<String>? {
        if (field.nameAsString != "BLOCK" ||
            field.scope.tokenRange.orElse(null)?.toString() != "net.minecraft.core.registries.BuiltInRegistries" ||
            unit.imports.any { it.isStatic || it.isAsterisk || it.name.identifier == "net" } ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }) return null
        val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (call.scope.orElse(null) !== field || call.nameAsString != "getKey" || call.typeArguments.isPresent)
            return null
        val getter = call.arguments.singleOrNull() as? MethodCallExpr ?: return null
        if (getter.nameAsString != "getBlock" || getter.typeArguments.isPresent || getter.arguments.isNotEmpty())
            return null
        val item = (getter.scope.orElse(null) as? NameExpr)?.nameAsString ?: return null
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val host = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (method.isStatic || method.typeParameters.isNotEmpty() || !concrete(host) ||
            host.parentNode.orElse(null) !== unit || host.implementedTypes.isNotEmpty()) return null
        val base = host.extendedTypes.singleOrNull() ?: return null
        val menu = base.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return null
        if (menu.typeArguments.isPresent || base.annotations.isNotEmpty() ||
            base.nameWithScope != SCREEN && !nativeType(unit, base, SCREEN)) return null

        val names = setOf("net", "AbstractContainerScreen", "ResourceLocation", "BlockItem")
        if (item in names || unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in names } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in names } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString == "net" } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == "net" } ||
            unit.findAll(TypePatternExpr::class.java).any { it.nameAsString == "net" }) return null

        fun exact(type: Type, owner: String): Boolean {
            val id = type as? ClassOrInterfaceType ?: return false
            return id.annotations.isEmpty() && id.typeArguments.isEmpty &&
                (id.nameWithScope == owner || nativeType(unit, id, owner))
        }
        val statement = when (val result = call.parentNode.orElse(null)) {
            is ReturnStmt -> {
                if (!exact(method.type, LOCATION)) return null
                result
            }
            is VariableDeclarator -> {
                if (result.initializer.orElse(null) !== call ||
                    !result.type.isVarType && !exact(result.type, LOCATION)) return null
                val declaration = result.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
                if (declaration.variables.singleOrNull() !== result) return null
                declaration.parentNode.orElse(null) as? ExpressionStmt ?: return null
            }
            else -> return null
        }
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: return null
        val body = method.body.orElse(null) ?: return null
        if (method.findAll(VariableDeclarator::class.java).any { it.nameAsString == item }) return null
        val parameters = method.findAll(Parameter::class.java).filter { it.nameAsString == item }
        val patterns = method.findAll(TypePatternExpr::class.java).filter { it.nameAsString == item }
        if (block === body) {
            val parameter = parameters.singleOrNull() ?: return null
            if (parameter.parentNode.orElse(null) !== method || parameter.isVarArgs ||
                !exact(parameter.type, BLOCK_ITEM) || patterns.isNotEmpty()) return null
        } else {
            // Require the exact positive binding, not merely a pattern
            // elsewhere in this method or on one branch of an expression.
            val test = block.parentNode.orElse(null) as? IfStmt ?: return null
            if (test.parentNode.orElse(null) !== body || test.thenStmt !== block || parameters.isNotEmpty()) return null
            val match = test.condition as? InstanceOfExpr ?: return null
            val pattern = match.pattern.orElse(null) as? TypePatternExpr ?: return null
            if (pattern !== patterns.singleOrNull() || !exact(pattern.type, BLOCK_ITEM)) return null
        }
        return screenFamilies
    }

    // Both SDK menu bases extend Object directly. Neither base contributes
    // a BuiltInRegistries or Registry member. Other bases and extra
    // interfaces can capture the new short name and must stay open.
    private fun menuKey(unit: CompilationUnit, field: FieldAccessExpr): Set<String>? {
        if ((field.scope as? NameExpr)?.nameAsString != "BuiltInRegistries" ||
            unit.imports.any { it.isStatic || it.isAsterisk || it.name.identifier in setOf("Registry", "net") } ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }) return null
        val direct = unit.imports.singleOrNull { it.name.identifier == "BuiltInRegistries" } ?: return null
        val spelling = direct.tokenRange.orElse(null)?.toString() ?: return null
        if (direct.nameAsString != BUILT_INS || direct.comment.isPresent ||
            "/*" in spelling || "//" in spelling) return null

        val method = field.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val body = method.body.orElse(null) ?: return null
        val host = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (method.isStatic || method.typeParameters.isNotEmpty() || !concrete(host) ||
            host.parentNode.orElse(null) !== unit || host.implementedTypes.isNotEmpty()) return null
        fun exact(type: Type, owner: String): Boolean {
            val id = type as? ClassOrInterfaceType ?: return false
            return id.annotations.isEmpty() && id.typeArguments.isEmpty &&
                (id.nameWithScope == owner || nativeType(unit, id, owner))
        }
        val base = host.extendedTypes.singleOrNull() ?: return null
        if (!exact(base, MENU)) return null
        val names = setOf("net", "AbstractContainerMenu", "ItemStack", "BlockItem", "ResourceLocation")
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in names } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in names }) return null

        // Match the precise checkcast and both virtual calls. Leave them
        // where they are: neither a successful cast nor a pure getter is assumed.
        val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (call.scope.orElse(null) !== field || call.nameAsString != "getKey" || call.typeArguments.isPresent)
            return null
        val block = call.arguments.singleOrNull() as? MethodCallExpr ?: return null
        if (block.nameAsString != "getBlock" || block.arguments.isNotEmpty() || block.typeArguments.isPresent)
            return null
        val enclosed = block.scope.orElse(null) as? EnclosedExpr ?: return null
        val cast = enclosed.inner as? CastExpr ?: return null
        if (!exact(cast.type, BLOCK_ITEM)) return null
        val getter = cast.expression as? MethodCallExpr ?: return null
        if (getter.nameAsString != "getItem" || getter.arguments.isNotEmpty() || getter.typeArguments.isPresent)
            return null
        val stack = (getter.scope.orElse(null) as? NameExpr)?.nameAsString ?: return null
        if (stack in names || method.findAll(TypePatternExpr::class.java).any { it.nameAsString == stack })
            return null

        val statement = when (val result = call.parentNode.orElse(null)) {
            is ReturnStmt -> {
                if (!exact(method.type, LOCATION)) return null
                result
            }
            is VariableDeclarator -> {
                if (result.initializer.orElse(null) !== call ||
                    !result.type.isVarType && !exact(result.type, LOCATION)) return null
                val decl = result.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
                if (decl.variables.singleOrNull() !== result) return null
                decl.parentNode.orElse(null) as? ExpressionStmt ?: return null
            }
            is MethodCallExpr -> {
                if (result.scope.orElse(null) !== call || result.nameAsString != "equals" ||
                    result.arguments.size != 1 || result.typeArguments.isPresent) return null
                val condition = result.parentNode.orElse(null) as? BinaryExpr ?: return null
                if (condition.right !== result || condition.operator != BinaryExpr.Operator.AND) return null
                val guard = condition.parentNode.orElse(null) as? IfStmt ?: return null
                if (guard.condition !== condition) return null
                guard
            }
            else -> return null
        }
        if (statement.parentNode.orElse(null) !== body) return null
        val parameters = method.findAll(Parameter::class.java).filter { it.nameAsString == stack }
        val locals = method.findAll(VariableDeclarator::class.java).filter { it.nameAsString == stack }
        if (locals.isEmpty()) {
            val arg = parameters.singleOrNull() ?: return null
            if (arg.parentNode.orElse(null) !== method || arg.isVarArgs || !exact(arg.type, STACK)) return null
        } else {
            val local = locals.singleOrNull() ?: return null
            if (parameters.isNotEmpty() || local.initializer.isEmpty || !exact(local.type, STACK)) return null
            val decl = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
            if (decl.variables.singleOrNull() !== local) return null
            val init = decl.parentNode.orElse(null) as? ExpressionStmt ?: return null
            val index = body.statements.indexOfFirst { it === init }
            if (index < 0 || index >= body.statements.indexOfFirst { it === statement }) return null
        }
        return menuFamilies
    }

    fun prove(unit: CompilationUnit, field: FieldAccessExpr): Set<String>? {
        if (field.nameAsString == "BLOCK") {
            return if (field.scope is NameExpr) menuKey(unit, field) else screenKey(unit, field)
        }
        if ((field.scope as? NameExpr)?.nameAsString != "BuiltInRegistries" ||
            unit.imports.any { it.isStatic } || unit.findAll(TypeParameter::class.java).any { it.nameAsString in aliases } ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }) return null
        val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (call.typeArguments.isPresent || unit.findAll(ClassOrInterfaceDeclaration::class.java).any {
                it.nameAsString in aliases
            }) return null
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        // No non-method lexical regions or anonymous boundaries.
        var site: Node? = call
        while (site != null && site !== method) {
            if (site is TypeDeclaration<*> || site is ObjectCreationExpr && site.anonymousClassBody.isPresent) return null
            site = site.parentNode.orElse(null)
        }
        val direct = method.parentNode.orElse(null)
        return when (field.nameAsString) {
            "MOB_EFFECT" -> {
                if (!registryQuery(call, field)) return null
                var at = direct
                var record = false
                while (at is RecordDeclaration) {
                    if (at.implementedTypes.isNotEmpty()) return null
                    record = true
                    at = at.parentNode.orElse(null)
                }
                if (at === unit && record) return recordFamilies + MOB
                val listener = at as? ClassOrInterfaceDeclaration ?: return null
                if (!concrete(listener) || listener.parentNode.orElse(null) !== unit ||
                    listener.implementedTypes.isNotEmpty()) return null
                val base = listener.extendedTypes.singleOrNull() ?: return null
                if (base.typeArguments.isPresent || !nativeType(unit, base, LISTENER)) return null
                resourceFamilies + MOB + if (record) recordFamilies else emptySet()
            }
            "ITEM" -> {
                val serializer = direct as? ClassOrInterfaceDeclaration ?: return null
                val recipe = serializer.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
                if (!codecOwners(unit, serializer, recipe)) return null
                if (!registryQuery(call, field) && !bufferCall(unit, method, call, field)) return null
                craftFamilies
            }
            else -> null
        }
    }

    fun conflict(graph: Map<Path, String>, owners: Set<String>): String? {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setPreprocessUnicodeEscapes(true))
        val names = (scopes + "java.lang.AutoCloseable").intersect(owners).map { it.substringAfterLast('.') }.toSet()
        for ((path, source) in graph) {
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return "Unparsed registry peer at $path"
            val unit = parsed.result.get()
            if (Forge1192WorldRegistryKeys.WORLD_DATA in owners && Forge1192WorldRegistryKeys.liveConflict(unit))
                return "Unverified world registry dispatch at $path"
            val clash = unit.findAll(TypeDeclaration::class.java).firstOrNull { it.nameAsString in names }
            if (clash != null) return "A project declaration may replace ${clash.nameAsString} at $path"
            if (BUF in owners && unit.findAll(MethodDeclaration::class.java).any {
                    it.nameAsString in setOf("readById", "writeId")
                }) return "Unresolved registry id dispatch at $path"
        }
        return null
    }
}
