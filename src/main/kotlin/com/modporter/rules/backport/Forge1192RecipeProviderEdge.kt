package com.modporter.rules.backport

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.MethodDeclaration
import java.nio.file.Path

/** Source-only ownership for a final native recipe leaf and its only launcher.
 *  A writer must independently validate every statement in the callback. */
internal object Forge1192RecipeProviderEdge {
    private const val pack = "net.minecraft.data.PackOutput"
    private const val generator = "net.minecraft.data.DataGenerator"
    private const val recipe = "net.minecraft.data.recipes"
    private const val gather = "net.minecraftforge.data.event.GatherDataEvent"
    private const val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private val base = setOf(pack, "$recipe.RecipeProvider", "$recipe.FinishedRecipe", "java.util.function.Consumer")
    private val launcher = setOf(pack, generator, gather)
    private val reserved = (base + launcher + subscribe).map { it.substringAfterLast('.') }.toSet() +
        setOf("Override", "CategorizedCrafting", "Category", "net", "com", "java", "ItemLike",
            "RecipeCategory", "ShapedRecipeBuilder", "ShapelessRecipeBuilder", "Items",
            "SpecialRecipeBuilder", "RecipeSerializer", "SimpleRecipeSerializer", "SimpleCraftingRecipeSerializer")

    data class Edge(val leaf: Source, val method: MethodDeclaration, val consumer: Parameter,
                    val event: Path, val launcher: String)

    data class Source(val file: Path, val text: String, val unit: CompilationUnit,
                              val type: ClassOrInterfaceDeclaration, val fqn: String) {
        fun imports(required: Set<String>, optional: String?): Boolean {
            val names = unit.imports.map { it.nameAsString }
            return unit.imports.none { it.isStatic || it.isAsterisk } && names.size == names.toSet().size &&
                names.containsAll(required) && names.all { it in required || it == optional }
        }
    }

    fun parse(root: Path, file: Path, text: String): Source? {
        if ("\\u" in text || '\r' in text.replace("\r\n", "")) return null
        val unit = runCatching { StaticJavaParser.parse(text) }.getOrNull() ?: return null
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        if (listOf("net.minecraft", "net.minecraftforge", "java", "org.modporter.runtime").any { pkg == it || pkg.startsWith("$it.") })
            return null
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val fqn = pkg + "." + type.nameAsString
        if (!file.startsWith(root) || root.relativize(file).toString().replace('\\', '/') != fqn.replace('.', '/') + ".java" ||
            type.isInterface || type.isAbstract || type.nameAsString in reserved || type.annotations.isNotEmpty() ||
            type.typeParameters.isNotEmpty() || type.implementedTypes.isNotEmpty() ||
            unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString in reserved }) return null
        return Source(file, text, unit, type, fqn)
    }

    fun close(java: Path, originals: Map<Path, String>, required: Set<String>, optional: String? = null,
              privateHelper: Boolean = false): Edge? {
        if (originals.size != 2) return null
        val units = originals.map { (file, text) -> parse(java, file, text) ?: return null }
        val leaf = units.singleOrNull { it.imports(base + required, optional) } ?: return null
        val owner = units.singleOrNull { it.imports(launcher, subscribe) } ?: return null
        if (leaf.fqn.substringBeforeLast('.') != owner.fqn.substringBeforeLast('.') || leaf.fqn == owner.fqn) return null
        val type = leaf.type
        // Do not alter the constructor ABI of an extensible or publicly exported owner.
        if (!type.isFinal || type.isPublic || type.extendedTypes.singleOrNull()?.asString() != "RecipeProvider" ||
            type.members.size != (if (privateHelper) 3 else 2)) return null
        val ctor = type.constructors.singleOrNull() ?: return null
        val input = ctor.parameters.singleOrNull() ?: return null
        val call = ctor.body.statements.singleOrNull()?.takeIf { it.isExplicitConstructorInvocationStmt }
            ?.asExplicitConstructorInvocationStmt() ?: return null
        if (ctor.isPrivate || ctor.annotations.isNotEmpty() || ctor.typeParameters.isNotEmpty() ||
            input.typeAsString != "PackOutput" || input.isVarArgs || input.annotations.isNotEmpty() ||
            call.isThis || call.expression.isPresent || call.arguments.singleOrNull()?.toString() != input.nameAsString) return null
        val method = type.getMethodsByName("buildRecipes").singleOrNull() ?: return null
        if (privateHelper && type.methods.singleOrNull { it !== method }?.isPrivate != true) return null
        val consumer = method.parameters.singleOrNull() ?: return null
        if (method.nameAsString != "buildRecipes" || !method.isProtected || method.isStatic ||
            method.typeParameters.isNotEmpty() || !method.type.isVoidType || method.annotations.singleOrNull()?.toString() != "@Override" ||
            consumer.typeAsString.replace(" ", "") != "Consumer<FinishedRecipe>" || consumer.isVarArgs ||
            consumer.annotations.isNotEmpty() || method.thrownExceptions.isNotEmpty() || ctor.thrownExceptions.isNotEmpty()) return null
        val event = owner.type.methods.singleOrNull() ?: return null
        if (owner.type.members.size != 1 || owner.type.extendedTypes.isNotEmpty() || !event.isStatic ||
            !event.type.isVoidType || event.typeParameters.isNotEmpty() || event.body.orElse(null)?.statements?.size != 3 ||
            event.annotations.any { it.toString() != "@SubscribeEvent" || owner.unit.imports.none { i -> i.nameAsString == subscribe } })
            return null
        val after = Forge1192VerifiedDatagenLauncherEdge.rewriteServer(owner.text, leaf.fqn, setOf(leaf.fqn, owner.fqn))
            ?: return null
        if (parse(java, owner.file, after) == null || "PackOutput" in after || "getPackOutput" in after) return null
        return Edge(leaf, method, consumer, owner.file, after)
    }

    fun emit(java: Path, edge: Edge, source: Source, edits: List<Pair<Node, String>>): Map<Path, String>? {
        if (edge.leaf.file != source.file || edge.leaf.fqn != source.fqn) return null
        val packName = source.unit.imports.singleOrNull { it.nameAsString == pack }?.name ?: return null
        val parameter = source.type.constructors.single().parameters.single().type
        val hook = source.type.getMethodsByName("buildRecipes").single().name
        val provider = replace(source, edits + listOf(packName to generator,
            parameter to "DataGenerator", hook to "buildCraftingRecipes")) ?: return null
        if (parse(java, source.file, provider) == null) return null
        return linkedMapOf(source.file to provider, edge.event to edge.launcher)
    }

    private fun replace(source: Source, edits: List<Pair<Node, String>>): String? {
        val text = source.text
        val lines = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
        val plan = edits.map { (node, result) ->
            val range = node.range.orElse(null) ?: return null
            val start = lines[range.begin.line - 1] + range.begin.column - 1
            val end = lines[range.end.line - 1] + range.end.column
            if (start !in 0 until end || end > text.length || text.substring(start, end) != node.toString()) return null
            Triple(start, end, result)
        }.sortedByDescending { it.first }
        if (plan.zipWithNext().any { (a, b) -> a.first < b.second }) return null
        var result = text
        for ((a, b, value) in plan) result = result.replaceRange(a, b, value)
        return result
    }
}
