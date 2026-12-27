package com.modporter.rules.forge1182to1165

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.WildcardType
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.types.ResolvedReferenceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.Path

/**
 * Strictly SDK-verified, lossless backport of Forge 1.18.2 `TagKey<Block|Item|EntityType<?>>|Fluid>`,
 * `*Tags.create(rl)`, `TagKey.create(Registry.*_REGISTRY, rl)`, `ForgeRegistries.*.tags().getTag(...)`,
 * `ForgeRegistries.*.tags().createTagKey(...)`, `TagKey#location()`, and `.is(tag)` membership checks
 * to Forge 1.16.5 `ITag.INamedTag<...>` / `*Tags.createOptional(rl)`.
 *
 * Strictly fail-closed (`[NON_LOSSLESS_FEATURE]` / `[MISSING_TARGET_SDK]`) for:
 * - Non-standard registries (`TagKey<Biome>`, `TagKey<ConfiguredStructureFeature>`, raw `TagKey`, `TagKey<?>`)
 * - 1.17/1.18-only vanilla tag fields absent from the 1.16.5 target SDK
 * - `TagKey.codec`, `TagKey.hashedCodec`, `TagKey#registry`, `TagKey#isFor`, `TagKey#cast`, `new TagKey`
 * - Unsupported `ITagManager` / `ITag` methods or any residual unrewritten `TagKey` reference
 */
internal object Forge1182TagKeyBackport {
    const val RULE_TAG_KEY = "forge1182-1165.api.tag-key-backport"

    private const val TAG_KEY_FQN = "net.minecraft.tags.TagKey"
    private const val REGISTRY_FQN = "net.minecraft.core.Registry"
    private const val FORGE_REGISTRIES_FQN = "net.minecraftforge.registries.ForgeRegistries"
    private const val FORGE_TAG_HANDLER_FQN = "net.minecraftforge.common.ForgeTagHandler"
    private const val FORGE_ITAG_MANAGER_FQN = "net.minecraftforge.registries.tags.ITagManager"
    private const val FORGE_ITAG_FQN = "net.minecraftforge.registries.tags.ITag"
    private const val ITAG_1165_FQN = "net.minecraft.tags.ITag"
    private const val INAMED_TAG_1165_FQN = "net.minecraft.tags.ITag\$INamedTag"

    internal enum class TagKind(
        val element1182Fqn: String,
        val registryKeyField: String,
        val forgeRegistryField: String,
        val tagsHelperFqn: String,
        val tagsHelperSimple: String,
        val makeWrapperMethod1165: String,
    ) {
        BLOCK(
            element1182Fqn = "net.minecraft.world.level.block.Block",
            registryKeyField = "BLOCK_REGISTRY",
            forgeRegistryField = "BLOCKS",
            tagsHelperFqn = "net.minecraft.tags.BlockTags",
            tagsHelperSimple = "BlockTags",
            makeWrapperMethod1165 = "makeWrapperTag",
        ),
        ITEM(
            element1182Fqn = "net.minecraft.world.item.Item",
            registryKeyField = "ITEM_REGISTRY",
            forgeRegistryField = "ITEMS",
            tagsHelperFqn = "net.minecraft.tags.ItemTags",
            tagsHelperSimple = "ItemTags",
            makeWrapperMethod1165 = "makeWrapperTag",
        ),
        ENTITY_TYPE(
            element1182Fqn = "net.minecraft.world.entity.EntityType",
            registryKeyField = "ENTITY_TYPE_REGISTRY",
            forgeRegistryField = "ENTITIES",
            tagsHelperFqn = "net.minecraft.tags.EntityTypeTags",
            tagsHelperSimple = "EntityTypeTags",
            makeWrapperMethod1165 = "getTagById",
        ),
        FLUID(
            element1182Fqn = "net.minecraft.world.level.material.Fluid",
            registryKeyField = "FLUID_REGISTRY",
            forgeRegistryField = "FLUIDS",
            tagsHelperFqn = "net.minecraft.tags.FluidTags",
            tagsHelperSimple = "FluidTags",
            makeWrapperMethod1165 = "makeWrapperTag",
        ),
        ;

        companion object {
            val BY_REGISTRY_KEY = values().associateBy { it.registryKeyField }
            val BY_FORGE_REG = values().associateBy { it.forgeRegistryField }
            val BY_HELPER_FQN = values().associateBy { it.tagsHelperFqn }
        }
    }

    private val TAG_HOLDER_CLASS_TO_KIND = mapOf(
        "net.minecraft.tags.BlockTags" to TagKind.BLOCK,
        "net.minecraft.tags.ItemTags" to TagKind.ITEM,
        "net.minecraft.tags.EntityTypeTags" to TagKind.ENTITY_TYPE,
        "net.minecraft.tags.FluidTags" to TagKind.FLUID,
        "net.minecraftforge.common.Tags\$Blocks" to TagKind.BLOCK,
        "net.minecraftforge.common.Tags\$Items" to TagKind.ITEM,
    )

    internal data class TagMethod(val owner: String, val name: String, val arity: Int, val descriptor: String?)

    // Java overload selection depends on the parameter descriptor, never the generic return type.
    private fun parameterDescriptor(method: ResolvedMethodDeclaration): String =
        (0 until method.numberOfParams).joinToString("", "(", ")") { i ->
            method.getParam(i).type.erasure().toDescriptor()
        }

    internal data class ProjectTagIndex(
        val fieldKinds: Map<Pair<String, String>, TagKind>,
        val methodKinds: Map<TagMethod, TagKind>,
        val collectionFieldKinds: Map<Pair<String, String>, TagKind> = emptyMap(),
        val collectionMethodKinds: Map<TagMethod, TagKind> = emptyMap(),
    ) {
        companion object {
            val EMPTY = ProjectTagIndex(emptyMap(), emptyMap(), emptyMap(), emptyMap())
        }
    }

    private val COLLECTION_SIMPLE_NAMES = setOf(
        "List", "ArrayList", "LinkedList", "Set", "HashSet", "LinkedHashSet",
        "Collection", "Iterable", "Stream",
    )

    /** Phase 0 whole-project index of fields and methods declared with supported `TagKey<T>` types. */
    fun planProjectTagKeys(
        parsedFiles: List<Triple<Path, Path, CompilationUnit>>,
        typeFqn: (CompilationUnit, TypeDeclaration<*>) -> String,
        resolveTypeFqnInCu: (CompilationUnit, ClassOrInterfaceType?) -> String?,
    ): ProjectTagIndex {
        val fieldKinds = LinkedHashMap<Pair<String, String>, TagKind>()
        val methodKinds = LinkedHashMap<TagMethod, TagKind>()
        val collectionFieldKinds = LinkedHashMap<Pair<String, String>, TagKind>()
        val collectionMethodKinds = LinkedHashMap<TagMethod, TagKind>()

        for ((_, _, cu) in parsedFiles) {
            val resolveCit: (ClassOrInterfaceType?) -> String? = { cit -> resolveTypeFqnInCu(cu, cit) }
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val ownerFqn = typeFqn(cu, td)
                for (fd in td.fields) {
                    for (v in fd.variables) {
                        extractSupportedTagKeyKind(v.type, resolveCit)?.let {
                            fieldKinds[ownerFqn to v.nameAsString] = it
                        } ?: extractCollectionTagKeyKind(v.type, resolveCit)?.let {
                            collectionFieldKinds[ownerFqn to v.nameAsString] = it
                        }
                    }
                }
                for (md in td.methods) {
                    val kind = extractSupportedTagKeyKind(md.type, resolveCit)
                    val collectionKind = extractCollectionTagKeyKind(md.type, resolveCit)
                    if (kind == null && collectionKind == null) continue
                    val key = TagMethod(ownerFqn.replace('$', '.'), md.nameAsString, md.parameters.size,
                        runCatching { parameterDescriptor(md.resolve()) }.getOrNull())
                    if (kind != null) methodKinds[key] = kind
                    if (collectionKind != null) collectionMethodKinds[key] = collectionKind
                }
            }
        }
        return ProjectTagIndex(fieldKinds, methodKinds, collectionFieldKinds, collectionMethodKinds)
    }

    private fun extractCollectionTagKeyKind(type: Type, resolveCit: (ClassOrInterfaceType?) -> String?): TagKind? {
        val cit = type as? ClassOrInterfaceType ?: return null
        if (cit.nameAsString !in COLLECTION_SIMPLE_NAMES) return null
        val elemType = cit.typeArguments.orElse(null)?.singleOrNull() ?: return null
        return extractSupportedTagKeyKind(elemType, resolveCit)
    }

    private fun isTagKeyType(cit: ClassOrInterfaceType, resolveCit: (ClassOrInterfaceType?) -> String?): Boolean {
        val full = if (cit.scope.isPresent) "${cit.scope.get()}.${cit.nameAsString}" else cit.nameAsString
        if (full == TAG_KEY_FQN) return true
        if (cit.nameAsString != "TagKey" || cit.scope.isPresent) return false
        return resolveCit(cit) == TAG_KEY_FQN
    }

    private fun extractSupportedTagKeyKind(type: Type, resolveCit: (ClassOrInterfaceType?) -> String?): TagKind? {
        val cit = type as? ClassOrInterfaceType ?: return null
        if (!isTagKeyType(cit, resolveCit)) return null
        val typeArgs = cit.typeArguments.orElse(null) ?: return null
        if (typeArgs.size != 1) return null
        val elemCit = typeArgs[0] as? ClassOrInterfaceType ?: return null
        val elemFqn = resolveCit(elemCit) ?: return null
        return when (elemFqn) {
            TagKind.BLOCK.element1182Fqn -> if (!elemCit.typeArguments.isPresent) TagKind.BLOCK else null
            TagKind.ITEM.element1182Fqn -> if (!elemCit.typeArguments.isPresent) TagKind.ITEM else null
            TagKind.FLUID.element1182Fqn -> if (!elemCit.typeArguments.isPresent) TagKind.FLUID else null
            TagKind.ENTITY_TYPE.element1182Fqn -> {
                val innerArgs = elemCit.typeArguments.orElse(null)
                if (innerArgs == null) {
                    TagKind.ENTITY_TYPE
                } else if (innerArgs.size == 1 && innerArgs[0] is WildcardType) {
                    val wc = innerArgs[0] as WildcardType
                    if (!wc.extendedType.isPresent && !wc.superType.isPresent) TagKind.ENTITY_TYPE else null
                } else {
                    null
                }
            }
            else -> null
        }
    }

    fun rewriteCompilationUnit(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        projectTagIndex: ProjectTagIndex,
        ancestorsOf: (String) -> List<String>,
        typeFqn: (CompilationUnit, TypeDeclaration<*>) -> String,
        resolveOwner: (Expression) -> String?,
        resolveTypeFqn: (ClassOrInterfaceType?) -> String?,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        val initialErrors = errors.size
        val hasTagKeyImport = simpleToOldFqn["TagKey"] == TAG_KEY_FQN ||
            cu.imports.any { !it.isAsterisk && !it.isStatic && it.nameAsString == TAG_KEY_FQN }

        // 0. Fail closed on static imports from TagKey or Forge 1.18.2 ITagManager/ITag
        for (imp in cu.imports.toList()) {
            val line = imp.begin.map { it.line }.orElse(1)
            val fqn = imp.nameAsString
            if (imp.isStatic && (fqn == TAG_KEY_FQN || fqn.startsWith("$TAG_KEY_FQN."))) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] static import from 1.18.2 TagKey '$fqn' cannot be auto-backported"
            }
            if (!imp.isAsterisk && (fqn == FORGE_ITAG_MANAGER_FQN || fqn == FORGE_ITAG_FQN)) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] 1.18.2 Forge tag API '$fqn' has no drop-in equivalent in Forge 1.16.5"
            }
        }

        // Snapshot local/param TagKey & Collection<TagKey<T>> bindings BEFORE mutating TagKey<T> -> ITag.INamedTag<T>
        val varTagKinds = java.util.IdentityHashMap<VariableDeclarator, TagKind>()
        val varColTagKinds = java.util.IdentityHashMap<VariableDeclarator, TagKind>()
        for (v in cu.findAll(VariableDeclarator::class.java)) {
            extractSupportedTagKeyKind(v.type, resolveTypeFqn)?.let { varTagKinds[v] = it }
                ?: extractCollectionTagKeyKind(v.type, resolveTypeFqn)?.let { varColTagKinds[v] = it }
        }
        val paramTagKinds = java.util.IdentityHashMap<Parameter, TagKind>()
        val paramColTagKinds = java.util.IdentityHashMap<Parameter, TagKind>()
        for (p in cu.findAll(Parameter::class.java)) {
            extractSupportedTagKeyKind(p.type, resolveTypeFqn)?.let { paramTagKinds[p] = it }
                ?: extractCollectionTagKeyKind(p.type, resolveTypeFqn)?.let { paramColTagKinds[p] = it }
        }
        val staticImportTagFields = LinkedHashMap<String, Pair<String, TagKind>>()
        for (imp in cu.imports) {
            if (!imp.isStatic || imp.isAsterisk) continue
            val fqn = imp.nameAsString
            val owner = fqn.substringBeforeLast('.', "")
            val member = fqn.substringAfterLast('.')
            if (owner.isEmpty()) continue
            val ownerBin = sourceIndex.resolveBinaryName(owner) ?: owner
            val projKind = projectTagIndex.fieldKinds[owner to member]
            if (projKind != null) {
                staticImportTagFields[member] = ownerBin to projKind
                continue
            }
            TAG_HOLDER_CLASS_TO_KIND[ownerBin]?.let { kind ->
                if (sourceIndex.findField(ownerBin, member)?.desc == "Lnet/minecraft/tags/TagKey;") {
                    staticImportTagFields[member] = ownerBin to kind
                }
            }
        }

        fun checkTargetVanillaTagField(ownerBin: String, fieldName: String, line: Int): Boolean {
            if (ownerBin !in TAG_HOLDER_CLASS_TO_KIND) return true
            if (targetIndex.findField(ownerBin, fieldName) != null) return true
            errors += "$rel:$line: [MISSING_TARGET_SDK] 1.18.2 tag field '$ownerBin#$fieldName' does not exist in 1.16.5 target SDK"
            return false
        }

        // Never search the entire callable. Only declarations on the path to this use are visible.
        fun visibleBinding(use: NameExpr): Node? {
            val name = use.nameAsString
            var child: Node = use
            while (true) {
                val node = child.parentNode.orElse(null) ?: return null
                when (node) {
                    is BlockStmt -> for (stmt in node.statements.takeWhile { it !== child }.asReversed()) {
                        val decl = (stmt as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: continue
                        decl.variables.firstOrNull { it.nameAsString == name }?.let { return it }
                    }
                    is VariableDeclarationExpr -> node.variables.takeWhile { it !== child }
                        .firstOrNull { it.nameAsString == name }?.let { return it }
                    is ForEachStmt -> if (node.body === child) {
                        node.variable.variables.firstOrNull { it.nameAsString == name }?.let { return it }
                    }
                    is ForStmt -> node.initialization.takeWhile { it !== child }.filterIsInstance<VariableDeclarationExpr>()
                        .flatMap { it.variables }.firstOrNull { it.nameAsString == name }?.let { return it }
                    is CatchClause -> if (node.parameter.nameAsString == name) return node.parameter
                    is LambdaExpr -> node.parameters.firstOrNull { it.nameAsString == name }?.let { return it }
                    is MethodDeclaration -> node.parameters.firstOrNull { it.nameAsString == name }?.let { return it }
                    is ConstructorDeclaration -> node.parameters.firstOrNull { it.nameAsString == name }?.let { return it }
                    is TypeDeclaration<*> -> node.fields.flatMap { it.variables }.firstOrNull { it.nameAsString == name }?.let { return it }
                }
                child = node
            }
        }

        fun projectMethodKind(call: MethodCallExpr, kinds: Map<TagMethod, TagKind>): TagKind? {
            val candidates = kinds.keys.filter { it.name == call.nameAsString && it.arity == call.arguments.size }
            if (candidates.isEmpty()) return null
            val selected = runCatching { call.resolve() }.getOrNull()
            val owner = selected?.let { runCatching { it.declaringType().qualifiedName }.getOrNull() }
                ?: call.scope.orElse(null)?.let { resolveOwner(it) }
                ?: call.findAncestor(TypeDeclaration::class.java).map { typeFqn(cu, it) }.orElse(null)
            val owners = owner?.let { ancestorsOf(it) + it }.orEmpty().map { it.replace('$', '.') }
            val relevant = candidates.filter { it.owner in owners }
            if (relevant.isEmpty()) return null
            val descriptor = selected?.let { runCatching { parameterDescriptor(it) }.getOrNull() }
            if (descriptor == null || relevant.any { it.descriptor == null }) {
                val line = call.begin.map { it.line }.orElse(1)
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] unresolved TagKey overload for '${call.nameAsString}' " +
                    "(selected=$descriptor, declared=${relevant.map { it.descriptor }})"
                return null
            }
            return kinds[TagMethod(selected.declaringType().qualifiedName.replace('$', '.'), call.nameAsString,
                call.arguments.size, descriptor)]
        }

        fun resolveCollectionTagKind(expr: Expression): TagKind? {
            val inner = unwrapEnclosed(expr)
            when (inner) {
                is NameExpr -> {
                    val name = inner.nameAsString
                    when (val binding = visibleBinding(inner)) {
                        is VariableDeclarator -> return varColTagKinds[binding]
                        is Parameter -> return paramColTagKinds[binding]
                    }
                    val owner = inner.findAncestor(TypeDeclaration::class.java).orElse(null) ?: return null
                    for (anc in ancestorsOf(typeFqn(cu, owner))) {
                        projectTagIndex.collectionFieldKinds[anc to name]?.let { return it }
                    }
                }
                is FieldAccessExpr -> {
                    val scopeOwner = if (inner.scope is ThisExpr) {
                        inner.findAncestor(TypeDeclaration::class.java).map { typeFqn(cu, it) }.orElse(null)
                    } else {
                        resolveOwner(inner.scope)
                    }
                    if (scopeOwner != null) {
                        for (anc in ancestorsOf(scopeOwner)) {
                            projectTagIndex.collectionFieldKinds[anc to inner.nameAsString]?.let { return it }
                        }
                    }
                }
                is MethodCallExpr -> return projectMethodKind(inner, projectTagIndex.collectionMethodKinds)
            }
            return null
        }

        fun inferStreamLambdaTagKind(lambda: LambdaExpr, paramIdx: Int): TagKind? {
            if (paramIdx != 0) return null
            val parentCall = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
            val callScope = parentCall.scope.orElse(null) ?: return null
            val callName = parentCall.nameAsString
            if (callName == "forEach") {
                return resolveCollectionTagKind(callScope)
            }
            if (callName in setOf("noneMatch", "anyMatch", "allMatch", "filter", "forEach", "forEachOrdered", "map", "peek")) {
                if (callScope is MethodCallExpr && callScope.nameAsString == "stream" && callScope.arguments.isEmpty()) {
                    callScope.scope.orElse(null)?.let { return resolveCollectionTagKind(it) }
                }
                return resolveCollectionTagKind(callScope)
            }
            return null
        }

        fun resolveTagKind(expr: Expression): TagKind? {
            val inner = unwrapEnclosed(expr)
            when (inner) {
                is NameExpr -> {
                    val name = inner.nameAsString
                    when (val binding = visibleBinding(inner)) {
                        is VariableDeclarator -> return varTagKinds[binding]
                        is Parameter -> {
                            val lambda = binding.parentNode.orElse(null) as? LambdaExpr
                            return paramTagKinds[binding] ?: if (lambda != null && binding.type.isUnknownType) {
                                inferStreamLambdaTagKind(lambda, lambda.parameters.indexOfFirst { it === binding })
                            } else null
                        }
                    }
                    val owner = inner.findAncestor(TypeDeclaration::class.java).orElse(null) ?: return null
                    for (anc in ancestorsOf(typeFqn(cu, owner))) {
                        projectTagIndex.fieldKinds[anc to name]?.let { return it }
                    }
                    staticImportTagFields[name]?.let { return it.second }
                }
                is FieldAccessExpr -> {
                    val scopeOwner = if (inner.scope is ThisExpr) {
                        inner.findAncestor(TypeDeclaration::class.java).map { typeFqn(cu, it) }.orElse(null)
                    } else {
                        resolveOwner(inner.scope)
                    }
                    if (scopeOwner != null) {
                        for (anc in ancestorsOf(scopeOwner)) {
                            projectTagIndex.fieldKinds[anc to inner.nameAsString]?.let { return it }
                        }
                        val scopeBin = sourceIndex.resolveBinaryName(scopeOwner) ?: scopeOwner
                        TAG_HOLDER_CLASS_TO_KIND[scopeBin]?.let { kind ->
                            if (sourceIndex.findField(scopeBin, inner.nameAsString)?.desc == "Lnet/minecraft/tags/TagKey;") {
                                return kind
                            }
                        }
                    }
                }
                is MethodCallExpr -> {
                    val scope = inner.scope.orElse(null)
                    val scopeOwner = scope?.let { resolveOwner(it) }
                    val scopeBin = scopeOwner?.let { sourceIndex.resolveBinaryName(it) ?: it }
                    val mName = inner.nameAsString
                    val arity = inner.arguments.size
                    if (scopeBin != null) {
                        val helperKind = TagKind.BY_HELPER_FQN[scopeBin]
                        if (helperKind != null && (mName == "create" || mName == "bind" || mName == "createOptional" || mName == "makeWrapperTag" || mName == "getTagById")) {
                            return helperKind
                        }
                        if (scopeBin == TAG_KEY_FQN && mName == "create" && arity == 2) {
                            extractRegistryKeyTagKind(inner.arguments[0], resolveOwner, sourceIndex)?.let { return it }
                        }
                        if (scopeBin == FORGE_TAG_HANDLER_FQN && mName == "createOptionalTag" && arity >= 2) {
                            extractForgeRegistryTagKind(inner.arguments[0], resolveOwner, sourceIndex)?.let { return it }
                        }
                        if (scope is MethodCallExpr && scope.nameAsString == "tags" && scope.arguments.isEmpty() &&
                            (mName == "createTagKey" || mName == "createOptionalTagKey")
                        ) {
                            scope.scope.orElse(null)?.let { regExpr ->
                                extractForgeRegistryTagKind(regExpr, resolveOwner, sourceIndex)?.let { return it }
                            }
                        }
                    }
                    return projectMethodKind(inner, projectTagIndex.methodKinds)
                }
            }
            val resolved = runCatching { inner.calculateResolvedType() }.getOrNull() as? ResolvedReferenceType
            if (resolved?.qualifiedName == TAG_KEY_FQN) {
                val tp = resolved.typeParametersValues().singleOrNull() as? ResolvedReferenceType
                val qn = tp?.qualifiedName
                return TagKind.values().firstOrNull { it.element1182Fqn == qn }
            }
            return null
        }

        val targetHasITag = targetIndex.has(ITAG_1165_FQN) && targetIndex.has(INAMED_TAG_1165_FQN)

        // 1. Rewrite ForgeRegistries.<BLOCKS|ITEMS|ENTITIES|FLUIDS>.tags().getTag/createTagKey/createOptionalTagKey
        for (mc in cu.findAll(MethodCallExpr::class.java).asReversed()) {
            if (!mc.findCompilationUnit().isPresent) continue
            val scope = mc.scope.orElse(null) as? MethodCallExpr ?: continue
            if (scope.nameAsString != "tags" || scope.arguments.isNotEmpty()) continue
            val regExpr = scope.scope.orElse(null) ?: continue
            val regField = regExpr as? FieldAccessExpr
            val isForgeRegsField = regField != null && isForgeRegistriesScope(regField.scope, resolveOwner, sourceIndex)
            if (!isForgeRegsField) continue

            val line = mc.begin.map { it.line }.orElse(1)
            val kind = TagKind.BY_FORGE_REG[regField!!.nameAsString]
            if (kind == null) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] ForgeRegistries.${regField.nameAsString}.tags() has no lossless 1.16.5 ITag equivalent"
                continue
            }

            when {
                mc.nameAsString == "createTagKey" && mc.arguments.size == 1 -> {
                    if (targetIndex.findMethodByArity(kind.tagsHelperFqn, "createOptional", 1).isEmpty()) {
                        errors += "$rel:$line: [MISSING_TARGET_SDK] ${kind.tagsHelperFqn}#createOptional/1 missing in 1.16.5 target SDK"
                        continue
                    }
                    val repl = MethodCallExpr(NameExpr(kind.tagsHelperSimple), "createOptional", NodeList(mc.arguments[0].clone()))
                    mc.replace(repl)
                    neededImports += kind.tagsHelperFqn
                    changes += Change(
                        rel,
                        line,
                        "Backport ForgeRegistries.${kind.forgeRegistryField}.tags().createTagKey(...) to ${kind.tagsHelperSimple}.createOptional(...)",
                        "ForgeRegistries.${kind.forgeRegistryField}.tags().createTagKey(...)",
                        "${kind.tagsHelperSimple}.createOptional(...)",
                        Confidence.HIGH,
                        RULE_TAG_KEY,
                    )
                }
                mc.nameAsString == "createOptionalTagKey" && mc.arguments.size == 2 -> {
                    if (targetIndex.findMethodByArity(kind.tagsHelperFqn, "createOptional", 2).isEmpty()) {
                        errors += "$rel:$line: [MISSING_TARGET_SDK] ${kind.tagsHelperFqn}#createOptional/2 missing in 1.16.5 target SDK"
                        continue
                    }
                    val repl = MethodCallExpr(
                        NameExpr(kind.tagsHelperSimple),
                        "createOptional",
                        NodeList(mc.arguments[0].clone(), mc.arguments[1].clone()),
                    )
                    mc.replace(repl)
                    neededImports += kind.tagsHelperFqn
                    changes += Change(
                        rel,
                        line,
                        "Backport ForgeRegistries.${kind.forgeRegistryField}.tags().createOptionalTagKey(...) to ${kind.tagsHelperSimple}.createOptional(...)",
                        "ForgeRegistries.${kind.forgeRegistryField}.tags().createOptionalTagKey(...)",
                        "${kind.tagsHelperSimple}.createOptional(...)",
                        Confidence.HIGH,
                        RULE_TAG_KEY,
                    )
                }
                mc.nameAsString == "getTag" && mc.arguments.size == 1 -> {
                    val tagArg = mc.arguments[0]
                    val argKind = resolveTagKind(tagArg)
                    if (argKind != kind) {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] ForgeRegistries.${kind.forgeRegistryField}.tags().getTag($tagArg) tag argument could not be verified as ${kind.name} TagKey"
                        continue
                    }
                    val parentCall = mc.parentNode.orElse(null) as? MethodCallExpr
                    if (parentCall == null || parentCall.scope.orElse(null) !== mc) {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] standalone ForgeRegistries.${kind.forgeRegistryField}.tags().getTag(...) reference has no lossless 1.16.5 Forge ITag wrapper"
                        continue
                    }
                    val op = parentCall.nameAsString
                    val opArity = parentCall.arguments.size
                    val wrappedTag = wrapReceiverIfNeeded(tagArg.clone())
                    when {
                        (op == "contains" && opArity == 1 && targetIndex.findMethodByArity(ITAG_1165_FQN, "contains", 1).isNotEmpty()) ||
                            (op == "getAllElements" && opArity == 0 && targetIndex.findMethodByArity(ITAG_1165_FQN, "getAllElements", 0).isNotEmpty()) ||
                            (op == "getRandomElement" && opArity == 1 && targetIndex.findMethodByArity(ITAG_1165_FQN, "getRandomElement", 1).isNotEmpty()) -> {
                            mc.replace(wrappedTag)
                            changes += Change(
                                rel,
                                line,
                                "Backport ForgeRegistries.${kind.forgeRegistryField}.tags().getTag($tagArg).$op(...) to $tagArg.$op(...)",
                                "ForgeRegistries.${kind.forgeRegistryField}.tags().getTag($tagArg)",
                                tagArg.toString(),
                                Confidence.HIGH,
                                RULE_TAG_KEY,
                            )
                        }
                        op in setOf("isEmpty", "size", "stream") && opArity == 0 &&
                            targetIndex.findMethodByArity(ITAG_1165_FQN, "getAllElements", 0).isNotEmpty() -> {
                            val repl = MethodCallExpr(MethodCallExpr(wrappedTag, "getAllElements"), op)
                            parentCall.replace(repl)
                            changes += Change(
                                rel,
                                line,
                                "Backport ForgeRegistries.${kind.forgeRegistryField}.tags().getTag($tagArg).$op() to $tagArg.getAllElements().$op()",
                                "ForgeRegistries.${kind.forgeRegistryField}.tags().getTag($tagArg).$op()",
                                "$tagArg.getAllElements().$op()",
                                Confidence.HIGH,
                                RULE_TAG_KEY,
                            )
                        }
                        else -> {
                            errors += "$rel:$line: [NON_LOSSLESS_FEATURE] ForgeRegistries.${kind.forgeRegistryField}.tags().getTag(...).$op/$opArity has no verified 1.16.5 ITag equivalent"
                        }
                    }
                }
                else -> {
                    errors += "$rel:$line: [NON_LOSSLESS_FEATURE] ForgeRegistries.${kind.forgeRegistryField}.tags().${mc.nameAsString}/${mc.arguments.size} has no lossless 1.16.5 equivalent"
                }
            }
        }

        // Fail closed on any remaining `.tags()` call on ForgeRegistries.* or IForgeRegistry
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            if (mc.nameAsString != "tags" || mc.arguments.isNotEmpty()) continue
            val scope = mc.scope.orElse(null) ?: continue
            val isForgeReg = (scope is FieldAccessExpr && isForgeRegistriesScope(scope.scope, resolveOwner, sourceIndex)) ||
                resolveOwner(scope)?.let { owner ->
                    val bin = sourceIndex.resolveBinaryName(owner) ?: owner
                    bin == "net.minecraftforge.registries.IForgeRegistry" || sourceIndex.isSubtype(bin, "net.minecraftforge.registries.IForgeRegistry")
                } == true
            if (isForgeReg) {
                val line = mc.begin.map { it.line }.orElse(1)
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] 1.18.2 IForgeRegistry#tags() call '$mc' has no lossless 1.16.5 equivalent"
            }
        }

        // 2. Rewrite `*Tags.create(rl)` and `TagKey.create(Registry.*_REGISTRY, rl)` & refuse unsupported TagKey static/ctor calls
        for (mc in cu.findAll(MethodCallExpr::class.java).asReversed()) {
            if (!mc.findCompilationUnit().isPresent) continue
            val scope = mc.scope.orElse(null) ?: continue
            val line = mc.begin.map { it.line }.orElse(1)

            // TagKey static methods (with import OR explicit FQN)
            if (isTagKeyStaticScope(scope, hasTagKeyImport, resolveOwner)) {
                if (mc.nameAsString == "create" && mc.arguments.size == 2) {
                    val kind = extractRegistryKeyTagKind(mc.arguments[0], resolveOwner, sourceIndex)
                    if (kind == null) {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] TagKey.create(${mc.arguments[0]}, ...) targets unsupported/non-standard registry in 1.16.5"
                        continue
                    }
                    if (targetIndex.findMethodByArity(kind.tagsHelperFqn, "createOptional", 1).isEmpty()) {
                        errors += "$rel:$line: [MISSING_TARGET_SDK] ${kind.tagsHelperFqn}#createOptional/1 missing in 1.16.5 target SDK"
                        continue
                    }
                    val repl = MethodCallExpr(NameExpr(kind.tagsHelperSimple), "createOptional", NodeList(mc.arguments[1].clone()))
                    mc.replace(repl)
                    neededImports += kind.tagsHelperFqn
                    changes += Change(
                        rel,
                        line,
                        "Backport TagKey.create(Registry.${kind.registryKeyField}, ...) to ${kind.tagsHelperSimple}.createOptional(...)",
                        "TagKey.create(Registry.${kind.registryKeyField}, ...)",
                        "${kind.tagsHelperSimple}.createOptional(...)",
                        Confidence.HIGH,
                        RULE_TAG_KEY,
                    )
                } else {
                    errors += "$rel:$line: [NON_LOSSLESS_FEATURE] 1.18.2 TagKey.${mc.nameAsString}/${mc.arguments.size} has no lossless 1.16.5 equivalent"
                }
                continue
            }

            // BlockTags|ItemTags|EntityTypeTags|FluidTags.bind(String) -> makeWrapperTag(String) / getTagById(String)
            if (mc.nameAsString == "bind" && mc.arguments.size == 1) {
                val scopeOwner = resolveOwner(scope)?.let { sourceIndex.resolveBinaryName(it) ?: it }
                val kind = scopeOwner?.let { TagKind.BY_HELPER_FQN[it] }
                if (kind != null) {
                    val targetMethod = kind.makeWrapperMethod1165
                    val verified = targetIndex.findMethod(kind.tagsHelperFqn, targetMethod, "(Ljava/lang/String;)")
                        ?.desc == "(Ljava/lang/String;)Lnet/minecraft/tags/ITag\$INamedTag;"
                    if (!verified) {
                        errors += "$rel:$line: [MISSING_TARGET_SDK] ${kind.tagsHelperFqn}#$targetMethod(String) missing in 1.16.5 target SDK"
                        continue
                    }
                    mc.setName(targetMethod)
                    changes += Change(
                        rel,
                        line,
                        "Backport ${kind.tagsHelperSimple}.bind(String) to ${kind.tagsHelperSimple}.$targetMethod(String)",
                        "${kind.tagsHelperSimple}.bind(...)",
                        "${kind.tagsHelperSimple}.$targetMethod(...)",
                        Confidence.HIGH,
                        RULE_TAG_KEY,
                    )
                    continue
                }
            }

            // BlockTags|ItemTags|EntityTypeTags|FluidTags.create(rl) -> *.createOptional(rl)
            if (mc.nameAsString == "create" && mc.arguments.size == 1) {
                val scopeOwner = resolveOwner(scope)?.let { sourceIndex.resolveBinaryName(it) ?: it }
                val kind = scopeOwner?.let { TagKind.BY_HELPER_FQN[it] }
                if (kind != null) {
                    if (targetIndex.findMethodByArity(kind.tagsHelperFqn, "createOptional", 1).isEmpty()) {
                        errors += "$rel:$line: [MISSING_TARGET_SDK] ${kind.tagsHelperFqn}#createOptional/1 missing in 1.16.5 target SDK"
                        continue
                    }
                    mc.setName("createOptional")
                    changes += Change(
                        rel,
                        line,
                        "Backport ${kind.tagsHelperSimple}.create(...) to ${kind.tagsHelperSimple}.createOptional(...)",
                        "${kind.tagsHelperSimple}.create(...)",
                        "${kind.tagsHelperSimple}.createOptional(...)",
                        Confidence.HIGH,
                        RULE_TAG_KEY,
                    )
                }
            }
        }

        for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
            if (isTagKeyType(oce.type, resolveTypeFqn)) {
                val line = oce.begin.map { it.line }.orElse(1)
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] direct 'new TagKey(...)' construction has no lossless 1.16.5 equivalent"
            }
        }

        // 3. Rewrite membership `.is(tag)` and `tag.location()` (while TagKey types & bindings are intact)
        for (mc in cu.findAll(MethodCallExpr::class.java).asReversed()) {
            if (!mc.findCompilationUnit().isPresent) continue
            val scope = mc.scope.orElse(null) ?: continue
            val line = mc.begin.map { it.line }.orElse(1)

            // Membership: ItemStack/BlockState/EntityType/FluidState#is(TagKey<T>)
            if (mc.nameAsString == "is" && mc.arguments.size == 1) {
                val arg = mc.arguments[0]
                val tagKind = resolveTagKind(arg) ?: continue
                // Verify vanilla/Forge static tag constant exists in 1.16.5 target SDK
                val unwrappedArg = unwrapEnclosed(arg)
                if (unwrappedArg is FieldAccessExpr) {
                    val argOwner = resolveOwner(unwrappedArg.scope)?.let { sourceIndex.resolveBinaryName(it) ?: it }
                    if (argOwner != null && !checkTargetVanillaTagField(argOwner, unwrappedArg.nameAsString, line)) {
                        continue
                    }
                } else if (unwrappedArg is NameExpr) {
                    val staticTag = staticImportTagFields[unwrappedArg.nameAsString]
                    if (staticTag != null && !checkTargetVanillaTagField(staticTag.first, unwrappedArg.nameAsString, line)) {
                        continue
                    }
                }

                val unwrappedScope = unwrapEnclosed(scope)
                // Standard 1.18.2 `block/item/fluid/entityType.builtInRegistryHolder().is(tag)` -> `*.isIn(tag)` / `*.isContained(tag)`
                if (unwrappedScope is MethodCallExpr && unwrappedScope.nameAsString == "builtInRegistryHolder" && unwrappedScope.arguments.isEmpty()) {
                    val holderTarget = unwrappedScope.scope.orElse(null)
                    val holderOwner = holderTarget?.let { resolveOwner(it) }?.let { sourceIndex.resolveBinaryName(it) ?: it }
                    when {
                        holderTarget != null && holderOwner != null &&
                            (holderOwner == TagKind.BLOCK.element1182Fqn || sourceIndex.isSubtype(holderOwner, TagKind.BLOCK.element1182Fqn)) &&
                            tagKind == TagKind.BLOCK -> {
                            if (targetIndex.findMethodByArity("net.minecraft.block.Block", "isIn", 1).isEmpty()) {
                                errors += "$rel:$line: [MISSING_TARGET_SDK] Block#isIn missing in 1.16.5 target SDK"
                                continue
                            }
                            mc.replace(MethodCallExpr(wrapReceiverIfNeeded(holderTarget.clone()), "isIn", NodeList(arg.clone())))
                            changes += Change(rel, line, "Backport Block#builtInRegistryHolder().is(TagKey<Block>) to Block#isIn(ITag<Block>)", "$holderTarget.builtInRegistryHolder().is($arg)", "$holderTarget.isIn($arg)", Confidence.HIGH, RULE_TAG_KEY)
                            continue
                        }
                        holderTarget != null && holderOwner != null &&
                            (holderOwner == TagKind.ITEM.element1182Fqn || sourceIndex.isSubtype(holderOwner, TagKind.ITEM.element1182Fqn)) &&
                            tagKind == TagKind.ITEM -> {
                            if (targetIndex.findMethodByArity("net.minecraft.item.Item", "isIn", 1).isEmpty()) {
                                errors += "$rel:$line: [MISSING_TARGET_SDK] Item#isIn missing in 1.16.5 target SDK"
                                continue
                            }
                            mc.replace(MethodCallExpr(wrapReceiverIfNeeded(holderTarget.clone()), "isIn", NodeList(arg.clone())))
                            changes += Change(rel, line, "Backport Item#builtInRegistryHolder().is(TagKey<Item>) to Item#isIn(ITag<Item>)", "$holderTarget.builtInRegistryHolder().is($arg)", "$holderTarget.isIn($arg)", Confidence.HIGH, RULE_TAG_KEY)
                            continue
                        }
                        holderTarget != null && holderOwner != null &&
                            (holderOwner == TagKind.FLUID.element1182Fqn || sourceIndex.isSubtype(holderOwner, TagKind.FLUID.element1182Fqn)) &&
                            tagKind == TagKind.FLUID -> {
                            if (targetIndex.findMethodByArity("net.minecraft.fluid.Fluid", "isIn", 1).isEmpty()) {
                                errors += "$rel:$line: [MISSING_TARGET_SDK] Fluid#isIn missing in 1.16.5 target SDK"
                                continue
                            }
                            mc.replace(MethodCallExpr(wrapReceiverIfNeeded(holderTarget.clone()), "isIn", NodeList(arg.clone())))
                            changes += Change(rel, line, "Backport Fluid#builtInRegistryHolder().is(TagKey<Fluid>) to Fluid#isIn(ITag<Fluid>)", "$holderTarget.builtInRegistryHolder().is($arg)", "$holderTarget.isIn($arg)", Confidence.HIGH, RULE_TAG_KEY)
                            continue
                        }
                        holderTarget != null && holderOwner == TagKind.ENTITY_TYPE.element1182Fqn && tagKind == TagKind.ENTITY_TYPE -> {
                            if (targetIndex.findMethodByArity("net.minecraft.entity.EntityType", "isContained", 1).isEmpty()) {
                                errors += "$rel:$line: [MISSING_TARGET_SDK] EntityType#isContained missing in 1.16.5 target SDK"
                                continue
                            }
                            mc.replace(MethodCallExpr(wrapReceiverIfNeeded(holderTarget.clone()), "isContained", NodeList(arg.clone())))
                            changes += Change(rel, line, "Backport EntityType#builtInRegistryHolder().is(TagKey<EntityType<?>>) to EntityType#isContained(ITag<EntityType<?>>)", "$holderTarget.builtInRegistryHolder().is($arg)", "$holderTarget.isContained($arg)", Confidence.HIGH, RULE_TAG_KEY)
                            continue
                        }
                    }
                }

                val scopeOwner = resolveOwner(scope)?.let { sourceIndex.resolveBinaryName(it) ?: it }
                when {
                    scopeOwner == "net.minecraft.world.item.ItemStack" && tagKind == TagKind.ITEM -> {
                        if (targetIndex.findMethodByArity("net.minecraft.item.Item", "isIn", 1).isEmpty() ||
                            targetIndex.findMethodByArity("net.minecraft.item.ItemStack", "getItem", 0).isEmpty()
                        ) {
                            errors += "$rel:$line: [MISSING_TARGET_SDK] ItemStack#getItem or Item#isIn missing in 1.16.5 target SDK"
                            continue
                        }
                        val repl = MethodCallExpr(
                            MethodCallExpr(wrapReceiverIfNeeded(scope.clone()), "getItem"),
                            "isIn",
                            NodeList(arg.clone()),
                        )
                        mc.replace(repl)
                        changes += Change(
                            rel,
                            line,
                            "Backport ItemStack#is(TagKey<Item>) to ItemStack#getItem().isIn(ITag<Item>)",
                            "$scope.is($arg)",
                            "$scope.getItem().isIn($arg)",
                            Confidence.HIGH,
                            RULE_TAG_KEY,
                        )
                    }
                    scopeOwner != null &&
                        (scopeOwner == "net.minecraft.world.level.block.state.BlockState" ||
                            scopeOwner == "net.minecraft.world.level.block.state.BlockBehaviour\$BlockStateBase" ||
                            sourceIndex.isSubtype(scopeOwner, "net.minecraft.world.level.block.state.BlockBehaviour\$BlockStateBase")) &&
                        tagKind == TagKind.BLOCK -> {
                        val hasIsIn = targetIndex.findMethodByArity("net.minecraft.block.AbstractBlock\$AbstractBlockState", "isIn", 1).isNotEmpty() ||
                            targetIndex.findMethodByArity("net.minecraft.block.BlockState", "isIn", 1).isNotEmpty()
                        if (!hasIsIn) {
                            errors += "$rel:$line: [MISSING_TARGET_SDK] BlockState#isIn missing in 1.16.5 target SDK"
                            continue
                        }
                        mc.setName("isIn")
                        changes += Change(
                            rel,
                            line,
                            "Backport BlockState#is(TagKey<Block>) to BlockState#isIn(ITag<Block>)",
                            "$scope.is($arg)",
                            "$scope.isIn($arg)",
                            Confidence.HIGH,
                            RULE_TAG_KEY,
                        )
                    }
                    scopeOwner == "net.minecraft.world.entity.EntityType" && tagKind == TagKind.ENTITY_TYPE -> {
                        if (targetIndex.findMethodByArity("net.minecraft.entity.EntityType", "isContained", 1).isEmpty()) {
                            errors += "$rel:$line: [MISSING_TARGET_SDK] EntityType#isContained missing in 1.16.5 target SDK"
                            continue
                        }
                        mc.setName("isContained")
                        changes += Change(
                            rel,
                            line,
                            "Backport EntityType#is(TagKey<EntityType<?>>) to EntityType#isContained(ITag<EntityType<?>>)",
                            "$scope.is($arg)",
                            "$scope.isContained($arg)",
                            Confidence.HIGH,
                            RULE_TAG_KEY,
                        )
                    }
                    scopeOwner == "net.minecraft.world.level.material.FluidState" && tagKind == TagKind.FLUID -> {
                        if (targetIndex.findMethodByArity("net.minecraft.fluid.FluidState", "isTagged", 1).isEmpty()) {
                            errors += "$rel:$line: [MISSING_TARGET_SDK] FluidState#isTagged missing in 1.16.5 target SDK"
                            continue
                        }
                        mc.setName("isTagged")
                        changes += Change(
                            rel,
                            line,
                            "Backport FluidState#is(TagKey<Fluid>) to FluidState#isTagged(ITag<Fluid>)",
                            "$scope.is($arg)",
                            "$scope.isTagged($arg)",
                            Confidence.HIGH,
                            RULE_TAG_KEY,
                        )
                    }
                    else -> {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] '$scope.is($arg)' on owner '${scopeOwner ?: "unknown"}' with ${tagKind.name} tag has no lossless 1.16.5 equivalent"
                    }
                }
                continue
            }

            // Instance methods on verified TagKey receiver
            if (resolveTagKind(scope) != null) {
                when {
                    mc.nameAsString == "location" && mc.arguments.isEmpty() -> {
                        if (targetIndex.findMethodByArity(INAMED_TAG_1165_FQN, "getName", 0).isEmpty()) {
                            errors += "$rel:$line: [MISSING_TARGET_SDK] ITag.INamedTag#getName missing in 1.16.5 target SDK"
                            continue
                        }
                        mc.setName("getName")
                        changes += Change(
                            rel,
                            line,
                            "Backport TagKey#location() to ITag.INamedTag#getName()",
                            "$scope.location()",
                            "$scope.getName()",
                            Confidence.HIGH,
                            RULE_TAG_KEY,
                        )
                    }
                    mc.nameAsString in setOf("registry", "isFor", "cast") -> {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] 1.18.2 TagKey#${mc.nameAsString} has no lossless 1.16.5 ITag.INamedTag equivalent"
                    }
                }
            }
        }

        // 4. Rewrite verified `TagKey<Block|Item|EntityType<?>>|Fluid>` type references -> `ITag.INamedTag<...>`
        for (cit in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (!cit.findCompilationUnit().isPresent) continue
            if (!isTagKeyType(cit, resolveTypeFqn)) continue
            val line = cit.begin.map { it.line }.orElse(1)
            val kind = extractSupportedTagKeyKind(cit, resolveTypeFqn)
            if (kind == null) {
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] 1.18.2 tag type '$cit' has no lossless 1.16.5 ITag.INamedTag equivalent (only Block, Item, EntityType<?>, Fluid tags are supported)"
                continue
            }
            if (!targetHasITag) {
                errors += "$rel:$line: [MISSING_TARGET_SDK] net.minecraft.tags.ITag / ITag.INamedTag missing in 1.16.5 target SDK"
                continue
            }
            val before = cit.toString()
            cit.setScope(ClassOrInterfaceType(null, "ITag"))
            cit.setName("INamedTag")
            neededImports += ITAG_1165_FQN
            changes += Change(
                rel,
                line,
                "Backport $before to $cit",
                before,
                cit.toString(),
                Confidence.HIGH,
                RULE_TAG_KEY,
            )
        }

        // 5. Strict residual scan (imported OR FQN TagKey references)
        for (mr in cu.findAll(MethodReferenceExpr::class.java)) {
            val scopeStr = mr.scope.toString()
            val isResidualTagKey = scopeStr == TAG_KEY_FQN || (hasTagKeyImport && scopeStr == "TagKey")
            if (isResidualTagKey) {
                val line = mr.begin.map { it.line }.orElse(1)
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] unsupported 1.18.2 TagKey method reference '$mr'"
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java)) {
            val faStr = fa.toString()
            val isResidualTagKey = faStr == TAG_KEY_FQN || faStr.startsWith("$TAG_KEY_FQN.") ||
                (hasTagKeyImport && fa.scope.toString() == "TagKey")
            if (isResidualTagKey) {
                val line = fa.begin.map { it.line }.orElse(1)
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] unsupported 1.18.2 TagKey field access '$fa'"
            }
        }
        for (ne in cu.findAll(NameExpr::class.java)) {
            if (hasTagKeyImport && ne.nameAsString == "TagKey") {
                val line = ne.begin.map { it.line }.orElse(1)
                errors += "$rel:$line: [NON_LOSSLESS_FEATURE] unsupported residual 1.18.2 TagKey reference '$ne'"
            }
        }

        // 6. Drop `import net.minecraft.tags.TagKey;` ONLY when zero TagKey errors occurred and zero references remain
        val emittedTagErrors = errors.size > initialErrors
        if (!emittedTagErrors) {
            val stillHasType = cu.findAll(ClassOrInterfaceType::class.java).any { isTagKeyType(it, resolveTypeFqn) }
            val stillHasName = hasTagKeyImport && cu.findAll(NameExpr::class.java).any { it.nameAsString == "TagKey" }
            if (!stillHasType && !stillHasName) {
                cu.imports.filter { !it.isAsterisk && !it.isStatic && it.nameAsString == TAG_KEY_FQN }.forEach { it.remove() }
            }
        }
    }

    private fun unwrapEnclosed(expr: Expression): Expression {
        var cur = expr
        while (cur is EnclosedExpr) cur = cur.inner
        return cur
    }

    private fun wrapReceiverIfNeeded(expr: Expression): Expression = when (expr) {
        is NameExpr, is FieldAccessExpr, is MethodCallExpr, is ThisExpr, is EnclosedExpr -> expr
        else -> EnclosedExpr(expr)
    }

    private fun isTagKeyStaticScope(
        scope: Expression,
        hasTagKeyImport: Boolean,
        resolveOwner: (Expression) -> String?,
    ): Boolean {
        val text = scope.toString()
        if (text == TAG_KEY_FQN) return true
        if (text == "TagKey" && hasTagKeyImport) return true
        return resolveOwner(scope) == TAG_KEY_FQN && text.substringAfterLast('.') == "TagKey"
    }

    private fun isForgeRegistriesScope(
        scope: Expression,
        resolveOwner: (Expression) -> String?,
        sourceIndex: Forge1182BackportSdkIndex,
    ): Boolean {
        val text = scope.toString()
        if (text == FORGE_REGISTRIES_FQN) return true
        val owner = resolveOwner(scope)?.let { sourceIndex.resolveBinaryName(it) ?: it }
        return owner == FORGE_REGISTRIES_FQN
    }

    private fun extractRegistryKeyTagKind(
        expr: Expression,
        resolveOwner: (Expression) -> String?,
        sourceIndex: Forge1182BackportSdkIndex,
    ): TagKind? {
        val fa = unwrapEnclosed(expr) as? FieldAccessExpr ?: return null
        val owner = resolveOwner(fa.scope)?.let { sourceIndex.resolveBinaryName(it) ?: it }
        if (owner != REGISTRY_FQN && fa.scope.toString() != REGISTRY_FQN) return null
        return TagKind.BY_REGISTRY_KEY[fa.nameAsString]
    }

    private fun extractForgeRegistryTagKind(
        expr: Expression,
        resolveOwner: (Expression) -> String?,
        sourceIndex: Forge1182BackportSdkIndex,
    ): TagKind? {
        val fa = unwrapEnclosed(expr) as? FieldAccessExpr ?: return null
        if (!isForgeRegistriesScope(fa.scope, resolveOwner, sourceIndex)) return null
        return TagKind.BY_FORGE_REG[fa.nameAsString]
    }
}
