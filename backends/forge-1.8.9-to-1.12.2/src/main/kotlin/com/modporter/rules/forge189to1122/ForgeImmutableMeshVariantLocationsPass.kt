package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Port model-location aliases only after proving literal lowercase keys and all cross-file native consumers. */
internal class ForgeImmutableMeshVariantLocationsPass : Pass {
    override val name = "Forge exact immutable mesh variant locations"
    override val order = 2
    override fun analyze(projectDir: Path): PassResult = process(projectDir, false)
    override fun apply(projectDir: Path): PassResult = process(projectDir, true)

    private data class Source(val path: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()

        fun offset(range: Range, token: String): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != token.length) return null
            val start = starts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            return start.takeIf { it >= 0 && text.startsWith(token, it) }
        }
    }
    private data class TypeScope(val source: Source, val type: ClassOrInterfaceDeclaration)
    private data class Edit(val offset: Int, val change: Change)

    private fun process(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val sources = mutableListOf<Source>()
        val skipped = mutableListOf<String>()
        val errors = mutableListOf<String>()
        try {
            Files.walk(project).use { stream ->
                stream.filter { path ->
                    Files.isRegularFile(path, NOFOLLOW_LINKS) && path.fileName.toString().endsWith(".java") &&
                        project.relativize(path).none { it.toString() in ignored }
                }.sorted().forEach { path ->
                    val text = Files.readString(path)
                    val parsed = parser.parse(text)
                    val unit = parsed.result.orElse(null)
                    if (parsed.isSuccessful && unit != null) sources += Source(path, text, unit)
                    else skipped += "Unparsed Java prevents safe immutable native mesh owner resolution: $path"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)

        val classes = sources.flatMap { s ->
            s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { TypeScope(s, it) }
        }.groupBy { qualify(it.source.pkg, it.type.nameAsString) }
        if (sources.any { s -> s.unit.types.any {
                qualify(s.pkg, it.nameAsString) in nativeTypes
            } }) return PassResult(name, emptyList(), skipped = listOf("Project declares a competing native mesh owner"))
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == ownerSimple }
            if (imports.size != 1 || imports.single().nameAsString != owner ||
                !explicit(unit, "ItemMeshDefinition", mesh) || !explicit(unit, "ItemStack", stack) ||
                unsafeImports(unit)) continue
            val clazz = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
            val fieldNames = proveMesh(source, clazz, classes) ?: continue
            if (!closedProjectConsumers(source, clazz, fieldNames, sources, classes)) continue
            val range = imports.single().name.range.orElse(null) ?: continue
            val offset = source.offset(range, owner) ?: continue
            val edits = listOf(Edit(offset, Change(source.path, range.begin.line,
                "Relocate exact lowercase model locations consumed by native mesh/variant registration only",
                owner, target, Confidence.HIGH, rule)))
            if (write && edits.isNotEmpty()) {
                try {
                    var result = source.text
                    for ((offset, change) in edits.sortedByDescending { it.offset }) {
                        result = result.replaceRange(offset, offset + change.before.length, change.after)
                    }
                    Files.writeString(source.path, result)
                } catch (failure: Exception) {
                    errors += "Could not update ${source.path}: ${failure.message}"
                    continue
                }
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors, skipped)
    }

    private fun explicit(u: CompilationUnit, simple: String, fq: String): Boolean {
        val imports = u.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == simple }
        return imports.size == 1 && imports.single().nameAsString == fq
    }

    private fun unsafeImports(u: CompilationUnit): Boolean =
        u.imports.any { it.isAsterisk || (it.isStatic && it.name.identifier in reserved) }

    private fun namedType(source: Source, simple: String, at: Node, classes: Map<String, List<TypeScope>>): TypeScope? {
        if (unsafeImports(source.unit) || source.unit.findAll(SimpleName::class.java).any {
                it.identifier == simple && it.parentNode.orElse(null) !is TypeDeclaration<*> &&
                    it.parentNode.orElse(null) !is NameExpr && it.parentNode.orElse(null) !is ClassOrInterfaceType
            }) return null
        val holder = at.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration
            ?: return null
        if (!unshadowedNamedType(TypeScope(source, holder), simple, classes, mutableSetOf())) return null
        val imports = source.unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == simple }
        if (imports.size > 1) return null
        val fq = imports.singleOrNull()?.nameAsString ?: qualify(source.pkg, simple)
        val binding = classes[fq]?.singleOrNull() ?: return null
        if (binding.type.isInterface || binding.type.extendedTypes.isNotEmpty() ||
            source.unit.findAll(TypeDeclaration::class.java).any {
                it.nameAsString == simple && it !== binding.type
            }) return null
        return binding
    }

    private fun unshadowedNamedType(scope: TypeScope, name: String, classes: Map<String, List<TypeScope>>,
                                    seen: MutableSet<String>): Boolean {
        val fq = qualify(scope.source.pkg, scope.type.nameAsString)
        if (!seen.add(fq)) return false
        if (scope.type.findAll(SimpleName::class.java).any {
                it.identifier == name && it.parentNode.orElse(null) !is NameExpr &&
                    it.parentNode.orElse(null) !is ClassOrInterfaceType
            }) return false
        val ok = (scope.type.extendedTypes + scope.type.implementedTypes).all { t ->
            val p = boundParent(scope.source, t, classes) ?: return@all false
            if (p in knownPlatformRoots) true
            else classes[p]?.singleOrNull()?.let { unshadowedNamedType(it, name, classes, seen) } == true
        }
        seen.remove(fq)
        return ok
    }

    private fun proveMesh(source: Source, clazz: ClassOrInterfaceDeclaration,
                          classes: Map<String, List<TypeScope>>): Set<String>? {
        if (clazz.isInterface || clazz.extendedTypes.isNotEmpty() || clazz.typeParameters.isNotEmpty() ||
            clazz.implementedTypes.size != 1 || clazz.implementedTypes.single().asString() != "ItemMeshDefinition" ||
            clazz.members.size != clazz.fields.size + clazz.methods.size || clazz.fields.isEmpty() ||
            clazz.methods.size != 1 || hasCompetingName(clazz)) return null

        val names = mutableSetOf<String>()
        val checkedTypes = mutableListOf<SimpleName>()
        for (field in clazz.fields) {
            if (!field.isFinal || field.isStatic || field.variables.size != 1) return null
            val varDecl = field.variables.single()
            val type = varDecl.type as? ClassOrInterfaceType ?: return null
            val init = varDecl.initializer.orElse(null) as? ObjectCreationExpr ?: return null
            if (type.asString() != ownerSimple || init.type.asString() != ownerSimple ||
                init.arguments.size != 2 || init.scope.isPresent || init.typeArguments.isPresent ||
                init.anonymousClassBody.isPresent || !names.add(varDecl.nameAsString)) return null
            val key = constant(source, init.arguments[0], classes, 0) ?: return null
            val variant = constant(source, init.arguments[1], classes, 0) ?: return null
            if (!lowerKey.matches(key) || !lowerVariant.matches(variant)) return null
            checkedTypes += type.name
            checkedTypes += init.type.name
        }
        val method = clazz.methods.single()
        val ret = method.type as? ClassOrInterfaceType ?: return null
        if (!method.isPublic || method.isStatic || method.nameAsString != "getModelLocation" ||
            method.typeParameters.isNotEmpty() || ret.asString() != ownerSimple ||
            method.parameters.size != 1 || method.parameters.single().type.asString() != "ItemStack" ||
            method.parameters.single().isVarArgs) return null
        val parameter = method.parameters.single().nameAsString
        if (parameter in names) return null
        val expression = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
            ?: return null
        if (!meshResult(expression, names, parameter)) return null
        checkedTypes += ret.name
        // Compare identity: two unrelated uses of the same token must still be rejected.
        val actual = source.unit.findAll(SimpleName::class.java).filter { it.identifier == ownerSimple }
        if (actual.size != names.size * 2 + 1 ||
            actual.any { x -> checkedTypes.none { it === x } }) return null
        return names
    }

    private fun meshResult(x: Expression, names: Set<String>, stackName: String): Boolean = when (x) {
        is NameExpr -> x.nameAsString in names
        is EnclosedExpr -> meshResult(x.inner, names, stackName)
        is ConditionalExpr -> meshCondition(x.condition, stackName) &&
            meshResult(x.thenExpr, names, stackName) && meshResult(x.elseExpr, names, stackName)
        else -> false
    }

    private fun meshCondition(x: Expression, stackName: String): Boolean {
        if (x is BooleanLiteralExpr) return true
        if (x is EnclosedExpr) return meshCondition(x.inner, stackName)
        val b = x as? BinaryExpr ?: return false
        if (b.operator !in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS)) return false
        val call = (if (b.left is IntegerLiteralExpr) b.right else if (b.right is IntegerLiteralExpr) b.left else null)
            as? MethodCallExpr ?: return false
        return call.nameAsString in setOf("getItemDamage", "getMetadata") &&
            call.arguments.isEmpty() && !call.typeArguments.isPresent &&
            (call.scope.orElse(null) as? NameExpr)?.nameAsString == stackName
    }

    private fun constant(source: Source, x: Expression, classes: Map<String, List<TypeScope>>, depth: Int): String? {
        if (depth > 12) return null
        return when (x) {
            is StringLiteralExpr -> x.asString()
            is EnclosedExpr -> constant(source, x.inner, classes, depth + 1)
            is BinaryExpr -> {
                if (x.operator != BinaryExpr.Operator.PLUS) return null
                val a = constant(source, x.left, classes, depth + 1) ?: return null
                val b = constant(source, x.right, classes, depth + 1) ?: return null
                if (a.length + b.length > 1024) null else a + b
            }
            is FieldAccessExpr -> {
                val simple = (x.scope as? NameExpr)?.nameAsString ?: return null
                val ref = namedType(source, simple, x, classes) ?: return null
                val f = ref.type.getFieldByName(x.nameAsString).orElse(null) ?: return null
                val v = f.variables.singleOrNull() ?: return null
                if (!f.isPublic || !f.isStatic || !f.isFinal || v.nameAsString != x.nameAsString ||
                    v.type.asString() !in setOf("String", "java.lang.String") ||
                    ref.source.unit.imports.any { !it.isAsterisk && it.name.identifier == "String" &&
                        it.nameAsString != "java.lang.String" } ||
                    ref.source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == "String" } ||
                    qualify(ref.source.pkg, "String") in classes) return null
                (v.initializer.orElse(null) as? StringLiteralExpr)?.asString()
            }
            else -> null
        }
    }

    private fun closedProjectConsumers(source: Source, clazz: ClassOrInterfaceDeclaration, fields: Set<String>,
                                       sources: List<Source>, classes: Map<String, List<TypeScope>>): Boolean {
        val name = clazz.nameAsString
        val fq = qualify(source.pkg, name)
        if (classes.values.flatten().count { it.type.nameAsString == name } != 1) return false
        if (sources.any { s -> s.unit.findAll(StringLiteralExpr::class.java).any {
                it.asString() in setOf(name, fq)
            } }) return false
        val referencing = sources.filter { s -> s !== source &&
            s.unit.findAll(SimpleName::class.java).any { it.identifier == name } }
        val caller = referencing.singleOrNull() ?: return false
        val u = caller.unit
        if (unsafeImports(u) || !explicit(u, name, fq) || !explicit(u, "ModelLoader", loader) ||
            !(explicit(u, "ModelBakery", bakeryOld) || explicit(u, "ModelBakery", bakeryNew))) return false
        val uses = u.findAll(SimpleName::class.java).filter { it.identifier == name }
        if (uses.size != 2 || uses.any { it.parentNode.orElse(null) !is ClassOrInterfaceType }) return false
        val aliases = u.findAll(VariableDeclarator::class.java).filter { it.type.asString() == name }
        val alias = aliases.singleOrNull() ?: return false
        val init = alias.initializer.orElse(null) as? ObjectCreationExpr ?: return false
        val method = alias.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val holder = alias.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (holder.parentNode.orElse(null) !== u || method.parentNode.orElse(null) !== holder ||
            alias.parentNode.orElse(null) !is VariableDeclarationExpr || init.type.asString() != name ||
            init.arguments.isNotEmpty() || init.scope.isPresent || init.typeArguments.isPresent ||
            init.anonymousClassBody.isPresent || !directLexical(alias, method) ||
            !safeHierarchy(TypeScope(caller, holder), classes, mutableSetOf())) return false

        val variable = alias.nameAsString
        val refs = method.findAll(NameExpr::class.java).filter { it.nameAsString == variable }
        if (method.findAll(VariableDeclarator::class.java).count { it.nameAsString == variable } != 1 ||
            method.findAll(Parameter::class.java).any { it.nameAsString == variable }) return false
        val loaderCalls = mutableListOf<MethodCallExpr>()
        val bakeryCalls = mutableListOf<MethodCallExpr>()
        val seenFields = mutableSetOf<String>()
        for (ref in refs) {
            if (!directLexical(ref, method)) return false
            val parent = ref.parentNode.orElse(null)
            if (parent is MethodCallExpr) {
                if (!nativeCall(parent, "ModelLoader", "setCustomMeshDefinition") ||
                    parent.arguments.size != 2 || parent.arguments[1] !== ref) return false
                loaderCalls += parent
            } else if (parent is FieldAccessExpr) {
                val take = parent.parentNode.orElse(null) as? MethodCallExpr ?: return false
                if (parent.scope !== ref || parent.nameAsString !in fields ||
                    !seenFields.add(parent.nameAsString) ||
                    !nativeCall(take, "ModelBakery", "registerItemVariants") || take.arguments.size != fields.size + 1 ||
                    take.arguments.drop(1).none { it === parent }) return false
                bakeryCalls += take
            } else return false
        }
        val l = loaderCalls.singleOrNull() ?: return false
        val b = bakeryCalls.firstOrNull() ?: return false
        if (bakeryCalls.any { it !== b } || seenFields != fields ||
            l.arguments[0].toString() != b.arguments[0].toString()) return false
        return isNativeItem(caller, l.arguments[0], classes)
    }

    private fun directLexical(x: Node, method: MethodDeclaration): Boolean =
        generateSequence<Node>(x.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .takeWhile { it !== method }
            .none { it is TypeDeclaration<*> || it is com.github.javaparser.ast.expr.LambdaExpr ||
                (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) }

    private fun nativeCall(call: MethodCallExpr, qualifier: String, name: String): Boolean =
        (call.scope.orElse(null) as? NameExpr)?.nameAsString == qualifier &&
            call.nameAsString == name && !call.typeArguments.isPresent &&
            (call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression === call

    private fun isNativeItem(caller: Source, value: Expression, classes: Map<String, List<TypeScope>>): Boolean {
        val fa = value as? FieldAccessExpr ?: return false
        val simple = (fa.scope as? NameExpr)?.nameAsString ?: return false
        val ref = namedType(caller, simple, value, classes) ?: return false
        val f = ref.type.getFieldByName(fa.nameAsString).orElse(null) ?: return false
        val v = f.variables.singleOrNull() ?: return false
        return f.isPublic && f.isStatic && f.isFinal && v.nameAsString == fa.nameAsString &&
            v.type.asString() == "Item" && explicit(ref.source.unit, "Item", "net.minecraft.item.Item")
    }

    private fun hasCompetingName(node: Node): Boolean =
        node.findAll(SimpleName::class.java).any {
            it.identifier in reserved && it.parentNode.orElse(null) !is NameExpr &&
                it.parentNode.orElse(null) !is ClassOrInterfaceType
        }

    private fun safeHierarchy(scope: TypeScope, classes: Map<String, List<TypeScope>>, chain: MutableSet<String>): Boolean {
        val fq = qualify(scope.source.pkg, scope.type.nameAsString)
        if (!chain.add(fq)) return false
        val result = !hasCompetingName(scope.type) && (scope.type.extendedTypes + scope.type.implementedTypes).all { parent ->
            val resolved = boundParent(scope.source, parent, classes) ?: return@all false
            val local = classes[resolved]
            if (local != null) local.size == 1 && safeHierarchy(local.single(), classes, chain)
            else resolved in knownPlatformRoots
        }
        chain.remove(fq)
        return result
    }

    private fun boundParent(source: Source, type: ClassOrInterfaceType, classes: Map<String, List<TypeScope>>): String? {
        val name = type.nameWithScope
        if (name.contains('.')) {
            val first = name.substringBefore('.')
            if (source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == first } ||
                source.unit.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString == first } ||
                qualify(source.pkg, first) in classes ||
                source.unit.imports.any { !it.isAsterisk && it.name.identifier == first }) return null
            return name.takeIf { it in classes || it in knownPlatformRoots }
        }
        if (source.unit.findAll(TypeDeclaration::class.java).any {
                it.nameAsString == name && it.parentNode.orElse(null) !== source.unit
            }) return null
        val imports = source.unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == name }
        if (imports.size == 1) return imports.single().nameAsString
        if (imports.isNotEmpty()) return null
        if (source.unit.imports.any { it.isAsterisk && !it.isStatic }) return null
        val local = qualify(source.pkg, name)
        return when {
            local in classes -> local
            name == "Object" -> "java.lang.Object"
            else -> null
        }
    }

    private fun qualify(pkg: String, simple: String) = if (pkg.isEmpty()) simple else "$pkg.$simple"

    private companion object {
        const val owner = "net.minecraft.client.resources.model.ModelResourceLocation"
        const val target = "net.minecraft.client.renderer.block.model.ModelResourceLocation"
        const val ownerSimple = "ModelResourceLocation"
        const val mesh = "net.minecraft.client.renderer.ItemMeshDefinition"
        const val stack = "net.minecraft.item.ItemStack"
        const val loader = "net.minecraftforge.client.model.ModelLoader"
        const val bakeryOld = "net.minecraft.client.resources.model.ModelBakery"
        const val bakeryNew = "net.minecraft.client.renderer.block.model.ModelBakery"
        const val rule = "forge189-immutable-mesh-variant-locations"
        val reserved = setOf(ownerSimple, "ItemMeshDefinition", "ItemStack", "ModelLoader", "ModelBakery")
        val nativeTypes = setOf(owner, target, mesh, stack, loader, bakeryOld, bakeryNew, "net.minecraft.item.Item")
        val lowerKey = Regex("[a-z0-9_.-]{2,}:[a-z0-9_/.-]+")
        val lowerVariant = Regex("[a-z0-9_.,=-]+")
        val ignored = setOf(".git", ".gradle", "build")
        val knownPlatformRoots = setOf("java.lang.Object", mesh)
    }
}
