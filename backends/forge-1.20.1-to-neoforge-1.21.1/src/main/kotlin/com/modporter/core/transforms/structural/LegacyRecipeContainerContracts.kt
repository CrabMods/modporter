package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.transforms.util.JavaSourceText
import com.modporter.mapping.TargetMembers
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Project-wide contract migration for NeoForge 1.21 recipe inputs, menus, RecipeManager calls,
 * RecipeCraftingHolder methods, and generic RecipeSerializer holder bounds.
 */
internal object LegacyRecipeContainerContracts {
    const val RULE_ID = "struct-legacy-recipe-container-contracts"

    private const val RECIPE_INPUT_FQ = "net.minecraft.world.item.crafting.RecipeInput"
    private const val SINGLE_RECIPE_INPUT_FQ = "net.minecraft.world.item.crafting.SingleRecipeInput"
    private const val CRAFTING_INPUT_FQ = "net.minecraft.world.item.crafting.CraftingInput"
    private const val CRAFTING_RECIPE_FQ = "net.minecraft.world.item.crafting.CraftingRecipe"
    private const val RECIPE_HOLDER_FQ = "net.minecraft.world.item.crafting.RecipeHolder"

    enum class RecipeInputKind(val inputType: String) {
        SINGLE("SingleRecipeInput"),
        CRAFTING("CraftingInput"),
        GENERIC("RecipeInput")
    }

    private data class ParsedFile(
        val file: Path,
        var source: String,
        var cu: CompilationUnit
    )

    private data class TextEdit(
        val start: Int,
        val end: Int,
        val replacement: String
    )

    private data class GenericSerializerInfo(
        val boundSimpleName: String,
        val boundQualifiedName: String,
        val packageName: String
    )

    private data class MenuRecipeBinding(
        val inputKind: RecipeInputKind,
        val recipeType: String,
        val recipeImport: String? = null
    )

    private class RecipeContractIndex(
        val recipeKinds: MutableMap<String, RecipeInputKind>,
        val recipeTypeFields: Map<Pair<String, String>, String>,
        val recipeTypeUnambiguousFields: Map<String, String>,
        val classRecipeKinds: MutableMap<String, RecipeInputKind>,
        val genericSerializers: Map<String, GenericSerializerInfo>,
        val containerClasses: Set<String>
    )

    fun migrate(
        pass: StructuralRefactorPass,
        projectDir: Path,
        compatPackageSupplier: () -> String,
        dryRun: Boolean
    ): List<Change> {
        val sourceRoot = projectDir.resolve("src/main/java")
        if (!sourceRoot.isDirectory()) return emptyList()
        val files = JavaSourceText.walkJavaSourceRoots(sourceRoot).use { paths ->
            paths.filter { it.extension == "java" }
                .filter { !it.toString().replace('\\', '/').contains("/com/modporter/generated/") }
                .sorted()
                .toList()
        }
        if (files.isEmpty()) return emptyList()

        val parsedFiles = files.mapNotNull { parseFile(it) }.toMutableList()
        if (parsedFiles.isEmpty()) return emptyList()

        val originalByFile = parsedFiles.associate { it.file to it.source }
        val changes = mutableListOf<Change>()
        val probePackage = "com.modporter.generated.__recipe_inputs_probe__"

        val index = buildIndex(pass, files, parsedFiles)
        var usedHelper = false

        // Pass A: Recipe interfaces and implementing classes (Container -> SingleRecipeInput / RecipeInput / CraftingInput)
        for (pf in parsedFiles) {
            val updated = migrateRecipeHierarchyFile(pf, index)
            if (updated != pf.source) {
                reparse(pf, updated)
            }
        }

        // Refresh recipe kind map after interface/implementation rewrites
        refreshRecipeKinds(index, parsedFiles)

        // Pass B: RecipeBookMenu<Container> subclasses and un-migrated recipeMatches methods
        for (pf in parsedFiles) {
            val (updated, helperNeeded) = migrateRecipeBookMenus(pf, index, probePackage)
            if (helperNeeded) usedHelper = true
            if (updated != pf.source) {
                reparse(pf, updated)
            }
        }

        // Pass C: getRecipeFor, getAllRecipesFor, assemble, matches, and .orElse(null) unwrapping
        for (pf in parsedFiles) {
            val (updated, helperNeeded) = migrateRecipeManagerAndContainerCalls(pf, index, probePackage)
            if (helperNeeded) usedHelper = true
            if (updated != pf.source) {
                reparse(pf, updated)
            }
        }

        // Pass D: RecipeCraftingHolder implementations
        val holderCallersNeedRecipeBridge = collectSetRecipeUsedRecipeCallers(parsedFiles, index)
        for (pf in parsedFiles) {
            val updated = migrateRecipeCraftingHolders(pf, holderCallersNeedRecipeBridge)
            if (updated != pf.source) {
                reparse(pf, updated)
            }
        }

        // Pass E: Raw generic DeferredHolder<RecipeSerializer<?>, GenericSerializer>
        for (pf in parsedFiles) {
            val updated = migrateGenericSerializerHolders(pf, index.genericSerializers)
            if (updated != pf.source) {
                reparse(pf, updated)
            }
        }

        val compatPackage = if (usedHelper) compatPackageSupplier() else null
        for (pf in parsedFiles) {
            var finalSource = pf.source
            if (compatPackage != null && finalSource.contains(probePackage)) {
                finalSource = finalSource.replace(probePackage, compatPackage)
            }
            val orig = originalByFile[pf.file] ?: continue
            if (finalSource == orig) continue
            if (!dryRun) {
                pf.file.writeText(finalSource)
            }
            changes += Change(
                file = pf.file,
                line = 1,
                description = "Align recipe interface, menu, container input, crafting holder, and serializer contracts with NeoForge 1.21",
                before = orig.lineSequence().firstOrNull().orEmpty(),
                after = finalSource.lineSequence().firstOrNull().orEmpty(),
                confidence = Confidence.HIGH,
                ruleId = RULE_ID
            )
        }

        if (compatPackage != null) {
            val helperPath = sourceRoot.resolve(compatPackage.replace('.', '/'))
                .resolve("LegacyRecipeInputs.java")
            val helperCode = helperSource(compatPackage)
            val existing = runCatching { helperPath.readText() }.getOrNull()
            if (existing != helperCode) {
                if (!dryRun) {
                    helperPath.parent.createDirectories()
                    helperPath.writeText(helperCode)
                }
                changes += Change(
                    file = helperPath,
                    line = 1,
                    description = "Generate LegacyRecipeInputs container-to-RecipeInput adapter",
                    before = "",
                    after = "LegacyRecipeInputs",
                    confidence = Confidence.HIGH,
                    ruleId = RULE_ID
                )
            }
        }

        return changes
    }

    private fun newParser(): JavaParser = JavaParser(
        ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setTabSize(1)
    )

    private fun parseFile(file: Path): ParsedFile? {
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        val parsed = runCatching { newParser().parse(text) }.getOrNull() ?: return null
        val cu = parsed.result.orElse(null) ?: return null
        return ParsedFile(file, text, cu)
    }

    private fun reparse(pf: ParsedFile, updated: String) {
        pf.source = updated
        val parsed = runCatching { newParser().parse(updated) }.getOrNull()
        val cu = parsed?.result?.orElse(null)
        if (cu != null) pf.cu = cu
    }

    private fun buildIndex(
        pass: StructuralRefactorPass,
        files: List<Path>,
        parsedFiles: List<ParsedFile>
    ): RecipeContractIndex {
        val facts = ProjectValueFacts.collect(pass, files)
        val recipeKinds = mutableMapOf<String, RecipeInputKind>()
        val recipeTypeFields = mutableMapOf<Pair<String, String>, String>()
        val recipeTypeFieldNameCandidates = mutableMapOf<String, MutableSet<String>>()
        val genericSerializers = mutableMapOf<String, GenericSerializerInfo>()
        val containerClasses = mutableSetOf<String>()

        // 1. Collect container classes, RecipeType fields, and generic RecipeSerializers
        for (pf in parsedFiles) {
            val pkg = pf.cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (type in pf.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val typeName = type.nameAsString
                if (implementsOrExtendsContainer(type, facts)) {
                    containerClasses.add(typeName)
                }

                // RecipeType fields and methods in this class
                for (field in type.fields) {
                    val elemType = extractRecipeTypeArgument(field.elementType)
                    if (elemType != null) {
                        for (v in field.variables) {
                            recipeTypeFields[typeName to v.nameAsString] = elemType
                            recipeTypeFieldNameCandidates.getOrPut(v.nameAsString) { mutableSetOf() }.add(elemType)
                        }
                    }
                }

                // Generic serializers: public static class FooSerializer<T extends FooRecipe> implements RecipeSerializer<...>
                if (!type.isInterface && type.typeParameters.size == 1 && implementsRecipeSerializer(type)) {
                    val tp = type.typeParameters[0]
                    val bound = tp.typeBound.firstOrNull()
                    val boundName = bound?.nameWithScope ?: findImplementedRecipeSerializerArg(type)
                    if (boundName != null && boundName != tp.nameAsString) {
                        val boundSimple = simpleTypeName(boundName)
                        val boundQual = if (boundName.contains('.')) boundName
                        else if (pkg.isNotEmpty()) "$pkg.$boundSimple" else boundSimple
                        val info = GenericSerializerInfo(boundSimple, boundQual, pkg)
                        val enclosing = enclosingChain(type).joinToString(".")
                        genericSerializers[typeName] = info
                        if (enclosing.isNotEmpty()) {
                            genericSerializers["$enclosing.$typeName"] = info
                            if (pkg.isNotEmpty()) {
                                genericSerializers["$pkg.$enclosing.$typeName"] = info
                            }
                        } else if (pkg.isNotEmpty()) {
                            genericSerializers["$pkg.$typeName"] = info
                        }
                    }
                }
            }
        }

        val recipeTypeUnambiguousFields = recipeTypeFieldNameCandidates
            .filterValues { it.size == 1 }
            .mapValues { it.value.first() }

        // 2. Infer RecipeInputKind for all project recipe classes and interfaces
        val index = RecipeContractIndex(
            recipeKinds = recipeKinds,
            recipeTypeFields = recipeTypeFields,
            recipeTypeUnambiguousFields = recipeTypeUnambiguousFields,
            classRecipeKinds = mutableMapOf(),
            genericSerializers = genericSerializers,
            containerClasses = containerClasses
        )
        refreshRecipeKinds(index, parsedFiles)

        // 3. Seed classRecipeKinds from RecipeType fields / getRecipeFor / casts in each class
        for (pf in parsedFiles) {
            for (type in pf.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val inferred = inferClassRecipeKindFromMembers(type, index)
                if (inferred != null) {
                    index.classRecipeKinds[type.nameAsString] = inferred
                }
            }
        }
        return index
    }

    private fun refreshRecipeKinds(index: RecipeContractIndex, parsedFiles: List<ParsedFile>) {
        val declByName = mutableMapOf<String, ClassOrInterfaceDeclaration>()
        val supertypes = mutableMapOf<String, MutableSet<String>>()
        val subtypes = mutableMapOf<String, MutableSet<String>>()

        for (pf in parsedFiles) {
            for (type in pf.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val name = type.nameAsString
                declByName[name] = type
                val parents = mutableSetOf<String>()
                type.extendedTypes.forEach { parents.add(simpleTypeName(it.nameAsString)) }
                type.implementedTypes.forEach { parents.add(simpleTypeName(it.nameAsString)) }
                supertypes[name] = parents
                for (p in parents) {
                    subtypes.getOrPut(p) { mutableSetOf() }.add(name)
                }

                // Direct supertype argument check (already 1.21)
                for (sup in type.extendedTypes + type.implementedTypes) {
                    if (simpleTypeName(sup.nameAsString) == "Recipe") {
                        val arg = sup.typeArguments.orElse(null)?.firstOrNull()?.let { simpleTypeName(it.asString()) }
                        when (arg) {
                            "SingleRecipeInput" -> index.recipeKinds[name] = RecipeInputKind.SINGLE
                            "CraftingInput" -> index.recipeKinds[name] = RecipeInputKind.CRAFTING
                            "RecipeInput" -> index.recipeKinds[name] = RecipeInputKind.GENERIC
                        }
                    }
                }

                // Check vanilla superclasses via TargetMembers
                val vanillaKind = vanillaRecipeKindForSupertypes(pf.cu, type)
                if (vanillaKind != null) {
                    index.recipeKinds[name] = vanillaKind
                }
            }
        }

        // Evaluate direct concrete recipe classes using method body container usage
        for ((name, decl) in declByName) {
            if (decl.isInterface) continue
            val directKind = inferDirectRecipeBodyKind(decl) ?: continue
            // Only overwrite if currently unset, OR if Container was still in Recipe<Container> / interface had Container
            if (name !in index.recipeKinds || declaresLegacyContainerRecipe(decl, declByName)) {
                index.recipeKinds[name] = directKind
            }
        }

        // Propagate from implementing classes to interfaces (and upward across interface hierarchy)
        var changed = true
        var guard = 0
        while (changed && guard++ < 16) {
            changed = false
            for ((name, decl) in declByName) {
                if (name in index.recipeKinds) continue
                if (decl.isInterface) {
                    val subs = collectTransitiveSubtypes(name, subtypes)
                    val subKinds = subs.mapNotNull { index.recipeKinds[it] }.toSet()
                    val combined = when {
                        subKinds.isEmpty() -> inferDirectRecipeBodyKind(decl)
                        subKinds.size == 1 -> subKinds.first()
                        RecipeInputKind.CRAFTING in subKinds -> RecipeInputKind.GENERIC
                        RecipeInputKind.GENERIC in subKinds -> RecipeInputKind.GENERIC
                        else -> RecipeInputKind.GENERIC
                    }
                    if (combined != null) {
                        index.recipeKinds[name] = combined
                        changed = true
                    }
                } else {
                    val supers = collectTransitiveSupertypes(name, supertypes)
                    val superKind = supers.firstNotNullOfOrNull { index.recipeKinds[it] }
                    if (superKind != null) {
                        index.recipeKinds[name] = superKind
                        changed = true
                    }
                }
            }
        }
    }

    private fun declaresLegacyContainerRecipe(
        decl: ClassOrInterfaceDeclaration,
        declByName: Map<String, ClassOrInterfaceDeclaration>
    ): Boolean {
        val checked = mutableSetOf<String>()
        val queue = ArrayDeque<ClassOrInterfaceDeclaration>()
        queue.add(decl)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!checked.add(cur.nameAsString)) continue
            for (sup in cur.extendedTypes + cur.implementedTypes) {
                if (simpleTypeName(sup.nameAsString) == "Recipe") {
                    val arg = sup.typeArguments.orElse(null)?.firstOrNull()?.let { simpleTypeName(it.asString()) }
                    if (arg == "Container") return true
                }
                declByName[simpleTypeName(sup.nameAsString)]?.let { queue.add(it) }
            }
        }
        return false
    }

    private fun inferDirectRecipeBodyKind(decl: ClassOrInterfaceDeclaration): RecipeInputKind? {
        val methods = decl.methods.filter {
            it.nameAsString == "matches" || it.nameAsString == "assemble" || it.nameAsString == "getRemainingItems"
        }
        if (methods.isEmpty()) return null
        var sawContainerParam = false
        var sawSingleSlotReadOnly = false
        var sawMultiOrSize = false
        var sawMutating = false

        for (method in methods) {
            val p0 = method.parameters.firstOrNull() ?: continue
            val pType = simpleTypeName(p0.typeAsString)
            if (pType == "CraftingContainer" || pType == "CraftingInput") return RecipeInputKind.CRAFTING
            if (pType == "SingleRecipeInput") {
                sawSingleSlotReadOnly = true
                continue
            }
            if (pType == "RecipeInput") {
                sawMultiOrSize = true
                continue
            }
            if (pType != "Container" && pType != "SimpleContainer" && pType != "WorldlyContainer") continue
            sawContainerParam = true
            val paramName = p0.nameAsString
            val body = method.body.orElse(null) ?: continue
            for (call in body.findAll(MethodCallExpr::class.java)) {
                val scopeName = (call.scope.orElse(null) as? NameExpr)?.nameAsString
                if (scopeName != paramName) continue
                when (call.nameAsString) {
                    "getItem" -> {
                        val arg = call.arguments.firstOrNull()
                        val idx = (arg as? IntegerLiteralExpr)?.asNumber()?.toInt()
                        if (idx == 0) sawSingleSlotReadOnly = true else sawMultiOrSize = true
                    }
                    "getContainerSize", "size", "hasAnyOf", "countItem" -> sawMultiOrSize = true
                    "isEmpty" -> Unit
                    else -> sawMutating = true
                }
            }
        }

        if (sawMutating) return null
        if (!sawContainerParam && !sawSingleSlotReadOnly && !sawMultiOrSize) return null
        return when {
            sawMultiOrSize -> RecipeInputKind.GENERIC
            sawSingleSlotReadOnly -> RecipeInputKind.SINGLE
            else -> RecipeInputKind.GENERIC
        }
    }

    private fun migrateRecipeHierarchyFile(pf: ParsedFile, index: RecipeContractIndex): String {
        val edits = mutableListOf<TextEdit>()
        val neededImports = mutableSetOf<String>()
        val starts = lineStarts(pf.source)

        for (decl in pf.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val kind = index.recipeKinds[decl.nameAsString] ?: continue
            val inputTypeName = kind.inputType
            val inputImport = inputImportFor(kind)

            // 1. Update extends/implements Recipe<Container> (or mismatched Recipe<SingleRecipeInput> -> Recipe<RecipeInput>)
            for (sup in decl.extendedTypes + decl.implementedTypes) {
                if (simpleTypeName(sup.nameAsString) != "Recipe") continue
                val typeArg = sup.typeArguments.orElse(null)?.firstOrNull() ?: continue
                val currentArg = simpleTypeName(typeArg.asString())
                if (currentArg == "Container" ||
                    (currentArg == "SingleRecipeInput" && kind == RecipeInputKind.GENERIC)
                ) {
                    addNodeReplacement(edits, starts, typeArg, inputTypeName)
                    neededImports.add(inputImport)
                }
            }

            // 2. Check if this class/interface participates in Recipe<Container> (directly or via interface)
            val touchesRecipeHierarchy = (decl.extendedTypes + decl.implementedTypes).any { sup ->
                val n = simpleTypeName(sup.nameAsString)
                n == "Recipe" || n in index.recipeKinds
            }
            if (!touchesRecipeHierarchy) continue

            for (method in decl.methods) {
                if (method.nameAsString !in setOf("matches", "assemble", "getRemainingItems")) continue
                val p0 = method.parameters.firstOrNull() ?: continue
                val p0Type = simpleTypeName(p0.typeAsString)
                val shouldUpdateParam = p0Type == "Container" ||
                    (p0Type == "SingleRecipeInput" && kind == RecipeInputKind.GENERIC)
                if (!shouldUpdateParam) continue

                addNodeReplacement(edits, starts, p0.type, inputTypeName)
                neededImports.add(inputImport)

                val body = method.body.orElse(null) ?: continue
                val pName = p0.nameAsString
                for (call in body.findAll(MethodCallExpr::class.java)) {
                    val scopeName = (call.scope.orElse(null) as? NameExpr)?.nameAsString
                    if (scopeName == pName && call.nameAsString == "getContainerSize" && call.arguments.isEmpty()) {
                        val nameRange = call.name.range.orElse(null) ?: continue
                        edits += TextEdit(
                            offsetBegin(starts, nameRange),
                            offsetEnd(starts, nameRange),
                            "size"
                        )
                    }
                }
            }
        }

        if (edits.isEmpty()) return pf.source
        var result = applyTextEdits(pf.source, edits)
        for (imp in neededImports) {
            result = JavaSourceText.addImport(result, imp)
        }
        return result
    }

    private fun migrateRecipeBookMenus(
        pf: ParsedFile,
        index: RecipeContractIndex,
        helperPackage: String
    ): Pair<String, Boolean> {
        val edits = mutableListOf<TextEdit>()
        val neededImports = mutableSetOf<String>()
        var usesHelper = false
        val starts = lineStarts(pf.source)

        for (decl in pf.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (decl.isInterface) continue
            val menuExt = decl.extendedTypes.firstOrNull {
                simpleTypeName(it.nameAsString) == "RecipeBookMenu"
            } ?: continue

            val typeArgs = menuExt.typeArguments.orElse(null) ?: continue
            val binding: MenuRecipeBinding = when (typeArgs.size) {
                1 -> {
                    val singleArg = simpleTypeName(typeArgs[0].asString())
                    if (singleArg != "Container") continue
                    inferMenuRecipeBinding(decl, pf.cu, index) ?: continue
                }
                2 -> {
                    val existingInput = simpleTypeName(typeArgs[0].asString())
                    val existingRecipe = simpleTypeName(typeArgs[1].asString())
                    val provenKind = resolveRecipeKind(existingRecipe, index)
                        ?: when (existingInput) {
                            "SingleRecipeInput" -> RecipeInputKind.SINGLE
                            "CraftingInput" -> RecipeInputKind.CRAFTING
                            "RecipeInput" -> RecipeInputKind.GENERIC
                            else -> RecipeInputKind.GENERIC
                        }
                    MenuRecipeBinding(provenKind, typeArgs[1].asString(), null)
                }
                else -> continue
            }

            // Update RecipeBookMenu<...> type arguments if 1-arg OR mismatched 2-arg
            val desiredTypeArgs = "${binding.inputKind.inputType}, ${binding.recipeType}"
            val currentTypeArgs = typeArgs.joinToString(", ") { it.asString() }
            if (typeArgs.size == 1 ||
                (typeArgs.size == 2 && simpleTypeName(typeArgs[0].asString()) != binding.inputKind.inputType)
            ) {
                val firstBegin = typeArgs.first().range.orElse(null) ?: continue
                val lastEnd = typeArgs.last().range.orElse(null) ?: continue
                edits += TextEdit(
                    offsetBegin(starts, firstBegin),
                    offsetEnd(starts, lastEnd),
                    desiredTypeArgs
                )
                neededImports.add(inputImportFor(binding.inputKind))
                binding.recipeImport?.let { neededImports.add(it) }
            }

            // Migrate recipeMatches(Recipe<? super Container> p) or recipeMatches(Recipe<? super CraftingContainer> p)
            for (method in decl.methods) {
                if (method.nameAsString != "recipeMatches" || method.parameters.size != 1) continue
                val param = method.parameters[0]
                val pTypeStr = param.typeAsString.replace("\\s+".toRegex(), " ")
                val isLegacyParam = pTypeStr.startsWith("Recipe<") || pTypeStr == "Recipe"
                if (!isLegacyParam) continue

                addNodeReplacement(edits, starts, param.type, "RecipeHolder<${binding.recipeType}>")
                neededImports.add(RECIPE_HOLDER_FQ)
                binding.recipeImport?.let { neededImports.add(it) }

                val pName = param.nameAsString
                val body = method.body.orElse(null) ?: continue
                for (call in body.findAll(MethodCallExpr::class.java)) {
                    val scope = call.scope.orElse(null) as? NameExpr ?: continue
                    if (scope.nameAsString != pName) continue
                    val scopeRange = scope.range.orElse(null) ?: continue
                    edits += TextEdit(
                        offsetBegin(starts, scopeRange),
                        offsetEnd(starts, scopeRange),
                        "$pName.value()"
                    )
                    if ((call.nameAsString == "matches" || call.nameAsString == "assemble") &&
                        call.arguments.size == 2
                    ) {
                        val containerArg = call.arguments[0]
                        val wrapped = wrapContainerArgForKind(
                            containerArg,
                            binding.inputKind,
                            decl,
                            pf.cu,
                            index
                        )
                        if (wrapped != null) {
                            addNodeReplacement(edits, starts, containerArg, wrapped.code)
                            neededImports.addAll(wrapped.imports)
                            if (wrapped.usesLegacyRecipeInputs) usesHelper = true
                        }
                    }
                }
            }
        }

        val resolvedEdits = deduplicateNonOverlapping(edits)
        if (resolvedEdits.isEmpty()) return pf.source to false
        var result = applyTextEdits(pf.source, resolvedEdits)
        if (usesHelper) neededImports.add("$helperPackage.LegacyRecipeInputs")
        for (imp in neededImports) {
            result = JavaSourceText.addImport(result, imp)
        }
        return result to usesHelper
    }

    private fun inferMenuRecipeBinding(
        decl: ClassOrInterfaceDeclaration,
        cu: CompilationUnit,
        index: RecipeContractIndex
    ): MenuRecipeBinding? {
        val text = decl.toString()
        if (text.contains("TransientCraftingContainer") ||
            text.contains("CraftingContainer") ||
            text.contains("RecipeType.CRAFTING") ||
            text.contains("RecipeBookType.CRAFTING")
        ) {
            return MenuRecipeBinding(RecipeInputKind.CRAFTING, "CraftingRecipe", CRAFTING_RECIPE_FQ)
        }

        // Look for explicit RecipeType<R> field or parameter
        val recipeCandidates = mutableListOf<String>()
        for (field in decl.fields) {
            extractRecipeTypeArgument(field.elementType)?.let { recipeCandidates.add(it) }
        }
        for (ctor in decl.constructors) {
            for (p in ctor.parameters) {
                extractRecipeTypeArgument(p.type)?.let { recipeCandidates.add(it) }
            }
        }
        // Check casts (RecipeType<R>)
        for (cast in decl.findAll(CastExpr::class.java)) {
            extractRecipeTypeArgument(cast.type)?.let { recipeCandidates.add(it) }
        }
        // Check calls referencing RecipeTypeRegister.Foo or similar recipeTypeFields
        for (fa in decl.findAll(FieldAccessExpr::class.java)) {
            val scopeName = simpleTypeName(fa.scope.toString())
            index.recipeTypeFields[scopeName to fa.nameAsString]?.let { recipeCandidates.add(it) }
        }
        for (ne in decl.findAll(NameExpr::class.java)) {
            index.recipeTypeUnambiguousFields[ne.nameAsString]?.let { recipeCandidates.add(it) }
        }

        val resolvedRecipe = recipeCandidates.firstOrNull {
            it != "?" && !it.startsWith("?")
        } ?: return null
        val simpleRecipe = simpleTypeName(resolvedRecipe)
        val kind = resolveRecipeKind(simpleRecipe, index) ?: return null
        val recipeImport = if (simpleRecipe == "CraftingRecipe") CRAFTING_RECIPE_FQ else null
        return MenuRecipeBinding(kind, resolvedRecipe, recipeImport)
    }

    private fun migrateRecipeManagerAndContainerCalls(
        pf: ParsedFile,
        index: RecipeContractIndex,
        helperPackage: String
    ): Pair<String, Boolean> {
        val edits = mutableListOf<TextEdit>()
        val neededImports = mutableSetOf<String>()
        var usesHelper = false
        val starts = lineStarts(pf.source)

        for (call in pf.cu.findAll(MethodCallExpr::class.java)) {
            // 1. Fix accidental `.getRecipeFor(...).orElse(null).map(RecipeHolder::value)` ordering if encountered
            if (call.nameAsString == "map" &&
                call.arguments.size == 1 &&
                call.arguments[0].toString().endsWith("RecipeHolder::value")
            ) {
                val orElseScope = call.scope.orElse(null) as? MethodCallExpr
                if (orElseScope != null && orElseScope.nameAsString == "orElse") {
                    val innerGetRecipe = orElseScope.scope.orElse(null)
                    if (innerGetRecipe is MethodCallExpr && innerGetRecipe.nameAsString == "getRecipeFor") {
                        val rewritten = "${innerGetRecipe}.map(RecipeHolder::value).orElse(${orElseScope.arguments.joinToString(", ")})"
                        addNodeReplacement(edits, starts, call, rewritten)
                        neededImports.add(RECIPE_HOLDER_FQ)
                        continue
                    }
                }
            }

            // 2. getAllRecipesFor(typeExpr) assigned/returned as List<R> without .stream().map(RecipeHolder::value)
            if (call.nameAsString == "getAllRecipesFor" && call.arguments.size == 1) {
                if (needsRecipeHolderListUnwrap(call)) {
                    val callRange = call.range.orElse(null)
                    if (callRange != null) {
                        val endOff = offsetEnd(starts, callRange)
                        edits += TextEdit(endOff, endOff, ".stream().map(RecipeHolder::value).toList()")
                        neededImports.add(RECIPE_HOLDER_FQ)
                    }
                }
                continue
            }

            // 3. getRecipeFor(recipeTypeExpr, containerArg, levelArg)
            if (call.nameAsString == "getRecipeFor" && call.arguments.size == 3) {
                val enclosingDecl = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val typeArg = call.arguments[0]
                val containerArg = call.arguments[1]
                val kind = inferRecipeKindFromRecipeTypeExpr(typeArg, enclosingDecl, pf.cu, index)

                if (kind != null && !isAlreadyRecipeInput(containerArg, enclosingDecl, pf.cu)) {
                    val wrapped = wrapContainerArgForKind(containerArg, kind, enclosingDecl, pf.cu, index)
                    if (wrapped != null) {
                        addNodeReplacement(edits, starts, containerArg, wrapped.code)
                        neededImports.addAll(wrapped.imports)
                        if (wrapped.usesLegacyRecipeInputs) usesHelper = true
                    }
                }

                // Check parent .orElse(...) when expecting unwrapped Recipe<?>
                val parent = call.parentNode.orElse(null) as? MethodCallExpr
                if (parent != null &&
                    parent.scope.orElse(null) === call &&
                    parent.nameAsString == "orElse" &&
                    needsRecipeHolderSingleUnwrap(parent)
                ) {
                    val callRange = call.range.orElse(null)
                    if (callRange != null) {
                        val endOff = offsetEnd(starts, callRange)
                        edits += TextEdit(endOff, endOff, ".map(RecipeHolder::value)")
                        neededImports.add(RECIPE_HOLDER_FQ)
                    }
                }
                continue
            }

            // 4. ((Recipe<OldContainer>) expr).assemble(containerArg, reg) or recipeVar.assemble(containerArg, reg)
            if ((call.nameAsString == "assemble" || call.nameAsString == "matches") &&
                call.arguments.size == 2
            ) {
                // Skip if inside recipeMatches (already handled in Pass B)
                val enclosingMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                if (enclosingMethod?.nameAsString == "recipeMatches") continue

                val enclosingDecl = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val scope = call.scope.orElse(null) ?: continue
                val unwrappedScope = unwrapEnclosed(scope)
                val containerArg = call.arguments[0]

                if (unwrappedScope is CastExpr) {
                    val castType = unwrappedScope.type as? ClassOrInterfaceType
                    if (castType != null && simpleTypeName(castType.nameAsString) == "Recipe") {
                        val castArg = castType.typeArguments.orElse(null)?.firstOrNull()
                        val castArgSimple = castArg?.let { simpleTypeName(it.asString()) }
                        if (castArgSimple in setOf("Container", "WorldlyContainer", "SimpleContainer", "CraftingContainer")) {
                            val inferredKind = if (castArgSimple == "CraftingContainer") {
                                RecipeInputKind.CRAFTING
                            } else {
                                inferCastRecipeInputKind(unwrappedScope.expression, enclosingDecl, pf.cu, index)
                            }
                            if (inferredKind != null) {
                                addNodeReplacement(edits, starts, castArg!!, inferredKind.inputType)
                                neededImports.add(inputImportFor(inferredKind))
                                if (!isAlreadyRecipeInput(containerArg, enclosingDecl, pf.cu)) {
                                    val wrapped = wrapContainerArgForKind(
                                        containerArg,
                                        inferredKind,
                                        enclosingDecl,
                                        pf.cu,
                                        index
                                    )
                                    if (wrapped != null) {
                                        addNodeReplacement(edits, starts, containerArg, wrapped.code)
                                        neededImports.addAll(wrapped.imports)
                                        if (wrapped.usesLegacyRecipeInputs) usesHelper = true
                                    }
                                }
                            }
                        }
                    }
                } else if (!isAlreadyRecipeInput(containerArg, enclosingDecl, pf.cu)) {
                    val receiverType = inferExpressionTypeName(scope, enclosingDecl, pf.cu)
                    if (receiverType != null) {
                        val receiverKind = resolveRecipeKind(simpleTypeName(receiverType), index)
                        if (receiverKind != null) {
                            val wrapped = wrapContainerArgForKind(
                                containerArg,
                                receiverKind,
                                enclosingDecl,
                                pf.cu,
                                index
                            )
                            if (wrapped != null) {
                                addNodeReplacement(edits, starts, containerArg, wrapped.code)
                                neededImports.addAll(wrapped.imports)
                                if (wrapped.usesLegacyRecipeInputs) usesHelper = true
                            }
                        }
                    }
                }
            }
        }

        val resolvedEdits = deduplicateNonOverlapping(edits)
        if (resolvedEdits.isEmpty()) return pf.source to false
        var result = applyTextEdits(pf.source, resolvedEdits)
        if (usesHelper) neededImports.add("$helperPackage.LegacyRecipeInputs")
        for (imp in neededImports) {
            result = JavaSourceText.addImport(result, imp)
        }
        return result to usesHelper
    }

    private fun collectSetRecipeUsedRecipeCallers(
        parsedFiles: List<ParsedFile>,
        index: RecipeContractIndex
    ): Set<String> {
        val callers = mutableSetOf<String>()
        for (pf in parsedFiles) {
            for (call in pf.cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "setRecipeUsed" || call.arguments.size != 1) continue
                val arg = call.arguments[0]
                if (arg is NullLiteralExpr) continue
                val enclosingDecl = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val argType = inferExpressionTypeName(arg, enclosingDecl, pf.cu)?.let { simpleTypeName(it) } ?: continue
                if (argType == "RecipeHolder") continue
                if (argType == "Recipe" || resolveRecipeKind(argType, index) != null) {
                    val targetClass = when (val scope = call.scope.orElse(null)) {
                        null, is ThisExpr -> enclosingDecl?.nameAsString
                        else -> inferExpressionTypeName(scope, enclosingDecl, pf.cu)?.let { simpleTypeName(it) }
                    }
                    if (targetClass != null) callers.add(targetClass)
                }
            }
        }
        return callers
    }

    private fun migrateRecipeCraftingHolders(
        pf: ParsedFile,
        classesNeedingRecipeBridge: Set<String>
    ): String {
        val edits = mutableListOf<TextEdit>()
        val neededImports = mutableSetOf<String>()
        val starts = lineStarts(pf.source)

        for (decl in pf.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (decl.isInterface) continue
            val isHolder = decl.implementedTypes.any { simpleTypeName(it.nameAsString) == "RecipeCraftingHolder" }
            if (!isHolder) continue
            val className = decl.nameAsString

            for (method in decl.methods) {
                when (method.nameAsString) {
                    "setRecipeUsed" -> {
                        if (method.parameters.size != 1) continue
                        val p0 = method.parameters[0]
                        if (simpleTypeName(p0.typeAsString) != "Recipe") continue
                        val pName = p0.nameAsString
                        val needsBridge = className in classesNeedingRecipeBridge
                        val origText = method.toString()

                        if (needsBridge) {
                            // Keep a non-@Override Recipe<?> overload if internal/external callers pass Recipe<?>,
                            // AND synthesize @Override setRecipeUsed(@Nullable RecipeHolder<?>)
                            val methodRange = method.range.orElse(null) ?: continue
                            val indent = lineIndentAt(pf.source, starts, methodRange.begin.line)
                            val hasOverride = method.annotations.any { it.nameAsString == "Override" }
                            val bridgeMethod = if (hasOverride) {
                                origText.replaceFirst(Regex("""@Override\s*\r?\n\s*"""), "")
                            } else {
                                origText
                            }
                            val holderBodyText = buildHolderSetRecipeUsedMethod(method, pName, indent)
                            val cleanBridge = indentLinesExceptFirst(bridgeMethod, indent)
                            edits += TextEdit(
                                offsetBegin(starts, methodRange),
                                offsetEnd(starts, methodRange),
                                "$holderBodyText\n\n$indent$cleanBridge"
                            )
                            neededImports.add(RECIPE_HOLDER_FQ)
                        } else {
                            // Rewrite in-place to RecipeHolder<?>
                            addNodeReplacement(edits, starts, p0.type, "RecipeHolder<?>")
                            neededImports.add(RECIPE_HOLDER_FQ)
                            rewriteRecipeIdCallsInMethod(method, pName, edits, starts)
                        }
                    }

                    "getRecipeUsed" -> {
                        if (method.parameters.isNotEmpty()) continue
                        if (simpleTypeName(method.typeAsString) != "Recipe") continue
                        addNodeReplacement(edits, starts, method.type, "RecipeHolder<?>")
                        neededImports.add(RECIPE_HOLDER_FQ)
                        val body = method.body.orElse(null) ?: continue
                        for (ret in body.findAll(ReturnStmt::class.java)) {
                            val expr = ret.expression.orElse(null) ?: continue
                            if (expr is NullLiteralExpr) continue
                            val unwrapped = unwrapEnclosed(expr)
                            if (unwrapped is CastExpr && simpleTypeName(unwrapped.typeAsString) == "Recipe") {
                                addNodeReplacement(edits, starts, unwrapped, "(RecipeHolder<?>) (Object) ${unwrapped.expression}")
                            } else if (simpleTypeName(expr.toString()) != "RecipeHolder" && !expr.toString().contains("RecipeHolder")) {
                                addNodeReplacement(edits, starts, expr, "(RecipeHolder<?>) (Object) ($expr)")
                            }
                        }
                    }

                    "awardUsedRecipesAndPopExperience", "getRecipesToAwardAndPopExperience" -> {
                        // Rewrite List<Recipe<?>> -> List<RecipeHolder<?>> and strip .map(...RecipeHolder::value) inside byKey(...)
                        for (t in method.findAll(ClassOrInterfaceType::class.java)) {
                            if (t.nameAsString == "List") {
                                val arg = t.typeArguments.orElse(null)?.firstOrNull() ?: continue
                                if (simpleTypeName(arg.asString()) == "Recipe") {
                                    addNodeReplacement(edits, starts, arg, "RecipeHolder<?>")
                                    neededImports.add(RECIPE_HOLDER_FQ)
                                }
                            }
                        }
                        val body = method.body.orElse(null) ?: continue
                        for (call in body.findAll(MethodCallExpr::class.java)) {
                            if (call.nameAsString == "map" &&
                                call.arguments.size == 1 &&
                                call.arguments[0].toString().endsWith("RecipeHolder::value")
                            ) {
                                val scope = call.scope.orElse(null) ?: continue
                                val scopeRange = scope.range.orElse(null) ?: continue
                                val callRange = call.range.orElse(null) ?: continue
                                val scopeEnd = offsetEnd(starts, scopeRange)
                                val callEnd = offsetEnd(starts, callRange)
                                if (callEnd > scopeEnd) {
                                    edits += TextEdit(scopeEnd, callEnd, "")
                                }
                            }
                        }
                    }
                }
            }
        }

        val resolvedEdits = deduplicateNonOverlapping(edits)
        if (resolvedEdits.isEmpty()) return pf.source
        var result = applyTextEdits(pf.source, resolvedEdits)
        for (imp in neededImports) {
            result = JavaSourceText.addImport(result, imp)
        }
        return result
    }

    private fun buildHolderSetRecipeUsedMethod(
        method: MethodDeclaration,
        paramName: String,
        indent: String
    ): String {
        var holderMethod = method.toString()
        // Update parameter type Recipe<...> -> RecipeHolder<?>
        val origParamType = method.parameters[0].type.toString()
        holderMethod = holderMethod.replaceFirst(
            Regex("""${Regex.escape(origParamType)}\s+${Regex.escape(paramName)}"""),
            "RecipeHolder<?> $paramName"
        )
        // Rewrite LegacyRecipeIds.id(param) or param.getId() -> param.id()
        holderMethod = holderMethod.replace(
            Regex("""\bLegacyRecipeIds\.id\(\s*${Regex.escape(paramName)}\s*\)"""),
            "$paramName.id()"
        )
        holderMethod = holderMethod.replace(
            Regex("""\b${Regex.escape(paramName)}\.getId\(\s*\)"""),
            "$paramName.id()"
        )
        if (!method.annotations.any { it.nameAsString == "Override" }) {
            holderMethod = "@Override\n$holderMethod"
        }
        return indentLinesExceptFirst(holderMethod, indent)
    }

    private fun rewriteRecipeIdCallsInMethod(
        method: MethodDeclaration,
        paramName: String,
        edits: MutableList<TextEdit>,
        starts: IntArray
    ) {
        val body = method.body.orElse(null) ?: return
        for (call in body.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "id" &&
                (call.scope.orElse(null)?.toString() == "LegacyRecipeIds") &&
                call.arguments.size == 1 &&
                call.arguments[0].toString() == paramName
            ) {
                addNodeReplacement(edits, starts, call, "$paramName.id()")
            } else if (call.nameAsString == "getId" &&
                call.arguments.isEmpty() &&
                call.scope.orElse(null)?.toString() == paramName
            ) {
                addNodeReplacement(edits, starts, call, "$paramName.id()")
            }
        }
    }

    private fun migrateGenericSerializerHolders(
        pf: ParsedFile,
        genericSerializers: Map<String, GenericSerializerInfo>
    ): String {
        if (genericSerializers.isEmpty()) return pf.source
        val edits = mutableListOf<TextEdit>()
        val starts = lineStarts(pf.source)
        val filePkg = pf.cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val hasWildcardImport = pf.cu.imports.map { it.nameAsString }.toSet()

        for (typeNode in pf.cu.findAll(ClassOrInterfaceType::class.java)) {
            if (simpleTypeName(typeNode.nameAsString) != "DeferredHolder") continue
            val args = typeNode.typeArguments.orElse(null) ?: continue
            if (args.size != 2) continue
            val firstArg = args[0] as? ClassOrInterfaceType ?: continue
            if (simpleTypeName(firstArg.nameAsString) != "RecipeSerializer") continue
            val secondArg = args[1] as? ClassOrInterfaceType ?: continue
            if (secondArg.typeArguments.isPresent && !secondArg.typeArguments.get().isEmpty()) continue

            val rawName = secondArg.nameWithScope
            val info = genericSerializers[rawName]
                ?: genericSerializers[simpleTypeName(rawName)]
                ?: continue

            val argName = chooseInScopeTypeName(info, pf.cu, filePkg, hasWildcardImport)
            addNodeReplacement(edits, starts, secondArg, "$rawName<$argName>")
        }

        if (edits.isEmpty()) return pf.source
        return applyTextEdits(pf.source, deduplicateNonOverlapping(edits))
    }

    private fun chooseInScopeTypeName(
        info: GenericSerializerInfo,
        cu: CompilationUnit,
        filePkg: String,
        imports: Set<String>
    ): String {
        if (info.packageName.isEmpty() || info.packageName == filePkg) return info.boundSimpleName
        if (info.boundQualifiedName in imports) return info.boundSimpleName
        if (cu.imports.any { it.isAsterisk && it.nameAsString == info.packageName }) return info.boundSimpleName
        return info.boundQualifiedName
    }

    private data class WrappedContainerArg(
        val code: String,
        val imports: Set<String>,
        val usesLegacyRecipeInputs: Boolean
    )

    private fun wrapContainerArgForKind(
        arg: Expression,
        kind: RecipeInputKind,
        enclosingDecl: ClassOrInterfaceDeclaration?,
        cu: CompilationUnit,
        index: RecipeContractIndex
    ): WrappedContainerArg? {
        if (isAlreadyRecipeInput(arg, enclosingDecl, cu)) return null
        val argText = arg.toString().trim()
        val argType = inferContainerExpressionType(arg, enclosingDecl, cu)

        return when (kind) {
            RecipeInputKind.CRAFTING -> {
                if (argType == "CraftingContainer" || argType == "TransientCraftingContainer") {
                    WrappedContainerArg("$argText.asCraftInput()", emptySet(), false)
                } else {
                    null
                }
            }
            RecipeInputKind.SINGLE -> {
                if (!isContainerLikeType(argType, index)) return null
                WrappedContainerArg("LegacyRecipeInputs.single($argText)", emptySet(), true)
            }
            RecipeInputKind.GENERIC -> {
                if (!isContainerLikeType(argType, index)) return null
                WrappedContainerArg("LegacyRecipeInputs.of($argText)", emptySet(), true)
            }
        }
    }

    private fun isAlreadyRecipeInput(
        arg: Expression,
        enclosingDecl: ClassOrInterfaceDeclaration?,
        cu: CompilationUnit
    ): Boolean {
        val text = arg.toString()
        if (text.contains("SingleRecipeInput") ||
            text.contains("CraftingInput") ||
            text.contains("LegacyRecipeInputs") ||
            text.contains(".asCraftInput()")
        ) {
            return true
        }
        val t = inferExpressionTypeName(arg, enclosingDecl, cu)?.let { simpleTypeName(it) } ?: return false
        return t == "SingleRecipeInput" || t == "CraftingInput" || t == "RecipeInput" || t == "RecipeWrapper"
    }

    private fun isContainerLikeType(typeName: String?, index: RecipeContractIndex): Boolean {
        if (typeName == null) return false
        val s = simpleTypeName(typeName)
        if (s in setOf("Container", "WorldlyContainer", "SimpleContainer", "CraftingContainer", "TransientCraftingContainer")) {
            return true
        }
        if (s in index.containerClasses) return true
        return TargetMembers.classesNamed(s).any { fqn ->
            TargetMembers.inheritsFrom(fqn, "net.minecraft.world.Container")
        }
    }

    private fun inferContainerExpressionType(
        arg: Expression,
        enclosingDecl: ClassOrInterfaceDeclaration?,
        cu: CompilationUnit
    ): String? {
        val unwrapped = unwrapEnclosed(arg)
        if (unwrapped is ThisExpr) return enclosingDecl?.nameAsString
        if (unwrapped is CastExpr) return simpleTypeName(unwrapped.typeAsString)
        if (unwrapped is ObjectCreationExpr) return simpleTypeName(unwrapped.typeAsString)
        return inferExpressionTypeName(unwrapped, enclosingDecl, cu)?.let { simpleTypeName(it) }
    }

    private fun inferRecipeKindFromRecipeTypeExpr(
        expr: Expression,
        enclosingDecl: ClassOrInterfaceDeclaration?,
        @Suppress("UNUSED_PARAMETER") cu: CompilationUnit?,
        index: RecipeContractIndex
    ): RecipeInputKind? {
        val recipeTypeName = inferRecipeTypeNameFromExpr(expr, enclosingDecl, index) ?: return null
        return resolveRecipeKind(simpleTypeName(recipeTypeName), index)
    }

    private fun inferRecipeTypeNameFromExpr(
        expr: Expression,
        enclosingDecl: ClassOrInterfaceDeclaration?,
        index: RecipeContractIndex
    ): String? {
        val unwrapped = unwrapEnclosed(expr)
        if (unwrapped is CastExpr) {
            val arg = extractRecipeTypeArgument(unwrapped.type)
            if (arg != null && arg != "?" && !arg.startsWith("?")) return arg
        }
        if (unwrapped is FieldAccessExpr) {
            val scopeStr = simpleTypeName(unwrapped.scope.toString())
            val fieldName = unwrapped.nameAsString
            if (scopeStr == "RecipeType") {
                return vanillaRecipeTypeFromConstant(fieldName)
            }
            index.recipeTypeFields[scopeStr to fieldName]?.let { return it }
            if (unwrapped.scope is ThisExpr && enclosingDecl != null) {
                index.recipeTypeFields[enclosingDecl.nameAsString to fieldName]?.let { return it }
            }
            val scopeVarType = if (unwrapped.scope is ThisExpr) enclosingDecl?.nameAsString
            else inferExpressionTypeName(unwrapped.scope, enclosingDecl, cu = null)?.let { simpleTypeName(it) }
            if (scopeVarType != null) {
                index.recipeTypeFields[scopeVarType to fieldName]?.let { return it }
            }
        }
        if (unwrapped is NameExpr) {
            val name = unwrapped.nameAsString
            if (enclosingDecl != null) {
                index.recipeTypeFields[enclosingDecl.nameAsString to name]?.let { return it }
            }
            index.recipeTypeUnambiguousFields[name]?.let { return it }
        }
        if (unwrapped is MethodCallExpr && unwrapped.nameAsString == "getRecipeType") {
            val scope = unwrapped.scope.orElse(null)
            val ownerClass = when (scope) {
                null, is ThisExpr -> enclosingDecl?.nameAsString
                else -> inferExpressionTypeName(scope, enclosingDecl, cu = null)?.let { simpleTypeName(it) }
            }
            if (ownerClass != null) {
                // Check methods or fields of ownerClass
                val methodRet = index.recipeTypeFields[ownerClass to "recipeType"]
                if (methodRet != null) return methodRet
            }
        }
        if (enclosingDecl != null) {
            val exprType = inferExpressionTypeName(unwrapped, enclosingDecl, cu = null)
            if (exprType != null && simpleTypeName(exprType) != "RecipeType") {
                return simpleTypeName(exprType)
            }
        }
        return null
    }

    private fun inferCastRecipeInputKind(
        expr: Expression,
        enclosingDecl: ClassOrInterfaceDeclaration?,
        cu: CompilationUnit,
        index: RecipeContractIndex
    ): RecipeInputKind? {
        val exprType = inferExpressionTypeName(expr, enclosingDecl, cu)?.let { simpleTypeName(it) }
        if (exprType != null && exprType != "Recipe") {
            resolveRecipeKind(exprType, index)?.let { return it }
        }
        val unwrapped = unwrapEnclosed(expr)
        if (unwrapped is NameExpr) {
            inferLocalRecipeVariableKind(unwrapped, enclosingDecl, cu, index)?.let { return it }
        }
        if (enclosingDecl != null) {
            val fieldKinds = enclosingDecl.fields.mapNotNull { field ->
                extractRecipeTypeArgument(field.elementType)?.let { resolveRecipeKind(simpleTypeName(it), index) }
            }.toSet()
            if (fieldKinds.size == 1) return fieldKinds.first()
            index.classRecipeKinds[enclosingDecl.nameAsString]?.let { return it }
            inferClassRecipeKindFromMembers(enclosingDecl, index)?.let { return it }
        }
        return null
    }

    private fun inferLocalRecipeVariableKind(
        varExpr: NameExpr,
        enclosingDecl: ClassOrInterfaceDeclaration?,
        cu: CompilationUnit,
        index: RecipeContractIndex
    ): RecipeInputKind? {
        val method = varExpr.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val varName = varExpr.nameAsString
        val kinds = mutableSetOf<RecipeInputKind>()
        for (vd in method.findAll(VariableDeclarator::class.java)) {
            if (vd.nameAsString == varName && vd.initializer.isPresent) {
                for (call in vd.initializer.get().findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString == "getRecipeFor" && call.arguments.size == 3) {
                        inferRecipeKindFromRecipeTypeExpr(call.arguments[0], enclosingDecl, cu, index)
                            ?.let { kinds.add(it) }
                    }
                }
            }
        }
        for (assign in method.findAll(AssignExpr::class.java)) {
            if ((assign.target as? NameExpr)?.nameAsString == varName) {
                for (call in assign.value.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString == "getRecipeFor" && call.arguments.size == 3) {
                        inferRecipeKindFromRecipeTypeExpr(call.arguments[0], enclosingDecl, cu, index)
                            ?.let { kinds.add(it) }
                    }
                }
            }
        }
        return if (kinds.size == 1) kinds.first() else null
    }

    private fun inferClassRecipeKindFromMembers(
        decl: ClassOrInterfaceDeclaration,
        index: RecipeContractIndex
    ): RecipeInputKind? {
        val foundKinds = mutableSetOf<RecipeInputKind>()
        for (field in decl.fields) {
            extractRecipeTypeArgument(field.elementType)?.let { r ->
                resolveRecipeKind(simpleTypeName(r), index)?.let { foundKinds.add(it) }
            }
        }
        for (cast in decl.findAll(CastExpr::class.java)) {
            extractRecipeTypeArgument(cast.type)?.let { r ->
                resolveRecipeKind(simpleTypeName(r), index)?.let { foundKinds.add(it) }
            }
        }
        for (call in decl.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getRecipeFor" && call.arguments.size == 3) {
                inferRecipeKindFromRecipeTypeExpr(call.arguments[0], decl, decl.findCompilationUnit().orElse(null), index)
                    ?.let { foundKinds.add(it) }
            }
        }
        for (fa in decl.findAll(FieldAccessExpr::class.java)) {
            val owner = simpleTypeName(fa.scope.toString())
            index.recipeTypeFields[owner to fa.nameAsString]?.let { r ->
                resolveRecipeKind(simpleTypeName(r), index)?.let { foundKinds.add(it) }
            }
        }
        return if (foundKinds.size == 1) foundKinds.first() else null
    }

    private fun inferExpressionTypeName(
        expr: Expression,
        enclosingDecl: ClassOrInterfaceDeclaration?,
        cu: CompilationUnit?
    ): String? {
        val unwrapped = unwrapEnclosed(expr)
        when (unwrapped) {
            is ThisExpr -> return enclosingDecl?.nameAsString
            is CastExpr -> return unwrapped.typeAsString
            is ObjectCreationExpr -> return unwrapped.typeAsString
            is NameExpr -> {
                val targetName = unwrapped.nameAsString
                // Search enclosing method locals / params / lambda params first
                var cursor: Node? = unwrapped.parentNode.orElse(null)
                while (cursor != null) {
                    if (cursor is MethodDeclaration) {
                        cursor.parameters.firstOrNull { it.nameAsString == targetName }
                            ?.let { return it.typeAsString }
                        cursor.findAll(VariableDeclarator::class.java)
                            .firstOrNull { it.nameAsString == targetName && it.range.map { r -> r.isBefore(unwrapped.range.get().begin) }.orElse(true) }
                            ?.let { return it.typeAsString }
                        break
                    }
                    if (cursor is ConstructorDeclaration) {
                        cursor.parameters.firstOrNull { it.nameAsString == targetName }
                            ?.let { return it.typeAsString }
                        cursor.findAll(VariableDeclarator::class.java)
                            .firstOrNull { it.nameAsString == targetName && it.range.map { r -> r.isBefore(unwrapped.range.get().begin) }.orElse(true) }
                            ?.let { return it.typeAsString }
                        break
                    }
                    cursor = cursor.parentNode.orElse(null)
                }
                if (enclosingDecl != null) {
                    for (field in enclosingDecl.fields) {
                        if (field.variables.any { it.nameAsString == targetName }) {
                            return field.elementType.asString()
                        }
                    }
                }
                return null
            }
            is FieldAccessExpr -> {
                val scope = unwrapped.scope
                if (scope is ThisExpr && enclosingDecl != null) {
                    for (field in enclosingDecl.fields) {
                        if (field.variables.any { it.nameAsString == unwrapped.nameAsString }) {
                            return field.elementType.asString()
                        }
                    }
                }
                return null
            }
            is MethodCallExpr -> {
                val scope = unwrapped.scope.orElse(null)
                if (unwrapped.nameAsString == "getRecipeType" && scope != null) {
                    return "RecipeType"
                }
                if (unwrapped.nameAsString == "getRecipeManager") return "RecipeManager"
                return null
            }
            else -> return null
        }
    }

    private fun needsRecipeHolderSingleUnwrap(orElseCall: MethodCallExpr): Boolean {
        var child: Node = orElseCall
        var cursor: Node? = orElseCall.parentNode.orElse(null)
        while (cursor is EnclosedExpr || cursor is ConditionalExpr) {
            child = cursor
            cursor = cursor.parentNode.orElse(null)
        }
        return when (cursor) {
            is VariableDeclarator -> simpleTypeName(cursor.typeAsString) != "RecipeHolder"
            is AssignExpr -> {
                val targetType = inferExpressionTypeName(
                    cursor.target,
                    cursor.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null),
                    cursor.findCompilationUnit().orElse(null)
                )
                targetType == null || simpleTypeName(targetType) != "RecipeHolder"
            }
            is CastExpr -> simpleTypeName(cursor.typeAsString) != "RecipeHolder"
            is ReturnStmt -> {
                val method = cursor.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
                simpleTypeName(method.typeAsString) != "RecipeHolder"
            }
            is MethodCallExpr -> {
                if (cursor.scope.orElse(null) === child) return false
                cursor.nameAsString != "setRecipeUsed" &&
                    cursor.nameAsString != "awardRecipes" &&
                    !cursor.nameAsString.contains("Holder", ignoreCase = true)
            }
            else -> false
        }
    }

    private fun needsRecipeHolderListUnwrap(getAllCall: MethodCallExpr): Boolean {
        var cursor: Node? = getAllCall.parentNode.orElse(null)
        while (cursor is EnclosedExpr) cursor = cursor.parentNode.orElse(null)
        val expectedListArg: String? = when (cursor) {
            is VariableDeclarator -> extractFirstTypeArg(cursor.type)
            is ReturnStmt -> cursor.findAncestor(MethodDeclaration::class.java).orElse(null)?.let { extractFirstTypeArg(it.type) }
            else -> null
        }
        if (expectedListArg == null) return false
        return simpleTypeName(expectedListArg) != "RecipeHolder"
    }

    private fun extractFirstTypeArg(type: Type): String? {
        val cit = type as? ClassOrInterfaceType ?: return null
        if (simpleTypeName(cit.nameAsString) !in setOf("List", "Collection", "Iterable")) return null
        return cit.typeArguments.orElse(null)?.firstOrNull()?.asString()
    }

    private fun resolveRecipeKind(typeName: String, index: RecipeContractIndex): RecipeInputKind? {
        val simple = simpleTypeName(typeName)
        index.recipeKinds[simple]?.let { return it }
        return vanillaRecipeKindByName(simple)
    }

    private fun vanillaRecipeKindForSupertypes(cu: CompilationUnit, type: ClassOrInterfaceDeclaration): RecipeInputKind? {
        for (ext in type.extendedTypes) {
            val simple = simpleTypeName(ext.nameAsString)
            vanillaRecipeKindByName(simple)?.let { return it }
            val resolved = resolveTypeFqn(cu, ext.nameAsString) ?: continue
            if (TargetMembers.inheritsFrom(resolved, "net.minecraft.world.item.crafting.AbstractCookingRecipe") ||
                TargetMembers.inheritsFrom(resolved, "net.minecraft.world.item.crafting.SingleItemRecipe")
            ) {
                return RecipeInputKind.SINGLE
            }
            if (TargetMembers.inheritsFrom(resolved, CRAFTING_RECIPE_FQ)) {
                return RecipeInputKind.CRAFTING
            }
        }
        return null
    }

    private fun vanillaRecipeKindByName(simple: String): RecipeInputKind? = when (simple) {
        "AbstractCookingRecipe", "SmeltingRecipe", "BlastingRecipe", "SmokingRecipe",
        "CampfireCookingRecipe", "SingleItemRecipe", "StonecutterRecipe" -> RecipeInputKind.SINGLE
        "CraftingRecipe", "CustomRecipe", "ShapedRecipe", "ShapelessRecipe" -> RecipeInputKind.CRAFTING
        else -> null
    }

    private fun vanillaRecipeTypeFromConstant(constantName: String): String? = when (constantName) {
        "CRAFTING" -> "CraftingRecipe"
        "SMELTING" -> "SmeltingRecipe"
        "BLASTING" -> "BlastingRecipe"
        "SMOKING" -> "SmokingRecipe"
        "CAMPFIRE_COOKING" -> "CampfireCookingRecipe"
        "STONECUTTING" -> "StonecutterRecipe"
        else -> null
    }

    private fun implementsOrExtendsContainer(type: ClassOrInterfaceDeclaration, facts: ProjectValueFacts): Boolean {
        val name = type.nameAsString
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(name)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            if (cur in setOf("Container", "WorldlyContainer", "CraftingContainer", "BaseContainerBlockEntity", "RandomizableContainerBlockEntity")) {
                return true
            }
            facts.parents[cur]?.let { queue.add(it) }
            facts.interfaces[cur]?.forEach { queue.add(it) }
        }
        return (type.extendedTypes + type.implementedTypes).any {
            simpleTypeName(it.nameAsString) in setOf(
                "Container", "WorldlyContainer", "CraftingContainer",
                "BaseContainerBlockEntity", "RandomizableContainerBlockEntity"
            )
        }
    }

    private fun implementsRecipeSerializer(type: ClassOrInterfaceDeclaration): Boolean =
        type.implementedTypes.any { simpleTypeName(it.nameAsString) == "RecipeSerializer" }

    private fun findImplementedRecipeSerializerArg(type: ClassOrInterfaceDeclaration): String? {
        val sup = type.implementedTypes.firstOrNull { simpleTypeName(it.nameAsString) == "RecipeSerializer" } ?: return null
        return sup.typeArguments.orElse(null)?.firstOrNull()?.asString()
    }

    private fun extractRecipeTypeArgument(type: Type): String? {
        val cit = type as? ClassOrInterfaceType ?: return null
        if (simpleTypeName(cit.nameAsString) != "RecipeType") return null
        val arg = cit.typeArguments.orElse(null)?.firstOrNull() ?: return null
        val text = arg.asString().trim()
        return text.removePrefix("? extends ").trim()
    }

    private fun enclosingChain(node: ClassOrInterfaceDeclaration): List<String> {
        val result = mutableListOf<String>()
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is TypeDeclaration<*>) result.add(0, cur.nameAsString)
            cur = cur.parentNode.orElse(null)
        }
        return result
    }

    private fun resolveTypeFqn(cu: CompilationUnit, name: String): String? {
        if (name.contains('.')) return name
        cu.imports.firstOrNull { !it.isAsterisk && it.nameAsString.endsWith(".$name") }
            ?.let { return it.nameAsString }
        val wildcards = cu.imports.filter { it.isAsterisk }.map { it.nameAsString }
        for (w in wildcards) {
            val candidate = "$w.$name"
            if (TargetMembers.hasClass(candidate)) return candidate
        }
        val vanillaCrafting = "net.minecraft.world.item.crafting.$name"
        if (TargetMembers.hasClass(vanillaCrafting)) return vanillaCrafting
        return null
    }

    private fun collectTransitiveSubtypes(root: String, subtypes: Map<String, Set<String>>): Set<String> {
        val result = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        subtypes[root]?.forEach { queue.add(it) }
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (result.add(cur)) subtypes[cur]?.forEach { queue.add(it) }
        }
        return result
    }

    private fun collectTransitiveSupertypes(root: String, supertypes: Map<String, Set<String>>): List<String> {
        val result = mutableListOf<String>()
        val visited = mutableSetOf(root)
        val queue = ArrayDeque<String>()
        supertypes[root]?.forEach { queue.add(it) }
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (visited.add(cur)) {
                result.add(cur)
                supertypes[cur]?.forEach { queue.add(it) }
            }
        }
        return result
    }

    private fun inputImportFor(kind: RecipeInputKind): String = when (kind) {
        RecipeInputKind.SINGLE -> SINGLE_RECIPE_INPUT_FQ
        RecipeInputKind.CRAFTING -> CRAFTING_INPUT_FQ
        RecipeInputKind.GENERIC -> RECIPE_INPUT_FQ
    }

    private fun simpleTypeName(raw: String): String =
        raw.substringBefore('<').substringAfterLast('.').trim()

    private fun unwrapEnclosed(expr: Expression): Expression {
        var cur = expr
        while (cur is EnclosedExpr) cur = cur.inner
        return cur
    }

    private fun lineStarts(source: String): IntArray {
        val starts = mutableListOf(0)
        for (i in source.indices) {
            if (source[i] == '\n') starts.add(i + 1)
        }
        return starts.toIntArray()
    }

    private fun lineIndentAt(source: String, starts: IntArray, line1Based: Int): String {
        val start = starts[(line1Based - 1).coerceIn(0, starts.lastIndex)]
        var end = start
        while (end < source.length && (source[end] == ' ' || source[end] == '\t')) end++
        return source.substring(start, end)
    }

    private fun indentLinesExceptFirst(text: String, indent: String): String {
        val lines = text.lines()
        if (lines.size <= 1) return text
        return (listOf(lines.first()) + lines.drop(1).map { if (it.isBlank()) it else "$indent$it" }).joinToString("\n")
    }

    private fun offsetBegin(starts: IntArray, range: com.github.javaparser.Range): Int =
        starts[range.begin.line - 1] + range.begin.column - 1

    private fun offsetEnd(starts: IntArray, range: com.github.javaparser.Range): Int =
        starts[range.end.line - 1] + range.end.column

    private fun addNodeReplacement(
        edits: MutableList<TextEdit>,
        starts: IntArray,
        node: Node,
        replacement: String
    ) {
        val range = node.range.orElse(null) ?: return
        edits += TextEdit(offsetBegin(starts, range), offsetEnd(starts, range), replacement)
    }

    private fun deduplicateNonOverlapping(edits: List<TextEdit>): List<TextEdit> {
        val sorted = edits.sortedWith(compareBy<TextEdit> { it.start }.thenByDescending { it.end })
        val kept = mutableListOf<TextEdit>()
        var lastEnd = -1
        for (edit in sorted) {
            if (edit.start >= lastEnd) {
                kept.add(edit)
                lastEnd = edit.end
            }
        }
        return kept
    }

    private fun applyTextEdits(source: String, edits: List<TextEdit>): String {
        val sorted = edits.sortedWith(compareByDescending<TextEdit> { it.start }.thenByDescending { it.end })
        val sb = StringBuilder(source)
        for (edit in sorted) {
            sb.replace(edit.start, edit.end, edit.replacement)
        }
        return sb.toString()
    }

    private fun helperSource(compatPackage: String): String = """
        package $compatPackage;

        import net.minecraft.world.Container;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.crafting.RecipeInput;
        import net.minecraft.world.item.crafting.SingleRecipeInput;

        public final class LegacyRecipeInputs {
            private LegacyRecipeInputs() {
            }

            public static SingleRecipeInput single(Container container) {
                if (container == null || container.getContainerSize() <= 0) {
                    return new SingleRecipeInput(ItemStack.EMPTY);
                }
                return new SingleRecipeInput(container.getItem(0));
            }

            public static RecipeInput of(Container container) {
                if (container == null) {
                    return new SingleRecipeInput(ItemStack.EMPTY);
                }
                return new RecipeInput() {
                    @Override
                    public ItemStack getItem(int slot) {
                        return container.getItem(slot);
                    }

                    @Override
                    public int size() {
                        return container.getContainerSize();
                    }
                };
            }
        }
    """.trimIndent() + "\n"
}
