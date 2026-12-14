package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PlannedChangesAwarePass
import java.nio.file.Files
import java.nio.file.Path

/** Forge 1.19.2 custom recipes lack category and registry-access callback parameters. */
internal object Forge1192CustomRecipes : Forge1192DatagenSourcePass, PlannedChangesAwarePass {
    override val name = "Forge 1.19.2 custom recipe contracts"
    override val order = 32
    private const val custom = "net.minecraft.world.item.crafting.CustomRecipe"
    private const val category = "net.minecraft.world.item.crafting.CraftingBookCategory"
    private const val access = "net.minecraft.core.RegistryAccess"
    private const val serializer = "net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer"
    private const val nativeSerializer = "net.minecraft.world.item.crafting.SimpleRecipeSerializer"

    private const val deferred = "net.minecraftforge.registries.DeferredRegister"
    private const val registryObject = "net.minecraftforge.registries.RegistryObject"
    private const val forgeRegistries = "net.minecraftforge.registries.ForgeRegistries"
    private const val recipeSerializer = "net.minecraft.world.item.crafting.RecipeSerializer"

    private fun imports(unit: CompilationUnit, name: String) =
        unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == name }

    private data class ExternalBinding(val path: Path, val unit: CompilationUnit, val constructor: ObjectCreationExpr)

    /** A member type wins over a single-type import in either field declaration.
     * Type uses do not include the member declaration itself. Do not infer the
     * absence of inherited member types through an unreviewed parent either.
     */
    private fun serializerNamesBound(recipe: ClassOrInterfaceDeclaration, binding: ExternalBinding?): Boolean {
        val owner = if (binding == null) recipe else
            binding.unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (owner.isInterface || owner.implementedTypes.isNotEmpty() ||
            (binding != null && owner.extendedTypes.isNotEmpty())) return false
        val target = nativeSerializer.substringAfterLast('.')
        val names = setOf(serializer.substringAfterLast('.'), target)
        if (owner.nameAsString in names || owner.typeParameters.any { it.nameAsString in names } ||
            owner.members.filterIsInstance<TypeDeclaration<*>>().any { it.nameAsString in names }) return false
        // The added import must not rebind an existing type in the registrar.
        return binding == null || binding.unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == target }
    }

    // A static call or member read can use a simple type as a NameExpr.
    // Replacing the import would also redirect a same-package helper.
    private fun serializerImportReceiver(unit: CompilationUnit): NameExpr? {
        val target = nativeSerializer.substringAfterLast('.')
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration
        val ownValue = owner?.fields?.any { field ->
            field.isStatic && field.variables.any { it.nameAsString == target }
        } == true
        for (use in unit.findAll(NameExpr::class.java)) {
            if (use.nameAsString != target) continue
            val parent = use.parentNode.orElse(null)
            val direct = when (parent) {
                is MethodCallExpr -> parent.scope.orElse(null) === use
                is FieldAccessExpr -> parent.scope === use
                else -> false
            }
            if (!direct) continue
            // In a direct method a declared static field still wins as a value.
            if (ownValue) {
                var enclosing: Node? = parent
                while (enclosing != null && enclosing !is MethodDeclaration && enclosing !is TypeDeclaration<*> &&
                    !(enclosing is ObjectCreationExpr && enclosing.anonymousClassBody.isPresent)) {
                    enclosing = enclosing.parentNode.orElse(null)
                }
                if (enclosing is MethodDeclaration && enclosing.parentNode.orElse(null) === owner) continue
            }
            return use
        }
        return null
    }

    /**
     * Only the recipe and its external registrar are edited. Prove each
     * potential caller independent before shrinking the callback, rather than
     * guessing through aliases or deleting an argument in downstream code.
     */
    private fun independentAssembly(unit: CompilationUnit, site: Node, scope: Node?): Boolean {
        var unwrapped = scope
        while (unwrapped is EnclosedExpr) unwrapped = unwrapped.inner
        val receiver = unwrapped
        // Limit value lookup to one ordinary method and a plain lexical class
        // chain. In particular an inner class need not inherit its outer fields.
        var statement: Node = site
        var parent = statement.parentNode.orElse(null)
        while (parent != null && parent !is BlockStmt) {
            if (parent is LambdaExpr || parent is TypeDeclaration<*> ||
                parent is ObjectCreationExpr && parent.anonymousClassBody.isPresent) return false
            statement = parent
            parent = statement.parentNode.orElse(null)
        }
        // A braced if arm can see declarations in its own block and preceding
        // statements on the path to this method, never a sibling arm. Stop at
        // every other block owner (lambda, loop, catch, switch, etc.).
        var block = parent as? BlockStmt ?: return false
        val scopes = mutableListOf<Pair<BlockStmt, Node>>()
        while (true) {
            scopes.add(block to statement)
            val branch = block.parentNode.orElse(null) as? IfStmt ?: break
            if (branch.thenStmt !== block && branch.elseStmt.orElse(null) !== block) return false
            statement = branch
            block = branch.parentNode.orElse(null) as? BlockStmt ?: return false
        }
        val method = block.parentNode.orElse(null) as? MethodDeclaration ?: return false
        if (method.typeParameters.isNotEmpty()) return false
        val here = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        var enclosing: Node? = here
        while (enclosing is ClassOrInterfaceDeclaration) {
            if (enclosing.extendedTypes.isNotEmpty() || enclosing.implementedTypes.isNotEmpty() ||
                enclosing.typeParameters.isNotEmpty()) return false
            enclosing = enclosing.parentNode.orElse(null)
        }
        if (enclosing !== unit) return false

        // A simple type in this unit is a witness only if there is a unique
        // top-level declaration, no shadowing and a method of its own.
        fun separate(type: ClassOrInterfaceType, staticReference: Boolean): Boolean {
            if (type.scope.isPresent || type.typeArguments.isPresent) return false
            val name = type.nameAsString
            val declared = unit.types.singleOrNull { it.nameAsString == name } as? ClassOrInterfaceDeclaration ?: return false
            if (declared.extendedTypes.isNotEmpty() || declared.implementedTypes.isNotEmpty() ||
                declared.typeParameters.isNotEmpty() ||
                unit.findAll(TypeDeclaration::class.java).any { it !== declared && it.nameAsString == name } ||
                unit.imports.any { !it.isAsterisk && it.name.identifier == name }) return false
            val target = declared.getMethodsByName("assemble").singleOrNull() ?: return false
            if (!staticReference) return !declared.isInterface && !target.isStatic && target.parameters.size == 2

            // JavaParser may also produce a TypeExpr for a bound value before
            // ::. A field, pattern binding or static import can win over a type.
            return target.isStatic && unit.imports.none { it.isStatic } &&
                unit.findAll(SimpleName::class.java).none {
                    it.identifier == name && it !== declared.name && it.parentNode.orElse(null) !is ClassOrInterfaceType
                }
        }

        if (receiver is FieldAccessExpr) {
            val self = receiver.scope as? ThisExpr ?: return false
            if (self.typeName.isPresent) return false
            val field = receiver.nameAsString
            val declaration = here.fields.flatMap { it.variables }.singleOrNull { it.nameAsString == field } ?: return false
            val type = declaration.type as? ClassOrInterfaceType ?: return false
            return separate(type, staticReference = false)
        }
        val ambiguous = (receiver as? TypeExpr)?.type as? ClassOrInterfaceType
        val name = when {
            receiver is NameExpr -> receiver.nameAsString
            ambiguous != null && ambiguous.scope.isEmpty && ambiguous.typeArguments.isEmpty -> ambiguous.nameAsString
            else -> return false
        }
        val formal = method.parameters.singleOrNull { it.nameAsString == name }
        if (formal != null) {
            if (formal.isVarArgs) return false
            val type = formal.type as? ClassOrInterfaceType ?: return false
            return separate(type, staticReference = false)
        }
        // Java forbids re-declaring a method parameter or a still-live local
        // in the same method scope. Search only the enclosing lexical path.
        for ((visible, limit) in scopes) {
            for (previous in visible.statements) {
                if (previous === limit) break
                val locals = (previous as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: continue
                val local = locals.variables.singleOrNull { it.nameAsString == name } ?: continue
                val type = local.type as? ClassOrInterfaceType ?: return false
                return separate(type, staticReference = false)
            }
        }
        return site is MethodReferenceExpr && ambiguous != null && separate(ambiguous, staticReference = true)
    }

    private fun openAssemblyUse(files: Map<Path, String>, parser: JavaParser): String? {
        for ((path, text) in files) {
            // A receiver can be returned from a different file, so this scan
            // cannot require a literal mention of the migrated class.
            if (!text.contains("assemble") && !text.contains("\\u")) continue
            val scan = if (text.contains("\\u")) JavaParser(
                ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setPreprocessUnicodeEscapes(true)
            ) else parser
            val parsed = scan.parse(text)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return "$path (Java parse)"
            val unit = parsed.result.get()
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "assemble" && call.arguments.size == 2 &&
                    !independentAssembly(unit, call, call.scope.orElse(null))) return "$path:${call.begin.orElse(null)?.line}"
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier == "assemble" &&
                    !independentAssembly(unit, reference, reference.scope)) return "$path:${reference.begin.orElse(null)?.line}"
            }
        }
        return null
    }

    /** Reject extra construction sites, references and subclasses. */
    private fun closedSourceUses(
        recipeName: String, authorizedPath: Path, authorizedUnit: CompilationUnit,
        authorizedReference: MethodReferenceExpr, files: Map<Path, String>, parser: JavaParser
    ): Boolean {
        for ((path, text) in files) {
            // Java accepts Unicode escapes before tokenization, so the raw text alone does not bound the scan.
            if (!text.contains(recipeName) && !text.contains("\\u")) continue
            if (path == authorizedPath && text.contains("\\u")) return false
            val candidate = if (path == authorizedPath) authorizedUnit else {
                val scanParser = if (text.contains("\\u")) JavaParser(
                    ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setPreprocessUnicodeEscapes(true)
                ) else parser
                val parsed = scanParser.parse(text)
                if (!parsed.isSuccessful || parsed.result.isEmpty) return false
                parsed.result.get()
            }
            if (candidate.findAll(ClassOrInterfaceDeclaration::class.java).any { declaration ->
                    declaration.extendedTypes.any { it.nameAsString == recipeName }
                } || candidate.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString == recipeName } ||
                candidate.findAll(MethodReferenceExpr::class.java).any {
                    it.identifier == "new" && it !== authorizedReference && (
                        (it.scope as? TypeExpr)?.type?.let { type ->
                            (type as? ClassOrInterfaceType)?.nameAsString
                        } == recipeName || it.scope.toString().substringAfterLast('.') == recipeName)
                }) return false
        }
        return true
    }

    /** The recipe must itself return exactly the artifact supplied by the sole Forge registration. */
    private fun externalBinding(
        recipeUnit: CompilationUnit, type: ClassOrInterfaceDeclaration,
        files: Map<Path, String>, parser: JavaParser
    ): ExternalBinding? {
        if (imports(recipeUnit, recipeSerializer).size != 1 || type.methods.any {
                it.nameAsString in setOf("category", "isSpecial", "showNotification")
            }) return null
        val accessor = type.getMethodsByName("getSerializer").singleOrNull() ?: return null
        if (accessor.type.asString() != "RecipeSerializer<?>" || accessor.parameters.isNotEmpty()) return null
        val ret = accessor.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
        val get = ret.expression.orElse(null) as? MethodCallExpr ?: return null
        if (get.nameAsString != "get" || get.arguments.isNotEmpty()) return null
        val ref = get.scope.orElse(null) as? FieldAccessExpr ?: return null
        val regOwner = (ref.scope as? NameExpr)?.nameAsString ?: return null
        val regImport = recipeUnit.imports.singleOrNull {
            !it.isStatic && !it.isAsterisk && it.name.identifier == regOwner
        } ?: return null
        val recipeName = type.nameAsString
        val recipePackage = recipeUnit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        val registration = regImport.nameAsString
        val registrarPackage = registration.substringBeforeLast('.', "")
        val registrarPath = files.keys.singleOrNull {
            it.endsWith(registration.replace('.', '/') + ".java")
        } ?: return null
        val regParsed = parser.parse(files.getValue(registrarPath))
        if (!regParsed.isSuccessful || regParsed.result.isEmpty) return null
        val regUnit = regParsed.result.get()
        val owner = regUnit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (owner.nameAsString != regOwner || regUnit.packageDeclaration.orElse(null)?.nameAsString != registrarPackage ||
            listOf(serializer, deferred, registryObject, forgeRegistries, recipeSerializer).any { imports(regUnit, it).size != 1 } ||
            regUnit.imports.any { it.name.identifier == "SimpleRecipeSerializer" }) return null
        val recipeImports = regUnit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == recipeName }
        if (recipeImports.isEmpty()) {
            // Under an on-source wildcard, all candidate owning packages are inspected;
            // ambiguous or external wildcard owners are not adapted.
            val mainJava = registrarPath.parent.let {
                var base = it
                repeat(registrarPackage.split('.').count { piece -> piece.isNotBlank() }) { base = base.parent }
                base
            }
            val localPackages = files.keys.map { mainJava.relativize(it.parent).toString().replace('/', '.') }.toSet()
            val wildcards = regUnit.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }
            if (recipePackage !in wildcards || wildcards.any { it !in localPackages } ||
                files.keys.count { it.fileName.toString() == "${recipeName}.java" } != 1) return null
        } else if (recipeImports.singleOrNull()?.nameAsString != "$recipePackage.${recipeName}") return null
        val field = owner.fields.filter { it.isStatic && it.isFinal }.flatMap { it.variables }
            .singleOrNull { it.nameAsString == ref.nameAsString &&
                it.type.asString() == "RegistryObject<RecipeSerializer<${recipeName}>>" } ?: return null
        val register = field.initializer.orElse(null) as? MethodCallExpr ?: return null
        val deferredName = (register.scope.orElse(null) as? NameExpr)?.nameAsString ?: return null
        if (register.nameAsString != "register" || register.arguments.size != 2 ||
            !register.arguments[0].isStringLiteralExpr) return null
        val registerOwner = owner.fields.filter { it.isStatic && it.isFinal }.flatMap { it.variables }.singleOrNull {
            it.nameAsString == deferredName && it.type.asString() == "DeferredRegister<RecipeSerializer<?>>"
        } ?: return null
        val creation = registerOwner.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (creation.nameAsString != "create" || creation.scope.orElse(null)?.toString() != "DeferredRegister" ||
            creation.arguments.size != 2 || creation.arguments[0].toString() != "ForgeRegistries.RECIPE_SERIALIZERS") return null
        val supplier = register.arguments[1] as? LambdaExpr ?: return null
        val ctor = supplier.expressionBody.orElse(null) as? ObjectCreationExpr ?: return null
        val call = ctor.arguments.singleOrNull() as? MethodReferenceExpr ?: return null
        if (supplier.parameters.isNotEmpty() || ctor.anonymousClassBody.isPresent ||
            ctor.type.asString() !in setOf("SimpleCraftingRecipeSerializer<>", "SimpleCraftingRecipeSerializer<${recipeName}>") ||
            call.identifier != "new" || call.scope.toString() != recipeName ||
            regUnit.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "SimpleCraftingRecipeSerializer" } != 1)
            return null

        if (!closedSourceUses(recipeName, registrarPath, regUnit, call, files, parser)) return null
        return ExternalBinding(registrarPath, regUnit, ctor)
    }

    private data class DeferredSlot(val registrar: String, val recipe: String, val codec: String)

    /**
     * Close a field-only table of lazy suppliers reading local serializers.
     * No registration is synthesized, moved or eagerly resolved. Every slot
     * must be discharged by the corresponding recipe before publishing any edit.
     */
    private fun deferredTable(
        root: Path, files: Map<Path, String>, parser: JavaParser, recipeName: String
    ): Map<Path, DeferredSlot>? {
        if (!Forge1192JavaSources.closedRoot(root) || files.values.any { text ->
                "\\u" in text || text.any { Character.isIdentifierIgnorable(it) }
            }) return null
        // This lexical filter only locates candidates. The complete syntax,
        // declarations, imports, source paths and every consumer are checked below.
        val index = files.entries.singleOrNull { (_, text) ->
            recipeName in text && "DeferredRegister" in text && "RegistryObject" in text
        }?.key ?: return null
        val java = root.resolve("src/main/java")
        val source = files[index] ?: return null
        val parsed = parser.parse(source)
        if (!parsed.isSuccessful || parsed.result.isEmpty) return null
        val unit = parsed.result.get()
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        val registrar = "$pkg.${owner.nameAsString}"
        if (index != java.resolve(registrar.replace('.', '/') + ".java") ||
            registrar.startsWith("net.minecraft.") || registrar.startsWith("net.minecraftforge.") ||
            !owner.isPublic || !owner.isFinal ||
            owner.isInterface || owner.annotations.isNotEmpty() || owner.extendedTypes.isNotEmpty() ||
            owner.implementedTypes.isNotEmpty() || owner.typeParameters.isNotEmpty() ||
            owner.members.size != owner.fields.size || unit.imports.any { it.isStatic || it.isAsterisk }) return null
        val fields = owner.fields.map {
            if (!it.isPublic || !it.isStatic || !it.isFinal || it.annotations.isNotEmpty()) return null
            it.variables.singleOrNull() ?: return null
        }
        val ids = fields.map { it.nameAsString }.toSet()
        val required = mutableSetOf(deferred, registryObject, forgeRegistries, recipeSerializer)
        if (ids.size != fields.size || owner.nameAsString in ids ||
            unit.imports.any { it.name.identifier in ids || it.name.identifier == owner.nameAsString }) return null
        if (unit.imports.map { it.name.identifier }.distinct().size != unit.imports.size) return null
        val table = fields.firstOrNull() ?: return null
        val create = table.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (table.type.asString() != "DeferredRegister<RecipeSerializer<?>>" || create.typeArguments.isPresent ||
            create.nameAsString != "create" || (create.scope.orElse(null) as? NameExpr)?.nameAsString != "DeferredRegister" ||
            create.arguments.size != 2 || create.arguments[0].toString() != "ForgeRegistries.RECIPE_SERIALIZERS" ||
            !create.arguments[1].isStringLiteralExpr) return null
        val namespace = create.arguments[1].asStringLiteralExpr().value
        if (!namespace.matches(Regex("[a-z][a-z0-9_]{1,63}"))) return null
        val keys = mutableSetOf<String>()
        val slots = linkedMapOf<Path, DeferredSlot>()
        for (entry in fields.drop(1)) {
            val call = entry.initializer.orElse(null) as? MethodCallExpr ?: return null
            if (call.nameAsString != "register" || call.typeArguments.isPresent || call.arguments.size != 2 ||
                (call.scope.orElse(null) as? NameExpr)?.nameAsString != table.nameAsString ||
                !call.arguments[0].isStringLiteralExpr) return null
            val key = call.arguments[0].asStringLiteralExpr().value
            if (!Forge1192SpecialRecipeData.acceptedId("$namespace:$key") || !keys.add(key)) return null
            val lambda = call.arguments[1] as? LambdaExpr ?: return null
            val ref = lambda.expressionBody.orElse(null) as? FieldAccessExpr ?: return null
            val name = (ref.scope as? NameExpr)?.nameAsString ?: return null
            if (lambda.parameters.isNotEmpty() || ref.typeArguments.isPresent ||
                entry.type.asString() != "RegistryObject<RecipeSerializer<$name>>") return null
            val recipe = unit.imports.singleOrNull { it.name.identifier == name }?.nameAsString ?: return null
            if (recipe.startsWith("net.minecraft.") || recipe.startsWith("net.minecraftforge.")) return null
            val file = java.resolve(recipe.replace('.', '/') + ".java")
            if (!required.add(recipe) || file !in files || file == index || file in slots) return null
            slots[file] = DeferredSlot(registrar, recipe, ref.nameAsString)
        }
        if (slots.isEmpty() || unit.imports.size != required.size || required.any { imports(unit, it).size != 1 }) return null
        val owners = slots.values.map { it.recipe.substringAfterLast('.') }.toSet() + owner.nameAsString
        val watched = owners + setOf("SpecialRecipeBuilder", "SimpleCraftingRecipeSerializer", "RECIPE_SERIALIZERS",
            "RecipeSerializer", "getSerializer")
        val stock = setOf(custom, category, access, serializer, nativeSerializer, deferred, registryObject, forgeRegistries,
            recipeSerializer, "net.minecraft.resources.ResourceLocation", "net.minecraft.world.inventory.CraftingContainer",
            "net.minecraft.world.item.ItemStack")
        for ((path, text) in files) {
            if (path == index || path in slots) continue
            if (watched.none { it in text } && stock.none { it.substringAfterLast('.') in text }) continue
            val other = parser.parse(text)
            if (!other.isSuccessful || other.result.isEmpty) return null
            val peer = other.result.get()
            if (peer.findAll(SimpleName::class.java).any { it.identifier in watched } &&
                (files.size != slots.size + 2 ||
                    !modRegistration(peer, path, java, registrar, table.nameAsString, namespace, files, parser))) return null
            val at = peer.packageDeclaration.orElse(null)?.nameAsString.orEmpty()
            if (peer.types.any { "$at.${it.nameAsString}" in stock }) return null
        }
        return slots
    }

    /**
     * Recognize a pre-existing, single registration at mod construction time.
     * Bus.MOD.bus() supplies the current mod's bus on both sides. It must not
     * be replaced with the global bus or resolved while declaring the table.
     * The entry point and the lazy suppliers are witnesses, never edits.
     */
    private fun modRegistration(
        unit: CompilationUnit, path: Path, java: Path, registrar: String, field: String, namespace: String,
        files: Map<Path, String>, parser: JavaParser
    ): Boolean {
        val annotation = "net.minecraftforge.fml.common.Mod"
        if (unit.imports.size != 2 || imports(unit, annotation).size != 1 ||
            imports(unit, registrar).size != 1 || unit.module.isPresent) return false
        val pkg = unit.packageDeclaration.orElse(null) ?: return false
        val entry = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        val table = registrar.substringAfterLast('.')
        val name = entry.nameAsString
        if (setOf("Mod", table, name).size != 3 || pkg.annotations.isNotEmpty() ||
            pkg.nameAsString.startsWith("net.minecraft.") || pkg.nameAsString.startsWith("net.minecraftforge.") ||
            path != java.resolve(pkg.nameAsString.replace('.', '/')).resolve("$name.java") ||
            entry.isInterface || !entry.isPublic || !entry.isFinal || entry.modifiers.size != 2 ||
            entry.extendedTypes.isNotEmpty() || entry.implementedTypes.isNotEmpty() ||
            entry.typeParameters.isNotEmpty() || entry.permittedTypes.isNotEmpty() || entry.members.size != 1) return false
        val mod = entry.annotations.singleOrNull() ?: return false
        if (mod.nameAsString != "Mod" || !mod.isSingleMemberAnnotationExpr) return false
        val id = mod.asSingleMemberAnnotationExpr().memberValue
        if (!id.isStringLiteralExpr || id.asStringLiteralExpr().value != namespace) return false

        val ctor = entry.constructors.singleOrNull() ?: return false
        if (ctor.nameAsString != name || !ctor.isPublic || ctor.modifiers.size != 1 ||
            ctor.parameters.isNotEmpty() || ctor.typeParameters.isNotEmpty() || ctor.annotations.isNotEmpty() ||
            ctor.receiverParameter.isPresent || ctor.thrownExceptions.isNotEmpty()) return false
        val stmt = ctor.body.statements.singleOrNull() ?: return false
        if (!stmt.isExpressionStmt) return false
        val call = stmt.asExpressionStmt().expression as? MethodCallExpr ?: return false
        val target = call.scope.orElse(null) as? FieldAccessExpr ?: return false
        if (call.nameAsString != "register" || call.typeArguments.isPresent ||
            target.typeArguments.isPresent || target.nameAsString != field ||
            (target.scope as? NameExpr)?.nameAsString != table) return false
        val get = call.arguments.singleOrNull() as? MethodCallExpr ?: return false
        val bus = get.scope.orElse(null) as? MethodCallExpr ?: return false
        if (get.nameAsString != "get" || bus.nameAsString != "bus" ||
            get.arguments.isNotEmpty() || bus.arguments.isNotEmpty() ||
            get.typeArguments.isPresent || bus.typeArguments.isPresent) return false
        var receiver = bus.scope.orElse(null) ?: return false
        for (part in listOf("MOD", "Bus", "EventBusSubscriber")) {
            val segment = receiver as? FieldAccessExpr ?: return false
            if (segment.nameAsString != part || segment.typeArguments.isPresent) return false
            receiver = segment.scope
        }
        if ((receiver as? NameExpr)?.nameAsString != "Mod") return false

        // Exclude a source-defined annotation or an extra direct construction
        // hidden in a callback. The caller restricts this graph to the table,
        // its recipes, and this one entry point.
        for ((file, text) in files) {
            if (file == path || ("Mod" !in text && name !in text)) continue
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful || parsed.result.isEmpty ||
                parsed.result.get().findAll(SimpleName::class.java).any { it.identifier == name || it.identifier == "Mod" }) {
                return false
            }
        }
        return true
    }

    private fun deferredConsumer(
        root: Path, files: Map<Path, String>, parser: JavaParser, file: Path,
        unit: CompilationUnit, type: ClassOrInterfaceDeclaration, codec: String,
        table: MutableMap<Path, DeferredSlot>
    ): Boolean {
        if (!type.isPublic || !type.isFinal || type.typeParameters.isNotEmpty() || type.annotations.isNotEmpty() ||
            type.fields.size != 1 || type.members.size != 2 + type.methods.size ||
            unit.imports.any { it.isStatic || it.isAsterisk } ||
            unit.imports.map { it.name.identifier }.distinct().size != unit.imports.size ||
            imports(unit, recipeSerializer).size != 1 || imports(unit, custom).size != 1 ||
            type.fields.single().variables.singleOrNull()?.nameAsString != codec) return false
        val field = type.fields.single()
        val ctor = type.constructors.single()
        val init = field.variables.singleOrNull()?.initializer?.orElse(null) as? ObjectCreationExpr ?: return false
        if (init.type.asString() !in setOf("SimpleCraftingRecipeSerializer<>",
                "SimpleCraftingRecipeSerializer<${type.nameAsString}>") || init.scope.isPresent ||
            init.typeArguments.isPresent || init.anonymousClassBody.isPresent) return false
        if (!field.isStatic || !field.isFinal || !field.isPublic ||
            field.annotations.isNotEmpty() || !ctor.isPublic || ctor.typeParameters.isNotEmpty() ||
            ctor.body.statements.size != 1 || ctor.parameters.any { it.isVarArgs } ||
            type.findAll(FieldAccessExpr::class.java).any { it.nameAsString == codec } ||
            type.methods.any { !it.isPublic || it.isStatic || it.typeParameters.isNotEmpty() ||
                it.parameters.any { p -> p.isVarArgs } || it.nameAsString !in setOf(
                    "getSerializer", "matches", "assemble", "canCraftInDimensions") }) return false
        val getter = type.getMethodsByName("getSerializer").singleOrNull() ?: return false
        if (getter.parameters.isNotEmpty() || getter.type.asString() != "RecipeSerializer<?>" ||
            getter.annotations.singleOrNull()?.nameAsString != "Override") return false
        val ret = getter.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return false
        val read = ret.expression.orElse(null) as? NameExpr ?: return false
        if (read.nameAsString != codec ||
            type.findAll(NameExpr::class.java).singleOrNull { it.nameAsString == codec } !== read) return false
        if (table.isEmpty()) table.putAll(deferredTable(root, files, parser, type.nameAsString) ?: return false)
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
        val slot = table[file] ?: return false
        if (slot.recipe != "$pkg.${type.nameAsString}" || slot.codec != codec) return false
        // In particular, no read through an inherited field, a registry handle
        // or a sibling's codec, even if Java's wildcard return type accepts it.
        val peers = table.values.filter { it != slot }.map { it.recipe.substringAfterLast('.') }.toSet()
        val reserved = peers + setOf(slot.registrar.substringAfterLast('.'), "SpecialRecipeBuilder", "RECIPE_SERIALIZERS")
        return unit.imports.none { it.name.identifier in setOf(type.nameAsString, "Override") } &&
            unit.findAll(SimpleName::class.java).none { it.identifier in reserved } &&
            unit.findAll(TypeDeclaration::class.java).size == 1 &&
            unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent } &&
            unit.findAll(ThisExpr::class.java).isEmpty() && unit.findAll(SuperExpr::class.java).isEmpty() &&
            unit.findAll(MethodCallExpr::class.java).none {
                it.scope.isEmpty || it.nameAsString in setOf("getSerializer", "isSpecial", "showNotification")
            } &&
            unit.findAll(MethodReferenceExpr::class.java).size == 1
    }

    // JavaParser may represent an ambiguous name before :: as a TypeExpr,
    // even when javac binds the receiver to the parameter being removed.
    private fun mayCaptureReceiver(body: Node, parameter: String): Boolean =
        body.findAll(MethodReferenceExpr::class.java).any { reference ->
            if (reference.identifier == "new") return@any false
            val owner = (reference.scope as? TypeExpr)?.type as? ClassOrInterfaceType ?: return@any false
            owner.scope.isEmpty && owner.typeArguments.isEmpty && owner.nameAsString == parameter
        }

    override fun analyze(projectDir: Path, precedingResults: List<PassResult>): PassResult {
        val raw = Forge1192DatagenSourcePass.readSources(projectDir)
        if (raw.values.none { "SimpleCraftingRecipeSerializer" in it && "ShapedRecipeBuilder" in it })
            return stage(projectDir, raw) {}
        val snapshot = Forge1192DatagenSourcePass.project(projectDir, raw, precedingResults)
            ?: return PassResult(name, emptyList(), errors = listOf("Stale native provider or item plan"))
        return stage(projectDir, snapshot) {}
    }

    override fun stage(root: Path, content: Map<Path, String>, publish: (Map<Path, String>) -> Unit): PassResult {
        val source = root.resolve("src/main/java")
        val edits = mutableListOf<Change>()
        val outputs = linkedMapOf<Path, String>()
        if (!Files.isDirectory(source)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val table = linkedMapOf<Path, DeferredSlot>()
        val bound = mutableSetOf<Path>()
        var checkedExternalCallers = false
        val files = content
        for ((file, before) in files) {
                if (!before.contains("CustomRecipe") || !before.contains("CraftingBookCategory")) continue
                fun fail(reason: String) = PassResult(name, emptyList(), errors = listOf("Unproved recipe adaptation ($reason): $file"))
                val parsed = parser.parse(before)
                if (!parsed.isSuccessful || parsed.result.isEmpty) return fail("Java parse")
                val unit = parsed.result.get()
                fun imports(name: String) = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == name }
                if (imports(custom).isEmpty()) continue
                if (listOf(category, access, "net.minecraft.resources.ResourceLocation",
                        "net.minecraft.world.inventory.CraftingContainer", "net.minecraft.world.item.ItemStack").any { imports(it).size != 1 })
                    return fail("reviewed owners")
                if (unit.imports.any { it.nameAsString.substringAfterLast('.') == "SimpleRecipeSerializer" }) return fail("serializer owner already present")
                val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return fail("one recipe class")
                if (type.extendedTypes.singleOrNull()?.toString() != "CustomRecipe") return fail("direct native recipe superclass")
                val local = imports(serializer).size == 1
                if (imports(serializer).size > 1) return fail("ambiguous serializer import")
                val binding = if (local) null else (externalBinding(unit, type, files, parser)
                    ?: return fail("unique typed external Forge serializer binding"))
                if (!serializerNamesBound(type, binding)) return fail("serializer type conflict or unproved inherited owner")
                val receiver = serializerImportReceiver(binding?.unit ?: unit)
                if (receiver != null)
                    return fail("unproved serializer import receiver at ${binding?.path ?: file}:${receiver.begin.orElse(null)?.line}")
                if ((binding != null && binding.path in outputs) || file in outputs) return fail("overlapping serializer registrations")
                if (binding != null && !checkedExternalCallers) {
                    val caller = openAssemblyUse(files, parser)
                    if (caller != null) return fail("unproved assemble receiver at $caller")
                    checkedExternalCallers = true
                }
                val ctor = type.constructors.singleOrNull() ?: return fail("one constructor")
                if (ctor.parameters.map { it.type.asString() } != listOf("ResourceLocation", "CraftingBookCategory")) return fail("constructor parameters")
                val constructorCall = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return fail("base constructor")
                val droppedCategory = ctor.parameters[1].nameAsString
                if (constructorCall.isThis || constructorCall.expression.isPresent ||
                    constructorCall.arguments.map { (it as? NameExpr)?.nameAsString } != ctor.parameters.map { it.nameAsString } ||
                    ctor.body.findAll(NameExpr::class.java).count { it.nameAsString == droppedCategory } != 1) return fail("category only forwarded to superclass")
                val assemble = type.getMethodsByName("assemble").singleOrNull() ?: return fail("one assemble override")
                if (assemble.parameters.map { it.type.asString() } != listOf("CraftingContainer", "RegistryAccess") ||
                    assemble.type.asString() != "ItemStack" || (local && assemble.annotations.none { it.nameAsString == "Override" }) || assemble.body.isEmpty) return fail("assemble callback")
                val droppedAccess = assemble.parameters[1].nameAsString
                if (assemble.findAll(NameExpr::class.java).any { it.nameAsString == droppedAccess }) return fail("registry access consumed")
                if (mayCaptureReceiver(ctor.body, droppedCategory) ||
                    mayCaptureReceiver(assemble.body.get(), droppedAccess))
                    return fail("method reference may use a removed parameter")
                val allTypes = unit.findAll(ClassOrInterfaceType::class.java)
                if (allTypes.count { it.nameAsString == "CraftingBookCategory" } != 1 ||
                    allTypes.count { it.nameAsString == "RegistryAccess" } != 1 ||
                    allTypes.any { it.nameAsString == "SimpleRecipeSerializer" }) return fail("auxiliary type use")
                if (!Forge1192SpecialRecipeConsumers.closedCallbacks(type)) return fail("observed custom recipe category or callback")
                if (local) {
                val serializerTypes = allTypes.filter { it.nameAsString == "SimpleCraftingRecipeSerializer" }
                if (serializerTypes.size != 2 || serializerTypes.any { it.scope.isPresent }) return fail("declared and constructed serializer")
                val actualSerializer = type.fields.flatMap { it.variables }.singleOrNull { v ->
                    serializerTypes.any { it === v.type }
                } ?: return fail("unique serializer declaration")
                val initializer = actualSerializer.initializer.orElse(null)?.let { if(it.isObjectCreationExpr) it.asObjectCreationExpr() else null }
                    ?: return fail("serializer initializer")
                val reference = initializer.arguments.singleOrNull()?.let { if(it.isMethodReferenceExpr) it.asMethodReferenceExpr() else null }
                    ?: return fail("constructor reference")
                if (reference.identifier != "new" || reference.scope.toString() != type.nameAsString ||
                    actualSerializer.type.asString() != "SimpleCraftingRecipeSerializer<${type.nameAsString}>" ||
                    !serializerTypes.any { it === initializer.type }) return fail("serializer bound to same recipe constructor")
                if (!closedSourceUses(type.nameAsString, file, unit, reference, files, parser))
                    return fail("additional source recipe constructor use")
                val consumers = Forge1192SpecialRecipeConsumers.plan(root, files, file, unit, type, actualSerializer)
                    ?: if (deferredConsumer(root, files, parser, file, unit, type, actualSerializer.nameAsString, table)) {
                        bound.add(file)
                        emptyMap()
                    } else return fail("open special serializer consumer or constructed recipe graph")
                for ((owner, target) in consumers) {
                    if (owner in outputs) return fail("overlapping special recipe consumers")
                    edits += Change(owner, 1, "Preserve the typed special recipe callback, category and native server gate",
                        files.getValue(owner), target, Confidence.HIGH, "forge1192-custom-recipe")
                    outputs[owner] = target
                }
                LexicalPreservingPrinter.setup(unit)
                actualSerializer.setType(actualSerializer.type.clone().asClassOrInterfaceType().setName("SimpleRecipeSerializer"))
                initializer.type.setName("SimpleRecipeSerializer")
                } else {
                    val verified = requireNotNull(binding)
                    LexicalPreservingPrinter.setup(verified.unit)
                    verified.constructor.type.setName("SimpleRecipeSerializer")
                    imports(verified.unit, serializer).single().setName(nativeSerializer)
                    val rewritten = LexicalPreservingPrinter.print(verified.unit)
                    if ("SimpleCraftingRecipeSerializer" in rewritten) return fail("unremoved external serializer owner")
                    outputs[verified.path] = rewritten
                    LexicalPreservingPrinter.setup(unit)
                }
                fun changed(start: String, end: String) {
                    edits += Change(file, 1, "Adapt a reviewed native custom recipe contract", start, end, Confidence.HIGH, "forge1192-custom-recipe")
                }
                val ctorBefore = ctor.declarationAsString
                ctor.parameters.removeAt(1)
                constructorCall.arguments.removeAt(1)
                changed(ctorBefore, ctor.declarationAsString)
                val assembleBefore = assemble.declarationAsString
                assemble.parameters.removeAt(1)
                changed(assembleBefore, assemble.declarationAsString)
                imports(category).single().remove()
                imports(access).single().remove()
                if (local) {
                    imports(serializer).single().setName(nativeSerializer)
                    changed(serializer, nativeSerializer)
                } else {
                    edits += Change(requireNotNull(binding).path, 1, "Adapt the native Forge deferred serializer factory",
                        serializer, nativeSerializer, Confidence.HIGH, "forge1192-custom-recipe")
                }
                outputs[file] = LexicalPreservingPrinter.print(unit)
        }
        if (table.keys != bound) return PassResult(name, emptyList(),
            errors = listOf("Unproved recipe adaptation (unbound deferred serializer): ${table.keys.first { it !in bound }}"))
        if (outputs.isNotEmpty()) publish(outputs)
        return PassResult(name, edits)
    }
}
