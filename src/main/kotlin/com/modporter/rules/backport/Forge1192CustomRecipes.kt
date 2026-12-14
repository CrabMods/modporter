package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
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

    /** An additional source constructor call or method reference needs its own migration. */
    private fun soleConstructorReference(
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

        if (!soleConstructorReference(recipeName, registrarPath, regUnit, call, files, parser)) return null
        return ExternalBinding(registrarPath, regUnit, ctor)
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
                if ((binding != null && binding.path in outputs) || file in outputs) return fail("overlapping serializer registrations")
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
                if (!soleConstructorReference(type.nameAsString, file, unit, reference, files, parser))
                    return fail("additional source recipe constructor use")
                val consumers = Forge1192SpecialRecipeConsumers.plan(root, files, file, unit, type, actualSerializer)
                    ?: return fail("open special serializer consumer or constructed recipe graph")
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
        if (outputs.isNotEmpty()) publish(outputs)
        return PassResult(name, edits)
    }
}
