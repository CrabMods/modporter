package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.TypeParameter
import java.nio.file.Path

/**
 * A provider name is an output cache key, not a cosmetic override. The newer pack
 * registers the name up front (including disabled providers); the older generator
 * asks repeatedly during run. Two separately named Java classes may share one
 * cache: the 1.19.2 ItemModelProvider default is "Item Models: " + modid.
 */
internal object Forge1192ItemModelNames {
    const val ID = "forge1192-native-model-cache-key"
    private val domain = Regex("[a-z0-9_.-]+")
    private val owners = setOf(
        "net.minecraft.data.PackOutput", "net.minecraft.data.DataGenerator", "net.minecraft.data.DataProvider",
        "net.minecraft.data.recipes.RecipeProvider", "net.minecraftforge.data.event.GatherDataEvent",
        "net.minecraftforge.common.data.ExistingFileHelper", "net.minecraftforge.client.model.generators.ModelProvider",
        "net.minecraftforge.client.model.generators.ItemModelProvider", "java.lang.String", "java.lang.Override",
    )
    private fun literal(e: Expression?): String? = (e as? StringLiteralExpr)?.value
        ?.takeIf { it.isNotBlank() && '\\' !in it && it.none(Char::isISOControl) }

    fun defaultNamespace(type: ClassOrInterfaceDeclaration): String? {
        val call = type.constructors.singleOrNull()?.body?.statements?.singleOrNull()
            as? ExplicitConstructorInvocationStmt ?: return null
        return literal(call.arguments.getOrNull(1))?.takeIf(domain::matches)
    }

    private fun constant(type: ClassOrInterfaceDeclaration, name: String): String? {
        val field = type.fields.singleOrNull { it.variables.any { v -> v.nameAsString == name } } ?: return null
        val variable = field.variables.singleOrNull() ?: return null
        if (!field.isPublic || !field.isStatic || !field.isFinal || variable.typeAsString != "String") return null
        return literal(variable.initializer.orElse(null))
    }

    // A closed author label consists of the same descriptor's literal namespace
    // and title, plus a nonempty literal suffix. No calls, mutable reads or
    // getName delegation can change the value or observe a different phase.
    fun closed(
        root: Path, sources: Map<Path, String>, model: CompilationUnit, launcher: CompilationUnit,
        namespace: Expression, registration: MethodCallExpr,
    ): Boolean {
        val type = model.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        val host = launcher.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (!type.isPublic || type.isInterface || type.isAbstract || type.typeParameters.isNotEmpty() ||
            type.implementedTypes.isNotEmpty() || type.members.size != 3 || type.constructors.singleOrNull()?.isPublic != true ||
            host.isInterface || host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty() ||
            host.typeParameters.isNotEmpty() || host.members.size != 1 ||
            (model.imports + launcher.imports).any { it.isStatic || it.isAsterisk }) return false
        val name = type.getMethodsByName("getName").singleOrNull() ?: return false
        if (!name.isPublic || name.isStatic || name.isSynchronized || name.typeAsString != "String" ||
            name.parameters.isNotEmpty() || name.typeParameters.isNotEmpty() ||
            name.annotations.none { it.nameAsString == "Override" }) return false
        val ret = name.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return false
        val label = ret.expression.orElse(null) as? BinaryExpr ?: return false
        val prefix = label.left as? FieldAccessExpr ?: return false
        val suffix = literal(label.right) ?: return false
        val ns = namespace as? FieldAccessExpr ?: return false
        val simple = (ns.scope as? NameExpr)?.nameAsString ?: return false
        if (label.operator != BinaryExpr.Operator.PLUS || (prefix.scope as? NameExpr)?.nameAsString != simple ||
            type.constructors.single().parameters.any { it.nameAsString == simple }) return false
        val descriptor = model.imports.singleOrNull { it.name.identifier == simple }?.nameAsString ?: return false
        val main = root.resolve("src/main/java")
        val descriptorPath = main.resolve(descriptor.replace('.', '/') + ".java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        fun parse(path: Path): CompilationUnit? {
            val result = parser.parse(sources[path] ?: return null)
            return if (result.isSuccessful) result.result.orElse(null) else null
        }
        val definitions = parse(descriptorPath) ?: return false
        val owner = definitions.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (definitions.packageDeclaration.orElse(null)?.nameAsString != descriptor.substringBeforeLast('.') ||
            owner.nameAsString != simple || !owner.isPublic || owner.isInterface ||
            definitions.imports.any { it.name.identifier == "String" || it.isStatic || it.isAsterisk } ||
            constant(owner, ns.nameAsString)?.let(domain::matches) != true) return false
        val title = constant(owner, prefix.nameAsString) ?: return false
        if (title + suffix == "Recipes") return false
        val method = host.methods.singleOrNull() ?: return false
        if (!method.isStatic || !method.type.isVoidType || !directCall(method, registration)) return false
        if (Forge1192NativeOwnerCensus.conflict(root, owners, closedJavaTree = true) != null) return false

        val reserved = owners.map { it.substringAfterLast('.') }.toSet() + simple + type.nameAsString
        var additions = 0
        for ((path, source) in sources) {
            if ("\\u" in source || source.any(Character::isIdentifierIgnorable)) return false
            val u = parse(path) ?: return false
            if (u.findAll(TypeParameter::class.java).any { it.nameAsString in reserved }) return false
            for (decl in u.findAll(TypeDeclaration::class.java)) {
                if (decl.nameAsString in reserved && (decl.nameAsString !in setOf(simple, type.nameAsString) ||
                        decl.parentNode.orElse(null) !== u || u.types.size != 1 ||
                        (if (decl.nameAsString == simple) definitions else model).packageDeclaration != u.packageDeclaration ||
                        path != main.resolve(u.packageDeclaration.orElseThrow().nameAsString.replace('.', '/'))
                            .resolve(decl.nameAsString + ".java"))) return false
                if (decl is ClassOrInterfaceDeclaration && decl.extendedTypes.any { it.nameAsString == type.nameAsString })
                    return false
            }
            if (u.findAll(MethodReferenceExpr::class.java).any { it.identifier == "addProvider" }) return false
            for (add in u.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "addProvider" }) {
                if (u.packageDeclaration != launcher.packageDeclaration ||
                    u.types.singleOrNull()?.nameAsString != host.nameAsString) return false
                additions++
            }
        }
        val calls = method.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "addProvider" }
        if (additions != calls.size || calls.size !in 1..2) return false
        // A native recipe sibling can retain the same captured output. It owns
        // a separate "Recipes" key and is not transformed by this pass.
        for (add in calls) {
            if (add === registration) continue
            if (!directCall(method, add) || add.scope != registration.scope || add.arguments.size != 2) return false
            val creation = add.arguments[1] as? ObjectCreationExpr ?: return false
            if (creation.anonymousClassBody.isPresent || creation.type.scope.isPresent ||
                creation.arguments.singleOrNull() != registration.arguments[1].asObjectCreationExpr().arguments[0] ||
                launcher.imports.any { it.name.identifier == creation.type.nameAsString }) return false
            val pkg = launcher.packageDeclaration.orElseThrow().nameAsString
            val peer = parse(main.resolve(pkg.replace('.', '/')).resolve(creation.type.nameAsString + ".java"))
                ?: return false
            val recipe = peer.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
            if (peer.packageDeclaration != launcher.packageDeclaration || recipe.nameAsString != creation.type.nameAsString ||
                peer.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.data.recipes.RecipeProvider" } ||
                recipe.extendedTypes.singleOrNull()?.asString() != "RecipeProvider" ||
                recipe.getMethodsByName("getName").isNotEmpty()) return false
        }
        return true
    }

    private fun directCall(method: MethodDeclaration, call: MethodCallExpr): Boolean {
        val body = method.body.orElse(null) ?: return false
        val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val parent = statement.parentNode.orElse(null)
        if (parent === body) return true
        val branch = if (parent is BlockStmt) {
            if (parent.statements.singleOrNull() !== statement) return false
            parent
        } else statement
        val guard = branch.parentNode.orElse(null) as? IfStmt ?: return false
        val condition = guard.condition as? MethodCallExpr ?: return false
        return guard.parentNode.orElse(null) === body && guard.thenStmt === branch && guard.elseStmt.isEmpty &&
            condition.nameAsString in setOf("includeClient", "includeServer") && condition.arguments.isEmpty() &&
            (condition.scope.orElse(null) as? NameExpr)?.nameAsString == method.parameters.singleOrNull()?.nameAsString
    }
}
