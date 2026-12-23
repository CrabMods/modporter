package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Type-aware JavaParser 17 AST migration pass for Forge 1.18.2 -> Forge 1.19.2.
 * Uses paired SDK bytecode indices (`Forge1182SdkIndex`) and `--port-catalog` candidates
 * with zero mod-specific logic and zero reflection fallbacks.
 */
internal class Forge1182ToForge1192TypedApiPass(
    private val sdkContext: Forge1182SdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.18.2 -> 1.19.2 typed Java AST migration"
    override val order = 30
    override val registeredRuleIds = Forge1182SemanticRewriters.ALL_RULE_IDS

    override fun analyze(projectDir: Path) = run(projectDir, apply = false)
    override fun apply(projectDir: Path) = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (sdkContext.sdkPair == null) {
            return PassResult(
                passName = name,
                changes = emptyList(),
                errors = listOf("Typed AST migration requires --sdk-lock with valid 1.18.2 and 1.19.2 SDKs"),
                registeredRuleIds = registeredRuleIds,
            )
        }

        val javaFiles = Forge1182JavaLayout.javaFiles(project, includeTests = false)
        if (javaFiles.isEmpty()) {
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)
        }

        val session = sdkContext.createSourceSolverSession(project) ?: return PassResult(
            passName = name,
            changes = emptyList(),
            errors = listOf("Typed AST migration requires --sdk-lock with valid 1.18.2 and 1.19.2 SDKs"),
            registeredRuleIds = registeredRuleIds,
        )
        return session.use { activeSession ->
            val parserConfig = ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setSymbolResolver(JavaSymbolSolver(activeSession.solver))
            val parser = JavaParser(parserConfig)

        val parsed = mutableListOf<Triple<Path, String, CompilationUnit>>()
        val parseErrors = mutableListOf<String>()
        for (file in javaFiles) {
            val raw = Forge1182JavaLayout.readUtf8(file)
            val result = runCatching { parser.parse(raw) }.getOrNull()
            val cu = result?.result?.orElse(null)
            if (cu == null) {
                parseErrors += "Failed to parse Java file: $file"
                continue
            }
            parsed += Triple(file, raw, cu)
        }

        // Pre-scan source types and field/method signatures across the project
        val sourceClassFqns = linkedSetOf<String>()
        val sourceSimpleToFqns = linkedMapOf<String, MutableList<String>>()
        val sourceHierarchy = linkedMapOf<String, List<String>>()
        val sourceFieldTypes = linkedMapOf<Pair<String, String>, String>()
        val sourceBiomeTagCollectionFields = linkedSetOf<Pair<String, String>>()
        val sourceMethodReturnTypes = linkedMapOf<Pair<String, String>, String>()

        for ((_, _, cu) in parsed) {
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val fqn = Forge1182SemanticRewriters.typeFqn(cu, td)
                sourceClassFqns += fqn
                sourceSimpleToFqns.getOrPut(td.nameAsString) { mutableListOf() } += fqn
            }
        }

        for ((_, _, cu) in parsed) {
            val impMap = Forge1182SemanticRewriters.buildImportMap(cu)
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val fqn = Forge1182SemanticRewriters.typeFqn(cu, td)
                val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                val parents = mutableListOf<String>()
                if (td is ClassOrInterfaceDeclaration) {
                for (t in td.extendedTypes.toList() + td.implementedTypes.toList()) {
                    val resolved = resolveInitialType(t, td, cu, impMap, pkg, sourceSimpleToFqns)
                    if (resolved != null) parents += resolved
                }
            } else if (td is EnumDeclaration) {
                for (t in td.implementedTypes) {
                    val resolved = resolveInitialType(t, td, cu, impMap, pkg, sourceSimpleToFqns)
                    if (resolved != null) parents += resolved
                }
            }
            if (parents.isNotEmpty()) sourceHierarchy[fqn] = parents

            for (fd in td.fields) {
                val rawFieldType = fd.commonType.asString()
                val fType = (fd.commonType as? ClassOrInterfaceType)?.let {
                    resolveInitialType(it, td, cu, impMap, pkg, sourceSimpleToFqns)
                } ?: rawFieldType
                val isBiomeTagCol = "BiomeDictionary.Type" in rawFieldType || "TagKey<Biome>" in rawFieldType
                for (v in fd.variables) {
                    sourceFieldTypes[fqn to v.nameAsString] = fType
                    if (isBiomeTagCol) sourceBiomeTagCollectionFields += fqn to v.nameAsString
                }
            }
            for (md in td.methods) {
                val rType = (md.type as? ClassOrInterfaceType)?.let {
                    resolveInitialType(it, td, cu, impMap, pkg, sourceSimpleToFqns)
                } ?: md.type.asString()
                sourceMethodReturnTypes[fqn to md.nameAsString] = rType
            }
            }
        }

        val defaultModId = sdkContext.detectModId(project)

        // Pre-scan StructureFeature subclasses, StructureType RegistryObjects, and `.setRegistryName` helpers
        val structureClassNames = linkedSetOf<String>()
        val structureTypeRegistrations = linkedMapOf<String, Forge1182StructureRewriter.StructureTypeReg>()
        val customRegistries = linkedMapOf<String, Forge1182SemanticRewriters.CustomRegistryInfo>()
        val customRegistryInterfacesWithImplGetName = linkedSetOf<String>()
        val registryNameHelpers = linkedMapOf<Pair<String, Int>, Forge1182SemanticRewriters.RegistryNameHelper>()
        val projectRandomSourceMethods = linkedSetOf<Triple<String, Pair<String, Int>, Int>>()
        val jeiCategoryRecipeTypes = linkedMapOf<String, String>()

        for ((_, _, cu) in parsed) {
            val impMap = Forge1182SemanticRewriters.buildImportMap(cu)
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val catType = cls.implementedTypes.firstOrNull {
                    val n = it.nameWithScope.substringBefore('<')
                    n == "IRecipeCategory" || n.endsWith(".IRecipeCategory")
                } ?: continue
                val uidRet = cls.methods.firstOrNull { it.nameAsString == "getUid" && it.parameters.isEmpty() }
                    ?.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java)
                    ?.firstOrNull()?.expression?.orElse(null)?.toString()?.trim()
                    ?: continue
                val clsExpr = cls.methods.firstOrNull { it.nameAsString == "getRecipeClass" && it.parameters.isEmpty() }
                    ?.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java)
                    ?.firstOrNull()?.type as? ClassOrInterfaceType
                val recipeTypeArg = catType.typeArguments.orElse(null)?.firstOrNull() as? ClassOrInterfaceType
                val resolvedRecipeFqn = (clsExpr ?: recipeTypeArg)?.let {
                    resolveInitialType(it, cls, cu, impMap, pkg, sourceSimpleToFqns)
                } ?: continue
                jeiCategoryRecipeTypes[uidRet] = resolvedRecipeFqn
            }
        }

        for ((_, _, cu) in parsed) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (cls.extendedTypes.any {
                        val n = it.nameWithScope.substringBefore('<')
                        n == "StructureFeature" || n.endsWith(".StructureFeature") ||
                            n == "JigsawFeature" || n.endsWith(".JigsawFeature")
                    }
                ) {
                    structureClassNames += cls.nameAsString
                }
            }
        }
        for ((_, _, cu) in parsed) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val clsSimple = cls.nameAsString
                val clsFqn = if (pkg.isNotEmpty()) "$pkg.$clsSimple" else clsSimple
                for (fd in cls.fields) {
                    for (v in fd.variables) {
                        val typeStr = v.typeAsString
                        if (typeStr.startsWith("RegistryObject")) {
                            val initCall = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                            if (initCall.nameAsString != "register" || initCall.arguments.size < 2) continue
                            val factory = initCall.arguments[1]
                            val createdClass = when (factory) {
                                is MethodReferenceExpr -> if (factory.identifier == "new") factory.scope.toString().substringAfterLast('.') else null
                                is LambdaExpr -> factory.findAll(ObjectCreationExpr::class.java).firstOrNull()?.type?.nameAsString
                                else -> null
                            } ?: continue
                            if (createdClass in structureClassNames) {
                                structureTypeRegistrations[createdClass] = Forge1182StructureRewriter.StructureTypeReg(
                                    holderOwnerFqn = clsFqn,
                                    holderOwnerSimple = clsSimple,
                                    fieldName = v.nameAsString,
                                    viaRegistryObject = true,
                                )
                            }
                        } else if (typeStr.startsWith("RegistryEntry")) {
                            val initCall = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                            if (initCall.nameAsString != "simple" || initCall.arguments.size != 3) continue
                            val clsArg = initCall.arguments[1] as? com.github.javaparser.ast.expr.ClassExpr ?: continue
                            val clsArgName = clsArg.type.asString().substringBefore('<').substringAfterLast('.')
                            if (clsArgName != "StructureFeature" && clsArgName != "JigsawFeature" && clsArgName != "Structure") continue
                            val factory = initCall.arguments[2]
                            val createdClass = when (factory) {
                                is MethodReferenceExpr -> if (factory.identifier == "new") factory.scope.toString().substringAfterLast('.') else null
                                is LambdaExpr -> factory.findAll(ObjectCreationExpr::class.java).firstOrNull()?.type?.nameAsString
                                else -> null
                            } ?: continue
                            if (createdClass in structureClassNames && createdClass !in structureTypeRegistrations) {
                                structureTypeRegistrations[createdClass] = Forge1182StructureRewriter.StructureTypeReg(
                                    holderOwnerFqn = clsFqn,
                                    holderOwnerSimple = clsSimple,
                                    fieldName = v.nameAsString,
                                    viaRegistryObject = true,
                                )
                            }
                        } else if (typeStr.substringBefore('<').substringAfterLast('.') == "StructureFeature") {
                            val oce = v.initializer.orElse(null) as? ObjectCreationExpr ?: continue
                            val createdClass = oce.type.nameAsString
                            if (createdClass in structureClassNames) {
                                structureTypeRegistrations[createdClass] = Forge1182StructureRewriter.StructureTypeReg(
                                    holderOwnerFqn = clsFqn,
                                    holderOwnerSimple = clsSimple,
                                    fieldName = v.nameAsString,
                                    viaRegistryObject = false,
                                )
                            }
                        }
                    }
                }
                for (md in cls.methods) {
                    if (md.type.isVoidType) continue
                    if (md.parameters.any { "RegistryEvent" in it.typeAsString || "RegisterEvent" in it.typeAsString }) continue
                    val regCall = md.findAll(MethodCallExpr::class.java)
                        .firstOrNull { it.nameAsString == "setRegistryName" && it.arguments.isNotEmpty() } ?: continue
                    registryNameHelpers[md.nameAsString to md.parameters.size] = Forge1182SemanticRewriters.RegistryNameHelper(
                        ownerFqn = clsFqn,
                        paramNames = md.parameters.map { it.nameAsString },
                        rawArgs = regCall.arguments.map { it.clone() },
                    )
                }
            }
        }

        for ((_, _, cu) in parsed) {
            val impMap = Forge1182SemanticRewriters.buildImportMap(cu)
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val clsSimple = cls.nameAsString
                val clsFqn = Forge1182SemanticRewriters.typeFqn(cu, cls)
                val drFieldToEntry = linkedMapOf<String, String>()
                for (fd in cls.fields) {
                    if (!fd.isStatic) continue
                    for (v in fd.variables) {
                        val vType = v.type as? ClassOrInterfaceType ?: continue
                        val rawBase = vType.nameWithScope.substringBefore('<')
                        if (rawBase == "DeferredRegister" || rawBase == "net.minecraftforge.registries.DeferredRegister") {
                            val initCall = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                            if (initCall.nameAsString != "create" || initCall.arguments.size != 2) continue
                            val arg0 = initCall.arguments[0]
                            val arg0Str = arg0.toString()
                            if (arg0Str.startsWith("ForgeRegistries.") || arg0Str.startsWith("net.minecraftforge.registries.ForgeRegistries.") ||
                                arg0Str.startsWith("Registry.") || arg0Str.startsWith("net.minecraft.core.Registry.") ||
                                arg0 is com.github.javaparser.ast.expr.ClassExpr
                            ) continue
                            val typeArg = vType.typeArguments.orElse(null)?.firstOrNull() as? ClassOrInterfaceType ?: continue
                            val entryFqn = resolveInitialType(typeArg, cls, cu, impMap, pkg, sourceSimpleToFqns) ?: continue
                            val regNameField = if (arg0 is com.github.javaparser.ast.expr.NameExpr) arg0.nameAsString else null
                            val regNameLit = if (regNameField == null && arg0 is ObjectCreationExpr) arg0.toString() else null
                            if (regNameField == null && regNameLit == null) continue
                            customRegistries[entryFqn] = Forge1182SemanticRewriters.CustomRegistryInfo(
                                entryTypeFqn = entryFqn,
                                ownerClassFqn = clsFqn,
                                ownerSimpleName = clsSimple,
                                registryNameField = regNameField,
                                registryNameLiteral = regNameLit,
                                supplierField = null,
                            )
                            drFieldToEntry[v.nameAsString] = entryFqn
                        }
                    }
                }
                if (drFieldToEntry.isNotEmpty()) {
                    for (fd in cls.fields) {
                        if (!fd.isStatic) continue
                        for (v in fd.variables) {
                            val initCall = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                            if (initCall.nameAsString != "makeRegistry") continue
                            val scopeName = initCall.scope.map { it.toString() }.orElse("")
                            val entryFqn = drFieldToEntry[scopeName] ?: continue
                            val existing = customRegistries[entryFqn] ?: continue
                            customRegistries[entryFqn] = existing.copy(supplierField = v.nameAsString)
                        }
                    }
                }
            }
        }
        // Scan staged dependency jars for custom DeferredRegister + ResourceLocation REGISTRY_NAME declarations
        val deferredRegSigRegex = Regex("""Lnet/minecraftforge/registries/DeferredRegister<L([^;]+);>;""")
        for (candidate in sdkContext.verifiedCandidates) {
            val depIndex = runCatching { Forge1182SdkIndex.of(candidate.artifact) }.getOrNull() ?: continue
            for (clsName in depIndex.classes.keys) {
                val clsFields = depIndex.declaredFields(clsName)
                val locField = clsFields.singleOrNull {
                    it.isPublic && it.isStatic && it.desc == "Lnet/minecraft/resources/ResourceLocation;"
                } ?: continue
                for (fd in clsFields) {
                    if (!fd.isPublic || !fd.isStatic || fd.desc != "Lnet/minecraftforge/registries/DeferredRegister;") continue
                    val sig = fd.signature ?: continue
                    val m = deferredRegSigRegex.find(sig) ?: continue
                    val entryFqn = m.groupValues[1].replace('/', '.').replace('$', '.')
                    if (entryFqn in customRegistries) continue
                    val ownerFqn = clsName.replace('/', '.').replace('$', '.')
                    customRegistries[entryFqn] = Forge1182SemanticRewriters.CustomRegistryInfo(
                        entryTypeFqn = entryFqn,
                        ownerClassFqn = ownerFqn,
                        ownerSimpleName = ownerFqn.substringAfterLast('.'),
                        registryNameField = locField.name,
                        registryNameLiteral = null,
                        supplierField = null,
                    )
                }
            }
        }

        val ifaceExtendingIForgeEntry = linkedSetOf<String>()
        for ((_, _, cu) in parsed) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!cls.isInterface) continue
                val extendsIForge = cls.extendedTypes.any { t ->
                    val n = t.nameWithScope.substringBefore('<')
                    n == "IForgeRegistryEntry" || n.endsWith(".IForgeRegistryEntry")
                }
                if (extendsIForge) {
                    ifaceExtendingIForgeEntry += Forge1182SemanticRewriters.typeFqn(cu, cls)
                }
            }
        }
        for (ifaceFqn in ifaceExtendingIForgeEntry) {
            val concreteImpls = mutableListOf<TypeDeclaration<*>>()
            for ((_, _, cu) in parsed) {
                for (td in cu.findAll(TypeDeclaration::class.java)) {
                    if (td is ClassOrInterfaceDeclaration && (td.isInterface || td.isAbstract)) continue
                    val tdFqn = Forge1182SemanticRewriters.typeFqn(cu, td)
                    val parents = sourceHierarchy[tdFqn].orEmpty()
                    if (ifaceFqn in parents) {
                        concreteImpls += td
                    }
                }
            }
            if (concreteImpls.isNotEmpty() && concreteImpls.all { td -> td.methods.any { it.nameAsString == "getRegistryName" && it.parameters.isEmpty() } }) {
                customRegistryInterfacesWithImplGetName += ifaceFqn
            }
        }

        // Cross-file scan: detect calls passing `context.random()` / `world.random` / `level.getRandom()` to source methods
        for ((_, _, cu) in parsed) {
            val impMap = Forge1182SemanticRewriters.buildImportMap(cu)
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.arguments.isEmpty()) continue
                // Detect 4-arg SpawnPlacements.register(type, placement, heightmap, Owner::predicate)
                // Must run BEFORE the `targetOwner !in sourceClassFqns` filter because SpawnPlacements is an SDK class.
                if (mc.nameAsString == "register" && mc.arguments.size == 4 &&
                    mc.scope.map { it.toString() == "SpawnPlacements" || it.toString() == "net.minecraft.world.entity.SpawnPlacements" }.orElse(false)
                ) {
                    val predRef = mc.arguments[3] as? MethodReferenceExpr
                    val refScope = (predRef?.scope as? com.github.javaparser.ast.expr.TypeExpr)?.type?.asString()?.substringBefore('<')
                    if (predRef != null && refScope != null) {
                        val wildcardMatches = cu.imports.filter { it.isAsterisk && !it.isStatic }
                            .mapNotNull { imp ->
                                val cand = "${imp.nameAsString}.$refScope"
                                cand.takeIf { it in sourceClassFqns }
                            }
                        val refOwner = impMap[refScope]
                            ?: sourceSimpleToFqns[refScope]?.firstOrNull { it.startsWith("$pkg.") }
                            ?: wildcardMatches.singleOrNull()
                            ?: sourceSimpleToFqns[refScope]?.singleOrNull()
                        if (refOwner != null && refOwner in sourceClassFqns) {
                            projectRandomSourceMethods += Triple(refOwner, predRef.identifier to 5, 4)
                        }
                    }
                    continue
                }
                val sc = mc.scope.orElse(null)
                val targetOwner = when {
                    sc == null -> mc.findAncestor(TypeDeclaration::class.java).orElse(null)?.let { Forge1182SemanticRewriters.typeFqn(cu, it) }
                    sc is com.github.javaparser.ast.expr.NameExpr -> {
                        val s = sc.nameAsString
                        impMap[s] ?: sourceSimpleToFqns[s]?.firstOrNull { it.startsWith("$pkg.") } ?: sourceSimpleToFqns[s]?.singleOrNull()
                    }
                    else -> null
                } ?: continue
                if (targetOwner !in sourceClassFqns) continue
                for ((idx, arg) in mc.arguments.withIndex()) {
                    val isRsArg = (arg is MethodCallExpr && arg.arguments.isEmpty() &&
                        (arg.nameAsString == "random" || arg.nameAsString == "getRandom")) ||
                        (arg is com.github.javaparser.ast.expr.FieldAccessExpr && arg.nameAsString == "random")
                    if (isRsArg) {
                        projectRandomSourceMethods += Triple(targetOwner, mc.nameAsString to mc.arguments.size, idx)
                    }
                }
            }
        }

        val changes = mutableListOf<Change>()
        val accepted = mutableListOf<String>()
        val semanticErrors = mutableListOf<String>()
        val promotedRandomSourceMethods = linkedSetOf<Triple<String, Pair<String, Int>, Int>>()
        val modifiedFiles = linkedSetOf<Path>()

        for ((file, _, cu) in parsed) {
            val ctx = Forge1182SemanticRewriters.FileRewriteContext(
                project = project,
                file = file,
                cu = cu,
                sdkContext = sdkContext,
                defaultModId = defaultModId,
                sourceHierarchy = sourceHierarchy,
                sourceFieldTypes = sourceFieldTypes,
                sourceBiomeTagCollectionFields = sourceBiomeTagCollectionFields,
                sourceMethodReturnTypes = sourceMethodReturnTypes,
                sourceClassFqns = sourceClassFqns,
                structureClassNames = structureClassNames,
                structureTypeRegistrations = structureTypeRegistrations,
                registryNameHelpers = registryNameHelpers,
                customRegistries = customRegistries,
                customRegistryInterfacesWithImplGetName = customRegistryInterfacesWithImplGetName,
                projectRandomSourceMethods = projectRandomSourceMethods,
                promotedRandomSourceMethods = promotedRandomSourceMethods,
                jeiCategoryRecipeTypes = jeiCategoryRecipeTypes,
                changes = changes,
                accepted = accepted,
                errors = semanticErrors,
            )
            Forge1182SemanticRewriters.rewriteFile(ctx)
            if (ctx.modified) modifiedFiles.add(file)
        }

        // Fast second-pass call-site propagation for methods whose Random parameter was promoted to RandomSource
        if (promotedRandomSourceMethods.isNotEmpty()) {
            for ((file, _, cu) in parsed) {
                val ctx = Forge1182SemanticRewriters.FileRewriteContext(
                    project = project,
                    file = file,
                    cu = cu,
                    sdkContext = sdkContext,
                    defaultModId = defaultModId,
                    sourceHierarchy = sourceHierarchy,
                    sourceFieldTypes = sourceFieldTypes,
                    sourceMethodReturnTypes = sourceMethodReturnTypes,
                    sourceClassFqns = sourceClassFqns,
                    structureClassNames = structureClassNames,
                    structureTypeRegistrations = structureTypeRegistrations,
                    registryNameHelpers = registryNameHelpers,
                    customRegistries = customRegistries,
                    customRegistryInterfacesWithImplGetName = customRegistryInterfacesWithImplGetName,
                    projectRandomSourceMethods = projectRandomSourceMethods,
                    promotedRandomSourceMethods = promotedRandomSourceMethods,
                    changes = changes,
                    accepted = accepted,
                    errors = semanticErrors,
                )
                if (Forge1182SemanticRewriters.rewritePromotedRandomSourceCallSites(ctx)) {
                    Forge1182SemanticRewriters.finalizeImports(ctx)
                    modifiedFiles.add(file)
                }
            }
        }

        for ((file, raw, cu) in parsed) {
            if (file in modifiedFiles && apply) {
                val updated = cu.toString()
                if (updated != raw) {
                    Files.writeString(file, updated, UTF_8)
                }
            }
        }

        PassResult(
            passName = name,
            changes = changes,
            errors = parseErrors + semanticErrors,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
        }
    }

    private fun resolveInitialType(
        t: ClassOrInterfaceType,
        scopeNode: TypeDeclaration<*>,
        cu: CompilationUnit,
        impMap: Map<String, String>,
        pkg: String,
        sourceSimpleToFqns: Map<String, List<String>>,
    ): String? {
        runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()?.let { return it }
        val raw = t.nameWithScope.substringBefore('<')
        if ('.' in raw) {
            val first = raw.substringBefore('.')
            val rest = raw.substringAfter('.')
            resolveLexicalTypeInCu(first, scopeNode, cu)?.let { return "$it.$rest" }
            impMap[first]?.let { return "$it.$rest" }
            if (raw.count { it == '.' } >= 2) return raw
        }
        resolveLexicalTypeInCu(raw, scopeNode, cu)?.let { return it }
        impMap[raw]?.let { return it }
        val candidates = sourceSimpleToFqns[raw]
        if (!candidates.isNullOrEmpty()) {
            candidates.firstOrNull { it.startsWith("$pkg.") }?.let { return it }
            if (candidates.size == 1) return candidates[0]
        }
        return if (pkg.isNotEmpty()) "$pkg.$raw" else null
    }

    private fun resolveLexicalTypeInCu(
        simpleName: String,
        scopeNode: TypeDeclaration<*>,
        cu: CompilationUnit,
    ): String? {
        var cur: com.github.javaparser.ast.Node? = scopeNode
        while (cur != null) {
            if (cur is TypeDeclaration<*>) {
                if (cur.nameAsString == simpleName) {
                    return Forge1182SemanticRewriters.typeFqn(cu, cur)
                }
                val member = cur.members.filterIsInstance<TypeDeclaration<*>>()
                    .firstOrNull { it.nameAsString == simpleName }
                if (member != null) {
                    return Forge1182SemanticRewriters.typeFqn(cu, member)
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        cu.types.firstOrNull { it.nameAsString == simpleName }?.let {
            return Forge1182SemanticRewriters.typeFqn(cu, it)
        }
        return null
    }
}
