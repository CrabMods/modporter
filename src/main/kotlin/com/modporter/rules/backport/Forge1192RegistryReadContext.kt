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
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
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

    fun prove(unit: CompilationUnit, field: FieldAccessExpr): Set<String>? {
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
